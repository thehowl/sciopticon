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
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.platform.SCIOPTICON_VERSION
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.model.server.buildAccountGroups

@Composable
fun SettingsScreen(appState: SiloAppState) {
    val focus = remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf(false) }
    var languages by remember { mutableStateOf(false) }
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
        TvOption("Sign out") { appState.signOut() },
        TvOption("Back") { appState.back() },
    )
    val hint = listOfNotNull(profile?.name, server?.displayName, server?.url).joinToString("   ·   ") +
        "\nSciopticon $SCIOPTICON_VERSION"
    TvOptionList("Settings", actions, { appState.back() }, hint, focus = focus)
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
