package org.siloserver.silo.linux.platform

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.siloserver.silo.network.ANONYMOUS_USER_AGENT
import org.siloserver.silo.network.SiloJson
import org.siloserver.silo.network.api.DefaultServerIdentityApi

// Both discovery and SiloCast use a physical LAN, never VPNs or container
// bridges. Keep the rig isolated even when the laptop is on a real network.
internal fun lanAddress(): InetAddress? {
    if (System.getenv("SCIOPTICON_RIG_TRACE") == "1") return InetAddress.getByName("127.0.0.1")
    return NetworkInterface.networkInterfaces().use { interfaces ->
        interfaces.filter { it.isUp && it.supportsMulticast() && Files.exists(Path.of("/sys/class/net", it.name, "device")) }
            .flatMap { it.inetAddresses() }
            .filter { it is Inet4Address && (it.isSiteLocalAddress || it.isLinkLocalAddress) }
            .findFirst().orElse(null)
    }
}

internal data class NearbyServer(val id: String, val name: String, val url: String)

// Only probe numeric addresses on this link. A DNS-SD answer can name
// arbitrary addresses, including services private to this computer.
private fun InterfaceAddress.onLink(target: InetAddress): Boolean {
    if (address.isLoopbackAddress) return target == address
    if (target.isAnyLocalAddress || target.isLoopbackAddress || target.isMulticastAddress ||
        target is Inet6Address && (target.isLinkLocalAddress || target.isIPv4CompatibleAddress)) return false
    val local = address.address
    val remote = target.address
    val bits = networkPrefixLength.toInt()
    if (local.size != remote.size || bits !in 1..local.size * 8) return false
    return (0 until bits).all { bit ->
        val mask = 1 shl (7 - bit % 8)
        (local[bit / 8].toInt() xor remote[bit / 8].toInt()) and mask == 0
    }
}

internal object ServerDiscovery {
    private const val TYPE = "_silo._tcp.local."
    private const val LIMIT = 64L * 1024
    private val probes = Dispatchers.IO.limitedParallelism(4)
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun find(): List<NearbyServer> = try {
        withTimeoutOrNull(12_000) { browse() }.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun browse(): List<NearbyServer> = withContext(Dispatchers.IO) {
        val local = lanAddress() ?: return@withContext emptyList()
        val links = NetworkInterface.getByInetAddress(local)?.interfaceAddresses ?: return@withContext emptyList()
        val records = JmDNS.create(local, "Sciopticon").use { it.list(TYPE, 3_000) }
        records.take(16).map { record ->
            async(probes) { confirm(record, links) }
        }.awaitAll().filterNotNull().sortedBy { it.url }.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    private suspend fun confirm(record: ServiceInfo, links: List<InterfaceAddress>): NearbyServer? {
        val key = record.propertyNames.asSequence().firstOrNull { it.equals("id", ignoreCase = true) } ?: return null
        val id = record.getPropertyBytes(key)?.decodeToString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (record.port !in 1..65535) return null
        val addresses = record.inetAddresses.filter { address -> links.any { it.onLink(address) } }
            .distinct().sortedBy { it !is Inet4Address }
        for (address in addresses.take(4)) {
            currentCoroutineContext().ensureActive()
            val host = if (address is Inet6Address) "[${address.hostAddress.substringBefore('%')}]" else address.hostAddress
            val url = "http://$host:${record.port}"
            if (read(url + DefaultServerIdentityApi.IDENTITY_PATH, "server_id") != id) continue
            currentCoroutineContext().ensureActive()
            val name = read("$url/api/v2/theme/branding", "server_name") ?: record.name.trim().ifEmpty { "Silo" }
            return NearbyServer(id, name.lineSequence().first().take(80), url)
        }
        return null
    }

    // A bare host may be a Silo HTTP listener. Probe only the public identity
    // route; never send the user's path, setup request or credentials here.
    suspend fun findHttpOrigin(host: String, port: Int): String? = withContext(probes) {
        val candidates = if (port == -1) listOf("http://$host", "http://$host:8090")
            else listOf("http://$host:$port")
        candidates.firstOrNull {
            currentCoroutineContext().ensureActive()
            read(it + DefaultServerIdentityApi.IDENTITY_PATH, "server_id") != null
        }
    }

    // A separate client sends no session headers, cookies or device metadata.
    private fun read(url: String, key: String): String? = try {
        val request = Request.Builder().url(url).header("User-Agent", ANONYMOUS_USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body ?: return@use null
            if (body.contentLength() > LIMIT || body.source().request(LIMIT + 1)) return@use null
            val json = SiloJson.parseToJsonElement(body.bytes().decodeToString()) as? JsonObject
            (json?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        }
    } catch (_: Exception) {
        null
    }
}
