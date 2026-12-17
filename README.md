# Sciopticon — controller-first Silo client for Linux / Steam Deck

Sciopticon is a packaged Linux / Steam Deck client for Silo servers. It is an
Electron shell that loads your Silo server, injects the same TV-style navigation
as the browser extension, and is driven entirely by a game controller. Updates
are delivered through Forgejo release assets verified by SHA-256 and installed
from the Start menu as **Update to vX & Restart**.

Current status:

- the packaged app runs on genuine SteamOS 3.8 in Desktop Mode;
- it also runs fullscreen under `gamescope`, the compositor Game Mode uses;
- the browser/Electron rig passes 16 Chrome checks and 70 Electron checks;
- releases and the update manifest are published by Forgejo Actions on `v*`
  tags at [zxq.co/howl/sciopticon](https://zxq.co/howl/sciopticon);
- Game Mode itself still needs Steam sign-in in the disposable VM. The app is
  ready to add as a non-Steam game once Steam is signed in.

## What is in here

| Path | What it is |
|---|---|
| `app/` | Electron client: server setup, navigation injection, app menu, updater, packaging |
| `.forgejo/workflows/release.yml` | Builds and publishes tagged Linux releases |
| `extension/` | Navigation module shared by the extension and the app |
| `rig/` | Invisible local test rig, sample Silo server, virtual gamepad, SteamOS VM |
| `scripts/launch-silo.sh` | Legacy Chrome app-window launcher |
| `test/mock.html` | Standalone navigation test page |
| `NOTICE.md` | Attribution and license for the adapted navigation code |

## Build and run the app

```bash
cd app
npm install
npm run package
SILO_URL=http://your-silo-server:8091 ./dist/sciopticon-linux-x64/run-sciopticon.sh
```

The app asks for the server address on first run and stores it in Electron's
user data. `SILO_URL` overrides the saved address for a launch. The packaged
launcher uses `--no-sandbox --ozone-platform=x11`, which is what works on
SteamOS Desktop Mode and under gamescope.

### Controls

| Control | Action |
|---|---|
| D-pad / right stick | Move focus by card or control; page and carousels scroll smoothly to follow |
| Left stick | Scroll the page; left/right over a card scrolls that carousel. In the player, horizontal left stick seeks |
| D-pad left/right (player) | Back 10 seconds / forward 30 seconds |
| A | Activate the focused item; play/pause in the player |
| B | Back one page, close a dialog, or leave the player |
| Start / Menu | Open or close the Sciopticon menu (also works on the first-run setup screen; press it again to close the menu) |
| View (two-screens button) | Open the player menu (Play/Pause, seek, audio, subtitles, playback settings) |
| F8 | Toggle navigation |
| F9 | Toggle the gamepad bridge |
| F10 | Open the app menu |

The app reads the controller through the browser Gamepad API. In Steam Game
Mode, use a normal gamepad template; do **not** remap the controller to arrow
keys and Enter. The extension is already loaded into the app window.

### Install on a Steam Deck

Download the latest `sciopticon-<version>-linux-x64.tar.gz` from the
[Forgejo releases](https://zxq.co/howl/sciopticon/releases), or build it with
`npm run package` in `app/`. On a Steam Deck you can also run the bundled
installer, which downloads, verifies and installs the release into the managed
layout:

```bash
./scripts/install-sciopticon.sh
# or add it to Steam in the same step:
./scripts/install-sciopticon.sh --steam
```

The installer also creates a **Sciopticon for Silo** desktop entry in
`~/.local/share/applications/sciopticon.desktop`. With `--steam` it adds that
desktop file through `steamos-add-to-steam` and copies the bundled blue
Sciopticon artwork into Steam's `config/grid` folder for the shortcut (hero,
logo, wide/tall capsules and icon). Running the installer again also repairs
artwork for any Sciopticon shortcut already in Steam, including a desktop entry
added manually later. Remove any older `run-sciopticon.sh` non-Steam shortcut
once the new entry is in place.

Use the managed layout so **Update & Restart** can install future releases
beside the current one:

1. In Desktop Mode, unpack the release into `~/apps/sciopticon`:

   ```bash
   mkdir -p ~/apps/sciopticon/versions
   tar -xzf sciopticon-<version>-linux-x64.tar.gz -C ~/apps/sciopticon/versions
   mv ~/apps/sciopticon/versions/sciopticon-linux-x64 \
      ~/apps/sciopticon/versions/<version>
   ln -sfn versions/<version> ~/apps/sciopticon/current
   cat > ~/apps/sciopticon/run-sciopticon.sh <<'EOF'
   #!/usr/bin/env bash
   set -euo pipefail
   DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
   exec "$DIR/current/run-sciopticon.sh" "$@"
   EOF
   chmod +x ~/apps/sciopticon/run-sciopticon.sh
   ```

2. Run once to sign in and pick the server:

   ```bash
   ~/apps/sciopticon/run-sciopticon.sh
   ```

3. Install the desktop entry and add it to Steam as a non-Steam game:

   ```bash
   mkdir -p ~/.local/share/applications
   sed "s#/home/deck#$HOME#g" ~/apps/sciopticon/current/sciopticon.desktop \
     > ~/.local/share/applications/sciopticon.desktop
   steamos-add-to-steam ~/.local/share/applications/sciopticon.desktop
   ```

   Or use Steam → Games → Add a Non-Steam Game → Browse → All files and select
   `~/.local/share/applications/sciopticon.desktop`.

4. In Game Mode, launch **Sciopticon for Silo**. The default gamepad layout is enough:
   A/B, Start, right stick for focus and left stick for scrolling map directly
   to the app. The Steam button still opens the Steam overlay; use the app's
   Start menu to exit.

The app opens fullscreen using the primary display resolution — on the Deck,
the Game Mode resolution Steam/gamescope gives the output, or the Desktop Mode
screen size. The first-run setup window uses the same bounds. For development
or automated tests, set `SILO_DECK_FULLSCREEN=0` to force a windowed 1280×800
app window.

### Automatic updates

Sciopticon checks `https://zxq.co/api/v1/repos/howl/sciopticon/releases/latest`
shortly after launch. When a newer `latest.json` manifest is present, the
Start menu shows **Update to vX & Restart**. Selecting it:

1. downloads the release tarball from the Forgejo release;
2. verifies its size and SHA-256 against `latest.json`;
3. extracts it to `~/apps/sciopticon/versions/<version>`;
4. switches the `current` symlink atomically and launches the stable
   `run-sciopticon.sh`;
5. restarts the app into the new version.

The menu's **Check for updates** action re-runs the check on demand. Automatic
installation requires the managed `~/apps/sciopticon` layout above; an
unpacked tarball run directly from another directory still works, but cannot
apply updates in place.

Releases are cut by pushing a `vX.Y.Z` tag whose version matches
`app/package.json`. The Forgejo Actions workflow
`.forgejo/workflows/release.yml` builds the package and publishes the tar,
its `.sha256` checksum, and `latest.json` as release assets.

## Navigation fixes

The first Deck tests exposed two DOM problems beyond key mapping:

- the carousel itself is a `tabindex=0` viewport, so it became a focus target;
- every card contains several links/buttons (poster, play, menu, title, meta),
  so focus zig-zagged inside one card and looked like it was selecting the row.

This version groups each card into **one focus unit**, skips the carousel
viewport, row headings and carousel arrows, keeps left/right inside one visual
row, and prefers the current landmark (main content vs sidebar). Focus rings are
drawn around the artwork, not the caption. Home starts with the first visible
card focused; title pages focus Play; the player focuses its Play button so A
always pauses/resumes. The app menu restores the previously focused card when
it closes.

`?tvnav=debug` still shows a small HUD with the focused unit, for reporting
anything that lands wrong.

After the second Deck test:

- a focused card no longer lets the carousel's own arrow handler scroll the row;
- star ratings change with left/right, but up/down now leaves them;
- A (Enter) toggles play/pause in the player when no menu or player control is
  focused; Enter still activates a focused control;
- with the player's Play/Pause control focused, A uses the player's shortcut
  instead of a synthetic click, so a state change cannot swallow the press.

After the third round of feedback:

- D-pad and right stick move focus; the left stick scrolls the page and the
  focused carousel without moving focus;
- page and carousel scrolling is smooth; pressing up/down at the first/last row
  scrolls the page to the top/bottom;
- focus is visible for programmatic focus too (`:focus`, not `:focus-visible`),
  and title pages fall back to the first main control if Play is not ready;
- the screen-reader “Skip to content” link and row “Explore all” links are not
  spatial stops;
- D-pad left/right in the player seek back 10 / forward 30 seconds; horizontal
  left stick does the same in the player;
- the View button (two-screens icon) opens a Player menu with Play/Pause, seek,
  audio, subtitles and Playback settings;
- menu selection works during playback: A activates the selected menu item, and
  focus restoration is delayed so the same press cannot activate the control
  behind the menu;
- Left at the edge of the content reaches the sidebar (Home, Search, libraries);
- controller mode suppresses the hidden pointer's hover state on cards;
- the star rating is one focus unit: A enters half-star selection, Left/Right
  picks a rating, and B returns to the rating control;
- seasons are grouped like cards, and Embla carousels scroll through their
  wheel-gestures plugin for both focus changes and horizontal stick input;
- controller and keyboard input pauses while gamescope reports that Steam's
  overlay or Quick Access Menu holds input focus;
- opening the app menu during playback pauses the video, and closing it resumes;
- the episode grid reserves 6px of padding for focus rings and hides horizontal
  overflow, so scrolling/focus no longer makes the scrollbar flicker;
- on Linux the app reads standard controller evdev nodes directly as a
  fallback, so a controller already connected when Electron restarts under
  gamescope works without being disconnected and reconnected.

## Legacy Chrome path

The original Phase 0 kit is still in the repo: `scripts/launch-silo.sh`, the
Chrome extension and the mock page. It is useful for testing navigation without
packaging, but the Electron client is the supported route now. Chrome is not
required on the Deck; Electron bundles the codecs the rig needs.

To use the old path, load `extension/` from `chrome://extensions` in Developer
Mode, set `SILO_URL` in `config.env`, and run `scripts/launch-silo.sh`. The
`rig/README.md` documents the invisible test setup.

## SteamOS and Game Mode notes

The packaged app was tested on genuine SteamOS 3.8 in Desktop Mode and under
`gamescope` with a passed-through virtual Xbox pad. The following are known:

- `gamescope -W 1280 -H 800 -f -- ./run-sciopticon.sh` opens the app fullscreen
  and the controller works: Start menu, card focus, A/B, resume dialog and
  playback.
- The app is in the VM's Steam library as a non-Steam game. The real Game Mode
  first-run wizard still blocks on its network step: SteamOS 3.8 stops
  NetworkManager on wired-only systems
  ([SteamOS#2514](https://github.com/ValveSoftware/SteamOS/issues/2514)). Both
  A/B slots were patched (`set -uo pipefail`, an `iw` guard and a virtual
  `mac80211_hwsim` radio), NetworkManager is confirmed active in Desktop Mode,
  but the OOBE still lists no selectable network. A USB Wi-Fi adapter or a Steam
  session that survives into Game Mode is needed to pass it. The gamescope run
  above is the Game Mode compositor validation.
- Steam's QR session does not persist across restarts in this VM: `loginusers.vdf`
  has `AllowAutoLogin`, but `config.vdf` has no `SteamLoginSecure`. On a normal
  Deck where Steam is already signed in, add the launcher as a non-Steam game and
  launch it from Game Mode. Use a standard gamepad template; the app reads the
  Gamepad API directly.
- Steam's overlay keeps the Steam button. The app's Start menu is the in-app
  resume/exit menu.

Screenshots from the genuine SteamOS/gamescope run are in
`rig/screenshots/steamos-gamescope-*.png`, `steamos-home-focus.png` and
`steamos-game-mode-oobe.png`. They were captured before the rename to
Sciopticon; the interaction is unchanged.

## Troubleshooting

**The app opens the setup page instead of Silo.**
Enter a bare hostname such as `media.zxq.co` (HTTPS is assumed), or a full
`http://` / `https://` URL including the port when needed, for example
`http://192.168.1.58:8091`. Use **Change server** in the Start menu to edit it
later. `SILO_URL` overrides the saved value for one launch.

**The Steam keyboard types each character twice.**
SteamOS Game Mode sets `GTK_IM_MODULE=Steam` and `QT_IM_MODULE=steam`, and
Chromium can receive the same character once as a key event and once as a Steam
input-method commit. Sciopticon removes those Steam input-method variables at
startup; other input methods such as ibus and fcitx are left alone. The fix is
included from v0.2.2 onward. If the Steam keyboard does not open automatically
on an input field, open it with Steam+X.

**The controller does nothing in Game Mode.**
Use a standard gamepad template, not the keyboard/mouse template. The app reads
the Gamepad API, so mapping the stick to arrow keys makes the app ignore it.
Press F9 to make sure the gamepad bridge is on; the `?tvnav=debug` HUD shows
`pad: on` and `pad: none`.

**Steam asks for a guard code in the disposable VM.**
Copying the host Steam config only copies the saved username; it has no reusable
token. Sign in on the VM with a QR code or a Steam Guard code, or stay in Desktop
Mode/gamescope for app testing.

**The app leaves a black screen after the player.**
Press B once to leave the player. If a menu swallowed the press, press Start and
choose Resume, then B again.

### Legacy Chrome path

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
