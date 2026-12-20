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
  Artwork, seek previews and video use the same Sciopticon version as the
  API. Discovery, hosted diagnostics and media or image redirects to a
  different origin send only the product name. Artwork and seek previews
  share the API connection pool; video keeps its own.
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
    Xbox-style `/dev/input/js*` remains available for an explicit device or as a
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
    In fullscreen the app tracks the active display's size and position.
    Connecting or disconnecting a TV can change those bounds without a
    window resize event. The player keeps its session and the controls
    follow the video across displays. Windowed mode keeps its own size.
- **Onboarding**
  - **Find servers** browses `_silo._tcp.local.` on a multicast-capable
    physical LAN interface when requested. An anonymous client checks the
    advertised ID at an on-link numeric address. It uses no session cookies,
    device headers, redirects or proxies. The picker groups matching IDs
    and lets the viewer review the address before connecting.
  - The address editor preserves the server's base path. Enter a scheme
    to require that protocol, or choose Auto to try HTTPS first. The client
    requires consent for the exact HTTP origin before requesting setup.
  - Server probe (`setup` status), first-admin and first-profile creation,
    and a profile picker with a PIN prompt. The login screen discovers
    local, directory, OIDC and network providers. OIDC uses device approval.
    Invite signup follows the server's signup flag. A restricted login
    uses the shared temporary password flow, including on restart.
    Passwords can be shown while holding the indicated controller button.
    Releasing it or leaving the editor conceals the text. PINs and invite
    codes stay masked. Use the on-screen number pad or a physical keyboard
    to unlock a profile. The fourth digit submits the PIN. A failed check
    clears the digits and keeps the selected key ready for another try.
    **Manage profiles** verifies the primary PIN when required. It supports
    avatar presets and initials, child defaults, rating and library limits,
    PINs and requests access. A primary profile can be edited but cannot be
    removed.
  - Optional QR/code sign-in uses the shared device state machine for
    expiry, cancellation and server retry. Settings → Pair a device opens
    the shared approval flow. It checks a code against the active server and
    shows the requesting device before offering Approve or Decline.
  - Saved sessions restore Home across restarts. **Accounts and servers**
    groups logins by server and shows each household’s last known profile
    count while it refreshes. **Account details** shows the profile names,
    **Sign in again** and **Sign out**. Cancelling renewal of a valid login
    on the current server returns to the same viewer.
    **Sign out** keeps the server address. For the last login on a server,
    **Sign out and remove server** forgets the address too. Both require
    confirmation. **Manage server** also lets you give a server a local
    nickname or explicitly remove it with all its saved logins.
  - When Silo expires the active login, Sciopticon closes that viewer’s
    pages and shows **Accounts and servers** if another login is available.
    Otherwise **Sign in again** opens with the saved username. A temporary
    failure to renew the login leaves the viewer signed in. If this happens
    during startup, choose **Retry** to reopen the saved profile.
  - The first viewer on a new installation chooses **Remember** or **Ask
    every time**. Remember opens the last profile, even a PIN-protected
    one. Existing installations keep their startup choice. With Ask, several
    saved accounts open **Accounts and servers** first. After sign-in or a
    switch to another account, a single profile without a PIN opens directly.
    **Settings → Switch profile** always opens the picker. Change when to
    ask under **Settings → Display and startup → Profile selection**.
    If you quit at another account’s profile picker or a new server’s
    sign-in screen, **Open last profile** returns to the viewer who last
    reached Home. A new PIN or a removed profile requires a fresh choice.
  - **Who's watching?** shows the signed-in account and checks for household
    changes when you return. Renaming a viewer keeps their selection and
    any PIN digits already entered. If Silo cannot load the household, the
    picker previews saved profiles for this login. **Retry** checks with
    Silo before opening one.
  - **Ask every time** and the one- and twelve-hour options also apply
    when you minimize Sciopticon or Gamescope switches to another game.
    The Steam keyboard, the overlay and ordinary focus changes keep your
    place. Playback keeps the profile active; pausing while hidden starts
    the timer. An active Watch Party stays open. Closing a timed prompt
    without choosing a viewer leaves the prompt due at the next launch.
  - If Silo requires profile verification again, Sciopticon keeps the login
    and reloads **Who's watching?**. The previous viewer's pages leave the
    navigation history. During playback the prompt waits until you leave
    the player. Silo may stop accepting progress until you verify again.
- **TV shell**
  - The shoulder controls switch tabs. Home shows the active controller's
    shortcut for title options.
  - Top menu with Search, Home, Movies, Shows, Music, Audiobooks, For You,
    Calendar and the profile avatar.
    The profile menu opens History in For You and the account picker directly.
    Its header uses the profile picture and distinguishes multiple saved
    logins on the active server.
  - Poster size follows Silo's `ui.card_presentation` for this profile on TVs,
    with an optional device override. Browsing rows scale their cards, and
    the library, shelf and search grids change both layout and focus movement.
    Poster and episode badges use Silo's overlay registry and the Android
    layout rules. A profile can override the server's layout and visibility
    separately. Watched checks and remaining counts stay visible. Posters,
    audiobook covers and episode stills show progress on a dark inset track
    that stays clear of the focus border and corner badges.
  - With one viewer, the profile menu offers Add profile unless the account
    is at its limit. With multiple viewers, it offers Switch profile. Add
    checks the household again before asking for the primary PIN.
    Settings, Sign out and Exit Sciopticon are always available. Requests
    and Watch Party appear when available.
    Returning to Sciopticon while browsing refreshes the household list,
    library visibility and viewing preferences from Silo. The selected
    library stays selected if another library moves or reappears. The
    viewing preferences check runs at most once every 30 seconds after
    a successful read. A new edit takes priority over a pending refresh.
  - While browsing in the foreground, Sciopticon checks Silo’s public
    server information every 20 seconds. If the check fails, the top bar
    shows **Silo offline** and checks repeat every eight seconds. Focus
    the top bar to see the controller shortcut for **Retry**, or click the
    message. A failed library refresh keeps the last list, applies new
    visibility preferences and retries when Silo responds. These checks
    pause during playback.
  - Home rows from `HomeViewModel`, with poster rows and 16:9 backdrop/progress
    rows, a preview of the focused item and per-card actions. Home refreshes
    watch status when you return to its tab or switch back to Sciopticon.
    Silo events refresh the visible Home rows after catalog changes and
    updates from the same profile on other devices. While you browse,
    Sciopticon listens for access changes even with notifications off.
    Library tabs, search results, collections and open titles refresh in
    place. A temporary outage keeps the current title visible; if access
    is removed, its menus close and the page offers a retry. Restoring
    access brings the title back automatically. Switching back to
    Sciopticon also rechecks visible libraries and Requests. If Silo omits
    a known library, Sciopticon checks a second time before removing it.
    Home and library grids wait up to two seconds for the final playback
    position before reading progress. Audiobooks get a separate Continue
    Listening row. For mixed
    rows, Explore all uses the original server section and keeps video and
    books separate. When Home has no cards to display, **Edit Home rows**
    opens the current profile’s hidden rows directly. If no rows are hidden,
    **Refresh** checks for new titles. Reader-only cards stay off Home.
    Home and title pages show personal collections and server collections
    from the profile’s visible video and audio libraries. A library page keeps
    server collections within that library. Cards and previews share one
    download and decode per artwork URL. The desktop loader limits concurrent
    downloads and the number of pixels held in the Skia cache.
    On servers advertising per-image widths, Home and detail share a backdrop
    sized for the display. New requests use the current screen size, grid
    columns and poster preference. Older servers keep their default sizes.
    It decodes ThumbHash previews off the UI thread after spoiler filtering
    and prefers series backdrops for episode previews. Missing artwork keeps
    titles and episode codes readable. Once focus settles on a card, the
    preview can add a title logo, air date, cast names and a sharper backdrop.
    It shows the source resolution, dynamic range, audio codec and channel
    layout when supplied. Audiobook tiles and previews fit the full cover
    inside a square frame. A poster repeated as a backdrop stays a cover.
    Home keeps the row cover while a sharper poster or wide backdrop loads
    and leaves it in place if that image fails. A soft glow behind framed
    covers uses the original poster, so its color stays steady during the swap.
    Wide backdrops fade into black in a single pass. A fixed dither pattern
    softens bands in dark artwork without adding flicker.
    Discover uses the same preview. While browsing, both views fetch logos
    and the first three cast portraits for up to two titles either side
    and the landing card in each adjoining row. Moving outside that window
    cancels pending work. Both surfaces match the selected row
    and card by ID after a refresh, falling back to the nearest position if
    either disappears. When an episode advances in a Home progress row, focus
    follows the show to its new position. A menu for the old episode closes.
    Rows with several episodes of a show keep each episode distinct.
    Automatic description translation requires a featured row, a full second
    of focus and a live check of the profile's target language. Hidden episode
    descriptions never trigger translation here.
  - Movies, Shows, Music and Audiobooks each remember the last library
    chosen on this device for the current server, account and profile.
    Home opens first. **Display and startup → Show Audiobooks tab**
    leaves Music available, including in the row editor.
    A short response that omits a saved library is checked again. If the
    library is hidden or gone, the first visible one of that type replaces
    it. Grids fetch additional pages with catalog continuation tokens.
    Library options use shared catalog
    filters for video and audiobooks, with multiple selections, all/any
    matching, title initials and saved sort and filter choices for each profile
    and library. Viewers can keep changes for the current session only.
    Alphabetical grids also offer a jump within the full list when Silo
    returns a letter index. The index follows the same scope, order and
    filters. Position reads use the catalog window cursor; adjacent pages
    continue forward as usual. Prefix filtering also works on older servers.
    **Recommended** in library options shows the profile's rows together
    with previews, playback and title actions. It uses the same rows the
    menu already loaded. Returning from a title or a full row follows the
    selected card, even when Silo has reordered the rows. An acknowledged
    progress dismissal stays hidden until the server catches up or the
    playback position changes. The grid retains its own sort and filters.
    Mixed libraries keep Movies and Shows separate in sections and collections.
    Section pages use the shared `SectionBrowseViewModel` to follow the original
    order and skip pages with no matching titles. Collection filters leave
    the owner's saved order intact. Library menus respect the server's
    collection groups and profile-specific sections. In For You,
    `CollectionsViewModel` supplies named and ungrouped sections. Focus
    follows a collection by ID when the list is reordered.
    For You opens the active profile's Watchlist, Favorites, paged viewing
    history and Discover rows. Watchlist and Favorites remember media type,
    sort and filter choices separately. Detail actions and episode favorites
    use the shared membership writer. Home, Discover, library sections and
    movie and series grids share a card menu. In the grids a half-second
    hold opens it; a tap opens the title. Changing tabs cancels the hold.
    Only movies and series with a known profile mark
    and an available server capability offer **Not interested**. A confirmed
    mark hides a recommendation while keeping the title in ordinary rows.
  - **Details** at the bottom of a movie, series or episode page shows
    available credits, studios, networks, countries, genres and dates.
    Selecting it or choosing **More → About this title** opens a scrollable
    description, credits, ratings and release information. Moving up from the title actions
    focuses the description only when the text overflows. Selecting it
    opens the same information. Audiobooks have a direct **About**
    action. Episode descriptions follow the profile's spoiler preferences.
  - Calendar follows the system time zone. **Jump by week** moves the date
    range a week at a time. Choose a day or use **Today** to return to the
    current date. The agenda shows all seven days. Moving vertically between
    release rows skips empty days. An empty week links directly to the other
    two filters among Following, Trending and All.
    Posters show all known release badges and local broadcast times. A
    legacy time without an offset stays as supplied; date-only entries
    omit the placeholder midnight.
    Returning from detail or bringing the window back into focus refreshes
    the week. Selection follows the same episode if its air date moves
    within the week. If a release disappears, focus moves to the nearest
    remaining slot. You can keep browsing while the update arrives.
  - Search loads library titles, people and Requests independently.
    People require `people_media_scope`. Requests require permission and
    a submitted query of at least two characters. The row shows when it's
    checking or finds no matches. If all matches are in the library, the
    row disappears. **Retry requests** leaves the library results in place.
    Selection follows the person's ID or the request's media type and TMDB
    ID on return. Optional box sets have a bounded wait before the first
    page of titles appears.
  - Box sets show movies in release order. **Play** starts the first
    unwatched movie, resumes it when possible and starts the set over
    once all movies are watched. Each poster has the library's title
    actions. Confirmed changes update the watched count, the next movie
    and the matching Search card. A movie's page shows nearby films
    with a **This film** badge and **Explore all** for the full set.
    Returning to either row follows the selected poster even if the
    order changes.
  - Movie and series pages preview up to six other titles when one
    collection holds the title. **Explore all** opens that collection.
    **Also in** lists the collections when there are several or no
    preview titles are visible. These rows require Silo's
    `item_collections` capability. Browsing several recommendations
    in a row keeps the starting page one step away. **More** still
    offers the collection and recommendation shortcuts.
  - Voice search appears on the search field when `SCIOPTICON_VOICE_MODEL`
    points to a readable local model and `pw-record` and `whisper-cli` are
    available on `PATH`. Follow the hold prompt, speak when **Listening**
    appears and release to search. Capture uses the default PipeWire input
    for up to six seconds. Audio stays in memory and whisper.cpp runs locally.
    Silo receives the recognized text as a normal search with the current
    media filter. Cancellation, an empty transcript or a failed helper keeps
    the previous query. The app does not download tools or models.
  - Search and credits open a person's filmography on its media filters.
    A cast member without a person ID uses the server's video-only people
    search when available. One exact name match opens directly; partial or
    ambiguous matches offer a choice. Returning follows the same credit
    and person even if the server reorders them.
    Move up to read the full biography when available, or down to browse
    titles. Returning from a title keeps the filter and finds the poster
    by content ID. A failed filter can be selected again to retry.
  - Home includes collection rows and Explore all pages. Progress rows on
    Home, in Explore all and in library sections use the shared Home dismissal
    contract. Use the exact progress timestamp when available, otherwise
    the series ID for Next Up. A confirmed episode dismissal hides the
    show across pages. Books and movies leave individually.
  - Requests opens from Search and the profile menu after the active profile
    passes the server's status check. Server-defined discovery rows and
    movie/series search lead to credits, recommendations and download progress.
    Search, My requests and Discover also show audiobook results when the
    server supplies them and the profile shows Audiobooks. Provider support for
    creating audiobook requests is unverified.
    Viewers can request, follow or cancel their own pending requests. On
    compatible servers they can remove a failed request that delivered
    nothing. Administration stays on the web.
  - Watch Party appears by default when the account can use a compatible
    room socket and playback coordinator. The profile menu offers joining;
    movie and episode pages also offer hosting if the server supports
    staging. Opening Watch Party never joins or creates a room on its own.
    Sciopticon rechecks access on permission changes, foreground return
    and reconnection while outside a room.
    Turning it off in **Settings → Experimental** stops availability checks
    on this device. It uses the shared hub, lobby, room session and player
    binding. The lobby picker searches the catalog and shows personal
    progress, shared progress and watchlists when available. It checks room
    membership before staging or suggesting picks. Hosts can show a QR
    invitation and change guest permissions in the lobby or player. On
    servers with `party_upgrades`, the host can change automatic advancement
    in Host picks mode. The next episode prepares paused while everyone
    sees the countdown and ready count. The host can play now, cancel or
    change titles. The picker opens once the server confirms the lobby.
    Brief notices identify who joined, left or used a playback control.
    Guests see the room code. Host leave and end actions ask
    for confirmation. The room fixes the file, checks transport authority,
    schedules commands and gets measurements from the active decoder. The
    room owns the queue. The recent party is scoped to the saved
    account and profile; room proofs stay in memory.
  - Audiobook libraries include paged author, series and narrator lists.
    Each group opens its books in title order, independently of saved filters.
    Author, narrator and series filters use scoped prefix search for names
    outside the initial list. If the server is unavailable, the picker can
    filter the initial names locally and retry the search.
    Each book shows its length and chapter count when available. During a
    listen it shows the current chapter, time into it and time left in the
    book. **Chapters** on the book page and in **Explore book** both open
    on the saved chapter. Selecting one plays it from the start; **Resume**
    continues at the saved position. Below the actions, browse other books
    in the series, alternate narrations, more by the author and recommendations.
    The page returns to the chosen cover even if the order changes.
    **Parts** starts each file at its position in the whole book. **Explore book**
    offers the same groups and includes file names and start times under **Parts**;
    highlighting a file shows its length and available audio details.
    The player stitches parts with the shared timeline. Marking a book finished or
    unfinished asks for confirmation before clearing its resume point.
    The player reports whole-book progress separately from per-file sessions
    and offers chapters, speed, encrypted local bookmarks and a sleep timer.
    The timeline marks chapter boundaries across all parts. **Chapters**
    opens on the current chapter and keeps it marked while browsing.
    With **Chapters** highlighted in **Listening**, move right to skip to the
    next chapter. Moving left in the first three seconds goes back one chapter.
    After that, it restarts the current chapter. Both shortcuts work across files.
    Selecting a bookmark jumps straight to it. Removing a bookmark from its
    options requires confirmation. Reopening the sleep timer shows the time
    remaining, even while playback is paused.
    When a description is available, **Listening → About this book** shows
    the full text and credits without leaving the player. Both **About** views
    use the whole book’s duration and show its format and series position when known.
    Speed presets stay open for fine adjustment in 0.05× steps. Saving a
    default applies it to this viewer’s audiobooks on this device. Tap intervals
    follow the profile independently for audiobooks and video. On older servers
    without these settings, **Listening** saves audiobook intervals for
    the current profile on this device. Both directions default to ten seconds.
    After a server upgrade, **Playback and spoilers → Use saved audiobook skips**
    shows which intervals would change. Applying them updates only this profile;
    leaving the prompt keeps the server settings.
  - **Settings → Home and library rows** lets the viewer hide, show and reorder
    rows separately for Home and each visible library. Changes save to the
    profile on the server. Next Up can be combined with Continue Watching
    or shown separately on Home when the server supports it.
  - Settings groups related actions and explains the current choice next
    to the server, profile and app version. While browsing in the
    foreground, the shared inbox updates the unread badge over Silo events.
    Older pages load as focus moves down. Live inserts preserve the selected
    delivery, and episode alerts open the series on the requested episode.
    Mark all uses the server's cutoff for the displayed inbox.
  - Connection speed shows the last test, playback sample, Auto budget and
    learned limit. A reset requires confirmation. Manual tests can compare a
    single stream against four grouped readers. Only the single-stream
    reading informs Auto. Optional quick tests wait for foreground browsing
    on an unmetered NetworkManager route or loopback, and stop on focus,
    viewer or route changes. NetworkManager is optional. Probe requests
    follow server limits and transfer no credentials to another origin.
- **Detail**
  - Hero/full-bleed artwork fallback, metadata line, overview, Play /
    Resume / Start Over actions. If the settings manifest includes
    `catalog.show_advisory_age`, the viewer can show suggested ages
    alongside content ratings and in **About this title**. This follows
    the active profile and leaves access restrictions unchanged.
  - Configurable title art and opt-in theme music. **Playback and spoilers
    → Theme music** offers **Off**, **Once** and **Loop**. **Use profile
    setting** restores both the playback and repeat choices on this device.
    On supported servers, catalog descriptions can be translated on
    demand or automatically.
    Movie and series pages show **Trailers and extras** both in a row
    and under **More**. Local extras show available stills and durations,
    and start at zero with their own file ID. YouTube cards use the
    title’s artwork so browsing doesn’t contact YouTube. Selecting a
    trailer shows a QR code and **Open in browser**. Only that action
    sends the public watch URL to `xdg-open`. The QR code stays visible
    if the session has no browser. On servers that allow it, a movie
    or series menu can request a trailer search. A single POST
    queues the search. The client checks for results under the original
    profile for up to two minutes or until the viewer leaves. When new
    videos arrive, the first playable addition receives focus.
  - Scrollable season and episode shelves with progress bars and text
    fallbacks for missing artwork. Leaving playback selects the current
    episode. After playing into the closing credits or reaching the end,
    the series page selects the next available episode, even across seasons.
    Shuffle keeps the episode you watched selected.
    Season links open the series on that season, including Specials. Episode
    links can select the right video by content ID even without an episode
    number. If the parent series is missing or doesn't match, the original
    episode or season stays available. A season's play shortcut uses only
    episodes attached to that season in the selected library.
    Season selectors use numbers or “Specials” even if a provider supplies
    the same name for multiple seasons. The catalog keeps the original names.
    Episode previews show the title, air date, runtime and series ratings.
    Spoiler settings control the description. Dates stay on their published
    day; timestamps use the viewer’s time zone. Moving up restores the series
    information, including its season count. **About this title** lists the
    first and last air dates. Missing and upcoming episodes show availability
    and air dates.
    The episode rail spans the selected season and its immediate neighbors.
    For air-date series, dates replace numeric labels where available;
    ordering stays numeric.
    Missing and upcoming episodes load separately through
    `EpisodeGapsController`. Only playable rows reach Play, Watch Party or
    watched-status actions. A video containing multiple episodes shows the
    range and episode count. A calendar or inbox link opens the requested
    episode’s synopsis on the shared video. When descriptions differ, tabs
    beside the preview and in **Episode descriptions** share the selection.
    Each synopsis carries its own translation credit. Playback, progress,
    watched status and spoiler protection apply to the whole video.
  - Resume and Start Over use the same progress rules as the player, including
    partially watched repeats of titles already marked watched. A shaded
    portion of Resume shows how much of the selected episode, movie or
    audiobook has played. Without a known duration the time stands alone.
  - When opening a title, the detail page can show the selected card’s title,
    description and artwork while the server responds. An episode opening
    its series supplies only series information. Artwork can stay visible
    while the full image loads. Series seasons and episodes start loading
    alongside the detail request. Actions wait for the full details.
  - Title options cover similar recommendations, watched changes for an
    entire season or series, and manual collection membership. The
    collection picker also opens from a movie or series card. It keeps
    edits bound to the profile that opened it, checks the list after an
    uncertain write and falls back to catalog membership on older servers. Owned
    collections can be created, renamed or deleted in For You. Renames
    and deletes use the server's edit token.
  - The action row on a movie or series page lets you choose a version
    before starting playback. For movies with several cuts, **Edition**
    switches cuts and resets **Version** to **Automatic**. Auto chooses
    a file within that cut for your display and connection. A different
    cut starts at the beginning. **Audio** and **Subtitles** show the
    current file and save choices for the movie or series on this profile.
    **Automatic** clears the saved track preference. A failed save keeps
    the picker open for retry. For one play, use **More → Play a version**
    and open the file's track options.
  - On a series page, **More → Play a version** shows the episode that
    **Play** or **Resume** would start. Choosing another episode on the
    rail changes that target. The version picker groups files by edition
    and shows sizes side by side with the source format.
    It previews automatic audio and subtitles. Changing audio recalculates
    the subtitle preview using the same language, mode, forced caption and
    saved track preferences as playback. The picker leaves Automatic
    unspecified when the audio choice is unknown or a resume point is on
    another part. Choosing a version pins the file through playback replans.
    For a complete split movie or episode, the picker shows the number of
    parts and total runtime.
    The version picker, playback menu and approved phone share audio
    labels. Names such as “Isaac Commentary” stay visible alongside the
    language, codec and channel layout. Saved choices use the original
    track information.
    A viewer can choose audio and subtitles for one play. The client
    checks the file's track list again before starting. The version and
    track preference menus put the preferred subtitle language first,
    then group the others alphabetically. Within a language, text formats
    come before bitmap subtitles. Each choice keeps its original server
    index. Explicit Off bypasses auto-selection.
    **Movie track preferences** and **Series track preferences** save
    defaults for the current profile, either here or during solo playback.
    Choosing **Automatic** in preferences clears that saved choice. The
    picker refreshes the automatic previews for all versions after a save.
    One-play overrides and the current playback session stay in effect.
  - Shuffle is gated by the server's advertised scopes. The player keeps
    the same shuffle across picks and playback changes and releases it on
    exit. The server chooses the next title and handles Pick another.
- **Playback**
  - SiloCast v2 advertises solo video to Android Remote Control after the
    first frame. **Play from phone** in the profile menu also lets the
    viewer wait for a video without starting one on the Deck. Leaving
    that screen for browsing stops discovery. Settings and the playback menu
    share the same per-server, account and profile preference on this device.
    Discovery defaults to on for both uses. Sciopticon advertises its
    server ID and whether it is playing over local mDNS and adds the verified
    deployment identity when available. A slow identity probe can hold up
    the first announcement for at most a second. Each phone needs local
    approval before receiving the title, playback state or control. An approved
    phone stays attached through launch, track and quality changes and the next episode.
  - An approved phone on the same server and profile can start a movie or
    episode. Each launch requires a fresh SiloCast handoff. Sciopticon uses
    its saved login and ignores phone-supplied server addresses and credentials.
    It verifies the file and track choices against Silo, converts Android’s
    subtitle index to the playback order and honors explicit version pins.
    A refused start leaves the current video in place. A start that finishes
    after the phone disconnects or the viewer leaves is stopped.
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
  - For solo playback, bundled mpv with GPU output can map BT.2020 sources
    tagged PQ or HLG to SDR. The original-file claim applies only to
    eligible sources. Sciopticon checks Silo's chosen file again before
    playback and asks for a new plan if it cannot map the range. Dolby
    Vision, VLC and XImage output rely on Silo for conversion. A fallback
    to VLC withdraws the claim. Native HDR output is unsupported.
  - Windowed playback, non-composited displays and `SCIOPTICON_VIDEO_BACKEND=vlc`
    use **libvlc via VLCJ**. VLC copies RV32 frames into a reusable byte
    array. Only the UI thread updates the Skia bitmap. Fit and Zoom use
    the selected track's display aspect ratio, including pixel shape and
    rotation. The RV32 buffer may be taller or wider than the source.
    The client stops VLC before releasing the player and keeps the video
    surface and its callbacks reachable until native shutdown. Both players hide
    the controls after 4.2 seconds. With **Fit**, the transparent overlay
    leaves mpv's black bars visible. VLC paints the unused area black.
    Neither path needs a separate True Black Bars setting.
  - `StreamProxy` is a loopback HTTP relay that attaches Silo headers
    (`Authorization`, `X-Profile-Id`, `X-Profile-Token`), handles Range/HEAD, and
    rewrites HLS playlists so segments also traverse the relay. Both players get
    opaque loopback paths. Headers stay on the original stream origin even
    when delivery redirects or a playlist points elsewhere.
  - For remote Direct Play video, the relay streams the first 4 MiB and
    reads ahead over up to four HTTP/1.1 connections. Each range must
    match the strong ETag, size and byte offsets. On failure it retries
    once at the first unread byte. A changed file ends the read. The
    decoder sees one response, with at most 20 MiB of range data buffered.
    Local addresses, HLS, audio, subtitles and bounded reads keep the
    ordinary relay. Parallel reads never raise Auto's speed estimate.
  - The player samples position through `PlaybackRepository.updateProgress`
    and stops the session when leaving, changing titles or reaching the end
    of the stream. Replay starts a fresh session. If the server has lost a
    solo video session, the next progress report can start a replacement
    at the current position with the same file, tracks and pause state.
    Another renewal requires a successful progress report first.
  - Each video session opens its own playback control socket with a
    single-use ticket. On disconnect, playback continues while the client
    reconnects. Commands must match the session and its current owner.
    Watch Party transport still requires room permission. Live markers and
    subtitle events apply to the active file. If progress or a replan
    reports an ended session or expired pause, the player leaves with a
    notice and settles the stop journal.
  - Holding a direction previews a continuous, accelerating seek and sends
    one seek on release. During a solo video preview, the transport row
    shows the distance and a cancel action. Cancelling restores the previous
    play or pause state without seeking. Taps default to ten seconds each
    way. A solo video tap briefly shows the signed jump and, when the
    controls are hidden, the target time and progress. Repeated taps in
    one direction add up until the hint disappears. For solo HLS playback,
    a target outside the current seek window uses Silo's
    negotiated `seek_reanchor` operation. The replacement must retain the
    same session, plan, file, tracks and delivery route. A paused timeline
    keeps the requested time even if the decoder lands on a nearby frame.
    While VLC decodes from a keyframe it can briefly report that earlier
    timestamp after resume. The player holds the seek target for up to
    two seconds of playback while the clock catches up.
    The preview stops when the gesture ends, including when a frame is
    already queued. Both video timelines use source time for chapter
    boundaries and for each intro, recap, credits and preview range.
    Chapter and part boundaries split the track into rounded segments.
    Short chapters keep narrow ticks when gaps would crowd the timeline.
    On mpv, the lighter portion ahead of playback uses the decoder's
    buffer for the current file, even during a preview of another part.
    VLC doesn't report a buffered duration.
    The finish time uses the selected playback speed and the local clock.
    It follows a seek preview and keeps updating during a pause.
    The video controls show how Silo is delivering the picture, the
    decoded size and codecs, and the current audio and subtitle tracks.
    They follow track changes from an approved phone even while paused.
    With video options open, the same shoulder controls switch between
    Audio, Subtitles and Playback above the timeline. The audio and
    subtitle menus open on the current track or **Off**. If Silo cannot
    play a subtitle, the track stays visible as **Unsupported format**.
    Navigation skips it, and it is left out of phone controls and
    translation sources. **Media info** shows live decoder statistics,
    measured network throughput, subtitle delivery and the source Silo
    selected. During solo playback you can play or pause here to watch
    the measurements change. Switching to another tab pauses the picture
    until you close the menu. Catalog sizes and audio tracks appear only
    when that file matches the playback plan. When mpv maps HDR to SDR, **Player output**
    distinguishes that from the source range.
    Chapters, skip markers, audio options and seek previews follow the
    playing file when Silo switches versions. If that file isn't listed,
    the player leaves out the original's chapters and markers. Browsing
    chapters leaves the playhead in place.
    **Playback → Version** lists other encodes of the playing cut and
    part during solo video. The checkmark follows the file Silo is serving.
    A switch requests a new pinned session at the current time without
    resume rewind. It keeps the viewer's quality and bitrate settings,
    matches manual tracks against the new file and honors subtitles Off.
    The current decoder stays available if Silo refuses the switch. Leaving
    during a switch closes any session that arrives late.
  - Solo playback continues through split movies and episodes before
    offering the next episode or shuffle pick. **Start Over** and **Replay**
    return to the first part. The player matches the cut, group and kind,
    preferring the current resolution on each new part.
    When all parts are numbered and timed, the Deck and an approved phone
    share one timeline. Seeking can cross files while paused or playing.
    Resume rewind applies once to the whole title. Silo receives file-local
    session samples and separate whole-title progress for the active profile.
    Chapters, skip prompts and seek thumbnails use the relevant file’s clock.
    Incomplete sets keep file-local controls. Watch Party follows the host’s
    selected file.
    The solo playback rate follows the viewer across plans and episodes.
    An approved phone sees it too.
    Choosing a speed in the playback menu sets the device default. During
    solo video, holding the play/pause control for half a second switches
    to 2× until release. This also updates the phone’s live clock. A pause,
    a menu or loss of input focus ends the hold. Changes
    made from the phone and video sizing changes during playback are
    temporary. Default video sizing uses `player.video_gravity` for this
    profile on this device when the server supports it. Fit is the fallback.
    With mpv, an approved phone can reposition text captions
    for this playback session. Changing the position on the Deck takes
    precedence. While the next episode loads, SiloCast sends its session
    and clock but withholds track IDs until playback is ready.
    The controller and approved phone share the same temporary episode
    choices. Sciopticon matches a manually selected version by resolution
    first, then matches audio and captions by language and track metadata.
    It resolves track numbers separately for each file. A missing or
    ambiguous match uses the usual defaults for that episode. The choices
    expire on leaving playback or changing series, account or profile.
  - Up Next uses shared `nextEpisodeAfter` to resolve the
    successor within the season and then in the next regular season.
    The preview shows runtime, artwork and a short description when
    available, including for shuffle picks. The profile's spoiler settings
    hide descriptions and prevent fetching hidden stills. The viewer can
    change autoplay in Up Next. When the prompt appears early, the countdown
    follows the video clock through pauses and rewinds. Playback advances
    only after the final frame. A prompt that first appears at the end
    counts down for five seconds. Navigation and **Keep watching** cancel
    autoplay for this episode. Dismissing the prompt or changing the
    preference after playback ends leaves the countdown cancelled.
    In **Playback and spoilers → Next episode**, **Auto-play** starts
    the next episode after the countdown and **Ask** waits for a choice.
    Servers with `playback.next_up_enabled` also offer **Off**, which
    closes regular episodes at the end. You can still open Up Next, use
    shuffle or turn autoplay back on in the player. **Use profile setting**
    restores both settings for this device. Watch Party keeps its own queue.
    Before playback ends, the current video stays visible alongside the
    preview. The player fits the picture into that space and returns to
    the latest sizing and subtitle settings when the preview closes.
    On Deck shows five cards at a time, drawn from the current profile's
    Home rows. The backdrop uses permitted episode or On Deck artwork.
    Moving up from the shelf returns to the choices, then to the video
    with its previous pause state. Choosing another title ends the previous
    session and revokes phone approval.
    Back returns to detail even after several episodes.
  - Opening playback options pauses solo video. The quality list comes from
    the current server plan. Quality and server track changes replan the
    existing session; invalid plans and decoder errors have bounded recovery.
    **Playback → Intros** cycles through Never, Ask to skip and Skip
    automatically for this profile on this device. A change applies to an
    active intro when playback resumes. If you already dismissed the prompt
    or chose to watch the intro, that choice stands for this occurrence.
    Automatic intro and credit skips offer a timed undo. Timed prompts
    fill as the deadline approaches, freeze while playback is paused and
    identify which segment was skipped. An offer that returns with the
    controls has no deadline and no fill. An automatic
    recap skip resolves each occurrence once so the viewer can rewind
    to watch it. Watch Party keeps all marker skips manual.
    The player reads device overrides and profile settings through the
    shared settings repository. The playback reset intersects Android’s
    `PlaybackResetDeviceSettings` with this profile’s effective
    `profile_device` values. It pins the deletes to one session and reads
    the settings back after a partial failure. Reset remains selected
    for a retry, even if some menu entries disappear. Subtitles, theme
    music, local settings and profile-wide choices stay intact. Spoiler protection
    uses the shared episode watch-state and artwork provenance rules.
  - Autoplay stops for confirmation after the configured number of
    consecutive automatic starts. The limit defaults to three, per viewer.
  - Auto uses the current window size in pixels. For a fresh start in the
    recommended edition, it prefers an original that fits the link and
    fills the picture without upscaling. For example, 1280×720 fills the
    width of a 1280×800 Deck. With only larger originals, the player
    downscales locally. A version pick, the last file and Watch Party
    keep their existing priority. Resizing leaves the decoder running.
    New starts and quality changes read the new size.
  - Silo applies `max_resolution` to original files and remuxes too.
    Auto allows the larger of the display and compatible source heights.
    It omits the ceiling for an unknown source size and uses the display
    height when it can predict a conversion. Silo checks the actual route,
    tracks, server policy and connection budget.
  - In Playback and spoilers, **No limit**
    removes the bitrate cap on this device. **Use profile setting** follows
    the profile’s current limit and future changes. Both quality menus open
    on the saved choice. A manual quality pick carries the selected
    stream’s bitrate through track changes and retries. Auto restores the cap.
    A loading indicator appears after half a second and stays visible for
    at least half a second. It follows the picture into Up Next. Approved
    phones receive the same buffering state, even when the decoder reports
    that it is playing while waiting for data.
    `BufferingQualityController` handles sustained stalls, prompts and undo.
    At normal speed, Auto also checks for dropped frames on original and
    remuxed video up to 60 fps. After five seconds of playback, two
    consecutive five-second intervals losing at least 20% of frames can
    trigger one reduction to a lower resolution offered by Silo. This
    follows the same **Ask first**, **Automatically** or **Never** setting.
    When the same edition and part have a smaller compatible file at a lower
    bitrate, a temporary cap just below the current rate lets Silo try it
    before encoding. For example, a 4K film that starts dropping frames after
    undocking can switch to an existing 1080p file on the Deck. Silo still
    checks the selected tracks. Undo restores the viewer’s cap. Neither
    operation changes the learned connection limit.
    The local relay measures upstream media reads separately from decoder
    backpressure. Subtitle traffic and network outages don't teach the
    server a slower bitrate. On servers with `connection_recovery_v1`,
    two minutes of uninterrupted playback can raise a low Auto estimate
    for the next start. A pause, counted stall or outage restarts that
    window. Short HLS segments count only after eight qualifying downloads
    and contribute 40% of their measured rate.
  - **App language** in **Languages and subtitles** uses the profile's
    `ui.app_language` on servers with settings API 1, revision 28 or
    newer and batched reads. The effective device override wins until a
    profile choice succeeds. The app then clears that device's override
    and reads the effective preference again. **Match device** saves
    a null preference. An unsupported language falls back to the display
    language, then English, without changing the saved tag.
    The 39 bundled catalogs cover navigation, common actions, library
    sorting and filters, subtitle appearance and Silo's named rows on
    Home, Discover and Recommended. Requests send the displayed language
    in `Accept-Language`. For a known v2 error, a translated field message
    takes priority over the general error. When neither has a translation
    or the display language is English, the server's own detail remains.
    Custom row names, unknown keys and unexpected arguments keep the
    supplied title. Audio, subtitles and catalog descriptions have
    independent preferences. Some menus and help text remain in English.
  - Audio and subtitle preferences use the effective settings for the
    selected profile and device. Language and subtitle mode lists open on
    the current choice. **No preference** clears the subtitle language on
    this device; **Use profile setting** restores inheritance. Subtitle mode
    still controls when captions appear. The shared automatic subtitle
    resolver considers the server's full inventory, including external subtitles.
    For selected Matroska audio on Original HTTP, both players start
    paused, match the source ordinal against the complete decoder inventory
    and confirm the selected ID. A mismatch requests a recovery plan with
    `audio_track_selection_failed`. For growing HLS, mpv sets FFmpeg's
    `live_start_index=0`; VLC uses a one-millisecond start when opening at
    the beginning so it seeks away from the live edge.
    Subtitle edits stay on this device unless the viewer opts into
    profile changes. **Save subtitle changes** is available in **Languages
    and subtitles** and in the player's **Subtitle appearance** menu.
    Switching to the profile clears local overrides for
    appearance, brightness and timing (timing from settings revision 19).
    Switching back seeds the effective style and all advertised brightness
    ranges. **Reset subtitle style** restores the dark caption style
    and SDR brightness for the selected scope after confirmation. It
    leaves language, timing, HDR and Dolby Vision brightness unchanged.
    The paused player picks up the profile's timing after Silo confirms
    the switch. Temporary phone adjustments stay in effect without being
    saved in either mode. A subtitle
    picker previews the focused value and opens at the current choice,
    including custom colors and percentages from another client.
    The color rows show the available swatches with a ring around the
    saved choice. Colors and SDR brightness can also be adjusted directly
    on the row. Brightness changes in 10-point steps from the saved value.
    Both players apply text styles and SDR brightness. The bundled mpv
    also supports position changes and editing during playback. For plain
    text, **Top** and **Lower third** follow the visible picture, taking
    account of fitting, cropping and any encoded bars reported by Silo.
    **Bottom** follows the screen and can use the space below the picture.
    Captions move clear of the title and timeline when controls appear.
    Changes to video sizing and display resolution take effect even while
    paused, without a seek. Styled ASS tracks keep their authored placement.
    Opening the playback menu hides locally rendered captions on mpv.
    Closing it restores the selected track’s cues, including on a paused
    frame. When Silo burns captions into the video, the subtitle menu
    explains why timing and appearance are fixed. An approved phone
    cannot change their timing or position.
    With `embedded_subtitles_v1`, mpv can switch between SubRip and ASS
    tracks in Matroska or timed text in MP4 and turn them off without
    restarting solo video. For ASS, mpv uses the font attachments and
    positions in the original file. When the Matroska index records cue
    durations, mpv can look back up to 30 seconds for an overlapping cue.
    Silo must confirm the same stream and mpv must match the
    container track ID and stream index. An unconfirmed track falls back
    to server delivery. If Silo refuses a subtitle change, playback
    continues with the previous captions when available. VLC continues
    to use server delivery.
    Both players request original external and downloaded SubRip files
    when Silo advertises `subrip_sidecar_v1`. This keeps an active cue
    visible across seeks in VLC. For resumed HLS, VLC needs WebVTT cues
    relative to the playlist. Sciopticon requests the same track using
    Silo's `timestamp_offset`. It restores the packet time origin when
    displaying them. User timing adjustments stay separate.
    The viewer can save separate audio and subtitle choices for one
    movie, series or library.
  - Held seeks use the shared trickplay cache and signed thumbnail sheets.
    The thumbnail follows the playhead and displays the target time
    across the whole title. It stays inside the track at either end.
    Sheet requests carry no account credentials. Missing previews leave
    the timeline usable, including after a change of playback file.
  - Both backends can shift subtitle timing locally. The solo player uses
    the shared subtitle repository for provider search, downloads to the
    server, synchronization, AI jobs and cancellation. Search and translation
    start with the title's preferred subtitle language, including library
    overrides, even when automatic subtitles are off. The language picker
    opens on the current language and uses the same ISO codes as Android.
    Search results show provider warnings, match scores, language, SDH
    and download counts. After confirmation, the player selects the
    downloaded track when Silo supplies its exact identity for this
    session and file. If the track hasn't arrived after five seconds,
    use **Reload tracks**, then select it under **Subtitles**.
    **Subtitles → Find and manage subtitles → Sync on server** asks for
    confirmation before syncing or resetting a track for everyone. The
    player follows progress after the menu closes, including automatic
    sync after a download. It uses live session updates and polls running
    jobs if updates stop. When timing changes, mpv and VLC reload the
    selected external captions without restarting video or changing the
    viewer’s delay. Subtitles set to **Off** stay off. If the decoder
    cannot load a correction, use **Reload tracks** in subtitle tools.
    Translation accepts embedded text and external or downloaded SRT and
    WebVTT tracks. The track pickers identify AI translations and
    transcriptions. **Transcribe audio** checks the server’s allowance
    each time it opens. An exhausted transcription limit still lets
    viewers translate existing subtitles and check previous jobs.
    **AI jobs** shows the newest submission first, with progress and
    a cancellation option. Return to the video to keep watching. The
    player selects the result when ready or shows the reason for a
    failure. Only the latest accepted job can change subtitles. Choosing
    a track or **Off**, cancelling the job, or switching files or sessions
    stops automatic selection. Older results remain available in **AI jobs**.
  - Rig tests launch with `SCIOPTICON_MUTE_AUDIO=1`: VLC uses a dummy audio sink
    and mpv uses a null audio output. Normal launches keep audio.

### Build and packaging

`linuxTvApp` targets Kotlin/JVM with Compose Multiplatform. It builds an
executable JAR (`:linuxTvApp:packageUberJarForCurrentOS`), a Debian package
(`:linuxTvApp:packageDeb`) and an unpackable application image
(`:linuxTvApp:packageLinuxTar`). The last two bundle a Java runtime. The archive includes mpv and its codecs. The desktop keyring and graphics drivers come from the host. See the [build and Steam setup instructions](../README.md#build).

## Linux validation

The [rig](../rig/README.md) runs Sciopticon on an isolated display with
muted audio. A virtual Xbox controller sends input through `/dev/uinput`.
Text goes directly to the focused test window. The main suite connects to
a local Silo on `127.0.0.1:8091`. Tests that change server settings, media
or accounts start a disposable Silo instead.

### Packaged checks for 0.3.9

The Linux package passed 2,725 shared tests and seven installer checks.
The controller rig used disposable Silo servers and muted playback.
It checked library selection across restarts and profile changes, including
a short response at startup. Hiding Audiobooks kept Music available in
navigation and the row editor. The test server returned empty music
catalogs, so these checks cover navigation and sorting only.

### Packaged checks for 0.3.8

The playback build passed 2,703 shared tests, seven installer checks and
252 checks across 47 headless runs. On a 1280×800 Gamescope display,
bundled mpv played a 4K HDR10 original at 22.7 Mbps for 23 seconds with
SDR tone mapping, no dropped frames and no stalls.

After a simulated undock, sustained frame loss switched playback from
4K to a 1080p original. With a 720p original available, Auto selected it
instead. Undo restored 4K in the same session with the selected audio,
subtitles and bitrate limit. Both mpv and VLC kept the player running
through display changes. Physical HDMI hotplug still needs a Deck check.

### Packaged checks for 0.3.7

The native package passed 2,688 shared tests and seven installer checks.
Headless Gamescope with mpv and Xvfb with VLC each passed 103 controller
checks. A held seek crossed two hours in under nine seconds with a single
decoder seek. Both players kept their position through live display changes
during playback and while paused.

On a disposable Silo, a second client changed a watched mark while Home
stayed open. The active profile picked it up and ignored changes on another
profile. Playback tests covered a lost session, alternate files, and switching
between embedded SubRip, styled ASS and Off without restarting mpv.
Physical docking and Wi-Fi discovery still need a Steam Deck.

### Packaged checks for 0.3.6

The clean Linux build passed 2,682 shared tests and seven installer checks.
On the muted controller rig, both mpv and VLC passed 33 disposable server
checks, including undoing audiobook completion, captions after a paused
track change and seeking across a two-hour film in 8.43 seconds.

At 1280×720 and 1280×800, the series screen kept the title and episode
description visible with cast present. Checks covered spoiler protection,
missing episodes, watched status and navigation in a 22-season series.
On white artwork, the contrast between the played and remaining portions
of the progress bar increased from 1.00:1 to 4.05:1.

### Packaged checks for 0.3.5

The local checks used clean Git archives, JDK 21, the bundled player and
the installer. Both players ran from the same package.
The shared suite passed **2,681 tests** and the installer passed **seven
checks**. Both controller runs used the unpacked
Linux bundle at 1280×800 with `SCIOPTICON_RIG_REMOTE=1`.

| Player | Controller checks | Disposable server checks | Two-hour seek |
|---|---:|---:|---:|
| mpv | 102/102 | 27/27 | 8.43 s |
| VLC | 102/102 | 27/27 | 8.43 s |

The mpv controller run uses headless Gamescope and requires a hardware
decoder. It samples composited frames to catch black video behind working
controls. VLC and both disposable server runs use Xvfb. The two controller
runs check HTTP consent, sign-in, session restore, navigation, personal
lists, episode actions, ratings, Calendar and controller exit. Playback
coverage includes direct HTTP, HLS quality changes, pause, replay, Up Next
across seasons and a simulated SiloCast phone. The phone resolves the
advertised port over loopback mDNS. The rig checks stop acknowledgements
against the playback journal.

A separate check replayed the original mDNS datagrams in an isolated
Android 16 emulator. Android’s system discovery service and Silo’s
`SiloCastNsdBrowser` resolved **Sciopticon · Playing now** with the correct
server identity. On loopback, Silo’s Kotlin phone client connected over
TLS and controlled playback after approval. Checks also covered a slow
identity response, another address for the same server, an explicit
opt-out across an upgrade and withdrawal after playback. Neither player
advertised during Watch Party or audiobooks. Multicast and direct
connections on a physical Wi-Fi network still need a device check.

The server checks use a two-hour movie, an external subtitle and a
two-part audiobook. They cover Watch Party hosting and guest transport,
invitation privacy, returning to the lobby, subtitle rendering, chapters,
narration speed and whole-book resume. During a held seek the rig checks
acceleration, one decoder seek on release, the next tap and preservation
of a manual pause.

### Additional checks

- The input suite uses virtual Xbox, PlayStation, Switch Pro and Steam Deck
  devices, SDL3 hotplug, Steam slot metadata and physical keyboard events.
  A separate Gamescope test gives a simulated Steam overlay controller and
  keyboard focus, then returns control to the game.
- A separate VLC process forces garbage collection during 12 early exits,
  both while starting and after decoding a frame. It checks for crashes
  and lost native video callbacks.
- Discovery and device authorization cover anonymous identity checks,
  consent, QR approval, cancellation, pairing and restart. Additional
  suites check account and profile changes, the inbox, Calendar focus,
  movie versions, one-time track choices, shuffle, preferences, badges
  and profile isolation.
- Title checks cover short and truncated descriptions, moving and
  selecting within one frame and navigating while versions load. A loopback
  server varies trailer permissions, delays new results and simulates lost
  responses. The rig checks that leaving cancels further reads, then
  compares the new video ID in the QR code and browser request.
- Split video checks use two scanned movie discs and a split episode.
  They cover controller seeks, saved progress, Start Over, Replay, shuffle,
  local chapter and marker times, and phone control through Up Next.
- In Search, quick moves from a result to the media filter can arrive
  within one frame. Tests also vary when the people and requests rows
  arrive and check that focus returns to the same person or request.
  The controller checks hold a movie or series to open its menu, edit
  Favorites in Search and return to the same title.
- Search and browsing combine disposable server data with loopback
  responses for translations, Requests and mixed libraries. They check
  adjacent logo and portrait requests, reordered rows, collection groups,
  profile overrides, recommendation changes and media filters.
  The large-poster layout was checked at 1280×720 and
  1280×800.
- The display test plays a 4K original through mode changes at 1280×800,
  1280×720 and 1920×1080. It checks the rendered picture, controller
  focus, pause and position, and counts decoder starts.
- The Gamescope HDR test checks direct delivery of HDR10 and HLG originals
  and samples the tone-mapped video on an SDR output.
- The buffering suite throttles playback and checks a lower HLS plan
  and restoration of the original stream. Connection tests verify the
  parallel Direct Play reads, recovery at the first unread byte, stopping
  when the file changes, the single-stream measurement, four-reader
  comparison and isolation of credentials on redirects. Subtitle tests
  sample the rendered text with mpv and VLC after a restart.
- Resumed HLS checks measure the picture height of a 16:9 test pattern,
  sample short subtitle cues and seek back before the first segment
  during a manual pause. Additional headless runs compared the finish
  time at normal and double speed against a local clock, checked both
  12- and 24-hour formats and measured marker positions before and
  after a live update. Session control tests cover server
  messages, pause, resume, stop, updated markers, and expiry while paused.
  Separate checks dropped the socket, sent a stale command on reconnect
  and tested guest transport restrictions in a host-only room.
- In two Matroska episodes, both the Italian audio and captions moved
  from the second stream to the first. An approved phone chose them
  and selected the next episode. A separate four-episode controller
  check covered a missing dub, automatic fallback, restoring the original
  selections, captions off through autoplay and a fresh start.
  With mpv the phone also changed subtitle position during a pause
  and playback. The app declined position changes while the next video
  was loading and on VLC.
- Both players started a 1080p HEVC Main 10 Matroska episode with the
  second audio track (English 5.1) and English SDH subtitles on a local
  Silo server. The checks covered pause, seeking, resume and switching
  quality. A generated HEVC sample exercises growing HLS playlists.
- An unattended headless Gamescope check kept the screensaver inhibited
  through ten minutes of playback and released the request on pause,
  stop and exit.

The local server lacks `party_upgrades` and `playback.next_up_enabled`.
Separate loopback fixtures checked host permissions, room advancement
and closing regular episodes with automatic Up Next disabled. Provider-dependent
subtitle, translation and request flows also used controlled responses.
No external transcription or translation service was used.

## Remaining platform limits

- **Steam Deck:** Gamescope testing covers Xwayland, compositing and
  fullscreen launch. Physical Deck controls, the Steam Input overlay,
  automatic keyboard opening and suspend/resume still require SteamOS hardware.
  Under Steam, Sciopticon requests `steam://open/keyboard` with xdg-open once
  per edit. The editor shows Steam’s keyboard shortcut as a fallback.
- **Playback:** output is SDR. Driver and codec support vary, particularly
  for high-bitrate video. VLC copies frames to
  the UI, which costs CPU at high resolutions. Automatic bandwidth tests
  stay off when NetworkManager cannot establish the route's metering status.
- **Platform scope:** the UI is in English. The app runs through Xwayland
  on Wayland desktops. Chromecast, Android launcher integration, deep links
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
2. Select the server address field. Check that Steam opens its keyboard. Enter a few
   characters, dismiss the keyboard and choose **Done**.
   Check for duplicate text and for buttons leaking through the overlay.
3. Play a movie, pause it and open the Steam menu. Navigate the menu,
   dismiss it and verify that the movie is still paused at the same frame.
   Resume playback and check audio through the Deck speakers.
4. Suspend while paused, wake the Deck and let Wi-Fi reconnect. Check the
   picture, sound, pause and seek controls. Exit, reopen the same title and
   compare the saved position with the point where playback stopped.

## Reproduce

```bash
# With the local Silo rig server already running on 127.0.0.1:8091:
# Supply SCIOPTICON_RIG_PASSWORD or the private rig/.state/password file.
python3 rig/test_linux_tv.py

# Close while paused and verify resume after relaunch (requires python3-xlib):
SCIOPTICON_RIG_CLOSE_PLAYER=1 python3 rig/test_linux_tv.py

# For headless Gamescope (requires gamescope, gamescopectl and Vulkan):
rig/test-gamescope.sh

# Steam focus routing with a simulated overlay (also requires python3-xlib):
rig/test-gamescope.sh --overlay

# Or build/run interactively on the invisible rig display:
rig/build-app.sh
SCIOPTICON_SKIP_BUILD=1 rig/run-app.sh
rig/stop-app.sh
```
