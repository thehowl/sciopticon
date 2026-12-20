#!/usr/bin/env python3
"""Check the Silo device preferences and the text the player actually draws."""
import os
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import alternate_audio, media, setup


def exercise(root, base, password, headers):
    # The profile prefers a language absent from this film. Let this device
    # use the available English track when subtitles are always on.
    language = "playback.subtitle_language"
    api(base, f"settings/values/{language}?scope=profile", dict(value="ar"), headers, method="PUT")
    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_log("viewing-settings:")
    wait_screen(.55)
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 7 + "Select")
    wait_log("language-options")
    rig.shot("languages")

    def change(sequence):
        mark = len(read_log())
        actions(sequence)
        wait_log("viewing-settings:", 5, after=mark)

    actions("Down Select")
    rig.shot("profile-language")
    change("Up Select")  # Arabic → No preference
    actions("Select")
    rig.shot("device-language")
    actions("Back Up")
    other = api(base, f"settings/values/effective?keys={language}",
                headers={**headers, "X-Silo-Device-Id": "other-display"})["items"][0]
    assert other["scope"] == "profile" and other["value"] == "ar"
    print("PASS clearing the subtitle language on this device preserves the profile language")

    # Sharing is opt-in. A second device lets us observe the profile's values.
    def profile_value(key):
        values = api(base, f"settings/values/effective?keys=playback.{key}",
                     headers={**headers, "X-Silo-Device-Id": "other-display"})
        return values["items"][0]

    def profile_style():
        return profile_value("subtitle_appearance")

    brightness = dict(sdr=40, hdr=70, dolbyVision=60)
    api(base, "settings/values/playback.subtitle_brightness?scope=profile", dict(value=brightness), headers, method="PUT")
    # Other clients allow percentages between our five-point steps.
    style = profile_style()["value"]
    if "textOpacity" in style:
        api(base, "settings/values/playback.subtitle_appearance?scope=profile",
            dict(value=dict(style, textOpacity=82)), headers, method="PUT")
    mark = len(read_log())
    actions("Down " * 7 + "Select Select")
    assert "subtitle-scope:" not in read_log()[mark:]
    change("Select Down Select")
    wait_log("subtitle-scope:profile=true:confirmed=true", after=mark)
    actions("Up Up Up Select")
    if "textOpacity" in style:
        actions("Down Down Down Select")
        rig.shot("opacity-82")
        actions("Select Select Down Back")
        assert profile_style()["value"]["textOpacity"] == 82
        change("Select Down Down Down Down Select")
        assert profile_style()["value"]["textOpacity"] == 100
        actions("Up Up Up")
        print("PASS custom opacity survives confirmation and preview cancellation; applying 100% saves it")
    change("Select Up Select")
    shared = profile_style()
    assert shared["scope"] == "profile" and shared["value"]["fontSize"] == "medium"
    # Reset follows the chosen scope. SDR is the only brightness range the Linux player uses.
    actions("Down " * 16 + "Up Select")
    rig.shot("reset-style")
    actions("Select")
    assert profile_style()["value"] == shared["value"]
    assert profile_value("subtitle_brightness")["value"] == brightness
    change("Select Down Select")
    assert profile_style()["value"] == style
    assert profile_value("subtitle_brightness")["value"] == dict(brightness, sdr=100)
    print("PASS reset defaults to Cancel and restores the profile style and SDR brightness without changing HDR")
    # Adjust the focused color and brightness without opening their pickers.
    change("Down Down Right")
    rig.shot("profile-yellow")
    assert profile_style()["value"] == dict(style, fontColor="#ffff00")
    change("Left")
    change("Down " * (8 if "textOpacity" in style else 7) + "Left")
    assert profile_value("subtitle_brightness")["value"] == dict(brightness, sdr=90)
    change("Right")
    assert profile_value("subtitle_brightness")["value"] == dict(brightness, sdr=100)
    actions("Up " * 10)
    print("PASS inline color and SDR adjustments respect profile scope and preserve other ranges")
    change("Select Up Select")
    mark = len(read_log())
    change("Back Down Down Down Select Down Select")
    wait_log("subtitle-scope:profile=false:confirmed=true", after=mark)
    print("PASS subtitle sharing defaults to Cancel, then saves to the profile on confirmation")
    actions("Up " * 7)
    change("Down Down Select Down Select")
    actions("Down Down Select")
    rig.shot("appearance")
    change("Select Down Down Select")
    change("Down Down Select Down Select")
    rig.shot("appearance-yellow")
    change("Down " * 8 + "Select " + "Down " * 6 + "Select")
    rig.shot("brightness-40")
    assert profile_style()["value"] == shared["value"]
    print("PASS changing subtitle size and color on this device preserves the other display’s style")
    actions("Back")
    change("Down Select Down Select")
    wait_log("description-language:ar")
    rig.stop_app()
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log("description-language:ar")
    print("PASS profile description language survives restart")
    wait_screen(.55)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    drive.tap("X", .5)
    log = wait_log("player-started:", 20)
    assert ":subtitles=1:" in log and ":subtitle=0" in log
    wait_log("video-state:PLAYING")
    wait_log("hud-hidden", 10)
    wait_screen(.55)
    frame = rig.shot("styled-subtitle")
    # 40% yellow in the lower black bar. Allow for VLC's chroma interpolation.
    yellow = rig.run(["convert", str(frame), "-gravity", "South", "-crop", "30%x25%+0+0",
                      "-fx", "abs(r-.4)<.03&&abs(g-.4)<.03&&b<.05?1:0", "-format", "%[fx:mean]", "info:"])
    assert float(yellow.stdout) > .004, "Dim yellow subtitle not visible"
    assert "subtitle-mount-failed" not in read_log()
    print("PASS external subtitles, saved size and yellow text at 40% brightness after restart")

    # Clear the device brightness override during playback.
    mark = len(read_log())
    actions("Up Down Select")
    wait_log("playback-menu:Subtitles:items=7", after=mark)
    actions("Down " * 5 + "Select")
    wait_screen(.45)
    rig.shot("player-appearance")
    change("Down " * 11 + "Select")
    wait_screen(.45)
    rig.shot("full-brightness")
    actions("Back Back Back")
    wait_log("hud-hidden", 10, after=mark)
    wait_screen(.55)
    frame = rig.shot("restored-subtitle")
    assert "player-started:" not in read_log()[mark:]
    bright = rig.run(["convert", str(frame), "-gravity", "South", "-crop", "30%x25%+0+0",
                      "-fx", "r>.85&&g>.85&&b<.05?1:0", "-format", "%[fx:mean]", "info:"])
    native = "video-engine:mpv:" in read_log()
    assert (float(bright.stdout) > .004) == native, "Only mpv should change brightness mid-session"
    print("PASS edited subtitles in player, kept session, verified decoder-specific brightness")
    if os.environ.get("SCIOPTICON_RIG_REMOTE") == "1":
        change_subtitles()


def change_subtitles():
    """Use one approved connection to unmount and remount a sidecar."""
    import re
    from remote import phone
    mark = len(read_log())
    port = int(re.findall(r"remote:listening:(\d+)", wait_log("remote:listening:"))[-1])
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")
        state = receive()
        track = state["selectedSubtitleTrackId"]
        assert track is not None
        audio = [(t["title"], t["detail"]) for t in state["audioTracks"]]
        assert audio == [("Italian · Isaac Commentary", "AAC Mono"), ("English", "E-AC3 5.1")], audio
        print("PASS the phone receives the same commentary name, audio format and layout as the player")
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"])
        # Switch audio locally. Later server plans must keep the new language.
        alternate, = [t["trackId"] for t in state["audioTracks"] if t["trackId"] != state["selectedAudioTrackId"]]
        send("control", name="select_audio_track", trackId=alternate)
        receive(matches=lambda s: s.get("selectedAudioTrackId") == alternate)
        for target in (None, track):
            mark = len(read_log())
            send("control", name="select_subtitle_track", trackId=target)
            wait_log("player-started:", 15, after=mark)
            updated = receive(matches=lambda s: s.get("selectedSubtitleTrackId") == target and not s["isLoading"])
            assert updated["sessionId"] == state["sessionId"] and not updated["isPlaying"]
            assert updated["selectedAudioTrackId"] == alternate
            assert "player-audio:confirmed=0" in read_log()[mark:]
        send("control", name="stop")
        wait_log("remote:stopped", after=mark)
    print("PASS approved phone, paused session and switched audio survive subtitle removal and selection")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        media(root / "media")
        for movie in (root / "media/movies").rglob("*.mp4"):
            movie.with_suffix(".en.srt").write_text("1\n00:00:00,000 --> 00:01:17,000\nHello Silo\n")
        alternate_audio(root / "media/movies")
        with server(root / "media") as base:
            try:
                password, headers, _, _ = setup(base)
                movies = next(lib["id"] for lib in api(base, "user/libraries", headers=headers)["items"]
                              if lib["type"] == "movies")
                api(base, f"library-playback-prefs/{movies}", dict(audio_language="eng"), headers, method="PATCH")
                exercise(root, base, password, headers)
            finally:
                rig.stop_app()
