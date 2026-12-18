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

internal fun SubtitleAppearance.mpvOptions(): List<String> = buildList {
    add("--sub-font=$family")
    add("--sub-font-size=${listOf(26, 32, 38, 48, 58)[fontSize.ordinal]}")
    add("--sub-color=${fontColor.argb(textOpacity)}")
    add("--sub-outline-color=${textOutlineColor.argb(100)}")
    add("--sub-outline-size=${if (outlined) 2 else 0}")
    add("--sub-back-color=${backgroundColor.argb(backgroundOpacity)}")
    when (backgroundStyle) {
        SubtitleBackgroundStylePreset.Box -> add("--sub-border-style=opaque-box")
        SubtitleBackgroundStylePreset.Shadow -> add("--sub-shadow-offset=2")
        else -> Unit
    }
    when (position) {
        SubtitlePositionPreset.Top -> add("--sub-align-y=top")
        SubtitlePositionPreset.LowerThird -> add("--sub-pos=77")
        SubtitlePositionPreset.Bottom -> Unit
    }
}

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
