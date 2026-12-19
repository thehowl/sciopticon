#!/usr/bin/env python3
"""Check profile badge settings and the rendered poster at Deck resolution."""
import os
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import media, setup


def exercise(root, base, password, headers, movie):
    visibility = "ui.card_overlays_enabled"
    layout = "ui.card_overlays"
    defaults = "badges:enabled=true:preset=classic:custom=false"
    custom = "badges:enabled=true:preset=pill:custom=true"

    def saved():
        values = api(base, f"settings/values/effective?keys={visibility}&keys={layout}", headers=headers)
        return {x["key"]: x["value"] for x in values["items"] if x["source"] == "profile"}

    def change(sequence, expected):
        mark = len(read_log())
        actions(sequence)
        wait_log(expected, after=mark)
        wait_screen(.45)

    def menu():
        drive.tap("START", .4)
        actions("Down Select")
        wait_log("navigate:Settings")
        actions("Down " * 9 + "Select")
        wait_screen(.35)
        actions("Down " * 5 + "Select")
        wait_screen(.45)

    def close():
        actions("Back Back Back")
        wait_log("back:Shell")
        wait_screen(.7)

    def profile(sequence, expected):
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Select")
        wait_log(":Profiles", after=mark)
        wait_screen(.65)
        change(sequence, expected)
        wait_log("home-loaded:")
        wait_screen(.65)

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    change("Select", defaults)
    wait_log("home-loaded:")
    wait_screen(.55)
    # Mark and clear the movie from a separate session while Home stays
    # visible. Count the green pixels in the first poster's status corner.
    for watched in (True, False):
        mark = len(read_log())
        api(base, "watched/" + movie, headers=headers, method="POST" if watched else "DELETE")
        wait_log("home-loaded:", after=mark)
        wait_screen(.45)
        frame = rig.shot("watched" if watched else "unwatched")
        green = rig.run(["convert", str(frame), "-crop", "60x68+175+372", "+repage", "-alpha", "off",
                         "-fuzz", "4%", "-fill", "black", "+opaque", "#00bc7d", "-fill", "white",
                         "-opaque", "#00bc7d", "-format", "%[fx:mean]", "info:"])
        assert (float(green.stdout) > .025) == watched, green.stdout
    print("PASS Home shows and clears an external watched check without a tab change")

    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    wait_screen(.65)
    original = rig.shot("classic")
    menu()
    change("Select", "badges:enabled=false:preset=classic")
    assert saved() == {visibility: False}
    close()
    off = rig.shot("off")

    def difference(frame, crop):
        result = rig.run(["convert", str(frame), str(off), "-compose", "difference", "-composite",
                          "-crop", crop, "-format", "%[fx:mean]", "info:"])
        return float(result.stdout)

    right = "89x147+147+268"
    assert difference(original, "155x80+55+185") > .01 and difference(original, right) < .001
    print("PASS server defaults and independent profile visibility affect the poster")
    menu()
    change("Down Select", defaults)
    assert not saved()
    change("Select Down Down Select", custom)
    change("Down Select Select " + "Down " * 4 + "Select", custom)
    assert saved()[layout]["items"]["resolution"]["position"] == "right-edge"
    actions("Back")
    close()
    assert difference(rig.shot("moved"), right) > .01

    rig.stop_app()
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log(custom)
    wait_screen(.65)
    drive.tap("RB", .55)
    wait_log("library-loaded:Movies:")
    wait_screen(.6)
    assert difference(rig.shot("reopened"), right) > .01
    print("PASS moved resolution badge and pill style survive relaunch")
    api(base, "profiles", {"name": "Viewer"}, headers)
    profile("Right Select", defaults)
    profile("Select", custom)
    menu()
    actions("Down " * 6 + "Select Select")
    assert saved()[layout]["preset"] == "pill"
    change("Select Down Select", defaults)
    assert not saved()
    print("PASS profile isolation and cancel or confirm restoring the layout")

if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        media(root / "media")
        with server(root / "media") as base:
            try:
                exercise(root, base, *setup(base)[:3])
            finally:
                rig.stop_app()
