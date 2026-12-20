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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import java.awt.Window
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.parentPoster
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.watchtogether.GuestControlPolicy
import org.siloserver.silo.model.watchtogether.MemberRole
import org.siloserver.silo.model.watchtogether.RoomMember
import org.siloserver.silo.model.watchtogether.RoomPhase
import org.siloserver.silo.model.watchtogether.RoomPlaybackState
import org.siloserver.silo.model.watchtogether.RoomSelectionMode
import org.siloserver.silo.model.watchtogether.RoomSnapshot
import org.siloserver.silo.model.watchtogether.WsPartyAction
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.repository.WatchPartyEndReason
import org.siloserver.silo.util.parseRfc3339ToEpochMillis
import org.siloserver.silo.viewmodel.WatchPartyConnectionStatus
import org.siloserver.silo.viewmodel.WatchPartyItem
import org.siloserver.silo.viewmodel.WatchPartySpoilers
import org.siloserver.silo.watchtogether.RoomPlaybackBinding
import org.siloserver.silo.watchtogether.WatchPartyAvailability
import org.siloserver.silo.watchtogether.WatchPartyEligibility
import org.siloserver.silo.watchtogether.WatchPartyInvite
import org.siloserver.silo.watchtogether.WatchPartyPlaybackContext
import org.siloserver.silo.watchtogether.canRemoveSuggestion
import org.siloserver.silo.watchtogether.parseWatchPartyInvite
import org.siloserver.silo.watchtogether.playbackContext
import org.siloserver.silo.watchtogether.roomVoteWinner
import org.siloserver.silo.watchtogether.watchPartyCanStart
import org.siloserver.silo.watchtogether.watchPartyEligibility
import org.siloserver.silo.watchtogether.watchPartyInviteUrl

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
            add(TvOption("Join with code or link") { joining = true })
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
        state.ended?.reason == WatchPartyEndReason.Replaced -> "This profile joined the party on another device."
        state.ended?.reason == WatchPartyEndReason.ConnectionLost -> "Lost the connection to the previous party."
        state.ended != null -> "The previous party ended."
        !access.features.stagedSelection -> "Join a party with a code or invitation link."
        else -> "Join with a code, or start a party and choose what to watch together."
    }
    TvOptionList("Watch Party", options, { app.back() }, hint, state.error?.toDisplayString(), busy = state.busy != null)
    if (joining) TvTextEntry("Enter the party code or invitation link", onSubmit = {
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
    var dialog by remember { mutableStateOf<PartyDialog?>(null) }
    LaunchedEffect(vm) { vm.messages.collect { message = it.toDisplayString() } }
    LaunchedEffect(state.pending) { if (state.pending != null) message = null }
    val room = state.room?.takeIf { it.roomId == id } ?: return
    val can = state.eligibility
    val features = state.features
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember(room.selectionMode, room.selfRole, state.connection is WatchPartyConnectionStatus.Connected) { mutableStateOf(false) }
    var selected by remember { mutableStateOf(item) }
    val context = room.playbackContext()
    LaunchedEffect(room.phase, room.selectedContentId, state.connection) {
        app.trace("party-room:${room.phase}:staged=${room.selectedContentId != null}:connected=${state.connection is WatchPartyConnectionStatus.Connected}")
    }
    if (context != null) {
        LaunchedEffect(Unit) { picker = false; dialog = null; focus.intValue = 0 }
        key(context.selectionRevision, context.fileId) {
            val route = remember {
                AppRoute.Player(context.contentId, context.libraryId, context.fileId, context.positionSeconds, party = context)
            }
            PlayerScreen(app, route, window)
        }
        return
    }
    val page = dialog
    if (page != null) {
        PartyDialogScreen(app, room, page, can) { dialog = null }
        return
    }
    val connected = state.connection is WatchPartyConnectionStatus.Connected
    LaunchedEffect(room.selectionRevision, room.confirmedLobby, can.canStage, connected) {
        if (can.canStage && connected && app.parties.rooms.takeCountdownPicker(room)) picker = true
    }
    if (picker && (can.canStage || can.canSuggest) && connected) {
        PartyPicker(app, vm, room, can.canStage, back = { picker = false }) { pick ->
            picker = false
            focus.intValue = 0
            if (can.canStage) {
                selected = pick
                vm.stage(pick)
            } else vm.suggest(pick)
        }
        return
    }
    val options = buildList {
        if (watchPartyCanStart(room, features, state.suggestions)) {
            if (room.selectionMode == RoomSelectionMode.Vote) {
                roomVoteWinner(state.suggestions)?.let { winner ->
                    add(TvOption("Play winner    ·    ${winner.title}") { vm.promote(winner) })
                }
            } else {
                val resume = room.resumePositionSeconds ?: 0.0
                if (resume > 0) add(TvOption("Resume    ·    ${formatPlayerTime((resume * 1000).toLong())}", vm::resumePlayback))
                add(TvOption(if (resume > 0) "Start over" else "Start playback", vm::start))
            }
        }
        if (can.canLobbyReady) {
            val ready = room.selfMember?.lobbyReady == true
            add(TvOption(if (ready) "Not ready" else "Ready") { vm.setLobbyReady(!ready) })
        }
        if (item != null && can.canStage && item.contentId != room.selectedContentId) add(TvOption("Choose ${item.title}") {
            selected = item
            vm.stage(item)
        })
        if (item != null && can.canSuggest && !can.canStage) add(TvOption("Suggest ${item.title}") { vm.suggest(item) })
        if (connected && (can.canStage || can.canSuggest)) {
            add(TvOption(if (can.canStage) "Choose a title" else "Suggest a title") { picker = true })
        }
        if (state.suggestionRetry != null) add(TvOption("Retry suggestion", vm::retrySuggestion))
        state.suggestions.forEach { suggestion ->
            if (can.canVote) add(TvOption((if (suggestion.votedByMe) "Undo vote" else "Vote") +
                "    ${suggestion.title}    ·    ${suggestion.voteCount}") { vm.vote(suggestion) })
            if (can.canPromote) add(TvOption("Play ${suggestion.title}") { vm.promote(suggestion) })
            if (can.canQueue && suggestion.contentId != room.selectedContentId) {
                add(TvOption("Choose ${suggestion.title}") { vm.queue(suggestion) })
            }
            if (canRemoveSuggestion(room, suggestion)) add(TvOption("Remove ${suggestion.title}") { vm.remove(suggestion) })
        }
        if (can.canSwitchMode) {
            val vote = room.selectionMode == RoomSelectionMode.Vote
            add(TvOption(if (vote) "Switch to host picks" else "Switch to voting") {
                vm.setMode(if (vote) RoomSelectionMode.HostPick else RoomSelectionMode.Vote)
            })
        }
        if (can.canSetPolicy) addPolicies(room, features?.partyUpgrades == true, vm::setGuestPolicy, vm::setAutoAdvance)
        add(TvOption("Browse for a title") { app.goToShell() })
        addPartyActions(app, can) { dialog = it }
    }
    // A joining guest has no local selection. Load the room's title for this profile.
    val selection = room.selectedContentId
    var detail by remember(selection, room.selectedLibraryId) { mutableStateOf<ItemDetail?>(null) }
    LaunchedEffect(selection, room.selectedLibraryId) {
        if (!selection.isNullOrBlank()) {
            detail = app.catalogRepository.getItemDetail(selection, room.selectedLibraryId).getOrNull()
            app.trace("party-preview:${detail?.type ?: "unavailable"}")
        }
    }
    val staged = detail?.let { title ->
        val version = title.versions.firstOrNull { it.fileId == room.selectedFileId } ?: title.versions.singleOrNull()
        val code = title.seasonNumber?.let { season ->
            title.episodeNumber?.let { EpisodeLabel.englishText(season, it, title.episodeLabels, title.airDate) }
        }
        listOfNotNull(title.seriesTitle, code, title.title, version?.resolution).joinToString(" · ")
    } ?: selected?.takeIf { it.contentId == selection }?.title
        ?: state.suggestions.firstOrNull { it.contentId == selection }?.title
    val spoilers = LocalSpoilers.current
    val poster = detail?.let { title ->
        title.posterUrl?.takeUnless { WatchPartySpoilers.of(title).hidesPoster(spoilers) }
            .artworkRef(title.posterThumbhash) ?: title.parentPoster()
    }
    val members = room.members.filter { it.connected }.joinToString(", ") { it.displayName }
    val hint = when {
        state.connection is WatchPartyConnectionStatus.Reconnecting -> "Connecting to party…"
        else -> listOfNotNull(staged, "${room.memberCount} in party    ·    $members", room.hostAway(),
            if (features?.lobbyReady == true && state.readiness.guests > 0) {
                "${state.readiness.ready} of ${state.readiness.guests} guests ready"
            } else null).joinToString("\n")
    }
    TvOptionList("Watch Party\n${room.displayCode()}", options, { app.back() }, hint, message,
        busy = state.pending != null, focus = focus, preview = { PartyPoster(poster) })
}

private fun RoomSnapshot.displayCode() = code.chunked(4).joinToString(" ")

private fun RoomSnapshot.hostAway(): String? = if (selfRole == MemberRole.Guest && !hostConnected)
    "Host disconnected. The party ends in two minutes unless they return." else null

private fun List<RoomMember>.names(): String {
    val names = take(3).map { it.displayName.trim().ifBlank { "a guest" } }
    return if (size <= 3) names.joinToString() else "${names[0]}, ${names[1]} and ${size - 2} others"
}

@Composable
internal fun partyStatus(app: SiloAppState, binding: RoomPlaybackBinding): String? {
    val rooms = app.parties.rooms
    val connection by rooms.connectionState.collectAsState()
    val snapshot by rooms.roomSnapshot.collectAsState()
    val catchingUp by binding.catchingUp.collectAsState()
    var reconnecting by remember(connection.writable) { mutableStateOf(false) }
    LaunchedEffect(connection.writable) {
        if (!connection.writable) {
            delay(2_000)
            reconnecting = true
        }
    }
    val room = snapshot ?: return null
    var activity by remember(room.roomId, room.selectionRevision) { mutableStateOf<String?>(null) }
    LaunchedEffect(room.roomId, room.selectionRevision) {
        rooms.activity.collectLatest { event ->
            activity = null
            val actor = event.actorName
            activity = when (event.action) {
                "joined" -> "$actor joined the party"
                "left" -> "$actor left the party"
                "play" -> "$actor resumed playback"
                "pause" -> "$actor paused"
                "skip_intro" -> "$actor skipped the intro"
                "skip_recap" -> "$actor skipped the recap"
                "seek" -> {
                    val position = event.positionSeconds ?: return@collectLatest
                    delay(220)
                    "$actor jumped to ${formatPlayerTime((position * 1000).toLong())}"
                }
                else -> return@collectLatest
            }
            delay(2_500)
            activity = null
        }
    }
    val waiting = room.playbackState == RoomPlaybackState.Waiting
    val syncing = if (waiting) room.members.filter { it.isSyncing && !it.isSelf } else emptyList()
    // Keep the last waiting list for this selection. Only mention members
    // who are still here and unready when the room starts playing again.
    var pending by remember(room.roomId, room.selectionRevision) { mutableStateOf(emptyList<RoomMember>()) }
    var continuing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(room.roomId, room.selectionRevision, room.playbackState, syncing) {
        continuing = null
        val previous = pending
        pending = syncing
        if (room.playbackState != RoomPlaybackState.Playing || previous.isEmpty()) return@LaunchedEffect
        val late = room.members.filter { member ->
            !member.isSelf && !member.isReady && previous.any {
                if (it.userId.isBlank() && member.userId.isBlank()) it.displayName == member.displayName
                else it.userId == member.userId && it.profileId == member.profileId
            }
        }
        if (late.isNotEmpty()) {
            continuing = "Continuing without ${late.names()}…"
            delay(4_000)
            continuing = null
        }
    }
    return when {
        reconnecting -> "Reconnecting to Watch Party…"
        !connection.writable -> null
        catchingUp && room.selfIgnoreWait -> "The party kept playing. Catching up…"
        catchingUp -> "Catching up with the party…"
        waiting -> if (syncing.isEmpty()) "Syncing playback…" else "Waiting for ${syncing.names()}…"
        else -> room.hostAway() ?: continuing ?: activity
    }
}

private fun MutableList<TvOption>.addPolicies(
    room: RoomSnapshot, upgrades: Boolean, controls: (GuestControlPolicy) -> Unit, advance: (Boolean) -> Unit,
) {
    val guests = room.guestControlPolicy == GuestControlPolicy.GuestPlayPause
    val policy = when {
        !guests -> "Host only"
        upgrades && room.guestsCanSeek -> "Everyone"
        else -> "Guests can play and pause"
    }
    add(TvOption("Playback controls    ·    $policy") {
        controls(if (guests) GuestControlPolicy.HostOnly else GuestControlPolicy.GuestPlayPause)
    })
    if (upgrades && room.selectionMode == RoomSelectionMode.HostPick) {
        add(TvOption("Play next automatically    ·    ${if (room.autoAdvance) "On" else "Off"}") {
            advance(!room.autoAdvance)
        })
    }
}

private enum class PartyDialog { Invite, Leave, End }

private fun MutableList<TvOption>.addPartyActions(
    app: SiloAppState, can: WatchPartyEligibility, open: (PartyDialog) -> Unit,
) {
    add(TvOption("Invite friends") { open(PartyDialog.Invite) })
    add(TvOption(if (can.isHost) "Leave party…" else "Leave party") {
        if (can.isHost) open(PartyDialog.Leave) else {
            app.parties.session.depart()
            app.back()
        }
    })
    if (can.canEnd) add(TvOption("End party…") { open(PartyDialog.End) })
}

@Composable
private fun PartyDialogScreen(
    app: SiloAppState, room: RoomSnapshot, page: PartyDialog, can: WatchPartyEligibility, close: () -> Unit,
) {
    if (page == PartyDialog.Invite) {
        val server = app.serverRegistry.activeEntry.value?.url
        val url = remember(can.isHost, server, room.invitePath) {
            if (can.isHost && server != null) watchPartyInviteUrl(server, room.invitePath)
                ?.takeIf { parseWatchPartyInvite(it) is WatchPartyInvite.Link } else null
        }
        LaunchedEffect(url) { app.trace("party-invite:qr=${url != null}") }
        val instructions = if (url == null) "Enter this code in Watch Party on the same server."
            else "Scan to join, or enter this code in Watch Party on the same server."
        TvOptionList("Invite friends\n${room.displayCode()}", listOf(TvOption("Done", close)), close, instructions,
            preview = { if (url != null) UrlQr(url) })
        return
    }
    val end = page == PartyDialog.End
    if (!can.isHost || (end && !can.canEnd)) {
        LaunchedEffect(Unit) { close() }
        return
    }
    LaunchedEffect(page) { app.trace("party-confirm:$page") }
    val title = if (end) "End the party for everyone?" else "Leave the party?"
    val hint = if (end) "Everyone will leave the room." else "The party ends in two minutes unless you rejoin."
    TvOptionList(title, listOf(
        TvOption("Cancel", close),
        TvOption(if (end) "End party" else "Leave party") {
            app.parties.session.depart(closeRoom = end)
            app.back()
        },
    ), close, hint)
}

@Composable
internal fun SoloPlaybackPrompt(app: SiloAppState, play: () -> Unit) {
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.trace("party-solo:confirm") }
    TvOptionList("Leave Watch Party?", listOf(
        TvOption("Cancel") { app.back() },
        TvOption("Leave and play") {
            leaving = true
            scope.launch {
                app.parties.session.depart().join()
                app.trace("party-solo:left")
                play()
            }
        },
    ), { app.back() }, "To play this on your own, leave the party on this device.",
        busy = leaving, busyLabel = "Leaving party…")
}

/** The room has prepared the next episode paused. Only a room command starts it. */
@Composable
internal fun partyCountdown(app: SiloAppState, context: WatchPartyPlaybackContext, playing: Boolean): RoomSnapshot? {
    val snapshot by app.parties.rooms.roomSnapshot.collectAsState()
    val room = snapshot?.takeIf {
        it.roomId == context.roomId && it.selectionRevision == context.selectionRevision &&
            it.selectedContentId == context.contentId && it.phase == RoomPhase.Playing
    } ?: return null
    val preparing = room.upNext != null
    // Keep the frame covered between the server's decision and scheduled play.
    var waiting by remember { mutableStateOf(preparing) }
    LaunchedEffect(preparing, playing, room.playbackState) {
        if (preparing) waiting = true
        else if (waiting) {
            if (!playing && room.playbackState != RoomPlaybackState.Paused) delay(2_500)
            waiting = false
        }
    }
    return room.takeIf { preparing || waiting }
}

private enum class Advance { PlayNow, Cancel, ChangeTitle }

@Composable
internal fun PartyCountdown(app: SiloAppState, room: RoomSnapshot, title: String?, openMenu: () -> Unit) {
    val rooms = app.parties.rooms
    val transition = room.upNext
    val clock by rooms.clock.collectAsState()
    val connection by rooms.connectionState.collectAsState()
    val deadline = remember(transition?.startsAt) { transition?.let { parseRfc3339ToEpochMillis(it.startsAt) } }
    var seconds by remember(deadline, clock.offsetMs) { mutableStateOf<Long?>(null) }
    LaunchedEffect(deadline, clock.offsetMs) {
        val offset = clock.offsetMs ?: return@LaunchedEffect
        if (deadline == null) return@LaunchedEffect
        while (true) {
            val left = (deadline - System.currentTimeMillis() - offset).coerceAtLeast(0)
            seconds = (left + 999) / 1000
            if (left == 0L) break
            delay(150)
        }
    }

    val host = room.selfCanManageRoom && transition != null
    val scope = rememberCoroutineScope()
    var sending by remember(transition?.transitionId) { mutableStateOf(false) }
    var error by remember(transition?.transitionId) { mutableStateOf<String?>(null) }
    fun submit(choice: Advance) {
        if (transition == null || !host || sending || !connection.writable) return
        sending = true
        error = null
        scope.launch {
            try {
                val frame = WsPartyAction("advance_action", transitionId = transition.transitionId,
                    action = if (choice == Advance.PlayNow) "play_now" else "cancel")
                val sent = rooms.partyAction(room, frame, changeTitle = choice == Advance.ChangeTitle)
                app.trace("party-advance:$choice:sent=$sent")
                // A socket write only queues the request. Wait for the room to confirm it.
                val confirmed = sent && withTimeoutOrNull(2_500) {
                    rooms.roomSnapshot.first { latest ->
                        val next = latest?.upNext
                        next?.transitionId != transition.transitionId ||
                            (choice == Advance.PlayNow && next.startsAt != transition.startsAt)
                    }
                    true
                } == true
                if (!confirmed) error = "Couldn’t confirm the change. Try again."
            } finally {
                sending = false
            }
        }
    }
    val canSubmit = host && connection.writable
    val choices = if (canSubmit) listOf(
        TvOption("Play now") { submit(Advance.PlayNow) },
        TvOption("Cancel") { submit(Advance.Cancel) },
        TvOption("Change title") { submit(Advance.ChangeTitle) },
    ) else listOf(TvOption("Watch Party options", openMenu))
    val status = when {
        !connection.writable -> "Reconnecting to Watch Party…"
        transition == null -> "Starting…"
        (seconds ?: 0L) > 0 -> "Playing in ${seconds}s"
        else -> "Preparing the next episode…"
    }
    val ready = transition?.takeIf { it.participantCount > 0 }?.let { "${it.readyCount} of ${it.participantCount} ready" }
    LaunchedEffect(transition?.transitionId, host) {
        app.trace("watch-party-next:pending=${transition != null}:host=$host")
    }
    val hint = listOfNotNull("Up next for everyone".takeIf { title != null }, status, ready,
        "{Back} Cancel".takeIf { canSubmit }).joinToString("\n")
    TvOptionList(title ?: "Up next for everyone", choices, {
        if (canSubmit) submit(Advance.Cancel) else openMenu()
    }, hint, error, busy = sending, busyLabel = "Waiting for the party…")
}

@Composable
internal fun PartyControls(app: SiloAppState, ended: Boolean, dismiss: () -> Unit) {
    val parties = app.parties
    val room by parties.rooms.roomSnapshot.collectAsState()
    val pending by parties.rooms.pendingAction.collectAsState()
    val features = (parties.access as? WatchPartyAvailability.Available)?.features
    val current = room ?: return
    // Keep the rows in place during a write. The menu blocks input until the server answers.
    val can = watchPartyEligibility(current, features, false, false)
    var error by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<PartyDialog?>(null) }
    val focus = remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    fun submit(operation: suspend () -> ApiResult<*>) {
        error = null
        scope.launch {
            val result = operation()
            if (result !is ApiResult.Success) error = result.displayError("Couldn't update the party.")
        }
    }
    LaunchedEffect(current.guestControlPolicy, current.autoAdvance) {
        app.trace("party-controls:guests=${current.guestControlPolicy}:auto=${current.autoAdvance}")
    }
    val actions = buildList {
        if (!ended) add(TvOption("Return to player", dismiss))
        if (can.canStop) add(TvOption("Stop playback for everyone") {
            submit { parties.rooms.stopPlayback() }
        })
        if (can.canSetPolicy) addPolicies(current, features?.partyUpgrades == true,
            { policy -> submit { parties.rooms.setPlaybackControls(current, policy) } },
            { enabled -> submit { parties.rooms.setAutoAdvance(current, enabled) } })
        addPartyActions(app, can) { dialog = it }
    }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        val page = dialog
        if (page != null) {
            PartyDialogScreen(app, current, page, can) { dialog = null }
        } else {
            val members = current.members.filter { it.connected }.joinToString(", ") { it.displayName }
            TvOptionList(if (ended) "Playback ended" else "Watch Party", actions, { if (!ended) dismiss() },
                "Code    ${current.displayCode()}\n${current.memberCount} in party    ·    $members", error,
                busy = pending != null, focus = focus)
        }
    }
}
