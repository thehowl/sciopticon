#!/usr/bin/env python3
"""Use real playback with a controlled mixed inventory and subtitle service."""
import http.server
import json
import os
import re
import subprocess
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
from test_titles import alternate_audio, media, setup


class SubtitleService(SlowLink):
    def dispatch(self):
        link = self.server
        path = urlsplit(self.path).path
        status = 200
        if path.endswith("/playback/start"):
            headers = {k: v for k, v in self.headers.items() if k.lower() not in ("connection", "host", "accept-encoding")}
            body = self.rfile.read(int(self.headers["Content-Length"]))
            req = urllib.request.Request(link.origin + self.path, data=body, headers=headers)
            with urllib.request.urlopen(req, timeout=15) as response:
                status, data = response.status, json.load(response)
            plan = data["playback_plan"]
            link.file = str(plan["source"]["media_file_id"])
            rows = [
                ("embedded", "hdmv_pgs_subtitle", "ita", "Bitmap"),
                ("embedded", "subrip", "eng", "Legacy"),
                ("embedded", None, "por", "Archive"),
                ("external", "ass", "spa", "Sidecar ASS"),
                ("embedded", "ass", "fra", "Signs"),
                ("external", "srt", "deu", "Film (2024).de.srt"),
                ("downloaded", "webvtt", "jpn", "Japanese (AI transcribed)"),
                ("downloaded", "subrip", "eng", "Dutch → English (AI) (translated)"),
            ]
            if link.unsupported_only:
                rows = rows[1:3]
            plan["subtitle"]["inventory"] = [
                dict(track_id=f"sub:{i}", combined_index=i, source=source, codec=codec, language=lang,
                     label=label, unplayable=label == "Legacy", delivery="sidecar", url=f"/api/v2/captions/{i}.vtt")
                for i, (source, codec, lang, label) in enumerate(rows)
            ]
        elif path.endswith("/subtitles/ai/status"):
            data = dict(enabled=True, transcribe_enabled=not link.unsupported_only)
        elif path.endswith("/subtitles/ai/quota"):
            link.checks += 1
            data = dict(limited=False) if link.remaining is None else dict(
                limited=True, limit=3, used=3 - link.remaining, remaining=link.remaining, period="week")
        elif path.endswith("/subtitles/ai/translate"):
            request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            link.requests.append(request)
            if request["kind"] != "translate" and link.remaining == 0:
                status, data = 429, dict(status=429, title="Transcription limit reached")
            else:
                job = dict(request, id=str(len(link.requests)), engine="", model="", status="pending", progress=0,
                           progress_message="", result_subtitle_id=None, created_at="", updated_at="")
                link.jobs.append(job)
                status, data = 202, dict(job=job, live_delivery_attached=False)
        elif path.endswith("/subtitles/ai/jobs"):
            data = dict(jobs=link.jobs)
        elif "/subtitles/ai/jobs/" in path:
            job_id = path.rsplit("/", 1)[1]
            link.polled.append(job_id)
            data = dict(job=next(job for job in link.jobs if job["id"] == job_id))
        else:
            return super().dispatch()
        reply = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)

    do_GET = do_POST = dispatch


def text(name, threshold="50%"):
    wait_screen(.4)
    shown = " ".join(rig.rendered_text(rig.shot(name), threshold=threshold).split())
    # Tesseract can read the capital I in AI as a lowercase L.
    return re.sub(r"\bal (jobs|translation|transcription)\b", r"ai \1", shown)


def check_phone_tracks(expected):
    if os.environ.get("SCIOPTICON_RIG_REMOTE") != "1":
        return
    from remote import phone
    mark = len(read_log())
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")
        state = receive()
        assert not state["isPlaying"]
        tracks = [row["trackId"] for row in state.get("subtitleTracks", [])]
        assert tracks == expected, tracks
    print("PASS the approved phone receives only playable subtitle IDs:", tracks)


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    library = next(item for item in api(link.origin, "user/libraries", headers=headers)["items"] if item["type"] == "movies")
    api(link.origin, f"library-playback-prefs/{library['id']}", dict(subtitle_mode="off"), headers, method="PATCH")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    mark = start()
    session, _ = rig.wait_player(mark, "Film")
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    check_phone_tracks([0, 3, 4, 5, 6, 7])
    pause = len(read_log())
    actions("Up Down Select")
    wait_log("playback-menu:Subtitles:", after=pause)
    shown = text("unplayable", threshold="39%")  # Dimmed rows use tertiary text.
    assert "legacy" in shown and "archive" in shown and shown.count("unsupported format") == 2, shown
    actions("Down " * 7 + "Select")
    wait_log("subtitle-tools:search=false:translate=true:transcribe=true:", after=pause)
    print("PASS the controller skips both a refused format and an unidentified embedded track")
    # Read unhighlighted text: OCR can skip the inverted active row.
    actions("Down Select Down Down Down Down")
    shown = text("sources")
    assert not any(word in shown for word in ("bitmap", "sidecar ass", "legacy", "archive")), shown
    assert "french" in shown and "signs" in shown and "german" in shown, shown
    assert "ai transcription" in shown and "ai translation" in shown, shown
    assert "film (2024)" not in shown and "dutch" not in shown, shown
    print("PASS translation lists embedded text and supported sidecars, with distinct AI track labels")
    actions("Up Up Up Up Select Select")
    assert not link.requests and link.checks == 0
    actions("Select Down Select")
    eventually(lambda: len(link.requests) == 1, 4)
    request, = link.requests
    assert request["kind"] == "translate" and request["source_index"] == 4 and request["source_language"] == "fr"
    assert request["session_id"] == session and request["media_file_id"] == link.file
    assert request["target_language"] == "en" and 0 <= request["start_position"] < 10
    print("PASS confirmation translates the original combined index despite four filtered tracks")
    actions("Back Down Down Select")
    shown = text("quota-empty")
    assert "limit reached" in shown and "week" in shown and "3" in shown and link.checks == 1, shown
    assert "transcribe and translate" not in shown and len(link.requests) == 1
    actions("Back")
    link.remaining = 2
    actions("Down Down Select")
    shown = text("quota-left")
    assert "2 of 3" in shown and "week" in shown and "transcribe and translate" in shown and link.checks == 2, shown
    actions("Select Down Select")
    eventually(lambda: len(link.requests) == 2, 4)
    second = link.requests[-1]
    assert second["kind"] == "transcribe" and second["source_index"] == 0 and not second["target_language"]
    assert second["source_language"] == "it"
    assert second["session_id"] == session and second["media_file_id"] == link.file
    print("PASS transcription quota blocks only audio jobs and refreshes on reopening without resuming video")
    link.remaining = None
    actions("Back Down Down Select")
    shown = text("unlimited")
    assert "limit" not in shown and "transcribe and translate" in shown and link.checks == 3, shown
    assert "english" in shown and shown.count("transcribe and translate") == 1, shown
    assert "isaac commentary" in shown and "aac mono" in shown and "5.1" in shown, shown
    actions("Down Select Down Select")
    eventually(lambda: len(link.requests) == 3, 4)
    third = link.requests[-1]
    assert third["kind"] == "transcribe_translate" and third["source_index"] == 0 and third["target_language"] == "en"
    assert third["source_language"] == "it"
    print("PASS unlimited transcription offers translation for Italian audio and skips English-to-English")
    link.remaining = 1
    actions("Back Down Down Select")
    eventually(lambda: link.checks == 4, 4)
    actions("Down Down Select")
    link.remaining = 0  # Another client took the last slot before confirmation.
    actions("Down Select")
    eventually(lambda: link.checks == 5, 4)
    shown = text("limit-changed")
    assert "limit reached" in shown and "week" in shown and "transcribe and translate" not in shown, shown
    assert len(link.requests) == 4 and len(link.jobs) == 3
    refused = link.requests[-1]
    assert refused["kind"] == "transcribe" and refused["source_index"] == 1 and refused["source_language"] == "en"
    assert not refused["target_language"] and refused["session_id"] == session
    assert "video-state:PLAYING" not in read_log()[pause:] and not link.changes
    mark = len(link.polled)
    actions("Back Back Back Back")
    eventually(lambda: len(link.polled) > mark, 4)
    assert set(link.polled[mark:]) == {"3"}, link.polled
    print("PASS the latest accepted job supersedes earlier jobs and survives a refused submission")
    actions("Back")
    wait_log("acknowledged=true", after=pause)
    wait_screen(.5)
    print("PASS a refused transcription refreshes the allowance without resubmitting")

    link.unsupported_only = True
    mark = start()
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    check_phone_tracks([])
    actions("Up Down Select Down Select")
    wait_log("subtitle-tools:search=false:translate=true:transcribe=false:", after=mark)
    actions("Down Down Down Down Down")
    shown = text("unsupported")
    assert "translate subtitles" not in shown and "transcribe audio" not in shown and "ai jobs" in shown, shown
    assert len(link.requests) == 4 and link.checks == 5
    actions("Back Back Back Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS no translation picker for an unsupported inventory; existing AI jobs remain accessible")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        alternate_audio(root / "media/movies")
        # A decoder can see this track even when Silo rejects the whole inventory.
        cue = root / "fallback.srt"
        cue.write_text("1\n00:00:00,000 --> 00:01:28,000\nDecoder track\n")
        for movie in (root / "media/movies").rglob("*.mkv"):
            out = root / "remux.mkv"
            subprocess.run(["ffmpeg", "-v", "error", "-i", movie, "-i", cue, "-map", "0", "-map", "1:s",
                            "-c", "copy", "-disposition:s:0", "0", out], check=True)
            out.replace(movie)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), SubtitleService) as link:
            link.origin, link.media, link.changes = base, None, []
            link.requests, link.jobs, link.polled, link.remaining = [], [], [], 0
            link.unsupported_only, link.checks = False, 0
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
