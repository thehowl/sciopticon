#!/usr/bin/env python3
"""Check Home, Discover and Search rows against a disposable Silo."""
import http.server
import json
import os
import subprocess
import tempfile
import threading
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, eventually, server
from test_titles import media, setup


class Catalog(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def optional(self, path, body):
        query = parse_qs(urlsplit(self.path).query)
        if front.reader_only:
            if path.endswith("/home/sections"):
                book = dict(content_id="book", type="ebook", title="Book")
                return dict(sections=[dict(id="books", section_type="recently_added", title="Books", items=[book])])
            if path.endswith("/profile/sections/settings"):
                return dict(items=[dict(id="movies", title="Movies", hidden=front.hidden)])
        if path.endswith("/images/capabilities"):
            # This server can size posters, backdrops and logos, but not cast photos.
            return dict(state="available", slot_width_params={k: k + "_width" for k in ("poster", "backdrop", "logo")})
        if path.endswith(("/home/sections", "/catalog/items/" + front.series)):
            front.widths[path] = {k: int(v[0]) for k, v in query.items() if k.endswith("_width")}
        if path.endswith("/capabilities/metadata-ai"):
            return dict(state="available", revision="77", on_view="auto")
        if path.endswith("/translate-description"):
            target = path.split("/")[-2]
            assert target == front.movie or (front.opening_series and target == front.series)
            assert json.loads(body)["target_language"] == "fr"
            front.translations += 1
            return dict(id="1", target_kind="item", content_id=target, target_language="fr", status="pending")
        if path.endswith("/catalog/search/capabilities"):
            return dict(revision="1", state="available", provider="local", people_media_scope=True)
        film = dict(content_id=front.movie, type="movie", title="Film", year=2024,
                    user_state=dict(not_interested=front.marked))
        series = dict(content_id=front.series, type="series", title="Series")
        if path.endswith("/user/libraries"):
            return dict(items=[dict(id=front.library, name="Video", type="mixed", sort_order=0)])
        if path == "/api/v2/collections":
            groups = [dict(id="2", name="Later", sort_order=2), dict(id="1", name="Weekend", sort_order=1)]
            picks = [dict(id="41", name="Saturday", group_id="1", sort_order=int(front.swap)),
                     dict(id="42", name="Sunday", group_id="1", sort_order=int(not front.swap))]
            return dict(items=[dict(id="43", name="Someday"), *picks], groups=groups)
        if path.endswith("/catalog") and query.get("source") == ["user_collection"] and "library_id" not in query:
            assert query["collection_id"] == ["42"]
            return dict(items=[film], window_cursor="start", page=dict(has_more=False), total=1, total_exact=True)
        if path.endswith(f"/library/{front.library}/sections"):
            front.layouts += 1
            new = dict(id="77", section_type="recently_added", title="New video",
                       items=[series], item_limit=1, total_count=2)
            custom = dict(id="78", section_type="custom_filter", title="My choices",
                          items=[], total_count=2, customized=True)
            posters = dict(id="79", section_type="collection_posters", title="Spotlight", featured=True, items=[], collections=[
                dict(id="31", source="library", title="Highlights", library_id=front.library),
                dict(id="31", source="unknown", title="Invalid"),
                dict(id="33", source="library", title="Another library", library_id="9001"),
                dict(id="31", source="user", title="Weekend"),
            ])
            if front.swap:
                posters["collections"].reverse()
                return dict(sections=[posters, new, custom])
            return dict(sections=[new, custom, posters])
        if path.endswith(f"/library/{front.library}/sections/78/items"):
            return dict(id="78", section_type="custom_filter", title="My choices",
                        items=[series, film], customized=True, total_count=2)
        if path.endswith(f"/library/{front.library}/collections"):
            card = dict(id="31", title="Highlights", poster_url="", item_count=2)
            group = dict(kind="admin", id="1", name="Our picks", sort_mode="manual", sort_order=2,
                         collections=[card, dict(card, id="32", title="Award winners")])
            other = dict(sort_order=1, collections=[dict(card, id="33", title="Staff picks")])
            return dict(library_id=front.library, collections=[], groups=[group], ungrouped=other)
        if path.endswith("/catalog") and query.get("library_id") == [front.library]:
            page = dict(window_cursor="start", page=dict(has_more=False), total=1, total_exact=True)
            if query["source"] == ["section"]:
                # Section sources reject media filters. The first movie is on page two.
                assert query["section_id"] == ["77"]  # Customized rows have a different definition here.
                assert "type" not in query and query["scope"] == ["library"]
                if "cursor" not in query:
                    return dict(page, items=[series], total=2, page=dict(has_more=True, next_cursor="next"))
                assert query["cursor"] == ["next"]
                return dict(page, items=[film], total=2)
            kind = query["type"][0]
            if query["source"][0] in ("library_collection", "user_collection"):
                front.collection_reads.append((kind, query["source"][0], query["collection_id"][0]))
                return dict(page, items=[film if kind == "movie" else series])
            # A repeated first-page card must not generate duplicate Compose keys.
            item = film if kind == "movie" else series
            return dict(page, items=[item, item])
        if path.endswith("/recommendations/discover"):
            top = dict(kind="for-you-main", type="for-you", title="For You", items=[series])
            popular = dict(kind="popular", type="popular", title="Popular",
                           items=[film, series] if front.reverse else [series, film])
            genre = dict(kind="genre", type="genre", key="comedy", title="Comedy", items=[series])
            return dict(items=[top, genre, popular] if front.reverse else [top, popular, genre])
        people = [dict(id="13", name="Claudia Green"), dict(id="14", name="Oliver Jensen")]
        if path.endswith("/catalog/people"):
            front.scopes.append(query["media_scope"][0])
            assert front.allow_people.wait(15)
            return dict(items=people[::-1] if front.reverse else people)
        if path.endswith("/catalog/people/13"):
            if front.reverse:
                return people[0]
            bio = "Claudia grew up near the old cinema.\n\n" + "She directed short films in Paris. " * 88
            return dict(people[0], bio=bio + "\n\nHer last film was a musical.", birth_date="1984-05-04", birthplace="York",
                        photo_url=front.url + "/art/person")
        if path.endswith("/catalog") and query.get("source") == ["person"]:
            assert query["person_id"] == ["13"]
            kind = query.get("type", [None])[0]
            front.works.append(kind)
            movies = [dict(film, content_id="other", title="Another movie"), film]
            if front.reorder_movies:
                movies.reverse()
            rows = {None: [series, *movies, dict(content_id="book", type="ebook", title="Book")],
                    "movie": movies, "series": [series]}[kind]
            return dict(items=rows, window_cursor="start", page=dict(has_more=False), total=len(rows), total_exact=True)
        if path.endswith("/requests/status"):
            return dict(requests_enabled=True, state="available", allowed=True)
        movie = dict(title="Film by night", media_type="movie", tmdb_id=31, request=dict(requestable=True))
        show = dict(title="Film club", media_type="series", tmdb_id=32,
                    request=dict(status="downloading", state="processing"))
        if path.endswith("/requests/search"):
            front.searches.append((query["q"][0], query.get("media_type", ["all"])[0]))
            # Include duplicates, an existing library title and an unsupported type.
            rows = [movie, movie, show, dict(movie, tmdb_id=33, availability="available"), dict(show, media_type="ebook")]
            return dict(results=rows[::-1] if front.reverse else rows, total_results=len(rows))
        if path.endswith("/requests/detail/series/32"):
            front.details += 1
            return dict(**show, number_of_seasons=2)

    def update(self, path, data):
        if path.endswith("/home/sections"):
            # A stale Home response names a different language from the live profile.
            row = next(r for r in data["sections"] if any(c["content_id"] == front.movie for c in r["items"]))
            row["items"].sort(key=lambda card: card["content_id"] != front.movie)
            row["featured"] = True
            row["items"][0]["pending_translation_language"] = "de"
            data["sections"].remove(row)
            data["sections"].insert(0, row)
            if front.translations:
                # The same film moves both down a row and across a column.
                other = dict(content_id=front.series, type="series", title="Series", poster_url=front.url + "/art/poster")
                row["items"].insert(0, other)
                data["sections"].insert(0, dict(row, id="added", title="New", items=[other]))
        elif path.endswith("/catalog/items/" + front.series):
            front.series_reads += 1
            data.update(logo_url=front.url + "/art/logo", pending_translation_language="fr",
                        backdrop_url=front.url + "/art/missing",
                        cast=[dict(name="Sophie Taylor", order=1, photo_url=front.url + "/art/actor")])
        elif path.endswith("/catalog/items/" + front.movie):
            if front.translations:
                data.pop("pending_translation_language", None)
                data.update(overview="Un film sur le cinéma.", machine_translated_fields=["overview"])
            else:
                data["pending_translation_language"] = "fr"

    def dispatch(self):
        path = urlsplit(self.path).path
        if path.endswith("/not-interested/" + front.movie) and self.command in ("PUT", "DELETE"):
            assert self.headers.get("X-Profile-Id") == front.profile
        body = self.rfile.read(int(self.headers["Content-Length"])) if "Content-Length" in self.headers else None
        data = self.optional(path, body)
        if path.startswith("/art/"):
            assert not self.headers.get("Authorization")
            front.art.append(path)
            if path == "/art/poster":
                # Hold the row image until the focused preview needs it too.
                assert front.release_poster.wait(12)
            if path == "/art/missing":
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            reply = front.image
        elif data is not None:
            assert self.headers.get("Authorization")
            if path.endswith(("/translate-description", "/requests/search", "/catalog/people")):
                assert self.headers.get("X-Profile-Id") == front.profile
            if path.endswith("/catalog") and front.refuse_series and front.works[-1:] == ["series"]:
                front.refuse_series = False
                self.send_error(422)
                return
            self.send_response(202 if path.endswith("/translate-description") else 200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(data).encode()
        else:
            headers = {k: v for k, v in self.headers.items()
                       if k.lower() not in ("connection", "host", "content-length", "accept-encoding")}
            request = urllib.request.Request(front.origin + self.path, data=body, headers=headers, method=self.command)
            try:
                upstream = urllib.request.urlopen(request, timeout=10)
            except urllib.error.HTTPError as error:
                upstream = error
            with upstream:
                if upstream.status == 204 and path.endswith("/not-interested/" + front.movie):
                    front.marked = self.command == "PUT"
                self.send_response(upstream.status)
                for k, v in upstream.headers.items():
                    if k.lower() not in ("connection", "transfer-encoding", "content-length"):
                        self.send_header(k, v)
                reply = upstream.read()
                if upstream.status == 200 and path.endswith(("/home/sections", "/catalog/items/" + front.movie,
                                                             "/catalog/items/" + front.series)):
                    data = json.loads(reply)
                    self.update(path, data)
                    reply = json.dumps(data).encode()
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(reply)

    do_GET = do_POST = do_HEAD = do_PATCH = do_PUT = do_DELETE = dispatch


def exercise(root, password, headers, movie, series):
    front.movie, front.profile = movie, headers["X-Profile-Id"]
    front.series = series
    front.marked = front.opening_series = False
    front.reader_only = front.hidden = True
    front.library = next(item["id"] for item in api(front.origin, "user/libraries", headers=headers)["items"]
                         if item["type"] == "movies")
    front.collection_reads = []
    front.layouts = 0
    front.swap = False
    front.reverse = False
    front.allow_people = threading.Event()
    front.release_poster = threading.Event()
    front.scopes, front.searches = [], []
    front.works, front.reorder_movies = [], False
    front.refuse_series = True
    front.translations = front.details = 0
    front.series_reads, front.art = 0, []
    front.widths = {}
    front.image = subprocess.check_output(["convert", "-size", "56x24", "xc:orange", "png:-"])
    front.url = f"http://127.0.0.1:{front.server_port}"
    connect(front.url, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    # Reader-only rows leave TV Home empty. Only a profile with hidden
    # rows should be sent to the editor; otherwise Select refreshes Home.
    wait_log("home-empty:action=Edit Home rows")
    wait_screen(.4)
    rig.shot("hidden-rows")
    actions("Select")
    wait_log(":error=false:page=home:focus=0")
    front.hidden = False
    actions("Back")
    wait_log("home-empty:action=Refresh")
    wait_screen(.4)
    rig.shot("empty-home")
    front.reader_only = False
    actions("Select")
    wait_log("home-loaded:")
    print("PASS reader-only Home opens hidden rows directly and offers refresh when no rows are hidden")
    wait_log("requests-enabled:true")
    wait_log("home-description-translated")
    wait_log("home-loaded:", after=read_log().index("home-description-translated"))
    eventually(lambda: "/art/logo" in front.art and "/art/actor" in front.art, timeout=6)
    reads = front.series_reads
    eventually(lambda: "/art/poster" in front.art, timeout=6)
    actions("Left")
    eventually(lambda: "/art/missing" in front.art, timeout=6)
    front.release_poster.set()
    wait_screen(.65)
    assert front.art.count("/art/poster") == 1, front.art
    print("PASS Home rows and the focused preview share one poster download")
    # A missing detail backdrop must leave the orange row poster in the preview.
    frame = rig.shot("adjacent-title")
    width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
    scale = min(width / 1280, height / 720)
    backdrop = max(width, round(height * 16 / 9))
    assert front.widths["/api/v2/home/sections"] == dict(
        poster_width=round(164 * scale), backdrop_width=backdrop, logo_width=round(520 * scale)), front.widths
    assert front.widths["/api/v2/catalog/items/" + front.series] == dict(
        backdrop_width=backdrop, logo_width=round(640 * scale)), front.widths
    print("PASS Home and detail size artwork for this display and omit unadvertised slots")
    rgb = rig.pixel(frame, int(width * .88), int(height * .28))
    assert rgb == (255, 165, 0), rgb
    print("PASS Home keeps the focused poster when its detail backdrop fails")
    actions("Right")
    assert front.series_reads == reads
    assert sorted(front.art) == ["/art/actor", "/art/logo", "/art/missing", "/art/poster"]
    assert front.translations == 1
    print("PASS adjacent logo and cast loaded before focus and reused without speculative translation")
    mark = len(read_log())
    actions("Select")
    wait_log("detail-loaded:type=movie:title=Film", after=mark)
    actions("Back")
    wait_log("back:Shell", after=mark)
    print("PASS featured description uses the current language once and keeps focus through a Home refresh")

    drive.tap("LB", .5)
    wait_log("tab:Search")
    actions("Select")
    rig.enter_text("film")
    wait_log("search-results:1:")
    wait_log("search-requests:2:ok=true")
    assert "search-people:" not in read_log()
    front.allow_people.set()
    wait_log("search-people:2")
    wait_screen(.5)
    assert front.searches == [("film", "all")] and front.scopes == ["video"]
    rig.shot("combined")
    print("PASS a slow people search leaves library results and distinct missing videos usable")

    mark = len(read_log())
    actions("Back Select Select")
    wait_log("search-people:2", after=mark)
    wait_log("search-results:1:", after=mark)
    wait_log("search-requests:2:ok=true", after=mark)
    assert front.scopes == ["video"] * 2 and front.searches == [("film", "all")] * 2
    print("PASS submitting the same query refreshes people, titles and requests once each")

    # This selection also has a tap action. The hold must consume its release.
    def favorite():
        movie_card, = [item for item in api(front.origin, "catalog", headers=headers)["items"]
                       if item["content_id"] == movie]
        return movie_card["user_state"]["is_favorite"]

    for expected in (True, False):
        mark = len(read_log())
        drive.tap("A", .35, hold=.75)
        wait_log("card-actions:movie", after=mark)
        assert "open-detail:" not in read_log()[mark:]
        actions("Down Select")
        eventually(lambda: favorite() == expected, timeout=6)
        wait_screen(.3)
    print("PASS a hold on a Search result changes Favorites both ways while preserving query and focus")

    for reverse in (True, False):
        mark = len(read_log())
        if reverse:
            actions("Down")
        actions("Select")
        wait_log("navigate:Person", after=mark)
        wait_log("shelf-loaded:Claudia Green:count=3", after=mark)
        wait_screen(.45)
        if reverse:
            frame = rig.shot("person")
            assert rig.pixel(frame, round(110 * scale), round(108 * scale)) == (255, 165, 0)
            text = rig.rendered_text(frame, threshold="48%")
            assert "filmography" in text and "3titles" in text.replace(" ", "") and "york" in text, text
            assert "movies" in text and "music" not in text and "audiobooks" not in text, text
            actions("Up Select")
            text = rig.rendered_text(rig.shot("biography"))
            assert "scroll" in text and "old cinema" in text and "musical" not in text, text
            actions("Down " * 5)
            wait_screen(.4)
            assert "musical" in rig.rendered_text(rig.shot("biography-end"))
            actions("Back Select")
            assert "old cinema" in rig.rendered_text(rig.shot("biography-reopened"))
            print("PASS the filmography excludes books and the full biography scrolls and reopens from the same focus")
            actions("Back Down Right Select")
            wait_log("shelf-loaded:Claudia Green:count=2", after=mark)
            assert front.works == [None, "movie"], front.works
            actions("Down Right Select")
            wait_log("detail-loaded:type=movie:title=Film", after=mark)
            front.reorder_movies = True
            back = len(read_log())
            actions("Back")
            wait_log("shelf-loaded:Claudia Green:count=2", after=back)
            wait_screen(.4)
            actions("Select")
            wait_log("detail-loaded:type=movie:title=Film", after=back)
            actions("Back")
            wait_log("shelf-loaded:Claudia Green:count=2", after=read_log().rindex("detail-loaded:"))
            assert front.works[-2:] == ["movie", "movie"]
            print("PASS the selected film and filter survive a reordered filmography")
            drive.tap("Y", .45)
            actions("Select")
            assert "old cinema" in rig.rendered_text(rig.shot("person-options-bio"))
            mark = len(read_log())
            actions("Back Down Select")
            wait_log("shelf-loaded:Claudia Green:count=3", after=mark)
            assert front.works[-1] is None
            print("PASS the person options menu still opens the biography and switches back to All")
        else:
            actions("Up Right Right Select")
            eventually(lambda: not front.refuse_series, timeout=6)
            wait_screen(.4)
            assert "retry" in rig.rendered_text(rig.shot("person-retry"), threshold="48%")
            actions("Select")
            wait_log("shelf-loaded:Claudia Green:count=1", after=mark)
            assert front.works[-2:] == ["series", "series"]
            print("PASS without a biography, focus stays on the filters and the active filter retries a refused load")
        front.reverse = reverse
        actions("Back")
        wait_log("search-people:2", after=mark)
        wait_log("search-requests:2:ok=true", after=mark)
    actions("Down Right")
    for reverse in (True, False):
        mark = len(read_log())
        actions("Select")
        wait_log("request-detail:Downloading:cancel=false", after=mark)
        front.reverse = reverse
        actions("Back")
        wait_log("search-requests:2:ok=true", after=mark)
    assert front.details == 2
    print("PASS person and request details reopen by identity after both rows reorder")

    mark = len(read_log())
    # Leaving a row and changing the filter can land in the same frame.
    drive.raw_press("B", 1)
    try:
        drive.action("Right")
    finally:
        drive.raw_press("B", 0)
    wait_log("search-kind:Movies", after=mark)
    wait_log("search-people:2", after=mark)
    wait_log("search-requests:1:ok=true", after=mark)
    assert front.searches[-1] == ("film", "movie") and front.scopes[-1] == "movie"
    actions("Back Select")
    wait_log("search-cleared", after=mark)
    count = len(front.searches)
    mark = len(read_log())
    rig.enter_text("f")
    wait_log("search-results:", after=mark)
    wait_log("search-people:2", after=mark)
    assert len(front.searches) == count
    print("PASS media filters apply to both rows and single-character searches skip Requests")

    drive.tap("LB", .35)
    drive.tap("LB", .5)
    wait_log("library-loaded:Watchlist:")
    drive.tap("X", .5)
    wait_log("links-loaded:Collections:count=3:group=0")
    drive.tap("RB", .5)
    wait_log("links-loaded:Collections:count=2:group=1")
    actions("Right")
    for swap in (True, False):
        wait_screen(.4)
        rig.shot("sunday" if swap else "sunday-reordered")
        mark = len(read_log())
        actions("Select")
        wait_log("shelf-loaded:Sunday:count=1", after=mark)
        front.swap = swap
        actions("Back")
        wait_log("links-loaded:Collections:count=2:group=1", after=mark)
    drive.tap("RB", .4)
    wait_log("links-loaded:Collections:count=0:group=2")
    drive.tap("RB", .4)
    wait_log("links-loaded:Collections:count=1:group=3")
    mark = len(read_log())
    drive.tap("RB", .4)
    wait_log("links-loaded:Collections:count=3:group=0", after=mark)
    actions("Back")
    wait_log("library-loaded:Watchlist:", after=mark)
    print("PASS personal groups keep collection focus through reordering and include empty and ungrouped sections")
    actions("Right Right Right")
    wait_log("discover:rows=3:")
    actions("Down Down Right")
    for reverse in (True, False):
        wait_screen(.6)
        rig.shot("discover" if reverse else "reordered")
        mark = len(read_log())
        actions("Select")
        wait_log("detail-loaded:type=movie:title=Film", after=mark)
        front.reverse = reverse
        actions("Back")
        wait_log("discover:rows=3:", after=mark)
    print("PASS Discover reopens the same film after both rows and titles reorder")

    # The movie is selected after the row reorder. Drop it from Discover and
    # keep focus on the remaining series in the same row.
    mark = len(read_log())
    drive.tap("Y", .4)
    wait_log("recommendation-option:marked=false", after=mark)
    actions("Down Down Down Down Select")
    wait_log("collection-options:count=3:", after=mark)
    actions("Back Up")
    print("PASS a Discover card opens My collections and keeps focus on return")
    rig.shot("not-interested")
    actions("Select")
    wait_log("recommendation-marked:true", after=mark)
    wait_log("discover:rows=3:items=3:", after=mark)
    assert api(front.origin, "not-interested/" + front.movie, headers=headers)["item_id"] == front.movie
    assert front.translations == 1
    front.opening_series = True
    actions("Select")
    wait_log("detail-loaded:type=series:title=Series", after=mark)
    actions("Back")
    wait_log("discover:rows=3:", after=read_log().rindex("detail-loaded:"))
    print("PASS Not interested removes the selected movie from Discover and focuses its neighbor")

    def choose(keys, expected):
        offset = len(read_log())
        actions(keys)
        wait_log(expected, after=offset)
        wait_screen(.35)

    loaded = "library-options:sections=3:collections=3"
    for tab, kind in (("Shows", "series"), ("Movies", "movie")):
        mark = len(read_log())
        drive.tap("LB", .5)
        wait_log(f"library-loaded:{tab}:count=1:", after=mark)
        drive.tap("A", .35, hold=.75)
        wait_log("card-actions:" + kind, after=mark)
        assert "open-detail:" not in read_log()[mark:]
        actions("Back")
        drive.tap("Y", .45)
        wait_log(loaded, after=mark)
        layouts = front.layouts
        recommended = f"recommended:{kind}:rows=3:items=2:collections=2"
        drive.tap("X", .5)
        wait_log(recommended, 5, after=mark)
        assert front.layouts == layouts  # Use the rows already fetched for library options.
        rig.shot("recommended-" + tab)
        drive.tap("Y", .45)
        wait_log("card-actions:" + kind, after=read_log().rindex(recommended))
        choose("Back Select", "detail-loaded:type=" + kind)
        choose("Back", recommended)
        choose("Right Select", "shelf-loaded:New video:count=1")
        choose("Back", recommended)
        choose("Down Right Select", "shelf-loaded:My choices:count=1")
        choose("Back", recommended)
        for swap in (True, False):
            choose("Down Right Select" if swap else "Select", "shelf-loaded:Weekend:count=1")
            assert front.collection_reads[-1] == (kind, "user_collection", "31")
            front.swap = swap
            choose("Back", recommended)
        choose("Left Select", "shelf-loaded:Highlights:count=1")
        assert front.collection_reads[-1] == (kind, "library_collection", "31")
        choose("Back", recommended)
        actions("Back")
        print("PASS Recommended keeps", tab, "scoped across detail, Explore all, custom rows and reordered collections")
        choose("Down " * 6 + "Select", "shelf-loaded:New video:count=1")
        rig.shot("section-" + tab)
        if kind == "movie":
            mark = len(read_log())
            drive.tap("Y", .45)
            wait_log("recommendation-option:marked=true", after=mark)
            actions("Down Down Down")
            rig.shot("show-in-recommendations")
            actions("Select")
            wait_log("recommendation-marked:false", after=mark)
            assert not api(front.origin, "catalog/items/" + front.movie, headers=headers)["user_state"]["not_interested"]
            print("PASS library still contains the movie and its menu restores recommendations")
        choose("Back", loaded)
        choose("Down Select", "shelf-loaded:My choices:count=1")
        if kind == "movie":
            mark = len(read_log())
            drive.tap("Y", .45)
            wait_log("recommendation-option:marked=false", after=mark)
            choose("Down Down Down Select", "recommendation-marked:true")
            choose("Select", "detail-loaded:type=movie:title=Film")
            choose("Back", "shelf-loaded:My choices:count=1")
            mark = len(read_log())
            drive.tap("Y", .45)
            wait_log("recommendation-option:marked=true", after=mark)
            choose("Down Down Down Select", "recommendation-marked:false")
            print("PASS customized section keeps the changed mark on return from detail")
        choose("Back", loaded)
        choose("Down Select", "links-loaded:Spotlight:count=2")
        choose("Right Select", "shelf-loaded:Weekend:count=1")
        assert front.collection_reads[-1] == (kind, "user_collection", "31")
        choose("Back Back", loaded)
        choose("Down Select", "shelf-loaded:Staff picks:count=1")
        assert front.collection_reads[-1] == (kind, "library_collection", "33")
        choose("Back", loaded)
        rig.shot("groups-" + tab)
        choose("Down Select", "links-loaded:Our picks:count=2")
        rig.shot("posters-" + tab)
        choose("Select", "shelf-loaded:Highlights:count=1")
        assert front.collection_reads[-1] == (kind, "library_collection", "31")
        actions("Back Back Back")
    print("PASS a hold opens the selected movie or series menu and leaves library options available")
    print("PASS mixed sections skip unrelated pages and collections request the right media type")
    print("PASS profile sections, collection posters and sorted groups keep their sources and order")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Catalog) as front:
            front.origin = origin
            threading.Thread(target=front.serve_forever, daemon=True).start()
            try:
                exercise(root, *setup(origin))
            finally:
                rig.stop_app()
                front.shutdown()
