package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.LocalShowAdvisoryAge
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.catalog.EpisodeRange
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.titleRatings
import org.siloserver.silo.model.settings.EpisodeSpoilers

// The title header already shows the year. Use it as a fallback only on the full About page.
internal fun ItemDetail.detailFacts(includeYear: Boolean = false) = buildList {
    fun fact(label: String, text: String?) {
        if (!text.isNullOrBlank()) add(label to text)
    }
    fun List<String>.names() = map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString()
    fun credits(vararg jobs: String) = crew.filter { member ->
        jobs.any { it.equals(member.job?.trim(), ignoreCase = true) }
    }.map { it.name }.names()
    val fallback = year.takeIf { includeYear && it > 0 }?.toString()
    val released = detailDate(releaseDate)
    if (type == "episode") {
        fact("Aired", detailDate(airDate) ?: released ?: fallback)
    } else {
        val first = detailDate(firstAirDate)
        fact("Released", if (first == null) released ?: fallback else released?.takeUnless { it == first })
        fact("First aired", first)
        fact("Last aired", detailDate(lastAirDate)?.takeUnless { it == first })
    }
    fact("Directed by", credits("Director"))
    fact("Written by", credits("Writer", "Screenplay", "Story", "Teleplay"))
    fact("Studios", studios.names())
    fact("Networks", networks.names())
    fact("Countries", countries.names())
    fact("Genres", genres.names())
}

@Composable
internal fun DetailFacts(facts: List<Pair<String, String>>, focused: Boolean, modifier: Modifier, onRead: () -> Unit) {
    Column(modifier.padding(top = 18.dp).widthIn(max = 920.dp).clip(TvPanelShape)
        .background(if (focused) TvColors.SurfaceElevated else TvColors.Scrim)
        .then(if (focused) Modifier.border(2.dp, TvColors.FocusedContainer, TvPanelShape) else Modifier)
        .clickable(onClick = onRead).padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Details", color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge)
        facts.forEach { (label, text) ->
            Row(Modifier.fillMaxWidth()) {
                Text(label, Modifier.width(182.dp), color = TvColors.SecondaryText, style = MaterialTheme.typography.titleMedium)
                Text(text, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun TitleInformation(item: ItemDetail, onBack: () -> Unit) {
    val unwatched = item.type == "episode" && EpisodeSpoilers.isUnwatched(item.userData)
    val hide = LocalSpoilers.current.hidesOverview(unwatched)
    val showAdvisoryAge = LocalShowAdvisoryAge.current
    val progress = remember(item) { if (isAudiobookItemType(item.type)) BookProgress(item) else null }
    val facts = buildList {
        fun fact(label: String, text: String?) {
            if (!text.isNullOrBlank()) add(label to text)
        }
        fact("Original title", item.originalTitle?.takeUnless { it == item.title })
        addAll(item.detailFacts(includeYear = true))
        if (progress != null) {
            fact("Duration", progress.total?.let { formatPlayerTime((it * 1000).toLong()) })
            val tracks = progress.timeline?.tracks.orEmpty()
            val first = tracks.firstOrNull()?.fileId
            val file = item.versions.firstOrNull { it.fileId == first } ?: item.versions.firstOrNull()
            fact("Format", listOfNotNull(file?.bookFormat(), tracks.size.takeIf { it > 1 }?.let { "$it parts" }).joinToString(" · "))
        } else {
            fact("Duration", item.runtime.takeIf { it > 0 }?.let(::formatRuntime))
        }
        item.audiobook?.let { book ->
            fact("By", book.authorNames)
            fact("Narrated by", book.narratorNames)
            fact("Series", item.bookSeriesLine())
            fact("Publisher", book.publisher)
        }
        fact("Content rating", item.contentRating)
        if (showAdvisoryAge) fact("Suggested age", item.advisoryAgeBadgeLabel())
        fact("Ratings", item.titleRatings().joinToString("    ·    ") { "${it.name} ${it.display}" })
        fact("Language", item.originalLanguage?.takeIf { it.isNotBlank() }?.let(::language))
    }
    val description = if (hide) null else listOfNotNull(
        item.tagline?.let { if ("tagline" in item.machineTranslatedFields) "Translated by AI  ·  $it" else it },
        item.overview?.markTranslation(item.machineTranslatedFields),
    )
        .filter { it.isNotBlank() }.joinToString("\n\n")
    InformationPage(if (item.audiobook != null) item.bookTitle() else item.title, description, facts, onBack = onBack)
}

internal fun EpisodeRange.PartTabs.adjacentPart(action: TvAction): String {
    val step = if (action == TvAction.Left || action == TvAction.SeekBack) -1 else 1
    return parts[(selectedIndex + step).coerceIn(parts.indices)].contentId
}

@Composable
internal fun EpisodeTabs(tabs: EpisodeRange.PartTabs, onPart: (String) -> Unit, modifier: Modifier = Modifier) {
    val row = rememberLazyListState()
    val viewport = remember { derivedStateOf { row.layoutInfo.viewportSize } }
    val index = tabs.selectedIndex
    LaunchedEffect(index, viewport.value) {
        val layout = row.layoutInfo
        val selected = layout.visibleItemsInfo.firstOrNull { it.index == index }
        if (selected == null || selected.offset < 0 || selected.offset + selected.size > layout.viewportEndOffset) {
            row.scrollToItem((index - 1).coerceAtLeast(0))
        }
    }
    LazyRow(modifier, state = row, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(tabs.parts) { i, part ->
            TvPillButton("E${part.episodeNumber}", i == index, { onPart(part.contentId) })
        }
    }
}

@Composable
internal fun InformationPage(
    title: String,
    description: String?,
    facts: List<Pair<String, String>>,
    tabs: EpisodeRange.PartTabs? = null,
    onPart: (String) -> Unit = {},
    onBack: () -> Unit,
) {
    val part = tabs?.selected
    val scroll = key(part?.contentId) { rememberScrollState() }
    val scope = rememberCoroutineScope()
    RegisterTvInput { action ->
        when (action) {
            TvAction.Left, TvAction.Right, TvAction.SeekBack, TvAction.SeekForward -> if (tabs != null) {
                onPart(tabs.adjacentPart(action))
            }
            TvAction.Up, TvAction.Down -> {
                val distance = scroll.viewportSize * 2 / 3
                val position = scroll.value + if (action == TvAction.Up) -distance else distance
                scope.launch { scroll.animateScrollTo(position.coerceIn(0, scroll.maxValue)) }
            }
            TvAction.Back, TvAction.Select -> onBack()
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 98.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)) {
        val name = part?.title?.trim()?.takeIf { it.isNotEmpty() }
        Text(if (name == null) title else "$title   \u2068$name\u2069",
            color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (tabs != null) EpisodeTabs(tabs, onPart)
        val overview = if (part == null) description else part.overview?.trim()?.takeIf { it.isNotEmpty() }
            ?.markTranslation(part.machineTranslatedFields) ?: "No description available."
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!overview.isNullOrBlank()) {
                Text(overview, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(bottom = 12.dp))
            } else if (facts.isEmpty()) {
                Text("No information available.", color = TvColors.SecondaryText)
            }
            facts.forEach { (label, text) ->
                Row(Modifier.fillMaxWidth()) {
                    PromptText(label, Modifier.width(206.dp), color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge)
                    Text(text, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        val hint = if (scroll.maxValue > 0) "{Up}{Down} Scroll     " else ""
        val switch = if (tabs != null) "{Left}{Right} Episode     " else ""
        PromptText("$switch$hint{Back} Back", color = TvColors.SecondaryText)
    }
}
