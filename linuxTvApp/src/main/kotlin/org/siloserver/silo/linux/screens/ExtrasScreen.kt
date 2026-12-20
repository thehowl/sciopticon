package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.TrailerRailEntry
import org.siloserver.silo.model.catalog.trailerRailDurationLabel
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun TrailerRailEntry.sourceLabel() =
    trailerRailDurationLabel(this) ?: if (this is TrailerRailEntry.Remote) "YouTube" else "Silo"

internal fun SiloAppState.playExtra(entry: TrailerRailEntry.Local, libraryId: Int?) {
    openPlayer(entry.extra.contentId, libraryId, fileId = entry.extra.fileId, startPosition = 0.0,
        titleHint = entry.title.toDisplayString())
}

@Composable
internal fun ExtrasScreen(app: SiloAppState, page: AppRoute.Extras) {
    val focus = remember { mutableIntStateOf(page.focus) }
    var remote by remember { mutableStateOf<TrailerRailEntry.Remote?>(null) }
    LaunchedEffect(page) { app.trace("title-extras:${page.entries.size}") }
    val trailer = remote
    if (trailer != null) {
        YouTubeTrailer(app, trailer) { remote = null }
        return
    }
    val choices = page.entries.mapIndexed { index, entry ->
        TvOption("${entry.title.toDisplayString()}    ·    ${entry.sourceLabel()}") {
            page.focus = index
            when (entry) {
                is TrailerRailEntry.Local -> app.playExtra(entry, page.libraryId)
                is TrailerRailEntry.Remote -> remote = entry
            }
        }
    }
    TvOptionList("Trailers and extras", choices, { app.back() },
        if (page.entries[focus.intValue] is TrailerRailEntry.Remote) "{Select} YouTube options     {Back} Back"
        else "{Select} Play     {Back} Back", focus = focus)
}

@Composable
internal fun YouTubeTrailer(app: SiloAppState, trailer: TrailerRailEntry.Remote, back: () -> Unit) {
    val id = trailer.video.siteKey // playableExtras accepts only 11-character YouTube IDs.
    val url = "https://youtu.be/$id"
    var opening by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    RegisterTimedTvInput { action, held ->
        if (held == 0L) when (action) {
            TvAction.Select -> opening = true
            TvAction.Back -> back()
            else -> Unit
        }
    }
    if (opening) LaunchedEffect(id) {
        failed = runInterruptible(Dispatchers.IO) {
            try {
                val opener = ProcessBuilder("xdg-open", "https://www.youtube.com/watch?v=$id")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                opener.outputStream.close()
                // Some desktops keep xdg-open running for the life of the browser.
                opener.waitFor(3, TimeUnit.SECONDS) && opener.exitValue() != 0
            } catch (_: IOException) {
                true
            }
        }
        app.trace("trailer-open:${if (failed) "failed" else "requested"}")
        opening = false
    }
    val hint = if (failed) "Couldn’t open a browser. Try again or scan the code on another device."
        else "Open the trailer here or scan the code on another device."
    OnboardingScaffold("Watch on YouTube", hint) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            UrlQr(url)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(trailer.title.toDisplayString(), color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(url, color = TvColors.SecondaryText)
                TvActionButton(if (opening) "Opening…" else "{Select} Open in browser", focused = true) { opening = true }
                PromptText("{Back} Back to extras")
            }
        }
    }
}
