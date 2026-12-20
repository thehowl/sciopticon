# Sciopticon

A native [Silo](https://github.com/Silo-Server) client for Steam Deck Gaming Mode and x86-64 Linux. The download includes Java, mpv and its codecs.

<video controls width="800" src="https://drop.howl.moe/8767234373-sciopticon-demo.webm?v=2" aria-label="Browse a series, play an episode, skip ahead and explore On Deck in Sciopticon"></video>

Watch the 28-second demo (silent, 60 fps): [WebM](https://drop.howl.moe/8767234373-sciopticon-demo.webm?v=2) · [MP4](https://drop.howl.moe/6d9bca724d-sciopticon-demo.mp4?v=2)

## Installation

1. In **Steam Deck Desktop Mode**, right-click [install-sciopticon.sh](https://zxq.co/api/v1/repos/howl/sciopticon/raw/scripts/install-sciopticon.sh). Choose **Save Link As…** and save the Bash script in **Downloads**.
2. In Dolphin, open the file’s **Properties → Permissions** and enable **Is executable**. Double-click the script and choose **Execute**. It installs the [latest release](https://zxq.co/howl/sciopticon/releases/latest) and adds the Steam shortcut.
3. Return to Gaming Mode and open **Library → Non-Steam → Sciopticon for Silo**. Leave Proton off and use Steam Input’s **Gamepad** template.
4. Choose **Find servers** or enter your Silo web address. Prefer HTTPS. Choose **Use a code** to sign in by phone.

**Other Linux desktops:** Run `bash ~/Downloads/install-sciopticon.sh` as your normal user. Append `--no-steam` for a desktop-only install. The installer needs Bash, Python 3, curl, tar, `flock` and `sha256sum`.

**Updates:** Use the profile menu. In Gaming Mode, reopen Sciopticon from Steam after the update exits. On desktop it restarts automatically. Your server, login and profile carry over.

## Feature comparison

Sciopticon on `main` and [Silo for Android](https://github.com/Silo-Server/silo-android/tree/ee5370fbe436bac748aa22a1513ad194ed6f81ee) as of 21 December 2026. Availability depends on your server, profile permissions, media and hardware.

**All three apps support:**

- **Accounts:** multiple servers and logins, separate profiles, PINs and parental controls.
- **Browsing:** customizable Home rows, library filters, movie box sets, cast and crew, recommendations, watchlists, favorites, a release calendar and media requests.
- **Movies and series:** resume, watched status, editions, split movies and episodes, extras, shuffle, chapters, seek previews, intro and credit skips, autoplay and On Deck.
- **Playback:** quality and speed controls, track and language selection, audio and subtitle timing, subtitle search, styling and translation, and audio transcription.
- **Audio:** music library browsing and audiobooks with chapters, bookmarks, adjustable skip intervals and sleep timers.

| Feature | Android TV | Android phone or tablet | Sciopticon |
| --- | --- | --- | --- |
| Offline downloads | No | Movies, shows, audiobooks and books | No |
| E-book and comic reader | No | Yes, with bookmarks and reading progress | No |
| Picture-in-picture | No | Outside Watch Party | No |
| Phone remote | Start and control playback | Start and control playback on a TV or paired Roku | Start and control solo video on the same server and profile, with approval |
| Send to Chromecast | No | Yes | No |
| 4K, HDR and Dolby Vision | On supported devices | On supported devices | 4K direct play; bundled mpv can map HDR10 and HLG to SDR on the GPU. No Dolby Vision output. |
| Match display refresh rate to video | Optional | Automatic when supported | No |
| Audio passthrough | Yes, including HD audio | On supported devices | No |
| Choose a file version | Before or during playback | Before or during playback | Before playback; **Playback → Version** switches files for the same cut and part during solo video |
| Watch Party | On by default | On by default | On by default; turn off in **Settings → Experimental** |
| Search | Text and voice | Text and voice | Text; optional local voice search with PipeWire and whisper.cpp |
| Interface language | Selectable | Selectable | 39 languages for navigation, row titles and common actions. Some screens remain in English. |
| Main controls | Remote or gamepad | Touch, double-tap to skip, hold for 2× | Gamepad or keyboard, hold for 2× during solo video |
| Resume from the device home screen | Watch Next | No | No |
| YouTube trailers | Open in another app | Open in another app | Open in a browser if available, or scan a QR code |
| Notifications | No inbox in the menu | Push alerts and linked inbox | In-app inbox |
| Viewing history | History page | No menu entry | History page |
| Personal collections | Browse and shuffle | Create and change contents | Create, edit, rename and delete |
| Hide unwanted recommendations | No | **Not interested** | **Not interested** |
| Rate a title yourself | No | No | One to five stars |
| Edit metadata and artwork | No | With permission | No |
| Link another sign-in provider | No | Yes | No |

**Auto quality** prefers an original that fits your screen and connection. It can downscale a larger file locally and keeps the current stream playing when you dock or undock. Set resolution and bitrate limits or choose how to handle buffering and dropped frames in **Playback and spoilers**.

## Controller

**Settings → Controller guide** shows shortcuts for your current controller. When seeking, a tap skips 10 seconds by default. Hold to preview, then release to jump. Move down twice during playback to browse **On deck**.

## Configuration

**Settings → Languages and subtitles → App language** follows your device by default. Choose a language for your profile without changing audio, subtitles or descriptions.

Since 0.3.7, all variables use the `SCIOPTICON_` prefix. Update any custom Steam settings in **Properties → Launch Options**, for example `SCIOPTICON_SOFTWARE_DECODE=1 %command%`.

| Variable | Effect |
| --- | --- |
| `SCIOPTICON_SERVER_URL` | Prefill the server address on first setup. |
| `SCIOPTICON_DATA_DIR` | Store the session and preferences here. Default: `~/.local/share/sciopticon`. |
| `SCIOPTICON_FULLSCREEN` | `1` for fullscreen, `0` for a window (requires VLC). |
| `SCIOPTICON_MPV` | Use an absolute path to a different mpv executable. |
| `SCIOPTICON_VIDEO_BACKEND=vlc` | Use the system’s VLC libraries. |
| `SCIOPTICON_SOFTWARE_DECODE=1` | Disable hardware decoding. VLC uses software by default; `0` allows hardware decoding. |
| `SCIOPTICON_GAMEPAD=/dev/input/js0` | Use a specific joystick device. |
| `SCIOPTICON_STEAM_KEYBOARD=0` | Disable automatic Steam keyboard requests. |
| `SCIOPTICON_VOICE_MODEL` | Enable voice search with an absolute path to a [whisper.cpp model](https://huggingface.co/ggerganov/whisper.cpp). Requires `pw-record` and `whisper-cli` on `PATH`. |
| `SCIOPTICON_MUTE_AUDIO=1` | Silence playback for testing. |
| `SCIOPTICON_RIG_TRACE=1` | Log test events and limit discovery to loopback. See the [test rig](rig/README.md). |

The installer accepts `SCIOPTICON_INSTALL_ROOT` (default `~/apps/sciopticon`) and `SCIOPTICON_VERSION` (default: latest release).

## Troubleshooting

- **Installer closes immediately:** Run `bash ~/Downloads/install-sciopticon.sh` in Konsole to see the error.
- **No Steam shortcut or artwork:** Restart Steam. If needed, add `~/.local/share/applications/sciopticon.desktop` as a non-Steam game. To refresh artwork, exit Steam fully and rerun the installer.
- **Keyboard stays closed:** Use the shortcut shown beside **Keyboard** while editing, or choose **Use a code** at sign-in.
- **Server missing:** Enter Silo’s main web address. Check that you haven’t used the Jellyfin compatibility port.
- **Android can’t find Sciopticon:** Open **Play from phone** in the profile menu or play a solo video. Check **Settings → Remote Control**. Use the same network, server and profile on both devices. Allow multicast and direct connections. Approve only connections you requested.
- **Player missing:** Keep the entire archive together and launch `run-sciopticon.sh`. Bundled mpv needs a composited X11 or Xwayland display. Windowed playback needs VLC.
- **Stuttering video:** Check **Settings → System information** for the last decoder. Try a lower quality or switch to software decoding.
- **Sign-in is temporary:** Unlock the desktop keyring or restore the original `state.key` alongside `state.enc`, then reopen Sciopticon. Keep both files private.

## Build

On x86-64 Linux, use JDK 21, a C compiler, libc headers, curl and unzip. For a development run, install libsecret and either mpv (fullscreen) or VLC (windowed).

```bash
./gradlew :shared:desktopTest
./gradlew :linuxTvApp:run
```

To build and test the Steam Deck archive on Debian 13 amd64:

```bash
sudo apt install openjdk-21-jdk mpv libsecret-1-0 file binutils python3 curl gcc libc6-dev unzip
scripts/bundle-player.sh
./gradlew --dependency-verification=strict :linuxTvApp:packageLinuxTar
scripts/prepare-release.sh
python3 rig/test_install.py
```

Find the archive, SHA-256 checksum and `latest.json` in `linuxTvApp/build/distributions/`. See the [port notes](docs/linux-port.md) for platform limits.

## License and attribution

Sciopticon is an independent fork of [Silo Android](https://github.com/Silo-Server/silo-android), licensed under [AGPL-3.0-or-later](LICENSE). Silo is a trademark of Silo Media L.L.C. See the [trademark policy](TRADEMARK.md) and [third-party notices](THIRD_PARTY_NOTICES.md). The Steam artwork and installer come from the original Sciopticon project.

The demo uses a sample library with footage and images from [NASA](https://images.nasa.gov/), NASA/JPL-Caltech/University of Arizona and NASA/JPL/Space Science Institute.
