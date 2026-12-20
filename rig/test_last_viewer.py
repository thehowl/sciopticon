#!/usr/bin/env python3
"""Leave a second household at its picker, then relaunch in Automatic mode."""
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
    guest = api(base, "profiles", dict(name="Guest"), headers)
    api(base, "settings/values/catalog.hide_unwatched_episode_overviews?scope=profile",
        dict(value=True), {**headers, "X-Profile-Id": guest["id"]}, method="PUT")
    other = secrets.token_hex(8)
    api(base, "admin/users", dict(username="sam", email="sam@example.test", password=other, role="user",
                                  create_default_profile=True, default_profile_name="Sam"), headers)
    session = api(base, "auth/login", dict(username="sam", password=other))
    viewer = {"Authorization": "Bearer " + session["access_token"]}
    primary, = api(base, "profiles", headers=viewer)["items"]
    api(base, "profiles", dict(name="Family"), {**viewer, "X-Profile-Id": primary["id"]})

    def leave_at_picker(add=False, same=False):
        wait_log("home-loaded:")
        wait_log("overviews=true")
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Down Down Down Select")
        wait_log("accounts:servers=1:logins=" + ("1" if add else "2"), after=mark)
        actions("Select" if same else "Down Select")
        if add:
            wait_log("sign-in-options:password=true", after=mark)
            fill("sam", other)
            actions("Select")
        wait_log("authenticated", after=mark)
        wait_log("profile-picker:count=2", after=mark)
        assert "shell:entered:" not in read_log()[mark:]
        rig.stop_app()

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_log("profile-picker:count=2")
    actions("Right Select")
    wait_log("profile-offer")
    actions("Select")
    wait_log("profile-launch:Automatic")
    leave_at_picker(add=True)
    rig.start_app(None)
    wait_log("home-loaded:", 7)
    wait_log("overviews=true")
    assert "profile-prompt:" not in read_log() and "profile-offer" not in read_log()
    print("PASS closing a second household's picker reopens the last viewer and their spoiler setting")

    leave_at_picker(same=True)
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log("overviews=true")
    print("PASS leaving the active account at its picker restores the same unlocked profile by ID")

    leave_at_picker()
    pin = str(1000 + secrets.randbelow(9000))
    api(base, "profiles/" + guest["id"], dict(pin=pin), headers, method="PATCH")
    rig.start_app(None)
    wait_log("profile-verification:picker")
    wait_log("profile-picker:count=2")
    assert "shell:entered:" not in read_log()
    actions("Right Select")
    rig.enter_text(pin)
    wait_log("profile-selected:Guest")
    leave_at_picker()
    rig.start_app(None)
    wait_log("home-loaded:")
    wait_log("overviews=true")
    assert "profile-verification:picker" not in read_log()
    print("PASS a new PIN must be verified before the remembered profile can reopen")

    leave_at_picker(same=True)
    rig.start_app(None)
    wait_log("profile-picker:count=2")
    assert "shell:entered:" not in read_log()
    actions("Right Select")
    rig.enter_text(pin)
    wait_log("profile-selected:Guest")
    print("PASS clearing the active profile also clears PIN authorization")

    leave_at_picker()
    api(base, "profiles/" + guest["id"], headers=headers, method="DELETE")
    rig.start_app(None)
    wait_log("profile-verification:picker", 6)
    wait_log("profile-picker:count=1")
    assert "shell:entered:" not in read_log()
    rig.shot("missing-viewer")
    actions("Select")
    wait_log("profile-selected:Test")
    wait_log("home-loaded:")
    wait_log("overviews=false")
    print("PASS a deleted profile leaves a choice and never opens a different viewer automatically")

    # A second origin for the same disposable Silo has no saved login.
    # Stop at its sign-in screen before creating one.
    mark = len(read_log())
    drive.tap("START", .4)
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=2", after=mark)
    actions("Down " * 4 + "Select")
    wait_log("navigate:AddServer", after=mark)
    alternate = base.replace("127.0.0.1", "localhost")
    fill(alternate)
    actions("Select")
    wait_log("http-approval-required", after=mark)
    actions("Right Select")
    wait_log("server-connected:" + alternate, after=mark)
    wait_log("sign-in-options:password=true", after=mark)
    rig.stop_app()
    rig.start_app(None)
    wait_log("profile-selected:Test", 7)
    wait_log("home-loaded:")
    assert "sign-in-options:" not in read_log() and "accounts:servers=" not in read_log()
    print("PASS leaving a new server before sign-in returns to the viewer on the original server")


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
