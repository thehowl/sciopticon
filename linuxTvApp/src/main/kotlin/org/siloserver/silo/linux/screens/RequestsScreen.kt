package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.catalog.ExternalRatings
import org.siloserver.silo.model.request.RequestDisplayState
import org.siloserver.silo.model.request.RequestDiscoverySection
import org.siloserver.silo.model.request.RequestMediaResult
import org.siloserver.silo.model.request.RequestMediaType
import org.siloserver.silo.model.request.RequestProgress
import org.siloserver.silo.model.request.RequestProgressPhase
import org.siloserver.silo.model.request.RequestStep
import org.siloserver.silo.model.request.RequestsDiscoverResponse
import org.siloserver.silo.model.request.requestBackdropUrl
import org.siloserver.silo.model.request.requestPosterUrl
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.viewmodel.MyRequestsViewModel
import org.siloserver.silo.viewmodel.RequestDetailViewModel
import org.siloserver.silo.viewmodel.RequestDiscoverRowViewModel
import org.siloserver.silo.viewmodel.RequestPrimaryAction
import org.siloserver.silo.viewmodel.RequestSearchViewModel
import org.siloserver.silo.viewmodel.discoverCarousels

private enum class RequestTab(val label: String) { Mine("My requests"), Search("Search titles"), Discover("Discover") }

private fun String.requestType(showAudio: Boolean): String? = when (val type = trim().lowercase()) {
    RequestMediaType.Movie, RequestMediaType.Series -> type
    RequestMediaType.Audiobook, "audiobooks" -> RequestMediaType.Audiobook.takeIf { showAudio }
    else -> null
}

internal fun List<RequestMediaResult>.visibleRequests(showAudio: Boolean, filter: String? = null) =
    mapNotNull { item ->
        val type = item.mediaType.requestType(showAudio) ?: return@mapNotNull null
        if (filter != null && filter != RequestMediaType.All && type != filter) return@mapNotNull null
        if (type == item.mediaType) item else item.copy(mediaType = type)
    }.distinctBy { it.mediaType to it.tmdbId }

private fun RequestMediaResult.card() = RequestTitle(tmdbId, mediaType, title,
    RequestProgress.of(availability, request)?.label() ?: "Available to request", year, posterPath)

internal fun RequestMediaResult.searchCaption(): String {
    val type = mediaType.replaceFirstChar { it.uppercase() }
    val progress = RequestProgress.of(availability, request)?.label()
    return listOfNotNull(type, progress ?: year?.takeIf { it > 0 }).joinToString(" · ")
}

private data class RequestTitle(
    val id: Int, val type: String, val title: String, val status: String, val year: Int?, val poster: String?,
) {
    val subtitle get() = listOfNotNull(type.replaceFirstChar { it.uppercase() }, year?.takeIf { it > 0 }).joinToString(" · ")
    val option get() = "$title · $subtitle    ·    $status"
}

private fun RequestProgress.label() = when (phase) {
    RequestProgressPhase.Queued -> "Queued"
    RequestProgressPhase.Downloading -> "Downloading"
    RequestProgressPhase.Adding -> "Adding to library"
    RequestProgressPhase.Partly -> "Partly available"
    else -> display.label()
}

private fun RequestDisplayState.label(): String = when (this) {
    RequestDisplayState.Pending -> "Pending approval"
    RequestDisplayState.InLibrary -> "In library"
    RequestDisplayState.OnTheWay -> "On the way"
    is RequestDisplayState.NeedsAttention -> attention.name
    is RequestDisplayState.Unavailable -> "Unavailable"
}

@Composable
internal fun RequestsScreen(app: SiloAppState, route: AppRoute.Requests) {
    val enabled by app.requestsFeature.isEnabled.collectAsState()
    LaunchedEffect(enabled) { if (!enabled) app.back() }
    if (!enabled) return
    if (route.detail != null) {
        RequestDetail(app, route.detail.card()) { app.back() }
        return
    }
    val initial = route.query
    val mine = remember { MyRequestsViewModel(app.requests, featureStore = app.requestsFeature) }
    val search = remember { RequestSearchViewModel(app.requests) }
    DisposableEffect(Unit) { onDispose { mine.viewModelScope.cancel(); search.viewModelScope.cancel() } }
    val records by mine.uiState.collectAsState()
    val results by search.uiState.collectAsState()
    var tab by remember { mutableStateOf(if (initial.isNotBlank()) RequestTab.Search else RequestTab.Mine) }
    val searching = tab == RequestTab.Search
    val discovering = tab == RequestTab.Discover
    var discovery by remember { mutableStateOf<RequestsDiscoverResponse?>(null) }
    var loadingRows by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var browsing by remember { mutableStateOf<RequestDiscoverySection?>(null) }
    var removeId by remember(records.requests, records.removeFailedSupported) { mutableStateOf<String?>(null) }
    var filtering by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<RequestTitle?>(null) }
    var index by remember { mutableIntStateOf(-1) }
    val list = rememberLazyListState()
    LaunchedEffect(initial) {
        if (initial.isNotBlank()) {
            search.onMediaTypeChanged(route.mediaType ?: RequestMediaType.All)
            search.onQueryChanged(initial)
            search.search()
        }
    }
    LaunchedEffect(discovering, reload) {
        if (!discovering) return@LaunchedEffect
        loadingRows = true
        discovery = app.requests.discover().getOrNull()
        loadingRows = false
    }
    val showAudio = app.viewing.showAudio
    val rows = remember(discovery, showAudio) {
        discovery?.let(::discoverCarousels).orEmpty().mapNotNull { row ->
            val visible = row.results.visibleRequests(showAudio)
            if (visible.isEmpty()) null else row.copy(results = visible)
        }
    }
    val mineRows = remember(records, showAudio) {
        records.requests.mapNotNull { record ->
            val type = record.mediaType.requestType(showAudio) ?: return@mapNotNull null
            if (type == record.mediaType) record else record.copy(mediaType = type)
        }
    }
    val titles = remember(tab, mineRows, results, showAudio) {
        if (discovering) emptyList()
        else if (searching) results.results.visibleRequests(showAudio, results.mediaType).map { it.card() }
        else mineRows.map {
            RequestTitle(it.tmdbId, it.mediaType, it.title, RequestProgress.of(it).label(), it.year, it.posterPath)
        }
    }
    val loading = if (discovering) loadingRows else if (searching) results.isLoading else records.isLoading
    val error = when {
        discovering -> if (discovery == null) "Couldn't load Discover. {Select} Retry" else null
        searching -> results.error?.toDisplayString()
        else -> records.error?.toDisplayString()
    }
    val labels = if (discovering) rows.map { it.title } else titles.map { it.title }
    val focus = if (loading || error != null) -1 else index.coerceIn(-1, labels.lastIndex)
    val removable = mineRows.getOrNull(focus)?.takeIf { tab == RequestTab.Mine && records.canRemove(it) }
    LaunchedEffect(focus, labels.size) {
        if (labels.isNotEmpty()) list.scrollToItem((focus - 2).coerceAtLeast(0))
    }
    LaunchedEffect(loading, tab, labels.size, error) {
        if (!loading) app.trace("requests:search=$searching:count=${labels.size}:ok=${error == null}:tab=$tab")
    }
    fun switch(next: RequestTab) {
        tab = next
        index = -1
    }
    fun open(i: Int) {
        index = i
        if (discovering) browsing = rows[i] else selected = titles[i]
    }
    fun page(delta: Int) {
        val target = results.page + delta
        if (searching && !loading && target in 1..results.totalPages) {
            index = -1
            search.search(page = target)
        }
    }
    browsing?.let { row ->
        RequestDiscovery(app, row, discovery?.rowOrder?.isNotEmpty() == true) {
            browsing = null
            if (discovery?.rowOrder.isNullOrEmpty()) reload++
        }
        return
    }
    mineRows.firstOrNull { it.id == removeId && records.canRemove(it) }?.let { record ->
        TvOptionList("Remove failed request?", listOf(
            TvOption("Cancel") { removeId = null },
            TvOption("Remove") { removeId = null; mine.removeFailed(record) },
        ), { removeId = null }, "Remove ${record.title} from My requests? Nothing in the library will change.")
        return
    }
    val filters = buildMap {
        put(RequestMediaType.All, "All titles")
        put(RequestMediaType.Movie, "Movies")
        put(RequestMediaType.Series, "Series")
        if (showAudio) put(RequestMediaType.Audiobook, "Audiobooks")
    }
    if (filtering) {
        TvOptionList("Request search", filters.map { (id, name) ->
            TvOption(name + if (id == results.mediaType) "    ·    Selected" else "") {
                search.onMediaTypeChanged(id)
                if (results.query.isNotBlank()) search.search()
                index = -1
                filtering = false
            }
        }, { filtering = false }, focus = remember { mutableIntStateOf(filters.keys.indexOf(results.mediaType).coerceAtLeast(0)) })
        return
    }
    selected?.let { title ->
        RequestDetail(app, title) {
            selected = null
            mine.refresh()
            if (searching) search.refreshInPlace()
        }
        return
    }
    RegisterTvInput { key ->
        when (key) {
            TvAction.Left -> if (focus < 0) RequestTab.entries.getOrNull(tab.ordinal - 1)?.let(::switch)
            TvAction.Right -> if (focus < 0) RequestTab.entries.getOrNull(tab.ordinal + 1)?.let(::switch)
            TvAction.Up -> index = (focus - 1).coerceAtLeast(-1)
            TvAction.Down -> if (!loading && error == null) index = (focus + 1).coerceAtMost(labels.lastIndex)
            TvAction.Options -> if (searching) filtering = true else removeId = removable?.id
            TvAction.Select -> when {
                focus >= 0 -> open(focus)
                discovering -> reload++
                searching -> editing = true
                else -> mine.refresh()
            }
            TvAction.SeekForward -> page(1)
            TvAction.SeekBack -> page(-1)
            TvAction.Back -> app.back()
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(TvColors.SurfaceElevated, TvColors.Background)))
        .padding(horizontal = 70.dp, vertical = 38.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Requests", color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RequestTab.entries.forEach { entry ->
                TvPillButton(entry.label, tab == entry && focus < 0, {
                    switch(entry)
                    when (entry) {
                        RequestTab.Mine -> mine.refresh()
                        RequestTab.Search -> editing = true
                        RequestTab.Discover -> reload++
                    }
                }, selected = tab == entry)
            }
        }
        val hint = when {
            removable != null -> "{Select} Open     {Options} Remove failed request"
            discovering -> if (focus < 0) "{Down} Browse categories     {Select} Refresh" else "{Select} Browse titles"
            !searching -> if (focus < 0) "{Select} Refresh" else "{Select} Open request"
            else -> "{Options} ${filters[results.mediaType] ?: "All titles"}     " +
                (if (results.totalPages > 1) "{SeekBack}{SeekForward} Page ${results.page} of ${results.totalPages}     " else "") +
                results.query.ifBlank { "{Select} Enter a title" }
        }
        PromptText(hint, color = TvColors.SecondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (tab == RequestTab.Mine) {
            if (records.removingId != null) Text("Removing request…", color = TvColors.SecondaryText)
            records.actionErrorMessage?.let { Text(it.text.toDisplayString(), color = TvColors.Error) }
        }
        when {
            loading -> LoadingView()
            error != null -> PromptText(error, color = TvColors.Error)
            discovering && labels.isEmpty() -> Text("No categories available.", color = TvColors.SecondaryText)
            searching && results.query.isBlank() -> Unit
            labels.isEmpty() -> Text(if (searching) "No results." else "No requests yet.", color = TvColors.SecondaryText)
            else -> LazyColumn(state = list, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(labels) { i, label ->
                    val title = titles.getOrNull(i)
                    val color = if (focus == i) TvColors.FocusedContent else TvColors.OnSurface
                    val background = if (focus == i) TvColors.FocusedContainer else TvColors.SubtleSurface
                    Row(Modifier.fillMaxWidth().clip(TvCardShape).background(background).clickable { open(i) }
                        .padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        requestPosterUrl(title?.poster)?.let { RemoteImage(it, Modifier.width(42.dp).height(63.dp).clip(TvCardShape)) }
                        Column(Modifier.weight(1f)) {
                            Text(label, color = color, style = MaterialTheme.typography.titleLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val caption = title?.subtitle ?: rows[i].results.take(3).joinToString("   ·   ") { it.title }
                            Text(caption, color = color.copy(alpha = .73f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(title?.status ?: "Browse", color = color, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
    if (editing) TvTextEntry("Search requests", initial = results.query, onCancel = { editing = false }, onSubmit = {
        editing = false
        search.onQueryChanged(it.trim())
        search.search()
        index = -1
    })
}

@Composable
private fun RequestDiscovery(app: SiloAppState, row: RequestDiscoverySection, paged: Boolean, back: () -> Unit) {
    val model = remember(row.key) {
        if (paged) RequestDiscoverRowViewModel(app.requests, row.key, row.title) else null
    }
    DisposableEffect(model) { onDispose { model?.viewModelScope?.cancel() } }
    val state = model?.uiState?.collectAsState()?.value
    val titles = (state?.results?.visibleRequests(app.viewing.showAudio) ?: row.results).map { it.card() }
    val focus = remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<RequestTitle?>(null) }
    selected?.let { item ->
        RequestDetail(app, item) { selected = null }
        return
    }
    val choices = buildList {
        titles.forEach { item ->
            add(TvOption(item.option) { selected = item })
        }
        if (state?.isLoading == true || state?.isLoadingMore == true) {
            add(TvOption("Loading titles…") {})
        } else if (model != null && state != null && !state.endReached && !state.notFound) {
            val retry = state.error != null || state.moreFailed
            add(TvOption(if (retry) "Retry" else "Load more", model::loadMore))
        }
        add(TvOption("Back", back))
    }
    val error = when {
        state?.notFound == true -> "This category is no longer available."
        state?.error != null -> "Couldn't load titles."
        state?.moreFailed == true -> "Couldn't load more titles."
        else -> null
    }
    LaunchedEffect(titles.size, error, state?.endReached) {
        app.trace("request-row:count=${titles.size}:ok=${error == null}:end=${state?.endReached ?: true}")
    }
    TvOptionList(state?.title ?: row.title, choices, back, error = error, focus = focus,
        preview = { RequestPoster(titles.getOrNull(focus.intValue)?.poster) })
}

@Composable
private fun RequestPoster(path: String?) {
    requestPosterUrl(path)?.let { RemoteImage(it, Modifier.height(300.dp).width(200.dp).clip(TvCardShape)) }
}

@Composable
private fun RequestDetail(app: SiloAppState, initial: RequestTitle, exit: () -> Unit) {
    // Keep only the active view model alive while exploring related titles.
    var trail by remember(initial) { mutableStateOf(listOf(initial)) }
    val selection = trail.last()
    key(selection.type, selection.id) {
        RequestPage(app, selection, open = { trail += it }, back = {
            if (trail.size == 1) exit() else trail = trail.dropLast(1)
        })
    }
}

@Composable
private fun RequestPage(app: SiloAppState, selection: RequestTitle, open: (RequestTitle) -> Unit, back: () -> Unit) {
    val vm = remember(selection) {
        RequestDetailViewModel(app.requests, selection.type, selection.id, app.requestsFeature)
    }
    DisposableEffect(vm) { onDispose { vm.viewModelScope.cancel() } }
    val state by vm.uiState.collectAsState()
    val detail = state.detail
    val action = state.primaryAction
    val related = state.recommendations.visibleRequests(app.viewing.showAudio)
        .filterNot { it.mediaType == selection.type && it.tmdbId == selection.id }
    var more by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    val hasInfo = detail != null && (detail.overview.isNotBlank() || detail.cast.isNotEmpty() ||
        detail.director.isNotBlank() || detail.creators.isNotEmpty() || detail.genres.isNotEmpty() ||
        detail.productionCompanies.isNotEmpty())
    val options = buildList {
        add("Back")
        if (state.hasFreshDetail && action == RequestPrimaryAction.Request) {
            add(if (state.endedRequest == null) "Request" else "Request again")
        }
        if (action is RequestPrimaryAction.OpenInLibrary) add("Open in library")
        if (state.hasFreshDetail && state.canCancel) add("Cancel request")
        if (state.hasFreshDetail && state.canFollow) add(if (state.isFollowing) "Unfollow" else "Notify me")
        add("Refresh")
        if (hasInfo) add("About")
        if (related.isNotEmpty()) add("More like this")
    }
    var index by remember(options) { mutableStateOf(0) }
    var confirm by remember(options) { mutableStateOf<String?>(null) }
    if (more && related.isNotEmpty()) {
        val focus = remember { mutableIntStateOf(0) }
        val titles = related.map { it.card() }
        TvOptionList("More like this", titles.map { TvOption(it.option) { open(it) } }, { more = false },
            focus = focus, preview = { RequestPoster(titles.getOrNull(focus.intValue)?.poster) })
        return
    }
    if (about && detail != null) {
        InformationPage(detail.title, detail.overview, buildList {
            if (detail.director.isNotBlank()) add("Directed by" to detail.director)
            if (detail.creators.isNotEmpty()) add("Created by" to detail.creators.joinToString())
            if (detail.cast.isNotEmpty()) add("Cast" to detail.cast.joinToString { it.name })
            if (detail.genres.isNotEmpty()) add("Genres" to detail.genres.joinToString())
            if (detail.productionCompanies.isNotEmpty()) add("Studios" to detail.productionCompanies.joinToString())
        }) { about = false }
        return
    }
    val busy = state.isSubmitting || state.isCancelling || state.isFollowPending
    val buttons = if (confirm == null) options else listOf("Go back", "Confirm")
    fun activate(i: Int) {
        if (busy && buttons[i] != "Back") return
        when (val label = buttons[i]) {
            "Back" -> back()
            "Refresh" -> vm.load()
            "More like this" -> more = true
            "About" -> about = true
            "Open in library" -> if (action is RequestPrimaryAction.OpenInLibrary) app.openDetail(action.contentId, null)
            "Notify me", "Unfollow" -> vm.toggleFollow()
            "Request", "Request again", "Cancel request" -> { confirm = label; index = 0 }
            "Go back" -> { confirm = null; index = 0 }
            "Confirm" -> {
                if (confirm == "Cancel request") {
                    if (state.canCancel) vm.cancel()
                } else if (action == RequestPrimaryAction.Request) vm.submitRequest()
                confirm = null
                index = 0
            }
        }
    }
    RegisterTvInput(priority = 10) { key ->
        when (key) {
            TvAction.Left -> index = (index - 1).coerceAtLeast(0)
            TvAction.Right -> index = (index + 1).coerceAtMost(buttons.lastIndex)
            TvAction.Select -> activate(index)
            TvAction.Back -> if (confirm != null) { confirm = null; index = 0 } else back()
            else -> Unit
        }
    }
    val status = when {
        state.isLoading -> "Checking availability…"
        busy -> "Saving…"
        state.isSubmissionUnconfirmed || state.isCancelUnconfirmed -> "Awaiting confirmation from the server."
        action is RequestPrimaryAction.Status -> state.progress?.label() ?: action.state.label()
        action is RequestPrimaryAction.OpenInLibrary -> "In library"
        action is RequestPrimaryAction.Request -> "Available to request"
        else -> selection.status
    }
    LaunchedEffect(status, state.canCancel) { app.trace("request-detail:$status:cancel=${state.canCancel}") }
    val progress = state.progress?.takeIf { state.showsStatus }
    val poster = detail?.posterPath ?: selection.poster
    val backdrop = requestBackdropUrl(detail?.backdropPath) ?: requestPosterUrl(poster)
    val meta = listOfNotNull(
        (detail?.year ?: selection.year)?.takeIf { it > 0 }?.toString(),
        detail?.contentRating?.takeIf { it.isNotBlank() },
        detail?.runtime?.takeIf { it > 0 }?.let(::formatRuntime),
        detail?.numberOfSeasons?.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" },
        ExternalRatings.tmdb(detail?.voteAverage)?.let { "${it.name} ${it.display}" },
        detail?.genres?.take(3)?.joinToString()?.takeIf { it.isNotBlank() },
    ).joinToString("    ·    ")
    Box(Modifier.fillMaxSize()) {
        if (backdrop != null) RemoteImage(backdrop, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(
            TvColors.Background, TvColors.Background.copy(alpha = .94f), TvColors.Background.copy(alpha = .46f),
        ))))
        Column(Modifier.fillMaxSize().padding(horizontal = 78.dp, vertical = 42.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
            Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                RequestPoster(poster)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                    Text(selection.type.replaceFirstChar { it.uppercase() } + "    ·    " + status,
                        color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
                    Text(detail?.title ?: selection.title, color = TvColors.OnSurface, style = MaterialTheme.typography.displayLarge,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (meta.isNotEmpty()) Text(meta, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    detail?.overview?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                            maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                    val credit = when {
                        detail == null -> null
                        detail.director.isNotBlank() -> "Directed by ${detail.director}"
                        detail.creators.isNotEmpty() -> "Created by ${detail.creators.take(2).joinToString()}"
                        else -> null
                    }
                    if (credit != null) Text(credit, color = TvColors.SecondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (progress != null) RequestStages(progress)
            val message = when {
                confirm == "Cancel request" -> "Cancel your request for ${selection.title}?"
                confirm != null -> "Request ${selection.title}?"
                state.error != null -> state.error?.toDisplayString()
                state.actionErrorMessage != null -> "Couldn't save that change. Refresh to check the latest status."
                state.shownFollowNotice != null -> if (state.isFollowing) "You'll be notified when this title arrives."
                    else "Notifications off for this title."
                else -> (progress?.display as? RequestDisplayState.NeedsAttention)?.reason
            }
            if (message != null) Text(message, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (state.error != null || state.actionErrorMessage != null) TvColors.Error else TvColors.OnSurface)
            ButtonRow(buttons, index, onActivate = ::activate)
        }
    }
}

@Composable
private fun RequestStages(progress: RequestProgress) {
    val steps = listOf("Requested", "Approved", "Downloading", "In library")
    val accent = when (progress.display) {
        is RequestDisplayState.NeedsAttention -> TvColors.Error
        RequestDisplayState.Pending -> Color(0xFFFFCE75)
        else -> Color(0xFF8FD4F7)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RequestStep.entries.forEach { step ->
            val color = when {
                progress.currentStep == step -> accent
                step.ordinal < progress.completedSteps -> TvColors.OnSurface
                else -> TvColors.TertiaryText
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(color))
                Text(if (step == progress.currentStep) progress.label() else steps[step.ordinal],
                    color = color, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
