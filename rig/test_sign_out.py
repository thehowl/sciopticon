#!/usr/bin/env python3
"""Sign out with and without forgetting a saved server, including a second origin."""
import os
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log
from test_server_features import server
from test_titles import media, setup


def exercise(root, base):
    password, _, _, _ = setup(base)

    def sign_in(first=False):
        mark = len(read_log())
        fill("owner", password)
        actions("Select")
        wait_log("profile-selected:Test", after=mark)
        if first:
            wait_log("profile-offer", after=mark)
            actions("Select")
        wait_log("home-loaded:", after=mark)

    def confirm():
        mark = len(read_log())
        drive.tap("START", .4)
        # Sign out immediately precedes Exit, even when updates are available.
        actions("Down " * 11 + "Up Select")
        wait_log("navigate:Forget", after=mark)
        text = rig.rendered_text(rig.shot("one-login"), threshold="48%")
        assert "remove server" in text and "sign out" in text, text
        return mark

    connect(base, root / "app")
    sign_in(first=True)
    mark = confirm()
    actions("Select")
    wait_log("back:Shell", after=mark)
    assert "removed:" not in read_log()[mark:]
    mark = confirm()
    actions("Down Select")
    wait_log("account-removed:active=true", after=mark)
    wait_log("replace:Login", after=mark)
    assert "server-removed:" not in read_log()[mark:]
    rig.stop_app()
    rig.start_app(None)
    wait_log("sign-in-options:password=true")
    assert "shell:entered:" not in read_log()
    print("PASS Cancel keeps the viewer and ordinary sign-out keeps the server through restart")

    sign_in()
    mark = len(read_log())
    drive.tap("START", .4)
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=1", after=mark)
    actions("Down Down Down Select")
    wait_log("navigate:AddServer", after=mark)
    alternate = base.replace("127.0.0.1", "localhost")
    fill(alternate)
    actions("Select")
    wait_log("http-approval-required", after=mark)
    actions("Right Select")
    wait_log("server-connected:" + alternate, after=mark)
    wait_log("sign-in-options:password=true", after=mark)
    sign_in()
    mark = confirm()
    actions("Down Down Select")
    wait_log("server-removed:active=true", after=mark)
    wait_log("accounts:servers=1:logins=1:profiles=1", after=mark)
    assert "shell:entered:" not in read_log()[mark:]
    actions("Select")
    wait_log("profile-selected:Test", after=mark)
    wait_log("home-loaded:", after=mark)
    print("PASS removing one server leaves the other login available and requires a choice")

    mark = confirm()
    actions("Down Down Select")
    wait_log("server-removed:active=true", after=mark)
    wait_log("server-setup:ready", after=mark)
    rig.stop_app()
    rig.start_app(None)
    wait_log("server-setup:ready")
    assert "shell:entered:" not in read_log() and "sign-in-options:" not in read_log()
    print("PASS removing the last server returns to setup and stays there after restart")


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
