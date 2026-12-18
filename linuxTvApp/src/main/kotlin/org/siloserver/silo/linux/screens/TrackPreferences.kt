package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.playback.VideoChoices
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.AudioTrack
import org.siloserver.silo.model.playback.PlayerSubtitleInfo
import org.siloserver.silo.model.playback.SeriesAudioChoice
import org.siloserver.silo.model.playback.SeriesSubtitleChoice
import org.siloserver.silo.model.playback.seriesTrackChoiceKey
import org.siloserver.silo.network.ApiResult

internal fun AudioTrack.optionLabel(index: Int): String {
    val format = codec?.uppercase()
    val name = title?.takeUnless { format != null && it.startsWith("$format (", ignoreCase = true) }
    return listOfNotNull(language?.let(::language), name, channelLayout, format)
        .distinct().joinToString(" · ").ifBlank { "Track ${index + 1}" }
}

/** Separate explicit profile writes from temporary decoder, phone and Watch Party choices. */
@Composable
internal fun TrackPreferences(app: SiloAppState, media: VideoChoices, onBack: () -> Unit) {
    val session = media.session
    val key = requireNotNull(seriesTrackChoiceKey(session.seriesId, session.contentId))
    val api = app.settingsApi
    val scope = rememberCoroutineScope()
    val focus = remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<String?>(null) }
    val target = if (session.seriesId == null) "movie" else "series"
    val hint = "Applies the next time you play this $target on this profile."
    val kind = page
    LaunchedEffect(kind) { app.trace("track-preferences:$target:${kind ?: "menu"}") }
    if (kind == null) {
        TvOptionList("Remember tracks", listOf("Audio", "Subtitles").map { label ->
            TvOption(label) { page = label; saved = null }
        }, onBack, saved?.let { "$it\n$hint" } ?: hint, focus = focus)
        return
    }
    fun save(label: String, send: suspend () -> ApiResult<Unit>) {
        busy = true
        error = null
        scope.launch {
            val result = send()
            app.trace("track-saved:$target:$kind:ok=${result is ApiResult.Success}")
            if (result is ApiResult.Success) {
                saved = "$kind: $label"
                page = null
            } else error = result.displayError("Couldn’t save this preference. Try again.")
            busy = false
        }
    }
    val choices = buildList {
        if (kind == "Audio") {
            add(TvOption("Automatic") { save("Automatic") { api.deleteAudioPreference(key, session.owner) } })
            // Never save ordinals from an alternate file against this version's metadata.
            if ((session.plan.effectiveMediaFileId ?: session.version.fileId) == session.version.fileId) {
                session.version.audioTracks.orEmpty().forEachIndexed { index, track ->
                    val label = track.optionLabel(index)
                    add(TvOption(label) {
                        save(label) { api.putAudioPreference(key, SeriesAudioChoice.of(track, index), session.owner) }
                    })
                }
            }
        } else {
            add(TvOption("Automatic") { save("Automatic") { api.deleteSubtitlePreference(key, session.owner) } })
            fun option(label: String, choice: SeriesSubtitleChoice) {
                add(TvOption(label) { save(label) { api.putSubtitlePreference(key, choice, session.owner) } })
            }
            option("Off", SeriesSubtitleChoice.Off)
            media.inventory.forEachIndexed { i, row ->
                val item = media.subtitles[i]
                val label = listOfNotNull(item.title, item.detail?.takeIf { it.isNotBlank() }).joinToString(" · ")
                option(label, SeriesSubtitleChoice.of(PlayerSubtitleInfo(
                    index = row.combinedIndex, language = row.language, codec = row.codec, label = row.label,
                    source = row.source, forced = row.forced, hearingImpaired = row.hearingImpaired, url = row.url.orEmpty(),
                )))
            }
        }
    }
    TvOptionList(kind, choices, { page = null; error = null },
        "Automatic clears the saved choice for this $target. Current playback stays the same.", error, busy)
}
