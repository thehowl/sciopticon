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
    # The second subtitle has source stream index 4, container ID 5 and mpv sid 2.
    subprocess.run([
        "ffmpeg", "-v", "error", "-i", movie, "-i", first, "-i", second, "-t", "240",
        "-map", "0:v", "-map", "0:a", "-map", "1:s", "-map", "0:a", "-map", "2:s", "-c", "copy",
        "-metadata:s:s:0", "language=ita", "-metadata:s:s:1", "language=fra",
        "-disposition:s:0", "0", "-disposition:s:1", "0", movie.with_suffix(".mkv"),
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

    def choose(row, decoder):
        mark = len(read_log())
        actions("Up Down Select")
        wait_log("playback-menu:Subtitles:", after=mark)
        actions("Down " * row + "Select")
        index = row - 1 if row else "null"
        switched = f"player-subtitle-switched:index={index}:decoder={decoder}:position_ms="
        log = wait_log(switched, after=mark)[mark:]
        assert "player-replan:" in log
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
    assert choose(0, -1) == position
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
    assert log.count("player-replan:") == 4 and "player-seek:" not in log and "subtitle-artifact:" not in log
    print("PASS two embedded languages and Off use four server decisions with one mpv start and no seek")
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
