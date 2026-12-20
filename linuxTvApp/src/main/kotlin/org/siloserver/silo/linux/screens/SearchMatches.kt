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

internal enum class RequestFeedback(val message: String) {
    Checking("Checking for titles to request…"),
    Failed("Couldn't check which titles you can request."),
    Empty("No titles to request."),
}

internal data class RequestMatches(
    val items: List<SearchMatch> = emptyList(),
    val feedback: RequestFeedback? = null,
)

@Composable
internal fun requestMatches(app: SiloAppState, enabled: Boolean, retry: Int): RequestMatches {
    val query = app.searchQuery
    val kind = app.searchKind
    if (!enabled || query.length < 2) return RequestMatches()
    val showAudio = app.viewing.showAudio
    var matches by remember(query, kind, showAudio, retry) {
        mutableStateOf(RequestMatches(feedback = RequestFeedback.Checking))
    }
    LaunchedEffect(query, kind, showAudio, retry) {
        val page = app.requests.search(query, kind.mediaType).getOrNull()
        val results = page?.results.orEmpty().visibleRequests(showAudio, kind.mediaType)
        matches = when {
            page == null -> RequestMatches(feedback = RequestFeedback.Failed)
            results.isEmpty() -> RequestMatches(feedback = RequestFeedback.Empty)
            // If all matches are in the library, the posters above are enough.
            else -> RequestMatches(results.withoutLibraryTitles().map {
                SearchMatch("${it.mediaType}:${it.tmdbId}", it.title, it.searchCaption(),
                    requestPosterUrl(it.posterPath).artworkRef(), AppRoute.Requests(detail = it))
            })
        }
        app.trace("search-requests:${matches.items.size}:ok=${page != null}")
    }
    return matches
}

@Composable
internal fun SearchMatchRow(
    area: SearchArea,
    matches: List<SearchMatch>,
    selected: Int,
    feedback: RequestFeedback? = null,
    open: (SearchMatch) -> Unit,
) {
    if (matches.isEmpty() && feedback == null) return
    val people = area == SearchArea.People
    val state = rememberLazyListState()
    LaunchedEffect(selected) {
        if (selected >= 0) state.animateScrollToItem((selected - 1).coerceAtLeast(0))
    }
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (people) "People" else "Requests", Modifier.width(115.dp),
            color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
        if (feedback != null) {
            Text(feedback.message, Modifier.padding(vertical = 12.dp),
                color = if (feedback == RequestFeedback.Failed) TvColors.Error else TvColors.SecondaryText)
            return@Row
        }
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(matches, key = { _, match -> match.key }) { index, match ->
                val focused = LocalContentFocused.current && index == selected
                val color = if (focused) TvColors.FocusedContent else TvColors.OnSurface
                Row(
                    Modifier.width(if (people) 266.dp else 320.dp).height(68.dp).clip(TvCardShape)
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
