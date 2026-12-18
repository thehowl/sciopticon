package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.ProfileLaunch
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.platform.SCIOPTICON_VERSION
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.model.server.buildAccountGroups
import org.siloserver.silo.model.settings.CardPosterSize
import org.siloserver.silo.model.settings.CardPresentation
import org.siloserver.silo.model.settings.SettingKeys

@Composable
fun SettingsScreen(appState: SiloAppState) {
    val focus = remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf(false) }
    var languages by remember { mutableStateOf(false) }
    var general by remember { mutableStateOf(false) }
    var home by remember { mutableStateOf(false) }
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
    val server = appState.serverRegistry.activeEntry.value
    val actions = listOf(
        TvOption("Switch profile") {
            appState.loadProfiles()
            appState.navigate(AppRoute.Profiles)
        },
        TvOption("Pair a device") { appState.navigate(AppRoute.PairDevice) },
        TvOption("Notifications") { appState.navigate(AppRoute.Notifications) },
        TvOption("Connection speed") { appState.navigate(AppRoute.Connection) },
        TvOption("Experimental") { appState.navigate(AppRoute.Experimental) },
        TvOption("Accounts and servers") { appState.navigate(AppRoute.Accounts) },
        TvOption("Playback and spoilers") { viewing = true },
        TvOption("Languages and subtitles") { languages = true },
        TvOption("Display and startup") { general = true },
        TvOption("Home rows") { home = true },
        TvOption("Sign out") { appState.signOut() },
        TvOption("Back") { appState.back() },
    )
    val hint = listOfNotNull(profile?.name, server?.displayName, server?.url).joinToString("   ·   ") +
        "\nSciopticon $SCIOPTICON_VERSION"
    TvOptionList("Settings", actions, { appState.back() }, hint, focus = focus)
}

@Composable
private fun GeneralOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val focus = remember { mutableIntStateOf(0) }
    val deviceOnly = settings.overridden(SettingKeys.UI_CARD_PRESENTATION)
    val size = settings.cards.posterSize
    var picking by remember { mutableStateOf(false) }
    val startup = app.startup
    var choosingProfile by remember { mutableStateOf(false) }
    var launchError by remember { mutableStateOf<String?>(null) }
    if (choosingProfile) {
        val choices = ProfileLaunch.entries.map { option ->
            TvOption(option.label + if (option == startup.mode) "    ·    Selected" else "") {
                if (startup.choose(option)) {
                    app.trace("profile-launch:${option.name}")
                    choosingProfile = false
                } else launchError = "Couldn't save the startup preference."
            }
        }
        TvOptionList("Profile at startup", choices, { choosingProfile = false },
            "Applies to everyone on this device. Reopening the last profile can skip its PIN. Timers start when you exit Sciopticon.",
            error = launchError, focus = remember { mutableIntStateOf(startup.mode.ordinal) })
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
        add(TvOption("Profile at startup    ·    ${startup.mode.label}") {
            launchError = null
            choosingProfile = true
        })
        if (app.librariesFor(ShellTab.Audio).isNotEmpty()) {
            add(TvOption("Show Audio tab    ·    ${if (settings.showAudio) "On" else "Off"}", settings::toggleAudioTab))
        }
        add(TvOption("Back", onBack))
    }
    TvOptionList("Display and startup", options, onBack,
        "Choose how to browse and which profile opens on this device.", error = settings.error, busy = settings.busy, focus = focus)
}

@Composable
internal fun AccountsScreen(app: SiloAppState, onExit: () -> Unit) {
    val registry = app.serverRegistry
    val entries by registry.entries.collectAsState()
    val accounts by registry.accounts.collectAsState()
    val activeServer by registry.activeServerId.collectAsState()
    val activeAccount by registry.activeAccountId.collectAsState()
    val groups = buildAccountGroups(entries, accounts, activeServer, activeAccount)
    val scope = rememberCoroutineScope()
    var changing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun open(server: ServerEntry, account: AccountEntry?) {
        if (changing) return
        changing = true
        error = null
        scope.launch {
            try {
                error = app.changeAccount(server, account)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "Couldn't switch accounts. Try again."
            } finally {
                changing = false
            }
        }
    }

    val actions = buildList {
        for ((server, cards) in groups) {
            for ((account, current) in cards) {
                val status = when {
                    account.needsSignIn -> "    ·    Sign in again"
                    current -> "    ·    Current"
                    else -> ""
                }
                val name = account.username ?: "Saved account"
                add(TvOption("$name    ·    ${server.displayName}$status") { open(server, account) })
            }
            add(TvOption("Add account    ·    ${server.displayName}") { open(server, null) })
        }
        add(TvOption("Connect to another server") { app.navigate(AppRoute.ServerSetup) })
        add(TvOption("Exit Sciopticon", onExit))
        add(TvOption("Back") { app.back() })
    }
    TvOptionList("Accounts and servers", actions, { app.back() },
        "Choose a saved account to open its profile picker.", error, changing)
}
