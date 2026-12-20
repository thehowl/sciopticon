#!/usr/bin/env python3
"""Refresh an open profile picker and recover a saved household after an outage."""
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


class Household(SlowLink):
    def do_GET(self):
        if self.path.endswith("/profiles"):
            self.server.checked.set()
            self.server.release.wait(8)
            if self.server.offline:
                self.send_error(503)
                return
        super().do_GET()

    def do_POST(self):
        super().do_POST()
        if self.path.endswith("/verify-pin"):
            self.server.answered.set()


def exercise(root, link):
    base = link.origin
    password, headers, _, _ = setup(base)
    for name in ("Other", "Guest"):
        api(base, "profiles", dict(name=name), headers)
    # Use Silo's actual order. Both secondary profiles can be created
    # within the same timestamp and swap places between fixture runs.
    primary, other, guest = api(base, "profiles", headers=headers)["items"]
    assert primary["is_primary"]
    pin = str(1000 + secrets.randbelow(9000))
    api(base, "profiles/" + guest["id"], dict(pin=pin), headers, method="PATCH")

    def refresh(change):
        with rig.background_app():
            link.checked.clear()
            change()
        assert link.checked.wait(4), "The picker did not refresh on return"
        wait_screen(.65)

    def shown(name, heading):
        # A cold launch can still be drawing the loading indicator when
        # the proxy receives the request. Check the actual rendered page.
        for _ in range(8):
            text = " ".join(rig.rendered_text(rig.shot(name), threshold="48%").split())
            if heading in text:
                return text
            wait_screen(.2)
        raise AssertionError((name, text))

    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_log("profile-picker:count=3")
    actions("Right Right Select")
    wait_log("profile-pin:open", 4)
    actions("Back")
    mark = len(read_log())
    refresh(lambda: api(base, "profiles/" + other["id"], headers=headers, method="DELETE"))
    wait_log("profile-picker:count=2", after=mark)
    actions("Select")
    wait_log("profile-pin:open", 4, after=mark)
    mark = len(read_log())
    actions("Back Select")
    wait_log("profile-pin:open", 4, after=mark)
    rig.enter_text(pin[:2], submit=False)
    refresh(lambda: api(base, "profiles/" + guest["id"], dict(name="Hazel"), headers, method="PATCH"))
    shown("renamed-viewer", "hazel")
    rig.enter_text(pin[2:], submit=False)
    wait_log("profile-selected:Hazel")
    wait_log("profile-offer")
    actions("Back")
    wait_log("home-loaded:")
    print("PASS the picker keeps focus by viewer ID and a rename preserves the PIN being entered")

    rig.stop_app()
    link.offline = True
    rig.start_app(None)
    wait_log("profile-prompt:EveryTime")
    text = shown("saved-household", "saved profiles")
    assert "signed in as owner" in text and "hazel" in text and "test" in text, text
    assert "other" not in text and "guest" not in text, text
    link.checked.clear()
    actions("Select")
    assert link.checked.wait(4) and "profile-selected:" not in read_log()
    shown("retry-failed", "saved profiles")
    print("PASS a refused household read shows only the saved viewers and Retry never opens a stale profile")

    link.offline = False
    actions("Select")
    shown("picker-restored", "watching")
    actions("Right")
    refresh(lambda: setattr(link, "offline", True))
    shown("picker-offline", "saved profiles")
    link.offline = False
    retry = len(read_log())
    actions("Select")
    wait_log("profile-picker:count=2", after=retry)
    actions("Select")
    wait_log("profile-pin:open", 4)
    print("PASS retrying a failed refresh returns focus to the same viewer")

    def submit_during_refresh():
        link.answered.clear()
        refresh(link.release.clear)
        rig.enter_text(pin, submit=False)
        assert link.answered.wait(4)
        wait_screen(.35)
        assert "profile-selected:" not in read_log()

    submit_during_refresh()
    link.offline = True
    link.release.set()
    wait_log("profile-pin:retry")
    actions("Back")
    shown("unconfirmed-viewer", "saved profiles")
    link.offline = False
    mark = len(read_log())
    actions("Select")
    wait_log("profile-picker:count=2", after=mark)
    actions("Select")
    wait_log("profile-pin:open", after=mark)
    print("PASS a correct PIN cannot open a viewer when the pending household check fails")

    submit_during_refresh()
    api(base, "profiles/" + guest["id"], headers=headers, method="DELETE")
    link.release.set()
    wait_log("profile-picker:count=1")
    text = shown("removed-viewer", "watching")
    assert "signed in as owner" in text and "test" in text and "hazel" not in text and "profile-selected:" not in read_log(), text
    actions("Select")
    wait_log("profile-selected:Test")
    wait_log("home-loaded:")
    print("PASS a removed viewer’s PIN pad closes and the remaining viewer still requires a choice")

    second = secrets.token_hex(8)
    api(base, "admin/users", dict(username="sam", email="sam@example.test", password=second, role="user",
                                  create_default_profile=True, default_profile_name="Robin"), headers)
    drive.tap("START", .4)
    actions("Down Down Down Select")
    wait_log("accounts:servers=1:logins=1:profiles=1")
    actions("Down Select")
    wait_log("sign-in-options:password=true")
    fill("sam", second)
    actions("Select")
    wait_log("profile-selected:Robin")
    rig.stop_app()
    link.offline = True
    rig.start_app(None)
    wait_log("accounts:servers=1:logins=2:profiles=1,1")
    actions("Down Select")
    wait_log("account-picker:profiles")
    text = shown("other-household", "saved profiles")
    assert "signed in as sam" in text and "robin" in text and "test" not in text and "owner" not in text, text
    assert "profile-selected:" not in read_log()
    print("PASS the second saved login shows only its own household during an outage")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=12)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Household) as link:
            link.origin, link.media, link.offline, link.checked = base, None, False, threading.Event()
            link.release, link.answered = threading.Event(), threading.Event()
            link.release.set()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.release.set()
                rig.stop_app()
                link.shutdown()
