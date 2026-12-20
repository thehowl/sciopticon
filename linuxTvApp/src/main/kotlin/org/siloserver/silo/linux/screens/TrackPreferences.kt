package org.siloserver.silo.linux.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.playback.TrackOption
import org.siloserver.silo.linux.playback.optionLabel
import org.siloserver.silo.linux.playback.subtitleOptions
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.playback.PlayerSubtitleInfo
import org.siloserver.silo.model.playback.SeriesAudioChoice
import org.siloserver.silo.model.playback.SeriesSubtitleChoice
import org.siloserver.silo.model.playback.seriesTrackChoiceKey
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot

internal fun TrackOption.unavailableOption() = TvOption("$title    ·    $detail", enabled = false) {}

/** Separate explicit profile writes from temporary decoder, phone and Watch Party choices. */
@Composable
internal fun TrackPreferences(
    app: SiloAppState, owner: AuthScopeSnapshot, seriesId: String?, contentId: String,
    file: FileVersion?, inventory: List<PlayerSubtitleInfo>, onBack: (changed: Boolean) -> Unit,
) {
    val focus = remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<String?>(null) }
    val target = if (seriesId.isNullOrBlank()) "movie" else "series"
    val hint = "Applies the next time you play this $target on this profile."
    val kind = page
    LaunchedEffect(kind) { app.trace("track-preferences:$target:${kind ?: "menu"}") }
    if (kind == null) {
        TvOptionList("Remember tracks", listOf("Audio", "Subtitles").map { label ->
            TvOption(label) { page = label }
        }, { onBack(saved != null) }, saved?.let { "$it\n$hint" } ?: hint, focus = focus)
        return
    }
    TrackPreferencePicker(app, owner, seriesId, contentId, file, inventory, kind, back = { page = null }) { label, _ ->
        saved = "$kind: $label"
        page = null
    }
}

@Composable
internal fun TrackPreferencePicker(
    app: SiloAppState, owner: AuthScopeSnapshot, seriesId: String?, contentId: String,
    file: FileVersion?, inventory: List<PlayerSubtitleInfo>, kind: String,
    title: String = kind, current: Int? = null, preview: String? = null,
    back: () -> Unit, saved: (String, Int?) -> Unit,
) {
    val key = requireNotNull(seriesTrackChoiceKey(seriesId, contentId))
    val target = if (seriesId.isNullOrBlank()) "movie" else "series"
    val api = app.settingsApi
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save(label: String, index: Int?, send: suspend () -> ApiResult<Unit>) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = send()
            app.trace("track-saved:$target:$kind:ok=${result is ApiResult.Success}")
            if (result is ApiResult.Success) saved(label, index)
            else error = result.displayError("Couldn’t save this preference. Try again.")
            busy = false
        }
    }
    val choices = buildList {
        if (kind == "Audio") {
            add(TvOption("Automatic") { save("Automatic", null) { api.deleteAudioPreference(key, owner) } })
            file?.audioTracks.orEmpty().forEachIndexed { index, track ->
                val label = track.optionLabel(index)
                add(TvOption(label) {
                    save(label, index) { api.putAudioPreference(key, SeriesAudioChoice.of(track, index), owner) }
                })
            }
        } else {
            add(TvOption("Automatic") { save("Automatic", null) { api.deleteSubtitlePreference(key, owner) } })
            fun option(label: String, choice: SeriesSubtitleChoice) {
                add(TvOption(label) { save(label, choice.subtitleTrackIndex) { api.putSubtitlePreference(key, choice, owner) } })
            }
            option("Off", SeriesSubtitleChoice.Off)
            val labels = inventory.subtitleOptions()
            inventory.forEachIndexed { i, row ->
                if (row.unplayable) add(labels[i].unavailableOption())
                else option(labels[i].label, SeriesSubtitleChoice.of(row))
            }
        }
    }
    val active = when {
        current == null -> 0
        kind == "Audio" -> current + 1
        current == -1 -> 1
        else -> inventory.indexOfFirst { it.index == current && !it.unplayable }.takeIf { it >= 0 }?.plus(2) ?: 0
    }
    val hint = "Save for this $target on this profile. Automatic clears the saved choice."
    TvOptionList(title, choices, back, hint, error, busy, focus = remember { mutableIntStateOf(active) }, preview = {
        if (preview != null) {
            Text(preview, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    })
}
