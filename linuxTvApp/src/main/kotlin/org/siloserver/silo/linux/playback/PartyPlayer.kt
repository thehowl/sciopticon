package org.siloserver.silo.linux.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.watchtogether.RoomPlaybackBinding
import org.siloserver.silo.watchtogether.RoomPlayerObservation
import org.siloserver.silo.watchtogether.RoomPlayerPort
import org.siloserver.silo.watchtogether.RoomPlayerState
import org.siloserver.silo.watchtogether.WatchPartyPlaybackContext
import kotlin.math.abs

/** Commands arrive on the UI scope. Only measured source times go back to the room. */
internal class PartyPlayer(
    private val app: SiloAppState,
    private val context: WatchPartyPlaybackContext,
    private val engine: VideoEngine,
    scope: CoroutineScope,
    private val seek: (Long) -> Unit,
) : RoomPlayerPort {
    override val observations = MutableStateFlow(RoomPlayerObservation())
    val binding = RoomPlaybackBinding(app.parties.rooms, this, scope, ::now, System::currentTimeMillis)
    var preparing = context.preparation != null
        private set
    private var playing = false
    private var seeking: Double? = null
    private var seekStarted = 0L
    private var toggleAfterSeek = false

    fun toggle() {
        // The room starts play at the position we send. A toggle immediately
        // after a seek must wait for the decoder to leave the old position.
        if (seeking != null || binding.pendingSeekSeconds.value != null) {
            toggleAfterSeek = !toggleAfterSeek
        } else {
            app.trace("party-toggle:${binding.requestPlayPause(playing)}")
        }
    }

    private fun now() = System.nanoTime() / 1_000_000L

    override fun seekTo(sourceSeconds: Double) {
        seeking = sourceSeconds
        seekStarted = now()
        // The binding checks readiness immediately after this call. The last
        // sample can be within the host's tolerance even before the seek lands.
        observations.value = observations.value.copy(seekPending = true)
        seek((sourceSeconds * 1000).toLong())
    }

    override fun setPlaying(playing: Boolean) {
        this.playing = playing
        if (playing) engine.resume() else engine.pause()
    }

    override fun setCorrectionRate(rate: Double?) = engine.setRate(rate?.toFloat() ?: 1f)

    // A cached duration estimate does not guarantee a seekable range.
    override fun isBuffered(sourceSeconds: Double) = false

    override suspend fun confirmPartyPlayback(sessionId: String): Boolean {
        if (observations.value.sessionId != sessionId) return false
        preparing = false
        return true
    }

    fun sample(sessionId: String, positionMs: Long, durationMs: Long, advancing: Boolean, state: RoomPlayerState) {
        val position = positionMs / 1000.0
        val time = now()
        seeking?.let {
            if (abs(it - position) < 1 || time - seekStarted > 3_000) {
                app.trace("party-landed:position_ms=$positionMs")
                seeking = null
            }
        }
        observations.value = RoomPlayerObservation(
            sessionId = sessionId,
            selectionRevision = context.selectionRevision,
            sourcePositionSeconds = position,
            durationSeconds = durationMs / 1000.0,
            playWhenReady = playing,
            isPlaying = advancing,
            state = state,
            seekPending = seeking != null,
            sampledAtMs = time,
            bufferedAheadSeconds = if (preparing) (engine as? MpvVideoEngine)?.bufferedAheadSeconds() else null,
            preparingParty = preparing,
        )
        if (toggleAfterSeek && seeking == null && binding.pendingSeekSeconds.value == null) {
            toggleAfterSeek = false
            toggle()
        }
    }
}
