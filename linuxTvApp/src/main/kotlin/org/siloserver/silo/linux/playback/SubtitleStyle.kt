package org.siloserver.silo.linux.playback

import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitleBackgroundStylePreset
import org.siloserver.silo.model.settings.SubtitlePositionPreset

private fun String.rgb() = removePrefix("#")

/** Brightness scales the colour channels. Alpha belongs to the separate opacity controls. */
internal fun SubtitleAppearance.atBrightness(percent: Int): SubtitleAppearance {
    if (percent == 100) return this
    fun String.dim() = rgb().chunked(2).joinToString("", prefix = "#") {
        ((it.toInt(16) * percent + 50) / 100).toString(16).padStart(2, '0')
    }
    return copy(fontColor = fontColor.dim(), textOutlineColor = textOutlineColor.dim(), backgroundColor = backgroundColor.dim())
}

private fun Int.alpha() = (this * 255 + 50) / 100
private fun String.argb(opacity: Int) = "#${opacity.alpha().toString(16).padStart(2, '0')}${rgb()}"

private val SubtitleAppearance.family: String
    get() = when (fontFamily) {
        SubtitleAppearance.MONOSPACE -> "monospace"
        SubtitleAppearance.SERIF -> "serif"
        else -> "sans-serif"
    }

private val SubtitleAppearance.outlined: Boolean
    get() = textOutline || backgroundStyle == SubtitleBackgroundStylePreset.Outline

internal fun SubtitlePositionPreset.mpvPosition(controlsVisible: Boolean) = when (this) {
    SubtitlePositionPreset.Top -> "100"
    SubtitlePositionPreset.LowerThird -> "77"
    SubtitlePositionPreset.Bottom -> if (controlsVisible) "77" else "100"
}

// Include neutral values too: leaving Top or Shadow must undo the previous setting.
internal fun SubtitleAppearance.mpvOptions(controlsVisible: Boolean) = mapOf(
    "sub-font" to family,
    "sub-font-size" to listOf(26, 32, 38, 48, 58)[fontSize.ordinal].toString(),
    "sub-color" to fontColor.argb(textOpacity),
    "sub-outline-color" to textOutlineColor.argb(100),
    "sub-outline-size" to if (outlined) "2" else "0",
    "sub-back-color" to backgroundColor.argb(backgroundOpacity),
    // mpv's opaque-box uses the outline colour. background-box uses the configured background and opacity.
    "sub-border-style" to if (backgroundStyle == SubtitleBackgroundStylePreset.Box) "background-box" else "outline-and-shadow",
    "sub-shadow-offset" to when (backgroundStyle) {
        SubtitleBackgroundStylePreset.Box -> "4"
        SubtitleBackgroundStylePreset.Shadow -> "2"
        else -> "0"
    },
    "sub-align-y" to if (position == SubtitlePositionPreset.Top) "top" else "bottom",
    "sub-pos" to position.mpvPosition(controlsVisible),
)

internal fun SubtitleAppearance.vlcOptions(): List<String> = buildList {
    add("--freetype-font=$family")
    add("--freetype-rel-fontsize=${listOf(20, 18, 16, 12, 6)[fontSize.ordinal]}")
    add("--freetype-color=${fontColor.rgb().toInt(16)}")
    add("--freetype-opacity=${textOpacity.alpha()}")
    add("--freetype-outline-color=${textOutlineColor.rgb().toInt(16)}")
    add("--freetype-outline-thickness=${if (outlined) 4 else 0}")
    val box = backgroundStyle == SubtitleBackgroundStylePreset.Box
    val shadow = backgroundStyle == SubtitleBackgroundStylePreset.Shadow
    add("--freetype-background-color=${backgroundColor.rgb().toInt(16)}")
    add("--freetype-background-opacity=${if (box) backgroundOpacity.alpha() else 0}")
    add("--freetype-shadow-color=${backgroundColor.rgb().toInt(16)}")
    add("--freetype-shadow-opacity=${if (shadow) backgroundOpacity.alpha() else 0}")
}
