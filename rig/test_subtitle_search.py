#!/usr/bin/env python3
"""Use real selectable captions with controlled provider search and ready events."""
import base64
import hashlib
import http.server
import json
import os
import struct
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
from test_subtitle_sync import check_caption
from test_titles import media, setup


class SearchLink(SlowLink):
    def control(self):
        assert "silo.ticket.rig" in self.headers["Sec-WebSocket-Protocol"]
        self.protocol_version = "HTTP/1.1"
        self.send_response(101)
        challenge = self.headers["Sec-WebSocket-Key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        self.send_header("Sec-WebSocket-Accept", base64.b64encode(hashlib.sha1(challenge.encode()).digest()).decode())
        self.send_header("Sec-WebSocket-Protocol", "silo.playback-control.v2")
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.end_headers()
        self.close_connection = True
        self.server.channel = self.wfile
        self.connection.settimeout(60)
        try:
            while frame := self.connection.recv(8192):
                if frame[0] & 15 == 8:
                    break
        except (ConnectionResetError, TimeoutError):
            pass

    def dispatch(self):
        link = self.server
        path = urlsplit(self.path).path
        status = 200
        if path.endswith("/control/ws-ticket"):
            data = dict(ticket="rig", expires_in=20, max_connection_seconds=125, protocol="silo.playback-control.v2")
        elif path.endswith("/control/ws"):
            return self.control()
        elif path.endswith("/replan") and link.refuse:
            self.rfile.read(int(self.headers["Content-Length"]))
            self.send_error(403)
            return
        elif path.endswith("/playback/start"):
            headers = {k: v for k, v in self.headers.items() if k.lower() not in ("connection", "host", "accept-encoding")}
            body = self.rfile.read(int(self.headers["Content-Length"]))
            req = urllib.request.Request(link.origin + self.path, data=body, headers=headers)
            with urllib.request.urlopen(req, timeout=15) as response:
                status, data = response.status, json.load(response)
            plan = data["playback_plan"]
            link.file = str(plan["source"]["media_file_id"])
            # Withhold the real row until the provider returns it. Silo will
            # only accept a replan with its exact track identity and index.
            link.row, = plan["subtitle"]["inventory"]
            plan["subtitle"]["inventory"] = []
        elif path.endswith("/subtitles/providers/status"):
            data = dict(state="available", enabled=not link.transcribe, allowed=True, providers=["subdl", "opensubtitles"])
        elif path.endswith("/subtitles/search"):
            link.searches.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
            hit = dict(id="47", language="it", release_name="Festival cut", format="srt",
                       provider="subdl", score=97.5, hearing_impaired=True, downloads=264)
            data = dict(results=[dict(hit, release_name="", provider="opensubtitles", score=72,
                                      hearing_impaired=False, downloads=1), hit],
                        warnings=["One source timed out.", "Another source is busy."])
        elif path.endswith("/subtitles/download"):
            request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            link.downloads.append(request)
            data = dict(subtitle=dict(request, id="81", format="srt", created_at="2026-01-01T10:00:00Z"))
        elif path.endswith("/subtitles/ai/status"):
            data = dict(enabled=False, transcribe_enabled=link.transcribe)
        elif path.endswith("/subtitles/ai/quota"):
            data = dict(limited=False)
        elif path.endswith("/subtitles/ai/translate"):
            request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            link.job = dict(request, id="3", engine="", model="", status="running", progress=.37,
                            progress_message="Listening to speech", result_subtitle_id=None, created_at="", updated_at="")
            status, data = 202, dict(job=link.job, live_delivery_attached=False)
        elif path.endswith("/subtitles/ai/jobs"):
            older = dict(link.job, id="2", status="completed", progress=1, result_subtitle_id="82")
            data = dict(jobs=[older, link.job])
            link.listed.set()
        elif path.endswith("/subtitles/ai/jobs/3"):
            link.polls += 1
            data = dict(job=link.job.copy())
            if data["job"]["status"] in ("completed", "failed"):
                link.finished.set()
        elif path.endswith("/subtitles/ai/jobs/3/cancel"):
            link.cancels += 1
            link.job.update(status="cancelled")
            self.send_response(204)
            self.end_headers()
            return
        else:
            return super().dispatch()
        body = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_GET = do_POST = dispatch


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    lib = next(i for i in api(link.origin, "user/libraries", headers=headers)["items"] if i["type"] == "movies")
    api(link.origin, f"library-playback-prefs/{lib['id']}", dict(subtitle_language="ita", subtitle_mode="off"),
        headers, method="PATCH")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)

    def open_tools(transcribe=False):
        link.transcribe = transcribe
        link.changes.clear()
        mark = start()
        session, _ = rig.wait_player(mark, "Film")
        wait_log("playback-control:connected", after=mark)
        drive.tap("X", .5)
        wait_log("video-state:PAUSED", after=mark)
        paused = len(read_log())
        actions("Up Down Select Down Select")
        expected = "search=false:translate=false:transcribe=true:" if transcribe else "search=true:"
        wait_log("subtitle-tools:" + expected, after=paused)
        return session, paused

    session, paused = open_tools()
    actions("Select Select Down Select")  # Language opens on the active choice.
    wait_log("subtitle-results:count=2", after=paused)
    assert link.searches == [dict(media_file_id=link.file, languages=["it"])], link.searches
    print("PASS search opens on the library’s preferred Italian language with automatic captions off")
    actions("Down Down")
    shown = " ".join(rig.rendered_text(rig.shot("matches"), threshold="48%").split())
    assert "unnamed release" in shown and "festival cut" in shown and "97%" in shown, shown
    assert "sdh" in shown and "264 downloads" in shown and "1 download" in shown and "italian" in shown, shown
    assert "timed out" in shown and "busy" in shown, shown
    print("PASS search shows release, match score, language, SDH, downloads and both provider warnings")
    actions("Up Select Select")
    assert not link.downloads
    actions("Select Down Select")
    eventually(lambda: len(link.downloads) == 1, 5)
    assert link.downloads == [dict(media_file_id=link.file, provider="subdl", subtitle_id="47", language="it",
                                   release_name="Festival cut", score=97.5, hearing_impaired=True)]
    print("PASS Cancel keeps search focus; confirmation downloads exactly the chosen provider’s match")

    def ready(file, subtitle, *, key=None, envelope=None, owner=None, pin=None):
        row = dict(link.row, source="downloaded", label="Festival cut", sync_key=key)
        if pin:
            row["url"] += ("&" if "?" in row["url"] else "?") + f"downloaded_subtitle_id={pin}"
        payload = dict(file_id=file, session_id=owner or session, subtitle_id=subtitle, track=row)
        frame = json.dumps(dict(type="event", session_id=envelope or session, name="subtitle_ready", payload=payload)).encode()
        link.channel.write(b"\x81\x7e" + struct.pack("!H", len(frame)) + frame)

    ready(link.file, 81, envelope="another-session")
    ready(link.file, 81, owner="another-session")
    ready(str(int(link.file) + 99), 81)
    ready(link.file, 81, pin=82)
    wait_screen(.4)
    ready(link.file, 82, key="stored-81")  # Timing keys are opaque and do not identify downloads.
    wait_screen(.65)
    assert not link.changes and "player-started:" not in read_log()[paused:]
    ready(link.file, 81)
    loaded, _ = rig.wait_player(paused, "Film")
    assert loaded == session and len(link.changes) == 1
    wait_log("video-state:PAUSED", after=paused)
    log = read_log()[paused:]
    assert "selected-tracks:audio=0:subtitle=0" in log and "video-state:PLAYING" not in log
    drive.tap("X", .5)
    wait_log("hud-hidden", 10, after=paused)
    check_caption("selected", True)
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS only a matching ready event selects the downloaded captions and keeps the session paused")

    # Reverse the order: the row arrives before the current AI job finishes.
    # An older completed job already has an equally good language match.
    def transcribe():
        wait_screen(.6)
        link.listed.clear()
        link.finished.clear()
        session, paused = open_tools(transcribe=True)
        actions("Select Select Down Select")
        assert link.listed.wait(5)
        assert link.job["session_id"] == session and link.job["kind"] == "transcribe"
        return session, paused

    session, paused = transcribe()
    ready(link.file, 82)
    wait_screen(.5)
    ready(link.file, 83, key="opaque-timing-key")
    wait_screen(.5)
    assert not link.changes
    link.job.update(status="completed", progress=1, result_subtitle_id="83")
    loaded, _ = rig.wait_player(paused, "Film")
    assert loaded == session and len(link.changes) == 1
    wait_log("video-state:PAUSED", after=paused)
    assert "video-state:PLAYING" not in read_log()[paused:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS an early ready event waits for this viewer’s job to finish before selecting the track")

    wait_screen(.6)
    session, paused = open_tools()
    actions("Down Select")
    wait_log("subtitle-results:count=2", after=paused)
    actions("Down Select Down Select")
    eventually(lambda: len(link.downloads) == 2, 5)
    wait_screen(5.5)
    shown = " ".join(rig.rendered_text(rig.shot("missing-track"), threshold="48%").split())
    assert "saved on the server" in shown and "reload tracks" in shown, shown
    ready(link.file, 81, key="stored-81")
    wait_screen(.6)
    assert not link.changes and "player-started:" not in read_log()[paused:]
    print("PASS a missing ready event offers Reload tracks; delayed delivery leaves the current choice alone")

    link.refuse = True
    actions("Down Select")
    actions("Down Select Down Select")
    wait_log("player-subtitle:kept", 7, after=paused)
    assert len(link.downloads) == 3
    log = read_log()[paused:]
    assert "video-state:PLAYING" not in log and "player-failed:" not in log and "player-started:" not in log
    print("PASS refusal to select the new subtitle leaves the original video paused")

    link.refuse = False
    mark = len(read_log())
    actions("Up Down Select Down Down Select")
    wait_log("subtitle-tools:search=true:", after=mark)
    actions("Down Down Down Select")
    loaded, _ = rig.wait_player(mark, "Film")
    wait_log("video-state:PAUSED", after=mark)
    assert loaded == session and "selected-tracks:audio=0:subtitle=null" in read_log()[mark:]
    pick = len(read_log())
    actions("Up Down Select Down Select")
    loaded, _ = rig.wait_player(pick, "Film")
    wait_log("video-state:PAUSED", after=pick)
    assert loaded == session and "selected-tracks:audio=0:subtitle=0" in read_log()[pick:]
    assert len(link.downloads) == 3 and "video-state:PLAYING" not in read_log()[mark:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS Reload tracks keeps subtitles Off until the viewer selects the track manually")

    session, paused = transcribe()
    wait_screen(.4)
    shown = " ".join(rig.rendered_text(rig.shot("current-job"), threshold="48%").split())
    actions("Back Back Back Back")
    polls = link.polls
    eventually(lambda: link.polls > polls, 4)
    assert "37%" in shown and "listening to speech" in shown, shown
    assert "video-state:PLAYING" not in read_log()[paused:]
    link.job.update(status="completed", progress=1, result_subtitle_id="84")
    assert link.finished.wait(4), "The player stopped watching this job"
    ready(link.file, 82)
    wait_screen(.4)
    assert not link.changes
    ready(link.file, 84)
    loaded, _ = rig.wait_player(paused, "Film")
    wait_log("video-state:PAUSED", after=paused)
    assert loaded == session and len(link.changes) == 1
    assert "selected-tracks:audio=0:subtitle=0" in read_log()[paused:] and "video-state:PLAYING" not in read_log()[paused:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS transcription shows progress and still selects the correct result after leaving the menu")

    session, paused = transcribe()
    actions("Back Back Up Select")  # Explicitly keep subtitles Off.
    wait_log("player-subtitle:id=-1", after=paused)
    ready(link.file, 85)
    link.job.update(status="completed", progress=1, result_subtitle_id="85")
    wait_screen(2.5)
    assert not link.changes and "player-started:" not in read_log()[paused:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS choosing Off overrides a pending transcription even when Off was already selected")

    session, paused = transcribe()
    actions("Select Select")  # Cancel confirmation defaults to keeping the job running.
    assert not link.cancels
    actions("Select Down Select")
    eventually(lambda: link.cancels == 1, 4)
    actions("Back Back Back Back")
    ready(link.file, 86)
    link.job.update(status="completed", progress=1, result_subtitle_id="86")
    wait_screen(2.5)
    assert not link.changes and "video-state:PLAYING" not in read_log()[paused:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS confirmation cancels the submitted job once and ignores a late completion")

    session, paused = transcribe()
    link.job.update(status="completed", progress=1, result_subtitle_id="87")
    assert link.finished.wait(4), "The player must follow the submitted job even while showing recent jobs"
    wait_screen(.4)
    actions("Back Back Back Back")
    ready(link.file, 87)
    loaded, _ = rig.wait_player(paused, "Film")
    wait_log("video-state:PAUSED", after=paused)
    assert loaded == session and len(link.changes) == 1
    assert "video-state:PLAYING" not in read_log()[paused:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS leaving the jobs menu between completion and track delivery preserves the result")

    session, paused = transcribe()
    actions("Back Back Back")  # Stay in Playback.
    ready(link.file, 88)
    link.job.update(status="completed", progress=1, result_subtitle_id="88")
    assert link.finished.wait(4)
    wait_screen(.5)
    assert not link.changes and "player-started:" not in read_log()[paused:]
    actions("Select Up Select")  # Open Subtitles and keep Off.
    wait_log("player-subtitle:id=-1", after=paused)
    wait_screen(1)
    assert not link.changes
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS completion leaves another menu open and respects a later manual selection")

    session, paused = transcribe()
    actions("Back Back Back Back")
    drive.tap("X", .5)
    wait_log("video-state:PLAYING", after=paused)
    link.job.update(status="failed", error_message="No speech found")
    assert link.finished.wait(4)
    wait_screen(.5)
    shown = " ".join(rig.rendered_text(rig.shot("failed-job"), threshold="62%").split())
    assert "subtitles" in shown and "no speech found" in shown, shown
    assert not link.changes and "player-started:" not in read_log()[paused:]
    actions("Back")
    wait_log("acknowledged=true", after=paused)
    print("PASS a background job failure shows the server’s reason without interrupting playback")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        for path in (root / "media/movies").rglob("*.mp4"):
            path.with_suffix(".it.srt").write_text("1\n00:00:00,000 --> 00:01:28,000\nFestival cut\n\n")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SearchLink) as link:
            link.origin, link.media, link.changes = base, None, []
            link.searches, link.downloads = [], []
            link.transcribe, link.refuse, link.listed = False, False, threading.Event()
            link.finished = threading.Event()
            link.polls, link.cancels = 0, 0
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
