package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.EmptyView
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.model.section.cappedForRow
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.viewmodel.HomeDismissal

@Composable
internal fun LibraryRecommendations(
    app: SiloAppState,
    route: AppRoute.LibraryOptions,
    mediaScope: String?,
    layout: LibraryRows?,
    loading: Boolean,
    error: String?,
    onDismissed: (SectionItem) -> Unit,
    refresh: () -> Unit,
) {
    val library = requireNotNull(route.library).id
    val strings = LocalStrings.current
    val memberships = app.mediaActions.memberships
    val actions by memberships.actions.collectAsState()
    val generation by memberships.generation.collectAsState()
    val sections = remember(layout, layout?.sections, actions, generation, strings) {
        layout?.membership?.project(layout.sections, actions, generation, discover = false).orEmpty()
            .filter { it.hasCards && (!it.featured || it.isCollectionRow) }.distinctBy { it.id }
            .map(strings::localized)
    }
    // Keep the entire profile slice available to Explore all.
    val rows = remember(sections) { sections.map { it.cappedForRow() } }
    val focus = rows.restore(route.rowFocus, home = true)
    val item = focus?.let { rows[it.row].items.getOrNull(it.column) }
    var menu by remember(focus?.sectionId, item?.contentId, item?.progressUpdatedAt, item?.seriesId) { mutableStateOf(false) }
    LaunchedEffect(layout, rows, loading, error) {
        if (focus != null) route.rowFocus = focus
        if (!loading) app.trace("recommended:${mediaScope ?: "all"}:rows=${rows.size}:" +
            "items=${rows.sumOf { it.items.size }}:collections=${rows.sumOf { it.collections.size }}")
    }
    fun open(row: Int, column: Int) {
        route.rowFocus = rows.select(row, column, home = true)
        val section = rows[row]
        val card = section.items.getOrNull(column)
        when {
            section.isCollectionRow -> {
                val group = section.collections[column]
                app.navigate(AppRoute.Shelf.Collection(group.id, group.title, library, group.isUserCollection, mediaScope))
            }
            card != null -> app.openHomeCard(card, library)
            else -> app.navigate(sections[row].destination(library, mediaScope))
        }
    }
    RegisterTvInput { action ->
        if (action == TvAction.Back) route.recommended = false
        if (focus == null) {
            if (!loading && action == TvAction.Select) refresh()
            return@RegisterTvInput
        }
        val row = focus.row
        val col = focus.column
        when (action) {
            TvAction.Left -> route.rowFocus = rows.select(row, col - 1, home = true)
            TvAction.Right -> route.rowFocus = rows.select(row, col + 1, home = true)
            TvAction.Up -> if (row > 0) route.rowFocus = rows.nearestCard(row - 1, col, home = true)
            TvAction.Down -> if (row < rows.lastIndex) route.rowFocus = rows.nearestCard(row + 1, col, home = true)
            TvAction.Select -> open(row, col)
            TvAction.Options -> if (item != null) menu = true
            TvAction.PlayPause -> if (item != null) {
                app.openPlayer(item.contentId, library, titleHint = item.title, typeHint = item.type)
            }
            TvAction.SeekForward -> if (error != null && !loading) refresh()
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 52.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${strings["library_recommended"]}    ·    ${route.title}", Modifier.weight(1f), color = TvColors.OnSurface,
                style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (focus != null && error != null) PromptText("Couldn’t update all rows   ·   {SeekForward} ${strings["common_retry"]}", color = TvColors.Error)
            PromptText("{Back} ${strings["filters_options"]}", color = TvColors.SecondaryText)
        }
        when {
            focus != null -> {
                SectionPreview(app, rows, focus, !menu, options = strings["detail_more"], onTranslated = refresh)
                SectionRows(rows, focus, home = true, highlighted = !menu, open = ::open)
            }
            loading -> LoadingView(strings["status_loading"])
            error != null -> EmptyView(MediaGlyph.Stack, strings["library_error_loadRecommendations"], "$error    ·    {Select} ${strings["common_retry"]}")
            else -> EmptyView(MediaGlyph.Compass, strings["library_noRecommendations"],
                "${strings["library_noRecommendationsBody"]}    {Select} ${strings["states_refresh"]}")
        }
    }
    if (menu && item != null && layout != null) {
        val progress = rows[focus.row].sectionType in HomeDismissal.sectionTypes
        val dismiss = if (progress) HomeDismissal.of(item)?.let { target ->
            CardDismissal(target) {
                val repo = app.sectionRepository
                val result = repo.dismissHomeItem(target.surface, item.contentId, target.anchor, layout.owner)
                if (result !is ApiResult.Success || !repo.isLibrarySectionAuthorityCurrent(layout.owner)) return@CardDismissal false
                onDismissed(item)
                app.homeViewModel?.refreshFromRealtime()
                refresh()
                true
            }
        } else null
        CardActions(app, item.contentId, item.type, item.title, item.userState, { menu = false }, dismiss) { refresh() }
    }
}
