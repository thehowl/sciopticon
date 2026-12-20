#!/usr/bin/env python3
"""Check synopsis focus and profile-bound trailer searches on a disposable server."""
import http.server
import json
import os
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_device_login import actions, decode_qr, qr_classpath
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup
from test_version_switch import VersionLink


class Actions(VersionLink):
    def end_headers(self):
        # This HTTP/1.0 fixture closes each socket. Single-attempt requests cannot retry a stale one.
        self.send_header("Connection", "close")
        super().end_headers()

    def reply(self, body, status=200):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        link = self.server
        path = urlsplit(self.path).path
        if path.endswith("/catalog") and "library_id" in parse_qs(urlsplit(self.path).query):
            data = api(link.origin, self.path.split("/api/v2/", 1)[1], headers=link.headers)
            for card in data["items"]:
                card["overview"] = link.overview
                if card["content_id"] == link.movie:
                    card["poster_url"] = f"http://127.0.0.1:{link.server_port}/movie-poster"
                    card.pop("backdrop_url", None)
            return self.reply(data)
        if path.endswith("/watch/" + link.movie) and link.hold_versions:
            link.loading.set()
            assert link.hold_versions.wait(8)
            detail = api(link.origin, "watch/" + link.movie, headers=link.headers)
            detail.update(effective_subtitle_language="eng", effective_subtitle_mode="auto",
                          effective_show_forced_subtitles=True,
                          effective_subtitle_track_signature=dict(source="embedded", language="it", codec="mov_text"))
            for i, file in enumerate(detail["versions"]):
                file["audio_tracks"] = [dict(language="fra", default=True), dict(language="eng")]
                file.pop("effective_audio_track_index", None)
                if i == 1:
                    file["effective_audio_track_index"] = 1
                file["subtitle_tracks"] = [dict(language="eng", codec="srt", default=True),
                                           dict(language="eng", codec="srt", forced=True, external=True)]
                if i == 0:
                    file["subtitle_tracks"].extend([
                        dict(language="ita", codec="mov_text"),
                        dict(language="eng", codec="hdmv_pgs_subtitle"),
                        dict(language="en", codec="application/x-subrip", hearing_impaired=True),
                        dict(language="eng", title="Legacy"),
                    ])
            return self.reply(detail)
        if path.endswith("/capabilities/trailers"):
            return self.reply(dict(state="available", allowed=link.allowed, supported_types=["movie"]))
        if path == "/no-backdrop":
            return self.send_error(404)
        if path in ("/extra-still", "/movie-poster"):
            assert not any(h.lower().startswith(("authorization", "x-profile-", "x-silo-")) for h in self.headers)
            if path == "/extra-still":
                link.still_read = True
            image = link.still if path == "/extra-still" else link.poster
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(image)))
            self.end_headers()
            return self.wfile.write(image)
        if path.endswith("/catalog/items/" + link.series):
            return self.reply(link.show)
        if path.endswith("/watch/" + link.extra["content_id"]):
            link.watch_query = parse_qs(urlsplit(self.path).query)
            return self.reply(link.extra)
        if path.endswith("/catalog/items/" + link.movie):
            if link.hold_detail:
                link.loading.set()
                assert link.hold_detail.wait(8)
            item = dict(link.item, overview=link.overview)
            item.pop("user_state", None)
            existing = dict(site="YouTube", kind="trailer", name="Original trailer", site_key="Abcdef12345")
            item["videos"] = [existing]
            if link.queued:
                link.polls.append((self.headers.get("X-Profile-Id"), parse_qs(urlsplit(self.path).query).get("library_id")))
                # The provider name is case-insensitive, but the video ID is not.
                video = dict(site="youtube", kind="trailer", name="New trailer", site_key="abcdef12345")
                item["videos"] = [dict(existing, site="youtube"), dict(video, site_key="broken"), dict(video, site="unsupported")]
                if len(link.polls) > 1:
                    item["videos"].append(video)
            return self.reply(item)
        return super().dispatch()

    def do_POST(self):
        link = self.server
        if urlsplit(self.path).path.endswith("/catalog/items/" + link.movie + "/trailers/refresh"):
            link.requests.append(self.headers.get("X-Profile-Id"))
            link.queued = link.receipt == "queued"
            if link.receipt == "lost":
                return self.reply({}, 503)
            if link.receipt == "limited":
                return self.reply({}, 429)
            return self.reply(dict(status=link.receipt), 202 if link.queued else 200)
        return super().do_POST()


def move_and_select(direction):
    # Both events can arrive before Compose draws the new focus.
    drive.raw_press(direction, 1)
    try:
        drive.tap("A")
    finally:
        drive.raw_press(direction, 0)


def exercise(root, link):
    password, headers, link.movie, link.series = setup(link.origin)
    # Keep browser requests inside the fixture, including in Gaming Mode.
    opener = root / "xdg-open"
    opener.write_text("""#!/bin/sh
test "$#" = 1 || exit 1
echo "$1" >> "$SCIOPTICON_DATA_DIR/links"
test -f "$SCIOPTICON_DATA_DIR/accept"
""")
    opener.chmod(0o700)
    os.environ["PATH"] = str(root) + os.pathsep + os.environ["PATH"]
    links = root / "app" / "links"
    profile = headers["X-Profile-Id"]
    libraries = {lib["type"]: lib["id"] for lib in api(link.origin, "user/libraries", headers=headers)["items"]}
    library = libraries["movies"]
    link.item = api(link.origin, "catalog/items/" + link.movie, headers=headers)
    link.item["backdrop_url"] = f"http://127.0.0.1:{link.server_port}/no-backdrop"
    link.poster = subprocess.check_output(["convert", "-size", "200x300", "xc:#1848a0", "png:-"])
    # Present a real file from the series library as a bookmarked local extra.
    link.show = api(link.origin, "catalog/items/" + link.series, headers=headers)
    first, episode = api(link.origin, f"catalog/series/{link.series}/seasons/1/episodes", headers=headers)["items"]
    link.extra = api(link.origin, "watch/" + episode["content_id"], headers=headers)
    link.extra.update(type="extra", title="On location", series_id=None,
                      user_data=dict(position_seconds=40, duration_seconds=90, is_in_progress=True))
    file_id = link.extra["versions"][0]["file_id"]
    local = dict(content_id=episode["content_id"], title="On location", kind="featurette",
                 file_id=file_id, still_url=f"http://127.0.0.1:{link.server_port}/extra-still", duration_seconds=90)
    other = dict(content_id=first["content_id"], title="Interview", kind="interview")
    link.show["extras"] = [dict(local, content_id=" "), other, local, local]
    link.show["videos"] = [dict(site="YouTube", kind="teaser", site_key="Abcdef12345")]
    link.still = subprocess.check_output(["convert", "-size", "320x180", "gradient:orange-navy", "png:-"])
    link.still_read = False
    link.watch_query = None
    link.requests, link.polls = [], []
    link.starts, link.refuse, link.release = [], False, threading.Event()
    link.release.set()
    link.hold_versions = link.hold_detail = None
    link.headers = headers
    link.queued = link.allowed = False
    link.overview = "A short film about a cinema."
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    actions("Select")
    wait_log("detail-actions:")
    actions("Right")
    for saved in ("true", "false"):
        mark = len(read_log())
        move_and_select("right")
        log = wait_log("membership:", after=mark)
        assert "membership:FAVORITE:" + saved in log[mark:], "Activated the previous list"
        actions("Left")
    actions("Left")
    print("PASS quick selection after moving to Favorites leaves Watchlist unchanged")
    mark = len(read_log())
    actions("Up Select")
    wait_log("player-started:", 20, after=mark)
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    wait_log("detail-actions:", after=mark)
    print("PASS a short description takes no controller focus")
    link.overview = "After the last screening, the audience stayed to talk for hours. " * 56
    actions("Back")
    wait_log("back:Shell", after=mark)
    wait_screen(.65)
    link.loading, link.hold_detail = threading.Event(), threading.Event()
    mark = len(read_log())
    actions("Select")
    try:
        assert link.loading.wait(4)
        wait_screen(.35)
        rig.shot("card-preview")
        drive.tap("Y", .3)
        drive.tap("X", .3)
        actions("Select")
        assert not any(event in read_log()[mark:] for event in ("navigate:Player", "title-options:", "detail-actions:"))
    finally:
        link.hold_detail.set()
    wait_log("detail-actions:", after=mark)
    link.hold_detail = None
    print("PASS title actions wait for detail, even with a long overview on the card")
    wait_screen(.45)
    actions("Up")
    rig.shot("highlight")
    actions("Select")
    rig.shot("expanded")
    actions("Down Down Down")
    wait_screen(.4)
    rig.shot("scrolled")
    assert "navigate:Player" not in read_log()[mark:]
    actions("Back Down")
    drive.tap("Y", .45)
    wait_log("trailer-search:available=false", after=mark)
    assert not link.requests
    print("PASS a truncated description opens and scrolls, and a denied trailer search stays hidden")

    # Moving while there are no rows used to leave the track menu with index -1.
    link.loading, link.hold_versions = threading.Event(), threading.Event()
    mark = len(read_log())
    move_and_select("down")
    assert link.loading.wait(5)
    actions("Down")
    link.hold_versions.set()
    wait_log("versions-loaded:count=2", after=mark)
    wait_screen(.4)
    text = rig.rendered_text(rig.shot("unknown-audio"))
    assert "play a version" in text and "automatic" not in text, text
    drive.tap("Y", .45)
    rig.shot("first-version-tracks")
    actions("Down Select Down Select")
    text = rig.rendered_text(rig.shot("saved-subtitle"), threshold="50%")
    assert "automatic: italian" in text and "mp4 text" in text, text
    actions("Down Select Down")
    text = rig.rendered_text(rig.shot("ordered-subtitles"), threshold="50%")
    assert text.count("srt") == 3 and text.index("srt") < text.index("forced") < text.index("sdh") < text.index("pgs"), text
    assert text.index("pgs") < text.rindex("italian"), text
    print("PASS preferred language groups dialogue, forced and SDH text before bitmap captions")
    assert "legacy" in text and "unsupported format" in text, text
    # Move the highlight off the subtitle value so OCR can read it.
    actions("Down " * 5 + "Select Up")
    text = rig.rendered_text(rig.shot("manual-italian"), threshold="50%")
    assert "italian" in text and "mp4 text" in text and "automatic:" not in text, text
    actions("Down Select " + "Up " * 5 + "Select Up Select Down Select")
    text = rig.rendered_text(rig.shot("explicit-off"), threshold="50%")
    assert "off" in text and "automatic:" not in text, text
    print("PASS a track with no recognized format is visible and skipped in both directions")
    actions("Down Down Select Down Select Down")
    text = rig.rendered_text(rig.shot("saved-choices"), threshold="40%")
    assert "legacy" in text and "unsupported format" in text and "italian" in text, text
    actions("Back Back Back Down")
    text = rig.rendered_text(rig.shot("forced-preview"))
    assert "automatic audio: english" in text and "external" in text and "forced" in text, text
    actions("Back")
    wait_log("title-options:movie:", after=mark)
    assert "navigate:Player" not in read_log()[mark:]
    print("PASS navigation during version loading preserves the first row and opens its track menu")
    print("PASS unresolved audio stays automatic, a saved track wins, explicit Off survives an audio change")
    print("PASS without a matching saved track, resolved audio previews forced subtitles over the default flag")

    actions("Back")
    link.allowed = True
    mark = len(read_log())
    drive.tap("Y", .45)
    wait_log("trailer-search:available=true", after=mark)
    actions("Down " * 9 + "Up")
    rig.shot("find-trailers")
    link.receipt = "queued"
    mark = len(read_log())
    actions("Select")
    wait_log("trailer-refresh:Queued", after=mark)
    actions("Back")
    wait_log("title-options:movie", after=mark)
    wait_screen(3.5)  # Past the first scheduled read.
    assert link.requests == [profile] and not link.polls
    print("PASS leaving a queued trailer search cancels the next read")
    for receipt in ("cooldown", "disabled", "limited", "lost", "queued"):
        link.receipt = receipt
        mark = len(read_log())
        actions("Select")
        expected = "failed" if receipt in ("lost", "limited") else receipt.capitalize()
        wait_log("trailer-refresh:" + expected, after=mark)
        wait_screen(.45)
        rig.shot(receipt)
        if receipt != "queued":
            actions("Back")
            assert not link.polls
    wait_log("title-extras:", 15, after=mark)
    assert link.requests == [profile] * 6
    assert link.polls == [(profile, [str(library)])] * 2, len(link.polls)
    assert "title-extras:2" in read_log()[mark:]
    wait_screen(.45)
    rig.shot("found")
    actions("Select")
    jar = qr_classpath()
    assert decode_qr(jar).strip() == "https://youtu.be/abcdef12345"
    assert not links.exists()
    print("PASS cooldown, disabled, rate limited and lost responses issue no repeat POST")
    print("PASS search retains the library and profile and focuses the new playable trailer with the correct QR code")
    rig.shot("trailer")
    actions("Select")
    watch = "https://www.youtube.com/watch?v=abcdef12345"
    wait_log("trailer-open:failed", after=mark)
    assert links.read_text().splitlines() == [watch]
    wait_screen(.35)
    rig.shot("trailer-no-browser")
    assert decode_qr(jar).strip() == "https://youtu.be/abcdef12345"
    (root / "app" / "accept").touch()
    actions("Select")
    wait_log("trailer-open:requested", after=mark)
    actions("Back Select")
    assert decode_qr(jar).strip() == "https://youtu.be/abcdef12345"
    mark = len(read_log())
    actions("Back Up Select Select")
    wait_log("trailer-open:requested", after=mark)
    assert links.read_text().splitlines() == [watch, watch, watch.replace("abcdef", "Abcdef")]
    print("PASS explicit browser requests preserve the video ID, QR fallback, retry and extras focus")

    mark = len(read_log())
    actions("Back Back")
    wait_log("detail-actions:", after=mark)
    actions("Down Right")
    frame = rig.shot("trailers-row")
    text = rig.rendered_text(frame, threshold="48%")
    assert "trailers and extras" in text and "original trailer" in text and "new trailer" in text, text
    width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
    # Both trailer cards should use the same cached library poster as the title when its backdrop fails.
    for x in (.10, .33):
        rgb = rig.pixel(frame, round(width * x), round(height / 2 + width * .135))
        assert all(abs(a - b) <= 3 for a, b in zip(rgb, (24, 72, 160))), rgb
    print("PASS both YouTube cards reuse the cached title artwork when its backdrop fails")
    actions("Select")
    assert decode_qr(jar).strip() == "https://youtu.be/abcdef12345"
    actions("Back Select")
    assert decode_qr(jar).strip() == "https://youtu.be/abcdef12345"
    actions("Back Left Select")
    assert decode_qr(jar).strip() == "https://youtu.be/Abcdef12345"
    assert len(links.read_text().splitlines()) == 3 and link.requests == [profile] * 6
    print("PASS movie trailers open directly from the row, skip unsupported videos and keep focus without launching a browser")

    actions("Back Back")
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    actions("Down Down Down Right")
    wait_screen(.35)
    text = rig.rendered_text(rig.shot("extras-row"), threshold="36%")
    assert link.still_read and text.count("on location") == 1 and "1:30" in text, text
    actions("Right Select")
    assert decode_qr(jar).strip() == "https://youtu.be/Abcdef12345"
    actions("Back Left")
    mark = len(read_log())
    drive.tap("X", .5)
    session, start = rig.wait_player(mark, "On location")
    assert link.watch_query == {"library_id": [str(libraries["series"])], "file_id": [str(file_id)]}, link.watch_query
    request = link.starts[-1]
    assert str(request["file_id"]) == str(file_id) and request["allow_alternate_versions"] is False
    assert start == request["start_position"] == 0
    wait_log("video-state:PLAYING", after=mark)
    rig.check_video("extra")
    actions("Back")
    rig.check_stopped(session)
    assert all(ok for ok, _, _ in rig.TESTS)
    wait_log("episodes-loaded:", after=mark)
    actions("Right Select")
    assert decode_qr(jar).strip() == "https://youtu.be/Abcdef12345"
    print("PASS series extras show the local still and duration, play the pinned file from zero and restore the second card")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Actions) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
