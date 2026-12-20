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


def gamepad(name="Microsoft X-Box 360 pad", vendor=0x045e, product=0x028e):
    stick = AbsInfo(0, -32768, 32767, 0, 0, 0)
    hat = AbsInfo(0, -1, 1, 0, 0, 0)
    return UInput({
        e.EV_KEY: [e.BTN_SOUTH, e.BTN_EAST, e.BTN_NORTH, e.BTN_WEST, e.BTN_TL, e.BTN_TR,
                   e.BTN_SELECT, e.BTN_START, e.BTN_MODE, e.BTN_THUMBL, e.BTN_THUMBR],
        e.EV_ABS: [(axis, stick) for axis in (e.ABS_X, e.ABS_Y, e.ABS_Z, e.ABS_RX, e.ABS_RY, e.ABS_RZ)]
                  + [(e.ABS_HAT0X, hat), (e.ABS_HAT0Y, hat)],
    }, name=name, vendor=vendor, product=product, version=1 if product == 0x11ff else 0x0114)


def exercise():
    # Reproduce Gamescope's Steam focus properties only on this private Xvfb.
    def focused_app(prop, value):
        subprocess.run(["xprop", "-display", rig.DISPLAY, "-root", "-f", prop, "32c", "-set", prop, str(value)],
                       check=True)

    os.environ["GAMESCOPE_WAYLAND_DISPLAY"] = "gamescope-fixture"
    focused_app("GAMESCOPE_FOCUSED_APP_GFX", 1234)
    focused_app("GAMESCOPE_FOCUSED_APP", 1234)
    drive.reset_pad()
    # SDL reads Steam's slot metadata when the exposed device is virtual.
    slots = rig.STATE / "virtual-gamepads"
    slots.write_text("[slot 0]\nVID=0x054c\nPID=0x09cc\ntype=ps4\nhandle=7\n"
                     "[slot 1]\nVID=0x28de\nPID=0x1205\ntype=standard\nhandle=8\n")
    os.environ["SDL_GAMECONTROLLER_ALLOW_STEAM_VIRTUAL_GAMEPAD"] = "1"
    os.environ["SteamVirtualGamepadInfo"] = str(slots.resolve())
    rig.start_app(rig.SCIOPTICON_URL[:-2])  # Finish the address with the keyboard.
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
    wait_log("prompts:xbox360")
    rig.shot("prompts-xbox360")
    mark = len(read_log())
    type_keys(0xff51, 0xff53)  # left, right
    wait_log("prompts:keyboard", after=mark)
    rig.shot("prompts-keyboard")
    for kind, name, vendor, product in [
        ("ps4", "Sony Interactive Entertainment Wireless Controller", 0x054c, 0x09cc),
        ("ps5", "Sony Interactive Entertainment DualSense Wireless Controller", 0x054c, 0x0ce6),
        ("steamdeck", "Steam Deck", 0x28de, 0x1205),
        ("switchpro", "Nintendo Switch Pro Controller", 0x057e, 0x2009),
        ("ps4", "Steam Virtual Gamepad 0", 0x28de, 0x11ff),
        ("steamdeck", "Steam Virtual Gamepad 1", 0x28de, 0x11ff),
    ]:
        mark = len(read_log())
        with gamepad(name, vendor, product) as pad:
            wait_log("opening gamepad SDL:", 5, after=mark)
            wait_screen(.25)
            for value in (30000, 0):
                pad.write(e.EV_ABS, e.ABS_X, value)
                pad.syn()
                wait_screen(.14)
            wait_log(f"prompts:{kind}", 3, after=mark)
            wait_screen(.3)
            rig.shot(f"prompts-{kind}" + ("-virtual" if product == 0x11ff else ""))
            mark = len(read_log())
            drive.action("Left", .25)
            wait_log("prompts:xbox360", after=mark)
            print(f"PASS {name}: {kind} glyphs follow input and switch back on the original pad")
        wait_log("disconnected gamepad SDL:", after=mark)
    drive.action("Left")
    drive.tap("A", .35)
    type_keys(ord("0"))
    drive.tap("B", .35)  # discard the edit
    drive.tap("A", .35)
    drive.tap("X")  # opening Steam's keyboard must not erase text
    # M and space are normally app shortcuts. In a field they must type.
    type_keys(ord("m"), ord(" "), 0xff08, 0xff08, *map(ord, rig.SCIOPTICON_URL[-2:]))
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
    mark = len(read_log())
    drive.action("Select")
    wait_log("http-approval-required", after=mark)
    drive.axis("rx", .9)
    wait_screen(.15)
    drive.axis("rx", 0)
    drive.action("Select")
    wait_log("server-connected:" + rig.SCIOPTICON_URL)
    print("PASS mixed text entry and right-stick navigation on the original pad")

    wait_log("sign-in-options:password=true")
    wait_screen(.55)
    drive.action("Down")
    drive.action("Select", .45)
    type_keys(*map(ord, "sampletext"))

    def field():
        # Compare only the start of this synthetic password, excluding the blinking cursor.
        return subprocess.check_output(["import", "-display", rig.DISPLAY, "-window", "root",
                                        "-crop", "64x32+310+148", "-depth", "8", "gray:-"])

    masked = field()

    def changed():
        return sum(abs(a - b) > 45 for a, b in zip(masked, field()))

    for interruption in (None, "overlay", "focus"):
        drive.raw_press("Y", 1)
        try:
            wait_screen(.45)
            assert changed() > 50
            if interruption == "overlay":
                focused_app("GAMESCOPE_FOCUSED_APP", 769)
                wait_screen(.35)
                assert changed() < 15
                focused_app("GAMESCOPE_FOCUSED_APP", 1234)
                wait_screen(.35)
                assert changed() < 15
            elif interruption == "focus":
                focus(x.XDefaultRootWindow(display))
                assert changed() < 15
                focus(window)
                assert changed() < 15
        finally:
            drive.raw_press("Y", 0)
        wait_screen(.45)
        assert changed() < 15
    assert "sampletext" not in read_log()
    x.XCloseDisplay(display)
    print("PASS password reveal ends on release, Steam overlay or focus loss without submitting or logging the value")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    # Never inject keys into the desktop or a shared rig display.
    if len(sys.argv) == 1:
        if not os.environ.get("SCIOPTICON_RIG_BINARY"):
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
