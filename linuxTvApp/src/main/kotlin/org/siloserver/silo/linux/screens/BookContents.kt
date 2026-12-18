package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import org.siloserver.silo.audiobook.AudiobookDetailFormatting
import org.siloserver.silo.audiobook.buildAudiobookTimeline
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.ebook.MediaRelatedItem

internal fun ItemDetail.bookTitle() = AudiobookDetailFormatting.cleanTitle(title, audiobook?.series?.name)

@Composable
internal fun BookContents(
    app: SiloAppState, route: AppRoute.Detail, item: ItemDetail, similar: List<BrowseItem>?, back: () -> Unit,
) {
    val book = item.audiobook
    val timeline = remember(item) {
        buildAudiobookTimeline(item.versions, book?.totalDurationSeconds?.toDouble(), item.userData?.lastFileId)
    }
    val sections = remember(item, similar) {
        buildMap {
            fun addBooks(label: String, entries: List<MediaRelatedItem>) {
                val books = entries.filter { it.contentId.isNotBlank() && it.contentId != item.contentId }.distinctBy { it.contentId }
                if (books.isNotEmpty()) put(label, books)
            }
            book?.series?.let { addBooks("In this series", it.entries) }
            addBooks("Other narrations", book?.otherNarrations.orEmpty().map {
                MediaRelatedItem(it.contentId, AudiobookDetailFormatting.naturalJoin(it.narrators).ifBlank { it.title }, it.year)
            })
            addBooks("More by this author", book?.related?.alsoByAuthor.orEmpty())
            addBooks("More like this", book?.related?.similar.orEmpty().ifEmpty {
                similar.orEmpty().map { MediaRelatedItem(it.contentId, it.title, it.year, it.posterUrl) }
            })
        }
    }
    var page by remember { mutableStateOf(route.returnBookList) }
    val focus = remember { mutableIntStateOf(route.returnBookMenu) }
    var previousCount by remember { mutableIntStateOf(-1) }
    var about by remember { mutableStateOf(false) }
    if (about) {
        TitleInformation(item) { about = false }
        return
    }
    val title = page
    val books = sections[title]
    fun play(seconds: Double) {
        // Pass a whole-book offset. The player resolves the part and its local time.
        app.openPlayer(item.contentId, route.libraryId, startPosition = seconds, titleHint = item.title)
    }
    val options = buildList {
        if (title == "Chapters") {
            timeline?.chapters?.forEach { chapter ->
                val name = chapter.title?.takeUnless { it.isBlank() || it.toIntOrNull() == chapter.index + 1 }
                    ?: "Chapter ${chapter.index + 1}"
                add(TvOption("$name    ·    ${formatPlayerTime((chapter.startSeconds * 1000).toLong())}") { play(chapter.startSeconds) })
            }
        } else if (title == "Parts") {
            timeline?.tracks?.forEach { part ->
                add(TvOption("Part ${part.index + 1}    ·    ${formatPlayerTime((part.startOffsetSeconds * 1000).toLong())}") {
                    play(part.startOffsetSeconds)
                })
            }
        } else if (books != null) {
            books.forEachIndexed { index, entry ->
                val year = entry.year?.takeIf { it > 0 }?.let { "    ·    $it" }.orEmpty()
                add(TvOption(entry.title + year) {
                    route.returnBookList = title
                    route.returnBookMenu = focus.intValue
                    route.returnBookIndex = index
                    app.openDetail(entry.contentId, null, entry.title, "audiobook")
                })
            }
        } else if (title == null) {
            if (timeline != null && timeline.chapters.isNotEmpty()) add(TvOption("Chapters    ·    ${timeline.chapters.size}") { page = "Chapters" })
            if (timeline != null && !timeline.isSingle) add(TvOption("Parts    ·    ${timeline.tracks.size}") { page = "Parts" })
            sections.forEach { (name, entries) -> add(TvOption("$name    ·    ${entries.size}") { page = name }) }
            add(TvOption("About") { about = true })
        }
    }
    // A recommendation can arrive after focus has already reached About or Back.
    if (title == null) LaunchedEffect(options.size) {
        if (previousCount >= 0 && focus.intValue >= previousCount - 1) focus.intValue += options.size - previousCount
        previousCount = options.size
    }
    val selection = if (title == null) focus else remember(title) { mutableIntStateOf(route.returnBookIndex) }
    fun close() {
        if (page == null) back() else {
            page = null
            route.returnBookList = null
            route.returnBookIndex = 0
        }
    }
    LaunchedEffect(title, options.size) { app.trace("book-contents:page=${title ?: "Book"}:count=${options.size}") }
    val heading = if (title == "In this series") book?.series?.name?.ifBlank { null } ?: title else title
    val hint = when {
        title == "More like this" && books == null && similar == null -> "Looking for similar books…"
        title != null && options.isEmpty() -> "No books are available here."
        else -> "{Select} Select     {Back} Back"
    }
    TvOptionList(heading ?: item.bookTitle(), options + TvOption("Back", ::close), ::close, hint, focus = selection, preview = {
        val poster = if (books == null) item.posterUrl else books.getOrNull(selection.intValue)?.posterUrl
        BookCover(poster, size = 260.dp)
    })
}
