#!/usr/bin/env python3
"""Remember library choices across launches and profile switches on a disposable household."""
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
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


class LibraryLink(SlowLink):
    def do_GET(self):
        url = urlsplit(self.path)
        if url.path.endswith("/catalog"):
            query = parse_qs(url.query)
            if "library_id" in query and query.get("limit") == ["60"]:
                self.server.grids.append((int(query["library_id"][0]), query.get("sort", [None])[0]))
        if self.path.endswith("/user/libraries") and self.server.short is not None:
            body = json.dumps(dict(items=self.server.short)).encode()
            self.server.short = None
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        super().do_GET()


def exercise(root, link):
    base = link.origin
    password, headers, _, _ = setup(base)
    for folder, kind in (("cinema", "movies"), ("television", "series"), ("records", "music"),
                         ("concerts", "music"), ("novels", "audiobooks"), ("poetry", "audiobooks")):
        (root / "media" / folder).mkdir()
        api(base, "libraries", dict(name=folder.capitalize(), type=kind, paths=["/mnt/media/" + folder]), headers)
    libraries = api(base, "user/libraries", headers=headers)["items"]
    ids = {row["name"]: int(row["id"]) for row in libraries}
    link.grids = []

    def relaunch():
        rig.start_app(None)
        wait_log("shell:entered:Home")
        wait_log("home-loaded:")
        wait_log("library-tabs:count=8")
        wait_screen(.5)

    def switch(direction, viewer):
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Select")
        wait_log("profile-picker:count=2", after=mark)
        actions(direction + " Select")
        wait_log("profile-selected:" + viewer, after=mark)
        wait_log("home-loaded:", after=mark)
        wait_log("library-tabs:count=8", after=mark)
        wait_screen(.5)

    def grid(tab, name, choose_second=False, sort=None):
        mark = len(read_log())
        link.grids.clear()
        if choose_second:
            actions("Up Right")
        else:
            drive.tap("RB", .5)
        wait_log(f"library-loaded:{tab}:count=", after=mark)
        assert link.grids == [(ids[name], sort)], (tab, name, link.grids)

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    wait_log("library-loaded:Movies:count=1")
    grid("Movies", "Cinema", choose_second=True)
    grid("Shows", "Shows")
    grid("Shows", "Television", choose_second=True)
    grid("Music", "Records")
    grid("Music", "Concerts", choose_second=True)
    drive.tap("Y", .45)
    wait_log("library-options:")
    actions("Right Right Back")
    wait_log("library-loaded:Music:count=0:sort=ReverseTitle")
    grid("Audio", "Novels")
    grid("Audio", "Poetry", choose_second=True)
    rig.stop_app()
    api(base, "profiles", dict(name="Guest"), headers)
    link.short = [row for row in libraries if int(row["id"]) != ids["Cinema"]]
    relaunch()
    assert link.short is None and "library-tabs:count=7" not in read_log()
    grid("Movies", "Cinema")
    grid("Shows", "Television")
    grid("Music", "Concerts", sort="-title")
    grid("Audio", "Poetry")
    print("PASS startup rechecks a short response and restores all four library choices and the music sort from Home")

    switch("Right", "Guest")
    grid("Movies", "Movies")
    grid("Shows", "Shows")
    grid("Music", "Records")
    grid("Audio", "Novels")
    switch("Left", "Test")
    grid("Movies", "Cinema")
    print("PASS another viewer starts with the first library in each tab and leaves the original choices intact")

    def hide(ids):
        api(base, "settings/values/ui.disabled_library_ids?scope=profile", dict(value=ids), headers, method="PUT")

    mark = len(read_log())
    with rig.background_app():
        hide([ids[name] for name in ("Cinema", "Shows", "Television", "Novels", "Poetry")])
    wait_log("library-loaded:Movies:count=1", after=mark)
    drive.tap("LB", .4)
    drive.tap("LB", .4)
    wait_log("tab:Search", after=mark)
    actions("Left")
    wait_log("search-kind:Movies", after=mark)
    print("PASS music without an audiobook library leaves the audiobook filter out of Search")
    rig.stop_app()
    hide([])
    relaunch()
    grid("Movies", "Movies")
    grid("Shows", "Television")
    print("PASS a hidden selection is replaced only where another visible library exists")

    grid("Music", "Concerts", sort="-title")
    drive.tap("START", .4)
    actions("Down Select " + "Down " * 9 + "Select Down Down Down Select")
    wait_log("audio-tab:false")
    mark = len(read_log())
    actions("Back Back")
    wait_log("library-loaded:Music:", after=mark)
    drive.tap("RB", .5)
    wait_log("tab:ForYou", after=mark)
    assert "tab:Audio" not in read_log()[mark:]
    drive.tap("START", .4)
    actions("Down Select " + "Down " * 10 + "Select")
    wait_log("row-pages:libraries=6", after=mark)
    print("PASS hiding Audiobooks leaves Music selected, skips only books and keeps music in the row editor")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder, rig.private_keyring() as bus:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = bus
        root = Path(folder).resolve()
        media(root / "media", duration=12)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), LibraryLink) as link:
            link.origin, link.media, link.changes, link.short = base, None, [], None
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
