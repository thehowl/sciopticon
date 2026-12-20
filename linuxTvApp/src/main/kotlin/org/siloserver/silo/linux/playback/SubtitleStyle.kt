package org.siloserver.silo.linux.playback

import org.siloserver.silo.model.playback.PlaybackSourceDescriptorV3
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitleBackgroundStylePreset
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import kotlin.math.roundToInt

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

// mpv expresses text margins in a 720-line window. Keep sub-pos at its
// default: moving the whole subtitle plane also shifts styled ASS dialogue.
internal fun SubtitlePositionPreset.mpvMargin(
    source: PlaybackSourceDescriptorV3,
    controlsVisible: Boolean,
    height: Int,
    top: Int,
    bottom: Int,
): Int {
    // mpv's margins include fitting (positive) or cropping (negative).
    // Silo's scan describes bars inside the video, before either operation.
    val video = (height - top - bottom).toDouble()
    val above = source.letterboxTopFraction
    val below = source.letterboxBottomFraction
    val scanned = above >= 0 && below >= 0 && above + below < 1
    val first = (top + if (scanned) video * above else 0.0).coerceAtLeast(0.0)
    val last = (height - bottom - if (scanned) video * below else 0.0).coerceAtMost(height.toDouble())
    val picture = last - first
    val inset = when (this) {
        SubtitlePositionPreset.Top -> (first + .06 * picture) / height
        SubtitlePositionPreset.LowerThird -> (height - last + .18 * picture) / height
        SubtitlePositionPreset.Bottom -> .06
    }
    val clearance = when {
        !controlsVisible -> 0.0
        this == SubtitlePositionPreset.Top -> .20
        else -> .26
    }
    return (720 * inset.coerceIn(clearance, .45)).roundToInt()
}

// Include neutral values too: leaving Top or Shadow must undo the previous setting.
internal fun SubtitleAppearance.mpvOptions(preview: Boolean = false) = mapOf(
    "sub-font" to family,
    // mpv sizes plain text against the full window even in the smaller
    // video pane. Keep the five sizes distinct without covering the picture.
    "sub-font-size" to (if (preview) listOf(16, 18, 21, 24, 28) else listOf(26, 32, 38, 48, 58))[fontSize.ordinal].toString(),
    "sub-use-margins" to if (preview) "no" else "yes",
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
