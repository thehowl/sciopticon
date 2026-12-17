#!/usr/bin/env python3
"""Virtual Xbox-style gamepad for the Silo test rig.

Creates a uinput gamepad that Chrome's Gamepad API can see, and exposes a
small HTTP control API on 127.0.0.1:8766.

Run:
    /tmp/opencode/pad-venv/bin/python rig/gamepad.py

Examples:
    curl -s localhost:8766/press -d '{"button":"A","value":1}'
    curl -s localhost:8766/axis  -d '{"axis":"x","value":0.5}'
    curl -s localhost:8766/reset -X POST
    curl -s localhost:8766/state
"""

from __future__ import annotations

import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from evdev import AbsInfo, UInput, ecodes as e

PORT = 8766

# Button names used by the control API -> Linux key codes.
BUTTONS = {
    "A": e.BTN_SOUTH,
    "B": e.BTN_EAST,
    "X": e.BTN_NORTH,
    "Y": e.BTN_WEST,
    "LB": e.BTN_TL,
    "RB": e.BTN_TR,
    "LT": e.BTN_TL2,
    "RT": e.BTN_TR2,
    "BACK": e.BTN_SELECT,
    "START": e.BTN_START,
    "GUIDE": e.BTN_MODE,
    "L3": e.BTN_THUMBL,
    "R3": e.BTN_THUMBR,
}

# Stick axes, in -1.0..1.0 units.
STICKS = {
    "x": e.ABS_X,
    "y": e.ABS_Y,
    "rx": e.ABS_RX,
    "ry": e.ABS_RY,
}

# Trigger axes, in 0.0..1.0 units.
TRIGGERS = {
    "lt": e.ABS_Z,
    "rt": e.ABS_RZ,
}

# D-pad directions -> Linux key codes. Chrome exposes these as the
# standard-mapping buttons 12..15; hat axes alone are not enough.
DPAD = {
    "up": e.BTN_DPAD_UP,
    "down": e.BTN_DPAD_DOWN,
    "left": e.BTN_DPAD_LEFT,
    "right": e.BTN_DPAD_RIGHT,
}

STICK_MIN = -32768
STICK_MAX = 32767
TRIGGER_MAX = 1023

abs_info = {
    e.ABS_X: AbsInfo(0, STICK_MIN, STICK_MAX, 16, 128, 0),
    e.ABS_Y: AbsInfo(0, STICK_MIN, STICK_MAX, 16, 128, 0),
    e.ABS_RX: AbsInfo(0, STICK_MIN, STICK_MAX, 16, 128, 0),
    e.ABS_RY: AbsInfo(0, STICK_MIN, STICK_MAX, 16, 128, 0),
    e.ABS_Z: AbsInfo(0, 0, TRIGGER_MAX, 0, 0, 0),
    e.ABS_RZ: AbsInfo(0, 0, TRIGGER_MAX, 0, 0, 0),
    e.ABS_HAT0X: AbsInfo(0, -1, 1, 0, 0, 0),
    e.ABS_HAT0Y: AbsInfo(0, -1, 1, 0, 0, 0),
}

capabilities = {
    e.EV_KEY: list(BUTTONS.values()) + list(DPAD.values()),
    e.EV_ABS: list(abs_info.items()),
}

ui = UInput(
    capabilities,
    name="Microsoft X-Box 360 pad",
    vendor=0x045E,
    product=0x028E,
    version=0x0114,
    bustype=e.BUS_USB,
)

lock = threading.Lock()
pressed: dict[str, int] = {}
stick_values = {name: 0 for name in STICKS}
trigger_values = {name: 0 for name in TRIGGERS}
hat = [0, 0]  # x, y


def emit_syn() -> None:
    ui.write(e.EV_SYN, e.SYN_REPORT, 0)
    ui.syn()


def set_button(name: str, value: int) -> None:
    code = BUTTONS[name]
    value = 1 if value else 0
    if pressed.get(name, 0) == value:
        return
    pressed[name] = value
    ui.write(e.EV_KEY, code, value)
    axis = e.ABS_HAT0X if name in ("left", "right") else e.ABS_HAT0Y
    ui.write(e.EV_ABS, axis, hat[0] if name in ("left", "right") else hat[1])
    emit_syn()


def set_dpad(name: str, value: int) -> None:
    code = DPAD[name]
    value = 1 if value else 0
    # Keep the hat state for the /state readout, but send the D-pad as keys.
    if name in ("up", "down"):
        hat[1] = -1 if value and name == "up" else 1 if value else 0
    else:
        hat[0] = -1 if value and name == "left" else 1 if value else 0
    ui.write(e.EV_KEY, code, value)
    axis = e.ABS_HAT0X if name in ("left", "right") else e.ABS_HAT0Y
    value_index = 0 if name in ("left", "right") else 1
    ui.write(e.EV_ABS, axis, hat[value_index])
    emit_syn()


def set_axis(name: str, value: float) -> None:
    if name in STICKS:
        code = STICKS[name]
        raw = int(max(-1.0, min(1.0, value)) * (STICK_MAX if value >= 0 else -STICK_MIN))
        stick_values[name] = raw
        ui.write(e.EV_ABS, code, raw)
        emit_syn()
    elif name in TRIGGERS:
        code = TRIGGERS[name]
        raw = int(max(0.0, min(1.0, value)) * TRIGGER_MAX)
        trigger_values[name] = raw
        ui.write(e.EV_ABS, code, raw)
        emit_syn()
    elif name in ("hat_x", "hat_y"):
        index = 0 if name == "hat_x" else 1
        hat[index] = -1 if value < 0 else 1 if value > 0 else 0
        ui.write(e.EV_ABS, e.ABS_HAT0X if index == 0 else e.ABS_HAT0Y, hat[index])
        emit_syn()
    else:
        raise ValueError(f"unknown axis: {name}")


def reset() -> None:
    for name in list(pressed):
        set_button(name, 0)
    for name in STICKS:
        set_axis(name, 0)
    for name in TRIGGERS:
        set_axis(name, 0)
    set_axis("hat_x", 0)
    set_axis("hat_y", 0)


def state() -> dict:
    return {
        "name": ui.name,
        "path": ui.device.path if ui.device else None,
        "buttons": dict(pressed),
        "sticks": dict(stick_values),
        "triggers": dict(trigger_values),
        "hat": {"x": hat[0], "y": hat[1]},
    }


class Handler(BaseHTTPRequestHandler):
    def _send(self, code: int, payload: dict) -> None:
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _body(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0:
            return {}
        return json.loads(self.rfile.read(length) or b"{}")

    def do_GET(self) -> None:
        if self.path == "/health":
            self._send(200, {"ok": True, "gamepad": state()})
        elif self.path == "/state":
            self._send(200, state())
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self) -> None:
        try:
            body = self._body()
            with lock:
                if self.path == "/press":
                    name = str(body.get("button", "")).upper()
                    value = int(body.get("value", 1))
                    if name.lower() in DPAD:
                        set_dpad(name.lower(), value)
                    elif name in BUTTONS:
                        set_button(name, value)
                    else:
                        raise ValueError(f"unknown button: {name}")
                elif self.path == "/axis":
                    set_axis(str(body.get("axis", "")), float(body.get("value", 0)))
                elif self.path == "/reset":
                    reset()
                else:
                    self._send(404, {"error": "not found"})
                    return
            self._send(200, state())
        except Exception as exc:  # noqa: BLE001 - report any control error to the caller
            self._send(400, {"error": str(exc)})

    def log_message(self, fmt: str, *args) -> None:
        # Keep the daemon quiet in test logs.
        pass


if __name__ == "__main__":
    print(f"virtual gamepad ready: {ui.device.path if ui.device else 'created'}", flush=True)
    print(f"control API: http://127.0.0.1:{PORT}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
