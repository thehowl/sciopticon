#!/usr/bin/env python3
"""Play from library rows, dismiss a progress card and refresh access on Xvfb."""
import http.server
import json
import os
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login, start
from test_server_features import api, eventually, server
from test_titles import media, setup


class LibraryLink(SlowLink):
    def do_GET(self):
        link = self.server
        if not urlsplit(self.path).path.endswith(f"/library/{link.library}/sections"):
            return super().do_GET()
        assert self.headers.get("X-Profile-Id") == link.profile
        link.reads += 1
        if link.status != 200:
            return self.send_error(link.status)
        body = json.dumps(dict(sections=link.rows)).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_PUT(self):
        link = self.server
        if not urlsplit(self.path).path.endswith("/home/dismissals/continue_watching/" + link.movie):
            return super().do_PUT()
        assert self.headers.get("X-Profile-Id") == link.profile
        assert json.loads(self.rfile.read(int(self.headers["Content-Length"]))) == {"progress_updated_at": link.anchor}
        # The next layout may still contain the acknowledged progress.
        link.dismissals += 1
        self.send_response(204)
        self.end_headers()


def exercise(root, link):
    password, headers, link.movie, _ = setup(link.origin)
    link.profile = headers["X-Profile-Id"]
    link.library = next(row["id"] for row in api(link.origin, "user/libraries", headers=headers)["items"]
                        if row["type"] == "movies")
    link.anchor = "2024-06-02T18:00:00Z"
    movie = dict(content_id=link.movie, type="movie", title="Film")
    progress = dict(movie, position_seconds=25, duration_seconds=90, progress_updated_at=link.anchor)
    link.rows = [
        dict(id="hero", title="Featured", section_type="recently_added", items=[movie], featured=True),
        dict(id="resume", title="In progress", section_type="in_progress", items=[progress], total_count=1),
        dict(id="new", title="New movies", section_type="recently_added", items=[movie]),
        dict(id="hidden", title="Picks", section_type="recommended_for_you",
             items=[dict(movie, user_state=dict(not_interested=True))]),
    ]
    link.status, link.reads, link.dismissals = 200, 0, 0
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    drive.tap("Y", .45)
    wait_log("library-options:sections=4")
    actions("Right")  # Pending change to sort by title.
    assert "recommended" in rendered_text(rig.shot("library-options"), threshold="48%")
    drive.tap("X", .5)
    loaded = "recommended:all:rows="
    wait_log(loaded + "2:", 5)
    assert link.reads == 1
    mark = start()
    actions("Back")
    wait_log("acknowledged=true", after=mark)
    wait_log(loaded + "2:", after=mark)
    assert link.reads == 2
    print("PASS the feed skips featured and hidden recommendations, shares the menu read and refreshes after playback")

    def dismiss(confirm):
        mark = len(read_log())
        drive.tap("Y", .4)
        wait_log("card-actions:movie", after=mark)
        actions("Down Down Down Select")
        actions("Down Select" if confirm else "Select Back")

    dismiss(False)
    assert link.dismissals == 0
    mark = len(read_log())
    dismiss(True)
    wait_log(loaded + "1:", 6, after=mark)
    eventually(lambda: link.reads >= 3, 5)
    assert link.dismissals == 1 and link.reads == 3
    mark = len(read_log())
    actions("Select")
    wait_log("detail-loaded:type=movie", after=mark)
    actions("Back")
    wait_log(loaded + "1:", 5, after=mark)
    print("PASS cancelling preserves progress; a stale response on return from detail cannot restore a confirmed dismissal")

    def refresh(status, rows):
        mark = len(read_log())
        with rig.background_app():
            link.status = status
        wait_log(loaded + str(rows) + ":", 6, after=mark)
        wait_screen(.4)
        return rendered_text(rig.shot("rows-" + str(status)), threshold="48%")

    assert "new movies" in refresh(503, 1)
    progress["progress_updated_at"] = "2024-06-02T18:05:00Z"
    refresh(200, 2)
    actions("Up")
    assert "in progress" in rendered_text(rig.shot("rows-resumed"), threshold="48%")
    print("PASS a newer position brings back the progress card without removing the ordinary row")
    refused = refresh(403, 0)
    assert "retry" in refused and "new movies" not in refused and "in progress" not in refused, refused
    assert "unavailable to this profile" in refused, refused
    available = link.rows
    link.rows = []
    link.status = 200
    mark = len(read_log())
    actions("Select")
    wait_log(loaded + "0:", after=mark)
    assert "no recommendations yet" in rendered_text(rig.shot("empty"), threshold="48%")
    link.rows = available
    actions("Select")
    wait_log(loaded + "2:", after=mark)
    actions("Back Back")
    wait_log("library-loaded:Movies:count=1:sort=Title", after=mark)
    print("PASS outage retains rows; a refusal clears them and Retry recovers with the chosen grid sort")
    mark = len(read_log())
    drive.tap("Y", .45)
    drive.tap("X", .5)
    wait_log(loaded + "2:", after=mark)
    drive.tap("Y", .4)
    wait_log("card-actions:movie", after=mark)
    with rig.background_app():
        api(link.origin, "settings/values/ui.disabled_library_ids?scope=profile",
            dict(value=[int(link.library)]), headers, method="PUT")
    wait_log("back:Shell", 6, after=mark)
    wait_log("home-loaded:", after=mark)
    drive.tap("RB", .5)
    wait_log("library-loaded:Shows:", after=mark)
    print("PASS hiding the library from another device closes its card menu and returns to Home")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), LibraryLink) as link:
            link.origin, link.media, link.changes = base, None, ["unthrottled"]
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
