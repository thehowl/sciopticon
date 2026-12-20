#!/usr/bin/env python3
"""Browse audiobook relationships and play a neighboring title from a real audio library."""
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
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, eventually, server
from test_titles import media


class Books(SlowLink):
    def do_GET(self):
        link = self.server
        url = urlsplit(self.path)
        path, query = url.path, parse_qs(url.query)
        if path == "/cover":
            assert not any(h.lower().startswith(("authorization", "x-profile-", "x-silo-")) for h in self.headers)
            body = link.cover
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
        else:
            first, second, third, fourth = link.books
            if "/catalog/items/" in path and path.split("/")[-1] in link.ids:
                assert self.headers["X-Profile-Id"] == link.headers["X-Profile-Id"]
                data = api(link.origin, self.path.removeprefix("/api/v2/"), headers=link.headers)
                link.reads.append((data["content_id"], query.get("library_id")))
                if data["content_id"] == first["content_id"]:
                    series = [first, second, third, second, dict(content_id="", title="Missing")]
                    if link.reverse:
                        series[1], series[2] = third, second
                    data["audiobook"] = dict(series=dict(name="River tales", entries=series),
                        other_narrations=[dict(fourth, narrators=["Alice Green", "Bob Reed"]),
                                          dict(fourth, narrators=["Duplicate"])],
                        related=dict(also_by_author=[second, third], similar=[] if link.fallback else [fourth]))
                else:
                    data["audiobook"] = {}
            elif "/recommendations/similar/" in path:
                assert "library_id" not in query
                data = dict(items=[first, dict(content_id="reader", title="Reader only", type="ebook"),
                                   dict(content_id="film", title="Film", type="movie"), second])
            else:
                return super().dispatch()
            body = json.dumps(data).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def exercise(root, link):
    password = secrets.token_hex(8)
    owner = api(link.origin, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    api(link.origin, "profiles", dict(name="Test"), headers)
    headers["X-Profile-Id"] = api(link.origin, "profiles", headers=headers)["items"][0]["id"]
    for folder in ("movies", "audiobooks"):
        api(link.origin, "libraries", dict(name=folder.capitalize(), type=folder, paths=["/mnt/media/" + folder]), headers)

    def books():
        return sorted([i for i in api(link.origin, "catalog", headers=headers)["items"] if i["type"] == "audiobook"],
                      key=lambda i: i["title"])

    eventually(lambda: len(books()) == 4)
    link.books = [dict(type="audiobook", content_id=i["content_id"], title=i["title"], year=2025,
                       poster_url=f"http://127.0.0.1:{link.server_port}/cover") for i in books()]
    link.ids = [b["content_id"] for b in link.books]
    link.cover = subprocess.check_output(["convert", "-size", "140x140", "xc:#1848a0", "png:-"])
    link.reverse, link.fallback, link.headers, link.reads = False, False, headers, []

    def page(buttons, index):
        mark = len(read_log())
        actions(buttons)
        wait_log("detail-loaded:type=audiobook:title=" + link.books[index]["title"], 6, after=mark)
        wait_log("similar-loaded:", after=mark)
        wait_screen(.55)
        assert link.reads[-1][0] == link.ids[index]
        if index:
            assert link.reads[-1][1] is None

    def image(name, heading):
        wait_screen(.35)
        frame = rig.shot(name)
        text = rendered_text(frame, threshold="42%")
        assert heading in text and "reader only" not in text and "missing" not in text, text
        return text

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    drive.tap("RB", .5)
    wait_log("library-loaded:Audio:count=4")
    page("Select", 0)
    actions("Down Right")
    text = image("parts", "parts")
    assert "part2" in text.replace(" ", "") and "0:45" in text, text
    for number, action in ((2, "Select"), (2, "Play"), (1, "Left Select")):
        mark = len(read_log())
        if action == "Play":
            drive.tap("X", .5)
        else:
            actions(action)
        session, at = rig.wait_player(mark, link.books[0]["title"])
        assert at == 0
        wait_log(f"audio-ready:part={number}:chapters=2:offset_ms={(number - 1) * 45000}", after=mark)
        wait_log("video-state:PLAYING", after=mark)
        page("Back", 0)
        rig.check_stopped(session)
    print("PASS the Parts row plays each file from its whole-book offset and restores focus after playback")
    actions("Down Right")
    text = image("series", "river tales")
    assert "crossing" in text and "backwaters" in text, text
    page("Select", 2)
    link.reverse = True
    page("Back", 0)
    page("Select", 2)
    page("Back", 0)
    print("PASS the series row omits the current audiobook and restores a neighboring book by ID after reordering")
    actions("Down")
    text = image("narrations", "other narrations")
    assert "alice green" in text and "bob reed" in text and "duplicate" not in text, text
    page("Select", 3)
    page("Back", 0)
    actions("Down Right Up Down")
    image("author", "more by this author")
    page("Select", 2)
    page("Back", 0)
    actions("Down")
    image("related", "more like this")
    page("Select", 3)
    print("PASS alternate narrations, author rows and explicit book recommendations open the correct details")
    link.fallback = True
    page("Back", 0)
    actions("Right")
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("open-player:" + link.ids[1], after=mark)
    session, at = rig.wait_player(mark, link.books[1]["title"])
    assert at == 0
    wait_log("audio-ready:part=1:", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    page("Back", 0)
    rig.check_stopped(session)
    page("Select", 1)
    print("PASS book-only fallback plays the recommended audiobook and returns to the same cover")
    page("Back", 0)
    actions("Up Up Up Up Up")
    mark = len(read_log())
    drive.tap("Y", .4)
    wait_log("book-contents:page=Book:", after=mark)
    text = image("menu", "in this series")
    assert "other narrations" in text and "more by this author" in text and "more like this" in text, text
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS Explore book keeps the same four groups")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=8)
        for i, title in enumerate(("Along the river", "Backwaters", "Crossing", "Delta")):
            book = root / "media/audiobooks/Reader" / title
            book.mkdir(parents=True)
            for track in range(1, 3 if i == 0 else 2):
                subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"sine=frequency={250+i+track}:duration=45",
                                "-metadata", "artist=Reader", "-metadata", "album=" + title, "-metadata", "title=" + title,
                                "-metadata", f"track={track}", "-b:a", "96k", book / f"{track:02}.mp3"], check=True)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Books) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
