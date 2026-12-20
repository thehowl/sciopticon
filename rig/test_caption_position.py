#!/usr/bin/env python3
"""Measure caption positions on widescreen movies with and without encoded bars."""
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
from remote import phone
from test_buffering import SlowLink, setup_movie
from test_device_login import actions
from test_linux_tv import read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, server


class LetterboxLink(SlowLink):
    def do_POST(self):
        if not urlsplit(self.path).path.endswith(("/playback/start", "/replan")):
            return super().dispatch()
        # Supply the scan result for the generated movie. The server still
        # selects the file and delivers the actual video and subtitle.
        headers = {k: v for k, v in self.headers.items() if k.lower() not in
                   ("connection", "host", "accept-encoding", "content-length")}
        body = self.rfile.read(int(self.headers["Content-Length"]))
        request = urllib.request.Request(self.server.origin + self.path, data=body, headers=headers)
        with urllib.request.urlopen(request, timeout=15) as result:
            status, data = result.status, json.load(result)
        plan = data["playback_plan"]
        self.server.media = urlsplit(plan["stream"]["url"]).path
        plan["source"].update(letterbox_top_fraction=.10, letterbox_bottom_fraction=.16)
        payload = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def caption(name):
    wait_screen(.45)
    frame = rig.shot(name)
    # Only the caption is yellow. Read its extents even under a translucent HUD.
    rgb = subprocess.check_output(["convert", frame, "-gravity", "Center", "-crop", "360x+0+0",
                                   "-depth", "8", "rgb:-"])
    height = len(rgb) // (360 * 3)
    rows = [i // (360 * 3) for i in range(0, len(rgb), 3)
            if min(rgb[i], rgb[i + 1]) - rgb[i + 2] > 70]
    assert len(rows) > 250, (name, "caption missing")
    # Sample the gray picture beside the caption, away from its outline.
    picture = [y for y in range(height) if rgb[y * 360 * 3] > 64]
    return min(rows), max(rows), height, min(picture), max(picture) + 1


def exercise(root, base, link):
    password = setup_movie(base)
    user = api(base, "auth/login", dict(username="owner", password=password))
    headers = {"Authorization": "Bearer " + user["access_token"], "X-Silo-Device-Id": "test-display"}
    headers["X-Profile-Id"] = api(base, "profiles", headers=headers)["items"][0]["id"]
    movies, = api(base, "user/libraries", headers=headers)["items"]
    api(base, f"library-playback-prefs/{movies['id']}", dict(subtitle_language="eng", subtitle_mode="always"),
        headers, method="PATCH")
    key = "playback.subtitle_appearance"
    style = api(base, f"settings/values/effective?keys={key}", headers=headers)["items"][0]["value"]
    api(base, f"settings/values/{key}?scope=profile", dict(value=dict(style, fontColor="#ffff00", position="top")),
        headers, method="PUT")
    login(root / "app", f"http://127.0.0.1:{link.server_port}" if link else base, password)
    mark = start()
    assert "video-engine:mpv:" in read_log()[mark:]
    wait_log("hud-hidden", 10, after=mark)
    prefix = "encoded-" if link else "wide-"
    top, _, height, first, last = caption(prefix + "top")
    assert 0 < first < last < height
    assert abs(top - (first + .06 * (last - first))) < 20, (first, top)
    print(f"PASS Top starts at {top} inside the visible picture ({first}–{last})")
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request")
        wait_screen(.35)
        actions("Right Select")
        receive(matches=lambda s: s.get("subtitlePosition") == "top")

        def change(command, field, value):
            send("control", name=command, value=value)
            receive(matches=lambda s: s.get(field) == value)

        change("set_subtitle_position", "subtitlePosition", "lower-third")
        _, lower, *_ = caption(prefix + "lower")
        assert abs(lower - (last - .18 * (last - first))) < 20, (last, lower)
        change("set_subtitle_position", "subtitlePosition", "bottom")
        _, bottom, *_ = caption(prefix + "bottom")
        assert abs(bottom - .94 * height) < 20 and bottom > last, (height, bottom)
        print(f"PASS Lower third ends at {lower} inside the picture; Bottom uses the bar at {bottom}")

        change("set_subtitle_position", "subtitlePosition", "top")
        change("set_video_gravity", "videoGravity", "stretch")
        stretched, _, _, first, last = caption(prefix + "stretch")
        assert abs(stretched - (first + .06 * (last - first))) < 20 and stretched < top, stretched
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"])
        paused, *_ = caption(prefix + "paused-top")
        assert paused >= .19 * height, paused
        change("set_subtitle_position", "subtitlePosition", "bottom")
        _, raised, *_ = caption(prefix + "paused-bottom")
        assert .65 * height <= raised <= .78 * height, raised
        assert read_log()[mark:].count("player-started:") == 1 and "player-seek:" not in read_log()[mark:]
        print(f"PASS stretching moves Top to {stretched}; paused captions clear the title and controls ({paused}, {raised})")


def movie_test(encoded):
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        movie = root / "media/movies/Film (2024)/Film (2024).mp4"
        movie.parent.mkdir(parents=True)
        source = "color=gray:s=640x222:r=24:d=60,pad=640:300:0:30:black" if encoded else "color=gray:s=640x270:r=24:d=60"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", source,
                        "-f", "lavfi", "-i", "sine=frequency=210:duration=60",
                        "-c:a", "aac", "-c:v", "libx264", "-threads", "1", "-preset", "ultrafast", movie], check=True)
        movie.with_suffix(".en.srt").write_text("1\n00:00:00,000 --> 00:00:59,000\nHello Silo\n")
        with server(root / "media") as base:
            try:
                if not encoded:
                    return exercise(root, base, None)
                with http.server.ThreadingHTTPServer(("127.0.0.1", 0), LetterboxLink) as link:
                    link.origin, link.media, link.changes = base, None, ["unthrottled"]
                    threading.Thread(target=link.serve_forever, daemon=True).start()
                    try:
                        exercise(root, base, link)
                    finally:
                        link.shutdown()
            finally:
                rig.stop_app()


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    movie_test(encoded=True)
    movie_test(encoded=False)
