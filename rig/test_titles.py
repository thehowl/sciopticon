#!/usr/bin/env python3
"""Check title actions against disposable media, profiles and server state."""
import os
import re
import secrets
import subprocess
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions, qr_classpath
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, eventually, server


def media(root, duration=90):
    movie = root / "movies" / "Film (2024)"
    show = root / "shows" / "Series (2024)" / "Season 01"
    movie.mkdir(parents=True)
    show.mkdir(parents=True)
    for i, size in enumerate(("640x360", "1280x720"), 1):
        path = movie / f"Film (2024).{size.split('x')[1]}p.mp4"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"smptebars=size={size}:rate=24:duration={duration}",
                        "-f", "lavfi", "-i", f"sine=frequency=210:duration={duration}", "-c:a", "aac",
                        "-c:v", "libx264", "-threads", "1", "-g", "24", "-preset", "ultrafast", path], check=True)
        os.link(path, show / f"Series (2024) S01E0{i}.mp4")


def add_tracks(movies):
    for path in movies.rglob("*.mp4"):
        captions = path.with_suffix(".en.srt")
        # A long cue can mask several seconds of drift between playlist and packet time.
        def stamp(t):
            return f"00:{t // 60:02}:{t % 60:02},000"

        captions.write_text("".join(
            f"{i + 1}\n{stamp(i * 3)} --> {stamp(i * 3 + 3)}\nTest captions {i + 1}\n\n" for i in range(28)
        ))
        # The catalog puts the embedded track first. Playback addresses the external one first.
        out = movies.parent / "remux.mp4"
        subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-i", captions,
                        "-map", "0:v", "-map", "0:a", "-map", "0:a", "-map", "1:s",
                        "-c", "copy", "-c:s", "mov_text", "-metadata:s:a:0", "language=eng",
                        "-metadata:s:a:1", "language=fra", "-metadata:s:s:0", "language=ita", out], check=True)
        out.replace(path)


def alternate_audio(folder):
    # A non-default language must not send a playable Matroska video to the live edge of a remux.
    for path in folder.rglob("*.mp4"):
        subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-map", "0:v", "-map", "0:a", "-map", "0:a",
                        "-c", "copy", "-c:a:1", "eac3", "-ac:a:1", "6", "-metadata:s:a:0", "language=ita",
                        "-metadata:s:a:1", "language=eng", "-metadata:s:a:0", "title=ITA AAC Mono - Isaac Commentary",
                        "-metadata:s:a:1", "title=English (EAC3 5.1)", "-disposition:a:0", "default",
                        "-disposition:a:1", "0", path.with_suffix(".mkv")], check=True)
        path.unlink()


def check_vlc_exit(root):
    jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
    java = str(Path(jdk) / "bin/java") if jdk else "java"
    movie = next((root / "media").rglob("*.360p.mp4"))
    result = subprocess.run(
        [java, "-XX:-CreateCoredumpOnCrash", "-XX:+UseSerialGC", "-Xmx128m", "-cp", qr_classpath(),
         rig.DIR / "CheckVlcExit.java", movie],
        cwd=root, env=dict(os.environ, SCIOPTICON_MUTE_AUDIO="1", SCIOPTICON_SOFTWARE_DECODE="1"),
        stderr=subprocess.PIPE, text=True, timeout=90,
    )
    assert result.returncode == 0 and "callback object has been garbage collected" not in result.stderr, result.stderr
    print("PASS 12 VLC exits under garbage collection during startup and after the first frame")


def setup(base):
    password = secrets.token_hex(8)
    owner = api(base, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    api(base, "profiles", dict(name="Test"), headers)
    profile, = api(base, "profiles", headers=headers)["items"]
    headers["X-Profile-Id"] = profile["id"]
    for folder, kind in (("movies", "movies"), ("shows", "series")):
        api(base, "libraries", dict(name=folder.capitalize(), type=kind, paths=["/mnt/media/" + folder]), headers)
    eventually(lambda: len(api(base, "catalog", headers=headers)["items"]) == 3)
    items = api(base, "catalog", headers=headers)["items"]
    movie, alternate = [i["content_id"] for i in items if i["type"] == "movie"]
    series, = [i["content_id"] for i in items if i["type"] == "series"]
    # Synthetic local titles have no shared metadata ID. Group both encodes as versions.
    api(base, f"admin/items/{alternate}/merge", dict(into=movie), headers)
    return password, headers, movie, series


def check_picture(frame):
    # Measure the 16:9 bars away from the captions, including after HLS remux.
    width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
    picture_height = min(height, round(width * 9 / 16))
    x = round(width / 2 - picture_height * 8 / 15)
    column = rig.run(["convert", str(frame), "-crop", f"1x+{x}+0", "+repage", "-bordercolor", "black",
                      "-border", "1", "-fuzz", "8%", "-trim", "-format", "%h", "info:"])
    assert abs(int(column.stdout) - picture_height) <= 2, (column.stdout, picture_height)
    print(f"PASS fitted 16:9 video occupies {column.stdout} rows on {width}x{height}")
    # After the HUD fades, both bars should be black. Leave the caption
    # area and two pixels beside the scaled picture out of the measurement.
    bar = (height - picture_height) // 2 - 2
    if bar > 0:
        for side, span in (("North", width), ("SouthWest", width // 4), ("SouthEast", width // 4)):
            patch = rig.run(["convert", str(frame), "-alpha", "off", "-gravity", side, "-crop", f"{span}x{bar}+0+0",
                             "-format", "%[fx:maxima]", "info:"])
            assert float(patch.stdout) == 0, (side, patch.stdout)
        print("PASS both letterbox bars are RGB black after the controls disappear")


def exercise(root, base, password, headers, movie, series):
    def detail():
        return api(base, "catalog/items/" + movie, headers=headers)

    def episodes():
        return api(base, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"]

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_screen(.6)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    actions("Select")
    wait_log("detail-actions:")
    drive.tap("Y", .45)
    wait_log("title-options:movie:played=false")
    rig.shot("title-options")
    actions("Select Select")
    assert not detail().get("user_data", {}).get("played")
    actions("Select Down Select")
    wait_log("watched-updated:movie:true")
    assert detail()["user_data"]["played"]
    wait_screen(.35)
    drive.tap("Y", .45)
    wait_log("title-options:movie:played=true")
    actions("Select Down Select")
    wait_log("watched-updated:movie:false")
    assert not detail().get("user_data", {}).get("played")
    print("PASS cancel, mark movie watched and mark unwatched")

    def open_collections(count, included):
        mark = len(read_log())
        drive.tap("Y", .45)
        actions("Down Down Select")
        wait_log(f"collection-options:count={count}:included={included}", after=mark)
        wait_screen(.35)

    open_collections(0, 0)
    actions("Select")
    rig.enter_text("to watch")
    wait_log("collection-membership:true")
    wait_screen(.5)
    groups = api(base, "collections", headers=headers)["items"]
    assert len(groups) == 1 and groups[0]["name"] == "to watch" and groups[0]["item_count"] == 1
    open_collections(1, 1)
    rig.shot("membership")
    actions("Select")
    wait_log("collection-membership:false")
    assert api(base, "collections", headers=headers)["items"][0]["item_count"] == 0
    open_collections(1, 0)
    actions("Select")
    wait_screen(.4)
    assert api(base, "collections", headers=headers)["items"][0]["item_count"] == 1
    print("PASS create a collection, remove and add the movie from title options")

    movies = next(lib["id"] for lib in api(base, "user/libraries", headers=headers)["items"] if lib["type"] == "movies")
    api(base, f"library-playback-prefs/{movies}",
        dict(audio_language="eng", subtitle_language="eng", subtitle_mode="auto"), headers, method="PATCH")

    def play_second(configure, start="Play"):
        mark = len(read_log())
        drive.tap("Y", .45)
        actions("Down Select")
        wait_log("versions-loaded:count=2", after=mark)
        versions = rig.shot("versions")
        if configure and start == "Play":
            text = rig.rendered_text(versions)
            assert "automatic audio: english" in text and "automatic subtitles: off" in text, text
            assert "aac mono" in text and "advanced audio" not in text and "h.264" in text, text
        actions("Down")
        if configure:
            drive.tap("Y", .4)
            if start != "Play":
                drive.action("Down")  # Start Over appears below Resume.
            actions("Down Select Down Down Select")
            if start == "Play":
                text = rig.rendered_text(rig.shot("automatic-subtitles"), threshold="50%")
                assert "automatic: english" in text and "external" in text, text
            actions("Down Select")
            rig.shot("version-subtitles")
            actions("Select" if start == "Play" else "Down Down Select")
            rig.shot("version-tracks")
            actions("Up Up Up" if start == "Resume" else "Up Up")
        actions("Select")
        log = wait_log("player-started:session=", 20, after=mark)[mark:]
        expected = "audio=1:subtitle=0" if configure else "audio=0:subtitle=null"
        assert "selected-tracks:" + expected in log and "subtitle-mount-failed" not in log
        return log, mark

    def stop_version(mark):
        actions("Back")
        wait_log("back:Detail", after=mark)
        wait_log("acknowledged=true", after=mark)
        wait_log("detail-actions:", after=mark)
        wait_screen(.5)

    log, mark = play_second(True)
    assert "auto-subtitle:index=0" in log
    print("PASS automatic preview follows English → French audio and matches the external English track at launch")
    version = re.search(r"version-selected:(\d+)", log)[1]
    stop_version(mark)
    assert str(detail()["user_data"]["last_file_id"]) == version
    print("PASS explicit second version plays and is recorded on the server")

    log, mark = play_second(False)
    print("PASS French audio and external subtitles apply only to the configured play")
    drive.tap("RB", .5)
    wait_log("player-seek:position_ms=", after=mark)
    stop_version(mark)

    # Changing audio now creates an HLS timeline that starts partway through the film.
    log, mark = play_second(True, "Resume")
    assert ":hls=true:" in log and int(re.search(r":start_ms=(\d+)", log)[1]) >= 8000
    wait_log("hud-hidden", 12, after=mark)
    wait_screen(.6)
    frame = rig.shot("resumed-captions")
    check_picture(frame)
    white = rig.run(["convert", str(frame), "-gravity", "South", "-crop", "18%x28%+0+0",
                     "-colorspace", "Gray", "-threshold", "75%", "-format", "%[fx:mean]", "info:"])
    assert float(white.stdout) > .001, "External subtitle wasn't visible after resuming HLS"
    print("PASS external captions visible after resuming on the HLS timeline")

    # This stream starts around 10s. Seek back before the first HLS segment.
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    at = int(re.findall(r"player-pause:position_ms=(\d+)", read_log()[mark:])[-1])
    before = len(read_log())
    drive.tap("LB", .5)
    wait_log("operation=seek_reanchor", 8, after=before)
    changed = wait_log("player-started:session=", 22, after=before)[before:]
    original = re.search("player-started:session=([^:]+)", log)[1]
    assert "player-started:session=" + original in changed
    assert "selected-tracks:audio=1:subtitle=0" in changed
    target = max(0, at - 10000)
    assert abs(int(re.search(r":start_ms=(\d+)", changed)[1]) - target) < 400, (target, at)
    paused = wait_log("video-state:PAUSED", 12, after=before)[before:]
    displayed = int(re.search(r"video-state:PAUSED:position_ms=(\d+)", paused)[1])
    assert abs(displayed - target) < 400, (target, displayed)
    wait_screen(.4)
    assert "video-state:PLAYING" not in read_log()[before:]
    rig.shot("back-before-window")
    print("PASS paused seek before the HLS window preserves the file, tracks and session")
    stop_version(mark)

    log, mark = play_second(True, "Start Over")
    assert re.search(r"version-selected:(\d+)", log)[1] == version and ":start_ms=0:" in log
    stop_version(mark)
    print("PASS Start Over keeps the selected version, audio and subtitles")

    actions("Back")
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    mark = len(read_log())
    actions("Right " * 8 + "Down Down")
    wait_log("episode-focus:season=1:episode=1:", after=mark)
    # Open options immediately, before the next frame draws episode 2.
    drive.raw_press("right", 1)
    try:
        drive.tap("Y")
    finally:
        drive.raw_press("right", 0)
    wait_log("episode-options:season=1:episode=2", after=mark)
    wait_log("episode-favorite:", after=mark)
    print("PASS quick episode options follow the last move")
    actions("Back Up Up Select")
    wait_log("title-options:series", after=mark)
    assert "navigate:Player" not in read_log()[mark:]
    print("PASS returning from an episode restores More on the title row")
    text = rig.rendered_text(rig.shot("series-options"), threshold="50%")
    assert "play a version" in text and "e2" in text, text
    mark = len(read_log())
    actions("Down Down Select")
    wait_log("versions-loaded:count=1", after=mark)
    drive.tap("Y", .4)
    actions("Down Select Down Down Select Up Select")
    log = wait_log("player-started:session=", 20, after=mark)[mark:]
    assert f"open-player:{episodes()[1]['content_id']}" in log and "episode=S01E02:" in log
    assert "selected-tracks:audio=1:" in log and "shuffle-start:" not in log
    stop_version(mark)
    wait_log("episode-focus:season=1:episode=2:", after=mark)
    actions("Up Up")
    print("PASS series options play the selected episode with a one-play track and restore its card")
    for steps, target, watched in (("Down ", "season 1", True), ("", "series", False)):
        mark = len(read_log())
        drive.tap("Y", .4)
        actions(steps + "Select")
        rig.shot("confirm-" + target.replace(" ", "-"))
        actions("Down Select")
        wait_log(f"watched-updated:{target}:{str(watched).lower()}", after=mark)
        wait_log("episodes-loaded:", after=mark)
        assert all(bool(ep.get("user_data", {}).get("played")) == watched for ep in episodes())
        wait_screen(.4)
    print("PASS season and series watched changes update every episode")

    shows = next(lib["id"] for lib in api(base, "user/libraries", headers=headers)["items"] if lib["type"] == "series")
    api(base, "library-playback-prefs/" + str(shows), dict(audio_language="eng"), headers, method="PATCH")
    mark = len(read_log())
    drive.tap("Y", .45)
    actions("Down Down Down Select")
    wait_log("shuffle-start:series", after=mark)
    wait_log("shuffle-ready:next=true", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    started = wait_log("player-started:", after=mark)[mark:]
    assert "player-audio:confirmed=1" in started and "delivery=ORIGINAL_HTTP" in started
    print("PASS decoder confirms the alternate Matroska audio track on Direct Play")
    actions("Up Select")
    wait_log("playback-menu:Audio:", after=mark)
    actions("Up Up")  # Read both track labels without the inverted selection highlight.
    labels = " ".join(rig.rendered_text(rig.shot("audio-labels"), threshold="50%").split())
    assert labels.count("italian") == labels.count("english") == 1, labels
    assert "isaac commentary" in labels and "aac" in labels and "mono" in labels, labels
    assert re.search(r"e-?ac3\s*5\.1", labels) and "side" not in labels, labels
    actions("Back Back")
    print("PASS audio labels preserve commentary and show each language, format and layout once")
    first = re.search(r"episode=(S\d+E\d+)", read_log()[mark:])[1]
    drive.action("Down", .55)
    rig.shot("shuffle")
    actions("Right Right Select")
    wait_log("shuffle-picked", after=mark)
    mark = len(read_log())
    actions("Left Left Select")
    wait_log("shuffle-advanced", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    wait_log("player-started:", after=mark)
    wait_log("shuffle-ready:next=true", after=mark)
    second = re.search(r"episode=(S\d+E\d+)", read_log()[mark:])[1]
    assert first != second
    actions("Down Right Right Right Select")
    wait_log("back:Detail", after=mark)
    wait_log("acknowledged=true", after=mark)
    print("PASS shuffle series, pick another, advance to a different episode and stop")
    wait_log("episode-focus:season=1:", after=mark)
    actions("Up")

    mark = len(read_log())
    drive.tap("Y", .4)
    actions("Down " * 4 + "Select")
    wait_log("shuffle-start:season", after=mark)
    wait_log("shuffle-ready:next=true", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    wait_screen(.5)
    drive.tap("Y", .45)
    wait_log("library-options:sections=", after=mark)
    actions("Down " * 6 + "Select")
    wait_log("shuffle-start:library", after=mark)
    wait_log("shuffle-ready:next=true", after=read_log().rindex("shuffle-start:library"))
    wait_log("video-state:PLAYING", after=read_log().rindex("shuffle-start:library"))
    actions("Back Back")
    wait_log("back:Shell", after=read_log().rindex("shuffle-start:library"))
    print("PASS shuffle just the selected season or the whole library")

    drive.tap("RB", .5)
    wait_log("library-loaded:Watchlist:")
    drive.tap("X", .5)
    wait_log("links-loaded:Collections:count=1")
    mark = len(read_log())
    actions("Select")
    wait_log("shelf-loaded:to watch:count=1", after=mark)
    drive.tap("Y", .55)
    wait_log("collection-options:user_collection:ok=true", after=mark)
    actions("Right Back")
    wait_log("shelf-loaded:to watch:count=1", after=read_log().rindex("collection-options:user_collection"))
    mark = len(read_log())
    drive.tap("Y", .55)
    wait_log("collection-options:user_collection:ok=true", after=mark)
    rig.shot("collection-order")
    # This title has no favorite. An empty view still has a way back to all titles.
    actions("Down Select Down Select " + "Down " * 4 + "Select Back Back")
    wait_log("shelf-loaded:to watch:count=0", after=mark)
    rig.shot("collection-empty")
    mark = len(read_log())
    drive.tap("Y", .55)
    wait_log("collection-options:user_collection:ok=true", after=mark)
    actions("Down " * 4 + "Select")
    wait_log("shelf-loaded:to watch:count=1", after=mark)
    print("PASS sort and filter a collection, reset an empty view")
    mark = len(read_log())
    drive.tap("Y", .55)
    wait_log("collection-options:user_collection:ok=true", after=mark)
    actions("Down " * 5 + "Select")
    wait_log("shuffle-start:user_collection", after=mark)
    wait_log("shuffle-ready:next=false", after=mark)
    wait_log("video-state:PLAYING", after=mark)
    actions("Back Back Back")
    wait_log("links-loaded:Collections:count=1", after=mark)
    wait_screen(.45)
    print("PASS shuffle a personal collection without looping a sole movie")

    drive.tap("Y", .55)
    wait_log("collection-edit:allowed=true")
    rig.shot("manage-collections")
    actions("Down Select")
    rig.enter_text(" soon")
    wait_log("collection-edit:renamed")
    wait_screen(.5)
    assert api(base, "collections", headers=headers)["items"][0]["name"] == "to watch soon"
    drive.tap("Y", .55)
    actions("Down Down Select Select")
    assert len(api(base, "collections", headers=headers)["items"]) == 1
    actions("Down Down Select Down Select")
    wait_log("collection-edit:deleted")
    wait_log("links-loaded:Collections:count=0")
    assert not api(base, "collections", headers=headers)["items"]
    assert detail()["content_id"] == movie
    rig.shot("empty-collections")
    print("PASS rename, cancel deletion and delete a collection without deleting the movie")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        media(root / "media")
        add_tracks(root / "media/movies")
        alternate_audio(root / "media/shows")
        if os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc") == "vlc":
            check_vlc_exit(root)
        with server(root / "media") as base:
            try:
                exercise(root, base, *setup(base))
            finally:
                rig.stop_app()
