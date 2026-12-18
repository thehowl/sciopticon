#!/usr/bin/env python3
"""Exercise the actual release tarball, installer and Steam artwork without a desktop."""
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "linuxTvApp/build/distributions"
VERSION = (ROOT / "VERSION").read_text().strip()
INSTALL = ROOT / "scripts/install-sciopticon.sh"


def check_update_exit(root, env):
    # Simulate the app switching current and exiting successfully. Neither
    # stand-in runs the real app or connects to a Steam session.
    current = root / "current"
    old = current.resolve()
    new = root / "versions/next"
    new.mkdir()
    for folder in (old, new):
        (folder / "sciopticon").write_text("""#!/bin/bash
set -eu
cd "$SCIOPTICON_INSTALL_ROOT"
readlink current >> launches
ln -sfn versions/next current
""")
        (folder / "sciopticon").chmod(0o755)
    launcher = new / "run-sciopticon.sh"
    launcher.write_bytes((old / "run-sciopticon.sh").read_bytes())
    launcher.chmod(0o755)
    launches = root / "launches"
    for key in ("SCIOPTICON_INSTALL_ROOT", "GAMESCOPE_WAYLAND_DISPLAY", "XDG_CURRENT_DESKTOP"):
        env.pop(key, None)
    for desktop, display, restart in (("KDE", "", True), ("gamescope", "", False), ("", "gamescope-0", False)):
        current.unlink()
        current.symlink_to(f"versions/{VERSION}")
        launches.unlink(missing_ok=True)
        session = dict(env, SteamGameId="123", XDG_CURRENT_DESKTOP=desktop, GAMESCOPE_WAYLAND_DISPLAY=display)
        subprocess.run([root / "run-sciopticon.sh"], env=session, check=True, timeout=5)
        assert current.resolve() == new
        expected = [f"versions/{VERSION}"] + (["versions/next"] if restart else [])
        assert launches.read_text().splitlines() == expected, (desktop, display, launches.read_text())
        if not restart:
            subprocess.run([root / "run-sciopticon.sh"], env=session, check=True, timeout=5)
            assert launches.read_text().splitlines() == expected + ["versions/next"]
    print("PASS updates exit under Gamescope, reopen manually, and restart on desktop Steam")


def exercise(home):
    tools = home / "bin"
    tools.mkdir()
    root = home / "apps/sciopticon"
    current = root / "current"
    config = home / ".local/share/Steam/userdata/456/config"
    config.mkdir(parents=True)
    env = dict(os.environ, HOME=str(home), PATH=f"{tools}:{os.environ['PATH']}", DIST=str(DIST),
               SCIOPTICON_INSTALL_ROOT=str(root), XDG_DATA_HOME=str(home / ".local/share"))
    env.pop("SCIOPTICON_VERSION", None)
    env.pop("WAYLAND_DISPLAY", None)
    env.pop("DBUS_SESSION_BUS_ADDRESS", None)
    env["DISPLAY"] = ":sciopticon-test"
    (home / "release").write_text(json.dumps({"tag_name": "v" + VERSION}))
    (home / "latest.json").write_bytes((DIST / "latest.json").read_bytes())
    # No real network, Steam library or user configuration is touched.
    (tools / "curl").write_text("""#!/bin/bash
set -eu
while [[ $1 != https:* ]]; do shift; done
case "$1" in
  */releases/latest) cat "$HOME/release" ;;
  */latest.json) cp "$HOME/latest.json" "$3" ;;
  *.tar.gz) cp "$DIST/${1##*/}" "$3" ;;
  *) exit 1 ;;
esac
""")
    (tools / "notify-send").write_text("""#!/bin/bash
echo "$*" >> "$HOME/notifications"
""")
    (tools / "steamos-add-to-steam").write_text("""#!/bin/bash
set -eu
test -f "$1"
echo added >> "$HOME/added"
cp "$HOME/fixture.vdf" "$HOME/.local/share/Steam/userdata/456/config/shortcuts.vdf"
""")
    for tool in tools.iterdir():
        tool.chmod(0o755)
    appid = 3288844123
    (home / "fixture.vdf").write_bytes(
        b"\0shortcuts\0\0000\0\2appid\0" + struct.pack("<I", appid)
        + b"\1AppName\0Sciopticon for Silo\0\1Exe\0sciopticon.desktop\0\10\10\10"
    )

    def run(*args, fail=False):
        result = subprocess.run([INSTALL, *args], env=env, text=True, capture_output=True)
        assert bool(result.returncode) == fail, result.stdout + result.stderr
        return result.stdout.strip()

    assert run("--check") == VERSION
    previous = root / "versions/0.3.5"
    previous.mkdir(parents=True)
    current.symlink_to(previous.relative_to(root))
    manifest = json.loads((home / "latest.json").read_text())
    (home / "latest.json").write_text(json.dumps(dict(manifest, sha256="0" * 64)))
    run("--update", VERSION, fail=True)
    assert current.resolve() == previous and not list(previous.parent.glob(".incoming-*"))
    (home / "latest.json").write_text(json.dumps(manifest))
    run("--update", VERSION)
    assert os.readlink(current) == f"versions/{VERSION}" and previous.is_dir()
    assert os.access(current / "run-sciopticon.sh", os.X_OK)
    assert os.access(current / "resources/install-sciopticon.sh", os.X_OK)
    assert os.access(current / "bin/sciopticon", os.X_OK)
    assert os.access(current / "resources/player/mpv", os.X_OK)
    print("PASS checksum rollback, atomic native upgrade, bundled player and updater")
    assert not (home / "added").exists() and not (home / "notifications").exists()
    run()
    assert (home / "added").read_text().splitlines() == ["added"]
    assert "installed" in (home / "notifications").read_text().lower()
    desktop = (home / ".local/share/applications/sciopticon.desktop").read_text()
    assert f'Exec="{root}/run-sciopticon.sh"' in desktop
    assert f"Icon={current}/assets/icon.png" in desktop
    assert os.access(root / "run-sciopticon.sh", os.X_OK)
    for name, suffix in (("hero", "_hero"), ("logo", "_logo"), ("portrait", "p"),
                         ("capsule", ""), ("capsule", "_header"), ("icon", "_icon")):
        path = config / f"grid/{appid}{suffix}.png"
        assert path.read_bytes() == (ROOT / f"linuxTvApp/assets/{name}.png").read_bytes()
        path.unlink()
    print("PASS desktop shortcut and all six Steam artwork files")
    run()
    assert len(list((config / "grid").glob("*.png"))) == 6
    assert (config / "shortcuts.vdf").read_bytes() == (home / "fixture.vdf").read_bytes()
    print("PASS existing Steam shortcut artwork repair without modifying shortcuts.vdf")
    assert (home / "added").read_text().splitlines() == ["added"]
    run("--steam")
    assert (home / "added").read_text().splitlines() == ["added"]
    print("PASS both default and legacy invocations avoid duplicate shortcuts")

    (config / "shortcuts.vdf").write_bytes(b"truncated")
    run()
    assert (home / "added").read_text().splitlines() == ["added"]
    assert (config / "shortcuts.vdf").read_bytes() == b"truncated"
    print("PASS unreadable shortcut data does not trigger a second Steam registration")
    (config / "shortcuts.vdf").unlink()
    run("--no-steam")
    assert not (config / "shortcuts.vdf").exists()
    run("--steam")
    assert (home / "added").read_text().splitlines() == ["added", "added"]
    print("PASS desktop-only opt-out and explicit --steam remain available")
    check_update_exit(root, env)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="sciopticon test ") as temp:
        exercise(Path(temp))
