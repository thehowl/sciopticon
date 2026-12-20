#!/usr/bin/env python3
"""Check a prepared Watch Party episode and the handoff to the title picker."""
import os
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
    if not api(base, "watch-together/capabilities", headers=headers).get("party_upgrades"):
        print("SKIP this Silo image does not advertise party_upgrades")
        return
    api(base, "profiles", dict(name="Guest"), headers)
    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("profile-offer")
    actions("Back")
    wait_log("profile-launch:EveryTime")
    wait_log("home-loaded:")
    wait_screen(.65)
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 4 + "Select")
    wait_log("watch-party:Off")
    actions("Select")
    wait_log("watch-party:Available")
    actions("Back Back")
    wait_log("back:Shell")
    wait_screen(.5)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    wait_log("detail-actions:")
    wait_screen(.5)
    actions("Right " * 4 + "Select")
    wait_log("party-hub:with-item=true")
    actions("Select")
    wait_log("party-room:Lobby:staged=true:connected=true")
    wait_log("party-preview:episode")
    wait_screen(.7)
    if not os.environ.get("RIG_GAMESCOPE"):
        mark = rig.minimize_app()
        assert "profile-prompt:" not in read_log()[mark:]
        print("PASS the active Watch Party lobby stays open when Ask every time is on")
    actions("Select")
    wait_log(":episode=S01E01:", 20)
    wait_log("video-state:PLAYING", 20)
    print("PASS host starts the first episode")

    mark = len(read_log())
    wait_log("watch-party-next:pending=true:host=true", 35, after=mark)
    wait_log(":episode=S01E02:", after=mark)
    wait_log("video-state:PAUSED", after=mark)
    wait_screen(.7)
    rig.shot("party-countdown")
    drive.tap("X", .25)
    actions("Right")
    assert not any(action in read_log()[mark:] for action in ("party-toggle:", "party-seek:", "video-state:PLAYING"))
    print("PASS the next episode prepares paused and the countdown consumes transport input")

    actions("Down Down Select")
    wait_log("party-advance:ChangeTitle:sent=true", after=mark)
    wait_log("party-room:Lobby:staged=true:connected=true", after=mark)
    wait_log("party-picker:Lists:", after=mark)
    wait_screen(.6)
    rig.shot("party-change-title")
    events = read_log()[mark:]
    assert events.index("party-room:Lobby:") < events.index("party-picker:Lists:")
    assert events.count("party-advance:") == events.count("player-started:") == 1
    assert "video-state:PLAYING" not in events
    print("PASS Change title opens the picker after the room confirms cancellation")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        media(root / "media", duration=13)
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
