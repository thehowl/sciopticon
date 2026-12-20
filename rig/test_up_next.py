#!/usr/bin/env python3
"""Verify what Up Next actually shows and requests for an unstarted episode."""
import http.server
import json
import os
import subprocess
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, server
from test_titles import media, setup


class EpisodePreview(SlowLink):
    def do_PUT(self):
        if self.server.refuse and urlsplit(self.path).path.endswith("/settings/values/playback.auto_play_next"):
            self.rfile.read(int(self.headers["content-length"]))
            self.send_error(403)
            return
        super().dispatch()

    def do_POST(self):
        if not urlsplit(self.path).path.endswith("/shuffles"):
            return super().dispatch()
        request = json.loads(self.rfile.read(int(self.headers["content-length"])))
        result = api(self.server.origin, "shuffles", request, self.server.headers)
        result["next"].update(title="The Lighthouse", runtime=47, overview="A storm sweeps across the harbor.",
                              poster_url="/preview/shuffle.png", poster_is_episode_still=True,
                              user_state=None, position_seconds=None, machine_translated_fields=["overview"])
        self.reply(json.dumps(result).encode(), "application/json", 201)

    def do_GET(self):
        link = self.server
        path = urlsplit(self.path).path
        if path.endswith("/seasons/1/episodes"):
            result = api(link.origin, self.path.split("/api/v2/", 1)[1], headers=link.headers)
            second = result["items"][1]
            second.update(title="The Lighthouse", runtime=47, overview="A storm sweeps across the harbor. " * 12,
                          still_url=f"/preview/{link.scene}.png", still_is_episode_still=link.still,
                          user_data=link.state, machine_translated_fields=["overview"])
            self.reply(json.dumps(result).encode(), "application/json")
        elif path.endswith("/home/sections") and link.scene == "unknown":
            # A hidden episode still must not leak via the shelf or backdrop.
            cards = [dict(content_id=f"ep-{i}", type="episode", title="Episode", series_id=f"show-{i}",
                          series_title=title, season_number=1, episode_number=1,
                          backdrop_url="/preview/secret.png", backdrop_is_episode_still=True,
                          series_backdrop_url="/preview/parent.png")
                     for i, title in enumerate(("Lake", "River", "Valley", "Forest", "Canyon", "Ocean", "Mountain"))]
            row = dict(id="next", section_type="next_up", title="Up Next", items=cards + [cards[0]])
            self.reply(json.dumps(dict(sections=[row])).encode(), "application/json")
        elif path.startswith("/preview/"):
            link.requests.append(path)
            self.reply(link.parent if path == "/preview/parent.png" else link.image, "image/png")
        else:
            super().dispatch()

    def reply(self, body, kind, status=200):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def exercise(root, link):
    password, link.headers, _, _ = setup(link.origin)
    link.image = subprocess.check_output(["convert", "-size", "320x180", "xc:#f67a22", "png:-"])
    link.parent = subprocess.check_output(["convert", "-size", "320x180", "xc:#2466ee", "png:-"])
    link.requests = []
    link.refuse = True
    link.scene, link.still, link.state = "open", True, None
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    # Leave a movie on the shelf to exercise the shortest available layout.
    mark = start()
    drive.tap("RB", .5)
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")

    def check_preview(mark, name, image, overview):
        # VLC can report PLAYING before the first frame enables input.
        wait_log("player-started:", after=mark)
        wait_screen(.3)
        drive.tap("X", .4)
        wait_log("video-state:PAUSED", after=mark)
        assert f"/preview/{name}.png" not in link.requests
        actions("Down")
        wait_screen(.5)
        frame = rig.shot("next-" + name)
        # The same paused decoder should now fill the pane on the left.
        # Check the yellow, cyan and red bars at their scaled locations.
        width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
        y = int(height * (.42 if name == "shuffle" else .25))
        bars = [rig.pixel(frame, int(width * x), y) for x in (.13, .18, .32)]
        assert [tuple(c > 120 for c in sample) for sample in bars] == [
            (True, True, False), (False, True, True), (True, False, False)], (name, bars)
        assert (f"/preview/{name}.png" in link.requests) == image, (name, link.requests)
        # Verify the orange swatch reached the screen, including the native player's overlay.
        swatch = rig.run(["convert", str(frame), "-alpha", "off", "-fuzz", "4%", "-fill", "black", "+opaque", "#f67a22",
                          "-fill", "white", "-opaque", "#f67a22", "-format", "%[fx:mean]", "info:"])
        assert (float(swatch.stdout) > .01) == image, (name, swatch.stdout)
        if image:
            red, green, blue = rig.pixel(frame, width - 18, height // 6)
            assert 25 < red < 130 and red > green > blue, (red, green, blue)
        if name == "unknown":
            red, green, blue = rig.pixel(frame, width - 18, height // 6)
            assert 25 < blue < 130 and blue > green > red, (red, green, blue)
            for i in range(5):
                red, _, blue = rig.pixel(frame, int(width * (.13 + .183 * i)), int(height * .81))
                assert blue > 200 and red < 60, (i, red, blue)
        # Exclude the live picture: its color bars merge into the first
        # word of the adjacent description in full-screen OCR.
        details = root / "details.png"
        rig.run(["convert", frame, "-gravity", "East", "-crop", "59%x100%+0+0", "+repage", details])
        text = rendered_text(details)
        assert "lighthouse" in text and "47m" in text, text
        assert ("harbor" in text) == overview and ("translated" in text) == overview, text
        assert "player-play:" not in read_log()[mark:]
        print(f"PASS {name}: title and runtime, artwork={image}, translated description={overview}")

    def preview(name, image, overview, *, still=True, state=None):
        link.scene, link.still, link.state = name, still, state
        mark = start()
        wait_log("next-ready:season=1:episode=2", after=mark)
        wait_log("on-deck:count=" + ("7" if name == "unknown" else "1"), after=mark)
        check_preview(mark, name, image, overview)

    def relaunch(settings):
        rig.start_app(None)
        wait_log("home-loaded:")
        wait_log(settings)
        wait_screen(.65)
        drive.tap("RB", .5)
        drive.tap("RB", .5)
        wait_log("library-loaded:Shows:")

    def finish(mark):
        actions("Back")
        drive.tap("X", .5)
        drive.tap("right", .5, hold=7.6)
        wait_log("player-ended:session=", 12, after=mark)

    preview("open", True, True)
    mark = len(read_log())
    actions("Right Right Select Left")
    text = rendered_text(rig.shot("next-retry"))
    assert "retry" in text and "autoplay:true" not in read_log()[mark:], text
    link.refuse = False
    actions("Right Select")
    wait_log("autoplay:true", after=mark)
    actions("Down Up Select")
    wait_log("autoplay:false", after=mark)
    assert "player-started:" not in read_log()[mark:]
    print("PASS autoplay retries a refused save and keeps focus after returning from On deck")
    actions("Back")
    rig.check_video("restored-fullscreen")
    assert all(ok for ok, _, _ in rig.TESTS)
    assert not any(event in read_log()[mark:] for event in ("player-started:", "player-seek:", "player-play:"))
    print("PASS closing the preview restores the paused full-screen video without seeking or restarting")
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    rig.stop_app()
    for key in ("images", "overviews"):
        api(link.origin, "settings/values/catalog.hide_unwatched_episode_" + key + "?scope=profile",
            dict(value=True), link.headers, method="PUT")
    relaunch("autoplay=false:images=true:overviews=true")
    preview("unknown", False, False, still=None)
    actions("Down " + "Right " * 6)
    wait_screen(.5)
    text = rendered_text(rig.shot("on-deck-end"))
    assert "mountain" in text and "lake" not in text, text
    assert "/preview/secret.png" not in link.requests and link.requests.count("/preview/parent.png") == 1, link.requests
    print("PASS five On Deck cards fit at once; scrolling and the backdrop use only permitted series artwork")
    actions("Up Back Back")
    preview("series-art", True, False, still=False)
    actions("Back Back")
    preview("started", True, True, state=dict(is_in_progress=True))
    mark = len(read_log())
    finish(mark)
    actions("Right Right Select")
    wait_log("autoplay:true", after=mark)
    wait_screen(5.5)
    assert "player-started:" not in read_log()[mark:]
    print("PASS enabling autoplay after the credits leaves the current choice to the viewer")
    mark = len(read_log())
    actions("Left Left Select")
    wait_log("episode=S01E02", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    print("PASS Play next still starts the advertised episode")
    rig.stop_app()
    api(link.origin, "settings/values/catalog.hide_unwatched_episode_overviews?scope=profile",
        dict(value=False), link.headers, method="PUT")
    relaunch("autoplay=true:images=true:overviews=false")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    drive.tap("Y", .45)
    mark = len(read_log())
    actions("Down Down Down Select")
    wait_log("shuffle-ready:next=true", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    episode = wait_log("player-started:", after=mark)[mark:].split("episode=S01E")[1].split(":")[0]
    check_preview(mark, "shuffle", False, True)
    mark = len(read_log())
    finish(mark)
    actions("Right Right Right Right Select")
    wait_log("autoplay:false", after=mark)
    actions("Select")
    wait_log("autoplay:true", after=mark)
    wait_screen(5.5)
    assert "shuffle-advanced" not in read_log()[mark:]
    actions("Left Select")
    wait_log("back:Detail", after=mark)
    wait_log(f"episode-focus:season=1:episode={int(episode)}:", after=mark)
    print("PASS autoplay persists, navigation cancels the countdown and stopping shuffle restores the played episode")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), EpisodePreview) as link:
            link.origin, link.media, link.changes = base, None, ["unthrottled"]
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
