#!/usr/bin/env python3
"""Switch the playback plan between catalog versions while keeping the real stream and decoder."""
import http.server
import json
import os
import tempfile
import threading
import urllib.request
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import media, server, setup


class Versions(SlowLink):
    def dispatch(self):
        path = urlsplit(self.path).path
        if not (path.startswith("/api/v2/watch/") or path.endswith(("/playback/start", "/replan"))):
            return super().dispatch()
        headers = {k: v for k, v in self.headers.items()
                   if k.lower() not in ("connection", "host", "accept-encoding", "content-length")}
        body = self.rfile.read(int(self.headers["content-length"])) if self.command == "POST" else None
        request = urllib.request.Request(self.server.origin + self.path, data=body, headers=headers)
        with urllib.request.urlopen(request, timeout=15) as upstream:
            data = json.load(upstream)
            status = upstream.status
        if path.startswith("/api/v2/watch/"):
            original, = data["versions"]
            assert len(original["chapters"]) == 2
            data["versions"].append(dict(original, file_id="987655",
                                         chapters=[dict(title="Other opening", start_seconds=0, end_seconds=70)],
                                         marker_segments=[dict(kind="intro", start_seconds=0, end_seconds=55)]))
            for variant in data.get("playback_variants", []):
                variant["parts"][0]["versions"] = data["versions"]
        elif path.endswith("/playback/start"):
            plan = data["playback_plan"]
            plan["effective_media_file_id"] = plan["source"]["media_file_id"] = "987655"
        # Switching subtitles replans onto the original, two-chapter file.
        reply = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(reply)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(reply)

    do_GET = do_POST = dispatch


def chapters(n):
    mark = len(read_log())
    actions("Up " + "Down " * 6 + "Select")
    log = wait_log("playback-menu:Chapters:", after=mark)
    assert f"playback-menu:Chapters:items={n}:" in log[mark:]
    rig.shot("chapters-" + str(n))
    actions("Back Back")


def exercise(base):
    setup(base)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=mark)
    wait_screen(.65)
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    alternate = rig.rendered_stream_info("alternate")
    assert "alternate version" in alternate, alternate
    actions("Up Down Down Down Select")
    wait_log("playback-menu:Version:items=2:", after=mark)
    rig.shot("alternate-version")
    actions("Select")
    assert "player-version:" not in read_log()[mark:]
    print("PASS Version opens on the effective file and selecting it does not restart playback")
    chapters(1)
    assert "skip-prompt:intro:" in read_log()[mark:]
    print("PASS alternate version supplies its chapter and intro")
    changed = len(read_log())
    actions("Up Down Select Down Select")
    wait_log("player-started:", after=changed)
    wait_log("video-state:PAUSED", after=changed)
    wait_screen(.6)
    original = rig.rendered_stream_info("original")
    assert "direct stream" in original and "alternate version" not in original, original
    print("PASS the playback controls identify the alternate file and clear it after a change")
    chapters(2)
    assert "skip-prompt:intro:" not in read_log()[changed:]
    assert "video-state:PLAYING" not in read_log()[changed:]
    assert "player-seek:" not in read_log()[mark:]
    print("PASS paused subtitle change restores both original chapters and clears the alternate intro")
    actions("Back")
    wait_log("back:Shell", after=changed)
    rig.close_window()


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        rig.DATA = root / "app"
        media(root / "media")
        with server(root / "media") as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Versions) as link:
            link.origin, link.media, link.changes = origin, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(f"http://127.0.0.1:{link.server_port}")
            finally:
                rig.stop_app()
                link.shutdown()
