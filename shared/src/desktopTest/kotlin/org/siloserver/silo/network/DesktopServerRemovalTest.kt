package org.siloserver.silo.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.siloserver.silo.network.api.AuthApi
import org.siloserver.silo.network.apiv2.ApiV2Gate
import org.siloserver.silo.repository.AuthRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopServerRemovalTest {
    private val registry = DesktopServerRegistry(DesktopPreferences(Path.of("unused"), null))

    private suspend fun save(server: String, user: String) = registry.commitAccountReplacement(
        serverId = server, reauthAccountId = null, serverUserId = user, username = user,
        profileId = null, profileToken = null, accessToken = "access", refreshToken = "refresh",
        expiryEpochMs = 0, lifetimeMs = 0,
    ).accountId

    @Test
    fun anotherLoginSavedDuringLogoutPreventsServerRemoval() = runTest {
        val server = registry.addOrUpdate("https://home.example")
        val account = save(server, "one")
        val tokens = object : TokenManager by TokenManagerImpl() {
            override suspend fun captureAccountSessionExpectation() =
                AccountSessionExpectation(1, server, "https://home.example")
        }
        var requests = 0
        val client = HttpClient(MockEngine { request ->
            requests++
            assertEquals(account, request.attributes[AuthScopeAttributeKey].accountId)
            save(server, "two")
            respond("", HttpStatusCode.NoContent)
        })
        try {
            val auth = AuthRepository(AuthApi(client, ApiV2Gate.Unrestricted), tokens, registry)
            assertFalse(auth.signOutAccount(server, account, removeServer = true))
            assertEquals(setOf("one", "two"), registry.accounts.value.map { it.username }.toSet())
            assertFalse(auth.signOutAccount(server, account, removeServer = true))
            assertEquals(1, requests)
        } finally {
            client.close()
        }
    }

    @Test
    fun removingAnInactiveServerRequiresItsExactLoginAndLeavesTheViewerAlone() = runTest {
        val first = registry.addOrUpdate("https://first.example")
        val inactive = save(first, "one")
        val second = registry.addOrUpdate("https://second.example")
        val active = save(second, "two")
        assertFalse(registry.removeIfOnlyAccount(first, active))
        assertTrue(registry.removeIfOnlyAccount(first, inactive))
        assertEquals(second, registry.entries.value.single().id)
        assertEquals(active, registry.activeAccountId.value)
    }
}
