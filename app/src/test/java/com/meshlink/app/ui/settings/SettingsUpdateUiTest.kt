package com.meshlink.app.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.theme.MeshLinkTheme
import com.meshlink.app.update.AppUpdateState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsUpdateUiTest {

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun displaysInstalledVersionAndTriggersUpdateCheckCallback() {
        var clicked = false
        composeRule.setContent {
            MeshLinkTheme {
                AppVersionUpdateSection(
                    updateState = AppUpdateState.UpdateAvailable(
                        latestVersionName = "1.2.0",
                        latestVersionCode = 9,
                        updateUrl = "https://releases.meshlink.app/v1.2.0",
                        releaseNotes = "Security update"
                    ),
                    onCheckForUpdate = { clicked = true },
                    versionName = "1.0.1",
                    versionCode = 2
                )
            }
        }

        composeRule.onNodeWithText("Installed: v1.0.1 (build 2)").assertIsDisplayed()
        composeRule.onNodeWithText("Update available: v1.2.0 (build 9).").assertIsDisplayed()
        composeRule.onNodeWithText("Open Update Page").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Supplements and does not replace 112 or local emergency services. Dial 112 if cellular signal is available."
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Check for updates").performClick()
        assertTrue(clicked)
    }

    @Test
    fun displaysOfflineFallbackNoticeWhenOffline() {
        composeRule.setContent {
            MeshLinkTheme {
                AppVersionUpdateSection(
                    updateState = AppUpdateState.UnavailableOffline("No network"),
                    onCheckForUpdate = {},
                    versionName = "1.0.1",
                    versionCode = 2
                )
            }
        }

        composeRule.onNodeWithText("Update check unavailable offline (No network). Mesh SOS remains active.")
            .assertIsDisplayed()
    }
}
