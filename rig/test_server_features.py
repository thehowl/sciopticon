#!/usr/bin/env python3
"""Exercise first setup, Watch Party and multipart audio on an isolated local Silo."""
import json
import os
import re
import secrets
import subprocess
import tempfile
import time
import urllib.request
import uuid
from contextlib import contextmanager
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions, decode_qr, qr_classpath
from test_linux_tv import drive, read_log, wait_log, wait_screen


def media(root, *, size="640x360", segment_seconds=480):
    movies = root / "movies" / "Test Movie (2024)"
    book = root / "books" / "Silo Narrator" / "Two Parts"
    for folder in (movies, book):
        folder.mkdir(parents=True)
    ffmpeg = ["ffmpeg", "-v", "error", "-f", "lavfi", "-i"]
    subprocess.run([*ffmpeg, f"smptebars=size={size}:rate=24:duration={segment_seconds}",
                    "-f", "lavfi", "-i", f"sine=frequency=210:duration={segment_seconds}",
                    "-c:v", "libx264", "-threads", "1", "-g", "24", "-preset", "ultrafast",
                    "-c:a", "aac", root / "segment.mp4"], check=True)
    # Stream-copy the segment to test the full duration without encoding two hours.
    chapters = root / "chapters.txt"
    chapters.write_text(";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1\nSTART=0\nEND=25\ntitle=Opening\n"
                        "[CHAPTER]\nTIMEBASE=1/1\nSTART=25\nEND=7200\ntitle=Second chapter\n")
    subprocess.run(["ffmpeg", "-v", "error", "-stream_loop", "-1", "-i", root / "segment.mp4", "-i", chapters,
                    "-map_chapters", "1", "-t", "7200", "-c", "copy", "-movflags", "+faststart",
                    movies / "Test Movie (2024).mp4"], check=True)
    (movies / "Test Movie (2024).en.srt").write_text("1\n00:00:00,000 --> 00:01:17,000\nRig subtitle\n")
    for i in (1, 2):
        subprocess.run([*ffmpeg, "sine=frequency=250:duration=18", "-metadata", f"title=Part {i}",
                        "-metadata", "artist=Silo Narrator", "-metadata", "album=Two Parts",
                        "-metadata", "description=A journey to the source of a river.",
                        "-metadata", "series=Reading Order", "-metadata", "composer=Helen Reed",
                        "-metadata", f"track={i}/2", "-b:a", "96k", book / f"0{i}.mp3"], check=True)


def eventually(probe, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            if probe():
                return
        except OSError:
            pass
        time.sleep(.5)
    raise RuntimeError("Disposable server or library scan did not become ready")


@contextmanager
def server(root):
    # No inherited database, volumes, public ports, downloaded images or account credentials.
    image = os.environ.get("SCIOPTICON_RIG_IMAGE", "ghcr.io/silo-server/silo-server:latest")
    cpus = ",".join(map(str, sorted(os.sched_getaffinity(0))))
    command = ["docker", "run", "--pull=never", "--rm", "-d", "--cpus=1", "--cpuset-cpus", cpus,
               "--memory=1536m", "--memory-swap=1536m", "--tmpfs", "/config:size=1g",
               "--tmpfs", "/tmp/silo-transcode:size=512m", "-v", f"{root}:/mnt/media:ro",
               "-p", "127.0.0.1::8080", "-e", "SECRET_KEY", "-e", "ENABLE_REDIS=true",
               "-e", "PORT=8080", "-e", f"PUID={os.getuid()}", "-e", f"PGID={os.getgid()}", image]
    container = subprocess.check_output(command, text=True, env=dict(os.environ, SECRET_KEY=secrets.token_hex(32))).strip()
    try:
        address = subprocess.check_output(["docker", "port", container, "8080/tcp"], text=True).strip()
        assert re.fullmatch(r"127\.0\.0\.1:\d+", address)
        base = "http://" + address
        eventually(lambda: api(base, "system/setup")["needs_setup"], timeout=120)
        yield base
    finally:
        subprocess.run(["docker", "stop", "-t", "8", container], check=True, stdout=subprocess.DEVNULL)


def api(base, path, body=None, headers=None, method=None):
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(f"{base}/api/v2/{path}", data=data, method=method,
                                     headers={"Content-Type": "application/json", **(headers or {})})
    with urllib.request.urlopen(request, timeout=8) as response:
        return json.loads(response.read() or "{}")


def setup(base):
    password = secrets.token_hex(7)
    drive.reset_pad()
    rig.start_app(base)
    wait_screen(2)
    actions("Select")
    wait_log("http-approval-required")
    actions("Right Select")
    wait_log("navigate:SetupAdmin")
    wait_screen(.5)
    for value in ("rig", "rig@rig.co", password):
        drive.tap("A", .35)
        rig.enter_text(value)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.6)
    actions("Select")
    rig.enter_text("rig")
    wait_log("first-profile-created")
    wait_log("profile-offer")
    login = api(base, "auth/login", {"username": "rig", "password": password})
    headers = {"Authorization": "Bearer " + login["access_token"]}
    profile, = api(base, "profiles", headers=headers)["items"]
    assert profile["is_primary"]
    print("PASS first admin and primary profile")
    headers["X-Profile-Id"] = profile["id"]
    for name, folder in (("Movies", "movies"), ("Audiobooks", "books")):
        api(base, "libraries", dict(name=name, type=name.lower(), paths=["/mnt/media/" + folder]), headers)
    eventually(lambda: len(api(base, "catalog", headers=headers)["items"]) == 2)
    actions("Select")
    wait_log("home-loaded:")
    wait_screen(.55)
    return headers


def accounts(base, headers):
    # A different household, on the same origin. Only the fixture owner
    # creates this user; there are no admin controls in the TV application.
    password = secrets.token_hex(7)
    api(base, "admin/users", dict(username="sam", email="sam@example.test", password=password, role="user",
                                  create_default_profile=True, default_profile_name="Sam"), headers)
    mark = len(read_log())
    drive.tap("START", .35)
    actions("Down Select")
    wait_log("navigate:Settings", after=mark)
    actions("Down " * 5 + "Select")
    wait_log("navigate:Accounts", after=mark)
    actions("Down Select")
    wait_log("sign-in-options:password=true", after=mark)
    actions("Back")
    wait_log("back:Accounts", after=mark)
    print("PASS canceled adding an account without losing the original login")
    mark = len(read_log())
    actions("Down Select")
    wait_log("sign-in-options:password=true", after=mark)
    for value in ("sam", password):
        drive.tap("A", .35)
        rig.enter_text(value)
    actions("Select")
    wait_log("authenticated", after=mark)
    wait_log("profile-selected:Sam", after=mark)
    wait_log("shell:entered:Home", after=mark)
    assert "profile-offer" not in read_log()[mark:]
    assert password not in read_log()
    print("PASS second login selects a separate household")
    wait_screen(.65)
    mark = len(read_log())
    drive.tap("START", .35)
    rig.shot("one-profile")
    actions("Select")
    wait_log("manage-profiles:count=1", after=mark)
    wait_screen(.4)
    rig.shot("add-profile")
    actions("Select")
    rig.enter_text("Guest")
    login = api(base, "auth/login", dict(username="sam", password=password))
    viewer = {"Authorization": "Bearer " + login["access_token"]}
    pictures = api(base, "profiles", headers=viewer).get("farm_avatars_supported")
    actions("Down " * (4 if pictures else 3) + "Left Left Left")
    rig.shot("profile-rating")
    actions("Down " * 10 + "Select")
    wait_log("profile-change:created", after=mark)
    wait_log("authenticated", after=mark)
    wait_log("profile-picker:count=2", after=mark)
    rig.shot("created-profile")
    actions("Down Right Right Select")
    rig.shot("profile-add-choices")
    actions("Down Select")
    wait_log("navigate:AddAccount", after=mark)
    actions("Select")
    wait_log("sign-in-options:password=true", after=mark)
    actions("Back Back")
    wait_log("back:Profiles", after=mark)
    print("PASS the picker offers another account on the active server and preserves the login on cancel")
    household = api(base, "profiles", headers=viewer)["items"]
    guest = next(p for p in household if p["name"] == "Guest")
    assert guest["max_content_rating"] == "PG-13"
    print("PASS the profile rating moves from Any to PG-13 and persists on Save")
    actions("Right Select")
    wait_log("profile-selected:Guest", after=mark)
    print("PASS Add profile opens the form directly and lets the household choose the new viewer")
    wait_screen(.65)
    mark = len(read_log())
    drive.tap("START", .35)
    rig.shot("multiple-profiles")
    actions("Select")
    wait_log("navigate:Profiles", after=mark)
    wait_log("profile-picker:count=2", after=mark)
    actions("Right Right Right Select")
    wait_log("navigate:Accounts", after=mark)
    wait_log("accounts:servers=1:logins=2:profiles=1,2", after=mark)
    actions("Select")
    wait_log("account-picker:profiles", after=mark)
    wait_log("profile-selected:rig", after=mark)
    wait_log("home-loaded:", after=mark)
    print("PASS switching back to the first login opens its only unlocked profile")
    primary = next(p for p in household if p["is_primary"])
    api(base, "profiles", dict(name="Another viewer"), {**viewer, "X-Profile-Id": primary["id"]})
    mark = len(read_log())
    drive.tap("START", .4)
    rig.shot("profile-menu-two-accounts")
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=2:profiles=1,3", after=mark)
    wait_screen(.45)
    rig.shot("account-counts")
    print("PASS both saved logins stay available and the other household refreshes without switching accounts")
    actions("Down " * 3 + "Select Select")
    rig.enter_text("Family room")
    wait_log("server-renamed:custom=true", after=mark)
    actions("Down Down Select")
    wait_log("account-details:profiles=3", after=mark)
    actions("Down Select")
    wait_log("navigate:Forget", after=mark)
    rig.shot("sign-out-second")
    actions("Select")
    wait_log("back:Accounts", after=mark)
    assert "account-removed:" not in read_log()[mark:]
    actions("Down " * 3 + "Select Down Down Select Down Select Down Select")
    wait_log("account-removed:active=false", after=mark)
    wait_log("accounts:servers=1:logins=1", after=mark)
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    print("PASS renamed server and confirmed sign-out of only the second login")


def guest(base, headers):
    presenter = api(base, "profiles", {"name": "Presenter", "is_child": False}, headers)
    host = {**headers, "X-Profile-Id": presenter["id"]}
    film = next(item for item in api(base, "catalog", headers=headers)["items"] if item["type"] == "movie")
    room = str(uuid.uuid4())
    root = "watch-together/rooms"
    path = root + "/" + room
    created = api(base, root, {"room_id": room, "selection_mode": "host_pick"}, host)
    try:
        api(base, path + "/staged-selection", {"content_id": film["content_id"], "library_id": "1"}, host, "PUT")
        actions("Down Select")
        wait_log("party-hub:with-item=false")
        actions("Select")
        code = created["room"]["code"]
        rig.enter_text(code.lower())
        wait_log("party-room:Lobby:staged=true:connected=true")
        wait_log("party-preview:movie")
        assert code.lower() not in read_log().lower()
        api(base, path + "/playback/start", headers=host, method="POST")
        wait_log("player-started:", 20)
        wait_log("video-state:PLAYING")
        mark = len(read_log())
        drive.tap("X", .4)
        actions("Right")
        wait_log("party-toggle:Denied", after=mark)
        wait_log("party-seek:Denied", after=mark)
        assert "player-seek:" not in read_log()[mark:]
        print("PASS guest joins by code and cannot control host-only playback")
        api(base, path + "/policy", {"guest_control_policy": "guest_play_pause"}, host, "PATCH")
        wait_screen(.8)
        drive.tap("X", .5)
        wait_log("party-toggle:Sent", after=mark)
        wait_log("video-state:PAUSED", after=mark)
        actions("Back Down Select")
        wait_log("party-invite:qr=false", after=mark)
        actions("Back Down Select")
        wait_log("back:Experimental", after=mark)
        wait_log("acknowledged=true", after=mark)
        snapshot = api(base, path, headers={**host, "X-Room-Token": created["room_access_token"]})
        assert snapshot["room"]["phase"] == "playing"
        print("PASS guest can pause with permission and leave without ending the room")
    finally:
        api(base, path, headers=host, method="DELETE")


def host_controls(base, headers, jar):
    upgrades = api(base, "watch-together/capabilities", headers=headers).get("party_upgrades", False)
    mark = len(read_log())
    actions("Back Down Down Select")
    wait_log("party-controls:guests=GuestPlayPause:", after=mark)
    if upgrades:
        actions("Down Select")
        wait_log("party-controls:guests=GuestPlayPause:auto=false", after=mark)
    actions("Down Select")
    wait_log("party-invite:qr=true", after=mark)
    wait_screen(.4)
    url = decode_qr(jar)
    prefix = base + "/rooms/join?token="
    assert url.startswith(prefix)
    token = url[len(prefix):]
    assert token and token not in read_log()
    guest = api(base, "profiles", {"name": "Invited", "is_child": False}, headers)
    joined = api(base, "watch-together/join", {"join_token": token}, {**headers, "X-Profile-Id": guest["id"]})
    room = joined["room"]
    assert room["phase"] == "playing" and room["guest_control_policy"] == "guest_play_pause"
    assert not room.get("invite_path")
    if upgrades:
        assert not room["auto_advance"]
        print("PASS host turned off automatic advancement during playback")
    actions("Back Down Select")
    wait_log("party-confirm:Leave", after=mark)
    actions("Select Down Select")
    wait_log("party-confirm:End", after=mark)
    actions("Select Back")
    assert "back:Detail" not in read_log()[mark:]
    print("PASS host permissions, scannable invitation and safe exit defaults")


def party(base, headers, jar):
    before_party = len(read_log())
    drive.tap("START", .35)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down Down Down Down Select")
    wait_log("watch-party:Available", after=before_party)
    actions("Select")
    wait_log("watch-party:Off")
    mark = len(read_log())
    actions("Select")
    wait_log("watch-party:Available", after=mark)
    print("PASS Watch Party is on by default and can be disabled and re-enabled")
    guest(base, headers)
    mark = len(read_log())
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    wait_screen(.6)
    actions("Up Right Select")
    wait_log("library-loaded:Movies:")
    wait_screen(.6)
    actions("Select")
    wait_log("detail-actions:")
    wait_screen(.5)
    actions("Right Right Right Right Select")
    wait_log("party-hub:with-item=true")
    actions("Select")
    wait_log("party-room:Lobby:staged=true:connected=true", after=mark)
    print("PASS hosted a room and staged the film")
    wait_screen(.55)
    actions("Down Select")
    wait_log("party-picker:Lists:", after=mark)
    actions("Select")
    rig.enter_text("Test Movie")
    wait_log("party-picker:Search:count=1:stage=true", after=mark)
    actions("Select")
    wait_log("party-choice:movie:stage=true", after=mark)
    rig.shot("party-review")
    actions("Back Back Back Up")
    print("PASS guest sees the staged movie and host can review a search result without changing it")
    actions("Select")
    wait_log("player-started:", 20, after=mark)
    wait_log("video-state:PLAYING", after=mark)
    wait_screen(1.3)
    mark = len(read_log())
    drive.tap("X", .4, hold=.8)
    wait_log("party-toggle:Sent", after=mark)
    wait_log("video-state:PAUSED", after=mark)
    assert "mpv-speed:2.0" not in read_log()[mark:]
    actions("Up " + "Down " * 12 + "Up Select")
    wait_log("playback-menu:Video sizing:", after=mark)
    actions("Back Back")
    assert "viewing-settings:" not in read_log()[mark:]
    print("PASS Watch Party keeps the solo intro and autoplay settings out of playback options")
    actions("Right")
    wait_log("party-seek:Sent", after=mark)
    wait_log("party-landed:", after=mark)
    # A stale ready report can send the room back to the pre-seek time.
    wait_screen(1)
    assert read_log()[mark:].count("player-seek:") == 1
    assert "video-state:PLAYING" not in read_log()[mark:]
    mark = len(read_log())
    drive.tap("X", .5)
    log = wait_log("video-state:PLAYING", after=mark)
    assert int(re.search(r"video-state:PLAYING:position_ms=(\d+)", log[mark:])[1]) >= 9500
    print("PASS scheduled room pause, seek and resume")
    host_controls(base, headers, jar)
    actions("Back")
    mark = len(read_log())
    actions("Down Select")
    wait_log("party-room:Lobby:", after=mark)
    wait_log("acknowledged=true", after=mark)
    wait_screen(.5)
    actions("Down " * 10 + "Select")
    wait_log("party-confirm:End", after=mark)
    actions("Down Select")
    wait_log("back:Detail")
    assert "remote:listening:" not in read_log()[before_party:]
    print("PASS Watch Party stays out of phone discovery as host and guest")
    print("PASS stopped playback, returned to the lobby and ended the room")


def held_seeking():
    # A running video pauses for preview and must resume after the seek.
    mark = len(read_log())
    drive.raw_press("left", 1)
    try:
        wait_log("seek-preview:", after=mark)
        wait_log("video-state:PAUSED", after=mark)
    finally:
        drive.raw_press("left", 0)
    wait_log("player-seek:", after=mark)
    wait_log("video-state:PLAYING", 5, after=mark)
    print("PASS releasing a held seek resumes a previously playing video")

    start = len(read_log())
    drive.tap("X", .45)
    wait_log("video-state:PAUSED", after=start)
    actions("Up")
    wait_log("playback-menu:Playback:", after=start)
    for key, name in (("RB", "Audio"), ("RB", "Subtitles"), ("LB", "Audio"), ("LB", "Playback")):
        mark = len(read_log())
        drive.tap(key, .4)
        wait_log(f"playback-menu:{name}:", after=mark)
    rig.shot("playback-timeline")
    actions("Back")
    assert "player-seek:" not in read_log()[start:] and "video-state:PLAYING" not in read_log()[start:]
    print("PASS menu shortcuts switch audio, subtitles and playback without seeking or resuming")
    actions("Up Down Down Down Down Select")
    wait_log("playback-menu:Playback speed:", after=start)
    actions("Down Select")
    wait_log("video-speed:1.1", after=start)
    actions("Up Down Down Down Down Down Down Select")
    stats = wait_log("playback-menu:Media info:", after=start)
    assert re.search(r"media-info:(mpv|vlc):640x360:fps=2[34]\.\d+:dropped=\d+", stats[start:])
    rig.shot("media-info")
    actions("Back Up Select")
    wait_log("playback-menu:Chapters:items=2", after=start)
    rig.shot("video-chapters")
    actions("Down Select")
    wait_log("player-seek:position_ms=25000", after=start)
    assert "video-state:PLAYING" not in read_log()[start:]
    print("PASS local speed, media info and chapter selection preserve pause")

    def positions(mark):
        return [int(p) for p in re.findall(r"player-seek:position_ms=(\d+)", read_log()[mark:])]

    mark = len(read_log())
    drive.raw_press("right", 1)
    try:
        wait_log("seek-preview:", after=mark)
        drive.tap("B", .35)
    finally:
        drive.raw_press("right", 0)
    wait_screen(.35)
    assert not positions(mark) and "player-back" not in read_log()[mark:]
    assert "video-state:PLAYING" not in read_log()[mark:]
    print("PASS cancelling a held seek keeps playback paused without seeking or leaving")

    mark = len(read_log())
    drive.tap("right", .5, hold=3.6)
    targets = positions(mark)
    preview = [(int(p), int(ms)) for p, ms in re.findall(r"seek-preview:ms=(\d+):held=(\d+)", read_log()[mark:])]
    assert len(targets) == 1 and len(preview) > 5, (targets, preview)
    assert all(a[0] < b[0] for a, b in zip(preview, preview[1:])), preview
    speeds = [(b[0] - a[0]) / (b[1] - a[1]) for a, b in zip(preview, preview[1:])]
    assert speeds[-1] > 2 * speeds[0] and targets[0] >= preview[-1][0], speeds
    wait_screen(.5)
    assert positions(mark) == targets, "seeking continued after release"
    assert "seek-preview:" not in read_log()[mark:].split("player-seek:", 1)[1], "late preview after release"
    print(f"PASS accelerating timeline: {len(preview)} preview samples, one decoder seek")
    drive.tap("RB", .5)
    after = positions(mark)
    assert after == [targets[0], targets[0] + 10000], after
    print("PASS a new tap after a hold seeks 10 seconds")
    mark = len(read_log())
    drive.tap("LB", .5, hold=4.5)
    assert positions(mark) == [0] and "seek-limit:ms=0:" in read_log()[mark:]
    assert "video-state:PLAYING" not in read_log()[start:]
    print("PASS reverse hold reaches zero and preserves pause")

    mark = len(read_log())
    started = time.monotonic()
    drive.raw_press("right", 1)
    try:
        log = wait_log("seek-limit:ms=", 9.9, after=mark)
        elapsed = time.monotonic() - started
        assert elapsed < 10 and not positions(mark)
        target = int(re.search(r"seek-limit:ms=(\d+)", log[mark:])[1])
        assert abs(target - 7_200_000) < 1000, target
        rig.shot("held-seek-limit")
    finally:
        drive.raw_press("right", 0)
    wait_log(f"player-seek:position_ms={target}", after=mark)
    print(f"PASS full two-hour timeline from zero to {target} ms in {elapsed:.2f} seconds")


def subtitles():
    actions("Back")
    wait_log("back:Shell", after=read_log().rindex("back:Detail"))
    wait_screen(.7)
    mark = len(read_log())
    drive.tap("X", .5)
    log = wait_log("player-started:", 20, after=mark)
    assert ":subtitles=1:" in log[mark:]
    wait_log("video-state:PLAYING", after=mark)
    drive.tap("X", .45)
    wait_log("video-state:PAUSED", after=mark)
    actions("Up Down Select")
    wait_log("playback-menu:Subtitles:items=4", after=mark)
    changed = len(read_log())
    actions("Down Select")
    wait_log("player-started:", 20, after=changed)
    log = wait_log("video-state:PAUSED", after=changed)
    paused = [int(x) for x in re.findall(r"video-state:PAUSED:position_ms=(\d+)", log[mark:])]
    assert len(paused) >= 2 and abs(paused[-2] - paused[-1]) < 1000, paused
    wait_screen(.5)
    frame = rig.shot("paused-reload")
    width, height = map(int, rig.run(["identify", "-format", "%w %h", str(frame)]).stdout.split())
    assert rig.is_video_color(rig.pixel(frame, int(width * .23), int(height * .45))), "Lost the paused video frame"
    actions("Up Down Select")
    wait_log("playback-menu:Subtitles:items=7", after=changed)
    assert "subtitle-mount-failed" not in read_log()[mark:]
    actions("Down Select")
    wait_log("subtitle-delay:ms=-100", after=mark)
    actions("Down Select")
    wait_log("subtitle-delay:ms=0", after=mark)
    actions("Down Down Select")
    log = wait_log("subtitle-tools:search=false:translate=false:transcribe=false:", after=mark)
    if "transcribe=false:sync=true" in log[mark:]:
        actions("Select")
        wait_log("subtitle-sync:tracks=", after=mark)
        actions("Back")
    actions("Back Back Back")
    assert "video-state:PLAYING" not in read_log()[changed:]
    drive.tap("X", .35)
    wait_log("video-state:PLAYING", after=changed)
    wait_log("hud-hidden", 10, after=changed)
    wait_screen(.45)
    # White glyphs in the lower centre of this generated colour-bar frame
    # can only come from the SRT once the playback controls are gone.
    def check_caption(name):
        frame = rig.shot(name)
        # This region peaks below 60% without text. VLC scales its glyphs with
        # the video, so fully white pixels are rare even when the text is clear.
        white = rig.run(["convert", str(frame), "-gravity", "South", "-crop", "18%x28%+0+0",
                         "-colorspace", "Gray", "-threshold", "75%", "-format", "%[fx:mean]", "info:"])
        assert float(white.stdout) > .001, f"External subtitle wasn't visible in {name}"

    check_caption("external-subtitle")
    print("PASS authenticated external subtitle visible after paused reload, timing and server checks")
    skip = len(read_log())
    drive.tap("right", .55)
    wait_log("player-seek:position_ms=", after=skip)
    check_caption("skip-subtitle")
    print("PASS a short skip keeps the current subtitle visible")
    held_seeking()
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    wait_screen(.7)


def check_audio_start(root, jar):
    jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
    java = str(Path(jdk) / "bin/java") if jdk else "java"
    binary = os.environ.get("SCIOPTICON_RIG_BINARY")
    packaged = ["-Djpackage.app-path=" + binary] if binary else []
    subprocess.run([java, "-Xmx128m", *packaged, "-cp", jar, rig.DIR / "CheckAudioStart.java",
                    next(root.rglob("02.mp3"))], env=dict(os.environ, SCIOPTICON_MUTE_AUDIO="1"),
                   check=True, timeout=30)
    print("PASS fractional chapter start reaches the next file paused in mpv")


def audiobook():
    actions("Up Right Select")
    wait_log("library-loaded:Audio:")
    wait_screen(.65)
    drive.tap("Y", .55)
    wait_log("library-options:")
    actions("Down Select")
    for field, prefix in (("author", "si"), ("narrator", "he"), ("series", "re")):
        mark = len(read_log())
        actions("Select Down Select")
        rig.enter_text(prefix)
        wait_log(f"filter-search:{field}:ok=true", after=mark)
        wait_screen(.35)
        actions("Down Select Back")
        if field != "series":
            actions("Down")
    mark = len(read_log())
    actions("Back Back")
    wait_log("library-loaded:Audio:count=1:", after=mark)
    wait_screen(.55)
    drive.tap("Y", .55)
    wait_log("library-options:", after=mark)
    assert ":filters=3" in read_log()[mark:]
    print("PASS author, narrator and series prefix searches persist together")
    actions("Down " * 6 + "Select")
    wait_log("links-loaded:Authors:count=1")
    actions("Select")
    wait_log("shelf-loaded:Silo Narrator:count=1")
    actions("Back Back Down Select")
    wait_log("links-loaded:Book series:count=1")
    actions("Select")
    wait_log("shelf-loaded:Reading Order:count=1")
    actions("Back Back Down Select")
    wait_log("links-loaded:Narrators:count=1")
    actions("Select")
    wait_log("shelf-loaded:Helen Reed:count=1")
    mark = len(read_log())
    actions("Back Back Back")
    wait_log("library-loaded:Audio:", after=mark)
    wait_screen(.45)
    print("PASS author, series and narrator lists open matching books and restore focus")
    actions("Select")
    wait_log("detail-loaded:type=audiobook")
    wait_log("detail-actions:play=1:", after=mark)
    mark = len(read_log())
    actions("Right Select")
    wait_log("book-contents:page=Chapters:count=2", after=mark)
    actions("Back Right Right Right Select Select")
    assert "watched-updated:audiobook:" not in read_log()[mark:]
    for done in ("true", "false"):
        mark = len(read_log())
        actions("Select Down Select")
        wait_log("watched-updated:audiobook:" + done, after=mark)
        wait_log("detail-loaded:type=audiobook", after=mark)
        wait_screen(.45)
    print("PASS Chapters opens directly and returns focus to the book action")
    print("PASS audiobook completion defaults to Cancel, saves and can be undone")
    mark = len(read_log())
    drive.tap("Y", .45)
    wait_log("book-contents:page=Book:", after=mark)
    actions("Select")
    wait_log("book-contents:page=Chapters:count=2", after=mark)
    rig.shot("book-chapters")
    actions("Back Down Select")
    wait_log("book-contents:page=Parts:count=2")
    rig.shot("book-parts")
    actions("Down Select")
    wait_log("audio-ready:part=2:chapters=2:offset_ms=18000")
    mark = len(read_log())
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    wait_log("detail-actions:", after=mark)
    drive.tap("Y", .45)
    actions("Select Up Select")
    wait_log("audio-ready:part=1:chapters=2:offset_ms=0")
    print("PASS detail opens chapters and parts using whole-book positions")

    mark = len(read_log())
    actions("Up " + "Down " * 7 + "Up Select")  # About is just above Return to player.
    wait_log("book-about:open", after=mark)
    rig.shot("book-about")
    again = len(read_log())
    actions("Back Select")
    wait_log("book-about:open", after=again)
    assert "player-play:" not in read_log()[mark:] and "player-seek:" not in read_log()[mark:]
    actions("Back Back")
    wait_log("player-play:", after=again)
    print("PASS About this book restores focus and keeps playback paused until the menu closes")

    mark = len(read_log())
    actions("Up Down Select " + "Down " * 5 + "Select")
    wait_log("audio-rate:1.25", after=mark)
    actions("Right")
    wait_log("audio-rate:1.3", after=mark)
    assert "player-play:" not in read_log()[mark:] and "player-seek:" not in read_log()[mark:]
    assert "narration-default:" not in read_log()[mark:]
    actions("Left Down Select")
    wait_log("narration-default:1.25", after=mark)
    print("PASS narration preset stays open for fine adjustment until the default is saved")
    actions("Up Down Down Select Select")
    wait_log("bookmarks:count=1")
    mark = len(read_log())
    actions("Back Back Up Select Down Select")
    wait_log("audio-ready:part=2:chapters=2:offset_ms=18000", after=mark)
    wait_screen(2)
    actions("Select")
    wait_screen(.6)

    mark = len(read_log())
    timer = "Up Down Down Down Select"
    actions(timer + " Up Select")  # 30-minute default → 15 minutes.
    wait_log("sleep-timer:minutes=15", after=mark)
    actions(timer)
    rig.shot("current-sleep-timer")
    actions("Down Select")
    wait_log("sleep-timer:minutes=30", after=mark)
    actions(timer + " Up Up Select")
    wait_log("sleep-timer:minutes=0", after=mark)
    assert "player-play:" not in read_log()[mark:]
    print("PASS audiobook timer reopens on the active duration and cancels while paused")

    mark = len(read_log())
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    wait_log("detail-actions:", after=mark)
    wait_screen(.7)
    assert re.search(r"book-position:global_ms=(19|2\d)\d{3}:saved=true", read_log())
    rig.shot("book-progress")
    mark = len(read_log())
    actions("Right Right Select")
    wait_log("book-contents:page=Chapters:count=2:focus=1", after=mark)
    rig.shot("book-resume-chapter")
    actions("Back")
    drive.tap("X", .45)
    wait_log("audio-ready:part=2", after=mark)
    wait_log("audio-rate:1.25", after=mark)
    log = wait_log("player-started:", after=mark)
    assert 500 < int(re.search(r"start_ms=(\d+)", log[mark:])[1]) < 10000
    print("PASS Chapters opens on the saved chapter and leaves the resume point intact")
    print("PASS audiobook chapters, narration speed, bookmark and whole-book resume")
    mark = len(read_log())
    actions("Up Select")
    rig.shot("current-chapter")
    actions("Select")
    wait_log("player-seek:position_ms=0", after=mark)
    assert "audio-ready:" not in read_log()[mark:]
    print("PASS Chapters starts on the resumed chapter and restarts it in the same part")

    mark = len(read_log())
    drive.tap("X", .4, hold=.8)
    wait_log("player-pause:", after=mark)
    assert "mpv-speed:2.0" not in read_log()[mark:]
    print("PASS a long press still pauses narration at the selected audiobook speed")
    bookmarks = "Up Down Down Select Down"
    actions(bookmarks)
    rig.shot("saved-bookmark")
    actions("Select")
    wait_log("audio-ready:part=1:", after=mark)
    wait_log("video-state:PAUSED", after=read_log().rindex("audio-ready:part=1:"))
    print("PASS selecting a bookmark jumps directly to its file and keeps playback paused")
    actions(bookmarks)
    drive.tap("Y", .4)
    rig.shot("remove-bookmark")
    actions("Select")  # Cancel by default and return to the same bookmark.
    assert "bookmarks:count=0" not in read_log()[mark:]
    drive.tap("Y", .4)
    actions("Down Select")
    wait_log("bookmarks:count=0", after=mark)
    assert "player-play:" not in read_log()[mark:]
    print("PASS bookmark removal defaults to Cancel, restores focus and requires confirmation")
    actions("Back Back")
    for direction, part in (("Right", 2), ("Left", 1)):
        change = len(read_log())
        actions("Up " + direction)
        wait_log(f"audio-ready:part={part}:", after=change)
        start = read_log().rindex(f"audio-ready:part={part}:")
        paused = wait_log("video-state:PAUSED", after=start)
        assert ":start_ms=0:" in paused[start:]
    assert "player-play:" not in read_log()[mark:]
    print("PASS quick chapter changes keep pause across both files")
    actions("Back")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    jar = qr_classpath()
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder, rig.private_keyring() as bus:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = bus
        rig.DATA = Path(folder) / "app"
        root = Path(folder).resolve() / "media"
        media(root)
        if os.environ.get("SCIOPTICON_VIDEO_BACKEND") == "mpv":
            check_audio_start(root, jar)
        with server(root) as origin:
            try:
                profile_headers = setup(origin)
                accounts(origin, profile_headers)
                party(origin, profile_headers, jar)
                subtitles()
                audiobook()
            finally:
                rig.stop_app()
