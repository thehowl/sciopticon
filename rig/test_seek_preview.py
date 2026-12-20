#!/usr/bin/env python3
"""Verify the timeline, playhead and actual thumbnail pixels across two discs."""
import http.server
import json
import os
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, eventually, server
from test_titles import media, setup


class Previews(SlowLink):
    def do_GET(self):
        url = urlsplit(self.path)
        link = self.server
        if url.path.startswith("/tiles/"):
            assert not self.headers.get("Authorization") and not self.headers.get("X-Profile-Id")
            file = url.path.split("/")[-1]
            link.requests.append(file)
            body = link.tiles[file]
            mime = "image/jpeg"
        elif url.path.startswith("/api/v2/watch/"):
            if url.path.endswith("/trickplay"):
                file = parse_qs(url.query)["file_id"][0]
                data = dict(file_id=file, interval_ms=8000, thumbnail_width=160, thumbnail_height=90,
                            tile_columns=2, tile_rows=1, thumbnail_count=2, expires_at="2035-01-01T00:00:00Z",
                            sheets=[dict(index=0, url=f"http://127.0.0.1:{link.server_port}/tiles/{file}")])
            else:
                data = api(link.origin, self.path.split("/api/v2/", 1)[1], headers=link.headers)
                for version in data["versions"]:
                    version["trickplay_available"] = True
                    version["chapters"] = [dict(title="Opening", start_seconds=0, end_seconds=8),
                                           dict(title="Closing", start_seconds=8, end_seconds=16)]
            body = json.dumps(data).encode()
            mime = "application/json"
        else:
            return super().dispatch()
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def capture(name):
    # Normalize both Deck and TV captures to the 1280 × 720 layout.
    return subprocess.check_output(["convert", rig.shot(name), "-alpha", "off", "-gravity", "South",
                                    "-resize", "1280x720^", "-crop", "1280x720+0+0", "-depth", "8", "rgb:-"])


def track(rgb, x, y=612):
    pos = (y * 1280 + x) * 3
    return min(rgb[pos:pos + 3])


def check_card(rgb, color):
    def row(y):
        data = rgb[y * 3840:(y + 1) * 3840]
        return list(zip(data[::3], data[1::3], data[2::3]))

    # Only the playhead extends this far above the track.
    dot = [x for x, pixel in enumerate(row(607)) if min(pixel) > 225]
    tile = [x for x, pixel in enumerate(row(470)) if all(abs(a - b) < 10 for a, b in zip(pixel, color))]
    assert dot and len(tile) >= 210, (dot, len(tile), color)
    center = (tile[0] + tile[-1]) // 2
    head = (dot[0] + dot[-1]) // 2
    expected = max(164, min(head, 1116))
    assert abs(center - expected) < 4, (center, head, expected)
    ink = subprocess.check_output(["convert", "-size", "1280x720", "-depth", "8", "rgb:-", "-crop",
                                   f"94x24+{center - 47}+518", "+repage", "-colorspace", "Gray", "-resize", "300%",
                                   "-negate", "-bordercolor", "white", "-border", "15", "png:-"], input=rgb)
    clock = subprocess.check_output(["tesseract", "stdin", "stdout", "--psm", "7", "-c",
                                     "tessedit_char_whitelist=:0123456789"], input=ink).decode().strip()
    seconds = (head - 55) * 32 / 1170
    assert clock.startswith("0:") and abs(int(clock[2:]) - seconds) <= 1.05, (clock, seconds)
    print(f"PASS playhead {head}, thumbnail {center}, whole-film time {clock}")


def exercise(root, link):
    password, link.headers, movie, _ = setup(link.origin)
    libraries = api(link.origin, "user/libraries", headers=link.headers)["items"]
    library = next(lib["id"] for lib in libraries if lib["type"] == "movies")
    api(link.origin, "scan", dict(library_id=str(library)), link.headers)

    def files():
        return api(link.origin, "watch/" + movie, headers=link.headers)["versions"]

    eventually(lambda: [f.get("presentation_part_total") for f in files()] == [2, 2])
    ids = [str(f["file_id"]) for f in sorted(files(), key=lambda f: f["presentation_part_index"])]
    link.tiles = {file: subprocess.check_output(["convert", "-size", "160x90", "xc:" + a, "xc:" + b, "+append", "jpg:-"])
                  for file, (a, b) in zip(ids, [("red", "blue"), ("lime", "orange")])}
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    mark = start()
    session, _ = rig.wait_player(mark, "Film")
    drive.tap("X", .6)
    wait_log("video-state:PAUSED", after=mark)
    mpv = os.environ.get("SCIOPTICON_VIDEO_BACKEND") == "mpv"
    if mpv:
        assert "video-engine:mpv:" in read_log()
    frame = capture("first-buffer")
    actions("Up")
    wait_log("playback-menu:Playback:", after=mark)
    menu = capture("menu-buffer")
    actions("Back")
    for label, image, y in (("player", frame, 612), ("menu", menu, 622)):
        buffered, future = track(image, 555, y), track(image, 720, y)
        assert 80 <= future < 115 and buffered < 240, (label, buffered, future)
        assert (buffered > future + 20) == mpv, (label, buffered, future)
        print(f"PASS {label} buffer: first disc {buffered}, second disc {future}")

    mark = len(read_log())
    drive.raw_press("right", 1)
    try:
        wait_log("seek-thumbnail", 4, after=mark)
        wait_screen(.15)
        first = capture("first-tile")
        wait_log("seek-thumbnail", 7, after=len(read_log()))
        wait_screen(.3)
        second = capture("second-disc")
        wait_log("seek-limit:ms=32000", 5, after=mark)
        wait_screen(.25)
        last = capture("last-tile")
        actions("Back")
    finally:
        drive.raw_press("right", 0)
    assert link.requests == ids, link.requests
    wait_screen(.4)
    assert not any(event in read_log()[mark:] for event in ("player-seek", "player-started:", "video-state:PLAYING"))
    actions("Back")
    rig.check_stopped(session)
    print("PASS two thumbnail sheets, cancelled with no seek, resume or decoder restart")
    check_card(first, (255, 0, 0))
    check_card(second, (0, 255, 0))
    check_card(last, (255, 165, 0))
    assert track(first, 555) == track(frame, 555) and track(second, 1000) == track(frame, 1000)
    for boundary in (347, 640, 932):
        # A gap exposes the same video as just below it, even over a bright bar.
        assert abs(track(last, boundary) - track(last, boundary, 617)) < 10, boundary
        assert track(last, boundary + 5) > 220, boundary
    print("PASS chapter gaps at 8s, 16s (both a chapter and a disc boundary) and 24s")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=16)
        for i, path in enumerate(sorted((root / "media/movies").rglob("*.mp4")), 1):
            path.rename(path.with_name(f"Film (2024).CD{i}.mp4"))
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Previews) as link:
            link.origin, link.media, link.changes, link.requests = base, None, ["unthrottled"], []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
