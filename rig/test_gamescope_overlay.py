#!/usr/bin/env python3
"""Exercise Gamescope's Steam focus protocol without a Steam client."""
import os
import re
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
    opener.write_text('#!/bin/sh\necho "$@" >> "$SCIOPTICON_DATA_DIR/keyboard-requests"\n')
    opener.chmod(0o700)
    os.environ["PATH"] = str(rig.DATA) + os.pathsep + os.environ["PATH"]
    os.environ["SCIOPTICON_STEAM_KEYBOARD"] = "1"
    drive.reset_pad()
    rig.start_app(rig.SCIOPTICON_URL[:-2])  # Finish the address with the keyboard.
    win, = [w for w in root.query_tree().children if w.get_wm_name() == "Sciopticon"]
    prop(win, "STEAM_GAME", game)
    prop(root, "GAMESCOPECTRL_BASELAYER_APPID", game)
    prop(root, "GAMESCOPECTRL_BASELAYER_WINDOW", win.id)
    wait_focus(game)
    requests = rig.DATA / "keyboard-requests"

    def check_keyboard(*events):
        lines = requests.read_text().splitlines() if requests.exists() else []
        actual = [line.partition("?")[0] for line in lines]
        assert actual == [f"steam://{event}/keyboard" for event in events], lines

    check_keyboard()
    drive.action("Left")
    drive.tap("A", .45)
    check_keyboard("open")
    assert re.fullmatch(r"steam://open/keyboard\?XPosition=\d+&YPosition=\d+&Width=[1-9]\d*&Height=[1-9]\d*&Mode=0",
                        requests.read_text().strip())
    print("PASS Steam receives the focused field bounds in single-line mode")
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

    # Mode 1 temporarily takes keyboard focus. Returning from the overlay
    # should leave the same editor active without asking Steam a second time.
    overlay = open_overlay(1)
    assert d.get_input_focus().focus == overlay, "The game took focus from Steam"
    overlay.destroy()
    wait_focus(game)
    check_keyboard("open")
    print("PASS focus loss and recovery during an edit leave Steam's keyboard alone")

    # Mode 2 takes the pad but leaves keyboard input with the game.
    overlay = open_overlay(2)
    rig.enter_text(rig.SCIOPTICON_URL[-2:])
    overlay.destroy()
    wait_focus(game)
    check_keyboard("open", "close")
    print("PASS Enter dismisses the keyboard on return to Connect")
    assert "http-approval-required" not in read_log()
    drive.tap("A", .4)
    wait_log("http-approval-required")
    drive.action("Right")
    drive.tap("A", .4)
    wait_log("server-connected:" + rig.SCIOPTICON_URL)
    print("PASS both Gamescope overlay modes blocked pad input and restored focus after keyboard entry")

    wait_log("navigate:Login")
    wait_screen(.5)
    check_keyboard("open", "close")
    print("PASS the HTTP prompt and sign-in form do not reopen the keyboard")
    drive.tap("A", .45)  # Edit username
    check_keyboard("open", "close", "open")
    drive.tap("A", .45)  # Accept without Enter; highlight Password
    check_keyboard("open", "close", "open", "close")
    drive.tap("A", .45)  # Edit password
    drive.tap("B", .45)  # Cancel
    check_keyboard(*(["open", "close"] * 3))
    print("PASS A accepts and B cancels without leaving a keyboard open")
    drive.tap("B", .45)
    wait_log("back:ServerSetup")
    drive.tap("B", .35)
    drive.tap("A")
    rig.check_exited("Exit Sciopticon closes the app before sign-in")


if __name__ == "__main__":
    if not __debug__ or not os.environ.get("RIG_GAMESCOPE") or not os.environ.get("GAMESCOPE_WAYLAND_DISPLAY"):
        raise RuntimeError("Run via rig/test-gamescope.sh --overlay")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    if not os.environ.get("SCIOPTICON_RIG_BINARY"):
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
