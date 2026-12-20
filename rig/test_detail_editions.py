#!/usr/bin/env python3
"""Choose a movie cut on the title row with two real encodes of its extended edition."""
import http.server
import json
import os
import secrets
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, eventually, server
from test_titles import media


class Editions(SlowLink):
    def reply(self, result, status=200):
        data = json.dumps(result).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.server.standard_only and urlsplit(self.path).path.startswith(("/api/v2/watch/", "/api/v2/catalog/items/")):
            result = api(self.server.origin, self.path.removeprefix("/api/v2/"), headers=self.server.headers)
            for key in ("versions", "playback_variants"):
                result[key] = [row for row in result.get(key, []) if not row.get("edition_key")]
            if self.server.history:
                result["user_data"] = self.server.history
            return self.reply(result)
        super().dispatch()

    def do_POST(self):
        if not urlsplit(self.path).path.endswith("/playback/start"):
            return super().dispatch()
        link = self.server
        body = json.loads(self.rfile.read(int(self.headers["content-length"])))
        link.starts.append(body)
        headers = {k: v for k, v in self.headers.items()
                   if k.lower() not in ("connection", "host", "accept-encoding", "content-length")}
        result = api(link.origin, self.path.removeprefix("/api/v2/"), body, headers)
        if link.substitute:
            plan = result["playback_plan"]
            plan["effective_media_file_id"] = plan["source"]["media_file_id"] = link.substitute
            link.rejected = plan.get("session_id") or result["session_id"]
        self.reply(result, 201)


def exercise(root, link):
    base = link.origin
    password = secrets.token_hex(8)
    owner = api(base, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    api(base, "profiles", dict(name="Test"), headers)
    headers["X-Profile-Id"] = api(base, "profiles", headers=headers)["items"][0]["id"]
    api(base, "libraries", dict(name="Movies", type="movies", paths=["/mnt/media/movies"]), headers)
    link.headers, link.standard_only, link.substitute, link.history = headers, False, None, None

    def movies():
        return [row["content_id"] for row in api(base, "catalog", headers=headers)["items"]]

    def watch(content):
        return api(base, "watch/" + content, headers=headers)

    eventually(lambda: sum(len(watch(id)["versions"]) for id in movies()) == 3)
    movie, *others = movies()
    for other in others:
        api(base, f"admin/items/{other}/merge", dict(into=movie), headers)
    detail = watch(movie)
    standard, extended = detail["playback_variants"]
    assert not standard.get("edition_key") and extended["edition_key"] == "extended"
    original, = standard["parts"][0]["versions"]
    versions = extended["parts"][0]["versions"]
    large, small = sorted(versions, key=lambda v: v["resolution"], reverse=True)

    def menu(buttons, label):
        mark = len(read_log())
        actions(buttons)
        wait_log("title-picker:" + label, 5, after=mark)
        wait_screen(.35)
        if label == "Edition":
            rig.shot("editions")

    def play(expected, name, pinned=False, select=False):
        mark = len(read_log())
        drive.tap("A" if select else "X", .5)
        session, at = rig.wait_player(mark, "Film")
        wait_log("video-state:PLAYING", after=mark)
        request = link.starts[-1]
        assert str(request["file_id"]) == str(expected["file_id"]), (request["file_id"], expected["file_id"])
        assert (request.get("allow_alternate_versions") is False) == pinned
        rig.check_video(name)
        return session, at

    def stop(session, advance=False):
        if advance:
            drive.tap("X", .4)
            for _ in range(4):
                drive.tap("RB", .35)
        mark = len(read_log())
        actions("Back")
        rig.check_stopped(session)
        wait_log("detail-actions:", after=mark)
        wait_screen(.5)

    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    actions("Select")
    wait_log("detail-actions:play=1:")
    # Work back from More so the optional Watch Party action can come and go.
    menu("Right " * 10 + "Left Left Left Select", "Edition")
    actions("Down Back")
    session, at = play(original, "standard")
    assert at == 0
    stop(session, advance=True)
    progress = watch(movie)["user_data"]
    assert progress["position_seconds"] >= 40 and str(progress["last_file_id"]) == str(original["file_id"])
    print("PASS cancelling an edition choice keeps the original cut and saves its own resume point")

    menu("Right " * 10 + "Left Left Left Select", "Edition")
    actions("Select")
    text = rendered_text(rig.shot("resume"), threshold="48%")
    assert "resume" in text and "start over" in text, text
    menu("Select", "Edition")
    actions("Down Select")
    text = rendered_text(rig.shot("extended"), threshold="48%")
    assert "extended" in text and "start over" not in text and "resume" not in text, text
    menu("Right Select", "Version")
    text = subprocess.check_output(["tesseract", rig.shot("versions"), "stdout", "--psm", "11"], text=True).lower()
    assert "standard" not in text and all(f["resolution"].lower() in text for f in versions), text
    actions("Down " * (1 + versions.index(small)) + "Select")
    assert len(link.starts) == 1
    session, at = play(small, "pinned", pinned=True)
    assert at == 0, at
    stop(session, advance=True)
    last = watch(movie)["user_data"]
    assert str(last["last_file_id"]) == str(small["file_id"]) and last["last_edition_key"] == "extended"
    print("PASS choosing Extended offers only its versions and starts the pinned smaller file from zero")

    menu("Right " * 10 + "Left Left Left Select", "Version")
    actions("Select")
    link.standard_only = True
    mark = len(read_log())
    drive.tap("X", .5)
    wait_log("player-failed:This edition is no longer available.", after=mark)
    assert len(link.starts) == 2
    link.standard_only = False
    link.substitute = original["file_id"]
    actions("Select")
    wait_log("player-failed:The server couldn't play the selected version.", after=mark)
    rig.check_stopped(link.rejected)
    assert "player-started:" not in read_log()[mark:]
    link.substitute = None
    print("PASS Automatic refuses a missing edition and stops a substituted cut before opening the decoder")
    session, at = play(large, "automatic", select=True)
    assert abs(at - (last["position_seconds"] * 1000 - 7000)) < 150, at
    stop(session, advance=True)
    saved = watch(movie)["user_data"]
    assert str(saved["last_file_id"]) == str(large["file_id"]) and saved["position_seconds"] >= 40
    print("PASS Automatic retries with the display-sized original in the selected edition without pinning a file")

    menu("Right " * 10 + "Left Left Left Select", "Version")
    actions("Down " * (1 + versions.index(small)) + "Select")
    session, at = play(small, "resume-other-encode", pinned=True)
    expected = round(saved["position_seconds"] * 1000) - 7000
    assert abs(at - expected) < 150, (at, expected)
    stop(session)
    menu("Right " * 10 + "Left Left Left Select", "Version")
    actions("Down " * (1 + versions.index(small)) + "Select")
    actions("Left " * 10 + "Right")
    session, at = play(small, "restart", pinned=True, select=True)
    assert at == 0
    link.standard_only = True
    mark = len(read_log())
    stop(session, advance=True)
    print(f"PASS Extended resumes another encode at {expected} ms after seven seconds of rewind; Start Over keeps it at zero")
    link.history = watch(movie)["user_data"]
    assert link.history["position_seconds"] >= 40 and link.history["last_edition_key"] == "extended"
    rig.shot("missing-cut")
    assert "detail-actions:play=1:" in read_log()[mark:]
    session, at = play(original, "remaining-cut")
    assert at == 0, at
    stop(session)
    mark = len(read_log())
    actions("Back")
    wait_log("library-loaded:Movies:", after=mark)
    session, at = play(original, "library")
    assert at == 0, at
    actions("Back")
    rig.check_stopped(session)
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS the title page and library ignore a removed edition's bookmark when playing the remaining cut")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        film = root / "media/movies/Film (2024)"
        next(film.glob("*.360p.mp4")).rename(film / "Film (2024) {edition-Extended}.360p.mp4")
        os.link(next(film.glob("*.720p.mp4")), film / "Film (2024) {edition-Extended}.720p.mp4")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Editions) as link:
            link.origin, link.media, link.changes = base, None, []
            link.starts = []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
