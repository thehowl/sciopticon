#!/usr/bin/env python3
"""Verify first-use and saved profile startup choices on a disposable household."""
import os
import secrets
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log
from test_server_features import api, server
from test_titles import media, setup


def exercise(root, base):
    password, headers, _, _ = setup(base)

    def restart():
        rig.stop_app()
        rig.start_app(None)

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("profile-offer", 6)
    assert "shell:entered:" not in read_log()
    rig.shot("remember-viewer")
    restart()
    wait_log("profile-offer")
    actions("Back")
    wait_log("profile-launch:EveryTime")
    wait_log("home-loaded:")
    print("PASS the only unprotected viewer skips the picker, an unanswered offer survives, and cancelling chooses Ask")

    restart()
    wait_log("profile-prompt:EveryTime")
    wait_log("home-loaded:")
    assert "profile-offer" not in read_log()
    if not os.environ.get("RIG_GAMESCOPE"):
        drive.tap("RB", .5)
        wait_log("library-loaded:Movies:")
        actions("Select")
        wait_log("detail-actions:")
        mark = rig.minimize_app()
        actions("Back")
        wait_log("back:Shell", after=mark)
        assert "profile-prompt:" not in read_log()[mark:]
        print("PASS the only unlocked viewer keeps the open detail after minimizing")
    drive.tap("START", .4)
    actions("Down Select Select")
    wait_log("navigate:Profiles")
    wait_log("profile-picker:count=1")
    rig.shot("explicit-picker")
    mark = len(read_log())
    actions("Select")
    wait_log("shell:entered:Home", after=mark)
    print("PASS Ask skips an unnecessary choice but the picker still opens from Settings")

    pin = str(1000 + secrets.randbelow(9000))
    api(base, "profiles/" + headers["X-Profile-Id"], dict(pin=pin), headers, method="PATCH")
    restart()
    wait_log("profile-prompt:EveryTime")
    wait_log("profile-picker:count=1")
    assert "shell:entered:" not in read_log()
    rig.shot("only-viewer-locked")
    actions("Select")
    rig.enter_text(pin)
    wait_log("home-loaded:")
    assert "profile-offer" not in read_log()
    print("PASS a new PIN on the only profile requires verification on launch")
    if not os.environ.get("RIG_GAMESCOPE"):
        mark = rig.minimize_app()
        wait_log("profile-prompt:EveryTime", after=mark)
        wait_log("profile-picker:count=1", after=mark)
        actions("Select")
        assert "shell:entered:" not in read_log()[mark:]
        rig.enter_text(pin)
        wait_log("home-loaded:", after=mark)
        print("PASS a lone protected viewer needs the PIN again after minimizing")

    verified = api(base, f"profiles/{headers['X-Profile-Id']}/verify-pin", dict(pin=pin),
                   {"Authorization": headers["Authorization"]})
    headers["X-Profile-Token"] = verified["profile_token"]
    api(base, "profiles", dict(name="Guest"), headers)
    restart()
    wait_log("profile-prompt:EveryTime")
    wait_log("profile-picker:count=2")
    assert "shell:entered:" not in read_log()
    actions("Right Select")
    wait_log("profile-selected:Guest")
    wait_log("home-loaded:")
    print("PASS two viewers get the picker on every launch")

    drive.tap("START", .4)
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=1:profiles=2")
    other = secrets.token_hex(8)
    api(base, "admin/users", dict(username="sam", email="sam@example.test", password=other, role="user",
                                  create_default_profile=True, default_profile_name="Sam"), headers)
    mark = len(read_log())
    actions("Down Select")
    wait_log("sign-in-options:password=true", after=mark)
    fill("sam", other)
    actions("Select")
    wait_log("profile-selected:Sam")
    wait_log("shell:entered:Home", after=mark)
    assert "profile-offer" not in read_log()
    restart()
    wait_log("accounts:servers=1:logins=2")
    assert "shell:entered:" not in read_log()
    actions("Back")
    assert "back:Profiles" not in read_log()
    rig.shot("ask-account")
    actions("Down Select")
    wait_log("profile-selected:Sam")
    wait_log("shell:entered:Home")
    print("PASS Ask starts with the account choice and opens its only unlocked viewer directly")
    if not os.environ.get("RIG_GAMESCOPE"):
        mark = rig.minimize_app()
        wait_log("accounts:servers=1:logins=2", after=mark)
        actions("Back")
        assert "back:Shell" not in read_log()[mark:] and "shell:entered:" not in read_log()[mark:]
        print("PASS with multiple accounts, a return also asks for the account before the viewer")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=45)
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
