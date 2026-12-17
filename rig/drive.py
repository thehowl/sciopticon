#!/usr/bin/env python3
"""Virtual-controller driver for the Sciopticon rig."""
from __future__ import annotations

import json
import os
import sys
import time
import urllib.request

PAD_URL = os.environ.get("PAD_URL", "http://127.0.0.1:8766")
HOLD = float(os.environ.get("RIG_PRESS_HOLD", "0.055"))
GAP = float(os.environ.get("RIG_PRESS_GAP", "0.085"))
ACTION_GAP = float(os.environ.get("RIG_ACTION_GAP", "0.11"))


def _request(path: str, body: dict) -> dict:
    req = urllib.request.Request(
        PAD_URL + path,
        data=json.dumps(body).encode(),
        headers={"Content-Type": "application/json"},
    )
    return json.load(urllib.request.urlopen(req, timeout=5))


def raw_press(button: str, value: int) -> None:
    _request("/press", {"button": button, "value": value})


def tap(button: str, settle: float = 0.0, *, hold: float = HOLD) -> None:
    raw_press(button, 1)
    try:
        time.sleep(hold)
    finally:
        raw_press(button, 0)
    time.sleep(GAP + settle)


def axis(name: str, value: float) -> None:
    _request("/axis", {"axis": name, "value": value})


def reset_pad() -> None:
    _request("/reset", {})


def action(name: str, gap: float = ACTION_GAP) -> None:
    button = {
        "Up": "up",
        "Down": "down",
        "Left": "left",
        "Right": "right",
        "Select": "A",
        "Back": "B",
    }[name]
    raw_press(button, 1)
    time.sleep(HOLD)
    raw_press(button, 0)
    time.sleep(gap)


def main() -> None:
    args = sys.argv[1:]
    if not args:
        print("usage: drive.py actions Select,Right | tap A | state")
        return
    cmd = args[0]
    if cmd == "actions":
        for act in args[1].split(","):
            action(act.strip())
    elif cmd == "tap":
        tap(args[1])
    elif cmd == "state":
        print(_request("/state", {}))
    else:
        raise SystemExit("unknown command: " + cmd)


if __name__ == "__main__":
    main()
