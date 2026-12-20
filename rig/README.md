# Linux TV rig

An invisible Xvfb + virtual Xbox controller rig for the native Linux TV port
(`linuxTvApp`). It mirrors the Sciopticon approach: no window appears on the
host desktop. The launcher mutes audio. Tests navigate with a virtual
pad through `/dev/uinput` and send X11 key events for text entry.

## What is running

| Piece | Address | Notes |
|---|---|---|
| Silo server | `http://127.0.0.1:8091` | Disposable local account `rig` |
| Virtual gamepad | `http://127.0.0.1:8766` | Xbox-style `uinput` device, usually `/dev/input/js0` |
| Xvfb | `:99` | 1280×800 private display (`RIG_DISPLAY` overrides) |
| App logs | `rig/logs/app.log` | Rig trace enabled by default |
| Screenshots | `rig/screenshots/` | Written by the rig test (gitignored) |
| App state | `rig/.state/` | Disposable per-run data (`SCIOPTICON_DATA_DIR` overrides) |

The app lives in `../linuxTvApp`. Start the Silo fixture server separately.
`SCIOPTICON_URL` overrides its address for the suite; only use a trusted rig.
The account password is supplied locally.

## Prerequisites

- Linux JDK 21+ with `javac` (Gradle's shared JVM compilation needs a compiler;
  `SCIOPTICON_JDK` overrides autodetection).
- `Xvfb`, `xdpyinfo`, `xwininfo`, ImageMagick `import`/`identify`/`convert`.
- `libsecret-1-0`, `dbus-daemon` and `gnome-keyring-daemon`. The suite starts
  its own temporary bus and keyring for desktop tests. The main Gamescope
  suite simulates Gaming Mode without a keyring. Neither uses the host keyring.
- `python3` with `python3-xlib` for text entry, plus `evdev` in a venv (`ensure-gamepad.sh` creates `rig/.venv` if
  needed) for the virtual pad.
- VLC runtime (`libvlc.so.5`, `vlc` data/plugins) for in-app playback. The
  player uses VLCJ and starts VLC with software decoding for rig reliability.
- Optional: mpv and xcompmgr for composited Xvfb. The Gamescope variant
  uses `gamescope`, `gamescopectl`, Xwayland, Vulkan and the app’s normal
  renderer selection. It runs without a Steam client or a desktop window.
- A user with SDL3 access to the controller or read access to `/dev/input/js*`; the existing
  `gamepad.py` creates the device on `/dev/uinput`.

## Run the smoke suite

Use the disposable `rig` account on the test server. Set `SCIOPTICON_RIG_PASSWORD`
or store its password on a single line in `rig/.state/password` (mode 0600,
ignored by Git). Run from the repository root:

```bash
python3 rig/test_linux_tv.py

# Optional: close the player from X11 and check resume after restart.
# Runs through the first movie pause, then takes the exit path (python3-xlib).
SCIOPTICON_RIG_CLOSE_PLAYER=1 python3 rig/test_linux_tv.py

# Optional: scan the app's QR code in memory and check both pairing decisions.
# Requires JDK 21+ on PATH or SCIOPTICON_JDK and a local HTTP rig server.
python3 rig/test_device_login.py

# Local DNS-SD, HTTP identity, connection consent. Requires a JDK as above.
python3 rig/test_discovery.py

# Optional: two accounts, Watch Party, subtitles and audiobooks on a separate
# disposable Silo server with Redis. Requires Docker and FFmpeg.
python3 rig/test_server_features.py
python3 rig/test_party_access.py  # Watch Party availability, foreground refresh and opt-out (Xvfb, Tesseract)
python3 rig/test_party_next.py  # paused countdown and Change title (requires party_upgrades)

# These suites each start a new disposable server. Use the same binary,
# display and muted playback setup as above. Run them one at a time.
python3 rig/test_accounts.py  # invitations, temporary passwords and profile pictures
python3 rig/test_account_details.py  # saved households, renewal and cancellation (Tesseract)
python3 rig/test_sign_out.py  # sign-out and removal across two server addresses (Tesseract)
python3 rig/test_profile_verification.py  # profile PIN changes while browsing, playing and away
python3 rig/test_profile_keypad.py  # controller PIN verification, cancellation and retry
python3 rig/test_profile_picker.py  # household changes and saved profiles on Xvfb (Tesseract, python3-xlib)
python3 rig/test_profile_launch.py  # remember prompt, one viewer, PIN and multiple accounts
python3 rig/test_last_viewer.py  # quit partway through an account switch and relaunch
python3 rig/test_profile_return.py  # minimize on Xvfb; requires python3-xlib and JDK 21+
python3 rig/test_alerts.py    # inbox, calendar, multi-episode previews and access changes (Tesseract with English data)
python3 rig/test_series_links.py  # season and episode links, Specials, library scope, fallback and playback
python3 rig/test_playback_control.py  # live session commands, markers and pause expiry
python3 rig/test_alternate_version.py # controls, chapters and markers when Silo switches files (Tesseract)
python3 rig/test_version_switch.py # active track focus, reordered tracks and refused or late file switches
python3 rig/test_video_parts.py # split movies and episodes, whole-title progress and phone control (Python 3.13+)
python3 rig/test_seek_preview.py # thumbnail placement, title clock and buffered progress (Tesseract with English data)
python3 rig/test_embedded_subtitles.py # mpv and a server with embedded_subtitles_v1
python3 rig/test_burned_subtitles.py   # VobSub burn-in and returning to Off (Tesseract with English data)
python3 rig/test_search.py    # translation, people, filmographies and requests (Tesseract with English data)
python3 rig/test_box_sets.py  # box-set actions, progress and playback (Tesseract with English data)
python3 rig/test_detail_rows.py  # collections, recommendations, title facts and focus restoration (Tesseract with English data)
python3 rig/test_detail_cast.py  # linked cast, video-only people search, ambiguous names and retry (Tesseract with English data)
python3 rig/test_book_rows.py  # audiobook parts, related books, narrations and focus restoration (Tesseract with English data)
python3 rig/test_request_search.py  # Requests feedback, retry and audiobook results (Tesseract with English data)
python3 rig/test_voice_search.py    # voice input and cancellation (Tesseract with English data)
python3 rig/test_titles.py    # versions, automatic subtitles, collections and shuffle (Tesseract with English data)
python3 rig/test_track_preferences.py  # movie and series defaults, retry and one-play overrides (Tesseract with English data)
python3 rig/test_detail_actions.py  # description focus, track previews and trailers (Tesseract with English data)
python3 rig/test_detail_playback.py  # title-row versions, profile tracks and episode selection (Tesseract with English data)
python3 rig/test_detail_editions.py  # movie cuts, resume points and Auto within a cut (Tesseract with English data)
python3 rig/test_remux.py     # start a growing HLS playlist with alternate audio (Tesseract)
python3 rig/test_remote_episode.py  # approved phone, playback controls and reordered tracks (Python 3.13+, Tesseract)
python3 rig/test_remote_launch.py   # launch from a phone during standby or solo video (Python 3.13+)
python3 rig/test_speed_hold.py      # temporary 2× and restoration of the previous rate (Python 3.13+)
python3 rig/test_viewing.py   # marker skips and undo, rewind and preferences
python3 rig/test_playback_modes.py  # Next episode and Theme music on a disposable household
python3 rig/test_foreground.py  # library visibility, viewing preferences and profile changes on Xvfb
python3 rig/test_library_selection.py  # saved libraries across restarts, viewer changes and hidden libraries (Xvfb)
python3 rig/test_app_language.py  # profile language and translated controller screens (Xvfb, Tesseract)
python3 rig/test_reconnect.py   # partial outages and automatic and manual reconnect on Xvfb
python3 rig/test_session_expiry.py  # saved login renewal and account switching on Xvfb
python3 rig/test_up_next.py   # previews, spoilers and autoplay (Tesseract with English data)
python3 rig/test_up_next_countdown.py  # early autoplay, pause, rewind and dismissal (Python 3.13+)
python3 rig/test_library_rows.py  # profile row order and visibility in Recommended (Tesseract)
python3 rig/test_recommended.py   # library playback, progress dismissal and access changes (Xvfb, Tesseract)
python3 rig/test_legacy_taps.py  # local audiobook skips and explicit import after upgrade
python3 rig/test_badges.py    # profile isolation and badge placement at 1280×800
python3 rig/test_buffering.py # throttle video, verify a lower plan and restore
python3 rig/test_media_info.py # live throughput and playback in Media info (Tesseract with English data)
python3 rig/test_connection.py # automatic test, redirects and four-stream comparison
python3 rig/test_subtitle_style.py  # saved preferences and rendered subtitle color
python3 rig/test_subtitle_scope.py  # profile and device changes from a paused video (Python 3.13+)
python3 rig/test_caption_position.py  # mpv text placement on widescreen video (Python 3.13+)
python3 rig/test_subtitle_sync.py   # server timing, live updates and cue changes (Tesseract with English data)
python3 rig/test_subtitle_ai.py     # translation sources and transcription limits (Tesseract with English data)
python3 rig/test_subtitle_search.py # provider results and live caption selection (Tesseract with English data)

# Optional: SDL3 physical and Steam virtual gamepad icons, hotplug, overlay focus and mixed entry (python3-evdev, libXtst, xprop).
# Starts its own Xvfb to keep the simulated keypresses private.
python3 rig/test_input.py

# Test the Steam archive, including the bundled player and installer.
python3 rig/test_install.py
bundle=$(mktemp -d)
tar xzf "linuxTvApp/build/distributions/sciopticon-$(cat VERSION)-linux-x64.tar.gz" -C "$bundle"
SCIOPTICON_RIG_BINARY="$bundle/sciopticon-linux-x64/bin/sciopticon" rig/test-gamescope.sh

# Optional: test the native launcher without installing the Debian package.
tmp=$(mktemp -d)
dpkg-deb -x linuxTvApp/build/compose/binaries/main/deb/*.deb "$tmp"
SCIOPTICON_RIG_BINARY="$tmp/opt/sciopticon/bin/sciopticon" python3 rig/test_linux_tv.py

# Optional: headless Gamescope with Xwayland, Vulkan and gamescopectl.
# Runs the full suite and checks the final composited frames at 1280×800.
SCIOPTICON_RIG_BINARY="$tmp/opt/sciopticon/bin/sciopticon" rig/test-gamescope.sh

# Optional: Steam focus protocol in Gamescope. Requires python3-xlib.
SCIOPTICON_RIG_BINARY="$tmp/opt/sciopticon/bin/sciopticon" rig/test-gamescope.sh --overlay

# Profile selection when switching games, with a disposable Silo server.
SCIOPTICON_RIG_BINARY="$bundle/sciopticon-linux-x64/bin/sciopticon" rig/test-gamescope.sh --profile-return

# Original HDR10 and HLG on an SDR output. Use the extracted tarball with
# bundled mpv, ffmpeg with libx265 and the test_server_features.py image.
SCIOPTICON_RIG_BINARY="$bundle/sciopticon-linux-x64/bin/sciopticon" rig/test-gamescope.sh --hdr

# Optional: native mpv output on a separate composited display.
# Requires mpv, xcompmgr and a hardware decoder accessible to this user.
# Omit SCIOPTICON_RIG_REQUIRE_HW to also accept software decoding.
xvfb-run -a -s '-screen 0 1280x800x24 -nolisten tcp' bash -ec '
  xcompmgr -n & compositor=$!
  trap "kill $compositor 2>/dev/null || true" EXIT
  RIG_DISPLAY="$DISPLAY" SCIOPTICON_VIDEO_BACKEND=mpv SCIOPTICON_RIG_REQUIRE_HW=1 \
    python3 rig/test_linux_tv.py'

# Optional: verify a different screen size on a separate invisible display.
xvfb-run -a -s '-screen 0 1920x1080x24 -nolisten tcp' \
  sh -c 'RIG_DISPLAY="$DISPLAY" python3 rig/test_linux_tv.py'

# Optional: play a 4K original and switch between Deck and TV resolutions
# on a private Xvfb display. Requires xrandr and the test_server_features.py image.
python3 rig/test_display_resize.py
SCIOPTICON_VIDEO_BACKEND=mpv python3 rig/test_display_resize.py  # also needs xcompmgr
```

To keep a laptop responsive, run one suite at a time. On a host with a
systemd user session, the following limits the app and test driver together
to two CPU cores and 1 GiB of RAM. Use the extracted binary above to skip
Gradle. The limits below include the driver, the launcher and its children.
The optional Docker server runs outside the memory cap. It has its own
one-CPU limit and inherits the driver's CPU affinity. To pin both to a
subset of cores, put `taskset -c 0-1` before `nice` on a machine with
those logical CPUs.

```bash
systemd-run --user --scope -p CPUQuota=200% -p CPUWeight=10 -p IOWeight=10 \
  -p MemoryHigh=800M -p MemoryMax=1G -p MemorySwapMax=64M \
  nice -n 16 ionice -c3 env SCIOPTICON_RIG_BINARY="$tmp/opt/sciopticon/bin/sciopticon" \
  python3 rig/test_linux_tv.py
```

Unless `SCIOPTICON_RIG_BINARY` is set, the suite builds the
`:linuxTvApp:packageUberJarForCurrentOS` target with dependency verification.
It resets encrypted preferences, the local key, legacy preferences and the journal in
`rig/.state/test-app-data`, then launches with muted audio, fullscreen and
trace logs. Xvfb tests force software UI rendering. For Gamescope, Sciopticon
detects fullscreen from the environment and the suite checks compositor
screenshots.

The suite exercises HTTP approval, login, Home, movie controls and resume, replay,
audio and subtitle settings, quality changes to HLS, Search, episode playback,
manual and automatic Up Next within and across seasons, Continue Watching,
episode watched badges and actions, half-star ratings, Settings and
session restore. It also checks the window size, file permissions, player
state, per-session stop acknowledgements and color-bar pixels, then navigates
the library tabs, opens Home actions, checks Watchlist and Favorites through For You, changes
the calendar week and filter, and exits using the controller. Screenshots
go in `rig/screenshots/`; logs from the two launches go in
`rig/logs/app-first-run.log` and `rig/logs/app.log`. Only run one suite at
a time: they share a pad.

The checks expect the rig fixtures: two movies including *Test Pattern*,
one series *Test Show* (8 seasons, 25 episodes in season 1, one in each
subsequent season). The suite accepts a fresh profile or a Continue Watching
row above the movies. Playback changes
the disposable profile's server-side history. The suite restores the initial
watchlist, favorite and S01E06 watched choices on success. Manual app data is separate.

The discovery suite advertises five services on loopback. It checks that
duplicate deployments collapse into one result, mismatched and oversized
identities and redirects are rejected, and anonymous probes carry no session
or device headers. It also checks cancellation, protocol and port editing,
preservation of the base path and HTTP approval before setup.

The remote episode test uses an approved SiloCast phone to change both
audio and subtitles, then start the next episode. It reads the video size,
codecs and track languages from the playback controls after each change.
Both tracks move from second to first in the new file. During a delayed
start the phone sees the new clock without stale track IDs. Once ready,
the test checks the selected languages, pauses playback and stops the new session. It also
checks temporary subtitle positioning with mpv, including older numeric
values and changes made while Up Next is open. It measures the caption
inside the video pane and again after returning to full screen. VLC
declines the positioning command.

The phone launch test uses SiloCast v2 over loopback. It checks local
approval, server and profile matching, cancelled offers, unsupported
tracks, missing files, refused starts and disconnects during startup. It checks the
actual playback requests for version pins, resume rewind and subtitle
order. It also resolves idle and playing mDNS records and verifies that
turning Remote Control off prevents discovery in standby.

The speed test compares the video clock reported to an approved phone
with elapsed wall time while holding for 2× and after release. It also
checks interruptions by the phone and playback menu, short taps and the
speed of a fresh session.

The server features suite creates a loopback-only container from a locally
available `ghcr.io/silo-server/silo-server:latest` image (`SCIOPTICON_RIG_IMAGE`
overrides it). It runs first-admin and profile setup by controller, then
scans a generated movie and a two-part MP3 audiobook. It checks switching
between two accounts, automatic entry for the only unlocked viewer, a change to the other
household’s profile count without switching accounts, Watch Party defaults and opt-out,
room creation, joining a second profile’s room, changing guest playback
permissions, staging, scheduled transport, return to the lobby, room
closure and external subtitles. It decodes the host’s QR code in memory,
joins with a separate profile, checks that guests get no invitation token
and verifies that host leave and end actions default to Cancel. Servers
with party upgrades also exercise automatic advancement controls.
The suite switches menus above the timeline during a manual pause, checks
paused position and video after a track change, samples subtitle pixels
after the playback controls hide and opens server timing data when available.
On a paused movie, the suite measures preview acceleration, one seek per
release and the next tap.
It times a two-hour seek from beginning to end. It also checks author,
narrator and series prefix filters, audiobook completion, current chapter
selection on the book page, the description during playback, narration speed
and whole-book resume. It changes and cancels
a running sleep timer, jumps between files by chapter and bookmark, and checks
that cancelling removal leaves the bookmark selected. The mpv run also opens
a chapter whose start falls between two milliseconds at a file boundary.
The test server inherits the driver's CPU affinity and has a one-core CPU quota.
The database and generated media are discarded when the test ends.

The search suite uses a disposable Silo with synthetic translation and
Requests responses. It delays people results while checking titles, opens
a portrait and scrollable biography, retries a failed filter and reorders
a filmography while a title is open. It reverses both result rows on
return from detail, checks the active media filter and
verifies that one-character searches never reach Requests. It holds a
title to change Favorites from Search and checks that title actions and
library filters remain available in Movies and Shows. It also moves
the selected film to a different position in both Home and Discover,
then verifies that selecting it still opens that film. A mixed library
checks the Movies and Shows views of a two-page section, a profile override,
collection posters with overlapping personal and library IDs, and a named
collection group sorted after the ungrouped collections. Recommended shares
the menu's read, opens scoped titles and full rows, and follows a collection
when both its row and its position change. Personal collections are reordered
between visits to check focus, empty groups and the ungrouped list.

The Recommended suite uses real playback and a synthetic library layout.
It checks cancellation, stale progress after dismissal, a new position,
temporary failure, loss of access, retry, an empty library and a profile
hiding the library while a card menu is open.

The app language suite checks translated and custom row titles, film
actions, subtitle controls, sort and filter queries, request headers and
localized server errors on a disposable Silo. It covers device overrides,
cancellation, rejected writes and recovery. It switches profiles to exercise
Arabic and long Lithuanian tab names, verifies that media language
preferences are unchanged and checks fallback on older servers.

The box-set suite adds a synthetic collection to two real movies on a
disposable Silo. It checks Favorites, Watchlist, a refused watched change,
the next movie's resume position, restarting a completed set, nearby
movies on the detail page and **Explore all**. It reorders movies to
check focus on both pages, then simulates temporary and permanent errors.

The detail rows suite opens a movie and a series on a disposable server.
It supplies a six-title preview, two collections with the same ID but
different sources, a hidden library and a chain of recommendations.
It checks focus across reordering and late responses, navigation back
to episodes and compatibility with servers without `item_collections`.

The request search suite delays and refuses a lookup, then checks that
retrying leaves library results in place. It distinguishes an empty response
from titles already in the library and follows a simulated audiobook through
Search, detail, My requests and a paged Discover row. Hiding Audiobooks removes
the audiobook results. The test never contacts a request provider.

The voice search suite puts temporary stand-ins for `pw-record` and
`whisper-cli` on `PATH` and isolates the PipeWire connection. It checks
the mono WAV input, a stalled recorder, silent input, failed recognition,
cancellation during both stages and focus on the matching film. No microphone
or speech model is required.

The playback control suite blocks the control socket and simulates terminal
HTTP 410 responses on progress and track changes. It also refuses an intro
preference change, retries and verifies the skip on resume, undo and
persistence after relaunch. With the socket connected, the suite adds an
intro during playback and sends pause, message, resume and stop commands
from a disposable admin account. Both paths check that the app returns to
the library and Silo acknowledges the final stop.

The account details suite reads the names on two saved households, cancels
renewal and signs in again with just the password. It checks that sign-out
defaults to Cancel and preserves a shared server. The sign-out suite checks
ordinary sign-out across restart, switching back to a remaining server and
returning to setup after removing the last server.

The profile verification suite changes a PIN while browsing, during playback
and while the app is closed. It checks that a pending stop survives relaunch
and settles on the verified viewer’s next playback.

The keypad suite enters a leading zero, mixes keyboard and controller input
and cancels a delayed reply. It checks that an incorrect PIN preserves focus
and that managing a household requires the primary profile’s PIN.

The picker suite deletes a neighboring profile, renames the viewer during
PIN entry and checks each login’s saved household when Silo returns 503.
It checks focus after Retry and removes a viewer while the keypad is open
to verify that the remaining profile still requires an explicit choice.

The profile launch suite exits during the first startup choice, declines to
remember a viewer and restarts with a lone viewer, a new PIN, a second
profile and a second account. The main suite accepts **Remember** and
checks that the saved viewer opens automatically.

The last viewer suite closes the app at two households’ profile pickers
and checks which viewer’s spoiler setting loads on return. It adds a PIN,
clears the active profile, deletes the remembered viewer and closes the
app during sign-in on a second server address.

The profile return suite distinguishes losing focus from hiding the window.
It checks navigation history, running and paused playback, a quick relaunch,
an unanswered prompt and both timer deadlines. The Gamescope variant switches between
the app, a mock Steam overlay and a second game on the headless display.

The session expiry suite simulates a temporary failure and an expired
login. It checks the saved username, navigation history, account count
after signing in again and access to a second household after relaunch.
It also interrupts renewal during startup and retries the profile load.

The alerts suite checks week jumps, filter shortcuts, retry and navigation
past empty days. It moves a release to another day and delays a reorder to
check focus after detail and after further input. It also checks
links into a shared video, matching and distinct descriptions, the last of
eleven tabs, translation credits, spoiler settings and the playback target.
It reads episode and series facts from screenshots, including a timestamp
that crosses midnight, date-based episode labels and optional advisory ages.
With the inbox off, it changes access over the catalog socket, delays an
old title response and checks that a refused page closes its menus and
can recover. It also checks episode removal, library removal and restoration,
a single short library response, collections, search filters and Requests
permissions. Xvfb exercises a change made while Sciopticon is in the background.

The title suite selects a specific version of a film and changes English
audio to French. The automatic subtitle preview must change from Off to
the English sidecar and match playback. A normal start must use the
original settings. It then seeks, resumes with a different audio
track over HLS and samples short captions after the controls hide. The
same frame must show the 16:9 pattern at the correct height on the
Deck's 16:10 display, with black bars clear of the hidden controls.
Rewinding before the first segment must preserve the session, track
choices, pause and requested time on the timeline. From the series menu
it picks a version and audio track for the second episode and checks that
the same card regains focus after playback. During shuffle the suite
checks that the audio menu keeps the commentary name and removes duplicated
language, codec and layout text. It also checks watched state and collection
edits. With VLC it starts a second JVM using the app's classes (JDK 21+
on PATH or `SCIOPTICON_JDK`). It forces garbage collection during 12
early exits and fails if a native callback is lost.

The track preferences suite checks a refused save and retry, then compares
previews with the server's choices for both movie versions and another
episode of the series. It saves a new default while paused, checks the next
play, and clears both series choices to restore the library defaults. The
series prefers Italian. Its embedded track must appear before the English
sidecar and keep its original index when selected for one play.

The detail actions suite moves focus and immediately selects Favorites
to check that Watchlist stays untouched. It also navigates while versions
load, then opens the first version's track menu. It checks automatic
previews with unknown audio, a saved subtitle track, forced captions
and an explicit Off choice. It checks that unsupported tracks stay
visible and that navigation skips them in both directions. A loopback proxy varies
description length, trailer permissions, responses and available trailers. It
checks cancellation and decodes the selected trailer's QR code in memory.
A private `xdg-open` records the browser request, refuses it once and
accepts a retry without opening YouTube. The suite also opens trailers
from the movie and series rows, supplies a real video as a local extra
and checks its still, file ID, start position and focus after playback.

The buffering suite creates its own server. A loopback proxy throttles a
generated video after startup. The test checks the delayed loading indicator,
measured throughput, the server's lower HLS stream, the controller prompt
and a return to the original file. Any learned limit stays on that disposable
server. Set `SCIOPTICON_RIG_REMOTE=1` with Python 3.13+ to check that an
approved phone sees the stall and recovery separately from loading.

The Media info suite uses the same stream. It reads two changing network
measurements from the open panel, then checks that pausing there or
switching tabs preserves the intended playback state.

The seek preview suite supplies different thumbnail sheets for two discs.
It measures the playhead, thumbnail and chapter gaps in screenshots, reads
the target time and checks that cancellation doesn't move playback. On mpv
it also checks that the buffer stops at the end of the current file.

The connection suite gives a disposable server a separate loopback download
origin. It checks the quick test’s cutoff, the manual test’s measurement
window, and that every redirected download omits Silo identity headers.
It also runs `CheckDirect.java` in a JVM with a private hosts file. A
loopback server checks concurrent range reads, ordered delivery, recovery
after a short read, an error or an incorrect offset, stopping when
the file changes and cancelling outstanding requests when playback closes.

The viewing suite covers a profile switch, saved and temporary library
filters, clearing a device override, saved rewind time, cycling intro
preferences after an undo, early Up Next and resetting playback without
clearing profile spoiler settings.

The playback modes suite checks an interrupted two-setting save, restoration
of profile defaults and a second device. It turns autoplay on during a
paused episode and checks that Off closes the player at the end. A generated
`theme.mp3` exercises Once, Loop and Off on movie and series pages.

The foreground suite changes library visibility, spoilers and the household
list on a disposable server while the window is inactive. It checks which
library stays selected and the saved profile count during an outage. It
delays a settings response until after a new edit to verify that the
viewer’s choice survives.
The library selection suite omits a saved library from the first response
after a restart. It checks the retry, independent choices for four tabs
and two viewers, and replacement of a hidden selection only when another
library is visible. Hiding Audiobooks keeps Music and its sort order.
The reconnect suite interrupts discovery and library reads independently.
It checks tab visibility, controller retry, automatic recovery and anonymous
server checks that pause during playback.
The series links suite checks where focus lands after seeking over credits,
playing into them while the next season loads and leaving a replay early.
The Up Next suite checks the paused video, the dimmed backdrop and a
seven-title On Deck row, including requests for spoiler-protected artwork.
It reads the episode title, runtime and translated description
from screenshots, retries a refused autoplay change and checks focus after
visiting On deck. It also checks spoiler settings and return focus during
shuffle and verifies that changing autoplay leaves a cancelled countdown stopped.
The countdown suite pauses near the end from an approved phone, rewinds
and verifies a single advance at the final frame. It delays episode lookups
until after the prompt point and after playback ends, measures the five
seconds allowed for a late choice and checks that Up Next replaces live
Media info. Navigation or dismissal keeps autoplay cancelled through the credits.
The subtitle style suite checks that previewing a custom opacity preserves
it, that confirmed profile edits reach a second display and that device
overrides leave that display alone. It samples rendered text after a restart.
Set `SCIOPTICON_RIG_REMOTE=1` to also switch the audio from an approved loopback
phone and check that changing subtitles keeps the new audio and pause state.

The subtitle scope suite switches between profile and device settings from
the player. It compares the paused decoder's delay with a second display's
settings, refuses the last part of a reset and checks that temporary phone
changes survive a successful retry.

The caption position suite measures yellow text against the edges of a
gray picture with and without black bars encoded in the file. It supplies
the asymmetric bar measurements in Silo's playback plan. An approved phone
changes the position and stretches the video, then pauses it so the test
can check clearance above the timeline and below the title.

The embedded subtitle suite checks ordinary ASS dialogue at its authored
margin and samples a positioned sign before, during and after opening the
playback menu. Closing the menu must bring the sign back on the same paused
frame without a seek or decoder restart.

The burn-in suite generates a VobSub track and selects it while paused.
It samples the picture to verify that the cue appears on the transcoded
stream and disappears when Off restores the original at the same position.
It checks the menu explanation and, with `SCIOPTICON_RIG_REMOTE=1`,
verifies that the phone cannot move or retime burned-in captions.

The subtitle sync suite needs a server with external subtitle sync enabled.
It controls the worker’s responses and disables the playback socket for
one session to exercise polling. Timing edits, caption delivery and playback
use a disposable Silo server. A second session uses live notifications.
The suite checks the progress and result text, rendered cues, a rejected
reload, local delay, subtitles Off and confirmation before a shared reset.

The subtitle AI suite supplies a mixed subtitle inventory and simulates
the server’s AI status, job responses and transcription limits. It checks
the visible source labels and the exact file, session, language and track
sent after confirmation. With `SCIOPTICON_RIG_REMOTE=1`, it also checks
that an approved phone receives only playable track IDs. After a quota
refusal, only the most recent accepted job should still be polled. It
requires no AI provider or quota.

The subtitle search suite withholds a real Silo track until a simulated
provider or AI job supplies it over the playback socket. It checks the
library language with automatic subtitles off, result details, confirmation,
both orders of delivery, conflicting IDs, timeout,
refusal and manual recovery. It also checks job progress, completion
after closing the menu, cancellation, failure and choosing Off while a
job runs. The disposable server handles track changes and serves the
captions sampled from the video frame.

Useful environment switches:

- `SCIOPTICON_RIG_REMOTE=1` runs the SiloCast phone checks during the main controller
  suite. The phone resolves the receiver over loopback mDNS, checks the
  playing flag and server, requests approval, then turns discovery off
  and checks that it stays off on the next play. Requires Python 3.13+
  with OpenSSL PSK support. Rig sessions never advertise on your LAN.
- `SCIOPTICON_RIG_CLOSE_PLAYER=1` sends `WM_DELETE_WINDOW` during a paused movie,
  checks the stop acknowledgement and terminal journal entry, then restarts
  the app and compares the new session's resume position to the paused frame.
- `SCIOPTICON_RIG_STATE=/path` moves the state root.
- `SCIOPTICON_RIG_VENV=/path` sets the gamepad's Python venv.
- `RIG_VISIBLE=1` uses the caller's display for manual launches only.
- `SCIOPTICON_JDK=/path/to/jdk` selects a JDK with `javac`.
- `RIG_PRESS_HOLD`, `RIG_PRESS_GAP`, `RIG_ACTION_GAP` tune virtual-pad timing.

## Build and run manually

```bash
rig/build-app.sh          # produces linuxTvApp/build/compose/jars/sciopticon-linux-x64-<version>.jar
rig/run-app.sh            # builds if needed, starts app on Xvfb :99, writes logs/app.pid
rig/stop-app.sh
```

`run-app.sh` defaults: `SCIOPTICON_SERVER_URL=http://127.0.0.1:8091`, fresh/reused
data at `rig/.state/app-data`, audio muted (`SCIOPTICON_MUTE_AUDIO=1`), undecorated
fullscreen at the display resolution (`SCIOPTICON_FULLSCREEN=1`), and rig trace logging
(`SCIOPTICON_RIG_TRACE=1`). For normal (unmuted, decorated) runs launch the jar
directly or set those env vars to `0`. The launcher copies the JAR into the
ignored log directory so a rebuild cannot corrupt a running JVM's classpath.

## Virtual gamepad

`ensure-gamepad.sh` starts a copy of the Sciopticon rig's `gamepad.py` and
waits for `http://127.0.0.1:8766/health`. `pad.sh` is a small curl front-end:

```bash
rig/pad.sh state
rig/pad.sh press A
rig/pad.sh release A
rig/pad.sh press START
rig/pad.sh axis x 0.8
rig/pad.sh reset
```

Use `drive.py` for controller actions. For text entry, the test driver
checks that the focused X11 component belongs to the Sciopticon process it
started. It sends key events directly to that field, including Enter.

```bash
python3 rig/drive.py actions Down,Right,Select
```

Open **Settings → Controller guide** in the app for player and menu actions.

## App trace markers

With `SCIOPTICON_RIG_TRACE=1` the app writes `[rig]` lines to stderr (in
`rig/logs/app.log`): `server-connected:`, `login-success:`, `authenticated`,
`profile-selected:`, `shell:entered:Home`, `home-loaded:`, `open-detail:`,
`detail-loaded:`, `seasons-loaded:`, `episodes-loaded:`, `open-player:`,
`player-started:`, `player-pause:`, `player-play:`, `player-seek:`,
`video-engine:`, `video-state:`, `player-ended:`, `player-stop:`, `episode-focus:`, `player-back`
and `back:`. Each start is matched against fresh log output and its session ID.

## Notes and limits

- The rig launcher provides an SDL3 mapping specifically for the virtual
  Xbox pad. Its extra digital trigger buttons shift Back and Start relative
  to a standard 360 controller.
- `test_input.py` checks physical and Steam virtual gamepad icons, hotplug,
  mixed text entry and password masking when a button is released or the
  app loses focus. It uses private X11 root properties to simulate Steam
  diverting input to an overlay without a window focus change. The
  main Gamescope run exercises real compositing. With `--overlay` the rig
  enables Gamescope's Steam integration and sets up a mock overlay. Gamescope
  keeps keyboard focus on the game in one mode and gives it to the overlay
  in the other. A mock URL handler checks the focused field's position,
  one keyboard request per edit and dismissal on Enter, A and B. It also
  checks that the HTTP prompt and login form leave the keyboard closed.
  Both variants run without launching the Steam client.
- The virtual pad daemon from the Sciopticon rig must not be duplicated if one
  is already running on `127.0.0.1:8766`; `ensure-gamepad.sh` reuses it.
- Tests decode audio into a dummy output in VLC or a null output in mpv.
  Normal runs keep audio enabled. The suite defaults to VLC. The mpv variant
  checks the active backend and can require a hardware decoder. Both paths
  exercise the same Compose controls and video pixel checks.
- Playback progress/recommendations are per Silo profile; the rig test starts
  with a fresh app state directory but shares the existing rig profile's server
  progress. The movie test selects Start Over when a resume action exists.
- State and logs are disposable and ignored by git.
