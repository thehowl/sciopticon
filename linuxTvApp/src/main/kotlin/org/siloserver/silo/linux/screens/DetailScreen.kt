package org.siloserver.silo.linux.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.siloserver.silo.audiobook.AudiobookDetailFormatting
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.AppRoute.Shelf
import org.siloserver.silo.linux.app.DetailPosterFocus
import org.siloserver.silo.linux.app.DetailRow
import org.siloserver.silo.linux.app.LocalShowAdvisoryAge
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.ShelfLink
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.playTarget
import org.siloserver.silo.linux.playback.resumeEdition
import org.siloserver.silo.linux.playback.resumeSeconds
import org.siloserver.silo.playback.theme.ThemeMusicCoordinator
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.titleLogo
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.SciopticonLogo
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.linux.ui.TvPillShape
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.seriesHeroBackdrop
import org.siloserver.silo.model.catalog.CastMember
import org.siloserver.silo.model.catalog.EpisodeListItem
import org.siloserver.silo.model.catalog.EpisodeRange
import org.siloserver.silo.model.catalog.EpisodeRailEntry
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.titleRatings
import org.siloserver.silo.model.catalog.LeafItemUserData
import org.siloserver.silo.model.catalog.Season
import org.siloserver.silo.model.catalog.TrailerRailEntry
import org.siloserver.silo.model.catalog.hasEditionChoices
import org.siloserver.silo.model.catalog.initialSeasonDisplayPlan
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.personInitials
import org.siloserver.silo.model.catalog.pendingEpisodeTranslationLanguage
import org.siloserver.silo.model.catalog.playbackEditions
import org.siloserver.silo.model.catalog.withTranslatedDescription
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.model.settings.EpisodeSpoilerPrefs
import org.siloserver.silo.model.settings.EpisodeSpoilers
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.network.isAccessRefusal
import org.siloserver.silo.playback.firstPartVersions
import org.siloserver.silo.playback.lastPlayedEdition
import org.siloserver.silo.repository.port.MembershipPort
import org.siloserver.silo.viewmodel.WatchPartyItem

private enum class DetailZone { Overview, Actions, Cast, Seasons, Episodes, Posters, Facts }

private val CastMember.catalogId get() = personId?.trim()?.toLongOrNull()?.takeIf { it > 0 }

private fun ItemDetail?.matchesSeries(id: String) = this?.contentId == id && type.equals("series", ignoreCase = true)

private class DetailAction(
    val label: String,
    val icon: MediaGlyph? = null,
    val filled: Boolean = true,
    val tooltip: String? = null,
    val progress: Float? = null,
    // Start Over can move other actions, and the book completion toggle changes both icon and label.
    val key: String = icon?.name ?: label,
    val select: () -> Unit,
)

@Composable
fun DetailScreen(appState: SiloAppState, route: AppRoute.Detail, music: ThemeMusicCoordinator, useMpv: Boolean) {
    val (contentId, libraryId, titleHint) = route
    var detail by remember { mutableStateOf<ItemDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    // Warm-up requests and cached data can predate the change.
    val accessRefresh = appState.accessRevision
    val afterAccessChange = accessRefresh != remember { accessRefresh }
    var seasons by remember { mutableStateOf<List<Season>>(emptyList()) }
    var seasonsError by remember { mutableStateOf<String?>(null) }
    var seasonIndex by remember { mutableStateOf(0) }
    val pages = remember(reload) { mutableStateMapOf<Int, List<EpisodeListItem>>() }
    val failures = remember(reload) { mutableStateMapOf<Int, String>() }
    var landAtEnd by remember { mutableStateOf(false) }
    var restoreSeason by remember { mutableStateOf(route.returnSeason) }
    var zone by remember { mutableStateOf(DetailZone.Actions) }
    var castIndex by remember { mutableStateOf(0) }
    var actionKey by remember { mutableStateOf<String?>(null) }
    // Missing episodes load separately. Preserve the focused card when earlier ones arrive.
    var episodeKey by remember { mutableStateOf<String?>(null) }
    // A linked episode may share another episode's video. Only the synopsis
    // follows the part; playback and watched status belong to the rail card.
    var partId by remember { mutableStateOf<String?>(null) }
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

    suspend fun loadSeasons() {
        val result = appState.catalogRepository.getSeasons(contentId, libraryId, fresh = afterAccessChange)
        if (result !is ApiResult.Success) {
            if (afterAccessChange && seasons.isNotEmpty() && !result.isAccessRefusal()) return
            if (result.isAccessRefusal()) seasons = emptyList()
            seasonsError = result.displayError("Couldn't load seasons.")
            return
        }
        val plan = result.data.seasons.initialSeasonDisplayPlan(restoreSeason ?: seasons.getOrNull(seasonIndex)?.seasonNumber)
        seasons = plan.seasons
        seasonsError = if (seasons.isEmpty()) "No seasons available." else null
        seasonIndex = seasons.indexOfFirst { it.seasonNumber == plan.selectedSeasonNumber }.coerceAtLeast(0)
        appState.trace("seasons-loaded:count=${seasons.size}:initial=${plan.selectedSeasonNumber}")
    }

    // A season can still list its own episodes when the parent is inaccessible.
    suspend fun loadStandaloneSeason(item: ItemDetail) {
        val result = appState.catalogRepository.getItemEpisodes(contentId, libraryId)
        if (result !is ApiResult.Success) {
            if (afterAccessChange && pages.isNotEmpty() && !result.isAccessRefusal()) return
            seasons = emptyList()
            seasonsError = result.displayError("Couldn't load episodes.")
            return
        }
        val rows = result.data.episodes
        val number = item.seasonNumber ?: rows.firstOrNull()?.seasonNumber
        if (number == null) {
            seasons = emptyList()
            seasonsError = "No episodes available."
            return
        }
        seasonsError = null
        pages[number] = rows.filter { it.seasonNumber == number }
        seasons = listOf(Season(contentId, number, isSpecials = item.isSpecials == true))
    }

    LaunchedEffect(reload, accessRefresh) {
        appState.awaitPlaybackStop()
        // A series card gives us the ID needed to load its seasons and episodes
        // while the title request is running. Actions still require live detail.
        val early = if (!afterAccessChange && route.preview?.type == "series") launch { loadSeasons() } else null
        val result = route.resolvedSeries?.takeUnless { afterAccessChange }?.let {
            route.resolvedSeries = null
            ApiResult.Success(it)
        } ?: appState.catalogRepository.getItemDetail(contentId, libraryId, fresh = afterAccessChange)
        if (appState.route !== route) return@LaunchedEffect
        // A linked episode card opened its series directly. Don't query a failed
        // parent again when loading the standalone episode.
        if (route.typeHint == "series" && route.returnEpisodeId != null &&
            (result is ApiResult.Success || !afterAccessChange) && !result.getOrNull().matchesSeries(contentId)) {
            early?.cancel()
            appState.replace(AppRoute.Detail(route.returnEpisodeId, libraryId, typeHint = "episode",
                unavailableSeriesId = contentId))
            return@LaunchedEffect
        }
        if (result !is ApiResult.Success) {
            early?.cancel()
            if (detail != null && !result.isAccessRefusal()) return@LaunchedEffect
            detail = null
            seasons = emptyList()
            pages.clear()
            failures.clear()
            zone = DetailZone.Actions
            actionKey = null
            choseEpisode = false
            episodeKey = null
            partId = null
            error = if (result.isAccessRefusal()) "This title is no longer available."
                else result.displayError("Couldn't load details.")
            return@LaunchedEffect
        }
        val item = result.data.forDisplay()
        // A sparse card may only identify the season or episode. Keep that page usable
        // unless its parent resolves to the requested series in this same library.
        val parentId = item.seriesId?.trim()?.takeIf { it.isNotEmpty() && it != contentId }
        val number = item.seasonNumber
        if ((item.type == "episode" || item.type == "season") && item.contentId == contentId &&
            parentId != null && parentId != route.unavailableSeriesId && number != null && number >= 0) {
            val parent = appState.catalogRepository.getItemDetail(parentId, libraryId, fresh = true).getOrNull()
            if (appState.route !== route) return@LaunchedEffect
            if (parent != null && parent.matchesSeries(parentId)) {
                val episodeId = if (item.type == "episode") contentId else route.returnEpisodeId?.takeIf { route.returnSeason == number }
                appState.replace(AppRoute.Detail(parentId, libraryId, parent.title, "series",
                    returnSeason = number, returnEpisodeId = episodeId,
                    fromRecommendation = route.fromRecommendation).also { it.resolvedSeries = parent })
                return@LaunchedEffect
            }
        }
        if (item.type == "season") loadStandaloneSeason(item)
        error = null
        detail = item
        route.returnCast?.let { previous ->
            val index = item.cast.sortedBy { it.order }.indexOfFirst {
                if (previous.catalogId != null) it.catalogId == previous.catalogId
                else it.name.trim().equals(previous.name.trim(), ignoreCase = true) && it.character == previous.character
            }
            if (index >= 0) {
                castIndex = index
                zone = DetailZone.Cast
            }
            route.returnCast = null
        }
        appState.trace("detail-loaded:type=${item.type}:title=${item.title}:content=${item.contentId}")
        if (item.type == "series" && early == null) loadSeasons()
    }

    // Drop open menus, artwork and theme music together when a title goes away.
    // Keep the access observer above alive so a later grant can restore it.
    error?.let { message ->
        RegisterTvInput { action ->
            when (action) {
                TvAction.Back -> appState.back()
                TvAction.Select -> reload++
                else -> Unit
            }
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(55.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        ) {
            Text(message, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineSmall)
            TvActionButton("Try again", focused = true, primary = true) { reload++ }
            PromptText("{Select} Retry  ·  {Back} Back", color = TvColors.TertiaryText, style = MaterialTheme.typography.bodySmall)
        }
        return
    }

    // Keep adjacent pages while browsing the rail. A pending neighbour becomes
    // the selected page without restarting its read or exposing the old cards.
    val neighbours = seasons.slice((seasonIndex - 1).coerceAtLeast(0)..(seasonIndex + 1).coerceAtMost(seasons.lastIndex))
    val window = if (zone == DetailZone.Episodes) neighbours else listOfNotNull(seasons.getOrNull(seasonIndex))
    LaunchedEffect(neighbours, reload) {
        val keep = neighbours.map { it.seasonNumber }
        pages.keys.retainAll(keep)
        failures.keys.retainAll(keep)
    }
    for (page in window) key(page.seasonNumber) {
        LaunchedEffect(reload, accessRefresh) {
            val number = page.seasonNumber
            if (page.contentId == contentId || !afterAccessChange && (number in pages || number in failures)) return@LaunchedEffect
            val result = appState.catalogRepository.getEpisodes(contentId, number, libraryId, fresh = afterAccessChange)
            if (result is ApiResult.Success) {
                failures.remove(number)
                pages[number] = result.data.episodes.filter { it.seasonNumber == number }
            } else if (number !in pages || result.isAccessRefusal()) {
                pages.remove(number)
                failures[number] = result.displayError("Couldn't load episodes.")
            }
        }
    }
    val page = selectedSeasonNumber?.let { pages[it] }
    val episodes = page.orEmpty()
    val episodesError = selectedSeasonNumber?.let { failures[it] }
    val episodesLoading = selectedSeasonNumber != null && page == null && episodesError == null
    LaunchedEffect(selectedSeasonNumber, page != null, detail != null, reload) {
        if (page == null || detail == null) return@LaunchedEffect
        val restore = route.returnEpisodeId?.takeIf { restoreSeason == selectedSeasonNumber }
        val rowId = EpisodeRange.rowIdFor(episodes, restore)
        if (episodes.any { it.contentId == rowId }) {
            if (zone != DetailZone.Cast && zone != DetailZone.Posters && zone != DetailZone.Facts) zone = DetailZone.Episodes
            episodeKey = rowId
            partId = restore
            choseEpisode = true
        }
        restoreSeason = null
        appState.trace("episodes-loaded:season=$selectedSeasonNumber:count=${episodes.size}")
    }

    val item = detail
    val display = item ?: route.preview
    val focused = LocalWindowInfo.current.isWindowFocused
    val themes = item?.themes?.takeIf { it.items.isNotEmpty() }
    DisposableEffect(music, route, themes, focused) {
        if (focused && themes != null) music.show(route, themes)
        onDispose { music.hide(route) }
    }
    val spoilers = LocalSpoilers.current
    val hideOverview = item?.type == "episode" && spoilers.hidesOverview(EpisodeSpoilers.isUnwatched(item.userData))
    // Identical text keeps its layout when full details replace the card.
    var truncated by remember(display?.overview, hideOverview) { mutableStateOf(false) }
    LaunchedEffect(truncated) {
        if (!truncated && zone == DetailZone.Overview) zone = DetailZone.Actions
    }
    val translation = translationOption(appState, item?.contentId, item?.pendingTranslationLanguage?.takeUnless { hideOverview },
        "Translate description") { owner, target ->
        val result = appState.translations.refreshDetail(contentId, owner)
        if (result is ApiResult.Success && appState.translations.isCurrent(owner)) {
            val fresh = result.data
            detail = detail?.copy(overview = fresh.overview, tagline = fresh.tagline,
                machineTranslatedFields = fresh.machineTranslatedFields, pendingTranslationLanguage = fresh.pendingTranslationLanguage)
            fresh.pendingTranslationLanguage
        } else target
    }
    val hasEpisodeRail = item?.type == "series" || item?.type == "season"
    val season = seasons.getOrNull(seasonIndex).takeIf { hasEpisodeRail }
    fun visibleEpisodeLanguage(rows: List<EpisodeListItem> = episodes) = rows.filterNot { spoilers.hidesOverview(EpisodeSpoilers.isUnwatched(it.userData)) }
        .pendingEpisodeTranslationLanguage()
    val episodeTranslation = translationOption(appState, season?.contentId, visibleEpisodeLanguage(),
        "Translate episode descriptions") { owner, target ->
        val number = season?.seasonNumber ?: return@translationOption target
        val result = if (item?.type == "season") appState.catalogRepository.getItemEpisodes(contentId, libraryId)
            else appState.catalogRepository.getEpisodes(contentId, number, libraryId, fresh = true)
        if (result is ApiResult.Success && appState.translations.isCurrent(owner) && seasons.getOrNull(seasonIndex) == season) {
            val fresh = result.data.episodes.associateBy { it.contentId }
            val updated = episodes.map { row -> fresh[row.contentId]?.let(row::withTranslatedDescription) ?: row }
            pages[number] = updated
            visibleEpisodeLanguage(updated)
        } else target
    }
    val isSeries = item?.type == "series"
    val gaps = if (season != null) key(accessRefresh) { rememberGapController(appState, libraryId) } else null
    var unfolded by remember { mutableStateOf(emptySet<String>()) }
    val rail = mutableListOf<EpisodeRailEntry>()
    if (gaps != null && page != null) {
        for (part in window) key(part.contentId) {
            val loaded = pages[part.seasonNumber]
            if (loaded != null) rail += episodeCards(gaps, part, loaded, unfolded)
        }
    }
    val cards = if (rail.any { it.seasonNumber == selectedSeasonNumber }) rail.distinctBy { it.key } else emptyList()
    fun focusedEpisodeIndex(): Int {
        val number = seasons.getOrNull(seasonIndex)?.seasonNumber ?: return -1
        val id = episodeKey
        return cards.indexOfFirst { it.key == id && it.seasonNumber == number }
            .takeIf { it >= 0 } ?: if (landAtEnd) cards.indexOfLast { it.seasonNumber == number }
            else cards.indexOfFirst { it.seasonNumber == number }
    }
    val episodeIndex = focusedEpisodeIndex()
    val card = cards.getOrNull(episodeIndex)
    val currentEpisode = (card as? EpisodeRailEntry.Episode)?.episode
    val target = currentEpisode?.takeIf { choseEpisode } ?: episodes.playTarget()
    val playbackId = target?.contentId ?: item?.takeIf { it.type == "movie" || it.type == "episode" }?.contentId
    var picker by remember(playbackId, reload) { mutableStateOf<TitlePicker?>(null) }
    var selection by remember(playbackId, reload) { mutableStateOf<TitleSelection?>(null) }
    val playData = if (hasEpisodeRail) target?.userData else item?.userData
    val editions = remember(item) {
        if (item?.type == "movie") playbackEditions(item.versions, item.playbackVariants) else emptyList()
    }
    val lastEdition = lastPlayedEdition(editions, playData?.lastFileId, playData?.lastEditionKey)
    val edition = selection?.option?.edition ?: lastEdition ?: editions.firstOrNull()
    val multipleCuts = editions.hasEditionChoices()
    val resume = selection?.option?.resume
        ?: if (edition == null || edition == editions.resumeEdition(playData)) playData.resumeSeconds() else 0.0
    val bookProgress = remember(item) { item?.takeIf { isAudiobookItemType(it.type) }?.let(::BookProgress) }
    val isBook = bookProgress != null
    var chaptersOpen by remember { mutableStateOf(false) }
    val hasOptions = isSeries || isBook || item?.type == "movie" || item?.type == "episode"
    var titleOptions by remember { mutableStateOf(route.returnBookList != null) }
    var similar by remember(contentId) { mutableStateOf<List<BrowseItem>?>(null) }
    LaunchedEffect(hasOptions) {
        if (!hasOptions) return@LaunchedEffect
        appState.accessChanges.changes.onStart { emit(Unit) }.collectLatest {
            val owner = appState.recommendations.captureSimilarAuthority()
            if (owner == null) {
                similar = emptyList()
                return@collectLatest
            }
            appState.recommendations.loadSimilarCards(contentId, owner, { appState.route == route }) { cards ->
                similar = cards.filter { it.contentId != contentId &&
                    (if (isBook) isAudiobookItemType(it.type) else it.type in listOf("movie", "series")) }
                appState.trace("similar-loaded:count=${similar.orEmpty().size}")
            }
        }
    }
    val rows = if (bookProgress != null && item != null) {
        remember(item, similar) { item.bookRows(bookProgress, similar) }
    } else rememberDetailRows(appState, item, libraryId, reload, similar)
    val facts = remember(item) {
        item?.takeIf { it.type in listOf("movie", "series", "episode") }?.detailFacts().orEmpty()
    }
    var posterFocus by remember { mutableStateOf<DetailPosterFocus?>(null) }
    val lastPoster = remember { mutableMapOf<DetailRow, String>() }
    fun enterRow(row: DetailPosterRow, key: String? = lastPoster[row.kind]) {
        val selected = row.keys[row.index(key, contentId)]
        lastPoster[row.kind] = selected
        zone = DetailZone.Posters
        posterFocus = DetailPosterFocus(row.kind, selected)
    }
    var trailer by remember { mutableStateOf<TrailerRailEntry.Remote?>(null) }
    fun openPoster(row: DetailPosterRow, index: Int, play: Boolean = false) {
        enterRow(row, row.keys[index])
        row.open(appState, route, index, play) { trailer = it }
    }
    LaunchedEffect(rows, facts) {
        if (zone == DetailZone.Facts && facts.isEmpty()) zone = DetailZone.Actions
        route.returnPoster?.let { target ->
            rows.firstOrNull { it.kind == target.row }?.let {
                route.returnPoster = null
                enterRow(it, target.key)
                return@LaunchedEffect
            }
        }
        if (zone == DetailZone.Posters) {
            val row = rows.firstOrNull { it.kind == posterFocus?.row }
            if (row == null) zone = DetailZone.Actions else enterRow(row, posterFocus?.key)
        }
    }
    val setRow = rows.firstOrNull { it.kind == DetailRow.BoxSet }
    LaunchedEffect(setRow?.items) {
        if (setRow != null) appState.trace("movie-box-set:count=${setRow.items.size - 1}")
    }
    val cast = remember(item?.cast) { item?.cast.orEmpty().sortedBy { it.order } }
    LaunchedEffect(cast, season, episodesLoading, cards.isEmpty()) {
        when (zone) {
            DetailZone.Cast -> if (cast.isEmpty()) zone = DetailZone.Actions else castIndex = castIndex.coerceIn(cast.indices)
            DetailZone.Seasons -> if (season == null) zone = DetailZone.Actions
            DetailZone.Episodes -> if (!episodesLoading && cards.isEmpty()) {
                zone = if (season == null) DetailZone.Actions else DetailZone.Seasons
            }
            else -> Unit
        }
    }
    fun browseDown(index: Int = 0) {
        if (index in rows.indices) enterRow(rows[index])
        else if (facts.isNotEmpty()) zone = DetailZone.Facts
    }
    fun browseUp(index: Int) {
        if (index in rows.indices) enterRow(rows[index])
        else zone = when {
            cards.isNotEmpty() -> DetailZone.Episodes
            seasons.isNotEmpty() -> DetailZone.Seasons
            cast.isNotEmpty() -> DetailZone.Cast
            else -> DetailZone.Actions
        }
    }
    val related = remember(item?.crew, rows) {
        val groups = rows.flatMap { it.collections }.map { card ->
            ShelfLink(Shelf.Collection(card.id, card.title, card.libraryIdInt, card.isUserCollection),
                card.posterUrl, "Collection", card.posterThumbhash)
        }
        val crew = item?.crew.orEmpty().mapNotNull { member ->
            member.personId?.toLongOrNull()?.let { id ->
                ShelfLink(Shelf.Person(id, member.name), member.photoUrl, member.job)
            }
        }
        val link = setRow?.boxSet?.let { ShelfLink(Shelf.BoxSet(it.id, it.title, it.libraryId), it.posterUrl, "Box set", it.posterThumbhash) }
        groups + listOfNotNull(link) + crew.distinctBy { (it.page as Shelf.Person).id }
    }
    val partyItem = if (appState.parties.canHost && item != null) {
        when {
            hasEpisodeRail && target != null -> WatchPartyItem(target.contentId, "episode",
                "${item.title}  ${target.label(item.episodeLabels)}", libraryId = libraryId)
            item.type == "movie" || item.type == "episode" ->
                WatchPartyItem(item.contentId, item.type, item.title, libraryId = libraryId)
            else -> null
        }
    } else null

    fun selectSeason(index: Int) {
        if (index !in seasons.indices) return
        zone = DetailZone.Seasons
        if (index == seasonIndex) {
            if (episodesError != null) reload++
            return
        }
        restoreSeason = null
        partId = null
        landAtEnd = false
        seasonIndex = index
        choseEpisode = false
        episodeKey = null
    }

    fun episodeResume(episode: EpisodeListItem) =
        if (episode.contentId == playbackId) resume else episode.userData.resumeSeconds()

    fun play(episode: EpisodeListItem?, start: Double) {
        if (item == null || (hasEpisodeRail && episode == null)) return
        val id = episode?.contentId ?: item.contentId
        val choice = selection?.takeIf { it.option.detail.contentId == id }
        appState.openPlayer(
            contentId = id,
            libraryId = libraryId,
            fileId = choice?.fileId,
            startPosition = start,
            titleHint = item.title,
            versionTracks = choice?.tracks,
            editionId = edition?.id?.takeIf { id == playbackId },
        )
    }

    val retry = seasonsError != null || episodesError != null
    val episodeLabel = target?.let { " ${it.label(item?.episodeLabels)}" }.orEmpty()
    if (playbackId != null && !retry) picker?.let { menu ->
        DetailPlaybackPicker(appState, playbackId, libraryId, episodeLabel.trim(), useMpv, menu,
            edition?.id, selection, { picker = null }) {
            selection = it
            picker = null
        }
        return
    }
    fun preferencesChanged() {
        // A newer save in More supersedes the title row's track picks. Keep its edition and file.
        selection = selection?.let { TitleSelection(it.option, it.pinned) }
    }
    val strings = LocalStrings.current
    val playLabel = when {
        retry -> strings["common_tryAgain"]
        hasEpisodeRail && target == null -> strings[if (episodesLoading || seasons.isEmpty()) "status_loading" else "detail_episodes_empty"]
        resume > 0 -> "${strings["detail_resume"]}$episodeLabel  ${formatPlayerTime((resume * 1000).toLong())}"
        bookProgress?.finished == true -> strings["detail_playAgain"]
        else -> strings["common_play"] + episodeLabel
    }
    val startOver = !retry && resume > 0
    val resumeFraction = playData?.durationSeconds?.takeIf { startOver && it.isFinite() && it > 0 }
        ?.let { (resume / it).toFloat() }
    var ratingOpen by remember { mutableStateOf(false) }
    var finish by remember { mutableStateOf<WatchedChange?>(null) }
    val pending = finish
    if (pending != null && item != null) {
        ConfirmWatched(appState, item, pending, { finish = null }) {
            finish = null
            reload++
        }
        return
    }
    var information by remember { mutableStateOf(false) }
    if (information && item != null) {
        TitleInformation(item) { information = false }
        return
    }
    val actions = buildList {
        add(DetailAction(playLabel, MediaGlyph.Play.takeUnless { retry || hasEpisodeRail && target == null },
            progress = resumeFraction, key = "play") {
            if (retry) reload++ else play(target, resume)
        })
        if (startOver) add(DetailAction(strings["detail_startOver"], key = "start-over") { play(target, 0.0) })
        if (!bookProgress?.timeline?.chapters.isNullOrEmpty()) {
            add(DetailAction(strings["detail_audiobook_chapters"], key = "chapters") { chaptersOpen = true })
        }
        lists.forEach { kind ->
            val watchlist = kind == MembershipPort.Kind.WATCHLIST
            val name = strings[if (watchlist) "menu_watchlist" else "menu_favorites"]
            val tip = when {
                busy == kind -> "Saving…"
                listError == kind -> "Retry $name"
                present[kind] == true -> strings[if (watchlist) "detail_watchlistRemove" else "detail_more_removeFavorite"]
                present[kind] == false -> strings[if (watchlist) "cardMenu_addWatchlist" else "detail_more_addFavorite"]
                else -> "Checking $name…"
            }
            add(DetailAction("", if (watchlist) MediaGlyph.Bookmark else MediaGlyph.Heart,
                filled = present[kind] == true, tooltip = tip) { toggle(kind) })
        }
        if (isSeries || item?.type == "movie") {
            val score = item.userRating
            add(DetailAction("", MediaGlyph.Star,
                tooltip = if (score == null) "Rate this title" else "Change your rating") {
                ratingOpen = true
                appState.trace("rating-open:${score ?: 0}")
            })
        }
        if (partyItem != null) add(DetailAction(strings["menu_profileMenu_watchParty"], key = "party") {
            appState.navigate(AppRoute.Party(partyItem))
        })
        if (playbackId != null && !retry) {
            val versionCount = target?.files?.size ?: edition?.firstPartVersions?.size ?: item?.versions.orEmpty().size
            for (menu in TitlePicker.entries) {
                if (menu == TitlePicker.Edition && !multipleCuts) continue
                if (menu == TitlePicker.Version && versionCount < 2) continue
                val value = selection?.label(menu) ?: edition?.label?.takeIf { menu == TitlePicker.Edition } ?: strings["detail_auto"]
                add(DetailAction("", menu.icon, filled = false, tooltip = "${strings[menu.labelKey]} · $value") { picker = menu })
            }
        }
        if (isBook) {
            val done = item?.userData?.played == true
            val change = WatchedChange(contentId, "audiobook", !done)
            add(DetailAction(if (done) "Finished" else change.label, MediaGlyph.Check.takeIf { done },
                tooltip = change.label.takeIf { done }, key = "book-completion") { finish = change })
            add(DetailAction(strings["audiobook_about_title"], key = "about") { information = true })
        }
        if (hasOptions || related.isNotEmpty()) add(DetailAction(if (isBook) "Explore book" else strings["detail_more"], key = "more") {
            if (hasOptions) titleOptions = true
            else appState.navigate(AppRoute.Links(item?.title ?: "Crew and collections", cards = related))
        })
    }
    val playCount = if (startOver) 2 else 1
    fun focusedIndex() = actions.indexOfFirst { it.key == actionKey }.coerceAtLeast(0)
    LaunchedEffect(item, playCount, present.size, episodesLoading) {
        if (item != null && !episodesLoading && (!isSeries || episodes.isNotEmpty()) && present.size == lists.size) {
            appState.trace("detail-actions:play=$playCount:watchlist=${present[MembershipPort.Kind.WATCHLIST]}:favorite=${present[MembershipPort.Kind.FAVORITE]}")
        }
    }

    fun selectAction(index: Int) {
        val action = actions.getOrNull(index) ?: return
        zone = DetailZone.Actions
        actionKey = action.key
        action.select()
    }

    fun selectCast(index: Int) {
        val member = cast.getOrNull(index) ?: return
        val name = member.name.trim()
        val id = member.catalogId
        if (id == null && name.isEmpty()) return
        route.returnCast = member
        if (id != null) appState.navigate(Shelf.Person(id, name))
        else appState.navigate(AppRoute.Links(name, peopleQuery = name, castLookup = true))
    }

    var showGap by remember(season?.contentId, accessRefresh) { mutableStateOf(false) }
    fun focusEpisode(entry: EpisodeRailEntry) {
        val index = seasons.indexOfFirst { it.seasonNumber == entry.seasonNumber }
        if (index < 0) return
        seasonIndex = index
        choseEpisode = true
        landAtEnd = false
        if (episodeKey != entry.key) partId = null
        episodeKey = entry.key
    }
    fun moveEpisode(index: Int, direction: Int) {
        if (index < 0) return
        val next = cards.getOrNull(index + direction)
        if (next != null) {
            focusEpisode(next)
        } else if (seasonIndex + direction in seasons.indices) {
            // A held direction must wait for this page before going any further.
            seasonIndex += direction
            episodeKey = null
            partId = null
            landAtEnd = direction < 0
        }
    }
    fun selectEpisode(index: Int) {
        val entry = cards.getOrNull(index) ?: return
        zone = DetailZone.Episodes
        focusEpisode(entry)
        when (entry) {
            is EpisodeRailEntry.Episode -> play(entry.episode, episodeResume(entry.episode))
            is EpisodeRailEntry.Gap -> showGap = true
            is EpisodeRailEntry.Stack -> unfolded += entry.key
            is EpisodeRailEntry.Fold -> {
                episodeKey = entry.run.key
                unfolded -= entry.run.key
            }
        }
    }

    // Choose the effect while composing. On a deep link the page loader can
    // focus a different card before this frame's effects start running.
    if (zone == DetailZone.Episodes && card != null) {
        LaunchedEffect(episodeIndex, card) {
            if (focusedEpisodeIndex() != episodeIndex) return@LaunchedEffect
            episodeKey = card.key
            if (card !is EpisodeRailEntry.Episode && season != null) gaps?.load(season.contentId)
            episodeRowState.animateScrollToItem((episodeIndex - 1).coerceAtLeast(0))
            if (currentEpisode != null) {
                appState.trace("episode-focus:season=${currentEpisode.seasonNumber}:episode=${currentEpisode.episodeNumber}:watched=${currentEpisode.userData?.played == true}")
            } else appState.trace("episode-unavailable:${card::class.simpleName}:index=$episodeIndex")
        }
    }

    if (showGap && gaps != null && card is EpisodeRailEntry.Gap && season != null) {
        UnavailableOptions(gaps, card.gap, season, item?.episodeLabels) {
            gaps.dismissRequestError()
            showGap = false
        }
        return
    }
    var options by remember { mutableStateOf<String?>(null) }
    trailer?.let { video ->
        YouTubeTrailer(appState, video) { trailer = null }
        return
    }
    if ((titleOptions || chaptersOpen) && bookProgress != null && item != null) {
        BookContents(appState, route, item, rows, similar == null, bookProgress, chaptersOpen) {
            chaptersOpen = false
            titleOptions = false
        }
        return
    }
    if (titleOptions && item != null) {
        TitleOptions(appState, item, libraryId, season, episodes, target.takeUnless { retry }, related, similar.orEmpty(), translation,
            onPreferencesChanged = ::preferencesChanged, onChanged = { titleOptions = false; reload++ }, onBack = { titleOptions = false })
        return
    }
    val selected = options?.let { id -> episodes.find { it.contentId == id } }
    if (options != null && selected == null && !episodesLoading) LaunchedEffect(options) { options = null }
    if (selected != null) {
        EpisodeOptions(appState, selected, item?.episodeLabels, libraryId, episodeTranslation, partId, { partId = it }, ::preferencesChanged, onSaved = {
            options = null
            reload++
        }, onBack = { options = null })
        return
    }

    RegisterTvInput { action ->
        if (action == TvAction.Back) {
            appState.back()
            return@RegisterTvInput
        }
        if (item == null) return@RegisterTvInput
        // A delayed row must not take focus back after the viewer has moved on.
        route.returnPoster = null
        if (action == TvAction.Options && hasOptions && zone != DetailZone.Episodes && zone != DetailZone.Posters) {
            titleOptions = true
            return@RegisterTvInput
        }
        // A move and its activation can arrive before the next frame.
        val focusedAction = focusedIndex()
        when (zone) {
            DetailZone.Overview -> when (action) {
                TvAction.Down -> zone = DetailZone.Actions
                TvAction.Select -> information = true
                TvAction.PlayPause -> selectAction(0)
                else -> Unit
            }
            DetailZone.Actions -> when (action) {
                TvAction.Up -> if (truncated) zone = DetailZone.Overview
                TvAction.Left -> actionKey = actions[(focusedAction - 1).coerceAtLeast(0)].key
                TvAction.Right -> actionKey = actions[(focusedAction + 1).coerceAtMost(actions.lastIndex)].key
                TvAction.Down -> when {
                    cast.isNotEmpty() -> zone = DetailZone.Cast
                    seasons.isNotEmpty() -> zone = DetailZone.Seasons
                    else -> browseDown()
                }
                TvAction.Select -> selectAction(focusedAction)
                TvAction.PlayPause -> selectAction(0)
                else -> Unit
            }
            DetailZone.Cast -> when (action) {
                TvAction.Left -> castIndex = (castIndex - 1).coerceAtLeast(0)
                TvAction.Right -> castIndex = (castIndex + 1).coerceAtMost(cast.lastIndex)
                TvAction.Up -> zone = DetailZone.Actions
                TvAction.Down -> when {
                    seasons.isNotEmpty() -> zone = DetailZone.Seasons
                    else -> browseDown()
                }
                TvAction.Select -> selectCast(castIndex)
                else -> Unit
            }
            DetailZone.Posters -> {
                val r = rows.indexOfFirst { it.kind == posterFocus?.row }
                val row = rows.getOrNull(r) ?: return@RegisterTvInput
                val index = row.index(posterFocus?.key, contentId)
                when (action) {
                    TvAction.Up -> browseUp(r - 1)
                    TvAction.Down -> browseDown(r + 1)
                    TvAction.Left -> if (index > 0) enterRow(row, row.keys[index - 1])
                    TvAction.Right -> if (index < row.keys.lastIndex) enterRow(row, row.keys[index + 1])
                    TvAction.Select, TvAction.PlayPause -> openPoster(row, index, action == TvAction.PlayPause)
                    else -> Unit
                }
            }
            DetailZone.Facts -> when (action) {
                TvAction.Up -> browseUp(rows.lastIndex)
                TvAction.Select -> information = true
                TvAction.PlayPause -> selectAction(0)
                else -> Unit
            }
            DetailZone.Seasons -> when (action) {
                TvAction.Left -> selectSeason(seasonIndex - 1)
                TvAction.Right -> selectSeason(seasonIndex + 1)
                TvAction.Up -> zone = if (cast.isEmpty()) DetailZone.Actions else DetailZone.Cast
                TvAction.Down, TvAction.Select -> when {
                    action == TvAction.Down && cards.isEmpty() && !episodesLoading && (rows.isNotEmpty() || facts.isNotEmpty()) -> browseDown()
                    episodesError != null -> reload++
                    cards.isNotEmpty() || episodesLoading -> {
                        choseEpisode = true
                        episodeKey = card?.key
                        zone = DetailZone.Episodes
                    }
                }
                TvAction.PlayPause -> selectAction(0)
                else -> Unit
            }
            DetailZone.Episodes -> {
                // Multiple presses can arrive between frames, including a move immediately followed by play.
                val index = focusedEpisodeIndex()
                val focusedCard = cards.getOrNull(index)
                val episode = (focusedCard as? EpisodeRailEntry.Episode)?.episode
                when (action) {
                    TvAction.Left -> moveEpisode(index, -1)
                    TvAction.Right -> moveEpisode(index, 1)
                    TvAction.Up -> zone = DetailZone.Seasons
                    TvAction.Down -> browseDown()
                    TvAction.SeekBack, TvAction.SeekForward -> episode?.partTabs(partId, spoilers)?.let {
                        partId = it.adjacentPart(action)
                    }
                    TvAction.Options -> if (focusedCard is EpisodeRailEntry.Gap) showGap = true else if (episode != null) {
                        options = episode.contentId
                        appState.trace("episode-options:season=${episode.seasonNumber}:episode=${episode.episodeNumber}")
                    }
                    TvAction.Select -> if (episodesError != null) reload++ else selectEpisode(index)
                    TvAction.PlayPause -> episode?.let { play(it, episodeResume(it)) }
                    else -> Unit
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(TvColors.Background).pointerInput(route) {
        // Let a click or scroll supersede a pending return just like controller input.
        awaitPointerEventScope {
            while (route.returnPoster != null) {
                val type = awaitPointerEvent(PointerEventPass.Initial).type
                if (type == PointerEventType.Press || type == PointerEventType.Scroll) route.returnPoster = null
            }
        }
    }) {
        when {
            display == null -> LoadingView("Loading details…")
            else -> DetailHero(
                item = display,
                bookProgress = bookProgress,
                preview = route.preview,
                showTitleArt = appState.viewing.titleArt.showTitleArt,
                titleHint = titleHint,
                hasEpisodeRail = hasEpisodeRail,
                seasons = seasons,
                seasonsError = seasonsError,
                selectedSeasonNumber = selectedSeasonNumber,
                cards = cards,
                episodesLoading = episodesLoading,
                episodesError = episodesError,
                zone = zone,
                truncated = item != null && truncated,
                onOverflow = { truncated = it },
                onRead = { information = true },
                actionIndex = focusedIndex(),
                actions = if (item == null) emptyList() else actions,
                versionLabel = selection?.takeIf { it.pinned }?.option?.label ?: edition?.label?.takeIf { multipleCuts },
                cast = cast,
                castIndex = castIndex,
                onSelectCast = ::selectCast,
                rows = rows,
                facts = facts,
                posterFocus = posterFocus.takeIf { zone == DetailZone.Posters },
                onSelectPoster = ::openPoster,
                seasonIndex = seasonIndex,
                episodeIndex = episodeIndex,
                partId = partId,
                onPart = { partId = it },
                episodeRowState = episodeRowState,
                onSelectAction = ::selectAction,
                onSelectSeason = ::selectSeason,
                onSelectEpisode = ::selectEpisode,
                onRetrySeasons = {
                    reload += 1
                },
            )
        }
        if (ratingOpen && item != null) {
            RatingDialog(appState, item, onSaved = { score ->
                detail = item.copy(userRating = score)
                ratingOpen = false
            }, onBack = { ratingOpen = false })
        }
    }
}

private fun EpisodeListItem.heading(labels: String?): String =
    listOfNotNull(label(labels), title?.trim()?.takeIf { it.isNotEmpty() }).joinToString("   ")

internal fun EpisodeListItem.description() =
    overview?.trim()?.takeIf { it.isNotEmpty() }?.markTranslation(machineTranslatedFields)

private fun EpisodeListItem.partTabs(partId: String?, spoilers: EpisodeSpoilerPrefs): EpisodeRange.PartTabs? {
    val hidden = spoilers.hidesOverview(EpisodeSpoilers.isUnwatched(userData))
    val index = spannedEpisodes.indexOfFirst { it.contentId == partId } + 1
    return EpisodeRange.partTabs(this, hidden, index)
}

@Composable
private fun EpisodePreview(
    entry: EpisodeRailEntry, series: ItemDetail, partId: String?, onPart: (String) -> Unit,
) {
    val labels = series.episodeLabels
    val spoilers = LocalSpoilers.current
    val tabs = (entry as? EpisodeRailEntry.Episode)?.episode?.partTabs(partId, spoilers)
    val (heading, description, facts) = when (entry) {
        is EpisodeRailEntry.Episode -> {
            val episode = EpisodeRange.foldedRow(entry.episode, partId) ?: entry.episode
            val showAge = LocalShowAdvisoryAge.current
            val metadata = buildList {
                airDateFact(episode.airDate, labels)?.let { add(it) }
                if (episode.runtime > 0) add(formatRuntime(episode.runtime))
                EpisodeRange.countOrNull(entry.episode)?.takeIf { it > 1 }?.let { add("$it episodes") }
                series.contentRating?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (showAge) series.advisoryAgeBadgeLabel()?.let { add(it) }
                series.titleRatings().forEach { add("${it.name} ${it.display}") }
            }.joinToString("  ·  ")
            val hidden = spoilers.hidesOverview(EpisodeSpoilers.isUnwatched(episode.userData))
            val text = if (hidden) "Description hidden until you start this episode."
                else episode.description() ?: "No episode description available."
            EpisodePreviewText(episode.heading(labels), text, metadata)
        }
        is EpisodeRailEntry.Gap -> {
            val gap = entry.gap
            // Unavailable episodes are always unwatched, even if a stale mark comes back.
            val text = if (spoilers.hidesOverview(true)) null else gap.episode.description()
            EpisodePreviewText(gap.episode.heading(labels), listOfNotNull(gap.availability(labels), text).joinToString("   ·   "))
        }
        is EpisodeRailEntry.Stack -> entry.run.preview()
        is EpisodeRailEntry.Fold -> entry.run.preview()
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text(heading, color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(840.dp))
            if (facts.isNotBlank()) {
                Text(facts, color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            // Reserve both lines so a longer description doesn't move the episode row.
            Text(description.replace('\n', ' '), color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(800.dp))
        }
        if (tabs != null) Row(
            Modifier.background(TvColors.Scrim, TvPillShape).padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            PromptText("{SeekBack}")
            EpisodeTabs(tabs, onPart, Modifier.widthIn(max = 254.dp))
            PromptText("{SeekForward}")
        }
    }
}

@Composable
private fun EpisodeOptions(
    appState: SiloAppState,
    episode: EpisodeListItem,
    labels: String?,
    libraryId: Int?,
    translation: TvOption?,
    partId: String?,
    onPart: (String) -> Unit,
    onPreferencesChanged: () -> Unit,
    onSaved: () -> Unit,
    onBack: () -> Unit,
) {
    val data = episode.userData ?: LeafItemUserData()
    val watched = !data.played
    val memberships = appState.mediaActions.memberships
    val favorite = MembershipPort.Kind.FAVORITE
    var starred by remember(episode.contentId) { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun readFavorite() {
        val result = memberships.read(episode.contentId, favorite)
        if (result is ApiResult.Success) {
            starred = result.data
            appState.trace("episode-favorite:$starred")
        } else error = result.displayError("Couldn't check Favorites.")
    }
    LaunchedEffect(episode.contentId) { readFavorite() }
    fun toggleFavorite() {
        if (saving) return
        val before = starred
        saving = true
        error = null
        appState.scope.launch {
            try {
                if (before == null) {
                    readFavorite()
                } else {
                    val intent = memberships.begin(episode.contentId, favorite, !before)
                    memberships.perform(intent)
                    if (memberships.confirmed(intent)) {
                        starred = !before
                        appState.trace("episode-favorite:$starred")
                    } else error = "Couldn't update Favorites. Try again."
                }
            } finally {
                saving = false
            }
        }
    }
    fun save() {
        if (saving) return
        saving = true
        error = null
        appState.scope.launch {
            val result = appState.mediaActions.setWatched(episode.contentId, watched)
            saving = false
            if (result is ApiResult.Success) {
                onSaved()
                appState.trace("episode-updated:season=${episode.seasonNumber}:episode=${episode.episodeNumber}:watched=$watched")
            } else {
                error = result.displayError("Couldn't update this episode.")
            }
        }
    }

    val title = episode.heading(labels)
    val focus = remember { mutableIntStateOf(0) }
    val spoilers = LocalSpoilers.current
    val hide = spoilers.hidesOverview(EpisodeSpoilers.isUnwatched(episode.userData))
    val shown = EpisodeRange.foldedRow(episode, partId) ?: episode
    val description = if (hide) null else shown.description()
    val tabs = episode.partTabs(partId, spoilers)
    var information by remember { mutableStateOf(false) }
    if (information) {
        InformationPage(if (tabs == null) shown.heading(labels) else shown.label(labels), description, buildList {
            airDateFact(shown.airDate, labels)?.let { add("Aired" to it) }
            if (episode.runtime > 0) add("Duration" to formatRuntime(episode.runtime))
        }, tabs, onPart) { information = false }
        return
    }
    var versions by remember { mutableStateOf(false) }
    if (versions) {
        Versions(appState, episode.contentId, libraryId, episode.label(labels), onPreferencesChanged) { versions = false }
        return
    }
    TvOptionList(
        title = title,
        focus = focus,
        items = listOfNotNull(
            TvOption(if (watched) "Mark watched" else "Mark unwatched", ::save),
            TvOption(when (starred) {
                true -> "Remove episode from Favorites"
                false -> "Add episode to Favorites"
                null -> if (error == null) "Checking Favorites…" else "Retry Favorites"
            }, ::toggleFavorite),
            TvOption("Play a version") { versions = true },
            if (tabs != null) TvOption("Episode descriptions") { information = true }
            else if (description != null) TvOption("Episode description") { information = true } else null,
            translation?.takeIf { !hide && !episode.pendingTranslationLanguage.isNullOrBlank() },
            TvOption("Back", onBack),
        ),
        onBack = onBack,
        hint = if (data.resumeSeconds() > 0) "Changing watched status clears this episode's resume point." else "{Select} Select     {Back} Back",
        busy = saving,
        error = error,
    )
}

// Keep the cover beside the description and leave the full width for the controls below.
@Composable
private fun ColumnScope.WithBookCover(
    item: ItemDetail,
    preview: ItemDetail?,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!isAudiobookItemType(item.type)) {
        content()
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(56.dp)) {
        Column(Modifier.weight(1f), content = content)
        BookCover(item.posterUrl, previewUrl = preview?.posterUrl)
    }
}

@Composable
private fun DetailHero(
    item: ItemDetail,
    bookProgress: BookProgress?,
    preview: ItemDetail?,
    showTitleArt: Boolean,
    titleHint: String?,
    hasEpisodeRail: Boolean,
    seasons: List<Season>,
    seasonsError: String?,
    selectedSeasonNumber: Int?,
    cards: List<EpisodeRailEntry>,
    episodesLoading: Boolean,
    episodesError: String?,
    zone: DetailZone,
    truncated: Boolean,
    onOverflow: (Boolean) -> Unit,
    onRead: () -> Unit,
    actionIndex: Int,
    actions: List<DetailAction>,
    versionLabel: String?,
    cast: List<CastMember>,
    castIndex: Int,
    onSelectCast: (Int) -> Unit,
    rows: List<DetailPosterRow>,
    facts: List<Pair<String, String>>,
    posterFocus: DetailPosterFocus?,
    onSelectPoster: (DetailPosterRow, Int) -> Unit,
    seasonIndex: Int,
    episodeIndex: Int,
    partId: String?,
    onPart: (String) -> Unit,
    episodeRowState: androidx.compose.foundation.lazy.LazyListState,
    onSelectAction: (Int) -> Unit,
    onSelectSeason: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onRetrySeasons: () -> Unit,
) {
    val spoilers = LocalSpoilers.current
    val unwatched = item.type == "episode" && EpisodeSpoilers.isUnwatched(item.userData)
    val book = isAudiobookItemType(item.type)
    val hero = item.seriesHeroBackdrop()
        ?: item.backdropUrl?.takeUnless { spoilers.hidesImage(unwatched, item.backdropIsEpisodeStill) }
            .artworkRef(item.backdropThumbhash)
        ?: item.posterUrl?.takeUnless { spoilers.hidesImage(unwatched, item.posterIsEpisodeStill) }
            .artworkRef(item.posterThumbhash)
    val previewUrl = preview?.backdropUrl ?: preview?.posterUrl
    val artwork = titleLogo(item.logoUrl.takeIf { showTitleArt })
    Box(Modifier.fillMaxSize()) {
        if (book) Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(TvColors.Background, Color(0xFF264448)))))
        else RemoteImage(
            url = hero?.url,
            thumbhash = hero?.thumbhash,
            previewUrl = previewUrl,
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
                val strings = LocalStrings.current
                val descriptionHint = if (zone == DetailZone.Actions && truncated) "{Up} Description      " else ""
                val activeRow = rows.firstOrNull { it.kind == posterFocus?.row }
                val browseHint = when {
                    zone != DetailZone.Episodes && !(zone == DetailZone.Actions && !hasEpisodeRail && cast.isEmpty()) -> ""
                    rows.isNotEmpty() -> "{Down} ${strings["nav_browse"]}      "
                    facts.isNotEmpty() -> "{Down} ${strings["detail_details"]}      "
                    else -> ""
                }
                val actionHint = when {
                    actions.isEmpty() -> null
                    zone == DetailZone.Overview -> "{Select} Read more      {Down} Actions"
                    zone == DetailZone.Facts -> "{Select} About this title"
                    zone == DetailZone.Episodes -> when (cards.getOrNull(episodeIndex)) {
                        null -> "{Up} Seasons"
                        is EpisodeRailEntry.Stack -> "{Select} Expand"
                        is EpisodeRailEntry.Fold -> "{Select} Collapse"
                        is EpisodeRailEntry.Gap -> "{Select} Availability"
                        else -> "{Options} Episode options"
                    }
                    zone == DetailZone.Cast -> when {
                        cast.getOrNull(castIndex)?.catalogId != null -> "{Select} View titles"
                        !cast.getOrNull(castIndex)?.name.isNullOrBlank() -> "{Select} Find titles"
                        else -> null
                    }
                    activeRow != null -> activeRow.prompt(activeRow.index(posterFocus?.key, item.contentId), item.contentId)
                    book -> "{Options} Explore book"
                    item.type in listOf("movie", "series", "episode") -> "{Options} ${strings["detail_moreOptions"]}"
                    else -> null
                }
                PromptText(
                    descriptionHint + browseHint + listOfNotNull(actionHint, "{Back} ${strings["common_back"]}").joinToString("      "),
                    color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            val previewEntry = if (zone == DetailZone.Episodes) cards.getOrNull(episodeIndex) else null
            val scroll = rememberScrollState()
            val heights = remember { mutableStateMapOf<DetailRow, Int>() }
            var factsHeight by remember(facts) { mutableIntStateOf(0) }
            if (previewEntry == null) {
                // Anchor the selected row even if other rows arrive later or the display changes.
                val selected = rows.indexOfFirst { it.kind == posterFocus?.row }
                val below = rows.drop(selected + 1).sumOf { heights[it.kind] ?: 0 } + factsHeight
                val target = when {
                    zone == DetailZone.Facts -> scroll.maxValue
                    selected >= 0 -> {
                        val height = heights[rows[selected].kind] ?: 0
                        scroll.maxValue - below + (scroll.viewportSize - height) / 2
                    }
                    zone == DetailZone.Episodes || zone == DetailZone.Seasons -> scroll.maxValue - below
                    else -> 0
                }.coerceIn(0, scroll.maxValue)
                LaunchedEffect(zone, target) {
                    if (scroll.maxValue != Int.MAX_VALUE) scroll.animateScrollTo(target)
                }
            }
            Column(
                Modifier.fillMaxWidth().weight(1f)
                    .then(if (previewEntry == null) Modifier.verticalScroll(scroll) else Modifier),
                verticalArrangement = Arrangement.Center,
            ) {
                WithBookCover(item, preview) {
                    Spacer(Modifier.height(if (previewEntry == null) 16.dp else 4.dp))
                    val title = (if (book) item.bookTitle() else item.title).ifBlank { titleHint ?: "" }
                    // Fit the series logo in the space left above the preview and rail, even with cast at 720p.
                    val titleBox = if (previewEntry == null) Modifier else Modifier.weight(1f, fill = false)
                    BoxWithConstraints(titleBox.height(if (showTitleArt && !item.logoUrl.isNullOrBlank()) 148.dp else 80.dp),
                        contentAlignment = Alignment.CenterStart) {
                        if (artwork != null) {
                            Image(artwork, contentDescription = title, modifier = Modifier.width(640.dp).fillMaxHeight(),
                                alignment = Alignment.CenterStart, contentScale = ContentScale.Fit)
                        } else {
                            val compact = maxHeight < 80.dp
                            Text(
                                text = title,
                                color = TvColors.OnSurface,
                                style = if (compact) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayMedium,
                                maxLines = if (compact) 1 else 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(if (compact) 1000.dp else 840.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(if (previewEntry == null) 10.dp else 6.dp))
                    if (previewEntry != null) {
                        EpisodePreview(previewEntry, item, partId, onPart)
                    } else {
                        val meta = metaLine(item, LocalShowAdvisoryAge.current, versionLabel)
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
                        val overview = item.overview?.takeUnless { spoilers.hidesOverview(unwatched) }?.trim().orEmpty()
                        if (overview.isNotEmpty()) {
                            val focused = zone == DetailZone.Overview
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = overview.replace('\n', ' ').markTranslation(item.machineTranslatedFields),
                                color = if (focused) TvColors.FocusedContent else TvColors.OnSurface.copy(alpha = 0.88f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                onTextLayout = { onOverflow(it.hasVisualOverflow) },
                                modifier = Modifier.width(800.dp).clip(TvCardShape)
                                    .background(if (focused) TvColors.FocusedContainer else Color.Transparent)
                                    .clickable(enabled = truncated, onClick = onRead)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    if (bookProgress != null) BookStatus(bookProgress)
                }
                val actionRow = rememberLazyListState()
                LaunchedEffect(actionIndex) {
                    if (actionIndex == 0) actionRow.scrollToItem(0)
                    else if (actionRow.layoutInfo.visibleItemsInfo.none {
                        it.index == actionIndex && it.offset >= 0 && it.offset + it.size <= actionRow.layoutInfo.viewportEndOffset
                    }) actionRow.animateScrollToItem(actionIndex - 1)
                }
                LazyRow(
                    state = actionRow,
                    contentPadding = PaddingValues(start = 6.dp, end = 6.dp,
                        top = if (previewEntry == null) 42.dp else 14.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (actions.isEmpty()) {
                        item {
                            Text("Loading…", color = TvColors.SecondaryText,
                                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 14.dp))
                        }
                    }
                    itemsIndexed(actions) { index, action ->
                        val focused = zone == DetailZone.Actions && actionIndex == index
                        Box {
                            TvActionButton(
                                label = action.label,
                                focused = focused,
                                progress = action.progress,
                                icon = if (action.icon == null) null else { tint ->
                                    if (action.icon == MediaGlyph.Star) {
                                        RatingStars(item.userRating, focused)
                                    } else {
                                        MediaIcon(action.icon, tint, Modifier.size(24.dp), action.tooltip,
                                            fill = if (action.filled) 1f else 0f)
                                    }
                                },
                                onClick = { onSelectAction(index) },
                            )
                            if (focused && action.tooltip != null) {
                                Text(
                                    action.tooltip, color = TvColors.OnSurface, style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.matchParentSize().wrapContentSize(unbounded = true)
                                        .offset(y = (-46).dp).widthIn(max = 480.dp).background(TvColors.SurfaceElevated, TvCardShape)
                                        .padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }

                if (cast.isNotEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    Text("Cast", color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
                    CastRow(cast, castIndex, zone == DetailZone.Cast, onSelectCast)
                }

                if (hasEpisodeRail) {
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
                        var positioned by remember { mutableStateOf(false) }
                        LaunchedEffect(seasonIndex, seasons) {
                            // Wait for measurement before deciding to scroll past Specials and early seasons.
                            val layout = snapshotFlow { seasonRowState.layoutInfo }
                                .first { it.visibleItemsInfo.isNotEmpty() }
                            val visible = layout.visibleItemsInfo.any {
                                it.index == seasonIndex && it.offset >= layout.viewportStartOffset &&
                                    it.offset + it.size <= layout.viewportEndOffset
                            }
                            if (!visible) {
                                val start = (seasonIndex - 1).coerceAtLeast(0)
                                if (positioned) seasonRowState.animateScrollToItem(start)
                                else seasonRowState.scrollToItem(start)
                            }
                            positioned = true
                        }
                        LazyRow(
                            state = seasonRowState,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            itemsIndexed(seasons, key = { _, season -> season.seasonNumber }) { index, season ->
                                val label = season.label()
                                TvPillButton(
                                    label = if (season.userData?.played == true) "$label  ·  Watched" else label,
                                    focused = zone == DetailZone.Seasons && seasonIndex == index,
                                    selected = season.seasonNumber == selectedSeasonNumber,
                                    onClick = { onSelectSeason(index) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    when {
                        episodesLoading -> {
                            Text("Loading episodes…", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
                        }
                        episodesError != null -> {
                            PromptText("$episodesError    {Select} Retry", color = TvColors.Error, style = MaterialTheme.typography.bodyMedium)
                        }
                        cards.isNotEmpty() -> {
                            LazyRow(
                                state = episodeRowState,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                itemsIndexed(cards, key = { _, entry -> entry.key }) { index, entry ->
                                    val focused = zone == DetailZone.Episodes && episodeIndex == index
                                    if (entry !is EpisodeRailEntry.Episode) {
                                        val owner = seasons.first { it.seasonNumber == entry.seasonNumber }
                                        UnavailableCard(entry, owner, item.posterUrl, item.episodeLabels, focused) { onSelectEpisode(index) }
                                        return@itemsIndexed
                                    }
                                    val episode = entry.episode
                                    val prefix = if (seasons.size > 1) "S${episode.seasonNumber} " else ""
                                    val label = episode.label(item.episodeLabels, prefix)
                                    val episodeTitle = "$label · ${episode.title ?: "Episode"}"
                                    val progress = episode.userData?.let { data ->
                                        val position = data.positionSeconds ?: return@let null
                                        val duration = data.durationSeconds ?: return@let null
                                        if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f).takeIf { it > 0.005f } else null
                                    }
                                    BackdropCard(
                                        title = episodeTitle,
                                        image = episode.stillUrl?.takeUnless {
                                            spoilers.hidesImage(EpisodeSpoilers.isUnwatched(episode.userData), episode.stillIsEpisodeStill)
                                        }.artworkRef(episode.stillThumbhash) ?: item.backdropUrl.artworkRef(item.backdropThumbhash),
                                        focused = focused,
                                        caption = listOfNotNull(
                                            episode.runtime.takeIf { it > 0 }?.let { "$it min" },
                                            EpisodeRange.countOrNull(episode)?.takeIf { it > 1 }?.let { "$it episodes" },
                                        ).joinToString("   ·   "),
                                        progress = progress,
                                        watched = episode.userData?.played == true,
                                        overlays = remember(episode) { OverlayDataExtractor.fromEpisode(episode) },
                                        fallbackLabel = label,
                                        width = 246.dp,
                                        onClick = { onSelectEpisode(index) },
                                    )
                                }
                            }
                        }
                        seasons.isNotEmpty() -> Text("No episodes in this season.", color = TvColors.SecondaryText)
                    }
                }
                if (previewEntry == null) for (row in rows) key(row.kind) {
                    val selected = posterFocus?.takeIf { it.row == row.kind }?.let { row.index(it.key, item.contentId) }
                    DetailPosters(row, item.contentId, hero, previewUrl, selected, Modifier.onSizeChanged { heights[row.kind] = it.height }) {
                        onSelectPoster(row, it)
                    }
                }
                if (previewEntry == null && facts.isNotEmpty()) {
                    DetailFacts(facts, zone == DetailZone.Facts, Modifier.onSizeChanged { factsHeight = it.height }, onRead)
                }
            }
        }
    }
}

@Composable
private fun CastRow(members: List<CastMember>, index: Int, focused: Boolean, onSelect: (Int) -> Unit) {
    val row = rememberLazyListState()
    LaunchedEffect(index) { row.animateScrollToItem((index - 1).coerceAtLeast(0)) }
    LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(top = 6.dp)) {
        itemsIndexed(members) { i, member ->
            val selected = focused && index == i
            Row(
                Modifier.width(268.dp).clip(TvCardShape)
                    .background(if (selected) TvColors.FocusedContainer else TvColors.Scrim.copy(alpha = 0.3f))
                    .clickable(enabled = member.catalogId != null || member.name.isNotBlank()) { onSelect(i) }.padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteImage(member.photoUrl, Modifier.size(72.dp).clip(CircleShape), fallbackLabel = personInitials(member.name),
                    thumbhash = member.photoThumbhash)
                Column {
                    Text(member.name, color = if (selected) TvColors.FocusedContent else TvColors.OnSurface,
                        style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    member.character?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = if (selected) TvColors.FocusedContent else TvColors.SecondaryText,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun metaLine(item: ItemDetail, showAdvisoryAge: Boolean, versionLabel: String?): String = buildList {
    if (item.userData?.played == true && item.type in listOf("movie", "series", "episode")) add("Watched")
    item.bookSeriesLine()?.let { add(it) }
    item.audiobook?.let { book ->
        fun people(names: List<String>): String? {
            val summary = AudiobookDetailFormatting.peopleSummary(names) ?: return null
            return if (summary.remaining == 0) AudiobookDetailFormatting.naturalJoin(summary.shown)
            else "${summary.shown.joinToString()} & ${summary.remaining} more"
        }
        people(book.authors.map { it.name })?.let { add(it) }
        people(book.narrators.map { it.name })?.let { add("Narrated by $it") }
    }
    val aired = if (item.type == "episode") detailDate(item.airDate) ?: detailDate(item.releaseDate) else null
    if (aired != null) add(aired) else if (item.year > 0) add(item.year.toString())
    item.contentRating?.takeIf { it.isNotBlank() }?.let { add(it) }
    if (showAdvisoryAge) item.advisoryAgeBadgeLabel()?.let { add(it) }
    if (item.type == "series") {
        item.seasonCount?.takeIf { it > 0 }?.let { add(if (it == 1) "1 season" else "$it seasons") }
    } else if (item.runtime > 0 && !isAudiobookItemType(item.type)) add(formatRuntime(item.runtime))
    if (item.genres.isNotEmpty()) add(item.genres.take(3).joinToString(", "))
    item.titleRatings().forEach { add("${it.name} ${it.display}") }
    (versionLabel ?: item.overlaySummary?.formatSummary())?.let { add(it) }
}.joinToString("  ·  ")

internal fun formatRuntime(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> h.toString() + "h " + m + "m"
        h > 0 -> h.toString() + "h"
        else -> m.toString() + "m"
    }
}
