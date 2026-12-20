#!/usr/bin/env python3
"""Save profile defaults before playback, separately from one-play track choices."""
import http.server
import os
import re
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
from test_titles import add_tracks, media, setup


class Preferences(SlowLink):
    def write(self):
        path = urlsplit(self.path).path
        if "/audio-prefs/" in path or "/subtitle-prefs/" in path:
            assert self.headers["X-Profile-Id"] == self.server.profile
            self.server.writes.append((self.command, path.split("/")[-1]))
            if self.server.refuse:
                self.rfile.read(int(self.headers.get("content-length", 0)))
                self.send_error(403)
                return
        super().dispatch()

    do_PUT = do_DELETE = write


def exercise(root, link):
    password, headers, movie, series = setup(link.origin)
    link.profile, link.writes, link.refuse = headers["X-Profile-Id"], [], True
    episodes = api(link.origin, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"]
    for lib in api(link.origin, "user/libraries", headers=headers)["items"]:
        language = "ita" if lib["type"] == "series" else "eng"
        api(link.origin, f"library-playback-prefs/{lib['id']}",
            dict(audio_language="eng", subtitle_language=language, subtitle_mode="auto"), headers, method="PATCH")

    def watch(content=movie):
        return api(link.origin, "watch/" + content, headers=headers)

    def tracks(target, steps):
        mark = len(read_log())
        drive.tap("Y", .45)
        actions(steps + " Select")
        wait_log("versions-loaded:", after=mark)
        wait_screen(.4)
        drive.tap("Y", .45)
        rig.shot(target + "-tracks")

    def preferences(target):
        mark = len(read_log())
        actions("Down Down Down Select")
        wait_log(f"track-preferences:{target}:menu", 4, after=mark)

    def save(target, kind, steps, success=True):
        mark = len(read_log())
        actions(steps)
        wait_log(f"track-saved:{target}:{kind}:ok={str(success).lower()}", after=mark)
        wait_screen(.4)

    def refresh(name):
        mark = len(read_log())
        actions("Back")
        wait_log("versions-loaded:", after=mark)
        wait_screen(.4)
        # Inactive menu values use the dimmer secondary text color.
        return rig.rendered_text(rig.shot(name), threshold="50%")

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    actions("Select")
    wait_log("detail-actions:")
    tracks("movie", "Down")
    preferences("movie")
    save("movie", "Audio", "Select Down Down Select", False)
    assert link.writes == [("PUT", movie)]
    assert all(v["effective_audio_track_index"] == 0 for v in watch()["versions"])
    rig.shot("save-refused")
    link.refuse = False
    save("movie", "Audio", "Select")
    save("movie", "Subtitles", "Down Select Down Down Select")
    text = refresh("movie-defaults")
    assert "automatic: french" in text and "automatic: english" in text and "external" in text, text
    detail = watch()
    assert all(v["effective_audio_track_index"] == 1 for v in detail["versions"])
    assert detail["effective_subtitle_track_signature"]["source"] == "external"
    assert link.writes == [("PUT", movie)] * 3 and "open-player:" not in read_log()
    print("PASS refused save, retry and external caption preference update both movie versions before playback")

    # A one-play override survives a refresh, even if a different default is saved.
    actions("Up Select Down Select Down Select")
    save("movie", "Subtitles", "Down Select Down Down Down Select")
    text = refresh("movie-override")
    assert "off" in text and "automatic: off" not in text, text
    actions("Up Up Up Select")
    wait_log("player-started:", 20)
    assert "selected-tracks:audio=1:subtitle=null" in read_log()
    detail = watch()
    assert len(link.writes) == 4 and detail["effective_subtitle_track_signature"]["source"] == "embedded"
    assert detail["effective_subtitle_language"] in ("it", "ita")
    print("PASS one-play Off survives a preference change and leaves the saved subtitle intact")

    wait_log("video-state:PLAYING")
    mark = len(read_log())
    drive.tap("START", .4)
    menu = wait_log("playback-menu:Playback:", after=mark)
    count = int(re.search(r"playback-menu:Playback:items=(\d+)", menu[mark:])[1])
    actions("Down " * (count - 4) + "Select")
    wait_log("track-preferences:movie:menu", after=mark)
    # The movie preference now puts Italian first, even with one-play Off.
    save("movie", "Subtitles", "Down Select Down Down Down Select")
    actions("Back")
    assert watch()["effective_subtitle_track_signature"]["source"] == "external"
    assert not any(key in read_log()[mark:] for key in ("player-started:", "player-replan:", "player-subtitle:",
                                                      "video-state:PLAYING", "selected-tracks:"))
    actions("Back Back")
    wait_log("acknowledged=true")
    wait_screen(.6)
    mark = len(read_log())
    actions("Select")
    log = wait_log("player-started:", 20, after=mark)
    assert "selected-tracks:audio=1:subtitle=0" in log[mark:] and len(link.writes) == 5
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    wait_screen(.6)
    print("PASS saving in playback leaves the paused session alone and takes effect on the next play")

    actions("Back")
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    actions("Down Down")
    wait_log("episode-focus:season=1:episode=1:")
    tracks("series", "Down Down")
    preferences("series")
    save("series", "Audio", "Select Down Down Select")
    # Italian is embedded (combined index 1). The English sidecar is index 0.
    save("series", "Subtitles", "Down Select Down Down Select")
    signature = watch(episodes[1]["content_id"])["effective_subtitle_track_signature"]
    assert signature["source"] == "embedded" and signature["language"] in ("it", "ita"), signature
    print("PASS the library's preferred language comes first when saving a series track")
    save("series", "Subtitles", "Select Down Select")
    text = refresh("series-defaults")
    assert "automatic: french" in text and "automatic: off" in text, text
    assert link.writes[-2:] == [("PUT", series)] * 2
    other = watch(episodes[1]["content_id"])
    assert other["versions"][0]["effective_audio_track_index"] == 1 and other["effective_subtitle_mode"] == "off"
    print("PASS episode preferences apply to the rest of the series")

    actions("Select")
    save("series", "Audio", "Select Select")
    save("series", "Subtitles", "Down Select Select")
    text = refresh("series-cleared")
    assert "automatic: english" in text, text
    assert link.writes[-2:] == [("DELETE", series)] * 2
    other = watch(episodes[1]["content_id"])
    assert other["versions"][0]["effective_audio_track_index"] == 0 and other["effective_subtitle_mode"] == "auto"
    assert watch()["versions"][0]["effective_audio_track_index"] == 1
    print("PASS clearing series choices restores library defaults and keeps the movie settings")

    mark = len(read_log())
    actions("Up Select Down Down Select Up Up Select")
    log = wait_log("player-started:", 20, after=mark)[mark:]
    assert "selected-tracks:audio=0:subtitle=1" in log and "auto-subtitle:" not in log
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS the first manual subtitle choice plays Italian using its original combined index")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        add_tracks(root / "media/movies")
        add_tracks(root / "media/shows")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Preferences) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
