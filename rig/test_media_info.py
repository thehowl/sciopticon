#!/usr/bin/env python3
"""Read live decoder and network measurements during playback and after pausing."""
import re

import test_linux_tv as rig
from test_buffering import run_movie, setup_movie
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start


def rate(root, label):
    frame = rig.shot("media-info-" + label)
    panel = root / "stats.png"
    rig.run(["convert", frame, "-gravity", "NorthEast", "-crop", "41%x78%+0+0",
             "+repage", "-resize", "200%", panel])
    text = rig.rendered_text(panel, threshold="48%")
    match = re.search(r"throughput\s+(\d+\.\d+)\s*mb/s", text)
    assert match, text
    return float(match[1])


def exercise(root, link):
    password = setup_movie(link.origin)
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    first = start()
    actions("Up " + "Down " * 5 + "Select")
    wait_log("playback-menu:Media info:", after=first)
    wait_log("video-state:PAUSED", after=first)
    mark = len(read_log())
    drive.tap("X", .35, hold=.85)
    wait_log("video-state:PLAYING", 3, after=mark)
    # The first few MB arrived at LAN speed. The slow tail drives down
    # the measured average without changing the encoded video bitrate.
    actions("Down " * 5)
    before = rate(root, "first")
    wait_screen(2.2)
    after = rate(root, "second")
    assert 0 < after < before, (before, after)
    assert "video-state:PAUSED" not in read_log()[mark:]
    print(f"PASS Media info updates during playback: {before} → {after} Mb/s")

    drive.tap("X", .5)
    wait_log("video-state:PAUSED", 3, after=mark)
    mark = len(read_log())
    actions("Back Back")
    assert "video-state:PLAYING" not in read_log()[mark:]
    print("PASS pausing in Media info overrides the menu's original resume intent")

    actions("Up " + "Down " * 5 + "Select")
    wait_log("playback-menu:Media info:", after=mark)
    drive.tap("X", .4)
    wait_log("video-state:PLAYING", 3, after=mark)
    mark = len(read_log())
    drive.tap("RB", .5)
    wait_log("playback-menu:Audio:", after=mark)
    wait_log("video-state:PAUSED", 3, after=mark)
    actions("Back")
    wait_log("video-state:PLAYING", 3, after=mark)
    log = read_log()[first:]
    assert log.count("player-started:") == 1 and "player-seek:" not in log and not link.changes
    print("PASS switching tabs pauses the movie and closing options resumes the same decoder")


if __name__ == "__main__":
    run_movie(exercise)
