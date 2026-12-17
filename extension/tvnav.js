// Arrow-key spatial navigation and Back handling for the Silo web app.
//
// Adapted for the Steam Deck / a desktop browser from the TV navigation in
// cavnfox-lab/silo-server, commits 9057c555 and 9696a31cd (web/src/lib/tvNavigation.ts),
// which is part of Silo and licensed AGPL-3.0-or-later. See ../NOTICE.md.
//
// Changes from the original:
//   - runs on any user agent, not only when detectFormFactor() says "tv";
//   - groups each Silo card into one focus unit instead of stopping on the
//     poster link, play link, menu button, title link and meta link separately;
//   - skips the carousel viewport (tabIndex=0), row-title links and carousel
//     arrows, which made the "whole row" look focused;
//   - keeps left/right in one visual row and prefers the current landmark
//     (main/sidebar), so focus no longer ping-pongs between them;
//   - adds Escape/Backspace/BrowserBack as Back keys for Steam Input;
//   - blurs a focused text field on Escape instead of navigating away;
//   - adds a card ring, an F8 toggle and a `?tvnav=debug` HUD.
(() => {
  "use strict";

  const NS = "__siloTvNav";
  if (window[NS]) return;

  const params = new URLSearchParams(window.location.search);
  const tvnav = params.get("tvnav");
  const forced = tvnav === "1" || tvnav === "debug";
  const debug = tvnav === "debug";
  if (tvnav === "off") return;

  // A Silo card root. SectionItemCard/ItemCard use .media-card; ContinueWatching
  // uses .media-card-longpress; most card roots also carry Tailwind's group/card;
  // a series' season rail uses group/season.
  const CARD_SELECTOR =
    '.media-card, .media-card-longpress, [class~="group/card"], [class~="group/season"]';
  const STAR_RATING_SELECTOR = '.star-rating, [role="radiogroup"][aria-label="Rating"]';
  // Only real controls. A bare [tabindex] element (the carousel viewport, a
  // scroll container) must never become a spatial target.
  const INTERACTIVE_SELECTOR = [
    "a[href]",
    "button",
    'input:not([type="hidden"])',
    "select",
    "textarea",
    "summary",
    '[role="button"]',
    '[role="link"]',
    '[role="menuitem"]',
    '[role="menuitemcheckbox"]',
    '[role="menuitemradio"]',
    '[role="option"]',
    '[role="tab"]',
    '[role="checkbox"]',
    '[role="switch"]',
    '[role="radio"]',
    '[role="slider"]',
    '[role="combobox"]',
    '[role="textbox"]',
  ]
    .map((selector) => `${selector}:not([tabindex="-1"])`)
    .join(",");
  const MODAL =
    '[role="dialog"][data-state="open"], [role="alertdialog"][data-state="open"], [role="menu"].player-menu-surface, .player-menu-surface, dialog[open]';
  const CLOSED_POPUP_BUTTON =
    'button[aria-expanded="false"][aria-haspopup], button[aria-expanded="false"][role="combobox"]';
  // The remote's Back button on webOS. Tizen and others send a key name.
  const WEBOS_BACK_KEYCODE = 461;
  // How much a sideways miss costs against distance travelled, so the control
  // straight ahead wins over a nearer one off to the side.
  const SIDEWAYS_COST = 3;
  // Analog scroll: left stick scrolls, right stick moves focus. The deadzone
  // keeps a resting stick from drifting; the speeds are pixels per frame.
  const SCROLL_DEADZONE = 0.18;
  const SCROLL_SPEED_X = 14;
  const SCROLL_SPEED_Y = 18;

  const KEY_DIRECTION = {
    ArrowUp: "up",
    ArrowDown: "down",
    ArrowLeft: "left",
    ArrowRight: "right",
  };
  const BACK_KEYS = new Set(["Escape", "Backspace", "BrowserBack", "GoBack"]);

  let enabled = true;
  let inBack = false;
  let installed = false;
  let debugEl = null;
  let syntheticSpace = false;
  let lastHumanKeyAt = 0;
  let lastNavInputAt = 0;
  let homeFocusAborted = false;
  let gamepadEnabled = true;
  let gamepadConnected = false;
  let gamepadHeldDirection = null;
  let gamepadNextRepeat = 0;
  let leftSeekDirection = null;
  let leftSeekNextRepeat = 0;
  let scrollVelocityX = 0;
  let scrollVelocityY = 0;
  let scrollFrame = 0;
  let menuReturnFocus = null;
  let appMenuSelection = null;
  let playerMenuReturnFocus = null;
  let playerMenuSelection = null;
  let menuFocusTimer = null;
  let edgeScrollTimer = null;
  let appMenuUpdatePoll = null;
  let appMenuPausedPlayback = false;
  let starEditGroup = null;
  let pointerMode = "on";
  let hoverShield = null;
  let systemOverlayActive = false;
  let rawGamepadState = null;

  function cancelMenuFocusRestore() {
    if (menuFocusTimer) {
      window.clearTimeout(menuFocusTimer);
      menuFocusTimer = null;
    }
  }

  function cancelEdgeScroll() {
    if (edgeScrollTimer) {
      window.clearTimeout(edgeScrollTimer);
      edgeScrollTimer = null;
    }
  }

  function starRatingOf(element) {
    if (!(element instanceof Element)) return null;
    return element.closest(STAR_RATING_SELECTOR);
  }

  function setPointerMode(mode) {
    const next = mode === "off" ? "off" : "on";
    if (pointerMode === next) return;
    pointerMode = next;
    if (next === "off") {
      document.documentElement.dataset.siloTvNavPointer = "off";
      // Chromium keeps an existing :hover until hit-testing changes. Putting a
      // transparent shield under the app menus moves the pointer off the card
      // immediately; the next real mouse move removes it.
      if (!hoverShield?.isConnected) {
        hoverShield = document.createElement("div");
        hoverShield.id = "silo-tv-hover-shield";
        hoverShield.setAttribute("aria-hidden", "true");
        hoverShield.style.cssText =
          "position:fixed;inset:0;z-index:2147482000;background:transparent;";
        document.body?.appendChild(hoverShield);
      }
    } else {
      delete document.documentElement.dataset.siloTvNavPointer;
      hoverShield?.remove();
      hoverShield = null;
    }
  }

  /** Controller navigation should not leave a hidden pointer hover on a card. */
  function suspendHover() {
    if (enabled) setPointerMode("off");
  }

  function enterStarEdit(group) {
    if (!(group instanceof HTMLElement) || !enabled) return false;
    const radio =
      group.querySelector('[role="radio"][aria-checked="true"]') ??
      group.querySelector('[role="radio"][tabindex="0"]') ??
      group.querySelector('[role="radio"]');
    if (!(radio instanceof HTMLElement)) return false;
    starEditGroup = group;
    group.dataset.siloTvStarRating = "edit";
    radio.focus({ preventScroll: true });
    updateDebug(`star edit: ${group.getAttribute("aria-label") ?? "rating"}`);
    return true;
  }

  function exitStarEdit(focusGroup = true) {
    const group = starEditGroup;
    if (!group) return false;
    starEditGroup = null;
    if (group instanceof HTMLElement) {
      group.dataset.siloTvStarRating = "group";
      if (focusGroup && group.isConnected) group.focus({ preventScroll: true });
    }
    updateDebug("star edit: closed");
    return true;
  }

  /**
   * Embla carousels move their track with a transform, not native scrollLeft.
   * Silo loads Embla's wheel-gestures plugin on every carousel, so a wheel
   * event with deltaX is the supported way to scroll one programmatically.
   */
  function scrollCarouselBy(viewport, amount) {
    if (!viewport || !amount) return;
    let remaining = amount;
    while (remaining !== 0) {
      const step = Math.max(-600, Math.min(600, remaining));
      viewport.dispatchEvent(
        new WheelEvent("wheel", {
          deltaX: step,
          deltaY: 0,
          deltaMode: 0,
          bubbles: true,
          cancelable: true,
        }),
      );
      remaining -= step;
    }
  }

  function revealElement(element) {
    const viewport = element.closest?.(".embla__viewport");
    if (viewport) {
      const rect = element.getBoundingClientRect();
      const viewportRect = viewport.getBoundingClientRect();
      const margin = 24;
      let delta = 0;
      if (rect.left < viewportRect.left + margin) {
        delta = rect.left - (viewportRect.left + margin);
      } else if (rect.right > viewportRect.right - margin) {
        delta = rect.right - (viewportRect.right - margin);
      }
      if (delta) scrollCarouselBy(viewport, delta);
      if (rect.top < 88) {
        window.scrollBy({ top: rect.top - 112, behavior: "smooth" });
      } else if (rect.bottom > window.innerHeight - 24) {
        window.scrollBy({
          top: rect.bottom - (window.innerHeight - 48),
          behavior: "smooth",
        });
      }
      return;
    }
    element.scrollIntoView({ block: "nearest", inline: "nearest", behavior: "smooth" });
  }

  /**
   * Restore focus after the menu button press has been released. Focusing the
   * old control immediately lets the same A press activate it (the player's
   * back button, in particular) while the menu is being removed.
   */
  function restoreMenuFocus(target) {
    cancelMenuFocusRestore();
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
    menuFocusTimer = window.setTimeout(() => {
      menuFocusTimer = null;
      if (target instanceof HTMLElement && target.isConnected) {
        target.focus({ preventScroll: true });
      }
    }, 350);
  }

  /**
   * The index of the box to move to from `origin`, or -1 when nothing lies that
   * way. A box qualifies when both its centre and its far edge are past the
   * origin's; the nearest wins, with a sideways gap costing more than distance.
   */
  function pickInDirection(origin, boxes, direction) {
    const horizontal = direction === "left" || direction === "right";
    const forward = direction === "right" || direction === "down";
    const along = (b) => {
      const [start, end] = horizontal ? [b.left, b.right] : [b.top, b.bottom];
      return forward ? { near: start, far: end } : { near: -end, far: -start };
    };
    const across = (b) =>
      horizontal ? { start: b.top, end: b.bottom } : { start: b.left, end: b.right };

    const from = along(origin);
    const fromSide = across(origin);
    let best = -1;
    let bestScore = Infinity;
    boxes.forEach((box, index) => {
      const to = along(box);
      if (to.far <= from.far || to.near + to.far <= from.near + from.far) return;
      const side = across(box);
      const sideways = Math.max(0, side.start - fromSide.end, fromSide.start - side.end);
      const score = Math.max(0, to.near - from.far) + sideways * SIDEWAYS_COST;
      if (score < bestScore) {
        bestScore = score;
        best = index;
      }
    });
    return best;
  }

  function isVisible(element) {
    if (element.closest('[inert], [aria-hidden="true"]')) return false;
    if (element.disabled) return false;
    if (typeof element.checkVisibility === "function") {
      return element.checkVisibility({ visibilityProperty: true });
    }
    return element.getClientRects().length > 0;
  }

  /**
   * The app's screen-reader-only "Skip to content" link is a real anchor, so it
   * would otherwise become a spatial stop and steal focus from the cards.
   */
  function isSkipToContent(element) {
    if (!(element instanceof Element)) return false;
    if (
      element.closest(
        '[class~="sr-only"], [class~="visually-hidden"], [class~="screen-reader-only"]',
      )
    ) {
      return true;
    }
    if (/^#(main|content|main-content)$/i.test(element.getAttribute("href") ?? "")) {
      return true;
    }
    const label = (element.getAttribute("aria-label") || element.textContent || "")
      .trim()
      .toLowerCase();
    return /^skip to (main )?content$/.test(label);
  }

  function cardOf(element) {
    return element.closest(CARD_SELECTOR);
  }

  function regionOf(element) {
    if (!element) return null;
    if (element.closest(MODAL)) return "dialog";
    if (element.closest("main")) return "main";
    if (element.closest('.sidebar-surface, nav, aside, [role="navigation"]')) return "sidebar";
    return "page";
  }

  function scopeFor() {
    const modals = document.querySelectorAll(MODAL);
    return modals[modals.length - 1] ?? document;
  }

  // The row heading link wraps the <h2>; focusing it made the whole row look
  // selected and it is redundant with "Explore all". The "Explore all" link
  // itself is also row chrome, not a card.
  function isRowTitle(element) {
    if (!element.matches("a")) return false;
    const label = (element.getAttribute("aria-label") || element.textContent || "")
      .trim()
      .replace(/\s+/g, " ");
    return Boolean(
      /^(explore|see) all\b/i.test(label) ||
        (element.closest(".media-carousel") && element.querySelector("h2")),
    );
  }

  // The previous/next overlay arrows; they are reachable by pointer and the row
  // viewport's own keyboard scrolling, but not useful as spatial stops. Detail
  // season rails use the same absolutely positioned chevron buttons.
  function isCarouselArrow(element) {
    if (!element.matches("button") || !element.classList.contains("absolute")) {
      return false;
    }
    return Boolean(
      element.querySelector("svg.lucide-chevron-left, svg.lucide-chevron-right") &&
        element.parentElement?.querySelector(":scope > .embla__viewport"),
    );
  }

  /**
   * The one control a card contributes to spatial navigation: its poster link.
   * Play/menu overlays and the caption/title/meta links stay reachable by mouse
   * and Tab, but not as separate D-pad stops inside the same card.
   */
  function primaryFocusable(card) {
    const media = card.querySelector('[class~="group/media"]') ?? card;
    const controls = Array.from(media.querySelectorAll(INTERACTIVE_SELECTOR)).filter(isVisible);
    return (
      controls.find((element) => element.matches("a[href]") && element.querySelector("img")) ??
      controls.find(
        (element) => element.matches("a[href]") && !element.matches(".media-card-play-trigger"),
      ) ??
      controls.find(
        (element) =>
          !element.matches(".media-card-action-trigger, .media-card-play-trigger"),
      ) ??
      controls[0] ??
      null
    );
  }

  function sameVisualRow(unitBox, currentBox) {
    const overlap =
      Math.min(unitBox.bottom, currentBox.bottom) - Math.max(unitBox.top, currentBox.top);
    const shortest = Math.min(unitBox.height, currentBox.height);
    return overlap > Math.max(16, shortest * 0.5);
  }

  /**
   * All spatial stops: one per card, plus controls that are not inside a card.
   * `currentCard` is removed so moving never re-focuses the card you are on.
   */
  function buildUnits(scope, currentCard, active) {
    const controls = Array.from(scope.querySelectorAll(INTERACTIVE_SELECTOR)).filter(isVisible);
    const seenCards = new Set();
    const seenStarRatings = new Set();
    const activeStarGroup = starRatingOf(active);
    const units = [];
    for (const element of controls) {
      if (isSkipToContent(element) || isRowTitle(element) || isCarouselArrow(element)) continue;
      const starRating = starRatingOf(element);
      if (starRating) {
        if (seenStarRatings.has(starRating) || starRating === activeStarGroup) continue;
        seenStarRatings.add(starRating);
        if (starEditGroup !== starRating) {
          starRating.tabIndex = -1;
          starRating.dataset.siloTvStarRating = "group";
        }
        units.push({
          el: starRating,
          card: null,
          box: starRating.getBoundingClientRect(),
          kind: "control",
        });
        continue;
      }
      const card = cardOf(element);
      if (card) {
        if (seenCards.has(card) || card === currentCard) continue;
        seenCards.add(card);
        const primary = primaryFocusable(card);
        if (!primary || primary === active) continue;
        units.push({ el: primary, card, box: card.getBoundingClientRect(), kind: "card" });
      } else {
        if (element === active) continue;
        units.push({ el: element, card: null, box: element.getBoundingClientRect(), kind: "control" });
      }
    }
    return units;
  }

  function pick(origin, units, direction) {
    const index = pickInDirection(
      origin,
      units.map((unit) => unit.box),
      direction,
    );
    return index >= 0 ? units[index] : null;
  }

  /**
   * At the top or bottom of the main content there is no next spatial stop, so
   * take the page itself to the edge instead of leaving the press unconsumed.
   */
  function scrollPageEdge(direction, active) {
    if (direction !== "up" && direction !== "down") return false;
    if (active && regionOf(active) !== "main") return false;
    const scrolling = document.scrollingElement ?? document.documentElement;
    const target = direction === "up" ? 0 : scrolling.scrollHeight;
    window.scrollTo({ top: target, behavior: "smooth" });
    // The app may run its own focus scroll just after this; re-assert the edge
    // once the smooth scroll has had time to settle.
    cancelEdgeScroll();
    edgeScrollTimer = window.setTimeout(() => {
      edgeScrollTimer = null;
      if (Math.abs(window.scrollY - target) > 2) {
        window.scrollTo({ top: target, behavior: "smooth" });
      }
    }, 450);
    updateDebug(`scroll ${direction}: page edge`);
    return true;
  }

  function move(direction) {
    if (!enabled) return false;
    suspendHover();
    lastNavInputAt = performance.now();
    cancelEdgeScroll();
    cancelMenuFocusRestore();
    const rawActive =
      document.activeElement instanceof HTMLElement && document.activeElement !== document.body
        ? document.activeElement
        : null;
    const active = rawActive && !isSkipToContent(rawActive) ? rawActive : null;
    if (keepsArrow(active, direction)) return false;

    const currentCard = active ? cardOf(active) : null;
    const currentStarGroup = active ? starRatingOf(active) : null;
    const currentUnit = active
      ? {
          el: currentStarGroup ?? active,
          card: currentCard,
          box: (currentCard ?? currentStarGroup ?? active).getBoundingClientRect(),
          kind: currentCard ? "card" : "control",
        }
      : null;

    const scope = scopeFor();
    const units = buildUnits(scope, currentCard, active);
    if (units.length === 0) return scrollPageEdge(direction, active);

    let origin;
    let pool = units;
    if (!currentUnit) {
      // Nothing focused yet: come in from the screen edge the arrow points away
      // from, and prefer cards over page chrome.
      const { innerWidth: width, innerHeight: height } = window;
      const x = direction === "right" ? 0 : direction === "left" ? width : width / 2;
      const y = direction === "down" ? 0 : direction === "up" ? height : height / 2;
      origin = { left: x, right: x, top: y, bottom: y };
      pool = units.filter((unit) => {
        const box = unit.box;
        return box.bottom > 0 && box.top < height && box.right > 0 && box.left < width;
      });
      const cards = pool.filter((unit) => unit.card);
      if (cards.length > 0) pool = cards;
    } else {
      origin = currentUnit.box;
      // Left/right on a card stays in that card's visual row while there is
      // another card that way. At the left edge of the content, let Left cross
      // into the sidebar so Home, Search and libraries remain reachable.
      if (currentUnit.card && (direction === "left" || direction === "right")) {
        const row = pool.filter(
          (unit) => unit.card && sameVisualRow(unit.box, currentUnit.box),
        );
        if (pick(origin, row, direction)) {
          pool = row;
        } else if (direction === "left") {
          const sidebar = units.filter((unit) => regionOf(unit.el) === "sidebar");
          if (sidebar.length === 0) return false;
          pool = sidebar;
        } else {
          return false;
        }
      }
    }

    if (!pool.length) return scrollPageEdge(direction, active);

    // Prefer the current landmark (main content or sidebar) so a sideways press
    // does not ping-pong across the layout; fall back when nothing lies that way.
    const currentRegion = active ? regionOf(active) : null;
    if (currentRegion === "main" && (direction === "up" || direction === "down")) {
      const mainPool = pool.filter((unit) => regionOf(unit.el) === "main");
      if (mainPool.length === 0) return scrollPageEdge(direction, active);
      pool = mainPool;
    }
    if (currentRegion === "dialog") {
      const dialogPool = pool.filter((unit) => regionOf(unit.el) === "dialog");
      if (dialogPool.length === 0) return false;
      pool = dialogPool;
    }
    const sameRegion = currentRegion
      ? pool.filter((unit) => regionOf(unit.el) === currentRegion)
      : [];
    const preferred = sameRegion.length > 0 ? sameRegion : pool;
    let next = pick(origin, preferred, direction);
    if (
      !next &&
      preferred !== pool &&
      (currentRegion !== "main" || direction === "left" || direction === "right")
    ) {
      next = pick(origin, pool, direction);
    }
    if (!next) return scrollPageEdge(direction, active);

    next.el.focus({ preventScroll: true });
    revealElement(next.el);
    updateDebug(`move ${direction}: ${describe(next.el)}`);
    return true;
  }

  /** Whether the focused control uses this arrow itself: a caret, a list, a slider. */
  function keepsArrow(element, direction) {
    if (!(element instanceof HTMLElement)) return false;
    if (element.isContentEditable) return true;
    if (element instanceof HTMLTextAreaElement || element instanceof HTMLSelectElement) return true;
    if (element instanceof HTMLInputElement) {
      if (
        element.type === "checkbox" ||
        element.type === "radio" ||
        element.type === "button" ||
        element.type === "submit" ||
        element.type === "reset" ||
        element.type === "file" ||
        element.type === "color"
      ) {
        return false;
      }
      return direction === "left" || direction === "right" || element.type === "range";
    }
    return false;
  }

  function editsText(element) {
    if (!(element instanceof HTMLElement)) return false;
    if (element.isContentEditable) return true;
    if (element instanceof HTMLTextAreaElement || element instanceof HTMLSelectElement) return true;
    if (element instanceof HTMLInputElement) {
      return !(
        element.type === "checkbox" ||
        element.type === "radio" ||
        element.type === "button" ||
        element.type === "submit" ||
        element.type === "reset" ||
        element.type === "file" ||
        element.type === "color" ||
        element.type === "range"
      );
    }
    return false;
  }

  function modalOpen() {
    return document.querySelector(MODAL) !== null;
  }

  function inPlayerRoute() {
    return window.location.pathname.startsWith("/watch/");
  }

  function playerUiOpen() {
    return Boolean(
      document.querySelector(
        'dialog[open], [role="dialog"][data-state="open"], [role="alertdialog"][data-state="open"], [role="menu"][data-state="open"], [data-player-menu], .player-menu-surface',
      ),
    );
  }

  function activeIsClickable() {
    const active = document.activeElement;
    return Boolean(
      active instanceof HTMLElement &&
        active.matches(
          'a[href], button, input, select, textarea, summary, [role="button"], [role="link"], [role="menuitem"], [role="option"], [role="tab"], [role="checkbox"], [role="switch"], [role="radio"], [role="slider"]',
        ),
    );
  }

  /**
   * A = Enter normally. In the player, Enter has no playback meaning; the
   * app listens for Space there. Synthesize one so A pauses/resumes.
   */
  function togglePlayback() {
    if (syntheticSpace) return;
    syntheticSpace = true;
    try {
      // Dispatch on the body: a synthetic Space on a focused <button> can also
      // activate that button, toggling playback twice.
      const target = document.body;
      const init = { key: " ", code: "Space", bubbles: true, cancelable: true };
      target.dispatchEvent(new KeyboardEvent("keydown", init));
      target.dispatchEvent(new KeyboardEvent("keyup", init));
      updateDebug("player: toggle play/pause");
    } finally {
      syntheticSpace = false;
    }
  }

  function pausePlaybackForAppMenu() {
    appMenuPausedPlayback = false;
    if (!inPlayerRoute()) return;
    const video = document.querySelector("video");
    if (!(video instanceof HTMLVideoElement) || video.paused) return;
    appMenuPausedPlayback = true;
    togglePlayback();
  }

  function resumePlaybackAfterAppMenu() {
    if (!appMenuPausedPlayback) return;
    appMenuPausedPlayback = false;
    if (!inPlayerRoute()) return;
    const video = document.querySelector("video");
    if (video instanceof HTMLVideoElement && video.paused) togglePlayback();
  }

  /**
   * Runs before the app's own handlers. Two controls otherwise trap the
   * arrows: the carousel viewport scrolls for keys bubbling from its cards,
   * and a star rating handles all four arrows to change the score.
   */
  function onKeyDownCapture(event) {
    if (
      !enabled ||
      inBack ||
      syntheticSpace ||
      systemOverlayActive ||
      event.defaultPrevented ||
      event.isComposing
    ) {
      return;
    }
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    const active =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    if (!active) return;
    const starRating = starRatingOf(
      event.target instanceof Element ? event.target : active,
    );

    if (starRating) {
      if (starEditGroup === starRating) {
        // In edit mode the star-rating component handles the arrows itself:
        // Left/Right step the score. Do not let Enter/Space click the radio
        // and accidentally clear the selected score.
        if (event.key === "Enter" || event.key === " ") {
          event.preventDefault();
          event.stopPropagation();
        }
        return;
      }
      const starDirection = KEY_DIRECTION[event.key];
      if (starDirection) {
        event.preventDefault();
        event.stopPropagation();
        move(starDirection);
        return;
      }
      if (event.key === "Enter") {
        event.preventDefault();
        event.stopPropagation();
        enterStarEdit(starRating);
        return;
      }
    }

    const direction = KEY_DIRECTION[event.key];
    if (!direction) return;

    // A focused card inside a carousel: move focus, never scroll the row.
    // The viewport keeps its own arrow scrolling only when it is itself the
    // focused element.
    const viewport = active.closest(".embla__viewport");
    if (
      viewport &&
      viewport !== active &&
      (direction === "left" || direction === "right") &&
      !keepsArrow(active, direction)
    ) {
      move(direction);
      event.preventDefault();
      event.stopPropagation();
    }
  }

  /**
   * The first card in visual order on Home. DOM order is usually enough, but
   * sorting by position keeps Continue Watching ahead of a later row when both
   * render in the same tick.
   */
  function focusHomeCard() {
    const scope = document.querySelector("main") ?? document;
    const cards = Array.from(scope.querySelectorAll(CARD_SELECTOR))
      .filter(isVisible)
      .map((element) => ({ element, box: element.getBoundingClientRect() }))
      .filter(({ box }) => box.width > 0 && box.height > 0)
      .sort((a, b) => a.box.top - b.box.top || a.box.left - b.box.left);
    const target = cards.length > 0 ? primaryFocusable(cards[0].element) : null;
    if (target && target !== document.activeElement) {
      target.focus({ preventScroll: true });
      target.addEventListener(
        "focusout",
        (event) => {
          if (!event.relatedTarget) homeFocusAborted = true;
        },
        { once: true },
      );
      target.scrollIntoView({ block: "nearest", inline: "nearest", behavior: "smooth" });
    }
    return target;
  }

  /**
   * Give a newly opened route a sensible starting focus. Home starts on the
   * first card; a title page starts on Play. Without this the first D-pad press
   * arrives with nothing focused and can land on a star, favorite or the
   * sidebar instead of the primary action.
   */
  function focusRoutePrimary() {
    if (!enabled) return false;
    const path = window.location.pathname;
    if (path !== "/" && !path.startsWith("/item/") && !path.startsWith("/watch/")) return false;
    const active = document.activeElement;
    if (path.startsWith("/watch/")) {
      const play =
        document.querySelector(".hud-play-btn") ??
        Array.from(document.querySelectorAll("button")).find((button) =>
          /^(play|pause)$/i.test(button.getAttribute("aria-label") ?? ""),
        );
      if (!(play instanceof HTMLElement) || !isVisible(play)) return false;
      if (active !== play) play.focus({ preventScroll: true });
      return true;
    }
    if (active instanceof HTMLElement && active !== document.body && active.isConnected) {
      return false;
    }

    if (path.startsWith("/item/")) {
      const scope = document.querySelector("main") ?? document;
      const controls = Array.from(scope.querySelectorAll(INTERACTIVE_SELECTOR))
        .filter(isVisible)
        .filter((element) => !isSkipToContent(element));
      const play = controls.find((element) =>
        /^play\b/i.test((element.textContent ?? "").trim()),
      );
      const target = play ?? controls.find((element) => element.matches("button, a[href]"));
      target?.focus({ preventScroll: true });
      return Boolean(target);
    }

    return Boolean(focusHomeCard());
  }

  function watchRouteFocus() {
    let lastPath = window.location.pathname;
    let attempts = 0;
    let homeFocusStart = performance.now();
    let homeFocusUntil = homeFocusStart + 10000;
    let homeFocusTarget = null;
    let homeSettled = false;
    setInterval(() => {
      const now = performance.now();
      const path = window.location.pathname;
      if (path !== lastPath) {
        lastPath = path;
        attempts = 0;
        homeFocusStart = now;
        homeFocusUntil = now + 10000;
        homeFocusTarget = null;
        homeSettled = false;
        homeFocusAborted = false;
      }
      if (path === "/") {
        if (homeFocusAborted || now > homeFocusUntil || now - homeFocusStart < 700) return;
        if (modalOpen()) return;
        if (!homeSettled) {
          window.scrollTo({ top: 0, behavior: "auto" });
          homeSettled = true;
          return;
        }
        const active = document.activeElement;
        const usableActive =
          active instanceof HTMLElement && active !== document.body && !isSkipToContent(active)
            ? active
            : null;
        if (usableActive && usableActive !== homeFocusTarget) {
          // Silo can autofocus its own first card before this route pass runs.
          // Override that at launch, but not after the user has started moving.
          const appAutoFocus =
            Boolean(cardOf(usableActive)) && now - lastNavInputAt > 1200;
          if (!appAutoFocus) {
            homeFocusUntil = 0;
            return;
          }
        }
        const target = focusHomeCard();
        if (target) homeFocusTarget = target;
        return;
      }
      if (!path.startsWith("/item/") && !path.startsWith("/watch/")) return;
      if (attempts > 24) return;
      if (focusRoutePrimary()) attempts = 25;
      else attempts += 1;
    }, 250);
  }

  function appMenu() {
    return document.getElementById("silo-deck-menu");
  }

  function closeAppMenu({ resumePlayback = true } = {}) {
    const target = menuReturnFocus;
    menuReturnFocus = null;
    appMenuSelection = null;
    if (appMenuUpdatePoll) {
      window.clearInterval(appMenuUpdatePoll);
      appMenuUpdatePoll = null;
    }
    appMenu()?.remove();
    if (resumePlayback) resumePlaybackAfterAppMenu();
    else appMenuPausedPlayback = false;
    restoreMenuFocus(target);
    updateDebug("app menu: closed");
  }

  function setUpdateButtonState(button, state) {
    button.hidden = false;
    button.disabled = false;
    button.title = "";
    button.dataset.updateMode = "check";
    switch (state?.status) {
      case "available":
        button.textContent = `Update to v${state.version} & Restart`;
        button.dataset.updateMode = "apply";
        break;
      case "checking":
        button.textContent = "Checking for updates…";
        button.disabled = true;
        break;
      case "downloading":
        button.textContent = `Downloading v${state.version}…`;
        button.disabled = true;
        button.dataset.updateMode = "apply";
        break;
      case "installing":
        button.textContent = "Installing update…";
        button.disabled = true;
        button.dataset.updateMode = "apply";
        break;
      case "restarting":
        button.textContent = "Restarting…";
        button.disabled = true;
        button.dataset.updateMode = "apply";
        break;
      case "uptodate":
        button.textContent = `Up to date (v${state.currentVersion})`;
        button.disabled = true;
        break;
      case "error":
        button.textContent = "Check for updates";
        button.title = state.error || "";
        break;
      default:
        button.textContent = "Check for updates";
    }
    if (button.disabled && document.activeElement === button) {
      appMenu()?.querySelector('button[data-action="resume"]')?.focus();
    }
  }

  async function refreshUpdateButton() {
    const overlay = appMenu();
    if (!overlay) return;
    const button = overlay.querySelector('button[data-action="update"]');
    if (!(button instanceof HTMLButtonElement)) return;
    const updates = window.siloDeck?.updates;
    if (!updates) {
      button.hidden = true;
      return;
    }
    try {
      const state = await updates.getState();
      if (overlay.isConnected) setUpdateButtonState(button, state);
    } catch (error) {
      if (overlay.isConnected) {
        setUpdateButtonState(button, { status: "error", error: String(error) });
      }
    }
  }

  async function handleUpdateClick(button) {
    const updates = window.siloDeck?.updates;
    if (!updates || button.disabled) return;
    if (button.dataset.updateMode === "apply") {
      button.disabled = true;
      button.textContent = "Starting update…";
      await updates.apply();
    } else {
      button.disabled = true;
      button.textContent = "Checking for updates…";
      await updates.check();
    }
    await refreshUpdateButton();
  }

  function toggleAppMenu() {
    if (!window.siloDeck?.isApp) return false;
    if (appMenu()) {
      closeAppMenu();
      return true;
    }
    if (playerMenu()) closePlayerMenu();
    cancelMenuFocusRestore();
    pausePlaybackForAppMenu();
    const active = document.activeElement;
    menuReturnFocus =
      active instanceof HTMLElement && active !== document.body ? active : null;
    const overlay = document.createElement("div");
    overlay.id = "silo-deck-menu";
    overlay.className = "silo-deck-overlay";
    overlay.setAttribute("role", "dialog");
    overlay.setAttribute("data-state", "open");
    overlay.setAttribute("aria-label", "Sciopticon menu");
    overlay.innerHTML = `
      <div class="silo-deck-menu-panel">
        <h2>Sciopticon</h2>
        <p>Resume watching, check for updates, point at another server, or exit.</p>
        <button type="button" data-action="resume">Resume</button>
        <button type="button" data-action="update" hidden>Check for updates</button>
        <button type="button" data-action="setup">Change server</button>
        <button type="button" data-action="exit">Exit Sciopticon</button>
      </div>`;
    overlay.addEventListener("focusin", (event) => {
      if (event.target instanceof HTMLElement && event.target.matches("button[data-action]")) {
        appMenuSelection = event.target;
      }
    });
    overlay.addEventListener("keydown", (event) => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      event.stopPropagation();
      closeAppMenu();
    });
    overlay.addEventListener("click", (event) => {
      event.stopPropagation();
      const button = event.target.closest?.("button[data-action]");
      if (!button) return;
      if (button.dataset.action === "resume") {
        closeAppMenu();
      } else if (button.dataset.action === "update") {
        void handleUpdateClick(button);
      } else if (button.dataset.action === "setup") {
        closeAppMenu({ resumePlayback: false });
        window.siloDeck?.openSetup?.();
      } else if (button.dataset.action === "exit") {
        window.siloDeck?.exit?.();
      }
    });
    document.body.appendChild(overlay);
    const resume = overlay.querySelector('button[data-action="resume"]');
    resume?.focus();
    appMenuSelection = resume;
    void refreshUpdateButton();
    if (appMenuUpdatePoll) window.clearInterval(appMenuUpdatePoll);
    appMenuUpdatePoll = window.setInterval(() => {
      if (!appMenu()) {
        window.clearInterval(appMenuUpdatePoll);
        appMenuUpdatePoll = null;
        return;
      }
      void refreshUpdateButton();
    }, 500);
    updateDebug("app menu: opened");
    return true;
  }

  function playerMenu() {
    return document.getElementById("silo-deck-player-menu");
  }

  function closePlayerMenu() {
    const target = playerMenuReturnFocus;
    playerMenuReturnFocus = null;
    playerMenuSelection = null;
    playerMenu()?.remove();
    restoreMenuFocus(target);
    updateDebug("player menu: closed");
  }

  function clickPlayerControl(pattern) {
    cancelMenuFocusRestore();
    const find = () =>
      Array.from(document.querySelectorAll("button")).find((candidate) => {
        const label = (candidate.getAttribute("aria-label") || candidate.textContent || "")
          .trim()
          .replace(/\s+/g, " ");
        return pattern.test(label);
      });
    const button = find();
    if (!button) return false;
    const surface = document.querySelector(".player-hud, video");
    if (surface) {
      const point = { bubbles: true, clientX: window.innerWidth / 2, clientY: window.innerHeight / 2 };
      surface.dispatchEvent(new MouseEvent("mousemove", point));
      surface.dispatchEvent(new PointerEvent("pointermove", point));
    }
    button.click();
    // The OSD may still be fading in; retry once if no app player panel opened.
    window.setTimeout(() => {
      if (document.querySelector(".player-menu-surface")) return;
      const retry = find();
      if (retry?.isConnected) retry.click();
    }, 300);
    return true;
  }

  function togglePlayerMenu() {
    if (!inPlayerRoute()) return false;
    if (playerMenu()) {
      closePlayerMenu();
      return true;
    }
    if (appMenu()) closeAppMenu();
    cancelMenuFocusRestore();
    const active = document.activeElement;
    playerMenuReturnFocus =
      active instanceof HTMLElement && active !== document.body ? active : null;
    const overlay = document.createElement("div");
    overlay.id = "silo-deck-player-menu";
    overlay.className = "silo-deck-overlay";
    overlay.setAttribute("role", "dialog");
    overlay.setAttribute("data-state", "open");
    overlay.setAttribute("aria-label", "Player settings");
    overlay.innerHTML = `
      <div class="silo-deck-menu-panel">
        <h2>Player</h2>
        <p>Playback, seeking and track settings.</p>
        <button type="button" data-player-action="toggle">Play / Pause</button>
        <button type="button" data-player-action="back">Back 10 seconds</button>
        <button type="button" data-player-action="forward">Forward 30 seconds</button>
        <button type="button" data-player-action="audio">Audio tracks</button>
        <button type="button" data-player-action="subs">Subtitles</button>
        <button type="button" data-player-action="settings">Playback settings</button>
        <button type="button" data-player-action="close">Close</button>
      </div>`;
    overlay.addEventListener("focusin", (event) => {
      if (
        event.target instanceof HTMLElement &&
        event.target.matches("button[data-player-action]")
      ) {
        playerMenuSelection = event.target;
      }
    });
    overlay.addEventListener("keydown", (event) => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      event.stopPropagation();
      closePlayerMenu();
    });
    overlay.addEventListener("click", (event) => {
      event.stopPropagation();
      const button = event.target.closest?.("button[data-player-action]");
      if (!button) return;
      const action = button.dataset.playerAction;
      if (action === "toggle") {
        togglePlayback();
        closePlayerMenu();
      } else if (action === "back") {
        playerSkip("left");
        closePlayerMenu();
      } else if (action === "forward") {
        playerSkip("right");
        closePlayerMenu();
      } else if (action === "audio") {
        closePlayerMenu();
        window.setTimeout(() => clickPlayerControl(/^Audio tracks/i), 50);
      } else if (action === "subs") {
        closePlayerMenu();
        window.setTimeout(() => clickPlayerControl(/^Subtitles/i), 50);
      } else if (action === "settings") {
        closePlayerMenu();
        window.setTimeout(() => clickPlayerControl(/^Playback settings/i), 50);
      } else if (action === "close") {
        closePlayerMenu();
      }
    });
    document.body.appendChild(overlay);
    const first = overlay.querySelector("button[data-player-action]");
    first?.focus();
    playerMenuSelection = first;
    updateDebug("player menu: opened");
    return true;
  }

  function goBack() {
    if (inBack) return;
    inBack = true;
    try {
      if (starEditGroup) {
        exitStarEdit(true);
        return;
      }
      if (playerMenu()) {
        closePlayerMenu();
        return;
      }
      if (appMenu()) {
        closeAppMenu();
        return;
      }
      const nativeDialog = document.querySelector("dialog[open]");
      if (nativeDialog) {
        nativeDialog.close();
        return;
      }
      const hadModal = modalOpen() || playerUiOpen();
      const target = document.activeElement ?? document.body;
      const unclaimed = target.dispatchEvent(
        new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }),
      );
      if (unclaimed && !hadModal && window.history.length > 1) window.history.back();
    } finally {
      inBack = false;
    }
  }

  function onKeyDown(event) {
    if (
      inBack ||
      syntheticSpace ||
      systemOverlayActive ||
      event.defaultPrevented ||
      event.isComposing
    ) {
      return;
    }
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    // A real keyboard (including Steam Input's keyboard mapping) pauses the
    // gamepad bridge for a moment so the same press is not handled twice.
    if (event.isTrusted) lastHumanKeyAt = performance.now();

    if (event.key === "F8") {
      enabled = !enabled;
      document.documentElement.dataset.siloTvNav = enabled ? "on" : "off";
      console.info(`[silo-tvnav] ${enabled ? "enabled" : "disabled"}`);
      event.preventDefault();
      return;
    }

    if (event.key === "F9") {
      gamepadEnabled = !gamepadEnabled;
      console.info(`[silo-tvnav] gamepad ${gamepadEnabled ? "enabled" : "disabled"}`);
      event.preventDefault();
      return;
    }

    if (event.key === "F10" && window.siloDeck?.isApp) {
      event.preventDefault();
      toggleAppMenu();
      return;
    }

    if (!enabled) return;

    // Close our own menus before treating Escape as page navigation.
    if (event.key === "Escape" && (appMenu() || playerMenu())) {
      event.preventDefault();
      goBack();
      return;
    }

    // Let the browser close a native modal dialog with its own Escape default.
    if (event.key === "Escape" && document.querySelector("dialog[open]")) return;

    // A = Enter normally. In the player, with no open menu and no focused
    // control, Enter is a play/pause request; the player listens for Space.
    if (event.key === "Enter" && inPlayerRoute() && !playerUiOpen() && !activeIsClickable()) {
      event.preventDefault();
      event.stopPropagation();
      togglePlayback();
      return;
    }

    if (event.keyCode === WEBOS_BACK_KEYCODE || BACK_KEYS.has(event.key)) {
      if (editsText(document.activeElement)) {
        if (event.key === "Escape" || event.key === "GoBack" || event.key === "BrowserBack") {
          document.activeElement.blur();
          event.preventDefault();
        }
        return;
      }
      event.preventDefault();
      goBack();
      return;
    }

    const direction = KEY_DIRECTION[event.key];
    if (direction && move(direction)) event.preventDefault();
  }

  function passClosedPopupButton(event) {
    if (!enabled || inBack || event.defaultPrevented || event.isComposing) return;
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    const direction = KEY_DIRECTION[event.key];
    if (!direction || !document.activeElement?.matches(CLOSED_POPUP_BUTTON)) return;
    if (move(direction)) {
      event.preventDefault();
      event.stopPropagation();
    }
  }

  function describe(element) {
    if (!element) return "none";
    if (element === document.body) return `${regionOf(element) ?? "?"}/body`;
    const card = cardOf(element);
    const target = card ?? element;
    const label = (target.getAttribute("aria-label") || target.textContent || "")
      .trim()
      .replace(/\s+/g, " ")
      .slice(0, 72);
    return `${regionOf(element) ?? "?"}/${card ? "card" : element.tagName.toLowerCase()} ${label}`;
  }

  function updateDebug(line) {
    if (!debugEl) return;
    const active = document.activeElement;
    debugEl.textContent = [
      `focus: ${describe(active)}`,
      `pad: ${gamepadConnected ? (gamepadEnabled ? "on" : "off") : "none"}`,
      line ?? "",
      "F8: nav · F9: pad · ?tvnav=off",
    ]
      .filter(Boolean)
      .join("\n");
  }

  function installDebug() {
    if (!debug || debugEl) return;
    debugEl = document.createElement("div");
    debugEl.id = "silo-tvnav-debug";
    debugEl.style.cssText = [
      "position:fixed",
      "left:8px",
      "bottom:8px",
      "z-index:2147483647",
      "max-width:70vw",
      "padding:8px 10px",
      "border-radius:8px",
      "background:rgba(0,0,0,.86)",
      "color:#9fe3a7",
      "font:12px/1.4 ui-monospace,monospace",
      "white-space:pre-wrap",
      "pointer-events:none",
      "box-shadow:0 0 0 1px rgba(255,255,255,.25)",
    ].join(";");
    document.body?.appendChild(debugEl);
    document.addEventListener("focusin", () => updateDebug(), true);
    updateDebug();
  }

  function looksLikeSilo() {
    if (forced) return true;
    if (document.title.trim().startsWith("Silo")) return true;
    return Boolean(document.querySelector('link[rel="manifest"][href$="site.webmanifest"]'));
  }

  const PAD_DIRECTION_KEYS = {
    up: ["ArrowUp", "ArrowUp"],
    down: ["ArrowDown", "ArrowDown"],
    left: ["ArrowLeft", "ArrowLeft"],
    right: ["ArrowRight", "ArrowRight"],
  };
  const gamepadButtonsHeld = { 0: false, 1: false, start: false, view: false };

  function gamepadKey(key, code, down) {
    const target = document.activeElement ?? document.body;
    target.dispatchEvent(
      new KeyboardEvent(down ? "keydown" : "keyup", {
        key,
        code,
        bubbles: true,
        cancelable: true,
      }),
    );
  }

  function releaseGamepadDirection() {
    if (!gamepadHeldDirection) return;
    const [key, code] = PAD_DIRECTION_KEYS[gamepadHeldDirection];
    gamepadKey(key, code, false);
    gamepadHeldDirection = null;
  }

  function releaseGamepadButtons() {
    gamepadButtonsHeld[0] = false;
    gamepadButtonsHeld[1] = false;
    gamepadButtonsHeld.start = false;
    gamepadButtonsHeld.view = false;
  }

  function setSystemOverlayActive(active) {
    systemOverlayActive = Boolean(active);
    if (!systemOverlayActive) return;
    releaseGamepadDirection();
    releaseGamepadButtons();
    setScrollVelocity(0, 0);
    leftSeekDirection = null;
    updateDebug("input paused: Steam overlay");
  }

  /** A: activate the focused control, or play/pause in the player. */
  function gamepadActivate() {
    cancelMenuFocusRestore();
    const overlay = playerMenu() ?? appMenu();
    if (overlay) {
      const selected =
        overlay === playerMenu() ? playerMenuSelection : appMenuSelection;
      const target =
        selected instanceof HTMLElement &&
        selected.isConnected &&
        overlay.contains(selected) &&
        !selected.disabled
          ? selected
          : overlay.querySelector("button:not([disabled]):not([hidden])");
      if (target) {
        target.focus();
        target.click();
        updateDebug(`pad A: menu ${describe(target)}`);
        return;
      }
    }
    const active = document.activeElement;
    const activeStarRating = active instanceof HTMLElement ? starRatingOf(active) : null;
    if (activeStarRating) {
      if (active === activeStarRating) {
        enterStarEdit(activeStarRating);
        updateDebug("pad A: edit stars");
      } else {
        // Stars are already in edit mode: A must not click a radio and clear
        // the rating chosen with Left/Right. B returns to the rating pill.
        updateDebug("pad A: star edit");
      }
      return;
    }
    const playPauseLabel = (
      active instanceof HTMLElement
        ? active.getAttribute("aria-label") ?? active.textContent ?? ""
        : ""
    )
      .trim()
      .replace(/\s+/g, " ");
    const playPause =
      active instanceof HTMLElement &&
      (active.classList.contains("hud-play-btn") ||
        /^(play|pause)$/i.test(playPauseLabel));
    if (inPlayerRoute() && !playerUiOpen() && (!activeIsClickable() || playPause)) {
      togglePlayback();
      updateDebug(playPause ? "pad A: play/pause button" : "pad A: play/pause");
      return;
    }
    if (active instanceof HTMLElement) {
      active.click();
      updateDebug(`pad A: click ${describe(active)}`);
    } else if (inPlayerRoute() && !playerUiOpen()) {
      togglePlayback();
      updateDebug("pad A: play/pause");
    }
  }

  /** B: close the keyboard if it is open, otherwise go back. */
  function gamepadBack() {
    const active = document.activeElement;
    if (editsText(active)) {
      active.blur();
      updateDebug("pad B: blur text field");
      return;
    }
    goBack();
    updateDebug("pad B: back");
  }

  function nearestScrollable(element, axis) {
    const overflow = axis === "x" ? "overflowX" : "overflowY";
    const size = axis === "x" ? "scrollWidth" : "scrollHeight";
    const client = axis === "x" ? "clientWidth" : "clientHeight";
    for (let node = element; node && node !== document.documentElement; node = node.parentElement) {
      const style = getComputedStyle(node);
      if (
        node[size] > node[client] + 1 &&
        (style[overflow] === "auto" || style[overflow] === "scroll" || style[overflow] === "hidden")
      ) {
        return node;
      }
    }
    return document.scrollingElement ?? document.documentElement;
  }

  function scrollContainerFor(axis) {
    const active = document.activeElement;
    if (active instanceof HTMLElement) return nearestScrollable(active, axis);
    return document.scrollingElement ?? document.documentElement;
  }

  function scrollByAxis(axis, amount) {
    if (!amount) return;
    if (axis === "x") {
      const active = document.activeElement;
      const viewport =
        active instanceof HTMLElement ? active.closest(".embla__viewport") : null;
      if (viewport) {
        scrollCarouselBy(viewport, amount);
        return;
      }
    }
    const target = scrollContainerFor(axis);
    if (target === (document.scrollingElement ?? document.documentElement)) {
      window.scrollBy(axis === "x" ? amount : 0, axis === "y" ? amount : 0);
    } else if (axis === "x") {
      target.scrollLeft += amount;
    } else {
      target.scrollTop += amount;
    }
  }

  function analogScrollFrame() {
    if (!scrollVelocityX && !scrollVelocityY) {
      scrollFrame = 0;
      return;
    }
    scrollByAxis("x", scrollVelocityX);
    scrollByAxis("y", scrollVelocityY);
    scrollFrame = window.requestAnimationFrame(analogScrollFrame);
  }

  function setScrollVelocity(x, y) {
    if (x || y) suspendHover();
    scrollVelocityX = x;
    scrollVelocityY = y;
    if ((x || y) && !scrollFrame) {
      scrollFrame = window.requestAnimationFrame(analogScrollFrame);
    } else if (!x && !y && scrollFrame) {
      window.cancelAnimationFrame(scrollFrame);
      scrollFrame = 0;
    }
  }

  function stickScroll(value) {
    const magnitude = Math.abs(value);
    if (magnitude <= SCROLL_DEADZONE) return 0;
    const normalized = (magnitude - SCROLL_DEADZONE) / (1 - SCROLL_DEADZONE);
    return Math.sign(value) * Math.pow(normalized, 1.5);
  }

  function readGamepadDirection(pad) {
    const b = pad.buttons;
    if (b[12]?.pressed) return "up";
    if (b[13]?.pressed) return "down";
    if (b[14]?.pressed) return "left";
    if (b[15]?.pressed) return "right";
    // Some backends expose a D-pad hat as axes 6/7 instead of buttons.
    const hatX = pad.axes[6] ?? 0;
    const hatY = pad.axes[7] ?? 0;
    if (hatY < -0.5) return "up";
    if (hatY > 0.5) return "down";
    if (hatX < -0.5) return "left";
    if (hatX > 0.5) return "right";
    // Right stick moves focus; left stick is handled by the scroll loop.
    const x = pad.axes[2] ?? 0;
    const y = pad.axes[3] ?? 0;
    if (Math.abs(x) > Math.abs(y) && Math.abs(x) > 0.55) return x < 0 ? "left" : "right";
    if (Math.abs(y) > 0.55) return y < 0 ? "up" : "down";
    return null;
  }

  /** Left/right in the player seeks with the same shortcuts as the OSD buttons. */
  function playerSkip(direction) {
    const key = direction === "left" ? "ArrowLeft" : "ArrowRight";
    const init = { key, code: key, bubbles: true, cancelable: true };
    document.body.dispatchEvent(new KeyboardEvent("keydown", init));
    document.body.dispatchEvent(new KeyboardEvent("keyup", init));
    updateDebug(`pad ${direction}: seek`);
  }

  function rawToGamepad(raw) {
    if (!raw?.connected) return null;
    return {
      id: raw.id || "raw-gamepad",
      index: 0,
      connected: true,
      timestamp: raw.timestamp || Date.now(),
      mapping: "standard",
      buttons: (raw.buttons ?? []).map((pressed) => ({
        pressed: Boolean(pressed),
        touched: false,
        value: pressed ? 1 : 0,
      })),
      axes: raw.axes ?? [],
    };
  }

  function gamepadTick() {
    const pads = navigator.getGamepads ? Array.from(navigator.getGamepads()) : [];
    const pad =
      rawToGamepad(rawGamepadState) ??
      pads.find((candidate) => candidate && candidate.connected) ??
      null;
    if (!pad) {
      releaseGamepadDirection();
      releaseGamepadButtons();
      setScrollVelocity(0, 0);
      leftSeekDirection = null;
      gamepadConnected = false;
      return;
    }
    gamepadConnected = true;

    if (!gamepadEnabled || systemOverlayActive) {
      releaseGamepadDirection();
      releaseGamepadButtons();
      setScrollVelocity(0, 0);
      leftSeekDirection = null;
      return;
    }

    if (
      pad.buttons.some((button) => Boolean(button?.pressed)) ||
      (pad.axes ?? []).some((axis) => Math.abs(axis ?? 0) > SCROLL_DEADZONE)
    ) {
      suspendHover();
    }

    // Steam Input can also deliver the same press as keyboard events. When a
    // real keyboard event just arrived, the gamepad steps aside for a moment.
    const now = performance.now();
    if (now - lastHumanKeyAt < 250) {
      releaseGamepadDirection();
      setScrollVelocity(0, 0);
      leftSeekDirection = null;
      return;
    }

    // A = activate, B = back. Edge-triggered; no repeat.
    for (const index of [0, 1]) {
      const down = Boolean(pad.buttons[index]?.pressed);
      if (down === gamepadButtonsHeld[index]) continue;
      gamepadButtonsHeld[index] = down;
      if (!down) continue;
      if (index === 0) gamepadActivate();
      else gamepadBack();
    }

    // Chrome reports a virtual Xbox pad's Start as 10; a Deck's Steam pad
    // normally reports Start as 9. Treat either as the app menu.
    const startDown = Boolean(pad.buttons[9]?.pressed || pad.buttons[10]?.pressed);
    if (startDown !== gamepadButtonsHeld.start) {
      gamepadButtonsHeld.start = startDown;
      if (startDown) toggleAppMenu();
    }

    // The Deck's View button (two-screens icon) opens the player settings menu.
    // Chrome reports the rig's BTN_SELECT as 16; a standard Xbox/Deck pad uses 8.
    const viewDown = Boolean(pad.buttons[8]?.pressed || pad.buttons[16]?.pressed);
    if (viewDown !== gamepadButtonsHeld.view) {
      gamepadButtonsHeld.view = viewDown;
      if (viewDown) togglePlayerMenu();
    }

    // Left stick scrolls. In the player, horizontal left stick seeks instead
    // of trying to scroll the page behind the video.
    const leftX = pad.axes[0] ?? 0;
    const leftY = pad.axes[1] ?? 0;
    const leftSeek =
      inPlayerRoute() &&
      !playerUiOpen() &&
      Math.abs(leftX) > Math.abs(leftY) &&
      Math.abs(leftX) > 0.55
        ? leftX < 0
          ? "left"
          : "right"
        : null;
    if (leftSeek) {
      setScrollVelocity(0, 0);
      if (leftSeek !== leftSeekDirection) {
        leftSeekDirection = leftSeek;
        playerSkip(leftSeek);
        leftSeekNextRepeat = now + 500;
      } else if (now >= leftSeekNextRepeat) {
        playerSkip(leftSeek);
        leftSeekNextRepeat = now + 500;
      }
    } else {
      leftSeekDirection = null;
      if (inPlayerRoute() || modalOpen()) {
        setScrollVelocity(0, 0);
      } else {
        setScrollVelocity(
          stickScroll(leftX) * SCROLL_SPEED_X,
          stickScroll(leftY) * SCROLL_SPEED_Y,
        );
      }
    }

    const direction = readGamepadDirection(pad);
    const seeking =
      inPlayerRoute() &&
      !playerUiOpen() &&
      (direction === "left" || direction === "right");
    if (seeking) {
      if (direction !== gamepadHeldDirection) {
        releaseGamepadDirection();
        playerSkip(direction);
        gamepadHeldDirection = direction;
        gamepadNextRepeat = now + 500;
      } else if (now >= gamepadNextRepeat) {
        playerSkip(direction);
        gamepadNextRepeat = now + 500;
      }
      return;
    }

    if (direction !== gamepadHeldDirection) {
      releaseGamepadDirection();
      if (direction) {
        const [key, code] = PAD_DIRECTION_KEYS[direction];
        gamepadKey(key, code, true);
        gamepadHeldDirection = direction;
        gamepadNextRepeat = now + 420;
      }
    } else if (direction && now >= gamepadNextRepeat) {
      const [key, code] = PAD_DIRECTION_KEYS[direction];
      gamepadKey(key, code, true);
      gamepadNextRepeat = now + 110;
    }
  }

  function startGamepad() {
    if (params.get("tvnav") === "nopad") {
      gamepadEnabled = false;
      return;
    }
    window.addEventListener("gamepadconnected", () => {
      gamepadConnected = true;
      updateDebug("gamepad connected");
    });
    window.addEventListener("gamepaddisconnected", () => {
      gamepadConnected = false;
      releaseGamepadDirection();
      releaseGamepadButtons();
      setScrollVelocity(0, 0);
      leftSeekDirection = null;
      updateDebug("gamepad disconnected");
    });
    setInterval(gamepadTick, 50);
  }

  function addFocusStyle() {    if (document.getElementById("silo-tvnav-style")) return;
    const style = document.createElement("style");
    style.id = "silo-tvnav-style";
    style.textContent = [
      // Lift the whole tile, but draw the ring as an overlay on the artwork so
      // no card image can paint over it.
      'html[data-silo-tv-nav="on"] .media-card:focus-within,',
      'html[data-silo-tv-nav="on"] .media-card-longpress:focus-within,',
      'html[data-silo-tv-nav="on"] [class~="group/card"]:focus-within {',
      "  transform: translateY(-2px) scale(1.02);",
      "  box-shadow: 0 12px 32px rgba(0, 0, 0, .45);",
      "  transition: transform 140ms ease-out, box-shadow 140ms ease-out;",
      "  z-index: 2;",
      "}",
      'html[data-silo-tv-nav="on"] .media-card:focus-within [class~="group/media"]::after,',
      'html[data-silo-tv-nav="on"] .media-card-longpress:focus-within [class~="group/media"]::after,',
      'html[data-silo-tv-nav="on"] [class~="group/card"]:focus-within [class~="group/media"]::after {',
      '  content: "";',
      "  position: absolute;",
      "  inset: 0;",
      "  z-index: 30;",
      "  border: 3px solid #fff;",
      "  border-radius: 14px;",
      "  box-shadow: 0 0 0 1px rgba(0, 0, 0, .7);",
      "  pointer-events: none;",
      "}",
      'html[data-silo-tv-nav="on"] .media-card :focus,',
      'html[data-silo-tv-nav="on"] .media-card-longpress :focus,',
      'html[data-silo-tv-nav="on"] [class~="group/card"] :focus {',
      "  outline: none !important;",
      "}",
      // Everything else keeps the strong ring, with a dark halo so it reads
      // over bright artwork and the player OSD. Use :focus, not :focus-visible:
      // route focus and gamepad focus are programmatic, and the Deck may not
      // classify them as keyboard focus.
      'html[data-silo-tv-nav="on"] :focus:not(body):not(html) {',
      "  outline: 3px solid #fff !important;",
      "  outline-offset: 2px !important;",
      "  box-shadow: 0 0 0 4px rgba(0, 0, 0, .55);",
      "  transition: outline-color 120ms ease-out, box-shadow 120ms ease-out;",
      "}",
      ".silo-deck-overlay {",
      "  position: fixed; inset: 0; z-index: 2147483000;",
      "  display: grid; place-items: center;",
      "  background: rgba(0, 0, 0, .72); backdrop-filter: blur(10px);",
      "}",
      ".silo-deck-overlay .silo-deck-menu-panel {",
      "  width: min(390px, calc(100vw - 48px));",
      "  max-height: calc(100vh - 48px); overflow-y: auto;",
      "  padding: 26px; border: 1px solid rgba(255,255,255,.14);",
      "  border-radius: 18px; background: #15151d;",
      "  box-shadow: 0 28px 80px rgba(0,0,0,.6);",
      "}",
      ".silo-deck-overlay h2 { margin: 0 0 8px; font-size: 28px; font-weight: 700; }",
      ".silo-deck-overlay p { margin: 0 0 22px; color: #a2a2b2; line-height: 1.5; font-size: 15px; }",
      ".silo-deck-overlay button {",
      "  display: block; width: 100%; margin-top: 10px; padding: 14px 16px;",
      "  border: 1px solid rgba(255,255,255,.14); border-radius: 11px;",
      "  background: #20202b; color: #ededed; font: inherit; font-size: 16px;",
      "  font-weight: 600; text-align: left;",
      "}",
      ".silo-deck-overlay button[data-action=exit] { color: #ff9b9b; }",
      ".silo-deck-overlay button[data-player-action=close] { color: #ff9b9b; }",
      ".silo-deck-overlay button:disabled { opacity: 0.55; }",
      ".silo-deck-overlay button:focus {",
      "  outline: 3px solid #fff !important; outline-offset: 2px !important;",
      "  background: #fff; color: #08080c !important;",
      "}",
      // A resting virtual mouse on a card otherwise shows a second, hovered
      // card while the controller focus moves or a carousel scrolls. Disable
      // card hit-testing in controller mode; real pointer movement restores it.
      'html[data-silo-tv-nav-pointer="off"] .media-card,',
      'html[data-silo-tv-nav-pointer="off"] .media-card *,',
      'html[data-silo-tv-nav-pointer="off"] .media-card-longpress,',
      'html[data-silo-tv-nav-pointer="off"] .media-card-longpress *,',
      'html[data-silo-tv-nav-pointer="off"] [class~="group/card"],',
      'html[data-silo-tv-nav-pointer="off"] [class~="group/card"] *,',
      'html[data-silo-tv-nav-pointer="off"] [class~="group/season"],',
      'html[data-silo-tv-nav-pointer="off"] [class~="group/season"] * {',
      "  pointer-events: none !important;",
      "}",
      'html[data-silo-tv-nav="on"] .star-rating[data-silo-tv-star-rating="edit"] {',
      "  box-shadow: 0 0 0 3px #fff !important;",
      "}",
      // Episode grids are focusable cards inside an overflow-y-auto box. The
      // 5px focus outline/ring used to spill past the grid edges, creating a
      // horizontal scrollbar on the rightmost column and a flickering vertical
      // scrollbar on the bottom row. Padding gives the ring room on all sides.
      'html[data-silo-tv-nav="on"] .overlay-scroll:has(> .media-card) {',
      "  overflow-x: hidden !important;",
      "  padding: 6px !important;",
      "  margin-top: -6px !important;",
      "}",
    ].join("\n");
    document.head?.appendChild(style);
  }

  function install() {
    if (installed) return;
    if (!looksLikeSilo()) return;
    installed = true;
    addFocusStyle();
    document.documentElement.dataset.siloTvNav = "on";
    document.addEventListener(
      "focusout",
      (event) => {
        if (!event.relatedTarget) homeFocusAborted = true;
      },
      true,
    );
    document.addEventListener(
      "focusin",
      (event) => {
        if (!starEditGroup) return;
        if (event.target instanceof Node && starEditGroup.contains(event.target)) return;
        exitStarEdit(false);
      },
      true,
    );
    window.addEventListener(
      "pointermove",
      (event) => {
        if (event.isTrusted) setPointerMode("on");
      },
      true,
    );
    window.addEventListener(
      "pointerdown",
      (event) => {
        if (event.isTrusted) setPointerMode("on");
      },
      true,
    );
    window.addEventListener("keydown", passClosedPopupButton, true);
    window.addEventListener("keydown", onKeyDownCapture, true);
    window.addEventListener("keydown", onKeyDown);
    const overlayBridge = window.siloDeck?.overlay;
    if (overlayBridge?.onState) {
      overlayBridge.onState(setSystemOverlayActive);
      void overlayBridge
        .getState?.()
        .then(setSystemOverlayActive)
        .catch(() => {});
    }
    const setRawGamepadState = (state) => {
      rawGamepadState = state?.connected ? state : null;
    };
    const rawBridge = window.siloDeck?.rawGamepad;
    if (rawBridge?.onState) {
      rawBridge.onState(setRawGamepadState);
      void rawBridge
        .getState?.()
        .then(setRawGamepadState)
        .catch(() => {});
    }
    window[NS] = {
      get enabled() {
        return enabled;
      },
      set enabled(value) {
        enabled = Boolean(value);
        document.documentElement.dataset.siloTvNav = enabled ? "on" : "off";
      },
      move,
      back: goBack,
      pickInDirection,
      describe,
      focusables: () => buildUnits(document, null, null).map((unit) => describe(unit.el)),
      get gamepad() {
        return {
          enabled: gamepadEnabled,
          connected: gamepadConnected,
          overlay: systemOverlayActive,
          raw: Boolean(rawGamepadState?.connected),
        };
      },
    };
    installDebug();
    startGamepad();
    watchRouteFocus();
    console.info("[silo-tvnav] enabled (F8 or ?tvnav=off to disable)");
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", install, { once: true });
  } else {
    install();
  }
})();
