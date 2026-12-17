package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.AppRoute.Shelf
import org.siloserver.silo.linux.app.ShelfLink
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.playTarget
import org.siloserver.silo.linux.playback.resumeSeconds
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.SciopticonLogo
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.catalog.EpisodeListItem
import org.siloserver.silo.model.catalog.EpisodeRange
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.LeafItemUserData
import org.siloserver.silo.model.catalog.Season
import org.siloserver.silo.model.catalog.initialSeasonDisplayPlan
import org.siloserver.silo.model.catalog.isSpecialsForDisplay
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.port.MembershipPort
import org.siloserver.silo.viewmodel.WatchPartyItem

@Composable
fun DetailScreen(appState: SiloAppState, route: AppRoute.Detail) {
    val (contentId, libraryId, titleHint) = route
    var detail by remember { mutableStateOf<ItemDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var seasons by remember { mutableStateOf<List<Season>>(emptyList()) }
    var seasonsError by remember { mutableStateOf<String?>(null) }
    var seasonIndex by remember { mutableStateOf(0) }
    var episodes by remember { mutableStateOf<List<EpisodeListItem>>(emptyList()) }
    var episodesLoading by remember { mutableStateOf(false) }
    var episodesError by remember { mutableStateOf<String?>(null) }
    var restoreEpisode by remember { mutableStateOf(route.returnEpisode) }
    var zone by remember { mutableStateOf(0) } // 0 actions, 1 seasons, 2 episodes
    var actionIndex by remember { mutableStateOf(0) }
    var episodeIndex by remember { mutableStateOf(0) }
    var choseEpisode by remember { mutableStateOf(false) }
    val episodeRowState = rememberLazyListState()
    val selectedSeasonNumber = seasons.getOrNull(seasonIndex)?.seasonNumber

    val lists = listOf(MembershipPort.Kind.WATCHLIST, MembershipPort.Kind.FAVORITE)
    val memberships = appState.mediaActions.memberships
    val present = remember(contentId) { mutableStateMapOf<MembershipPort.Kind, Boolean>() }
    var busy by remember(contentId) { mutableStateOf<MembershipPort.Kind?>(null) }
    var listError by remember(contentId) { mutableStateOf<MembershipPort.Kind?>(null) }
    suspend fun readMembership(kind: MembershipPort.Kind) {
        val current = memberships.read(contentId, kind)
        if (current is ApiResult.Success) present[kind] = current.data else listError = kind
    }
    LaunchedEffect(contentId) {
        for (kind in lists) readMembership(kind)
    }
    fun toggle(kind: MembershipPort.Kind) {
        if (busy != null) return
        val before = present[kind]
        busy = kind
        listError = null
        appState.scope.launch {
            try {
                if (before == null) {
                    readMembership(kind)
                } else {
                    val intent = memberships.begin(contentId, kind, !before)
                    memberships.perform(intent)
                    val action = memberships.actions.value[intent.key]
                    if (memberships.current(intent) && action?.confirmed == true) {
                        present[kind] = !before
                        appState.trace("membership:$kind:${!before}")
                    } else {
                        listError = kind
                    }
                }
            } finally {
                busy = null
            }
        }
    }

    LaunchedEffect(reload) {
        appState.awaitPlaybackStop()
        error = null
        seasonsError = null
        val result = appState.catalogRepository.getItemDetail(contentId, libraryId)
        if (result !is ApiResult.Success) {
            error = result.displayError("Couldn't load details.")
            return@LaunchedEffect
        }
        val item = result.data
        detail = item
        appState.trace("detail-loaded:type=${item.type}:title=${item.title}:content=${item.contentId}")
        if (item.type == "series") {
            val seasonResult = appState.catalogRepository.getSeasons(item.contentId, libraryId)
            if (seasonResult !is ApiResult.Success) {
                seasonsError = seasonResult.displayError("Couldn't load seasons.")
                return@LaunchedEffect
            }
            val plan = seasonResult.data.seasons.initialSeasonDisplayPlan(restoreEpisode?.season ?: selectedSeasonNumber)
            seasons = plan.seasons
            if (seasons.isEmpty()) seasonsError = "No seasons available."
            seasonIndex = seasons.indexOfFirst { it.seasonNumber == plan.selectedSeasonNumber }.coerceAtLeast(0)
            appState.trace("seasons-loaded:count=${seasons.size}:initial=${plan.selectedSeasonNumber}")
        }
    }

    LaunchedEffect(selectedSeasonNumber, reload) {
        val season = selectedSeasonNumber ?: return@LaunchedEffect
        episodesLoading = true
        episodesError = null
        val result = appState.catalogRepository.getEpisodes(contentId, season, libraryId)
        if (result is ApiResult.Success) {
            episodes = result.data.episodes
            val restore = restoreEpisode?.takeIf { it.season == season }
            val rowId = EpisodeRange.rowIdFor(episodes, restore?.contentId)
            val index = episodes.indexOfFirst { it.contentId == rowId }
            if (index >= 0) {
                zone = 2
                episodeIndex = index
                choseEpisode = true
            }
            restoreEpisode = null
            appState.trace("episodes-loaded:season=$season:count=${episodes.size}")
        } else {
            episodes = emptyList()
            episodesError = result.displayError("Couldn't load episodes.")
        }
        episodesLoading = false
    }

    val item = detail
    val isSeries = item?.type == "series"
    val target = if (choseEpisode) episodes.getOrNull(episodeIndex) else episodes.playTarget()
    val resume = (if (isSeries) target?.userData else item?.userData).resumeSeconds()
    var groups by remember(contentId) { mutableStateOf(emptyList<ShelfLink>()) }
    LaunchedEffect(item) {
        if (item?.type !in listOf("movie", "series")) return@LaunchedEffect
        val cards = mutableListOf<ShelfLink>()
        val collections = appState.catalogRepository.getItemCollections(contentId, libraryId)
        if (collections is ApiResult.Success) {
            collections.data.cards.filter { it.isOpenable }.forEach { card ->
                cards.add(ShelfLink(Shelf.Collection(card.id, card.title, card.libraryIdInt, card.isUserCollection),
                    card.posterUrl, "Collection"))
            }
        }
        if (item?.type == "movie" && appState.libraries.any { it.boxSetsEnabled }) {
            val result = appState.catalogRepository.getItemBoxSet(contentId, libraryId)
            if (result is ApiResult.Success) result.data?.boxSet?.let { set ->
                cards.add(ShelfLink(Shelf.BoxSet(set.id, set.title, set.libraryId), set.posterUrl, "Box set"))
            }
        }
        groups = cards
    }
    val related = remember(item, groups) {
        val people = buildList {
            item?.cast?.forEach { member ->
                member.personId?.toLongOrNull()?.let { id ->
                    add(ShelfLink(Shelf.Person(id, member.name), member.photoUrl, member.character))
                }
            }
            item?.crew?.forEach { member ->
                member.personId?.toLongOrNull()?.let { id ->
                    add(ShelfLink(Shelf.Person(id, member.name), member.photoUrl, member.job))
                }
            }
        }
        groups + people.distinctBy { (it.page as Shelf.Person).id }
    }
    val partyItem = if (appState.parties.available && item != null) {
        when {
            isSeries && target != null -> WatchPartyItem(target.contentId, "episode",
                "${item.title}  S${target.seasonNumber} · E${target.episodeNumber}", libraryId = libraryId)
            item.type == "movie" || item.type == "episode" ->
                WatchPartyItem(item.contentId, item.type, item.title, libraryId = libraryId)
            else -> null
        }
    } else null
    val actionLabels = buildList {
        val episode = target?.let { " S${it.seasonNumber} · E${it.episodeNumber}" }.orEmpty()
        when {
            seasonsError != null || episodesError != null -> add("Try again")
            isSeries && target == null -> add(if (episodesLoading || seasons.isEmpty()) "Loading…" else "No episodes")
            resume > 0 -> {
                add("Resume$episode  ${formatPlayerTime((resume * 1000).toLong())}")
                add("Start Over")
            }
            else -> add("Play$episode")
        }
        lists.forEach { kind ->
            val name = if (kind == MembershipPort.Kind.WATCHLIST) "Watchlist" else "Favorite"
            add(when {
                busy == kind -> "Saving…"
                listError == kind -> "Retry $name"
                present[kind] == true -> "✓ $name"
                present[kind] == false -> "+ $name"
                else -> "$name…"
            })
        }
        if (partyItem != null) add("Watch Party")
        if (related.isNotEmpty()) add("More")
    }
    val listStart = actionLabels.size - lists.size - listOfNotNull(partyItem, related.firstOrNull()).size
    LaunchedEffect(item, listStart, present.size, episodesLoading) {
        if (item != null && !episodesLoading && (!isSeries || episodes.isNotEmpty()) && present.size == lists.size) {
            appState.trace("detail-actions:play=$listStart:watchlist=${present[MembershipPort.Kind.WATCHLIST]}:favorite=${present[MembershipPort.Kind.FAVORITE]}")
        }
    }

    fun selectSeason(index: Int) {
        if (index !in seasons.indices) return
        zone = 1
        if (index == seasonIndex) {
            if (episodesError != null) reload++
            return
        }
        // Never allow a fast Down + A to play the previous season's episode.
        restoreEpisode = null
        episodes = emptyList()
        episodesError = null
        episodesLoading = true
        seasonIndex = index
        choseEpisode = false
        actionIndex = 0
        episodeIndex = 0
    }

    fun play(episode: EpisodeListItem?, start: Double) {
        if (item == null || (isSeries && episode == null)) return
        appState.openPlayer(
            contentId = episode?.contentId ?: item.contentId,
            libraryId = libraryId,
            startPosition = start,
            titleHint = item.title,
        )
    }

    fun selectAction(index: Int) {
        lists.getOrNull(index - listStart)?.let { toggle(it); return }
        if (partyItem != null && index == listStart + lists.size) {
            appState.navigate(AppRoute.Party(partyItem))
            return
        }
        if (related.isNotEmpty() && index == actionLabels.lastIndex) {
            appState.navigate(AppRoute.Links(item?.title ?: "Cast and collections", cards = related))
            return
        }
        if (seasonsError != null || episodesError != null) reload++
        else play(target, if (index == 0) resume else 0.0)
    }

    fun selectEpisode(index: Int) {
        val episode = episodes.getOrNull(index) ?: return
        play(episode, episode.userData.resumeSeconds())
    }

    LaunchedEffect(zone, episodeIndex, episodes) {
        if (zone == 2 && episodes.isNotEmpty()) {
            val focused = episodes.getOrNull(episodeIndex) ?: return@LaunchedEffect
            episodeRowState.animateScrollToItem((episodeIndex - 1).coerceAtLeast(0))
            appState.trace("episode-focus:season=${focused.seasonNumber}:episode=${focused.episodeNumber}:watched=${focused.userData?.played == true}")
        }
    }

    var options by remember { mutableStateOf<EpisodeListItem?>(null) }
    val selected = options
    if (selected != null) {
        EpisodeOptions(appState, selected, onSaved = { updated ->
            episodes = episodes.map { if (it.contentId == updated.contentId) updated else it }
            options = null
        }, onBack = { options = null })
        return
    }

    RegisterTvInput { action ->
        if (action == TvAction.Back) {
            appState.back()
            return@RegisterTvInput
        }
        if (item == null) {
            if (action == TvAction.Select && error != null) reload++
            return@RegisterTvInput
        }
        when (zone) {
            0 -> when (action) {
                TvAction.Left -> actionIndex = (actionIndex - 1).coerceAtLeast(0)
                TvAction.Right -> actionIndex = (actionIndex + 1).coerceAtMost(actionLabels.lastIndex)
                TvAction.Down -> if (seasons.isNotEmpty()) {
                    actionIndex = 0
                    zone = 1
                }
                TvAction.Select -> selectAction(actionIndex)
                TvAction.PlayPause -> selectAction(0)
                else -> Unit
            }
            1 -> when (action) {
                TvAction.Left -> selectSeason(seasonIndex - 1)
                TvAction.Right -> selectSeason(seasonIndex + 1)
                TvAction.Up -> zone = 0
                TvAction.Down, TvAction.Select -> when {
                    episodesError != null -> reload++
                    episodes.isNotEmpty() || episodesLoading -> {
                        choseEpisode = true
                        zone = 2
                    }
                }
                TvAction.PlayPause -> selectAction(0)
                else -> Unit
            }
            2 -> when (action) {
                TvAction.Left -> episodeIndex = (episodeIndex - 1).coerceAtLeast(0)
                TvAction.Right -> episodeIndex = (episodeIndex + 1).coerceAtMost(episodes.lastIndex.coerceAtLeast(0))
                TvAction.Up -> zone = 1
                TvAction.Options -> episodes.getOrNull(episodeIndex)?.let { episode ->
                    options = episode
                    appState.trace("episode-options:season=${episode.seasonNumber}:episode=${episode.episodeNumber}")
                }
                TvAction.Select, TvAction.PlayPause -> if (episodesError != null) reload++ else selectEpisode(episodeIndex)
                else -> Unit
            }
        }
    }

    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        when {
            item == null && error == null -> LoadingView("Loading details…")
            error != null && item == null -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(55.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text(error!!, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineSmall)
                    TvActionButton("Try again", focused = true, primary = true) { reload += 1 }
                    Text("A retry  ·  B back", color = TvColors.TertiaryText, style = MaterialTheme.typography.bodySmall)
                }
            }
            item != null -> DetailHero(
                item = item,
                titleHint = titleHint,
                isSeries = isSeries,
                seasons = seasons,
                seasonsError = seasonsError,
                selectedSeasonNumber = selectedSeasonNumber,
                episodes = episodes,
                episodesLoading = episodesLoading,
                episodesError = episodesError,
                zone = zone,
                actionIndex = actionIndex,
                actionLabels = actionLabels,
                seasonIndex = seasonIndex,
                episodeIndex = episodeIndex,
                episodeRowState = episodeRowState,
                onSelectAction = ::selectAction,
                onSelectSeason = ::selectSeason,
                onSelectEpisode = ::selectEpisode,
                onRetrySeasons = {
                    reload += 1
                },
            )
        }
    }
}

@Composable
private fun EpisodeOptions(
    appState: SiloAppState,
    episode: EpisodeListItem,
    onSaved: (EpisodeListItem) -> Unit,
    onBack: () -> Unit,
) {
    val data = episode.userData ?: LeafItemUserData()
    val watched = !data.played
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save() {
        if (saving) return
        saving = true
        error = null
        appState.scope.launch {
            val result = appState.mediaActions.setWatched(episode.contentId, watched)
            saving = false
            if (result is ApiResult.Success) {
                val updated = data.copy(played = watched, isInProgress = false, positionSeconds = null)
                onSaved(episode.copy(userData = updated))
                appState.trace("episode-updated:season=${episode.seasonNumber}:episode=${episode.episodeNumber}:watched=$watched")
            } else {
                error = result.displayError("Couldn't update this episode.")
            }
        }
    }

    val code = "S${episode.seasonNumber} · E${episode.episodeNumber}"
    TvOptionList(
        title = episode.title?.takeIf { it.isNotBlank() }?.let { "$code   $it" } ?: code,
        items = listOf(
            TvOption(if (watched) "Mark watched" else "Mark unwatched", ::save),
            TvOption("Back", onBack),
        ),
        onBack = onBack,
        hint = if (data.resumeSeconds() > 0) "Changing watched status clears this episode's resume point." else "A  Select     B  Back",
        busy = saving,
        error = error,
    )
}

@Composable
private fun DetailHero(
    item: ItemDetail,
    titleHint: String?,
    isSeries: Boolean,
    seasons: List<Season>,
    seasonsError: String?,
    selectedSeasonNumber: Int?,
    episodes: List<EpisodeListItem>,
    episodesLoading: Boolean,
    episodesError: String?,
    zone: Int,
    actionIndex: Int,
    actionLabels: List<String>,
    seasonIndex: Int,
    episodeIndex: Int,
    episodeRowState: androidx.compose.foundation.lazy.LazyListState,
    onSelectAction: (Int) -> Unit,
    onSelectSeason: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onRetrySeasons: () -> Unit,
) {
    val heroUrl = item.backdropUrl ?: item.posterUrl ?: item.seriesBackdropUrl ?: item.logoUrl
    Box(Modifier.fillMaxSize()) {
        RemoteImage(
            url = heroUrl,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color.Black.copy(alpha = 0.94f),
                        0.55f to Color.Black.copy(alpha = 0.58f),
                        1f to Color.Black.copy(alpha = 0.12f),
                    )
                )
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.34f),
                        0.30f to Color.Transparent,
                        0.70f to Color.Black.copy(alpha = 0.62f),
                        1f to Color.Black,
                    )
                )
        )

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 28.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SciopticonLogo(dimmed = true)
                Text(
                    if (zone == 2 && episodeIndex in episodes.indices) "Y  Episode options      B  Back" else "B  Back",
                    color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Spacer(Modifier.height(28.dp))
            Text(
                text = item.title.ifBlank { titleHint ?: "" },
                color = TvColors.OnSurface,
                style = MaterialTheme.typography.displayMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(840.dp),
            )
            Spacer(Modifier.height(10.dp))
            val meta = metaLine(item)
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(840.dp),
                )
            }
            val overview = item.overview?.trim().orEmpty()
            if (overview.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = overview,
                    color = TvColors.OnSurface.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(780.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            val actions = rememberLazyListState()
            LaunchedEffect(actionIndex) {
                actions.scrollToItem((actionIndex - 3).coerceAtLeast(0))
            }
            LazyRow(
                state = actions,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(actionLabels) { index, label ->
                    TvActionButton(
                        label = label,
                        focused = zone == 0 && actionIndex == index,
                        onClick = { onSelectAction(index) },
                    )
                }
            }

            if (isSeries) {
                Spacer(Modifier.height(16.dp))
                if (seasonsError != null && seasons.isEmpty()) {
                    Text(
                        seasonsError,
                        color = TvColors.Error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onRetrySeasons() },
                    )
                }
                if (seasons.isNotEmpty()) {
                    val seasonRowState = rememberLazyListState()
                    LaunchedEffect(seasonIndex) {
                        seasonRowState.animateScrollToItem((seasonIndex - 1).coerceAtLeast(0))
                    }
                    LazyRow(
                        state = seasonRowState,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        itemsIndexed(seasons, key = { _, season -> season.seasonNumber }) { index, season ->
                            val label = if (season.isSpecialsForDisplay()) "Specials" else (season.title?.takeIf { it.isNotBlank() } ?: "Season " + season.seasonNumber)
                            TvPillButton(
                                label = label,
                                focused = zone == 1 && seasonIndex == index,
                                selected = season.seasonNumber == selectedSeasonNumber,
                                onClick = { onSelectSeason(index) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                when {
                    episodesLoading && episodes.isEmpty() -> {
                        Text("Loading episodes…", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
                    }
                    episodesError != null && episodes.isEmpty() -> {
                        Text(episodesError, color = TvColors.Error, style = MaterialTheme.typography.bodyMedium)
                    }
                    episodes.isNotEmpty() -> {
                        LazyRow(
                            state = episodeRowState,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            itemsIndexed(episodes, key = { _, episode -> episode.contentId }) { index, episode ->
                                val episodeTitle = "E" + episode.episodeNumber + " · " + (episode.title ?: "Episode")
                                val focused = zone == 2 && episodeIndex == index
                                val progress = episode.userData?.let { data ->
                                    val position = data.positionSeconds ?: return@let null
                                    val duration = data.durationSeconds ?: return@let null
                                    if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f).takeIf { it > 0.005f } else null
                                }
                                BackdropCard(
                                    title = episodeTitle,
                                    imageUrl = episode.stillUrl ?: item.backdropUrl,
                                    focused = focused,
                                    caption = episode.runtime.takeIf { it > 0 }?.let { it.toString() + " min" },
                                    progress = progress,
                                    watched = episode.userData?.played == true,
                                    fallbackLabel = "E${episode.episodeNumber}",
                                    width = 246.dp,
                                    onClick = { onSelectEpisode(index) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun metaLine(item: ItemDetail): String = buildList {
    item.audiobook?.authorNames?.let { add(it) }
    item.audiobook?.narratorNames?.let { add("Narrated by $it") }
    if (item.year > 0) add(item.year.toString())
    item.contentRating?.takeIf { it.isNotBlank() }?.let { add(it) }
    if (item.runtime > 0) add(formatRuntime(item.runtime))
    if (item.genres.isNotEmpty()) add(item.genres.take(3).joinToString(", "))
    item.ratingImdb?.takeIf { it > 0 }?.let { add("IMDb " + String.format("%.1f", it)) }
    item.ratingTmdb?.takeIf { it > 0 }?.let { add("TMDB " + String.format("%.1f", it)) }
    item.overlaySummary?.resolution?.takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString("  ·  ")

private fun formatRuntime(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> h.toString() + "h " + m + "m"
        h > 0 -> h.toString() + "h"
        else -> m.toString() + "m"
    }
}
