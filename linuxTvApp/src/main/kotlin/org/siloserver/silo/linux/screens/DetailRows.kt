package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import org.siloserver.silo.audiobook.AudioPlaybackTrack
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.DetailPosterFocus
import org.siloserver.silo.linux.app.DetailRow
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.titleCount
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.PosterCard
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.CatalogBoxSetDetail
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.TrailerRailEntry
import org.siloserver.silo.model.catalog.boxSetCard
import org.siloserver.silo.model.catalog.boxSetRowWindow
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.toSearchCard
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.section.SectionCollectionCard
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.isAccessRefusal
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.viewmodel.ItemCollectionsRow
import org.siloserver.silo.viewmodel.detailSeed
import org.siloserver.silo.viewmodel.loadItemCollectionsRow

/** A collection preview ends with its collection. An "Also in" row has only collections. */
internal class DetailPosterRow(
    val kind: DetailRow,
    val title: String,
    val items: List<BrowseItem> = emptyList(),
    val collections: List<SectionCollectionCard> = emptyList(),
    val extras: List<TrailerRailEntry> = emptyList(),
    val parts: List<AudioPlaybackTrack> = emptyList(),
    val narrators: Map<String, String> = emptyMap(),
) {
    val boxSet = items.lastOrNull()?.boxSetCard
    val keys = items.map { it.contentId } + collections.map { "\u0000${it.rowKey}" } +
        extras.map { it.key } + parts.map { it.fileId.toString() }

    fun index(key: String?, current: String): Int = keys.indexOf(key).takeIf { it >= 0 }
        ?: keys.indexOf(current).coerceAtLeast(0)

    @Composable
    fun prompt(index: Int, current: String): String {
        val strings = LocalStrings.current
        val item = items.getOrNull(index)
        return when {
            parts.isNotEmpty() -> "{Select} Play part"
            extras.isNotEmpty() -> if (extras[index] is TrailerRailEntry.Remote) "{Select} YouTube options" else "{Select} ${strings["common_play"]}"
            item?.contentId == current -> "{PlayPause} ${strings["common_play"]}"
            items.isEmpty() -> "{Select} View collection"
            item == null || item.boxSetCard != null -> "{Select} ${strings["rows_exploreAll"]}"
            else -> "{Select} ${strings["detail_details"]}      {PlayPause} ${strings["common_play"]}"
        }
    }

    fun open(
        app: SiloAppState, route: AppRoute.Detail, index: Int, play: Boolean, showTrailer: (TrailerRailEntry.Remote) -> Unit,
    ) {
        val extra = extras.getOrNull(index)
        if (extra is TrailerRailEntry.Remote) return showTrailer(extra)
        val item = items.getOrNull(index)
        if (item?.contentId == route.contentId && !play) return
        route.returnPoster = DetailPosterFocus(kind, keys[index])
        when {
            parts.isNotEmpty() -> app.openPlayer(route.contentId, route.libraryId,
                startPosition = parts[index].startOffsetSeconds, titleHint = route.titleHint)
            extra is TrailerRailEntry.Local -> app.playExtra(extra, route.libraryId)
            item == null -> app.openCollection(collections[index - items.size])
            kind == DetailRow.Similar && !play -> app.openDetail(item.contentId, null, item.title, item.type,
                detailSeed(item, item.contentId), fromRecommendation = true)
            else -> app.openCard(item, boxSet?.libraryId?.toIntOrNull(), play)
        }
    }
}

@Composable
internal fun rememberDetailRows(
    app: SiloAppState, item: ItemDetail?, libraryId: Int?, reload: Int, similar: List<BrowseItem>?,
): List<DetailPosterRow> {
    if (item == null || item.type != "movie" && item.type != "series") return emptyList()
    var groups by remember { mutableStateOf<ItemCollectionsRow?>(null) }
    LaunchedEffect(reload) {
        app.accessChanges.changes.onStart { emit(Unit) }.collectLatest {
            val result = loadItemCollectionsRow(app.catalogRepository, item, libraryId)
            if (result is ApiResult.Success) groups = result.data
            else if (result.isAccessRefusal()) groups = null
        }
    }
    val showSets = item.type == "movie" && app.libraries.any { it.boxSetsEnabled && (libraryId == null || it.id == libraryId) }
    var boxSet by remember(showSets) { mutableStateOf<CatalogBoxSetDetail?>(null) }
    LaunchedEffect(showSets, reload) {
        if (!showSets) return@LaunchedEffect
        app.accessChanges.changes.onStart { emit(Unit) }.collectLatest {
            val result = app.catalogRepository.getItemBoxSet(item.contentId, libraryId)
            if (result is ApiResult.Success) boxSet = result.data
            else if (result.isAccessRefusal()) boxSet = null
        }
    }
    val slots = posterColumns() - 1
    val extras = remember(item.extras, item.videos) { item.playableExtras() }
    return remember(boxSet, groups, similar, extras, slots, app.libraries, app.viewing.showAudio) {
        buildList {
            val trailers = extras.takeIf { it.isNotEmpty() }?.let {
                DetailPosterRow(DetailRow.Extras, "Trailers and extras", extras = it)
            }
            if (item.type == "movie" && trailers != null) add(trailers)
            boxSet?.takeIf { it.items.isNotEmpty() }?.let { detail ->
                val current = detail.items.indexOfFirst { it.contentId == item.contentId }
                val window = boxSetRowWindow(detail.items.size, current, slots)
                add(DetailPosterRow(DetailRow.BoxSet, detail.boxSet.title,
                    detail.items.slice(window) + detail.boxSet.toSearchCard()))
            }
            val preview = groups as? ItemCollectionsRow.Preview
            val collections = (preview?.let { listOf(it.collection) } ?: (groups as? ItemCollectionsRow.AlsoIn)?.cards.orEmpty())
                .filter(app::showsCollection)
            if (collections.isNotEmpty()) {
                val titles = preview?.items.orEmpty().filterNot {
                    it.contentId == item.contentId || isEbookLikeLibraryType(it.type) ||
                        !app.viewing.showAudio && isAudiobookItemType(it.type)
                }.distinctBy { it.contentId }
                val heading = if (titles.isEmpty()) "Also in" else collections.single().title
                add(DetailPosterRow(DetailRow.Collections, heading, titles, collections))
            }
            if (item.type == "series" && trailers != null) add(trailers)
            if (!similar.isNullOrEmpty()) {
                val heading = when {
                    item.type != "series" -> "More like this"
                    similar.all { it.type == "series" } -> "Recommended series"
                    else -> "Recommended"
                }
                add(DetailPosterRow(DetailRow.Similar, heading, similar))
            }
        }
    }
}

@Composable
internal fun DetailPosters(
    row: DetailPosterRow, current: String, artwork: ArtworkRef?, previewUrl: String?,
    selected: Int?, modifier: Modifier, open: (Int) -> Unit,
) {
    // Two long narration labels can be wider than the viewport.
    val offset = if (row.kind == DetailRow.Narrations) selected ?: 0 else ((selected ?: 0) - 1).coerceAtLeast(0)
    val state = rememberLazyListState(offset)
    LaunchedEffect(selected, row.keys) {
        if (selected != null) state.animateScrollToItem(offset)
    }
    Column(modifier.padding(top = 18.dp)) {
        Text(row.title, color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            itemsIndexed(row.parts, key = { _, part -> part.fileId }) { i, part ->
                TvActionButton(part.partLabel(), selected == i,
                    icon = { MediaIcon(MediaGlyph.Play, it, Modifier.size(24.dp)) }) { open(i) }
            }
            itemsIndexed(row.items, key = { _, item -> item.contentId }) { i, item ->
                if (row.kind == DetailRow.Narrations) {
                    TvActionButton(row.bookLabel(item), selected == i, Modifier.widthIn(max = 680.dp),
                        icon = { MediaIcon(MediaGlyph.Headphones, it, Modifier.size(24.dp)) }) { open(i) }
                } else if (item.boxSetCard != null) {
                    PosterCard(LocalStrings.current["rows_exploreAll"], item.posterUrl.artworkRef(item.posterThumbhash), selected == i,
                        caption = item.caption(), fallbackLabel = item.title, onClick = { open(i) })
                } else TitlePoster(item, selected == i, item.contentId == current) { open(i) }
            }
            itemsIndexed(row.collections, key = { i, _ -> row.keys[row.items.size + i] }) { i, card ->
                val index = row.items.size + i
                PosterCard(if (row.items.isEmpty()) card.title else LocalStrings.current["rows_exploreAll"],
                    card.posterUrl.artworkRef(card.posterThumbhash), selected == index,
                    caption = card.itemCount.titleCount(), fallbackLabel = card.title, onClick = { open(index) })
            }
            itemsIndexed(row.extras, key = { _, entry -> entry.key }) { i, entry ->
                // Browsing a title should not contact YouTube.
                val still = when (entry) {
                    is TrailerRailEntry.Local -> entry.thumbnailUrl.artworkRef(entry.thumbhash)
                    is TrailerRailEntry.Remote -> artwork
                }
                BackdropCard(entry.title.toDisplayString(), still, selected == i, caption = entry.sourceLabel(),
                    previewUrl = previewUrl.takeIf { entry is TrailerRailEntry.Remote },
                    fallbackLabel = "", showPlayIcon = true, onClick = { open(i) })
            }
        }
    }
}

@Composable
internal fun TitlePoster(item: BrowseItem, focused: Boolean, current: Boolean = false, onClick: () -> Unit) {
    PosterCard(item.cardTitle(), item.artwork(), focused, mediaType = item.type,
        badges = if (current) listOf("This film") else emptyList(),
        caption = item.caption(), progress = item.progressFraction(), status = CardWatchStatus.of(item.userState),
        overlays = remember(item) { OverlayDataExtractor.fromBrowseItem(item) }, onClick = onClick)
}
