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

// ── Saathi Design Tokens ────────────────────────────────────────────────────
object SaathiColors {
    // Brand greens — warm, calming, trustworthy
    val Forest      = Color(0xFF1B5E20)
    val Leaf        = Color(0xFF2E7D32)
    val Meadow      = Color(0xFF43A047)
    val Mint        = Color(0xFFE8F5E9)
    val MintDark    = Color(0xFFC8E6C9)

    // Brand indigo — knowledge, calm
    val Indigo      = Color(0xFF283593)
    val IndigoLight = Color(0xFFE8EAF6)

    // Accent saffron — warmth, India
    val Saffron     = Color(0xFFE65100)
    val SaffronSoft = Color(0xFFFFF3E0)

    // Emergency red
    val Alert       = Color(0xFFC62828)
    val AlertSoft   = Color(0xFFFFEBEE)

    // Neutrals
    val Surface     = Color(0xFFFAFDF7)   // very slightly green-tinted white
    val Background  = Color(0xFFF1F5EF)   // soft sage background
    val CardWhite   = Color(0xFFFFFFFF)
    val Outline     = Color(0xFFBEC8BA)
    val OnSurface   = Color(0xFF1A1C19)
    val OnSurfaceVariant = Color(0xFF4A5046)
}

object SaathiMetrics {
    val MinTouchTarget      = 56.dp
    val EmergencyButtonHeight = 72.dp
    val ScreenPadding       = 20.dp
    val CardPadding         = 20.dp
    val SectionSpacing      = 20.dp
    val CardRadius          = 20.dp
    val ButtonRadius        = 16.dp
    val ChipRadius          = 50.dp
}

private val SaathiLightColors = lightColorScheme(
    primary             = SaathiColors.Forest,
    onPrimary           = Color.White,
    primaryContainer    = SaathiColors.Mint,
    onPrimaryContainer  = Color(0xFF072B0A),
    secondary           = SaathiColors.Indigo,
    onSecondary         = Color.White,
    secondaryContainer  = SaathiColors.IndigoLight,
    onSecondaryContainer = Color(0xFF0D1A6B),
    tertiary            = SaathiColors.Saffron,
    onTertiary          = Color.White,
    tertiaryContainer   = SaathiColors.SaffronSoft,
    onTertiaryContainer = Color(0xFF4A1800),
    error               = SaathiColors.Alert,
    onError             = Color.White,
    errorContainer      = SaathiColors.AlertSoft,
    onErrorContainer    = Color(0xFF410002),
    background          = SaathiColors.Background,
    onBackground        = SaathiColors.OnSurface,
    surface             = SaathiColors.Surface,
    onSurface           = SaathiColors.OnSurface,
    surfaceVariant      = Color(0xFFE4E9E0),
    onSurfaceVariant    = SaathiColors.OnSurfaceVariant,
    outlineVariant      = SaathiColors.Outline,
)

private val SaathiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small      = RoundedCornerShape(12.dp),
    medium     = RoundedCornerShape(SaathiMetrics.CardRadius),
    large      = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

private val SaathiTypography = Typography(
    displaySmall   = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold,     lineHeight = 40.sp, letterSpacing = (-0.5).sp),
    headlineLarge  = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold,     lineHeight = 36.sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold,     lineHeight = 32.sp),
    headlineSmall  = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleLarge     = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleMedium    = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    titleSmall     = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge      = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Normal,   lineHeight = 26.sp),
    bodyMedium     = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal,   lineHeight = 22.sp),
    bodySmall      = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal,   lineHeight = 18.sp),
    labelLarge     = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp, letterSpacing = 0.1.sp),
    labelMedium    = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp, letterSpacing = 0.5.sp),
    labelSmall     = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium,   lineHeight = 16.sp, letterSpacing = 0.5.sp),
)

@Composable
fun SaathiTheme(
    fontScale: Float = 1.0f,
    content: @Composable () -> Unit,
) {
    val scaledTypography = if (fontScale == 1.0f) SaathiTypography else SaathiTypography.copy(
        headlineMedium = SaathiTypography.headlineMedium.copy(fontSize = (24f * fontScale).sp, lineHeight = (32f * fontScale).sp),
        titleLarge     = SaathiTypography.titleLarge.copy(fontSize = (20f * fontScale).sp, lineHeight = (28f * fontScale).sp),
        titleMedium    = SaathiTypography.titleMedium.copy(fontSize = (17f * fontScale).sp, lineHeight = (24f * fontScale).sp),
        bodyLarge      = SaathiTypography.bodyLarge.copy(fontSize = (17f * fontScale).sp, lineHeight = (26f * fontScale).sp),
        bodyMedium     = SaathiTypography.bodyMedium.copy(fontSize = (15f * fontScale).sp, lineHeight = (22f * fontScale).sp),
        labelLarge     = SaathiTypography.labelLarge.copy(fontSize = (15f * fontScale).sp, lineHeight = (22f * fontScale).sp),
        labelMedium    = SaathiTypography.labelMedium.copy(fontSize = (13f * fontScale).sp, lineHeight = (18f * fontScale).sp),
    )

    MaterialTheme(
        colorScheme = SaathiLightColors,
        typography  = scaledTypography,
        shapes      = SaathiShapes,
        content     = content,
    )
}
