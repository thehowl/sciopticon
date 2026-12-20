"""Loopback SiloCast v2 checks for the paused Test Pattern in test_linux_tv."""
import base64
import json
import os
import re
import socket
import ssl
import struct
import subprocess
import time
from contextlib import contextmanager
from pathlib import Path

from test_device_login import qr_classpath
from test_linux_tv import DIR, SCIOPTICON_URL, drive, read_log, shot, wait_log, wait_screen


@contextmanager
def phone(port):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    context.maximum_version = ssl.TLSVersion.TLSv1_2
    context.set_ciphers("PSK-AES128-GCM-SHA256")
    context.set_psk_client_callback(lambda hint: ("silo-cast", b"silo-cast-v1"))
    with socket.create_connection(("127.0.0.1", port), timeout=7) as raw:
        with context.wrap_socket(raw) as link, link.makefile("rb") as stream:
            def payload_key(kind):
                first, *rest = kind.split("_")
                return first + "".join(word.title() for word in rest)

            def send(kind, **args):
                obj = {"v": 2, "type": kind}
                if args:
                    obj[payload_key(kind)] = args
                data = json.dumps(obj).encode()
                link.sendall(struct.pack("!I", len(data)) + data)

            def receive(kind="state", matches=lambda s: True, skip_state=False):
                start = time.monotonic()
                while time.monotonic() - start < 12:
                    length, = struct.unpack("!I", stream.read(4))
                    assert 0 < length <= 1024 * 1024
                    message = json.loads(stream.read(length))
                    if message["type"] == "ping":
                        send("pong")
                    elif skip_state and message["type"] == "state":
                        continue
                    else:
                        assert message["type"] == kind, (message["type"], kind)
                        payload = message[payload_key(kind)]
                        if matches(payload):
                            return payload
                raise TimeoutError(kind)

            tv = receive("hello")
            assert tv["role"] == "tv" and tv["supportedVersions"] == [2]
            assert tv["deviceName"] == "Sciopticon"
            hello = dict(role="phone", deviceName="Rig Phone", deviceId="test-phone",
                         serverId=tv["serverId"], supportedVersions=[2], features=["close_reason"])
            yield send, receive, hello


def discover(url, playing=True):
    jdk = os.environ.get("SCIOPTICON_JDK") or os.environ.get("JAVA_HOME")
    java = str(Path(jdk) / "bin/java") if jdk else "java"
    server = base64.urlsafe_b64encode(url.rstrip("/").encode()).decode().rstrip("=")
    return int(subprocess.check_output([java, "-cp", qr_classpath(), DIR / "FindReceiver.java",
                                        server, str(int(playing))], timeout=20))


def exercise():
    assert "remote:enabled:" not in read_log()

    def remote_option():
        mark = len(read_log())
        drive.tap("START", .4)
        wait_log("playback-menu:Playback:", after=mark)
        for _ in range(3):
            drive.action("Down")
        wait_screen(.25)

    port = discover(SCIOPTICON_URL)
    assert 0 < port <= 65535
    print("PASS SiloCast advertises playing video automatically on the current server")
    remote_option()
    shot("remote-menu")
    for invalid in ({"serverId": "different"}, {"supportedVersions": [1]}):
        with phone(port) as (send, receive, hello):
            send("hello", **{**hello, **invalid})
            assert receive("error")["code"] == "unauthorized"
            assert receive("close")["reason"] == "unauthorized"
    with phone(port) as (send, receive, hello):
        mark = len(read_log())
        send("hello", **hello)
        wait_log("remote:request", after=mark)
        send("control", name="play")
        assert receive("error")["code"] == "unauthorized"
        wait_screen(.3)
        shot("remote-approve")
        drive.tap("A", .35)  # default is Decline
        assert receive("close")["reason"] == "tv_disconnected"
        assert "player-play:" not in read_log()[mark:]
    print("PASS wrong server, incompatible version and unapproved control rejected")

    with phone(port) as (send, receive, hello):
        mark = len(read_log())
        send("hello", passive=True, **hello)
        wait_screen(.3)
        assert "remote:request" not in read_log()[mark:]
        send("presence", passive=False)
        wait_log("remote:request", after=mark)
        wait_screen(.3)
        drive.action("Right")
        drive.tap("A", .3)
        state = receive()
        assert state["title"] == "Test Pattern" and not state["isPlaying"]
        assert state["duration"] > 10 and state["audioTracks"]
        send("control", name="pause")
        send("control", name="seek", seconds=3.25)
        receive(matches=lambda s: not s["isPlaying"] and abs(s["currentTime"] - 3.25) < .6)
        assert state["supportsVideoGravity"] and state["videoGravity"] == "fit"
        for mode in ("fill", "stretch", "fit"):
            send("control", name="set_video_gravity", value=mode)
            receive(matches=lambda s: s["videoGravity"] == mode and not s["isPlaying"])
        print("PASS approved phone changes video sizing without resuming playback")
        for name, args, expected in [
            ("set_volume", {"volume": .37}, {"volume": .37}),
            ("set_muted", {"enabled": True}, {"isMuted": True}),
            ("set_muted", {"enabled": False}, {"isMuted": False, "volume": .37}),
            ("set_volume", {"volume": 1.0}, {"volume": 1.0}),
            ("set_playback_speed", {"speed": 1.5}, {"playbackSpeed": 1.5}),
            ("set_playback_speed", {"speed": 1.0}, {"playbackSpeed": 1.0}),
        ]:
            before = len(read_log())
            send("control", name=name, **args)
            receive(matches=lambda s: expected.items() <= s.items())
            if "video-engine:mpv:" in read_log():
                if name == "set_playback_speed":
                    wait_log(f"mpv-speed:{args['speed']}", after=before)
                else:
                    volume = 0.0 if expected.get("isMuted") else expected["volume"] * 100
                    wait_log(f"mpv-volume:{volume}", after=before)
        mark = len(read_log())
        send("control", name="play")
        receive(matches=lambda s: s["isPlaying"])
        log = wait_log("video-state:PLAYING", after=mark)
        resumed = int(re.search(r"video-state:PLAYING:position_ms=(\d+)", log[mark:])[1])
        assert 3000 <= resumed < 5500, f"Seek to 3250 ms resumed at {resumed} ms"
        print(f"PASS first playing clock after a paused seek to 3250 ms: {resumed} ms")
        drive.tap("X", .5)
        receive(matches=lambda s: not s["isPlaying"])
        remote_option()
        drive.tap("A", .35)
        wait_log("remote:enabled:false", after=mark)
        wait_log("remote:stopped", after=mark)
        drive.tap("B", .35)
        assert not socket_open(port)
    print("PASS approved phone controls paused video, observes local input and disconnects")


def socket_open(port):
    with socket.socket() as test:
        return test.connect_ex(("127.0.0.1", port)) == 0
