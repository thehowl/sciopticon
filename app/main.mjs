import { app, BrowserWindow, ipcMain, Menu, screen, shell } from "electron";
import { dropSteamInputMethod } from "./input-method.mjs";
import { createRawGamepadReader } from "./raw-gamepad.mjs";
import { normalizeServerUrl } from "./server-url.mjs";
import { createUpdater } from "./updater.mjs";
import { execFile } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const execFileAsync = promisify(execFile);

// Must run before GTK/Chromium initializes the input method.
dropSteamInputMethod();

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SETUP_PAGE = path.join(__dirname, "setup.html");
const CONFIG_NAME = "config.json";

if (process.env.SILO_DECK_USER_DATA) {
  app.setPath("userData", path.resolve(process.env.SILO_DECK_USER_DATA));
}

let mainWindow = null;
let setupWindow = null;
let serverUrl = null;
let navSource = null;
let updater = null;
let rawGamepad = null;
let overlayActive = false;
let overlayFocusBaseline = false;
let overlayDisplay = null;
let overlayProbeTimer = null;
let overlayChecking = false;

function isWindowed() {
  return process.env.SILO_DECK_FULLSCREEN === "0";
}

function readRootAtom(output, atom) {
  const line = String(output)
    .split("\n")
    .find((candidate) => candidate.startsWith(atom));
  if (!line || line.indexOf("=") === -1) return null;
  return line.slice(line.indexOf("=") + 1).trim();
}

function broadcastOverlayState() {
  for (const win of [mainWindow, setupWindow]) {
    if (win && !win.isDestroyed()) {
      win.webContents.send("sciopticon:overlay:state", overlayActive);
    }
  }
}

function broadcastRawGamepad(state) {
  for (const win of [mainWindow, setupWindow]) {
    if (win && !win.isDestroyed()) {
      win.webContents.send("sciopticon:raw-gamepad:state", state);
    }
  }
}

function setOverlayActive(active) {
  const next = Boolean(active);
  if (next === overlayActive) return;
  overlayActive = next;
  broadcastOverlayState();
}

/**
 * Steam's Game Mode overlay is a gamescope layer: it keeps X11 focus on the
 * app window, so Electron blur/focus cannot see it, and Chromium's Gamepad
 * API keeps reading the physical controller. Gamescope exposes the focused
 * input app and the base game app as root-window atoms; they stop matching
 * while Steam's menu/overlay is up.
 */
async function detectOverlayDisplay() {
  const candidates = [];
  for (const value of [process.env.DISPLAY, ":0", ":1", ":2", ":3"]) {
    if (value && !candidates.includes(value)) candidates.push(value);
  }
  for (const display of candidates) {
    try {
      const { stdout } = await execFileAsync(
        "xprop",
        ["-display", display, "-root", "-notype", "GAMESCOPE_FOCUSED_APP_GFX"],
        { encoding: "utf8", timeout: 2000 },
      );
      if (readRootAtom(stdout, "GAMESCOPE_FOCUSED_APP_GFX") !== null) return display;
    } catch {
      // Not every display is a gamescope session X server.
    }
  }
  return null;
}

async function checkOverlayState() {
  if (!overlayDisplay || overlayChecking) return;
  overlayChecking = true;
  try {
    const { stdout } = await execFileAsync(
      "xprop",
      [
        "-display",
        overlayDisplay,
        "-root",
        "-notype",
        "GAMESCOPE_FOCUSED_APP",
        "GAMESCOPE_FOCUSED_APP_GFX",
      ],
      { encoding: "utf8", timeout: 2000 },
    );
    const appId = readRootAtom(stdout, "GAMESCOPE_FOCUSED_APP");
    const gfxId = readRootAtom(stdout, "GAMESCOPE_FOCUSED_APP_GFX");
    if (gfxId === null) {
      setOverlayActive(false);
    } else {
      // Fail open at startup: only treat a mismatch as the overlay after the
      // app has actually been observed as the focused gamescope app.
      if (appId !== null && appId === gfxId) overlayFocusBaseline = true;
      setOverlayActive(overlayFocusBaseline && (appId === null || appId !== gfxId));
    }
  } catch {
    setOverlayActive(false);
  } finally {
    overlayChecking = false;
  }
}

async function startOverlayProbe() {
  if (process.platform !== "linux" || overlayProbeTimer) return;
  overlayDisplay = await detectOverlayDisplay();
  if (!overlayDisplay) return;
  overlayProbeTimer = setInterval(() => {
    void checkOverlayState();
  }, 300);
  await checkOverlayState();
}

function stopOverlayProbe() {
  if (overlayProbeTimer) {
    clearInterval(overlayProbeTimer);
    overlayProbeTimer = null;
  }
}

function displayBounds() {
  const display = screen.getPrimaryDisplay();
  return {
    x: display.bounds.x,
    y: display.bounds.y,
    width: display.bounds.width,
    height: display.bounds.height,
  };
}

/**
 * Match the resolution Steam/gamescope gives the display. The only exception
 * is an explicit development/test window (SILO_DECK_FULLSCREEN=0).
 */
function mainWindowBounds() {
  if (!isWindowed()) return { ...displayBounds(), fullscreen: true };
  const area = screen.getPrimaryDisplay().workArea;
  const width = Math.min(1280, area.width);
  const height = Math.min(800, area.height);
  return {
    x: Math.round(area.x + Math.max(0, (area.width - width) / 2)),
    y: Math.round(area.y + Math.max(0, (area.height - height) / 2)),
    width,
    height,
    fullscreen: false,
  };
}

function setupWindowBounds() {
  if (!isWindowed()) return { ...displayBounds(), fullscreen: true };
  const area = screen.getPrimaryDisplay().workArea;
  const width = Math.min(720, area.width);
  const height = Math.min(500, area.height);
  return {
    x: Math.round(area.x + (area.width - width) / 2),
    y: Math.round(area.y + (area.height - height) / 2),
    width,
    height,
    fullscreen: false,
  };
}

function fitFullscreenWindow(win, fullscreen) {
  if (!fullscreen || !win || win.isDestroyed() || win.isFullScreen()) return;
  const bounds = displayBounds();
  win.setBounds(bounds);
  win.setFullScreen(true);
}

function configPath() {
  return path.join(app.getPath("userData"), CONFIG_NAME);
}

function readConfig() {
  try {
    const parsed = JSON.parse(fs.readFileSync(configPath(), "utf8"));
    if (typeof parsed.serverUrl === "string" && /^https?:\/\//i.test(parsed.serverUrl)) {
      return parsed;
    }
  } catch {
    // First run or a corrupt config: fall through to setup.
  }
  return {};
}

function writeConfig(patch) {
  const current = readConfig();
  const next = { ...current, ...patch };
  fs.mkdirSync(path.dirname(configPath()), { recursive: true });
  fs.writeFileSync(configPath(), `${JSON.stringify(next, null, 2)}\n`);
}

function validServerUrl(value) {
  return normalizeServerUrl(value);
}

function navPath() {
  const development = path.resolve(__dirname, "../extension/tvnav.js");
  if (fs.existsSync(development)) return development;
  return path.join(process.resourcesPath, "extension", "tvnav.js");
}

function loadNavSource() {
  if (!navSource) navSource = fs.readFileSync(navPath(), "utf8");
  return navSource;
}

async function injectNavigation() {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  const current = mainWindow.webContents.getURL();
  if (!serverUrl || !current.startsWith(serverUrl)) return;
  try {
    await mainWindow.webContents.executeJavaScript(loadNavSource(), true);
  } catch (error) {
    console.error("failed to inject navigation:", error);
  }
}

function createMainWindow() {
  const bounds = mainWindowBounds();
  mainWindow = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    backgroundColor: "#000000",
    autoHideMenuBar: true,
    fullscreen: bounds.fullscreen,
    title: "Sciopticon",
    icon: path.join(__dirname, "assets", "icon.png"),
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
    },
  });
  if (bounds.fullscreen) {
    mainWindow.once("ready-to-show", () => fitFullscreenWindow(mainWindow, true));
  }

  mainWindow.webContents.on("did-finish-load", () => {
    // Start a fresh app launch at the top of Home; Chromium otherwise restores
    // the scroll offset from the previous session.
    void mainWindow.webContents
      .executeJavaScript("window.scrollTo(0, 0)")
      .catch(() => {});
    void injectNavigation();
  });
  mainWindow.webContents.on("did-navigate", () => {
    void injectNavigation();
  });
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/i.test(url) && !url.startsWith(serverUrl ?? "\0")) {
      void shell.openExternal(url);
      return { action: "deny" };
    }
    return { action: "allow" };
  });
  mainWindow.on("closed", () => {
    mainWindow = null;
  });
}

async function loadServer(url) {
  const valid = validServerUrl(url);
  if (!valid) throw new Error("Enter a server address like media.zxq.co or http://server:8091");
  serverUrl = valid;
  writeConfig({ serverUrl: valid });
  if (!mainWindow) createMainWindow();
  await mainWindow.loadURL(serverUrl);
}

function showSetup() {
  if (setupWindow) {
    setupWindow.focus();
    return;
  }
  const bounds = setupWindowBounds();
  setupWindow = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    fullscreen: bounds.fullscreen,
    resizable: false,
    backgroundColor: "#08080c",
    autoHideMenuBar: true,
    title: "Sciopticon",
    icon: path.join(__dirname, "assets", "icon.png"),
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
    },
  });
  if (bounds.fullscreen) {
    setupWindow.once("ready-to-show", () => fitFullscreenWindow(setupWindow, true));
  }
  setupWindow.loadFile(SETUP_PAGE);
  setupWindow.on("closed", () => {
    setupWindow = null;
  });
}

app.commandLine.appendSwitch("autoplay-policy", "no-user-gesture-required");
if (process.env.SILO_DECK_MUTE_AUDIO === "1") {
  app.commandLine.appendSwitch("mute-audio");
}
if (process.env.SILO_DECK_X11 === "1") {
  app.commandLine.appendSwitch("ozone-platform", "x11");
}
if (process.env.SILO_DECK_DEBUG_PORT) {
  app.commandLine.appendSwitch("remote-debugging-port", process.env.SILO_DECK_DEBUG_PORT);
}

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on("second-instance", () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.focus();
    }
  });

  app.whenReady().then(async () => {
    Menu.setApplicationMenu(null);
    updater = createUpdater();
    ipcMain.handle("sciopticon:overlay:get-state", () => overlayActive);
    rawGamepad = createRawGamepadReader((state) => broadcastRawGamepad(state));
    ipcMain.handle("sciopticon:raw-gamepad:get-state", () => rawGamepad.getState());
    ipcMain.handle("sciopticon:updates:get-state", () => updater.getState());
    ipcMain.handle("sciopticon:updates:check", () => updater.checkForUpdates());
    ipcMain.handle("sciopticon:updates:apply", () => updater.applyUpdate());
    // If Steam/gamescope changes the output resolution while running, follow it.
    screen.on("display-metrics-changed", () => {
      if (isWindowed()) return;
      fitFullscreenWindow(mainWindow, true);
      fitFullscreenWindow(setupWindow, true);
    });
    ipcMain.handle("silo-deck:save-server", async (_event, value) => {
      const valid = validServerUrl(value);
      if (!valid) {
        return {
          ok: false,
          error: "Enter a server address like media.zxq.co or http://server:8091.",
        };
      }
      try {
        if (setupWindow) {
          setupWindow.close();
          setupWindow = null;
        }
        await loadServer(valid);
        return { ok: true };
      } catch (error) {
        return { ok: false, error: String(error) };
      }
    });
    ipcMain.on("silo-deck:exit", () => app.quit());
    ipcMain.on("silo-deck:open-setup", () => showSetup());

    const configured = process.env.SILO_URL || readConfig().serverUrl;
    if (configured) {
      try {
        await loadServer(configured);
      } catch {
        showSetup();
      }
    } else {
      showSetup();
    }

    // Check Forgejo in the background after startup. The menu shows
    // "Update to vX & Restart" when a newer release is available.
    if (app.isPackaged || process.env.SCIOPTICON_UPDATE_FORCE === "1") {
      setTimeout(() => {
        void updater.checkForUpdates();
      }, 2000);
    }
    void startOverlayProbe();
  });

  app.on("will-quit", () => {
    stopOverlayProbe();
    rawGamepad?.stop();
  });
  app.on("window-all-closed", () => app.quit());
}
