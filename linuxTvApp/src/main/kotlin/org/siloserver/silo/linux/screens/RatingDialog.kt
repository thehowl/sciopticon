package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.network.ApiResult

private val StarGold = Color(0xFFFFCC62)

private fun starCount(score: Int): String = if (score % 2 == 0) "${score / 2}" else "${score / 2}.5"

private fun starFill(score: Int, star: Int): Float = (score / 2f - (star - 1)).coerceIn(0f, 1f)

@Composable
internal fun RatingStars(score: Int?, focused: Boolean) {
    val description = if (score == null) "Rate this title" else "Your rating: ${starCount(score)} out of 5. Change rating"
    Row(Modifier.semantics { contentDescription = description }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (star in 1..5) {
            val fill = starFill(score ?: 0, star)
            val tint = when {
                focused -> TvColors.FocusedContent
                fill > 0f -> StarGold
                else -> TvColors.SecondaryText
            }
            MediaIcon(MediaGlyph.Star, tint, Modifier.size(24.dp), fill = fill)
        }
    }
}

@Composable
internal fun RatingDialog(
    app: SiloAppState,
    item: ItemDetail,
    onSaved: (Int?) -> Unit,
    onBack: () -> Unit,
) {
    var score by remember { mutableStateOf(item.userRating ?: 0) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save(value: Int?) {
        if (saving) return
        if (value == item.userRating) return onBack()
        saving = true
        error = null
        val repository = app.personalDataRepository
        val intent = repository.beginRating(item.contentId, value)
        app.scope.launch {
            val result = repository.performPersonalWrite(intent)
            saving = false
            if (!repository.isCurrent(intent)) return@launch onBack()
            if (result is ApiResult.Success) {
                onSaved(value)
                app.trace("rating-saved:${value ?: 0}")
            } else {
                error = result.displayError("Couldn't save your rating. Try again.")
            }
        }
    }

    RegisterTvInput(priority = 10) { action ->
        if (saving) return@RegisterTvInput
        when (action) {
            TvAction.Left -> if (score > 1) score--
            TvAction.Right -> score = (score + 1).coerceAtMost(10)
            TvAction.Select -> if (score > 0) save(score)
            TvAction.PlayPause -> if (item.userRating != null) save(null)
            TvAction.Back -> onBack()
            else -> Unit
        }
    }
    Box(
        Modifier.fillMaxSize().background(TvColors.Scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(500.dp).background(TvColors.SurfaceElevated, TvPanelShape).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Your rating", color = TvColors.SecondaryText, style = MaterialTheme.typography.labelLarge)
            Text(item.title, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (star in 1..5) {
                    val full = star * 2
                    Box(Modifier.size(58.dp)) {
                        MediaIcon(
                            MediaGlyph.Star, StarGold, Modifier.fillMaxSize().padding(5.dp),
                            fill = starFill(score, star),
                        )
                        Row {
                            for (value in full - 1..full) {
                                Box(Modifier.size(29.dp, 58.dp).clickable(enabled = !saving,
                                    onClickLabel = "${starCount(value)} stars") { score = value })
                            }
                        }
                    }
                }
            }
            Text(if (score == 0) "Not rated" else "${starCount(score)} / 5",
                style = MaterialTheme.typography.titleLarge, color = TvColors.OnSurface)
            error?.let { Text(it, color = TvColors.Error, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                TvActionButton(if (saving) "Saving…" else "{Select} Save", focused = score > 0, enabled = score > 0) {
                    if (score > 0) save(score)
                }
                if (item.userRating != null) {
                    PromptText("{PlayPause} Clear rating", color = TvColors.OnSurface, modifier = Modifier.clickable { save(null) })
                }
                PromptText("{Back} Cancel", color = TvColors.OnSurface, modifier = Modifier.clickable(enabled = !saving, onClick = onBack))
            }
            PromptText("{Left}{Right} Adjust by half a star", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
