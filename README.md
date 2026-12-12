# Silo on Steam Deck — Phase 0

A minimal test kit for running the Silo web app on a Steam Deck with controller
navigation, before deciding whether to package the web app or build a native client.

This is **not** a fork of Silo and does not change the server. It adds the missing
TV-style keyboard navigation to the existing web app through a small Chrome extension.

## What is in here

| Path | What it is |
|---|---|
| `extension/` | Chrome/Chromium extension: arrow-key spatial navigation, Back handling, focus ring |
| `scripts/launch-silo.sh` | Opens Silo in a Chrome/Chromium app window |
| `config.env.example` | Copy to `config.env` and set your server address |
| `test/mock.html` | A local page to test the navigation without a Silo server |
| `NOTICE.md` | Attribution and license for the adapted navigation code |

The navigation logic is adapted from the community fix discussed in
[Silo-Server/silo-server#6003](https://github.com/Silo-Server/silo-server/discussions/6003)
and implemented in `cavnfox-lab/silo-server` commits
[`9057c55`](https://github.com/cavnfox-lab/silo-server/commit/9057c555134113d6407f6dc06a5425ec603a2c01)
and [`9696a31`](https://github.com/cavnfox-lab/silo-server/commit/9696a31cd1fca1a04b1453c3a2b69c8fba646138).
It is AGPL-3.0-or-later; see `NOTICE.md`.

## What changed after the first Deck test

The first run exposed two DOM problems, not just a key-mapping problem:

- the carousel itself is a `tabindex=0` viewport, so it became a focus target;
- every card contains several links/buttons (poster, play, menu, title, meta),
  so focus zig-zagged inside one card and looked like it was selecting the row.

This version groups each card into **one focus unit**, skips the carousel
viewport, row headings and carousel arrows, keeps left/right inside one visual
row, and prefers the current landmark (main content vs sidebar). The focused
card gets a ring around the whole card. `?tvnav=debug` shows a small HUD with
the focused unit, for reporting anything that still lands wrong.

After the second Deck test:

- a focused card no longer lets the carousel's own arrow handler scroll the row;
- star ratings change with left/right, but up/down now leaves them;
- A (Enter) toggles play/pause in the player when no menu or player control is
  focused; Enter still activates a focused control.

## Browser choice

Use **Google Chrome** for Phase 0. It includes H.264/AAC playback, supports app
windows, and loads this extension. Install it from Discover/Flathub if it is not
already there.

- **Chromium** works if your build has proprietary codecs. Flatpak and distro
  Chromium builds often do not, which matters because Silo transcodes to H.264.
  Chromium is also the better browser for the optional `dedicated` profile mode,
  since Google Chrome 137+ ignores `--load-extension`.
- **Firefox** can play the media (through system ffmpeg), but it has no real PWA
  or app-window install and cannot load this Chrome extension. It would need a
  Violentmonkey userscript port and `firefox --kiosk`; not the first choice for
  this test.
- When in doubt, test one 1080p H.264 title first. If it transcodes and plays,
  the browser's codecs are adequate for Phase 0.

## 1. Install the extension once

Do this in **Desktop Mode**.

1. Copy this directory to the Deck, for example `~/silo-deck`.
2. Install Google Chrome if you do not have it (Discover → Google Chrome).
3. Open `chrome://extensions`, turn on **Developer mode**, choose **Load unpacked**,
   and select the `extension` folder.
4. Check that **Silo TV navigation** is listed and enabled.

The extension asks for access to all sites because it uses a content script. It
only activates on a Silo page (the title starts with “Silo”, or the page links
`/site.webmanifest`), so it does nothing on other sites. If you prefer, edit
`extension/manifest.json` before loading it and replace the `matches` entry with
your server's origin, for example `"https://silo.example.com/*"`.

You can test the navigation without a Silo server first:

```bash
python3 -m http.server 8765 --directory test
```

Open <http://localhost:8765/mock.html?tvnav=1> and use the arrow keys, Enter and
Escape. `F8` toggles the navigation.

## 2. Open the Silo app window

1. Create the config and make the launcher executable:

   ```bash
   cd ~/silo-deck
   cp config.env.example config.env
   nano config.env          # set SILO_URL to your server
   chmod +x scripts/launch-silo.sh
   ```

2. Start the app:

   ```bash
   ./scripts/launch-silo.sh
   ```

   This opens your normal browser profile in an app window, so it uses the
   extension you loaded in step 1. Sign in; prefer the QR/device-code sign-in so
   you do not need to type on the Deck.

3. If you prefer a desktop entry instead, open the server in Chrome, sign in, then
   use the Chrome menu → **Cast, save, and share** → **Create shortcut** and tick
   **Open as window**. A true “Install app” entry may not appear: Silo's service
   worker handles web push, not offline caching, so Chrome's full PWA install
   criteria are not met. “Open as window” gives the same window without browser
   chrome.

If the extension does not run in the app window, use the dedicated mode in step 4.

## 3. Add it to Steam and use it in Game Mode

With the app closed:

```bash
steamos-add-to-steam "$PWD/scripts/launch-silo.sh"
```

On a normal Linux desktop, use Steam → **Games** → **Add a Non-Steam Game** →
**Browse**, choose **All files**, and select `scripts/launch-silo.sh`.

For a Chrome “Create shortcut” window, the `.desktop` file is under
`~/.local/share/applications/`. Find it with:

```bash
ls ~/.local/share/applications | grep -i silo
```

Then add that file with `steamos-add-to-steam`, or through Steam's “Add a Non-Steam
Game” dialog.

In Game Mode:

1. Select the new **Silo** entry in your library.
2. Open the controller layout (Steam button → Controller settings).
3. Use the **Web Browser** template if its D-pad already sends arrow keys.
   Otherwise, or after the first test, edit the layout:

   | Control | Action |
   |---|---|
   | D-pad / left stick | **Arrow keys** (bind the stick to arrow keys, not “Joystick”) |
   | A | **Enter only** — remove any Space binding; Space is what scrolls the page |
   | B | **Escape** — if B does nothing, it is not bound to Escape yet |
   | Left trackpad | Mouse |
   | Right trackpad | Scroll |
   | Trackpad click | Left click |
   | Steam + X | On-screen keyboard |

4. Launch it. The Silo window should open full-screen with the extension loaded.

After pulling a new version of this kit, open `chrome://extensions` and press
**Reload** on “Silo TV navigation”, then restart the app.

If navigation still lands wrong, launch with the debug HUD. Add `?tvnav=debug`
to the end of `SILO_URL` in `config.env` (for example
`https://silo.example.com/?tvnav=debug`), restart, and note what the HUD says
at the bottom left. That names the focused element, which is much easier to act
on than a screenshot alone.

## 4. Optional: dedicated Chromium profile

If you use Chromium (or an older Chrome) and want the extension loaded without a
manual step, set `SILO_PROFILE_MODE="dedicated"` in `config.env`. The launcher then
uses a separate profile at `~/.config/silo-deck/chromium` and passes
`--load-extension`. Google Chrome 137+ ignores that switch, so dedicated mode is
mainly for Chromium builds. Delete the profile folder to reset the sign-in.

## 5. What to test and record

This is the Phase 0 decision data. Test with your own media and note anything that
breaks.

### Navigation and input

- [ ] The app starts from Game Mode without a mouse.
- [ ] Arrow keys / D-pad move focus **by card**, not by carousel, row heading or
      the links inside a card.
- [ ] The focused card gets a ring around the whole card.
- [ ] A / Enter activates the focused card. A must send **Enter only** (no Space;
      Space scrolls the page).
- [ ] B / Escape closes dialogs, menus and the player, and goes back one page.
      B must be bound to **Escape**.
- [ ] The left stick moves focus like the D-pad (bound to arrow keys).
- [ ] Moving left/right stays in the current row; the carousel does not scroll
      while a card is focused.
- [ ] Star ratings change with left/right, and up/down leaves the rating.
- [ ] A / Enter toggles play/pause in the player; it still activates a focused
      player menu/control.
- [ ] Back does not leave the app when a dialog is open.
- [ ] Home rows, library grids, search, detail pages and the player are all reachable.
- [ ] The player keeps its own arrow keys (seek/volume) instead of moving focus.
- [ ] Steam + X opens the keyboard; text fields accept it.
- [ ] Sign-in works through QR/device code, or through the Steam keyboard.

### Playback

- [ ] Play a 1080p H.264 title.
- [ ] Try the highest-quality title you have (4K/HEVC/HDR if available).
- [ ] Note whether the server chose **Direct Play**, **Remux**, or **Transcode**
      (the player's Info panel usually shows this).
- [ ] Audio and subtitle track menus work.
- [ ] Resume, pause, seek, and the end-of-episode next-up flow work.
- [ ] Suspend the Deck mid-playback, resume, and check progress is kept.
- [ ] Exit the app; no Chrome process is left running.

### Known limitations in this version

- A card's play and menu overlays are not separate D-pad stops yet. Enter opens
  the title page; direct play from the card can be added with a dedicated Play key.
- Back at the app's root does not close the app; use Steam's **Exit game** for now.
- The sidebar is reachable through the region fallback, but there is no dedicated
  “jump to sidebar” key yet.
- HDR output is whatever Chrome/SteamOS does; direct HEVC/HDR titles already play,
  but the next test should say whether HDR looks correct or tone-mapped.

### Notes to capture

- Startup time and any launcher prompts.
- Stutter, buffering, fan noise, battery drain.
- Which titles transcoded and why.
- Any focus jumps, unreachable controls, or places where the mouse is still needed.
- Any Steam keyboard or dialog problems.

## 6. Decision gate

After the test:

- If the browser is good enough for most of your media, the next step is a small
  packaged web app (Electron or a preconfigured Chromium launcher) with the same
  extension and a tested Steam Input layout.
- If codec support, HDR, offline downloads, or input integration are not good
  enough, the next step is the native route — a Compose Multiplatform desktop
  module in a `silo-android` fork, using libmpv for playback.

The navigation logic, Steam Input layout, and checklist carry over to either path.

## Troubleshooting

**The extension is not active.**
Open `chrome://extensions`, check for errors, and make sure the page is actually
Silo (title starts with “Silo”, or it has the `/site.webmanifest` link). Try
opening the server URL with `?tvnav=1`. The console should print
`[silo-tvnav] enabled`.

**The extension is not present in the app window.**
Use the normal browser profile (step 2) rather than the dedicated mode, or load
the extension manually in the profile the shortcut uses. Chrome 137+ ignores
`--load-extension`, so the manual load is the reliable path.

**The Steam keyboard does not appear.**
Open it from the Quick Access Menu, or switch to Desktop Mode for the first
sign-in. QR/device sign-in avoids typing entirely.

**Back goes too far.**
Press `F8` to disable the navigation, or launch with `?tvnav=off`. The extension
only calls `history.back()` when no dialog was open and the page's own Escape
handling did not claim the key.

**Focus is not visible.**
The extension injects a white `:focus-visible` outline. If your browser does not
treat programmatic focus as keyboard focus, change `:focus-visible` to `:focus` in
`extension/tvnav.js` and reload the extension.

**Flatpak browser cannot load the extension.**
Flatpak sandboxing can block `--load-extension` and sometimes the unpacked folder.
Install the extension manually from `chrome://extensions`, using a path the
browser can see, or use a non-Flatpak Chrome/Chromium.

## Attribution and license

The spatial-navigation algorithm and the closed-popup/edge-start fixes are adapted
from `cavnfox-lab/silo-server` (commits `9057c55`, `9696a31`), which is a fork of
Silo Server and licensed AGPL-3.0-or-later. This extension is likewise
AGPL-3.0-or-later. See `NOTICE.md`.
