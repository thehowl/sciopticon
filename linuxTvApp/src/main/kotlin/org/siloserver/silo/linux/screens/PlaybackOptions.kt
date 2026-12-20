package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.domain.player.IntroSkipMode
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.MpvVideoEngine
import org.siloserver.silo.linux.playback.atBrightness
import org.siloserver.silo.linux.playback.audioCodecLabel
import org.siloserver.silo.linux.playback.inSubtitleMenuOrder
import org.siloserver.silo.linux.playback.optionLabel
import org.siloserver.silo.linux.playback.toneMapsOriginal
import org.siloserver.silo.linux.playback.videoCodecLabel
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.playback.VideoSizing
import org.siloserver.silo.linux.playback.VideoStats
import org.siloserver.silo.linux.playback.VideoChoices
import org.siloserver.silo.linux.playback.TrackOption
import org.siloserver.silo.linux.cast.DiscoveryStatus
import org.siloserver.silo.linux.cast.VideoRemote
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.nextEnabled
import org.siloserver.silo.model.playback.PlaybackSubtitleModeV3
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.settings.PlaybackSettingsKeys
import org.siloserver.silo.playback.SubtitleSyncController
import org.siloserver.silo.playback.statusLabelFor
import org.siloserver.silo.playback.trickplay.TrickplayPreviews
import org.siloserver.silo.player.DolbyVisionDetection
import java.util.Locale

private enum class PlaybackPanel(val icon: MediaGlyph) {
    Audio(MediaGlyph.Volume), Subtitles(MediaGlyph.Captions), Playback(MediaGlyph.Sliders)
}

@Composable
private fun PlaybackPanels(active: PlaybackPanel, open: (PlaybackPanel) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        PromptText("{SeekBack}")
        PlaybackPanel.entries.forEach { panel ->
            val selected = panel == active
            val tint = if (selected) TvColors.FocusedContent else TvColors.OnSurface
            Row(
                Modifier.clip(TvCardShape)
                    .background(if (selected) TvColors.FocusedContainer else TvColors.SubtleSurface)
                    .clickable { open(panel) }.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                MediaIcon(panel.icon, tint, Modifier.size(24.dp), panel.name, fill = 0f)
                Text(panel.name, color = tint, style = MaterialTheme.typography.labelLarge)
            }
        }
        PromptText("{SeekForward}")
    }
}

// The panel is opaque, so a short gradient can soften clipped rows without an offscreen layer.
private fun Modifier.scrollEdges(list: LazyListState) = drawWithCache {
    val panel = TvColors.SurfaceVariant
    val clear = panel.copy(alpha = 0f)
    val top = Brush.verticalGradient(listOf(panel, clear), endY = 16.dp.toPx())
    val bottom = Brush.verticalGradient(listOf(clear, panel), startY = size.height - 32.dp.toPx())
    onDrawWithContent {
        drawContent()
        if (list.canScrollBackward) drawRect(top)
        if (list.canScrollForward) drawRect(bottom)
    }
}

private fun String?.rangeLabel(): String? {
    val value = this?.trim()?.takeUnless { it.isEmpty() || it.equals("unknown", ignoreCase = true) } ?: return null
    return when {
        DolbyVisionDetection.hdrFormatIndicatesDolbyVision(value) -> "Dolby Vision"
        value.equals("hdr10_plus", ignoreCase = true) -> "HDR10+"
        else -> value.uppercase().replace('_', ' ')
    }
}

private data class PlaybackSample(val stats: VideoStats, val audioId: Int?, val subtitleId: Int?, val kbps: Int?)

// The decoder can switch tracks without a new plan or a moving clock.
// Only sample while the controls or Media info are on screen.
@Composable
private fun playbackSample(media: VideoChoices, engine: VideoEngine, throughput: (() -> Int?)? = null): PlaybackSample {
    fun read() = PlaybackSample(engine.stats(), media.audioId, media.subtitleId, throughput?.invoke())
    var sample by remember(media) { mutableStateOf(read()) }
    LaunchedEffect(media) {
        while (isActive) {
            delay(500)
            sample = read()
        }
    }
    return sample
}

private fun VideoStats.pictureLabel(): String? {
    val size = if ((width ?: 0) > 0 && (height ?: 0) > 0) "$width × $height" else null
    return listOfNotNull(size, videoCodecLabel(videoCodec)).joinToString(" · ").ifEmpty { null }
}

private fun VideoChoices.subtitleDelivery(): String? = with(session.plan.subtitle) {
    when {
        burnedIn -> "Burned into video"
        hlsRendition != null -> "HLS track"
        embedded != null -> "Embedded"
        artifact != null -> if (mode == PlaybackSubtitleModeV3.CONVERT) "Converted file" else "Separate file"
        else -> null
    }
}

@Composable
internal fun StreamInfo(session: DesktopPlaybackSession, engine: VideoEngine) {
    val media = remember(session, engine) { VideoChoices(session, engine) }
    val sample = playbackSample(media, engine)
    val picture = listOfNotNull(
        session.deliveryLabel(),
        "Alternate version".takeIf { session.sourceFileId != session.request.fileId },
        sample.stats.pictureLabel(),
        if (session.toneMapsOriginal) "${session.plan.source.dynamicRange.rangeLabel() ?: "HDR"} → SDR" else null,
    )
    val audio = media.audio.find { it.id == sample.audioId }
    val codec = audioCodecLabel(sample.stats.audioCodec).takeIf { sample.audioId != null }
    val captions = media.subtitles.find { it.id == sample.subtitleId }
    Column(Modifier.widthIn(max = 540.dp), horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(picture.joinToString("  ·  "), color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            MediaIcon(MediaGlyph.Volume, TvColors.OnSurface, Modifier.size(20.dp), "Audio", fill = 0f)
            Text(listOfNotNull(audio?.title, codec).joinToString(" · ").ifBlank { "Off" }, Modifier.weight(1f, fill = false),
                color = TvColors.OnSurface, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            MediaIcon(MediaGlyph.Captions, TvColors.OnSurface, Modifier.size(20.dp), "Subtitles", fill = 0f)
            Text(captions?.title ?: media.subtitleDelivery() ?: "Off", Modifier.weight(1f, fill = false),
                color = TvColors.OnSurface, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private data class Choice(
    val text: String,
    val selected: Boolean = false,
    val detail: String? = null,
    val enabled: Boolean = true,
    val choose: () -> Unit,
)

@Composable
internal fun PlaybackOptions(
    app: SiloAppState,
    session: DesktopPlaybackSession,
    engine: VideoEngine,
    remote: VideoRemote?,
    listening: ListeningState,
    autoplay: Boolean,
    positionMs: Long,
    subtitleDelayMs: Long,
    sync: SubtitleSyncController,
    durationMs: Long,
    bufferedMs: LongRange?,
    previews: TrickplayPreviews<PreviewTile>?,
    throughput: () -> Int?,
    infoPlaying: Boolean?,
    onInfoToggle: () -> Unit,
    onPauseForMenu: () -> Unit,
    sizing: VideoSizing,
    onSizing: (VideoSizing) -> Unit,
    onSeek: (Long) -> Unit,
    onDelay: (Long) -> Unit,
    onRefresh: () -> Unit,
    onAutoplay: (Boolean) -> Unit,
    onVersion: (Int) -> Unit,
    onChange: (String, SelectedPlaybackTracksV3) -> Unit,
    onDismiss: () -> Unit,
) {
    if (engine is MpvVideoEngine) {
        DisposableEffect(engine) {
            engine.setSubtitlesVisible(false)
            onDispose { engine.setSubtitlesVisible(true) }
        }
    }
    var page by remember { mutableStateOf(PlaybackPanel.Playback.name) }
    var root by remember { mutableStateOf(PlaybackPanel.Playback) }
    val panel = PlaybackPanel.entries.firstOrNull { it.name == page } ?: PlaybackPanel.Playback
    var index by remember { mutableStateOf(0) }
    var parentIndex by remember { mutableStateOf(0) }
    var editedPreference by remember { mutableStateOf<String?>(null) }
    val media = remember(session) { VideoChoices(session, engine) }
    val sample = if (page == "Media info") playbackSample(media, engine, throughput) else null
    val audioId = if (sample != null) sample.audioId else media.audioId
    val subtitleId = if (sample != null) sample.subtitleId else media.subtitleId
    val activeAudio = media.audio.find { it.id == audioId }?.label ?: "Off"
    val activeSubtitle = media.subtitles.find { it.id == subtitleId }
    val tracks = media.tracks
    val quality = media.quality
    val qualities = media.qualities
    val versions = remember(session) { session.versionChoices }
    val versionLabels = remember(versions) {
        val labels = versions.map { it.videoLabel() }
        val counts = labels.groupingBy { it }.eachCount()
        labels.mapIndexed { i, label ->
            when {
                label.isBlank() -> "Version ${i + 1}"
                counts.getValue(label) > 1 -> "${i + 1}.  $label"
                else -> label
            }
        }
    }
    val playingVersion = versions.indexOfFirst { it.fileId == session.sourceFileId }
    val chapters = session.chapters
    val currentChapter = chapters.indexOfLast { it.startSeconds * 1000 <= positionMs }
    val speeds = remember(remote?.speed) {
        sortedSetOf(0.25, 0.5, 0.75, 0.9, 1.0, 1.1, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, remote?.speed ?: 1.0).toList()
    }
    val timers = sleepMinutes(app.viewing.timerMinutes)
    // Off precedes the tracks. A missing or disabled selection lands there too.
    fun initialRow(name: String) = when (name) {
        "Audio" -> media.audio.indexOfFirst { it.id == audioId } + 1
        "Subtitles" -> media.subtitleRows.indexOfFirst { it == activeSubtitle } + 1
        else -> 0
    }
    fun switchPanel(next: PlaybackPanel) {
        if (sample != null && infoPlaying == true) onPauseForMenu()
        root = next
        page = next.name
        index = initialRow(page)
    }
    fun open(name: String, initial: Int = initialRow(name)) {
        parentIndex = index
        index = initial.coerceAtLeast(0)
        page = name
    }
    fun back() {
        if (page == root.name) onDismiss() else {
            if (sample != null && infoPlaying == true) onPauseForMenu()
            page = root.name
            index = parentIndex
        }
    }
    fun choose(selection: SelectedPlaybackTracksV3?) {
        if (selection == null) onDismiss() else onChange(quality, selection)
    }
    fun adjustAudio(ms: Int) {
        app.viewing.saveAudioDelay(ms)
        engine.setAudioDelay(app.viewing.audioDelayMs)
    }
    fun selectSubtitle(track: TrackOption?) {
        val selection = media.selectSubtitle(track)
        if (selection == null) app.trace("player-subtitle:id=${track?.id ?: -1}")
        choose(selection)
    }
    var tools by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(false) }
    if (appearance) {
        val settings = app.viewing
        val position = remote?.positionOverride?.takeIf { engine is MpvVideoEngine }
        SubtitleOptions(settings, inPlayer = true, deferred = engine !is MpvVideoEngine, positionOverride = position) {
            if (engine is MpvVideoEngine) {
                val style = settings.appearance
                engine.applySubtitleStyle(style.copy(position = position?.value ?: style.position).atBrightness(settings.brightness.sdr))
            }
            appearance = false
        }
        return
    }
    var savingTracks by remember { mutableStateOf(false) }
    if (savingTracks) {
        val inventory = remember(media) { media.inventory.inSubtitleMenuOrder(session.preferredSubtitleLanguage) }
        TrackPreferences(app, session.owner, session.seriesId, session.contentId, session.sourceVersion, inventory) {
            savingTracks = false
        }
        return
    }
    if (tools) {
        SubtitleTools(app, media, positionMs, sync, onRefresh, ::selectSubtitle) { tools = false }
        return
    }
    val remaining = listening.countdown()
    val stats = sample?.stats
    val choices = when (page) {
        "Sleep timer" -> timers.map { minutes ->
            val label = if (minutes > 0) "$minutes minutes" else if (remaining == null) "Off" else "Cancel timer"
            Choice(label, minutes == 0 && remaining == null) {
                listening.sleepIn(minutes)
                app.viewing.rememberTimer(minutes)
                app.trace("sleep-timer:minutes=$minutes")
                onDismiss()
            }
        }
        "Video sizing" -> VideoSizing.entries.map { mode ->
            val hint = when (mode) {
                VideoSizing.Fit -> "Show the whole picture"
                VideoSizing.Zoom -> "Crop to fill the screen"
                VideoSizing.Stretch -> "Fill without cropping"
            }
            Choice(mode.name, mode == sizing, hint) {
                onSizing(mode)
                app.trace("video-sizing:$mode")
                onDismiss()
            }
        }
        "Playback speed" -> speeds.map { speed ->
            Choice(if (speed == 1.0) "Normal" else "$speed×", speed == remote?.speed) {
                remote?.changeSpeed(engine, speed)
                app.viewing.rememberSpeed(speed)
                onDismiss()
            }
        }
        "Chapters" -> chapters.mapIndexed { i, chapter ->
            val ms = (chapter.startSeconds * 1000).toLong()
            Choice(chapter.title.ifBlank { "Chapter ${i + 1}" }, i == currentChapter, formatPlayerTime(ms + session.itemOffsetMs)) {
                onSeek(ms)
                onDismiss()
            }
        }
        "Media info" -> buildList {
            fun row(label: String, value: String?) {
                if (!value.isNullOrBlank()) add(Choice(label, detail = value, choose = ::back))
            }
            val plan = session.plan
            val source = plan.source
            val file = session.sourceVersion
            val decoder = engine.decoder().takeUnless { it.equals(engine.name, ignoreCase = true) }
            row("Player", listOfNotNull(engine.name, decoder).joinToString(" · "))
            row("Delivery", session.deliveryLabel())
            if (session.sourceFileId != session.request.fileId) row("Source", "Alternate version")
            row("Audio track", activeAudio)
            val rendering = media.subtitleDelivery()
            row("Subtitles", activeSubtitle?.label ?: rendering ?: "Off")
            if (activeSubtitle != null) row("Subtitle delivery", rendering)
            chapters.getOrNull(currentChapter)?.let { row("Chapter", it.title.ifBlank { "Chapter ${currentChapter + 1}" }) }
            if (stats != null) {
                row("Playing video", stats.pictureLabel())
                stats.fps?.takeIf { it.isFinite() && it > 0 }?.let { row("Frame rate", String.format(Locale.ROOT, "%.3f fps", it)) }
                row("Dropped frames", stats.droppedFrames?.toString())
                row("Playing audio", audioCodecLabel(stats.audioCodec))
                row("Lost audio buffers", stats.lostAudioBuffers?.toString())
            }
            sample?.kbps?.let { row("Measured throughput", String.format(Locale.ROOT, "%.1f Mb/s", it / 1000.0)) }
            engine.audioDelayMs()?.takeIf { it != 0 }?.let { row("Audio delay", "$it ms") }
            val container = (source.container ?: file?.container)?.uppercase()
            val stream = plan.stream.container?.uppercase()
            if (stream != container) row("Stream container", stream)
            row("Source container", container)
            val dimensions = if (source.width > 0 && source.height > 0) "${source.width} × ${source.height}" else file?.resolution
            row("Source video", listOfNotNull(dimensions, videoCodecLabel(source.videoCodec ?: file?.codecVideo)).joinToString(" · "))
            val range = source.dynamicRange.rangeLabel() ?: "HDR".takeIf { file?.hdr == true }
            row("Source range", range)
            row("Planned range", plan.effectiveRecipe.dynamicRange.rangeLabel()?.takeUnless { it == range })
            if (session.toneMapsOriginal) row("Player output", "SDR · mpv tone mapping")
            val rate = when {
                source.bitrateKbps > 0 -> source.bitrateKbps * 1000.0
                file != null && file.duration > 0 && file.fileSize > 0 -> file.fileSize * 8.0 / file.duration
                else -> null
            }
            if (rate != null) {
                row("Source bitrate", if (rate < 1_000_000) String.format(Locale.ROOT, "%.0f kb/s", rate / 1000)
                    else String.format(Locale.ROOT, "%.1f Mb/s", rate / 1e6))
            }
            row("File size", file?.sizeLabel())
            if (file?.audioTracks.isNullOrEmpty()) row("Source audio", audioCodecLabel(source.audioCodec ?: file?.codecAudio))
            file?.audioTracks.orEmpty().forEachIndexed { i, track ->
                row("Audio ${i + 1}", track.optionLabel(i) + if (track.isDefault) " · Default" else "")
            }
            media.subtitleRows.forEachIndexed { i, track ->
                row("Subtitle ${i + 1}", track.label)
            }
        }
        "Audio" -> buildList {
            add(Choice("Off", audioId == null) { choose(media.selectAudio(null)) })
            media.audio.forEach { track ->
                add(Choice(track.title, track.id == audioId, track.detail) { choose(media.selectAudio(track)) })
            }
            if (media.audio.isNotEmpty()) {
                val ms = app.viewing.audioDelayMs
                val timing = when {
                    ms > 0 -> "$ms ms later"
                    ms < 0 -> "${-ms} ms earlier"
                    else -> "0 ms"
                }
                add(Choice("Audio timing", detail = timing) { adjustAudio(0) })
            }
        }
        "Subtitles" -> buildList {
            val syncState by sync.state.collectAsState()
            add(Choice("Off", subtitleId == null) { selectSubtitle(null) })
            media.subtitleRows.forEachIndexed { i, track ->
                val status = if (track.unplayable) null else syncState.statusLabelFor(media.inventory.getOrNull(i))?.toDisplayString()
                val detail = listOfNotNull(track.detail?.takeIf { it.isNotBlank() }, status).joinToString("\n")
                add(Choice(track.title, track == activeSubtitle, detail, enabled = !track.unplayable) { selectSubtitle(track) })
            }
            if (media.canDelay) {
                add(Choice("Earlier (−100 ms)") { onDelay((subtitleDelayMs - 100).coerceIn(-10000, 10000)) })
                add(Choice("Later (+100 ms)") { onDelay((subtitleDelayMs + 100).coerceIn(-10000, 10000)) })
                val scope = when {
                    !app.viewing.supports(PlaybackSettingsKeys.SubtitleSyncMs) -> "This video"
                    app.viewing.profileSubtitles && app.viewing.profileTimingSupported -> "Profile"
                    else -> "This device"
                }
                add(Choice("Reset timing", detail = "$subtitleDelayMs ms · $scope") { onDelay(0) })
            }
            if (remote != null) {
                add(Choice("Find and manage subtitles") { tools = true })
            }
            if (!media.burnedIn && app.viewing.supports(PlaybackSettingsKeys.SubtitleAppearance)) {
                add(Choice("Subtitle appearance") { appearance = true })
            }
        }
        "Quality" -> qualities.map { option ->
            val label = listOfNotNull(option.name, option.bitrateLabel).joinToString(" · ")
            Choice(label, option.id == media.activeQuality) { onChange(option.id, tracks) }
        }
        "Version" -> versions.mapIndexed { i, file ->
            val detail = listOfNotNull(file.container?.uppercase(), audioCodecLabel(file.codecAudio), file.sizeLabel()).joinToString(" · ")
            Choice(versionLabels[i], i == playingVersion, detail) {
                if (i == playingVersion) onDismiss() else onVersion(file.fileId)
            }
        }
        else -> buildList {
            add(Choice("Audio", detail = activeAudio) { open("Audio") })
            add(Choice("Subtitles", detail = activeSubtitle?.title ?: "Off") { open("Subtitles") })
            if (qualities.isNotEmpty()) {
                val current = qualities.indexOfFirst { it.id == media.activeQuality }
                add(Choice("Quality", detail = qualities.getOrNull(current)?.name ?: quality) { open("Quality", current) })
            }
            if (versions.size > 1) {
                add(Choice("Version", detail = versionLabels[playingVersion]) { open("Version", playingVersion) })
            }
            if (remote != null) {
                val status = when {
                    !remote.enabled -> "Off"
                    remote.connected != null -> "Disconnect"
                    else -> remote.status.label
                }
                add(Choice("Remote Control", detail = status) { remote.toggle() })
                add(Choice("Playback speed", detail = "${remote.speed}×") {
                    open("Playback speed", speeds.indexOf(remote.speed))
                })
            }
            if (chapters.isNotEmpty()) add(Choice("Chapters", detail = chapters.size.toString()) { open("Chapters", currentChapter) })
            add(Choice("Media info") { open("Media info") })
            if (remote != null) add(Choice("Sleep timer", detail = remaining ?: "Off") {
                open("Sleep timer", if (remaining == null) timers.indexOf(app.viewing.timerMinutes) else 0)
            })
            if (remote != null) {
                val label = if (session.seriesId == null) "Movie track preferences" else "Series track preferences"
                add(Choice(label) { savingTracks = true })
            }
            add(Choice("Video sizing", detail = sizing.name) { open("Video sizing", sizing.ordinal) })
            fun preference(key: String, label: String, change: () -> Unit) {
                val detail = when {
                    editedPreference != key -> null
                    app.viewing.busy -> "Saving…"
                    app.viewing.error != null -> "Retry"
                    else -> null
                }
                add(Choice(label, detail = detail) {
                    if (!app.viewing.busy) {
                        editedPreference = key
                        change()
                    }
                })
            }
            if (remote != null && app.viewing.supports(PlaybackSettingsKeys.IntroSkipMode)) {
                val intro = app.viewing.intro
                preference(PlaybackSettingsKeys.IntroSkipMode, "Intros: ${intro.label()}") {
                    val modes = IntroSkipMode.entries
                    val next = modes[(intro.ordinal + 1) % modes.size]
                    app.viewing.save(PlaybackSettingsKeys.IntroSkipMode, JsonPrimitive(next.wireValue))
                }
            }
            val shuffle = (app.route as? AppRoute.Player)?.shuffle != null
            if (remote != null && (shuffle || session.episode != null)) {
                preference(PlaybackSettingsKeys.AutoPlayNext, "Play next automatically: " + if (autoplay) "On" else "Off") {
                    onAutoplay(!autoplay)
                }
            }
            add(Choice("Return to video", choose = onDismiss))
        }
    }
    // Position the selection on the first frame of a new page or display
    // size. Waiting for the list's new layout can briefly hide it on resize.
    fun firstRow() = (index - 2).coerceAtLeast(0)
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    val list = key(page, LocalWindowInfo.current.containerSize) { rememberLazyListState(firstRow()) }
    fun focus(row: Int) {
        index = row
        list.requestScrollToItem(firstRow())
    }
    if (sample != null) {
        // Measurements may become available or drop out as the stream runs.
        // Keep the highlighted detail in place even if a row above it changes.
        val labels = choices.map { it.text }
        var previous by remember { mutableStateOf(labels) }
        LaunchedEffect(labels) {
            val row = labels.indexOf(previous.getOrNull(index)).takeIf { it >= 0 } ?: index.coerceAtMost(labels.lastIndex)
            if (row != index) focus(row)
            previous = labels
        }
    }
    LaunchedEffect(media) {
        if (page == "Subtitles" && choices.getOrNull(index)?.enabled != true) focus(initialRow(page))
    }
    LaunchedEffect(page) {
        if (stats != null) app.trace("media-info:${engine.name}:${stats.width}x${stats.height}:fps=${stats.fps}:dropped=${stats.droppedFrames}")
        if (page == "Audio") app.trace("audio-delay:decoder_ms=${engine.audioDelayMs()}")
        if (page == "Subtitles") app.trace("subtitle-delay:decoder_ms=${engine.subtitleDelayMs()}")
        app.trace("playback-menu:$page:items=${choices.size}:audio=${media.decodedAudio.size}:subtitles=${media.inventory.size}:qualities=${qualities.size}")
    }
    val timing = page == "Audio" && media.audio.isNotEmpty() && index == choices.lastIndex
    RegisterTimedTvInput(priority = 10) { action, heldMs ->
        if (heldMs != 0L && (action == TvAction.SeekBack || action == TvAction.SeekForward || action == TvAction.PlayPause)) {
            return@RegisterTimedTvInput
        }
        if (timing && (action == TvAction.Left || action == TvAction.Right)) {
            adjustAudio(app.viewing.audioDelayMs + if (action == TvAction.Left) -50 else 50)
            return@RegisterTimedTvInput
        }
        when (action) {
            TvAction.Up -> focus(choices.nextEnabled(index, -1) { it.enabled })
            TvAction.Down -> focus(choices.nextEnabled(index, 1) { it.enabled })
            TvAction.Select, TvAction.Right -> choices.getOrNull(index)?.takeIf { it.enabled }?.choose?.invoke()
            TvAction.Left, TvAction.Back -> back()
            TvAction.SeekBack, TvAction.SeekForward -> {
                val delta = if (action == TvAction.SeekForward) 1 else -1
                val panels = PlaybackPanel.entries
                switchPanel(panels[(panel.ordinal + delta).mod(panels.size)])
            }
            TvAction.Options, TvAction.Menu -> onDismiss()
            TvAction.PlayPause -> if (sample != null && infoPlaying != null) onInfoToggle()
        }
    }
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .34f), .66f to Color.Black.copy(alpha = .45f), 1f to Color.Black,
        )).padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            Modifier.weight(1f, fill = false).width(468.dp).background(TvColors.SurfaceVariant, TvPanelShape)
                .padding(horizontal = 12.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(page, modifier = Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.headlineMedium, color = TvColors.OnSurface)
            LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false).scrollEdges(list),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(choices) { i, choice ->
                    val focused = choice.enabled && index == i
                    val color = when {
                        focused -> TvColors.FocusedContent
                        choice.enabled -> TvColors.OnSurface
                        else -> TvColors.TertiaryText
                    }
                    Row(
                        Modifier.fillMaxWidth().clip(TvCardShape)
                            .background(if (focused) TvColors.FocusedContainer else Color.Transparent)
                            .clickable(enabled = choice.enabled) { focus(i); choice.choose() }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (page == "Chapters") ChapterPreview(i + 1, chapters[i], previews)
                        Text(choice.text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                            color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!choice.detail.isNullOrBlank()) {
                            Text(choice.detail, modifier = Modifier.widthIn(max = 212.dp),
                                style = MaterialTheme.typography.bodySmall, color = if (choice.enabled) color.copy(alpha = 0.75f) else color,
                                maxLines = if (page == "Subtitles" || page == "Media info" || choice.text == "Audio") 2 else 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        if (page != "Playback" && page != "Media info") {
                            if (choice.selected) MediaIcon(MediaGlyph.Check, color, Modifier.size(18.dp), "Selected")
                            else Spacer(Modifier.width(18.dp))
                        }
                    }
                }
            }
            if (page == "Subtitles" && media.burnedIn) {
                Text("These subtitles are burned into the video. Their timing and appearance are fixed.",
                    modifier = Modifier.padding(horizontal = 12.dp), color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (remote != null && page == "Playback" && choices[index].text == "Remote Control") {
                val help = when {
                    !remote.enabled -> "Turn on to show Sciopticon in Silo on your phone. Each connection needs your approval."
                    remote.connected != null -> "Turn off Remote Control to disconnect ${remote.connected?.name}."
                    remote.status == DiscoveryStatus.NoNetwork -> "Connect to the same local network as your phone. Sciopticon will try again."
                    remote.status == DiscoveryStatus.Retrying -> "Couldn’t start discovery. Sciopticon will try again in a few seconds."
                    remote.status == DiscoveryStatus.Unavailable -> "Couldn’t start discovery. Turn Remote Control off and on to retry."
                    else -> "On the same network and Silo server, open Remote Control on your phone and choose Sciopticon."
                }
                Text(help, modifier = Modifier.padding(horizontal = 12.dp), color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyMedium)
            }
            val hint = when {
                timing -> "{Left} Earlier   {Right} Later   {Select} Reset\n{Back} Back"
                page == "Media info" -> "{Up}{Down} Scroll   ·   " +
                    (if (infoPlaying == null) "" else "{PlayPause} ${if (infoPlaying) "Pause" else "Play"}   ·   ") + "{Back} Back"
                else -> "{Select} Select   ·   {Back} Back"
            }
            PromptText(hint,
                modifier = Modifier.padding(horizontal = 12.dp),
                color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        }
        PlayerTimeline(session, positionMs + session.itemOffsetMs, session.itemDurationMs ?: durationMs, remote?.speed ?: 1.0, bufferedMs)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Text(session.subtitle ?: session.title, Modifier.weight(1f), color = TvColors.OnSurface,
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            PlaybackPanels(panel, ::switchPanel)
        }
    }
}
