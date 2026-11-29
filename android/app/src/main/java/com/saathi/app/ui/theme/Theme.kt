package com.saathi.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object SaathiMetrics {
    val MinTouchTarget = 56.dp
    val EmergencyButtonHeight = 72.dp
    val ScreenPadding = 16.dp
    val CardPadding = 16.dp
    val SectionSpacing = 16.dp
}

private val SaathiLightColors = lightColorScheme(
    primary = Color(0xFF1B5E20),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8E6C9),
    onPrimaryContainer = Color(0xFF0B2E0E),
    secondary = Color(0xFF0D47A1),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E4FF),
    onSecondaryContainer = Color(0xFF001B3D),
    error = Color(0xFFB71C1C),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF6F7F3),
    onBackground = Color(0xFF1A1C19),
    surface = Color.White,
    onSurface = Color(0xFF1A1C19),
    surfaceVariant = Color(0xFFE8ECE5),
    onSurfaceVariant = Color(0xFF43493F),
    outlineVariant = Color(0xFFC4C8BF),
)

private val SaathiShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
)

private val SaathiTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Normal, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
)

@Composable
fun SaathiTheme(
    fontScale: Float = 1.0f,
    content: @Composable () -> Unit,
) {
    val scaledTypography = SaathiTypography.copy(
        headlineMedium = SaathiTypography.headlineMedium.copy(
            fontSize = (26f * fontScale).sp,
            lineHeight = (34f * fontScale).sp,
        ),
        titleLarge = SaathiTypography.titleLarge.copy(
            fontSize = (20f * fontScale).sp,
            lineHeight = (28f * fontScale).sp,
        ),
        titleMedium = SaathiTypography.titleMedium.copy(
            fontSize = (18f * fontScale).sp,
            lineHeight = (24f * fontScale).sp,
        ),
        bodyLarge = SaathiTypography.bodyLarge.copy(
            fontSize = (17f * fontScale).sp,
            lineHeight = (24f * fontScale).sp,
        ),
        bodyMedium = SaathiTypography.bodyMedium.copy(
            fontSize = (15f * fontScale).sp,
            lineHeight = (22f * fontScale).sp,
        ),
        labelLarge = SaathiTypography.labelLarge.copy(
            fontSize = (16f * fontScale).sp,
            lineHeight = (22f * fontScale).sp,
        ),
        labelMedium = SaathiTypography.labelMedium.copy(
            fontSize = (13f * fontScale).sp,
            lineHeight = (18f * fontScale).sp,
        ),
    )

    MaterialTheme(
        colorScheme = SaathiLightColors,
        typography = scaledTypography,
        shapes = SaathiShapes,
        content = content,
    )
}
