package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.TrailerRailEntry
import org.siloserver.silo.model.catalog.trailerRailEntries
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.apiv2.TrailerRefresh
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.network.isAccessRefusal
import kotlin.time.TimeSource

internal fun ItemDetail.playableExtras() = trailerRailEntries(this).filter { entry ->
    when (entry) {
        is TrailerRailEntry.Local -> entry.extra.contentId.isNotBlank()
        is TrailerRailEntry.Remote -> entry.video.siteKey.matches(Regex("[A-Za-z0-9_-]{11}"))
    }
}

private fun ApiResult<*>.failure(): String = when {
    this is ApiResult.Error && code == 429 -> "Too many searches. Try again later."
    isAccessRefusal() || this is ApiResult.Error && (code == 401 || error == "identity_changed") ->
        "Trailer search is unavailable for this profile."
    else -> "Couldn't confirm the search. Check the title again later."
}

@Composable
internal fun FindTrailers(
    app: SiloAppState, item: ItemDetail, libraryId: Int?, owner: AuthScopeSnapshot, back: () -> Unit,
) {
    var message by remember { mutableStateOf("Looking for trailers…") }
    // Only entering this view submits work. Back cancels the waits and all subsequent reads.
    LaunchedEffect(owner, item.contentId) {
        val catalog = app.catalogRepository
        val receipt = catalog.refreshTrailers(item.contentId, owner)
        app.trace("trailer-refresh:${receipt.getOrNull() ?: "failed"}")
        message = when (receipt.getOrNull()) {
            TrailerRefresh.Cooldown -> "Silo recently searched for this title. Try again later."
            TrailerRefresh.Disabled -> "Trailer search is disabled on this server."
            null -> receipt.failure()
            TrailerRefresh.Queued -> {
                val keys = item.playableExtras().mapTo(mutableSetOf()) { it.key }
                val start = TimeSource.Monotonic.markNow()
                var last: ItemDetail? = null
                var stable = 0
                withTimeoutOrNull(120_000L) {
                    while (true) {
                        delay(3_000)
                        val previous = last
                        last = null
                        val result = catalog.getTrailerDetail(item.contentId, libraryId, owner)
                        currentCoroutineContext().ensureActive()
                        if (result is ApiResult.Error && (result.isAccessRefusal() || result.code in listOf(0, 401, 429))) {
                            return@withTimeoutOrNull result.failure()
                        }
                        val fresh = result.getOrNull() ?: continue
                        if (fresh.type != item.type) return@withTimeoutOrNull "This title has changed."
                        val entries = fresh.playableExtras()
                        val first = entries.indexOfFirst { it.key !in keys }
                        if (first >= 0) {
                            app.navigate(AppRoute.Extras(libraryId, entries).apply { focus = first })
                            return@withTimeoutOrNull "Trailers and extras"
                        }
                        last = fresh
                        stable = if (previous?.videos == fresh.videos && previous?.extras == fresh.extras) stable + 1 else 0
                        if (stable >= 5 && start.elapsedNow().inWholeSeconds >= 60) break
                    }
                    null
                } ?: when {
                    last == null -> "Couldn't check for new trailers. Try again later."
                    last?.videos.orEmpty().any { it !in item.videos.orEmpty() } -> "No new trailers are playable here."
                    else -> "No new trailers found."
                }
            }
        }
    }
    TvOptionList("Find trailers", listOf(TvOption("Return to title options", back)), back,
        hint = "$message\n\n{Back} Title options")
}
