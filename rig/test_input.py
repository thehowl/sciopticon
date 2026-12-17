#!/usr/bin/env python3
"""Check keyboard input, focus and SDL hotplug on a private Xvfb."""
import ctypes as c
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

from evdev import AbsInfo, UInput, ecodes as e

import test_linux_tv as rig
from test_linux_tv import drive, read_log, wait_log, wait_screen


def gamepad():
    stick = AbsInfo(0, -32768, 32767, 0, 0, 0)
    hat = AbsInfo(0, -1, 1, 0, 0, 0)
    return UInput({
        e.EV_KEY: [e.BTN_SOUTH, e.BTN_EAST, e.BTN_NORTH, e.BTN_WEST, e.BTN_TL, e.BTN_TR,
                   e.BTN_SELECT, e.BTN_START, e.BTN_MODE, e.BTN_THUMBL, e.BTN_THUMBR],
        e.EV_ABS: [(axis, stick) for axis in (e.ABS_X, e.ABS_Y, e.ABS_Z, e.ABS_RX, e.ABS_RY, e.ABS_RZ)]
                  + [(e.ABS_HAT0X, hat), (e.ABS_HAT0Y, hat)],
    }, name="Microsoft X-Box 360 pad", vendor=0x045e, product=0x028e, version=0x0114)


def exercise():
    # Reproduce Gamescope's Steam focus properties only on this private Xvfb.
    def focused_app(prop, value):
        subprocess.run(["xprop", "-display", rig.DISPLAY, "-root", "-f", prop, "32c", "-set", prop, str(value)],
                       check=True)

    os.environ["GAMESCOPE_WAYLAND_DISPLAY"] = "gamescope-fixture"
    focused_app("GAMESCOPE_FOCUSED_APP_GFX", 1234)
    focused_app("GAMESCOPE_FOCUSED_APP", 1234)
    drive.reset_pad()
    rig.start_app("http://127.0.0.1:80")
    wait_log("opening gamepad SDL:")
    wait_screen(1.6)
    windows = subprocess.check_output(["xwininfo", "-display", rig.DISPLAY, "-root", "-tree"], text=True)
    window = int(re.search(r'(0x[0-9a-f]+) "FocusProxy":', windows)[1], 16)
    x = c.CDLL("libX11.so.6")
    test = c.CDLL("libXtst.so.6")
    x.XOpenDisplay.restype = c.c_void_p
    display = c.c_void_p(x.XOpenDisplay(rig.DISPLAY.encode()))
    assert display.value

    def focus(target):
        x.XSetInputFocus(display, target, 1, 0)
        x.XSync(display, 0)
        wait_screen(.35)

    def type_keys(*symbols):
        for symbol in symbols:
            code = x.XKeysymToKeycode(display, symbol)
            assert code
            for value in (1, 0):
                test.XTestFakeKeyEvent(display, code, value, 0)
        x.XSync(display, 0)
        wait_screen(.5)

    focus(window)
    drive.action("Left")
    drive.tap("A", .35)
    type_keys(ord("0"))
    drive.tap("B", .35)  # discard the edit
    drive.tap("A", .35)
    drive.tap("X")  # opening Steam's keyboard must not erase text
    # M and space are normally app shortcuts. In a field they must type.
    type_keys(ord("m"), ord(" "), 0xff08, 0xff08, ord("9"), ord("1"))
    drive.tap("A", .35)  # accept without Enter
    focus(x.XDefaultRootWindow(display))
    wait_log("input-foreground:false")
    drive.tap("A", .35)
    assert "http-approval-required" not in read_log()
    mark = len(read_log())
    focus(window)
    wait_log("input-foreground:true", after=mark)
    print("PASS background input ignored")

    focused_app("GAMESCOPE_FOCUSED_APP", 769)
    drive.tap("A", .35)
    assert "http-approval-required" not in read_log()
    focused_app("GAMESCOPE_FOCUSED_APP", 1234)
    print("PASS Gamescope overlay input suppressed while the game window stays active")

    for action, expected in [("connect", "http-approval-required"), ("cancel", "http-declined")]:
        mark = len(read_log())
        with gamepad() as pad:
            wait_log("opening gamepad SDL:", after=mark)
            wait_screen(.3)
            for value in (1, 0):
                pad.write(e.EV_KEY, e.BTN_SOUTH, value)
                pad.syn()
                wait_screen(.1)
            wait_log(expected, after=mark)
        wait_log("disconnected gamepad SDL:", after=mark)
        print(f"PASS {action} with hot-plugged controller")
    x.XCloseDisplay(display)
    mark = len(read_log())
    drive.action("Select")
    wait_log("http-approval-required", after=mark)
    drive.axis("rx", .9)
    wait_screen(.15)
    drive.axis("rx", 0)
    drive.action("Select")
    wait_log("server-connected:http://127.0.0.1:8091")
    print("PASS mixed text entry and right-stick navigation on the original pad")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    # Never inject keys into the desktop or a shared rig display.
    if len(sys.argv) == 1:
        if not os.environ.get("SILO_RIG_BINARY"):
            rig.run([str(rig.DIR / "build-app.sh")], env=rig.rig_env())
        os.execvp("xvfb-run", ["xvfb-run", "-a", "-s", "-screen 0 1280x800x24 -noreset -nolisten tcp",
                               sys.executable, __file__, "--private"])
    if sys.argv[1:] != ["--private"] or not os.environ.get("XAUTHORITY", "").endswith("/Xauthority"):
        raise RuntimeError("Run without arguments")
    rig.DISPLAY = os.environ["DISPLAY"]
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as data, rig.private_keyring() as bus:
        rig.DATA = Path(data)
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = bus
        try:
            exercise()
        finally:
            rig.stop_app()
