package com.meshlink.app.ui.admin.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Shared WCAG 2.1 AA/AAA verified color palette for Android Admin surfaces.
 * Eliminates dark-card bleed in Sunlight mode and ensures >= 4.5:1 text / >= 3:1 UI contrast.
 */
@Immutable
data class AdminPalette(
    val isSunlight: Boolean,
    val background: Color,
    val surface: Color,
    val panel: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val primaryButtonBg: Color,
    val primaryButtonFg: Color,
    val criticalFg: Color,
    val criticalBg: Color,
    val criticalBorder: Color,
    val criticalButtonBg: Color,
    val okFg: Color,
    val warnFg: Color
)

val DarkAdminPalette = AdminPalette(
    isSunlight = false,
    background = Color(0xFF0B0F19),
    surface = Color(0xFF111827),
    panel = Color(0xFF1E293B),
    border = Color(0xFF475569),
    textPrimary = Color(0xFFF8FAFC),
    textSecondary = Color(0xFFCBD5E1),
    textMuted = Color(0xFF94A3B8), // >= 5.71:1 on panel, 6.92:1 on surface
    accent = Color(0xFF38BDF8),    // >= 6.83:1 on panel
    primaryButtonBg = Color(0xFF2563EB),
    primaryButtonFg = Color(0xFFFFFFFF),
    criticalFg = Color(0xFFFCA5A5),
    criticalBg = Color(0xFF450A0A),
    criticalBorder = Color(0xFFDC2626),
    criticalButtonBg = Color(0xFFB91C1C),
    okFg = Color(0xFF34D399),      // 7.61:1 on panel
    warnFg = Color(0xFFFBBF24)     // 8.76:1 on panel
)

val SunlightAdminPalette = AdminPalette(
    isSunlight = true,
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    panel = Color(0xFFF1F5F9),
    border = Color(0xFF64748B),
    textPrimary = Color(0xFF0F172A),   // >= 16.30:1
    textSecondary = Color(0xFF1E293B), // >= 13.35:1
    textMuted = Color(0xFF334155),     // >= 9.45:1
    accent = Color(0xFF0369A1),        // >= 5.45:1
    primaryButtonBg = Color(0xFF1D4ED8),
    primaryButtonFg = Color(0xFFFFFFFF),
    criticalFg = Color(0xFF991B1B),    // >= 7.0:1 on red-50 / white
    criticalBg = Color(0xFFFEE2E2),
    criticalBorder = Color(0xFFB91C1C),
    criticalButtonBg = Color(0xFFB91C1C),
    okFg = Color(0xFF15803D),          // >= 4.67:1 on light panel
    warnFg = Color(0xFFB45309)         // >= 4.58:1 on light panel
)

fun adminPalette(sunlightMode: Boolean): AdminPalette =
    if (sunlightMode) SunlightAdminPalette else DarkAdminPalette
