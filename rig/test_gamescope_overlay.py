#!/usr/bin/env python3
"""Exercise Gamescope's Steam focus protocol without a Steam client."""
import os
import tempfile
import time
from pathlib import Path

from Xlib import X, Xatom, display

import test_linux_tv as rig
from test_linux_tv import drive, read_log, wait_log, wait_screen


def exercise(d):
    root = d.screen().root
    game, steam = 1234, 769

    def prop(win, key, value):
        win.change_property(d.intern_atom(key), Xatom.CARDINAL, 32, [value])

    def read(key):
        p = root.get_full_property(d.intern_atom(key), Xatom.CARDINAL)
        return p.value[0] if p and len(p.value) else None

    def wait_focus(target):
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            if read("GAMESCOPE_FOCUSED_APP") == target and read("GAMESCOPE_FOCUSED_APP_GFX") == game:
                wait_screen(.6)
                return
            wait_screen(.1)
        raise TimeoutError(f"Gamescope did not give app {target} input focus")

    os.environ["SteamGameId"] = str(game)
    # Never open Steam on the host. Record requests on our private display.
    opener = rig.DATA / "xdg-open"
    opener.write_text('#!/bin/sh\necho "$@" >> "$SILO_DATA_DIR/keyboard-requests"\n')
    opener.chmod(0o700)
    os.environ["PATH"] = str(rig.DATA) + os.pathsep + os.environ["PATH"]
    os.environ["SCIOPTICON_STEAM_KEYBOARD"] = "1"
    drive.reset_pad()
    rig.start_app("http://127.0.0.1:80")
    win, = [w for w in root.query_tree().children if w.get_wm_name() == "Sciopticon"]
    prop(win, "STEAM_GAME", game)
    prop(root, "GAMESCOPECTRL_BASELAYER_APPID", game)
    prop(root, "GAMESCOPECTRL_BASELAYER_WINDOW", win.id)
    wait_focus(game)
    drive.action("Left")
    drive.tap("A", .45)
    drive.tap("X", .2)

    def open_overlay(mode):
        overlay = root.create_window(0, 0, 1280, 800, 0, X.CopyFromParent, X.InputOutput, X.CopyFromParent)
        prop(overlay, "STEAM_GAME", steam)
        prop(overlay, "STEAM_OVERLAY", 1)
        prop(overlay, "STEAM_INPUT_FOCUS", mode)
        overlay.map()
        wait_focus(steam)
        drive.tap("A", .25)
        drive.tap("B", .25)
        return overlay

    # Mode 2 sends pad input to Steam while leaving keyboard input on the game.
    overlay = open_overlay(2)

    # A leaked A or B would have closed the text field. Steam + X should
    # leave the original address intact even if the game receives X first.
    rig.enter_text("91")
    overlay.destroy()
    wait_focus(game)
    # Mode 1 takes keyboard focus too. Sciopticon must wait for the overlay to close.
    overlay = open_overlay(1)
    assert d.get_input_focus().focus == overlay, "The game took focus from Steam"
    overlay.destroy()
    wait_focus(game)
    assert (rig.DATA / "keyboard-requests").read_text().splitlines() == ["steam://open/keyboard"]
    print("PASS one Steam keyboard request for the entire edit, including overlay focus changes")
    assert "http-approval-required" not in read_log()
    drive.tap("A", .4)
    wait_log("http-approval-required")
    drive.action("Right")
    drive.tap("A", .4)
    wait_log("server-connected:http://127.0.0.1:8091")
    print("PASS both Gamescope overlay modes blocked pad input and restored focus after keyboard entry")

    wait_log("navigate:Login")
    drive.tap("B", .45)
    wait_log("back:ServerSetup")
    drive.tap("B", .35)
    drive.tap("A")
    rig.check_exited("Exit Sciopticon closes the app before sign-in")


if __name__ == "__main__":
    if not __debug__ or not os.environ.get("RIG_GAMESCOPE") or not os.environ.get("GAMESCOPE_WAYLAND_DISPLAY"):
        raise RuntimeError("Run via rig/test-gamescope.sh --overlay")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    if not os.environ.get("SILO_RIG_BINARY"):
        rig.run([str(rig.DIR / "build-app.sh")], env=rig.rig_env())
    rig.run([str(rig.DIR / "ensure-gamepad.sh")], env=rig.rig_env())
    with tempfile.TemporaryDirectory(dir=rig.STATE) as data, rig.private_keyring() as bus:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = bus
        rig.DATA = Path(data)
        dpy = display.Display(rig.DISPLAY)
        try:
            exercise(dpy)
        finally:
            dpy.close()
            rig.stop_app()
