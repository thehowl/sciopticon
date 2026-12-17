import fs from "node:fs";
import path from "node:path";

const INPUT_CLASS = "/sys/class/input";
const EVENT_SIZE = 24;
const BUTTON_COUNT = 17;
const AXIS_COUNT = 4;

// Linux input-event-codes.h buttons exposed by standard controllers and the
// Steam Input virtual Xbox pad, mapped to the W3C Standard Gamepad layout.
const BUTTON_CODES = new Map([
  [0x130, 0], // BTN_SOUTH / A
  [0x131, 1], // BTN_EAST / B
  [0x134, 2], // BTN_WEST / X
  [0x133, 3], // BTN_NORTH / Y
  [0x136, 4], // BTN_TL / LB
  [0x137, 5], // BTN_TR / RB
  [0x138, 6], // BTN_TL2 / LT
  [0x139, 7], // BTN_TR2 / RT
  [0x13a, 8], // BTN_SELECT / Back
  [0x13b, 9], // BTN_START / Start
  [0x13d, 10], // BTN_THUMBL / L3
  [0x13e, 11], // BTN_THUMBR / R3
  [0x220, 12], // BTN_DPAD_UP
  [0x221, 13], // BTN_DPAD_DOWN
  [0x222, 14], // BTN_DPAD_LEFT
  [0x223, 15], // BTN_DPAD_RIGHT
]);

// ABS_X, ABS_Y, ABS_RX, ABS_RY -> Gamepad axes 0..3.
const AXIS_CODES = new Map([
  [0, 0],
  [1, 1],
  [3, 2],
  [4, 3],
]);
const ABS_HAT0X = 0x10;
const ABS_HAT0Y = 0x11;

function bitmapHas(text, code) {
  const words = String(text ?? "").trim().split(/\s+/).filter(Boolean);
  const word = words[words.length - 1 - Math.floor(code / 64)];
  if (!word) return false;
  try {
    return ((BigInt(`0x${word}`) >> BigInt(code % 64)) & 1n) === 1n;
  } catch {
    return false;
  }
}

function readText(file) {
  try {
    return fs.readFileSync(file, "utf8").trim();
  } catch {
    return "";
  }
}

function scanGamepadDevices() {
  let entries;
  try {
    entries = fs.readdirSync(INPUT_CLASS);
  } catch {
    return [];
  }
  const candidates = [];
  for (const entry of entries) {
    if (!/^event\d+$/.test(entry)) continue;
    const deviceDir = path.join(INPUT_CLASS, entry, "device");
    const keyText = readText(path.join(deviceDir, "capabilities", "key"));
    const hasGamepad =
      bitmapHas(keyText, 0x130) || bitmapHas(keyText, 0x13b) || bitmapHas(keyText, 0x120);
    if (!hasGamepad) continue;
    const absText = readText(path.join(deviceDir, "capabilities", "abs"));
    if (!bitmapHas(absText, 0) && !bitmapHas(absText, 3)) continue;
    const name = readText(path.join(deviceDir, "name")) || entry;
    const vendor = readText(path.join(deviceDir, "id", "vendor"));
    const product = readText(path.join(deviceDir, "id", "product"));
    candidates.push({
      path: `/dev/input/${entry}`,
      name,
      vendor,
      product,
    });
  }
  // When Steam Input virtualizes controllers, raw hardware nodes can emit the
  // same presses too. Prefer Steam's virtual pads, like Chromium's own filter.
  const steam = candidates.filter(
    (device) =>
      device.vendor.toLowerCase() === "28de" || /steam|valve/i.test(device.name),
  );
  return steam.length > 0 ? steam : candidates;
}

function openDevice(info) {
  let fd;
  try {
    fd = fs.openSync(
      info.path,
      fs.constants.O_RDONLY | (fs.constants.O_NONBLOCK ?? 0),
    );
  } catch {
    return null;
  }
  return {
    ...info,
    fd,
    buttons: new Array(BUTTON_COUNT).fill(false),
    axes: new Array(AXIS_COUNT).fill(0),
  };
}

function setButton(device, index, pressed) {
  if (device.buttons[index] === pressed) return false;
  device.buttons[index] = pressed;
  return true;
}

function applyEvent(device, type, code, value) {
  if (type === 1) {
    const index = BUTTON_CODES.get(code);
    return index === undefined ? false : setButton(device, index, value !== 0);
  }
  if (type !== 3) return false;
  if (AXIS_CODES.has(code)) {
    let normalized = Math.max(-1, Math.min(1, value / 32767));
    if (Math.abs(normalized) < 0.001) normalized = 0;
    const index = AXIS_CODES.get(code);
    if (Math.abs(device.axes[index] - normalized) < 0.0001) return false;
    device.axes[index] = normalized;
    return true;
  }
  if (code === ABS_HAT0X) {
    const left = setButton(device, 14, value < 0);
    const right = setButton(device, 15, value > 0);
    return left || right;
  }
  if (code === ABS_HAT0Y) {
    const up = setButton(device, 12, value < 0);
    const down = setButton(device, 13, value > 0);
    return up || down;
  }
  return false;
}

function emptyState() {
  return {
    connected: false,
    id: "",
    timestamp: 0,
    buttons: new Array(BUTTON_COUNT).fill(false),
    axes: new Array(AXIS_COUNT).fill(0),
  };
}

/**
 * Raw Linux evdev gamepad fallback. Chromium's Gamepad API can miss a
 * controller that was already connected when Electron restarted inside
 * gamescope; this reads the same standard controller events directly from the
 * kernel and broadcasts a W3C-shaped state to the renderers.
 */
export function createRawGamepadReader(onState) {
  if (process.platform !== "linux" || process.env.SCIOPTICON_RAW_GAMEPAD === "0") {
    const unavailable = emptyState();
    return {
      getState: () => ({ ...unavailable }),
      stop() {},
    };
  }

  const devices = new Map();
  const buffer = Buffer.alloc(EVENT_SIZE * 64);
  let current = emptyState();
  let lastSignature = "";
  let pollTimer = null;
  let rescanTimer = null;

  function publish(force = false) {
    const list = Array.from(devices.values());
    const buttons = new Array(BUTTON_COUNT).fill(false);
    const axes = new Array(AXIS_COUNT).fill(0);
    for (const device of list) {
      for (let index = 0; index < BUTTON_COUNT; index += 1) {
        if (device.buttons[index]) buttons[index] = true;
      }
      for (let index = 0; index < AXIS_COUNT; index += 1) {
        if (Math.abs(device.axes[index]) > Math.abs(axes[index])) {
          axes[index] = device.axes[index];
        }
      }
    }
    const next = {
      connected: list.length > 0,
      id: list.map((device) => `${device.name} (${device.vendor}:${device.product})`).join(" + "),
      timestamp: Date.now(),
      buttons,
      axes,
    };
    const signature = JSON.stringify([next.connected, next.id, next.buttons, next.axes]);
    if (!force && signature === lastSignature) return;
    lastSignature = signature;
    current = next;
    try {
      onState(current);
    } catch {
      // Renderer may be closing.
    }
  }

  function closeDevice(device) {
    try {
      fs.closeSync(device.fd);
    } catch {
      // Already closed.
    }
  }

  function syncDevices() {
    const wanted = scanGamepadDevices();
    const wantedPaths = new Set(wanted.map((device) => device.path));
    let changed = false;
    for (const [devicePath, device] of Array.from(devices.entries())) {
      if (!wantedPaths.has(devicePath)) {
        closeDevice(device);
        devices.delete(devicePath);
        changed = true;
      }
    }
    for (const info of wanted) {
      if (devices.has(info.path)) continue;
      const device = openDevice(info);
      if (!device) continue;
      devices.set(info.path, device);
      changed = true;
    }
    return changed;
  }

  function poll() {
    let changed = false;
    for (const [devicePath, device] of Array.from(devices.entries())) {
      try {
        while (true) {
          let bytes;
          try {
            bytes = fs.readSync(device.fd, buffer, 0, buffer.length, null);
          } catch (error) {
            if (error?.code === "EAGAIN" || error?.code === "EWOULDBLOCK") break;
            closeDevice(device);
            devices.delete(devicePath);
            changed = true;
            break;
          }
          if (!bytes) break;
          for (let offset = 0; offset + EVENT_SIZE <= bytes; offset += EVENT_SIZE) {
            const type = buffer.readUInt16LE(offset + 16);
            const code = buffer.readUInt16LE(offset + 18);
            const value = buffer.readInt32LE(offset + 20);
            if (applyEvent(device, type, code, value)) changed = true;
          }
          if (bytes < buffer.length) break;
        }
      } catch {
        // Skip malformed device data; the next event still continues.
      }
    }
    if (changed) publish();
  }

  syncDevices();
  publish(true);
  pollTimer = setInterval(poll, 16);
  rescanTimer = setInterval(() => {
    if (syncDevices()) publish();
  }, 1000);

  return {
    getState: () => ({ ...current, buttons: [...current.buttons], axes: [...current.axes] }),
    stop() {
      if (pollTimer) clearInterval(pollTimer);
      if (rescanTimer) clearInterval(rescanTimer);
      pollTimer = null;
      rescanTimer = null;
      for (const device of devices.values()) closeDevice(device);
      devices.clear();
    },
  };
}
