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
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.request.RequestDisplayState
import org.siloserver.silo.model.request.RequestMediaType
import org.siloserver.silo.viewmodel.MyRequestsViewModel
import org.siloserver.silo.viewmodel.RequestDetailViewModel
import org.siloserver.silo.viewmodel.RequestPrimaryAction
import org.siloserver.silo.viewmodel.RequestSearchViewModel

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
    var searching by remember { mutableStateOf(initial.isNotBlank()) }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<RequestTitle?>(null) }
    var index by remember { mutableStateOf(-1) }
    val list = rememberLazyListState()
    LaunchedEffect(initial) {
        if (initial.isNotBlank()) {
            search.onQueryChanged(initial)
            search.search()
        }
    }
    val titles = remember(searching, records, results) {
        if (searching) results.results.map {
            RequestTitle(it.tmdbId, it.mediaType, it.title,
                RequestDisplayState.of(it.availability, it.request)?.label() ?: "Available to request")
        } else records.requests.map {
            RequestTitle(it.tmdbId, it.mediaType, it.title, RequestDisplayState.of(it).label())
        }
    }.filter { it.type == RequestMediaType.Movie || it.type == RequestMediaType.Series }
    val loading = if (searching) results.isLoading else records.isLoading
    val error = if (searching) results.error else records.error
    val focus = if (loading || error != null) -1 else index.coerceIn(-1, titles.lastIndex)
    LaunchedEffect(focus, titles.size) {
        if (titles.isNotEmpty()) list.scrollToItem((focus - 2).coerceAtLeast(0))
    }
    LaunchedEffect(loading, searching, titles.size, error) {
        if (!loading) app.trace("requests:search=$searching:count=${titles.size}:ok=${error == null}")
    }
    fun switch(toSearch: Boolean) {
        searching = toSearch
        index = -1
    }
    fun open(i: Int) {
        index = i
        selected = titles[i]
    }
    fun page(delta: Int) {
        val target = results.page + delta
        if (searching && !loading && target in 1..results.totalPages) {
            index = -1
            search.search(page = target)
        }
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
            TvAction.Left -> if (focus < 0) switch(false)
            TvAction.Right -> if (focus < 0) switch(true)
            TvAction.Up -> index = (focus - 1).coerceAtLeast(-1)
            TvAction.Down -> if (!loading && error == null) index = (focus + 1).coerceAtMost(titles.lastIndex)
            TvAction.Select -> when {
                focus >= 0 -> open(focus)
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
            TvPillButton("My requests", !searching && focus < 0, { switch(false); mine.refresh() }, selected = !searching)
            TvPillButton("Search titles", searching && focus < 0, { switch(true); editing = true }, selected = searching)
        }
        val hint = when {
            !searching -> "{Select} Open a request or refresh the list"
            results.totalPages > 1 -> "${results.query}     ·     {SeekBack}{SeekForward} Page ${results.page} of ${results.totalPages}"
            else -> results.query.ifBlank { "{Select} Enter a title" }
        }
        PromptText(hint, color = TvColors.SecondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        when {
            loading -> LoadingView()
            error != null -> Text(error.toDisplayString(), color = TvColors.Error)
            titles.isEmpty() -> Text(if (searching) "No results." else "No requests yet.", color = TvColors.SecondaryText)
            else -> LazyColumn(state = list, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(titles) { i, item ->
                    TvPillButton("${item.title}    ·    ${item.type}    ·    ${item.status}", focus == i,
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
