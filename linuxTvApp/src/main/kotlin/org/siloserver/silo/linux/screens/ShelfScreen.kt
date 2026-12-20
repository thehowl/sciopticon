package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.catalog.filter.CatalogFilterQueryBuilder
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.AppRoute.Shelf
import org.siloserver.silo.linux.app.LocalCards
import org.siloserver.silo.linux.app.ShelfLink
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.groupedCount
import org.siloserver.silo.linux.app.titleCount
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.EpisodeLocation
import org.siloserver.silo.linux.ui.EmptyView
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.PosterCard
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.linux.ui.gridColumns
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.MediaItemUserState
import org.siloserver.silo.model.catalog.NotInterested
import org.siloserver.silo.model.catalog.CatalogBoxSet
import org.siloserver.silo.model.catalog.CatalogQueryGroup
import org.siloserver.silo.model.catalog.CatalogQueryRule
import org.siloserver.silo.model.catalog.CatalogResponse
import org.siloserver.silo.model.catalog.Person
import org.siloserver.silo.model.catalog.PersonWorksFilter
import org.siloserver.silo.model.catalog.boxSetCard
import org.siloserver.silo.model.catalog.boxSetNextMovie
import org.siloserver.silo.model.catalog.boxSetResumePosition
import org.siloserver.silo.model.catalog.heroFacts
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.playLabel
import org.siloserver.silo.model.catalog.personInitials
import org.siloserver.silo.model.catalog.personMetadataBadges
import org.siloserver.silo.model.catalog.personWorksCountLabel
import org.siloserver.silo.model.catalog.personWorksFiltersForTv
import org.siloserver.silo.model.navigation.MediaMode
import org.siloserver.silo.model.navigation.isAudiobookLikeLibraryType
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.section.SectionCollectionCard
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.apiv2.CatalogContinuationV2
import org.siloserver.silo.network.map
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.repository.searchPeopleResult
import org.siloserver.silo.viewmodel.CollectionsViewModel
import org.siloserver.silo.viewmodel.HomeDismissal
import org.siloserver.silo.viewmodel.detailSeed
import org.siloserver.silo.viewmodel.SectionBrowseArgs
import org.siloserver.silo.viewmodel.SectionBrowseViewModel
import org.siloserver.silo.viewmodel.progressDismissalKey

internal fun SiloAppState.openCollection(card: SectionCollectionCard) {
    if (card.isOpenable) navigate(Shelf.Collection(card.id, card.title, card.libraryIdInt, card.isUserCollection))
}

internal fun SiloAppState.openCard(item: BrowseItem, libraryId: Int?, play: Boolean = false) {
    val set = item.boxSetCard
    val episode = if (item.type == "episode") {
        EpisodeLocation.from(item.seriesId, item.seasonNumber, item.episodeNumber, item.contentId)
    } else null
    when {
        set != null -> navigate(Shelf.BoxSet(set.id, set.title, set.libraryId))
        play -> openPlayer(item.contentId, libraryId, titleHint = item.title, series = item.type == "series")
        episode != null -> openSeries(episode, libraryId, item.seriesTitle, detailSeed(item, episode.seriesId))
        else -> openDetail(item.contentId, libraryId, item.title, item.type, detailSeed(item, item.contentId))
    }
}

@Composable
internal fun posterColumns() = LocalCards.current.posterSize.gridColumns

private enum class PersonFocus { Biography, Filters, Titles }

@Composable
internal fun ShelfScreen(app: SiloAppState, page: Shelf) {
    val columns = posterColumns()
    val section = if (page is Shelf.Section && page.profileItems == null) remember(page) {
        val args = SectionBrowseArgs(page.id, page.title, page.libraryId, page.mediaScope)
        SectionBrowseViewModel(app.sectionRepository, args) { item ->
            when (page.progressMode) {
                MediaMode.Audio -> isAudiobookItemType(item.type)
                MediaMode.Video -> !isEbookLikeLibraryType(item.type) && !isAudiobookItemType(item.type)
                else -> !isEbookLikeLibraryType(item.type)
            }
        }
    } else null
    DisposableEffect(section) { onDispose { section?.viewModelScope?.cancel() } }
    val sectionState = section?.uiState?.collectAsState()?.value
    // Keep confirmed card changes across page loads without changing the catalog cursor.
    val changes = remember(page) { mutableStateMapOf<String, MediaItemUserState>() }
    val progress = page is Shelf.Section && page.sectionType.lowercase() in HomeDismissal.sectionTypes
    val generation = remember(page) { app.mediaActions.memberships.generation.value }
    val dismissed = remember(page) { mutableSetOf<String>() }
    val recommendations = page is Shelf.Section && page.sectionType.lowercase() in NotInterested.hidingSectionTypes
    fun List<BrowseItem>.updated() = mapNotNull { item ->
        val state = changes[item.contentId] ?: item.userState
        when {
            progress && item.progressDismissalKey in dismissed -> null
            recommendations && state?.notInterested == true -> null
            state == item.userState -> item
            else -> item.copy(userState = state)
        }
    }
    var items by remember { mutableStateOf(emptyList<BrowseItem>()) }
    var boxSet by remember { mutableStateOf<CatalogBoxSet?>(null) }
    var person by remember { mutableStateOf<Person?>(null) }
    var options by remember { mutableStateOf(false) }
    val mediaType = (page as? Shelf.Person)?.mediaType
    // Enter on the filters, but return from a title directly to its poster.
    var personFocus by remember(page) {
        mutableStateOf(if (page is Shelf.Person && page.returnContentId == null) PersonFocus.Filters else PersonFocus.Titles)
    }
    var filterKey by remember(page) { mutableStateOf(mediaType) }
    var readingBio by remember(page) { mutableStateOf(false) }
    var personTotal by remember(mediaType) { mutableStateOf<Int?>(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var cursor by remember { mutableStateOf<CatalogContinuationV2?>(null) }
    var attempt by remember { mutableStateOf(0) }
    val library = if (page is Shelf.Section) page.detailLibrary else page.libraryId
    val needsPage = page.focus >= items.size - 12
    fun focusedIndex() = page.focus.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    LaunchedEffect(items) {
        val id = page.returnContentId ?: return@LaunchedEffect
        val match = items.indexOfFirst { it.contentId == id }
        if (match >= 0) page.focus = match
        if (page.focus in items.indices) page.returnContentId = null
    }
    LaunchedEffect(page, mediaType, attempt, needsPage, cursor, sectionState) {
        if (sectionState != null) {
            loading = sectionState.isLoading
            items = sectionState.items.updated()
            error = (sectionState.error ?: sectionState.loadMoreError)?.toDisplayString()
            if (!loading && !sectionState.isLoadingMore && error == null && !sectionState.unavailable) {
                if (!sectionState.hasMore) page.focus = page.focus.coerceAtMost(items.lastIndex.coerceAtLeast(0))
                else if (page.focus >= items.size - 12) section.loadMore()
                app.trace("shelf-loaded:${page.title}:count=${items.size}")
            }
            return@LaunchedEffect
        }
        if (!needsPage || (!loading && cursor == null)) return@LaunchedEffect
        val result = when (page) {
            is Shelf.Similar -> ApiResult.Success(CatalogResponse(items = page.items, total = page.items.size))
            is Shelf.Books -> app.catalogRepository.browse(
                libraryId = page.libraryId, sort = "title", order = "asc", continuation = cursor, limit = 60,
                queryGroups = listOf(CatalogQueryGroup("all", listOf(CatalogQueryRule(page.index.field, "is", page.title)))),
            )
            is Shelf.Section -> if (page.returnContentId == null) {
                ApiResult.Success(CatalogResponse(items = requireNotNull(page.profileItems).updated()))
            } else {
                // A title menu or playback may have changed the profile's flags or row membership.
                // Re-read the customized row, never the underlying admin definition.
                val owner = app.sectionRepository.captureLibrarySectionAuthority()
                if (owner == null) ApiResult.Error(0, "identity_changed", "Choose a profile to see this section.")
                else app.sectionRepository.getLibrarySectionItems(requireNotNull(page.libraryId), page.id, owner).map {
                    CatalogResponse(items = it.items.profileCards(page.mediaScope).updated())
                }
            }
            is Shelf.Collection -> app.sectionRepository.getLibraryCollectionItems(
                page.id, cursor, libraryId = page.libraryId, mediaType = page.mediaScope,
                source = page.source, sort = page.filter.sort.field, order = page.filter.sort.order,
                queryGroups = CatalogFilterQueryBuilder.buildGroups(page.filter.facets),
                match = page.filter.facets.takeIf { it.hasActiveFilters }?.let(CatalogFilterQueryBuilder::matchParam),
            )
            is Shelf.Person -> {
                if (person == null && cursor == null) {
                    val response = app.catalogRepository.getPerson(page.id)
                    if (response is ApiResult.Success) person = response.data
                }
                app.catalogRepository.getPersonItems(page.id, mediaType, continuation = cursor, limit = 60)
            }
            is Shelf.BoxSet -> {
                app.awaitPlaybackStop()
                app.catalogRepository.getBoxSet(page.id, page.library).map {
                    boxSet = it.boxSet
                    CatalogResponse(items = it.items, total = it.items.size)
                }
            }
        }
        loading = false
        if (result is ApiResult.Success) {
            error = null
            val added = result.data.items.filterNot {
                isEbookLikeLibraryType(it.type) || page is Shelf.Person && !app.viewing.showAudio && isAudiobookItemType(it.type)
            }
            items = (items + added).distinctBy { it.contentId }
            cursor = result.data.continuation
            if (page is Shelf.Person && personTotal != null) {
                // A server total that includes books would overstate the visible list.
                if (added.size != result.data.items.size) personTotal = null
                else if (result.data.totalExact == true) personTotal = result.data.total
            }
            if (page is Shelf.Person && mediaType == null && cursor == null) {
                page.works = items.mapTo(mutableSetOf()) { it.type }
            }
            if (cursor == null) page.focus = page.focus.coerceAtMost(items.lastIndex.coerceAtLeast(0))
            app.trace("shelf-loaded:${page.title}:count=${items.size}")
        } else error = result.displayError("Couldn't open this page.")
        if (page is Shelf.Person && items.isEmpty() && personFocus == PersonFocus.Titles) {
            personFocus = PersonFocus.Filters
        }
    }
    fun actionCard() = if (page is Shelf.Section) items.getOrNull(focusedIndex())?.takeIf {
        NotInterested.canMark(it.type) || progress && HomeDismissal.of(it) != null
    } else null
    var menu by remember(page) { mutableStateOf<BrowseItem?>(null) }
    fun refreshCards() {
        items = items.updated()
        page.focus = page.focus.coerceAtMost(items.lastIndex.coerceAtLeast(0))
    }
    menu?.let { item ->
        val dismissal = if (progress) HomeDismissal.of(item)?.let { target ->
            CardDismissal(target.menuLabel) {
                val repo = app.sectionRepository
                val scope = repo.captureHomeAuthority() ?: return@CardDismissal false
                if (scope.identityGeneration != generation || item !in items) return@CardDismissal false
                val result = repo.dismissHomeItem(target.surface, item.contentId, target.anchor, scope)
                if (result !is ApiResult.Success || !repo.isHomeAuthorityCurrent(scope)) return@CardDismissal false
                // The next page can still contain another episode from the same show.
                dismissed += item.progressDismissalKey
                refreshCards()
                app.homeViewModel?.refreshFromRealtime()
                app.trace("shelf-dismissed:${target.surface}:count=${items.size}")
                true
            }
        } else null
        CardActions(app, item.contentId, item.type, item.title, item.userState, { menu = null }, dismissal) { updated ->
            changes[item.contentId] = updated
            refreshCards()
        }
        return
    }
    val bio = person?.bio?.trim()?.takeIf(String::isNotEmpty)
    val filters = if (page is Shelf.Person) personFilters(app, page) else emptyList()
    fun filterIndex() = filters.indexOfFirst { it.serverMediaType == filterKey }.coerceAtLeast(0)
    fun changeFilter(type: String?) {
        if (page !is Shelf.Person) return
        options = false
        filterKey = type
        personFocus = PersonFocus.Filters
        if (page.mediaType == type && error == null) return
        items = emptyList()
        page.focus = 0
        page.returnContentId = null
        cursor = null
        loading = true
        error = null
        page.mediaType = type
        attempt++
    }
    if (readingBio && bio != null) {
        InformationPage(person?.name ?: page.title, bio, emptyList()) { readingBio = false }
        return
    }
    if (options && page is Shelf.Person) {
        val choices = buildList {
            if (bio != null) add(TvOption("Biography") { readingBio = true })
            for (filter in filters) {
                val current = if (mediaType == filter.serverMediaType) "    ·    Selected" else ""
                add(TvOption(filter.title + current) { changeFilter(filter.serverMediaType) })
            }
        }
        TvOptionList(page.title, choices, { options = false }, "Choose which titles to show for this person.")
        return
    }
    val next = if (page is Shelf.BoxSet) boxSetNextMovie(items) else null
    val onPlay = page is Shelf.BoxSet && page.playFocused && next != null
    fun playNext() {
        next ?: return
        app.openPlayer(next.contentId, library, startPosition = next.boxSetResumePosition() ?: 0.0, titleHint = next.title)
    }
    fun select(i: Int, play: Boolean = false) {
        val item = items.getOrNull(i) ?: return
        if (page is Shelf.BoxSet) page.playFocused = false
        if (page is Shelf.Person) personFocus = PersonFocus.Titles
        page.focus = i
        page.returnContentId = item.contentId
        app.openCard(item, library, play)
    }
    RegisterTvInput { action ->
        val index = focusedIndex()
        when {
            action == TvAction.Back -> app.back()
            sectionState?.unavailable == true -> Unit
            action == TvAction.Options && page is Shelf.Collection && (error == null || items.isEmpty()) -> {
                val owner = app.libraries.firstOrNull { it.id == page.libraryId }
                app.navigate(AppRoute.LibraryOptions(page.title, owner, page))
            }
            action == TvAction.Options && page is Shelf.Person && (error == null || items.isEmpty()) -> options = true
            personFocus == PersonFocus.Biography && action != TvAction.Options -> when (action) {
                TvAction.Down -> personFocus = PersonFocus.Filters
                TvAction.Select -> readingBio = true
                else -> Unit
            }
            personFocus == PersonFocus.Filters && action != TvAction.Options -> when (action) {
                TvAction.Up -> if (bio != null) personFocus = PersonFocus.Biography
                TvAction.Down -> if (items.isNotEmpty()) personFocus = PersonFocus.Titles
                TvAction.Left, TvAction.Right -> {
                    val next = filterIndex() + if (action == TvAction.Left) -1 else 1
                    if (next in filters.indices) filterKey = filters[next].serverMediaType
                }
                TvAction.Select -> changeFilter(filters[filterIndex()].serverMediaType)
                TvAction.PlayPause -> select(index, play = true)
                else -> Unit
            }
            error != null && (action == TvAction.Options || (action == TvAction.Select && items.isEmpty())) -> {
                if (section != null) {
                    if (sectionState?.loadMoreError != null) section.loadMore() else section.retry()
                } else {
                    loading = items.isEmpty()
                    error = null
                    attempt++
                }
            }
            action == TvAction.Options -> menu = actionCard()
            onPlay -> when (action) {
                TvAction.Select, TvAction.PlayPause -> playNext()
                TvAction.Down -> page.playFocused = false
                else -> Unit
            }
            items.isNotEmpty() -> when (action) {
                TvAction.Select, TvAction.PlayPause -> select(index, action == TvAction.PlayPause)
                TvAction.Left -> if (index % columns > 0) page.focus = index - 1
                TvAction.Right -> if (index % columns < columns - 1 && index < items.lastIndex) page.focus = index + 1
                TvAction.Up -> when {
                    index >= columns -> page.focus = index - columns
                    page is Shelf.BoxSet -> page.playFocused = true
                    page is Shelf.Person -> {
                        filterKey = mediaType
                        personFocus = PersonFocus.Filters
                    }
                }
                TvAction.Down -> if (index / columns < items.lastIndex / columns) page.focus = (index + columns).coerceAtMost(items.lastIndex)
                else -> Unit
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (page is Shelf.Person) {
            val total = personTotal?.takeIf { cursor != null && it > items.size } ?: 0
            val count = personWorksCountLabel(total, items.size, cursor != null)?.toDisplayString()
            PersonHeader(page, person, bio, count, filters, filterIndex(), personFocus, ::changeFilter) {
                personFocus = PersonFocus.Biography
                readingBio = true
            }
        } else Text(page.title, color = TvColors.OnSurface, modifier = Modifier.padding(horizontal = 54.dp),
            style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        boxSet?.let { set ->
            Column(Modifier.padding(horizontal = 54.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(set.heroFacts().joinToString("    ·    ") { it.toDisplayString() }, color = TvColors.SecondaryText)
                set.overview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = TvColors.SecondaryText, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (next != null) {
                    TvActionButton(set.playLabel(next).toDisplayString(), onPlay, primary = true,
                        icon = { MediaIcon(MediaGlyph.Play, it, Modifier.size(22.dp)) }, onClick = ::playNext)
                }
            }
        }
        if (actionCard() != null && error == null) {
            PromptText("{Options} More", color = TvColors.SecondaryText, modifier = Modifier.padding(horizontal = 54.dp))
        }
        if (items.isNotEmpty()) error?.let {
            PromptText("$it   ·   {Options} Retry", color = TvColors.Error, modifier = Modifier.padding(horizontal = 54.dp))
        }
        if (page is Shelf.Collection && (error == null || items.isEmpty())) {
            val count = page.filter.facets.activeFacetCount
            val summary = if (count > 0) "    ·    $count active" else ""
            PromptText("{Options} Collection options    ·    ${page.filter.sort.label}$summary",
                color = TvColors.SecondaryText, modifier = Modifier.padding(horizontal = 54.dp))
        }
        when {
            sectionState?.unavailable == true -> EmptyView(MediaGlyph.Stack, "Section unavailable",
                "This section is no longer visible to your profile.    {Back} Go back")
            loading -> LoadingView()
            items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val hint = when {
                    error != null -> "$error   ·   {Select} Retry"
                    page is Shelf.Collection && page.filter.facets.hasActiveFilters -> "No matching titles.    {Options} Change filters"
                    else -> "No titles here yet."
                }
                PromptText(hint, color = TvColors.SecondaryText)
            }
            else -> CatalogGrid(items, focusedIndex(), !onPlay && personFocus == PersonFocus.Titles) { select(it) }
        }
    }
}

private fun personFilters(app: SiloAppState, page: Shelf.Person) = personWorksFiltersForTv().filter { filter ->
    val type = filter.serverMediaType
    when {
        type == null || type == page.mediaType -> true
        page.works?.contains(type) == false -> false
        type == "audiobook" -> app.viewing.showAudio && app.libraries.any { isAudiobookLikeLibraryType(it.type) }
        type == "music" -> app.libraries.any { it.type in setOf("music", "audio") }
        else -> true
    }
}

@Composable
private fun PersonHeader(
    page: Shelf.Person, person: Person?, bio: String?, count: String?, filters: List<PersonWorksFilter>,
    index: Int, focus: PersonFocus, select: (String?) -> Unit, read: () -> Unit,
) {
    Row(Modifier.padding(horizontal = 54.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(person?.photoUrl, Modifier.size(112.dp, 168.dp).clip(TvCardShape),
            fallbackLabel = personInitials(page.title), thumbhash = person?.photoThumbhash)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(person?.name ?: page.title, Modifier.padding(start = 10.dp), color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val badges = remember(person) { person?.let { personMetadataBadges(it, java.time.LocalDate.now().toString()) }
                .orEmpty().joinToString("    ·    ") { it.toDisplayString() } }
            if (badges.isNotBlank()) Text(badges, Modifier.padding(start = 10.dp), color = TvColors.SecondaryText,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (bio != null) {
                val active = focus == PersonFocus.Biography
                Text(bio.replace('\n', ' '), color = if (active) TvColors.FocusedContent else TvColors.SecondaryText,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clip(TvCardShape).background(if (active) TvColors.FocusedContainer else Color.Transparent)
                        .clickable(onClick = read).padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
    }
    Row(Modifier.padding(horizontal = 54.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Filmography", style = MaterialTheme.typography.headlineMedium, color = TvColors.OnSurface)
        if (count != null) Text(count, color = TvColors.SecondaryText)
        filters.forEachIndexed { i, filter ->
            TvPillButton(filter.title, focus == PersonFocus.Filters && i == index, { select(filter.serverMediaType) },
                selected = page.mediaType == filter.serverMediaType)
        }
        val hint = when {
            focus == PersonFocus.Biography -> "{Select} Read more"
            focus == PersonFocus.Filters && bio != null -> "{Up} Biography"
            bio != null -> "{Options} Biography and filters"
            else -> "{Options} Filter titles"
        }
        Spacer(Modifier.weight(1f))
        PromptText(hint, color = TvColors.SecondaryText)
    }
}

@Composable
internal fun CatalogGrid(
    items: List<BrowseItem>,
    index: Int,
    focused: Boolean,
    caption: (BrowseItem) -> String? = { it.caption() },
    onSelect: (Int) -> Unit,
) {
    val scroll = rememberLazyGridState()
    val columns = posterColumns()
    LaunchedEffect(index, items.size, columns) {
        if (items.isNotEmpty()) scroll.animateScrollToItem((index / columns * columns).coerceIn(0, items.lastIndex))
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = scroll,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 13.dp, bottom = 36.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        itemsIndexed(items, key = { _, item -> item.contentId }) { i, item ->
            PosterCard(
                title = item.cardTitle(),
                image = item.artwork(),
                mediaType = item.type,
                focused = focused && index == i,
                caption = caption(item),
                progress = item.progressFraction(),
                status = CardWatchStatus.of(item.userState),
                overlays = remember(item) { OverlayDataExtractor.fromBrowseItem(item) },
                onClick = { onSelect(i) },
            )
        }
    }
}

@Composable
internal fun ShelfLinks(app: SiloAppState, route: AppRoute.Links) {
    val columns = posterColumns()
    var links by remember { mutableStateOf(route.cards) }
    var loading by remember { mutableStateOf(links.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    val scroll = rememberLazyGridState()
    val books = route.books
    val personal = route.cards.isEmpty() && route.peopleQuery == null && books == null
    val collections = if (personal) remember(route, retry) { CollectionsViewModel(app.collectionRepository) } else null
    DisposableEffect(collections) { onDispose { collections?.viewModelScope?.cancel() } }
    val state = collections?.uiState?.collectAsState()?.value
    val groups = state?.sections?.takeIf { state.groups.isNotEmpty() }.orEmpty()
    // Null selects the whole list. The unnamed section has no server ID.
    val groupIndex = groups.indexOfFirst { it.groupId.orEmpty() == route.collectionGroup }
    val group = groups.getOrNull(groupIndex)
    var cursor by remember { mutableStateOf<CatalogContinuationV2?>(null) }
    val needsPage = books != null && route.focus >= links.size - 12
    LaunchedEffect(route, retry, needsPage, cursor, state, group) {
        if (state != null) {
            loading = state.isLoading
            error = state.error?.toDisplayString()
            if (loading || error != null) return@LaunchedEffect
            val entries = group?.collections ?: (state.sections.flatMap { it.collections } + state.collections).distinctBy { it.id }
            links = entries.map {
                val count = it.itemCount?.titleCount()
                ShelfLink(Shelf.Collection(it.id, it.name, null, true), it.posterUrl, count, it.posterThumbhash)
            }
            val previous = entries.indexOfFirst { it.id == route.returnCollection }
            route.focus = if (previous >= 0) previous else route.focus.coerceAtMost(links.lastIndex.coerceAtLeast(0))
            route.returnCollection = null
            app.trace("links-loaded:${route.title}:count=${links.size}:group=${groupIndex + 1}")
            return@LaunchedEffect
        }
        if (route.cards.isNotEmpty()) {
            app.trace("links-loaded:${route.title}:count=${links.size}")
            return@LaunchedEffect
        }
        if (books != null && (!needsPage || (!loading && cursor == null))) return@LaunchedEffect
        loading = cursor == null
        error = null
        var next: CatalogContinuationV2? = null
        val result = if (books != null) {
            app.catalogRepository.getAudiobookGroups(books.libraryId, books.field, continuation = cursor).map { response ->
                next = response.continuation
                response.groups.map { group ->
                    val count = if (group.itemCount == 1) "1 book" else "${group.itemCount.groupedCount()} books"
                    val progress = if (group.finishedCount > 0) " · ${group.finishedCount.groupedCount()} finished" else ""
                    ShelfLink(Shelf.Books(books, group.name), group.posterUrls.firstOrNull(), count + progress)
                }
            }
        } else {
            app.catalogRepository.searchPeopleResult(requireNotNull(route.peopleQuery), app.peopleMediaScopes()).map { people ->
                people.map { person -> ShelfLink(Shelf.Person(person.id, person.name), person.photoUrl, person.birthplace) }
            }
        }
        loading = false
        if (result is ApiResult.Success) {
            links = if (cursor == null) result.data else links + result.data
            cursor = next
            if (next == null) route.focus = route.focus.coerceAtMost(links.lastIndex.coerceAtLeast(0))
            app.trace("links-loaded:${route.title}:count=${links.size}")
        } else error = result.displayError()
    }
    val index = route.focus.coerceIn(0, links.lastIndex.coerceAtLeast(0))
    LaunchedEffect(index, links.size, columns) { if (links.isNotEmpty()) scroll.animateScrollToItem(index / columns * columns) }
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        EditCollections(app, (links.getOrNull(index)?.page as? Shelf.Collection)?.id, onDone = {
            editing = false
            route.collectionGroup = null
            route.returnCollection = (links.getOrNull(index)?.page as? Shelf.Collection)?.id
            retry++
        }, onBack = { editing = false })
        return
    }
    fun select(i: Int) {
        route.focus = i
        if (personal) route.returnCollection = (links[i].page as Shelf.Collection).id
        app.navigate(links[i].page)
    }
    RegisterTvInput { action ->
        when {
            action == TvAction.Back -> app.back()
            personal && loading -> Unit
            groups.isNotEmpty() && (action == TvAction.SeekForward || action == TvAction.SeekBack) -> {
                val delta = if (action == TvAction.SeekForward) 1 else -1
                val next = (groupIndex + 1 + delta).mod(groups.size + 1) - 1
                route.collectionGroup = groups.getOrNull(next)?.let { it.groupId.orEmpty() }
                route.focus = 0
            }
            error != null && (action == TvAction.Options || action == TvAction.Select && links.isEmpty()) -> {
                loading = links.isEmpty()
                retry++
            }
            personal && !loading && error == null &&
                (action == TvAction.Options || action == TvAction.Select && links.isEmpty()) -> editing = true
            links.isNotEmpty() -> when (action) {
                TvAction.Select -> select(index)
                TvAction.Left -> if (index % columns > 0) route.focus = index - 1
                TvAction.Right -> if (index < links.lastIndex && index % columns < columns - 1) route.focus = index + 1
                TvAction.Up -> if (index >= columns) route.focus = index - columns
                TvAction.Down -> if (index / columns < links.lastIndex / columns) route.focus = (index + columns).coerceAtMost(links.lastIndex)
                else -> Unit
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(top = 34.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(route.title, modifier = Modifier.padding(horizontal = 54.dp), color = TvColors.OnSurface,
            style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (personal && error == null && !loading) {
            if (groups.isNotEmpty()) {
                Row(Modifier.padding(horizontal = 54.dp), verticalAlignment = Alignment.CenterVertically) {
                    PromptText("{SeekBack}  ")
                    Text(group?.title?.toDisplayString() ?: "All collections", color = TvColors.OnSurface,
                        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    PromptText("  {SeekForward}")
                }
            }
            PromptText(if (links.isEmpty()) "{Select} Create a collection    ·    {Back} Back"
                else "{Select} Open    ·    {Options} Manage collections    ·    {Back} Back",
                color = TvColors.SecondaryText, modifier = Modifier.padding(horizontal = 54.dp))
        }
        if (links.isNotEmpty() && error != null) {
            PromptText("$error    ·    {Options} Retry", color = TvColors.Error, modifier = Modifier.padding(horizontal = 54.dp))
        }
        when {
            loading -> LoadingView()
            links.isEmpty() && books != null && error == null -> EmptyView(MediaGlyph.Stack, "No ${route.title.lowercase()} found",
                "Check the audiobook metadata or choose another library.")
            links.isEmpty() && error == null && group != null -> EmptyView(MediaGlyph.Stack, "This group is empty",
                "{SeekBack}{SeekForward} Choose another group")
            links.isEmpty() && error == null && personal -> EmptyView(MediaGlyph.Stack, "Create your first collection",
                "Add movies and series from My collections in title options.")
            links.isEmpty() && error == null && route.peopleQuery != null -> EmptyView(MediaGlyph.Compass, "No matching people",
                "Try another name or media type. Your server needs to support people search by media type.")
            links.isEmpty() -> PromptText(error?.let { "$it   ·   {Select} Retry" } ?: "No matching titles.",
                color = TvColors.SecondaryText, modifier = Modifier.padding(horizontal = 54.dp))
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(columns), state = scroll,
                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                itemsIndexed(links) { i, link ->
                    PosterCard(link.page.title, link.poster.artworkRef(link.thumbhash), i == index,
                        mediaType = if (link.page is Shelf.Books) "audiobook" else null,
                        caption = link.caption, onClick = { select(i) })
                }
            }
        }
    }
}
