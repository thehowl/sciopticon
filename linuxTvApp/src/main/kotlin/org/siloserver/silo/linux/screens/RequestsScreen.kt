package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.request.RequestDisplayState
import org.siloserver.silo.model.request.RequestDiscoverySection
import org.siloserver.silo.model.request.RequestMediaResult
import org.siloserver.silo.model.request.RequestMediaType
import org.siloserver.silo.model.request.RequestsDiscoverResponse
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.viewmodel.MyRequestsViewModel
import org.siloserver.silo.viewmodel.RequestDetailViewModel
import org.siloserver.silo.viewmodel.RequestDiscoverRowViewModel
import org.siloserver.silo.viewmodel.RequestPrimaryAction
import org.siloserver.silo.viewmodel.RequestSearchViewModel
import org.siloserver.silo.viewmodel.discoverCarousels

private enum class RequestTab(val label: String) { Mine("My requests"), Search("Search titles"), Discover("Discover") }

private fun String.isRequestType() = this == RequestMediaType.Movie || this == RequestMediaType.Series

private fun RequestMediaResult.card() = RequestTitle(tmdbId, mediaType, title,
    RequestDisplayState.of(availability, request)?.label() ?: "Available to request")

private data class RequestTitle(val id: Int, val type: String, val title: String, val status: String)

private fun RequestDisplayState.label(): String = when (this) {
    RequestDisplayState.Pending -> "Pending approval"
    RequestDisplayState.InLibrary -> "In library"
    RequestDisplayState.OnTheWay -> "On the way"
    is RequestDisplayState.NeedsAttention -> attention.name
    is RequestDisplayState.Unavailable -> "Unavailable"
}

@Composable
internal fun RequestsScreen(app: SiloAppState, initial: String) {
    val enabled by app.requestsFeature.isEnabled.collectAsState()
    LaunchedEffect(enabled) { if (!enabled) app.back() }
    if (!enabled) return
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
    val rows = remember(discovery) {
        discovery?.let(::discoverCarousels).orEmpty().filter { row -> row.results.any { it.mediaType.isRequestType() } }
    }
    val mineRows = remember(records) { records.requests.filter { it.mediaType.isRequestType() } }
    val titles = remember(tab, mineRows, results) {
        if (discovering) emptyList()
        else if (searching) results.results.filter { it.mediaType.isRequestType() }.map { it.card() }
        else mineRows.map {
            RequestTitle(it.tmdbId, it.mediaType, it.title, RequestDisplayState.of(it).label())
        }
    }
    val loading = if (discovering) loadingRows else if (searching) results.isLoading else records.isLoading
    val error = when {
        discovering -> if (discovery == null) "Couldn't load Discover. {Select} Retry" else null
        searching -> results.error?.toDisplayString()
        else -> records.error?.toDisplayString()
    }
    val labels = if (discovering) rows.map { it.title } else titles.map { "${it.title}    ·    ${it.type}    ·    ${it.status}" }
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
    val filters = mapOf(RequestMediaType.All to "All titles", RequestMediaType.Movie to "Movies", RequestMediaType.Series to "Series")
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
    Column(Modifier.fillMaxSize().padding(horizontal = 70.dp, vertical = 38.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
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
                    TvPillButton(label, focus == i,
                        { open(i) }, modifier = Modifier.fillMaxWidth())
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
    val titles = (state?.results ?: row.results).filter { it.mediaType.isRequestType() }.map { it.card() }
    val focus = remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<RequestTitle?>(null) }
    selected?.let { item ->
        RequestDetail(app, item) { selected = null }
        return
    }
    val choices = buildList {
        titles.forEach { item ->
            add(TvOption("${item.title} · ${item.type}    ·    ${item.status}") { selected = item })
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
    TvOptionList(state?.title ?: row.title, choices, back, error = error, focus = focus)
}

@Composable
private fun RequestDetail(app: SiloAppState, selection: RequestTitle, back: () -> Unit) {
    val vm = remember(selection) {
        RequestDetailViewModel(app.requests, selection.type, selection.id, app.requestsFeature)
    }
    DisposableEffect(vm) { onDispose { vm.viewModelScope.cancel() } }
    val state by vm.uiState.collectAsState()
    val detail = state.detail
    val action = state.primaryAction
    val options = buildList {
        add("Back")
        if (state.hasFreshDetail && action == RequestPrimaryAction.Request) add("Request")
        if (action is RequestPrimaryAction.OpenInLibrary) add("Open in library")
        if (state.hasFreshDetail && state.canCancel) add("Cancel request")
        if (state.hasFreshDetail && state.canFollow) add(if (state.isFollowing) "Unfollow" else "Notify me")
        add("Refresh")
    }
    var index by remember(options) { mutableStateOf(0) }
    var confirm by remember(options) { mutableStateOf<String?>(null) }
    val busy = state.isSubmitting || state.isCancelling || state.isFollowPending
    val buttons = if (confirm == null) options else listOf("Go back", "Confirm")
    fun activate(i: Int) {
        if (busy && buttons[i] != "Back") return
        when (val label = buttons[i]) {
            "Back" -> back()
            "Refresh" -> vm.load()
            "Open in library" -> if (action is RequestPrimaryAction.OpenInLibrary) app.openDetail(action.contentId, null)
            "Notify me", "Unfollow" -> vm.toggleFollow()
            "Request", "Cancel request" -> { confirm = label; index = 0 }
            "Go back" -> { confirm = null; index = 0 }
            "Confirm" -> {
                if (confirm == "Request") vm.submitRequest() else if (state.canCancel) vm.cancel()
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
        action is RequestPrimaryAction.Status -> action.state.label()
        action is RequestPrimaryAction.OpenInLibrary -> "In library"
        action is RequestPrimaryAction.Request -> "Available to request"
        else -> selection.status
    }
    LaunchedEffect(status, state.canCancel) { app.trace("request-detail:$status:cancel=${state.canCancel}") }
    Column(Modifier.fillMaxSize().padding(horizontal = 84.dp, vertical = 52.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(selection.type.replaceFirstChar { it.uppercase() } + "   ·   " + status, color = TvColors.SecondaryText)
        Text(detail?.title ?: selection.title, color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        detail?.overview?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = TvColors.OnSurface, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
        state.error?.let { Text(it.toDisplayString(), color = TvColors.Error) }
        if (state.actionErrorMessage != null) {
            Text("Couldn't save that change. Refresh to check the latest status.", color = TvColors.Error)
        }
        state.shownFollowNotice?.let {
            Text(if (state.isFollowing) "You'll be notified when this title arrives." else "Notifications off for this title.",
                color = TvColors.SecondaryText)
        }
        confirm?.let { Text("$it for ${selection.title}?", color = TvColors.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        ButtonRow(buttons, index, onActivate = ::activate)
    }
}
