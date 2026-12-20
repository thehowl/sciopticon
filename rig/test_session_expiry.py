#!/usr/bin/env python3
"""Exercise saved account recovery through a disposable Silo server on Xvfb."""
import http.server
import os
import secrets
import tempfile
import threading
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server
from test_titles import media, setup


class ExpiryLink(SlowLink):
    def do_GET(self):
        if self.server.missing and self.path.endswith("/profiles"):
            if self.headers.get("X-Profile-Id"):
                return self.send_error(404)
            self.server.checked.set()
        if self.server.status and self.path.endswith(self.server.refuse):
            return self.send_error(401)
        super().do_GET()

    def do_POST(self):
        if self.server.status and self.path.endswith("/auth/refresh"):
            self.send_error(self.server.status)
            self.server.checked.set()
            return
        super().do_POST()


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    other = secrets.token_hex(8)
    api(link.origin, "admin/users", dict(username="sam", email="sam@example.test", password=other, role="user",
                                         create_default_profile=True, default_profile_name="Sam"), headers)

    def sign_in(name, *fields, first=False):
        mark = len(read_log())
        fill(*fields)
        actions("Select")
        wait_log("authenticated", after=mark)
        wait_log("profile-selected:" + name, after=mark)
        if first:
            wait_log("profile-offer", after=mark)
            wait_screen(.4)
            actions("Select")
        else:
            assert "profile-offer" not in read_log()[mark:]
        wait_log("requests-enabled:", after=mark)
        assert password not in read_log() and other not in read_log()

    def refresh(status):
        mark = len(read_log())
        with rig.background_app():
            link.checked.clear()
            link.status = status
        assert link.checked.wait(6)
        link.status = None
        wait_screen(.55)
        return mark

    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    sign_in("Test", "owner", password, first=True)
    wait_log("home-loaded:")
    mark = refresh(503)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:", after=mark)
    actions("Select")
    wait_log("detail-actions:", after=mark)
    print("PASS a temporary refresh outage leaves the viewer signed in")

    mark = refresh(401)
    wait_log("sign-in-options:password=true", 6, after=mark)
    rig.shot("expired-sign-in")
    actions("Back")
    wait_log("accounts:servers=1:logins=1", after=mark)
    assert "back:Shell" not in read_log()[mark:] and "back:Detail" not in read_log()[mark:]
    actions("Back")
    wait_log("back:Login", after=mark)
    print("PASS expiry closes the old detail and keeps the saved login available")

    rig.stop_app()
    rig.start_app(None)
    wait_log("sign-in-options:password=true")
    sign_in("Test", password)
    drive.tap("START", .4)
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=1:profiles=1")
    print("PASS after restart the saved username needs only a password and the account stays unique")

    mark = len(read_log())
    actions("Down Select")
    wait_log("sign-in-options:password=true", after=mark)
    sign_in("Sam", "sam", other)
    mark = refresh(401)
    wait_log("accounts:servers=1:logins=2", 6, after=mark)
    rig.shot("expired-account")
    actions("Down Select")
    wait_log("sign-in-options:password=true", after=mark)
    rig.shot("sign-in-again")
    actions("Back")
    wait_log("back:Accounts", after=mark)
    assert "back:Shell" not in read_log()[mark:]
    print("PASS another valid login opens Accounts and cancelling sign-in returns there")

    rig.stop_app()
    rig.start_app(None)
    wait_log("accounts:servers=1:logins=2")
    assert "sign-in-options:" not in read_log() and "home-loaded:" not in read_log()
    actions("Select")
    wait_log("account-picker:profiles")
    wait_log("profile-selected:Test")
    wait_log("home-loaded:")
    print("PASS relaunch offers both accounts and the other household opens without signing in again")

    rig.stop_app()
    link.checked.clear()
    link.missing = True
    rig.start_app(None)
    assert link.checked.wait(6)
    wait_screen(.6)
    link.missing = False
    assert "profile-verification:picker" not in read_log() and "shell:entered:" not in read_log()
    actions("Select")
    wait_log("home-loaded:")
    print("PASS a generic 404 keeps the viewer when the household still includes that profile")

    def restart_during_renewal(status):
        rig.stop_app()
        link.checked.clear()
        link.refuse = ("/profiles", "/account/me")
        link.status = status
        rig.start_app(None)
        assert link.checked.wait(6)
        wait_screen(.7)
        link.status = None
        assert "shell:entered:" not in read_log()

    restart_during_renewal(503)
    assert "sign-in-options:" not in read_log()
    rig.shot("retry-household")
    actions("Select")
    wait_log("home-loaded:")
    print("PASS an outage during startup offers Retry and restores the viewer without a new login")

    restart_during_renewal(401)
    wait_log("replace:Login")
    wait_log("sign-in-options:password=true")
    actions("Back")
    wait_log("accounts:servers=1:logins=2")
    rig.shot("both-expired")
    print("PASS when the last login expires at startup, both saved accounts stay available")

    mark = len(read_log())
    drive.tap("Y", .4)
    wait_log("account-details:profiles=", after=mark)
    actions("Down Select Down Select")
    wait_log("account-removed:active=true", after=mark)
    wait_log("accounts:servers=1:logins=1", after=mark)
    drive.tap("Y", .4)
    actions("Down Select Down Down Select")
    wait_log("server-removed:active=true", after=mark)
    wait_log("server-setup:ready", after=mark)
    assert "sign-in-options:" not in read_log()[mark:] and "shell:entered:" not in read_log()[mark:]
    print("PASS expired logins can be forgotten individually or with the last server without signing in")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=45)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), ExpiryLink) as link:
            link.origin, link.media, link.changes = base, None, []
            link.status, link.checked, link.missing = None, threading.Event(), False
            link.refuse = "/requests/status"
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
