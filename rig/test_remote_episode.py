#!/usr/bin/env python3
"""An approved phone must not keep advancing the last episode while the next video opens."""
import http.server
import os
import re
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from remote import phone
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import server
from test_titles import media, setup


class DelayedVideo(SlowLink):
    def do_GET(self):
        if self.server.delay and urlsplit(self.path).path == self.server.media:
            self.server.waiting.set()
            self.server.release.wait(15)
        super().dispatch()


def exercise(root, link):
    password, _, _, _ = setup(link.origin)
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    wait_screen(.5)
    actions("Select")
    wait_log("player-started:", 20)
    wait_log("video-state:PLAYING")
    wait_log("next-ready:season=1:episode=2")
    drive.tap("START", .4)
    wait_log("playback-menu:Playback:")
    actions("Down Down Down Select")
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    actions("Back")
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request")
        wait_screen(.35)
        actions("Right Select")
        first = receive(matches=lambda s: s["hasNextEpisode"] and not s["isLoading"])
        mark = len(read_log())
        link.delay = True
        send("control", name="play_next")
        try:
            assert link.waiting.wait(12), "Second episode didn't request video"
            preparing = receive(matches=lambda s: s.get("sessionId") != first["sessionId"])
            assert preparing["isLoading"] and not preparing["isPlaying"]
            assert preparing["contentId"] != first["contentId"] and preparing["currentTime"] < .5
            assert preparing["duration"] > 0 and not preparing["isBuffering"]
            assert not preparing["audioTracks"] and not preparing["subtitleTracks"]
            assert "player-started:" not in read_log()[mark:]
            print("PASS approved phone shows the next episode loading before its first frame")
        finally:
            link.release.set()
        state = receive(matches=lambda s: not s["isLoading"] and s["isPlaying"])
        assert state["sessionId"] == preparing["sessionId"] and state["audioTracks"]
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"] and not s["isLoading"])
        send("control", name="stop")
        wait_log("remote:stopped", after=mark)
        print("PASS the same phone can pause and stop the next episode after its first frame")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), DelayedVideo) as link:
            link.origin, link.media, link.changes = base, None, ["unthrottled"]
            link.delay = False
            link.waiting, link.release = threading.Event(), threading.Event()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.release.set()
                rig.stop_app()
                link.shutdown()