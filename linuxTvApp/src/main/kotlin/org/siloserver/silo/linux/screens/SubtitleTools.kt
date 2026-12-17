package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.ui.LanguageNames
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.subtitles.SUBTITLE_PROVIDER_STATUS_TIMEOUT_MS
import org.siloserver.silo.model.subtitles.SubtitleAiJob
import org.siloserver.silo.model.subtitles.SubtitleAiJobKind
import org.siloserver.silo.model.subtitles.SubtitleAiStatus
import org.siloserver.silo.model.subtitles.SubtitleDownloadRequest
import org.siloserver.silo.model.subtitles.SubtitleResult
import org.siloserver.silo.model.subtitles.SubtitleSearchRequest
import org.siloserver.silo.model.subtitles.SubtitleSyncState
import org.siloserver.silo.model.subtitles.SubtitleTranslateRequest
import org.siloserver.silo.model.subtitles.subtitleSearchAvailabilityAfter
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.getOrNull

private enum class SubtitlePage(val title: String) {
    Tools("Subtitle tools"), Language("Language"), Results("Search results"),
    Sources("Translate subtitles"), Audio("Transcribe audio"), Jobs("AI jobs"), Timing("Sync on server"),
}

@Composable
internal fun SubtitleTools(
    app: SiloAppState,
    session: DesktopPlaybackSession,
    positionMs: Long,
    refreshTracks: () -> Unit,
    dismiss: () -> Unit,
) {
    val repo = app.subtitles
    val scope = rememberCoroutineScope()
    val file = session.plan.effectiveMediaFileId ?: session.version.fileId
    var page by remember { mutableStateOf(SubtitlePage.Tools) }
    var language by remember { mutableStateOf(LanguageNames.searchCode(app.activeProfile?.subtitleLanguage)) }
    val name = LanguageNames.displayName(language)
    var checked by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var ai by remember { mutableStateOf(SubtitleAiStatus()) }
    var sync by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(emptyList<SubtitleResult>()) }
    var jobs by remember { mutableStateOf(emptyList<SubtitleAiJob>()) }
    var timings by remember { mutableStateOf(emptyList<SubtitleSyncState>()) }
    var prompt by remember { mutableStateOf<TvOption?>(null) }
    var hint by remember { mutableStateOf("Checking server…") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun open(next: SubtitlePage, message: String = "") {
        page = next
        hint = message
        error = null
        prompt = null
    }

    fun back() {
        when {
            prompt != null -> prompt = null
            page == SubtitlePage.Tools -> dismiss()
            else -> open(SubtitlePage.Tools)
        }
    }

    LaunchedEffect(file) {
        val providers = async { withTimeoutOrNull(SUBTITLE_PROVIDER_STATUS_TIMEOUT_MS) { repo.providerStatus() } }
        val generation = async { repo.aiStatus().getOrNull() }
        val timing = async { repo.syncCapability().getOrNull() }
        val status = providers.await()
        val capabilities = generation.await()
        search = subtitleSearchAvailabilityAfter(status, previous = null)
        ai = capabilities ?: SubtitleAiStatus()
        sync = timing.await()?.available == true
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

    // Poll only while viewing jobs. Leaving the menu never cancels a server job.
    LaunchedEffect(page, saving && page != SubtitlePage.Results) {
        if (saving) return@LaunchedEffect
        while (true) {
            when (page) {
                SubtitlePage.Results -> {
                    val data = read(repo.search(SubtitleSearchRequest(file, listOf(language)))) ?: return@LaunchedEffect
                    results = data.results
                    hint = data.warnings.firstOrNull() ?: if (results.isEmpty()) "No matches for $name." else "Select a match to download to the server."
                    app.trace("subtitle-results:count=${results.size}")
                    return@LaunchedEffect
                }
                SubtitlePage.Jobs -> {
                    jobs = read(repo.listJobs(file))?.jobs ?: return@LaunchedEffect
                    hint = if (jobs.isEmpty()) "No AI jobs for this video." else "Select an active job to cancel it. Reload tracks after completion."
                    if (jobs.all { it.isTerminal }) return@LaunchedEffect
                }
                SubtitlePage.Timing -> {
                    timings = read(repo.listSync(file)) ?: return@LaunchedEffect
                    app.trace("subtitle-sync:tracks=${timings.size}")
                    hint = if (timings.isEmpty()) "No external subtitles to sync." else "Timing changes apply to everyone using this file."
                    if (timings.none { it.sync?.inProgress == true }) return@LaunchedEffect
                }
                else -> return@LaunchedEffect
            }
            delay(2_000)
        }
    }

    fun save(action: suspend () -> ApiResult<*>, success: () -> Unit) {
        if (saving) return
        saving = true
        error = null
        prompt = null
        scope.launch {
            val result = action()
            saving = false
            if (result is ApiResult.Success) success() else error = result.displayError("Couldn't save subtitles.")
        }
    }

    fun start(kind: String, index: Int, source: String?, label: String) {
        val target = language.takeUnless { kind == SubtitleAiJobKind.Transcribe }
        val languageName = LanguageNames.displayName(source)
        val sourceCode = LanguageNames.dropdownOptions.firstOrNull { it.second == languageName }?.first
        val request = SubtitleTranslateRequest(file, kind, index, sourceCode, target, positionMs / 1000.0, session.sessionId)
        prompt = TvOption("$label? This uses the server's AI quota.") {
            save({
                val owner = repo.captureJobAuthority()
                    ?: return@save ApiResult.Error(0, "identity_changed", "Sign in again.")
                repo.translate(request, owner)
            }) { open(SubtitlePage.Jobs, "Loading jobs…") }
        }
    }

    val reload = TvOption("Reload tracks", refreshTracks)
    val options = buildList {
        when (page) {
            SubtitlePage.Tools -> {
                if (search || ai.enabled || ai.transcribeEnabled) {
                    add(TvOption("Language    ·    $name") { open(SubtitlePage.Language) })
                }
                if (search) add(TvOption("Search for $name subtitles") {
                    results = emptyList()
                    open(SubtitlePage.Results, "Searching…")
                })
                if (ai.enabled && session.plan.subtitle.inventory.isNotEmpty()) {
                    add(TvOption("Translate subtitles to $name") { open(SubtitlePage.Sources) })
                }
                if (ai.transcribeEnabled) add(TvOption("Transcribe audio") { open(SubtitlePage.Audio) })
                if (ai.enabled || ai.transcribeEnabled) add(TvOption("AI jobs") { open(SubtitlePage.Jobs, "Loading jobs…") })
                if (sync) add(TvOption("Sync on server") { open(SubtitlePage.Timing, "Loading timing…") })
                if (checked) add(reload)
            }
            SubtitlePage.Language -> LanguageNames.dropdownOptions.forEach { (code, label) ->
                add(TvOption(if (code == language) "✓  $label" else label) {
                    language = code
                    open(SubtitlePage.Tools)
                })
            }
            SubtitlePage.Results -> results.forEach { result ->
                val label = "${result.releaseName}    ·    ${result.provider}    ·    ${result.score.toInt()}%"
                add(TvOption(label) {
                    prompt = TvOption("Download ${result.releaseName} to the server?") {
                        val request = SubtitleDownloadRequest(file, result.provider, result.id, result.language,
                            result.releaseName, result.format, result.score, result.hearingImpaired)
                        save({ repo.download(request) }) {
                            open(SubtitlePage.Tools, "Downloaded. Reload tracks to select the new subtitle.")
                        }
                    }
                })
            }
            SubtitlePage.Sources -> session.plan.subtitle.inventory.forEach { track ->
                val label = track.label ?: LanguageNames.displayName(track.language)
                add(TvOption("$label    ·    ${track.source}") {
                    start(SubtitleAiJobKind.Translate, track.combinedIndex, track.language, "Translate $label to $name")
                })
            }
            SubtitlePage.Audio -> {
                val audio = session.version.audioTracks.orEmpty().map { it.language }.ifEmpty { listOf(null) }
                audio.forEachIndexed { index, source ->
                    val label = "Track ${index + 1}" + source?.takeUnless { it.isBlank() || it == "und" }
                        ?.let { "    ·    ${LanguageNames.displayName(it)}" }.orEmpty()
                    add(TvOption("Transcribe    ·    $label") {
                        start(SubtitleAiJobKind.Transcribe, index, source, "Transcribe $label")
                    })
                    if (ai.enabled) add(TvOption("Transcribe and translate to $name    ·    $label") {
                        start(SubtitleAiJobKind.TranscribeTranslate, index, source, "Transcribe $label and translate to $name")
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
                    val progress = job.progressMessage.ifBlank { "${(job.progress * 100).toInt()}%" }
                    add(TvOption("$kind    ·    ${job.status}    $progress") {
                        if (!job.isTerminal) prompt = TvOption("Cancel this ${kind.lowercase()} job?") {
                            save({ repo.cancelJob(job.id) }) { hint = "Refreshing jobs…" }
                        } else hint = job.errorMessage ?: "Reload tracks to check for new subtitles."
                    })
                }
                add(reload)
            }
            SubtitlePage.Timing -> {
                timings.forEach { track ->
                    val label = track.label.ifBlank { LanguageNames.displayName(track.language) }
                    val status = track.sync?.status ?: "${track.timing.offsetMs} ms"
                    add(TvOption("$label    ·    $status") {
                        if (track.sync?.inProgress != true) prompt = TvOption("Sync $label for everyone?") {
                            save({ repo.startSync(file, track.key) }) { hint = "Checking sync…" }
                        }
                    })
                    if (!track.timing.isIdentity && track.sync?.inProgress != true) {
                        add(TvOption("Reset timing    ·    $label") {
                            prompt = TvOption("Reset $label for everyone?") {
                                save({ repo.resetTiming(file, track.key) }) { hint = "Refreshing timing…" }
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
                TvOptionList("Confirm", listOf(TvOption("Cancel", ::back), TvOption("Confirm", confirm.select)), ::back, confirm.label)
            } else {
                TvOptionList(page.title, options, ::back, hint.ifBlank { "{Select} Select     {Back} Back" }, error, saving)
            }
        }
    }
}
