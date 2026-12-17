package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LibraryFilter
import org.siloserver.silo.linux.app.LibrarySort
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.catalog.CatalogFiltersResponse
import org.siloserver.silo.model.section.LibraryCollection
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.shuffle.ShuffleScopeKind
import org.siloserver.silo.model.shuffle.isShuffleLibraryType
import org.siloserver.silo.network.ApiResult

@Composable
internal fun LibraryOptions(app: SiloAppState, route: AppRoute.LibraryOptions) {
    val library = route.library
    var filter by remember { mutableStateOf(app.libraryFilter(library.id)) }
    var facets by remember { mutableStateOf(CatalogFiltersResponse()) }
    var sections by remember { mutableStateOf(emptyList<ResolvedSection>()) }
    var collections by remember { mutableStateOf(emptyList<LibraryCollection>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    val scroll = rememberLazyListState()
    LaunchedEffect(library.id, retry) {
        error = null
        val owner = app.sectionRepository.captureLibrarySectionAuthority() ?: return@LaunchedEffect
        val filters = app.catalogRepository.getFilters(library.id)
        if (filters is ApiResult.Success) facets = filters.data else error = filters.displayError()
        val rows = app.sectionRepository.getLibrarySections(library.id, owner)
        if (rows is ApiResult.Success) {
            sections = rows.data.sections.filter { !it.isCollectionRow && it.hasCards }
        } else error = rows.displayError()
        val groups = app.sectionRepository.getLibraryCollections(library.id)
        if (groups is ApiResult.Success) collections = groups.data else error = groups.displayError()
        app.trace("library-options:sections=${sections.size}:collections=${collections.size}")
    }
    val genres = listOf<String?>(null) + facets.genres
    val ratings = listOf<String?>(null) + facets.contentRatings
    val shuffle = rememberShuffle(app)
    val canShuffle = isShuffleLibraryType(library.type) && shuffle.supports(ShuffleScopeKind.LIBRARY)
    val labels = buildList {
        add("Sort    ${filter.sort.label}")
        add("Genre    ${filter.genre ?: "All"}")
        add("Rating    ${filter.rating ?: "All"}")
        add("Show results")
        add("Reset filters")
        if (canShuffle) add("Shuffle entire library")
        sections.forEach { add("Section    ${it.title}") }
        collections.forEach { add("Collection    ${it.name}") }
        if (error != null) add("Retry")
    }
    val selected = route.focus.coerceIn(0, labels.lastIndex)
    LaunchedEffect(selected) { scroll.animateScrollToItem((selected - 2).coerceAtLeast(0)) }
    fun step(i: Int, delta: Int) {
        filter = when (i) {
            0 -> filter.copy(sort = LibrarySort.entries[(filter.sort.ordinal + delta).mod(LibrarySort.entries.size)])
            1 -> filter.copy(genre = genres[(genres.indexOf(filter.genre) + delta).mod(genres.size)])
            2 -> filter.copy(rating = ratings[(ratings.indexOf(filter.rating) + delta).mod(ratings.size)])
            else -> filter
        }
    }
    fun finish(value: LibraryFilter = filter) {
        app.saveLibraryFilter(library.id, value)
        app.back()
    }
    fun select(i: Int) {
        if (shuffle.starting) return
        route.focus = i
        when (i) {
            0, 1, 2 -> step(i, 1)
            3 -> finish()
            4 -> finish(LibraryFilter())
            else -> {
                if (i == 5 && canShuffle) {
                    app.saveLibraryFilter(library.id, filter)
                    shuffle.play(ShuffleScopeKind.LIBRARY, library.id.toString(), library.id)
                    return
                }
                val offset = if (canShuffle) 6 else 5
                val section = sections.getOrNull(i - offset)
                val collection = collections.getOrNull(i - offset - sections.size)
                if (section != null || collection != null) app.saveLibraryFilter(library.id, filter)
                when {
                    section != null -> app.navigate(AppRoute.Shelf.Section(section.id, section.title, library.id))
                    collection != null -> app.navigate(AppRoute.Shelf.Collection(
                        collection.id, collection.name, library.id, collection.kind == "user_collections"))
                    else -> retry++
                }
            }
        }
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Up -> route.focus = (selected - 1).coerceAtLeast(0)
            TvAction.Down -> route.focus = (selected + 1).coerceAtMost(labels.lastIndex)
            TvAction.Left -> step(selected, -1)
            TvAction.Right -> step(selected, 1)
            TvAction.Select -> select(selected)
            TvAction.Back -> finish()
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 100.dp, vertical = 38.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(library.name, color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
        PromptText("{Left}{Right} Change filter      {Select} Choose      {Back} Apply and go back", color = TvColors.SecondaryText)
        if (shuffle.starting) Text("Starting shuffle…", color = TvColors.OnSurface)
        (shuffle.error ?: error)?.let { Text(it, color = TvColors.Error) }
        LazyColumn(state = scroll, contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(labels) { i, label ->
                TvPillButton(label, focused = selected == i, onClick = { select(i) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
