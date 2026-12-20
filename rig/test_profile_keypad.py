#!/usr/bin/env python3
"""Use the on-screen number pad for a protected profile and its household."""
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


def enter_with_pad(pin, start="5"):
    keys = "123456789 0"
    row, col = divmod(keys.index(start), 3)
    for digit in pin:
        target, column = divmod(keys.index(digit), 3)
        for _ in range(abs(target - row)):
            drive.action("Down" if target > row else "Up")
        for _ in range(abs(column - col)):
            drive.action("Right" if column > col else "Left")
        drive.action("Select")
        row, col = target, column


class PinLink(SlowLink):
    def do_POST(self):
        if self.path.endswith("/verify-pin"):
            self.server.attempts += 1
            self.server.checking.set()
            self.server.answer.wait(8)
        super().do_POST()


def exercise(root, link):
    base = link.origin
    password, headers, _, _ = setup(base)
    pin = "0" + str(100 + secrets.randbelow(900))
    owner_pin = str(1000 + secrets.randbelow(9000))
    primary = headers["X-Profile-Id"]
    api(base, "profiles", dict(name="Guest", pin=pin), headers)
    api(base, "profiles/" + primary, dict(pin=owner_pin), headers, method="PATCH")
    connect(f"http://127.0.0.1:{link.server_port}", root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_log("profile-picker:count=2")
    actions("Right Select")
    rig.shot("profile-pin")
    wait_log("profile-pin:open", 3)
    drive.tap("A", .35, hold=.95)
    rig.shot("one-dot")
    assert link.attempts == 0 and "profile-selected:" not in read_log()
    actions("Back")
    mark = len(read_log())
    actions("Select")
    wait_log("profile-pin:open", after=mark)
    actions("Select " * 4)
    wait_log("profile-pin:retry", after=mark)
    assert link.attempts == 1
    rig.shot("pin-retry")
    assert "profile-selected:" not in read_log()
    print("PASS holding a digit enters it once, cancel returns to the viewer and an incorrect PIN leaves the pad open")

    link.answer.clear()
    link.checking.clear()
    enter_with_pad(pin)
    assert link.checking.wait(4)
    actions("Select Back")
    link.answer.set()
    wait_screen(.65)
    assert link.attempts == 2 and "profile-selected:" not in read_log()
    print("PASS cancelling during a slow PIN check discards the answer and prevents duplicate submissions")

    mark = len(read_log())
    actions("Select")
    wait_log("profile-pin:open", after=mark)
    rig.enter_text("z7", submit=False)
    wait_log("prompts:keyboard", 3, after=mark)
    actions("Down Down Right Select Up Up Left")
    wait_log("prompts:xbox360", 3, after=mark)
    enter_with_pad(pin)
    wait_log("profile-selected:Guest", after=mark)
    wait_log("profile-offer")
    actions("Back")
    wait_log("home-loaded:")
    print("PASS deleting a digit and entering four digits including a leading zero opens the correct viewer")

    mark = len(read_log())
    drive.tap("START", .4)
    actions("Select")
    wait_log("navigate:Profiles", after=mark)
    wait_log("profile-picker:count=2", after=mark)
    actions("Down Select")
    wait_log("profile-pin:open", after=mark)
    rig.shot("manage-pin")
    enter_with_pad(pin)
    wait_log("profile-pin:retry", after=mark)
    assert "manage-profiles:count=" not in read_log()[mark:]
    enter_with_pad(owner_pin, start=pin[-1])
    wait_log("manage-profiles:count=2", after=mark)
    assert "profile-selected:" not in read_log()[mark:]
    print("PASS management rejects the viewer PIN, keeps the focused digit and accepts only the primary PIN")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=12)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), PinLink) as link:
            link.origin, link.media, link.attempts = base, None, 0
            link.checking, link.answer = threading.Event(), threading.Event()
            link.answer.set()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.answer.set()
                rig.stop_app()
                link.shutdown()
