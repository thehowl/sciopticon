import { chromium } from "playwright";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const RIG_DIR = path.dirname(fileURLToPath(import.meta.url));
export const EXT_DIR = path.resolve(RIG_DIR, "../extension");
export const SHOTS = path.join(RIG_DIR, "screenshots");
export const SILO_URL = process.env.SILO_URL ?? "http://127.0.0.1:8091";
export const SILO_USER = process.env.SILO_USER ?? "rig";
export const SILO_PASS = process.env.SILO_PASS ?? "rig-silo-2026!";
export const PAD_URL = process.env.PAD_URL ?? "http://127.0.0.1:8766";

fs.mkdirSync(SHOTS, { recursive: true });

export const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function pad(path, body) {
  const response = await fetch(`${PAD_URL}${path}`, {
    method: "POST",
    headers: body ? { "Content-Type": "application/json" } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) throw new Error(`gamepad ${path}: HTTP ${response.status}`);
  return response.json();
}

export const resetPad = () => pad("/reset", {});
export const press = async (button) => {
  await pad("/press", { button, value: 1 });
  await wait(160);
  await pad("/press", { button, value: 0 });
  await wait(220);
};
export const axis = async (name, value) => {
  await pad("/axis", { axis: name, value });
  await wait(420);
  await pad("/axis", { axis: name, value: 0 });
  await wait(300);
};

export async function launch({ profile = "profile-test", fresh = false } = {}) {
  const profileDir = path.join(RIG_DIR, profile);
  if (fresh) fs.rmSync(profileDir, { recursive: true, force: true });
  fs.mkdirSync(profileDir, { recursive: true });
  return chromium.launchPersistentContext(profileDir, {
    headless: false,
    viewport: { width: 1280, height: 800 },
    args: [
      `--disable-extensions-except=${EXT_DIR}`,
      `--load-extension=${EXT_DIR}`,
      "--no-first-run",
      "--no-default-browser-check",
      // Automated playback must not make noise on the host.
      "--mute-audio",
      // Xvfb is X11. Force Chromium onto it even if a Wayland session is in
      // the environment; this is what keeps the window off the laptop display.
      "--ozone-platform=x11",
      "--ozone-platform-hint=x11",
    ],
  });
}

export async function loginIfNeeded(page) {
  if (page.url().includes("/login")) {
    await page.fill("#username", SILO_USER);
    await page.fill("#password", SILO_PASS);
    await page.keyboard.press("Enter");
    await page.waitForFunction(
      () => location.pathname === "/" || location.pathname.startsWith("/profiles"),
      { timeout: 20_000 },
    );
    await wait(600);
  }
  if (page.url().includes("/profiles")) {
    const profile = page.locator("button").filter({ hasText: new RegExp(SILO_USER, "i") }).first();
    if (!(await profile.count())) {
      throw new Error("profile picker has no profile button");
    }
    await profile.click();
    await page.waitForFunction(() => location.pathname === "/", { timeout: 20_000 });
    await wait(1200);
  }
}

export async function dismissTour(page) {
  const skip = page.getByRole("button", { name: /skip/i }).first();
  try {
    await skip.waitFor({ state: "visible", timeout: 4000 });
    await skip.click();
    await page.waitForFunction(
      () => !document.querySelector('[role="dialog"][data-state="open"]'),
      { timeout: 5000 },
    );
  } catch {
    // No tour, or it closed on its own.
  }
  await wait(800);
}

export async function connectPad(page) {
  await resetPad();
  await page.bringToFront();
  // The app focuses a card on load; blur it so this A is only the gesture
  // Chrome needs to expose the virtual gamepad, not an activation.
  await page.evaluate(() => document.activeElement?.blur());
  await page.evaluate(() => navigator.getGamepads());
  await wait(900);
  await press("A");
  await page.waitForFunction(() => window.__siloTvNav?.gamepad?.connected === true, {
    timeout: 10_000,
  });
  await wait(300);
}

export async function activeInfo(page) {
  return page.evaluate(() => {
    const el = document.activeElement;
    const card = el?.closest?.(".media-card, .media-card-longpress");
    const open = card?.querySelector('a[href*="/item/"]');
    return {
      tag: el?.tagName ?? "",
      label: el?.getAttribute?.("aria-label") ?? "",
      text: (el?.textContent ?? "").trim().slice(0, 60),
      card: Boolean(card),
      cardHref: open?.getAttribute("href") ?? "",
      cardLabel:
        open?.getAttribute("aria-label") ||
        (open?.textContent ?? "").trim().slice(0, 60),
    };
  });
}

export async function viewportScrolls(page) {
  return page.evaluate(() =>
    Array.from(document.querySelectorAll(".embla__viewport")).map((el) => el.scrollLeft),
  );
}

export async function shot(page, name) {
  const file = path.join(SHOTS, `${name}.png`);
  await page.screenshot({ path: file });
  return file;
}

export function check(results, condition, name, detail = "") {
  results.push({ name, ok: Boolean(condition), detail });
  console.log(`${condition ? "PASS" : "FAIL"} ${name}${detail ? ` — ${detail}` : ""}`);
}

export async function closeBrowser(context) {
  await context.close();
}
