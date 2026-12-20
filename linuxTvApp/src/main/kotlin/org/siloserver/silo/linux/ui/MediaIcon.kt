package org.siloserver.silo.linux.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

// All artwork uses a 24 × 24 viewport. The seek arrows keep the digits upright.
internal enum class MediaGlyph(data: String) {
    Search("M18 10.5 A7.5 7.5 0 1 1 3 10.5 A7.5 7.5 0 1 1 18 10.5 Z M16 16 L21 21"),
    Microphone("M9 5 A3 3 0 0 1 15 5 V11 A3 3 0 0 1 9 11 Z M5 10 V11 A7 7 0 0 0 19 11 V10 M12 18 V22 M9 22 H15"),
    Volume("M3 9 H7 L12 5 V19 L7 15 H3 Z M16 8 Q20 12 16 16 M19 5 Q26 12 19 19"),
    Captions("M3 5 H21 V19 H3 Z M6 11 H10 M13 11 H18 M6 15 H8 M11 15 H18"),
    Sliders("M3 7 H6 M10 7 H21 M3 17 H14 M18 17 H21 M10 7 A2 2 0 1 1 6 7 A2 2 0 1 1 10 7 M18 17 A2 2 0 1 1 14 17 A2 2 0 1 1 18 17"),
    Check("M4 12 L9 17 L20 6"),
    Backspace("M8 5 H22 V19 H8 L2 12 Z M11 9 L17 15 M17 9 L11 15"),
    Lock("M6 10 H18 Q20 10 20 12 V19 Q20 21 18 21 H6 Q4 21 4 19 V12 Q4 10 6 10 Z M7 10 V7 A5 5 0 0 1 17 7 V10 M12 14 V17"),
    Tv("M4 4 H20 Q22 4 22 6 V16 Q22 18 20 18 H4 Q2 18 2 16 V6 Q2 4 4 4 Z M8 21 H16"),
    Film("M4 3 H20 Q21 3 21 4 V20 Q21 21 20 21 H4 Q3 21 3 20 V4 Q3 3 4 3 Z M7 3 V21 M17 3 V21 M3 12 H21 M3 7 H7 M3 17 H7 M17 7 H21 M17 17 H21"),
    Moon("M10 3 A9 9 0 1 0 21 14 A8 8 0 0 1 10 3 Z"),
    Headphones("M3 15 V12 A9 9 0 0 1 21 12 V15 M5 12 H7 V20 H5 Q3 20 3 18 V14 Q3 12 5 12 Z M19 12 H17 V20 H19 Q21 20 21 18 V14 Q21 12 19 12 Z"),
    Stack("M12 3 L22 8 L12 13 L2 8 Z M2 12 L12 17 L22 12 M2 16 L12 21 L22 16"),
    Clock("M12 3 A9 9 0 1 1 11.99 3 M12 7 V12 L16 14"),
    Compass("M12 3 A9 9 0 1 1 11.99 3 M16 8 L13 13 L8 16 L11 11 Z"),
    Calendar("M4 5 H20 V21 H4 Z M4 10 H20 M8 3 V7 M16 3 V7 M8 14 H10 M14 14 H16 M8 17 H10"),
    Play("M6 4 L20 12 L6 20 Z"),
    Pause("M6 4 H9 V20 H6 Z M15 4 H18 V20 H15 Z"),
    Bookmark("M5 21 V5 Q5 3 7 3 H17 Q19 3 19 5 V21 L12 16 Z"),
    Heart("M12 21 C9 18 2 14 2 8.5 C2 3 8 1 12 6 C16 1 22 3 22 8.5 C22 14 15 18 12 21 Z"),
    Star("M12 2 L15 8.6 L22 9.5 L16.8 14.5 L18.2 21.5 L12 18 L5.8 21.5 L7.2 14.5 L2 9.5 L9 8.6 Z"),
    ArrowForward("M4 12 H20 M13 5 L20 12 L13 19"),
    SeekBack("M11 1 L8 4 L11 7 M8 4 H12 A9 9 0 1 1 4 9"),
    SeekForward("M13 1 L16 4 L13 7 M16 4 H12 A9 9 0 1 0 20 9");

    val path = PathParser().parsePathString(data).toPath()
}

@Composable
internal fun MediaIcon(
    icon: MediaGlyph,
    tint: Color,
    modifier: Modifier,
    description: String? = null,
    fill: Float = 1f,
) {
    Canvas(modifier.semantics { if (description != null) contentDescription = description }) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            val stroke = if (icon == MediaGlyph.Check) 3.25f else 1.8f
            drawPath(icon.path, tint, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            when {
                icon == MediaGlyph.Check || icon == MediaGlyph.SeekBack || icon == MediaGlyph.SeekForward -> Unit
                fill == 1f -> drawPath(icon.path, tint)
                fill > 0f -> clipRect(right = 24f * fill, bottom = 24f) { drawPath(icon.path, tint) }
            }
        }
    }
}
