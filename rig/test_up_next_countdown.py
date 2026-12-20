#!/usr/bin/env python3
"""Verify automatic Up Next against the decoder's clock and delayed episode lookups."""
import http.server
import os
import re
import tempfile
import threading
import time
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from remote import phone
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, server
from test_titles import media, setup


class DelayedEpisode(SlowLink):
    def do_GET(self):
        if urlsplit(self.path).path.endswith("/seasons/1/episodes"):
            assert self.server.release.wait(20)
        super().dispatch()


def open_info(mark):
    wait_log("video-state:PLAYING", after=mark)
    actions("Up " + "Down " * 5 + "Select")
    wait_log("playback-menu:Media info:", after=mark)
    wait_log("video-state:PAUSED", after=mark)


def resume_info():
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=mark)
    wait_log("up-next:early", after=mark)


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    for key, value in (("auto_play_next", True), ("next_up_prompt_seconds", 10)):
        api(link.origin, f"settings/values/playback.{key}?scope=profile", dict(value=value), headers, method="PUT")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    wait_log("next=10:autoplay=true")
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:")
    mark = start()
    wait_log("episode=S01E01", after=mark)
    wait_log("next-ready:season=1:episode=2", after=mark)
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")
        first = receive()
        wait_log("up-next:early", after=mark)
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"])
        send("control", name="seek", seconds=14)
        receive(matches=lambda s: s["currentTime"] == 14)
        wait_screen(.4)
        rig.shot("countdown-paused")
        wait_screen(4)
        rig.shot("countdown-still-paused")
        send("control", name="seek", seconds=6)
        state = receive(matches=lambda s: s["currentTime"] == 6)
        assert state["sessionId"] == first["sessionId"] and not state["isPlaying"]
        wait_screen(.4)
        rig.shot("countdown-rewound")
        send("control", name="seek", seconds=15)
        receive(matches=lambda s: s["currentTime"] == 15)
        link.release.clear()
        send("control", name="play")
        wait_log("player-ended:session=" + first["sessionId"], 6, after=mark)
        # A prompt already counted down during playback. Don't add another
        # five seconds after the last frame or advance before that frame.
        log = wait_log("replace:Player", 2, after=mark)[mark:]
        assert log.index("player-ended:") < log.index("replace:Player")
        assert log.count("up-next:early") == 1
        print("PASS the early countdown waits through pause and rewind, then advances once at the real end")

    wait_log("episode=S01E02", after=mark)
    second = read_log().index("replace:Player", mark)
    wait_log("video-state:PLAYING", after=second)
    # Let the episode cross 7s without a known successor.
    wait_screen(8)
    assert "next-ready:" not in read_log()[second:]
    open_info(second)
    link.release.set()
    wait_log("next-ready:season=1:episode=3", after=second)
    wait_screen(.5)
    assert "up-next:early" not in read_log()[second:]
    resume_info()
    actions("Right Select")  # Keep watching.
    drive.tap("LB", .4)  # Cross the prompt point again.
    wait_log("player-seek:position_ms=0", after=second)
    wait_log("player-ended:session=", 20, after=second)
    assert read_log()[second:].count("up-next:early") == 1
    wait_screen(6)
    assert "episode=S01E03" not in read_log()[second:]
    rig.shot("countdown-cancelled")
    third = len(read_log())
    link.release.clear()
    actions("Select")
    wait_log("episode=S01E03", after=third)
    print("PASS late results wait for resume; Keep watching survives a rewind, a second crossing and playback end")

    wait_log("video-state:PLAYING", after=third)
    wait_screen(.5)
    drive.tap("RB", .4)
    wait_log("player-ended:session=", 10, after=third)
    assert "next-ready:" not in read_log()[third:]
    wait_screen(.5)
    rig.shot("countdown-pending")
    fourth = len(read_log())
    link.release.set()
    wait_log("next-ready:season=1:episode=4", after=third)
    ready = time.monotonic()
    wait_log("replace:Player", 7, after=fourth)
    elapsed = time.monotonic() - ready
    assert 4.7 <= elapsed <= 6.5, elapsed
    assert "up-next:early" not in read_log()[third:]
    wait_log("episode=S01E04", after=fourth)
    print(f"PASS a successor first available after playback ends gets a full countdown ({elapsed:.1f}s)")

    open_info(fourth)
    resume_info()
    actions("Right Left")
    wait_log("player-ended:session=", 13, after=fourth)
    wait_screen(6)
    assert read_log()[fourth:].count("replace:Player") == 1
    actions("Select")
    wait_log("episode=S01E05", after=fourth)
    print("PASS Up Next replaces live Media info and browsing cancels autoplay even after returning to Play next")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=17)
        episode = next((root / "media/shows").rglob("*S01E01.mp4"))
        for i in range(3, 6):
            os.link(episode, episode.with_name(f"Series (2024) S01E0{i}.mp4"))
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), DelayedEpisode) as link:
            link.origin, link.media, link.changes = base, None, ["unthrottled"]
            link.release = threading.Event()
            link.release.set()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.release.set()
                rig.stop_app()
                link.shutdown()
