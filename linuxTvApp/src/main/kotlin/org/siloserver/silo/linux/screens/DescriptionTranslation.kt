package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.metadata.DescriptionTranslationController
import org.siloserver.silo.metadata.DescriptionTranslationPhase
import org.siloserver.silo.model.catalog.hasMachineTranslatedOverview
import org.siloserver.silo.model.metadata.MetadataAiOnView
import org.siloserver.silo.network.AuthScopeSnapshot

internal fun String.markTranslation(fields: List<String>) =
    if (hasMachineTranslatedOverview(fields)) "Translated by AI  ·  $this" else this

/** Leave an in-progress job on its detail page when opening and closing More. */
@Composable
internal fun translationOption(
    app: SiloAppState,
    contentId: String?,
    target: String?,
    label: String,
    refresh: suspend (AuthScopeSnapshot?, String) -> String?,
): TvOption? {
    if (contentId.isNullOrBlank() || target.isNullOrBlank()) return null
    val status by app.translationFeature.status.collectAsState()
    if (status.onView == MetadataAiOnView.Off) return null
    val controller = remember(contentId, target) { DescriptionTranslationController(app.translations) { delay(it) } }
    val phase by controller.phase.collectAsState()
    var attempt by remember(controller) { mutableIntStateOf(0) }
    LaunchedEffect(controller, attempt, status.onView) {
        if (attempt == 0 && status.onView != MetadataAiOnView.Auto) return@LaunchedEffect
        controller.translate(contentId, target, { owner -> refresh(owner, target) }, {
            app.trace("description-translated:$target")
        })
    }
    val title = when (phase) {
        DescriptionTranslationPhase.Idle -> "$label    ·    ${language(target)}"
        DescriptionTranslationPhase.Translating -> "Translating to ${language(target)}…"
        DescriptionTranslationPhase.Failed -> "Translation failed    ·    Retry"
    }
    return TvOption(title) { if (phase != DescriptionTranslationPhase.Translating) attempt++ }
}
