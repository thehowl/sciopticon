import { chromium } from "playwright";
import { shot, wait, SILO_USER, SILO_PASS } from "./lib.mjs";

const browser = await chromium.connectOverCDP(
  `http://127.0.0.1:${process.env.RIG_CDP_PORT ?? "9222"}`,
);
const pages = browser.contexts().flatMap((context) => context.pages());
const page =
  pages.find((candidate) => candidate.url().startsWith("http://127.0.0.1")) ?? pages[0];
if (!page) throw new Error("no page in the live browser");

if (page.url().includes("/login")) {
  await page.fill("#username", SILO_USER);
  await page.fill("#password", SILO_PASS);
  await page.keyboard.press("Enter");
  await page.waitForFunction(() => !location.pathname.startsWith("/login"), {
    timeout: 15_000,
  });
  await wait(1200);
}
if (page.url().includes("/profiles")) {
  const profile = page
    .locator("button, a")
    .filter({ hasText: new RegExp(`^R?\\s*${SILO_USER}\\b`, "i") })
    .first();
  const target = (await profile.count())
    ? profile
    : page.locator("button").filter({ hasText: SILO_USER }).first();
  await target.click();
  await page.waitForFunction(() => !location.pathname.startsWith("/profiles"), {
    timeout: 15_000,
  });
  await wait(1200);
}
const skip = page.getByText(/skip tour/i).first();
if (await skip.count()) {
  try { await skip.click({ timeout: 2000 }); } catch {}
}
await wait(500);
console.log("url:", page.url());
console.log("title:", await page.title());
console.log("tvnav:", await page.evaluate(() => Boolean(window.__siloTvNav)));
console.log("screenshot:", await shot(page, "live"));

// Disconnect without closing the live browser.
process.exit(0);
