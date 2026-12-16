import { _electron as electron } from "playwright";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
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

let app;
const results = [];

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
} catch (error) {
  console.error("ERROR:", error);
  results.push({ name: "electron test run", ok: false, detail: String(error) });
} finally {
  try {
    await resetPad();
  } catch {}
  if (app) await app.close();
}

const failed = results.filter((result) => !result.ok);
console.log(`\n${results.length - failed.length}/${results.length} Electron checks passed`);
if (failed.length) process.exitCode = 1;
