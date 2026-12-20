#!/usr/bin/env python3
"""Change a viewer's PIN from a second client on a disposable household."""
import json
import os
import secrets
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import media, setup


def exercise(root, base):
    password, headers, _, _ = setup(base)
    pin = str(1000 + secrets.randbelow(9000))
    viewer = api(base, "profiles", dict(name="Viewer", pin=pin), headers)

    def change_pin():
        nonlocal pin
        previous = pin
        while pin == previous:
            pin = str(1000 + secrets.randbelow(9000))
        api(base, "profiles/" + viewer["id"], dict(pin=pin), headers, method="PATCH")

    def choose(first=False):
        mark = len(read_log())
        wait_screen(.65)
        actions("Right Select")
        rig.enter_text(pin)
        wait_log("profile-selected:Viewer", after=mark)
        if first:
            wait_log("profile-offer", after=mark)
            wait_screen(.4)
            actions("Select")
            wait_log("profile-launch:Automatic", after=mark)
        wait_log("home-loaded:", after=mark)
        wait_screen(.5)

    def play_movie():
        mark = len(read_log())
        drive.tap("RB", .5)
        wait_log("library-loaded:Movies:", after=mark)
        drive.tap("X", .5)
        wait_log("video-state:PLAYING", after=mark)

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    choose(first=True)
    mark = len(read_log())
    change_pin()
    drive.tap("RB", .5)
    wait_log("profile-verification:picker", 5, after=mark)
    wait_screen(.5)
    rig.shot("changed-pin")
    actions("Back")
    wait_log("navigate:Accounts", 5, after=mark)
    actions("Back")
    wait_log("back:Profiles", after=mark)
    choose()
    assert "navigate:Login" not in read_log()[mark:]
    print("PASS a profile change returns to the picker with no path back to the old library and keeps the login")

    mark = len(read_log())
    drive.tap("START", .4)
    change_pin()
    actions("Select")
    wait_log("navigate:Profiles", after=mark)
    wait_log("profile-verification:picker", 5, after=mark)
    choose()
    assert read_log()[mark:].count("profile-verification:picker") == 1
    print("PASS the profile picker recovers its own refused household read exactly once")

    mark = len(read_log())
    play_movie()
    change_pin()
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    wait_log("profile-verification:deferred", 8, after=mark)
    resume = len(read_log())
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=resume)
    rig.check_video("continued-playback")
    assert "player-stop:" not in read_log()[mark:]
    actions("Back")
    wait_log("profile-verification:picker", after=resume)
    choose()
    assert read_log()[mark:].count("profile-verification:picker") == 1
    journal = rig.DATA / "playback-journal.json"
    previous, = json.loads(journal.read_text())
    assert previous["stop"] and not previous["terminal"]
    print("PASS an active movie stays playable until exit and the new PIN opens Home")

    rig.stop_app()
    change_pin()
    rig.start_app(None)
    wait_log("profile-verification:picker")
    assert "home-loaded:" not in read_log() and "navigate:Login" not in read_log()
    choose()
    print("PASS a PIN change while closed reloads the household at startup without a second sign-in")
    play_movie()
    sessions = json.loads(journal.read_text())
    assert any(s["sessionId"] == previous["sessionId"] and s["terminal"] for s in sessions)
    assert any(s["sessionId"] != previous["sessionId"] and not s["terminal"] for s in sessions)
    actions("Back")
    wait_log("acknowledged=true")
    assert all(s["terminal"] for s in json.loads(journal.read_text()))
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS the verified viewer's next playback after relaunch settles the pending stop")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=60)
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
