#!/usr/bin/env python3
"""Starve a real video stream, verify Auto's lower plan and restore it from the controller."""
import http.server
import json
import os
import re
import secrets
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request
from contextlib import nullcontext
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from remote import phone
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, eventually, server


class SlowLink(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # Never print signed paths.

    def dispatch(self):
        headers = {k: v for k, v in self.headers.items()
                   if k.lower() not in ("connection", "host", "accept-encoding", "content-length")}
        body = self.rfile.read(int(self.headers["content-length"])) if "content-length" in self.headers else None
        path = urlsplit(self.path).path
        if path.endswith("/replan"):
            change = json.loads(body)
            self.server.changes.append({k: change.get(k) for k in (
                "quality_preference", "operation", "learned_limit", "bandwidth_estimate_kbps",
                "bandwidth_estimate_source", "observed_throughput_kbps")})
        request = urllib.request.Request(self.server.origin + self.path, data=body, headers=headers, method=self.command)
        try:
            upstream = urllib.request.urlopen(request, timeout=20)
        except urllib.error.HTTPError as error:
            upstream = error
        with upstream:
            self.send_response(upstream.status)
            for k, v in upstream.headers.items():
                if k.lower() not in ("connection", "transfer-encoding"):
                    self.send_header(k, v)
            self.end_headers()
            if self.command == "HEAD":
                return
            if path.endswith("/playback/start"):
                raw = upstream.read()
                plan = json.loads(raw)["playback_plan"]
                self.server.media = urlsplit(plan["stream"]["url"]).path
                self.server.bitrate = plan["source"]["bitrate_kbps"]
                self.wfile.write(raw)
                return
            try:
                # Enough for startup and the ten-second grace period. Continue
                # sending bytes, so this is a slow connection, not an outage.
                sent = 0
                while data := upstream.read(8192):
                    if path == self.server.media and not self.server.changes and sent >= 4_550_000:
                        time.sleep(.17)
                    self.wfile.write(data)
                    sent += len(data)
            except (BrokenPipeError, ConnectionResetError):
                pass  # The decoder dropped the old stream when its replacement arrived.

    do_GET = do_POST = do_HEAD = do_PATCH = do_PUT = do_DELETE = dispatch


class DelayedRecovery(SlowLink):
    def do_GET(self):
        if urlsplit(self.path).path.endswith(".m3u8"):
            self.server.opening.set()
            self.server.release.wait(5)
        super().dispatch()


def setup_movie(base):
    password = secrets.token_hex(8)
    owner = api(base, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    api(base, "profiles", dict(name="Test"), headers)
    headers["X-Profile-Id"] = api(base, "profiles", headers=headers)["items"][0]["id"]
    api(base, "libraries", dict(name="Movies", type="movies", paths=["/mnt/media/movies"]), headers)
    eventually(lambda: len(api(base, "catalog", headers=headers)["items"]) == 1)
    return password


def spinner(name):
    # The center of this generated picture is solid green. Only the
    # buffering indicator paints white into it while the controls are hidden.
    frame = rig.shot(name)
    white = rig.run(["convert", frame, "-gravity", "Center", "-crop", "6%x9%+0+0",
                     "-colorspace", "Gray", "-threshold", "85%", "-format", "%[fx:mean]", "info:"])
    return float(white.stdout) > .0005


def exercise(root, link):
    password = setup_movie(link.origin)
    connect("http://127.0.0.1:%s" % link.server_port, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_screen(.6)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", 18)
    connection = nullcontext()
    if os.getenv("SCIOPTICON_RIG_REMOTE") == "1":
        port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
        connection = phone(port)
    with connection as remote:
        if remote:
            send, receive, hello = remote
            send("hello", **hello)
            wait_log("remote:request")
            wait_screen(.35)
            actions("Right Select")
            normal = receive(matches=lambda s: s["currentTime"] > 9)
            assert not normal["isBuffering"]
            # Keep the phone connected while we watch the screen instead
            # of reading the socket and replying to its regular pings.
            send("pong")
        wait_log("hud-hidden")
        assert not spinner("running")
        wait_log("buffering:BUFFERING:seek=false", 20, after=len(read_log()))
        assert not spinner("before-spinner")
        wait_screen(.8)
        assert spinner("buffering"), "No loading indicator during a sustained stall"
        if remote:
            stalled = receive(matches=lambda s: s["isBuffering"])
            assert not stalled["isLoading"] and stalled["sessionId"] == normal["sessionId"]
            send("pong")
        # A decoder replacement during this same wait must not restart
        # the half-second delay while the new playlist opens.
        assert link.opening.wait(15), "No recovery playlist requested"
        wait_screen(.2)
        assert spinner("switching"), "Loading indicator vanished during recovery"
        link.release.set()
        wait_log("buffering-offer:Undo", 50)
        if remote:
            receive(matches=lambda s: s["isPlaying"] and not s["isBuffering"] and s["currentTime"] > stalled["currentTime"])
            print("PASS approved phone reports the stall and recovery separately from loading")
        wait_screen(.6)
        assert not spinner("lowered")
        print("PASS delayed indicator stays visible through the decoder change and clears on recovery")
    wait_log("plan-summary:lowered:stalls=1:ok=true")
    first, = link.changes
    assert first["quality_preference"] == "auto" and first["operation"] == "quality_change"
    assert first["bandwidth_estimate_kbps"] == link.bitrate * 7 // 10
    assert 100 <= first["observed_throughput_kbps"] < link.bitrate
    wait_log("hls=true:delivery=SERVER_TRANSCODE_HLS")
    assert first["bandwidth_estimate_source"] == "observed_rebuffer"
    mark = len(read_log())
    actions("Select")
    wait_log("hls=false:delivery=ORIGINAL_HTTP", 18, after=mark)
    wait_log("plan-summary:restored:stalls=0:ok=true", after=mark)
    assert len(link.changes) == 2 and link.changes[-1]["learned_limit"] == "clear"
    assert link.changes[-1]["bandwidth_estimate_kbps"] is None
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS sustained stall lowers Auto, reports a measured slow link and allows restore")


def run_movie(exercise):
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media = root / "media" / "movies"
        media.mkdir(parents=True)
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "smptebars=size=1280x720:rate=24:duration=78",
                        "-f", "lavfi", "-i", "sine=frequency=210:duration=78", "-c:a", "aac", "-ac", "2",
                        "-c:v", "libx264", "-threads", "1", "-g", "24", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                        "-b:v", "2500k", "-minrate", "2500k", "-maxrate", "2500k", "-bufsize", "2500k",
                        "-x264-params", "nal-hrd=cbr:force-cfr=1", "-movflags", "+faststart",
                        media / "Test Video (2024).mp4"], check=True)
        with server(root / "media") as upstream, http.server.ThreadingHTTPServer(("127.0.0.1", 0), DelayedRecovery) as link:
            link.origin = upstream
            link.opening, link.release = threading.Event(), threading.Event()
            link.changes = []
            link.media = None
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.release.set()
                rig.stop_app()
                link.shutdown()


if __name__ == "__main__":
    run_movie(exercise)
