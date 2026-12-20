#!/usr/bin/env python3
"""Change files during a movie with reordered audio and subtitle tracks."""
import http.server
import json
import os
import re
import tempfile
import threading
import urllib.request
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_remote_episode import episode_tracks
from test_server_features import api, server
from test_titles import media, setup


class VersionLink(SlowLink):
    def do_POST(self):
        if not urlsplit(self.path).path.endswith("/playback/start"):
            return super().dispatch()
        body = self.rfile.read(int(self.headers["content-length"]))
        self.server.starts.append(json.loads(body))
        if self.server.refuse:
            self.send_error(403)
            return
        headers = {k: v for k, v in self.headers.items() if k.lower() not in ("connection", "host", "accept-encoding")}
        request = urllib.request.Request(self.server.origin + self.path, data=body, headers=headers)
        with urllib.request.urlopen(request, timeout=15) as result:
            data = result.read()
            status = result.status
        if not self.server.release.is_set():
            self.server.waiting.set()
            self.server.release.wait(15)
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def versions():
    mark = len(read_log())
    actions("Up Down Down Down Select")
    wait_log("playback-menu:Version:items=2:", 4, after=mark)
    return mark


def exercise(root, link):
    password, headers, movie, _ = setup(link.origin)
    movies = next(lib["id"] for lib in api(link.origin, "user/libraries", headers=headers)["items"]
                  if lib["type"] == "movies")
    api(link.origin, f"library-playback-prefs/{movies}",
        dict(audio_language="eng", subtitle_language="eng", subtitle_mode="always"), headers, method="PATCH")
    api(link.origin, "settings/values/playback.max_bitrate_kbps?scope=profile", dict(value=6345), headers, method="PUT")
    files = api(link.origin, "watch/" + movie, headers=headers)["versions"]
    first, second = sorted(files, key=lambda v: v["resolution"], reverse=True)
    to_second, to_first = ("Down", "Up") if files[0] == first else ("Up", "Down")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    mark = start()
    initial, _ = rig.wait_player(mark, "Film")
    assert str(link.starts[0]["file_id"]) == str(first["file_id"])
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    for _ in range(4):
        drive.tap("RB", .38)
    position = int(re.findall(r"player-seek:position_ms=(\d+)", read_log()[mark:])[-1])
    assert position >= 40000  # Above the default resume-rewind threshold.
    versions()
    rig.shot("versions")
    actions("Select")
    assert len(link.starts) == 1 and "player-stop:" not in read_log()[mark:]
    print("PASS selecting the playing file leaves its session alone")

    # Both menus should open on English (second), one row below Italian.
    assert "selected-tracks:audio=1:subtitle=1" in read_log()[mark:]
    changed = len(read_log())
    actions("Up Select Up Select")
    audio = wait_log("player-audio:id=", after=changed)[changed:]
    assert "player-audio:id=-1" not in audio
    changed = len(read_log())
    actions("Up")
    drive.tap("LB", .35)  # Switch tabs instead of opening the row in Playback.
    wait_log("playback-menu:Subtitles:", after=changed)
    actions("Up Select")
    wait_log("selected-tracks:audio=0:subtitle=0", after=changed)
    print("PASS Audio and Subtitles open on the active tracks; moving up once selects Italian")
    wait_screen(.65)
    changed = versions()
    actions(to_second + " Select")
    replacement, at = rig.wait_player(changed, "Film")
    paused = wait_log("video-state:PAUSED", after=changed)[changed:]
    pick = link.starts[-1]
    assert replacement != initial and str(pick["file_id"]) == str(second["file_id"])
    assert pick["allow_alternate_versions"] is False and pick["bandwidth_cap_kbps"] == 6345
    assert abs(pick["start_position"] * 1000 - position) < 150 and abs(at - position) < 150, (at, position)
    assert "selected-tracks:audio=1:subtitle=1" in paused and "video-state:PLAYING" not in paused
    rig.check_stopped(initial)
    print(f"PASS paused switch at {at} ms pins the other file, keeps the cap and maps Italian tracks 0 → 1")

    changed = len(read_log())
    actions("Up Down Select Up Up Select")
    wait_log("selected-tracks:audio=1:subtitle=null", after=changed)
    wait_screen(.65)
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=changed)
    link.refuse = True
    changed = versions()
    actions(to_first + " Select")
    wait_log("video-state:PLAYING", after=changed)
    assert len(link.starts) == 3 and "player-stop:" not in read_log()[changed:]
    assert "player-started:" not in read_log()[changed:]
    print("PASS refused file keeps playing the previous session")

    link.refuse = False
    changed = versions()
    actions(to_first + " Select")
    last, at = rig.wait_player(changed, "Film")
    playing = wait_log("video-state:PLAYING", after=changed)[changed:]
    assert at >= position and "selected-tracks:audio=0:subtitle=null" in playing
    assert str(link.starts[-1]["file_id"]) == str(first["file_id"])
    rig.check_stopped(replacement)
    print(f"PASS playing switch at {at} ms keeps Italian audio and explicit subtitles Off")

    link.release.clear()
    changed = versions()
    actions(to_second + " Select")
    assert link.waiting.wait(10)
    drive.tap("X", .4)
    link.release.set()
    held, _ = rig.wait_player(changed, "Film")
    paused = wait_log("video-state:PAUSED", after=read_log().index("player-started:", changed))
    rig.check_stopped(last)
    assert "video-state:PLAYING" not in paused[changed:]
    print("PASS pause during a delayed start holds the new file")

    link.release.clear()
    link.waiting.clear()
    changed = versions()
    actions(to_first + " Select")
    assert link.waiting.wait(10)
    actions("Back")
    wait_log("back:Shell", after=changed)
    link.release.set()
    rig.check_stopped(held)
    log = wait_log("player-stop:", after=read_log().index("player-stop:", changed) + 1)[changed:]
    assert log.count("acknowledged=true") == 2 and "player-started:" not in log
    print("PASS leaving during the switch stops both sessions without reopening playback")
    engines = set(re.findall(r"video-engine:(\w+):", read_log()))
    backend = os.environ.get("SCIOPTICON_VIDEO_BACKEND")
    if backend in ("mpv", "vlc"):
        assert engines == {backend}, engines
    print("PASS player used throughout:", ", ".join(sorted(engines)))


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        episode_tracks(root / "media/movies")
        with server(root / "media") as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), VersionLink) as link:
            link.origin, link.media, link.changes = origin, None, ["unthrottled"]
            link.starts, link.refuse = [], False
            link.release, link.waiting = threading.Event(), threading.Event()
            link.release.set()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.release.set()
                rig.stop_app()
                link.shutdown()
