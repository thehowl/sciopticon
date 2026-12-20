package org.siloserver.silo.linux.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.input.LocalTvInputRegistry
import org.siloserver.silo.linux.input.TvAction

// Action names in hints match TvAction. Only the keyboard shortcuts are
// app-specific; ControllerImage supplies the active controller's SVGs.
private val keys = mapOf(
    "Select" to "return", "Back" to "escape", "PlayPause" to "space_icon", "Options" to "y",
    "Menu" to "m", "SeekBack" to "page_up", "SeekForward" to "page_down",
    "Up" to "arrow_up", "Down" to "arrow_down", "Left" to "arrow_left", "Right" to "arrow_right",
    "Move" to "arrows",
)
private val token = Regex("""\{([A-Z][a-zA-Z]+)}""")

@Composable
internal fun ControllerIcon(action: TvAction, modifier: Modifier) {
    val name = action.name
    PromptIcon(name, LocalTvInputRegistry.current.controller?.icons?.get(name), modifier)
}

@Composable
private fun PromptIcon(name: String, svg: String?, modifier: Modifier) {
    val painter = if (svg != null) {
        val density = LocalDensity.current
        remember(svg, density) { loadSvgPainter(svg.byteInputStream(), density) }
    } else {
        painterResource("keys/${keys.getValue(name)}.svg")
    }
    Image(painter, contentDescription = name, modifier = modifier)
}

@Composable
internal fun PromptText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = TvColors.SecondaryText,
    style: TextStyle = LocalTextStyle.current,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val art = LocalTvInputRegistry.current.controller
    val rtl = LocalStrings.current.rtl
    val (label, icons) = remember(text, art, color, rtl) {
        val content = mutableMapOf<String, InlineTextContent>()
        val label = buildAnnotatedString {
            var start = 0
            token.findAll(text).forEach { match ->
                val name = match.groupValues[1]
                val svg = art?.icons?.get(name)
                val key = keys[name]
                if (svg == null && key == null) return@forEach
                append(text.substring(start, match.range.first))
                // Compose places inline images in insertion order. Separate
                // the RTL runs so each action stays with its own image.
                if (rtl) append('\u200E')
                appendInlineContent(name, name)
                if (rtl) append('\u200E')
                start = match.range.last + 1
                // Keep a button and its action on the same line when a hint wraps.
                if (text.getOrNull(start) == ' ' && text.getOrNull(start + 1)?.isLetter() == true) {
                    append('\u00a0')
                    start++
                }
                val size = if (svg == null) 1.32.em else 1.72.em
                content[name] = InlineTextContent(Placeholder(size, size, PlaceholderVerticalAlign.TextCenter)) {
                    val background = if (color == TvColors.FocusedContent) Modifier.background(TvColors.Background, CircleShape)
                        else Modifier
                    PromptIcon(name, svg, background)
                }
            }
            append(text.substring(start))
        }
        label to content
    }
    Text(label, modifier = modifier, color = color, style = style, textAlign = textAlign,
        maxLines = maxLines, overflow = overflow, inlineContent = icons)
}
