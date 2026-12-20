#!/usr/bin/env python3
"""Verify profile selection after minimizing or changing games."""
import os
import subprocess
import tempfile
from contextlib import closing
from pathlib import Path

from Xlib import X, Xatom, display

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions, qr_classpath
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, eventually, server
from test_titles import media, setup


def switch_game(overlay=False):
    with closing(display.Display(rig.DISPLAY)) as d:
        root = d.screen().root
        game, other = 1234, 769 if overlay else 1235
        frame, = [w for w in root.query_tree().children if w.get_wm_name() == "Sciopticon"]

        def prop(window, key, value):
            window.change_property(d.intern_atom(key), Xatom.CARDINAL, 32, [value])

        def focused(key):
            p = root.get_full_property(d.intern_atom(key), Xatom.CARDINAL)
            return p.value[0] if p and len(p.value) else None

        def activate(window, app, as_overlay=False):
            if not as_overlay:
                prop(root, "GAMESCOPECTRL_BASELAYER_APPID", app)
                prop(root, "GAMESCOPECTRL_BASELAYER_WINDOW", window.id)
            expected = game if as_overlay else app
            eventually(lambda: focused("GAMESCOPE_FOCUSED_APP") == app and
                       focused("GAMESCOPE_FOCUSED_APP_GFX") == expected, timeout=6)

        prop(frame, "STEAM_GAME", game)
        activate(frame, game)
        mark = len(read_log())
        second = root.create_window(0, 0, 1280, 800, 0, X.CopyFromParent, X.InputOutput, X.CopyFromParent)
        prop(second, "STEAM_GAME", other)
        if overlay:
            prop(second, "STEAM_OVERLAY", 1)
            prop(second, "STEAM_INPUT_FOCUS", 1)
        second.map()
        try:
            activate(second, other, overlay)
            wait_log("input-foreground:false", 4, after=mark)
            wait_screen(.6)
        finally:
            second.destroy()
            activate(frame, game)
        wait_log("input-foreground:true", 4, after=mark)
        wait_screen(.5)
        return mark


def exercise(root, base):
    leave = switch_game if os.environ.get("RIG_GAMESCOPE") else rig.minimize_app
    password, headers, _, _ = setup(base)
    api(base, "profiles", dict(name="Guest"), headers)
    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Right Select")
    wait_log("profile-offer")
    actions("Back")
    wait_log("profile-launch:EveryTime")
    wait_log("home-loaded:")
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    mark = len(read_log())
    if os.environ.get("RIG_GAMESCOPE"):
        switch_game(overlay=True)
    else:
        with rig.background_app():
            wait_screen(.6)
    actions("Select")
    wait_log("detail-actions:", after=mark)
    assert "profile-prompt:" not in read_log()[mark:]
    print("PASS focus loss alone keeps the current viewer and movie selection")

    mark = leave()
    wait_log("profile-prompt:EveryTime", 4, after=mark)
    assert "shell:entered:" not in read_log()[mark:]
    rig.shot("return-picker")
    actions("Back")
    wait_log("navigate:Accounts", after=mark)
    actions("Back")
    wait_log("back:Profiles", after=mark)
    assert "back:Detail" not in read_log()[mark:]
    actions("Select")
    wait_log("profile-selected:Test", after=mark)
    wait_log("home-loaded:", after=mark)
    print("PASS returning to a hidden detail requires a viewer and clears the previous viewer’s navigation history")

    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:", after=mark)
    mark = len(read_log())
    drive.tap("X", .5)
    session, _ = rig.wait_player(mark, "Film")
    wait_log("video-state:PLAYING", after=mark)
    mark = leave()
    assert "profile-prompt:" not in read_log()[mark:] and "player-stop:" not in read_log()[mark:]
    rig.check_video("playing-on-return")
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)
    mark = leave()
    wait_log("profile-prompt:EveryTime", 5, after=mark)
    rig.check_stopped(session)
    events = read_log()[mark:]
    assert events.index(f"player-stop:session={session}:acknowledged=true") < events.index("profile-prompt:")
    actions("Right Select")
    wait_log("profile-selected:Guest", after=mark)
    wait_log("home-loaded:", after=mark)
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS running video stays open; a paused movie reports its stop before a different viewer enters")

    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down " * 9 + "Select Down Down Select")
    rig.shot("return-setting")
    actions("Down")
    rig.shot("return-timed")
    actions("Select")
    wait_log("profile-launch:AfterOneHour")
    actions("Back Back")
    wait_log("back:Shell")
    mark = leave()
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:", after=mark)
    assert "profile-prompt:" not in read_log()[mark:]
    rig.close_window()
    rig.start_app(None)
    wait_log("profile-selected:Guest")
    wait_log("home-loaded:")
    assert "profile-prompt:" not in read_log()
    print("PASS a short absence and a quick clean relaunch keep the timed viewer")

    # An unclean exit leaves no trusted timestamp. Closing the resulting
    # picker without choosing anyone must not restart the one-hour window.
    rig.stop_app()
    rig.start_app(None)
    wait_log("profile-prompt:AfterOneHour")
    wait_screen(.6)
    rig.close_window()
    rig.start_app(None)
    wait_log("profile-prompt:AfterOneHour", 5)
    wait_screen(.6)
    assert "profile-selected:" not in read_log()
    actions("Right Select")
    wait_log("profile-selected:Guest")
    wait_log("home-loaded:")
    print("PASS closing an unanswered timed prompt still requires a viewer on relaunch")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    if os.environ.get("RIG_GAMESCOPE"):
        os.environ["SteamGameId"] = "1234"
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=60)
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
        jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
        java = str(Path(jdk) / "bin/java") if jdk else "java"
        subprocess.run([java, "-Xmx128m", "-cp", qr_classpath(), rig.DIR / "CheckProfileTimer.java"],
                       cwd=root, check=True, timeout=30)
