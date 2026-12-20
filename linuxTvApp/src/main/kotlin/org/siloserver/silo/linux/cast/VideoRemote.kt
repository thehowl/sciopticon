package org.siloserver.silo.linux.cast

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.cast.SiloCastError
import org.siloserver.silo.cast.SiloCastFeature
import org.siloserver.silo.cast.SiloCastHello
import org.siloserver.silo.cast.SiloCastPeerRole
import org.siloserver.silo.cast.SiloCastPlaybackRequest
import org.siloserver.silo.cast.SiloCastPlaybackState
import org.siloserver.silo.cast.SiloCastProtocol
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.DesktopPlaybackResult
import org.siloserver.silo.linux.playback.MpvVideoEngine
import org.siloserver.silo.linux.playback.PhoneLaunch
import org.siloserver.silo.linux.playback.VersionTracks
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.playback.startDesktopPlayback
import org.siloserver.silo.model.playback.combinedSubtitleSelectionIndexes
import org.siloserver.silo.model.playback.isUnplayableSubtitle
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.getOrNull
import java.util.UUID

internal class Phone(name: String) {
    val name = name.filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim().take(48).ifBlank { "Phone" }
    @Volatile var allowed: Boolean? = null
}

internal enum class DiscoveryStatus(val label: String) {
    Starting("Starting…"), On("On"), NoNetwork("No local network"), Retrying("Retrying…"), Unavailable("Unavailable")
}

private val idle = SiloCastPlaybackState(
    title = "Ready", isPlaying = false, isLoading = false, isBuffering = false, currentTime = 0.0, duration = 0.0,
    audioTracks = emptyList(), subtitleTracks = emptyList(), qualityOptions = emptyList(), activeQualityId = "auto",
    isQualitySwitching = false, playbackSpeed = 1.0, videoGravity = "fit", hdrEnabled = false,
    supportsVideoGravity = false, supportsHDRToggle = false, volume = 1.0, isMuted = false, hasNextEpisode = false,
)

// Only the UI thread touches the current player or grants a connection.
// Playback plans and episodes can change without dropping the approved phone.
internal class VideoRemote(private val app: SiloAppState, private val key: String, private val useMpv: Boolean) {
    var enabled by mutableStateOf(app.preferences.getBoolean(key, default = true))
        private set
    var status by mutableStateOf(DiscoveryStatus.Starting)
    var pending by mutableStateOf<Phone?>(null)
        private set
    var connected by mutableStateOf<Phone?>(null)
        private set
    var player: RemotePlayer? = null
    var opening by mutableStateOf(false)
        private set
    val waiting get() = app.route == AppRoute.ReceiveVideo
    var available by mutableStateOf(waiting && app.parties.session.room.value == null)
    var volume = 1.0
    var muted = false
    // Phone adjustments last through decoder changes and consecutive episodes.
    val positionOverride = mutableStateOf<SubtitlePositionPreset?>(null)
    private var selectedSpeed by mutableStateOf<Double?>(null)
    val speed get() = selectedSpeed ?: app.viewing.videoSpeed

    fun changeSpeed(engine: VideoEngine, rate: Double) {
        selectedSpeed = rate
        engine.setRate(rate.toFloat())
        app.trace("video-speed:$rate")
    }

    fun restore(engine: VideoEngine) {
        if (volume != 1.0 || muted) engine.setVolume(if (muted) 0.0 else volume)
        if (speed != 1.0) engine.setRate(speed.toFloat())
        if (engine is MpvVideoEngine) positionOverride.value?.let { engine.subtitlePosition = it }
    }

    fun trace(event: String) = app.trace("remote:$event")

    fun state(phone: Phone?) = if (!approved(phone)) null else player?.state() ?: idle.takeIf { waiting }

    fun approved(phone: Phone?) = enabled && available && phone?.allowed == true && connected === phone &&
        (waiting || app.route is AppRoute.Player) && app.parties.session.room.value == null

    // A phone can use only the Deck's existing account and active profile.
    // Never install a borrowed login or connect to a phone-supplied address.
    suspend fun launchOwner(phone: Phone, profileId: String): AuthScopeSnapshot? {
        val owner = app.catalogRepository.captureWatchAuthority() ?: return null
        return owner.takeIf {
            approved(phone) && it.credentialGenerationId == null && it.profileId == profileId &&
                it.serverId == app.serverRegistry.activeServerId.value && app.activeProfile?.id == profileId
        }
    }

    suspend fun launch(phone: Phone, owner: AuthScopeSnapshot, play: SiloCastPlaybackRequest): SiloCastError? {
        val route = app.route
        val current = player
        val connection = currentCoroutineContext()
        fun canReplace() = connection.isActive && approved(phone) && route === app.route && player === current &&
            (waiting || current?.ready == true) && app.activeProfile?.id == owner.profileId
        val busy = SiloCastError("launch_failed", "Finish the current action on the Deck and try again.")
        val missing = SiloCastError("launch_failed", "This video or track is unavailable on the Deck.")
        if (!canReplace()) return busy
        val position = if (play.startFromBeginning) 0.0 else play.resumePosition
        if (play.contentId.isBlank() || position != null && (!position.isFinite() || position < 0)) return missing
        val detail = withTimeoutOrNull(10_000) {
            app.catalogRepository.getWatchDetail(play.contentId, owner, play.libraryId, play.fileId).getOrNull()
        } ?: return missing
        if (detail.type !in setOf("movie", "episode") || detail.versions.isEmpty()) return missing
        val file = if (play.fileId != null) detail.versions.firstOrNull { it.fileId == play.fileId } ?: return missing
            else detail.versions.singleOrNull()
        val audio = play.audioTrackIndex
        val subtitle = play.subtitleTrackIndex
        val tracks = if (audio != null || subtitle != null) {
            if (file == null || audio != null && audio !in file.audioTracks.orEmpty().indices) return missing
            // Android sends the catalog position; playback numbers sidecars first.
            val combined = if (subtitle == null || subtitle == -1) subtitle else {
                val catalog = file.subtitleTracks.orEmpty()
                if (catalog.getOrNull(subtitle)?.isUnplayableSubtitle() != false) return missing
                combinedSubtitleSelectionIndexes(catalog)[subtitle]
            }
            VersionTracks(file, audio, combined)
        } else null
        if (!canReplace()) return busy
        val launch = PhoneLaunch(owner, play.pinsVersion == true)
        val pick = AppRoute.Player(play.contentId, play.libraryId, play.fileId, position, versionTracks = tracks,
            phoneLaunch = launch)
        // Keep playing until Silo accepts the replacement. The app owns the
        // start reply even if the viewer leaves or the phone disconnects.
        opening = true
        try {
            return app.scope.async {
                val result = startDesktopPlayback(app, pick, useMpv, detail)
                if (result !is DesktopPlaybackResult.Ready) {
                    return@async SiloCastError("launch_failed", "Silo couldn't start this video on the Deck.")
                }
                if (!app.catalogRepository.isWatchAuthorityCurrent(owner) || !canReplace()) {
                    app.stopPlayback(result.session.sessionId, null)
                    return@async busy
                }
                trace("launch")
                launch.prepared = result.session
                app.replace(pick)
                null
            }.await()
        } finally {
            opening = false
        }
    }

    fun toggle() {
        enabled = !enabled
        app.preferences.edit().putBoolean(key, enabled).apply()
        if (!enabled) revoke()
        status = DiscoveryStatus.Starting
        trace("enabled:$enabled")
    }

    fun revoke() {
        connected?.allowed = false
        pending?.allowed = false
        connected = null
        pending = null
    }

    fun request(phone: Phone) {
        if (!enabled || !available || pending === phone) return
        pending = phone
        trace("request")
    }

    fun answer(phone: Phone, allow: Boolean) {
        if (!available || pending !== phone) return
        pending = null
        phone.allowed = allow
        if (allow) connected = phone
        trace("approved:$allow")
    }

    fun disconnected(phone: Phone?) {
        if (phone == null) return
        if (pending === phone) pending = null
        if (connected === phone) connected = null
        trace("disconnected")
    }
}

@Composable
internal fun rememberVideoRemote(app: SiloAppState, useMpv: Boolean): VideoRemote? {
    val server by app.serverRegistry.activeEntry.collectAsState()
    val entry = server ?: return null
    val profile = app.activeProfile ?: return null
    val key = "remote:${entry.id}:${entry.accountId}:${profile.id}"
    val remote = remember(key, useMpv) { VideoRemote(app, key, useMpv) }
    if (remote.enabled && remote.available) {
        LaunchedEffect(remote) {
            try {
                val id = app.preferences.getString("cast_device_id") ?: UUID.randomUUID().toString().also {
                    app.preferences.edit().putString("cast_device_id", it).apply()
                }
                val hello = SiloCastHello(
                    role = SiloCastPeerRole.Tv,
                    deviceName = "Sciopticon",
                    deviceId = id,
                    serverId = entry.id,
                    supportedVersions = SiloCastProtocol.supportedVersions,
                    features = listOf(SiloCastFeature.CloseReason, SiloCastFeature.Presence),
                )
                listenForPhone(remote, hello) { app.serverIdentity.identityOf(entry) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                remote.status = DiscoveryStatus.Unavailable
                remote.trace("unavailable:${error.javaClass.simpleName}")
            }
        }
    }
    return remote
}
