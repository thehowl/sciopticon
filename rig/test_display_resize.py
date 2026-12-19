#!/usr/bin/env python3
"""Exercise live fullscreen mode changes on a private Xvfb display."""
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, media, server, setup

MPV = os.environ.get("SCIOPTICON_VIDEO_BACKEND") == "mpv"


def mode(name):
    rig.run(["xrandr", "--output", "screen", "--mode", name])


def bounds(title):
    result = rig.run(["xwininfo", "-name", title], check_code=False)
    return tuple(map(int, re.findall(r"(?:Absolute upper-left [XY]|Width|Height):\s+(-?\d+)", result.stdout)))


def resize(name, label, video=False):
    mode(name)
    return check_display(name, label, video)


def check_display(name, label, video=False):
    width, height = map(int, name.split("x"))
    assert f"screen connected {name}+" in rig.run(["xrandr"]).stdout, label
    windows = ["Sciopticon"]
    if video and MPV:
        windows.append("Sciopticon playback")
    deadline = time.monotonic() + 5
    for title in windows:
        while (rect := bounds(title)) != (0, 0, width, height):
            if time.monotonic() > deadline:
                raise AssertionError(f"{title} still at {rect} after switching to {name}")
            time.sleep(.1)
    wait_screen(.5)
    frame = rig.shot("resize-" + label)
    if video:
        # On the TV this colour bar is beyond the original Deck window.
        # The decoder can report PLAYING before the loading overlay clears.
        # Wait only for startup; every subsequent resize must show video immediately.
        while not rig.is_video_color(rig.pixel(frame, int(width * .78), height // 2)):
            if label != "start" or time.monotonic() >= deadline:
                raise AssertionError(f"No video at {label} ({name})")
            wait_screen(.1)
            frame = rig.shot("resize-" + label)
    print(f"PASS {label}: {name} covers the display with " + " and ".join(windows))
    return frame


def exercise():
    # Shrinking an open list must keep its last control visible and selected.
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 6 + "Select")
    wait_log("viewing-options")
    actions("Down " * 30)
    check_display("1280x800", "settings")
    frame = resize("1280x720", "settings-short")
    # Sample the left padding of the highlighted row, clear of text and rounded corners.
    strip = subprocess.check_output(["convert", frame, "-crop", "1x720+543+0", "-depth", "8", "gray:-"])
    assert sum(p > 200 for p in strip) >= 50, "Selected setting was clipped after resizing"
    mark = len(read_log())
    actions("Select Back")
    wait_log("back:Shell", after=mark)
    print("PASS the last playback setting stays visible and selected when the display shrinks")

    resize("1920x1080", "home")
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    actions("Select")
    wait_log("detail-actions:")
    mark = len(read_log())
    actions("Select")
    log = wait_log("player-started:", after=mark)
    assert "delivery=ORIGINAL_HTTP" in log[mark:], "Auto converted a playable 4K source"
    wait_log("video-state:PLAYING", after=mark)
    # Opening the mpv controls used to put the entire display back into the launch mode.
    check_display("1920x1080", "start", video=True)
    print("PASS 4K original plays directly on a smaller TV")
    resize("1280x800", "playing", video=True)
    resize("1920x1080", "playing-tv", video=True)
    drive.tap("X", .4)
    paused = wait_log("video-state:PAUSED", after=mark)
    position = int(re.search(r"video-state:PAUSED:position_ms=(\d+)", paused[mark:])[1])
    resize("1280x800", "paused", video=True)
    # Media info has a separate list above the playback timeline.
    actions("Up Down Down Down Down Down Down Select")
    wait_log("playback-menu:Media info:", after=mark)
    actions("Down " * 22)
    frame = resize("1280x720", "media-info")
    strip = subprocess.check_output(["convert", frame, "-crop", "1x534+786+82", "-depth", "8", "gray:-"])
    assert sum(p > 200 for p in strip) >= 38, "Selected media detail was clipped after resizing"
    actions("Back Back")
    print("PASS the last media detail stays visible when shrinking the paused player")
    check_display("1280x720", "same-width", video=True)
    resize("1920x1080", "paused-tv", video=True)
    assert "video-state:PLAYING" not in read_log()[len(paused):]
    drive.tap("X", .4)
    log = wait_log("video-state:PLAYING", after=len(paused))
    resumed = int(re.search(r"video-state:PLAYING:position_ms=(\d+)", log[len(paused):])[1])
    assert abs(resumed - position) < 1000, (position, resumed)
    assert log[mark:].count("player-started:") == 1 and "player-seek:" not in log[mark:]
    actions("Back")
    wait_log("back:Detail", after=mark)
    print("PASS one player, preserved pause and position, controller returns to detail")
    rig.close_window()
    assert "screen connected 1920x1080+" in rig.run(["xrandr"]).stdout
    print("PASS closing the app leaves the TV resolution intact")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    # Always launch a separate X server. Never set modes on the user's display.
    if len(sys.argv) == 1:
        if not os.environ.get("SCIOPTICON_RIG_BINARY"):
            rig.run([str(rig.DIR / "build-app.sh")], env=rig.rig_env())
        os.execvp("xvfb-run", ["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24 -noreset -nolisten tcp",
                               sys.executable, "-u", __file__, "--private"])
    if (sys.argv[1:] != ["--private"] or not os.environ.get("XAUTHORITY", "").endswith("/Xauthority")
            or "screen connected 1920x1080+" not in rig.run(["xrandr"]).stdout):
        raise RuntimeError("Run without arguments")
    rig.DISPLAY = os.environ["DISPLAY"]
    for name, timing in (("1280x800", "83.50 1280 1352 1480 1680 800 803 809 831"),
                         ("1280x720", "74.25 1280 1390 1430 1650 720 725 730 750")):
        rig.run(["xrandr", "--newmode", name, *timing.split()])
        rig.run(["xrandr", "--addmode", "screen", name])
    mode("1280x800")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        rig.DATA = Path(folder) / "app"
        root = Path(folder).resolve() / "media"
        media(root, size="3840x2160", segment_seconds=8)
        with server(root) as origin:
            compositor = subprocess.Popen(["xcompmgr", "-n"]) if MPV else None
            try:
                headers = setup(origin)
                movie, = (i for i in api(origin, "catalog", headers=headers)["items"] if i["type"] == "movie")
                source, = api(origin, "watch/" + movie["content_id"], headers=headers)["versions"]
                assert source["video_tracks"][0]["height"] == 2160
                exercise()
            finally:
                rig.stop_app()
                if compositor:
                    compositor.terminate()
                    compositor.wait()
