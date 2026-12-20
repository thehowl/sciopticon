#!/usr/bin/env python3
"""Inspect and renew a saved login without disturbing the current viewer on cancel."""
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
    second = secrets.token_hex(8)
    api(base, "admin/users", dict(username="sam", email="sam@example.test", password=second, role="user",
                                  create_default_profile=True, default_profile_name="Robin"), headers)

    def accounts(count, viewer=None):
        mark = len(read_log())
        drive.tap("START", .4)
        if viewer:
            text = rig.rendered_text(rig.shot("viewer-" + viewer), threshold="48%")
            assert viewer in text, text
        actions("Down Down Down Select")
        wait_log(f"accounts:servers=1:logins={count}:profiles=" + ",".join(["1"] * count), after=mark)

    def details(name, profile):
        mark = len(read_log())
        drive.tap("Y", .5)
        wait_log("account-details:profiles=1", 4, after=mark)
        # OCR skips the inverted selection. Focus Back to read both actions.
        actions("Down Down")
        text = rig.rendered_text(rig.shot(name), threshold="48%")
        assert profile in text and "sign in again" in text and "sign out" in text, text
        assert "account-picker:" not in read_log()[mark:]
        actions("Up Up")

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("profile-offer")
    actions("Select")
    wait_log("home-loaded:")
    accounts(1)
    actions("Down Select")
    wait_log("navigate:Login")
    fill("sam", second)
    actions("Select")
    wait_log("profile-selected:Robin")
    wait_log("requests-enabled:", after=read_log().rindex("profile-selected:Robin"))
    accounts(2)
    actions("Down")
    details("current-account", "robin")
    actions("Back Up")
    details("other-account", "test")
    print("PASS account options show the selected household without opening it")

    mark = len(read_log())
    actions("Select")
    wait_log("sign-in-options:password=true", after=mark)
    text = rig.rendered_text(rig.shot("renew-owner"), threshold="48%")
    assert "owner" in text and "sign in again" in text, text
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    assert "profile-selected:" not in read_log()[mark:]
    accounts(2, "robin")
    details("other-after-cancel", "test")
    mark = len(read_log())
    actions("Select")
    wait_log("sign-in-options:password=true", after=mark)
    fill(password)
    actions("Select")
    wait_log("profile-selected:Test", after=mark)
    wait_log("home-loaded:", after=mark)
    accounts(2, "test")
    assert password not in read_log() and second not in read_log()
    print("PASS cancelling returns to the current viewer; signing in with only the password keeps two unique accounts")

    actions("Down")
    details("second-login", "robin")
    mark = len(read_log())
    actions("Down Select")
    wait_log("navigate:Forget", after=mark)
    text = rig.rendered_text(rig.shot("shared-server"), threshold="48%")
    assert "sign out" in text and "remove server" not in text, text
    actions("Select")
    wait_log("back:Accounts", after=mark)
    wait_log("accounts:servers=1:logins=2", after=mark)
    assert "account-removed:" not in read_log()[mark:]
    print("PASS sign-out defaults to Cancel and never offers to remove a server with another login")

    actions("Down")
    drive.tap("Y", .5)
    mark = len(read_log())
    actions("Down Select Down Select")
    wait_log("account-removed:active=false", after=mark)
    wait_log("accounts:servers=1:logins=1:profiles=1", after=mark)
    actions("Back")
    wait_log("back:Shell", after=mark)
    accounts(1, "test")
    print("PASS signing out the other household keeps the active login and viewer")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=12)
        with server(root / "media") as base:
            try:
                exercise(root, base)
            finally:
                rig.stop_app()
