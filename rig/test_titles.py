#!/usr/bin/env python3
"""Check title actions against disposable media, profiles and server state."""
import os
import re
import secrets
import subprocess
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import api, eventually, server


def media(root):
    movie = root / "movies" / "Film (2024)"
    show = root / "shows" / "Series (2024)" / "Season 01"
    movie.mkdir(parents=True)
    show.mkdir(parents=True)
    for i, size in enumerate(("640x360", "1280x720"), 1):
        path = movie / f"Film (2024).{size.split('x')[1]}p.mp4"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"smptebars=size={size}:rate=24:duration=90",
                        "-f", "lavfi", "-i", "sine=frequency=210:duration=90", "-c:a", "aac",
                        "-c:v", "libx264", "-threads", "1", "-g", "24", "-preset", "ultrafast", path], check=True)
        os.link(path, show / f"Series (2024) S01E0{i}.mp4")


def setup(base):
    password = secrets.token_hex(8)
    owner = api(base, "auth/setup", dict(username="owner", email="owner@example.test", password=password))
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    api(base, "profiles", dict(name="Test"), headers)
    profile, = api(base, "profiles", headers=headers)["items"]
    headers["X-Profile-Id"] = profile["id"]
    for folder, kind in (("movies", "movies"), ("shows", "series")):
        api(base, "libraries", dict(name=folder.capitalize(), type=kind, paths=["/mnt/media/" + folder]), headers)
    eventually(lambda: len(api(base, "catalog", headers=headers)["items"]) == 3)
    items = api(base, "catalog", headers=headers)["items"]
    movie, alternate = [i["content_id"] for i in items if i["type"] == "movie"]
    series, = [i["content_id"] for i in items if i["type"] == "series"]
    # Synthetic local titles have no shared metadata ID. Group both encodes as versions.
    api(base, f"admin/items/{alternate}/merge", dict(into=movie), headers)
    return password, headers, movie, series


def exercise(root, base, password, headers, movie, series):
    def detail():
        return api(base, "catalog/items/" + movie, headers=headers)

    def episodes():
        return api(base, f"catalog/series/{series}/seasons/1/episodes", headers=headers)["items"]

    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_screen(.6)
    drive.tap("RB", .5)
    wait_log("library-loaded:Movies:")
    actions("Select")
    wait_log("detail-actions:")
    drive.tap("Y", .45)
    wait_log("title-options:movie:played=false")
    rig.shot("title-options")
    actions("Select Select")
    assert not detail().get("user_data", {}).get("played")
    actions("Select Down Select")
    wait_log("watched-updated:movie:true")
    assert detail()["user_data"]["played"]
    wait_screen(.35)
    drive.tap("Y", .45)
    wait_log("title-options:movie:played=true")
    actions("Select Down Select")
    wait_log("watched-updated:movie:false")
    assert not detail().get("user_data", {}).get("played")
    print("PASS cancel, mark movie watched and mark unwatched")

    def open_collections(count, included):
        mark = len(read_log())
        drive.tap("Y", .45)
        actions("Down Down Select")
        wait_log(f"collection-options:count={count}:included={included}", after=mark)
        wait_screen(.35)

    open_collections(0, 0)
    actions("Select")
    rig.enter_text("to watch")
    wait_log("collection-membership:true")
    wait_screen(.5)
    groups = api(base, "collections", headers=headers)["items"]
    assert len(groups) == 1 and groups[0]["name"] == "to watch" and groups[0]["item_count"] == 1
    open_collections(1, 1)
    rig.shot("membership")
    actions("Select")
    wait_log("collection-membership:false")
    assert api(base, "collections", headers=headers)["items"][0]["item_count"] == 0
    open_collections(1, 0)
    actions("Select")
    wait_screen(.4)
    assert api(base, "collections", headers=headers)["items"][0]["item_count"] == 1
    print("PASS create a collection, remove and add the movie from title options")

    mark = len(read_log())
    drive.tap("Y", .45)
    actions("Down Select")
    wait_log("versions-loaded:count=2", after=mark)
    rig.shot("versions")
    actions("Down Select")
    wait_log("video-state:PLAYING", 20, after=mark)
    version = re.search(r"version-selected:(\d+)", read_log()[mark:])[1]
    actions("Back")
    wait_log("back:Detail", after=mark)
    wait_log("acknowledged=true", after=mark)
    assert str(detail()["user_data"]["last_file_id"]) == version
    print("PASS explicit second version plays and is recorded on the server")

    actions("Back")
    drive.tap("RB", .6)
    wait_log("library-loaded:Shows:")
    actions("Select")
    wait_log("episodes-loaded:season=1:count=2")
    for steps, target, watched in (("Down ", "season 1", True), ("", "series", False)):
        mark = len(read_log())
        drive.tap("Y", .4)
        actions(steps + "Select")
        rig.shot("confirm-" + target.replace(" ", "-"))
        actions("Down Select")
        wait_log(f"watched-updated:{target}:{str(watched).lower()}", after=mark)
        wait_log("episodes-loaded:", after=mark)
        assert all(bool(ep.get("user_data", {}).get("played")) == watched for ep in episodes())
        wait_screen(.4)
    print("PASS season and series watched changes update every episode")

    actions("Back")
    drive.tap("RB", .5)
    wait_log("library-loaded:Watchlist:")
    drive.tap("X", .5)
    wait_log("links-loaded:Collections:count=1")
    drive.tap("Y", .55)
    wait_log("collection-edit:allowed=true")
    rig.shot("manage-collections")
    actions("Down Select")
    rig.enter_text(" soon")
    wait_log("collection-edit:renamed")
    wait_screen(.5)
    assert api(base, "collections", headers=headers)["items"][0]["name"] == "to watch soon"
    drive.tap("Y", .55)
    actions("Down Down Select Select")
    assert len(api(base, "collections", headers=headers)["items"]) == 1
    actions("Down Down Select Down Select")
    wait_log("collection-edit:deleted")
    wait_log("links-loaded:Collections:count=0")
    assert not api(base, "collections", headers=headers)["items"]
    assert detail()["content_id"] == movie
    rig.shot("empty-collections")
    print("PASS rename, cancel deletion and delete a collection without deleting the movie")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
        media(root / "media")
        with server(root / "media") as base:
            try:
                exercise(root, base, *setup(base))
            finally:
                rig.stop_app()
