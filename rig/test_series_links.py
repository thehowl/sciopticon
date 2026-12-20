#!/usr/bin/env python3
"""Open sparse Home cards for seasons, Specials and an episode in a real library."""
import http.server
import json
import os
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_accounts import connect, fill
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import media, setup


class SeriesLinks(SlowLink):
    def do_GET(self):
        link = self.server
        url = urlsplit(self.path)
        path, query = url.path, parse_qs(url.query)
        if path.endswith("/home/sections"):
            data = dict(sections=[dict(id="recent", section_type="recently_added", title="Recently added",
                                       library_id=link.library, items=link.cards)])
        elif path.endswith("/catalog/items/" + link.series):
            link.parents.append(query.get("library_id"))
            if link.gate:
                link.started.set()
                assert link.gate.wait(8)
            if link.refuse:
                return self.send_error(404)
            data = link.parent
        elif path.endswith("/catalog/items/" + link.episode):
            # The episode ID still identifies the row without an episode number.
            data = dict(link.child, episode_number=None)
        elif path.endswith("/catalog/items/" + link.special["content_id"]):
            data = dict(link.special, type="SEASON", series_id=f" {link.series} ")
        else:
            if "/watch/" in path:
                link.watched.append((path.split("/")[-1], query.get("library_id")))
            if "/catalog/series/" in path or path.endswith("/episodes"):
                assert query.get("library_id") == [link.library], self.path
                if path.endswith("/seasons/2/episodes") and link.next_gate:
                    assert link.next_gate.wait(15)
                if path.endswith(f"/items/{link.season}/episodes"):
                    link.season_reads += 1
                    if link.deny_episodes:
                        return self.send_error(503)
            return super().dispatch()
        assert self.headers["X-Profile-Id"] == link.profile
        body = json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass  # The viewer can leave before the parent lookup finishes.


def exercise(root, link):
    password, headers, _, link.series = setup(link.origin)
    link.profile = headers["X-Profile-Id"]
    libraries = api(link.origin, "user/libraries", headers=headers)["items"]
    link.library = next(lib["id"] for lib in libraries if lib["type"] == "series")

    def catalog(path):
        return api(link.origin, "catalog/" + path, headers=headers)

    seasons = f"series/{link.series}/seasons"
    ids = {s["season_number"]: s["content_id"] for s in catalog(seasons)["items"]}
    link.season = ids[2]
    link.special = catalog("items/" + ids[0])
    special = catalog(seasons + "/0/episodes")["items"][0]["content_id"]
    second = catalog(seasons + "/2/episodes")["items"][0]["content_id"]
    link.episode = catalog(seasons + "/1/episodes")["items"][1]["content_id"]
    child = link.child = catalog("items/" + link.episode)
    parent = link.parent = catalog("items/" + link.series)
    link.cards = [dict(content_id=link.season, type="season", title="Season 2"),
                  dict(content_id=link.episode, type="episode", title="Episode 2"),
                  dict(content_id=ids[0], type="season", title="Specials"),
                  dict(content_id=second, type="episode", title="Episode 1", series_title="Series",
                       series_id=link.series, season_number=2, episode_number=1)]
    link.parents, link.watched = [], []
    link.refuse, link.gate, link.next_gate = False, None, None
    link.season_reads, link.deny_episodes = 0, False

    def home():
        mark = len(read_log())
        actions("Back")
        wait_log("back:Shell", 5, after=mark)
        wait_screen(.55)

    def play(label, code, target, shortcut=False):
        mark = len(read_log())
        drive.tap("X" if shortcut else "A", .5)
        session, _ = rig.wait_player(mark, "Series", code)
        assert link.watched[-1] == (target, [link.library]), link.watched
        wait_log("video-state:PLAYING", after=mark)
        if code == "S00E01":
            wait_log("next-ready:season=1:episode=1", after=mark)
        rig.check_video(label)
        mark = len(read_log())
        actions("Back")
        rig.check_stopped(session)
        return mark

    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:rows=1:items=4")
    wait_screen(.65)
    mark = len(read_log())
    actions("Select")
    wait_log("seasons-loaded:count=3:initial=2", 6, after=mark)
    wait_log("episodes-loaded:season=2:count=1", after=mark)
    assert "episode-focus:" not in read_log()[mark:]
    assert link.parents.count([link.library]) == 1, link.parents
    rig.shot("season-two")
    mark = play("from-season", "S02E01", second)
    wait_log("episode-focus:season=2:episode=1:", after=mark)
    home()
    print("PASS a season opens the series on that season, plays its own episode and returns directly to Home")
    mark = play("shortcut", "S02E01", second, shortcut=True)
    wait_log("back:Shell", after=mark)
    wait_screen(.5)
    assert link.season_reads == 1, link.season_reads
    print("PASS the season shortcut resolves an episode within the same library")

    link.refuse = link.deny_episodes = True
    mark = len(read_log())
    actions("Select")
    wait_log("detail-loaded:type=season:", after=mark)
    wait_log("detail-actions:", after=mark)
    assert link.season_reads == 2
    link.deny_episodes = False
    mark = len(read_log())
    actions("Select")
    wait_log("episodes-loaded:season=2:count=1", after=mark)
    rig.shot("standalone-season")
    mark = play("season-retry", "S02E01", second)
    wait_log("episode-focus:season=2:episode=1:", after=mark)
    home()
    link.refuse = False
    print("PASS an unavailable parent keeps the season browsable, including retry and playback")

    mark = len(read_log())
    actions("Right Select")
    wait_log("episode-focus:season=1:episode=2:", 6, after=mark)
    rig.shot("episode-two")
    mark = play("from-episode", "S01E02", link.episode)
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    home()
    print("PASS an episode link with no episode number focuses and plays the matching content ID")

    for wrong in (dict(parent, content_id="other"), dict(parent, type="movie"), None):
        link.refuse = wrong is None
        link.parent = wrong
        mark = len(read_log())
        actions("Select")
        wait_log("detail-loaded:type=episode:", 6, after=mark)
        wait_log("detail-actions:", after=mark)
        assert "seasons-loaded:" not in read_log()[mark:]
        if link.refuse:
            mark = play("standalone", "S01E02", link.episode)
            wait_log("detail-loaded:type=episode:", after=mark)
        home()
    print("PASS a mismatched, non-series or unavailable parent leaves the standalone episode playable")

    link.parent, link.refuse = parent, False
    reads = len(link.parents)
    for incomplete in (dict(series_id=link.episode), dict(series_id=" "), dict(season_number=None)):
        link.child = dict(child, **incomplete)
        mark = len(read_log())
        actions("Select")
        wait_log("detail-loaded:type=episode:", after=mark)
        home()
    assert len(link.parents) == reads
    print("PASS a missing or self-referential hierarchy stays on the episode without another lookup")
    link.child = child

    mark = len(read_log())
    actions("Right Select")
    wait_log("seasons-loaded:count=3:initial=0", 6, after=mark)
    wait_log("episodes-loaded:season=0:count=1", after=mark)
    rig.shot("specials")
    mark = play("special", "S00E01", special)
    wait_log("episode-focus:season=0:episode=1:", after=mark)
    home()
    print("PASS Specials opens and plays season zero with a padded series ID")

    # A fully linked card takes the fast path straight to its parent.
    link.parent = dict(parent, type="movie")
    reads = len(link.parents)
    mark = len(read_log())
    actions("Right Select")
    wait_log("detail-loaded:type=episode:", 6, after=mark)
    assert len(link.parents) == reads + 1 and "detail-loaded:type=movie:" not in read_log()[mark:]
    home()
    link.parent = parent
    print("PASS an episode with full coordinates falls back without showing or retrying the wrong parent")

    link.started, link.gate = threading.Event(), threading.Event()
    mark = len(read_log())
    try:
        actions("Left Left Select")
        assert link.started.wait(4)
        home()
    finally:
        link.gate.set()
    wait_screen(.55)
    assert "seasons-loaded:" not in read_log()[mark:] and "replace:Detail" not in read_log()[mark:]
    print("PASS leaving during the series lookup prevents a late redirect")

    link.gate = None
    for row in catalog(seasons + "/1/episodes")["items"]:
        file, = catalog("items/" + row["content_id"])["versions"]
        api(link.origin, f"markers/files/{file['file_id']}",
            dict(credits=dict(start_seconds=28, end_seconds=44)), headers, method="PUT")
    mark = len(read_log())
    actions("Select")
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    actions("Left")
    session, _ = rig.select_player("Series", "S01E01")
    wait_log("next-ready:season=1:episode=2", after=mark)
    for _ in range(3):
        drive.tap("RB", .38)
    wait_log("skip-prompt:credits:Asking", 5, after=mark)
    actions("Back")  # Dismiss the prompt without seeking.
    mark = rig.back_to_detail(session)
    wait_log("episode-focus:season=1:episode=1:", after=mark)
    print("PASS seeking across credits keeps focus on the current episode")

    actions("Right")
    mark = len(read_log())
    link.next_gate = threading.Event()
    session, at = rig.select_player("Series", "S01E02")
    assert at < 3000, at
    for _ in range(2):
        drive.tap("RB", .38)
    wait_log("skip-prompt:credits:Asking", 11, after=mark)
    assert "next-ready:" not in read_log()[mark:]
    link.next_gate.set()
    wait_log("next-ready:season=2:episode=1", after=mark)
    actions("Back")
    mark = rig.back_to_detail(session)
    wait_log("episode-focus:season=2:episode=1:", 6, after=mark)
    rig.shot("return-after-credits")
    assert "player-started:" not in read_log()[mark:]
    print("PASS playing into closing credits selects the next season even when its episode arrives late")

    actions("Left")
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    session, _ = rig.select_player("Series", "S01E02")
    wait_log("next-ready:season=2:episode=1", after=mark)
    drive.tap("right", .5, hold=7.6)
    wait_log(f"player-ended:session={session}", 12, after=mark)
    rig.check_stopped(session)
    mark = len(read_log())
    actions("Right Select")
    replay, at = rig.wait_player(mark, "Series", "S01E02")
    assert replay != session and at == 0
    wait_log("next-ready:season=2:episode=1", after=mark)
    mark = rig.back_to_detail(replay)
    wait_log("episode-focus:season=1:episode=2:", 6, after=mark)
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS leaving a replay early selects the replayed episode again")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=45)
        show = root / "media/shows/Series (2024)"
        for number in ("00", "02"):
            (show / f"Season {number}").mkdir()
            os.link(next((show / "Season 01").glob("*.mp4")), show / f"Season {number}/Series (2024) S{number}E01.mp4")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SeriesLinks) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
