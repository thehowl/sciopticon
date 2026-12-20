package org.siloserver.silo.linux.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.DesktopPreferences
import org.siloserver.silo.network.DurableLoginAuthorityProvider
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.repository.CatalogRepository
import org.siloserver.silo.repository.WatchTogetherRepository
import org.siloserver.silo.viewmodel.WatchPartyHubViewModel
import org.siloserver.silo.viewmodel.WatchPartyLobbyViewModel
import org.siloserver.silo.viewmodel.WatchPartyPickerViewModel
import org.siloserver.silo.watchtogether.RecentPartyOwner
import org.siloserver.silo.watchtogether.RecentWatchParties
import org.siloserver.silo.watchtogether.RecentWatchPartyStorage
import org.siloserver.silo.watchtogether.RoomSession
import org.siloserver.silo.watchtogether.WatchPartyAvailability
import org.siloserver.silo.watchtogether.WatchPartyAvailabilityRepository
import org.siloserver.silo.watchtogether.WatchPartyRecentsRecorder
import org.siloserver.silo.watchtogether.watchPartyHostingOffered

internal class DesktopParties(koin: Koin, private val scope: CoroutineScope) {
    private val preferences: DesktopPreferences = koin.get()
    private val authority: DurableLoginAuthorityProvider = koin.get()
    private val registry: ServerRegistry = koin.get()
    private val availability: WatchPartyAvailabilityRepository = koin.get()
    val rooms: WatchTogetherRepository = koin.get()
    val session: RoomSession = koin.get()
    private val recents = RecentWatchParties(
        storage = object : RecentWatchPartyStorage {
            override fun read() = preferences.getString("recent_party")
            override fun write(value: String?) { preferences.edit().putString("recent_party", value).apply() }
        },
        owner = {
            authority.snapshotDurableLoginAuthority()?.let { current ->
                current.scope.profileId?.takeIf { it.isNotBlank() }?.let {
                    RecentPartyOwner(current.scope.serverId, current.loginId, it)
                }
            }
        },
    )

    init {
        WatchPartyRecentsRecorder(recents, rooms.roomSnapshot, rooms.ended, scope, koin.get(), rooms.closedByThisDevice)
    }

    var enabled by mutableStateOf(preferences.getBoolean("watch_party", true))
        private set
    var access by mutableStateOf<WatchPartyAvailability?>(null)
        private set
    private var probe: Job? = null
    val available get() = enabled && access is WatchPartyAvailability.Available
    val canHost get() = available && watchPartyHostingOffered(access)

    fun refresh() {
        if (!enabled || session.room.value != null) return
        probe?.cancel()
        probe = scope.launch {
            val checked = availability.refresh(force = true)
            ensureActive()
            if (checked is WatchPartyAvailability.ProbeFailed) {
                access = checked
                return@launch
            }
            // The hub can also refresh this viewer's capabilities. Keep its
            // answer when returning to the profile menu or the title page.
            availability.availability.collect { result ->
                access = result
                if (!available && session.room.value != null) session.depart()
            }
        }
    }

    fun reset() {
        probe?.cancel()
        access = null
        scope.launch { availability.forget() }
    }

    fun toggle() {
        enabled = !enabled
        preferences.edit().putBoolean("watch_party", enabled).apply()
        if (enabled) refresh() else {
            session.depart()
            reset()
        }
    }

    fun hub() = WatchPartyHubViewModel(rooms, session, availability, recents) { server ->
        registry.activeEntry.value?.url?.trimEnd('/') == server.trimEnd('/')
    }

    fun lobby(roomId: String) = WatchPartyLobbyViewModel(roomId, rooms, session, availability)

    fun picker(catalog: CatalogRepository) = WatchPartyPickerViewModel(rooms, availability, catalog) { query ->
        when (val result = catalog.browse(query = query, limit = 30)) {
            is ApiResult.Success -> ApiResult.Success(result.data.items)
            is ApiResult.Error -> result
            is ApiResult.NetworkError -> result
        }
    }
}
