#!/usr/bin/env python3
"""Check audiobook skip settings before and after a server upgrade."""
import http.server
import os
import re
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log
from test_server_features import api, media, server, setup


class OlderSettings(SlowLink):
    def do_GET(self):
        if self.server.upgraded:
            return super().do_GET()
        target = urlsplit(self.path)
        if target.path == "/api/v2/settings/contract":
            # No optional keys. Older servers reject an entire batch if one key is unknown.
            body = b'{"revision":8,"definitions":[]}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if target.path == "/api/v2/settings/values/effective":
            keys = parse_qs(target.query).get("keys", [])
            optional = ("player.video_skip_", "player.audiobook_skip_", "ui.theme_music_", "playback.next_up_enabled",
                        "ui.app_language")
            if any(key.startswith(optional) for key in keys):
                self.server.unsupported = True
                self.send_error(400)
                return
        super().do_GET()

    def change(self):
        if not self.server.upgraded and "/settings/values/playback.next_up_enabled" in self.path:
            self.server.unsupported = True
            return self.send_error(400)
        if "/settings/values/player.audiobook_skip_" in self.path:
            target = urlsplit(self.path)
            self.server.writes.append((target.path.rsplit("/", 1)[-1], parse_qs(target.query).get("scope")))
            if not self.server.upgraded:
                self.send_error(400)
                return
        super().dispatch()

    do_PUT = do_DELETE = change


def exercise(link):
    headers = setup(f"http://127.0.0.1:{link.server_port}")
    assert not link.unsupported, "A query included an optional key missing from the manifest"
    wait_log("viewing-settings:")
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 6 + "Select Down Down Select")
    rig.shot("legacy-next-episode")
    actions("Up Select")
    wait_log("autoplay:true")
    actions("Select Down Select")
    wait_log("autoplay:false")
    actions("Select Down Select")
    wait_log("playback-reset:requested=1:confirmed=true")
    assert not link.unsupported
    actions("Back Back")
    print("PASS the legacy Next episode control saves Auto-play and Ask using only the supported setting")
    drive.tap("RB", .5)
    drive.tap("RB", .5)
    wait_log("library-loaded:Audio:")
    drive.tap("X", .5)
    wait_log("audio-ready:part=1:chapters=2:")
    wait_log("video-state:PLAYING")
    drive.tap("X", .4)
    paused = wait_log("video-state:PAUSED")
    position = int(re.search(r"video-state:PAUSED:position_ms=(\d+)", paused)[1])
    # Chapters, Speed, Bookmarks, Sleep timer, Skip back, Skip forward.
    actions("Up Down Down Down Down Down Select Down Select Back")
    for button, delta in (("RB", 15000), ("LB", -10000)):
        mark = len(read_log())
        drive.tap(button, .5)
        log = wait_log("player-seek:position_ms=", after=mark)
        target = int(re.search(r"player-seek:position_ms=(\d+)", log[mark:])[1])
        assert abs(target - position - delta) < 500, (position, delta, target)
        position = target
    assert "video-state:PLAYING" not in read_log()[len(paused):]
    assert not link.unsupported and not link.writes, "A local skip interval was sent to the server"
    print("PASS old server loads viewing settings; paused taps use 15s forward and the default 10s back")

    # Restore the real server contract. Only the explicitly saved direction
    # should be offered, and only confirmation may change the profile.
    key = "player.audiobook_skip_forward_seconds"
    keys = {item["key"] for item in api(link.origin, "settings/contract", headers=headers)["definitions"]}
    if key not in keys:
        return
    actions("Back")
    wait_log("acknowledged=true")
    rig.close_window()
    rig.stop_app()
    link.upgraded = True
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log("viewing-settings:")
    rig.wait_screen(.55)
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 6 + "Select")
    wait_log("viewing-options")
    actions("Down " * (14 + int("playback.auto_skip_recap" in keys)) + "Select")
    rig.shot("import-confirm")
    actions("Select")
    assert not link.writes, "Saved skips were sent before confirmation"
    actions("Select Down Select")
    wait_log("audiobook-import:requested=1:unconfirmed=0")
    assert link.writes == [(key, ["profile"])], link.writes
    values = api(link.origin, "settings/values/effective?keys=" + key,
                 headers={**headers, "X-Silo-Device-Id": "other-display"})
    setting, = values["items"]
    assert setting["scope"] == "profile" and setting["value"] == 15
    print("PASS after an upgrade, Cancel sends nothing and confirmation copies only the saved direction")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        rig.DATA = Path(folder) / "app"
        root = Path(folder).resolve() / "media"
        media(root)
        with server(root) as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), OlderSettings) as link:
            link.origin, link.media, link.changes, link.unsupported = origin, None, [], False
            link.upgraded, link.writes = False, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(link)
            finally:
                rig.stop_app()
                link.shutdown()
