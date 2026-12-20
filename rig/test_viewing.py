#!/usr/bin/env python3
"""Exercise real markers, device overrides, spoiler settings and resume positions."""
import os
import re
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import media, setup


def exercise(root, base, password, headers, movie, series):
    keys = {item["key"] for item in api(base, "settings/contract", headers=headers)["definitions"]}
    has_next_up = "playback.next_up_enabled" in keys
    has_sizing = "player.video_gravity" in keys

    def detail():
        return api(base, f"catalog/items/{movie}", headers=headers)

    for file in detail()["versions"]:
        api(base, f"markers/files/{file['file_id']}",
            {"intro": {"start_seconds": 0, "end_seconds": 15}, "credits": {"start_seconds": 70, "end_seconds": 86}},
            headers, method="PUT")
    first = api(base, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"][0]
    for file in api(base, "catalog/items/" + first["content_id"], headers=headers)["versions"]:
        api(base, f"markers/files/{file['file_id']}", {"recap": {"start_seconds": 0, "end_seconds": 10}},
            headers, method="PUT")
    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_log(":intro=ask:credits=false")
    wait_screen(.55)
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 6 + "Select")
    wait_log("viewing-options")
    rig.shot("playback-settings")
    actions("Select Down Select")
    wait_log("intro=always:credits=false", 5)
    actions("Down Select")
    wait_log(":recap=true", 5)
    actions("Down Select")
    wait_log("intro=always:credits=true", 5)
    if has_next_up:
        actions("Down")
    actions("Down Select")
    wait_log("autoplay:true", 5)
    actions("Down Select Up Up Up Select")
    wait_log(":next=5:autoplay=true", 5)
    actions("Down Select Up Up Select")
    wait_log("resume-rewind:3", 5)
    actions("Down Select")
    wait_log("images=true:overviews=false", 5)
    actions("Down Select")
    wait_log("images=true:overviews=true", 5)
    actions("Down Select Down Select")
    wait_log("autoplay-limit:4", 5)
    actions("Select Up Select")
    wait_log("autoplay-limit:3", 5)
    print("PASS intro, Up Next, resume rewind and still watching open on the saved choices")
    actions("Down Select Down Down Down Select")
    wait_log("resolution=1080p:bitrate=null", 5)
    actions("Down Select" + " Down" * 9 + " Select")
    wait_log("resolution=1080p:bitrate=6000", 5)
    rig.shot("device-settings")
    actions("Down " * 9 + "Select Up Up Select")
    wait_log("buffering-mode:never:supported=true")
    if has_sizing:
        actions("Down Select Down Select")
        wait_log(":sizing=Zoom")
    rig.stop_app()
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log("intro=always:credits=true:next=5:autoplay=true:images=true:overviews=true")
    wait_log(":recap=true")
    wait_log("resolution=1080p:bitrate=6000")
    wait_log("buffering-mode:never:supported=true")
    if has_sizing:
        wait_log(":sizing=Zoom")
        print("PASS the device's default video sizing survives relaunch")
    wait_screen(.55)
    print("PASS device overrides and profile spoiler settings survive relaunch")
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    drive.tap("X", .5)
    wait_log("skip-prompt:intro:Skipped", 10)
    wait_log("player-plan:quality=1080p:")
    wait_log(":cap_kbps=6000")
    wait_log("learned_limit=ignore")
    print("PASS never lowering quality also ignores learned limits after restarting")
    print("PASS resolution and bitrate settings reach the first plan after restarting")
    wait_log("player-seek:position_ms=15000")
    wait_screen(.4)
    rig.shot("watch-intro")
    drive.tap("Y", .5)
    wait_log("player-seek:position_ms=0")
    mark = len(read_log())
    drive.tap("START", .4)
    wait_log("video-state:PAUSED", after=mark)
    menu = wait_log("playback-menu:Playback:", after=mark)
    count = int(re.search(r"playback-menu:Playback:items=(\d+)", menu[mark:])[1])
    actions("Down " * (count - 2))
    rig.shot("intro-options")
    for mode in ("never", "ask", "always"):
        changed = len(read_log())
        actions("Select")
        wait_log(f"intro={mode}:credits=true", 5, after=changed)
    assert "video-state:PLAYING" not in read_log()[mark:]
    other = api(base, "settings/values/effective?keys=playback.intro_skip_mode",
                headers={**headers, "X-Silo-Device-Id": "other-display"})
    assert other["items"][0]["value"] == "ask"
    drive.tap("B", .5)
    wait_log("video-state:PLAYING", after=mark)
    assert not any(event in read_log()[mark:] for event in ("player-seek:", "skip-prompt:intro:", "player-started:"))
    print("PASS cycling intro behavior in playback stays on this device and preserves the earlier undo")
    print("PASS automatic skip offers undo, Menu pauses inside intro, undo prevents repeated skips")
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    for _ in range(4):
        drive.tap("RB", .35)
    drive.tap("B", .5)
    wait_log("acknowledged=true", after=mark)
    wait_log("plan-summary:none:stalls=0:ok=true", after=mark)
    wait_screen(.6)
    saved = detail()["user_data"]["position_seconds"]
    assert 40 <= saved <= 48, saved
    # The fixture starts with a movie row and a series row. A library
    # playback adds Continue Watching before both, without a relaunch.
    mark = len(read_log())
    drive.tap("LB", .5)
    wait_log("home-loaded:rows=3:items=3", after=mark)
    actions("Up")
    wait_screen(.5)
    rig.shot("home-resume")
    print("PASS Continue Watching appears when returning from the movie library")
    mark = len(read_log())
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:", after=mark)
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")
    mark = len(read_log())
    drive.tap("X", .6)
    wait_log("next-ready:")
    wait_log("player-seek:position_ms=10000", after=mark)
    wait_screen(.7)
    drive.tap("LB", .8)
    positions = re.findall(r"player-seek:position_ms=(\d+)", read_log()[mark:])
    assert len(positions) == 2 and int(positions[1]) < 5000, positions
    assert "skip-prompt:recap:" not in read_log()[mark:]
    print("PASS automatic recap skip survives relaunch and rewinding plays the same recap")
    wait_log("on-deck:count=1", after=read_log().rindex("open-player:"))
    drive.tap("X", .4)
    actions("Down Down")
    wait_screen(.45)
    rig.shot("on-deck")
    mark = len(read_log())
    actions("Select")
    wait_log("replace:Player", after=mark)
    wait_log("acknowledged=true", after=mark)
    log = wait_log("player-started:", 15, after=mark)
    start = int(re.search(r"start_ms=(\d+)", log[mark:])[1])
    assert abs(start - (saved - 3) * 1000) < 150, (start, saved)
    print("PASS On deck stops the episode and resumes a different title")
    print("PASS resumed video rewinds the configured three seconds")
    for _ in range(3):
        drive.tap("RB", .38)
    wait_log("skip-prompt:credits:Skipped", 7, after=mark)
    wait_log("player-seek:position_ms=86000", after=mark)
    drive.tap("Y", .5)
    wait_log("player-seek:position_ms=70000", after=mark)
    print("PASS automatic credit skip stops before the post-credits scene and can be undone")
    mark = len(read_log())
    actions("Back")
    wait_log("library-loaded:Shows:", after=mark)
    wait_screen(.5)
    drive.tap("X", .6)
    wait_log("next-ready:", after=mark)
    wait_log("player-started:", after=read_log().rindex("open-player:"))
    wait_screen(.5)
    mark = len(read_log())
    drive.tap("X", .5)
    log = wait_log("video-state:PAUSED", after=mark)
    # This episode now starts beyond the ten-second recap.
    paused = int(re.search(r"video-state:PAUSED:position_ms=(\d+)", log[mark:])[1])
    assert 10000 <= paused < 14500, paused
    for _ in range(7):
        drive.tap("RB", .35)
    target = int(re.findall(r"player-seek:position_ms=(\d+)", read_log()[mark:])[-1])
    assert 80000 <= target < 84500, target
    assert "up-next:early" not in read_log()[mark:]
    drive.tap("X", .4)
    wait_log("up-next:early", 10)
    wait_screen(.4)
    rig.shot("up-next-early")
    print("PASS early Up Next appears at the configured point")
    mark = len(read_log())
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings", after=mark)
    actions("Down " * 6 + "Select")
    wait_log("viewing-options", after=mark)
    actions("Select Down Down Down Select")
    wait_log("intro=ask:credits=true", after=mark)
    actions("Down " * (10 if has_next_up else 9) + "Select Up Up Up Select")
    wait_log("resolution=auto:bitrate=6000", after=mark)
    # An inherited ceiling and an explicitly uncapped device are distinct.
    key = "playback.max_bitrate_kbps"
    api(base, f"settings/values/{key}?scope=profile", dict(value=6345), headers, method="PUT")
    mark = len(read_log())
    actions("Down Select" + " Up" * 8 + " Select")
    wait_log("resolution=auto:bitrate=null", after=mark)
    other = api(base, f"settings/values/effective?keys={key}",
                headers={**headers, "X-Silo-Device-Id": "other-display"})
    assert other["items"][0]["value"] == 6345
    mark = len(read_log())
    actions("Select Up Select")
    wait_log("resolution=auto:bitrate=6345", after=mark)
    print("PASS No limit uncaps only this device and Use profile setting restores the inherited bitrate")
    print("PASS resolution and bitrate overrides clear independently")
    mark = len(read_log())
    actions("Down " * 6 + "Select")
    wait_log(":recap=false", after=mark)
    print("PASS removing the recap override restores the profile default")
    actions("Back Back")
    print("PASS removing an intro override restores the profile default")

    def check_filter(button, library, sort):
        mark = len(read_log())
        drive.tap(button, .48)
        wait_log(f"library-loaded:{library}:count=1:sort={sort}", after=mark)

    check_filter("LB", "Movies", "Default")
    mark = len(read_log())
    drive.tap("Y", .45)
    wait_log("library-options:", after=mark)
    actions("Right Back")
    wait_log("library-loaded:Movies:count=1:sort=Title", after=mark)
    check_filter("RB", "Shows", "Default")

    def change_profile(selection, name, prefs):
        mark = len(read_log())
        drive.tap("START", .35)
        actions("Select")
        wait_log(":Profiles", after=mark)  # Add profile rechecks for viewers created on another device.
        wait_screen(.65)
        actions(selection)
        wait_log("profile-selected:" + name, after=mark)
        if has_sizing:
            wait_log(":sizing=" + ("Zoom" if name == "Test" else "Fit"), after=mark)
        wait_log("home-loaded:", after=mark)
        wait_log(prefs, after=mark)
        wait_screen(.5)

    api(base, "profiles", {"name": "Viewer"}, headers)
    change_profile("Right Select", "Viewer", "credits=false:next=30:autoplay=false:images=false:overviews=false")
    check_filter("RB", "Movies", "Default")
    change_profile("Select", "Test", "credits=true:next=5:autoplay=true:images=true:overviews=true")
    check_filter("RB", "Movies", "Title")
    print("PASS switching profiles isolates device preferences and spoiler settings")
    print("PASS library sort stays with the original library and profile")

    def remember_sort(enabled):
        mark = len(read_log())
        drive.tap("Y", .45)
        wait_log("library-options:", after=mark)
        actions("Down " * 5 + "Select")
        wait_log("preserve-filters:" + str(enabled).lower(), after=mark)
        rig.shot("remember" if enabled else "forget")
        actions("Back")
        wait_log("library-loaded:Movies:", after=mark)

    remember_sort(False)
    check_filter("RB", "Shows", "Default")
    check_filter("LB", "Movies", "Title")
    change_profile("Right Select", "Viewer", "credits=false:next=30:autoplay=false:images=false:overviews=false")
    change_profile("Select", "Test", "credits=true:next=5:autoplay=true:images=true:overviews=true")
    check_filter("RB", "Movies", "Default")
    remember_sort(True)
    print("PASS disabling saved filters keeps this session's sort and clears it on a profile switch")

    mark = len(read_log())
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings", after=mark)
    actions("Down " * 6 + "Select")
    wait_log("viewing-options", after=mark)
    if has_next_up:
        actions("Down " * 3 + "Select Down Select")
        wait_log(":next_up=false", after=mark)
    # Reset is just above Refresh and Back, regardless of optional settings.
    actions("Down " * 25 + "Up Up Select")
    rig.shot("confirm-reset")
    actions("Select")
    assert "playback-reset:" not in read_log()[mark:]
    actions("Select Down Select")
    expected = 4 + int(has_next_up) + int(has_sizing)
    wait_log(f"playback-reset:requested={expected}:confirmed=true", after=mark)
    if has_sizing:
        wait_log(":sizing=Fit", after=mark)
    wait_log("buffering-mode:always:supported=true", after=mark)
    wait_log("credits=false:next=30:autoplay=false:images=true:overviews=true", after=mark)
    wait_log(":next_up=true", after=mark)
    wait_screen(.45)
    rig.shot("reset")
    print("PASS reset defaults to cancel, then clears only playback overrides and preserves profile spoilers")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        media(root / "media")
        with server(root / "media") as base:
            try:
                exercise(root, base, *setup(base))
            finally:
                rig.stop_app()
