#!/usr/bin/env python3
"""Switch native Matroska captions with a real Silo server and the bundled mpv."""
import os
import re
import subprocess
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, media, server, setup


def embedded_movie(root):
    media(root)
    movie = next((root / "movies").rglob("*.mp4"))
    movie.with_suffix(".en.srt").unlink()
    first, second = root / "italian.srt", root / "french.srt"
    for cue, text in [(first, "First caption"), (second, "Second caption")]:
        cue.write_text("".join(
            f"{i + 1}\n00:00:{i * 2:02},000 --> 00:00:{i * 2 + 2:02},000\n{text}\n\n"
            for i in range(29)
        ))
    # A positioned square outside the title-safe area and ordinary ASS
    # dialogue whose authored style puts it just below the picture center.
    sign = root / "sign.ass"
    sign.write_text(r"""[Script Info]
ScriptType: v4.00+
PlayResX: 640
PlayResY: 360
[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Edge,Arial,24,&H000000FF,&H00000000,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,7,0,0,0,1
Style: Spoken,Arial,24,&H000000FF,&H00000000,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,2,0,0,140,1
[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:00:58.00,Edge,,0,0,0,,{\pos(3,170)\p1}m 0 0 l 20 0 20 20 0 20
Dialogue: 0,0:00:00.00,0:00:58.00,Spoken,,0,0,0,,Hello
""")
    # The second subtitle has source stream index 4, container ID 5 and mpv sid 2.
    subprocess.run([
        "ffmpeg", "-v", "error", "-i", movie, "-i", first, "-i", second, "-i", sign, "-t", "240",
        "-map", "0:v", "-map", "0:a", "-map", "1:s", "-map", "0:a", "-map", "2:s", "-map", "3:s",
        # Keep simultaneous cues together even when the next subtitle is far away.
        "-c", "copy", "-max_interleave_delta", "0",
        "-metadata:s:s:0", "language=ita", "-metadata:s:s:1", "language=fra", "-metadata:s:s:2", "language=jpn",
        "-disposition:s:0", "0", "-disposition:s:1", "0", "-disposition:s:2", "0", movie.with_suffix(".mkv"),
    ], check=True)
    movie.unlink()


def exercise(base):
    headers = setup(base)
    movie, = [item["content_id"] for item in api(base, "catalog", headers=headers)["items"] if item["type"] == "movie"]
    version, = api(base, "catalog/items/" + movie, headers=headers)["versions"]
    api(base, f"markers/files/{version['file_id']}",
        {"intro": {"start_seconds": 0, "end_seconds": 44}}, headers, method="PUT")
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    start = len(read_log())
    drive.tap("X", .5)
    wait_log("player-started:", after=start)
    wait_log("video-state:PLAYING", after=start)
    wait_log("skip-prompt:intro:Asking", after=start)
    wait_screen(.5)
    actions("Back")
    dismissed = len(read_log())

    active = 0

    def choose(row, decoder):
        nonlocal active
        mark = len(read_log())
        actions("Up Down Select")
        wait_log("playback-menu:Subtitles:", after=mark)
        direction = "Down " if row > active else "Up "
        actions(direction * abs(row - active) + "Select")
        index = row - 1 if row else "null"
        switched = f"player-subtitle-switched:index={index}:decoder={decoder}:position_ms="
        log = wait_log(switched, after=mark)[mark:]
        assert "player-replan:" in log
        active = row
        return int(re.search(switched + r"(\d+)", log).group(1))

    choose(1, 1)
    wait_log("player-play:", after=start)
    wait_screen(3)
    rig.shot("first")
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    paused = len(read_log())
    position = choose(2, 2)

    def sign_color(name):
        wait_screen(.65)
        return subprocess.check_output(["convert", rig.shot(name), "-gravity", "West", "-crop", "8x8+12+0",
                                        "-scale", "1x1!", "-depth", "8", "rgb:-"])

    def red_sign(name):
        r, g, b = sign_color(name)
        return r > 190 and g < 65 and b < 65

    assert choose(3, 3) == position and red_sign("sign")
    # Moving the entire subtitle plane with sub-pos shifts dialogue, even
    # though the explicitly positioned sign above stays put.
    ink = rig.run(["convert", str(rig.shot("dialogue")), "-gravity", "Center", "-crop", "12%x10%+0+55",
                   "-fx", "r>.75&&g<.3&&b<.3?1:0", "-format", "%[fx:mean]", "info:"])
    assert float(ink.stdout) > .015, "The HUD moved the authored ASS dialogue"
    print("PASS the paused controls leave ordinary ASS dialogue at its authored vertical margin")
    mark = len(read_log())
    actions("Up")
    wait_log("playback-menu:Playback:", after=mark)
    # Only the dimmed gray test pattern should remain at the left edge.
    color = sign_color("menu")
    assert min(color) > 80 and max(color) - min(color) < 10, tuple(color)
    actions("Back")
    assert red_sign("menu-closed"), "The cue must return without seeking"
    print("PASS the playback menu hides the cue and closing it restores the same paused frame")
    assert choose(2, 2) == position and not red_sign("text")
    assert choose(3, 3) == position and red_sign("returned")
    assert choose(0, -1) == position and not red_sign("cleared")
    print("PASS the authored ASS sign returns at the left edge and clears on SubRip and Off")
    assert "player-play:" not in read_log()[paused:] and "video-state:PLAYING" not in read_log()[paused:]
    print("PASS paused subtitle change and Off keep the same position", position)
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=paused)
    wait_screen(2.5)
    rig.shot("off")
    assert choose(2, 2) > position
    wait_screen(3)
    rig.shot("second")
    log = read_log()[start:]
    assert log.count("player-started:") == log.count("video-engine:mpv") == 1
    assert log.count("player-replan:") == 7 and "player-seek:" not in log and "subtitle-artifact:" not in log
    print("PASS all three embedded tracks and Off use seven server decisions with one mpv start and no seek")
    assert "skip-prompt:intro:" not in read_log()[dismissed:]
    print("PASS switching captions does not bring back a dismissed intro")
    actions("Back")
    wait_log("back:Shell", after=start)
    rig.close_window()


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        rig.DATA = root / "app"
        embedded_movie(root / "media")
        with server(root / "media") as origin:
            try:
                exercise(origin)
            finally:
                rig.stop_app()
