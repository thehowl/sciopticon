#!/usr/bin/env python3
"""Check Silo's session controls and the server's fallback when the socket is unavailable."""
import http.server
import json
import os
import tempfile
import threading
import uuid
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_accounts import connect, fill
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import add_tracks, media, setup


class OfflineControl(SlowLink):
    # The disposable server still selects, streams and stops the file. Only
    # the control socket and a response from the session are simulated.
    def dispatch(self):
        path = urlsplit(self.path).path
        if path.endswith("/control/ws-ticket"):
            self.send_error(404)
            return
        if self.server.refuse and path.endswith(self.server.refuse) and "/playback/" in path:
            self.rfile.read(int(self.headers["content-length"]))
            data = json.dumps(dict(type="https://siloserver.org/docs/api/v2/problems/" + self.server.problem,
                                   title="Playback stopped", status=410, detail="Playback stopped.")).encode()
            self.send_response(410)
            self.send_header("Content-Type", "application/problem+json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            self.server.sent.set()
            return
        super().dispatch()

    do_GET = do_POST = do_HEAD = do_PATCH = do_PUT = do_DELETE = dispatch


def login(root, base, password):
    connect(base, root)
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_screen(.6)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")


def start():
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", 20, after=mark)
    wait_screen(.5)
    return mark


def left(mark, name):
    wait_log("back:Shell", 8, after=mark)
    wait_log("acknowledged=true", after=mark)
    wait_screen(.6)
    rig.shot(name)
    assert read_log()[mark:].count("player-started:session=") == 1


def disconnected(root, base, password):
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), OfflineControl) as link:
        link.origin, link.media, link.changes = base, "", ["unthrottled"]
        link.refuse, link.sent = None, threading.Event()
        threading.Thread(target=link.serve_forever, daemon=True).start()
        try:
            login(root, f"http://127.0.0.1:{link.server_port}", password)
            for path, code in (("/progress", "playback_session_paused_timeout"), ("/replan", "playback_session_ended")):
                mark = start()
                link.sent.clear()
                drive.tap("X", .45)
                wait_log("player-pause:", after=mark)
                link.problem, link.refuse = code, path
                if path == "/replan":
                    actions("Up Down Select Down Select")
                assert link.sent.wait(8), path
                left(mark, code)
                assert "player-server-end:" + code in read_log()[mark:]
                link.refuse = None
                print("PASS", code, "leaves playback after", path)
        finally:
            rig.stop_app()
            link.shutdown()


def live(root, base, password, headers, movie):
    login(root, base, password)
    mark = start()
    session = rig.wait_player(mark, "Film")[0]
    wait_log("playback-control:connected", 12, after=mark)
    files = api(base, "catalog/items/" + movie, headers=headers)["versions"]
    for file in files:
        api(base, f"markers/files/{file['file_id']}", {"intro": {"start_seconds": 0, "end_seconds": 31}},
            headers, method="PUT")
    wait_log("skip-prompt:intro:", 12, after=mark)
    wait_screen(.45)
    rig.shot("marker-update")
    print("PASS a new intro marker reaches the current session")
    for i, (action, signal) in enumerate((("pause", "player-pause:"), ("message", "playback-control:message"),
                                          ("resume", "player-play:"), ("stop", "back:Shell")), 1):
        after = len(read_log())
        command = dict(command_id=str(uuid.uuid4()), sequence=i)
        if action == "message":
            command["message"] = "Playback test in progress."
        receipt = api(base, f"admin/sessions/{session}/{action}", command, headers)
        assert receipt["outcome"] == "applied" and receipt["delivery"] != "fallback_scheduled"
        wait_log(signal, 8, after=after)
        if action == "message":
            wait_screen(.4)
            rig.shot("server-message")
    left(mark, "server-stop")
    print("PASS Silo pauses, sends a message, resumes and stops a live session")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        add_tracks(root / "media/movies")
        with server(root / "media") as base:
            password, headers, movie, _ = setup(base)
            disconnected(root / "offline", base, password)
            try:
                live(root / "live", base, password, headers, movie)
            finally:
                rig.stop_app()
