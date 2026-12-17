package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.playback.PlaybackTrackIdentityV3
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.playback.isUnplayableSubtitle
import org.siloserver.silo.model.playback.playbackQualityMenu

private data class Choice(val text: String, val selected: Boolean = false, val choose: () -> Unit)

@Composable
internal fun PlaybackOptions(
    app: SiloAppState,
    session: DesktopPlaybackSession,
    engine: VideoEngine,
    autoplay: Boolean,
    positionMs: Long,
    subtitleDelayMs: Long,
    onDelay: (Long) -> Unit,
    onRefresh: () -> Unit,
    onAutoplay: (Boolean) -> Unit,
    onChange: (String, SelectedPlaybackTracksV3) -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember { mutableStateOf("Playback") }
    var index by remember { mutableStateOf(0) }
    var parentIndex by remember { mutableStateOf(0) }
    val tracks = session.plan.selectedTracks
    val quality = session.request.qualityPreference
    val audio = remember { engine.audioTracks() }
    val subtitles = remember { engine.subtitleTracks() }
    val qualities = remember { playbackQualityMenu(session.plan.availableQualities) }
    val inventory = session.plan.subtitle.inventory.filterNot { it.isUnplayableSubtitle() }
    val audioId = remember { engine.audioTrack() }
    val subtitleId = remember { engine.subtitleTrack() }
    fun open(name: String) {
        parentIndex = index
        index = 0
        page = name
    }
    fun back() {
        if (page == "Playback") onDismiss() else {
            page = "Playback"
            index = parentIndex
        }
    }
    fun selectAudio(id: Int) {
        engine.selectAudio(id)
        onDismiss()
    }
    fun selectSubtitle(id: Int) {
        engine.selectSubtitle(id)
        app.trace("player-subtitle:id=$id")
        onDismiss()
    }
    var tools by remember { mutableStateOf(false) }
    if (tools) {
        SubtitleTools(app, session, positionMs, onRefresh) { tools = false }
        return
    }
    val choices = when (page) {
        "Audio" -> buildList {
            add(Choice("Off", audioId < 0) { selectAudio(-1) })
            val source = session.version.audioTracks.orEmpty()
            if (source.size > audio.size && source.size > 1) {
                val file = session.plan.effectiveMediaFileId ?: session.version.fileId
                source.forEachIndexed { i, track ->
                    val label = listOfNotNull(track.title, track.language, track.codec, track.channelLayout).joinToString(" · ")
                    add(Choice(label.ifBlank { "Track ${i + 1}" }, tracks.audio?.index == i && audioId >= 0) {
                        onChange(quality, tracks.copy(audio = PlaybackTrackIdentityV3("file:$file:audio:$i", i)))
                    })
                }
            } else {
                audio.forEach { track -> add(Choice(track.label, audioId == track.id) { selectAudio(track.id) }) }
            }
        }
        "Subtitles" -> buildList {
            add(Choice("Off", subtitleId < 0 && tracks.subtitle == null) {
                if (tracks.subtitle == null) selectSubtitle(-1) else onChange(quality, tracks.copy(subtitle = null))
            })
            if (inventory.isEmpty()) {
                subtitles.forEach { track ->
                    add(Choice(track.label, subtitleId == track.id) { selectSubtitle(track.id) })
                }
            } else {
                inventory.forEach { item ->
                    val label = listOfNotNull(item.label, item.language, item.codec, "Forced".takeIf { item.forced })
                        .joinToString(" · ")
                    add(Choice(label.ifBlank { "Track ${item.combinedIndex + 1}" }, item.trackId == tracks.subtitle?.id) {
                        val selected = PlaybackTrackIdentityV3(item.trackId, item.combinedIndex)
                        onChange(quality, tracks.copy(subtitle = selected))
                    })
                }
            }
            if (subtitleId >= 0 || tracks.subtitle != null && session.plan.subtitle.artifact != null) {
                add(Choice("Delay: $subtitleDelayMs ms    ·    Earlier") { onDelay((subtitleDelayMs - 100).coerceAtLeast(-60000)) })
                add(Choice("Later (+100 ms)") { onDelay((subtitleDelayMs + 100).coerceAtMost(60000)) })
                add(Choice("Reset delay") { onDelay(0) })
            }
            if (session.request.allowAlternateVersions != false) {
                add(Choice("Find and manage subtitles") { tools = true })
            }
        }
        "Quality" -> qualities.map { option ->
            val label = listOfNotNull(option.name, option.bitrateLabel).joinToString(" · ")
            Choice(label, option.id == quality) { onChange(option.id, tracks) }
        }
        else -> buildList {
            add(Choice("Audio") { open("Audio") })
            add(Choice("Subtitles") { open("Subtitles") })
            if (qualities.isNotEmpty()) add(Choice("Quality") { open("Quality") })
            if (session.episode != null && session.request.allowAlternateVersions != false) {
                add(Choice("Play next automatically: " + if (autoplay) "On" else "Off") { onAutoplay(!autoplay) })
            }
            add(Choice("Return to video", choose = onDismiss))
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(page, index) { list.scrollToItem((index - 2).coerceAtLeast(0)) }
    LaunchedEffect(page) {
        app.trace("playback-menu:$page:items=${choices.size}:audio=${audio.size}:subtitles=${inventory.size}:qualities=${qualities.size}")
    }
    RegisterTvInput(priority = 10) { action ->
        when (action) {
            TvAction.Up -> index = (index - 1).coerceAtLeast(0)
            TvAction.Down -> index = (index + 1).coerceAtMost(choices.lastIndex)
            TvAction.Select, TvAction.Right -> choices[index].choose()
            TvAction.Left, TvAction.Back -> back()
            TvAction.Options, TvAction.Menu -> onDismiss()
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).padding(48.dp), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier.width(420.dp).background(TvColors.SurfaceVariant, TvPanelShape).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(page, style = MaterialTheme.typography.headlineMedium, color = TvColors.OnSurface)
            LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(choices) { i, choice ->
                    TvPillButton(
                        label = if (choice.selected) "✓  ${choice.text}" else choice.text,
                        focused = index == i,
                        onClick = { index = i; choice.choose() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Text("A Select   ·   B Back", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
