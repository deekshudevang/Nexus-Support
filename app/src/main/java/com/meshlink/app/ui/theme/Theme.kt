package com.meshlink.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.meshlink.app.domain.model.ThemeMode

private val MeshLinkDarkColorScheme = darkColorScheme(
    // WCAG AA (>= 4.5:1) high-contrast foreground tokens on dark slate surfaces AND with paired on* colors
    primary             = Color(0xFF60A5FA),
    onPrimary           = Color(0xFF0B1220),
    primaryContainer    = PrimaryContainer,
    onPrimaryContainer  = TextPrimary,

    secondary           = Color(0xFF38BDF8),
    onSecondary         = Color(0xFF082032),
    secondaryContainer  = SecondaryContainer,
    onSecondaryContainer= TextPrimary,

    tertiary            = Color(0xFF4ADE80),
    onTertiary          = Color(0xFF052E16),
    tertiaryContainer   = TertiaryContainer,
    onTertiaryContainer = TextPrimary,

    background          = AppBackground,
    onBackground        = TextPrimary,
    surface             = CardSurface,
    onSurface           = TextPrimary,
    surfaceVariant      = SurfaceVariant,
    onSurfaceVariant    = TextSecondary,

    outline             = Outline,
    outlineVariant      = OutlineVariant,

    error               = Color(0xFFF87171),
    onError             = Color(0xFF450A0A),
    errorContainer      = EmergencyRedContainer,
    onErrorContainer    = TextPrimary,

    scrim               = Neutral.copy(alpha = 0.32f)
)

private val MeshLinkLightColorScheme = lightColorScheme(
    primary             = PrimaryDark,
    onPrimary           = Color.White,
    primaryContainer    = Color(0xFFDBEAFE),
    onPrimaryContainer  = Color(0xFF0F172A),

    secondary           = SecondaryDark,
    onSecondary         = Color.White,
    secondaryContainer  = Color(0xFFE0F2FE),
    onSecondaryContainer= Color(0xFF0F172A),

    tertiary            = TertiaryDark,
    onTertiary          = Color.White,
    tertiaryContainer   = Color(0xFFDCFCE7),
    onTertiaryContainer = Color(0xFF052E16),

    background          = LightBackground,
    onBackground        = Color(0xFF0F172A),
    surface             = LightSurface,
    onSurface           = Color(0xFF0F172A),
    surfaceVariant      = LightSurfaceVariant,
    onSurfaceVariant    = Color(0xFF334155),

    outline             = LightBorder,
    outlineVariant      = Color(0xFFCBD5E1),

    error               = Color(0xFFDC2626),
    onError             = Color.White,
    errorContainer      = Color(0xFFFEE2E2),
    onErrorContainer    = Color(0xFF7F1D1D),

    scrim               = Color.Black.copy(alpha = 0.25f)
)

private val MeshLinkSunlightColorScheme = lightColorScheme(
    primary             = Color(0xFF0B57D0),
    onPrimary           = Color.White,
    primaryContainer    = Color(0xFFD3E3FD),
    onPrimaryContainer  = Color.Black,

    secondary           = Color(0xFF0369A1),
    onSecondary         = Color.White,
    secondaryContainer  = Color(0xFFE0F2FE),
    onSecondaryContainer= Color.Black,

    tertiary            = Color(0xFF166534),
    onTertiary          = Color.White,
    tertiaryContainer   = Color(0xFFDCFCE7),
    onTertiaryContainer = Color.Black,

    background          = SunlightBackground,
    onBackground        = Color.Black,
    surface             = SunlightSurface,
    onSurface           = Color.Black,
    surfaceVariant      = SunlightSurfaceVar,
    onSurfaceVariant    = Color(0xFF1E293B),

    outline             = SunlightBorder,
    outlineVariant      = Color(0xFF475569),

    error               = Color(0xFFB91C1C),
    onError             = Color.White,
    errorContainer      = Color(0xFFFECACA),
    onErrorContainer    = Color(0xFF450A0A),

    scrim               = Color.Black.copy(alpha = 0.4f)
)

@Composable
fun MeshLinkTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val scheme = when (themeMode) {
        ThemeMode.LIGHT -> MeshLinkLightColorScheme
        ThemeMode.SUNLIGHT -> MeshLinkSunlightColorScheme
        ThemeMode.DARK -> MeshLinkDarkColorScheme
    }
    MaterialTheme(
        colorScheme = scheme,
        typography  = MeshTypography,
        content     = content
    )
}

@Composable
fun MeshLinkLightTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MeshLinkLightColorScheme,
        typography  = MeshTypography,
        content     = content
    )
}
