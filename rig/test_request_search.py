#!/usr/bin/env python3
"""Exercise the optional Requests row without contacting a media provider."""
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


class Requests(SlowLink):
    def dispatch(self):
        url = urlsplit(self.path)
        path = url.path.removeprefix("/api/v2/")
        link = self.server
        book = dict(title="Film stories", media_type="audiobook", tmdb_id=21,
                    request=dict(state="processing", status="downloading"))
        movie = dict(title="Film reels", media_type="movie", tmdb_id=21, request=dict(requestable=True))
        ebook = dict(title="Hidden ebook", media_type="ebook", tmdb_id=22)
        if path == "user/libraries":
            data = dict(items=link.libraries)
        elif path == "catalog/search/capabilities":
            data = dict(revision="1", state="available", provider="local", people_media_scope=False)
        elif path == "requests/status":
            data = dict(requests_enabled=True, allowed=True, state="available")
        elif path == "requests/search":
            assert self.headers["X-Profile-Id"] == link.profile
            query = parse_qs(url.query)
            kind = query.get("media_type", ["all"])[0]
            link.lookups.append((query["q"][0], kind))
            if len(link.lookups) == 1:
                assert link.release.wait(15)
                self.send_error(422)
                return
            if kind == "series" and link.lookups.count(("film", "series")) == 1:
                self.send_error(422)
                return
            rows = dict(all=[movie, book, ebook], movie=[dict(movie, availability="available")],
                        series=[ebook], audiobook=[dict(book, media_type="audiobooks"), book, ebook])[kind]
            data = dict(results=rows, total_results=len(rows))
        elif path == "requests/detail/audiobook/21":
            link.details += 1
            data = book
        elif path == "requests/discover":
            rows = [dict(key="books", title="Reading", results=[ebook]),
                    dict(key="listen", title="Listen", results=[ebook, book])]
            data = dict(items=rows, row_order=[dict(key=row["key"]) for row in rows])
        elif path == "requests/discover/rows/listen":
            data = dict(key="listen", title="Listen", results=[ebook, dict(book, media_type=" AUDIOBOOKS ")])
        elif path == "requests/mine":
            date = "2026-06-09T00:00:00Z"
            data = dict(items=[dict(row, id=str(row["tmdb_id"]), status="downloading", outcome="active",
                                    created_at=date, updated_at=date) for row in (book, ebook)], page=dict(has_more=False))
        elif path.startswith("requests/"):
            link.unexpected.append(path)
            self.send_error(404)
            return
        else:
            return super().dispatch()
        reply = json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)

    do_GET = do_POST = do_DELETE = do_PUT = dispatch


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    link.profile = headers["X-Profile-Id"]
    link.libraries = api(link.origin, "user/libraries", headers=headers)["items"]
    link.libraries.append(dict(id="901", name="Audio", type="audiobooks", sort_order=8))
    link.lookups, link.unexpected, link.details = [], [], 0
    link.release = threading.Event()
    link.media = None
    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_log("requests-enabled:true")
    wait_screen(.5)
    drive.tap("LB", .5)
    wait_log("tab:Search")
    actions("Select")
    rig.enter_text("film")
    wait_log("search-results:1:")

    def shown(name):
        wait_screen(.4)
        return " ".join(rig.rendered_text(rig.shot(name), threshold="48%").split())

    try:
        text = shown("checking")
        assert "checking" in text and "requests" in text, text
    finally:
        link.release.set()
    wait_log("search-requests:0:ok=false")
    text = shown("unavailable")
    assert "retry requests" in text and "no matches" not in text, text
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("search-requests:2:ok=true", after=mark)
    assert "search-results:" not in read_log()[mark:]
    assert link.lookups == [("film", "all")] * 2
    text = shown("matches")
    assert "film stories" in text and "audiobook" in text and "downloading" in text and "ebook" not in text, text
    print("PASS a slow or failed Requests search leaves library results usable and retries only Requests")

    def change(sequence, kind, expected):
        mark = len(read_log())
        actions(sequence)
        wait_log(f"search-requests:{expected}:ok=true", after=mark)
        assert link.lookups[-1] == ("film", kind)

    change("Back Right", "movie", 0)
    text = shown("in-library")
    assert "no titles to request" not in text and "film reels" not in text, text
    mark = len(read_log())
    actions("Right")
    wait_log("search-requests:0:ok=false", after=mark)
    text = shown("no-library-results")
    assert "retry requests" in text and "edit search" in text and "no matches" not in text, text
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("search-requests:0:ok=true", after=mark)
    assert link.lookups[-2:] == [("film", "series")] * 2
    text = shown("empty")
    assert "no titles to request" in text and "ebook" not in text, text
    print("PASS a genuinely empty result is distinct from titles already in the library")
    change("Right", "audiobook", 1)
    actions("Down Select")
    wait_log("request-detail:Downloading:cancel=false")
    assert link.details == 1
    mark = len(read_log())
    actions("Back")
    wait_log("search-requests:1:ok=true", after=mark)
    drive.tap("X", .5)
    wait_log("requests:search=true:count=1:ok=true:tab=Search")
    assert link.lookups[-1] == ("film", "audiobook")
    actions("Left")
    wait_log("requests:search=false:count=1:ok=true:tab=Mine")
    text = shown("mine")
    assert "film stories" in text and "audiobook" in text and "ebook" not in text, text
    print("PASS audiobook aliases share one result, open the correct detail and carry into Requests")
    actions("Right Right")
    wait_log("requests:search=false:count=1:ok=true:tab=Discover")
    text = shown("discover")
    assert "film stories" in text and "reading" not in text and "ebook" not in text, text
    actions("Down Select")
    wait_log("request-row:count=1:ok=true:end=true")
    mark = len(read_log())
    actions("Select")
    wait_log("request-detail:Downloading:cancel=false", after=mark)
    assert link.details == 2
    print("PASS Discover skips reading-only categories and opens the audiobook from its paged row")
    actions("Back Back Back")
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 9 + "Select Down Down Down Select")
    wait_log("audio-tab:false")
    mark = len(read_log())
    actions("Back Back")
    wait_log("search-requests:1:ok=true", after=mark)
    text = shown("hidden-audio")
    assert "film reels" in text and "film stories" not in text and "audiobook" not in text, text
    assert link.lookups[-1] == ("film", "all") and not link.unexpected, link.unexpected
    print("PASS hiding Audiobooks returns Search to all titles and excludes audiobook requests")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Requests) as link:
            link.origin = origin
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
