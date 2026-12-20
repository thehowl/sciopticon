package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.LocalTvInputRegistry
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.model.profile.Profile

@Composable
internal fun ProfilePinPad(
    app: SiloAppState,
    profile: Profile,
    prompt: String,
    error: String?,
    attempt: Int,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val keys = "123456789C0<"
    var cursor by remember(profile.id) { mutableIntStateOf(keys.indexOf('5')) }
    // Keep the focused key on rejection, even for consecutive identical errors.
    var digits by remember(profile.id, attempt) { mutableStateOf("") }
    fun press(key: Char) {
        when {
            key == 'C' -> onCancel()
            digits.length == 4 -> return
            key == '<' -> digits = digits.dropLast(1)
            else -> {
                digits += key
                if (digits.length == 4) onSubmit(digits)
            }
        }
    }
    RegisterTimedTvInput(priority = 100) { action, held ->
        when (action) {
            TvAction.Up -> if (cursor >= 3) cursor -= 3
            TvAction.Down -> if (cursor < 9) cursor += 3
            TvAction.Left -> if (cursor % 3 > 0) cursor--
            TvAction.Right -> if (cursor % 3 < 2) cursor++
            TvAction.Select -> if (held == 0L) press(keys[cursor])
            TvAction.Back -> if (held == 0L) onCancel()
            else -> Unit
        }
    }
    val focus = remember { FocusRequester() }
    val input = LocalTvInputRegistry.current
    LaunchedEffect(Unit) {
        focus.requestFocus()
        app.trace("profile-pin:open")
    }
    LaunchedEffect(attempt) { if (attempt > 0) app.trace("profile-pin:retry") }
    val rejected = error != null && digits.isEmpty()
    Column(
        Modifier.fillMaxSize().background(Brush.radialGradient(listOf(TvColors.SurfaceElevated, TvColors.Background)))
            .focusRequester(focus).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val digit = event.utf16CodePoint.toChar()
                if (event.key != Key.Backspace && digit !in '0'..'9') return@onPreviewKeyEvent false
                input.useController(null)
                press(if (event.key == Key.Backspace) '<' else digit)
                true
            }
            // Taps between keys must not reach the picker or profile form.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ProfilePicture(app, profile.name, profile.avatar, profile.avatarUrl, 34.sp,
            Modifier.size(82.dp).background(TvColors.SelectedContainer, CircleShape))
        Spacer(Modifier.height(12.dp))
        Text(profile.name, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { index ->
                val color = if (rejected) TvColors.Error else TvColors.OnSurface
                Box(Modifier.size(14.dp).border(1.5.dp, color, CircleShape)
                    .background(if (rejected || index < digits.length) color else Color.Transparent, CircleShape))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(when {
            rejected -> error.orEmpty()
            digits.length == 4 -> "Checking PIN…"
            else -> prompt
        }, Modifier.width(620.dp).height(50.dp), color = if (rejected) TvColors.Error else TvColors.SecondaryText,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(4) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(19.dp)) {
                    repeat(3) { column ->
                        val index = row * 3 + column
                        val key = keys[index]
                        val active = index == cursor
                        val color = if (active) TvColors.FocusedContent else TvColors.OnSurface
                        Box(Modifier.size(68.dp).clip(CircleShape)
                            .background(if (active) TvColors.FocusedContainer else TvColors.SubtleSurface)
                            .clickable { cursor = index; press(key) }, contentAlignment = Alignment.Center) {
                            when (key) {
                                'C' -> Text("Cancel", color = color, style = MaterialTheme.typography.labelSmall)
                                '<' -> MediaIcon(MediaGlyph.Backspace, color, Modifier.size(27.dp), "Delete digit", fill = 0f)
                                else -> Text(key.toString(), color = color, style = MaterialTheme.typography.headlineMedium)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        PromptText("{Move} Move    ·    {Select} Select    ·    {Back} Cancel", style = MaterialTheme.typography.bodyMedium)
    }
}
