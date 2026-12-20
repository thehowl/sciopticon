package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.playback.atBrightness
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitleBackgroundStylePreset
import org.siloserver.silo.model.settings.SubtitlePositionPreset

private fun color(hex: String, opacity: Int = 100) = Color(hex.removePrefix("#").toInt(16) or 0xff000000.toInt())
    .copy(alpha = opacity / 100f)

@Composable
internal fun SubtitleSwatches(colors: List<String>, current: String, ink: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for (hex in colors) {
            val selected = hex == current
            Box(Modifier.size(22.dp).padding(if (selected) 0.dp else 3.dp)
                .border(if (selected) 2.dp else 1.dp, if (selected) ink else ink.copy(alpha = .45f), CircleShape)
                .padding(if (selected) 4.dp else 0.dp)
                .background(color(hex), CircleShape))
        }
    }
}

/** A light and dark background makes low-contrast or transparent captions apparent. */
@Composable
internal fun SubtitleSample(appearance: SubtitleAppearance, brightness: Int) {
    val style = appearance.atBrightness(brightness)
    val back = color(style.backgroundColor, style.backgroundOpacity)
    val font = when (style.fontFamily) {
        SubtitleAppearance.MONOSPACE -> FontFamily.Monospace
        SubtitleAppearance.SERIF -> FontFamily.Serif
        else -> FontFamily.SansSerif
    }
    val text = TextStyle(
        fontSize = listOf(16, 19, 22, 26, 30)[style.fontSize.ordinal].sp,
        fontFamily = font,
        shadow = if (style.backgroundStyle == SubtitleBackgroundStylePreset.Shadow) Shadow(back, Offset(2f, 2f), 1f) else null,
    )
    Box(Modifier.fillMaxWidth().height(154.dp)
        .background(Brush.linearGradient(listOf(Color(0xFF96ABBC), Color(0xFF233244))), TvCardShape)
        .padding(12.dp), contentAlignment = if (style.position == SubtitlePositionPreset.Top) Alignment.TopCenter else Alignment.BottomCenter) {
        val box = if (style.backgroundStyle == SubtitleBackgroundStylePreset.Box) back else Color.Transparent
        val sample = LocalStrings.current["settings_subtitles_preview"]
        Box(Modifier.padding(bottom = if (style.position == SubtitlePositionPreset.LowerThird) 32.dp else 0.dp)
            .background(box).padding(horizontal = 6.dp, vertical = 2.dp)) {
            if (style.textOutline || style.backgroundStyle == SubtitleBackgroundStylePreset.Outline) {
                Text(sample, color = color(style.textOutlineColor), style = text.copy(drawStyle = Stroke(3f)))
            }
            Text(sample, color = color(style.fontColor, style.textOpacity), style = text)
        }
    }
}
