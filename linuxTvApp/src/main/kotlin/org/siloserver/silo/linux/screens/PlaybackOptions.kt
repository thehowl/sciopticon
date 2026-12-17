package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.playback.VideoChoices
import org.siloserver.silo.linux.playback.TrackOption
import org.siloserver.silo.linux.cast.VideoRemote
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3

private data class Choice(
    val text: String,
    val selected: Boolean = false,
    val detail: String? = null,
    val choose: () -> Unit,
)

@Composable
internal fun PlaybackOptions(
    app: SiloAppState,
    session: DesktopPlaybackSession,
    engine: VideoEngine,
    remote: VideoRemote?,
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
    val media = remember { VideoChoices(session, engine) }
    val tracks = media.tracks
    val quality = media.quality
    val qualities = media.qualities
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
    fun choose(selection: SelectedPlaybackTracksV3?) {
        if (selection == null) onDismiss() else onChange(quality, selection)
    }
    fun selectSubtitle(track: TrackOption?) {
        val selection = media.selectSubtitle(track)
        if (selection == null) app.trace("player-subtitle:id=${track?.id ?: -1}")
        choose(selection)
    }
    var tools by remember { mutableStateOf(false) }
    if (tools) {
        SubtitleTools(app, session, positionMs, onRefresh) { tools = false }
        return
    }
    val choices = when (page) {
        "Audio" -> buildList {
            add(Choice("Off", media.audioId == null) { choose(media.selectAudio(null)) })
            media.audio.forEach { track ->
                add(Choice(track.title, track.id == media.audioId) { choose(media.selectAudio(track)) })
            }
        }
        "Subtitles" -> buildList {
            add(Choice("Off", media.subtitleId == null) { selectSubtitle(null) })
            media.subtitles.forEach { track ->
                add(Choice(track.title, track.id == media.subtitleId, track.detail) { selectSubtitle(track) })
            }
            if (media.canDelay) {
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
            if (remote != null) {
                val status = when {
                    !remote.enabled -> "Off"
                    remote.connected != null -> "Disconnect"
                    else -> remote.status
                }
                add(Choice("Remote Control", detail = status) { remote.toggle() })
            }
            if (session.episode != null && session.request.allowAlternateVersions != false) {
                add(Choice("Play next automatically: " + if (autoplay) "On" else "Off") { onAutoplay(!autoplay) })
            }
            add(Choice("Return to video", choose = onDismiss))
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(page, index) { list.scrollToItem((index - 2).coerceAtLeast(0)) }
    LaunchedEffect(page) {
        app.trace("playback-menu:$page:items=${choices.size}:audio=${media.decodedAudio.size}:subtitles=${media.inventory.size}:qualities=${qualities.size}")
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
            Modifier.width(420.dp).background(TvColors.SurfaceVariant, TvPanelShape).padding(horizontal = 12.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(page, modifier = Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.headlineMedium, color = TvColors.OnSurface)
            LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(choices) { i, choice ->
                    val focused = index == i
                    val color = if (focused) TvColors.FocusedContent else TvColors.OnSurface
                    Row(
                        Modifier.fillMaxWidth().clip(TvCardShape)
                            .background(if (focused) TvColors.FocusedContainer else Color.Transparent)
                            .clickable { index = i; choice.choose() }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(choice.text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                            color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!choice.detail.isNullOrBlank()) {
                            Text(choice.detail, style = MaterialTheme.typography.bodySmall, color = color.copy(alpha = 0.75f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (page != "Playback") {
                            Text(if (choice.selected) "✓" else "", modifier = Modifier.width(18.dp),
                                style = MaterialTheme.typography.labelLarge, color = color)
                        }
                    }
                }
            }
            if (remote != null && page == "Playback" && choices[index].text == "Remote Control") {
                val help = when {
                    !remote.enabled -> "Let a phone on this network request control of this video."
                    remote.connected != null -> "Turn off Remote Control to disconnect ${remote.connected?.name}."
                    else -> "In Silo on your phone, open Remote Control and choose Sciopticon."
                }
                Text(help, modifier = Modifier.padding(horizontal = 12.dp), color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyMedium)
            }
            PromptText("{Select} Select   ·   {Back} Back", modifier = Modifier.padding(horizontal = 12.dp),
                color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
