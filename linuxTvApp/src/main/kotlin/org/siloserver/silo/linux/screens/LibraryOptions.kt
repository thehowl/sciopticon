package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import org.siloserver.silo.catalog.matchesLibraryMediaScope
import org.siloserver.silo.catalog.scopeLibrarySection
import org.siloserver.silo.catalog.filter.BrowseFacetMediaType
import org.siloserver.silo.catalog.filter.CatalogFacet
import org.siloserver.silo.catalog.filter.CatalogFilterState
import org.siloserver.silo.catalog.filter.facetOptionPairs
import org.siloserver.silo.catalog.sort.CatalogSortField
import org.siloserver.silo.catalog.sort.CatalogSortRelevance
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.BookIndex
import org.siloserver.silo.linux.app.LibraryFilter
import org.siloserver.silo.linux.app.LibrarySort
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.ShelfLink
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.titleCount
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.OptionPanel
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.CatalogFiltersResponse
import org.siloserver.silo.model.navigation.isAudiobookLikeLibraryType
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.section.LibraryCollection
import org.siloserver.silo.model.section.LibraryCollectionsResponse
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.model.shuffle.ShuffleScopeKind
import org.siloserver.silo.model.shuffle.isShuffleLibraryType
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.SiloJson
import org.siloserver.silo.network.isAccessRefusal
import org.siloserver.silo.network.apiv2.CatalogFacetMatchesV2
import org.siloserver.silo.repository.SectionRepository
import org.siloserver.silo.viewmodel.ProgressDismissals
import org.siloserver.silo.viewmodel.RecommendationMembershipRead

private fun LibraryCollection.link(library: Int?, mediaScope: String?): ShelfLink {
    val page = AppRoute.Shelf.Collection(id, name, library, kind == "user_collections", mediaScope)
    val caption = itemCount?.takeIf { mediaScope == null }?.titleCount()
    return ShelfLink(page, posterUrl, caption, posterThumbhash)
}

private fun LibraryCollectionsResponse.menus(library: Int, mediaScope: String?): List<AppRoute.Links> {
    fun cards(title: String, entries: List<LibraryCollection>) =
        AppRoute.Links(title, entries.map { it.link(library, mediaScope) })

    if (groups.isEmpty() && ungrouped == null) {
        return if (collections.isEmpty()) emptyList() else listOf(cards("Collections", collections))
    }
    val ordered = groups.filter { it.collections.isNotEmpty() }.map {
        it.sortOrder to cards(it.name.ifBlank { "Collections" }, it.collections)
    }.toMutableList()
    ungrouped?.takeIf { it.collections.isNotEmpty() }?.let {
        ordered += it.sortOrder to cards(if (ordered.isEmpty()) "Collections" else "Other collections", it.collections)
    }
    return ordered.sortedBy { it.first }.map { it.second }
}

private suspend fun SectionRepository.visibleRows(
    rows: List<ResolvedSection>, library: Int, mediaScope: String?, owner: AuthScopeSnapshot, onError: (String) -> Unit,
): List<ResolvedSection> = coroutineScope {
    val permits = Semaphore(3)
    rows.map { original ->
        async {
            permits.withPermit {
                var row = original
                if (!row.isCollectionRow && row.items.isEmpty() && row.totalCount > 0) {
                    val loaded = getLibrarySectionItems(library, row.id, owner)
                    if (loaded is ApiResult.Success) row = loaded.data.section ?: row
                    else onError(loaded.displayError())
                }
                if (row.isCollectionRow) {
                    // This page opens server collections in the selected library's scope.
                    val cards = row.collections.filter { it.isUserCollection || it.libraryIdInt == library }.distinctBy { it.rowKey }
                    return@withPermit row.copy(collections = cards).takeIf { it.hasCards }
                }
                if (row.items.isEmpty()) return@withPermit null
                if (mediaScope == null || row.customized || row.isCustom || row.featured) {
                    val visible = row.items.filter { matchesLibraryMediaScope(it.type, mediaScope) && !isEbookLikeLibraryType(it.type) }
                    return@withPermit row.copy(items = visible).takeIf { it.hasCards }
                }
                // A section source rejects type overlays. A matching title
                // may first appear after the inline slice, several pages in.
                val refill = scopeLibrarySection(row, mediaScope) { cursor ->
                    currentCoroutineContext().ensureActive()
                    getLibrarySectionCatalogItems(library, row.id, owner, cursor)
                }
                if (refill.incomplete) onError("Some rows may be incomplete.")
                refill.section.takeIf { it.hasCards || refill.incomplete }
            }
        }
    }.awaitAll().filterNotNull()
}

internal fun List<SectionItem>.profileCards(mediaScope: String?): List<BrowseItem> =
    filter { matchesLibraryMediaScope(it.type, mediaScope) && !isEbookLikeLibraryType(it.type) }
        .map { SiloJson.decodeFromJsonElement<BrowseItem>(SiloJson.encodeToJsonElement(it)) }

internal fun ResolvedSection.destination(library: Int, mediaScope: String?): AppRoute {
    if (isCollectionRow) {
        return AppRoute.Links(title, collections.map {
            it.toLibraryCollection().link(library, mediaScope)
        })
    }
    // Paging a customized row would silently switch to the admin definition.
    val profileItems = if (customized || isCustom) items.profileCards(mediaScope) else null
    return AppRoute.Shelf.Section(id, title, library, mediaScope = mediaScope, profileItems = profileItems, sectionType = sectionType)
}

internal class LibraryRows(
    val owner: AuthScopeSnapshot,
    private val source: List<ResolvedSection>,
    val membership: RecommendationMembershipRead,
    private val dismissals: ProgressDismissals,
) {
    var sections by mutableStateOf(dismissals.applyTo(source))
        private set

    fun dismissed(item: SectionItem) {
        dismissals.confirm(item)
        sections = dismissals.applyTo(source)
    }
}

@Composable
internal fun LibraryOptions(app: SiloAppState, route: AppRoute.LibraryOptions) {
    val strings = LocalStrings.current
    val library = route.library
    val collection = route.collection
    if (library != null && collection == null && app.librariesFor(app.selectedTab).none { it.id == library.id }) {
        LaunchedEffect(route) { app.back() }
        return
    }
    val audio = isAudiobookLikeLibraryType(library?.type)
    val scope = when (app.selectedTab) {
        ShellTab.Movies -> "movie"
        ShellTab.Shows -> "series"
        else -> null
    }
    val mediaScope = if (collection != null) collection.mediaScope else scope.takeIf { library?.type == "mixed" }
    var filter by remember { mutableStateOf(collection?.filter ?: app.libraryFilter(route.filterId)) }
    var facets by remember { mutableStateOf(CatalogFiltersResponse()) }
    var layout by remember { mutableStateOf<LibraryRows?>(null) }
    var rowError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadedOptions by remember { mutableStateOf(false) }
    var collections by remember { mutableStateOf(emptyList<AppRoute.Links>()) }
    var optionsError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(route, retry) {
        loadedOptions = false
        optionsError = null
        val filters = app.catalogRepository.getFilters(library?.id.takeIf { collection == null }, includeTechnical = !audio,
            source = route.source, collectionId = collection?.id)
        if (filters is ApiResult.Success) facets = filters.data else optionsError = filters.displayError()
        if (collection != null) {
            app.trace("collection-options:${collection.source}:ok=${optionsError == null}")
            return@LaunchedEffect
        }
        if (library == null) {
            app.trace("personal-filters:${route.source}:ok=${optionsError == null}")
            return@LaunchedEffect
        }
        val groups = app.sectionRepository.getLibraryCollectionsGrouped(library.id)
        if (groups is ApiResult.Success) collections = groups.data.menus(library.id, mediaScope) else optionsError = groups.displayError()
        loadedOptions = true
    }
    val sections = remember(layout?.sections, strings) { layout?.sections.orEmpty().map(strings::localized) }
    val error = rowError ?: optionsError
    if (library != null && collection == null) {
        val focused = LocalWindowInfo.current.isWindowFocused
        var refresh by remember { mutableIntStateOf(0) }
        // The list and Recommended share one read, including missing rows and
        // mixed-library refills. Keep focus and confirmed removals across navigation.
        LaunchedEffect(route, retry, refresh, focused) {
            if (!focused) return@LaunchedEffect
            app.awaitPlaybackStop()
            val repo = app.sectionRepository
            val memberships = app.mediaActions.memberships
            app.homeRealtime.refreshSignals.onStart { emit(Unit) }.collectLatest {
                loading = true
                rowError = null
                val owner = repo.captureLibrarySectionAuthority()
                if (layout?.owner != owner) layout = null
                if (route.dismissals?.generation != owner?.identityGeneration) route.dismissals = null
                if (owner == null) {
                    rowError = "Choose a profile to see this library."
                    loading = false
                    return@collectLatest
                }
                var witnesses = memberships.readWitnesses()
                val rows = repo.getLibrarySections(library.id, owner) { witnesses = emptySet() }
                currentCoroutineContext().ensureActive()
                if (rows is ApiResult.Success) {
                    var partial: String? = null
                    val visible = repo.visibleRows(rows.data.sections, library.id, mediaScope, owner) { partial = it }
                    if (repo.isLibrarySectionAuthorityCurrent(owner)) {
                        currentCoroutineContext().ensureActive()
                        val read = RecommendationMembershipRead(owner.identityGeneration, witnesses)
                        val dismissals = route.dismissals ?: ProgressDismissals(owner.identityGeneration).also { route.dismissals = it }
                        layout = LibraryRows(owner, visible, read, dismissals)
                        rowError = partial
                    } else layout = null
                } else {
                    if (rows.isAccessRefusal() || !repo.isLibrarySectionAuthorityCurrent(owner)) {
                        layout = null
                        route.dismissals = null
                    }
                    rowError = if (rows.isAccessRefusal()) "This library is unavailable to this profile."
                        else rows.displayError()
                }
                loading = false
            }
        }
        LaunchedEffect(loading, loadedOptions) {
            if (!loading && loadedOptions) {
                val count = collections.sumOf { it.cards.size }
                app.trace("library-options:sections=${sections.size}:collections=$count:filters=${filter.facets.activeFacetCount}")
            }
        }
        if (route.recommended) {
            LibraryRecommendations(app, route, mediaScope, layout, loading, rowError,
                onDismissed = { layout?.dismissed(it) }, refresh = { refresh++ })
            return
        }
    }
    var editing by remember { mutableStateOf(false) }
    val relevance = if (library == null) CatalogSortRelevance.Any else CatalogSortRelevance.forLibrary(library.type, scope)
    LaunchedEffect(route) { app.ratingSources.refresh() }
    val sources by app.ratingSources.shown.collectAsState()
    val sorts = CatalogSortField.options(relevance, route.source == null, sources, filter.sort.key)
    var sorting by remember { mutableStateOf(false) }
    if (sorting) {
        val entries = listOf(LibrarySort.Default) + sorts.map { LibrarySort(it) }
        val selected = entries.indexOfFirst { it.key == filter.sort.key }
        val choices = entries.mapIndexed { i, sort ->
            val title = strings.sortTitle(sort.key)
            val label = when {
                i != selected -> title
                sort.key == null -> "$title    ·    ${strings["settings_menu_selected"]}"
                else -> "$title    ·    ${strings.sortDirection(sort.key.directionStyle, filter.sort.order == "asc")}"
            }
            TvOption(label) {
                val next = if (i == selected && sort.key != null) sort.copy(reversed = !filter.sort.reversed) else sort
                filter = filter.copy(sort = next)
                sorting = false
            }
        }
        TvOptionList(strings["library_sortBy"], choices, { sorting = false },
            "Choose a field. Select it again to reverse the order.", focus = remember { mutableIntStateOf(selected) })
        return
    }
    if (editing) {
        val type = if (audio) BrowseFacetMediaType.Audiobook else BrowseFacetMediaType.Video
        LibraryFacets(app, type, facets, filter.facets, { filter = filter.copy(facets = it) }) { editing = false }
        return
    }
    val shuffle = rememberShuffle(app)
    val kind = when (collection?.personal) {
        true -> ShuffleScopeKind.USER_COLLECTION
        false -> ShuffleScopeKind.LIBRARY_COLLECTION
        null -> ShuffleScopeKind.LIBRARY
    }
    val shuffleId = collection?.id ?: library?.takeIf { isShuffleLibraryType(it.type) }?.id?.toString()
    // Shuffle operates on the entire source, even from a media-specific tab.
    val canShuffle = mediaScope == null && shuffleId != null && shuffle.supports(kind)
    val bookIndexes = if (audio && collection == null) listOf(
        strings["detail_audiobook_authors"] to "author",
        strings["menu_section_bookSeries"] to "series",
        strings["detail_audiobook_narrators"] to "narrator",
    ) else emptyList()
    val kinds = if (library == null && collection == null) app.searchKinds else emptyList()
    val mediaRow = if (kinds.size > 1) 3 else -1
    val applyRow = if (mediaRow >= 0) 4 else 3
    val preserveRow = if (library != null && collection == null) applyRow + 2 else -1
    var preserve by remember(route) { mutableStateOf(app.preservesFilters(route.filterId)) }
    val firstExtra = applyRow + 2 + if (preserveRow >= 0) 1 else 0
    val shuffleIndex = firstExtra + bookIndexes.size
    val firstSection = shuffleIndex + if (canShuffle) 1 else 0
    val firstCollection = firstSection + sections.size
    val labels = buildList {
        add("${strings["library_sort"]}    ·    ${filter.sort.label(strings)}")
        val count = filter.facets.activeFacetCount
        add("${strings["filters_eyebrowList"]}    ·    " + if (count > 0) "$count" else strings["search_filter_all"])
        add("${strings["filters_match"]}    ·    ${strings[if (filter.facets.matchAll) "filters_matchAll" else "filters_matchAny"]}")
        if (mediaRow >= 0) add("${strings["personal_mediaType"]}    ·    ${strings[filter.kind.labelKey]}")
        add(strings["curation_apply"])
        add(strings["filters_reset"])
        if (preserveRow >= 0) add("${strings["filters_preserve"]}    ·    ${strings[if (preserve) "settings_on" else "settings_off"]}")
        bookIndexes.forEach { add(it.first) }
        if (canShuffle) add(if (collection != null) "Shuffle entire collection" else "Shuffle entire library")
        sections.forEach { add(it.title) }
        collections.forEach {
            val label = it.cards.singleOrNull()?.page?.title ?: "${it.cards.size} collections"
            add("${it.title}    ·    $label")
        }
        if (error != null) add(strings["common_retry"])
    }
    fun focusedIndex() = route.focus.coerceIn(0, labels.lastIndex)
    fun step(i: Int, delta: Int) {
        if (i == preserveRow) {
            preserve = !preserve
            app.saveLibraryFilter(route.filterId, filter, preserve)
            app.trace("preserve-filters:$preserve")
            return
        }
        filter = when (i) {
            0 -> {
                val choices = listOf(LibrarySort.Default) + sorts.flatMap { listOf(LibrarySort(it), LibrarySort(it, true)) }
                filter.copy(sort = choices[(choices.indexOf(filter.sort) + delta).mod(choices.size)])
            }
            2 -> filter.copy(facets = filter.facets.copy(matchAll = !filter.facets.matchAll))
            mediaRow -> filter.copy(kind = kinds[(kinds.indexOf(filter.kind) + delta).mod(kinds.size)])
            else -> filter
        }
    }
    fun save(value: LibraryFilter) {
        if (collection == null) app.saveLibraryFilter(route.filterId, value)
        else if (collection.filter != value) {
            collection.filter = value
            collection.focus = 0
        }
    }
    fun finish(value: LibraryFilter = filter) {
        save(value)
        app.back()
    }
    fun recommended() {
        if (library == null || collection != null || shuffle.starting) return
        save(filter)
        route.recommended = true
    }
    fun select(i: Int) {
        if (shuffle.starting) return
        route.focus = i
        when (i) {
            0 -> sorting = true
            2, mediaRow, preserveRow -> step(i, 1)
            1 -> editing = true
            applyRow -> finish()
            applyRow + 1 -> finish(LibraryFilter())
            else -> {
                if (i == shuffleIndex && canShuffle) {
                    save(filter)
                    shuffle.play(kind, requireNotNull(shuffleId), collection?.libraryId ?: library?.id)
                    return
                }
                if (library == null || collection != null) {
                    retry++
                    return
                }
                bookIndexes.getOrNull(i - firstExtra)?.let { (title, field) ->
                    app.saveLibraryFilter(route.filterId, filter)
                    app.navigate(AppRoute.Links(title, books = BookIndex(library.id, field)))
                    return
                }
                val section = sections.getOrNull(i - firstSection)
                val menu = collections.getOrNull(i - firstCollection)
                val destination = section?.destination(library.id, mediaScope) ?: menu?.cards?.singleOrNull()?.page ?: menu
                if (destination == null) retry++ else {
                    save(filter)
                    app.navigate(destination)
                }
            }
        }
    }
    RegisterTvInput { action ->
        val selected = focusedIndex()
        when (action) {
            TvAction.Up -> route.focus = (selected - 1).coerceAtLeast(0)
            TvAction.Down -> route.focus = (selected + 1).coerceAtMost(labels.lastIndex)
            TvAction.Left -> step(selected, -1)
            TvAction.Right -> step(selected, 1)
            TvAction.Select -> select(selected)
            TvAction.PlayPause -> recommended()
            TvAction.Back -> finish()
            else -> Unit
        }
    }
    val selected = focusedIndex()
    val hint = when {
        shuffle.starting -> "Starting shuffle…"
        selected in firstSection until firstCollection ->
            "{Select} Open section\n{Back} Apply and go back\n\nEdit rows in Settings → Home and library rows."
        selected - firstCollection in collections.indices -> "{Select} Open\n{Back} Apply and go back"
        selected == preserveRow -> "Turn off to clear the saved choices for this library. Current filters stay until you change profiles or quit.\n{Select} Change"
        else -> "{Left}{Right} Change value\n{Select} Choose\n{Back} Apply and go back"
    }
    val heading = when (route.source) {
        "watchlist" -> strings["menu_watchlist"]
        "favorites" -> strings["menu_favorites"]
        else -> route.title
    }
    OptionPanel(heading, hint, shuffle.error ?: error, labels, selected, ::select, heading = { i ->
        when {
            i == firstSection && sections.isNotEmpty() -> strings["library_page_a11ySections"]
            i == firstCollection && collections.isNotEmpty() -> strings["library_collections"]
            else -> null
        }
    }, preview = {
        if (library != null && collection == null) {
            TvActionButton("{PlayPause} ${strings["library_recommended"]}", focused = false, onClick = ::recommended)
        }
    })
}

@Composable
private fun LibraryFacets(
    app: SiloAppState,
    type: BrowseFacetMediaType,
    options: CatalogFiltersResponse,
    filters: CatalogFilterState,
    update: (CatalogFilterState) -> Unit,
    close: () -> Unit,
) {
    val strings = LocalStrings.current
    val focus = remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf<CatalogFacet?>(null) }
    val choices = remember(type, options) {
        CatalogFacet.available(type).associateWith { facet -> facetOptionPairs(facet, options).map { it.first } }
    }
    val facet = active
    if (facet != null) {
        val values = filters.valuesFor(facet)
        val field = when (facet) {
            CatalogFacet.Author -> "author"
            CatalogFacet.Narrator -> "narrator"
            CatalogFacet.SeriesName -> "series"
            else -> null
        }
        val scope = options.facetScope
        var editing by remember { mutableStateOf(false) }
        var query by remember(facet, scope) { mutableStateOf("") }
        var retry by remember { mutableIntStateOf(0) }
        var result by remember(query, retry) { mutableStateOf<ApiResult<CatalogFacetMatchesV2>?>(null) }
        LaunchedEffect(query, retry, scope) {
            if (query.isNotBlank() && field != null && scope != null) {
                val response = app.catalogRepository.searchFacet(scope, field, query)
                result = response
                app.trace("filter-search:$field:ok=${response is ApiResult.Success}")
            }
        }
        val initial = (choices.getValue(facet) + values).distinct()
        val matches = (result as? ApiResult.Success)?.data
        val failed = result != null && matches == null
        val visible = when {
            query.isEmpty() -> initial
            matches != null -> matches.matches
            failed || scope == null -> initial.filter { it.startsWith(query, ignoreCase = true) }
            else -> emptyList()
        }
        val selected = "    ·    ${strings["settings_menu_selected"]}"
        val title = strings.facetName(facet)
        val rows = buildList {
            add(TvOption(strings["filters_all"] + if (values.isEmpty()) selected else "") {
                update(filters.clear(facet))
                active = null
            })
            if (field != null) add(TvOption(if (query.isEmpty()) strings["filters_searchByPrefix"]
                else "${strings["topBar_search"]}    ·    $query") { editing = true })
            if (failed) add(TvOption(strings["common_retry"]) { retry++ })
            for (value in visible) {
                val label = strings.facetValue(facet, value) + if (value in values) selected else ""
                add(TvOption(label) {
                    update(filters.toggle(facet, value))
                    if (facet == CatalogFacet.WatchStatus) active = null
                })
            }
            if (query.isNotEmpty()) add(TvOption(strings["search_clear"]) { query = "" })
        }
        val hint = when {
            query.isEmpty() -> "{Select} ${strings["detail_picker_select"]}     {Back} ${strings["common_done"]}"
            failed || scope == null -> strings["filters_limitedList"]
            matches == null -> strings["search_searching"]
            matches.hasMore -> strings["filters_moreMatches"]
            visible.isEmpty() -> strings["library_noMatchesShort"]
            else -> "${strings["settings_menu_selected"]}: ${values.size}     {Back} ${strings["common_done"]}"
        }
        TvOptionList(title, rows, { active = null }, hint,
            error = if (failed) strings["filters_searchFailed"] else null,
            focus = remember(query, retry) { mutableIntStateOf(if (query.isEmpty()) 0 else 1) })
        if (editing) TvTextEntry(strings["filters_searchByPrefix"], title, initial = query, onSubmit = {
            query = it.trim()
            editing = false
        }, onCancel = { editing = false })
        return
    }
    val rows = buildList {
        for ((key, optionsForKey) in choices) {
            val selected = filters.valuesFor(key)
            if (optionsForKey.isEmpty() && selected.isEmpty()) continue
            val summary = selected.joinToString { strings.facetValue(key, it) }.ifEmpty { strings["filters_all"] }
            add(TvOption("${strings.facetName(key)}    ·    $summary") { active = key })
        }
        add(TvOption(strings["filters_reset"]) { update(filters.resetFilters()) })
        add(TvOption(strings["common_done"], close))
    }
    TvOptionList(strings["filters_eyebrowList"], rows, close, "Select a category to change it. Titles can match any value within a category.",
        focus = focus)
}
