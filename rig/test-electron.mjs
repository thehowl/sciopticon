import { _electron as electron } from "playwright";
import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { dropSteamInputMethod } from "../app/input-method.mjs";
import {
  RIG_DIR,
  SILO_URL,
  SILO_USER,
  SILO_PASS,
  wait,
  press,
  axis,
  resetPad,
  loginIfNeeded,
  dismissTour,
  connectPad,
  activeInfo,
  viewportScrolls,
  shot,
  check,
} from "./lib.mjs";

const APP_DIR = path.resolve(RIG_DIR, "../app");
const ELECTRON = path.join(APP_DIR, "node_modules/electron/dist/electron");
const USER_DATA = path.join(os.tmpdir(), "silo-deck-electron-test");

// A local Forgejo release stub exercises the real updater end to end without
// touching the network. The archive only needs the shape the installer checks.
const UPDATE_VERSION = "0.3.0";
const UPDATE_ASSET = `sciopticon-${UPDATE_VERSION}-linux-x64.tar.gz`;
const UPDATE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), "sciopticon-update-test-"));
const UPDATE_ROOT = path.join(UPDATE_DIR, "install");
const updateSource = path.join(UPDATE_DIR, "sciopticon-linux-x64");
fs.mkdirSync(path.join(updateSource, "resources"), { recursive: true });
fs.writeFileSync(path.join(updateSource, "sciopticon"), "#!/bin/sh\nexit 0\n", { mode: 0o755 });
fs.writeFileSync(
  path.join(updateSource, "run-sciopticon.sh"),
  '#!/usr/bin/env bash\nexec "$(dirname "$0")/sciopticon" "$@"\n',
  { mode: 0o755 },
);
const updateTarPath = path.join(UPDATE_DIR, UPDATE_ASSET);
execFileSync("tar", ["-czf", updateTarPath, "-C", UPDATE_DIR, "sciopticon-linux-x64"]);
const updateArchive = fs.readFileSync(updateTarPath);
const updateSha = crypto.createHash("sha256").update(updateArchive).digest("hex");
const updateHits = { asset: 0 };
let updatePort = 0;
const updateServer = http.createServer((req, res) => {
  const url = new URL(req.url ?? "/", "http://127.0.0.1");
  const sendJson = (value) => {
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify(value));
  };
  if (url.pathname === "/api/v1/repos/howl/sciopticon/releases/latest") {
    return sendJson({
      tag_name: `v${UPDATE_VERSION}`,
      assets: [
        {
          name: "latest.json",
          browser_download_url: `http://127.0.0.1:${updatePort}/assets/latest.json`,
        },
      ],
    });
  }
  if (url.pathname === "/assets/latest.json") {
    return sendJson({
      version: UPDATE_VERSION,
      url: `http://127.0.0.1:${updatePort}/assets/${UPDATE_ASSET}`,
      sha256: updateSha,
      size: updateArchive.length,
      notes: "Test release.",
    });
  }
  if (url.pathname === `/assets/${UPDATE_ASSET}`) {
    updateHits.asset += 1;
    res.writeHead(200, {
      "Content-Type": "application/gzip",
      "Content-Length": updateArchive.length,
    });
    res.end(updateArchive);
    return;
  }
  res.writeHead(404);
  res.end();
});
await new Promise((resolve) => updateServer.listen(0, "127.0.0.1", resolve));
updatePort = updateServer.address().port;

let app;
const results = [];

const gameModeEnv = { GTK_IM_MODULE: "Steam", QT_IM_MODULE: "steam", LANG: "C.UTF-8" };
const droppedSteamEnv = dropSteamInputMethod(gameModeEnv, "linux");
check(
  results,
  droppedSteamEnv &&
    !("GTK_IM_MODULE" in gameModeEnv) &&
    !("QT_IM_MODULE" in gameModeEnv) &&
    gameModeEnv.LANG === "C.UTF-8",
  "Steam Game Mode input modules are removed",
  JSON.stringify(gameModeEnv),
);
const desktopEnv = { GTK_IM_MODULE: "ibus", QT_IM_MODULE: "fcitx" };
dropSteamInputMethod(desktopEnv, "linux");
check(
  results,
  desktopEnv.GTK_IM_MODULE === "ibus" && desktopEnv.QT_IM_MODULE === "fcitx",
  "desktop input methods are preserved",
  JSON.stringify(desktopEnv),
);

try {
  fs.rmSync(USER_DATA, { recursive: true, force: true });
  app = await electron.launch({
    executablePath: ELECTRON,
    args: [".", "--ozone-platform=x11", "--ozone-platform-hint=x11"],
    cwd: APP_DIR,
    env: {
      ...process.env,
      SILO_URL,
      SILO_USER,
      SILO_PASS,
      SILO_DECK_FULLSCREEN: "0",
      SILO_DECK_X11: "1",
      SILO_DECK_MUTE_AUDIO: "1",
      SILO_DECK_USER_DATA: USER_DATA,
      SCIOPTICON_UPDATE_BASE: `http://127.0.0.1:${updatePort}`,
      SCIOPTICON_UPDATE_ROOT: UPDATE_ROOT,
      SCIOPTICON_UPDATE_FORCE: "1",
      SCIOPTICON_UPDATE_NO_RELAUNCH: "1",
    },
  });
  const page = await app.firstWindow();
  page.on("pageerror", (error) => console.log("pageerror:", error.message));
  await page.waitForTimeout(2500);
  await loginIfNeeded(page);
  await dismissTour(page);
  await page.waitForFunction(
    () => document.querySelectorAll(".media-carousel .media-card").length >= 2,
    { timeout: 20_000 },
  );
  await wait(1500);

  check(results, await page.evaluate(() => Boolean(window.__siloTvNav)), "navigation injected in Electron");
  check(results, page.url().startsWith(SILO_URL), "Silo loaded in the app", page.url());
  await shot(page, "electron-home");
  const focusables = await page.evaluate(() => window.__siloTvNav.focusables());
  check(
    results,
    !focusables.some((label) => /skip to content/i.test(label)),
    "skip to content is not a spatial stop",
    JSON.stringify(focusables.slice(0, 8)),
  );
  const homeFocus = await activeInfo(page);
  check(
    results,
    homeFocus.card,
    "home starts with a card focused in Electron",
    JSON.stringify(homeFocus),
  );

  await page.evaluate(() => {
    const card = document.querySelector(
      '.media-card a[href*="/item/"], .media-card-longpress a[href*="/item/"]',
    );
    card?.focus({ preventScroll: true });
  });
  await wait(500);
  await page.evaluate(() => window.scrollTo(0, 500));
  await wait(300);
  await page.evaluate(() => window.__siloTvNav.move("up"));
  await wait(1200);
  const scrolledTop = await page.evaluate(() => window.scrollY);
  check(results, scrolledTop < 20, "up at the top row scrolls the page to the top", String(scrolledTop));
  await page.evaluate(() => window.scrollTo(0, 0));

  await connectPad(page);
  const pad = await page.evaluate(() => window.__siloTvNav.gamepad);
  check(results, pad.connected, "gamepad connected in Electron", JSON.stringify(pad));

  // Start opens the app menu; Resume is focused, A closes it again.
  await press("START");
  await page.waitForTimeout(500);
  check(results, Boolean(await page.$("#silo-deck-menu")), "Start opens the app menu");
  await shot(page, "electron-menu");
  await press("START");
  await page.waitForTimeout(400);
  check(results, !(await page.$("#silo-deck-menu")), "Menu button closes the app menu");
  await press("START");
  await page.waitForTimeout(500);
  check(results, Boolean(await page.$("#silo-deck-menu")), "Menu button reopens the app menu");
  await press("A");
  await page.waitForTimeout(400);
  check(results, !(await page.$("#silo-deck-menu")), "A chooses Resume and closes the menu");
  await press("START");
  await page.waitForTimeout(500);
  await press("B");
  await page.waitForTimeout(400);
  check(results, !(await page.$("#silo-deck-menu")), "B closes the app menu");

  await page.evaluate(() => {
    document.activeElement?.blur();
    window.scrollTo(0, 0);
  });
  await axis("ry", 0.9);
  const focused = await activeInfo(page);
  check(results, focused.card, "right stick focuses a card in Electron", JSON.stringify(focused));

  const scrollBeforeLeftStick = await page.evaluate(() => window.scrollY);
  const focusBeforeLeftStick = await activeInfo(page);
  await axis("y", 0.9);
  const scrollAfterLeftStick = await page.evaluate(() => window.scrollY);
  const focusAfterLeftStick = await activeInfo(page);
  check(
    results,
    scrollAfterLeftStick > scrollBeforeLeftStick &&
      focusAfterLeftStick.cardHref === focusBeforeLeftStick.cardHref,
    "left stick scrolls without moving focus in Electron",
    `${scrollBeforeLeftStick} -> ${scrollAfterLeftStick}`,
  );
  await page.evaluate(() => window.scrollTo(0, 0));

  await page.evaluate(() => {
    const row = Array.from(document.querySelectorAll(".media-carousel")).find(
      (candidate) =>
        candidate.querySelectorAll(".media-card, .media-card-longpress").length >= 2,
    );
    row
      ?.querySelector('.media-card a[href*="/item/"], .media-card-longpress a[href*="/item/"]')
      ?.focus();
  });
  await wait(400);
  const first = await activeInfo(page);
  const beforeScroll = await viewportScrolls(page);
  await axis("rx", 0.9);
  await wait(500);
  let right = await activeInfo(page);
  if (right.cardHref === first.cardHref) {
    await axis("rx", 0.9);
    await wait(500);
    right = await activeInfo(page);
  }
  check(
    results,
    right.cardHref !== first.cardHref,
    "right stick moves card-to-card in Electron",
    `${first.cardLabel} (${first.cardHref}) -> ${right.cardLabel} (${right.cardHref})`,
  );
  const afterScroll = await viewportScrolls(page);
  check(
    results,
    JSON.stringify(beforeScroll) === JSON.stringify(afterScroll),
    "carousel stays put in Electron",
    `${JSON.stringify(beforeScroll)} -> ${JSON.stringify(afterScroll)}`,
  );

  const cardBeforeMenu = await activeInfo(page);
  await press("START");
  await page.waitForTimeout(500);
  await press("B");
  await page.waitForTimeout(500);
  const cardAfterMenu = await activeInfo(page);
  check(
    results,
    Boolean(cardAfterMenu.card) && cardAfterMenu.cardHref === cardBeforeMenu.cardHref,
    "B closes the menu and restores card focus",
    `${cardBeforeMenu.cardHref} -> ${cardAfterMenu.cardHref}`,
  );

  await press("A");
  await wait(1200);
  check(results, page.url().includes("/item/"), "A opens a title in Electron", page.url());
  await shot(page, "electron-detail");
  const detailFocus = await activeInfo(page);
  check(
    results,
    /^play\b/i.test(detailFocus.text),
    "title page focuses Play in Electron",
    JSON.stringify(detailFocus),
  );
  const detailOutline = await page.evaluate(() => {
    const element = document.activeElement;
    const style = element ? getComputedStyle(element) : null;
    return {
      tag: element?.tagName ?? "",
      text: (element?.textContent ?? "").trim().slice(0, 30),
      width: style?.outlineWidth ?? "",
      style: style?.outlineStyle ?? "",
    };
  });
  check(
    results,
    detailOutline.style !== "none" && parseFloat(detailOutline.width) >= 2,
    "focused title control has a visible outline",
    JSON.stringify(detailOutline),
  );

  if (await page.locator(".star-rating [role=radio]").count()) {
    await page.evaluate(() =>
      document.querySelector(".star-rating [role=radio]")?.focus(),
    );
    const inStar = await page.evaluate(() =>
      Boolean(document.activeElement?.closest(".star-rating")),
    );
    await axis("ry", 0.9);
    const leftStar = await page.evaluate(() =>
      Boolean(document.activeElement?.closest(".star-rating")),
    );
    check(results, inStar && !leftStar, "star rating leaves with up/down in Electron");
  }

  await press("B");
  await wait(1200);
  check(results, !page.url().includes("/item/"), "B back to home in Electron", page.url());

  const watchHref = await page.evaluate(() => {
    const row = Array.from(document.querySelectorAll(".media-carousel")).find(
      (candidate) =>
        candidate.querySelectorAll(".media-card, .media-card-longpress").length >= 2,
    );
    return (
      row?.querySelector('a[href*="/watch/"]')?.getAttribute("href") ??
      document.querySelector('a[href*="/watch/"]')?.getAttribute("href") ??
      ""
    );
  });
  if (watchHref) {
    await page.goto(new URL(watchHref, SILO_URL).href, { waitUntil: "networkidle" });
    await page.waitForFunction(() => location.pathname.startsWith("/watch/"), {
      timeout: 15_000,
    });
    await page.waitForFunction(() => Boolean(document.querySelector("video")), {
      timeout: 15_000,
    });
    await wait(1500);
    const pausedBefore = await page.evaluate(() => document.querySelector("video")?.paused);
    check(
      results,
      page.url().includes("/watch/") && typeof pausedBefore === "boolean",
      "player video is present in Electron",
      page.url(),
    );

    await page.evaluate(() => {
      const video = document.querySelector("video");
      if (video) {
        video.pause();
        video.currentTime = 12;
      }
    });
    await wait(300);
    const seekStart = await page.evaluate(() => document.querySelector("video")?.currentTime);
    await press("LEFT");
    await wait(700);
    const afterBack = await page.evaluate(() => document.querySelector("video")?.currentTime);
    check(
      results,
      typeof seekStart === "number" &&
        typeof afterBack === "number" &&
        afterBack < seekStart - 5,
      "D-pad left seeks back in the player",
      `${seekStart} -> ${afterBack}`,
    );

    const pausedBeforeToggle = await page.evaluate(
      () => document.querySelector("video")?.paused,
    );
    await press("A");
    await wait(900);
    const pausedAfter = await page.evaluate(() => document.querySelector("video")?.paused);
    check(
      results,
      typeof pausedBeforeToggle === "boolean" &&
        typeof pausedAfter === "boolean" &&
        pausedBeforeToggle !== pausedAfter,
      "A toggles playback in Electron",
      `${pausedBeforeToggle} -> ${pausedAfter}`,
    );
    const buttonFocused = await page.evaluate(() => {
      const button = document.querySelector(".hud-play-btn");
      button?.focus();
      return document.activeElement === button;
    });
    await press("A");
    await wait(900);
    const afterButton = await page.evaluate(() => document.querySelector("video")?.paused);
    check(
      results,
      buttonFocused &&
        typeof afterButton === "boolean" &&
        afterButton !== pausedAfter,
      "A toggles playback with the player button focused in Electron",
      `focused=${buttonFocused} ${pausedAfter} -> ${afterButton}`,
    );
    await shot(page, "electron-player");
    await page.evaluate(() => document.querySelector("video")?.pause());

    await press("BACK");
    await wait(500);
    check(results, Boolean(await page.$("#silo-deck-player-menu")), "View opens the player menu");
    const playerMenuFocus = await activeInfo(page);
    check(
      results,
      /play\s*\/\s*pause/i.test(playerMenuFocus.text),
      "player menu focuses Play/Pause",
      JSON.stringify(playerMenuFocus),
    );
    await press("A");
    await wait(700);
    check(results, !(await page.$("#silo-deck-player-menu")), "A activates the player menu");

    await press("BACK");
    await wait(500);
    check(results, Boolean(await page.$("#silo-deck-player-menu")), "View reopens the player menu");
    await press("B");
    await wait(600);
    check(results, !(await page.$("#silo-deck-player-menu")), "B closes the player menu");

    await press("BACK");
    await wait(500);
    for (let i = 0; i < 5; i += 1) {
      await page.keyboard.press("ArrowDown");
      await wait(120);
    }
    const settingsFocus = await activeInfo(page);
    check(
      results,
      /playback settings/i.test(settingsFocus.text),
      "player menu reaches Playback settings",
      JSON.stringify(settingsFocus),
    );
    await press("A");
    await wait(800);
    check(
      results,
      Boolean(await page.$('[role="menu"]')),
      "Playback settings opens the app player menu",
    );
    await press("B");
    await wait(600);
    check(results, !(await page.$('[role="menu"]')), "B closes the app player menu");

    await press("START");
    await wait(500);
    check(results, Boolean(await page.$("#silo-deck-menu")), "Start opens the app menu in the player");
    await press("A");
    await wait(700);
    check(
      results,
      !(await page.$("#silo-deck-menu")),
      "A activates the app menu in the player",
    );
    await press("START");
    await wait(500);
    check(
      results,
      Boolean(await page.$("#silo-deck-menu")),
      "Start reopens the app menu in the player",
    );
    await press("B");
    await wait(600);
    check(results, !(await page.$("#silo-deck-menu")), "B closes the app menu in the player");

    await page.evaluate(() => {
      const video = document.querySelector("video");
      if (video) {
        video.pause();
        video.currentTime = 2;
      }
    });
    await wait(300);
    const forwardStart = await page.evaluate(() => document.querySelector("video")?.currentTime);
    await press("RIGHT");
    await wait(700);
    const afterForward = await page.evaluate(() => document.querySelector("video")?.currentTime);
    check(
      results,
      typeof forwardStart === "number" &&
        typeof afterForward === "number" &&
        afterForward > forwardStart + 5,
      "D-pad right seeks forward in the player",
      `${forwardStart} -> ${afterForward}`,
    );

    await press("B");
    await wait(1200);
    check(results, !page.url().includes("/watch/"), "B leaves the player in Electron", page.url());
  } else {
    check(results, false, "no watch link found for the Electron player test");
  }

  // The setup window has its own Start/Menu overlay so updates and exit are
  // reachable before a Silo server has been configured.
  const setupPromise = app.waitForEvent("window");
  await page.evaluate(() => window.siloDeck.openSetup());
  const setup = await setupPromise;
  setup.on("pageerror", (error) => console.log("setup pageerror:", error.message));
  await setup.waitForLoadState("domcontentloaded");
  await setup.waitForSelector("#setup-menu", { state: "attached" });
  await setup.bringToFront();
  await setup.evaluate(() => {
    document.activeElement?.blur();
    navigator.getGamepads();
  });
  await wait(900);
  const setupPadConnected = await setup.evaluate(() =>
    Array.from(navigator.getGamepads()).some((candidate) => candidate?.connected),
  );
  if (!setupPadConnected) {
    await press("A");
    await wait(900);
  }
  await press("START");
  await wait(600);
  check(
    results,
    await setup.evaluate(() => !document.getElementById("setup-menu").hidden),
    "Menu button opens the setup menu",
  );
  const setupUpdateText =
    (await setup.locator("#setup-update").textContent()) ?? "";
  check(
    results,
    /Update to v0\.3\.0 & Restart/i.test(setupUpdateText),
    "setup menu offers Update to v0.3.0 & Restart",
    setupUpdateText,
  );
  await press("DOWN");
  await wait(350);
  const setupMenuFocus = await setup.evaluate(() => document.activeElement?.id ?? "");
  check(
    results,
    setupMenuFocus === "setup-exit",
    "D-pad down moves to Exit in the setup menu",
    setupMenuFocus,
  );
  await press("START");
  await wait(500);
  check(
    results,
    await setup.evaluate(() => document.getElementById("setup-menu").hidden),
    "Menu button closes the setup menu",
  );
  await press("START");
  await wait(500);
  await press("B");
  await wait(500);
  check(
    results,
    await setup.evaluate(() => document.getElementById("setup-menu").hidden),
    "B closes the setup menu",
  );
  await setup.close();
  await page.bringToFront();
  await page.evaluate(() => {
    document.getElementById("silo-deck-menu")?.remove();
  });

  // Start menu update flow: the background check found the local stub release,
  // D-pad selects the update row, and A installs it into the managed layout.
  await press("START");
  await wait(600);
  const updateButtonText =
    (await page.locator('#silo-deck-menu button[data-action="update"]').textContent()) ?? "";
  check(
    results,
    /Update to v0\.3\.0 & Restart/i.test(updateButtonText),
    "Start menu offers Update to v0.3.0 & Restart",
    updateButtonText,
  );
  await press("DOWN");
  await wait(350);
  const updateFocus = await activeInfo(page);
  check(
    results,
    /update to v0\.3\.0/i.test(updateFocus.text),
    "D-pad down focuses the update item",
    JSON.stringify(updateFocus),
  );
  await press("A");
  let installed = false;
  for (let attempt = 0; attempt < 60; attempt += 1) {
    if (fs.existsSync(path.join(UPDATE_ROOT, "versions", UPDATE_VERSION, "sciopticon"))) {
      installed = true;
      break;
    }
    await wait(250);
  }
  const versionDir = path.join(UPDATE_ROOT, "versions", UPDATE_VERSION);
  check(
    results,
    installed && fs.existsSync(path.join(versionDir, "resources")),
    "update extracts the new version",
    versionDir,
  );
  let currentTarget = "";
  try {
    currentTarget = fs.readlinkSync(path.join(UPDATE_ROOT, "current"));
  } catch {}
  check(
    results,
    currentTarget === path.join("versions", UPDATE_VERSION),
    "update switches current to the new version",
    currentTarget,
  );
  const launcherPath = path.join(UPDATE_ROOT, "run-sciopticon.sh");
  const launcherText = fs.existsSync(launcherPath) ? fs.readFileSync(launcherPath, "utf8") : "";
  const launcherMode = fs.existsSync(launcherPath) ? fs.statSync(launcherPath).mode : 0;
  check(
    results,
    launcherText.includes('BASH_SOURCE[0]') &&
      launcherText.includes('exec "$DIR/current/run-sciopticon.sh"') &&
      (launcherMode & 0o111) !== 0,
    "update writes the stable launcher",
  );
  check(
    results,
    updateHits.asset === 1,
    "update downloads the release archive once",
    String(updateHits.asset),
  );
  await wait(600);
  const restartLabel =
    (await page
      .locator('#silo-deck-menu button[data-action="update"]')
      .textContent()
      .catch(() => "")) ?? "";
  check(
    results,
    /restarting/i.test(restartLabel),
    "Start menu shows Restarting after install",
    restartLabel,
  );
} catch (error) {
  console.error("ERROR:", error);
  results.push({ name: "electron test run", ok: false, detail: String(error) });
} finally {
  try {
    await resetPad();
  } catch {}
  if (app) await app.close();
  await new Promise((resolve) => updateServer.close(resolve));
  fs.rmSync(UPDATE_DIR, { recursive: true, force: true });
}

const failed = results.filter((result) => !result.ok);
console.log(`\n${results.length - failed.length}/${results.length} Electron checks passed`);
if (failed.length) process.exitCode = 1;
