# Sciopticon

A controller-first Linux client for [Silo](https://github.com/Silo-Server). Browse movies, series and audiobooks, manage your watchlist and play media in Steam Deck Gaming Mode. The x86-64 archive includes Java, mpv and its codecs.

![Sciopticon for Silo](https://zxq.co/api/v1/repos/howl/sciopticon/raw/linuxTvApp/assets/capsule.png)

## Installation

In **Steam Deck Desktop Mode**, save [install-sciopticon.sh](https://zxq.co/api/v1/repos/howl/sciopticon/raw/scripts/install-sciopticon.sh) to **Downloads**. In Dolphin, right-click the file, open **Properties → Permissions** and enable **Is executable** if needed. Double-click the file and choose **Execute**. No terminal or command-line options are needed.

The installer fetches the [latest release](https://zxq.co/howl/sciopticon/releases/latest) and adds **Sciopticon for Silo** to Steam automatically. Running it again refreshes the artwork on existing shortcuts. If artwork is missing, exit Steam completely, run the installer again and reopen Steam. For older manual installations pointing at `silo-linux-tv/bin/silo-linux-tv`, change the shortcut target to `~/apps/sciopticon/run-sciopticon.sh`.

**Other Linux desktops:** `bash install-sciopticon.sh` installs the app and uses the SteamOS helper if available. Otherwise, use **Games → Add a Non-Steam Game** to add `~/.local/share/applications/sciopticon.desktop`, then rerun the installer for artwork. Use `--no-steam` for a desktop-only install. The old `--steam` option still works.

Return to Gaming Mode, open **Library → Non-Steam**, and launch Sciopticon. Use the **Gamepad** template and leave Proton off. Select the server address to edit it. Sciopticon asks Steam to show its keyboard. If it stays closed, use the shortcut shown beside **Keyboard**. Follow the **Done** prompt to accept the address. Choose **Use a code** for QR sign-in.

The installer runs as your normal user. It needs Bash, Python 3, curl, tar, `flock` and `sha256sum`. Playback uses X11 or Xwayland, the host graphics drivers and a composited display. Steam Deck Gaming Mode supplies these. The archive defaults to fullscreen. Keep the whole directory together if extracting it manually, and start `run-sciopticon.sh`.

### Updates

A managed installation checks Forgejo on startup. In Steam Deck Gaming Mode or another Gamescope session, choose **Update to v… & exit** in the profile menu, then open Sciopticon again. On a regular desktop, **Update to v… & restart** relaunches the app automatically. You can run the check again from the profile menu or the **Updates** shortcut on the server setup screen. Downloads are verified against the release's SHA-256 before switching `current` to the new version. The old version remains in `~/apps/sciopticon/versions/`. A failed download leaves it active.

The **0.2.7** Electron client can install the native package from its Start menu. Sign in again after that upgrade. To keep using the web-based version, see [old-main](https://zxq.co/howl/sciopticon/src/branch/old-main). For a specific release, use `SCIOPTICON_VERSION=0.2.7 bash install-sciopticon.sh`. Unmanaged extractions, JARs and Debian installations use manual updates.

## Configuration

- `SILO_DATA_DIR` — durable state directory (default
  `~/.local/share/sciopticon`). Existing Linux TV installs continue using `~/.local/share/silo-linux-tv` to preserve keyring access.
- `SILO_SERVER_URL` — optional prefill for the server setup field.
- `SILO_MUTE_AUDIO=1` — send decoded audio to a silent output for testing.
- `SILO_VIDEO_BACKEND=vlc` — always use the VLC callback renderer.
- `SILO_MPV` — absolute path to a trusted native mpv executable. To use one
  elsewhere on the Deck, put `SILO_MPV="/home/deck/Applications/mpv" %command%`
  in Steam’s Launch Options, using your actual path.
- `SILO_SOFTWARE_DECODE=1` — disable hardware decoding in mpv. VLC defaults
  to software decoding; set `0` to let VLC use hardware as well.
- `SILO_FULLSCREEN=1` — fill the display. This is automatic under Steam
  or Gamescope and in the archive; set `0` for a window with VLC.
- `SCIOPTICON_STEAM_KEYBOARD=0` — disable the automatic keyboard request.
- `SILO_RIG_TRACE=1` — emit `[rig]` state events on stderr for the test rig.
- `SILO_GAMEPAD=/dev/input/jsN` — force a specific joystick device.

## Controller

Open **Settings → Controller guide** to see actions with the icons for
your current input device. **System information** shows the prompt set,
player, last decoder, session storage and server settings support. It
doesn’t send logs or reports.

On-screen icons follow the last controller or keyboard you used. The
shoulder controls switch tabs, including Search. The options shortcut
changes with the selection: title actions on Home, episode actions in
a season, filters in a library and People in Search.

During playback, select once to reveal hidden controls. The controller
icons on the seek and play/pause controls show their shortcuts. Play/pause
also works with controls hidden. Opening playback options pauses
solo video until you close them. With the menu open, use the shoulder
prompts below the timeline to switch between **Audio**, **Subtitles** and
**Playback**. With the menu closed, those controls seek again.
Move down to open **Up Next** and down again to browse **On deck**.
Move up to retrace those steps to the video. A paused video stays paused.
The contextual shortcut skips a marked segment when one is available.

The video timeline shows elapsed and total time on the left. On the right
it shows how much video is left and when it will finish at the current
speed. The estimate follows the preview while you seek. Blue marks intros,
orange marks recaps, purple marks credits and cyan marks previews.

Taps jump 10 seconds by default. In **Settings → Playback and spoilers**,
set separate back and forward intervals for video and audiobooks. These
choices follow your profile. During solo video, a tap briefly shows the
jump and where you landed. Tap again in the same direction to see the
total jump.

Hold to move the timeline continuously, then release to seek once. During
solo video you can cancel the preview to stay where you were. The preview
accelerates as you hold and scales with the title length, so you can cross
a whole film in under 9 seconds. A paused video stays paused. If you
rewind past the start of a resumed HLS stream, Sciopticon asks Silo for
earlier segments and keeps your selected version, audio and subtitles.

For multi-language Matroska video, Sciopticon checks that the player
selected the requested audio track before starting Direct Play. If Silo
needs to package the video as HLS, playback starts at the beginning or
your resume point, even while the server is adding segments.

During playback Sciopticon asks Steam or the desktop to keep the screen
awake, even with no controller input. Pausing, stopping or finishing playback
releases the request. This leaves your system power settings unchanged.

**On deck** lets you resume a different title from **Up Next**. It skips
the current title and series, and includes audiobooks when Audio is visible.
Choosing another title ends phone control. Watch Party and shuffle keep
their own queues.

In playback options, **Chapters** shows chapter names, times and available
preview images. Browse without moving the playhead, then select a chapter
to jump to it. **Playback speed** remembers the rate for solo video on this device.
Changes from a paired phone last until you leave the player. Watch Party
keeps room timing. **Media info** shows delivery, decoder, source video, audio
and subtitles. It also shows the playing resolution, frame rate, dropped
frames and measured throughput when available. Changing a setting preserves
a pause you made yourself. With mpv, bottom captions move above the
timeline while the controls are visible.

Silo administrators can pause, resume, send a message or stop a video
session. If an administrator ends playback or a long pause expires,
Sciopticon returns to the previous screen and explains why. These server
controls work independently of the optional phone remote.

**Series track preferences** or **Movie track preferences** saves audio
and subtitles for future plays on this profile. Choose **Automatic** to
clear either preference.

The regular **Audio** and **Subtitles** menus keep your choices while
you continue a series through **Play next**, autoplay or shuffle. The
next episode matches the language and track details even when the order
changes. **Off** keeps captions off. If a choice is missing or ambiguous,
Sciopticon uses your normal settings for that episode and tries your
choice again on the next one. Leaving the player clears these temporary
choices.

For Steam Input, use the standard **Gamepad** template. SDL3 handles mapped
controllers, including disconnects and reconnects. ControllerImage matches
icons to the controller SDL identifies, including Steam's virtual gamepad
metadata when available. If Steam only exposes an Xbox pad, the prompts
will be Xbox-style. A forced raw joystick also uses Xbox prompts.
Sciopticon ignores gamepad input while its windows are in the background
or Gamescope reports that an overlay has taken input focus. Select a
field, type or paste using Steam's keyboard or a physical keyboard, then
follow **Done** or **Cancel**.

## Control video from Silo for Android

Play a movie or episode on the Deck. On a phone using the same local
network and Silo server, open **Remote Control** in Silo for Android
and choose **Sciopticon**. On the Deck, select **Allow** only if you
just made the request. Each connection needs approval before the phone
can see the title or control playback. SiloCast's shared TLS key cannot
identify an individual phone.

The phone can pause, resume, seek, change volume, mute, adjust speed,
choose tracks, quality and video sizing, adjust subtitle timing, play the
next episode or stop the video. With mpv, compatible remotes can also move
text captions to the top, lower third or bottom. That choice lasts through
the next episode and clears when you leave playback. Styled subtitles may
keep their own placement.

While the next episode opens, the phone shows it as loading. Controls
become available when the player is ready.
Closing the phone remote leaves the video playing.
Discovery is on by default during solo video, including while paused.
Sciopticon advertises the player and Silo server ID over local IPv4
multicast DNS. Turn it off before playback in **Settings → Remote Control**
or use **Playback → Remote Control** during video to disconnect and stop
discovery. Sciopticon remembers your choice for this account and profile
on the device, including an explicit **Off** from an earlier version.

If Android shows **No Silo TVs Found**, check **Playback → Remote Control**
on the Deck. On version 0.3.4, turn it on there first. Both devices need
a network that allows multicast and direct connections between them.
If your server is older, use the same server address on both devices.

One phone can connect at a time. Start titles on the Deck. Watch Party,
audiobooks and account handoff are outside the scope of this receiver.

## Connecting and browsing

For a TV, set `SILO_FULLSCREEN=1`. **Find servers** checks the local network
for Silo servers. Choose one to review its address, then select **Connect**
only if you recognize it. If discovery is off or your server is on another
network, enter its address. **Protocol and port** lets you change either
without retyping a long address. If Sciopticon says the address is for
Jellyfin apps, use the main Silo address you open in a browser.

A bare address uses **Auto**. It tries HTTPS first. If the connection fails,
Sciopticon can look for a public Silo identity over HTTP on the specified port
or on ports 80 and 8090. The probe sends no credentials or server path.
Choose **HTTPS** or enter `https://` to require encryption. An HTTP connection
requires approval for that host and port. Use HTTPS whenever possible.

Sciopticon encrypts the saved server, profile and session tokens
in `state.enc`. On a new installation it tries the desktop keyring first.
If Secret Service is unavailable, as can happen in Gaming Mode, Sciopticon
saves a random key in `state.key` in the same data directory. Both files
are private to your Linux account. Anyone with both files can read the
session, so keep them private and together when moving your data.

If a saved session can't be unlocked, Sciopticon leaves it intact and
warns that new sign-ins are temporary. Unlock your keyring or restore the
original `state.key` and reopen the app. A sign-in that was only held in
memory by an earlier release needs to be entered once more.

To quit without signing in, go back to **Connect to Silo** or
**Accounts and servers**, then choose **Exit Sciopticon**. Going back
from the initial server screen highlights the exit option.

The profile menu opens **History** and **Accounts and servers** directly.
If you have several logins on the current server, the menu shows the
active username beside the server name.

**Accounts and servers** is also in Settings. It lists logins by server. Choose
**Add account** to sign in as another user, or **Connect to another server**
to enter a new address. Switching accounts opens the profile picker, where
protected profiles require their PIN. You can also choose **Accounts** from
the profile picker without signing out. **Manage server** lets you set a
local nickname, sign out a single account or forget the server and all its
saved logins on this device. Both removal actions ask for confirmation.

**Settings → Display and startup → Profile at startup** opens the last
profile by default, including profiles protected by a PIN. On a shared
device you can ask who's watching on every launch, or after one or twelve
hours away. The timer starts when Sciopticon exits normally. If the app
stops unexpectedly, a timed setting asks on the next launch. Opening the
Steam overlay or keyboard keeps the current session active.

On **Who’s watching?**, a lock marks a profile that needs a PIN. Child
profiles have a **Kids** badge. If a name runs past two lines, focus the
profile to see its full name above the pictures. Choose **Add…** to make a
profile, sign in to a saved server with another account or connect to a new
server. The profile choice appears when the household has room for it.

With one profile and room for another, the profile menu opens **Add profile**
directly. After saving, choose who’s watching. With multiple profiles,
**Switch profile** opens the picker. You can always reach **Manage profiles**
through **Settings → Switch profile**. Enter the primary PIN if asked. On
compatible servers, **Choose picture** lets you browse presets, and **Use
initials** clears the current picture. Choose **Save** to apply your changes.

On **Maximum rating**, move left or right to adjust the limit. The scale
highlights the chosen rating and shades the lower ratings it includes.
**Any** removes the limit. Child profiles start at PG and require a library
selection. Set **Libraries** to **Selected** to choose individual libraries.
If the list fails to load, **Try again** keeps your edits. Reading libraries
stay hidden here. Changing the selected TV libraries preserves existing
reading access. The primary profile can’t be deleted.
Changing or removing your current profile sends you back to the picker.

Choose **Use a code** at sign-in to scan a QR code or type the eight-character
code on another device. Compare the details before approving. Back withdraws
a pending code on servers that support cancellation. To authorize another
screen from Linux, open **Settings → Pair a device**. Directory credentials
use the password form. For OIDC, complete the code flow on the other device.
If the server recognizes the network identity of this machine, it also
offers a button to sign in as that user.

While editing a password, hold the button shown in the password hint
to check what you typed. Release it to hide the password again. PINs and
invitation codes stay hidden.

On servers that accept invite codes, **Create account** appears at sign-in.
If an administrator gave you a temporary password, choose your new one
before selecting a profile. If the connection drops during that change,
Sciopticon checks whether it succeeded before offering another attempt.

**Settings → Experimental → Watch Party** enables rooms on a compatible
server. The packaged app defaults to off; Gradle's development run defaults
to on. Choose **Watch Party** on a movie or episode to host with a title,
or open the profile menu to host, join by code or link, or rejoin a recent party.
**Invite friends** shows the room code. Hosts also get a scannable invitation
when the server provides one. Only share it with the people you want to join.
In the lobby, **Choose a title** or **Suggest a title** opens search and
the party’s available lists. Review the suggested episode and who’s seen
it before confirming. **Browse series** lets you choose a different episode.
In a voting room the host can play the winner. For a host pick, resume
where the party stopped or start over when the server offers a resume point.
The host or an authorized guest requests play/pause and seeks from the room.
If you start something on your own, Sciopticon asks before leaving the
party. Cancel to stay in the room.
After repeated stalls, the player may suggest a lower resolution on the
same file. It waits for you to accept and keeps your bitrate limit.
Open the party controls during playback to invite friends or leave.
Hosts can change guest controls, return everyone to the lobby or end the
party. With host picks on a compatible server, they can choose whether
the next title starts automatically. If the host leaves, they have two
minutes to rejoin before the party ends.

When a profile has an audio library, **Audio** appears beside the video
tabs. Audiobooks use one timeline across all parts. On a book’s detail
page, **Explore book** lets you start at a chapter or part, find another
narration, or browse the series and other books by the author. Choose
**Mark finished** to finish the book, or select **Finished** to undo it.
Confirming either change clears your resume point. Playback options
include chapters, skip intervals, a sleep timer and bookmarks.
**Speed** offers 0.5× to 3× in 0.05× steps. Save a default to use the same
speed for other audiobooks. Bookmarks and narration speed stay on this
device for the current server and profile.

Home and **For You → Discover** preload logos and cast for nearby titles.
Only a focused, featured title can trigger an automatic translation.
If Silo reorders the rows or titles, Sciopticon keeps the same card
selected. To edit Watchlist, Favorites or watched status without leaving
the grid, hold the selection control on a movie or series in a library,
Watchlist, Favorites or Search. A tap opens the title. On Home, in
Discover and in library sections, use the card’s options.

On Home, in **Explore all** and in library sections, open a card’s
options to remove it from **Continue Watching** or **Next Up**. Removing
an episode hides the whole show from both rows until you watch it again.
Your playback position stays saved.

On supported servers, **Not interested** removes a movie or series from
recommendations for this profile. You can still find it in your library.
Open its title options and choose **Show in recommendations** to undo.

Open library options to sort titles, filter the library or browse sections
and collections. Choose **Sort** for the fields available in this library.
Choose the same field again to reverse it. When sorting a library by title,
move up from the first row to choose an initial, **#** for other characters,
or **All**. Selecting an initial filters the list. On servers with a letter
index, empty groups are dimmed. Use **Jump** to move to the first title
under an initial and keep browsing across letters. After a jump, go back
to return to the initials.

Date added in Watchlist and
Favorites means when you saved the title. **Filter titles** includes watch status, decade and the
categories available for this library, such as genre, rating, language
or narrator. Pick several values in a category to include any of them.
**Match** controls whether all categories or any one of them must match.
Going back from library options or choosing **Show results** applies
your changes. Sciopticon remembers them on this device for each profile
and library. Turn off **Remember sort and filters** to clear the saved
choices for that library. The current view lasts until you quit or switch
profiles. Turn it back on to save the current choices immediately.
**Reset filters** clears every category and restores server order.

In a mixed library, Movies and Shows have independent settings. Sections
and collections follow the active tab. Shuffle is hidden here because
the server would pick titles from both tabs. The library menu also lists
your custom sections and collection groups in server order. A group
with several collections opens a grid of covers.

In an audiobook library, open **Authors**, **Book series** or **Narrators**
to browse all the books in a group. Your filters stay in place when you
return to the library. To find a name outside the initial list, open its
category in **Filter titles** and choose **Search by prefix**. Clearing
the search keeps the names you selected.

**For You → Watchlist** and **Favorites** have separate sort and filter
settings. Open **Sort and filter** from either list to narrow it to movies,
shows or audiobooks. Resetting one list leaves the other as it was.

With the search field focused, move left or right to search all titles,
movies, shows or audiobooks. Search also shows matching people on servers
that support searches by media type. For video searches of at least two
characters, profiles with Requests enabled can see movies and series
missing from the library. Select one to review it before requesting it.
Use the shortcuts at the top to open the full People or Requests list.
Going back from a result focuses the search field. Use **Clear** there
to remove the query and keep the media filter.

On Home, **Explore all** opens the full list at the end of a row.
In **Settings → Home rows**, show, hide or reorder rows for this profile
across devices. On supported servers you can also separate **Next Up** from
**Continue Watching**. Changes save as you make them.

On a movie or series, the bookmark and heart toggle Watchlist and Favorites.
Filled icons mean the title is already saved. The five stars show this
profile's rating. Five empty stars mean the title is unrated. Select the
stars to edit. Move left or right to adjust by half a star, then follow
the prompts to save, cancel or clear an existing rating.

When a description ends in an ellipsis, move up from the title actions
and select the description to read the full text. Short descriptions
stay out of the controller's focus order.

Browse **Cast** below the title details. Select a person to see their other
titles. Open options on a person to read their full biography and filter
their work by media type. **More** opens title options, including crew, box
sets and **More like this** when Silo has suggestions. After following
movie or series suggestions, going back returns to the last shelf with
your selection highlighted, then to the title you started from. Choosing
that starting title again returns directly to it.

On a box set, the play action opens the first unfinished film in release
order and resumes it if possible. After you finish the set, it starts
again with the first film. You can also pick any film below. You can mark
a movie, season or series watched or unwatched. Confirming clears the
affected resume points.
Use **Play a version** on a movie or episode to choose an edition and file.
Compare file sizes in the list. Highlight a version to see the container,
bitrate, duration and automatic audio track when available. HDR and Dolby
Vision labels describe the source file. Both Linux players output SDR.
Encodes of the same cut can share a resume point. Each part of a split
movie has its own playback time.
Highlight a version and open its options to choose audio and subtitles.
If that version has a saved position, choose **Resume** or **Start Over**.
Both use the file and tracks you selected. For a series, Sciopticon also
looks for a matching version and tracks as you continue to the next episode.
**Automatic** follows your saved settings. **Off** disables subtitles
even when your settings normally turn them on.
**Trailers and extras** plays bonus videos stored on your server. For
YouTube trailers, scan the QR code to watch on another device. If a
movie or series is missing a trailer, choose **Find trailers** in its
title options when your server offers it. Sciopticon opens new results
as they arrive. Going back stops checking for results.

Choose **My collections** in the options for a movie or series, either
on its card or on the title page. You can create a
collection, add a title or remove it. If Silo can't confirm a change,
check membership before trying again.
In **For You**, open collections from the list header.
If you have groups, use the prompts beside **All collections** to switch
between them. Sciopticon keeps the same collection selected when the
server changes its position. The options shortcut lets you rename or
delete your own manual collections. Deleting a collection keeps the titles
in your library.

On servers that offer **Shuffle**, start a series or season from title
options. Library options can shuffle the entire library, including titles
outside your filters. Open **Collection options** to sort or filter a
collection, restore its saved order or shuffle all its titles. Sorting and
filtering only change your current view. Open **Up Next** to see the next pick, ask Silo for another one
or stop shuffling. A collection with just one playable item ends after it.

The number beside your profile shows unread notifications. Open
**Settings → Notifications** to read them or change notification preferences.
An episode notification opens the series with that episode selected.

**Settings → Connection speed** shows the last test, playback
sample and bitrate Silo uses for automatic quality when available. Run a
test to update it (up to 1 GB), or clear a limit Silo learned from earlier
playback. On compatible servers, you can compare a single stream with four
connections. Only the single stream informs Auto. Clearing a learned limit
preserves your own bitrate setting.

**Automatic speed tests** are opt-in per profile on this device. While you
browse, Sciopticon can check an unmetered connection if Silo needs a fresh
reading. A quick test uses up to 100 MB and stops when it reaches the
server's target. These tests require an unmetered connection reported by
NetworkManager or a server on this computer.

When your server and profile allow Requests, use the Requests shortcut in
Search or open **Requests** in the profile menu. The header switches between
**My requests**, **Search titles** and **Discover**. Use the options shortcut
to filter a search by movie or series, or to remove a failed request that
delivered nothing if the server allows it. Confirm to request a title or
cancel your own pending request. Servers that support follows also offer
**Notify me** on other viewers’ requests. Open a title to see its progress
from request to library, read the synopsis and credits under **About**, or
explore **More like this** when recommendations are available.

You can also favorite an individual episode in its options. **For You**
includes Watchlist, Favorites, dated **History** and **Discover**
recommendations for the active profile. In Calendar, move left or right
to change days, move up for filters, or use **Today**. Each date shows how many
releases are scheduled. Selecting an episode goes straight to its place in
the series. Back returns to the same date and release.

During solo playback, open **Subtitles → Find and manage subtitles** in video options.
Available services depend on the server and profile. Download a matching
subtitle to the server, sync external subtitles, or request transcription or
translation. AI work requires confirmation. You can check or cancel jobs
under **AI jobs**. Use **Reload tracks** to see completed subtitles. Earlier
and Later adjust subtitle timing in 100 ms steps, up to 10 seconds either way.
On supported servers **Use profile subtitle timing** under **Languages and
subtitles** removes a device override. Server sync and resets affect everyone
using that file.

Select an episode in **Continue Watching** to open the full series with
that episode selected. The play shortcut on Home starts it directly.
Browse past the first or last episode to move between seasons, or use
the season row to jump directly to a different season. Moving along the
episode row shows the focused episode’s description, subject to your
spoiler settings. Move back up to see the series description. The season
row shows numbered seasons and Specials, even when the catalog repeats
the same name.
On compatible servers, the season also shows missing and upcoming
episodes with their air dates. Select a group of missing episodes to
expand or collapse it. Open an individual missing episode to see if you
can request the season or follow an existing request. A video containing
several episodes shows their range and lists separate descriptions in
episode options when available.
A **✓ Watched** badge marks episodes you've seen. Open **Episode options**
and choose **Mark watched** or **Mark unwatched** for your profile. Both
clear that episode's resume point.
Returning from the player focuses the episode you last played. Up Next
offers **Play next** and **Keep watching**. When playback finishes, choose
the next episode or replay the current one. To play successive episodes,
enable **Play next automatically** under **Playback**. During the five-second
countdown, move focus to cancel automatic playback.

On servers that support **Up Next for episodes**, choose **Off** in
**Settings → Playback and spoilers** to close the player when an episode
ends. You can still open Up Next manually. Shuffle keeps its own queue.
Turning Up Next back on restores your saved timing and autoplay choices.

**Settings → Playback and spoilers** controls intro prompts, automatic
recap and credit skipping, autoplay, when Up Next appears, and resume rewind.
Playback overrides apply to this profile on this device. Autoplay stays
off unless enabled here or by a saved profile preference. Automatic intro
and credit skips offer a timed undo. **Skip recaps** skips each recap once.
Rewind to watch it. Watch Party keeps skips under room control. Solo video
resumes seven seconds earlier by default once you’ve watched at least
30 seconds. Hide images and descriptions for unstarted episodes across
the profile on compatible servers.

After three automatic starts, **Still watching?** waits for you to start
the next title. Using the playback controls resets the count. Choose a
different limit or turn the prompt off in **Playback and spoilers**.

**Reset playback for this device** clears the current profile’s playback
overrides stored by Silo for this device, including video quality, audio
language, speed, sleep timer, skips and Up Next. It keeps subtitles, theme
music, profile-wide choices and local settings such as resume rewind.

The same menu lets you set separate resolution and bitrate limits for
video on this device. Choosing a specific quality during playback uses
that stream’s bitrate. Choose **Auto** to restore your saved bitrate limit.

**Lower quality when buffering** can reduce Auto after repeated stalls,
ask first or stay at the current quality. An automatic reduction offers
**Restore quality** for 15 seconds. If you picked a specific quality,
Sciopticon asks before lowering it. These controls apply to solo video.

**Video sizing** starts on **Fit**. Choose **Zoom** to crop the edges
or **Stretch** to fill the display by changing the picture’s shape.
Choices made during playback last through quality and track changes.
To start new videos in a different mode, use **Settings → Playback and
spoilers → Default video sizing**. Silo saves it for this profile on this
device.

Open **Sleep timer** during solo playback to pause after 15, 30, 45, 60
or 90 minutes. The timer continues across episodes, shuffled titles and
audiobook chapters. The picker remembers your last duration on this device
without starting a timer. When a timer is running it opens on Cancel.
While you watch, a small moon and countdown appear when the controls fade.

On posters, a green check means watched. A number in the same corner
shows how many episodes remain in a series you’ve started.

Under **Settings → Display and startup → Card badges**, change which
media details, ratings and other labels appear on cards. Choose a style,
move a badge or turn it off. These choices follow your profile across
devices. You can restore the server layout and visibility separately.

**Settings → Display and startup → Poster size** fits seven, six or five
titles across a row with Compact, Standard or Large. The size follows your
profile across TVs. Turn on **Set size on this device only** before changing
it to keep a different size here. Turn that option off to use the TV setting
again. **Show Audio tab** controls the audiobook tab for the current profile
on this device. **Show title art** uses the title’s logo on Home, Discover
and detail pages when available. **Apply title art to all devices** shares that choice with
the rest of your profile. Turning it off keeps the current choice here and
restores the other devices’ own settings.

On supported servers, **Show advisory age** adds a suggested age next to
the content rating when one is available. This display preference follows
your profile. It leaves playback restrictions unchanged.

Turn on **Settings → Playback and spoilers → Theme music on detail pages**
to hear a title’s local theme when Silo provides one. **Repeat theme music**
keeps it playing while you browse that title. Leaving the page fades it
out. Starting playback stops it immediately.

**Settings → Languages and subtitles** sets the preferred languages, when to
show subtitles and how text subtitles look. Plain captions default to
a black background at 75% opacity unless you have a saved style. Preferences for
a series or library take priority. Open **Subtitles → Subtitle
appearance** during a video to try a style on a sample. Each picker starts
at the current value. Move to preview a change, then apply it or go back to
cancel. Settings offers opacity in 5% steps. During playback the steps are
25%. Both keep custom percentages from other devices. The bundled player
applies your style when you leave the editor. VLC applies it on the next start.
Choose **Original language** to follow each title's audio language. If the
language is unknown or unavailable, playback uses the file's default track.
**Brightness** dims the text, outline and background together, independently
of opacity. It changes SDR brightness and preserves HDR and Dolby Vision values.
By default, edits to subtitle style, brightness and timing stay on this
device. Under **Languages and subtitles → Save subtitle changes**, choose
**Use profile** to clear these device overrides and apply future changes
across devices. On older servers, timing always stays on the device.
**This device only** copies the current style and brightness here.
Subtitle position requires mpv. Image subtitles, burned-in captions and
tracks with their own styling may keep their original appearance.
**Description language** sets the catalog language for this profile across
devices. **Use library language** restores the library default.

Servers with description translation can offer **Translate description**
under **More** or translate automatically when you open a title.
Automatic translation also applies when you leave a featured title on
Home or Discover highlighted for a second. Episode options can translate the selected
season. Machine translations are marked **Translated by AI**.

Under **Library preferences**, choose the audio and subtitle languages,
subtitle mode and forced subtitles for each video library. **Inherit**
clears just that preference. Silo applies your choices across devices.

During video playback, **Audio → Audio timing** moves sound earlier or
later in 50 ms steps, up to five seconds in either direction. Your profile
keeps this adjustment on this device. Choose **Reset** to clear it.

Hold a seek control to see a thumbnail above the timeline when Silo has
generated previews for that file. If a thumbnail is missing, the time
continues to update. Release to jump.

## Build

Sciopticon uses Compose Multiplatform Desktop and the shared Kotlin domain and network code from [Silo Android](https://github.com/Silo-Server/silo-android/tree/6e1a13ceb). Use a full JDK 21, a C compiler, libc development headers, curl and unzip on x86-64 Linux. Gradle verifies dependency checksums in `gradle/verification-metadata.xml`. The first app build runs `scripts/build-controller-images.sh` to fetch and verify pinned ControllerImage and SDL3 inputs. Subsequent builds can reuse the verified Gradle cache offline.

```bash
./gradlew :shared:desktopTest
./gradlew :linuxTvApp:run
./gradlew :linuxTvApp:packageUberJarForCurrentOS
# Optional Debian package with host playback dependencies (dpkg-dev and fakeroot)
./gradlew :linuxTvApp:packageDeb
```

For the **Steam Deck distribution**, use Debian 13 amd64, as in [Forgejo CI](https://zxq.co/howl/sciopticon/src/branch/main/.forgejo/workflows/release.yml):

```bash
sudo apt install openjdk-21-jdk mpv libsecret-1-0 file binutils python3 curl gcc libc6-dev unzip
scripts/bundle-player.sh
./gradlew --dependency-verification=strict :linuxTvApp:packageLinuxTar
scripts/prepare-release.sh
python3 rig/test_install.py
```

The output is `linuxTvApp/build/distributions/sciopticon-<version>-linux-x64.tar.gz`, its SHA-256 and `latest.json`. CI builds and tests the bundle on `main`. Pushing a new `vX.Y.Z` tag matching `VERSION` publishes these files and the installer together. The minimum glibc version depends on the JDK and native libraries in the build environment.

The JAR in `linuxTvApp/build/compose/jars/` and the Debian package in `linuxTvApp/build/compose/binaries/main/deb/` use the host's mpv or VLC. For development, install `libsecret-1-0`, mpv and `libvlc5` with `vlc-plugin-base` and `vlc-plugin-video-output`. Windowed and non-composited playback require VLC. An unlocked Secret Service lets the app store a new session key in the desktop keyring.

See the [port notes](https://zxq.co/howl/sciopticon/src/branch/main/docs/linux-port.md) and [headless rig](https://zxq.co/howl/sciopticon/src/branch/main/rig/README.md) for architecture, coverage and limitations.

## License and attribution

Sciopticon is an independent fork of the Silo Android TV client, licensed under [AGPL-3.0-or-later](LICENSE). Silo is a trademark of Silo Media L.L.C. See [the trademark policy](TRADEMARK.md) and [third-party notices](THIRD_PARTY_NOTICES.md). The Steam artwork and installer come from the earlier Sciopticon project.
