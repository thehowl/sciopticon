#!/usr/bin/env python3
"""Open filmographies for linked and unlinked credits from the title page."""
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
from test_linux_tv import read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


class Credits(SlowLink):
    def do_GET(self):
        link = self.server
        url = urlsplit(self.path)
        path, query = url.path, parse_qs(url.query)
        if path.endswith("/catalog/items/" + link.movie):
            names = [dict(name="Robin West", person_id=" 11 "), dict(name=" Lee Park ", character="Sam"),
                     dict(name="Alex East")]
            if link.reordered:
                names.reverse()
                names[0], names[1] = names[1], names[0]
            data = dict(link.item, cast=[dict(member, order=i) for i, member in enumerate(names)])
        elif path.endswith("/catalog/search/capabilities"):
            data = dict(revision="1", state="available", provider="local", people_media_scope=link.scoped)
        elif path.endswith("/catalog/people"):
            assert link.scoped and query["media_scope"] == ["video"]
            name, = query["q"]
            link.queries.append(name)
            if link.fail:
                return self.send_error(503)
            if link.gate:
                link.started.set()
                assert link.gate.wait(8)
            ids = ["15", "12"] if name == "Lee Park" else link.matches
            data = dict(items=[link.people[id] for id in ids])
        elif "/catalog/people/" in path:
            data = link.people[path.split("/")[-1]]
        elif path.endswith("/catalog") and query.get("source") == ["person"]:
            link.opened.append(query["person_id"][0])
            data = dict(items=[dict(content_id=link.movie, type="movie", title="Film")],
                        window_cursor="start", page=dict(has_more=False), total=1, total_exact=True)
        else:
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
            pass  # The cancelled people lookup can close before the gated response.


def exercise(root, link):
    password, headers, link.movie, _ = setup(link.origin)
    link.profile = headers["X-Profile-Id"]
    link.item = api(link.origin, "catalog/items/" + link.movie, headers=headers)
    link.people = {str(i): dict(id=str(i), name=name, birthplace=place) for i, (name, place) in enumerate((
        ("Robin West", "York"), ("Lee PARK", "Austin"), ("Alex East", "Sydney"),
        ("Alex East", "Dublin"), ("Lee Parker", "Seattle")), 11)}
    link.queries, link.opened = [], []
    link.matches = ["13", "14"]
    link.scoped, link.reordered, link.fail, link.gate = True, False, False, None

    def person(buttons, id):
        mark = len(read_log())
        actions(buttons)
        wait_log("shelf-loaded:", 6, after=mark)
        assert link.opened[-1] == id, link.opened

    def back():
        mark = len(read_log())
        actions("Back")
        wait_log("detail-actions:", after=mark)
        wait_screen(.35)

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    actions("Select")
    wait_log("detail-actions:")
    person("Down Select", "11")
    assert not link.queries
    print("PASS a linked cast member opens directly without a search")
    back()
    link.started, link.gate = threading.Event(), threading.Event()
    actions("Right Select")
    try:
        assert link.started.wait(4)
        back()
    finally:
        link.gate.set()
    wait_screen(.4)
    assert link.opened == ["11"]
    print("PASS leaving a delayed lookup keeps the cast row focused")
    link.gate, link.fail = None, True
    actions("Select")
    wait_screen(.55)
    text = rig.rendered_text(rig.shot("cast-retry"), threshold="48%")
    assert "retry" in text, text
    link.fail = False
    person("Select", "12")
    link.reordered = True
    back()
    person("Select", "12")
    assert link.queries == ["Lee Park"] * 4
    print("PASS retry finds the exact name after a partial match and restores the same credit after reordering")
    back()
    mark = len(read_log())
    actions("Right Select")
    wait_log("links-loaded:", after=mark)
    text = rig.rendered_text(rig.shot("cast-matches"), threshold="48%")
    assert "sydney" in text and "dublin" in text, text
    person("Right Select", "14")
    print("PASS two exact matches offer a choice of filmographies")
    link.matches.reverse()
    mark = len(read_log())
    actions("Back")
    wait_log("links-loaded:Alex East:count=2", after=mark)
    person("Select", "14")
    link.matches = ["13"]
    mark = len(read_log())
    actions("Back")
    wait_log("links-loaded:Alex East:count=1", 5, after=mark)
    assert link.opened[-1] == "14", link.opened
    print("PASS returning to people follows the chosen ID and never opens a different person on its own")
    back()
    link.scoped = False
    count = len(link.queries)
    mark = len(read_log())
    actions("Select")
    wait_log("links-loaded:", after=mark)
    text = rig.rendered_text(rig.shot("cast-legacy"), threshold="48%")
    assert "no matching people" in text, text
    assert len(link.queries) == count
    print("PASS a legacy server never receives an unscoped people lookup")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=8)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Credits) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
