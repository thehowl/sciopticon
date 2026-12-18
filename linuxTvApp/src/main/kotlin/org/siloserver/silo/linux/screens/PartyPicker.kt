package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.watchtogether.ItemMemberState
import org.siloserver.silo.model.watchtogether.PickerNextUp
import org.siloserver.silo.model.watchtogether.RoomSnapshot
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.viewmodel.WatchPartyItem
import org.siloserver.silo.viewmodel.WatchPartyLobbyViewModel
import org.siloserver.silo.viewmodel.WatchPartyPickerViewModel
import org.siloserver.silo.viewmodel.WatchPartySpoilers

private enum class Picks(val title: String) {
    Together("Continue together"), Personal("My Continue Watching"), Watchlists("Party watchlists"), Search("Search"),
}

@Composable
internal fun PartyPicker(
    app: SiloAppState, lobby: WatchPartyLobbyViewModel, room: RoomSnapshot, stage: Boolean,
    back: () -> Unit, pick: (WatchPartyItem) -> Unit,
) {
    val vm = remember { app.parties.picker(app.catalogRepository) }
    DisposableEffect(vm) {
        vm.loadRows()
        onDispose { vm.closePicker(); vm.viewModelScope.cancel() }
    }
    val state by vm.state.collectAsState()
    val membership = state.membership ?: return
    key(membership) {
        var personal by remember { mutableStateOf(emptyList<BrowseItem>()) }
        val sections = app.sectionRepository
        LaunchedEffect(Unit) {
            personal = vm.loadHome(membership, sections.captureHomeAuthority(), sections::isHomeAuthorityCurrent, emptyList()) { owner ->
                val home = sections.getHomeSections(owner).getOrNull()
                home?.sections?.firstOrNull { it.sectionType == "continue_watching" || it.sectionType == "in_progress" }
                    ?.items.orEmpty().filter { it.type == "movie" || it.type == "episode" }.map {
                        BrowseItem(it.contentId, it.type, it.title, it.year, seriesTitle = it.seriesTitle, seriesId = it.seriesId,
                            posterUrl = it.posterUrl, seriesPosterUrl = it.seriesPosterUrl, posterIsEpisodeStill = it.posterIsEpisodeStill,
                            seasonNumber = it.seasonNumber, episodeNumber = it.episodeNumber, userState = it.userState,
                            episodeLabels = it.episodeLabels, airDate = it.airDate, positionSeconds = it.positionSeconds)
                    }
            }
        }
        var page by remember { mutableStateOf<Picks?>(null) }
        var candidate by remember { mutableStateOf<BrowseItem?>(null) }
        var editing by remember { mutableStateOf(false) }
        val menu = remember { mutableIntStateOf(0) }
        val index = remember(page) { mutableIntStateOf(0) }
        val shelves = buildMap<Picks, List<BrowseItem>> {
            put(Picks.Together, state.together.map { entry ->
                entry.item.copy(positionSeconds = entry.resumePositionSeconds ?: entry.members.mapNotNull { it.positionSeconds }.maxOrNull())
            })
            put(Picks.Personal, personal.filter { state.personalVisible(it.contentId, it.positionSeconds) })
            put(Picks.Watchlists, state.rows?.watchlistUnion.orEmpty().map { it.item })
            put(Picks.Search, state.results)
        }
        val shelf = page
        val items = shelves[shelf].orEmpty()
        val action = if (stage) "Choose" else "Suggest"
        val current = candidate
        if (current != null) {
            val personalPick = shelf == Picks.Personal
            val hide = if (state.canHide && (personalPick || shelf == Picks.Together)) {
                TvOption("Hide from this list") {
                    vm.hide(membership, current.contentId, personalPick)
                    candidate = null
                }
            } else null
            PartyReview(app, lobby, vm, room, membership, current, stage, hide, { candidate = null }, pick)
        } else {
            val close: () -> Unit = {
                if (shelf == null) back() else {
                    if (shelf == Picks.Search) vm.onQuery("")
                    page = null
                }
            }
            val options = buildList {
                if (shelf == null) {
                    add(TvOption("Search") { editing = true })
                    shelves.forEach { (key, rows) ->
                        if (key != Picks.Search && rows.isNotEmpty()) add(TvOption("${key.title}    ·    ${rows.size}") { page = key })
                    }
                    if (!state.rowsLoading) add(TvOption("Refresh") { vm.loadRows() })
                } else {
                    items.forEach { item ->
                        val label = item.seriesTitle ?: item.title
                        val position = item.positionSeconds?.takeIf { it > 0 }?.let { formatPlayerTime((it * 1000).toLong()) }
                        val details = listOfNotNull(item.caption(), position).joinToString(" · ")
                        add(TvOption(if (details.isBlank()) label else "$label    ·    $details") { candidate = item })
                    }
                    if (shelf == Picks.Search) add(TvOption("Change search") { editing = true })
                }
                if (state.undo != null && state.canHide) add(TvOption("Undo hide") { vm.undoHide(membership) })
                add(TvOption("Back", close))
            }
            val hint = when {
                state.searching -> "Searching…"
                shelf == Picks.Search && state.query.length < 2 -> "Enter at least two characters."
                shelf == Picks.Search && items.isEmpty() -> "No matches for “${state.query}”."
                state.rowsLoading -> "Checking the party’s lists…"
                shelf != null && items.isEmpty() -> "No more titles here."
                else -> "{Select} View     {Back} Back"
            }
            LaunchedEffect(shelf, items.size, state.rowsLoading, state.searching) {
                app.trace("party-picker:${shelf ?: "Lists"}:count=${items.size}:stage=$stage")
            }
            val error = state.error?.toDisplayString()
            TvOptionList(shelf?.title ?: "$action a title", options, close, hint, error, focus = if (shelf == null) menu else index,
                preview = { PartyPoster(items.getOrNull(index.intValue)?.artwork()) })
            if (editing) TvTextEntry("Search movies and series", initial = state.query, onCancel = { editing = false }, onSubmit = {
                editing = false
                if (vm.ownsMembership(membership)) {
                    page = Picks.Search
                    index.intValue = 0
                    vm.onQuery(it.trim())
                }
            })
        }
    }
}

@Composable
private fun PartyReview(
    app: SiloAppState, lobby: WatchPartyLobbyViewModel, vm: WatchPartyPickerViewModel, room: RoomSnapshot,
    membership: Long, current: BrowseItem, stage: Boolean, hide: TvOption?, back: () -> Unit, pick: (WatchPartyItem) -> Unit,
) {
    val action = if (stage) "Choose" else "Suggest"
    var episode by remember(current) { mutableStateOf<PickerNextUp?>(null) }
    var loading by remember(current) { mutableStateOf(current.type == "series") }
    var history by remember(current) { mutableStateOf<ItemMemberState?>(null) }
    LaunchedEffect(current) {
        if (loading) {
            episode = vm.suggestedEpisode(current.contentId)
            loading = false
        }
        val id = episode?.contentId ?: current.contentId
        if (vm.ownsMembership(membership)) history = lobby.memberState(id)
    }
    val next = episode
    val choice = if (next != null) {
        val code = EpisodeLabel.englishText(next.seasonNumber, next.episodeNumber, null, null)
        WatchPartyItem(next.contentId, "episode", next.title.ifBlank { code }, "${current.title} · $code",
            current.posterUrl, spoilers = WatchPartySpoilers(true, false, false))
    } else if (current.type != "series") {
        WatchPartyItem(current.contentId, current.type, current.title, current.seriesTitle ?: current.caption(),
            current.posterUrl, spoilers = WatchPartySpoilers.of(current))
    } else null
    val name = current.seriesTitle ?: current.title
    val hint = buildList {
        when {
            loading -> add("Finding the next episode…")
            choice == null -> add("No episode available. Open the series to choose another season.")
            next != null -> add("${choice.subtitle}   ${choice.title}")
            current.type == "episode" -> add(listOfNotNull(current.caption(), current.title).joinToString(" · "))
            else -> current.caption()?.let(::add)
        }
        history?.let { seen ->
            room.members.forEach { member ->
                val watch = seen.members.firstOrNull { it.userId == member.userId && it.profileId == member.profileId }
                val label = when {
                    watch == null -> "No viewing history"
                    watch.state in listOf("watched", "completed", "played") -> "Watched"
                    watch.state in listOf("in_progress", "inprogress") || (watch.positionSeconds ?: 0.0) > 0 -> "In progress"
                    else -> "Not watched"
                }
                add("${member.displayName} · $label" + if (watch?.onWatchlist == true) " · Watchlist" else "")
            }
        }
    }.joinToString("\n")
    LaunchedEffect(choice) {
        if (choice != null) app.trace("party-choice:${choice.contentType}:stage=$stage")
    }
    val options = buildList {
        if (choice != null) add(TvOption(action) { if (vm.ownsMembership(membership)) pick(choice) })
        if (!loading) {
            val series = if (current.type == "series") current.contentId else current.seriesId
            if (!series.isNullOrBlank()) add(TvOption("Browse series") {
                if (vm.ownsMembership(membership)) app.openDetail(series, null, name, "series")
            })
            if (hide != null) add(hide)
        }
        add(TvOption("Back", back))
    }
    TvOptionList(name, options, back, hint, preview = { PartyPoster(current.artwork()) })
}

@Composable
internal fun PartyPoster(url: String?) {
    url?.takeIf { it.isNotBlank() }?.let { RemoteImage(it, Modifier.height(246.dp).width(164.dp).clip(TvCardShape)) }
}
