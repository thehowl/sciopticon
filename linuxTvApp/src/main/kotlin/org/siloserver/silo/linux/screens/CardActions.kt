package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.MediaItemUserState
import org.siloserver.silo.model.catalog.NotInterested
import org.siloserver.silo.model.catalog.isEpisodeItemType
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.MembershipActions
import org.siloserver.silo.repository.port.MembershipPort.Disposition
import org.siloserver.silo.repository.port.MembershipPort.Kind
import org.siloserver.silo.repository.withMembership
import org.siloserver.silo.viewmodel.HomeDismissal

/** The card and the server capability must both belong to the profile that opened the menu. */
@Composable
internal fun recommendationOption(
    app: SiloAppState, id: String, type: String, marked: Boolean?, onChanged: () -> Unit,
): TvOption? {
    if (marked == null || !NotInterested.canMark(type) || id.isBlank()) return null
    val controller = app.notInterested
    val owner = remember(controller, id) { controller.generation.value }
    val generation by controller.generation.collectAsState()
    if (owner != generation) return null
    LaunchedEffect(controller, owner) { controller.checkAvailability(owner) }
    val available by controller.availableGeneration.collectAsState()
    if (available != owner) return null

    val scope = rememberCoroutineScope()
    val actions by controller.actions.collectAsState()
    val key = MembershipActions.Key(id, Kind.NOT_INTERESTED)
    val pending = actions[key]?.takeIf { !it.confirmed && it.intent.present != marked }
    val busy = pending?.busy == true
    val label = when {
        busy -> "Saving…"
        pending?.completion?.disposition == Disposition.PAUSED -> "Recommendations unchanged · Retry"
        pending != null -> "Couldn't update recommendations · Check again"
        marked -> LocalStrings.current["cardMenu_showInRecommendations"]
        else -> LocalStrings.current["cardMenu_notInterested"]
    }
    LaunchedEffect(id, marked) { app.trace("recommendation-option:marked=$marked") }
    return TvOption(label) {
        if (!busy) scope.launch {
            controller.set(owner, id, !marked)
            val action = controller.actions.value[key]
            if (controller.generation.value != owner) return@launch
            if (action?.confirmed == true && action.intent.present == !marked) {
                app.trace("recommendation-marked:${!marked}")
                onChanged()
            }
        }
    }
}

internal class CardDismissal(val target: HomeDismissal, val perform: suspend () -> Boolean)

private enum class CardChange { Watched, Unwatched, Dismiss }

@Composable
internal fun CardActions(
    app: SiloAppState,
    id: String,
    type: String,
    title: String,
    userState: MediaItemUserState?,
    close: () -> Unit,
    dismiss: CardDismissal? = null,
    changed: (MediaItemUserState) -> Unit,
) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val media = app.mediaActions
    val memberships = media.memberships
    val owner = remember(id) { memberships.generation.value }
    var currentState by remember(id, userState) { mutableStateOf(userState ?: MediaItemUserState()) }
    val state = currentState
    val focus = remember(id) { mutableIntStateOf(0) }
    var collections by remember(id) { mutableStateOf(false) }
    var confirm by remember(id, dismiss?.target?.surface, dismiss?.target?.anchor) { mutableStateOf<CardChange?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Silo may remove a completed movie asynchronously, depending on the profile.
    LaunchedEffect(id, userState) {
        if (type == "movie" && state.played && state.inWatchlist) {
            val current = memberships.read(id, Kind.WATCHLIST)
            if (current is ApiResult.Success && memberships.generation.value == owner) {
                currentState = state.copy(inWatchlist = current.data)
            }
        }
    }
    fun save(next: MediaItemUserState?, send: suspend () -> Boolean) {
        if (busy || memberships.generation.value != owner) return
        busy = true
        scope.launch {
            val ok = send()
            if (memberships.generation.value != owner) return@launch
            busy = false
            if (ok) {
                if (next != null) changed(next)
                close()
            } else error = "Couldn't confirm the change. Try again."
        }
    }
    fun toggle(kind: Kind, present: Boolean) {
        save(state.withMembership(kind, present)) {
            val intent = memberships.begin(id, kind, present)
            memberships.perform(intent)
            memberships.confirmed(intent)
        }
    }
    val interest = recommendationOption(app, id, type, state.notInterested) {
        changed(state.copy(notInterested = state.notInterested != true))
        close()
    }
    fun label(change: CardChange) = when (change) {
        CardChange.Watched -> strings["detail_more_markWatched"]
        CardChange.Unwatched -> strings["detail_more_markUnwatched"]
        CardChange.Dismiss -> if (dismiss?.target?.surface == "next_up") dismiss.target.menuLabel
            else strings["cardMenu_removeContinueWatching"]
    }
    val actions = buildList {
        add(TvOption(strings[if (state.inWatchlist) "detail_watchlistRemove" else "cardMenu_addWatchlist"]) {
            toggle(Kind.WATCHLIST, !state.inWatchlist)
        })
        add(TvOption(strings[if (state.isFavorite) "detail_more_removeFavorite" else "detail_more_addFavorite"]) {
            toggle(Kind.FAVORITE, !state.isFavorite)
        })
        val change = if (state.played) CardChange.Unwatched else CardChange.Watched
        add(TvOption(label(change)) { confirm = change })
        if (dismiss != null) add(TvOption(label(CardChange.Dismiss)) { confirm = CardChange.Dismiss })
        interest?.let { add(it) }
        if (type == "movie" || type == "series") add(TvOption("My collections") { collections = true })
        add(TvOption(strings["common_back"], close))
    }
    LaunchedEffect(id) { app.trace("card-actions:$type") }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        val pending = confirm
        if (collections) {
            TitleCollections(app, id, title, onChanged = close) { collections = false }
        } else if (pending == null) {
            TvOptionList(title, actions, close, error = error, busy = busy, focus = focus)
        } else {
            val cancel = { confirm = null; error = null }
            val option = TvOption(label(pending)) {
                if (pending == CardChange.Dismiss) {
                    if (dismiss != null) save(null, dismiss.perform)
                } else {
                    val played = pending == CardChange.Watched
                    save(state.withPlayed(played)) {
                        val intent = media.beginWatched(id, played)
                        media.performPersonalWrite(intent) is ApiResult.Success && media.isCurrent(intent)
                    }
                }
            }
            val prompt = if (pending == CardChange.Dismiss && (isEpisodeItemType(type) || type == "series")) {
                "Remove this show from Continue Watching and Next Up until you watch it again?"
            } else "${option.label} for this profile?"
            TvOptionList(title, listOf(TvOption(strings["common_cancel"], cancel), option), cancel, prompt, error, busy)
        }
    }
}
