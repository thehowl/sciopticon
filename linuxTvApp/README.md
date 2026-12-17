# linuxTvApp — Silo Linux TV

Native Linux companion port of the Android TV client. It reuses Silo's shared
Kotlin Multiplatform networking/domain code from `:shared` and adds a Compose
Multiplatform Desktop UI, Linux persistence bindings, joystick input and
embedded mpv and libvlc playback.

If you have the archive, start with [Steam Deck or per-user installation](#steam-deck-or-per-user-installation).
In the source tree, `docs/linux-port.md` covers the architecture, test
results and known gaps; `rig/README.md` explains the headless test rig.

## Build

```bash
# JDK 21 with javac is required for the shared KMP module's Java compile step.
JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=$HOME/Android/Sdk \
  ./gradlew :linuxTvApp:packageUberJarForCurrentOS
```

The runnable jar is written to
`linuxTvApp/build/compose/jars/silo-linux-tv-linux-x64-0.1.0.jar`. Desktop
dependencies are recorded in `gradle/verification-metadata.xml` like the
Android modules, so the normal strict verification runs.

### Steam Deck or per-user installation

Build the launcher and bundled Java runtime with
`./gradlew :linuxTvApp:packageLinuxTar`. Extract
`linuxTvApp/build/distributions/silo-linux-tv-amd64.tar.gz` into a directory
you own on a compatible x86-64 Linux system. Keep `bin` and `lib` together.
The archive includes the JDK's runtime, so its minimum glibc version depends
on the JDK you built with. The local Ubuntu build needs glibc 2.38 or newer.
Install a native mpv executable for fullscreen playback or use the VLC
libraries described [below](#run). The launcher doesn't need root access.

In Desktop Mode, open Steam, choose **Add a Non-Steam Game → Browse** and select
`silo-linux-tv/bin/silo-linux-tv`. Use the **Gamepad** controller template
and leave the compatibility tool (Proton) unchecked. Start Silo from the
Non-Steam library in Gaming Mode. Press A on a text field, then Steam + X
to open Steam's keyboard. If the keyring is locked, choose **Use a code**
to sign in for this session.

### Debian package

For a personal installation, build on the distribution you plan to use:

```bash
JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=$HOME/Android/Sdk \
  ./gradlew :linuxTvApp:packageDeb
```

This requires `dpkg-dev` and `fakeroot`. The package in
`linuxTvApp/build/compose/binaries/main/deb/` includes a Java runtime, a
desktop entry and `/opt/silo-linux-tv/bin/silo-linux-tv`. Its package
dependencies include libsecret, libvlc and VLC plugins. It recommends mpv.
A running Secret Service is needed to remember sessions.

This local development build uses the repository's branding. Before
distributing a fork, review `TRADEMARK.md` and the Linux TV section of
`THIRD_PARTY_NOTICES.md`. Both files are in the source tree and the archive.

## Run

```bash
java -jar linuxTvApp/build/compose/jars/silo-linux-tv-linux-x64-0.1.0.jar
```

Runtime requirements on Linux:

- `libsecret-1-0` and an unlocked Secret Service keyring to remember sign-ins.
- Optional: mpv on a composited X11 or Xwayland display. Silo checks
  `/usr/bin/mpv`, `/usr/local/bin/mpv`, and `~/.local/bin/mpv` in order.
  In fullscreen mode mpv tries safe hardware decoders. It uses GPU output
  with DRI3 and X11 image output on displays without direct rendering.
- `libvlc5` and VLC plugins/data for fallback and windowed playback (`libvlc.so.5` in the dynamic
  linker path). VLC callback frames are drawn by Compose so player controls
  overlay full-screen video.
- A controller supported by SDL2 (recommended), an Xbox-style
  `/dev/input/js*` device, or the keyboard arrows/Enter/Escape/Space/M.

Environment variables:

- `SILO_DATA_DIR` — durable state directory (default
  `~/.local/share/silo-linux-tv`).
- `SILO_SERVER_URL` — optional prefill for the server setup field.
- `SILO_MUTE_AUDIO=1` — send decoded audio to a silent output for testing.
- `SILO_VIDEO_BACKEND=vlc` — always use the VLC callback renderer.
- `SILO_MPV` — absolute path to a trusted native mpv executable. To use one
  elsewhere on the Deck, put `SILO_MPV="/home/deck/Applications/mpv" %command%`
  in Steam’s Launch Options, using your actual path.
- `SILO_SOFTWARE_DECODE=1` — disable hardware decoding in mpv. VLC defaults
  to software decoding; set `0` to let VLC use hardware as well.
- `SILO_FULLSCREEN=1` — fill the display. This is automatic under Steam
  or Gamescope; set `0` to force a window.
- `SILO_RIG_TRACE=1` — emit `[rig]` state events on stderr for the test rig.
- `SILO_GAMEPAD=/dev/input/jsN` — force a specific joystick device.

## Controller

| Input | Action |
|---|---|
| D-pad / either stick | Move focus. Left and Right seek 10 seconds during playback. |
| A / Enter | Select. During playback, reveal hidden controls or toggle play/pause. |
| X / Space | Play the Home selection or toggle playback, even with controls hidden. |
| B / Escape | Go back or dismiss a panel. |
| Up | Playback options: audio, subtitles, server qualities and episode autoplay. |
| Down | Open Up Next during episode playback when a successor is available. |
| Start / Y / M during playback | Skip the current marked intro, recap, preview or credits. Otherwise open Up Next. |
| LB / RB or Page Up / Page Down | Seek 10 seconds, change personal lists, or page through weeks on Calendar. |
| Start / Y / M in the shell | Switch profile, open Settings, sign out, or exit Silo. |

For Steam Input, use the standard **Gamepad** template. SDL2 handles mapped
controllers, including disconnects and reconnects. Silo ignores gamepad
input while its windows are in the background or Gamescope reports that
an overlay has taken input focus. Select a field with A, then type or paste
using Steam's keyboard (Steam + X) or a physical keyboard. Press Enter or
A to accept, or Esc or B to cancel. Y also accepts the text.

For a TV, set `SILO_FULLSCREEN=1`. A bare domain uses HTTPS. Type
`http://` explicitly for an HTTP server. At first connection, an HTTP server
requires explicit approval for that host and port. Use HTTPS whenever
possible. The app encrypts preferences with a key stored in Secret Service
and migrates the former `state.properties` on first successful unlock. When
secure storage is unavailable, the login screen warns that your session
will end when you exit. Unlock your keyring and restart to recover saved
sessions. The app leaves any existing state file untouched in that mode.

To quit without signing in, press B to return to **Connect to Silo** or
**Accounts and servers**, then choose **Exit Silo**. At the initial server
screen, B focuses the exit button and A confirms.

**Settings → Accounts and servers** lists saved logins by server. Choose
**Add account** to sign in as another user, or **Connect to another server**
to enter a new address. Switching accounts opens the profile picker, where
protected profiles require their PIN. You can also choose **Accounts** from
the profile picker without signing out.

From **Switch profile** or the profile picker, choose **Manage profiles**
to add, edit or remove other household profiles. Enter the primary PIN if
asked. Child profiles start with a PG limit and require a library selection.
Changing or removing your current profile sends you back to the picker.

Choose **Use a code** at sign-in to scan a QR code or type the eight-character
code on another device. Compare the details before approving. Back withdraws
a pending code on servers that support cancellation. To authorize another
screen from Linux, open **Settings → Pair a device**. Directory credentials
use the password form. For OIDC, complete the code flow on the other device.
If the server recognizes the network identity of this machine, it also
offers a button to sign in as that user.

**Settings → Experimental → Watch Party** enables rooms on a compatible
server. The packaged app defaults to off; Gradle's development run defaults
to on. Choose **Watch Party** on a movie or episode to host with a title,
or open the profile menu to host, join by code or rejoin a recent party.
Use **Browse for a title** to stage or suggest another selection. In a party,
the host or an authorized guest requests play/pause and seeks from the room.
B or Down opens the party controls. The host can stop playback for everyone
and return to the lobby, or end the party from there.

When a profile has an audio library, **Audio** appears beside the video
tabs. Audiobooks use one timeline across all parts. Press Up to choose
a chapter, set narration speed or a sleep timer, or add, revisit and remove
bookmarks. Bookmarks stay on this device for the current server and profile.

On Home, a preview follows the focused card. Press RB to change watchlist,
favorite or watched status, or remove a card from Continue Watching or Next Up.
In Movies or Shows, press RB for sorting, genre and rating filters, library
sections and collections. In Search, RB opens matching people. Choose **More**
on a title with cast credits, collections or a box set to browse related titles.
On Home, **Explore all** opens the full list at the end of a row.

**Settings → Notifications** opens your profile's inbox and notification
preferences. **Settings → Connection speed** runs a manual test of your
media connection. It can transfer up to 1 GB and reports the measurement
to the server for automatic playback quality. Press B to cancel.

When your server and profile allow Requests, press LB in Search or open
**Requests** in the profile menu. Use Left and Right on the header to
switch between your requests and title search. Confirm to request a title
or cancel your own pending request. Servers that support follows also offer
**Notify me** on other users’ requests.

Use **+ Watchlist** and **+ Favorite** on a title to save it to **For You**.
Choose the same button again to remove it. Press X on a For You header to
open your collections. In Calendar, use Left/Right for
days, Up for filters, and X to jump back to today.

During solo video playback, press Up → Subtitles → Find and manage subtitles.
Available services depend on the server and profile. Download a matching
subtitle to the server, sync external subtitles, or request transcription or
translation. AI work requires confirmation. You can check or cancel jobs
under **AI jobs**. Use **Reload tracks** to see completed subtitles. Earlier
and Later adjust timing on the current player in 100 ms steps. Server sync
and resets affect everyone using that file.

On series detail, choose a season and press Down to select an episode.
Returning from the player focuses the episode you last played. Up Next
offers **Play next** and **Keep watching**. When playback finishes, choose
the next episode or replay the current one. To play successive episodes,
enable **Play next automatically** under **Up → Playback**. This per-profile
setting defaults off. During the five-second countdown, move focus to
cancel automatic playback or press B to return to detail.
