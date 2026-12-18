package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SearchArea
import org.siloserver.silo.linux.app.SearchKind
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.model.catalog.personInitials
import org.siloserver.silo.model.request.requestPosterUrl
import org.siloserver.silo.model.request.withoutLibraryTitles
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.repository.searchPeopleForQuery

internal data class SearchMatch(
    val key: String, val name: String, val caption: String?, val image: ArtworkRef?, val route: AppRoute,
)

// Each row loads independently of the library and of the other row. A null
// list is still loading, so a return from detail can wait for its own card.
@Composable
internal fun peopleMatches(app: SiloAppState): List<SearchMatch>? {
    val query = app.searchQuery
    val scopes = app.peopleMediaScopes()
    if (query.isBlank() || scopes.isEmpty()) return emptyList()
    var matches by remember(query, scopes) { mutableStateOf<List<SearchMatch>?>(null) }
    LaunchedEffect(query, scopes) {
        matches = app.catalogRepository.searchPeopleForQuery(query, scopes).map {
            SearchMatch("person:${it.id}", it.name, it.birthplace, it.photoUrl.artworkRef(it.photoThumbhash),
                AppRoute.Shelf.Person(it.id, it.name))
        }
        app.trace("search-people:${matches?.size}")
    }
    return matches
}

@Composable
internal fun requestMatches(app: SiloAppState, enabled: Boolean): List<SearchMatch>? {
    val query = app.searchQuery
    val kind = app.searchKind
    if (!enabled || kind == SearchKind.Audiobooks || query.length < 2) return emptyList()
    var matches by remember(query, kind) { mutableStateOf<List<SearchMatch>?>(null) }
    LaunchedEffect(query, kind) {
        val page = app.requests.search(query, kind.mediaType).getOrNull()
        matches = page?.results.orEmpty().withoutLibraryTitles()
            .filter { it.mediaType.isRequestType() && (kind == SearchKind.All || it.mediaType == kind.mediaType) }
            .distinctBy { it.mediaType to it.tmdbId }
            .map {
                SearchMatch("${it.mediaType}:${it.tmdbId}", it.title, it.searchCaption(),
                    requestPosterUrl(it.posterPath).artworkRef(), AppRoute.Requests(detail = it))
            }
        app.trace("search-requests:${matches?.size}:ok=${page != null}")
    }
    return matches
}

@Composable
internal fun SearchMatchRow(
    area: SearchArea,
    matches: List<SearchMatch>,
    selected: Int,
    open: (SearchMatch) -> Unit,
) {
    if (matches.isEmpty()) return
    val people = area == SearchArea.People
    val state = rememberLazyListState()
    LaunchedEffect(selected) {
        if (selected >= 0) state.animateScrollToItem((selected - 1).coerceAtLeast(0))
    }
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (people) "People" else "Requests", Modifier.width(115.dp),
            color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(matches, key = { _, match -> match.key }) { index, match ->
                val focused = LocalContentFocused.current && index == selected
                val color = if (focused) TvColors.FocusedContent else TvColors.OnSurface
                Row(
                    Modifier.width(266.dp).height(68.dp).clip(TvCardShape)
                        .background(if (focused) TvColors.FocusedContainer else TvColors.SubtleSurface)
                        .clickable { open(match) }.padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RemoteImage(match.image?.url, thumbhash = match.image?.thumbhash,
                        modifier = if (people) Modifier.size(52.dp).clip(CircleShape)
                        else Modifier.width(39.dp).height(58.dp).clip(TvCardShape)) {
                        Text(personInitials(match.name), color = TvColors.SecondaryText,
                            style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    }
                    Column {
                        Text(match.name, color = color, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!match.caption.isNullOrBlank()) {
                            Text(match.caption, color = color.copy(alpha = .73f), style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
