#!/usr/bin/env python3
"""Use the movie and series action row to choose a file and tracks before playing."""
import http.server
import json
import os
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import add_tracks, media, setup
from test_version_switch import VersionLink


class Titles(VersionLink):
    def do_GET(self):
        url = urlsplit(self.path)
        if url.path.startswith("/api/v2/watch/"):
            link = self.server
            assert self.headers["X-Profile-Id"] == link.profile
            link.reads.append((url.path.split("/")[-1], parse_qs(url.query)))
            if link.offline:
                self.send_error(503)
                return
            if not link.ready.is_set():
                link.waiting.set()
                assert link.ready.wait(8)
            if link.reordered or link.only_resolution or link.unsupported:
                data = api(link.origin, self.path.removeprefix("/api/v2/"), headers=link.headers)
                for file in data["versions"]:
                    if link.reordered:
                        file["audio_tracks"].reverse()
                    if link.unsupported:
                        file["subtitle_tracks"].append(dict(language="eng", title="Legacy"))
                if link.only_resolution:
                    data["versions"] = [f for f in data["versions"] if f["resolution"] == link.only_resolution]
                    data.pop("playback_variants", None)
                reply = json.dumps(data).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(reply)))
                self.end_headers()
                return self.wfile.write(reply)
        super().dispatch()

    def write(self):
        path = urlsplit(self.path).path
        if "/audio-prefs/" in path or "/subtitle-prefs/" in path:
            assert self.headers["X-Profile-Id"] == self.server.profile
            self.server.writes.append((self.command, path.split("/")[-1]))
            if self.server.deny:
                self.rfile.read(int(self.headers.get("content-length", 0)))
                self.send_error(403)
                return
        super().dispatch()

    do_PUT = do_DELETE = write


def exercise(root, link):
    password, headers, movie, series = setup(link.origin)
    link.headers, link.reordered, link.only_resolution, link.unsupported = headers, False, None, False
    link.profile, link.reads, link.writes = headers["X-Profile-Id"], [], []
    link.deny = True
    libraries = {lib["type"]: lib["id"] for lib in api(link.origin, "user/libraries", headers=headers)["items"]}
    for lib in libraries.values():
        api(link.origin, f"library-playback-prefs/{lib}",
            dict(audio_language="eng", subtitle_language="eng", subtitle_mode="auto"), headers, method="PATCH")
    files = api(link.origin, "watch/" + movie, headers=headers)["versions"]
    small = min(files, key=lambda f: f["resolution"])
    first, second = api(link.origin, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"]

    def menu(buttons, label):
        mark = len(read_log())
        actions(buttons)
        wait_log("title-picker:" + label, 5, after=mark)
        wait_screen(.35)

    def picture(name):
        return " ".join(rendered_text(rig.shot(name), threshold="48%").split())

    def save(kind, buttons, target=movie, clear=False, accepted=True):
        mark = len(read_log())
        actions(buttons)
        scope = "movie" if target == movie else "series"
        wait_log(f"track-saved:{scope}:{kind}:ok={str(accepted).lower()}", after=mark)
        assert link.writes[-1] == ("DELETE" if clear else "PUT", target), link.writes
        wait_screen(.35)

    def play(title, episode="null", retry=False):
        mark = len(read_log())
        drive.tap("A" if retry else "X", .5)
        session, _ = rig.wait_player(mark, title, episode)
        wait_log("video-state:PLAYING", after=mark)
        rig.check_video("playing-" + str(len(link.starts)))
        log = read_log()[mark:]
        actions("Back")
        rig.check_stopped(session)
        wait_log("detail-actions:", after=mark)
        wait_screen(.4)
        return link.starts[-1], log

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    actions("Select")
    wait_log("detail-actions:")
    actions("Right " * 9 + "Left Left Left Select")
    text = picture("retry")
    assert "retry" in text and "couldn't load versions" in text and not link.starts, text
    link.offline = False
    menu("Select", "Version")
    assert link.reads[-1] == (movie, {"library_id": [str(libraries["movies"])]})
    text = subprocess.check_output(["tesseract", rig.shot("versions"), "stdout", "--psm", "11"], text=True).lower()
    assert all(f["resolution"].lower() in text for f in files), text
    actions("Down " * (1 + files.index(small)))
    assert "automatic" in picture("version-choice")
    actions("Select")
    assert not link.starts and not link.writes
    print("PASS a refused version lookup retries in the same library and choosing a file leaves the title open")
    menu("Right Select", "Audio")
    assert "save for this movie" in picture("movie-audio")
    save("Audio", "Down Down Select", accepted=False)
    assert all(f["effective_audio_track_index"] == 0 for f in api(link.origin, "watch/" + movie, headers=headers)["versions"])
    link.deny = False
    save("Audio", "Select")
    text = picture("audio-choice")
    assert "french" in text and small["resolution"].lower() in text and "720p" not in text, text
    menu("Right Select", "Subtitles")
    actions("Down")
    text = picture("automatic")
    assert "automatic: english" in text and "external" in text, text
    save("Subtitles", "Down Select")
    menu("Select", "Subtitles")
    save("Subtitles", "Up Select")
    assert "off" in picture("off") and not link.starts
    mark = len(read_log())
    link.only_resolution = "720p"
    drive.tap("X", .5)
    wait_log("player-failed:This version is no longer available.", after=mark)
    assert not link.starts
    link.only_resolution = None
    link.reordered = True
    mark = len(read_log())
    actions("Select")
    wait_log("player-failed:The tracks for this version changed.", after=mark)
    assert not link.starts
    link.reordered = False
    print("PASS a removed file and a reordered audio inventory stop stale choices before any playback request")
    request, log = play("Film", retry=True)
    assert str(request["file_id"]) == str(small["file_id"]) and request["allow_alternate_versions"] is False
    assert request["audio_track_index"] == 1 and request.get("subtitle_track_index") is None
    assert "selected-tracks:audio=1:subtitle=null" in log
    detail = api(link.origin, "watch/" + movie, headers=headers)
    assert detail["effective_subtitle_mode"] == "off" and all(f["effective_audio_track_index"] == 1 for f in detail["versions"])
    print("PASS the subtitle preview follows French audio, reopens on the current choice and explicit Off plays the pinned file")
    menu("Right " * 9 + "Left Left Select", "Audio")
    save("Audio", "Select", clear=True)
    text = picture("cleared")
    assert "automatic" in text and "french" not in text, text
    link.unsupported = True
    menu("Right Select", "Subtitles")
    text = rendered_text(rig.shot("auto-preview"), threshold="40%")
    assert "720p" in text and "unsupported format" in text, text
    save("Subtitles", "Down Down Down Select")
    link.unsupported = False
    # Auto must be able to pick another encode if the one we previewed goes away.
    link.only_resolution = small["resolution"]
    request, log = play("Film")
    link.only_resolution = None
    assert str(request["file_id"]) == str(small["file_id"])
    assert request.get("allow_alternate_versions") is not False and request["audio_track_index"] == 0
    assert request["subtitle_track_index"] == 1 and "selected-tracks:audio=0:subtitle=1" in log
    print("PASS clearing audio restores the library default, skips an unsupported subtitle and keeps Italian on a different Auto file")

    menu("Right " * 9 + "Left Left Left Select", "Version")
    actions("Down " * (1 + files.index(small)) + "Select")
    menu("Right Select", "Audio")
    save("Audio", "Down Down Select")
    mark = len(read_log())
    drive.tap("Y", .4)
    actions("Down Select")
    wait_log("versions-loaded:count=2", after=mark)
    drive.tap("Y", .4)
    actions("Down " * 5 + "Up Select")
    wait_log("track-preferences:movie:menu", after=mark)
    save("Audio", "Select Down Select")
    mark = len(read_log())
    actions("Back")
    wait_log("versions-loaded:", after=mark)
    actions("Back Back Back")
    request, log = play("Film")
    assert str(request["file_id"]) == str(small["file_id"]) and request["allow_alternate_versions"] is False
    assert request["audio_track_index"] == 0 and "selected-tracks:audio=0:subtitle=1" in log
    print("PASS a later preference in More supersedes the direct audio choice and preserves the pinned file")

    actions("Back")
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    link.ready.clear()
    before = len(link.writes)
    actions("Right " * 9 + "Left Left Select")
    assert link.waiting.wait(4)
    actions("Back Down Down Right Up Up")
    link.ready.set()
    wait_screen(.5)
    assert link.reads[-1][0] == first["content_id"]
    menu("Select", "Audio")
    assert link.reads[-1] == (second["content_id"], {"library_id": [str(libraries["series"])]})
    text = subprocess.check_output(["tesseract", rig.shot("episode"), "stdout", "--psm", "11"], text=True).lower()
    assert "e2" in text and "save for this series" in text and len(link.writes) == before, text
    save("Audio", "Down Down Select", series)
    request, log = play("Series", "S01E02")
    assert request["audio_track_index"] == 1 and "selected-tracks:audio=1:" in log
    assert request.get("allow_alternate_versions") is not False
    other = api(link.origin, "watch/" + first["content_id"], headers=headers)
    assert other["versions"][0]["effective_audio_track_index"] == 1
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS a cancelled track lookup cannot replace the next episode's choices; the selected episode plays with French audio")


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
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Titles) as link:
            link.origin, link.media, link.changes = base, None, []
            link.starts, link.refuse, link.offline = [], False, True
            link.release, link.ready, link.waiting = threading.Event(), threading.Event(), threading.Event()
            link.release.set()
            link.ready.set()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.ready.set()
                rig.stop_app()
                link.shutdown()
