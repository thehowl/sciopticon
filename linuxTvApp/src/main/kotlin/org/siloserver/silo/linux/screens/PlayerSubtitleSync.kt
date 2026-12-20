package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.i18n.UiText
import org.siloserver.silo.common.ui.LanguageNames
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.MpvVideoEngine
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.playback.subtitleInfo
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.TvPillShape
import org.siloserver.silo.playback.SubtitleSyncController
import org.siloserver.silo.playback.SubtitleSyncFeedbackTracker
import org.siloserver.silo.playback.SubtitleSyncNotice
import org.siloserver.silo.playback.feedbackInput
import org.siloserver.silo.playback.timingKey

// A job belongs to the file, surviving menu dismissal and a new plan for the
// same file. Only the current decoder can confirm that it loaded new cues.
internal class PlayerSubtitleSync(private val app: SiloAppState, private val scope: CoroutineScope) {
    private var file by mutableStateOf<Int?>(null)
    private var feedback = SubtitleSyncFeedbackTracker(scope)
    private var revisions by mutableStateOf(emptyMap<String, Int>())
    val controller = SubtitleSyncController(app.subtitles, scope, onTimingChanged = { key ->
        revisions = revisions + (key to (revisions.getOrDefault(key, 0) + 1))
    })

    @Composable
    fun follow(
        session: DesktopPlaybackSession?, engine: VideoEngine?, url: String?, delayMs: () -> Long,
    ): SubtitleSyncNotice? {
        val source = session?.sourceFileId
        val inventory = session?.plan?.subtitle?.inventory.orEmpty()
        val tracks = remember(inventory) { inventory.map { it.subtitleInfo() } }
        LaunchedEffect(source, tracks) {
            if (source != file) {
                file = source
                revisions = emptyMap()
                feedback = SubtitleSyncFeedbackTracker(scope)
            }
            controller.bind(source, tracks.mapNotNullTo(mutableSetOf()) { it.timingKey() })
        }
        if (session == null || file != source) return null
        val trackId = session.plan.selectedTracks.subtitle?.id
        val key = if (session.plan.subtitle.artifact == null) null else tracks.find { it.serverTrackId == trackId }?.timingKey()
        if (key != null && url == null) return null // The replacement decoder is still starting.
        var loaded by remember(key, url) { mutableIntStateOf(revisions[key] ?: 0) }
        var rejected by remember(key, url) { mutableIntStateOf(-1) }
        val state by controller.state.collectAsState()
        LaunchedEffect(state, key, revisions, loaded, rejected, feedback) {
            val mounted = key?.let { mapOf(it to loaded) }.orEmpty()
            val input = state.feedbackInput(key, revisions, mounted) { track ->
                track.language.takeUnless { it.isBlank() || it == "und" }?.let { UiText.Raw(LanguageNames.displayName(it)) }
            }
            val error = if (rejected == input.activeRevision) {
                UiText.Raw("Couldn’t load the new subtitle timing. Try Reload tracks.")
            } else null
            feedback.update(input.copy(reloadError = error))
        }
        LaunchedEffect(engine, url, key) {
            if (url == null || engine == null || key == null) return@LaunchedEffect
            snapshotFlow { revisions[key] ?: 0 }.collect { revision ->
                if (revision <= loaded) return@collect
                // Vary only the loopback URL. The relay keeps Silo's signed URL,
                // track and HLS timing origin exactly as they were at mount.
                val old = engine.subtitleTrack()
                val next = "$url?revision=$revision"
                val selected = engine.addSubtitle(next, delayMs()) && withTimeoutOrNull(5_000) {
                    if (engine is MpvVideoEngine) {
                        while (!engine.selectedSubtitleIs(next)) delay(50)
                    } else {
                        while (engine.subtitleTrack().let { it < 0 || it == old }) delay(50)
                    }
                    true
                } == true
                app.trace("subtitle-reload:revision=$revision:ok=$selected")
                if (selected) {
                    if (engine is MpvVideoEngine && old >= 0) engine.removeSubtitle(old)
                    loaded = revision
                } else rejected = revision
            }
        }
        val notice by feedback.notice.collectAsState()
        LaunchedEffect(notice) { app.trace("subtitle-sync:${notice?.tone ?: "hidden"}:percent=${notice?.percent}") }
        return notice
    }
}

@Composable
internal fun SubtitleSyncCard(notice: SubtitleSyncNotice, modifier: Modifier) {
    val color = when (notice.tone) {
        SubtitleSyncNotice.Tone.Warning -> TvColors.Error
        SubtitleSyncNotice.Tone.Success -> TvColors.Success
        else -> TvColors.OnSurface
    }
    val icon = if (notice.tone == SubtitleSyncNotice.Tone.Success) MediaGlyph.Check else MediaGlyph.Captions
    Row(modifier.width(408.dp).background(TvColors.SurfaceElevated, TvPanelShape).padding(18.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        MediaIcon(icon, color, Modifier.size(24.dp), fill = 0f)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(notice.title.toDisplayString(), color = TvColors.OnSurface, style = MaterialTheme.typography.titleSmall)
            notice.detail?.let {
                Text(it.toDisplayString(), color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
            }
            notice.percent?.let { SubtitleProgress(it) }
        }
    }
}

@Composable
internal fun SubtitleProgress(percent: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f).height(5.dp).background(TvColors.Outline, TvPillShape)) {
            Box(Modifier.fillMaxWidth(percent / 100f).height(5.dp).background(TvColors.OnSurface, TvPillShape))
        }
        Text("$percent%", color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge)
    }
}
