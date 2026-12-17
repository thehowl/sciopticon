package org.siloserver.silo.linux.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** tvOS-inspired monochrome palette carried over from the Android TV theme. */
object TvColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF0A0A0A)
    val SurfaceVariant = Color(0xFF0E0F12)
    val SurfaceElevated = Color(0xFF15171C)
    val OnSurface = Color(0xFFEDEDED)
    val SecondaryText = Color(0xFFEDEDED).copy(alpha = 0.75f)
    val TertiaryText = Color(0xFFEDEDED).copy(alpha = 0.55f)
    val FocusedContainer = Color(0xFFEDEDED)
    val FocusedContent = Color(0xFF000000)
    val SelectedContainer = Color.White.copy(alpha = 0.14f)
    val SelectedBorder = Color.White.copy(alpha = 0.10f)
    val SubtleSurface = Color.White.copy(alpha = 0.08f)
    val Outline = Color.White.copy(alpha = 0.14f)
    val Scrim = Color.Black.copy(alpha = 0.78f)
    val Error = Color(0xFFFF6B6B)
    val Success = Color(0xFF34C759)
    val Accent = Color(0xFFEDEDED)
}

val TvCardShape = RoundedCornerShape(10.dp)
val TvPanelShape = RoundedCornerShape(16.dp)
val TvPillShape = RoundedCornerShape(999.dp)

private val TvTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 46.sp, lineHeight = 50.sp),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 36.sp, lineHeight = 40.sp),
    displaySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 28.sp, lineHeight = 32.sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 23.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 19.sp, lineHeight = 27.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 24.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 18.sp),
)

@Composable
fun SiloLinuxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = TvColors.Accent,
            onPrimary = TvColors.Background,
            background = TvColors.Background,
            onBackground = TvColors.OnSurface,
            surface = TvColors.Surface,
            onSurface = TvColors.OnSurface,
            surfaceVariant = TvColors.SurfaceVariant,
            onSurfaceVariant = TvColors.SecondaryText,
            error = TvColors.Error,
            onError = TvColors.Background,
        ),
        typography = TvTypography,
        content = content,
    )
}
