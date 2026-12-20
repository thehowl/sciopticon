#!/usr/bin/env python3
"""Check both sides of device pairing on the disposable local Silo server."""
import json
import os
import subprocess
import tempfile
import urllib.parse
import urllib.request
from pathlib import Path

import test_linux_tv as rig
from test_linux_tv import drive, wait_log, wait_screen

ORIGIN = rig.SCIOPTICON_URL


def call(path, body=None, token=None):
    headers = {"Accept": "application/json", "Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(ORIGIN + "/api/v2/auth/" + path, data=data, headers=headers)
    with urllib.request.urlopen(request, timeout=8) as response:
        return json.loads(response.read() or "{}")


def actions(sequence):
    for action in sequence.split():
        drive.action(action)
    wait_screen(.35)


def decode_qr(jar):
    if os.environ.get("RIG_GAMESCOPE"):
        # Gamescope needs a filename. Keep pairing and invite codes off disk.
        with tempfile.TemporaryDirectory(dir="/dev/shm") as folder:
            pixels = rig.shot("qr", folder=Path(folder)).read_bytes()
    else:
        pixels = subprocess.check_output(["import", "-display", rig.DISPLAY, "-window", "root", "png:-"])
    jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
    java = str(Path(jdk) / "bin/java") if jdk else "java"
    return subprocess.check_output([java, "-cp", jar, rig.DIR / "DecodeSignIn.java"], input=pixels).decode()


def scan(jar):
    offset = len(rig.read_log())
    actions("Down Down Down Select")
    wait_log("device-sign-in:code-ready", after=offset)
    wait_screen(.45)
    qr = decode_qr(jar)
    url = urllib.parse.urlsplit(qr)
    assert url._replace(query="").geturl() == ORIGIN + "/activate"
    code = urllib.parse.parse_qs(url.query)["code"][0]
    lookup = call("device?code=" + urllib.parse.quote(code))
    assert lookup["device_name"] == "Sciopticon" and lookup["status"] == "pending"
    assert code not in rig.read_log() and qr not in rig.read_log()
    print("PASS scanned a valid code without logging it")
    return code


def exercise(jar):
    password = os.environ.get("SCIOPTICON_RIG_PASSWORD") or (rig.DIR / ".state/password").read_text().strip()
    token = call("login", {"username": "rig", "password": password})["access_token"]
    drive.reset_pad()
    rig.start_app(ORIGIN)
    wait_screen(1.2)
    actions("Select")
    wait_log("http-approval-required")
    actions("Right Select")
    wait_log("server-connected:")
    wait_screen(.55)
    code = scan(jar)
    actions("Back")
    wait_screen(.5)
    assert call("device?code=" + urllib.parse.quote(code))["status"] == "canceled"
    print("PASS Back withdraws the first code")
    code = scan(jar)
    assert call("device/approve", {"code": code}, token)["status"] == "approved"
    wait_log("device-sign-in:committed")
    wait_log("authenticated")
    wait_screen(.75)
    actions("Select")
    wait_log("home-loaded:")
    print("PASS approving the second code signs in on Linux")
    drive.tap("START", .25)
    actions("Down Select")
    wait_log("navigate:Settings")
    actions("Down Select")
    wait_log("navigate:PairDevice")
    for choice, expected in [("Right Select", "denied"), ("Right Right Select", "approved")]:
        device = call("device/start", {"device_name": "Disposable rig screen", "device_platform": "linux"})
        offset = len(rig.read_log())
        actions("Select")
        rig.enter_text(device["user_code"].replace("-", ""))
        wait_log("pairing:lookup", after=offset)
        wait_screen(.4)
        assert call("device?code=" + urllib.parse.quote(device["user_code"]))["status"] == "pending"
        assert device["user_code"] not in rig.read_log()
        actions(choice)
        wait_log("pairing:decision=" + expected, after=offset)
        result = call("device/poll", {"device_code": device["device_code"]})
        assert result["status"] == expected
        assert bool((result.get("tokens") or {}).get("access_token")) == (expected == "approved")
        print("PASS second screen received " + expected)
        actions("Select")
        if expected == "denied":
            actions("Down Select")
    rig.stop_app()
    rig.start_app(None)
    wait_log("home-loaded:")
    print("PASS paired account restored after restart")


def qr_classpath():
    binary = os.environ.get("SCIOPTICON_RIG_BINARY")
    if binary:
        # Use the packaged ZXing dependency when exercising the native launcher.
        return str(Path(binary).resolve().parents[1] / "lib/app/*")
    return rig.run([str(rig.DIR / "build-app.sh")], env=rig.rig_env()).stdout.splitlines()[-1]


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    jar = qr_classpath()
    with tempfile.TemporaryDirectory(dir=rig.STATE) as data, rig.private_keyring() as bus:
        rig.DATA = Path(data)
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = bus
        try:
            exercise(jar)
        finally:
            rig.stop_app()
