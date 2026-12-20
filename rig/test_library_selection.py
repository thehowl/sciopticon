#!/usr/bin/env python3
"""Remember library choices across launches and profile switches on a disposable household."""
import http.server
import json
import os
import tempfile
import threading
from pathlib import Path

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


class LibraryLink(SlowLink):
    def do_GET(self):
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
    for folder, kind in (("cinema", "movies"), ("television", "series")):
        (root / "media" / folder).mkdir()
        api(base, "libraries", dict(name=folder.capitalize(), type=kind, paths=["/mnt/media/" + folder]), headers)
    libraries = api(base, "user/libraries", headers=headers)["items"]
    cinema = next(int(row["id"]) for row in libraries if row["name"] == "Cinema")

    def relaunch():
        rig.start_app(None)
        wait_log("shell:entered:Home")
        wait_log("home-loaded:")
        wait_log("library-tabs:count=4")
        wait_screen(.5)

    def switch(direction, viewer):
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Select")
        wait_log("profile-picker:count=2", after=mark)
        actions(direction + " Select")
        wait_log("profile-selected:" + viewer, after=mark)
        wait_log("home-loaded:", after=mark)
        wait_log("library-tabs:count=4", after=mark)
        wait_screen(.5)

    def grid(tab, count, choose_second=False):
        mark = len(read_log())
        if choose_second:
            actions("Up Right")
        else:
            drive.tap("RB", .5)
        prefix = f"library-loaded:{tab}:count="
        text = wait_log(prefix, after=mark)[mark:]
        first = int(text.split(prefix, 1)[1].split(":", 1)[0])
        assert first == count, (tab, "expected", count, "got", first)

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    wait_log("library-loaded:Movies:count=1")
    grid("Movies", 0, choose_second=True)
    grid("Shows", 1)
    grid("Shows", 0, choose_second=True)
    rig.stop_app()
    api(base, "profiles", dict(name="Guest"), headers)
    link.short = [row for row in libraries if int(row["id"]) != cinema]
    relaunch()
    assert link.short is None and "library-tabs:count=3" not in read_log()
    grid("Movies", 0)
    grid("Shows", 0)
    print("PASS a short response on restart is rechecked and both tabs reopen the selected libraries from Home")

    switch("Right", "Guest")
    grid("Movies", 1)
    grid("Shows", 1)
    switch("Left", "Test")
    grid("Movies", 0)
    print("PASS another viewer starts with the first library in each tab and leaves the original choices intact")

    def hide(ids):
        api(base, "settings/values/ui.disabled_library_ids?scope=profile", dict(value=ids), headers, method="PUT")

    mark = len(read_log())
    with rig.background_app():
        hide([cinema])
    wait_log("library-loaded:Movies:count=1", after=mark)
    rig.stop_app()
    hide([])
    relaunch()
    grid("Movies", 1)
    grid("Shows", 0)
    print("PASS a hidden selection is replaced permanently without changing the other tab")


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
