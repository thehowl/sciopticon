package org.siloserver.silo.linux.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.ProfileLaunch
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.cast.rememberVideoRemote
import org.siloserver.silo.linux.input.LocalTvInputRegistry
import org.siloserver.silo.linux.input.VoiceSearch
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.linux.platform.SCIOPTICON_VERSION
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.model.server.buildAccountGroups
import org.siloserver.silo.model.settings.CardPosterSize
import org.siloserver.silo.model.settings.CardPresentation
import org.siloserver.silo.model.settings.SettingKeys

private class SettingsRow(val label: String, val description: String, val heading: String? = null, val select: () -> Unit)

@Composable
fun SettingsScreen(appState: SiloAppState, useMpv: Boolean) {
    val focus = remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf(false) }
    var languages by remember { mutableStateOf(false) }
    var general by remember { mutableStateOf(false) }
    var home by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    if (guide) {
        ControllerGuide { guide = false }
        return
    }
    if (diagnostics) {
        SystemInformation(appState, useMpv) { diagnostics = false }
        return
    }
    if (home) {
        HomeRows(appState) { home = false }
        return
    }
    if (general) {
        GeneralOptions(appState) { general = false }
        return
    }
    if (languages) {
        LanguageOptions(appState) { languages = false }
        return
    }
    if (viewing) {
        ViewingOptions(appState) { viewing = false }
        return
    }
    val profile = appState.activeProfile
    val strings = LocalStrings.current
    val unread by appState.notifications.unreadCount.collectAsState()
    val server = appState.serverRegistry.activeEntry.value
    val remote = rememberVideoRemote(appState, useMpv)
    val actions = listOfNotNull(
        SettingsRow(strings["menu_profileMenu_switchProfile"], "Choose who’s watching. Each profile has its own lists and history.", "Profile and server") {
            appState.loadProfiles()
            appState.navigate(AppRoute.Profiles)
        },
        SettingsRow(strings["tvPair_title"], "Enter the code shown on another device to sign it in to this account.") {
            appState.navigate(AppRoute.PairDevice)
        },
        SettingsRow(strings["notifications_inbox_title"] + if (unread > 0) "    ·    $unread unread" else "",
            "Read messages from your server and catch up on alerts.") {
            appState.navigate(AppRoute.Notifications())
        },
        SettingsRow(strings["settings_connection_speed"], "Test the connection to this server or review the last playback measurement.") {
            appState.navigate(AppRoute.Connection)
        },
        SettingsRow(strings["settings_experimental_title"], "Check Watch Party availability or turn it on or off for this device.") {
            appState.navigate(AppRoute.Experimental)
        },
        SettingsRow(strings["settings_category_accountServer"], "Add a server, switch accounts or manage saved logins on this device.") {
            appState.navigate(AppRoute.Accounts)
        },
        SettingsRow(strings["settings_category_playback"], "Set video quality, skip intervals and autoplay. Hide details of unwatched episodes.",
            "Playback and subtitles") { viewing = true },
        SettingsRow(strings["settings_section_languages"], "Set the app, audio, subtitle and description languages. Choose a caption style.") { languages = true },
        remote?.let {
            SettingsRow("${strings["topBar_remote_title"]}    ·    ${strings[if (it.enabled) "settings_on" else "settings_off"]}",
                "Let phones find Sciopticon during solo video or in Play from phone. You approve each connection before a phone can see, start or control a video.",
                select = it::toggle)
        },
        SettingsRow("Display and startup", "Adjust poster size, badges and title art. Choose when to ask who’s watching.",
            strings["settings_category_appearance"]) { general = true },
        SettingsRow(strings["settings_appearance_customizeRows"], "Show, hide and reorder rows on Home and in each library for this profile.") { home = true },
        SettingsRow("Controller guide", "See shortcuts for browsing and playing with your current controller.", "Help and information") { guide = true },
        SettingsRow("System information", "Check the app version, display, controller and video player.") { diagnostics = true },
        SettingsRow(strings["common_signOut"] + "…", "Remove this account’s saved login from this device. Other accounts stay signed in.", "Account") { appState.signOut() },
        SettingsRow(strings["common_back"], "Return to browsing.") { appState.back() },
    )
    val hint = listOfNotNull(profile?.name, server?.displayName).joinToString("   ·   ") +
        "\nSciopticon $SCIOPTICON_VERSION"
    TvOptionList(strings["menu_settings"], actions.map { TvOption(it.label, it.select) }, { appState.back() }, hint,
        focus = focus, heading = { actions[it].heading }) {
        Text(actions[focus.intValue].description, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
            minLines = 4, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ControllerGuide(onBack: () -> Unit) {
    val voice = remember { VoiceSearch.configured() != null }
    InformationPage("Controller guide", null, listOfNotNull(
        "{Move}" to "Move through menus and titles.",
        "{Select}" to "Select an item. During playback, show controls, then pause or resume.",
        "Hold {Select}" to "Open title actions for a movie or series in a library, Watchlist, Favorites or Search.",
        if (voice) "Hold {Select}" to "In the Search field, speak when Listening appears. Release to search." else null,
        "{Back}" to "Go back, close a menu or cancel a held seek during solo video.",
        "{SeekBack}  {SeekForward}" to "Switch tabs or video menus. During playback, tap to skip or hold to seek.",
        "{PlayPause}" to "Play the highlighted title, pause or resume. In Calendar, jump to today.",
        "Hold {PlayPause}" to "While watching solo video, play at 2×. Release to return to your chosen speed.",
        "{Options}" to "Open title or library options, choose tracks for a version or skip a marked segment.",
        "{Options}  {PlayPause}" to "In a library, open Recommended to browse its rows together.",
        "{Options}  {Left}{Right}" to "In Calendar, switch to week navigation, then move between weeks.",
        "{Menu}" to "Open the profile menu. During playback, open options and pause solo video.",
        "{Left}  {Right}" to "Tap to skip. Hold to preview the timeline, then release to seek.",
        "{Down}" to "Open Up Next during playback. Repeat to browse On deck when available.",
        "{Up}" to "Return from On deck to Up Next, then to the video. During playback, open options.",
    ), onBack = onBack)
}

@Composable
private fun SystemInformation(app: SiloAppState, useMpv: Boolean, onBack: () -> Unit) {
    val controller = when (val type = LocalTvInputRegistry.current.controller?.type) {
        null -> "Keyboard"
        "ps4" -> "DualShock 4"
        "ps5" -> "DualSense"
        "xbox360" -> "Xbox 360"
        "xboxone" -> "Xbox One"
        "steamdeck" -> "Steam Deck"
        "switchpro" -> "Switch Pro"
        else -> type
    }
    val gamescope = !System.getenv("GAMESCOPE_WAYLAND_DISPLAY").isNullOrEmpty()
    val player = if (useMpv) "mpv" else "VLC"
    var server by remember { mutableStateOf("Checking…") }
    LaunchedEffect(Unit) {
        val capabilities = app.settings.contractCapabilities().getOrNull()
        server = capabilities?.let { "Settings API ${it.apiVersion} · Revision ${it.manifestRevision}" } ?: "Unavailable"
        app.trace("system-info:player=$player:gamescope=$gamescope:server=${capabilities != null}")
    }
    InformationPage("System information", "This screen omits account and server addresses. No report is uploaded.", listOf(
        "Sciopticon" to "$SCIOPTICON_VERSION · ${if (app.updates.enabled) "Managed updates" else "Manual updates"}",
        "System" to "Linux ${System.getProperty("os.arch")} · Java ${Runtime.version().feature()}",
        "Display" to if (gamescope) "Gamescope" else "Desktop",
        "Button icons" to controller,
        "Video player" to player,
        "Last decoder" to (app.lastVideoDecoder ?: "No video played this session"),
        "Saved session" to if (app.preferences.persistent) "Encrypted on this device" else "Memory only",
        "Server" to server,
    ), onBack = onBack)
}

@Composable
private fun GeneralOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val strings = LocalStrings.current
    val focus = remember { mutableIntStateOf(0) }
    val deviceOnly = settings.overridden(SettingKeys.UI_CARD_PRESENTATION)
    val size = settings.cards.posterSize
    var badges by remember { mutableStateOf(false) }
    if (badges && settings.badges != null) {
        BadgeOptions(app) { badges = false }
        return
    }
    var picking by remember { mutableStateOf(false) }
    val startup = app.startup
    var choosingProfile by remember { mutableStateOf(false) }
    var launchError by remember { mutableStateOf<String?>(null) }
    if (choosingProfile) {
        val selected = remember { mutableIntStateOf(startup.mode.ordinal) }
        val option = ProfileLaunch.entries[selected.intValue]
        val hint = when (option) {
            ProfileLaunch.Automatic -> "Open the last profile used on this device. A protected profile can reopen without its PIN."
            ProfileLaunch.EveryTime -> "Ask who’s watching when you open Sciopticon or return to it. Playing media keeps the current profile open."
            else -> {
                val duration = if (option.hours == 1) "1 hour" else "${option.hours} hours"
                "The last profile can reopen without its PIN for $duration. Time away starts when you close Sciopticon or leave it hidden with nothing playing."
            }
        }
        val choices = ProfileLaunch.entries.map { option ->
            TvOption(option.label + if (option == startup.mode) "    ·    Selected" else "") {
                if (startup.choose(option)) {
                    app.trace("profile-launch:${option.name}")
                    choosingProfile = false
                } else launchError = "Couldn't save the startup preference."
            }
        }
        TvOptionList("Profile selection", choices, { choosingProfile = false },
            "$hint\nApplies to everyone on this device.", error = launchError, focus = selected)
        return
    }
    if (picking) {
        val sizes = CardPosterSize.entries.map { option ->
            val label = option.name + if (size == option) "    ·    Selected" else ""
            TvOption(label) {
                settings.saveCards(CardPresentation(option), deviceOnly)
                picking = false
            }
        }
        TvOptionList("Poster size", sizes, { picking = false },
            if (deviceOnly) "Changes posters on this device for your profile."
            else "Changes posters on all TVs using your profile.",
            focus = remember { mutableIntStateOf(size.ordinal) })
        return
    }
    val ageKey = SettingKeys.CATALOG_SHOW_ADVISORY_AGE
    val advisory = if (settings.supports(ageKey)) {
        TvOption("Show advisory age    ·    ${if (settings.showAdvisoryAge) "On" else "Off"}") {
            settings.save(ageKey, JsonPrimitive(!settings.showAdvisoryAge))
        }
    } else null
    val options = buildList {
        if (settings.supports(SettingKeys.UI_CARD_PRESENTATION)) {
            add(TvOption("Poster size    ·    ${size.name}") { picking = true })
            add(TvOption("Set size on this device only    ·    ${if (deviceOnly) "On" else "Off"}") {
                settings.saveCards(if (deviceOnly) null else settings.cards, deviceOnly = true)
            })
            if (settings.cardScope == "profile_client") {
                add(TvOption("Use profile poster size on TVs") { settings.saveCards(null, deviceOnly = false) })
            }
        }
        add(TvOption("Profile selection    ·    ${startup.mode.label}") {
            launchError = null
            choosingProfile = true
        })
        if (app.librariesFor(ShellTab.Audio).isNotEmpty()) {
            val state = strings[if (settings.showAudio) "settings_on" else "settings_off"]
            add(TvOption("${strings["settings_general_audiobooksTitle"]}    ·    $state", settings::toggleAudioTab))
        }
        if (settings.supports(SettingKeys.UI_TITLE_ART)) {
            val art = settings.titleArt
            add(TvOption("Show title art    ·    ${if (art.showTitleArt) "On" else "Off"}") {
                settings.saveTitleArt(art.copy(showTitleArt = !art.showTitleArt))
            })
            add(TvOption("Apply title art to all devices    ·    ${if (art.appliesToAllDevices) "On" else "Off"}") {
                settings.saveTitleArt(art.copy(appliesToAllDevices = !art.appliesToAllDevices))
            })
        }
        if (settings.badges != null) add(TvOption("Card badges") { badges = true })
        advisory?.let { add(it) }
        add(TvOption("Back", onBack))
    }
    val hint = if (advisory != null && options.getOrNull(focus.intValue) == advisory)
        "Show suggested ages on title pages for this profile. This doesn’t change playback restrictions."
    else "Choose how to browse and which profile opens on this device."
    TvOptionList("Display and startup", options, onBack, hint, error = settings.error, busy = settings.busy, focus = focus)
}

@Composable
internal fun AccountsScreen(app: SiloAppState, onExit: () -> Unit, adding: Boolean) {
    val registry = app.serverRegistry
    val entries by registry.entries.collectAsState()
    val accounts by registry.accounts.collectAsState()
    val activeServer by registry.activeServerId.collectAsState()
    val activeAccount by registry.activeAccountId.collectAsState()
    val groups = buildAccountGroups(entries, accounts, activeServer, activeAccount)
    // Show the saved counts immediately. Each household refreshes under its own login.
    LaunchedEffect(app) { app.accountProfiles.refreshAll() }
    // The active server comes first, with Add account just after its saved logins.
    val focus = remember { mutableIntStateOf(if (adding) groups.firstOrNull()?.accounts.orEmpty().size else 0) }
    var managing by remember { mutableStateOf<String?>(null) }
    val serverFocus = remember(managing) { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var changing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun change(failure: String, action: suspend () -> String?) {
        if (changing) return
        changing = true
        error = null
        scope.launch {
            try {
                error = action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = failure
            } finally {
                changing = false
            }
        }
    }

    fun open(server: ServerEntry, account: AccountEntry?, signInAgain: Boolean = false) {
        change("Couldn't switch accounts. Try again.") { app.changeAccount(server, account, signInAgain) }
    }

    val saved = accounts.find { it.localAccountId == details }
    val savedServer = entries.find { it.id == saved?.serverId }
    if (saved != null && savedServer != null) {
        fun close() { details = null; error = null }
        val profiles = saved.cachedProfiles
        LaunchedEffect(saved) { app.trace("account-details:profiles=${profiles.size}") }
        TvOptionList(saved.username?.takeIf { it.isNotBlank() } ?: "Saved account", listOf(
            TvOption("Sign in again") { open(savedServer, saved, signInAgain = true) },
            TvOption("Sign out…") { app.navigate(AppRoute.Forget(savedServer, saved)) },
            TvOption("Back", ::close),
        ), ::close, if (saved.needsSignIn) "Sign in to use this account." else "{Select} Select     {Back} Back",
            error, changing, "Opening sign-in…") {
            val summary = buildList {
                add(savedServer.displayName)
                if (profiles.isNotEmpty()) {
                    val count = if (profiles.size == 1) "1 profile" else "${profiles.size} profiles"
                    add("$count: ${profiles.joinToString { it.name }}")
                }
            }
            Text(summary.joinToString("\n"), color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                maxLines = 6, overflow = TextOverflow.Ellipsis)
        }
        return
    }

    val group = groups.firstOrNull { it.server.id == managing }
    if (group != null) {
        val server = group.server
        fun close() { managing = null; error = null }
        val options = buildList {
            add(TvOption("Rename on this device") { renaming = true })
            for ((account, current) in group.accounts) {
                val status = if (current) "    ·    Current" else ""
                add(TvOption("Manage ${account.username ?: "saved account"}$status") { details = account.localAccountId })
            }
            add(TvOption("Remove server…") { app.navigate(AppRoute.Forget(server, null)) })
            add(TvOption("Back", ::close))
        }
        TvOptionList(server.displayName, options, ::close, server.url, error, changing, focus = serverFocus)
        if (renaming) {
            TvTextEntry("Server nickname", "Leave blank to use the server's own name.",
                initial = server.userOverrideName.orEmpty(), onCancel = { renaming = false }, onSubmit = { name ->
                    renaming = false
                    change("Couldn't save the nickname. Try again.") {
                        registry.rename(server.id, name)
                        app.trace("server-renamed:custom=${name.isNotBlank()}")
                        null
                    }
                })
        }
        return
    }
    LaunchedEffect(groups) {
        val counts = groups.flatMap { it.accounts }.joinToString(",") { it.profileCount.toString() }
        app.trace("accounts:servers=${groups.size}:logins=${accounts.size}:profiles=$counts")
    }
    val headings = mutableMapOf<Int, String>()
    val accountRows = mutableMapOf<Int, String>()
    val actions = buildList {
        for ((server, cards) in groups) {
            val host = server.url.substringAfter("://").trimEnd('/')
            headings[size] = listOf(server.displayName, host).distinct().joinToString("  ·  ")
            for (card in cards) {
                val account = card.account
                accountRows[size] = account.localAccountId
                val name = account.username?.takeIf { it.isNotBlank() } ?: "Saved account"
                val status = if (account.needsSignIn) "Sign in again" else buildList {
                    if (card.isCurrent) add("Current")
                    if (card.profileCount == 1) add("1 profile")
                    if (card.profileCount > 1) add("${card.profileCount} profiles")
                }.joinToString("  ·  ")
                add(TvOption(if (status.isEmpty()) name else "$name    ·    $status") {
                    open(server, account)
                })
            }
            add(TvOption("Add account") { open(server, null) })
            add(TvOption("Manage server") {
                error = null
                managing = server.id
            })
        }
        if (groups.isNotEmpty()) headings[size] = "Other options"
        add(TvOption("Connect to another server") { app.navigate(AppRoute.AddServer) })
        add(TvOption("Exit Sciopticon", onExit))
        if (app.canGoBack) add(TvOption("Back") { app.back() })
    }
    val hint = if (focus.intValue in accountRows) "{Select} Open account     {Options} Account details"
        else "Choose a saved account or add another login."
    TvOptionList("Accounts and servers", actions, { app.back() },
        hint, error, changing, focus = focus, onOptions = { details = accountRows[it] }, heading = headings::get)
}

@Composable
internal fun ForgetScreen(app: SiloAppState, request: AppRoute.Forget) {
    val account = request.account
    val server = request.server
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val accounts by app.serverRegistry.accounts.collectAsState()
    val onlyLogin = account != null && accounts.singleOrNull { it.serverId == server.id }?.localAccountId == account.localAccountId
    val title = if (account == null) "Remove ${server.displayName}?"
        else "Sign out ${account.username ?: "this account"} on ${server.displayName}?"
    val hint = when {
        account == null -> "This forgets the server and all its saved logins on this device."
        onlyLogin -> "Sign out keeps the server address on this device. Removing the server forgets the address too."
        else -> "This removes the saved login from this device. The server and other accounts stay."
    }
    fun confirm(removeServer: Boolean) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                app.forget(request, removeServer)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "Couldn't update saved logins. Check your accounts and try again."
                busy = false
            }
        }
    }
    val options = buildList {
        add(TvOption("Cancel") { app.back() })
        if (account == null) add(TvOption("Remove server") { confirm(true) })
        else add(TvOption("Sign out") { confirm(false) })
        if (onlyLogin) add(TvOption("Sign out and remove server") { confirm(true) })
    }
    TvOptionList(title, options, { app.back() }, "$hint\n${server.url}", error, busy, "Updating saved logins…")
}
