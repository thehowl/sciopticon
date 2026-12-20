#!/usr/bin/env python3
"""Use a synthetic box set with real Silo movies, profile actions and playback."""
import http.server
import json
import os
import secrets
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_detail_actions import move_and_select
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, eventually, server
from test_titles import media


class BoxSets(SlowLink):
    def do_GET(self):
        link = self.server
        url = urlsplit(self.path)
        path = url.path
        if path == "/backdrop":
            assert not self.headers.get("Authorization") and not self.headers.get("X-Profile-Id")
            data = link.art
        elif path == "/api/v2/user/libraries":
            data = dict(items=[dict(link.library, box_sets_enabled=True)])
        elif path.startswith("/api/v2/catalog/box-sets") or path.endswith("/box-set"):
            assert self.headers["X-Profile-Id"] == link.headers["X-Profile-Id"]
            query = parse_qs(url.query)
            info = dict(id="71", title="Coastal Journeys", library_id=link.library["id"],
                        overview="Two voyages to the edge of the sea.", first_year=2024, last_year=2025,
                        movie_count=2, played_count=0, backdrop_url=f"http://127.0.0.1:{link.server_port}/backdrop")
            if path.endswith("/box-sets"):
                assert query["q"] == ["coastal"]
                data = dict(items=[info])
            else:
                assert query["library_id"] == [link.library["id"]]
                if link.status != 200:
                    return self.send_error(link.status)
                items = movies(link)
                items[1].update(position_seconds=40, duration_seconds=90)
                if link.reverse:
                    items.reverse()
                count = sum(item["user_state"]["played"] for item in items)
                data = dict(info, items=items, played_count=count)
                if path.endswith("/box-set"):
                    if link.gate:
                        link.started.set()
                        assert link.gate.wait(8)
                    data = dict(box_set=data)
                else:
                    assert path.endswith("/box-sets/71")
                    link.reads += 1
        else:
            return super().dispatch()
        image = isinstance(data, bytes)
        body = data if image else json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "image/png" if image else "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.server.refuse and "/watched/" in self.path:
            self.rfile.read(int(self.headers.get("Content-Length", 0)))
            self.server.refused.set()
            return self.send_error(503)
        return super().dispatch()


def movies(link):
    rows = api(link.origin, "catalog", headers=link.headers)["items"]
    return sorted(rows, key=lambda movie: movie["title"])


def exercise(root, link):
    password = secrets.token_hex(8)
    owner = api(link.origin, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    link.headers = {"Authorization": "Bearer " + owner["access_token"]}
    api(link.origin, "profiles", dict(name="Test"), link.headers)
    link.headers["X-Profile-Id"] = api(link.origin, "profiles", headers=link.headers)["items"][0]["id"]
    api(link.origin, "libraries", dict(name="Movies", type="movies", paths=["/mnt/media/movies"]), link.headers)
    eventually(lambda: len(movies(link)) == 2)
    link.library, = api(link.origin, "user/libraries", headers=link.headers)["items"]
    film, sequel = [item["content_id"] for item in movies(link)]
    link.reads = 0
    link.reverse = link.refuse = False
    link.status = 200
    link.gate = None
    link.refused = threading.Event()
    link.art = subprocess.check_output(["convert", "-size", "320x180", "gradient:orange-navy", "png:-"])
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    drive.tap("LB", .4)
    drive.tap("LB", .4)
    wait_log("tab:Search")
    actions("Select")
    rig.enter_text("coastal")
    wait_log("search-results:1:")
    wait_screen(.5)
    actions("Select")
    loaded = "shelf-loaded:Coastal Journeys:count=2"
    wait_log(loaded)
    wait_screen(.5)
    first = rig.shot("box-set")
    actions("Down")

    def options(hold=False):
        mark = len(read_log())
        if hold:
            drive.tap("A", .35, hold=.75)
        else:
            drive.tap("Y", .4)
        wait_log("card-actions:movie", 4, after=mark)
        assert "open-detail:" not in read_log()[mark:]

    options()
    width, height = map(int, rig.run(["identify", "-format", "%w %h", str(first)]).stdout.split())
    pixel = rig.pixel(first, int(.96 * width), int(.225 * height))
    assert rig.is_video_color(pixel), pixel
    actions("Down Select")
    eventually(lambda: movies(link)[0]["user_state"]["is_favorite"])
    options(hold=True)
    actions("Select")
    eventually(lambda: movies(link)[0]["user_state"]["in_watchlist"])
    print("PASS box-set backdrop and movie actions for Favorites and Watchlist")

    options()
    link.refuse = True
    actions("Down Down Select Down Select")
    assert link.refused.wait(4)
    wait_screen(.4)
    assert "confirm the change" in rendered_text(rig.shot("box-refused"), threshold="38%")
    actions("Back Back")
    assert not movies(link)[0]["user_state"]["played"]
    text = rendered_text(rig.shot("box-unchanged"), threshold="48%")
    assert "play film" in text and "of 2 watched" not in text, text
    print("PASS refused watched change leaves the first movie ready to play")

    link.refuse = False
    options()
    actions("Down Down Select Down Select")
    eventually(lambda: movies(link)[0]["user_state"]["played"])
    wait_screen(.4)
    text = rendered_text(rig.shot("box-continue"), threshold="48%")
    assert "continue sequel" in text and "1of2watched" in text.replace(" ", ""), text
    assert link.reads == 1
    mark = len(read_log())
    actions("Up Select")
    wait_log(f"open-player:{sequel}", after=mark)
    session, start = rig.wait_player(mark, "Sequel")
    assert start == 33_000, start  # The default resume rewind is seven seconds.
    wait_log("video-state:PLAYING", after=mark)
    actions("Back")
    rig.check_stopped(session)
    assert all(ok for ok, _, _ in rig.TESTS)
    wait_log(loaded, after=mark)
    print("PASS watched count and next movie change immediately, and playback resumes the sequel")

    actions("Down Right")
    options()
    actions("Down Down Select Down Select")
    eventually(lambda: movies(link)[1]["user_state"]["played"])
    text = rendered_text(rig.shot("box-complete"), threshold="48%")
    assert "play film" in text and "2of2watched" in text.replace(" ", ""), text
    options()
    actions("Down Down Select Down Select")
    eventually(lambda: not movies(link)[1]["user_state"]["played"])
    actions("Up")
    print("PASS finishing the set offers the first movie again")

    mark = len(read_log())
    move_and_select("down")
    wait_log(f"open-detail:{film}", after=mark)
    wait_log("detail-actions:", after=mark)
    wait_log("movie-box-set:count=2", after=mark)
    actions("Down")
    wait_screen(.4)
    text = rendered_text(rig.shot("movie-box-set"), threshold="48%")
    assert "coastal journeys" in text and "explore all" in text, text
    mark = len(read_log())
    actions("Select")
    assert "open-detail:" not in read_log()[mark:] and "open-player:" not in read_log()[mark:]
    move_and_select("right")
    wait_log(f"open-detail:{sequel}", after=mark)
    wait_log("movie-box-set:count=2", after=mark)
    print("PASS the movie page marks the current film and opens a neighbor in the same library")

    link.reverse = True
    mark = len(read_log())
    actions("Back")
    wait_log("movie-box-set:count=2", after=mark)
    rig.shot("movie-box-return")
    actions("Select")
    wait_log(f"open-detail:{sequel}", after=mark)
    wait_log("detail-actions:", after=mark)
    mark = len(read_log())
    actions("Back")
    wait_log("movie-box-set:count=2", after=mark)
    actions("Right Right Select")
    wait_log(loaded, after=mark)
    mark = len(read_log())
    actions("Back")
    wait_log("movie-box-set:count=2", after=mark)
    actions("Select")
    wait_log(loaded, after=mark)
    print("PASS the movie page restores both a reordered neighbor and Explore all")
    link.started, link.gate = threading.Event(), threading.Event()
    mark = len(read_log())
    actions("Back")
    wait_log("detail-actions:", after=mark)
    assert link.started.wait(4)
    actions("Right")
    link.gate.set()
    wait_log("movie-box-set:count=2", after=mark)
    drive.tap("Y", .4)
    wait_log("title-options:movie", after=mark)
    actions("Back Back")
    wait_log(loaded, after=mark)
    print("PASS a late movie row leaves newer navigation on the title actions")
    options()
    actions("Down Down Select Down Select")
    eventually(lambda: not movies(link)[0]["user_state"]["played"])
    assert not movies(link)[1]["user_state"]["played"]
    print("PASS returning from detail after a reorder keeps actions on the same movie")
    actions("Back")
    link.status = 503
    actions("Select")
    wait_screen(.5)
    assert "retry" in rendered_text(rig.shot("box-retry"), threshold="48%")
    link.status = 200
    mark = len(read_log())
    actions("Select")
    wait_log(loaded, after=mark)
    actions("Back")
    link.status = 404
    actions("Select")
    wait_screen(.5)
    assert "box set unavailable" in rendered_text(rig.shot("box-unavailable"), threshold="48%")
    mark = len(read_log())
    actions("Select Down Select")
    assert "open-player:" not in read_log()[mark:] and "open-detail:" not in read_log()[mark:]
    print("PASS transient failures retry and an unavailable box set drops its old movies and play target")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        movies_path = root / "media/movies"
        next(movies_path.rglob("*.720p.mp4")).rename(movies_path / "Sequel (2025).mp4")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), BoxSets) as link:
            link.origin, link.media, link.changes = base, None, ["unthrottled"]
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
