package org.siloserver.silo.linux.playback

import org.siloserver.silo.common.ui.LanguageNames
import org.siloserver.silo.model.catalog.AudioTrack
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackSubtitleInventoryItemV3
import org.siloserver.silo.model.playback.PlaybackTrackIdentityV3
import org.siloserver.silo.model.playback.PlaybackQualityOption
import org.siloserver.silo.model.playback.PlayerSubtitleInfo
import org.siloserver.silo.model.playback.SUBTITLE_SOURCE_DOWNLOADED
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.playback.activePlaybackQualityId
import org.siloserver.silo.model.playback.isUnplayableSubtitle
import org.siloserver.silo.model.playback.playbackQualityMenu
import org.siloserver.silo.model.playback.reportedQuality
import org.siloserver.silo.model.playback.resolvedSelectedSubtitleIndex
import org.siloserver.silo.playback.canonicalSubtitleCodecFamily
import org.siloserver.silo.playback.canonicalSubtitleLanguage
import org.siloserver.silo.playback.captureEpisodeSubtitleIntent
import org.siloserver.silo.playback.episodeAudioIntent
import org.siloserver.silo.playback.storedSubtitleId
import org.siloserver.silo.playback.subtitleLabelIndicatesHearingImpaired

private fun subtitleCodecLabel(codec: String?): String? {
    val name = codec?.trim()?.lowercase()?.substringAfterLast('/')?.removePrefix("x-") ?: return null
    return when (canonicalSubtitleCodecFamily(name)) {
        null -> null
        "subrip" -> "SRT"
        "ssa" -> if (name == "ass") "ASS" else "SSA"
        "webvtt" -> "VTT"
        "tx3g" -> "MP4 text"
        "pgs", "sup" -> "PGS"
        "dvdsub", "vobsub", "sub" -> "VobSub"
        "dvbsub" -> "DVB"
        "dvbteletext" -> "Teletext"
        "cea608", "cea708" -> "CC"
        else -> name.uppercase()
    }
}

internal data class TrackOption(
    val id: Int,
    val title: String,
    val detail: String? = null,
    val source: PlaybackTrackIdentityV3? = null,
    val unplayable: Boolean = false,
) {
    val label get() = listOfNotNull(title, detail?.takeIf(String::isNotBlank)).joinToString(" · ")
}

private fun trackLanguage(code: String?): String? =
    code?.takeUnless { it.isBlank() || it == "und" }?.let(LanguageNames::displayName)

internal fun videoCodecLabel(codec: String?): String? = when (val id = codec?.trim()?.lowercase()?.substringAfterLast('/')) {
    null, "" -> null
    "avc", "avc1", "h264", "h.264" -> "H.264"
    "hev1", "hvc1", "hevc", "h265", "h.265" -> "HEVC"
    "av01" -> "AV1"
    "vp08", "x-vnd.on2.vp8" -> "VP8"
    "vp09", "x-vnd.on2.vp9" -> "VP9"
    "mp4v", "mpeg4" -> "MPEG-4"
    "mpgv", "mpeg2video" -> "MPEG-2"
    else -> id.uppercase()
}

internal fun audioCodecLabel(codec: String?): String? = when (val id = codec?.trim()?.lowercase()?.substringAfterLast('/')) {
    null, "" -> null
    "mp4a-latm", "mp4a" -> "AAC"
    "a52", "ac-3" -> "AC3"
    "eac3", "e-ac-3", "ec-3" -> "E-AC3"
    "eac3-joc" -> "Atmos"
    "true-hd", "truehd" -> "TrueHD"
    "vnd.dts" -> "DTS"
    "vnd.dts.hd", "dts.hd", "dtshd" -> "DTS-HD"
    "vnd.dts.uhd;profile=p2", "dts.uhd" -> "DTS:X"
    "opus" -> "Opus"
    "vorbis" -> "Vorbis"
    else -> id.uppercase()
}

private fun AudioTrack.layoutLabel(): String? = when (val layout = channelLayout?.trim()?.lowercase()) {
    "mono" -> "Mono"
    "stereo" -> "Stereo"
    "5.1(side)" -> "5.1"
    null, "", "unknown" -> when (channels) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> channels?.takeIf { it > 0 }?.let { "$it ch" }
    }
    else -> layout
}

// Keep names such as "Isaac Commentary" intact: AAC is redundant only as
// a complete token. Never change the raw title used in saved track signatures.
private fun AudioTrack.qualifier(languageName: String?, format: String?, layout: String?): String? {
    // Silo falls back to the codec description (e.g. "AAC (Advanced Audio Coding)").
    val raw = embeddedTitle?.trim()?.takeIf(String::isNotEmpty) ?: title?.trim()?.takeUnless {
        it.isEmpty() || codec != null && it.startsWith("$codec (", ignoreCase = true) && it.endsWith(')')
    } ?: return null
    if (raw.matches(genericAudioTitle) ||
        raw.contains('.') && raw.substringAfterLast('.').lowercase() in audioExtensions) return null
    val metadata = listOfNotNull(languageName, format, codec?.substringAfterLast('/'), layout, channelLayout).filter(String::isNotBlank)
        .distinctBy { it.lowercase() }.sortedByDescending(String::length)
    if (metadata.isEmpty()) return raw
    val tokens = metadata.joinToString("|") { Regex.escape(it) }
    val code = canonicalSubtitleLanguage(language)
    return raw.replace(Regex("""(?i)(?<![\p{L}\p{N}])(?:$tokens)(?![\p{L}\p{N}])"""), " ")
        .replace(languageToken) { if (code != null && canonicalSubtitleLanguage(it.value) == code) " " else it.value }
        .replace(Regex("""\(\s*\)|\[\s*]"""), " ").replace(Regex("""\s+"""), " ")
        .trim(' ', '·', '-', '/', '|', ',', ':', '_').ifBlank { null }
}

private val genericAudioTitle = Regex("""(?i)(?:(?:audio\s+)?track\s*)?\d+""")
private val languageToken = Regex("""(?i)(?<![\p{L}\p{N}])[a-z]{2,3}(?![\p{L}\p{N}])""")
private val audioExtensions = setOf("aac", "ac3", "eac3", "dts", "dtshd", "flac", "m4a", "mp3", "opus", "wav")

internal fun AudioTrack.audioOption(index: Int): TrackOption {
    val language = trackLanguage(language)
    val format = audioCodecLabel(codec)
    val layout = layoutLabel()
    val title = listOfNotNull(language, qualifier(language, format, layout)).joinToString(" · ").ifBlank { "Track ${index + 1}" }
    val detail = listOfNotNull(format, layout).joinToString(" ").ifBlank { null }
    return TrackOption(index, title, detail)
}

internal fun AudioTrack.optionLabel(index: Int) = audioOption(index).label

// Silo appends a provider or generation marker to the release name. Keep the
// original label for track matching and only shorten it for the picker.
private val generatedSuffix = Regex("""(?i)(?:\s*\(\s*(?:AI|AI transcribed|translated|transcribed)\s*\))+$""")

// Order the picker only after assigning Silo's combined selection indexes.
internal fun List<PlayerSubtitleInfo>.inSubtitleMenuOrder(preferredLanguage: String?): List<PlayerSubtitleInfo> {
    val preferred = canonicalSubtitleLanguage(preferredLanguage)
    return sortedWith(compareBy<PlayerSubtitleInfo> {
        when (canonicalSubtitleLanguage(it.language)) {
            null -> 2
            preferred -> 0
            else -> 1
        }
    }.thenBy { LanguageNames.displayName(canonicalSubtitleLanguage(it.language)).lowercase() }
        .thenBy {
            when (subtitleCodecLabel(it.codec)) {
                "SRT" -> 0
                "ASS" -> 1
                "SSA" -> 2
                "VTT" -> 3
                "MP4 text" -> 4
                "PGS" -> 5
                "VobSub", "DVB" -> 6
                else -> 7
            }
        }.thenBy {
            when {
                it.hearingImpaired == true || subtitleLabelIndicatesHearingImpaired(it.catalogLabel ?: it.label) -> 2
                it.forced == true -> 1
                else -> 0
            }
        }.thenByDescending { it.isDefault == true })
}

internal fun List<PlayerSubtitleInfo>.subtitleOptions(): List<TrackOption> {
    val externals = filter { it.source == "external" }.groupingBy { it.language }.eachCount()
    return map { track ->
        val language = trackLanguage(track.language)
        val codec = subtitleCodecLabel(track.codec)
        val external = track.source == "external"
        val raw = (track.catalogLabel ?: track.label).orEmpty().trim()
        val suffix = generatedSuffix.find(raw)?.value
        val generated = suffix?.let {
            if (it.contains("transcribed", ignoreCase = true)) "AI transcription" else "AI translation"
        }
        // Keep filenames when they distinguish multiple sidecars in the same language.
        val name = raw.removeSuffix(suffix.orEmpty()).takeUnless {
            it.isBlank() || (generated != null && language != null) || it.equals(track.codec, true) ||
                it.equals(track.language, true) || it.equals(language, true) ||
                external && language != null && externals[track.language] == 1 && track.codec != null &&
                it.endsWith(".${track.codec}", ignoreCase = true)
        }
        val title = listOfNotNull(language, name, generated).joinToString(" · ").ifBlank { "Track ${track.index + 1}" }
        if (track.unplayable) return@map TrackOption(track.index, title, "Unsupported format", unplayable = true)
        val detail = listOfNotNull(codec, "External".takeIf { external }, "Downloaded".takeIf { track.source == "downloaded" },
            "Forced".takeIf { track.forced == true }, "SDH".takeIf { track.hearingImpaired == true }).joinToString(" · ")
        TrackOption(track.index, title, detail, track.serverTrackId?.let { PlaybackTrackIdentityV3(it, track.index) })
    }
}

/** A room can suggest one lower resolution on the same file, without changing its bitrate ceiling. */
internal fun DesktopPlaybackSession.lowerPartyQuality(): PlaybackQualityOption? {
    val options = playbackQualityMenu(plan.availableQualities)
    val active = activePlaybackQualityId(options, request.qualityPreference, plan.effectiveRecipe, plan.source, plan.reportedQuality)
    val height = options.firstOrNull { it.id == active }?.height?.takeIf { it > 0 }
        ?: plan.effectiveRecipe.height?.takeIf { it > 0 } ?: plan.source.height.takeIf { it > 0 }
    return options.filter { it.height > 0 && (height == null || it.height < height) && it.id != request.qualityPreference }
        .maxByOrNull { it.height }
}

internal fun PlaybackSubtitleInventoryItemV3.subtitleInfo() = PlayerSubtitleInfo(
    index = combinedIndex, language = language, codec = codec, label = label,
    source = source, forced = forced, hearingImpaired = hearingImpaired, isDefault = isDefault,
    url = url.orEmpty(), serverTrackId = trackId, syncKey = syncKey, downloadId = downloadId,
    unplayable = isUnplayableSubtitle(),
)

internal fun DesktopPlaybackSession.downloadedSubtitle(id: Int): PlaybackTrackIdentityV3? {
    val row = plan.subtitle.inventory.singleOrNull {
        it.source == SUBTITLE_SOURCE_DOWNLOADED && !it.isUnplayableSubtitle() && it.subtitleInfo().storedSubtitleId() == id
    } ?: return null
    return PlaybackTrackIdentityV3(row.trackId, row.combinedIndex)
}

// The local menu and phone must offer the same playable tracks. An engine ID only
// selects a decoded stream; a source identity requires a new server plan.
internal class VideoChoices(
    val session: DesktopPlaybackSession,
    private val engine: VideoEngine,
    private val selections: VideoSelections? = session.selections,
) {
    val tracks = session.plan.selectedTracks
    val quality = session.request.qualityPreference
    val qualities = playbackQualityMenu(session.plan.availableQualities)
    val activeQuality = with(session.plan) {
        activePlaybackQualityId(qualities, quality, effectiveRecipe, source, reportedQuality)
    }
    val decodedAudio = engine.audioTracks()
    private val sourceAudio = session.sourceVersion?.audioTracks.orEmpty()
    private val replanAudio = sourceAudio.size > decodedAudio.size && sourceAudio.size > 1

    val audio = if (replanAudio) {
        val file = session.sourceFileId
        sourceAudio.mapIndexed { i, track ->
            track.audioOption(i).copy(source = PlaybackTrackIdentityV3("file:$file:audio:$i", i))
        }
    } else decodedAudio.mapIndexed { i, track ->
        // A single source also identifies the only track after conversion.
        // Media info reports the decoder's actual output format separately.
        val matched = sourceAudio.size == decodedAudio.size &&
            (session.delivery == PlaybackDelivery.ORIGINAL_HTTP || sourceAudio.size == 1)
        if (matched) sourceAudio[i].audioOption(i).copy(id = track.id) else TrackOption(track.id, track.label)
    }

    // Keep unavailable rows visible without offering their IDs to the phone
    // or falling back to decoder tracks when every server row is unavailable.
    val inventory = session.plan.subtitle.inventory.map { it.subtitleInfo() }
    val subtitleRows = if (inventory.isEmpty()) {
        engine.subtitleTracks().map { TrackOption(it.id, it.label) }
    } else inventory.subtitleOptions()
    val subtitles = subtitleRows.filterNot { it.unplayable }

    val audioId: Int? get() = engine.audioTrack().takeIf { it >= 0 }?.let { if (replanAudio) tracks.audio?.index else it }
    val subtitleId: Int? get() = if (inventory.isEmpty()) engine.subtitleTrack().takeIf { it >= 0 }
        else session.plan.resolvedSelectedSubtitleIndex()?.takeIf { id -> subtitles.any { it.id == id } }
    val burnedIn = session.burnedIn
    val canDelay get() = !burnedIn && (engine.subtitleTrack() >= 0 || tracks.subtitle != null && session.plan.subtitle.artifact != null)

    /** Returns the new selection only when the server must change the plan. */
    fun selectAudio(option: TrackOption?): SelectedPlaybackTracksV3? {
        // Decoder IDs are local to the player. Only Direct Play exposes the
        // original order, and only a complete inventory can be mapped safely.
        val ordinal = option?.source?.index ?: if (session.delivery == PlaybackDelivery.ORIGINAL_HTTP &&
            decodedAudio.size == sourceAudio.size) decodedAudio.indexOfFirst { it.id == option?.id } else -1
        selections?.audio = sourceAudio.getOrNull(ordinal)?.episodeAudioIntent()
        selections?.audioOff = option == null
        if (option?.source != null) return tracks.copy(audio = option.source)
        engine.selectAudio(option?.id ?: -1)
        return null
    }

    fun selectSubtitle(option: TrackOption?): SelectedPlaybackTracksV3? {
        // Even reselecting Off supersedes a pending automatic selection.
        session.selections?.subtitleJob = null
        // A server change becomes the viewer's choice only after Silo accepts it.
        if (option?.source != tracks.subtitle) return tracks.copy(subtitle = option?.source)
        val index = if (option == null) -1 else option.source?.index
        selections?.subtitle = captureEpisodeSubtitleIntent(index, inventory)
        if (option?.source == null) engine.selectSubtitle(option?.id ?: -1)
        return null
    }
}
