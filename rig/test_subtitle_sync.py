#!/usr/bin/env python3
"""Follow server subtitle timing changes after leaving playback options."""
import http.server
import json
import os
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
from test_server_features import api, eventually, server
from test_titles import media, setup
from test_version_switch import versions


class SyncLink(SlowLink):
    # Control the phase and outcome of the sync worker. Silo owns the actual
    # track, timing correction, cue delivery, video and playback session.
    def dispatch(self):
        link = self.server
        path = urlsplit(self.path).path
        if path.endswith("/control/ws-ticket"):
            self.send_error(404)  # Exercise the fallback when the socket is unavailable.
            return
        if link.reject_cues and path.endswith((".srt", ".vtt")):
            link.rejected.set()
            self.send_error(503)
            return
        listing = path.endswith("/sync")
        if "/subtitles/" not in path or (not listing and "/sync/external-" not in path) or self.command not in ("GET", "POST"):
            return super().dispatch()
        data = api(link.origin, path.removeprefix("/api/v2/"), headers=link.headers)
        if self.command == "POST":
            link.writes.append(path)
            link.job = dict(id=str(len(link.writes)), status="running", trigger="manual",
                            phase="analyzing", progress=.15, created_at=f"2026-01-01T10:00:0{len(link.writes)}Z")
        elif not listing:
            link.reads.append(path)
            link.polled.set()
        # A scan can already have started a job. Expose one consistent worker
        # history on the initial list, the confirmation and subsequent reads.
        track, = data["subtitles"] if listing else [data["subtitle"]]
        track["sync"] = link.job if link.writes and track["key"] == link.writes[-1].split("/")[-1] else None
        body = json.dumps(data).encode()
        self.send_response(202 if self.command == "POST" else 200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_GET = do_POST = dispatch


def retime(base, path, headers, offset):
    with urllib.request.urlopen(urllib.request.Request(base + path, headers=headers), timeout=8) as response:
        tag = response.headers["ETag"]
    timing = dict(offset_ms=offset, scale=1)
    data = api(base, path.removeprefix("/api/v2/") + "/timing", timing, {**headers, "If-Match": tag}, method="PUT")
    assert data["subtitle"]["timing"] == timing
    return timing


def check_caption(name, visible):
    # hud-hidden is emitted before the decoder's next frame is composited.
    # The outgoing gradient can still darken a visible caption.
    wait_screen(.35)
    frame = rig.shot(name)
    white = rig.run(["convert", str(frame), "-gravity", "South", "-crop", "18%x28%+0+0",
                     "-colorspace", "Gray", "-threshold", "75%", "-format", "%[fx:mean]", "info:"])
    assert (float(white.stdout) > .001) == visible, (name, white.stdout)


def exercise(root, link):
    password, link.headers, movie, _ = setup(link.origin)
    lib = next(i for i in api(link.origin, "user/libraries", headers=link.headers)["items"] if i["type"] == "movies")
    api(link.origin, f"library-playback-prefs/{lib['id']}", dict(subtitle_language="eng", subtitle_mode="always"),
        link.headers, method="PATCH")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    mark = start()
    assert ":subtitle=0" in read_log()[mark:]
    wait_log("hud-hidden", 10, after=mark)
    check_caption("original", True)
    # Automatic subtitle selection can replan once before the first frame.
    assert all(change["operation"] == "track_change" for change in link.changes)
    link.changes.clear()
    drive.tap("X", .4)
    wait_log("video-state:PAUSED", after=mark)

    def request(off=False):
        before = len(read_log())
        actions("Up Down Select")
        if not off:
            actions("Down Down")
            if not link.writes:
                actions("Select")
                wait_log("subtitle-delay:ms=100", after=before)
            else:
                wait_log("subtitle-delay:decoder_ms=100", after=before)
                if len(link.writes) == 2:
                    notice("track-synced", "synced", "60.0", threshold="40%")
        actions("Down Down Select")
        wait_log("subtitle-tools:search=false:translate=false:transcribe=false:sync=true", after=before)
        actions("Select")
        wait_log("subtitle-sync:tracks=1", after=before)
        count = len(link.writes)
        actions("Select Select")
        assert len(link.writes) == count  # Default is Cancel.
        actions("Select Down Select")
        eventually(lambda: len(link.writes) == count + 1, 4)
        if count == 0:
            notice("menu-progress", "listening to the audio", "15%")
        actions("Back Back Back Back")

    def notice(name, *words, threshold="50%"):
        wait_screen(.45)
        text = " ".join(rig.rendered_text(rig.shot(name), threshold=threshold).split())
        assert all(w in text for w in words), text

    paused = len(read_log())
    request()
    link.job.update(phase="matching", progress=.67)
    link.polled.clear()
    assert link.polled.wait(6), "Timing stopped updating when the menu closed"
    notice("progress", "syncing english subtitles", "67%", "matching")
    assert link.reads[-1] == link.writes[0]
    print("PASS confirmed sync keeps updating after the menu closes without a control socket")
    link.job.update(status="no_match")
    wait_log("subtitle-sync:Warning", 6, after=paused)
    notice("no-match", "match the audio", "release")
    assert "video-state:PLAYING" not in read_log()[paused:]
    assert not link.changes
    print("PASS a mismatched release leaves the paused video and its timing alone")

    request()
    assert link.writes[0] == link.writes[1]
    timing = retime(link.origin, link.writes[-1], link.headers, 60000)
    link.job.update(status="synced", result=timing)
    log = wait_log("subtitle-sync:Success", 10, after=paused)[paused:]
    assert log.count("subtitle-reload:") == 1 and "subtitle-reload:revision=1:ok=true" in log
    notice("synced", "subtitles synced", "60.0", threshold="40%")
    assert "video-state:PLAYING" not in read_log()[paused:]
    drive.tap("X", .4)
    wait_log("hud-hidden", 10, after=paused)
    check_caption("corrected", False)
    wait_log("subtitle-sync:hidden", 5, after=paused)
    assert "subtitles synced" not in rig.rendered_text(rig.shot("dismissed"), threshold="50%")
    assert read_log()[mark:].count("player-started:") == 1 and not link.changes
    print("PASS corrected server cues replace the playing track without a restart; the result disappears")

    drive.tap("X", .4)
    wait_log("video-state:PAUSED", after=paused)
    request()
    retry = len(read_log())
    link.reject_cues = True
    timing = retime(link.origin, link.writes[-1], link.headers, 58000)
    link.job.update(status="synced", result=timing)
    assert link.rejected.wait(6), "The player did not request the new captions"
    wait_log("subtitle-reload:revision=2:ok=false", 7, after=retry)
    wait_log("subtitle-sync:Warning", after=retry)
    notice("reload-failed", "new subtitle timing", "reload tracks")
    assert "subtitle-sync:Success" not in read_log()[retry:]
    assert "video-state:PLAYING" not in read_log()[retry:]
    assert read_log()[mark:].count("player-started:") == 1 and not link.changes
    print("PASS the 100 ms local delay survives sync; a rejected caption reload warns and keeps the pause")

    # Changing tracks replaces the decoder for this file. Keep following
    # the job, but don't turn subtitles back on when it finishes.
    link.reject_cues = False
    request()
    changed = len(read_log())
    actions("Up Down Select Up Select")
    wait_log("selected-tracks:audio=0:subtitle=null", after=changed)
    wait_log("video-state:PAUSED", after=changed)
    off = len(read_log())
    timing = retime(link.origin, link.writes[-1], link.headers, 61000)
    link.job.update(status="synced", result=timing)
    wait_log("subtitle-sync:Success", 7, after=off)
    notice("synced-off", "english subtitles synced")
    log = read_log()[changed:]
    assert "subtitle-reload:" not in log and "subtitle-artifact:" not in log and "video-state:PLAYING" not in log
    print("PASS sync follows a decoder replacement for the same file and respects subtitles Off")

    request(off=True)
    files = api(link.origin, "watch/" + movie, headers=link.headers)["versions"]
    first = link.writes[0].split("/")[-3]
    second, = [str(file["file_id"]) for file in files if str(file["file_id"]) != first]
    changed = versions()
    actions("Down Select" if str(files[0]["file_id"]) == first else "Up Select")
    wait_log("selected-tracks:audio=0:subtitle=null", after=changed)
    wait_log("video-state:PAUSED", after=changed)
    switched = len(read_log())
    link.polled.clear()
    link.job.update(status="no_match")
    assert not link.polled.wait(3.5), "Still polling the previous file"
    assert "subtitle-sync:Warning" not in read_log()[switched:]
    assert "syncing" not in rig.rendered_text(rig.shot("other-version"), threshold="50%")
    actions("Back")
    wait_log("acknowledged=true", after=switched)
    eventually(lambda: str(api(link.origin, "watch/" + movie, headers=link.headers)["user_data"]["last_file_id"]) == second, 5)
    print("PASS changing versions drops the previous file’s progress and stops polling its job")
    rig.stop_app()

    # Resume follows the last file selected. A timing change for the first
    # file must not affect the new session, even on the same movie.
    track, = api(link.origin, f"subtitles/{second}/sync", headers=link.headers)["subtitles"]
    path = f"/api/v2/subtitles/{second}/sync/{track['key']}"
    retime(link.origin, path, link.headers, 61000)
    login(root / "live", link.origin, password)
    mark = start()
    wait_log("playback-control:connected", after=mark)
    retime(link.origin, link.writes[-1], link.headers, 0)
    wait_log("hud-hidden", 10, after=mark)
    check_caption("before-reset", False)
    assert "subtitle-reload:" not in read_log()[mark:]
    retime(link.origin, path, link.headers, 0)
    wait_log("subtitle-sync:Info", 8, after=mark)
    # With the HUD gone the light test bars run alongside the text.
    notice("timing-updated", "subtitle timing updated", threshold="80%")
    check_caption("reset", True)
    log = read_log()[mark:]
    assert log.count("player-started:") == log.count("subtitle-reload:") == 1
    print("PASS a live timing reset restores the original cues without restarting playback")

    drive.tap("X", .4)
    wait_log("video-state:PAUSED", after=mark)
    reset = len(read_log())
    retime(link.origin, path, link.headers, 60000)
    wait_log("subtitle-reload:revision=2:ok=true", 8, after=reset)
    actions("Up Down Select Down Down Down Down Select")
    wait_log("subtitle-tools:search=false:translate=false:transcribe=false:sync=true", after=reset)
    actions("Select")
    wait_log("subtitle-sync:tracks=1", after=reset)
    actions("Down Select Select")
    key = path.removeprefix("/api/v2/")
    assert api(link.origin, key, headers=link.headers)["subtitle"]["timing"]["offset_ms"] == 60000
    actions("Select Down Select")
    wait_log("subtitle-reload:revision=3:ok=true", 8, after=reset)
    actions("Back Back Back Back")
    assert api(link.origin, key, headers=link.headers)["subtitle"]["timing"]["offset_ms"] == 0
    log = read_log()[reset:]
    assert log.count("subtitle-reload:") == 2 and "video-state:PLAYING" not in log and "player-started:" not in log
    print("PASS Cancel keeps server timing; confirming a reset reloads once despite the live notification")

    # Silo may coalesce events. Whichever requests the decoder sees, the
    # final timing must win and no superseded track may still be visible.
    burst = len(read_log())
    for offset in (59000, 0, 60000):
        retime(link.origin, path, link.headers, offset)
    wait_log("subtitle-reload:", 8, after=burst)
    drive.tap("X", .4)
    wait_log("hud-hidden", 10, after=burst)
    check_caption("latest", False)
    log = read_log()[burst:]
    assert "ok=false" not in log and "player-started:" not in log and "player-seek:" not in log
    actions("Back")
    wait_log("acknowledged=true", after=burst)
    print("PASS closely spaced timing edits leave only the latest cues without restarting or seeking")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        for path in (root / "media/movies").rglob("*.mp4"):
            path.with_suffix(".en.srt").write_text("1\n00:00:00,000 --> 00:00:48,000\nOriginal timing\n\n")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SyncLink) as link:
            link.origin, link.media, link.changes = base, None, []
            link.writes, link.reads, link.job = [], [], None
            link.polled = threading.Event()
            link.reject_cues, link.rejected = False, threading.Event()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
