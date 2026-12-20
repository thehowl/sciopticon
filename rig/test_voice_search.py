#!/usr/bin/env python3
"""Exercise push-to-talk Search with synthetic audio and a local recognizer stub."""
import os
import tempfile
from pathlib import Path

import test_linux_tv as rig
from test_accounts import connect, fill
from test_device_login import actions
from test_linux_tv import drive, read_log, wait_log, wait_screen
from test_server_features import eventually, server
from test_titles import media, setup


def voice_tools(root):
    # Keep even a misconfigured capture process away from the session microphone.
    os.environ["PIPEWIRE_REMOTE"] = "sciopticon-test-no-devices"
    os.environ["PATH"] = str(root) + os.pathsep + os.environ["PATH"]
    os.environ["SCIOPTICON_VOICE_MODEL"] = str(root / "test model.bin")
    for tool, code in {
        "pw-record": """
assert '--raw' in sys.argv and sys.argv[-1] == '-'
if mode == 'unavailable':
    sys.exit(1)
if mode == 'stalled':
    time.sleep(20)
sample = {'silence': b'\\0\\0', 'quiet': b'\\x10\\0'}.get(mode, b'\\0\\x15')
while True:
    sys.stdout.buffer.write(sample * 1600)
    sys.stdout.buffer.flush()
    time.sleep(.1)
""",
        "whisper-cli": """
import wave
assert sys.argv[sys.argv.index('-m') + 1] == str(model)
assert sys.argv[sys.argv.index('-f') + 1] == '-'
with wave.open(sys.stdin.buffer) as wav:
    assert (wav.getframerate(), wav.getsampwidth(), wav.getnchannels()) == (16000, 2, 1)
    assert 0 < wav.getnframes() <= 16000 * 6
    assert any(wav.readframes(wav.getnframes()))
if mode == 'slow':
    time.sleep(20)
if mode == 'error':
    print('Film')
    sys.exit(1)
print({'empty': '[BLANK_AUDIO]', 'noise': '(blender whirring)'}.get(mode, '  Film.  '))
""",
    }.items():
        path = root / tool
        path.write_text("""#!/usr/bin/env python3
import os, sys, time
from pathlib import Path
model = Path(os.environ["SCIOPTICON_VOICE_MODEL"])
mode = model.read_text()
Path(__file__).with_suffix('.pid').write_text(str(os.getpid()))
""" + code)
        path.chmod(0o700)


def exercise(root, base):
    password, _, _, _ = setup(base)
    voice_tools(root)
    connect(base, root / "app")
    fill("owner", password)
    actions("Select")
    wait_log("authenticated")
    wait_screen(.65)
    actions("Select")
    wait_log("home-loaded:")
    wait_screen(.5)

    def shown(name):
        wait_screen(.35)
        return " ".join(rig.rendered_text(rig.shot(name), threshold="48%").split())

    drive.tap("LB", .5)
    wait_log("tab:Search")
    assert "voice" not in shown("no-model")
    drive.tap("RB", .5)
    model = Path(os.environ["SCIOPTICON_VOICE_MODEL"])
    model.write_text("ok")
    drive.tap("LB", .5)
    assert "voice" in shown("available")
    actions("Select")
    rig.enter_text("series")
    wait_log("search-results:1:")
    actions("Back")
    assert not list(root.glob("*.pid"))
    print("PASS voice requires a model and a tap still types without recording")

    def started(tool):
        path = root / (tool + ".pid")
        eventually(lambda: path.exists() and path.read_text().isdigit(), timeout=4)
        return Path("/proc") / path.read_text()

    for mode in ("cancel", "silence", "quiet", "unavailable", "empty", "noise", "error", "slow", "stalled", "ok"):
        for path in root.glob("*.pid"):
            path.unlink()
        model.write_text(mode)
        mark = len(read_log())
        drive.raw_press("A", 1)
        try:
            recording = started("pw-record")
            wait_screen(.4)
            if mode == "cancel":
                assert "listening" in shown("listening")
                actions("Back")
                eventually(lambda: not recording.exists(), timeout=2)
            if mode == "stalled":
                # The recorder must stop even if no bytes and no release arrive.
                eventually(lambda: not recording.exists(), timeout=7)
        finally:
            drive.raw_press("A", 0)
        eventually(lambda: not recording.exists(), timeout=2)
        if mode in ("cancel", "silence", "quiet", "unavailable", "stalled"):
            assert not (root / "whisper-cli.pid").exists()
        else:
            recognizing = started("whisper-cli")
            if mode == "slow":
                assert "recognizing" in shown("recognizing")
                actions("Back")
            eventually(lambda: not recognizing.exists(), timeout=3)
        if mode == "ok":
            break
        text = shown(mode)
        assert "series" in text and "search-submitted" not in read_log()[mark:], text
        if mode in ("empty", "silence", "quiet", "noise"):
            assert "speech" in text, text
        if mode in ("error", "unavailable", "stalled"):
            assert "unavailable" in text, text
        print(f"PASS {mode} preserves the typed query and stops the helper")
    wait_log("search-results:1:", after=mark)
    assert read_log()[mark:].count("search-submitted") == 1
    actions("Select")
    wait_log("detail-loaded:type=movie:title=Film", after=mark)
    print("PASS voice submits once and focus moves straight to the matching film")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    rig.STATE.mkdir(parents=True, exist_ok=True)
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = rig.NO_BUS
    with tempfile.TemporaryDirectory(dir=rig.STATE) as folder:
        root = Path(folder).resolve()
        media(root / "media")
        with server(root / "media") as origin:
            try:
                exercise(root, origin)
            finally:
                rig.stop_app()
