package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.playback.VersionTracks
import org.siloserver.silo.linux.playback.previewQuality
import org.siloserver.silo.linux.playback.resumeSeconds
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.playback.autoVersion
import org.siloserver.silo.playback.lastPlayedEdition

internal enum class TitlePicker(val icon: MediaGlyph, val labelKey: String) {
    Edition(MediaGlyph.Film, "detail_edition"), Version(MediaGlyph.Stack, "detail_version"),
    Audio(MediaGlyph.Volume, "detail_audio"), Subtitles(MediaGlyph.Captions, "detail_subtitles"),
}

internal class TitleSelection(
    val option: VersionOption, val pinned: Boolean, val tracks: VersionTracks = VersionTracks(option.file, null, null),
) {
    val fileId = option.file.fileId.takeIf { pinned }

    // The watch response predates the save. After clearing a preference the old
    // automatic language is no longer reliable until we open the picker again.
    fun label(picker: TitlePicker) = when (picker) {
        TitlePicker.Edition -> option.edition.label
        TitlePicker.Version -> option.label.takeIf { pinned }
        TitlePicker.Audio -> option.audio.firstOrNull { it.id == tracks.audioIndex }?.label
        TitlePicker.Subtitles -> option.subtitles.firstOrNull { it.id == tracks.subtitleIndex }?.label
    }
}

/** Read the playable target only on demand. A cancelled menu must not update a different episode. */
@Composable
internal fun DetailPlaybackPicker(
    app: SiloAppState, id: String, libraryId: Int?, episodeLabel: String, useMpv: Boolean,
    picker: TitlePicker, editionId: String?, previous: TitleSelection?, back: () -> Unit, select: (TitleSelection) -> Unit,
) {
    val strings = LocalStrings.current
    val title = strings[picker.labelKey] + if (episodeLabel.isEmpty()) "" else "\n$episodeLabel"
    var versions by remember { mutableStateOf(emptyList<VersionOption>()) }
    var automatic by remember { mutableStateOf(emptyList<VersionOption>()) }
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
        val available = options.filter { picker == TitlePicker.Edition || editionId == null || it.edition.id == editionId }
        if (available.isEmpty()) {
            error = "This edition is no longer available. Choose another edition."
            return@LaunchedEffect
        }
        if (picker in listOf(TitlePicker.Audio, TitlePicker.Subtitles) && previous?.fileId != null &&
            available.none { it.file.fileId == previous.fileId }) {
            error = "This version is no longer available. Choose another version."
            return@LaunchedEffect
        }
        val progress = detail.userData
        val last = detail.versions.firstOrNull { progress.resumeSeconds() > 0 && it.fileId == progress?.lastFileId }
        val quality = app.previewQuality(first.owner, useMpv)
        automatic = available.groupBy { it.edition }.map { (edition, files) ->
            val auto = edition.autoVersion(app.viewing.resolution, quality, last)
            files.firstOrNull { it.file.fileId == auto.fileId } ?: files.first()
        }
        versions = available
        app.trace("title-picker:$picker:versions=${available.size}")
    }
    if (automatic.isEmpty()) {
        val retry = if (error == null) emptyList() else listOf(TvOption(strings["common_tryAgain"]) { attempt++ })
        val hint = if (error == null) strings["status_loading"] + "\n" else "{Select} ${strings["common_retry"]}     "
        TvOptionList(title, retry, back, "$hint{Back} ${strings["common_cancel"]}", error)
        return
    }
    val progress = automatic.first().detail.userData
    val active = editionId ?: lastPlayedEdition(automatic.map { it.edition }, progress?.lastFileId, progress?.lastEditionKey)?.id
    val auto = automatic.firstOrNull { it.edition.id == active } ?: automatic.first()
    val choose = "{Select} ${strings["detail_picker_select"]}     {Back} ${strings["common_cancel"]}"
    if (picker == TitlePicker.Edition) {
        val focus = remember { mutableIntStateOf(automatic.indexOf(auto)) }
        val rows = automatic.map { option ->
            TvOption(option.edition.label) { select(TitleSelection(option, false)) }
        }
        val current = automatic[focus.intValue]
        TvOptionList(title, rows, back, "${strings["detail_auto"]}    ·    ${current.label}\n${current.description}\n\n" +
            "${current.start} with this edition.\n$choose", focus = focus)
        return
    }
    val pinned = versions.firstOrNull { it.file.fileId == previous?.fileId }
    if (picker == TitlePicker.Version) {
        val choices = listOf(null) + versions
        val focus = remember { mutableIntStateOf(choices.indexOf(pinned)) }
        val rows = choices.map { option ->
            TvOption(option?.row ?: "${strings["detail_auto"]}    ·    ${auto.label}") {
                select(TitleSelection(option ?: auto, option != null))
            }
        }
        val current = choices[focus.intValue] ?: auto
        TvOptionList(title, rows, back, "${current.description}\n\n${current.start} with this version.\n$choose",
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
