package org.siloserver.silo.linux.platform

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.koin.dsl.module
import org.siloserver.silo.linux.ui.DesktopArtworkLayout
import org.siloserver.silo.model.settings.DesktopStrings
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.CleartextOriginConsent
import org.siloserver.silo.network.DesktopPreferences
import org.siloserver.silo.network.DesktopServerRegistry
import org.siloserver.silo.network.DesktopTokenManagerImpl
import org.siloserver.silo.network.DeviceMetadataProvider
import org.siloserver.silo.network.DurableLoginAuthorityProvider
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.SiloDeviceMetadata
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.api.WatchTogetherApi
import org.siloserver.silo.watchtogether.WatchPartyAvailabilityRepository
import org.siloserver.silo.network.apiv2.ApiV2Gate
import org.siloserver.silo.network.apiv2.MembershipV2Api
import org.siloserver.silo.network.apiv2.PlaybackV2Api
import org.siloserver.silo.repository.ArtworkLayout
import org.siloserver.silo.repository.PlaybackJournalEntry
import org.siloserver.silo.repository.PlaybackJournalStore
import org.siloserver.silo.repository.SequencedPlayback
import org.siloserver.silo.network.writePrivateFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

val SCIOPTICON_VERSION = DesktopDeviceMetadataProvider::class.java.getResourceAsStream("/VERSION")!!
    .bufferedReader().use { it.readText().trim() }

/** File-backed playback journal replacing the Android Room/SharedPreferences store. */
class DesktopPlaybackJournalStore(private val file: java.nio.file.Path) : PlaybackJournalStore {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun read(): List<PlaybackJournalEntry> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!Files.exists(file)) return@withContext emptyList()
            runCatching {
                json.decodeFromString<List<PlaybackJournalEntry>>(Files.readString(file))
            }.getOrElse { emptyList() }
        }
    }

    override suspend fun write(entries: List<PlaybackJournalEntry>) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                file.writePrivateFile { it.write(json.encodeToString(entries).toByteArray()) }
            }
        }
    }
}

/** The UI and Silo requests follow the same viewer, including during a switch. */
internal class DesktopLanguage {
    var choice by mutableStateOf<String?>(null)
    val strings by derivedStateOf { DesktopStrings.forLanguage(choice) }
}

internal class DesktopDeviceMetadataProvider(
    private val prefs: DesktopPreferences,
    private val language: DesktopLanguage,
) : DeviceMetadataProvider {
    override suspend fun current(): SiloDeviceMetadata {
        val deviceId = prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_DEVICE_ID, it).apply()
        }
        val os = System.getProperty("os.name")?.trim().orEmpty().ifBlank { "Linux" }
        val arch = System.getProperty("os.arch")?.trim().orEmpty()
        val model = listOf("Sciopticon", os, arch).filter { it.isNotBlank() }.distinct().joinToString(" ")
        return SiloDeviceMetadata(
            id = deviceId,
            name = model,
            platform = "linux",
            clientName = "Sciopticon",
            clientVersion = SCIOPTICON_VERSION,
            clientBuild = null,
            clientChannel = if (System.getProperty("jpackage.app-path") == null) "dev" else "release",
            // This is the TV application ported to Linux, so it keeps the TV
            // server-side profile-client scope while reporting a Linux device.
            clientFamily = "tv",
            acceptLanguage = language.strings.tag,
        )
    }

    private companion object {
        const val KEY_DEVICE_ID = "linux_device_id.v1"
    }
}

/**
 * Desktop replacements for the Android-only platform bindings.
 *
 * Loaded after sharedModules() so its ServerRegistry/TokenManager definitions
 * override the in-memory/placeholder types from the common modules.
 */

/** Minimal desktop first-write port: accepts watched/rating writes immediately. */
class DesktopUserItemStatePort(
    private val tokenManager: TokenManager,
) : org.siloserver.silo.repository.port.UserItemStatePort {
    private val sequence = java.util.concurrent.atomic.AtomicLong(0)

    override suspend fun beginPersonalWrite(
        command: org.siloserver.silo.repository.port.PersonalWrite,
    ): org.siloserver.silo.repository.port.PersonalWriteHandle? {
        val scope = tokenManager.snapshotCurrentScope() ?: return null
        return org.siloserver.silo.repository.port.PersonalWriteHandle(sequence.incrementAndGet(), scope, command)
    }

    override suspend fun recordWatched(contentId: String, watched: Boolean) =
        org.siloserver.silo.repository.port.OutboxHandle.NONE

    override suspend fun recordFavorite(contentId: String, favorite: Boolean) =
        org.siloserver.silo.repository.port.OutboxHandle.NONE

    override suspend fun recordRating(contentId: String, rating: Int?) =
        org.siloserver.silo.repository.port.OutboxHandle.NONE

    override suspend fun resolve(
        handle: org.siloserver.silo.repository.port.OutboxHandle,
        outcome: org.siloserver.silo.repository.port.WriteOutcome,
    ) = Unit
}

/** Desktop membership port: direct network writes with no offline queue. */
class DesktopMembershipPort(
    private val api: MembershipV2Api,
    private val authorities: DurableLoginAuthorityProvider,
) : org.siloserver.silo.repository.port.MembershipPort {
    private val sequence = java.util.concurrent.atomic.AtomicLong(0)

    override suspend fun captureAuthority(): org.siloserver.silo.network.DurableLoginAuthority? =
        authorities.snapshotDurableLoginAuthority()

    override suspend fun read(
        authority: org.siloserver.silo.network.DurableLoginAuthority,
        itemId: String,
        kind: org.siloserver.silo.repository.port.MembershipPort.Kind,
    ): ApiResult<Boolean> {
        val result = when (kind) {
            org.siloserver.silo.repository.port.MembershipPort.Kind.FAVORITE ->
                api.favorite(itemId, authority.scope)
            org.siloserver.silo.repository.port.MembershipPort.Kind.WATCHLIST ->
                api.watchlist(itemId, authority.scope)
            org.siloserver.silo.repository.port.MembershipPort.Kind.NOT_INTERESTED ->
                api.notInterested(itemId, authority.scope)
        }
        return when (result) {
            is ApiResult.Success -> ApiResult.Success(result.data != null)
            is ApiResult.Error -> result
            is ApiResult.NetworkError -> result
        }
    }

    override suspend fun pending(
        authority: org.siloserver.silo.network.DurableLoginAuthority,
        limit: Int,
    ): List<org.siloserver.silo.repository.port.MembershipPort.Command> = emptyList()

    override suspend fun hasLegacyQuarantine(): Boolean = false
    override suspend fun dispatch(limit: Int): List<org.siloserver.silo.repository.port.MembershipPort.Completion> = emptyList()
    override suspend fun readyCount(): Int = 0

    override suspend fun record(
        authority: org.siloserver.silo.network.DurableLoginAuthority,
        itemId: String,
        kind: org.siloserver.silo.repository.port.MembershipPort.Kind,
        present: Boolean,
    ): org.siloserver.silo.repository.port.MembershipPort.Command =
        org.siloserver.silo.repository.port.MembershipPort.Command(
            id = sequence.incrementAndGet(),
            authority = authority,
            itemId = itemId,
            kind = kind,
            present = present,
        )

    override suspend fun send(
        command: org.siloserver.silo.repository.port.MembershipPort.Command,
    ): org.siloserver.silo.repository.port.MembershipPort.Completion {
        val result = when (command.kind) {
            org.siloserver.silo.repository.port.MembershipPort.Kind.FAVORITE ->
                if (command.present) api.addFavorite(command.itemId, command.authority.scope)
                else api.removeFavorite(command.itemId, command.authority.scope)
            org.siloserver.silo.repository.port.MembershipPort.Kind.WATCHLIST ->
                if (command.present) api.addToWatchlist(command.itemId, command.authority.scope)
                else api.removeFromWatchlist(command.itemId, command.authority.scope)
            org.siloserver.silo.repository.port.MembershipPort.Kind.NOT_INTERESTED ->
                if (command.present) api.markNotInterested(command.itemId, command.authority.scope)
                else api.clearNotInterested(command.itemId, command.authority.scope)
        }
        return if (result is ApiResult.Success) {
            org.siloserver.silo.repository.port.MembershipPort.Completion(
                org.siloserver.silo.repository.port.MembershipPort.Disposition.ACKNOWLEDGED,
                true,
            )
        } else {
            org.siloserver.silo.repository.port.MembershipPort.Completion(
                org.siloserver.silo.repository.port.MembershipPort.Disposition.NEEDS_RECONCILIATION,
                false,
            )
        }
    }

    override suspend fun reconcile(
        command: org.siloserver.silo.repository.port.MembershipPort.Command,
    ): org.siloserver.silo.repository.port.MembershipPort.Completion {
        val current = read(command.authority, command.itemId, command.kind)
        return if (current is ApiResult.Success && current.data == command.present) {
            org.siloserver.silo.repository.port.MembershipPort.Completion(
                org.siloserver.silo.repository.port.MembershipPort.Disposition.RECONCILED,
                true,
            )
        } else if (current is ApiResult.Success) {
            // The read confirmed the write didn't stick. Only a fresh user action may retry it.
            org.siloserver.silo.repository.port.MembershipPort.Completion(
                org.siloserver.silo.repository.port.MembershipPort.Disposition.PAUSED,
                false,
            )
        } else {
            org.siloserver.silo.repository.port.MembershipPort.Completion(
                org.siloserver.silo.repository.port.MembershipPort.Disposition.NEEDS_RECONCILIATION,
                false,
            )
        }
    }

    override suspend fun projection(
        authority: org.siloserver.silo.network.DurableLoginAuthority,
        itemId: String,
        kind: org.siloserver.silo.repository.port.MembershipPort.Kind,
    ): org.siloserver.silo.repository.port.MembershipPort.Projection? = null
}

class DesktopCleartextConsent(private val prefs: DesktopPreferences) : CleartextOriginConsent {
    private fun key(origin: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(origin.toByteArray())
        return "approved_http_" + HexFormat.of().formatHex(digest)
    }

    override suspend fun isApproved(origin: String): Boolean = prefs.getBoolean(key(origin))

    fun approve(origin: String) {
        prefs.edit().putBoolean(key(origin), true).apply()
    }
}

fun desktopPlatformModule(paths: DesktopPaths) = module {
    single { DesktopArtworkLayout() }
    single<ArtworkLayout> { get<DesktopArtworkLayout>() }
    single(createdAtStart = true) { DesktopPreferences(paths.preferencesFile, preferencesKey(paths.preferencesFile)) }
    single { DesktopCleartextConsent(get()) }
    single<CleartextOriginConsent> { get<DesktopCleartextConsent>() }
    single<ServerRegistry> { DesktopServerRegistry(get(), get()) }
    single { DesktopTokenManagerImpl(get(), get(), get()) }
    single<TokenManager> { get<DesktopTokenManagerImpl>() }
    single<DurableLoginAuthorityProvider> { get<DesktopTokenManagerImpl>() }
    single { DesktopLanguage() }
    single<DeviceMetadataProvider> { DesktopDeviceMetadataProvider(get(), get()) }
    single<org.siloserver.silo.repository.port.HomeCachePort> { org.siloserver.silo.repository.port.NoOpHomeCachePort }
    single { DesktopUserItemStatePort(get()) }
    single<org.siloserver.silo.repository.port.UserItemStatePort> { get<DesktopUserItemStatePort>() }
    single { DesktopMembershipPort(get<MembershipV2Api>(), get()) }
    single<org.siloserver.silo.repository.port.MembershipPort> { get<DesktopMembershipPort>() }
    single<PlaybackJournalStore> { DesktopPlaybackJournalStore(paths.playbackJournalFile) }
    single { PlaybackV2Api(get<HttpClient>(), get<ApiV2Gate>()) }
    single {
        val api = get<WatchTogetherApi>()
        val playback = get<PlaybackV2Api>()
        val tokens = get<TokenManager>()
        WatchPartyAvailabilityRepository(
            roomCapabilities = api::capabilities,
            playbackCapabilities = { playback.capabilities(it) },
            authScopeProvider = { tokens.snapshotCurrentScope() },
        )
    }
    single {
        SequencedPlayback(
            api = get(),
            tokens = get(),
            authorities = get(),
            store = get(),
            log = { message -> System.err.println("[playback] " + message) },
            newId = { UUID.randomUUID().toString() },
        )
    }
}
