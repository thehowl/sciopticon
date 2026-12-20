#!/usr/bin/env python3
"""Change where captions are saved from a paused video with an approved phone."""
import http.server
import os
import re
import tempfile
import threading
from pathlib import Path

import test_linux_tv as rig
from remote import phone
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_playback_modes import SettingsLink
from test_server_features import api, server
from test_titles import media, setup


def exercise(root, link):
    base = link.origin
    password, headers, _, _ = setup(base)
    movies = next(i for i in api(base, "user/libraries", headers=headers)["items"] if i["type"] == "movies")
    api(base, f"library-playback-prefs/{movies['id']}", dict(subtitle_language="eng", subtitle_mode="always"),
        headers, method="PATCH")
    key = "player.subtitle_sync_ms"
    api(base, f"settings/values/{key}?scope=profile", dict(value=300), headers, method="PUT")

    def effective(setting, device):
        return api(base, f"settings/values/effective?keys={setting}",
                   headers={**headers, "X-Silo-Device-Id": device})["items"][0]

    def profile_delay():
        return effective(key, "other-display")["value"]

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    mark = start()
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    paused = len(read_log())

    def subtitles(ms):
        before = len(read_log())
        actions("Up Down Select")
        wait_log(f"subtitle-delay:decoder_ms={ms}", after=before)

    def later(ms):
        before = len(read_log())
        actions("Down Down Select")
        wait_log(f"subtitle-delay:ms={ms}", after=before)
        wait_log("viewing-settings:", after=before)
        actions("Down Down Down Select")  # Subtitle appearance

    def switch(profile):
        before = len(read_log())
        actions("Select Down Select")
        wait_log(f"subtitle-scope:profile={str(profile).lower()}:confirmed=true", 5, after=before)

    subtitles(300)
    later(400)
    assert profile_delay() == 300
    actions("Down " * 11 + "Select")
    rig.shot("use-profile")
    actions("Select")  # Cancel, then reopen on the same row.
    assert "subtitle-scope:" not in read_log()[paused:]
    switch(True)
    actions("Back Back Back")
    subtitles(300)
    print("PASS Cancel keeps device timing; using the profile restores its delay on the paused decoder")
    later(400)
    assert profile_delay() == 400
    actions("Down " * 11)
    switch(False)
    actions("Back Back Back")
    subtitles(400)
    later(500)
    # Clear the local style, but refuse to clear the timing override.
    # This leaves future edits on the device until the viewer retries.
    assert effective("playback.subtitle_appearance", link.device)["scope"] == "profile_device"
    link.refuse = key
    before = len(read_log())
    actions("Down " * 11 + "Select Down Select")
    wait_log("subtitle-scope:profile=false:confirmed=false", 5, after=before)
    rig.shot("scope-retry")
    assert effective("playback.subtitle_appearance", link.device).get("scope") != "profile_device"
    assert effective(key, link.device)["value"] == 500
    link.refuse = None
    actions("Back Back Back")
    subtitles(500)
    actions("Back Back")
    assert profile_delay() == 400
    print("PASS profile edits reach a second display; a partial reset keeps the device delay and permits a retry")

    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request")
        wait_screen(.35)
        actions("Right Select")
        state = receive()
        assert state["supportsSubtitleDelay"] and state["subtitleSyncMs"] == 500
        send("control", name="set_subtitle_sync_ms", milliseconds=700)
        receive(matches=lambda s: s["subtitleSyncMs"] == 700)
        if state["supportsSubtitlePosition"]:
            send("control", name="set_subtitle_position", value="top")
            receive(matches=lambda s: s.get("subtitlePosition") == "top")
        subtitles(700)
        actions("Down " * 5 + "Select " + "Down " * 11)
        # Controller navigation queues several state updates. Keep the
        # approved connection alive until we read through them below.
        send("pong")
        switch(True)
        assert effective(key, link.device)["scope"] == "profile"
        actions("Back Back Back")
        send("pong")
        subtitles(700)
        actions("Back Back")
        send("control", name="set_muted", enabled=True)
        updated = receive(matches=lambda s: s["isMuted"])
        assert updated["subtitleSyncMs"] == 700
        assert not state["supportsSubtitlePosition"] or updated.get("subtitlePosition") == "top"
        assert profile_delay() == 400 and not updated["isPlaying"]
        assert "video-state:PLAYING" not in read_log()[paused:] and "player-seek:" not in read_log()[paused:]
        assert read_log()[mark:].count("player-started:") == 1
        print("PASS temporary phone adjustments survive a scope change without saving, seeking or resuming")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        for path in (root / "media/movies").rglob("*.mp4"):
            path.with_suffix(".en.srt").write_text("1\n00:00:00,000 --> 00:01:17,000\nHello Silo\n")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SettingsLink) as link:
            link.origin, link.media, link.refuse, link.changes = base, None, None, ["unthrottled"]
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
