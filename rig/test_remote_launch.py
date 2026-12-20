#!/usr/bin/env python3
"""Use the Android phone's SiloCast offer, approval and launch sequence."""
import http.server
import json
import os
import re
import tempfile
import threading
import uuid
from pathlib import Path

import test_linux_tv as rig
from remote import discover, phone, socket_open
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_playback_control import login, start
from test_remote_episode import episode_tracks
from test_server_features import api, server
from test_titles import media, setup
from test_version_switch import VersionLink


class LaunchLink(VersionLink):
    def do_GET(self):
        if self.path.startswith("/api/v2/watch/"):
            if not self.server.metadata.is_set():
                self.server.waiting.set()
                self.server.metadata.wait(12)
            if self.server.unknown_codec:
                # Older Silo catalogs omit the codec for an unrecognized embedded track.
                detail = api(self.server.origin, self.path.removeprefix("/api/v2/"), headers=self.server.headers)
                for file in detail["versions"]:
                    row = file["subtitle_tracks"][0]
                    assert not row.get("external")
                    row.pop("codec")
                body = json.dumps(detail).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
        super().dispatch()


def listener(mark):
    log = wait_log("remote:listening:", after=mark)
    return int(re.findall(r"remote:listening:(\d+)", log[mark:])[-1])


def exercise(root, link):
    password, headers, movie, series = setup(link.origin)
    link.headers, link.unknown_codec = headers, False
    base = f"http://127.0.0.1:{link.server_port}"
    profile = headers["X-Profile-Id"]
    episode = api(link.origin, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"][0]["content_id"]
    files = api(link.origin, "watch/" + movie, headers=headers)["versions"]
    small = min(files, key=lambda f: f["resolution"])
    file_id = int(small["file_id"])
    login(root / "app", base, password)
    assert "remote:listening:" not in read_log()
    mark = start()
    first, _ = rig.wait_player(mark, "Film")
    port = listener(mark)
    drive.tap("X", .5)
    wait_log("video-state:PAUSED", after=mark)

    def offer(**changes):
        body = dict(requestId=str(uuid.uuid4()), serverId=hello["serverId"], serverURL=base, profileId=profile)
        body.update(changes)
        send("handoff_offer", **body)
        return body["requestId"]

    def ready(request):
        reply = receive("handoff_ready", skip_state=True)
        assert reply["requestId"] == request and reply["serverId"] == hello["serverId"]
        assert reply["profileId"] == profile and reply["reused"] and "resumeToken" not in reply

    def launch(content, **args):
        send("launch", serverId=hello["serverId"], playback=dict(contentId=content, **args))

    def approve():
        wait_log("remote:request", after=mark)
        wait_screen(.35)
        actions("Right Select")

    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        launch(episode, startFromBeginning=True)
        assert receive("error")["code"] == "unauthorized"
        actions("Select")
        assert receive("close")["reason"] == "tv_disconnected"
    mark = len(read_log())
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        # Android sends this immediately after hello, before local approval.
        request = offer()
        approve()
        ready(request)
        assert receive()["sessionId"] == first
        send("handoff_cancel", requestId=request, reason="controller_cancelled")
        launch(episode, startFromBeginning=True)
        assert receive("error", skip_state=True)["code"] == "handoff_required"
        for invalid in (dict(profileId="another"), dict(serverId="unrelated")):
            request = offer(**invalid)
            assert receive("handoff_cancel", skip_state=True)["requestId"] == request
        ready(offer())
        send("launch", serverId="unrelated", playback=dict(contentId=episode, startFromBeginning=True))
        assert receive("error", skip_state=True)["code"] == "handoff_required"
        ready(offer())
        launch(movie, startFromBeginning=True, fileId=file_id, subtitleTrackIndex=20)
        assert receive("error", skip_state=True)["code"] == "launch_failed"
        ready(offer())
        launch(movie, startFromBeginning=True, fileId=999999, pinsVersion=True)
        assert receive("error", skip_state=True)["code"] == "launch_failed"
        assert receive()["sessionId"] == first and len(link.starts) == 1
        print("PASS declined, cancelled, wrong-profile, wrong-server and missing-file launches leave playback alone")

        link.unknown_codec = link.refuse = True
        ready(offer())
        launch(movie, startFromBeginning=True, fileId=file_id, subtitleTrackIndex=0)
        assert receive("error", skip_state=True)["code"] == "launch_failed"
        assert len(link.starts) == 1 and receive()["sessionId"] == first
        link.unknown_codec = False
        print("PASS an unsupported phone track is rejected before a playback request")

        ready(offer())
        launch(episode, startFromBeginning=True)
        assert receive("error", skip_state=True)["code"] == "launch_failed"
        previous = receive()
        assert previous["sessionId"] == first and not previous["isPlaying"]
        assert len(link.starts) == 2 and "player-stop:" not in read_log()[mark:]
        link.refuse = False
        print("PASS a refused start leaves the previous session paused and the phone connected")

        ready(offer())
        mark = len(read_log())
        launch(movie, startFromBeginning=False, fileId=file_id, pinsVersion=True,
               audioTrackIndex=1, subtitleTrackIndex=0, resumePosition=48.25)
        second, at = rig.wait_player(mark, "Film")
        rig.check_stopped(first)
        assert first != second and at == 41250, at
        pick = link.starts[-1]
        assert int(pick["file_id"]) == file_id and pick["allow_alternate_versions"] is False
        # Android's first catalog subtitle is embedded. The external track comes first on playback.
        assert pick["audio_track_index"] == 1 and pick["subtitle_track_index"] == 1
        receive(matches=lambda s: s.get("sessionId") == second and s["isPlaying"])
        print("PASS same-title phone launch pins the file, maps the subtitle and resumes at 41.25s")
        launch(episode, startFromBeginning=True)
        assert receive("error", skip_state=True)["code"] == "handoff_required"
        ready(offer())
        mark = len(read_log())
        launch(movie, startFromBeginning=True, fileId=file_id, resumePosition=50.5, subtitleTrackIndex=-1)
        third, at = rig.wait_player(mark, "Film")
        rig.check_stopped(second)
        pick = link.starts[-1]
        assert at == 0 and pick.get("allow_alternate_versions") is not False
        assert pick.get("subtitle_track_index") is None
        receive(matches=lambda s: s.get("sessionId") == third and s["isPlaying"])
        print("PASS each launch needs a new offer; Start Over, Auto and explicit subtitles Off are honored")
        send("control", name="stop")
        wait_log("back:Shell", after=mark)
    rig.check_stopped(third)
    wait_log("remote:stopped", after=mark)
    assert not socket_open(port)

    def standby():
        drive.tap("START", .4)
        rig.shot("profile-menu")
        actions("Down " * 4 + "Select")
        wait_log("navigate:ReceiveVideo", after=mark)

    mark = len(read_log())
    standby()
    port = listener(mark)
    assert discover(base, playing=False) == port
    wait_screen(.4)
    rig.shot("receive-video")
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        approve()
        ready(offer())
        link.metadata.clear()
        launch(movie, startFromBeginning=True)
        assert link.waiting.wait(5)
        actions("Back")
        wait_log("back:Shell", after=mark)
        link.metadata.set()
    wait_log("remote:stopped", after=mark)
    assert "player-started:" not in read_log()[mark:] and not socket_open(port)
    print("PASS leaving standby during a slow lookup drops the launch and withdraws discovery")
    mark = len(read_log())
    standby()
    port = listener(mark)
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        approve()
        ready(offer())
        link.waiting.clear()
        link.release.clear()
        launch(episode, startFromBeginning=True)
        assert link.waiting.wait(8)
        send("close")
        wait_log("remote:disconnected", after=mark)
        link.release.set()
        log = wait_log("acknowledged=true", after=mark)
        late = re.search(r"player-stop:session=([^:]+):acknowledged=true", log[mark:])[1]
        rig.check_stopped(late)
        assert "player-started:" not in log[mark:]
        print("PASS a late start is stopped if the phone disconnects before Silo replies")
    mark = len(read_log())
    with phone(port) as (send, receive, hello):
        send("hello", **hello)
        approve()
        idle = receive()
        assert idle.get("contentId") is None and not idle["isPlaying"]
        ready(offer())
        launch(episode, startFromBeginning=True)
        last, at = rig.wait_player(mark, "Series", "S01E01")
        assert at == 0
        receive(matches=lambda s: s.get("sessionId") == last and s["isPlaying"])
        assert read_log()[mark:].count("remote:approved:true") == 1
        assert discover(base) == port
        print("PASS mDNS changed from idle to playing without changing the receiver port")
        send("control", name="pause")
        receive(matches=lambda s: not s["isPlaying"] and not s["isLoading"])
        actions("Up Down Down Down Select")
        wait_log("remote:enabled:false", after=mark)
    wait_log("remote:stopped", after=mark)
    actions("Back Back")
    wait_log("back:Shell", after=mark)
    rig.check_stopped(last)
    print("PASS standby launches an episode, keeps the approved phone connected and returns to browsing")
    mark = len(read_log())
    standby()
    wait_screen(1.5)
    rig.shot("receive-off")
    assert "remote:listening:" not in read_log()[mark:] and not socket_open(port)
    actions("Back")
    wait_log("back:Shell", after=mark)
    print("PASS explicit discovery opt-out still applies in standby")
    engines = set(re.findall(r"video-engine:(\w+):", read_log()))
    assert engines == {os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc")}, engines
    assert all(ok for ok, _, _ in rig.TESTS)
    print("PASS player used throughout:", ", ".join(sorted(engines)))


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        episode_tracks(root / "media/movies")
        for path in (root / "media/movies").rglob("*.mkv"):
            path.with_suffix(".fr.srt").write_text("1\n00:00:00,000 --> 00:01:28,000\nTest\n")
        with server(root / "media") as origin, http.server.ThreadingHTTPServer(("127.0.0.1", 0), LaunchLink) as link:
            link.origin, link.media, link.changes = origin, None, ["unthrottled"]
            link.starts, link.refuse = [], False
            link.release = threading.Event()
            link.release.set()
            link.waiting, link.metadata = threading.Event(), threading.Event()
            link.metadata.set()
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                link.metadata.set()
                link.release.set()
                rig.stop_app()
                link.shutdown()
