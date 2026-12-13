import {
  launch,
  loginIfNeeded,
  dismissTour,
  connectPad,
  activeInfo,
  viewportScrolls,
  shot,
  check,
  axis,
  press,
  resetPad,
  closeBrowser,
  SILO_URL,
  wait,
} from "./lib.mjs";

const results = [];
let context;

try {
  context = await launch({ fresh: true });
  const page = await context.newPage();
  page.on("pageerror", (error) => console.log("pageerror:", error.message));

  await page.goto(SILO_URL, { waitUntil: "networkidle" });
  await loginIfNeeded(page);
  await dismissTour(page);
  await page.waitForFunction(
    () => document.querySelectorAll(".media-carousel .media-card").length >= 2,
    { timeout: 20_000 },
  );
  await wait(2000);

  const tvnav = await page.evaluate(() => Boolean(window.__siloTvNav));
  check(results, tvnav, "extension active on the real Silo app");
  check(results, page.url().startsWith(SILO_URL), "logged in", page.url());
  const homeFocus = await activeInfo(page);
  check(
    results,
    homeFocus.card,
    "home starts with a card focused",
    JSON.stringify(homeFocus),
  );

  await connectPad(page);
  const pad = await page.evaluate(() => window.__siloTvNav.gamepad);
  check(results, pad.connected, "virtual gamepad connected", JSON.stringify(pad));

  await page.evaluate(() => {
    document.activeElement?.blur();
    window.scrollTo(0, 0);
  });
  await wait(300);
  const scrollsBefore = await viewportScrolls(page);

  await axis("ry", 0.9);
  const focused = await activeInfo(page);
  check(results, focused.card, "right stick down focuses a card", JSON.stringify(focused));
  await shot(page, "ui-home-focus");

  const scrollBeforeLeftStick = await page.evaluate(() => window.scrollY);
  const focusBeforeLeftStick = await activeInfo(page);
  await axis("y", 0.9);
  const scrollAfterLeftStick = await page.evaluate(() => window.scrollY);
  const focusAfterLeftStick = await activeInfo(page);
  check(
    results,
    scrollAfterLeftStick > scrollBeforeLeftStick &&
      focusAfterLeftStick.cardHref === focusBeforeLeftStick.cardHref,
    "left stick scrolls without moving focus",
    `${scrollBeforeLeftStick} -> ${scrollAfterLeftStick}`,
  );
  await page.evaluate(() => window.scrollTo(0, 0));

  // Target a row that actually has two cards; the page also has single-card
  // rows, where left/right correctly stays put.
  await page.evaluate(() => {
    const row = Array.from(document.querySelectorAll(".media-carousel")).find(
      (candidate) =>
        candidate.querySelectorAll(".media-card, .media-card-longpress").length >= 2,
    );
    const card = row?.querySelector('.media-card a[href*="/item/"], .media-card-longpress a[href*="/item/"]');
    card?.focus();
  });
  await wait(400);
  await wait(500);
  const first = await activeInfo(page);
  const scrollsBeforeRow = await viewportScrolls(page);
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
    "right stick moves between cards",
    `${first.cardLabel} (${first.cardHref}) -> ${right.cardLabel} (${right.cardHref})`,
  );

  const scrollsAfterRow = await viewportScrolls(page);
  check(
    results,
    JSON.stringify(scrollsAfterRow) === JSON.stringify(scrollsBeforeRow),
    "carousel does not scroll while a card is focused",
    `${JSON.stringify(scrollsBeforeRow)} -> ${JSON.stringify(scrollsAfterRow)}`,
  );

  // A opens the focused title.
  await press("A");
  await wait(1500);
  check(results, page.url().includes("/item/"), "A opens the title page", page.url());
  await shot(page, "ui-detail");
  const detailFocus = await activeInfo(page);
  check(
    results,
    /^play\b/i.test(detailFocus.text),
    "title page focuses Play",
    JSON.stringify(detailFocus),
  );

  // Star rating leaves on up/down.
  const stars = await page.locator(".star-rating [role=radio]").count();
  if (stars > 0) {
    await page.evaluate(() =>
      document.querySelector(".star-rating [role=radio]")?.focus(),
    );
    const before = await page.evaluate(() =>
      Boolean(document.activeElement?.closest(".star-rating")),
    );
    await axis("ry", 0.9);
    const after = await page.evaluate(() =>
      Boolean(document.activeElement?.closest(".star-rating")),
    );
    check(results, before && !after, "star rating can be left with up/down", `${before} -> ${after}`);
  } else {
    check(results, true, "star rating not present on this title (skipped)");
  }

  // B goes back to Home.
  await press("B");
  await wait(1200);
  check(results, !page.url().includes("/item/"), "B leaves the title page", page.url());

  // Enter the player through the card's own Play link. The detail Play button
  // opens a controller overlay whose timing is a separate concern; the route
  // and video are what this smoke test needs.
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
    const before = await page.evaluate(() => document.querySelector("video")?.paused);
    check(
      results,
      page.url().includes("/watch/") && typeof before === "boolean",
      "player video is present",
      page.url(),
    );
    await press("A");
    await wait(900);
    const after = await page.evaluate(() => document.querySelector("video")?.paused);
    check(
      results,
      typeof before === "boolean" && typeof after === "boolean" && before !== after,
      "A toggles play/pause in the player",
      `${before} -> ${after}`,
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
        afterButton !== after,
      "A toggles play/pause with the player button focused",
      `focused=${buttonFocused} ${after} -> ${afterButton}`,
    );
    await shot(page, "ui-player");

    await press("B");
    await wait(1200);
    check(results, !page.url().includes("/watch/"), "B leaves the player", page.url());
  } else {
    check(results, false, "player could not be opened (no watch link)");
  }

  await shot(page, "ui-final");
} catch (error) {
  console.error("ERROR:", error);
  results.push({ name: "test run", ok: false, detail: String(error) });
  if (context) {
    for (const page of context.pages()) {
      try {
        await page.screenshot({ path: "screenshots/failure.png" });
      } catch {}
    }
  }
} finally {
  try {
    await resetPad();
  } catch {}
  if (context) await closeBrowser(context);
}

const failed = results.filter((result) => !result.ok);
console.log(`\n${results.length - failed.length}/${results.length} checks passed`);
if (failed.length) process.exitCode = 1;
