#!/usr/bin/env python3
"""Open a video while Silo is still appending segments to its HLS playlist."""
import http.server
import os
import re
import tempfile
import threading
import urllib.request
from pathlib import Path
from urllib.parse import urljoin, urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_linux_tv import drive, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, server
from test_titles import add_tracks, media, setup


class GrowingPlaylist(SlowLink):
    def do_GET(self):
        path = urlsplit(self.path).path
        if not path.endswith(".m3u8"):
            if path in self.server.segments:
                self.server.reads.append(self.server.segments.index(path))
            return super().dispatch()
        headers = {k: v for k, v in self.headers.items() if k.lower() not in ("connection", "host", "accept-encoding")}
        request = urllib.request.Request(self.server.origin + self.path, headers=headers)
        with urllib.request.urlopen(request, timeout=15) as upstream:
            manifest = upstream.read()
        if b"#EXTINF" in manifest:
            # Even a fast server must look mid-remux when the player opens it.
            manifest = manifest.replace(b"#EXT-X-ENDLIST", b"")
            self.server.segments = [urlsplit(urljoin(path, line)).path for line in manifest.decode().splitlines()
                                    if line and not line.startswith("#")]
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.apple.mpegurl")
        self.send_header("Content-Length", str(len(manifest)))
        self.end_headers()
        self.wfile.write(manifest)


def exercise(root, link):
    password, headers, _, _ = setup(link.origin)
    library = next(lib["id"] for lib in api(link.origin, "user/libraries", headers=headers)["items"]
                   if lib["type"] == "movies")
    api(link.origin, "library-playback-prefs/" + str(library),
        dict(audio_language="fra", subtitle_language="eng", subtitle_mode="always"), headers, method="PATCH")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    before = start()
    log = wait_log("player-started:", 20, after=before)[before:]
    assert "video-engine:" + os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc") in log
    assert ":delivery=SERVER_REMUX_HLS" in log and "selected-tracks:audio=1:subtitle=0" in log
    # VLC can probe near the end first. Both players must decode from the beginning.
    assert len(link.segments) > 5 and 0 in link.reads[:6], link.reads[:6]
    wait_screen(2.5)
    drive.tap("X", .5)
    log = wait_log("player-pause:position_ms=", after=before)[before:]
    position = int(re.search(r"player-pause:position_ms=(\d+)", log)[1])
    assert 1500 < position < 6500, position
    print(f"PASS growing HLS starts at the beginning ({len(link.segments)} segments, clock {position} ms)")
    text = rig.rendered_stream_info("remux")
    assert "remuxed hls" in text and "french" in text and "english" in text, text
    print("PASS the playback controls show remuxed HLS, French audio and English subtitles")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        add_tracks(root / "media/movies")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), GrowingPlaylist) as link:
            link.origin, link.media, link.changes = base, None, []
            link.segments, link.reads = [], []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
