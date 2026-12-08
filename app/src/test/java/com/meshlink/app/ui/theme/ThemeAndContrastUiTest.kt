package com.meshlink.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.components.ConnectionStatusChip
import com.meshlink.app.ui.components.ConnectivityBannerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
