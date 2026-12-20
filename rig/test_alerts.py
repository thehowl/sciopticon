#!/usr/bin/env python3
"""Exercise episode navigation through a live inbox and changing calendar on an isolated server."""
import base64
import hashlib
import http.server
import json
import os
import struct
import tempfile
import threading
import urllib.error
import urllib.request
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_server_features import api, eventually, server
from test_titles import media, setup


class Feed(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def events(self):
        assert "silo.ticket.rig" in self.headers["Sec-WebSocket-Protocol"]
        assert not any(h.lower().startswith(("authorization", "x-profile-")) for h in self.headers)
        self.protocol_version = "HTTP/1.1"
        self.send_response(101)
        challenge = self.headers["Sec-WebSocket-Key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        self.send_header("Sec-WebSocket-Accept", base64.b64encode(hashlib.sha1(challenge.encode()).digest()).decode())
        self.send_header("Sec-WebSocket-Protocol", "silo.events.v2")
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.end_headers()
        self.close_connection = True
        # Home uses the same endpoint for catalog and watched-status changes.
        inbox = "notifications" in parse_qs(urlsplit(self.path).query)["channels"][0].split(",")
        if inbox:
            front.connected.set()
            if not front.deliver.wait(30):
                return
            payload = json.dumps(dict(type="event", channel="notifications", event="notification.created",
                                      data=front.rows[0])).encode()
            self.wfile.write(b"\x81\x7e" + struct.pack("!H", len(payload)) + payload)
        else:
            payload = b'{"type":"subscribed"}'
            self.wfile.write(bytes([0x81, len(payload)]) + payload)
            front.catalog_socket = self.connection
        self.connection.settimeout(130)
        try:
            while True:
                frame = self.connection.recv(8192)
                if not frame or frame[0] & 15 == 8:
                    break
        except (ConnectionResetError, BrokenPipeError, TimeoutError):
            pass
        if inbox:
            front.closed.set()
        elif front.catalog_socket is self.connection:
            front.catalog_socket = None

    def notifications(self, path, body):
        assert self.headers.get("X-Profile-Id") == front.profile
        if path.endswith("/capabilities"):
            front.checked = True
            return dict(in_app=dict(enabled=front.enabled))
        if path.endswith("/unread-count"):
            return dict(count=sum(not r.get("read_at") for r in front.rows))
        if path.endswith("/preferences"):
            return dict(profile_id=front.profile, enabled=True, notify_next_up=True)
        if path.endswith("/read-all"):
            assert json.loads(body)["through"] == "displayed"
            for row in front.rows:
                row["read_at"] = row["created_at"]
            front.marked = True
            return
        if path.endswith("/read"):
            delivery = path.split("/")[-2]
            front.reads.append(delivery)
            for row in front.rows:
                if row["id"] == delivery:
                    row["read_at"] = row["created_at"]
            return
        if "cursor=earlier" in self.path:
            front.paged = True
            old = dict(front.rows[0], id="old", read_at=front.rows[0]["created_at"], series_title="Archived")
            return dict(items=[old], read_cutoff="displayed", page=dict(has_more=False))
        return dict(items=front.rows, read_cutoff="displayed", page=dict(has_more=True, next_cursor="earlier"))

    def calendar(self):
        assert self.headers.get("X-Profile-Id") == front.profile
        query = parse_qs(urlsplit(self.path).query)
        start = date.fromisoformat(query["start"][0])
        front.weeks.append(start)
        sparse = start < front.weeks[0]
        if sparse and query["filter"] != ["all"]:
            return dict(events=[])
        events = []
        for offset in range(7):
            if sparse and offset not in (0, 2, 4):
                continue
            day = (start + timedelta(days=offset)).isoformat()
            items = [dict(content_id=ep, type="episode", title="Series", episode_title=f"Part {i}",
                          series_id=front.series, season_number=1, episode_number=i, air_date=day,
                          local_air_date=day, badges=["series_premiere" if i == 1 else "finale"])
                     for i, ep in enumerate(front.episodes, 1)]
            items[0].update(air_at=f"{day}T20:05:00Z", air_time="01:23")
            items[1].update(air_time="19:45")
            if front.unnumbered:
                del items[1]["episode_number"]
            if front.moved_to and day != front.moved_to:
                items.pop(1)
            if front.reversed:
                items.reverse()
            items.append(dict(content_id=front.movie, type="movie", title="Film", air_date=day, local_air_date=day,
                              air_time="00:00", watched=True, badges=["digital", "unknown", "physical"]))
            events.append(dict(date=day, items=items))
        return dict(events=events)

    def dispatch(self):
        path = urlsplit(self.path).path
        body = self.rfile.read(int(self.headers["Content-Length"])) if "Content-Length" in self.headers else None
        if path == "/api/v2/events/ws":
            return self.events()
        if path == "/art":
            front.image = not any(h.lower().startswith(("authorization", "x-profile-", "x-silo-")) for h in self.headers)
            self.send_response(404)
            reply = b""
        elif path.endswith("/catalog/items/" + front.series):
            gate = front.detail_gate
            front.detail_reads += 1
            if front.detail_status != 200:
                return self.send_error(front.detail_status)
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(front.show).encode()
            if gate:
                assert gate.wait(10)
        elif path.endswith("/user/libraries") and front.library_pages:
            front.library_reads += 1
            page = front.library_pages.pop(0) if len(front.library_pages) > 1 else front.library_pages[0]
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(page).encode()
        elif path == "/api/v2/collections" and front.collections is not None:
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(dict(items=front.collections)).encode()
        elif path == "/api/v2/catalog" and front.hide_shows and parse_qs(urlsplit(self.path).query).get("q") == ["series"]:
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(dict(items=[], window_cursor="start", page=dict(has_more=False),
                                    total=0, total_exact=True)).encode()
        elif path.endswith("/watch-together/capabilities"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(front.party).encode()
        elif path.endswith("/requests/status"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(dict(requests_enabled=True, state="available", allowed=front.allow_requests)).encode()
        elif path.endswith("/requests/search"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            show = dict(title="New series", media_type="series", tmdb_id=32, request=dict(requestable=True))
            reply = json.dumps(dict(results=[show], total_results=1)).encode()
        elif front.home and path.endswith("/home/sections"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            row = dict(id="recent", section_type="recently_added", title="Episodes", items=front.home)
            reply = json.dumps(dict(sections=[row])).encode()
        elif front.home and path.startswith("/api/v2/catalog/items/") and path.split("/")[-1] in front.episodes:
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            card = front.home[front.episodes.index(path.split("/")[-1])]
            reply = json.dumps(dict(card, cast=[dict(name="Test Lead")], crew=[], versions=[], subtitles=[])).encode()
        elif path.endswith("/seasons/1/episodes") and front.combined:
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            reply = json.dumps(front.combined).encode()
        elif path.endswith("/unavailable-episodes"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            if "/capabilities/" not in path:
                front.gap_reads += 1
            data = dict(state="available") if "/capabilities/" in path else dict(items=front.unavailable)
            reply = json.dumps(data).encode()
        elif path == "/api/v2/events/ws-ticket" or path.startswith("/api/v2/notifications") or path == "/api/v2/calendar":
            assert self.headers.get("Authorization")
            if path.endswith("/ws-ticket"):
                data = dict(ticket="rig", expires_in=20, max_connection_seconds=125, protocol="silo.events.v2")
            elif path.endswith("/calendar"):
                if front.refuse_calendar:
                    return self.send_error(503)
                data = self.calendar()
                if front.calendar_gate:
                    assert front.calendar_gate.wait(8)
            else:
                data = self.notifications(path, body)
            self.send_response(204 if data is None else 200)
            self.send_header("Content-Type", "application/json")
            reply = b"" if data is None else json.dumps(data).encode()
        else:
            headers = {k: v for k, v in self.headers.items()
                       if k.lower() not in ("connection", "host", "content-length", "accept-encoding")}
            request = urllib.request.Request(front.origin + self.path, data=body, headers=headers, method=self.command)
            try:
                upstream = urllib.request.urlopen(request, timeout=10)
            except urllib.error.HTTPError as error:
                upstream = error
            with upstream:
                self.send_response(upstream.status)
                for k, v in upstream.headers.items():
                    if k.lower() not in ("connection", "transfer-encoding", "content-length"):
                        self.send_header(k, v)
                reply = upstream.read()
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        if self.command != "HEAD":
            try:
                self.wfile.write(reply)
            except (BrokenPipeError, ConnectionResetError):
                pass  # Leaving a page or closing a media stream cancels reads.

    do_GET = do_POST = do_HEAD = do_PATCH = do_PUT = do_DELETE = dispatch


def exercise(root, password, headers, movie, series):
    base = f"http://127.0.0.1:{front.server_port}"
    front.profile, front.series, front.movie = headers["X-Profile-Id"], series, movie
    front.catalog_socket, front.detail_gate, front.detail_status, front.detail_reads = None, None, 200, 0
    front.library_pages, front.library_reads = [], 0
    front.collections, front.hide_shows, front.allow_requests = None, False, False
    front.party = api(front.origin, "watch-together/capabilities", headers=headers)
    front.show = api(front.origin, "catalog/items/" + series, headers=headers)
    front.show.update(first_air_date="2022-01-15", release_date="2022-01-15", last_air_date="2025-11-18", season_count=4,
                      cast=[dict(name="Test Lead")], overview="Travels along the coast. " * 14,
                      advisory_age=12, advisory_source="commonsense",
                      content_rating="TV-PG", ratings=[dict(source="critic", name="Critics", display="95%")])
    episodes = api(front.origin, f"catalog/series/{series}/seasons/1/episodes", headers=headers)
    front.episodes = [ep["content_id"] for ep in episodes["items"]]
    front.combined = None
    front.home = []
    front.unavailable = []
    front.gap_reads = 0
    front.deliver, front.connected, front.closed = threading.Event(), threading.Event(), threading.Event()
    front.reads, front.weeks = [], []
    front.refuse_calendar = front.unnumbered = False
    front.calendar_gate = None
    front.moved_to = None
    front.image = front.paged = front.marked = front.reversed = False
    front.enabled = True
    front.rows = [dict(id=str(n), type="request.fulfilled", profile_id=front.profile, series_id=series,
                       series_title="Series", created_at=(datetime.now(timezone.utc) - timedelta(hours=n)).isoformat())
                  for n in (1, 2, 3)]
    front.rows[0].update(type="episode.available", episode_id=front.episodes[1], episode_title="Part 2",
                         season_number=1, poster_url=base + "/art")
    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_log("inbox-unread:3")
    assert front.connected.wait(5)
    drive.tap("START", .4)
    actions("Down Select Down Down Select")
    wait_log("notifications:count=3:unread=3:ok=true")
    actions("Down " * 4)
    wait_screen(.65)
    assert front.image and front.paged
    front.rows.insert(0, dict(front.rows[1], id="new", series_title="New arrival"))
    front.deliver.set()
    wait_log("inbox-unread:4")
    wait_screen(.5)
    rig.shot("inbox-updated")
    actions("Select")
    wait_log("episode-focus:season=1:episode=2:")
    assert front.reads == ["1"]
    print("PASS live insert kept the selected alert, read only that delivery and opened episode two by ID")
    actions("Back")
    wait_log("notifications:count=5:unread=3:ok=true")
    wait_screen(.45)
    actions("Up Up Select")
    wait_log("inbox-unread:0")
    assert front.marked
    actions("Back Back")
    print("PASS older deliveries, credential-free artwork and mark through displayed cutoff")
    front.enabled = front.checked = False
    mark = len(read_log())
    drive.tap("START", .4)
    actions("Down Select Select")  # Settings → Switch profile, even with one viewer
    wait_log("navigate:Profiles", after=mark)
    assert front.closed.wait(6)
    front.connected.clear()
    wait_screen(.6)
    actions("Select")
    wait_log("home-loaded:", after=mark)
    wait_screen(.5)
    assert front.checked and not front.connected.is_set()
    print("PASS socket closed at profile picker and disabled capability did not reconnect")

    drive.tap("LB", .35)
    drive.tap("LB", .35)
    wait_log("tab:Calendar")
    wait_log(":following:ok=true", after=mark)
    previous = front.weeks[0] - timedelta(days=7)
    drive.tap("Y", .3)
    actions("Left")
    wait_log(f"calendar:{previous}:following:ok=true")
    text = rendered_text(rig.shot("calendar-empty"), threshold="48%")
    assert "this week" in text and "changeweek" in text.replace(" ", ""), text
    front.refuse_calendar = True
    actions("Select Down Select")
    wait_log(f"calendar:{previous}:trending:ok=false")
    front.refuse_calendar = False
    actions("Select")
    wait_log(f"calendar:{previous}:trending:ok=true")
    actions("Down Right Select")
    wait_log(f"calendar:{previous}:all:ok=true")
    print("PASS empty weeks link to the other filters and a refused week can be retried")
    loaded = len(front.weeks)
    actions("Down Right")
    wait_log(f"calendar-focus:index=1:episode=2:day={previous}")
    actions("Down")
    wednesday = previous + timedelta(days=2)
    wait_log(f"calendar-focus:index=0:episode=1:day={wednesday}")
    rig.shot("calendar-wednesday")
    actions("Up Up Right")
    text = rendered_text(rig.shot("calendar-tuesday"), threshold="48%")
    assert "nothing scheduled" in text and "wednesday" in text, text
    mark = len(read_log())
    actions("Down")
    wait_log(f"calendar-focus:index=0:episode=1:day={wednesday}", after=mark)
    assert len(front.weeks) == loaded
    print("PASS vertical browsing skips empty days while the agenda still shows them, without another fetch")
    actions("Back Up Left Left Down")
    wait_log(f"calendar:{previous}:following:ok=true", after=mark)
    drive.tap("Y", .3)
    actions("Right Right")
    wait_log(f"calendar:{front.weeks[0] + timedelta(days=7)}:following:ok=true", after=mark)
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log(f"calendar:{front.weeks[0]}:following:ok=true", after=mark)
    print("PASS week navigation jumps in both directions and Today restores day navigation")
    mark = len(read_log())
    actions("Right " * 7)
    wait_log(":following:ok=true", after=mark)
    wait_screen(.5)
    actions("Down Right")
    wait_log("calendar-focus:index=1:episode=2", after=mark)
    rig.shot("calendar")
    mark = len(read_log())
    actions("Select")
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    front.reversed = True
    actions("Back")
    wait_log("calendar-focus:index=0:episode=2", after=mark)
    wait_screen(.5)
    assert front.weeks[-1] == front.weeks[-2] == front.weeks[0] + timedelta(days=7), front.weeks
    rig.shot("calendar-return")
    print("PASS calendar opened the exact episode and restored its focus after reordering")

    # Navigate in the cached week before Silo returns another ordering.
    mark = len(read_log())
    actions("Select")
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    front.reversed = False
    front.calendar_gate = threading.Event()
    try:
        actions("Back")
        wait_log("calendar-focus:index=0:episode=2", after=mark)
        actions("Right")
        wait_log("calendar-focus:index=1:episode=1", after=mark)
    finally:
        front.calendar_gate.set()
    wait_log("calendar-focus:index=0:episode=1", after=mark)
    actions("Right")
    wait_log("calendar-focus:index=1:episode=2", after=mark)
    print("PASS a late calendar response respects a newer selection")

    # Keep the season and content IDs while dropping the episode number.
    front.unnumbered = True
    mark = len(read_log())
    actions("Select")
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    actions("Back")
    wait_log("calendar-focus:index=1:episode=null", after=mark)
    front.unnumbered = False
    print("PASS a calendar release keeps its selected ID when the episode number disappears")

    # One file now contains several episodes. An older calendar entry still
    # points at episode two even though only episode one has a playable row.
    first, second = episodes["items"]
    second.update(title="The Lighthouse", overview="Fog rolls into the harbor.", machine_translated_fields=["overview"])
    parts = [second] + [dict(content_id=f"extra-{i}", title=f"Chapter {i}", episode_number=i,
                             overview=f"Another journey in chapter {i}.") for i in range(3, 12)]
    parts[1].update(overview=" ", machine_translated_fields=["overview"])
    parts[-1]["overview"] = "The expedition finally returns."
    first.update(title="The Train", overview="The station opens.", episode_number_end=11, spanned_episodes=parts,
                 runtime=73, air_date="2024-03-01T00:30:00+09:00")
    finale = dict(first, content_id="other", episode_number=12, title="Finale",
                  overview="The story ends.", episode_number_end=None, spanned_episodes=[], air_date="2024-05-10")

    def preview(name, *words, threshold="62%"):
        wait_screen(.4)
        text = rendered_text(rig.shot(name), threshold=threshold)
        assert all(w in text for w in words), (name, text)
        return text

    # Equal descriptions don't warrant tabs, but the linked title still matters.
    pair = dict(first, episode_number_end=2, spanned_episodes=[dict(second, overview=first["overview"])])
    front.combined = dict(episodes, items=[pair])
    mark = len(read_log())
    actions("Select")
    wait_log("episodes-loaded:season=1:count=1", after=mark)
    drive.tap("LB", .32)
    preview("shared-description", "lighthouse", "station", "translated")
    drive.tap("Y", .4)
    actions("Down Down Down Select")
    preview("shared-details", "lighthouse", "station", "translated")
    # Silo corrects the broadcast date while the viewer is in detail. Episode
    # one still occupies the old slot, with the same series ID.
    front.reversed = True
    weekday = datetime.now(timezone.utc).weekday()
    front.moved_to = (front.weeks[-1] + timedelta(days=(weekday + 1) % 7)).isoformat()
    actions("Back Back Back")
    wait_log(f"calendar-focus:index=0:episode=2:day={front.moved_to}", after=mark)
    rig.shot("calendar-rescheduled")
    print("PASS calendar follows a corrected air date within the week by episode ID")

    front.combined = dict(episodes, items=[first, finale])
    mark = len(read_log())
    actions("Select")
    wait_log("episode-focus:season=1:episode=1:", after=mark)
    text = preview("linked-part", "lighthouse", "harbor", "translated", "critics", "95%")
    assert "feb" not in text and "common sense" not in text  # Only the first episode has an air date.
    drive.tap("Y", .4)
    actions("Down Down Down Select")
    assert "aired" not in preview("part-details", "lighthouse", "harbor", "translated")
    actions("Left")
    preview("first-details", "station", "aired", "feb 29", "2024")
    actions("Right Right")
    assert "translated" not in preview("empty-details", "available")
    actions("Back Back")
    assert "translated" not in preview("empty-part", "available")
    drive.tap("LB")
    drive.tap("LB", .32)
    assert "translated" not in preview("first-part", "station", "feb 29", "2024", "1h 13m")
    for _ in range(10):
        drive.tap("RB")
    preview("last-part", "expedition")
    actions("Right")
    preview("finale", "may 10", "critics", "95%")
    actions("Left")
    preview("reset-part", "station")
    actions("Up Up Up")
    assert "4seasons" in preview("series-facts", "critics").replace(" ", "")
    actions("Up Select")
    text = preview("series-dates", "first aired", "jan 15", "2022", "last aired", "nov 18", "2025")
    assert "released" not in text and text.count("jan 15") == 1, text
    actions("Back Down Down Down Down")
    preview("back-to-episodes", "station")
    print("PASS series dates, season count and ratings; episode runtime and local air date alongside the cast")
    drive.tap("RB", .3)
    actions("Up Up Up")
    drive.tap("Y", .4)
    actions("Down Down Select")
    wait_log("versions-loaded:count=1", after=mark)
    preview("linked-version", "play a version", "e11")
    actions("Back Back Down Down Down")
    preview("linked-return", "lighthouse", "harbor")
    actions("Select")
    started = wait_log("player-started:", 20, after=mark)
    assert "episode=S01E01" in started[mark:] and f"open-player:{first['content_id']}" in started[mark:]
    wait_log("video-state:PLAYING", after=mark)
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS linked episode, full description and last tab keep one playable video")

    rig.stop_app()
    api(front.origin, "settings/values/catalog.hide_unwatched_episode_overviews?scope=profile",
        dict(value=True), headers, method="PUT")
    api(front.origin, "settings/values/catalog.show_advisory_age?scope=profile",
        dict(value=True), headers, method="PUT")
    front.show.update(episode_labels="air_date", title="Coastal Journeys: A Long Voyage Around the Islands and Beyond")
    front.home = [
        dict(content_id=ep, type="episode", title="The Train", series_id=series, series_title="Series",
             season_number=1, episode_number=i, overview="Secret destination", air_date=first["air_date"],
             episode_labels="air_date" if i == 2 else None)
        for i, ep in enumerate(front.episodes, 1)
    ]
    first["user_data"] = None
    finale["user_data"] = dict(played=True)
    front.unavailable = [
        dict(finale, content_id=f"gap-{i}", episode_number=i, files=[], title=f"Journey {i}",
             overview="Secret destination", air_date=f"2024-06-{i}" if i < 17 else "2099-07-14")
        for i in range(13, 18)
    ]
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log("overviews=true")
    wait_screen(.5)
    assert "secret" not in preview("home-air-date", "aired feb 29", "test lead", threshold="50%")
    actions("Right")
    text = preview("home-date-label", "mar 1", "test lead", threshold="50%")
    assert "aired" not in text and "secret" not in text, text
    print("PASS Home keeps the local air date and cast without repeating a date label or revealing the overview")
    drive.tap("RB", .5)
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    actions("Down Down Down")
    wait_log("episode-focus:season=1:episode=1:")
    drive.tap("RB", .35)
    text = preview("hidden-parts", "hidden", "common sense", "critics")
    assert not any(word in text for word in ("station", "lighthouse", "harbor", "translated")), text
    drive.tap("Y", .45)
    assert "description" not in preview("hidden-options", "version")
    print("PASS one spoiler setting hides every part's synopsis and the description picker")
    actions("Back Right")
    text = preview("date-label", "islands and", "finale", "common sense", "critics", "story ends")
    # The play action and the episode cards below the preview have their own labels.
    assert text.split("story ends")[0].count("may 10") == 1, text
    drive.tap("Y", .4)
    actions("Down Down Down Select")
    text = preview("date-details", "may 10", "finale", "story ends")
    assert text.count("may 10") == 1 and "aired" not in text, text
    print("PASS advisory age follows the profile; air-date labels appear once in the preview and description")
    mark = len(read_log())
    actions("Back Back Right")
    wait_log("episode-unavailable:Stack:index=2", after=mark)
    preview("missing-run", "4 missing episodes", threshold="50%")
    actions("Select")
    preview("expanded-run", "collapse", "4 missing episodes", threshold="50%")
    actions("Right")
    wait_log("episode-unavailable:Gap:index=3", after=mark)
    assert "secret" not in preview("missing", "jun 13", "journey 13", "missing", threshold="50%")
    actions("Left Select Right")
    assert "secret" not in preview("upcoming", "jul 14", "journey 17", "upcoming", threshold="50%")
    assert "player-started:" not in read_log()[mark:]
    print("PASS missing episodes expand and collapse; unavailable previews keep their dates and hide spoilers")
    actions("Up Up Up")
    drive.tap("Y", .45)
    actions("Down Down Select")
    wait_log("versions-loaded:count=1", after=mark)
    text = preview("available-version", "play a version", "mar 1")
    assert "secret" not in text and "jul 14" not in text, text
    print("PASS series versions use the playable anchor and its date after browsing a linked or unavailable episode")

    def signal_change():
        # The inbox is disabled. The catalog socket still carries viewer changes.
        eventually(lambda: front.catalog_socket is not None, 5)
        channel, front.catalog_socket = front.catalog_socket, None
        payload = b'{"type":"access_changed"}'
        channel.sendall(bytes([0x81, len(payload)]) + payload + b"\x88\x02" + struct.pack("!H", 4001))

    def access_changed(status):
        front.detail_status = status
        reads = front.detail_reads
        signal_change()
        eventually(lambda: front.detail_reads > reads, 6)
        wait_screen(.45)
        assert front.detail_reads == reads + 1

    access_changed(503)
    preview("version-after-outage", "play a version")
    mark = len(read_log())
    gate = front.detail_gate = threading.Event()
    try:
        access_changed(200)
        front.detail_gate = None
        access_changed(404)
    finally:
        gate.set()
    text = preview("title-no-longer-available", "this title is no longer available", threshold="46%")
    assert "play a version" not in text and "journeys" not in text and "detail-loaded:" not in read_log()[mark:]
    reads = front.detail_reads
    actions("Select")
    eventually(lambda: front.detail_reads > reads, 5)
    print("PASS an outage keeps the open menu; a removed title stays hidden even after a late success")

    mark = len(read_log())
    front.show["title"] = "Restored Journey"
    access_changed(200)
    wait_log("detail-loaded:type=series:title=Restored Journey:", after=mark)
    wait_log("episodes-loaded:season=1:count=2", after=mark)
    preview("restored-title", "restored journey", threshold="50%")
    actions("Select")
    wait_log("episode=S01E01", after=mark)
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS a later catalog change restores the title, episodes and playback without reopening the page")

    wait_log("episode-focus:season=1:episode=1:", after=mark)
    actions("Right")
    drive.tap("Y", .45)
    wait_log("episode-options:season=1:episode=12", after=mark)
    front.combined = dict(episodes, items=[first])
    reads = front.gap_reads
    mark = len(read_log())
    access_changed(200)
    wait_log("episode-focus:season=1:episode=1:", after=mark)
    eventually(lambda: front.gap_reads > reads, 4)
    actions("Right")
    wait_log("episode-unavailable:Stack:index=1", after=mark)
    print("PASS removing one episode closes its menu and refreshes the missing episodes beside the remaining video")
    actions("Back")
    wait_log("library-loaded:Shows:", after=mark)
    full = api(front.origin, "user/libraries", headers=headers)
    movies = dict(items=[row for row in full["items"] if row["type"] == "movies"])
    assert len(movies["items"]) == 1
    front.library_pages = [movies, full]
    mark = len(read_log())
    signal_change()
    eventually(lambda: front.library_reads >= 2, 6)
    wait_log("library-loaded:Shows:count=1", after=mark)
    wait_screen(.3)
    assert front.library_reads == 2 and "home-loaded:" not in read_log()[mark:]
    print("PASS one short library response keeps the selected Shows tab")

    front.library_pages = [movies]
    mark = len(read_log())
    signal_change()
    wait_log("home-loaded:", 8, after=mark)
    assert front.library_reads == 4
    drive.tap("RB", .5)
    drive.tap("RB", .5)
    wait_log("library-loaded:Watchlist:", after=mark)
    print("PASS a confirmed removal returns to Home and skips the missing tab")

    mark = len(read_log())
    if not os.environ.get("RIG_GAMESCOPE"):
        with rig.background_app():
            eventually(lambda: front.catalog_socket is None, 5)
            front.library_pages = [full]
    else:
        front.library_pages = [full]
        signal_change()
    eventually(lambda: front.library_reads > 4, 6)
    wait_log("library-loaded:Watchlist:", 6, after=mark)
    assert front.library_reads == 5
    drive.tap("LB", .6)
    wait_log("library-loaded:Shows:", 6, after=mark)
    print("PASS the restored library is reachable again in the same profile")

    front.collections = [dict(id="91", name="Weekend")]
    drive.tap("RB", .5)
    wait_log("library-loaded:Watchlist:", after=mark)
    drive.tap("X", .5)
    wait_log("links-loaded:Collections:count=1:", after=mark)
    front.collections = []
    signal_change()
    wait_log("links-loaded:Collections:count=0:", after=mark)
    print("PASS the open collections list updates when the viewer loses its last collection")

    actions("Back")
    mark = len(read_log())
    drive.tap("RB", .35)
    drive.tap("RB", .5)
    wait_log("tab:Search", after=mark)
    actions("Right Right Select")
    wait_log("search-kind:Series", after=mark)
    rig.enter_text("series")
    wait_log("search-results:1:", after=mark)
    front.hide_shows = True
    mark = len(read_log())
    signal_change()
    wait_log("search-results:0:", after=mark)
    assert "search-kind:" not in read_log()[mark:]
    front.library_pages = [movies]
    mark = len(read_log())
    signal_change()
    wait_log("search-kind:All", after=mark)
    wait_log("search-results:0:", after=read_log().rindex("search-kind:All"))
    assert "search-cleared" not in read_log()[mark:]
    print("PASS search rechecks the query and only resets its filter when the corresponding tab disappears")

    drive.tap("RB", .5)
    wait_log("tab:Home", after=mark)
    mark = len(read_log())
    front.library_pages, front.hide_shows, front.allow_requests = [full], False, True
    signal_change()
    wait_log("search-results:1:", after=mark)
    drive.tap("LB", .5)
    wait_log("search-requests:1:ok=true", after=mark)
    drive.tap("X", .5)
    wait_log("requests:search=true:count=1:ok=true:tab=Search", after=mark)
    front.allow_requests = False
    signal_change()
    wait_log("back:Shell", after=mark)
    assert "search-cleared" not in read_log()[mark:]
    print("PASS the saved search refreshes offscreen, newly allowed Requests opens and losing permission closes it")

    drive.tap("START", .5)
    preview("party-allowed", "watch party", threshold="48%")
    front.party["allowed"] = False
    reads = front.library_reads
    signal_change()
    eventually(lambda: front.library_reads > reads, 6)
    assert "watch party" not in preview("party-denied", "play from phone", threshold="48%")
    print("PASS a permission change removes Watch Party from the open menu without a window switch")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    os.environ["TZ"] = "UTC"
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Feed) as front:
            front.origin = origin
            threading.Thread(target=front.serve_forever, daemon=True).start()
            try:
                exercise(root, *setup(origin))
            finally:
                rig.stop_app()
                front.shutdown()
