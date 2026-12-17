package org.siloserver.silo.linux.cast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.cast.SiloCastCloseReason
import org.siloserver.silo.cast.SiloCastError
import org.siloserver.silo.cast.SiloCastFeature
import org.siloserver.silo.cast.SiloCastHandoffCancel
import org.siloserver.silo.cast.SiloCastHandoffCancelReason
import org.siloserver.silo.cast.SiloCastHello
import org.siloserver.silo.cast.SiloCastMessage as Message
import org.siloserver.silo.cast.SiloCastPeerRole
import org.siloserver.silo.cast.SiloCastProtocol
import org.siloserver.silo.network.DesktopServerRegistry
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

// Bind to the Deck's LAN interface, never the wildcard address, VPNs or
// container bridges. A rig run must never advertise on the real network.
private fun lanAddress(): InetAddress? {
    if (System.getenv("SILO_RIG_TRACE") == "1") return InetAddress.getByName("127.0.0.1")
    return NetworkInterface.networkInterfaces().use { interfaces ->
        interfaces.filter { it.isUp && it.supportsMulticast() && Files.exists(Path.of("/sys/class/net", it.name, "device")) }
            .flatMap { it.inetAddresses() }
            .filter { it is Inet4Address && (it.isSiteLocalAddress || it.isLinkLocalAddress) }
            .findFirst().orElse(null)
    }
}

internal suspend fun listenForPhone(remote: VideoRemote, hello: SiloCastHello) = withContext(Dispatchers.IO) {
    val record = buildMap {
        put("v", SiloCastProtocol.version.toString())
        put("id", hello.deviceId)
        put("name", hello.deviceName)
        put("playing", "1")
        hello.serverId?.let { put("server", it) }
        hello.serverIdentity?.let { put("serverIdentity", it) }
    }
    val name = "SiloCast-${hello.deviceId.take(8)}"
    // A Deck may resume on a different Wi-Fi network mid-video.
    flow {
        while (currentCoroutineContext().isActive) {
            emit(try { lanAddress() } catch (_: SocketException) { null })
            delay(5_000)
        }
    }.distinctUntilChanged().collectLatest { address ->
        if (address == null) {
            withContext(Dispatchers.Main) { remote.status = "No local network" }
            return@collectLatest
        }
        try {
            ServerSocket(0, 1, address).use { server ->
                server.soTimeout = 500
                JmDNS.create(address, name).use { dns ->
                    val type = "${SiloCastProtocol.serviceType}.local."
                    dns.registerService(ServiceInfo.create(type, name, server.localPort, 0, 0, record))
                    remote.trace("listening:${server.localPort}")
                    withContext(Dispatchers.Main) { remote.status = "On" }
                    while (currentCoroutineContext().isActive) {
                        val socket = try {
                            server.accept()
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        socket.use {
                            try {
                                val tls = CastTransport(it)
                                tls.serve { controlSession(tls, hello, remote) }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (e: Exception) {
                                // A closed phone, failed handshake or invalid frame only ends this connection.
                                remote.trace("closed:${e.javaClass.simpleName}")
                            }
                        }
                    }
                }
            }
        } finally {
            remote.trace("stopped")
        }
    }
}

private fun nowMs() = System.nanoTime() / 1_000_000L

private suspend fun controlSession(tls: CastTransport, hello: SiloCastHello, remote: VideoRemote) {
    val deadline = nowMs() + 10_000
    while (!tls.connected && currentCoroutineContext().isActive && nowMs() < deadline) {
        tls.readRecords(500)
    }
    if (!tls.connected) return
    tls.send(Message.Hello(hello))
    var phone: Phone? = null
    var supportsReason = false
    var closeReason: String? = null
    var lastPong = nowMs()
    var nextPing = lastPong + 3_000
    var nextState = 0L
    var expires = lastPong + 5_000
    var budgetStart = lastPong
    var frames = 0

    fun errorReply(code: String, text: String) = tls.send(Message.Error(SiloCastError(code, text)))

    try {
        while (currentCoroutineContext().isActive && closeReason == null) {
            val now = nowMs()
            val active = phone?.allowed == true
            if (phone?.allowed == false || !active && now >= expires || now - lastPong > 12_000) break
            if (now >= nextPing) {
                tls.send(Message.Ping())
                nextPing = now + 3_000
            }
            if (active && now >= nextState) {
                val state = withContext(Dispatchers.Main) { remote.player?.state() }
                if (state != null) tls.send(Message.State(state))
                nextState = now + 500
            }
            tls.receive(250) { message ->
                if (closeReason != null) return@receive
                if (message.v != SiloCastProtocol.version) {
                    errorReply("unsupported_version", "This receiver uses SiloCast v2.")
                    closeReason = SiloCastCloseReason.Unauthorized
                    return@receive
                }
                if (nowMs() - budgetStart >= 1_000) {
                    frames = 0
                    budgetStart = nowMs()
                }
                if (++frames > 90) {
                    errorReply("rate_limited", "Too many remote commands.")
                    closeReason = SiloCastCloseReason.Timeout
                    return@receive
                }
                when (message) {
                    is Message.Close -> closeReason = SiloCastCloseReason.TvDisconnected
                    is Message.Ping -> tls.send(Message.Pong())
                    is Message.Pong -> lastPong = nowMs()
                    is Message.Hello -> {
                        val peer = message.hello
                        supportsReason = SiloCastFeature.CloseReason in peer.features.orEmpty()
                        if (phone != null || peer.role != SiloCastPeerRole.Phone ||
                            SiloCastProtocol.negotiatedVersion(peer.supportedVersions) == null ||
                            !DesktopServerRegistry.serversMatch(peer.serverId, peer.serverIdentity, hello.serverId, hello.serverIdentity)
                        ) {
                            errorReply("unauthorized", "Connect to the same Silo server as Sciopticon.")
                            closeReason = SiloCastCloseReason.Unauthorized
                        } else {
                            val request = Phone(peer.deviceName)
                            phone = request
                            expires = nowMs() + 30_000
                            if (peer.passive != true) withContext(Dispatchers.Main) { remote.request(request) }
                        }
                    }
                    is Message.Presence -> {
                        val request = phone
                        if (!message.presence.passive && request != null && request.allowed == null) {
                            withContext(Dispatchers.Main) { remote.request(request) }
                        }
                    }
                    is Message.Control -> {
                        if (phone?.allowed != true) {
                            errorReply("unauthorized", "Approve Remote Control on the Deck first.")
                        } else {
                            val applied = withContext(Dispatchers.Main) {
                                remote.enabled && remote.available && remote.connected === phone &&
                                    remote.player?.control(message.control) == true
                            }
                            if (applied != true) errorReply("command_failed", "That control isn't available right now.")
                            nextState = 0L
                        }
                    }
                    is Message.HandoffOffer -> tls.send(Message.HandoffCancel(SiloCastHandoffCancel(
                        message.handoffOffer.requestId, SiloCastHandoffCancelReason.HandoffFailed,
                        "Start a video on the Deck, then use Remote Control.",
                    )))
                    is Message.Launch -> errorReply("unauthorized", "Start the video on the Deck.")
                    else -> Unit
                }
            }
        }
    } finally {
        val reason = if (supportsReason) closeReason ?: SiloCastCloseReason.TvDisconnected else null
        runCatching { tls.send(Message.Close.withReason(reason)) }
        withContext(NonCancellable + Dispatchers.Main) { remote.disconnected(phone) }
    }
}
