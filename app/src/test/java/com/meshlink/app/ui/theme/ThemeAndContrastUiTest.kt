package com.meshlink.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.components.ConnectionStatusChip
import com.meshlink.app.ui.components.ConnectivityBannerState
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeAndContrastUiTest {

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val compositedFg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = compositedFg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun assertWcagAa(mode: ThemeMode, scheme: ColorScheme) {
        val pairs = listOf(
            "onBackground on background" to (scheme.onBackground to scheme.background),
            "onSurface on surface" to (scheme.onSurface to scheme.surface),
            "onSurfaceVariant on surface" to (scheme.onSurfaceVariant to scheme.surface),
            "onSurfaceVariant on surfaceVariant" to (scheme.onSurfaceVariant to scheme.surfaceVariant),
            "primary on background" to (scheme.primary to scheme.background),
            "primary on surface" to (scheme.primary to scheme.surface),
            "secondary on background" to (scheme.secondary to scheme.background),
            "secondary on surface" to (scheme.secondary to scheme.surface),
            "tertiary on background" to (scheme.tertiary to scheme.background),
            "tertiary on surface" to (scheme.tertiary to scheme.surface),
            "error on background" to (scheme.error to scheme.background),
            "error on surface" to (scheme.error to scheme.surface),
            "onPrimary on primary" to (scheme.onPrimary to scheme.primary),
            "onSecondary on secondary" to (scheme.onSecondary to scheme.secondary),
            "onTertiary on tertiary" to (scheme.onTertiary to scheme.tertiary),
            "onError on error" to (scheme.onError to scheme.error),
            "onPrimaryContainer on primaryContainer" to (
                scheme.onPrimaryContainer to scheme.primaryContainer.compositeOver(scheme.surface)
                ),
            "onSecondaryContainer on secondaryContainer" to (
                scheme.onSecondaryContainer to scheme.secondaryContainer.compositeOver(scheme.surface)
                ),
            "onTertiaryContainer on tertiaryContainer" to (
                scheme.onTertiaryContainer to scheme.tertiaryContainer.compositeOver(scheme.surface)
                ),
            "onErrorContainer on errorContainer" to (
                scheme.onErrorContainer to scheme.errorContainer.compositeOver(scheme.surface)
                )
        )
        pairs.forEach { (label, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$mode [$label] contrast was %.2f:1 (< 4.5:1 WCAG AA)".format(ratio),
                ratio >= 4.5
            )
        }
    }

    @Test
    fun `light and sunlight themes use distinct high-contrast palettes instead of aliasing dark`() {
        var darkBg = Color.Unspecified
        var lightBg = Color.Unspecified
        var sunlightBg = Color.Unspecified
        var sunlightOnBg = Color.Unspecified

        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                darkBg = MaterialTheme.colorScheme.background
            }
            MeshLinkTheme(themeMode = ThemeMode.LIGHT) {
                lightBg = MaterialTheme.colorScheme.background
            }
            MeshLinkTheme(themeMode = ThemeMode.SUNLIGHT) {
                sunlightBg = MaterialTheme.colorScheme.background
                sunlightOnBg = MaterialTheme.colorScheme.onBackground
            }
        }

        assertNotEquals(darkBg, lightBg)
        assertEquals(Color.White, sunlightBg)
        assertEquals(Color.Black, sunlightOnBg)
    }

    @Test
    fun `all theme modes meet WCAG AA contrast requirements across roles and containers`() {
        lateinit var darkScheme: ColorScheme
        lateinit var lightScheme: ColorScheme
        lateinit var sunlightScheme: ColorScheme

        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                darkScheme = MaterialTheme.colorScheme
            }
            MeshLinkTheme(themeMode = ThemeMode.LIGHT) {
                lightScheme = MaterialTheme.colorScheme
            }
            MeshLinkTheme(themeMode = ThemeMode.SUNLIGHT) {
                sunlightScheme = MaterialTheme.colorScheme
            }
        }

        assertWcagAa(ThemeMode.DARK, darkScheme)
        assertWcagAa(ThemeMode.LIGHT, lightScheme)
        assertWcagAa(ThemeMode.SUNLIGHT, sunlightScheme)
    }

    @Test
    fun `connection status chip renders clear text alongside icon`() {
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.SUNLIGHT) {
                ConnectionStatusChip(
                    state = ConnectivityBannerState.MESH_READY,
                    connectedPeers = 2
                )
            }
        }
        composeRule.onNodeWithText("Mesh Ready (2)").assertIsDisplayed()
    }
}
