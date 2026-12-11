package com.meshlink.app.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapRegion
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.theme.MeshLinkTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineMapsUiTest {

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun `map download screen shows privacy note, radius estimate, download CTA, and OSM attribution`() {
        var clickedDownload = false
        var clickedCenter = false
        val activeRegion = OfflineMapRegionEntity(
            id = "cell_162_969_r20",
            cellId = "cell_162_969",
            displayName = "My Area (20 km)",
            radiusKm = 20,
            status = "DOWNLOADING",
            bboxMinLat = 12.76,
            bboxMinLon = 77.32,
            bboxMaxLat = 13.23,
            bboxMaxLon = 77.88,
            fileName = "cell_162_969_r20.map",
            sizeBytes = 34_000_000L,
            downloadedBytes = 15_000_000L,
            createdAt = 1700000000L,
            updatedAt = 1700000000L,
            lastAccessedAt = 1700000000L
        )

        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                MapDownloadContent(
                    regions = listOf(activeRegion),
                    fallbackRegions = listOf(
                        MapRegion("southern-zone", "India - Southern Zone", "https://example.invalid/s.map", 545_000_000L)
                    ),
                    downloadStates = mapOf(
                        "cell_162_969_r20" to DownloadState.Downloading(0.45f, 15_300_000L, 34_000_000L)
                    ),
                    autoDownload = true,
                    wifiOnly = true,
                    radiusKm = 20,
                    estimatedSizeMb = 34,
                    storageUsedBytes = 34_000_000L,
                    availableBytes = 2_000_000_000L,
                    cacheMaxMb = 512,
                    customCenter = null,
                    statusMessage = null,
                    isFallbackDownloaded = { false },
                    onNavigateBack = {},
                    onRadiusChange = {},
                    onAutoDownloadChange = {},
                    onWifiOnlyChange = {},
                    onDownloadMyArea = { clickedDownload = true },
                    onOpenCenterPicker = { clickedCenter = true },
                    onClearCustomCenter = {},
                    onPauseRegion = {},
                    onResumeRegion = {},
                    onCancelRegion = {},
                    onRequestDeleteRegion = {},
                    onDownloadFallbackZone = {}
                )
            }
        }

        composeRule.onNodeWithText("Location Privacy Guarantee").assertIsDisplayed()
        composeRule.onNodeWithText("Your Area Map (20 km radius)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Download my area").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(clickedDownload)
        composeRule.onNodeWithText("Choose center on map").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(clickedCenter)
        val listNode = composeRule.onNode(hasScrollToIndexAction())
        listNode.performScrollToNode(hasText("My Area (20 km)"))
        composeRule.onNodeWithText("My Area (20 km)").assertIsDisplayed()
        composeRule.onNodeWithText("Pause").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performScrollTo().assertIsDisplayed()
        listNode.performScrollToNode(hasText("Map data © OpenStreetMap contributors (ODbL). Rendered on-device via Mapsforge 0.20.0."))
        composeRule.onNodeWithText(
            "Map data © OpenStreetMap contributors (ODbL). Rendered on-device via Mapsforge 0.20.0."
        ).assertIsDisplayed()
    }

    @Test
    fun `map status chip, outside map banner, and OSM attribution render all offline and online states`() {
        var recentered = false
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.SUNLIGHT) {
                Column {
                    MapTileStatusChip(offlineMapCount = 2, downloadProgressPct = null, hasNetwork = false, onClick = {})
                    MapTileStatusChip(offlineMapCount = 0, downloadProgressPct = 62, hasNetwork = true, onClick = {})
                    MapTileStatusChip(offlineMapCount = 0, downloadProgressPct = null, hasNetwork = true, onClick = {})
                    MapTileStatusChip(offlineMapCount = 0, downloadProgressPct = null, hasNetwork = false, onClick = {})
                    OutsideDownloadedAreaBanner(onRecenter = { recentered = true }, onDownloadArea = {})
                    OsmAttributionBadge()
                }
            }
        }

        composeRule.onNodeWithText("Offline map ready (2)").assertIsDisplayed()
        composeRule.onNodeWithText("Downloading 62%").assertIsDisplayed()
        composeRule.onNodeWithText("Using online tiles").assertIsDisplayed()
        composeRule.onNodeWithText("No map for this area").assertIsDisplayed()
        composeRule.onNodeWithText("Outside your downloaded map").assertIsDisplayed()
        composeRule.onNodeWithText("Re-center").assertIsDisplayed().performClick()
        assertTrue(recentered)
        composeRule.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()
    }
}
