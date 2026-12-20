package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.AppRoute.Shelf
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.EmptyView
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.PosterCard
import org.siloserver.silo.linux.ui.PreviewBackdrop
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.MediaItemUserState
import org.siloserver.silo.model.catalog.boxSetCard
import org.siloserver.silo.model.catalog.boxSetNextMovie
import org.siloserver.silo.model.catalog.boxSetResumePosition
import org.siloserver.silo.model.catalog.heroFacts
import org.siloserver.silo.model.catalog.playLabel
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.repository.withMembership
import org.siloserver.silo.viewmodel.BoxSetViewModel

@Composable
internal fun BoxSetScreen(app: SiloAppState, page: Shelf.BoxSet) {
    val model = produceState<BoxSetViewModel?>(null, page) {
        // The model starts its first read on construction, after the last progress sample.
        app.awaitPlaybackStop()
        val vm = BoxSetViewModel(app.catalogRepository, page.id, page.library)
        value = vm
        try {
            app.accessChanges.changes(vm.accessChanges).collect { vm.refreshAfterAccessChange() }
        } finally {
            vm.viewModelScope.cancel()
        }
    }.value
    if (model != null && LocalWindowInfo.current.isWindowFocused) {
        LaunchedEffect(model) { model.onScreenResumed() }
    }
    val state = model?.uiState?.collectAsState()?.value
    val detail = state?.detail
    val next = detail?.let { boxSetNextMovie(it.items) }
    if (model == null || detail == null || next == null) {
        val error = state?.error
        RegisterTvInput { action ->
            if (action == TvAction.Back) app.back()
            else if (error != null && (action == TvAction.Select || action == TvAction.Options)) model.retry()
        }
        when {
            state == null || state.isLoading -> LoadingView()
            error != null -> EmptyView(MediaGlyph.Stack, page.title,
                "${error.toDisplayString()}    {Select} Retry")
            else -> EmptyView(MediaGlyph.Stack, "Box set unavailable",
                "This box set is no longer visible to your profile.    {Back} Go back")
        }
        return
    }

    val set = detail.boxSet
    val movies = detail.items
    LaunchedEffect(set) {
        // Search survives navigation. A collection can appear in more than one library.
        app.searchItems = app.searchItems.map { item ->
            val card = item.boxSetCard
            if (card?.id == set.id && card.libraryId == set.libraryId) item.copy(boxSet = set) else item
        }
        app.trace("shelf-loaded:${page.title}:count=${movies.size}")
    }
    fun selectedIndex() = movies.indexOfFirst { it.contentId == page.movieId }.takeIf { it >= 0 }
        ?: page.focus.coerceAtMost(movies.lastIndex)
    fun focus(i: Int) {
        page.focus = i
        page.movieId = movies[i].contentId
    }
    var menu by remember { mutableStateOf<BrowseItem?>(null) }
    LaunchedEffect(movies) {
        if (page.movieId != null) focus(selectedIndex())
        if (menu?.contentId != page.movieId) menu = null
    }
    fun playNext() {
        page.movieId = null
        app.openPlayer(next.contentId, page.libraryId, startPosition = next.boxSetResumePosition() ?: 0.0, titleHint = next.title)
    }
    fun open(i: Int, play: Boolean = false) {
        focus(i)
        app.openCard(movies[i], page.libraryId, play)
    }

    fun options(movie: BrowseItem) {
        var user = movie.userState ?: MediaItemUserState()
        for (intent in app.mediaActions.memberships.readWitnesses()) {
            if (intent.key.itemId == movie.contentId) user = user.withMembership(intent.key.kind, intent.present)
        }
        menu = movie.copy(userState = user)
    }
    menu?.let { item ->
        GridCardActions(app, item, { menu = null }) { updated ->
            // CardActions only publishes a change after the server confirms the write.
            val watched = updated.userState?.played == true
            if (watched != (item.userState?.played == true)) {
                model.onMovieWatchedChanged(item.contentId, watched)
                model.onMovieWatchedWriteSucceeded(item.contentId)
            }
        }
        return
    }
    val scope = rememberCoroutineScope()
    val input = remember { ShellContentInput(scope) }
    DisposableEffect(movies) { onDispose { input.release(cancelled = true) } }
    RegisterTimedTvInput(onRelease = { action, cancelled ->
        if (action == TvAction.Select) input.release(cancelled)
    }) { action, held ->
        if (action == TvAction.Select && held > 0) return@RegisterTimedTvInput
        input.release(cancelled = true)
        // A direction and a tap can arrive before Compose draws the new selection.
        val index = selectedIndex()
        when {
            action == TvAction.Back -> app.back()
            page.movieId == null -> when (action) {
                TvAction.Select, TvAction.PlayPause -> playNext()
                TvAction.Down -> focus(0)
                else -> Unit
            }
            action == TvAction.Up -> page.movieId = null
            action == TvAction.Left && index > 0 -> focus(index - 1)
            action == TvAction.Right && index < movies.lastIndex -> focus(index + 1)
            action == TvAction.PlayPause -> open(index, play = true)
            action == TvAction.Select -> input.select(movies[index], ::options) { open(index) }
            action == TvAction.Options -> options(movies[index])
        }
    }

    val scroll = rememberScrollState()
    val onPlay = page.movieId == null
    val index = selectedIndex()
    val offset = if (onPlay) 0 else (index - 1).coerceAtLeast(0)
    val row = rememberLazyListState(offset)
    LaunchedEffect(onPlay, scroll.maxValue) { scroll.animateScrollTo(if (onPlay) 0 else scroll.maxValue) }
    LaunchedEffect(offset, movies.size) { row.animateScrollToItem(offset) }
    Box(Modifier.fillMaxSize()) {
        set.backdropUrl.artworkRef(set.backdropThumbhash)?.let {
            PreviewBackdrop(it, Modifier.fillMaxWidth(.65f).fillMaxHeight(.7f).align(Alignment.TopEnd))
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical = 24.dp), verticalArrangement = Arrangement.Center) {
            Column(Modifier.fillMaxWidth(.7f).padding(start = 54.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(set.title, style = MaterialTheme.typography.displayMedium, color = TvColors.OnSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val facts = set.heroFacts().joinToString("    ·    ") { it.toDisplayString() }
                Text("Box set    ·    $facts", color = TvColors.SecondaryText)
                set.overview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = TvColors.SecondaryText, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                TvActionButton(set.playLabel(next).toDisplayString(), onPlay, primary = true,
                    icon = { MediaIcon(MediaGlyph.Play, it, Modifier.size(22.dp)) }, onClick = ::playNext)
            }
            Row(Modifier.fillMaxWidth().padding(start = 54.dp, end = 54.dp, top = 26.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Movies", style = MaterialTheme.typography.headlineMedium, color = TvColors.OnSurface)
                PromptText(if (onPlay) "{Down} Browse movies     {Back} Back" else "{PlayPause} Play     {Options} More     {Back} Back",
                    style = MaterialTheme.typography.labelMedium)
            }
            LazyRow(state = row, contentPadding = PaddingValues(horizontal = 54.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                itemsIndexed(movies, key = { _, item -> item.contentId }) { i, item ->
                    BoxSetMovie(item, !onPlay && i == index) { open(i) }
                }
            }
        }
    }
}

@Composable
internal fun BoxSetMovie(item: BrowseItem, focused: Boolean, current: Boolean = false, onClick: () -> Unit) {
    PosterCard(item.title, item.artwork(), focused, mediaType = item.type,
        badges = if (current) listOf("This film") else emptyList(),
        caption = item.caption(), progress = item.progressFraction(), status = CardWatchStatus.of(item.userState),
        overlays = remember(item) { OverlayDataExtractor.fromBrowseItem(item) }, onClick = onClick)
}
