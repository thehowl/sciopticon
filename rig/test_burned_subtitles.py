#!/usr/bin/env python3
"""Verify controls for subtitles composited into the video by Silo."""
import os
import re
import struct
import subprocess
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, server
from test_titles import media, setup


def bitmap_movies(root):
    media(root)
    # FFmpeg can encode VobSub from a bitmap track. Generate a white rectangle
    # in PGS, repeating every two seconds on the 90 kHz subtitle clock.
    cue = root / "square.sup"
    pixels = (b"\x01" * 48 + b"\x00\x00") * 32
    palette = bytes([0, 0, 0, 16, 128, 128, 0, 1, 235, 128, 128, 255])
    image = struct.pack(">HBB", 0, 0, 0xc0) + (len(pixels) + 4).to_bytes(3, "big") + struct.pack(">HH", 48, 32) + pixels
    window = struct.pack(">BBHHHH", 1, 0, 296, 164, 48, 32)
    with cue.open("wb") as stream:
        def segment(at, kind, payload=b""):
            stream.write(struct.pack(">2sIIBH", b"PG", at, 0, kind, len(payload)) + payload)

        for i in range(46):
            t = i * 180000
            segment(t, 22, struct.pack(">HHBHBBBBHBBHH", 640, 360, 0x20, 2 * i, 0x80, 0, 0, 1, 0, 0, 0, 296, 164))
            segment(t, 23, window)
            segment(t, 20, palette)
            segment(t, 21, image)
            segment(t, 128)
            segment(t + 179910, 22, struct.pack(">HHBHBBBB", 640, 360, 0x20, 2 * i + 1, 0, 0, 0, 0))
            segment(t + 179910, 128)
    for path in (root / "movies").rglob("*.mp4"):
        subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-fix_sub_duration", "-canvas_size", "640x360", "-i", cue,
                        "-map", "0:v", "-map", "0:a", "-map", "1:s", "-c", "copy", "-c:s", "dvdsub", "-t", "90",
                        "-metadata:s:s:0", "language=ita", "-disposition:s:0", "0", path.with_suffix(".mkv")], check=True)
        path.unlink()


def check_phone(session):
    from remote import phone
    mark = len(read_log())
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")
        state = receive()
        assert state["sessionId"] == session and not state["isPlaying"] and state["selectedSubtitleTrackId"] == 0
        assert not state["supportsSubtitleDelay"] and not state["supportsSubtitlePosition"]
        assert state.get("subtitlePosition") is None
        send("control", name="set_subtitle_position", value="top")
        assert receive("error", skip_state=True)["code"] == "command_failed"
        send("control", name="set_subtitle_sync_ms", milliseconds=500)
        assert receive("error", skip_state=True)["code"] == "command_failed"
    print("PASS the phone sees the selected track and cannot change its position or timing")


def exercise(root, base):
    password, headers, _, _ = setup(base)
    library = next(i["id"] for i in api(base, "user/libraries", headers=headers)["items"] if i["type"] == "movies")
    api(base, f"library-playback-prefs/{library}", dict(subtitle_mode="off"), headers, method="PATCH")
    login(root / "app", base, password)
    mark = start()
    session, _ = rig.wait_player(mark, "Film")
    drive.tap("X", .5)
    paused = wait_log("video-state:PAUSED", after=mark)[mark:]
    position = re.search(r"video-state:PAUSED:position_ms=(\d+)", paused)[1]
    changed = len(read_log())
    actions("Up Down Select Down Select")
    wait_log("player-started:", 26, after=changed)
    log = wait_log("video-state:PAUSED", after=changed)[changed:]
    assert "subtitle=0" in log and "delivery=SERVER_TRANSCODE_HLS" in log
    assert f":start_ms={position}:" in log, log
    print("PASS Silo chose HLS video with the selected VobSub caption")
    if os.environ.get("SCIOPTICON_RIG_REMOTE") == "1":
        check_phone(session)

    def menu(name, burned):
        mark = len(read_log())
        actions("Up Down Select")
        wait_log("playback-menu:Subtitles:", after=mark)
        wait_screen(.5)
        frame = rig.shot(name)
        # The white tile covers the yellow bar on the 720p source, or
        # the green one on the 360p source. Both are clear of the menu.
        width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
        picture = min(height, round(width * 9 / 16))
        samples = [rig.pixel(frame, width // 2 - round(picture * 4 / 9), height // 2 - picture // 4),
                   rig.pixel(frame, width // 2, height // 2)]
        if burned:
            assert any(min(rgb) > 100 and max(rgb) - min(rgb) < 20 for rgb in samples), samples
        else:
            assert all(max(rgb) - min(rgb) > 80 for rgb in samples), samples
        print(f"PASS {name} at {position} ms: caption samples {samples}")
        return " ".join(rig.rendered_text(frame, threshold="43%").split())

    shown = menu("burned", True)
    assert "burned" in shown and "timing" in shown and "appearance" in shown, shown
    assert "subtitle appearance" not in shown and "reset timing" not in shown, shown
    print("PASS the menu explains why timing and appearance are fixed")
    mark = len(read_log())
    actions("Up Select")
    wait_log("player-started:", 22, after=mark)
    log = wait_log("video-state:PAUSED", after=mark)[mark:]
    assert "subtitle=null" in log and "delivery=ORIGINAL_HTTP" in log
    assert f":start_ms={position}:" in log and "video-state:PLAYING" not in read_log()[changed:], log
    shown = menu("off", False)
    assert "burned" not in shown and "subtitle appearance" in shown, shown
    actions("Back Back Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS Off restores the paused original and the appearance editor")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        bitmap_movies(root / "media")
        with server(root / "media") as origin:
            try:
                exercise(root, origin)
            finally:
                rig.stop_app()
