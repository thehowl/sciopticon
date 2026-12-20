#!/usr/bin/env python3
"""Check temporary fast playback against the actual video clock on both players."""
import os
import re
import tempfile
import time
from pathlib import Path

import test_linux_tv as rig
from remote import phone
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import server
from test_titles import media, setup


def exercise(root, base):
    password, _, _, _ = setup(base)
    login(root / "app", base, password)
    mark = start()
    session, _ = rig.wait_player(mark, "Film")
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    rig.shot("speed-hint")
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request")
        wait_screen(.35)
        actions("Right Select")
        assert receive()["playbackSpeed"] == 1
        send("control", name="set_playback_speed", speed=1.25)
        receive(matches=lambda s: s["playbackSpeed"] == 1.25)
        wait_log("hud-hidden", 8)

        def speed(rate):
            state = receive(matches=lambda s: s["playbackSpeed"] == rate and s["isPlaying"])
            assert state["sessionId"] == session
            return state["currentTime"]

        def measure(rate):
            first = speed(rate)
            begin = time.monotonic()
            while time.monotonic() - begin < 4:
                last = speed(rate)
            measured = (last - first) / (time.monotonic() - begin)
            assert abs(measured - rate) < .2, (measured, rate)
            return measured

        mark = len(read_log())
        pressed = time.monotonic()
        drive.raw_press("X", 1)
        try:
            if "video-engine:mpv:" in read_log():
                wait_log("mpv-speed:2.0", 3, after=mark)
                elapsed = time.monotonic() - pressed
                assert .49 <= elapsed < 1, elapsed
                print(f"PASS mpv reported 2× after {elapsed:.2f} seconds")
            else:
                wait_screen(.85)
            assert "player-pause:" not in read_log()[mark:], "Holding paused the movie"
            speed(2)
            rig.shot("double-speed")
            fast = measure(2)
        finally:
            drive.raw_press("X", 0)
        normal = measure(1.25)
        assert all(event not in read_log()[mark:] for event in ("player-seek:", "player-pause:", "player-started:"))
        print(f"PASS held speed {fast:.2f}×, restored {normal:.2f}× without a pause, seek or restart")

        drive.raw_press("X", 1)
        try:
            speed(2)
            send("control", name="pause")
            receive(matches=lambda s: not s["isPlaying"] and s["playbackSpeed"] == 1.25)
        finally:
            drive.raw_press("X", 0)
        assert not receive()["isPlaying"]
        drive.tap("X", .4)
        speed(1.25)
        print("PASS a phone pause interrupts a hold and release keeps the video paused")

        drive.raw_press("X", 1)
        try:
            speed(2)
            actions("Up")
            wait_log("playback-menu:Playback:", after=mark)
            receive(matches=lambda s: not s["isPlaying"] and s["playbackSpeed"] == 1.25)
        finally:
            drive.raw_press("X", 0)
        actions("Back")
        speed(1.25)
        drive.tap("X", .4, hold=.35)
        receive(matches=lambda s: not s["isPlaying"] and s["playbackSpeed"] == 1.25)
        drive.tap("X", .4)
        speed(1.25)
        print("PASS opening options ends the hold; short taps still pause and resume")
        drive.raw_press("X", 1)
        try:
            speed(2)
            send("control", name="set_playback_speed", speed=1.5)
            speed(1.5)
        finally:
            drive.raw_press("X", 0)
        assert receive()["playbackSpeed"] == 1.5
        print("PASS a new speed chosen on the phone survives release")
        actions("Back")
        rig.check_stopped(session)

    wait_log("remote:stopped", after=mark)
    mark = start()
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:", after=mark))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")
        fresh = receive()
        assert fresh["isPlaying"] and fresh["playbackSpeed"] == 1
        assert fresh["sessionId"] != session
        actions("Back")
        rig.check_stopped(fresh["sessionId"])
    engines = set(re.findall(r"video-engine:(\w+):", read_log()))
    assert engines == {os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc")}, engines
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS new playback uses the original device speed on", engines.pop())


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
