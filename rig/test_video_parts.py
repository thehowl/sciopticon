#!/usr/bin/env python3
"""Play two discs as one movie and finish a split episode before Up Next."""
import os
import re
import subprocess
import tempfile
from pathlib import Path

import test_linux_tv as rig
from remote import phone
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, eventually, server
from test_titles import media, setup


def exercise(root, base):
    password, headers, movie, series = setup(base)

    def watch():
        return api(base, "watch/" + movie, headers=headers)

    # Merging local titles doesn't recalculate the part count until a scan.
    library = next(lib["id"] for lib in api(base, "user/libraries", headers=headers)["items"] if lib["type"] == "movies")
    api(base, "scan", dict(library_id=str(library)), headers)
    eventually(lambda: [f.get("presentation_part_total") for f in watch()["versions"]] == [2, 2])
    files = sorted(watch()["versions"], key=lambda f: f["presentation_part_index"])
    assert [f["presentation_part_index"] for f in files] == [1, 2]
    assert all(f["presentation_kind"] == "multipart_movie" for f in files)
    boundary = files[0]["duration_seconds"] * 1000
    total = sum(f["duration_seconds"] for f in files)
    episode = api(base, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"][0]
    split = api(base, "watch/" + episode["content_id"], headers=headers)["versions"]
    assert [f["presentation_part_index"] for f in split] == [1, 2]
    assert all(f["presentation_kind"] == "split_episode" and f["presentation_part_total"] == 2 for f in split)
    api(base, f"markers/files/{split[1]['file_id']}", {"intro": {"start_seconds": 8, "end_seconds": 11}},
        headers, method="PUT")
    login(root / "app", base, password)

    def part(mark, number, paused=False):
        session, at = rig.wait_player(mark, "Film")
        status = "PAUSED" if paused else "PLAYING"
        # VLC can report playing before the first frame becomes visible.
        started = read_log().index("start_request ", mark)
        log = wait_log("video-state:" + status, after=started)[started:]
        assert f"video-part:{number}/2:file={files[number - 1]['file_id']}:" in log, log
        if paused:
            assert "video-state:PLAYING" not in log
        wait_screen(.55)
        return session, at

    def finish_first(mark):
        first, at = part(mark, 1)
        assert at == 0
        mark = len(read_log())
        drive.tap("RB", .5)
        last, at = part(mark, 2)
        assert first != last and at == 0
        assert "shuffle-advanced" not in read_log()[mark:]
        rig.check_stopped(first)
        return last

    mark = start()
    initial, _ = part(mark, 1)
    drive.tap("X", .5)
    log = wait_log("video-state:PAUSED", after=mark)
    # The decoder can advance between the pause request and its acknowledgement.
    position = int(re.findall(r"video-state:PAUSED:position_ms=(\d+)", log[mark:])[-1])
    mark = len(read_log())
    drive.tap("RB", .5)
    drive.tap("RB", .5)
    second, at = part(mark, 2, paused=True)
    expected = position + 20_000
    assert abs(boundary + at - expected) < 150, (at, expected)
    rig.check_stopped(initial)
    rig.shot("second-disc")
    actions("Back")
    rig.check_stopped(second)
    eventually(lambda: abs(watch()["user_data"].get("position_seconds", 0) * 1000 - expected) < 150, 6)
    data = watch()["user_data"]
    assert data["is_in_progress"] and data["duration_seconds"] == total
    print(f"PASS two taps crossed discs while paused; Silo saved {data['position_seconds']} of {total} seconds")

    wait_screen(.6)
    resumed, at = part(start(), 2)
    assert abs(boundary + at - expected) < 150
    mark = len(read_log())
    drive.tap("LB", .5)
    first, at = part(mark, 1)
    assert expected - 10_000 <= at < boundary
    rig.check_stopped(resumed)
    print("PASS direct play resumed on disc two and a backwards seek returned to disc one")
    mark = len(read_log())
    drive.tap("right", .5, hold=3.0)
    second, at = part(mark, 2)
    log = read_log()[mark:]
    preview = [int(p) for p in re.findall(r"seek-preview:ms=(\d+)", log)]
    assert preview[0] < boundary <= preview[-1] <= boundary + at + 1, (preview, at)
    assert log.count("player-seek-part:") == 1 and "player-seek:" not in log
    rig.check_stopped(first)
    print("PASS a held seek previews both discs, starts one new session and resumes playback")
    actions("Back")
    rig.check_stopped(second)
    wait_screen(.65)
    mark = len(read_log())
    actions("Select")
    wait_log("detail-actions:play=2:", after=mark)
    mark = len(read_log())
    actions("Right Select")
    last = finish_first(mark)
    assert not watch()["user_data"].get("played")
    print("PASS Start Over opened disc one and the first disc ended without marking the movie watched")
    mark = len(read_log())
    drive.tap("RB", .5)
    wait_log("player-ended:session=" + last, 16, after=mark)
    rig.check_stopped(last)
    eventually(lambda: watch()["user_data"].get("played"), 6)
    wait_screen(.55)
    mark = len(read_log())
    actions("Select")
    first, at = part(mark, 1)
    assert at == 0
    print("PASS finishing disc two marked the movie watched and Replay opened disc one")
    actions("Back")
    rig.check_stopped(first)
    wait_log("back:Detail", after=mark)
    actions("Back")
    wait_screen(.6)
    mark = len(read_log())
    drive.tap("Y", .45)
    wait_log("library-options:sections=", after=mark)
    actions("Down " * 6 + "Select")
    wait_log("shuffle-start:library", after=mark)
    last = finish_first(mark)
    log = wait_log("shuffle-ready:", after=mark)[mark:]
    assert log.index("shuffle-ready:") > log.index("player-stop:")
    actions("Back Back")
    rig.check_stopped(last)
    wait_log("back:Shell", after=mark)
    print("PASS shuffle retained its pick until the last part")

    drive.tap("RB", .55)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    mark = len(read_log())
    actions("Select")
    first, _ = rig.wait_player(mark, "Series", "S01E01")
    wait_log("video-state:PLAYING", after=mark)
    assert "next-ready:" not in read_log()[mark:]
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:", after=mark))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")
        state = receive()
        assert not state["hasNextEpisode"] and state["duration"] == total
        mark = len(read_log())
        send("control", name="seek", seconds=13)
        second, at = rig.wait_player(mark, "Series", "S01E01")
        assert second != first and at == 0
        wait_log("next-ready:season=1:episode=2", after=mark)
        rig.check_stopped(first)
        state = receive(matches=lambda s: s.get("sessionId") == second and s["isPlaying"] and s["hasNextEpisode"])
        assert state["currentTime"] >= boundary / 1000 and state["duration"] == total
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"])
        send("control", name="seek", seconds=21.5)
        receive(matches=lambda s: not s["isPlaying"] and abs(s["currentTime"] - 21.5) < .15)
        print("PASS one approved phone kept whole-episode time and control across the part boundary")
        mark = len(read_log())
        actions("Up " + "Down " * 5 + "Select")
        wait_log("playback-menu:Chapters:items=2:", after=mark)
        rig.shot("second-part-chapters")
        actions("Down Select")
        wait_log("player-seek:position_ms=8000", after=mark)
        receive(matches=lambda s: not s["isPlaying"] and s["currentTime"] == 24)
        # A fresh skip prompt waits for playback; pausing then freezes it.
        send("control", name="play")
        wait_log("skip-prompt:intro:", after=mark)
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"])
        drive.tap("Y", .5)
        wait_log("player-seek:position_ms=11000", after=mark)
        receive(matches=lambda s: not s["isPlaying"] and s["currentTime"] == 27)
        assert "player-started:" not in read_log()[mark:]
        print("PASS chapter and intro skip use file time while the approved phone shows 24s and 27s")
        send("control", name="play_next")
        following, at = rig.wait_player(mark, "Series", "S01E02")
        rig.check_stopped(second)
        assert at == 0
        receive(matches=lambda s: s.get("sessionId") == following and s["isPlaying"])
        mark = len(read_log())
        actions("Back")
    rig.check_stopped(following)
    wait_log("remote:stopped", after=mark)
    assert read_log().count("remote:approved:true") == 1
    print("PASS Up Next waits for the last part of the same episode")
    engines = set(re.findall(r"video-engine:(\w+):", read_log()))
    assert engines == {os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc")}, engines
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS player used throughout:", ", ".join(sorted(engines)))


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=16)
        for i, path in enumerate(sorted((root / "media/movies").rglob("*.mp4")), 1):
            path.rename(path.with_name(f"Film (2024).CD{i}.mp4"))
        episode = next((root / "media/shows").rglob("*E01.mp4"))
        first = episode.rename(episode.with_name(episode.stem + ".CD1.mp4"))
        chapters = root / "chapters.txt"
        chapters.write_text(";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1\nSTART=0\nEND=8\ntitle=Opening\n"
                            "[CHAPTER]\nTIMEBASE=1/1\nSTART=8\nEND=16\ntitle=Second chapter\n")
        subprocess.run(["ffmpeg", "-v", "error", "-i", first, "-i", chapters, "-map_chapters", "1",
                        "-c", "copy", episode.with_name(episode.stem + ".CD2.mp4")], check=True)
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
