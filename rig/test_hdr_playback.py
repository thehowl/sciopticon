#!/usr/bin/env python3
"""Verify that bundled GPU mpv can present HDR originals on an SDR output."""
import os
import subprocess
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_buffering import setup_movie
from test_device_login import actions
from test_linux_tv import read_log, wait_log
from test_playback_control import login, start
from test_server_features import server


def exercise(root, base, transfer):
    login(root / "app", base, setup_movie(base))
    mark = start()
    log = read_log()[mark:]
    assert "mpv-source:bundle" in log and "delivery=ORIGINAL_HTTP" in log
    expected = "hdr10" if transfer == "smpte2084" else "hlg"
    assert f"tone-map:mpv:{expected}" in log and "video-fallback" not in log
    frame = rig.shot("hdr-" + transfer)
    # The gray bar in this tagged sample is ~192 without conversion and
    # clips near white with a hard cutoff. Check the mapped midtone and color.
    gray = rig.pixel(frame, 90, 400)
    assert 200 < min(gray) <= max(gray) < 247, gray
    assert rig.is_video_color(rig.pixel(frame, 1000, 400))
    actions("Back")
    wait_log("back:Shell", after=mark)
    print(f"PASS {transfer} original mapped to SDR by bundled mpv: gray={gray}")


if __name__ == "__main__":
    if not __debug__ or not os.environ.get("RIG_GAMESCOPE") or not os.environ.get("SCIOPTICON_RIG_BINARY"):
        raise RuntimeError("Run on the headless 1280x800 Gamescope rig with the packaged player and assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    for transfer in ("smpte2084", "arib-std-b67"):
        with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
            root = Path(folder).resolve()
            movies = root / "media" / "movies"
            movies.mkdir(parents=True)
            # Use a container whose tags survive Silo's probe. Older scanners
            # can report this PQ sample as SDR in Matroska.
            ext = "mp4" if transfer == "smpte2084" else "mkv"
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "smptebars=size=1280x720:rate=24:duration=12",
                            "-f", "lavfi", "-i", "sine=frequency=250:duration=12", "-filter_threads", "1",
                            "-c:a", "aac", "-c:v", "libx265", "-threads", "2", "-preset", "ultrafast", "-pix_fmt", "yuv420p10le",
                            "-x265-params", f"pools=1:frame-threads=1:log-level=error:colorprim=bt2020:transfer={transfer}:colormatrix=bt2020nc",
                            "-color_primaries", "bt2020", "-color_trc", transfer, "-colorspace", "bt2020nc",
                            movies / f"Video (2024).{ext}"], check=True)
            with server(root / "media") as base:
                try:
                    exercise(root, base, transfer)
                finally:
                    rig.stop_app()
