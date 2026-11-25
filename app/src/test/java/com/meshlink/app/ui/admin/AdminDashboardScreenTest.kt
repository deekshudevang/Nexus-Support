package com.meshlink.app.ui.admin

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdminDashboardScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun unauthorizedGate_hidesTabsAndShowsLockoutCountdown() {
        composeTestRule.setContent {
            AdminDashboardContent(
                stats = AdminOverviewStats(activeSosCount = 3, connectedNodes = 2, totalNodes = 4),
                nodes = emptyList(),
                assignments = emptyList(),
                config = AdminConfigUi(),
                auditLog = emptyList(),
                isAuthorized = false,
                isProvisioned = true,
                lockoutRemainingSeconds = 25L,
                sessionRemainingSeconds = 0L,
                authError = null,
                selectedAuditFilter = null,
                onNavigateBack = {},
                onUnlockWithPin = {},
                onUnlockWithBiometric = {},
                onProvisionPin = {},
                onLockAdmin = {},
                onExtendSession = {},
                onSelectAuditFilter = {},
                onExportAuditLog = { "" },
                onUpdateAssignmentStatus = { _, _ -> },
                onSetUseNearby = {},
                onSetUseMeshtastic = {},
                onSetBatteryOptimization = {}
            )
        }

        composeTestRule.onNodeWithText("TERMINAL LOCKED").assertIsDisplayed()
        composeTestRule.onNodeWithText("Too many failed attempts. Try again in 25s.").assertIsDisplayed()
        composeTestRule.onNodeWithText("OVERVIEW").assertDoesNotExist()
        composeTestRule.onNodeWithText("ACTIVE EMERGENCY ALERTS").assertDoesNotExist()
    }

    @Test
    fun authorizedOverview_showsSituationAtGlance_andEmptyAuditState() {
        composeTestRule.setContent {
            AdminDashboardContent(
                stats = AdminOverviewStats(
                    totalNodes = 5,
                    connectedNodes = 2,
                    activeSosCount = 1,
                    totalAssignments = 3,
                    pendingAssignments = 1,
                    systemUptime = "12m 30s",
                    meshSyncState = "ACTIVE_MESH"
                ),
                nodes = emptyList(),
                assignments = emptyList(),
                config = AdminConfigUi(),
                auditLog = emptyList(),
                isAuthorized = true,
                isProvisioned = true,
                lockoutRemainingSeconds = 0L,
                sessionRemainingSeconds = 180L,
                authError = null,
                selectedAuditFilter = null,
                onNavigateBack = {},
                onUnlockWithPin = {},
                onUnlockWithBiometric = {},
                onProvisionPin = {},
                onLockAdmin = {},
                onExtendSession = {},
                onSelectAuditFilter = {},
                onExportAuditLog = { "" },
                onUpdateAssignmentStatus = { _, _ -> },
                onSetUseNearby = {},
                onSetUseMeshtastic = {},
                onSetBatteryOptimization = {}
            )
        }

        composeTestRule.onNodeWithText("ACTIVE EMERGENCY ALERTS").assertIsDisplayed()
        composeTestRule.onNodeWithText("AUTO-LOCK IN 03:00").assertIsDisplayed()
        composeTestRule.onNodeWithTag("overview_list").performScrollToNode(hasText("AUDIT TRAIL EMPTY"))
        composeTestRule.onNodeWithText("Audit Trail Empty", ignoreCase = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("overview_list").performScrollToNode(hasText("+5M EXTEND"))
        composeTestRule.onNodeWithText("+5M EXTEND").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun nodesTab_displaysHonestUnknownBatteryAndLastSeen_andEmptyStateWhenFiltered() {
        composeTestRule.setContent {
            AdminDashboardContent(
                stats = AdminOverviewStats(totalNodes = 1),
                nodes = listOf(
                    AdminNodeUi(
                        deviceId = "node-99",
                        displayName = "Ridge Relay",
                        connectionState = "KNOWN",
                        batteryLevel = null,
                        lastSeenTimestamp = 0L,
                        role = "PEER",
                        isVerified = false
                    )
                ),
                assignments = emptyList(),
                config = AdminConfigUi(),
                auditLog = emptyList(),
                isAuthorized = true,
                isProvisioned = true,
                lockoutRemainingSeconds = 0L,
                sessionRemainingSeconds = 250L,
                authError = null,
                selectedAuditFilter = null,
                onNavigateBack = {},
                onUnlockWithPin = {},
                onUnlockWithBiometric = {},
                onProvisionPin = {},
                onLockAdmin = {},
                onExtendSession = {},
                onSelectAuditFilter = {},
                onExportAuditLog = { "" },
                onUpdateAssignmentStatus = { _, _ -> },
                onSetUseNearby = {},
                onSetUseMeshtastic = {},
                onSetBatteryOptimization = {}
            )
        }

        composeTestRule.onNodeWithText("NODES").performClick()
        composeTestRule.onNodeWithText("Ridge Relay").assertIsDisplayed()
        composeTestRule.onNodeWithText("Battery: Unknown").assertIsDisplayed()
        composeTestRule.onNodeWithText("Last seen: Unknown").assertIsDisplayed()

        // Filter to CONNECTED (0 items) -> honest empty state
        composeTestRule.onNodeWithText("CONNECTED (0)").performClick()
        composeTestRule.onNodeWithText("NO NODES FOUND", ignoreCase = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun assignmentsAndConfigTabs_transitionAndResetConfirmationWork() {
        var updatedStatus = ""
        var nearbySet: Boolean? = null

        composeTestRule.setContent {
            AdminDashboardContent(
                stats = AdminOverviewStats(totalAssignments = 1, pendingAssignments = 1),
                nodes = emptyList(),
                assignments = listOf(
                    AdminAssignmentUi("a-1", "inc-77", "SAR-2", "MEDIC", "OFFERED", 1, "Treat injured hiker", 1000L)
                ),
                config = AdminConfigUi(useNearby = false, useMeshtastic = true, batteryOptimization = false),
                auditLog = emptyList(),
                isAuthorized = true,
                isProvisioned = true,
                lockoutRemainingSeconds = 0L,
                sessionRemainingSeconds = 250L,
                authError = null,
                selectedAuditFilter = null,
                onNavigateBack = {},
                onUnlockWithPin = {},
                onUnlockWithBiometric = {},
                onProvisionPin = {},
                onLockAdmin = {},
                onExtendSession = {},
                onSelectAuditFilter = {},
                onExportAuditLog = { "" },
                onUpdateAssignmentStatus = { _, s -> updatedStatus = s },
                onSetUseNearby = { nearbySet = it },
                onSetUseMeshtastic = {},
                onSetBatteryOptimization = {}
            )
        }

        composeTestRule.onNodeWithText("ASSIGNMENTS").performClick()
        composeTestRule.onNodeWithText("MARK ACCEPTED").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithText("MARK ACCEPTED").performClick()
        assertEquals("ACCEPTED", updatedStatus)

        composeTestRule.onNodeWithText("CONFIG").performClick()
        composeTestRule.onNodeWithTag("config_list").performScrollToNode(hasText("RESET"))
        composeTestRule.onNodeWithText("RESET").performClick()
        composeTestRule.onNodeWithText("RESET CONFIGURATION TO SAFE DEFAULTS?", ignoreCase = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("RESTORE DEFAULTS").performClick()
        assertTrue(nearbySet == true)
    }

    @Test
    fun gloveMode_scalesTouchTargetsTo56dp() {
        composeTestRule.setContent {
            AdminDashboardContent(
                stats = AdminOverviewStats(),
                nodes = emptyList(),
                assignments = emptyList(),
                config = AdminConfigUi(),
                auditLog = emptyList(),
                isAuthorized = true,
                isProvisioned = true,
                lockoutRemainingSeconds = 0L,
                sessionRemainingSeconds = 250L,
                authError = null,
                selectedAuditFilter = null,
                onNavigateBack = {},
                onUnlockWithPin = {},
                onUnlockWithBiometric = {},
                onProvisionPin = {},
                onLockAdmin = {},
                onExtendSession = {},
                onSelectAuditFilter = {},
                onExportAuditLog = { "" },
                onUpdateAssignmentStatus = { _, _ -> },
                onSetUseNearby = {},
                onSetUseMeshtastic = {},
                onSetBatteryOptimization = {}
            )
        }

        composeTestRule.onNodeWithContentDescription("Enable glove mode with 56dp touch targets").performClick()
        composeTestRule.onNodeWithText("+5M EXTEND").assertHeightIsAtLeast(56.dp)
    }
}
