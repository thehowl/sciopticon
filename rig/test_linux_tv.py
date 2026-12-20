#!/usr/bin/env python3
"""End-to-end smoke suite for the native Linux TV port.

Runs the real packaged Compose Desktop app on Xvfb or headless Gamescope, drives
it with a virtual Xbox pad and X11 text input, and checks onboarding,
Home, detail, v3 playback through VLC or mpv, pause/seek/back, Search, the series
episode shelf, Settings, persisted sign-in, and clean shutdown. Screenshots
land in rig/screenshots.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
import time
from contextlib import closing, contextmanager, nullcontext
from datetime import date, timedelta
from pathlib import Path

DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(DIR))
import drive  # noqa: E402

STATE = Path(os.environ.get("SCIOPTICON_RIG_STATE", DIR / ".state"))
DATA = STATE / "test-app-data"
LOGS = Path(os.environ.get("RIG_LOG_DIR", DIR / "logs"))
SHOTS = Path(os.environ.get("RIG_SHOTS", DIR / "screenshots"))
DISPLAY = os.environ.get("RIG_DISPLAY", ":99")
SCIOPTICON_URL = os.environ.get("SCIOPTICON_URL", "http://127.0.0.1:8091")
APP_LOG = LOGS / "app.log"
NO_BUS = f"unix:path={STATE.resolve()}/missing-bus"
TESTS = []


def check(condition: bool, name: str, detail: str = "") -> bool:
    TESTS.append((bool(condition), name, detail))
    print(("PASS " if condition else "FAIL ") + name + ((" — " + detail) if detail and not condition else ""), flush=True)
    return bool(condition)


def run(cmd: list[str], env: dict | None = None, check_code: bool = True) -> subprocess.CompletedProcess:
    proc = subprocess.run(cmd, env=env, text=True, capture_output=True)
    if check_code and proc.returncode != 0:
        raise RuntimeError(f"command failed ({proc.returncode}): {cmd}\n{proc.stdout}\n{proc.stderr}")
    return proc


def rig_env(**extra: str) -> dict:
    env = os.environ.copy()
    env.pop("SCIOPTICON_RIG_PASSWORD", None)
    if not os.environ.get("RIG_GAMESCOPE") or not (DATA / "xdg-open").is_file():
        env["SCIOPTICON_STEAM_KEYBOARD"] = "0"
    env.update({
        "RIG_LOG_DIR": str(LOGS),
        "SCIOPTICON_RIG_STATE": str(STATE),
        "SCIOPTICON_DATA_DIR": str(DATA),
        "RIG_DISPLAY": DISPLAY,
        "RIG_VISIBLE": "0",
        "GIO_USE_VFS": "local",
        "GIO_USE_PROXY_RESOLVER": "dummy",
        "SCIOPTICON_MUTE_AUDIO": "1",
        "SCIOPTICON_FULLSCREEN": "auto" if os.environ.get("RIG_GAMESCOPE") else "1",
        "SCIOPTICON_RIG_TRACE": "1",
        "SCIOPTICON_VIDEO_BACKEND": os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc"),
    })
    env.update(extra)
    return env


def start_app(initial_url: str | None = SCIOPTICON_URL, **extra: str) -> None:
    env = rig_env(SCIOPTICON_SKIP_BUILD="1", **extra)
    if initial_url is None:
        env["SCIOPTICON_SERVER_URL"] = ""
    else:
        env["SCIOPTICON_SERVER_URL"] = initial_url
    run([str(DIR / "run-app.sh")], env=env)
    time.sleep(2.5)
    check(APP_LOG.exists(), "app log created")
    wait_log("[input] opening gamepad ", 45)
    if initial_url:
        wait_log("server-setup:ready", 30)


def stop_app() -> None:
    run([str(DIR / "stop-app.sh")], env=rig_env(), check_code=False)


def read_log() -> str:
    try:
        return APP_LOG.read_text(errors="replace")
    except FileNotFoundError:
        return ""


def wait_log(needle: str, timeout: float = 15.0, *, after: int = 0) -> str:
    deadline = time.monotonic() + timeout
    while True:
        text = read_log()
        if needle in text[after:]:
            return text
        if time.monotonic() >= deadline:
            break
        time.sleep(0.1)
    raise TimeoutError(f"log never contained {needle!r}; tail:\n" + "\n".join(text.splitlines()[-25:]))


def wait_screen(seconds: float = 0.8) -> None:
    time.sleep(seconds)


def shot(name: str, *, folder: Path = SHOTS) -> Path:
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / (name + ".png")
    if os.environ.get("RIG_GAMESCOPE"):
        # X11 readback misses the final composition of video and HUD.
        path.unlink(missing_ok=True)
        run(["gamescopectl", "screenshot", str(path.resolve())])
        deadline = time.monotonic() + 5
        while not path.exists() or not path.read_bytes().endswith(bytes.fromhex("49454e44ae426082")):
            if time.monotonic() >= deadline:
                raise TimeoutError("Gamescope did not finish writing " + path.name)
            time.sleep(.05)
    else:
        run(["import", "-display", DISPLAY, "-window", "root", str(path)])
    return path


def rendered_text(frame: Path, *, threshold="62%") -> str:
    # Separate light lettering from video bars showing through the Gamescope HUD.
    ink = subprocess.check_output(["convert", str(frame), "-alpha", "off", "-colorspace", "Gray",
                                   "-threshold", threshold, "-negate", "png:-"])
    return subprocess.check_output(["tesseract", "stdin", "stdout", "--psm", "6"], input=ink).decode().lower()


def rendered_stream_info(name: str) -> str:
    frame = shot("info-" + name)
    header = frame.with_name(frame.stem + "-header.png")
    run(["convert", frame, "-gravity", "NorthEast", "-crop", "48%x13%+0+0",
         "+repage", "-resize", "200%", header])
    return rendered_text(header, threshold="48%")


def image_mean(path: Path) -> float:
    out = run(["convert", str(path), "-colorspace", "Gray", "-format", "%[fx:mean]", "info:"]).stdout.strip()
    return float(out)


def pixel(path: Path, x: int, y: int) -> tuple[int, int, int]:
    # Even an unpainted grayscale screenshot must yield a valid RGB triple.
    raw = subprocess.check_output(["convert", str(path), "-crop", f"1x1+{x}+{y}", "-depth", "8", "rgb:-"])
    r, g, b = raw
    return r, g, b


def is_video_color(pixel_rgb: tuple[int, int, int]) -> bool:
    # The rig fixtures render colour-bar test patterns; a visible frame is a
    # saturated colour, never black/white/grey (which would be the app chrome
    # or an unpainted surface).
    r, g, b = pixel_rgb
    high = max(r, g, b)
    low = min(r, g, b)
    return high > 100 and (high - low) > 80


def focused_component(screen):
    from Xlib import Xatom

    target = screen.get_input_focus().focus
    frame = target.query_tree().parent
    pid = frame.get_full_property(screen.intern_atom("_NET_WM_PID"), Xatom.CARDINAL)
    if frame.get_wm_name() != "Sciopticon" or not pid or pid.value[0] != int((LOGS / "app.pid").read_text()):
        raise RuntimeError("The rig's Sciopticon window does not have keyboard focus")
    return target


@contextmanager
def background_app():
    """Move focus away from Sciopticon and back on the rig's private X display."""
    from Xlib import X, display

    with closing(display.Display(DISPLAY)) as screen:
        previous = focused_component(screen)
        mark = len(read_log())
        screen.set_input_focus(X.NONE, X.RevertToNone, X.CurrentTime)
        screen.sync()
        try:
            wait_log("input-foreground:false", after=mark)
            yield
        finally:
            screen.set_input_focus(previous, X.RevertToParent, X.CurrentTime)
            screen.sync()
        wait_log("input-foreground:true", after=mark)


def minimize_app():
    """Act as the window manager for just this launcher's window on Xvfb."""
    from Xlib import X, Xutil, display

    with closing(display.Display(DISPLAY)) as d:
        target = focused_component(d)
        frame = target.query_tree().parent
        mark = len(read_log())
        frame.set_wm_state(state=Xutil.IconicState, icon=X.NONE)
        frame.unmap()
        d.sync()
        try:
            wait_log("input-foreground:false", 4, after=mark)
            wait_screen(.5)
        finally:
            frame.map()
            frame.set_wm_state(state=Xutil.NormalState, icon=X.NONE)
            d.sync()
            d.set_input_focus(target, X.RevertToParent, X.CurrentTime)
            d.sync()
        wait_log("input-foreground:true", 4, after=mark)
        wait_screen(.5)
    return mark


def enter_text(text: str, *, submit=True) -> None:
    """Send text and an optional Enter only to this launcher's focused X11 component."""
    from Xlib import X, XK, display
    from Xlib.protocol import event

    with closing(display.Display(DISPLAY)) as d:
        target = focused_component(d)
        symbols = list(map(ord, text))
        if submit:
            symbols.append(XK.XK_Return)
        for symbol in symbols:
            key = next(((code, level) for code, level in d.keysym_to_keycodes(symbol) if level < 2), None)
            if key is None:
                raise ValueError("Text contains a character unavailable on the rig's keyboard")
            code, level = key
            for kind in (event.KeyPress, event.KeyRelease):
                target.send_event(kind(time=X.CurrentTime, root=d.screen().root, window=target, child=X.NONE,
                                       root_x=0, root_y=0, event_x=0, event_y=0, state=X.ShiftMask if level else 0,
                                       same_screen=1, detail=code))
        d.sync()
    wait_screen(.35)


def wait_player(after: int, title: str, episode: str = "null") -> tuple[str, int]:
    log = wait_log("[rig] player-started:", 20, after=after)
    match = re.search(r"player-started:session=([^:]+):title=(.+?):start_ms=(\d+):episode=([^:]+):", log[after:])
    if not match:
        raise AssertionError("Missing new playback session")
    session, actual_title, start, actual_episode = match.groups()
    check((actual_title, actual_episode) == (title, episode),
          f"new session renders {title}" + (f" {episode}" if episode != "null" else ""),
          f"got {actual_title} {actual_episode}")
    return session, int(start)


def check_stopped(session: str) -> None:
    wait_log(f"player-stop:session={session}:acknowledged=true", 10)
    journal = json.loads((DATA / "playback-journal.json").read_text())
    check(any(e["sessionId"] == session and e["terminal"] for e in journal),
          "server acknowledged stop for this session")


def check_video(name: str) -> None:
    wait_screen(0.55)
    frame = shot(name)
    size = run(["identify", "-format", "%w %h", str(frame)]).stdout.split()
    width, height = map(int, size)
    samples = [pixel(frame, int(x * width), int(0.45 * height)) for x in (0.23, 0.39, 0.72)]
    check(sum(map(is_video_color, samples)) >= 2, f"{name}: color bars visible", str(samples))


def select_player(title: str, episode: str = "null") -> tuple[str, int]:
    after = len(read_log())
    drive.tap("A")
    return wait_player(after, title, episode)


def back_to_detail(session: str) -> int:
    after = len(read_log())
    drive.tap("B")
    wait_log("back:Detail", 8, after=after)
    check_stopped(session)
    wait_log("detail-loaded:", after=after)
    return after


@contextmanager
def private_keyring():
    """Give both app launches one disposable Secret Service, isolated from the desktop."""
    with tempfile.TemporaryDirectory(dir=STATE) as folder:
        env = rig_env(HOME=folder, XDG_DATA_HOME=folder, XDG_CONFIG_HOME=folder, XDG_RUNTIME_DIR=folder)
        for key in ("GNOME_KEYRING_CONTROL", "DBUS_SESSION_BUS_ADDRESS", "DISPLAY", "WAYLAND_DISPLAY"):
            env.pop(key, None)
        with subprocess.Popen(["dbus-daemon", "--session", "--nofork", "--print-address=1"],
                              env=env, stdout=subprocess.PIPE, text=True) as bus:
            try:
                address = bus.stdout.readline().strip()
                if not address:
                    raise RuntimeError("Could not start the rig's private D-Bus")
                env["DBUS_SESSION_BUS_ADDRESS"] = address
                cmd = ["gnome-keyring-daemon", "--components=secrets"]
                subprocess.run([*cmd, "--unlock"], input=os.urandom(24).hex().encode(), env=env,
                               check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                subprocess.run([*cmd, "--start"], env=env, check=True,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                yield address
            finally:
                bus.terminate()


def check_exited(name: str) -> None:
    pid = int((LOGS / "app.pid").read_text())
    command = Path(f"/proc/{pid}/cmdline")
    deadline = time.monotonic() + 6

    def still_running() -> bool:
        try:
            return bool(command.read_bytes())
        except FileNotFoundError:
            return False

    while still_running() and time.monotonic() < deadline:
        time.sleep(.1)
    if still_running():
        raise TimeoutError(name + ": app was still running after six seconds")
    check(True, name)


def check_continue_watching() -> None:
    # The last playback in this run stopped partway through S03E01.
    mark = len(read_log())
    drive.tap("A", .35)
    wait_log("detail-loaded:type=series:title=Test Show", 6, after=mark)
    wait_log("episode-focus:season=3:episode=1", 6, after=mark)
    check(True, "Continue Watching opens Test Show with S03E01 selected")
    shot("12a-continue-series")
    mark = len(read_log())
    drive.action("Left", .45)
    wait_log("episode-focus:season=2:episode=1", 6, after=mark)
    drive.action("Left", .45)
    wait_log("episode-focus:season=1:episode=25", 6, after=mark)
    shot("12a-cross-season")
    drive.action("Right", .45)
    drive.action("Right", .45)
    wait_log("episode-focus:season=3:episode=1", 6, after=mark)
    check(True, "the episode row crosses a single-episode season in both directions")
    mark = len(read_log())
    drive.action("Up")
    drive.action("Left")
    drive.action("Left")
    wait_log("episodes-loaded:season=1:count=25", after=mark)
    drive.action("Down")
    for _ in range(5):
        drive.action("Right")
    wait_log("episode-focus:season=1:episode=6", after=mark)
    check(True, "earlier seasons and episodes are reachable from Continue Watching")

    # Capture the server's value, change just E6, reload the season and restore it.
    def episode_watched(after):
        prefix = "episode-focus:season=1:episode=6:watched="
        log = wait_log(prefix, 6, after=after)
        return log.split(prefix)[-1].startswith("true")

    def toggle_watched(watched):
        after = len(read_log())
        drive.tap("Y", .3)
        wait_log("episode-options:season=1:episode=6", 5, after=after)
        drive.tap("A", .35)
        wait_log(f"episode-updated:season=1:episode=6:watched={str(watched).lower()}", 6, after=after)
        check(episode_watched(after) == watched, f"S01E06 shows watched={watched} after saving")

    before = episode_watched(mark)
    drive.tap("Y", .3)
    wait_log("episode-options:season=1:episode=6", after=mark)
    state = wait_log("episode-favorite:", after=mark)
    starred = state.split("episode-favorite:")[-1].startswith("true")
    shot("12b-episode-options")
    drive.action("Down")
    for expected in (not starred, starred):
        offset = len(read_log())
        drive.tap("A", .35)
        wait_log(f"episode-favorite:{str(expected).lower()}", after=offset)
        drive.tap("B", .35)
        offset = len(read_log())
        drive.tap("Y", .35)
        wait_log(f"episode-favorite:{str(expected).lower()}", after=offset)
        drive.action("Down")
    check(True, "episode Favorites persist and can be restored independently of watched status")
    drive.tap("B", .35)
    check("episode-updated:" not in read_log()[mark:], "B leaves episode status unchanged")
    toggle_watched(not before)
    shot("12c-watched")
    mark = len(read_log())
    drive.action("Up")
    drive.action("Right")
    wait_log("episodes-loaded:season=2:", after=mark)
    drive.action("Left")
    wait_log("episodes-loaded:season=1:", after=mark)
    drive.action("Down")
    for _ in range(5):
        drive.action("Right")
    check(episode_watched(mark) != before, "the watched change survives reloading the season")
    toggle_watched(before)
    mark = len(read_log())
    drive.action("Left", .35)
    wait_log("episode-focus:season=1:episode=5:watched=true", 6, after=mark)
    check(True, "changing E6 leaves the completed E5 watched")
    drive.tap("B", .45)
    wait_log("back:Shell", after=mark)
    mark = len(read_log())
    drive.tap("A", .45)
    wait_log("episode-focus:season=3:episode=1", after=mark)
    check(True, "Back returns to the same Continue Watching card")
    drive.tap("B", .45)


def close_window() -> None:
    from Xlib import X, display
    from Xlib.protocol import event

    with closing(display.Display(DISPLAY)) as d:
        window, = [w for w in d.screen().root.query_tree().children if w.get_wm_name() == "Sciopticon"]
        window.send_event(event.ClientMessage(
            window=window, client_type=d.intern_atom("WM_PROTOCOLS"),
            data=(32, [d.intern_atom("WM_DELETE_WINDOW"), X.CurrentTime, 0, 0, 0]),
        ))
        d.sync()
    check_exited("WM_DELETE_WINDOW closes Sciopticon")


def check_window_close(session: str, position_ms: int) -> None:
    """Close the paused player through X11, then verify the server's resume point."""
    close_window()
    check_stopped(session)
    (LOGS / "app-first-run.log").write_text(read_log())
    start_app(None)
    wait_log("home-loaded:")
    wait_screen(.8)
    drive.action("Down")
    drive.action("Right")
    drive.tap("A")
    wait_log("detail-loaded:type=movie:title=Test Pattern")
    wait_log("detail-actions:")
    wait_screen(.45)
    resumed, start = select_player("Test Pattern")
    check(resumed != session and start > 0 and abs(position_ms - start) < 1000,
          "relaunch resumes within one second of the paused frame", f"paused={position_ms}, start={start}")
    back_to_detail(resumed)


def report() -> int:
    failed = [n for ok, n, _ in TESTS if not ok]
    print(f"\n{len(TESTS) - len(failed)}/{len(TESTS)} checks passed")
    if failed:
        print("failed: " + ", ".join(failed))
        return 1
    return 0


def main() -> int:
    password_file = DIR / ".state" / "password"
    password = os.environ.get("SCIOPTICON_RIG_PASSWORD")
    if not password and password_file.exists():
        password = password_file.read_text().rstrip("\r\n")
    if not password:
        raise RuntimeError("Set SCIOPTICON_RIG_PASSWORD or put the rig password in rig/.state/password")
    LOGS.mkdir(parents=True, exist_ok=True)
    SHOTS.mkdir(parents=True, exist_ok=True)
    stop_app()
    DATA.mkdir(parents=True, exist_ok=True)
    for name in ("state.properties", "state.enc", "state.key", "playback-journal.json"):
        (DATA / name).unlink(missing_ok=True)

    build_env = rig_env()
    if not os.environ.get("SCIOPTICON_RIG_BINARY"):
        print("building Linux TV app jar...", flush=True)
        run([str(DIR / "with-display.sh"), str(DIR / "build-app.sh")], env=build_env)
    run([str(DIR / "with-display.sh"), str(DIR / "ensure-gamepad.sh")], env=build_env)

    print("starting fresh app...", flush=True)
    start_app(SCIOPTICON_URL)
    time.sleep(1.5)

    # --- Onboarding: server prefill -> connect -> login -> profiles ----------
    drive.reset_pad()
    drive.tap("A")
    if SCIOPTICON_URL.startswith("http:"):
        wait_log("http-approval-required")
        wait_screen(.35)
        shot("00-http-consent")
        drive.tap("A")  # Cancel must be the default
        text = wait_log("http-declined")
        check("server-connected:" not in text, "HTTP is opt-in before connecting")
        drive.tap("A")
        wait_log("http-approval-required", after=len(text))
        drive.action("Right")
        drive.tap("A")
    try:
        wait_log("[rig] server-connected:" + SCIOPTICON_URL, 15)
        check(True, "controller connects to Silo server")
    except TimeoutError as exc:
        check(False, "controller connects to Silo server", str(exc))
        shot("failure-connect")
        return 1
    wait_screen(0.7)
    shot("01-login")

    # Leave the code screen without approving it. Never save a live QR image.
    for _ in range(3):
        drive.action("Down")
    drive.tap("A", .35)
    wait_log("device-sign-in:code-ready")
    drive.tap("B", .4)
    check("authenticated" not in read_log(), "Back leaves code sign-in without logging in")

    drive.tap("A")  # edit username
    wait_screen(0.5)
    enter_text("rig")
    drive.tap("A")  # edit password
    wait_screen(0.5)
    enter_text(password)
    drive.tap("A")  # Sign in
    try:
        wait_log("[rig] login-success:rig", 15)
        check(True, "keyboard text entry signs in")
    except TimeoutError as exc:
        check(False, "keyboard text entry signs in", str(exc))
        shot("failure-login")
        return 1
    wait_log("[rig] authenticated", 10)
    wait_log("[rig] profile-offer")
    wait_screen(.45)
    shot("02-remember-profile")

    drive.tap("A")
    wait_log("[rig] profile-launch:Automatic")
    wait_log("[rig] shell:entered:Home", 15)
    check(True, "remembering the only profile enters Home")
    wait_log("requests-enabled:false")
    check(True, "Requests stay hidden when disabled on the rig")
    try:
        wait_log("home-loaded:", 15)
        check(True, "Home rows load")
    except TimeoutError as exc:
        check(False, "Home rows load", str(exc))
    wait_screen(0.8)
    home = shot("03-home")
    window = run(["xwininfo", "-display", DISPLAY, "-name", "Sciopticon"]).stdout
    dimensions = run(["identify", "-format", "%w %h", str(home)]).stdout.split()
    check(re.findall(r"(?:Width|Height): (\d+)", window) == dimensions,
          "fullscreen window matches the display (" + "×".join(dimensions) + ")")
    check(image_mean(home) > 0.015, "Home is rendered", f"mean={image_mean(home):.4f}")

    # Both bumpers switch tabs directly, including from the navigation row.
    drive.action("Up")
    for button, tab in (("RB", "Movies"), ("LB", "Home"), ("LB", "Search"),
                        ("LB", "Calendar"), ("RB", "Search"), ("RB", "Home")):
        offset = len(read_log())
        drive.tap(button, .35, hold=.95 if tab == "Movies" else drive.HOLD)
        log = wait_log(f"[rig] tab:{tab}", after=offset)
        if tab == "Movies":
            check(log[offset:].count("[rig] tab:") == 1, "holding R1 outside playback switches only one tab")
    wait_screen(.65)
    check(True, "L1 / R1 switch tabs in both directions and wrap past the profile menu")

    # The disposable server omits Continue Watching after a history reset.
    if "home-loaded:rows=2:" not in read_log():
        drive.action("Down")
    drive.action("Right")
    drive.tap("Y", .35)
    wait_log("home-actions:open")
    shot("03a-actions")
    drive.tap("B", .35)
    wait_log("home-actions:closed")
    check(True, "Y opens Home title options and B dismisses them")
    drive.tap("A")
    wait_log("[rig] detail-loaded:type=movie:title=Test Pattern", 12)
    check(True, "Home card opens movie detail")
    wait_screen(0.6)
    shot("04-detail-movie")
    if "detail-actions:play=2" in wait_log("detail-actions:"):
        drive.action("Right")  # Start Over
    movie, start = select_player("Test Pattern")
    check(start == 0, "Play / Start Over starts at zero")
    backend = os.environ.get("SCIOPTICON_VIDEO_BACKEND", "vlc")
    decoder = re.search(r"video-engine:(\w+):decoder=(\S+)", read_log())
    check(decoder and decoder[1] == backend, f"using {backend} video output", str(decoder))
    binary = os.environ.get("SCIOPTICON_RIG_BINARY")
    if backend == "mpv" and binary and not os.getenv("SCIOPTICON_MPV"):
        bundled = Path(binary).resolve().parents[1] / "resources/player/mpv"
        if bundled.is_file():
            check("mpv-source:bundle" in read_log(), "using the archive's mpv instead of a host player")
    if os.environ.get("SCIOPTICON_RIG_REQUIRE_HW") == "1":
        check(decoder and decoder[2] not in ("software", "vlc", "no"), "hardware decoder active", str(decoder))
    check_video("05-player-movie")
    wait_screen(1.3)

    mark = len(read_log())
    drive.tap("A")
    paused = wait_log("video-state:PAUSED", 8, after=mark)
    check(True, "A pauses playback")
    wait_screen(.25)
    shot("06-player-paused")
    if os.environ.get("SCIOPTICON_RIG_CLOSE_PLAYER") == "1":
        position = int(re.search(r"video-state:PAUSED:position_ms=(\d+)", paused[mark:])[1])
        check_window_close(movie, position)
        return report()
    drive.action("Up", .3)
    menu = wait_log("playback-menu:Playback:", after=mark)
    check("audio=1:" in menu[mark:], "audio is decoded using the muted output")
    shot("06a-playback-options")
    drive.tap("A", .25)
    wait_log("playback-menu:Audio:items=3", after=mark)
    drive.action("Down")
    drive.action("Right", .35)
    shot("06b-audio-timing")
    drive.tap("B", .25)
    timing = len(read_log())
    drive.tap("A", .35)
    wait_log("audio-delay:decoder_ms=50", after=timing)
    drive.action("Down")
    drive.tap("A", .35)
    drive.tap("B", .25)
    timing = len(read_log())
    drive.tap("A", .35)
    wait_log("audio-delay:decoder_ms=0", after=timing)
    check(True, "Audio timing changes and resets on the active decoder")
    drive.action("Up")
    drive.tap("A", .25)
    wait_log("player-audio:id=-1", after=mark)
    drive.action("Up", .25)
    drive.tap("A", .25)
    drive.action("Down")
    drive.tap("A", .25)
    audio = re.findall(r"player-audio:id=(-?\d+)", read_log()[mark:])
    check(len(audio) == 2 and int(audio[-1]) >= 0, "Audio turns off and back on", str(audio))
    drive.action("Up", .25)
    drive.action("Down")
    drive.tap("A", .3)
    wait_log("playback-menu:Subtitles:", after=mark)
    drive.tap("A", .25)
    wait_log("player-subtitle:id=-1", after=mark)
    check("video-state:PLAYING" not in read_log()[mark:], "subtitle selection respects the paused state")
    if os.getenv("SCIOPTICON_RIG_REMOTE") == "1":
        import remote
        remote.exercise()
    mark = len(read_log())
    drive.tap("A")
    wait_log("video-state:PLAYING", 8, after=mark)
    check(True, "A resumes playback")
    drive.action("Right", .6)
    drive.action("Left", .6)
    positions = [int(p) for p in re.findall(r"player-seek:position_ms=(\d+)", read_log()[mark:])]
    check(len(positions) == 2 and positions[0] > 10000 and positions[1] < 7000,
          "D-pad seeks forward and back", str(positions))
    back_to_detail(movie)
    wait_screen(.45)
    shot("06a-detail-resume")
    resumed, start = select_player("Test Pattern")
    check(1000 <= start < 9000 and resumed != movie, "Back refreshes detail with the saved resume point", str(start))
    resumed_at = read_log().index("player-started:session=" + resumed)
    wait_log("hud-hidden", 8, after=resumed_at)
    if os.getenv("SCIOPTICON_RIG_REMOTE") == "1":
        check("remote:listening:" not in read_log()[resumed_at:], "Remote Control stays off when reopening video")
    check_video("06b-hidden")
    drive.tap("A")  # reveal HUD, without pausing
    wait_screen(.35)
    check("player-pause:" not in read_log()[mark:], "A reveals hidden controls without pausing")
    drive.tap("RB")
    wait_log("player-ended:session=" + resumed, 15)
    check_stopped(resumed)
    wait_screen(.35)
    shot("06c-finished")
    replay, start = select_player("Test Pattern")
    check(start == 0 and replay != resumed, "Replay starts a fresh session at zero")
    wait_screen(1.5)
    mark = len(read_log())
    drive.action("Up", .3)
    menu = wait_log("playback-menu:Playback:", after=mark)
    opts = int(re.search(r":qualities=(\d+)", menu[mark:].split("playback-menu:Playback:")[1])[1])
    check(opts > 1, "quality menu contains the server ladder")
    if opts > 1:
        drive.action("Down")
        drive.action("Down")
        drive.tap("A", .3)
        wait_log("playback-menu:Quality:", after=mark)
        shot("06d-quality")
        drive.action("Down")
        changed, position = select_player("Test Pattern")
        check(changed == replay and position > 0 and "delivery=SERVER_TRANSCODE_HLS" in read_log()[mark:],
              "quality replan keeps the session and position on transcoded HLS")
        check_video("06e-replanned")
    else:
        drive.tap("B")
    back_to_detail(replay)
    drive.tap("B")
    wait_log("back:Shell", 8)
    wait_screen(.65)

    # --- Top bar -> Search -> Test Show series -> episode playback -----------
    drive.action("Up")
    time.sleep(0.25)
    drive.action("Up")  # top bar at Home
    time.sleep(0.25)
    drive.action("Left")  # Search tab
    time.sleep(0.25)
    tab_mark = len(read_log())
    drive.action("Select")
    wait_log("[rig] tab:Search", 8, after=tab_mark)
    wait_screen(0.6)
    drive.tap("A")  # edit search query
    wait_screen(0.5)
    enter_text("show")
    try:
        wait_log("[rig] search-submitted", 8)
        wait_log("[rig] search-results:1:", 12)
        check(True, "Search returns Test Show")
    except TimeoutError as exc:
        check(False, "Search returns results", str(exc))
        shot("failure-search")
        return 1
    wait_screen(1.0)
    shot("07-search")
    drive.action("Up")
    for kind, count in (("Movies", 0), ("Series", 1), ("All", 1)):
        mark = len(read_log())
        drive.action("Right")
        wait_log("search-kind:" + kind, after=mark)
        wait_log(f"search-results:{count}:", after=mark)
    check(True, "Search narrows to available media types and back to all")
    mark = len(read_log())
    drive.action("Down")
    drive.action("Back")
    drive.action("Back")
    wait_log("search-cleared", after=mark)
    check("search-requests:" not in read_log(), "Search clears without looking up disabled requests")
    drive.tap("A", .5)
    enter_text("show")
    wait_log("search-results:1:", after=mark)
    wait_screen(.5)
    drive.tap("A")  # first result: Test Show
    try:
        wait_log("[rig] detail-loaded:type=series:title=Test Show", 12)
        wait_log("[rig] seasons-loaded:count=8", 12)
        wait_log("[rig] episodes-loaded:season=1:count=25", 12)
        check(True, "series detail loads seasons and episodes")
    except TimeoutError as exc:
        check(False, "series detail loads seasons and episodes", str(exc))
        shot("failure-series-detail")
        return 1
    wait_screen(0.8)
    detail_series_shot = shot("08-detail-series")
    check(image_mean(detail_series_shot) > 0.01, "series detail is rendered")

    # Pick a non-default episode. Check new session IDs: a previous movie's
    # log entries or a previous journal tombstone cannot satisfy this test.
    for action in ("Down", "Down", "Right", "Right", "Right"):
        drive.action(action)
    wait_log("episode-focus:season=1:episode=4")
    wait_screen(.15)
    shot("08a-episode-focus")
    episode, start = select_player("Test Show", "S01E04")
    # Repeat runs share server progress. Keep the fixture away from its
    # final seconds while exercising the manual Up Next controls.
    if start >= 6000:
        drive.tap("LB")
    wait_log("next-ready:season=1:episode=5")
    check_video("09-player-episode")
    drive.action("Down", .4)
    shot("09a-up-next")
    after = len(read_log())
    drive.tap("B", .2)
    check("back:Detail" not in read_log()[after:], "B dismisses Up Next without exiting playback")
    drive.action("Down", .25)
    drive.action("Up", .25)
    mark = len(read_log())
    drive.tap("START", .3)
    wait_log("playback-menu:Playback:", after=mark)
    check(True, "Up from Up Next returns to the same player with its controls active")
    wait_log("video-state:PAUSED", after=mark)
    drive.tap("B", .3)
    wait_log("video-state:PLAYING", after=mark)
    check(True, "Start pauses the video for options and Back resumes it")
    drive.tap("Y", .3)
    successor, start = select_player("Test Show", "S01E05")
    check_stopped(episode)
    check(successor != episode and start == 0, "Play next replaces the active episode")
    check_video("09b-next-episode")
    drive.tap("RB")
    wait_log(f"player-ended:session={successor}", 16)
    check_stopped(successor)
    wait_screen(.4)
    shot("09c-episode-ended")
    after = len(read_log())
    drive.tap("B")
    wait_log("episode-focus:season=1:episode=6:", after=after)
    check(True, "Closing a finished episode selects its successor without starting playback")
    wait_screen(.4)
    shot("09d-restored-episode")

    drive.action("Up")
    drive.action("Right")
    wait_log("episodes-loaded:season=2:count=1")
    drive.action("Down")
    single, start = select_player("Test Show", "S02E01")
    if start >= 6000:
        drive.tap("LB")
    wait_log("next-ready:season=3:episode=1")
    mark = len(read_log())
    drive.action("Up", .3)
    menu = wait_log("playback-menu:Playback:", after=mark)
    count = int(re.search(r"playback-menu:Playback:items=(\d+)", menu[mark:])[1])
    for _ in range(count - 2):
        drive.action("Down")
    drive.tap("A", .25)
    wait_log("autoplay:true", after=mark)
    drive.tap("B", .35)
    drive.tap("RB")
    wait_log(f"player-ended:session={single}", 16)
    wait_screen(.35)
    shot("09e-countdown")
    rollover, _ = wait_player(mark, "Test Show", "S03E01")
    check(True, "automatic advance starts the next season after a countdown")
    check_stopped(single)
    check_video("09e-next-season")
    wait_screen(1.2)  # Leave a resume point on Continue Watching for the restart check.
    after = back_to_detail(rollover)
    wait_log("episode-focus:season=3:episode=1", after=after)
    check(True, "Up Next crosses seasons and Back restores the new season")
    wait_screen(.45)
    shot("09f-restored-season")
    drive.tap("B")
    wait_log("back:Shell", 8, after=after)
    wait_screen(.6)

    # --- Start menu -> Settings ----------------------------------------------
    drive.tap("START")
    wait_screen(0.5)
    shot("10-profile-menu")
    drive.action("Down")
    time.sleep(0.25)
    drive.action("Select")
    wait_log("[rig] navigate:Settings", 8)
    wait_screen(0.7)
    settings_shot = shot("11-settings")
    check(image_mean(settings_shot) > 0.01, "Settings screen is rendered")
    drive.action("Down")
    drive.action("Down")
    drive.tap("A", .35)
    wait_log("notifications:count=")
    check(bool(re.search(r"notifications:count=\d+:unread=\d+:ok=true", read_log())),
          "Notifications load for the current profile")
    drive.tap("B", .35)
    wait_log("back:Settings")
    after = len(read_log())
    drive.tap("B")
    wait_log("[rig] back:Shell", 8, after=after)
    wait_screen(0.6)

    snapshot = (DATA / "state.enc").read_bytes()
    check(snapshot.startswith(b"SILO1") and b"access_token" not in snapshot and
          SCIOPTICON_URL.encode() not in snapshot and not (DATA / "state.properties").exists(),
          "preferences and credentials are encrypted")
    for filename in ("state.enc", "playback-journal.json"):
        check((DATA / filename).stat().st_mode & 0o077 == 0, filename + " is private to the user")

    local_key = DATA / "state.key"
    if os.environ.get("RIG_GAMESCOPE"):
        check(local_key.stat().st_mode & 0o777 == 0o600 and local_key.stat().st_size == 32,
              "without Secret Service the session key is private to the user")
    else:
        check(not local_key.exists(), "an unlocked desktop keyring needs no key file")

    # --- Persistence across restart ------------------------------------------
    first_log = APP_LOG.read_text(errors="replace") if APP_LOG.exists() else ""
    try:
        (LOGS / "app-first-run.log").write_text(first_log)
    except OSError:
        pass
    stop_app()
    time.sleep(0.8)
    if not os.environ.get("RIG_GAMESCOPE"):
        protected = (DATA / "state.enc").read_bytes()
        start_app(None, DBUS_SESSION_BUS_ADDRESS=NO_BUS)
        wait_log("server-setup:ready")
        wait_log("Using a temporary session")
        stop_app()
        check((DATA / "state.enc").read_bytes() == protected and not local_key.exists(),
              "a missing keyring leaves the saved session intact")
    start_app(None)  # no server-url env: must restore from saved session
    try:
        wait_log("[rig] shell:entered:Home", 15)
        wait_log("home-loaded:", 15)
        check(True, "saved session restores directly to Home")
    except TimeoutError as exc:
        check(False, "saved session restores directly to Home", str(exc))
        shot("failure-restore")
    wait_screen(0.8)
    restored = shot("12-restored-home")
    check(image_mean(restored) > 0.015, "restored Home is rendered", f"mean={image_mean(restored):.4f}")

    check_continue_watching()

    # Home has two movies on the Recently Added Movies row.
    if "home-loaded:rows=2:" not in read_log():
        drive.action("Down")
    drive.action("Right")
    drive.action("Right")
    drive.tap("A", .35)
    wait_log("shelf-loaded:Recently Added Movies:count=2")
    check(True, "Explore all opens the full Home row")
    shot("12a-explore")
    drive.tap("B", .5)
    drive.action("Up")

    # Reverse the left stick without a neutral event. A stuck previous
    # direction would swallow the second Right, leaving Home selected.
    drive.action("Up")
    for x in (0.85, -0.85, 0.85, 0):
        drive.axis("x", x)
        wait_screen(.10)
    drive.tap("A")
    wait_log("library-loaded:Movies:count=2")
    check(True, "left stick reversals reach Movies")
    drive.tap("Y", .5)
    wait_log("library-options:sections=")
    drive.action("Right")
    offset = len(read_log())
    drive.tap("B", .4)
    wait_log("library-loaded:Movies:count=2:sort=Title", after=offset)
    check(True, "Back applies changed movie filters")
    index = wait_log("library-initials:Movies:", after=offset)
    if "library-initials:Movies:available=true" in index[offset:]:
        drive.action("Up")
        for _ in range(7):  # Wrap from All to T.
            drive.action("Left")
        drive.tap("X", .35)
        wait_log("library-jump:T:position=1", after=offset)
        drive.tap("A", .5)
        wait_log("detail-loaded:type=movie:title=Test Pattern", after=offset)
        drive.tap("B", .4)
        check(True, "Jump to T opens the second title in the full library")
    drive.tap("Y", .5)
    wait_log("library-options:sections=", after=offset)
    drive.action("Right")  # Title Z–A
    for _ in range(3):
        drive.action("Down")
    drive.tap("A", .4)
    wait_log("library-loaded:Movies:count=2:sort=ReverseTitle")
    offset = len(read_log())
    drive.action("Up")
    drive.action("Right")  # #, the non-letter bucket
    drive.tap("A", .35)
    wait_log("library-loaded:Movies:count=0:sort=ReverseTitle:prefix=#", after=offset)
    drive.action("Up")
    drive.action("Left")
    drive.tap("A", .4)
    wait_log("library-loaded:Movies:count=2:sort=ReverseTitle:prefix=all", after=offset)
    check(True, "Alphabet filter and restore all titles from an empty group")
    offset = len(read_log())
    drive.tap("A", .5)
    wait_log("detail-loaded:type=movie:title=Test Pattern", after=offset)
    check(True, "Library sorting changes the first movie")
    drive.tap("B", .45)
    drive.tap("Y", .55)
    # Skip the library controls, shuffle and Continue Watching.
    for _ in range(8):
        drive.action("Down")
    wait_screen(.4)
    shot("12b-library-sections")
    offset = len(read_log())
    drive.tap("A", .4)
    wait_log("shelf-loaded:Recently Added Movies:count=2", after=offset)
    check(True, "Library section opens on the selected row")
    drive.tap("B", .4)
    drive.tap("B", .55)
    drive.action("Up")  # alphabet
    drive.action("Up")
    drive.action("Right")
    drive.tap("A")
    wait_log("library-loaded:Shows:count=1")
    check(True, "D-pad reaches Shows")
    wait_screen(.35)
    shot("13-shows")

    # Add only missing entries and restore the fixture's original memberships.
    def show_actions() -> tuple[int, bool, bool]:
        offset = len(read_log())
        drive.tap("A", .35)
        text = wait_log("detail-actions:", after=offset)
        match = re.search(r"detail-actions:play=(\d+):watchlist=(\w+):favorite=(\w+)", text[offset:])
        return int(match[1]), match[2] == "true", match[3] == "true"

    def update_lists(play_buttons: int, watchlist: bool, favorite: bool, target: bool) -> None:
        for _ in range(play_buttons):
            drive.action("Right")
        for kind, change in (("WATCHLIST", watchlist), ("FAVORITE", favorite)):
            if change:
                offset = len(read_log())
                drive.tap("A", .25)
                wait_log(f"membership:{kind}:{str(target).lower()}", after=offset)
            if kind == "WATCHLIST":
                drive.action("Right")
        wait_screen(.35)

    def open_rating(play_buttons: int) -> int:
        for _ in range(play_buttons + 2):
            drive.action("Right")
        offset = len(read_log())
        drive.tap("A", .35)
        text = wait_log("rating-open:", after=offset)
        return int(re.search(r"rating-open:(\d+)", text[offset:])[1])

    def save_rating(before: int, after: int) -> None:
        offset = len(read_log())
        if after:
            for _ in range(abs(before - after)):
                drive.action("Right" if before < after else "Left")
            shot("13-rating")
        drive.tap("A" if after else "X", .35)
        wait_log(f"rating-saved:{after}", after=offset)
        drive.tap("B", .5)

    original = open_rating(show_actions()[0])
    target = 7 if original != 7 else 10
    save_rating(original, target)
    count = show_actions()[0]
    shot("13-rating-reopened")
    restored = open_rating(count)
    check(restored == target, "personal rating survives reopening the series")
    save_rating(restored, original)
    count, watchlist, favorite = show_actions()
    update_lists(count, not watchlist, not favorite, True)
    shot("14-saved")
    drive.tap("B", .5)
    drive.action("Up")
    drive.action("Right")
    drive.tap("A", .35)
    wait_log("library-loaded:Watchlist:count=")
    check("library-loaded:Watchlist:count=0" not in read_log(), "For You shows the watchlist")
    drive.action("Right", .45)
    wait_log("library-loaded:Favorites:count=")
    check("library-loaded:Favorites:count=0" not in read_log(), "For You shows favorites")
    shot("15-favorites")

    offset = len(read_log())
    drive.action("Right", .45)
    history = wait_log("library-loaded:History:count=", after=offset)
    check("library-loaded:History:count=0" not in history[offset:], "History shows this profile's watched titles")
    drive.action("Down", .45)
    shot("15a-history")
    drive.action("Up")
    drive.action("Right", .45)
    feed = wait_log("discover:rows=", after=offset)
    check(":ok=true" in feed[offset:], "Discover loads the profile's recommendation feed")
    shot("15b-discover")

    drive.action("Up")
    drive.action("Right")
    drive.tap("A", .35)
    text = wait_log(":following:ok=true")
    first_week = re.search(r"calendar:([\d-]+):following:ok=true", text)[1]
    next_week = date.fromisoformat(first_week) + timedelta(days=7)
    for _ in range(7):
        drive.action("Right", .25)
    text = wait_log(f"calendar:{next_week}:following:ok=true", after=len(text))
    check(True, "Calendar loads the next week")
    drive.tap("X", .5)
    wait_log(f"calendar:{first_week}:following:ok=true", after=len(text))
    drive.action("Up")
    drive.action("Right", .45)
    wait_log(":trending:ok=true")
    check(True, "X returns to today and the calendar filter changes")
    shot("16-calendar")
    drive.action("Up")
    drive.action("Left")
    drive.action("Left")
    drive.tap("A", .5)
    count, saved, starred = show_actions()
    check(saved and starred, "detail reflects saved lists on the server")
    update_lists(count, not watchlist, not favorite, False)
    drive.tap("B", .5)

    offset = len(read_log())
    drive.tap("START", .25)
    drive.tap("A")
    wait_log("manage-profiles:count=1", after=offset)
    wait_screen(.4)
    shot("17-add-profile")
    drive.tap("B")
    wait_log("back:Shell", after=offset)
    check(True, "canceling Add profile returns to the current viewer without signing out")
    wait_screen(.35)
    offset = len(read_log())
    drive.tap("START", .25)
    drive.action("Down")
    drive.action("Down")
    drive.tap("A", .35)
    history = wait_log("library-loaded:History:count=", after=offset)
    check("library-loaded:History:count=0" not in history[offset:], "Profile menu opens viewing history directly")
    drive.tap("START", .25)
    for _ in range(10):  # Exit stays last with optional Watch Party and update entries.
        drive.action("Down")
    drive.tap("A")
    check_exited("Exit Sciopticon closes the app from the controller")
    stop_app()

    second_log = APP_LOG.read_text(errors="replace") if APP_LOG.exists() else ""
    failures = ("Exception in thread", "player-failed:", "RenderException", "JNA: Callback")
    check(not any(f in first_log + second_log for f in failures), "no app, playback or renderer failures")

    return report()


if __name__ == "__main__":
    STATE.mkdir(parents=True, exist_ok=True)
    # Gaming Mode can lack a Secret Service. Exercise that path on both launches.
    with (nullcontext(NO_BUS) if os.environ.get("RIG_GAMESCOPE") else private_keyring()) as address:
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = address
        try:
            result = main()
        except Exception:
            if (LOGS / "app.pid").exists():
                shot("failure")
            raise
        finally:
            stop_app()
    sys.exit(result)
