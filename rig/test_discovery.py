#!/usr/bin/env python3
"""Check discovery and unencrypted connection consent on isolated loopback."""
import http.server
import json
import os
import subprocess
import tempfile
import threading
from contextlib import ExitStack
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions, qr_classpath
from test_linux_tv import drive, read_log, wait_log, wait_screen


class Answer(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def end_headers(self):
        self.send_header("Connection", "close")
        super().end_headers()

    def do_GET(self):
        path = self.path
        self.server.requests.append((path, self.headers))
        if path.endswith("/system/identity"):
            if self.server.case == 3:
                self.send_response(302)
                self.send_header("Location", "/redirect")
                self.end_headers()
                return
            data = dict(server_id="rig-deployment")
            if self.server.case == 4:
                data["padding"] = "x" * 65536
        elif path.endswith("/theme/branding"):
            data = dict(server_name="Living room")
        elif path.endswith("/system/setup"):
            data = dict(needs_setup=True)
        else:
            self.send_error(404)
            return
        body = json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def discover(servers):
    drive.reset_pad()
    rig.start_app(None)
    wait_log("server-setup:ready")
    wait_screen(.65)
    rig.shot("setup")
    actions("Right Right Select")
    wait_log("nearby:searching")
    actions("Back")
    wait_log("nearby:closed")
    assert "nearby:count=" not in read_log()
    mark = len(read_log())
    actions("Select")
    wait_log("nearby:searching", after=mark)
    wait_log("nearby:count=1", 25)
    wait_screen(.55)
    rig.shot("nearby")
    assert read_log().count("nearby:count=") == 1
    for server in servers:
        paths = [path for path, _ in server.requests]
        assert "/api/v2/system/identity" in paths, (server.case, paths)
        assert ("/api/v2/theme/branding" in paths) == (server.case < 2), (server.case, paths)
        assert "/redirect" not in paths
        for _, headers in server.requests:
            assert not any(key.lower().startswith(("authorization", "cookie", "x-profile", "x-silo")) for key in headers)
    print("PASS one row for two matching advertisements; mismatched, redirected and oversized identities excluded")
    actions("Select")
    assert "http-approval-required" not in read_log()
    actions("Select")
    wait_log("http-approval-required")
    actions("Select")
    wait_log("http-declined")
    assert all(not any(path.endswith("/system/setup") for path, _ in s.requests) for s in servers)
    mark = len(read_log())
    actions("Select Right Select")
    wait_log("navigate:SetupAdmin", after=mark)
    assert sum(path.endswith("/system/setup") for s in servers[:2] for path, _ in s.requests) == 1
    print("PASS a selected server uses the consent flow, performs no setup on cancel and connects after approval")


def address(server):
    drive.reset_pad()
    rig.start_app("127.0.0.1/silo%20tv")
    wait_screen(.65)
    drive.tap("Y", .45)
    actions("Right Back")
    drive.tap("Y", .45)
    actions("Right Down Select")
    rig.enter_text("65536")
    rig.shot("invalid-port")
    actions("Select")
    rig.enter_text(str(server.server_port))
    rig.shot("protocol")
    actions("Down Select Select")
    wait_log("http-approval-required", 6)
    actions("Right Select")
    wait_log("navigate:SetupAdmin")
    paths = [path for path, _ in server.requests if path.endswith("/system/setup")]
    assert paths == ["/silo%20tv/api/v2/system/setup"], paths
    print("PASS protocol changes cancel, invalid ports are rejected and applying preserves the server base path")


def automatic(server):
    drive.reset_pad()
    rig.start_app(f"127.0.0.1:{server.server_port}/silo")
    wait_screen(.65)
    actions("Select")
    wait_log("http-approval-required", 18)
    assert [path for path, _ in server.requests] == ["/api/v2/system/identity"]
    assert not any(key.lower().startswith(("authorization", "cookie", "x-profile", "x-silo"))
                   for key in server.requests[0][1])
    actions("Right Select")
    wait_log("navigate:SetupAdmin")
    assert server.requests[1][0] == "/silo/api/v2/system/setup"
    print("PASS bare host tried HTTPS, checked the HTTP identity anonymously and waited for consent")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    jar = qr_classpath()
    jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
    java = str(Path(jdk) / "bin/java") if jdk else "java"
    with ExitStack() as stack:
        rig.DATA = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=rig.STATE)))
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        servers = []
        for i in range(5):
            server = stack.enter_context(http.server.ThreadingHTTPServer(("127.0.0.1", 0), Answer))
            server.case = i
            server.requests = []
            threading.Thread(target=server.serve_forever, daemon=True).start()
            stack.callback(server.shutdown)
            servers.append(server)
        command = [java, "-cp", jar, rig.DIR / "AdvertiseSilo.java", *[str(s.server_port) for s in servers]]
        with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as ad:
            try:
                assert ad.stdout.readline() == b"ready\n"
                discover(servers)
            finally:
                rig.stop_app()
                ad.stdin.close()
        rig.DATA = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=rig.STATE)))
        servers[0].requests.clear()
        try:
            address(servers[0])
        finally:
            rig.stop_app()
        rig.DATA = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=rig.STATE)))
        servers[1].requests.clear()
        try:
            automatic(servers[1])
        finally:
            rig.stop_app()
