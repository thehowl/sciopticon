package org.siloserver.silo.linux.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.ShelfLink
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.playback.TrackOption
import org.siloserver.silo.linux.playback.VersionTracks
import org.siloserver.silo.linux.playback.audioCodecLabel
import org.siloserver.silo.linux.playback.audioOption
import org.siloserver.silo.linux.playback.inSubtitleMenuOrder
import org.siloserver.silo.linux.playback.resumeSeconds
import org.siloserver.silo.linux.playback.subtitleContext
import org.siloserver.silo.linux.playback.subtitleOptions
import org.siloserver.silo.linux.playback.videoCodecLabel
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.EpisodeListItem
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.Season
import org.siloserver.silo.model.catalog.WatchDetail
import org.siloserver.silo.model.catalog.canResume
import org.siloserver.silo.model.catalog.normalizedEditionKey
import org.siloserver.silo.model.catalog.playbackEditions
import org.siloserver.silo.model.playback.AutoSubtitleContext
import org.siloserver.silo.model.playback.buildPlaybackSubtitleChoices
import org.siloserver.silo.model.playback.catalogAutoSubtitleCandidates
import org.siloserver.silo.model.playback.formatPlaybackQualityBitrate
import org.siloserver.silo.model.playback.resolveAutoSubtitle
import org.siloserver.silo.model.playback.selectedCandidate
import org.siloserver.silo.model.shuffle.ShuffleScopeKind
import org.siloserver.silo.model.shuffle.canShuffleSeason
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.network.map
import org.siloserver.silo.playback.VideoTimeline
import org.siloserver.silo.playback.videoTimeline
import org.siloserver.silo.player.DolbyVisionDetection
import java.util.Locale

internal data class WatchedChange(val id: String, val name: String, val watched: Boolean) {
    val label = when {
        name == "audiobook" -> if (watched) "Mark finished" else "Mark unfinished"
        else -> "Mark $name " + if (watched) "watched" else "unwatched"
    }
}

@Composable
internal fun ConfirmWatched(
    app: SiloAppState, item: ItemDetail, change: WatchedChange, cancel: () -> Unit, onChanged: () -> Unit,
) {
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save() {
        if (saving) return
        saving = true
        val intent = app.mediaActions.beginWatched(change.id, change.watched)
        app.scope.launch {
            val result = app.mediaActions.performPersonalWrite(intent)
            saving = false
            if (!app.mediaActions.isCurrent(intent)) return@launch cancel()
            if (result is ApiResult.Success) {
                app.trace("watched-updated:${change.name}:${change.watched}")
                onChanged()
            } else error = result.displayError("Couldn't update the status of this title.")
        }
    }
    TvOptionList("${change.label}?", listOf(TvOption("Cancel", cancel), TvOption(change.label, ::save)),
        cancel, if (item.type == "series") "Every episode in this selection will change. This clears resume points."
        else "This clears the resume point for ${item.title}.", error, saving)
}

@Composable
internal fun TitleOptions(
    app: SiloAppState,
    item: ItemDetail,
    libraryId: Int?,
    season: Season?,
    episodes: List<EpisodeListItem>,
    target: EpisodeListItem?,
    related: List<ShelfLink>,
    similar: List<BrowseItem>,
    translation: TvOption?,
    onPreferencesChanged: () -> Unit,
    onChanged: () -> Unit,
    onBack: () -> Unit,
) {
    var confirm by remember { mutableStateOf<WatchedChange?>(null) }
    var versionId by remember { mutableStateOf<String?>(null) }
    var collections by remember { mutableStateOf(false) }
    val focus = remember { mutableIntStateOf(0) }
    var trailerOwner by remember(item.contentId) { mutableStateOf<AuthScopeSnapshot?>(null) }
    var finding by remember(item.contentId) { mutableStateOf(false) }
    LaunchedEffect(item.contentId) {
        if (item.type != "movie" && item.type != "series") return@LaunchedEffect
        val owner = app.profileRepository.captureIdentityScope() ?: return@LaunchedEffect
        if (owner.profileId.isNullOrBlank()) return@LaunchedEffect
        if (app.catalogRepository.canRefreshTrailers(item.type, owner).getOrNull() == true) trailerOwner = owner
        app.trace("trailer-search:available=${trailerOwner != null}")
    }
    if (finding) {
        FindTrailers(app, item, libraryId, requireNotNull(trailerOwner)) { finding = false }
        return
    }
    var information by remember { mutableStateOf(false) }
    if (information) {
        TitleInformation(item) { information = false }
        return
    }
    if (collections) {
        TitleCollections(app, item.contentId, item.title, onChanged) { collections = false }
        return
    }
    val episodeLabel = target?.label(item.episodeLabels)
    versionId?.let { id ->
        Versions(app, id, libraryId, episodeLabel, onPreferencesChanged) { versionId = null }
        return
    }

    val change = confirm
    if (change != null) {
        ConfirmWatched(app, item, change, { confirm = null }, onChanged)
        return
    }

    val shuffle = rememberShuffle(app)
    val interest = recommendationOption(app, item.contentId, item.type, item.userState?.notInterested, onChanged)
    val extras = remember(item.extras, item.videos) { item.playableExtras() }
    val actions = buildList {
        fun watched(id: String, name: String, played: Boolean?) {
            val choice = WatchedChange(id, name, played != true)
            add(TvOption(choice.label) { confirm = choice })
        }
        watched(item.contentId, item.type, item.userData?.played)
        if (season != null) {
            val name = season.label().lowercase()
            watched(season.contentId, name, season.userData?.played)
        }
        if (item.type != "series") {
            add(TvOption("Play a version") { versionId = item.contentId })
        } else if (target != null) {
            add(TvOption("Play a version    ·    $episodeLabel") { versionId = target.contentId })
        }
        if (item.type == "series" && shuffle.supports(ShuffleScopeKind.SERIES)) {
            add(TvOption("Shuffle series") { shuffle.play(ShuffleScopeKind.SERIES, item.contentId, libraryId) })
        }
        if (season != null && shuffle.supports(ShuffleScopeKind.SEASON) && canShuffleSeason(episodes)) {
            add(TvOption("Shuffle ${season.label().lowercase()}") { shuffle.play(ShuffleScopeKind.SEASON, season.contentId, libraryId) })
        }
        if (item.type != "episode") add(TvOption("My collections") { collections = true })
        if (related.isNotEmpty()) add(TvOption("Crew and collections") {
            app.navigate(AppRoute.Links(item.title, cards = related))
        })
        if (similar.isNotEmpty()) add(TvOption("More like this") {
            app.navigate(AppRoute.Shelf.Similar(item.title, similar))
        })
        if (extras.isNotEmpty()) add(TvOption("Trailers and extras") {
            app.navigate(AppRoute.Extras(libraryId, extras))
        })
        translation?.let { add(it) }
        add(TvOption("About this title") { information = true })
        if (trailerOwner != null) add(TvOption("Find trailers") { finding = true })
        interest?.let { add(it) }
        add(TvOption("Back", onBack))
    }
    LaunchedEffect(Unit) { app.trace("title-options:${item.type}:played=${item.userData?.played == true}") }
    TvOptionList(item.title, actions, onBack, error = shuffle.error, busy = shuffle.starting,
        busyLabel = "Starting shuffle…", focus = focus)
}

internal fun FileVersion.sizeLabel(): String? = when {
    fileSize <= 0 -> null
    fileSize < 1_000_000 -> "${(fileSize + 999) / 1000} kB"
    fileSize < 1_000_000_000 -> String.format(Locale.ROOT, "%.1f MB", fileSize / 1e6)
    else -> String.format(Locale.ROOT, "%.2f GB", fileSize / 1e9)
}

internal fun FileVersion.videoLabel(): String = buildList {
    val video = videoTracks.orEmpty()
    (resolution ?: video.firstOrNull()?.resolution)?.let { add(it) }
    videoCodecLabel(codecVideo ?: video.firstOrNull()?.codec)?.let { add(it) }
    when {
        DolbyVisionDetection.isDolbyVision(videoCodec = codecVideo) || video.any {
            !it.dolbyVision.isNullOrBlank() ||
                DolbyVisionDetection.isDolbyVision(it.dolbyVisionProfile, it.hdrFormat, it.codec)
        } -> add("Dolby Vision")
        hdr || video.any { it.hdr || !it.hdrFormat.isNullOrBlank() } -> add("HDR")
    }
}.joinToString(" · ")

internal class VersionOption(
    val label: String, val file: FileVersion, val resume: Double, timeline: VideoTimeline?,
    val detail: WatchDetail, val owner: AuthScopeSnapshot, private val context: AutoSubtitleContext,
) {
    val start = if (resume > 0) "Resume ${formatPlayerTime((resume * 1000).toLong())}" else "Play"
    // Older servers can omit the preferred track. The default flag alone can't
    // tell us what this profile will hear when the file has several tracks.
    private val tracks = file.audioTracks.orEmpty()
    val audio = tracks.mapIndexed { i, track -> track.audioOption(i) }
    private val index = file.effectiveAudioTrackIndex?.takeIf { it in tracks.indices } ?: 0.takeIf { tracks.size == 1 }
    // On a later disc the track list may be different from the one shown here.
    private val laterPart = timeline != null && resume * 1000 >= timeline.current.endMs
    val automaticAudio = index?.takeUnless { laterPart }?.let { audio[it].label }
    val inventory = buildPlaybackSubtitleChoices(file.subtitleTracks.orEmpty(), emptyList())
        .inSubtitleMenuOrder(context.preferredLanguage)
    val subtitles = listOf(TrackOption(-1, "Off")) + inventory.subtitleOptions()

    fun automaticSubtitle(audioIndex: Int? = null): String? {
        val audio = audioIndex ?: index ?: return null
        val catalog = file.subtitleTracks ?: return null
        if (laterPart) return null
        val selected = resolveAutoSubtitle(catalogAutoSubtitleCandidates(catalog),
            context.copy(audioLanguage = tracks[audio].language)).selectedCandidate() ?: return "Off"
        // The resolver returns Silo's combined index, independent of display order.
        return subtitles.firstOrNull { it.id == selected.selectionIndex }?.label
    }

    fun audioLabel(selection: VersionTracks) = audio.getOrNull(selection.audioIndex ?: -1)?.label
        ?: automaticAudio?.let { "Automatic: $it" } ?: "Automatic"

    fun subtitleLabel(selection: VersionTracks) = subtitles.firstOrNull { it.id == selection.subtitleIndex }?.label
        ?: automaticSubtitle(selection.audioIndex)?.let { "Automatic: $it" } ?: "Automatic"

    private val codec = index?.let { tracks[it].codec } ?: file.codecAudio
    private val summary = listOfNotNull(label, audioCodecLabel(codec)).joinToString(" · ")
    val row = listOfNotNull(summary, timeline?.let { "${it.parts.size} parts" } ?: file.sizeLabel()).joinToString("    ·    ")
    val description = listOfNotNull(
        file.container?.trim()?.takeIf(String::isNotEmpty)?.uppercase(),
        formatPlaybackQualityBitrate(file.bitrate / 1000),
        if (timeline != null) formatPlayerTime(timeline.durationMs)
        else if (file.duration > 0) formatPlayerTime((file.duration * 1000).toLong()) else null,
    ).joinToString(" · ")
}

internal suspend fun SiloAppState.versionOptions(
    id: String, libraryId: Int?, previous: VersionOption?,
): ApiResult<List<VersionOption>>? {
    val owner = previous?.owner ?: catalogRepository.captureWatchAuthority() ?: return null
    return catalogRepository.getWatchDetail(id, owner, libraryId).map { detail ->
        val context = detail.subtitleContext(viewing, activeProfile)
        val progress = detail.userData
        val editions = playbackEditions(detail.versions, detail.playbackVariants)
        val lastFile = detail.versions.firstOrNull { it.fileId == progress?.lastFileId }
        val lastEdition = editions.firstOrNull { progress?.lastFileId in it.fileIds }?.id
            ?: normalizedEditionKey(progress?.lastEditionKey)
        editions.flatMap { edition ->
            val choices = edition.versions.mapNotNull { file ->
                val timeline = videoTimeline(detail.versions, file)
                if (timeline != null && timeline.current != timeline.parts.first()) null else file to timeline
            }
            choices.mapIndexed { index, (file, timeline) ->
                val canResume = timeline?.canResume(lastFile) ?: edition.canResume(file, lastFile)
                val resume = if (lastEdition == edition.id && canResume) {
                    progress.resumeSeconds()
                } else 0.0
                val name = edition.label + if (choices.size > 1) " ${index + 1}" else ""
                val label = listOf(name, file.videoLabel()).filter(String::isNotBlank).joinToString(" · ")
                VersionOption(label, file, resume, timeline, detail, owner, context)
            }
        }
    }
}

@Composable
internal fun Versions(
    app: SiloAppState, id: String, libraryId: Int?, episodeLabel: String?, onPreferencesChanged: () -> Unit, onBack: () -> Unit,
) {
    var options by remember { mutableStateOf(emptyList<VersionOption>()) }
    val focus = remember { mutableIntStateOf(0) }
    var configuring by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        val previous = options.getOrNull(focus.intValue)
        val result = app.versionOptions(id, libraryId, previous)
        refreshing = false
        if (result !is ApiResult.Success) {
            options = emptyList()
            configuring = false
            focus.intValue = 0
            error = result?.displayError("Couldn't load versions.") ?: "Please sign in again."
            return@LaunchedEffect
        }
        options = result.data
        // A preference changes Auto for every version. A fresh watch response
        // may also have reordered or removed the file we were configuring.
        if (previous != null) {
            val index = options.indexOfFirst { it.file.fileId == previous.file.fileId }
            focus.intValue = index.coerceAtLeast(0)
            if (index < 0) configuring = false
        }
        if (options.isEmpty()) error = "No playable versions found."
        app.trace("versions-loaded:count=${options.size}")
    }
    fun play(option: VersionOption, position: Double = option.resume, tracks: VersionTracks? = null) {
        app.trace("version-selected:${option.file.fileId}")
        app.openPlayer(id, libraryId, option.file.fileId, position, option.detail.title, versionTracks = tracks)
    }
    if (configuring) {
        val option = options[focus.intValue]
        VersionTrackOptions(app, option, refreshing, refresh = { onPreferencesChanged(); refreshing = true; attempt++ },
            back = { configuring = false }) { position, tracks -> play(option, position, tracks) }
        return
    }
    val choices = if (error == null) options.map { TvOption(it.row) { play(it) } }
        else listOf(TvOption("Try again") { attempt++ })
    val current = options.getOrNull(focus.intValue)
    val hint = when {
        error != null -> "{Select} Retry     {Back} Cancel"
        current == null -> "Looking for versions…"
        else -> {
            val more = if (current.resume > 0) "Start Over, audio and subtitles" else "Audio and subtitles"
            "{Select} ${current.start}     {Back} Cancel\n{Options} $more"
        }
    }
    val title = if (episodeLabel == null) "Play a version" else "Play a version\n$episodeLabel"
    TvOptionList(title, choices, onBack, hint, error, focus = focus,
        onOptions = { if (it in options.indices) configuring = true }, preview = {
            if (current == null) return@TvOptionList
            if (current.description.isNotBlank()) {
                Text(current.description, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            current.automaticAudio?.let {
                Text("Automatic audio: $it", color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            current.automaticSubtitle()?.let {
                Text("Automatic subtitles: $it", color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        })
}

@Composable
private fun VersionTrackOptions(
    app: SiloAppState, option: VersionOption, refreshing: Boolean, refresh: () -> Unit,
    back: () -> Unit, play: (Double, VersionTracks) -> Unit,
) {
    val file = option.file
    // Keep one-play picks across preference updates only for the same inventory.
    var selection by remember(file.fileId, file.audioTracks, file.subtitleTracks) { mutableStateOf(VersionTracks(file, null, null)) }
    var page by remember { mutableStateOf<String?>(null) }
    val focus = remember { mutableIntStateOf(0) }
    if (page == "Preferences") {
        val detail = option.detail
        TrackPreferences(app, option.owner, detail.seriesId, detail.contentId, file, option.inventory) { changed ->
            page = null
            if (changed) refresh()
        }
        return
    }
    val kind = page
    if (kind != null) {
        val sound = kind == "Audio"
        val current = if (sound) selection.audioIndex else selection.subtitleIndex
        val choices = listOf(null) + if (sound) option.audio else option.subtitles
        val active = choices.indexOfFirst { it?.id == current }
        val automatic = if (sound) option.audioLabel(selection.copy(audioIndex = null))
            else option.subtitleLabel(selection.copy(subtitleIndex = null))
        TvOptionList(kind, choices.map { track ->
            if (track?.unplayable == true) return@map track.unavailableOption()
            val index = track?.id
            val label = track?.label ?: automatic
            TvOption(if (index == current) "$label    ·    Selected" else label) {
                selection = if (sound) selection.copy(audioIndex = index) else selection.copy(subtitleIndex = index)
                page = null
            }
        }, { page = null }, focus = remember { mutableIntStateOf(active) })
        return
    }
    TvOptionList("Audio and subtitles", buildList {
        add(TvOption(option.start) { play(option.resume, selection) })
        if (option.resume > 0) add(TvOption("Start Over") { play(0.0, selection) })
        if (option.audio.size > 1) {
            add(TvOption("Audio    ·    ${option.audioLabel(selection)}") { page = "Audio" })
        }
        add(TvOption("Subtitles    ·    ${option.subtitleLabel(selection)}") { page = "Subtitles" })
        when {
            option.detail.type == "movie" -> add(TvOption("Movie track preferences") { page = "Preferences" })
            option.detail.type == "episode" && !option.detail.seriesId.isNullOrBlank() ->
                add(TvOption("Series track preferences") { page = "Preferences" })
        }
        add(TvOption("Back to versions", back))
    }, back, "${option.label}\n\nAudio and subtitles apply to this play. Track preferences set profile defaults.",
        busy = refreshing, busyLabel = "Refreshing tracks…", focus = focus)
}
