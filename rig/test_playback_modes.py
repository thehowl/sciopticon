#!/usr/bin/env python3
"""Check Next episode and Theme music on one device of a shared Silo profile."""
import http.server
import os
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, server
from test_titles import media, setup


NEXT = ("playback.next_up_enabled", "playback.auto_play_next")
THEME = ("ui.theme_music_enabled", "ui.theme_music_loop")


class SettingsLink(SlowLink):
    def change(self):
        path = urlsplit(self.path).path
        if "/settings/values/" in path:
            self.server.device = self.headers["X-Silo-Device-Id"]
            if path.rsplit("/", 1)[-1] == self.server.refuse:
                self.rfile.read(int(self.headers.get("Content-Length", 0)))
                return self.send_error(503)
        super().dispatch()

    do_PUT = do_DELETE = change


def exercise(root, link):
    base = link.origin
    password, headers, movie, series = setup(base)
    for item in (movie, series):
        assert api(base, "catalog/items/" + item, headers=headers)["themes"]["items"]
    # Older independent switches can leave autoplay enabled behind a disabled prompt.
    for key, value in zip(NEXT + THEME, (False, True, True, False)):
        api(base, f"settings/values/{key}?scope=profile", dict(value=value), headers, method="PUT")

    def check(keys, expected, scope="profile_device", device=None):
        for key, value in zip(keys, expected):
            settings = api(base, "settings/values/effective?keys=" + key,
                           headers={**headers, "X-Silo-Device-Id": device or link.device})
            saved, = settings["items"]
            assert (saved["scope"], saved["value"]) == (scope, value), (key, saved)

    def settings():
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Down Select")
        wait_log("navigate:Settings", after=mark)
        actions("Down " * 6 + "Select")
        wait_log("viewing-options", after=mark)

    def choose(sequence, result):
        mark = len(read_log())
        actions(sequence)
        wait_log(result, 5, after=mark)

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    actions("Select")
    wait_log("theme-playing:")
    wait_log("theme-ended", 8)
    assert "loop=false" in read_log() and "theme-looped:" not in read_log()
    actions("Back")
    print("PASS the profile's Once setting plays a real scanned theme to the end")

    settings()
    actions("Down Down Down Select")
    rig.shot("next-episode-off")
    link.refuse = NEXT[0]
    choose("Up Select", "mode-save:confirmed=false")
    check(NEXT[:1], (False,), "profile")
    check(NEXT[1:], (False,))
    assert "autoplay:true" not in read_log()
    rig.shot("next-episode-retry")
    link.refuse = None
    choose("Select Up Select", "mode-save:confirmed=true")
    check(NEXT, (True, False))
    check(NEXT, (False, True), "profile", "other-display")
    choose("Select Down Down Select", "playback-reset:requested=2:confirmed=true")
    check(NEXT, (False, True), "profile")
    print("PASS Ask retries a partial save, leaves the other display alone and restores both profile values")

    # No playback overrides left. From the end: Back, Refresh, Sizing, Buffering, Theme.
    actions("Down " * 25 + "Up Up Up Up Select")
    rig.shot("theme-once")
    choose("Down Select", "mode-save:confirmed=true")
    check(THEME, (True, True))
    check(THEME, (True, False), "profile", "other-display")
    mark = len(read_log())
    actions("Back Back Select")
    wait_log("theme-looped:", 9, after=mark)
    mark = len(read_log())
    actions("Back")
    wait_log("theme-paused", after=mark)
    print("PASS Loop repeats the original audio and leaving the title pauses it")

    settings()
    actions("Down " * 25 + "Up Up Up Up Select")
    choose("Up Up Select", "mode-save:confirmed=true")
    check(THEME, (False, False))
    mark = len(read_log())
    actions("Back Back Select")
    wait_log("detail-actions:", after=mark)
    wait_screen(1)
    assert "theme-playing:" not in read_log()[mark:]
    actions("Back")
    settings()
    actions("Down " * 25 + "Up Up Up Up Select")
    choose("Down Down Down Select", "playback-reset:requested=2:confirmed=true")
    check(THEME, (True, False), "profile")
    print("PASS Off silences the title and Use profile setting clears both theme overrides")

    actions("Back Back")
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:")
    mark = len(read_log())
    actions("Select")
    wait_log("theme-playing:", after=mark)
    wait_log("episodes-loaded:season=1:count=2", after=mark)
    actions("Back")
    wait_log("back:Shell", after=mark)
    print("PASS the restored profile setting plays a scanned series theme")

    mark = start()
    wait_log("next-ready:", after=mark)
    actions("Up")
    wait_log("video-state:PAUSED", after=mark)
    choose("Down " * 16 + "Up Select", "autoplay:true")
    check(NEXT, (True, True))
    assert "video-state:PLAYING" not in read_log()[read_log().rindex("video-state:PAUSED"):]
    actions("Back Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS a paused episode can re-enable autoplay when Up Next was off")

    settings()
    choose("Down Down Down Select Down Down Select", "mode-save:confirmed=true")
    check(NEXT, (False, False))
    actions("Back Back")
    mark = start()
    wait_log("next-ready:", after=mark)
    for _ in range(4):
        drive.tap("RB", .45)
    wait_log("player-ended:session=", 10, after=mark)
    wait_log("back:Shell", after=mark)
    wait_log("acknowledged=true", after=mark)
    events = read_log()[mark:]
    assert "up-next:early" not in events and events.count("player-started:session=") == 1
    print("PASS Off closes a regular episode at the end without a prompt or another playback")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=45)
        theme = root / "media/movies/Film (2024)/theme.mp3"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=210:duration=2",
                        "-b:a", "96k", theme], check=True)
        os.link(theme, root / "media/shows/Series (2024)/theme.mp3")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SettingsLink) as link:
            link.origin, link.media, link.refuse, link.changes = base, None, None, ["unthrottled"]
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
