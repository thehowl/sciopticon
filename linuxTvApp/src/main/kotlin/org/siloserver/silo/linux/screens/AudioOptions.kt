package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.siloserver.silo.audiobook.AudioPlaybackChapter
import org.siloserver.silo.audiobook.AudiobookChapter
import org.siloserver.silo.audiobook.AudiobookChapters
import org.siloserver.silo.audiobook.audiobookChapterLabel
import org.siloserver.silo.common.i18n.UiText
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.AudioPart
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.audioPositionMs
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.audiobook.AudiobookBookmark
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.network.getOrNull
import java.util.UUID
import kotlin.math.roundToInt

internal fun sleepMinutes(saved: Int) = sortedSetOf(0, 15, 30, 45, 60, 90, saved).toList()

/** One deadline across playback plans, audiobook parts and consecutive episodes. */
internal class ListeningState(private val app: SiloAppState) {
    private val rateKey = app.serverRegistry.activeEntry.value?.let {
        "narration:${it.id}:${it.accountId}:${app.activeProfile?.id}"
    }
    // Integer steps keep repeated 0.05× adjustments exact.
    private var steps by mutableIntStateOf(rateKey?.let { app.preferences.getInt(it, 20).coerceIn(10, 60) } ?: 20)
    val rate get() = steps / 20f

    fun adjustRate(delta: Int) { steps = (steps + delta).coerceIn(10, 60) }
    fun setRate(rate: Float) { steps = (rate * 20).roundToInt().coerceIn(10, 60) }
    fun saveRate() {
        rateKey?.let { app.preferences.edit().putInt(it, steps).apply() }
        app.trace("narration-default:$rate")
    }

    private data class Timer(val minutes: Int, val deadlineNs: Long)
    private var timer by mutableStateOf<Timer?>(null)
    val sleepAt get() = timer?.deadlineNs
    val timerMinutes get() = timer?.minutes

    fun sleepIn(minutes: Int) {
        timer = if (minutes == 0) null else Timer(minutes, System.nanoTime() + minutes * 60_000_000_000L)
    }

    @Composable
    fun countdown(): String? {
        val deadline = sleepAt ?: return null
        fun remaining() = formatPlayerTime((deadline - System.nanoTime()).coerceAtLeast(0) / 1_000_000)
        var text by remember(deadline) { mutableStateOf(remaining()) }
        LaunchedEffect(deadline) {
            while (System.nanoTime() < deadline) {
                kotlinx.coroutines.delay(1000)
                text = remaining()
            }
        }
        return text
    }
}

private val AudioPlaybackChapter.name: String?
    get() = (audiobookChapterLabel(index, title.orEmpty()) as? UiText.Raw)?.text

internal val AudioPlaybackChapter.displayTitle get() = name ?: "Chapter ${index + 1}"

internal fun AudioPlaybackChapter.heading(count: Int): String {
    val label = name?.takeUnless { it.equals("Chapter ${index + 1}", ignoreCase = true) }
    return "Chapter ${index + 1} of $count" + label?.let { "    ·    $it" }.orEmpty()
}

internal fun AudioPlaybackChapter.optionLabel(currentIndex: Int?, showPart: Boolean = false): String {
    val time = formatPlayerTime((startSeconds * 1000).toLong())
    val status = (if (index == currentIndex) "Current  ·  " else "") +
        (if (showPart) "Part ${trackIndex + 1}  ·  " else "")
    return "$displayTitle    ·    $status$time"
}

private val AudiobookBookmark.label: String
    get() = note?.takeIf { it.isNotBlank() } ?: chapterTitle?.takeIf { it.isNotBlank() } ?: "Bookmark"

private val AudiobookBookmark.time get() = formatPlayerTime((positionSeconds * 1000).toLong())

private fun AudioPart.chapterName(ms: Long): String =
    timeline.chapters.getOrNull(chapterIndex(ms))?.displayTitle ?: "Part ${track.index + 1} of ${timeline.tracks.size}"

@Composable
internal fun BookCover(url: String?, modifier: Modifier = Modifier, size: Dp = 312.dp, previewUrl: String? = null) {
    val cover = modifier.size(size).clip(TvCardShape).border(1.dp, Color.White.copy(.14f), TvCardShape)
    RemoteImage(url, cover, contentScale = ContentScale.Fit, previewUrl = previewUrl) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF375F64), Color(0xFF132126)))),
            contentAlignment = Alignment.Center) {
            MediaIcon(MediaGlyph.Headphones, Color(0xFFBCDAD6), Modifier.size(size * .37f), fill = 0f)
        }
    }
}

@Composable
internal fun rememberAudioDetail(app: SiloAppState, id: String, libraryId: Int?): ItemDetail? {
    // Share the cover, credits and description without delaying playback.
    return produceState<ItemDetail?>(null, id, libraryId) {
        val catalog = app.catalogRepository
        value = catalog.getCachedItemDetail(id, libraryId) ?: catalog.getItemDetail(id, libraryId).getOrNull()
    }.value
}

@Composable
internal fun AudioArtwork(session: DesktopPlaybackSession, detail: ItemDetail?, globalMs: Long, listening: ListeningState) {
    val audio = requireNotNull(session.audio)
    val poster = audio.poster ?: detail?.posterUrl
    val book = detail?.audiobook
    val chapters = audio.timeline.chapters
    val index = audio.chapterIndex(globalMs)
    val chapter = chapters.getOrNull(index)
    val accent = Color(0xFFBCDAD6)
    Row(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF182B30), TvColors.Surface, TvColors.Background)))
        .padding(start = 108.dp, end = 96.dp, bottom = 62.dp),
        horizontalArrangement = Arrangement.spacedBy(54.dp), verticalAlignment = Alignment.CenterVertically) {
        BookCover(poster)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(session.title, color = TvColors.OnSurface, style = MaterialTheme.typography.displayMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val credits = listOfNotNull(book?.authorNames, book?.narratorNames?.let { "Read by $it" }).joinToString("    ·    ")
            if (credits.isNotEmpty()) Text(credits, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (chapter != null) {
                Text(chapter.heading(chapters.size),
                    Modifier.padding(top = 12.dp), color = accent, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val start = chapter.startSeconds
                val end = chapter.endSeconds?.takeIf { it > start } ?: chapters.getOrNull(index + 1)?.startSeconds
                    ?: audio.timeline.totalSeconds
                if (end > start) {
                    val ratio = ((globalMs / 1000.0 - start) / (end - start)).toFloat().coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(.16f))) {
                        Box(Modifier.fillMaxWidth(ratio).height(4.dp).background(accent))
                    }
                }
            }
            val left = ((audio.durationMs - globalMs).coerceAtLeast(0) / listening.rate).toLong()
            val timer = listening.countdown()?.let { "    ·    Sleep in $it" }.orEmpty()
            Text("${formatPlayerTime(left)} left at ${listening.rate}×$timer", color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodyLarge)
            PromptText("{Up} Chapters, speed, bookmarks and sleep timer", Modifier.padding(top = 8.dp),
                color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun AudioOptions(
    app: SiloAppState,
    session: DesktopPlaybackSession,
    detail: ItemDetail?,
    globalMs: Long,
    listening: ListeningState,
    seek: (Long) -> Unit,
    dismiss: () -> Unit,
) {
    val audio = requireNotNull(session.audio)
    val about = detail?.takeIf { isAudiobookItemType(it.type) && !it.overview.isNullOrBlank() }
    val remaining = listening.countdown()
    val timerChoice = listening.timerMinutes ?: app.viewing.timerMinutes
    val storageKey = "bookmarks:${app.serverRegistry.activeEntry.value?.id}:${app.activeProfile?.id}:${session.contentId}"
    var marks by remember {
        val raw = app.preferences.getString(storageKey).orEmpty()
        mutableStateOf(runCatching { Json.decodeFromString<List<AudiobookBookmark>>(raw) }.getOrDefault(emptyList()))
    }
    fun save(items: List<AudiobookBookmark>) {
        marks = items.sortedBy { it.positionSeconds }
        app.preferences.edit().putString(storageKey, Json.encodeToString(marks)).apply()
        app.trace("bookmarks:count=${marks.size}")
    }
    var page by remember { mutableStateOf("Listening") }
    val menuFocus = remember { mutableIntStateOf(0) }
    var interval by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<AudiobookBookmark?>(null) }
    fun back() {
        when {
            selected != null -> selected = null
            page != "Listening" -> page = "Listening"
            else -> dismiss()
        }
    }
    fun jump(seconds: Double) {
        dismiss()
        seek(audioPositionMs(seconds))
    }
    val currentChapter = audio.chapterIndex(globalMs)
    val options = buildList {
        when {
            page == "Chapters" -> audio.timeline.chapters.forEach { chapter ->
                add(TvOption(chapter.optionLabel(currentChapter)) { jump(chapter.startSeconds) })
            }
            page == "Speed" -> {
                add(TvOption("Use ${listening.rate}×", dismiss))
                add(TvOption("Set ${listening.rate}× as audiobook default") { listening.saveRate(); dismiss() })
                listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f).forEach { speed ->
                    add(TvOption("$speed×" + if (speed == listening.rate) "    ·    Selected" else "") {
                        listening.setRate(speed)
                    })
                }
            }
            page == "Sleep timer" -> sleepMinutes(timerChoice).forEach { minutes ->
                val label = when {
                    minutes == 0 -> if (remaining == null) "Off    ·    Selected" else "Cancel timer"
                    minutes == 1 -> "1 minute"
                    else -> "$minutes minutes"
                }
                val status = if (minutes == listening.timerMinutes) "    ·    $remaining left" else ""
                add(TvOption(label + status) {
                    listening.sleepIn(minutes)
                    app.viewing.rememberTimer(minutes)
                    app.trace("sleep-timer:minutes=$minutes")
                    dismiss()
                })
            }
            page == "Bookmarks" -> {
                add(TvOption("Add bookmark    ·    ${formatPlayerTime(globalMs)}") {
                    save(marks + AudiobookBookmark(UUID.randomUUID().toString(), globalMs / 1000.0,
                        audio.chapterName(globalMs), createdAtMs = System.currentTimeMillis()))
                })
                marks.forEach { mark ->
                    add(TvOption("${mark.label}    ·    ${mark.time}") { jump(mark.positionSeconds) })
                }
            }
            else -> {
                if (audio.timeline.chapters.isNotEmpty()) add(TvOption("Chapters") { page = "Chapters" })
                add(TvOption("Speed    ${listening.rate}×") { page = "Speed" })
                add(TvOption("Bookmarks    ${marks.size}") { page = "Bookmarks" })
                add(TvOption("Sleep timer    ·    ${remaining ?: "Off"}") { page = "Sleep timer" })
                fun skip(key: String, label: String) {
                    if (app.viewing.tapChoices(key).isNotEmpty()) add(TvOption("$label    ·    ${app.viewing.tapSeconds(key)} seconds") {
                        interval = key
                    })
                }
                skip(SettingKeys.PLAYER_AUDIOBOOK_SKIP_BACK_SECONDS, "Skip back")
                skip(SettingKeys.PLAYER_AUDIOBOOK_SKIP_FORWARD_SECONDS, "Skip forward")
                if (about != null) add(TvOption("About this book") { page = "About" })
                add(TvOption("Return to player", dismiss))
            }
        }
    }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        if (page == "About" && about != null) {
            LaunchedEffect(Unit) { app.trace("book-about:open") }
            TitleInformation(about, ::back)
            return@Box
        }
        interval?.let { key ->
            TapIntervalPicker(app, key) { interval = null }
            return@Box
        }
        androidx.compose.runtime.key(page) {
            val focus = if (page == "Listening") menuFocus else remember {
                mutableIntStateOf(when {
                    page == "Chapters" -> currentChapter.coerceAtLeast(0)
                    page == "Sleep timer" -> sleepMinutes(timerChoice).indexOf(timerChoice)
                    else -> 0
                })
            }
            val pending = selected
            if (pending != null) {
                TvOptionList("Remove bookmark?", listOf(TvOption("Cancel", ::back), TvOption("Remove bookmark") {
                    save(marks - pending)
                    focus.intValue = 0
                    selected = null
                }), ::back, "${pending.label}    ·    ${pending.time}")
            } else {
                val speed = page == "Speed"
                val bookmarks = page == "Bookmarks"
                val chapters = remember(audio) {
                    audio.timeline.chapters.map { AudiobookChapter(it.startSeconds, it.endSeconds ?: it.startSeconds) }
                }
                val previous = if (page == "Listening" && chapters.size > 1 && currentChapter >= 0) {
                    AudiobookChapters.previousChapterTarget(chapters, globalMs / 1000.0)
                } else null
                val next = chapters.getOrNull(currentChapter + 1)
                val hint = when {
                    previous != null && focus.intValue == 0 -> {
                        val backLabel = if (previous == chapters[currentChapter].startSeconds) "Restart chapter" else "Previous chapter"
                        "{Select} Browse chapters\n{Left} $backLabel" + if (next == null) "" else "\n{Right} Next chapter"
                    }
                    speed -> "{Left} Slower    {Right} Faster    ·    0.05× steps\nThe default applies to audiobooks on this device."
                    bookmarks && marks.isEmpty() -> "No bookmarks yet.\nBookmarks are saved on this device."
                    bookmarks && focus.intValue > 0 -> "{Select} Jump to bookmark\n{Options} Remove bookmark"
                    else -> session.title
                }
                TvOptionList(page, options, ::back, hint, focus = focus,
                    onOptions = if (bookmarks) { index -> selected = marks.getOrNull(index - 1) } else null,
                    error = app.viewing.error.takeIf { page == "Listening" }, busy = page == "Listening" && app.viewing.busy,
                    adjust = { delta ->
                        if (speed) {
                            listening.adjustRate(delta)
                            focus.intValue = 0
                        } else if (previous != null && focus.intValue == 0) {
                            if (delta < 0) jump(previous)
                            else if (next != null) jump(next.startSeconds)
                        }
                    })
            }
        }
    }
}
