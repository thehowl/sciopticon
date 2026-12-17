package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.model.feature.ShuffleStart
import org.siloserver.silo.model.shuffle.ShuffleCapability
import org.siloserver.silo.model.shuffle.ShuffleScopeKind

@Composable
internal fun rememberShuffle(app: SiloAppState): StartShuffle {
    val capability by app.shuffles.capability.collectAsState()
    val scope = rememberCoroutineScope()
    return remember(capability) { StartShuffle(app, scope, capability) }
}

internal class StartShuffle(
    private val app: SiloAppState,
    private val scope: CoroutineScope,
    private val capability: ShuffleCapability,
) {
    var starting by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun supports(kind: ShuffleScopeKind) = capability.supports(kind)

    fun play(kind: ShuffleScopeKind, id: String, library: Int?) {
        if (starting || !supports(kind)) return
        starting = true
        error = null
        scope.launch {
            when (val result = app.shuffles.start(kind, id)) {
                is ShuffleStart.Failed -> error = result.message
                is ShuffleStart.Started -> {
                    val shuffle = result.shuffle
                    app.trace("shuffle-start:${kind.wire}")
                    app.navigate(AppRoute.Player(shuffle.current.contentId, library, startPosition = 0.0,
                        titleHint = shuffle.current.title, shuffle = app.shuffles.playback(shuffle.id)))
                }
            }
            starting = false
        }
    }
}
