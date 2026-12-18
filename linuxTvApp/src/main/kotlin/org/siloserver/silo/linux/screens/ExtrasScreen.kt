package org.siloserver.silo.linux.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.TrailerRailEntry
import org.siloserver.silo.model.catalog.trailerRailDurationLabel

@Composable
internal fun ExtrasScreen(app: SiloAppState, page: AppRoute.Extras) {
    val focus = remember { mutableIntStateOf(page.focus) }
    var remote by remember { mutableStateOf<TrailerRailEntry.Remote?>(null) }
    LaunchedEffect(page) { app.trace("title-extras:${page.entries.size}") }
    val trailer = remote
    if (trailer != null) {
        val url = "https://youtu.be/${trailer.video.siteKey}"
        RegisterTvInput { if (it == TvAction.Back || it == TvAction.Select) remote = null }
        OnboardingScaffold("Watch on YouTube", "Scan this code to watch on another device.") {
            Text(trailer.title.toDisplayString(), color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge, maxLines = 2)
            UrlQr(url)
            Text(url, color = TvColors.OnSurface)
            PromptText("{Back} Back to extras", color = TvColors.SecondaryText)
        }
        return
    }
    val choices = page.entries.mapIndexed { index, entry ->
        val title = entry.title.toDisplayString()
        val source = trailerRailDurationLabel(entry) ?: if (entry is TrailerRailEntry.Remote) "YouTube" else "Silo"
        TvOption("$title    ·    $source") {
            page.focus = index
            when (entry) {
                is TrailerRailEntry.Local -> app.openPlayer(entry.extra.contentId, page.libraryId,
                    fileId = entry.extra.fileId, startPosition = 0.0, titleHint = title)
                is TrailerRailEntry.Remote -> remote = entry
            }
        }
    }
    TvOptionList("Trailers and extras", choices, { app.back() },
        if (page.entries[focus.intValue] is TrailerRailEntry.Remote) "{Select} Show YouTube QR code     {Back} Back"
        else "{Select} Play     {Back} Back", focus = focus)
}
