#!/usr/bin/env python3
"""Exercise movie and series detail rows with scoped and personal collections."""
import http.server
import json
import os
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


class Rows(SlowLink):
    def do_GET(self):
        link = self.server
        url = urlsplit(self.path)
        path, query = url.path, parse_qs(url.query)
        film = dict(content_id=link.movie, type="movie", title="Film")
        series = dict(content_id=link.series, type="series", title="Series")
        other = dict(content_id="crossing", type="movie", title="Crossing")
        book = dict(content_id="reading", type="ebook", title="Reader only")
        weekend = dict(id="41", title="Weekend picks", source="user", item_count=8)
        staff = dict(id="41", title="Staff picks", source="library", library_id=link.library, item_count=1)
        if path.endswith("/user/libraries"):
            data = dict(items=[dict(lib, box_sets_enabled=lib["id"] == link.library) for lib in link.libraries])
        elif path.endswith("/catalog/search/capabilities"):
            data = dict(state="available", provider="local", revision="1", item_collections=link.enabled)
        elif path.endswith("/catalog/items/crossing"):
            data = dict(other, cast=[], crew=[], versions=[], subtitles=[])
        elif path in (f"/api/v2/catalog/items/{link.movie}", f"/api/v2/catalog/items/{link.series}"):
            data = api(link.origin, self.path.removeprefix("/api/v2/"), headers=link.headers)
            data.update(crew=[dict(name="  Mira West ", job="Director"), dict(name="Mira West", job="director"),
                              dict(name="Lee Park", job="Screenplay"), dict(name="Lee Park", job="Story")],
                        studios=["Stone Bridge", " "], countries=["Canada"], genres=["Drama", "Mystery", "Adventure"],
                        tagline="Across the valley.")
            if path.endswith(link.series):
                data.update(networks=["Beacon"], first_air_date="2022-01-15", last_air_date="2025-11-18",
                            release_date="2022-01-15")
            else:
                data.update(release_date="2024-06-18")
        elif path.endswith("/box-set"):
            data = dict(box_set=dict(id="71", title="Journeys", library_id=link.library,
                                     movie_count=2, played_count=0, items=[film, other])) if link.movie in path else {}
        elif "/catalog/items/" in path and path.endswith("/collections"):
            assert self.headers["X-Profile-Id"] == link.profile
            item = path.split("/")[-2]
            link.reads.append((item, query.get("library_id")))
            if item == link.movie:
                if link.gate:
                    link.started.set()
                    assert link.gate.wait(8)
                preview = [other, series] + [dict(other, content_id=f"film{i}", title=f"Voyage {i}") for i in range(5)]
                if link.reverse:
                    preview[0], preview[1] = series, other
                data = dict(items=[weekend], preview_items=[book] if link.books else preview)
            elif item == link.series:
                cards = [staff, dict(staff, id="42", title="Hidden", library_id="9001"), weekend]
                data = dict(items=cards[::-1] if link.swap else cards, preview_items=[])
            else:
                data = dict(items=[], preview_items=[])
        elif "/recommendations/similar/" in path:
            assert self.headers["X-Profile-Id"] == link.profile and "library_id" not in query
            if path.endswith(link.movie):
                cards = [series, other] if link.reverse else [other, series]
            elif path.endswith(link.series):
                cards = [other, film]
            else:
                cards = [film]
            data = dict(items=[book, *cards])
        elif path.endswith("/catalog") and "collection_id" in query:
            link.opened.append((query["source"][0], query["collection_id"][0], query.get("library_id")))
            data = dict(items=[film], window_cursor="start", page=dict(has_more=False), total=1, total_exact=True)
        else:
            return super().dispatch()
        body = json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def exercise(root, link):
    password, headers, link.movie, link.series = setup(link.origin)
    link.headers, link.profile = headers, headers["X-Profile-Id"]
    link.libraries = api(link.origin, "user/libraries", headers=headers)["items"]
    link.library = next(lib["id"] for lib in link.libraries if lib["type"] == "movies")
    link.reads, link.opened = [], []
    link.enabled = True
    link.swap = link.reverse = link.books = False
    link.gate = None
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)

    def page(buttons, title):
        mark = len(read_log())
        actions(buttons)
        kind = "series" if title == "Series" else "movie"
        wait_log(f"detail-loaded:type={kind}:title={title}", after=mark)
        wait_log("similar-loaded:count=" + ("1" if title == "Crossing" else "2"), after=mark)
        if title == "Film":
            wait_log("movie-box-set:count=2", after=mark)
        elif title == "Series":
            wait_log("episodes-loaded:season=1:count=2", after=mark)
        wait_screen(.45)

    def image(name, heading):
        wait_screen(.25)
        text = rendered_text(rig.shot(name), threshold="48%")
        assert heading in text and "reader only" not in text and "hidden" not in text, text
        return text

    def facts(kind):
        actions("Down")
        wait_screen(.35)
        text = image(kind + "-facts", "details")
        assert text.count("mira west") == text.count("lee park") == 1, text
        assert all(word in text for word in ("stone bridge", "canada", "adventure")), text
        if kind == "series":
            assert "beacon" in text and text.count("jan 15") == 1 and "nov 18" in text and "released" not in text, text
        else:
            assert "jun 18" in text and "2024" in text, text
        actions("Select")
        image(kind + "-about", "across the valley")
        actions("Back Up")
        print(f"PASS {kind} Details shows distinct credits, dates and genres, opens About and returns to recommendations")

    def collection(buttons, personal):
        mark = len(read_log())
        actions(buttons)
        name = "Weekend picks" if personal else "Staff picks"
        wait_log(f"shelf-loaded:{name}:count=1", after=mark)
        source = "user_collection" if personal else "library_collection"
        assert link.opened[-1] == (source, "41", None if personal else [link.library]), link.opened

    page("Select", "Film")
    actions("Down")
    image("box-set", "journeys")
    actions("Down")
    image("preview", "weekend picks")
    assert link.reads == [(link.movie, [link.library])]
    page("Right Down Up Select", "Series")
    assert link.reads[-1] == (link.series, None)
    mark = len(read_log())
    actions("Down Down")
    wait_log("episode-focus:season=1:episode=1", after=mark)
    actions("Down")
    image("also-in", "also in")
    collection("Right Up Down Select", True)
    link.swap = True
    page("Back", "Series")
    collection("Select", True)
    page("Back", "Series")
    collection("Right Select", False)
    page("Back", "Series")
    mark = len(read_log())
    actions("Up Right")
    wait_log("episode-focus:season=1:episode=2", after=mark)
    print("PASS series collections keep personal and library sources distinct after reordering and return to episodes")

    link.reverse = True
    page("Back", "Film")
    page("Select", "Series")
    page("Back", "Film")
    actions("Right " * 6)
    image("explore", "explore all")
    collection("Select", True)
    page("Back", "Film")
    collection("Select", True)
    print("PASS a six-title preview restores the selected title and Explore all, including after a reorder")

    link.started, link.gate = threading.Event(), threading.Event()
    mark = len(read_log())
    actions("Back")
    wait_log("detail-actions:", after=mark)
    assert link.started.wait(4)
    actions("Right")
    link.gate.set()
    wait_screen(.5)
    drive.tap("Y", .4)
    wait_log("title-options:movie", after=mark)
    actions("Back Down Down Down")
    image("recommendations", "more like this")
    print("PASS a delayed collection leaves newer title navigation intact")
    facts("movie")

    link.reverse = False
    page("Select", "Series")
    actions("Down Down Down Down")
    image("recommended-series", "recommended")
    facts("series")
    page("Select", "Crossing")
    page("Down Down Select", "Film")
    print("PASS titles without facts keep focus on the last recommendation")
    page("Select", "Series")
    page("Down Down Down Down Right Select", "Film")
    print("PASS a recommendation chain returns directly to the original page and restores the reordered title")

    link.books = True
    page("Left Select", "Crossing")
    page("Back", "Film")
    actions("Up")
    image("filtered-preview", "also in")
    collection("Select", True)
    before = len(link.reads)
    link.enabled = False
    page("Back", "Film")
    actions("Down Down")
    image("legacy", "more like this")
    assert len(link.reads) == before
    print("PASS reading-only previews fall back to their collection and older servers skip the collection request")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Rows) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
