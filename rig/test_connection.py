#!/usr/bin/env python3
"""Exercise automatic and manual speed tests without changing a real device's readings."""
import http.server
import json
import os
import secrets
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions, qr_classpath
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, server


def direct_play(root):
    jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
    java = str(Path(jdk) / "bin/java") if jdk else "java"
    hosts = root / "hosts"
    hosts.write_text("127.0.0.1 media.test localhost\n")
    subprocess.run([java, "-ea", "-Xmx160m", f"-Djdk.net.hosts.file={hosts}", "-cp", qr_classpath(),
                    rig.DIR / "CheckDirect.java"], check=True, timeout=60)


class Probe(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def dispatch(self):
        path = urlsplit(self.path)
        body = self.rfile.read(int(self.headers["Content-Length"])) if "Content-Length" in self.headers else None
        headers = {k: v for k, v in self.headers.items()
                   if k.lower() not in ("connection", "host", "content-length", "accept-encoding")}
        if self.server is stream:
            # The proxy token is sufficient even for the four comparison requests.
            if any(name.lower().startswith(("authorization", "x-profile-", "x-silo-")) for name in headers):
                stream.leaked = True
            group = self.headers.get("Silo-Probe-Group")
            if group:
                stream.groups.append(group)
            self.send_response(200)
            self.send_header("Silo-Probe-Group", group or "supported")
            self.send_header("Content-Type", "application/octet-stream")
            self.end_headers()
            try:
                payload = b"x" * 32768
                for _ in range(1000):
                    self.wfile.write(payload)
                    time.sleep(.025 if group else .008)
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
        if path.path in ("/api/v2/fixture/speed", "/api/v2/playback/bandwidth-probe/results", "/api/v2/playback/connection"):
            assert self.headers.get("Authorization") and self.headers.get("X-Profile-Id")
            if path.path == "/api/v2/fixture/speed":
                front.downloads.append(int(parse_qs(path.query)["size"][0]))
                self.send_response(307)
                self.send_header("Location", "http://127.0.0.1:%s/bytes" % stream.server_port)
                reply = b""
            elif path.path.endswith("/results"):
                front.reports.append(json.loads(body))
                self.send_response(204)
                reply = b""
            else:
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                reply = b'{"connection":"local"}'
        else:
            req = urllib.request.Request(front.origin + self.path, data=body, headers=headers, method=self.command)
            try:
                upstream = urllib.request.urlopen(req, timeout=10)
            except urllib.error.HTTPError as error:
                upstream = error
            with upstream:
                self.send_response(upstream.status)
                for k, v in upstream.headers.items():
                    if k.lower() not in ("connection", "transfer-encoding", "content-length"):
                        self.send_header(k, v)
                reply = upstream.read()
                if path.path.endswith("/playback/capabilities"):
                    caps = json.loads(reply)
                    caps.update(bandwidth_probe_url="/api/v2/fixture/speed", bandwidth_probe_automatic=True,
                                bandwidth_probe_target_kbps=16000)
                    caps["features"] = list(set(caps["features"]) | {
                        "buffering_quality_v1", "connection_speed_v1", "parallel_bandwidth_probe_v1"})
                    reply = json.dumps(caps).encode()
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(reply)

    do_GET = do_POST = do_HEAD = do_PATCH = do_PUT = do_DELETE = dispatch


def settings():
    mark = len(read_log())
    drive.tap("START", .4)
    actions("Down Select")
    wait_log("navigate:Settings", after=mark)
    actions("Down " * 3 + "Select")
    wait_log("connection-settings:speed=true:limit=false", after=mark)
    wait_screen(.45)


def exercise(root):
    password = secrets.token_hex(8)
    owner = api(front.origin, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    api(front.origin, "profiles", dict(name="Test"), {"Authorization": "Bearer " + owner["access_token"]})
    connect("http://127.0.0.1:%s" % front.server_port, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("shell:entered:Home")
    wait_screen(.6)
    settings()
    assert not front.downloads
    actions("Down Select")
    wait_log("connection-auto:true")
    actions("Back Back")
    wait_log("connection-test:kbps=16000:saved=true:mode=QUICK", 14)
    quick, = front.reports
    assert quick["lower_bound"] and not quick.get("manual") and quick["duration_ms"] == 500
    assert not stream.leaked and not stream.groups
    print("PASS opt-in quick test stops at the server target and reports a lower bound")
    settings()
    mark = len(read_log())
    actions("Select")
    wait_log("saved=true:mode=BASELINE", 12, after=mark)
    wait_log("connection-settings:speed=true:limit=false", 17, after=mark)
    wait_screen(.45)
    rig.shot("speed-comparison")
    assert front.downloads == [100_000_000, 200_000_000] and len(front.reports) == 2
    baseline = front.reports[-1]
    assert baseline["manual"] and baseline["duration_ms"] == 2500
    assert len(stream.groups) == 4 and len(set(stream.groups)) == 1 and not stream.leaked
    print("PASS four anonymous downloads share a group; only the single-stream baseline is saved")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    address = ("127.0.0.1", 0)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder, tempfile.TemporaryDirectory(dir=rig.STATE) as media, \
            server(Path(media).resolve()) as base, \
            http.server.ThreadingHTTPServer(address, Probe) as front, http.server.ThreadingHTTPServer(address, Probe) as stream:
        front.origin, front.downloads, front.reports = base, [], []
        stream.groups, stream.leaked = [], False
        for proxy in (front, stream):
            threading.Thread(target=proxy.serve_forever, daemon=True).start()
        try:
            direct_play(Path(folder).resolve())
            exercise(Path(folder).resolve())
        finally:
            rig.stop_app()
            front.shutdown()
            stream.shutdown()
