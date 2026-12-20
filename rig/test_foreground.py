#!/usr/bin/env python3
"""Change profile settings from a second client while Sciopticon is in the background on Xvfb."""
import http.server
import os
import tempfile
import threading
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import media, setup


class SettingsLink(SlowLink):
    def do_GET(self):
        if self.server.unavailable and ("playback.intro_skip_mode" in self.path or
                                        "ui.disabled_library_ids" in self.path or self.path.endswith("/profiles")):
            self.send_error(503)
            if "playback.intro_skip_mode" in self.path:
                self.server.failed.set()
            return
        super().do_GET()

    def end_headers(self):
        super().end_headers()
        # Hold a real response after Silo has already resolved the old preferences.
        if self.server.delay and "/settings/values/effective?" in self.path and "playback.intro_skip_mode" in self.path:
            self.server.delay = False
            self.server.started.set()
            assert self.server.release.wait(10)


def exercise(root, link):
    base = link.origin
    password, headers, _, _ = setup(base)
    (root / "media" / "empty").mkdir()
    api(base, "libraries", dict(name="Empty", type="movies", paths=["/mnt/media/empty"]), headers)
    libraries = api(base, "user/libraries", headers=headers)["items"]
    ids = {row["name"]: int(row["id"]) for row in libraries}

    def setting(key, value):
        api(base, f"settings/values/{key}?scope=profile", dict(value=value), headers, method="PUT")

    def hide(names):
        setting("ui.disabled_library_ids", [ids[name] for name in names])
        # A profile preference doesn't remove the libraries from the server response.
        assert {int(row["id"]) for row in api(base, "user/libraries", headers=headers)["items"]} == set(ids.values())

    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_log("images=false:overviews=false")
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:count=1")

    mark = len(read_log())
    with rig.background_app():
        hide(["Movies"])
        setting("catalog.hide_unwatched_episode_overviews", True)
        api(base, "profiles", dict(name="Guest"), headers)
    wait_log("library-loaded:Movies:count=0", 8, after=mark)
    wait_log("images=false:overviews=true", 8, after=mark)
    print("PASS switching back applies the viewer's library visibility and spoiler preferences")

    mark = len(read_log())
    with rig.background_app():
        hide([])
    wait_log("library-loaded:Movies:count=0", 8, after=mark)
    assert "library-loaded:Movies:count=1" not in read_log()[mark:]
    actions("Up Left Down")
    wait_log("library-loaded:Movies:count=1", after=mark)
    assert "viewing-settings:" not in read_log()[mark:]
    print("PASS restoring an earlier library keeps the selected library by ID and makes both reachable")

    mark = len(read_log())
    with rig.background_app():
        hide(["Movies", "Empty"])
    wait_log("home-loaded:", after=mark)
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:", after=mark)
    print("PASS hiding every movie library returns to Home and skips Movies")

    with rig.background_app():
        link.unavailable = True
    wait_screen(.65)
    mark = len(read_log())
    drive.tap("LB", .5)
    wait_log("tab:Home", after=mark)
    assert "tab:Movies" not in read_log()[mark:]
    drive.tap("START", .4)
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=1:profiles=2", 5, after=mark)
    wait_screen(.5)
    rig.shot("cached-profile-count")
    actions("Back")
    wait_log("back:Shell", after=mark)
    print("PASS Accounts and servers keeps the saved household size while Silo cannot list profiles")

    link.unavailable = False
    mark = len(read_log())
    drive.tap("START", .4)
    actions("Select")
    wait_log("navigate:Profiles", after=mark)
    assert "navigate:AddProfile" not in read_log()[mark:]
    print("PASS an outage keeps the last library visibility and household menu")
    wait_screen(.6)
    actions("Right Select")
    wait_log("profile-selected:Guest", after=mark)
    wait_log("images=false:overviews=false", after=mark)
    wait_log("home-loaded:", after=mark)
    drive.tap("RB", .6)
    wait_log("library-loaded:Movies:count=1", after=mark)
    print("PASS the new viewer appears in Switch profile and has separate preferences and library tabs")

    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings", after=mark)
    actions("Down " * 6 + "Select")
    wait_log("viewing-options", after=mark)
    mark = len(read_log())
    with rig.background_app():
        link.unavailable = True
    assert link.failed.wait(5)
    wait_screen(.5)
    assert "viewing-settings:" not in read_log()[mark:]
    with rig.background_app():
        link.unavailable = False
        link.delay = True
    try:
        assert link.started.wait(5)
        actions("Select Down Select")
        wait_log("intro=always:credits=false", 5, after=mark)
    finally:
        link.release.set()
    wait_screen(.5)
    assert "intro=ask:" not in read_log()[mark:]
    print("PASS a failed check retries on return and a slow refresh cannot undo a new device preference")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=45)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SettingsLink) as link:
            link.origin, link.media, link.changes = base, None, []
            link.unavailable, link.failed = False, threading.Event()
            link.delay, link.started, link.release = False, threading.Event(), threading.Event()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
