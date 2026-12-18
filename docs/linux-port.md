# Linux TV port: scope, architecture, and status

This branch ports the Android TV client to a native Linux desktop app driven
first by a game controller. It reuses Silo's multiplatform domain/network layer
from `shared/` and implements a new Compose Multiplatform Desktop presentation
layer plus Linux platform bindings. The Android applications remain in
[the original project](https://github.com/Silo-Server/silo-android).

## Why this shape

The existing web/Electron route inherited a layout built for mouse navigation:
playback chrome and navigation live where a TV remote cannot reach comfortably.
The Android TV app already encodes years of TV-specific decisions (10-foot
focus presentation, Home rows, detail hero, series shelf, remote key behavior).
A literal cross-compile of `androidTvApp` is not possible because its 269
Kotlin files depend on Android framework classes, `androidx.tv.material3`, TV
resource catalogs, Media3/ExoPlayer, Room, DataStore, WorkManager, and Android
intents.

Three options were evaluated:

| Option | Result |
|---|---|
| **Reuse `shared` and port the TV presentation to Compose Desktop** (chosen) | `shared/` already owns 369 common KMP sources: Ktor API stack, auth/refresh, tenant/profile/settings repositories, catalog/section models, home ViewModel, playback v3 client and `SequencedPlayback`. Compose Desktop gives a real native window and gamepad/keyboard input without an embedded browser. |
| Port all TV Compose screens mechanically behind Android shims | Unrealistic first step: 403 `androidx.tv.material3` imports across 17 TV symbols, 1,731 `R.string` references, 40 plurals, Room/Media3/WorkManager/platform types throughout. |
| Run the Android TV APK in an Android container/emulator | Keeps the APK but is not a native Linux application, adds heavy runtime requirements and controller/display glue, and fails the goal of a proper Linux client. |

The chosen port keeps product logic in KMP and replaces the platform-shaped
pieces. The new module is `linuxTvApp/`.

## What is in the port

### Reused from `shared` (desktop JVM target)

- Ktor client stack, auth plugin, token refresh, multi-server registry and
  profile/session semantics.
- Repositories: `AuthRepository`, `ProfileRepository`, `CatalogRepository`,
  `SectionRepository`, `PersonalDataRepository`, `PlaybackRepository`, settings
  and refresh machinery.
- `HomeViewModel` and Silo playback protocol v3 (`PlaybackV2Api`,
  `PlaybackRepository`, `SequencedPlayback`, validation, journaling).
- All catalog/home/search/detail/episode models and request/response codecs.

Added desktop platform actuals/sources:

- `shared/src/desktopMain/kotlin/.../network/SiloHttpClient.desktop.kt`,
  `SiloOkHttp.kt`, `SiloUserAgent.kt` — OkHttp engine and a Linux User-Agent.
- `DesktopPreferences`, `DesktopServerRegistry`, `DesktopTokenManagerImpl` —
  file-backed counterparts of the Android `EncryptedSharedPreferences` server
  registry/token slots, preserving the account-scoped key layout and JSON state.
  Each atomic write to `state.enc` uses AES-256-GCM with a fresh nonce.
  libsecret retrieves the key from the login keyring before Compose starts.
  Without Secret Service a new store uses a random `state.key` (0600)
  next to `state.enc`. This relies on Linux file permissions. Subsequent
  launches use the same key even when the keyring becomes available.
  If an existing snapshot can't be unlocked, sign-in is temporary; the app
  never generates a substitute key for it. The older `state.properties`
  migrates on a successful unlock. An unmigrated legacy file is still plaintext.
- `Dispatchers.desktop.kt`, `WallClock.desktop.kt`,
  `LanguagePresentation.desktop.kt` — JVM/Swing dispatchers, clock and locale
  canonicalization.
- Desktop Koin module (`linuxTvApp/.../platform/DesktopPlatformModule.kt`) adds
  the missing platform ports used by `RepositoryModule`:
  `DesktopUserItemStatePort` (personal watched/rating writes),
  `DesktopMembershipPort` (favorite/watchlist network writes), playback journal
  store and `SequencedPlayback` construction, device metadata (reports platform
  `linux`, client family `tv`), and per-origin HTTP consent. The client
  remembers a digest of the approved scheme, host and port.

### New Linux TV app (`linuxTvApp`)

- **Application shell and input**
  - Manual TV focus model (`TvInputRegistry` + `RegisterTvInput`): every screen
    owns deterministic D-pad focus instead of depending on Compose's default
    focus traversal. Text fields and menus take priority over the underlying screen.
  - SDL3 supplies controller mappings, Steam Input metadata and hotplug events.
    ControllerImage resolves the active device's prompts using its bundled
    Kenney and standard artwork. Physical keyboard shortcuts use Kenney keys.
    Xbox-style
    `/dev/input/js*` remains available for an explicit device or as a
    fallback. Either stick and the D-pad move focus. Losing window focus
    suspends gamepad actions and clears repeat timers. In Steam mode,
    Gamescope can report separate focused apps for input and graphics;
    in that case Silo ignores gamepad actions until input returns. If the
    compositor gives keyboard focus to the outer window, Silo restores
    focus to its last active component only when X11 and Gamescope both
    identify Silo as the focused window.
  - Keyboard navigation uses arrows, Enter, Escape, Space and M. Text
    fields accept typing and paste, with room below for Steam's keyboard.
    Launches under Steam or Gamescope default to fullscreen. The
    controller can exit Sciopticon from setup, the account picker or the profile menu.
- **Onboarding**
  - Server setup with a text field for the server URL.
  - Server probe (`setup` status), first-admin and first-profile creation,
    and a profile picker with a PIN prompt. The login screen discovers
    local, directory, OIDC and network providers. OIDC uses device approval.
    Invite signup follows the server's signup flag. A restricted login
    uses the shared temporary password flow, including on restart.
    Manage profiles verifies the primary PIN when required and supports
    adding, editing and removing other profiles,
    including child defaults, rating and library limits, PINs and requests access.
  - Optional QR/code sign-in uses the shared device state machine for
    expiry, cancellation and server retry. Settings → Pair a device opens
    the shared approval flow. It checks a code against the active server and
    shows the requesting device before offering Approve or Decline.
  - Saved sessions restore Home across restarts. The account picker groups
    logins by server and asks for a profile after switching accounts.
- **TV shell**
  - L1/R1 switch tabs and Y opens Home title options.
  - Top menu with Search, Home, Movies, Shows, Audio, For You, Calendar and profile avatar.
  - Poster size follows Silo's `ui.card_presentation` for this profile on TVs,
    with an optional device override. Browsing rows scale their cards, and
    the library, shelf and search grids change both layout and focus movement.
  - Press Start for Switch profile, Settings, Sign out and Exit Sciopticon. Requests
    and Watch Party appear when available.
  - Home rows from `HomeViewModel`, with poster rows and 16:9 backdrop/progress
    rows, a preview of the focused item and per-card actions. The desktop
    artwork loader bounds its request concurrency and Skia pixel cache.
  - Movies/Shows grids switch between libraries and fetch additional pages
    with catalog continuation tokens. Library options use shared catalog
    filters for video and audiobooks, with multiple selections, all/any
    matching, and saved sort and filter choices for each profile and library.
    For You opens the active profile's
    Watchlist, Favorites, paged viewing history and Discover rows. Detail
    actions and episode favorites use the shared membership writer.
  - **More → About this title** opens a scrollable description, credits,
    ratings and release information. Audiobooks have a direct **About**
    action. Episode descriptions follow the profile's spoiler preferences.
  - Calendar follows the system time zone. Browse days, move between weeks,
    return to today, and filter releases by Following, Trending or All.
  - Search screen with a text field, Ktor `browse(query)` results grid,
    person lookup, box sets and detail navigation. Home includes collection
    rows and Explore all pages. Credits link to people and their titles.
  - Requests opens from Search and the profile menu after the active profile
    passes the server's status check. Search, page through titles, confirm a
    request, check its status, follow another viewer's request, or cancel
    your own pending request. Administration remains on the web.
  - Experimental Watch Party requires a compatible room socket and playback
    coordinator. It uses the shared hub, lobby, room session and player
    binding. The room fixes the file, checks transport authority, schedules
    commands and gets measurements from the active decoder. Solo Up Next
    stays out of room playback. The recent party is scoped to the saved
    account and profile; room proofs stay in memory.
  - Audiobook libraries include paged author, series and narrator lists.
    Each group opens its books in title order, independently of saved filters.
    The player stitches audiobook parts with the shared
    timeline, reports whole-book progress separately from per-file sessions,
    and offers chapters, speed, encrypted local bookmarks and a sleep timer.
  - Settings shows the server, profile and app version. Notifications uses
    the shared profile inbox, read cutoff and preferences. Connection speed
    runs a cancellable single-stream test on the advertised playback path.
    It times data with the shared speed meter and reports a manual reading.
    The shared connection repository supplies the last test, playback sample,
    Auto budget and learned limit, with confirmation before resetting the limit.
- **Detail**
  - Hero/full-bleed artwork fallback, metadata line, overview, Play /
    Resume / Start Over actions.
  - Scrollable season and episode shelves with progress bars, text fallbacks
    for missing artwork and focus restored to the last episode played.
  - Resume and Start Over use the same progress rules as the player, including
    partially watched repeats of titles already marked watched.
  - Title options cover similar recommendations, watched changes for an
    entire season or series, and manual collection membership. Owned
    collections can be created, renamed or deleted in For You. Renames
    and deletes use the server's edit token. The version picker groups
    files by edition and pins the chosen file through playback replans.
  - Shuffle is gated by the server's advertised scopes. The player keeps
    the same shuffle across picks and playback changes and releases it on
    exit. The server chooses the next title and handles Pick another.
- **Playback**
  - Opt-in SiloCast v2 receiver for Android Remote Control during solo video.
    It advertises via mDNS on the local network and requires local approval
    before sharing playback state or accepting commands. An approved phone
    stays attached through track and quality changes and the next episode.
  - Starts real Silo playback protocol v3 sessions through
    `PlaybackRepository.startPlaybackV3` with server capabilities/context, then
    plays the delivered stream through a local relay.
  - A fullscreen window on a composited X11 display uses **mpv** when
    available. A transparent Compose window draws controls over the video.
    Gamescope gets a non-focusable X11 popup so it keeps the game surface
    visible under the controls. Displays with DRI3 use GPU output and
    `hwdec=auto-safe`. Other X servers use XImage output and
    `hwdec=auto-copy-safe`: on Xvfb, software EGL could leave the surface
    black even when mpv reported playback. Both paths allow software decoding.
    mpv runs separately because libmpv and AWT both change Xlib's process-wide error
    handler. A Unix socket in a private temporary directory carries control
    messages and playback state. No signed media URL is passed on the command
    line. If mpv cannot show the first frame, the app tries VLC on the same
    session.
  - Windowed playback, non-composited displays and `SILO_VIDEO_BACKEND=vlc`
    use **libvlc via VLCJ**. VLC copies RV32 frames into a reusable byte
    array. Only the UI thread updates the Skia bitmap. Both players hide
    the controls after 4.2 seconds.
  - `StreamProxy` is a loopback HTTP relay that attaches Silo headers
    (`Authorization`, `X-Profile-Id`, `X-Profile-Token`), handles Range/HEAD, and
    rewrites HLS playlists so segments also traverse the relay. Both players get
    opaque loopback paths. Headers stay on the original stream origin even
    when delivery redirects or a playlist points elsewhere.
  - Pause/resume, ±10 s seek (D-pad arrows/LB/RB), progress sampling sent back
    through `PlaybackRepository.updateProgress`, and session stop on Back,
    replacement or end of stream. Replay starts a fresh session.
  - Holding a direction previews a continuous, accelerating seek and sends
    one decoder seek on release. Taps still jump ten seconds.
    Video options show the decoder and source information. Chapter jumps
    follow the file's metadata. A solo playback rate follows the viewer
    across plans and episodes and is also visible to an approved phone.
  - Down or Y opens Up Next. Shared `nextEpisodeAfter` resolves the
    successor within the season and then in the next regular season. The
    viewer can enable a cancellable five-second countdown for automatic
    playback. Back returns to detail even after several episodes.
  - Up or Start pauses solo video and opens playback options. The quality list comes from
    the current server plan. Quality and server track changes replan the
    existing session; invalid plans and decoder errors have bounded recovery.
    Marker prompts use the shared skip controller with a timed undo for
    automatic skips. The player reads device overrides and profile settings
    through the shared settings repository. Spoiler protection uses the
    shared episode watch-state and artwork provenance rules.
  - Autoplay stops for confirmation after the configured number of
    consecutive automatic starts. The limit defaults to three, per viewer.
  - Video starts use the shared file selector and this device’s effective
    resolution and bitrate limits. A manual quality pick carries the selected
    stream’s bitrate through track changes and retries. Auto restores the cap.
  - Audio and subtitle preferences use the effective settings for the
    selected profile and device. The shared automatic subtitle resolver
    considers the server's full inventory, including external subtitles.
    mpv and VLC style text tracks at startup; only mpv applies position.
  - Held seeks use the shared trickplay cache and signed thumbnail sheets.
    Sheet requests carry no account credentials. Missing previews leave
    the timeline usable, including after a change of playback file.
  - Both backends can shift subtitle timing locally. The solo player uses
    the shared subtitle repository for provider search, downloads to the
    server, synchronization, AI jobs and cancellation. The language picker
    uses the same ISO code mapping as the Android clients.
  - Rig tests launch with `SILO_MUTE_AUDIO=1`: VLC uses a dummy audio sink
    and mpv uses a null audio output. Normal launches keep audio.

### Build and packaging

`linuxTvApp` targets Kotlin/JVM with Compose Multiplatform. It builds an
executable JAR (`:linuxTvApp:packageUberJarForCurrentOS`), a Debian package
(`:linuxTvApp:packageDeb`) and an unpackable application image
(`:linuxTvApp:packageLinuxTar`). The last two bundle a Java runtime. The archive includes mpv and its codecs. The desktop keyring and graphics drivers come from the host. See the [build and Steam setup instructions](../README.md#build).

## Linux port validation before the Sciopticon migration

The [rig](../rig/README.md) runs the app against Silo on `127.0.0.1:8091`.
A virtual Xbox pad drives the app through `/dev/uinput`. The rig sends
text directly to the focused Sciopticon window on the test display. Playback uses
muted sinks, and display servers run separately from the desktop. Each test
starts with fresh client data and an isolated Secret Service. The Gamescope
run and four Xvfb runs passed all **378 controller checks**. The other
suites below ran separately.

- **Gamescope 3.16.20, headless, 1280×800:** 76/76 controller checks with
  the unpacked Linux archive. All eight playback starts used VA-API on a
  Radeon 780M. `gamescopectl screenshot` captures the final composition of
  the game and controls. This caught a black-video bug that a decoder-only
  assertion and Xvfb both missed.
- **Gamescope Steam mode:** a synthetic overlay takes controller focus
  while leaving the keyboard on the game, then takes keyboard focus too.
  The compositor publishes the input and graphics IDs. Sciopticon accepts the
  simulated keystrokes exactly once, ignores buttons intended for the
  overlay and responds to the same pad afterward. A playback check also
  verified that the overlay's pause and Back buttons left the movie alone.
- **Xvfb at 1280×800 and 1920×1080:** 76/76 with mpv and 75/75 with VLC
  at each resolution. The extra mpv check requires hardware decoding. All 16
  mpv starts used Vulkan copy-back. The 1080p VLC run used `/dev/input/js0`
  directly; the other three used SDL2.
- **Controller and keyboard (6/6):** mixed controller and text entry, background
  input suppression, simulated Steam overlay focus changes, both sticks,
  connecting and disconnecting a second SDL pad twice and continued use of
  the original controller.
- **Device authorization (9/9):** a QR code decoded in memory, cancellation on
  Back, sign-in approval, declining and approving another device and
  restoring the paired session on restart.
- **Disposable Redis-enabled Silo:** first administrator and profile,
  adding a second account, switching households, Watch Party opt-in, hosting,
  joining as a guest, host-only and shared controls, scheduled pause, seek
  and resume, returning to the lobby, room closure, external subtitles,
  local timing and a two-part MP3 audiobook with chapters, bookmarks,
  narration speed and whole-book resume. Both players passed all 13 checks.
  The rig samples frames after a paused track change and after subtitles
  appear without the playback controls.

The controller suite covers HTTP consent, sign-in, Home and card actions,
libraries, Search, For You, Watchlist, Favorites, Calendar, Settings and
exit. It checks direct HTTP, an HLS quality change on the same session,
pause, seek, resume, replay, Up Next within and across seasons and focus
restoration. It samples color bars from frames and matches each stop to a
server acknowledgement and the playback journal. A separate window-close
test sent `WM_DELETE_WINDOW` while paused, verified the acknowledgement
and terminal journal entry, and restarted the app. Both mpv and VLC
resumed within one second of the paused frame. On a slow connection
Sciopticon waits up to two seconds for the final update.

Separate local checks exercised a dual-audio clip with embedded and external
subtitles on both players, HLS redirects and credential isolation, encrypted
state migration, tamper detection and the session-only fallback. Enabled
Requests, external provider discovery, subtitle provider download and AI
job controls used HTTP fixtures. The base server has those services disabled
or unconfigured. No external transcription or translation service was used.

## Remaining platform limits

- **Steam Deck:** Gamescope testing covers Xwayland, compositing and
  fullscreen launch. Physical Deck controls, the Steam Input overlay,
  automatic keyboard opening and suspend/resume still require SteamOS hardware.
  Under Steam, Sciopticon requests `steam://open/keyboard` with xdg-open once
  per edit. Steam + X remains available if Steam ignores the request.
- **Playback:** the default declared ceiling is 1080p SDR. Driver and codec
  support vary, particularly for high-bitrate video. VLC copies frames to
  the UI, which costs CPU at high resolutions. Bandwidth tests are manual.
- **Platform scope:** the UI is in English. The app runs through Xwayland
  on Wayland desktops. Casting new titles, Android launcher integration, deep links
  and diagnostics upload are outside the current Linux implementation.
  The TV navigation omits phone-only reading and managed offline downloads.
- **Data:** prefer HTTPS. Approving HTTP lets network observers see
  credentials. The private playback journal contains unencrypted viewing
  history. Use the local rig only with disposable data and keep screenshots,
  logs and credentials out of Git.
- **Distribution:** the local packages depend on host libraries. Rebuild
  for the intended distribution and review [dependency notices](../THIRD_PARTY_NOTICES.md#linux-tv)
  and the [trademark policy](../TRADEMARK.md) before publishing.

### Steam Deck checks still needed

Use the [per-user install](../README.md#installation)
and a test account. These checks require the Steam client on a physical Deck:

1. Launch from Gaming Mode with the Gamepad template. Check that the app
   fills the screen and each D-pad press moves focus once.
2. Open the server address field with A. Check that Steam opens its keyboard. Enter a few
   characters, dismiss the keyboard and accept the text with A.
   Check for duplicate text and for buttons leaking through the overlay.
3. Play a movie, pause it and open the Steam menu. Navigate the menu,
   dismiss it and verify that the movie is still paused at the same frame.
   Resume with X and check audio through the Deck speakers.
4. Suspend while paused, wake the Deck and let Wi-Fi reconnect. Check the
   picture, sound, pause and seek controls. Exit, reopen the same title and
   compare the saved position with the point where playback stopped.

## Reproduce

```bash
# With the local Silo rig server already running on 127.0.0.1:8091:
# Supply SILO_RIG_PASSWORD or the private rig/.state/password file.
python3 rig/test_linux_tv.py

# Close while paused and verify resume after relaunch (requires python3-xlib):
SILO_RIG_CLOSE_PLAYER=1 python3 rig/test_linux_tv.py

# For headless Gamescope (requires gamescope, gamescopectl and Vulkan):
rig/test-gamescope.sh

# Steam focus routing with a simulated overlay (also requires python3-xlib):
rig/test-gamescope.sh --overlay

# Or build/run interactively on the invisible rig display:
rig/build-app.sh
SILO_SKIP_BUILD=1 rig/run-app.sh
rig/stop-app.sh
```
