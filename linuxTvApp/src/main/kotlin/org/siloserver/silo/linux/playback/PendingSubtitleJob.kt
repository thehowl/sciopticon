package org.siloserver.silo.linux.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.model.subtitles.SubtitleAiJob
import org.siloserver.silo.model.subtitles.SubtitleAiJobStatus
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.repository.SubtitlesRepository
import org.siloserver.silo.repository.SubtitlesRepository.SubtitleJobOutcome

// Only the latest accepted submission can select a track. The jobs list may
// be stale or omit this job entirely, so follow its individual receipt.
internal class PendingSubtitleJob(private val sessionId: String, initial: SubtitleAiJob) {
    val id = initial.id
    private val fileId = initial.mediaFileId
    var progress by mutableStateOf(initial)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var focused by mutableStateOf(false)

    fun belongsTo(session: DesktopPlaybackSession) = sessionId == session.sessionId && fileId == session.sourceFileId

    suspend fun awaitDownload(
        repo: SubtitlesRepository, owner: AuthScopeSnapshot, available: (Int) -> Boolean,
    ): Int? {
        if (message != null) return null
        if (!progress.isTerminal) {
            val outcome = repo.pollJob(id, expectedScope = owner, expectedFile = fileId) { progress = it }
            if (outcome is SubtitleJobOutcome.Failed) {
                progress = progress.copy(status = SubtitleAiJobStatus.Failed, errorMessage = outcome.message)
            }
        }
        when (progress.status) {
            SubtitleAiJobStatus.Cancelled -> return null
            SubtitleAiJobStatus.Failed -> {
                message = progress.errorMessage?.takeIf(String::isNotBlank)?.let { "Subtitles failed: $it" }
                    ?: "Couldn't generate subtitles."
                return null
            }
        }
        val download = progress.resultSubtitleId
        if (download != null && withTimeoutOrNull(5_000) { snapshotFlow { available(download) }.first { it } } == true) {
            return download
        }
        message = "Subtitles saved. Choose Reload tracks in subtitle tools."
        return null
    }
}
