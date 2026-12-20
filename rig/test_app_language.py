#!/usr/bin/env python3
"""Verify profile languages, Silo's named row titles and library navigation on Xvfb."""
import http.server
import io
import json
import os
import tempfile
import threading
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import test_linux_tv as rig
from test_buffering import SlowLink
from test_device_login import actions
from test_linux_tv import drive, read_log, rendered_text, wait_log, wait_screen
from test_playback_control import login
from test_server_features import api, server
from test_titles import media, setup


KEY = "ui.app_language"
MEDIA_KEYS = ("playback.audio_language", "playback.subtitle_language", "catalog.metadata_language")


class LanguageLink(SlowLink):
    def reply(self, code=200, **fields):
        body = json.dumps(fields).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json" if code == 200 else "application/problem+json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        link = self.server
        path = urlsplit(self.path).path
        if link.offline and path.endswith("/system/info") and "no-store" in self.headers.get("Cache-Control", ""):
            return self.send_error(503)
        if path.endswith("/notifications/unread-count"):
            return self.reply(count=123)
        if link.incompatible and path.endswith("/settings/contract/capabilities"):
            return self.reply(api_version=2, manifest_revision=37, supports_batched_effective=True)
        if path.endswith("/settings/values/effective"):
            link.initial_language.setdefault(self.headers.get("X-Profile-Id"), self.headers.get("Accept-Language"))
            if KEY in parse_qs(urlsplit(self.path).query).get("keys", []):
                link.requested = True
                link.device = self.headers["X-Silo-Device-Id"]
        if not path.endswith(("/home/sections", f"/library/{link.library}/sections")):
            return super().do_GET()
        if "/library/" in path:
            link.library_language = self.headers.get("Accept-Language")
        item = dict(content_id=link.movie, type="movie", title="Film")
        row = dict(id="7", title="Recently Added in Cinema", section_type="recently_added", items=[item])
        self.reply(sections=[
            dict(row, title_key="home.section.recentlyAddedIn", title_args=dict(library="Cinema")),
            dict(row, id="8", title="Our movie night"),
        ])

    def do_POST(self):
        if urlsplit(self.path).path.endswith("/catalog/query"):
            body = self.rfile.read(int(self.headers["Content-Length"]))
            self.rfile = io.BytesIO(body)
            self.server.filtered = json.loads(body)
        super().dispatch()

    def change(self):
        if urlsplit(self.path).path.endswith("/settings/values/" + KEY):
            self.server.writes.append(self.command)
            self.server.languages.append(self.headers.get("Accept-Language"))
            if self.command == self.server.refuse:
                self.rfile.read(int(self.headers.get("Content-Length", 0)))
                return self.reply(400, type="https://siloserver.org/docs/api/v2/problems/validation_failed",
                                  status=400, title="Invalid setting", detail="Unknown language",
                                  errors=[dict(location="body.value", code="invalid_enum")])
        super().dispatch()

    do_PUT = do_DELETE = change


def exercise(root, link):
    password, headers, link.movie, _ = setup(link.origin)
    for folder, kind in (("books", "audiobooks"), ("records", "music")):
        (root / "media" / folder).mkdir()
        api(link.origin, "libraries", dict(name=folder.capitalize(), type=kind, paths=["/mnt/media/" + folder]), headers)
    link.library = next(row["id"] for row in api(link.origin, "user/libraries", headers=headers)["items"]
                        if row["type"] == "movies")
    link.writes, link.languages, link.refuse = [], [], None
    link.initial_language, link.filtered = {}, None
    link.incompatible = link.requested = link.offline = False

    def set_language(tag, device=False):
        scope = "profile_device" if device else "profile"
        target = {**headers, "X-Silo-Device-Id": link.device} if device else headers
        api(link.origin, f"settings/values/{KEY}?scope={scope}", dict(value=tag), target, method="PUT")

    def saved(device, key=KEY):
        data = api(link.origin, f"settings/values/effective?keys={key}", headers={**headers, "X-Silo-Device-Id": device})
        return data["items"][0].get("value")

    def screen(name, *words, focused=False):
        wait_screen(.5)
        frame = rig.shot(name)
        if focused:
            # The primary action uses black lettering on a white pill.
            button = frame.with_name(name + "-button.png")
            rig.run(["convert", frame, "-gravity", "West", "-crop", "25%x100%+0+0", "+repage",
                     "-resize", "200%", "-negate", button])
            frame = button
        text = rendered_text(frame, threshold="45%")
        # OCR can join words within a tab when all eight tabs are visible.
        assert all(w.replace(" ", "") in text.replace(" ", "") for w in words), (name, text)

    set_language("es")
    for key, value in zip(MEDIA_KEYS, ("it", "en", "de")):
        api(link.origin, f"settings/values/{key}?scope=profile", dict(value=value), headers, method="PUT")
    login(root / "app", f"http://127.0.0.1:{link.server_port}", password)
    drive.tap("LB", .5)
    wait_log("tab:Home")
    screen("spanish", "buscar", "inicio", "recientemente en cinema", "reproducir")
    actions("Down")
    screen("custom", "our movie night")
    drive.tap("RB", .5)
    drive.tap("Y", .55)
    wait_log("library-options:sections=2")
    actions("Right Right Select")
    screen("sort", "fecha de", "edad")
    # The generated film has no genres: Decade, then Watch Status.
    actions("Back Down Select Down Select")
    screen("watch", "en curso", "lista para ver")
    actions("Down Select Back")
    drive.tap("X", .5)
    screen("recommended", "recomendado", "recientemente en cinema", "explorar todo")
    assert link.library_language == "es", link.library_language
    actions("Select")
    wait_log("detail-loaded:type=movie")
    screen("detail", "reproducir", focused=True)
    mark = len(read_log())
    actions("Back Back Back")
    sorted_grid = "library-loaded:Movies:count=1:sort=ReverseTitle"
    wait_log(sorted_grid, after=mark)
    assert (link.filtered["sort"], link.filtered["order"]) == ("title", "desc")
    assert link.filtered["groups"] == [dict(match="all", rules=[dict(field="watched", op="is", value=False)])]
    spanish = link.filtered
    print("PASS Spanish navigation, named Home and library rows, custom titles and movie actions")

    mark = len(read_log())
    with rig.background_app():
        set_language("fr", device=True)
        guest = api(link.origin, "profiles", dict(name="Guest"), headers)
        api(link.origin, f"settings/values/{KEY}?scope=profile", dict(value="ar"),
            {**headers, "X-Profile-Id": guest["id"]}, method="PUT")
    wait_log("viewing-settings:", after=mark)
    drive.tap("LB", .55)
    screen("french", "rechercher", "accueil", "musique", "livre audio", "pour vous", "calendrier")
    assert saved("other") == "es" and saved(link.device) == "fr"
    mark = len(read_log())
    link.filtered = None
    drive.tap("RB", .55)
    wait_log(sorted_grid, after=mark)
    assert link.filtered == spanish
    drive.tap("LB", .55)
    print("PASS Spanish and French reuse the same saved sort order and watch filter in Silo queries")
    print("PASS the foreground refresh follows the device override without changing another display")

    drive.tap("START", .4)
    actions("Down Select " + "Down " * 7 + "Select")
    wait_log("language-options", after=mark)
    actions("Down " * 4 + "Select")
    screen("subtitles", "apparence", "couleur de la police")
    actions("Back")
    actions("Down " * 12 + "Up Up Select")
    screen("picker", "langue de", "application", "fran")
    actions("Back")
    assert not link.writes
    link.refuse = "PUT"
    actions("Select " + "Up " * 18 + "Down Select")
    screen("failed", "choisissez", "valeurs")
    assert link.writes == ["PUT"] and saved(link.device) == "fr" and saved("other") == "es"
    assert link.languages == ["fr"]
    print("PASS subtitle controls, the request language and a rejected save use French and preserve the override")

    link.refuse = "DELETE"
    mark = len(read_log())
    actions("Select " + "Up " * 18 + "Down Select")
    wait_log("viewing-settings:", after=mark)
    assert link.writes == ["PUT", "PUT", "DELETE"]
    assert saved(link.device) == "fr" and saved("other") == "en"
    screen("partial", "confirm", "langue")
    print("PASS a refused override reset reports the partial save and keeps the effective device language")

    link.refuse = None
    mark = len(read_log())
    actions("Select " + "Up " * 18 + "Down Select")
    wait_log("viewing-settings:", after=mark)
    assert saved(link.device) == saved("other") == "en"
    screen("english", "app language", "english")
    mark = len(read_log())
    actions("Select Up Select")
    wait_log("viewing-settings:", after=mark)
    assert saved("other") is None
    assert [saved(link.device, k) for k in MEDIA_KEYS] == ["it", "en", "de"]
    assert link.languages[-2:] == ["en", "en"]
    print("PASS English and Match device leave the audio, subtitle and description languages alone")

    def switch(direction, name):
        mark = len(read_log())
        drive.tap("START", .4)
        actions("Select")
        wait_log("profile-picker:count=2", after=mark)
        actions(direction + " Select")
        wait_log("profile-selected:" + name, after=mark)
        wait_log("viewing-settings:", after=mark)
        wait_log("home-loaded:", after=mark)

    actions("Back Back")
    switch("Right", "Guest")
    screen("arabic", "cinema")
    assert link.initial_language[guest["id"]] == "en"
    drive.tap("RB", .55)
    wait_log("library-loaded:Movies:", after=read_log().rindex("profile-selected:Guest"))
    drive.tap("LB", .55)
    set_language("lt")
    link.initial_language.clear()
    switch("Left", "Test")
    assert link.initial_language[headers["X-Profile-Id"]] == "en"
    wait_log("inbox-unread:123", after=read_log().rindex("profile-selected:Test"))
    screen("lithuanian", "pagrindinis", "kalendorius", "muzika", "audioknygos")
    print("PASS switching viewers restores independent languages; Arabic keeps the library name and controller navigation")
    mark = len(read_log())
    with rig.background_app():
        link.offline = True
    wait_log("server-reachable:false", 5, after=mark)
    actions("Back " + "Right " * 7)
    frame = rig.shot("offline")
    # Check both edges of the focused 40 dp profile ring beside the unread count.
    width, height = map(int, rig.run(["identify", "-format", "%w %h", frame]).stdout.split())
    scale = min(width / 1280, height / 720)
    for offset in (46, 82):
        assert min(rig.pixel(frame, width - round(offset * scale), round(38 * scale))) > 200
    status = frame.with_name("offline-status.png")
    rig.run(["convert", frame, "-gravity", "NorthEast", "-crop", f"{round(400*scale)}x{round(72*scale)}+{round(140*scale)}+0",
             "+repage", "-channel", "R", "-separate", "-resize", "400%", status])
    text = rendered_text(status, threshold="50%")
    assert "neprisijungta" in text and "bandyti dar kart" in text, text
    link.offline = False
    drive.tap("Y", .4)
    wait_log("server-reachable:true", 5, after=mark)
    actions("Back")
    print("PASS all eight tabs, offline retry and the unread count leave room for the profile")
    link.requested = False
    link.incompatible = True
    switch("Right", "Guest")
    assert not link.requested
    screen("unsupported", "search", "home", "recently added in cinema")
    print("PASS an incompatible settings API omits the language key from the batch and falls back to the device")


if __name__ == "__main__":
    if not __debug__ or os.environ.get("RIG_GAMESCOPE"):
        raise RuntimeError("Run on Xvfb with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media", duration=12)
        with server(root / "media") as base, http.server.ThreadingHTTPServer(("127.0.0.1", 0), LanguageLink) as link:
            link.origin, link.media, link.changes = base, None, []
            threading.Thread(target=link.serve_forever, daemon=True).start()
            try:
                exercise(root, link)
            finally:
                rig.stop_app()
                link.shutdown()
