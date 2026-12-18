package org.siloserver.silo.linux.cast

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import org.siloserver.silo.cast.SiloCastFeature
import org.siloserver.silo.cast.SiloCastHello
import org.siloserver.silo.cast.SiloCastPeerRole
import org.siloserver.silo.cast.SiloCastProtocol
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.MpvVideoEngine
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import java.util.UUID

internal class Phone(name: String) {
    val name = name.filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim().take(48).ifBlank { "Phone" }
    @Volatile var allowed: Boolean? = null
}

internal enum class DiscoveryStatus(val label: String) {
    Starting("Starting…"), On("On"), NoNetwork("No local network"), Retrying("Retrying…"), Unavailable("Unavailable")
}

// Only the UI thread touches the current player or grants a connection.
// Playback plans and episodes can change without dropping the approved phone.
internal class VideoRemote(private val app: SiloAppState, private val key: String) {
    var enabled by mutableStateOf(app.preferences.getBoolean(key, default = true))
        private set
    var status by mutableStateOf(DiscoveryStatus.Starting)
    var pending by mutableStateOf<Phone?>(null)
        private set
    var connected by mutableStateOf<Phone?>(null)
        private set
    var player: RemotePlayer? = null
    var available by mutableStateOf(false)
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
internal fun rememberVideoRemote(app: SiloAppState): VideoRemote? {
    val server by app.serverRegistry.activeEntry.collectAsState()
    val entry = server ?: return null
    val profile = app.activeProfile ?: return null
    val key = "remote:${entry.id}:${entry.accountId}:${profile.id}"
    val remote = remember(key) { VideoRemote(app, key) }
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
