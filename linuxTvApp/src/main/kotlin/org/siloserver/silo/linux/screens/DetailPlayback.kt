package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.playback.VersionTracks
import org.siloserver.silo.linux.playback.previewVersion
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.network.ApiResult

internal enum class TitlePicker(val icon: MediaGlyph) {
    Version(MediaGlyph.Stack), Audio(MediaGlyph.Volume), Subtitles(MediaGlyph.Captions),
}

internal class TitleSelection(
    val option: VersionOption, val pinned: Boolean, val tracks: VersionTracks = VersionTracks(option.file, null, null),
) {
    val fileId = option.file.fileId.takeIf { pinned }

    // The watch response predates the save. After clearing a preference the old
    // automatic language is no longer reliable until we open the picker again.
    fun label(picker: TitlePicker) = when (picker) {
        TitlePicker.Version -> option.label.takeIf { pinned }
        TitlePicker.Audio -> option.audio.firstOrNull { it.id == tracks.audioIndex }?.label
        TitlePicker.Subtitles -> option.subtitles.firstOrNull { it.id == tracks.subtitleIndex }?.label
    } ?: "Automatic"
}

/** Read the playable target only on demand. A cancelled menu must not update a different episode. */
@Composable
internal fun DetailPlaybackPicker(
    app: SiloAppState, id: String, libraryId: Int?, episodeLabel: String, useMpv: Boolean,
    picker: TitlePicker, previous: TitleSelection?, back: () -> Unit, select: (TitleSelection) -> Unit,
) {
    val title = picker.name + if (episodeLabel.isEmpty()) "" else "\n$episodeLabel"
    var versions by remember { mutableStateOf(emptyList<VersionOption>()) }
    var automatic by remember { mutableStateOf<VersionOption?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        val result = app.versionOptions(id, libraryId, previous?.option)
        if (result !is ApiResult.Success) {
            error = result?.displayError("Couldn't load versions.") ?: "Please sign in again."
            return@LaunchedEffect
        }
        val options = result.data
        val first = options.firstOrNull()
        if (first == null) {
            error = "No playable versions found."
            return@LaunchedEffect
        }
        val detail = first.detail
        if (detail.contentId != id || picker != TitlePicker.Version &&
            (detail.type == "episode" || episodeLabel.isNotEmpty()) && detail.seriesId.isNullOrBlank()) {
            error = "Couldn't identify the playback target."
            return@LaunchedEffect
        }
        val autoId = app.previewVersion(detail, first.owner, useMpv)
        automatic = options.firstOrNull { it.file.fileId == autoId } ?: first
        versions = options
        app.trace("title-picker:$picker:versions=${options.size}")
    }
    val auto = automatic
    if (auto == null) {
        val retry = if (error == null) emptyList() else listOf(TvOption("Try again") { attempt++ })
        TvOptionList(title, retry, back, if (error == null) "Loading…\n{Back} Cancel" else "{Select} Retry     {Back} Cancel", error)
        return
    }
    val pinned = versions.firstOrNull { it.file.fileId == previous?.fileId }
    if (picker == TitlePicker.Version) {
        val choices = listOf(null) + versions
        val focus = remember { mutableIntStateOf(choices.indexOf(pinned)) }
        val rows = choices.map { option ->
            TvOption(option?.row ?: "Automatic    ·    ${auto.label}") {
                select(TitleSelection(option ?: auto, option != null))
            }
        }
        val current = choices[focus.intValue] ?: auto
        TvOptionList(title, rows, back, "${current.description}\n\n${current.start} with this version.\n{Select} Choose     {Back} Cancel",
            focus = focus)
        return
    }
    val option = pinned ?: auto
    val detail = option.detail
    val tracks = previous?.tracks?.takeIf { it.matches(option.file) } ?: VersionTracks(option.file, null, null)
    val audio = picker == TitlePicker.Audio
    val label = if (audio) option.audioLabel(tracks) else option.subtitleLabel(tracks)
    TrackPreferencePicker(app, option.owner, detail.seriesId, id, option.file, option.inventory, picker.name,
        title, if (audio) tracks.audioIndex else tracks.subtitleIndex, "${option.label}\n$label", back) { _, index ->
        val chosen = if (audio) tracks.copy(audioIndex = index) else tracks.copy(subtitleIndex = index)
        select(TitleSelection(option, pinned != null, chosen))
    }
}
