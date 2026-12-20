#!/usr/bin/env python3
"""Interrupt public Silo discovery and library refreshes independently on Xvfb."""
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


class InterruptedLink(SlowLink):
    def do_GET(self):
        link = self.server
        if self.path.endswith("/system/info") and "no-store" in self.headers.get("Cache-Control", ""):
            link.probes.append(any(key in self.headers for key in ("Authorization", "X-Profile-Id", "X-Profile-Token")))
            if link.offline:
                return self.send_error(503)
        if self.path.endswith("/user/libraries") and link.fail_list:
            link.refused.set()
            return self.send_error(503)
        super().do_GET()


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    libraries = api(link.origin, "user/libraries", headers=headers)["items"]
    movies = next(int(row["id"]) for row in libraries if row["name"] == "Movies")

    def hide(ids):
        api(link.origin, "settings/values/ui.disabled_library_ids?scope=profile",
            dict(value=ids), headers, method="PUT")

    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:count=1")

    mark = len(read_log())
    with rig.background_app():
        hide([movies])
        link.offline = link.fail_list = True
    assert link.refused.wait(5)
    wait_log("home-loaded:", 6, after=mark)
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:count=1", after=mark)
    print("PASS a new hidden-library preference applies even when the library list fails")
    wait_log("server-reachable:false", 5, after=mark)
    actions("Back Up")
    rig.shot("offline-retry")
    mark = len(read_log())
    hide([])
    link.offline = link.fail_list = False
    drive.tap("Y", .35)
    wait_log("server-reachable:true", 4, after=mark)
    wait_log("library-tabs:count=2", 5, after=mark)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:count=1", after=mark)
    rig.shot("restored-movies")
    print("PASS retry from navigation brings the hidden tab back without leaving the app")

    mark = len(read_log())
    with rig.background_app():
        link.refused.clear()
        link.offline = link.fail_list = True
    assert link.refused.wait(5)
    wait_log("server-reachable:false", 5, after=mark)
    assert "home-loaded:" not in read_log()[mark:]
    rig.shot("offline-movies")
    hide([movies])
    link.offline = link.fail_list = False
    wait_log("home-loaded:", 13, after=mark)
    wait_log("server-reachable:true", after=mark)
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:", after=mark)
    print("PASS automatic reconnection keeps the last library until Silo confirms a change")

    mark = len(read_log())
    with rig.background_app():
        hide([])
        link.refused.clear()
        link.fail_list = True
    assert link.refused.wait(5)
    wait_log("server-reachable:true", 5, after=mark)
    wait_log("library-tabs:count=1", 5, after=mark)
    link.fail_list = False
    wait_log("library-tabs:count=2", 25, after=mark)
    assert "server-reachable:false" not in read_log()[mark:]
    assert "home-loaded:" not in read_log()[mark:]
    print("PASS a failed library read retries even when public discovery stays healthy")

    mark = len(read_log())
    with rig.background_app():
        link.offline = True
    wait_log("server-reachable:false", 5, after=mark)
    wait_log("library-tabs:count=2", 5, after=mark)
    drive.tap("LB", .5)
    wait_log("library-loaded:Movies:", after=mark)
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=mark)
    before = len(link.probes)
    wait_screen(8.5)
    assert len(link.probes) == before
    rig.check_video("playing-during-outage")
    assert all(ok for ok, _, _ in rig.TESTS)
    link.offline = False
    actions("Back")
    wait_log("server-reachable:true", 5, after=mark)
    assert len(link.probes) > before and not any(link.probes)
    print("PASS fresh checks are anonymous, stop during playback and resume on return")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=45)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), InterruptedLink) as link:
            link.origin, link.media, link.changes = base, None, []
            link.offline, link.fail_list, link.probes, link.refused = False, False, [], threading.Event()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
