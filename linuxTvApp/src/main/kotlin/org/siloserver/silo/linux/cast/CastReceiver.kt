package org.siloserver.silo.linux.cast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.cast.SiloCastCloseReason
import org.siloserver.silo.cast.SiloCastError
import org.siloserver.silo.cast.SiloCastFeature
import org.siloserver.silo.cast.SiloCastHandoffCancel
import org.siloserver.silo.cast.SiloCastHandoffCancelReason
import org.siloserver.silo.cast.SiloCastHello
import org.siloserver.silo.cast.SiloCastMessage as Message
import org.siloserver.silo.cast.SiloCastPeerRole
import org.siloserver.silo.cast.SiloCastProtocol
import org.siloserver.silo.linux.platform.lanAddress
import org.siloserver.silo.network.DesktopServerRegistry
import java.io.IOException
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

private fun SiloCastHello.record() = buildMap {
    put("v", SiloCastProtocol.version.toString())
    put("id", deviceId)
    put("name", deviceName)
    put("playing", "1")
    serverId?.let { put("server", it) }
    serverIdentity?.let { put("serverIdentity", it) }
}

internal suspend fun listenForPhone(
    remote: VideoRemote,
    hello: SiloCastHello,
    resolveIdentity: suspend () -> String?,
) = withContext(Dispatchers.IO) {
    // Android shows an empty picker after eight seconds, also the identity
    // probe's timeout. Advertise the URL match first if verification is slow.
    val identity = async { resolveIdentity() }
    val current = AtomicReference(hello.copy(serverIdentity = withTimeoutOrNull(1_000) { identity.await() }))
    val name = "SiloCast-${hello.deviceId.take(8)}"
    // A Deck may resume on a different Wi-Fi network mid-video.
    flow {
        while (currentCoroutineContext().isActive) {
            emit(try { lanAddress() } catch (_: SocketException) { null })
            delay(5_000)
        }
    }.distinctUntilChanged().collectLatest { address ->
        if (address == null) {
            withContext(Dispatchers.Main) { remote.status = DiscoveryStatus.NoNetwork }
            return@collectLatest
        }
        while (currentCoroutineContext().isActive) {
            try {
                ServerSocket(0, 1, address).use { server ->
                    JmDNS.create(address, name).use { dns ->
                        val snapshot = current.get()
                        val service = ServiceInfo.create("${SiloCastProtocol.serviceType}.local.", name,
                            server.localPort, 0, 0, snapshot.record())
                        dns.registerService(service)
                        remote.trace("listening:${server.localPort}")
                        withContext(Dispatchers.Main) { remote.status = DiscoveryStatus.On }
                        coroutineScope {
                            if (snapshot.serverIdentity == null) launch {
                                val id = identity.await() ?: return@launch
                                val verified = hello.copy(serverIdentity = id)
                                current.set(verified)
                                service.setText(verified.record())
                                remote.trace("identity")
                            }
                            acceptPhones(server, remote, current)
                        }
                    }
                }
            } catch (error: IOException) {
                remote.trace("retry:${error.javaClass.simpleName}")
                withContext(Dispatchers.Main) { remote.status = DiscoveryStatus.Retrying }
            } finally {
                remote.trace("stopped")
            }
            delay(5_000)
        }
    }
}

private suspend fun acceptPhones(server: ServerSocket, remote: VideoRemote, current: AtomicReference<SiloCastHello>) {
    server.soTimeout = 500
    while (currentCoroutineContext().isActive) {
        val socket = try {
            server.accept()
        } catch (_: SocketTimeoutException) {
            continue
        }
        socket.use {
            try {
                val tls = CastTransport(it)
                tls.serve { controlSession(tls, current.get(), remote) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                // A closed phone, failed handshake or invalid frame only ends this connection.
                remote.trace("closed:${e.javaClass.simpleName}")
            }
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
