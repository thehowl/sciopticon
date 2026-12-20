package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.audiobook.AudiobookDetailFormatting
import org.siloserver.silo.audiobook.AudioPlaybackTrack
import org.siloserver.silo.audiobook.buildAudiobookTimeline
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.DetailRow
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.resumeSeconds
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.ebook.MediaRelatedItem
import org.siloserver.silo.model.playback.formatPlaybackQualityBitrate
import kotlin.math.roundToInt

internal fun ItemDetail.bookTitle() = AudiobookDetailFormatting.cleanTitle(title, audiobook?.series?.name)

internal fun ItemDetail.bookSeriesLine(): String? {
    val series = audiobook?.series ?: return null
    val name = series.name.trim().ifEmpty { return null }
    val index = AudiobookDetailFormatting.seriesIndex(contentId, title, series.entries.map { it.contentId to it.seriesIndex })
        ?: return name
    val total = AudiobookDetailFormatting.volume(title).total?.takeIf { it > 1 && it >= index }
    return "$name · Book $index" + total?.let { " of $it" }.orEmpty()
}

internal fun FileVersion.bookFormat() = listOfNotNull(
    codecAudio?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(),
    container?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(),
).distinct().joinToString(" · ").ifBlank { null }

internal class BookProgress(item: ItemDetail) {
    private val duration = item.audiobook?.totalDurationSeconds?.toDouble()?.takeIf { it > 0 }
        ?: item.userData?.durationSeconds?.takeIf { it.isFinite() && it > 0 }
    val timeline = buildAudiobookTimeline(item.versions, duration, item.userData?.lastFileId)
    val total = timeline?.totalSeconds ?: duration
        ?: item.runtime.takeIf { it > 0 }?.let { it * 60.0 }
    val resume = item.userData.resumeSeconds()
    val finished = resume == 0.0 && item.userData?.played == true
    val current = if (resume > 0) timeline?.chapters?.lastOrNull { it.startSeconds <= resume } else null
}

@Composable
internal fun BookStatus(progress: BookProgress) {
    val chapter = progress.current
    val count = progress.timeline?.chapters.orEmpty().size
    val position = progress.resume
    val total = progress.total
    val accent = Color(0xFFBCDAD6)
    val fraction = when {
        progress.finished -> 1f
        position > 0 && total != null -> (position / total).toFloat().coerceIn(0f, 1f)
        else -> null
    }
    val title = when {
        chapter != null -> chapter.heading(count)
        position > 0 -> "In progress"
        progress.finished -> "Finished"
        else -> "Not started"
    }
    fun time(seconds: Double) = formatPlayerTime((seconds * 1000).toLong())
    val details = buildList {
        if (position > 0) {
            if (chapter != null) add("${time(position - chapter.startSeconds)} into chapter")
            else add("${time(position)} listened")
            if (total != null) add("${time(total - position)} left in book")
        } else {
            if (total != null) add(time(total))
            if (count > 0) add(if (count == 1) "1 chapter" else "$count chapters")
        }
    }.joinToString("    ·    ")
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (fraction != null) {
            Box(Modifier.size(60.dp).drawBehind {
                val stroke = Stroke(width = 4.dp.toPx())
                drawCircle(Color.White.copy(.16f), style = stroke)
                drawArc(accent, -90f, 360f * fraction, false, style = stroke)
            }, contentAlignment = Alignment.Center) {
                val percent = if (progress.finished) 100 else (fraction * 100).roundToInt().coerceAtMost(99)
                Text("$percent%", color = TvColors.OnSurface, style = MaterialTheme.typography.labelMedium)
            }
        }
        Column {
            Text(title, color = accent, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (details.isNotEmpty()) Text(details, color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun AudioPlaybackTrack.partLabel(file: FileVersion? = null): String {
    val name = file?.fileName?.trim()?.takeIf { it.isNotEmpty() }
    val start = formatPlayerTime((startOffsetSeconds * 1000).toLong())
    val label = listOfNotNull("Part ${index + 1}", name).joinToString("  ·  ")
    return "$label    ·    $start"
}

/** Use the same books, in the same order, on the title page and in Explore book. */
internal fun ItemDetail.bookRows(progress: BookProgress, similar: List<BrowseItem>?) = buildList {
    fun neighbor(id: String, title: String) = id.isNotBlank() && id != contentId && title.isNotBlank()
    fun List<BrowseItem>.neighbors() = filter { neighbor(it.contentId, it.title) }.distinctBy { it.contentId }
    fun List<MediaRelatedItem>.cards() = map {
        BrowseItem(it.contentId, "audiobook", it.title, it.year ?: 0, posterUrl = it.posterUrl)
    }.neighbors()

    progress.timeline?.takeUnless { it.isSingle }?.let {
        add(DetailPosterRow(DetailRow.Parts, "Parts", parts = it.tracks))
    }
    audiobook?.series?.let { series ->
        val books = series.entries.cards()
        if (books.isNotEmpty()) add(DetailPosterRow(DetailRow.BookSeries, series.name.ifBlank { "In this series" }, books))
    }
    val narrations = audiobook?.otherNarrations.orEmpty().filter { neighbor(it.contentId, it.title) }.distinctBy { it.contentId }
    if (narrations.isNotEmpty()) {
        add(DetailPosterRow(DetailRow.Narrations, "Other narrations",
            items = narrations.map { BrowseItem(it.contentId, "audiobook", it.title, it.year ?: 0) },
            narrators = narrations.associate { it.contentId to AudiobookDetailFormatting.naturalJoin(it.narrators) }))
    }
    val author = audiobook?.related?.alsoByAuthor.orEmpty().cards()
    if (author.isNotEmpty()) add(DetailPosterRow(DetailRow.Author, "More by this author", author))
    val related = audiobook?.related?.similar.orEmpty().cards().ifEmpty { similar.orEmpty().neighbors() }
    if (related.isNotEmpty()) add(DetailPosterRow(DetailRow.Similar, "More like this", related))
}

internal fun DetailPosterRow.bookLabel(book: BrowseItem) = listOfNotNull(
    narrators[book.contentId]?.takeIf { it.isNotBlank() }, book.title, book.caption(),
).joinToString("    ·    ")

@Composable
internal fun BookContents(
    app: SiloAppState, route: AppRoute.Detail, item: ItemDetail, rows: List<DetailPosterRow>, loadingSimilar: Boolean,
    progress: BookProgress, chaptersOnly: Boolean, back: () -> Unit,
) {
    val timeline = progress.timeline
    val sections = remember(rows) {
        rows.filter { it.items.isNotEmpty() }.associateBy { if (it.kind == DetailRow.BookSeries) "In this series" else it.title }
    }
    var page by remember { mutableStateOf(if (chaptersOnly) "Chapters" else route.returnBookList) }
    val focus = remember { mutableIntStateOf(route.returnBookMenu) }
    var previousCount by remember { mutableIntStateOf(-1) }
    var about by remember { mutableStateOf(false) }
    if (about) {
        TitleInformation(item) { about = false }
        return
    }
    val title = page
    val section = sections[title]
    val partFiles = if (title == "Parts") remember(item) { item.versions.associateBy { it.fileId } } else emptyMap()
    fun play(seconds: Double) {
        // Pass a whole-book offset. The player resolves the part and its local time.
        app.openPlayer(item.contentId, route.libraryId, startPosition = seconds, titleHint = item.title)
    }
    val options = buildList {
        if (title == "Chapters") {
            timeline?.chapters?.forEach { chapter ->
                add(TvOption(chapter.optionLabel(progress.current?.index, showPart = !timeline.isSingle)) {
                    play(chapter.startSeconds)
                })
            }
        } else if (title == "Parts") {
            timeline?.tracks?.forEach { part ->
                add(TvOption(part.partLabel(partFiles[part.fileId])) { play(part.startOffsetSeconds) })
            }
        } else if (section != null) {
            section.items.forEachIndexed { index, entry ->
                add(TvOption(section.bookLabel(entry)) {
                    route.returnBookList = title
                    route.returnBookMenu = focus.intValue
                    route.returnBookIndex = index
                    app.openDetail(entry.contentId, null, entry.title, "audiobook")
                })
            }
        } else if (title == null) {
            if (timeline != null && timeline.chapters.isNotEmpty()) add(TvOption("Chapters    ·    ${timeline.chapters.size}") { page = "Chapters" })
            if (timeline != null && !timeline.isSingle) add(TvOption("Parts    ·    ${timeline.tracks.size}") { page = "Parts" })
            sections.forEach { (name, row) -> add(TvOption("$name    ·    ${row.items.size}") { page = name }) }
            add(TvOption("About") { about = true })
        }
    }
    // A recommendation can arrive after focus has already reached About or Back.
    if (title == null) LaunchedEffect(options.size) {
        if (previousCount >= 0 && focus.intValue >= previousCount - 1) focus.intValue += options.size - previousCount
        previousCount = options.size
    }
    val selection = if (title == null) focus else remember(title) {
        mutableIntStateOf(if (title == "Chapters") progress.current?.index ?: 0 else route.returnBookIndex)
    }
    fun close() {
        if (chaptersOnly || page == null) back() else {
            page = null
            route.returnBookList = null
            route.returnBookIndex = 0
        }
    }
    LaunchedEffect(title, options.size) {
        app.trace("book-contents:page=${title ?: "Book"}:count=${options.size}:focus=${selection.intValue}")
    }
    val heading = section?.title ?: title
    val part = if (title == "Parts") timeline?.tracks?.getOrNull(selection.intValue) else null
    val hint = when {
        part != null -> {
            val file = partFiles[part.fileId]
            val details = listOfNotNull(
                "Duration ${formatPlayerTime((part.durationSeconds * 1000).toLong())}",
                file?.bookFormat(),
                file?.bitrate?.let { formatPlaybackQualityBitrate(it / 1000) },
            ).joinToString("  ·  ")
            "$details\n{Select} Play part     {Back} Back"
        }
        title == "More like this" && section == null && loadingSimilar -> "Looking for similar books…"
        title != null && options.isEmpty() -> "No books are available here."
        else -> "{Select} Select     {Back} Back"
    }
    // The position counter should count only chapters or parts, as it does in the player.
    val choices = if (title == "Chapters" || title == "Parts") options else options + TvOption("Back", ::close)
    TvOptionList(heading ?: item.bookTitle(), choices, ::close, hint, focus = selection, preview = {
        val poster = if (section == null) item.posterUrl else section.items.getOrNull(selection.intValue)?.posterUrl
        BookCover(poster, size = 260.dp)
    })
}
