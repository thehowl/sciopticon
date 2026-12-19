#!/usr/bin/env python3
"""Check that the row editor changes only the selected page of the active profile."""
import os
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log
from test_server_features import api, media, server, setup


def exercise(base):
    headers = setup(base)
    movies = "scope=library&library_id=1"
    audio = "scope=library&library_id=2"
    home = "scope=home"

    def rows(scope, viewer=headers):
        data = api(base, "profile/sections/settings?" + scope, headers=viewer)
        return [(r["id"], r.get("hidden", False)) for r in data["items"]]

    def pages():
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Down Select")
        wait_log("navigate:Settings", after=mark)
        # Work from Back to allow for optional settings above Appearance.
        actions("Down " * 15 + "Up " * 4 + "Select")
        wait_log("row-pages:libraries=2", after=mark)

    def edit(action, expected, focus=0):
        mark = len(read_log())
        drive.tap(action, .45)
        log = wait_log(f":error=false:page=1:focus={focus}", after=mark)
        assert f"hidden={sum(hidden for _, hidden in expected)}:separate=null:" in log[mark:]
        assert rows(movies) == expected

    def sections():
        return api(base, "library/1/sections", headers=headers)["sections"]

    def browse(label):
        mark = len(read_log())
        drive.tap("RB", .5)
        wait_log("library-loaded:Movies:", after=mark)
        drive.tap("Y", .55)
        visible = sections()
        wait_log(f"library-options:sections={len(visible)}:collections=0:", after=mark)
        actions("Down " * 12 + "Up " * (len(visible) - 1))
        rig.shot(label)
        actions("Select")
        wait_log("shelf-loaded:" + visible[0]["title"] + ":", after=mark)
        actions("Back Back")
        drive.tap("LB", .5)
        print("PASS first visible section opens the expected shelf:", visible[0]["title"])

    original = rows(movies)
    first, second = original[:2]
    assert second == (sections()[0]["id"], False)
    other_pages = rows(home), rows(audio)
    api(base, "profiles", {"name": "Viewer"}, headers)
    other = next(p for p in api(base, "profiles", headers=headers)["items"] if p["name"] == "Viewer")
    viewer = {**headers, "X-Profile-Id": other["id"]}
    untouched = rows(movies, viewer)

    pages()
    rig.shot("pages")
    actions("Down")
    edit("A", original)
    actions("Down")
    rig.shot("movies")
    moved = [second, first, *original[2:]]
    edit("LB", moved)
    rig.shot("moved")
    changed = [(second[0], True), *moved[1:]]
    edit("A", changed)
    rig.shot("hidden")
    assert all(r["id"] != second[0] for r in sections())
    assert (rows(home), rows(audio)) == other_pages and rows(movies, viewer) == untouched
    print("PASS the moved row keeps focus and hides only in this library and profile")
    mark = len(read_log())
    actions("Back Down Select")
    wait_log(":error=false:page=2:focus=0", after=mark)
    rig.shot("books")
    actions("Back Up Up Select")
    wait_log(":error=false:page=home:focus=0", after=mark)
    rig.shot("home")
    print("PASS the page list keeps focus, and audiobook and Home layouts open independently")
    actions("Back Back Back")
    browse("filtered")
    rig.close_window()
    rig.stop_app()
    rig.start_app(None)
    wait_log("home-loaded:")
    rig.wait_screen(.6)
    pages()
    actions("Down")
    edit("A", changed)
    rig.shot("reopened")
    edit("A", moved)
    edit("RB", original, 1)
    assert (rows(home), rows(audio)) == other_pages and rows(movies, viewer) == untouched
    assert sections()[0]["id"] == second[0]
    actions("Back Back Back")
    browse("restored")
    print("PASS restored both order and visibility after reopening with the saved profile")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        rig.DATA = Path(folder) / "app"
        root = Path(folder).resolve() / "media"
        media(root)
        with server(root) as origin:
            try:
                exercise(origin)
            finally:
                rig.stop_app()
