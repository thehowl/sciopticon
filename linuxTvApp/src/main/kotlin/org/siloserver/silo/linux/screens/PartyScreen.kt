package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import java.awt.Window
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.watchtogether.GuestControlPolicy
import org.siloserver.silo.model.watchtogether.RoomSelectionMode
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.viewmodel.WatchPartyConnectionStatus
import org.siloserver.silo.viewmodel.WatchPartyItem
import org.siloserver.silo.watchtogether.WatchPartyAvailability
import org.siloserver.silo.watchtogether.canRemoveSuggestion
import org.siloserver.silo.watchtogether.playbackContext
import org.siloserver.silo.watchtogether.watchPartyCanStart
import org.siloserver.silo.watchtogether.watchPartyEligibility

@Composable
internal fun ExperimentalScreen(app: SiloAppState) {
    val parties = app.parties
    val status = when {
        !parties.enabled -> "Off"
        parties.available -> "Available"
        parties.access is WatchPartyAvailability.Unsupported -> "Server update required"
        parties.access is WatchPartyAvailability.ProbeFailed -> "Couldn't check this server"
        parties.access is WatchPartyAvailability.NotAllowed -> "Not allowed for this account"
        else -> "Checking server…"
    }
    LaunchedEffect(status) { app.trace("watch-party:$status") }
    val actions = buildList {
        add(TvOption("Watch Party    ${if (parties.enabled) "On" else "Off"}", parties::toggle))
        if (parties.available) add(TvOption("Open Watch Party") { app.navigate(AppRoute.Party()) })
        if (parties.enabled) add(TvOption("Check server again", parties::refresh))
    }
    TvOptionList("Experimental", actions, { app.back() }, "Watch Party    ·    $status")
}

@Composable
internal fun PartyScreen(app: SiloAppState, item: WatchPartyItem?, window: Window?) {
    val party = app.parties
    if (!party.available) {
        LaunchedEffect(Unit) { app.back() }
        return
    }
    val hub = remember { party.hub() }
    DisposableEffect(hub) { onDispose { hub.viewModelScope.cancel() } }
    val state by hub.uiState.collectAsState()
    var joining by remember { mutableStateOf(false) }
    val room = state.current
    if (room != null) {
        key(room.roomId) { PartyLobby(app, room.roomId, item, window) }
        return
    }
    val access = state.availability as? WatchPartyAvailability.Available
    LaunchedEffect(access, item) { if (access != null) app.trace("party-hub:with-item=${item != null}") }
    val options = buildList {
        if (access != null) {
            if (item != null && access.features.stagedSelection) {
                add(TvOption("Host with ${item.title}") { hub.hostWithItem(item) })
            }
            add(TvOption("Join with code") { joining = true })
            if (state.recent != null) add(TvOption("Rejoin recent party", hub::rejoinRecent))
            if (access.features.stagedSelection) {
                add(TvOption("Host a party") { hub.host() })
                add(TvOption("Host a vote") { hub.host(RoomSelectionMode.Vote) })
            }
        }
        if (state.createRetryable) add(TvOption("Retry creating party", hub::retryCreate))
        add(TvOption("Refresh") { hub.refresh(force = true) })
    }
    val hint = when {
        state.busy != null -> "Connecting…"
        state.checking || state.availability == null -> "Checking server…"
        access == null -> "Watch Party is unavailable on this server."
        state.ended != null -> "The previous party ended."
        else -> "Open any movie or episode to propose a title."
    }
    TvOptionList("Watch Party", options, { app.back() }, hint, state.error?.toDisplayString(), busy = state.busy != null)
    if (joining) TvTextEntry("Enter the party code", onSubmit = {
        joining = false
        hub.join(it)
    }, onCancel = { joining = false })
}

@Composable
private fun PartyLobby(app: SiloAppState, id: String, item: WatchPartyItem?, window: Window?) {
    val vm = remember { app.parties.lobby(id) }
    DisposableEffect(vm) { onDispose { vm.viewModelScope.cancel() } }
    val state by vm.state.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(vm) { vm.messages.collect { message = it.toDisplayString() } }
    val room = state.room?.takeIf { it.roomId == id } ?: return
    val can = state.eligibility
    val features = state.features
    val context = room.playbackContext()
    LaunchedEffect(room.phase, room.selectedContentId, state.connection) {
        app.trace("party-room:${room.phase}:staged=${room.selectedContentId != null}:connected=${state.connection is WatchPartyConnectionStatus.Connected}")
    }
    if (context != null) {
        key(context.selectionRevision, context.fileId) {
            val route = remember {
                AppRoute.Player(context.contentId, context.libraryId, context.fileId, context.positionSeconds, party = context)
            }
            PlayerScreen(app, route, window)
        }
        return
    }
    if (confirm) {
        TvOptionList("End the party for everyone?", listOf(
            TvOption("Keep watching") { confirm = false },
            TvOption("End party") { vm.endForEveryone(); app.back() },
        ), { confirm = false })
        return
    }
    val options = buildList {
        if (watchPartyCanStart(room, features, state.suggestions)) add(TvOption("Start playback", vm::start))
        if (can.canLobbyReady) {
            val ready = room.selfMember?.lobbyReady == true
            add(TvOption(if (ready) "Not ready" else "Ready") { vm.setLobbyReady(!ready) })
        }
        if (item != null && can.canStage && item.contentId != room.selectedContentId) add(TvOption("Choose ${item.title}") { vm.stage(item) })
        if (item != null && can.canSuggest && !can.canStage) add(TvOption("Suggest ${item.title}") { vm.suggest(item) })
        if (state.suggestionRetry != null) add(TvOption("Retry suggestion", vm::retrySuggestion))
        state.suggestions.forEach { suggestion ->
            if (can.canVote) add(TvOption((if (suggestion.votedByMe) "Undo vote" else "Vote") +
                "    ${suggestion.title}    ·    ${suggestion.voteCount}") { vm.vote(suggestion) })
            if (can.canPromote) add(TvOption("Play ${suggestion.title}") { vm.promote(suggestion) })
            if (canRemoveSuggestion(room, suggestion)) add(TvOption("Remove ${suggestion.title}") { vm.remove(suggestion) })
        }
        if (can.canSwitchMode) {
            val vote = room.selectionMode == RoomSelectionMode.Vote
            add(TvOption(if (vote) "Switch to host picks" else "Switch to voting") {
                vm.setMode(if (vote) RoomSelectionMode.HostPick else RoomSelectionMode.Vote)
            })
        }
        if (can.canSetPolicy) {
            val guests = room.guestControlPolicy == GuestControlPolicy.GuestPlayPause
            add(TvOption(if (guests) "Only host controls playback" else "Allow guest controls") {
                vm.setGuestPolicy(if (guests) GuestControlPolicy.HostOnly else GuestControlPolicy.GuestPlayPause)
            })
        }
        add(TvOption("Browse for a title") { app.goToShell() })
        add(TvOption("Leave party") { vm.leave(); app.back() })
        if (can.canEnd) add(TvOption("End party…") { confirm = true })
    }
    val staged = item?.takeIf { it.contentId == room.selectedContentId }?.title
    val members = room.members.filter { it.connected }.joinToString(", ") { it.displayName }
    val hint = when {
        state.connection is WatchPartyConnectionStatus.Reconnecting -> "Connecting to party…"
        else -> "${room.memberCount} in party    ·    $members\n" + listOfNotNull(staged,
            if (features?.lobbyReady == true) "${state.readiness.ready} guests ready" else null).joinToString("    ·    ")
    }
    TvOptionList("Watch Party    ·    ${room.code}", options, { app.back() }, hint, message, busy = state.pending != null)
}

@Composable
internal fun PartyControls(app: SiloAppState, ended: Boolean, dismiss: () -> Unit) {
    val parties = app.parties
    val room by parties.rooms.roomSnapshot.collectAsState()
    val pending by parties.rooms.pendingAction.collectAsState()
    val features = (parties.access as? WatchPartyAvailability.Available)?.features
    val can = watchPartyEligibility(room, features, pending != null, false)
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val actions = buildList {
        if (!ended) add(TvOption("Return to player", dismiss))
        if (can.canStop) add(TvOption("Stop playback for everyone") {
            scope.launch {
                val result = parties.rooms.stopPlayback()
                if (result !is ApiResult.Success) error = result.displayError("Couldn't stop playback.")
            }
        })
        add(TvOption("Leave party") { parties.session.depart(); app.back() })
    }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        TvOptionList(if (ended) "Playback ended" else "Watch Party", actions,
            { if (!ended) dismiss() }, "Code    ${room?.code.orEmpty()}", error, busy = pending != null)
    }
}
