#!/usr/bin/env python3
"""Verify Watch Party shortcuts as the server's permissions and features change on Xvfb."""
import http.server
import json
import os
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


class PartyLink(SlowLink):
    def do_GET(self):
        if not urlsplit(self.path).path.endswith("/watch-together/capabilities"):
            return super().do_GET()
        link = self.server
        link.probes += 1
        if link.mode == "offline":
            self.send_error(503)
        else:
            data = dict(link.rooms, allowed=link.mode != "denied", staged_selection=link.mode != "join")
            if link.mode == "unsupported":
                data["socket_protocol"] = "unavailable"
            body = json.dumps(data).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        link.checked.set()


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    link.rooms = api(link.origin, "watch-together/capabilities", headers=headers)
    assert link.rooms["staged_selection"]
    link.mode, link.probes, link.checked = "host", 0, threading.Event()
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)

    def shortcuts(label, available):
        drive.tap("START", .4)
        text = rig.rendered_text(rig.shot("party-" + label), threshold="48%")
        assert "play from phone" in text and ("watch party" in text) == available, text
        actions("Back")

    def change(mode):
        link.checked.clear()
        with rig.background_app():
            link.mode = mode
        assert link.checked.wait(4), mode
        wait_screen(.5)

    shortcuts("default", True)
    actions("Select")
    wait_log("detail-actions:")
    actions("Right " * 4 + "Select")
    wait_log("party-hub:with-item=true", 5)
    assert "party-room:" not in read_log()
    actions("Back")
    wait_log("back:Detail")
    print("PASS compatible servers offer Watch Party by default; opening it does not create a room")

    change("join")
    mark = len(read_log())
    actions("Right " * 4 + "Select")
    wait_log("title-picker:Version", 5, after=mark)
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    shortcuts("join-only", True)
    change("offline")
    shortcuts("unreachable", True)
    # A permission check can also finish while a different shortcut is focused.
    drive.tap("START", .4)
    actions("Down Down Down")
    change("denied")
    mark = len(read_log())
    actions("Select")
    wait_log("navigate:Accounts", 5, after=mark)
    actions("Back")
    shortcuts("denied", False)
    change("host")
    shortcuts("restored", True)
    print("PASS join-only access hides title hosting; an outage keeps access and a refusal preserves menu focus")

    drive.tap("START", .4)
    actions("Down " * 5 + "Select")
    wait_log("party-hub:with-item=false")
    link.mode = "unsupported"
    mark = len(read_log())
    actions("Down " * 6 + "Select")
    wait_log("back:Shell", 5, after=mark)
    shortcuts("unsupported", False)
    change("host")
    print("PASS Refresh in the hub hides shortcuts when the server no longer supports rooms")

    drive.tap("START", .4)
    actions("Down Select " + "Down " * 4 + "Select")
    wait_log("watch-party:Available")
    actions("Select")
    wait_log("watch-party:Off")
    actions("Back Back")
    shortcuts("off", False)
    probes = link.probes
    rig.stop_app()
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_screen(.6)
    shortcuts("still-off", False)
    assert link.probes == probes
    print("PASS disabling Watch Party persists across relaunch and stops capability checks")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=12)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), PartyLink) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
