package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.AudioPart
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.audiobook.AudiobookBookmark
import java.util.UUID

internal fun sleepMinutes(saved: Int) = sortedSetOf(0, 15, 30, 45, 60, 90, saved).toList()

/** One deadline across playback plans, audiobook parts and consecutive episodes. */
internal class ListeningState {
    var rate by mutableStateOf(1f)
    var sleepAt by mutableStateOf<Long?>(null)
        private set

    fun sleepIn(minutes: Int) {
        sleepAt = if (minutes == 0) null else System.nanoTime() + minutes * 60_000_000_000L
    }

    fun remaining() = sleepAt?.let { formatPlayerTime(((it - System.nanoTime()) / 1_000_000).coerceAtLeast(0)) }
}

private fun AudioPart.chapterName(ms: Long): String {
    val index = chapterIndex(ms)
    val chapter = timeline.chapters.getOrNull(index) ?: return "Part ${track.index + 1} of ${timeline.tracks.size}"
    return chapter.title?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}"
}

@Composable
internal fun AudioArtwork(audio: AudioPart, globalMs: Long, listening: ListeningState) {
    Box(Modifier.fillMaxSize().background(TvColors.Background), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 98.dp)) {
            audio.poster?.let {
                RemoteImage(url = it, modifier = Modifier.size(300.dp), contentScale = ContentScale.Fit)
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(audio.chapterName(globalMs), color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val timer = listening.remaining()?.let { "    ·    Sleep in $it" }.orEmpty()
                Text("${listening.rate}×$timer", color = TvColors.SecondaryText)
                PromptText("{Up} Chapters, speed, bookmarks and sleep timer", color = TvColors.SecondaryText)
            }
        }
    }
}

@Composable
internal fun AudioOptions(
    app: SiloAppState,
    session: DesktopPlaybackSession,
    globalMs: Long,
    listening: ListeningState,
    seek: (Long) -> Unit,
    dismiss: () -> Unit,
) {
    val audio = requireNotNull(session.audio)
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
        seek((seconds * 1000).toLong())
    }
    val options = buildList {
        val current = selected
        when {
            current != null -> {
                add(TvOption("Go to ${formatPlayerTime((current.positionSeconds * 1000).toLong())}") { jump(current.positionSeconds) })
                add(TvOption("Remove bookmark") { save(marks - current); selected = null })
            }
            page == "Chapters" -> audio.timeline.chapters.forEachIndexed { index, chapter ->
                val time = formatPlayerTime((chapter.startSeconds * 1000).toLong())
                val name = chapter.title?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}"
                add(TvOption("$time    $name") { jump(chapter.startSeconds) })
            }
            page == "Speed" -> listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { speed ->
                add(TvOption("$speed×") { listening.rate = speed; dismiss() })
            }
            page == "Sleep timer" -> sleepMinutes(app.viewing.timerMinutes).forEach { minutes ->
                add(TvOption(if (minutes == 0) "Off" else "$minutes minutes") {
                    listening.sleepIn(minutes)
                    app.viewing.rememberTimer(minutes)
                    dismiss()
                })
            }
            page == "Bookmarks" -> {
                add(TvOption("Bookmark ${formatPlayerTime(globalMs)}") {
                    save(marks + AudiobookBookmark(UUID.randomUUID().toString(), globalMs / 1000.0,
                        audio.chapterName(globalMs), createdAtMs = System.currentTimeMillis()))
                })
                marks.forEach { mark ->
                    val time = formatPlayerTime((mark.positionSeconds * 1000).toLong())
                    add(TvOption("$time    ${mark.chapterTitle.orEmpty()}") { selected = mark })
                }
            }
            else -> {
                if (audio.timeline.chapters.isNotEmpty()) add(TvOption("Chapters") { page = "Chapters" })
                add(TvOption("Speed    ${listening.rate}×") { page = "Speed" })
                add(TvOption("Bookmarks    ${marks.size}") { page = "Bookmarks" })
                add(TvOption("Sleep timer    ·    ${listening.remaining() ?: "Off"}") { page = "Sleep timer" })
                add(TvOption("Return to player", dismiss))
            }
        }
    }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        androidx.compose.runtime.key(page, selected) {
            val focus = remember {
                val saved = app.viewing.timerMinutes
                mutableIntStateOf(if (page == "Sleep timer" && listening.sleepAt == null) sleepMinutes(saved).indexOf(saved) else 0)
            }
            TvOptionList(page, options, ::back, session.title, focus = focus)
        }
    }
}
