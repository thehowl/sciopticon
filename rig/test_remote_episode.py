#!/usr/bin/env python3
"""An approved phone must not keep advancing the last episode while the next video opens."""
import http.server
import os
import re
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from remote import phone
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


class DelayedVideo(SlowLink):
    def do_GET(self):
        if self.server.delay and urlsplit(self.path).path == self.server.media:
            self.server.waiting.set()
            self.server.release.wait(15)
        super().dispatch()


def episode_tracks(folder):
    # The same choices move from the second stream to the first in the next episode.
    cue = folder.parent / "cue.srt"
    cue.write_text("1\n00:00:00,000 --> 00:01:28,000\nTest captions\n")
    for path, languages in zip(sorted(folder.rglob("*.mp4")), [("eng", "ita"), ("ita", "eng")], strict=True):
        args = ["ffmpeg", "-v", "error", "-i", path, "-i", cue, "-map", "0:v",
                "-map", "0:a", "-map", "0:a", "-map", "1:s", "-map", "1:s", "-c", "copy"]
        for index, language in enumerate(languages):
            args.extend([f"-metadata:s:a:{index}", "language=" + language,
                         f"-metadata:s:s:{index}", "language=" + language])
        subprocess.run([*args, path.with_suffix(".mkv")], check=True)
        path.unlink()
    cue.unlink()


def check_stream(name, width, audio, subtitles):
    # Read the controls over the picture, independently of the phone's
    # track list. Audio can change locally without a new server plan.
    wait_screen(.65)
    text = rig.rendered_stream_info(name)
    assert str(width) in text and "264" in text and "aac" in text, text
    assert re.findall("english|italian", text) == [audio, subtitles], text
    print(f"PASS {name}: playback controls show {width}px video, {audio} audio and {subtitles} subtitles")


def check_preview(send, receive):
    # The paused 16:9 picture has bars on the Deck. Change both sizing and
    # subtitle placement from the phone while Up Next owns the screen.
    def caption(name, x, y):
        wait_screen(.45)
        frame = rig.shot(name)
        width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
        # Stay clear of the white patch in the lower left of the test video.
        span = width // 12
        crop = f"{span}x{height // 9}+{int(width * x) - span // 2}+{int(height * y)}"
        gray = subprocess.check_output(["convert", frame, "-crop", crop, "-depth", "8", "gray:-"])
        rows = [i // span for i, pixel in enumerate(gray) if pixel > 210]
        assert len(rows) > 40, (name, len(rows))
        return frame, width, height, max(rows) - min(rows) + 1

    mark = len(read_log())
    actions("Down")
    _, _, _, small = caption("preview-top", .225, .28)
    send("control", name="set_video_gravity", value="stretch")
    receive(matches=lambda s: s["videoGravity"] == "stretch")
    send("control", name="set_subtitle_position", value="bottom")
    receive(matches=lambda s: s["subtitlePosition"] == "bottom")
    caption("preview-bottom", .225, .50)
    actions("Back")
    frame, width, height, _ = caption("restored-bottom", .5, .65)
    if height > width * 9 / 16:
        # The red bar now extends through the original black top margin.
        red, green, _ = rig.pixel(frame, int(width * .78), int(height * .04))
        assert red > green + 20, (red, green)
    send("control", name="set_subtitle_position", value="top")
    receive(matches=lambda s: s["subtitlePosition"] == "top")
    _, _, _, full = caption("restored-top", .5, .18)
    assert 0.4 * full <= small <= 0.75 * full, (small, full)
    assert not any(e in read_log()[mark:] for e in ("player-started:", "player-seek:", "video-state:PLAYING"))
    print("PASS Up Next keeps captions inside the video and restores the phone's latest sizing and position")


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    shows = next(lib["id"] for lib in api(link.origin, "user/libraries", headers=headers)["items"]
                 if lib["type"] == "series")
    api(link.origin, f"library-playback-prefs/{shows}",
        dict(audio_language="eng", subtitle_language="eng", subtitle_mode="always"), headers, method="PATCH")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    wait_screen(.5)
    actions("Select")
    wait_log("player-started:", 20)
    wait_log("video-state:PLAYING")
    wait_log("next-ready:season=1:episode=2")
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request")
        wait_screen(.35)
        actions("Right Select")
        first = receive(matches=lambda s: s["hasNextEpisode"] and not s["isLoading"])
        assert "selected-tracks:audio=0:subtitle=0" in read_log()
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"])
        check_stream("first", 640, "english", "english")
        mpv = "video-engine:mpv:" in read_log()
        assert first.get("supportsSubtitlePosition") == mpv, first.get("supportsSubtitlePosition")
        if mpv:
            assert first.get("subtitlePosition") == "bottom"
            for value, expected in (("lower-third", "lower-third"), ("90", "bottom"), (".7", "lower-third"), ("top", "top")):
                send("control", name="set_subtitle_position", value=value)
                receive(matches=lambda s: not s["isPlaying"] and s.get("subtitlePosition") == expected)
            rig.shot("position-top")
            print("PASS approved phone positions text captions at the lower third, bottom and top while paused")
            check_preview(send, receive)
        else:
            assert first.get("subtitlePosition") is None
            send("control", name="set_subtitle_position", value="top")
            assert receive("error", skip_state=True)["code"] == "command_failed"
            print("PASS VLC declines unsupported subtitle positioning")
        for kind in ("audio", "subtitle"):
            track, = [t for t in first[kind + "Tracks"] if "Italian" in t["title"]]
            send("control", name="select_" + kind + "_track", trackId=track["trackId"])
            receive(matches=lambda s: not s["isLoading"] and s.get("selected" + kind.title() + "TrackId") == track["trackId"])
            check_stream(kind, 640, "italian", "english" if kind == "audio" else "italian")
        assert "selected-tracks:audio=1:subtitle=1" in read_log()
        if mpv:
            receive(matches=lambda s: not s["isLoading"] and s.get("subtitlePosition") == "top")
        print("PASS approved phone changes English audio and captions to Italian before advancing")
        mark = len(read_log())
        link.delay = True
        send("control", name="play_next")
        try:
            assert link.waiting.wait(12), "Second episode didn't request video"
            preparing = receive(matches=lambda s: s.get("sessionId") != first["sessionId"])
            assert preparing["isLoading"] and not preparing["isPlaying"]
            assert preparing["contentId"] != first["contentId"] and preparing["currentTime"] < .5
            assert preparing["duration"] > 0 and not preparing["isBuffering"]
            assert not preparing["audioTracks"] and not preparing["subtitleTracks"]
            assert not preparing.get("supportsSubtitlePosition") and preparing.get("subtitlePosition") is None
            assert "player-started:" not in read_log()[mark:]
            print("PASS approved phone shows the next episode loading before its first frame")
        finally:
            link.release.set()
        state = receive(matches=lambda s: not s["isLoading"] and s["isPlaying"])
        assert state["sessionId"] == preparing["sessionId"] and state["audioTracks"]
        if mpv:
            assert state["subtitlePosition"] == "top"
            print("PASS mpv retains temporary subtitle position through track changes and the next episode")
        for kind in ("audio", "subtitle"):
            selected = state.get("selected" + kind.title() + "TrackId")
            track, = [t for t in state[kind + "Tracks"] if t["trackId"] == selected]
            assert "Italian" in track["title"], (kind, track["title"])
        assert "selected-tracks:audio=0:subtitle=0" in read_log()[mark:]
        check_stream("playing-next", 1280, "italian", "italian")
        receive(matches=lambda s: s["isPlaying"] and s["currentTime"] > state["currentTime"] + .5)
        print("PASS next episode keeps Italian audio and captions when both track orders change")
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"] and not s["isLoading"])
        send("control", name="stop")
        wait_log("remote:stopped", after=mark)
        print("PASS the same phone can pause and stop the next episode after its first frame")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        episode_tracks(root / "media/shows")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), DelayedVideo) as link:
            link.origin, link.media, link.changes = base, None, ["unthrottled"]
            link.delay = False
            link.waiting, link.release = threading.Event(), threading.Event()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.release.set()
                rig.stop_app()
                link.shutdown()
