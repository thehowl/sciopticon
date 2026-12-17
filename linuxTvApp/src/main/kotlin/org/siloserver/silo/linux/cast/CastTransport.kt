package org.siloserver.silo.linux.cast

import org.bouncycastle.tls.BasicTlsPSKExternal
import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.PRFAlgorithm
import org.bouncycastle.tls.PSKTlsServer
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.TlsPSKExternal
import org.bouncycastle.tls.TlsPSKIdentityManager
import org.bouncycastle.tls.TlsServerProtocol
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import org.siloserver.silo.cast.SiloCastMessage
import org.siloserver.silo.pairing.PairingFrame
import org.siloserver.silo.pairing.PairingFrameBuffer
import kotlinx.serialization.json.Json
import java.io.EOFException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Vector
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// SiloCast v2 uses the same public PSK on every installation. It provides
// transport compatibility, not permission to control a player. Always ask locally.
private fun key() = "silo-cast-v1".encodeToByteArray()
private val identity = "silo-cast".encodeToByteArray()

private class CastServer(private val crypto: BcTlsCrypto) : PSKTlsServer(
    crypto,
    object : TlsPSKIdentityManager {
        override fun getHint(): ByteArray? = null
        override fun getPSK(id: ByteArray?): ByteArray? = if (identity.contentEquals(id)) key() else null
    },
) {
    override fun getCipherSuites() = intArrayOf(
        CipherSuite.TLS_AES_128_GCM_SHA256, CipherSuite.TLS_PSK_WITH_AES_128_GCM_SHA256,
    )
    override fun getSupportedVersions() = arrayOf(ProtocolVersion.TLSv13, ProtocolVersion.TLSv12)
    override fun getExternalPSK(identities: Vector<*>?): TlsPSKExternal =
        BasicTlsPSKExternal(identity, crypto.createSecret(key()), PRFAlgorithm.tls13_hkdf_sha256)
}

// Keep all TLS operations on the session's IO coroutine. Feed only the bytes
// actually received, so incomplete TLS records never block heartbeats or state.
internal class CastTransport(private val socket: Socket) {
    private val tls = TlsServerProtocol()
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    private val buffer = ByteArray(32 * 1024)
    private val frames = PairingFrameBuffer(MAX_FRAME)
    private val json = Json { ignoreUnknownKeys = true }

    init {
        socket.tcpNoDelay = true
        tls.accept(CastServer(BcTlsCrypto(SecureRandom())))
    }

    val connected get() = tls.isConnected

    // soTimeout bounds reads only. A peer that stops reading must not keep
    // the receiver alive when playback stops or monopolize its single slot.
    @Volatile private var writingSince = 0L

    suspend fun serve(session: suspend () -> Unit) = coroutineScope {
        val watchdog = launch {
            try {
                while (isActive) {
                    delay(1_000)
                    val start = writingSince
                    if (start != 0L && System.nanoTime() - start > 5_000_000_000L) break
                }
            } finally {
                socket.close()
            }
        }
        try {
            session()
        } finally {
            watchdog.cancel()
        }
    }

    fun readRecords(timeoutMs: Int) {
        socket.soTimeout = timeoutMs
        val count = try {
            input.read(buffer)
        } catch (_: SocketTimeoutException) {
            return
        }
        if (count < 0) throw EOFException()
        tls.offerInput(buffer, 0, count)
        flush()
        if (tls.isClosed) throw EOFException()
    }

    suspend fun receive(timeoutMs: Int, onFrame: suspend (SiloCastMessage) -> Unit) {
        // The last handshake record and the phone's hello can arrive together.
        if (tls.availableInputBytes == 0) readRecords(timeoutMs)
        while (tls.availableInputBytes > 0) {
            val read = tls.readInput(buffer, 0, buffer.size)
            for (frame in frames.append(buffer.copyOf(read))) {
                val message = SiloCastMessage.decodeOrNull(json, frame.decodeToString()) ?: continue
                onFrame(message)
            }
        }
    }

    fun send(message: SiloCastMessage) {
        val payload = json.encodeToString(SiloCastMessage.serializer(), message).encodeToByteArray()
        val frame = PairingFrame.encode(payload, MAX_FRAME)
        tls.writeApplicationData(frame, 0, frame.size)
        flush()
    }

    private fun flush() {
        while (tls.availableOutputBytes > 0) {
            val count = tls.readOutput(buffer, 0, buffer.size)
            writingSince = System.nanoTime()
            output.write(buffer, 0, count)
            writingSince = 0L
        }
    }

    private companion object {
        const val MAX_FRAME = 1024 * 1024
    }
}
