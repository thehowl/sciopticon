package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.ui.LanguageNames
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.groupedCount
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.playback.PendingSubtitleJob
import org.siloserver.silo.linux.playback.TrackOption
import org.siloserver.silo.linux.playback.VideoChoices
import org.siloserver.silo.linux.playback.audioOption
import org.siloserver.silo.linux.playback.downloadedSubtitle
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.playback.PlayerSubtitleInfo
import org.siloserver.silo.model.subtitles.SUBTITLE_PROVIDER_STATUS_TIMEOUT_MS
import org.siloserver.silo.model.subtitles.SubtitleAiJob
import org.siloserver.silo.model.subtitles.SubtitleAiJobKind
import org.siloserver.silo.model.subtitles.SubtitleAiJobStatus
import org.siloserver.silo.model.subtitles.SubtitleAiStatus
import org.siloserver.silo.model.subtitles.SubtitleDownloadRequest
import org.siloserver.silo.model.subtitles.SubtitleProvider
import org.siloserver.silo.model.subtitles.SubtitleResult
import org.siloserver.silo.model.subtitles.SubtitleSearchRequest
import org.siloserver.silo.model.subtitles.SubtitleTranslateRequest
import org.siloserver.silo.model.subtitles.subtitleSearchAvailabilityAfter
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.playback.SubtitleSyncController
import org.siloserver.silo.playback.SubtitleTimingActions
import org.siloserver.silo.playback.canonicalSubtitleLanguage
import org.siloserver.silo.playback.isBitmapSubtitleCodecFamily
import org.siloserver.silo.playback.timingActionsFor

private enum class SubtitlePage(val title: String) {
    Tools("Subtitle tools"), Language("Language"), Results("Search results"),
    Sources("Translate subtitles"), Audio("Transcribe audio"), Jobs("AI jobs"), Timing("Sync on server"),
}

// Silo can extract embedded text through ffmpeg, but its sidecar parser
// accepts only SubRip and WebVTT.
private fun PlayerSubtitleInfo.canTranslate(): Boolean = when (codec?.trim()?.lowercase()) {
    "srt", "subrip", "vtt", "webvtt" -> true
    "sup", "sub", "dvdsub" -> false
    else -> source == "embedded" && !isBitmapSubtitleCodecFamily(codec)
}

private fun SubtitleResult.providerName() = when (provider) {
    SubtitleProvider.OpenSubtitles -> "OpenSubtitles"
    SubtitleProvider.Subdl -> "SubDL"
    SubtitleProvider.Subsource -> "SubSource"
    else -> provider
}

private fun SubtitleResult.details(): String {
    val count = if (downloads == 1) "1 download" else "${downloads.groupedCount()} downloads"
    val features = listOfNotNull(providerName(), "${score.toInt()}%", "SDH".takeIf { hearingImpaired })
    return features.joinToString(" · ") + "\n$count · ${LanguageNames.displayName(language)}"
}

@Composable
internal fun SubtitleTools(
    app: SiloAppState,
    media: VideoChoices,
    positionMs: Long,
    controller: SubtitleSyncController,
    refreshTracks: () -> Unit,
    selectSubtitle: (TrackOption) -> Unit,
    dismiss: () -> Unit,
) {
    val repo = app.subtitles
    val scope = rememberCoroutineScope()
    val session = media.session
    val file = session.sourceFileId
    val sources = remember(media) {
        media.inventory.zip(media.subtitleRows).filter { (track, _) -> !track.unplayable && track.canTranslate() }
    }
    val audio = remember(media) {
        session.sourceVersion?.audioTracks.orEmpty().mapIndexed { index, track -> track.language to track.audioOption(index) }
            .ifEmpty { media.decodedAudio.mapIndexed { index, _ -> null to TrackOption(index, "Track ${index + 1}") } }
    }
    var page by remember { mutableStateOf(SubtitlePage.Tools) }
    var canTranscribe by remember(page) { mutableStateOf(false) }
    var language by remember { mutableStateOf(LanguageNames.searchCode(canonicalSubtitleLanguage(session.preferredSubtitleLanguage))) }
    val name = LanguageNames.displayName(language)
    var checked by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var ai by remember { mutableStateOf(SubtitleAiStatus()) }
    val timing by controller.state.collectAsState()
    var results by remember { mutableStateOf(emptyList<SubtitleResult>()) }
    var listedJobs by remember { mutableStateOf(emptyList<SubtitleAiJob>()) }
    val pending = session.selections?.subtitleJob?.takeIf { it.belongsTo(session) }
    val jobs = if (pending == null) listedJobs else listOf(pending.progress) + listedJobs.filter { it.id != pending.id }
    var pendingDownload by remember { mutableStateOf<Int?>(null) }
    var prompt by remember { mutableStateOf<TvOption?>(null) }
    var hint by remember { mutableStateOf("Checking server…") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun open(next: SubtitlePage, message: String = "") {
        page = next
        hint = message
        error = null
        prompt = null
        if (next == SubtitlePage.Jobs) listedJobs = emptyList()
        pendingDownload = null
    }

    fun back() {
        when {
            prompt != null -> prompt = null
            page == SubtitlePage.Tools -> dismiss()
            else -> open(SubtitlePage.Tools)
        }
    }

    fun showDownload(id: Int) {
        session.selections?.subtitleJob = null
        open(SubtitlePage.Tools, "Saved on the server. Waiting for the new track…")
        pendingDownload = id
    }

    // The ready event and the HTTP response can arrive in either order. Only
    // use a server-issued row, and stop waiting when the viewer leaves.
    pendingDownload?.let { id ->
        val source = session.downloadedSubtitle(id)
        val track = source?.let { media.subtitles.singleOrNull { it.source == source } }
        LaunchedEffect(id, track) {
            if (track != null) {
                pendingDownload = null
                selectSubtitle(track)
            } else {
                delay(5_000)
                open(SubtitlePage.Tools, "Saved on the server. Choose Reload tracks to find the new subtitles.")
            }
        }
    }

    LaunchedEffect(file) {
        val providers = async { withTimeoutOrNull(SUBTITLE_PROVIDER_STATUS_TIMEOUT_MS) { repo.providerStatus() } }
        val generation = async { repo.aiStatus().getOrNull() }
        controller.reload()
        val status = providers.await()
        val capabilities = generation.await()
        search = subtitleSearchAvailabilityAfter(status, previous = null)
        ai = capabilities ?: SubtitleAiStatus()
        val sync = controller.state.first { !it.loading }.available
        checked = true
        hint = when {
            status !is ApiResult.Success || capabilities == null -> "Some subtitle services could not be checked."
            !search && !ai.enabled && !ai.transcribeEnabled && !sync -> "No subtitle services are enabled for this profile."
            else -> "Choose a service or reload the tracks for this video."
        }
        app.trace("subtitle-tools:search=$search:translate=${ai.enabled}:transcribe=${ai.transcribeEnabled}:sync=$sync")
    }

    fun <T> read(result: ApiResult<T>): T? {
        if (result is ApiResult.Success) return result.data
        error = result.displayError("Couldn't load subtitles.")
        hint = "{Back} Try again"
        return null
    }

    suspend fun checkQuota(refused: Boolean = false) {
        val quota = withTimeoutOrNull(SUBTITLE_PROVIDER_STATUS_TIMEOUT_MS) { repo.aiQuota().getOrNull() }
        canTranscribe = when {
            quota == null -> !refused
            else -> !quota.limited || quota.remaining > 0
        }
        val period = when (quota?.period?.lowercase()) {
            "day" -> "today"
            "week" -> "this week"
            "month" -> "this month"
            else -> "this period"
        }
        hint = when {
            quota == null && refused -> "Transcription was refused. Reopen this menu to check your limit."
            quota == null -> "Couldn’t check your transcription limit. The server will check when you confirm."
            !quota.limited -> "Choose the audio track to transcribe."
            !canTranscribe -> "Transcription limit reached. You’ve used ${quota.used} of ${quota.limit} $period."
            else -> "${quota.remaining} of ${quota.limit} transcriptions left $period."
        }
    }

    LaunchedEffect(page, (saving || prompt != null) && page == SubtitlePage.Jobs) {
        if (saving || prompt != null) return@LaunchedEffect
        while (true) {
            when (page) {
                SubtitlePage.Audio -> {
                    checkQuota()
                    return@LaunchedEffect
                }
                SubtitlePage.Results -> {
                    val data = read(repo.search(SubtitleSearchRequest(file, listOf(language)))) ?: return@LaunchedEffect
                    results = data.results
                    val guidance = if (results.isEmpty()) "No matches for $name." else "Choose a release to download to the server."
                    hint = (data.warnings + guidance).joinToString("\n")
                    app.trace("subtitle-results:count=${results.size}")
                    return@LaunchedEffect
                }
                SubtitlePage.Jobs -> {
                    listedJobs = read(repo.listJobs(file))?.jobs ?: return@LaunchedEffect
                    hint = if (listedJobs.isEmpty()) "No AI jobs for this video."
                        else "Choose an active job to cancel it or a completed job to show its subtitles."
                    if (listedJobs.all { it.id == pending?.id || it.isTerminal }) return@LaunchedEffect
                }
                SubtitlePage.Timing -> {
                    if (timing.listFailed) controller.reload()
                    val loaded = controller.state.first { !it.loading }
                    app.trace("subtitle-sync:tracks=${loaded.entries.size}")
                    hint = when {
                        loaded.listFailed -> "Couldn’t load timing. {Back} Try again"
                        loaded.entries.isEmpty() -> "No external subtitles to sync."
                        else -> "Timing changes apply to everyone using this file."
                    }
                    return@LaunchedEffect
                }
                else -> return@LaunchedEffect
            }
            delay(2_000)
        }
    }

    fun <T> save(action: suspend () -> ApiResult<T>, success: (T) -> Unit) {
        if (saving) return
        saving = true
        error = null
        prompt = null
        scope.launch {
            val result = action()
            // A second device can spend the last slot while confirmation is open.
            if (page == SubtitlePage.Audio && result is ApiResult.Error && result.code == 429) {
                checkQuota(refused = true)
                if (canTranscribe) error = result.displayError("The server refused transcription. Try again later.")
            } else if (result is ApiResult.Success) success(result.data)
            else error = result.displayError("Couldn't save subtitles.")
            saving = false
        }
    }

    fun start(kind: String, index: Int, source: String?, label: String) {
        val target = language.takeUnless { kind == SubtitleAiJobKind.Transcribe }
        val sourceCode = canonicalSubtitleLanguage(source)?.takeIf { it.length == 2 }
        val request = SubtitleTranslateRequest(file, kind, index, sourceCode, target, positionMs / 1000.0, session.sessionId)
        prompt = TvOption("$label? This uses the server’s AI service.") {
            save({ repo.translate(request, session.owner) }) {
                open(SubtitlePage.Jobs, "Loading jobs…")
                session.selections?.subtitleJob = PendingSubtitleJob(session.sessionId, it.job)
            }
        }
    }

    val reload = TvOption("Reload tracks", refreshTracks)
    val focus = remember(page) {
        val initial = if (page == SubtitlePage.Language) LanguageNames.dropdownOptions.indexOfFirst { it.first == language } else 0
        mutableIntStateOf(initial.coerceAtLeast(0))
    }
    val following = page == SubtitlePage.Jobs && focus.intValue == 0 && pending != null && !saving && prompt == null
    if (following) {
        DisposableEffect(pending) {
            pending.focused = true
            onDispose { pending.focused = false }
        }
    }
    val jobHint = if (following) when (pending.progress.status) {
        SubtitleAiJobStatus.Completed -> if (pending.message == null) "Saved on the server. Waiting for the new track…" else null
        SubtitleAiJobStatus.Cancelled -> "Job cancelled."
        SubtitleAiJobStatus.Failed -> null
        else -> "You can keep watching. Subtitles will appear when ready. Select the job to cancel it."
    } else null
    var timingDetail: String? = null
    val options = buildList {
        if (pendingDownload != null) {
            add(TvOption("Back", ::back))
            return@buildList
        }
        when (page) {
            SubtitlePage.Tools -> {
                val translate = ai.enabled && sources.isNotEmpty()
                val transcribe = ai.transcribeEnabled && audio.isNotEmpty()
                if (search || translate || (transcribe && ai.enabled)) {
                    add(TvOption("Language    ·    $name") { open(SubtitlePage.Language) })
                }
                if (search) add(TvOption("Search for $name subtitles") {
                    results = emptyList()
                    open(SubtitlePage.Results, "Searching…")
                })
                if (translate) {
                    add(TvOption("Translate subtitles to $name") { open(SubtitlePage.Sources) })
                }
                if (transcribe) add(TvOption("Transcribe audio") {
                    open(SubtitlePage.Audio, "Checking transcription limit…")
                })
                if (ai.enabled || ai.transcribeEnabled) add(TvOption("AI jobs") { open(SubtitlePage.Jobs, "Loading jobs…") })
                if (checked && timing.available) add(TvOption("Sync on server") { open(SubtitlePage.Timing, "Loading timing…") })
                if (checked) add(reload)
            }
            SubtitlePage.Language -> LanguageNames.dropdownOptions.forEach { (code, label) ->
                add(TvOption(if (code == language) "✓  $label" else label) {
                    language = code
                    open(SubtitlePage.Tools)
                })
            }
            SubtitlePage.Results -> results.forEach { result ->
                val title = result.releaseName.ifBlank { "Unnamed release" }
                add(TvOption("$title    ·    ${result.details()}") {
                    prompt = TvOption("Download $title from ${result.providerName()} to the server?") {
                        val request = SubtitleDownloadRequest(file, result.provider, result.id, result.language,
                            result.releaseName, result.format, result.score, result.hearingImpaired)
                        save({ repo.download(request) }) {
                            controller.remember(it.subtitle)
                            showDownload(it.subtitle.id)
                        }
                    }
                })
            }
            SubtitlePage.Sources -> sources.forEach { (track, option) ->
                val label = listOfNotNull(option.title, option.detail?.takeIf(String::isNotBlank)).joinToString("    ·    ")
                add(TvOption(label) {
                    start(SubtitleAiJobKind.Translate, track.index, track.language, "Translate ${option.title} to $name")
                })
            }
            SubtitlePage.Audio -> if (canTranscribe) {
                audio.forEach { (source, option) ->
                    val label = listOfNotNull(option.title, option.detail).joinToString("\n")
                    add(TvOption("Transcribe    ·    $label") {
                        start(SubtitleAiJobKind.Transcribe, option.id, source, "Transcribe ${option.label}")
                    })
                    if (ai.enabled && canonicalSubtitleLanguage(source) != language) add(TvOption("Transcribe and translate to $name    ·    $label") {
                        start(SubtitleAiJobKind.TranscribeTranslate, option.id, source, "Transcribe ${option.label} and translate to $name")
                    })
                }
            }
            SubtitlePage.Jobs -> {
                jobs.forEach { job ->
                    val kind = when (job.kind) {
                        SubtitleAiJobKind.Translate -> "Translation"
                        SubtitleAiJobKind.Transcribe -> "Transcription"
                        else -> "Transcription and translation"
                    }
                    val languages = listOf(job.sourceLanguage, job.targetLanguage)
                        .filter { it.isNotBlank() && it != "und" }.map(LanguageNames::displayName)
                    val label = listOf(kind, languages.joinToString(" → ")).filter(String::isNotEmpty).joinToString(" · ")
                    val status = job.status.replaceFirstChar { it.uppercase() }
                    add(TvOption("$label    ·    $status") {
                        if (!job.isTerminal) prompt = TvOption("Cancel this ${kind.lowercase()} job?") {
                            save({ repo.cancelJob(job.id, session.owner) }) {
                                if (session.selections?.subtitleJob?.id == job.id) session.selections.subtitleJob = null
                                hint = "Refreshing jobs…"
                            }
                        } else if (job.status == SubtitleAiJobStatus.Completed && job.resultSubtitleId != null) {
                            showDownload(requireNotNull(job.resultSubtitleId))
                        } else hint = job.errorMessage ?: "Reload tracks to check for new subtitles."
                    })
                }
                add(reload)
            }
            SubtitlePage.Timing -> {
                if (!timing.listFailed) timing.entries.values.forEach { entry ->
                    val track = entry.state
                    val label = track.label.ifBlank { LanguageNames.displayName(track.language) }
                    val actions = timing.timingActionsFor(track.key)
                    val enabled = actions?.takeIf { it.actionsEnabled && !it.forbidden }
                    if (size == focus.intValue && actions != null && !entry.pollExpired) {
                        val detail = if (actions.forbidden) SubtitleTimingActions.FORBIDDEN_MESSAGE
                            else actions.error ?: actions.phaseLabel ?: actions.result?.text ?: actions.note
                        timingDetail = detail?.toDisplayString()
                    }
                    val status = when {
                        entry.busy -> "Saving…"
                        entry.forbidden -> "Not allowed"
                        entry.error != null -> "Couldn’t save"
                        entry.pollExpired -> "Reopen subtitle tools to check progress"
                        !timing.canSync(entry) -> "Sync unavailable"
                        else -> entry.statusLabel?.toDisplayString() ?: "Original timing"
                    }
                    add(TvOption("$label    ·    $status") {
                        if (enabled?.canSync == true) {
                            prompt = TvOption("Sync $label for everyone?") {
                                prompt = null
                                controller.requestSync(track.key)
                            }
                        }
                    })
                    if (enabled?.canReset == true) {
                        add(TvOption("Reset timing    ·    $label") {
                            prompt = TvOption("Reset $label for everyone?") {
                                prompt = null
                                focus.intValue-- // The reset action disappears while saving.
                                controller.resetTiming(track.key)
                            }
                        })
                    }
                }
                add(reload)
            }
        }
        add(TvOption("Back", ::back))
    }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        val confirm = prompt
        key(page, confirm) {
            if (confirm != null) {
                val cancelling = page == SubtitlePage.Jobs
                TvOptionList("Confirm", listOf(TvOption(if (cancelling) "Keep running" else "Cancel", ::back),
                    TvOption(if (cancelling) "Cancel job" else "Confirm", confirm.select)), ::back, confirm.label)
            } else {
                TvOptionList(page.title, options, ::back, jobHint ?: timingDetail ?: hint.ifBlank { "{Select} Select     {Back} Back" },
                    error ?: pending?.message?.takeIf { following }, saving, focus = focus, preview = {
                        val job = jobs.getOrNull(focus.intValue)
                        if (page == SubtitlePage.Jobs && job != null && !job.isTerminal) {
                            SubtitleProgress((job.progress * 100).toInt())
                            if (job.progressMessage.isNotBlank()) {
                                Text(job.progressMessage, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    })
            }
        }
    }
}
