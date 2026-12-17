#!/usr/bin/env python3
"""Invite signup and temporary-password sign-in on an isolated local server."""
import os
import secrets
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server


def connect(base, data):
    rig.DATA = data
    drive.reset_pad()
    rig.start_app(base)
    wait_screen(.7)
    actions("Select")
    wait_log("http-approval-required")
    actions("Right Select")
    wait_log("sign-in-options:password=true")


def fill(*values):
    for value in values:
        drive.tap("A", .35)
        rig.enter_text(value)


def exercise(root, base):
    owner = api(base, "auth/setup", dict(username="owner", email="owner@example.test", password=secrets.token_hex(8)))
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    temp, password, code = (secrets.token_hex(8) for _ in range(3))
    api(base, "admin/users", dict(username="sam", email="sam@example.test", password=temp, role="user",
                                  require_password_change=True, create_default_profile=True, default_profile_name="Sam"), headers)
    connect(base, root / "temporary")
    wait_log("signup-enabled:false")
    fill("sam", temp)
    actions("Select")
    wait_log("password-change:required")
    rig.shot("password-change")
    rig.stop_app()
    rig.start_app(None)
    wait_log("password-change:required")
    wait_screen(.5)
    print("PASS restricted login survives restart and returns to password change")
    fill(temp, password, password[:-1])
    actions("Select")
    assert "authenticated" not in read_log()
    rig.shot("password-mismatch")
    actions("Up Select")
    rig.enter_text(password[-1])
    actions("Select")
    wait_log("authenticated")
    wait_screen(.55)
    actions("Select")
    wait_log("profile-selected:Sam")
    assert password not in read_log() and temp not in read_log()
    assert not api(base, "auth/login", dict(username="sam", password=password))["user"].get("password_change_required")
    print("PASS password confirmation, token refresh, profile access and new login")
    rig.stop_app()

    api(base, "admin/settings/signup.enabled", {"value": "true"}, {**headers, "If-Match": "*"}, method="PUT")
    api(base, "admin/invite-codes", dict(code=code, max_uses=1), headers)
    connect(base, root / "signup")
    wait_log("signup-enabled:true")
    rig.shot("signup-available")
    actions("Down Down Down Down Select")
    wait_log("signup-form")
    wait_screen(.3)
    rig.shot("signup")
    password = secrets.token_hex(8)
    fill("viewer", "viewer@example.test", password, code)
    actions("Select")
    wait_log("authenticated")
    assert password not in read_log() and code not in read_log()
    assert api(base, "auth/login", dict(username="viewer", password=password))["user"]["username"] == "viewer"
    print("PASS server-gated signup redeems a real one-use invitation without logging credentials")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media = root / "media"
        media.mkdir()
        with server(media) as origin:
            try:
                exercise(root, origin)
            finally:
                rig.stop_app()
