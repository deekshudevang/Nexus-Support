package com.meshlink.app.domain.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapGridSnapperTest {

    @Test
    fun `snapToCell matches backend grid cell formula for Bengaluru`() {
        val cell = MapGridSnapper.snapToCell(12.9716, 77.5946)
        assertEquals("cell_162_969", cell)
        assertEquals("cell_162_969_r20", MapGridSnapper.buildRegionId(cell, 20))
    }

    @Test
    fun `clamps radius strictly to 5-30 km`() {
        assertEquals(5, MapGridSnapper.clampRadiusKm(1))
        assertEquals(30, MapGridSnapper.clampRadiusKm(100))
        assertEquals(20, MapGridSnapper.clampRadiusKm(20))
    }

    @Test
    fun `trigger fires when user moves within 5 km of edge or monthly version advances`() {
        val (latIdx, lonIdx) = MapGridSnapper.parseCellId("cell_162_969")
        val bbox = MapGridSnapper.computeCellBbox(latIdx, lonIdx, 20)
        val regionTuple = Triple("cell_162_969_r20", bbox, "india-2026-11")

        // Center of cell -> far from edges, same version -> no download needed
        assertFalse(
            MapGridSnapper.shouldAutoDownloadForLocation(
                lat = 13.0,
                lon = 77.56,
                readyRegions = listOf(regionTuple),
                edgeThresholdKm = 5,
                latestVersion = "india-2026-11"
            )
        )

        // Within 1 km of southern bbox edge -> trigger new region download
        assertTrue(
            MapGridSnapper.shouldAutoDownloadForLocation(
                lat = bbox.minLat + 0.005,
                lon = 77.56,
                readyRegions = listOf(regionTuple),
                edgeThresholdKm = 5,
                latestVersion = "india-2026-11"
            )
        )

        // Same location, new monthly version -> trigger refresh
        assertTrue(
            MapGridSnapper.shouldAutoDownloadForLocation(
                lat = 13.0,
                lon = 77.56,
                readyRegions = listOf(regionTuple),
                edgeThresholdKm = 5,
                latestVersion = "india-2026-12"
            )
        )
    }

    @Test
    fun `fallback zone picker maps Indian metros to right regional extract`() {
        assertEquals("southern-zone", MapGridSnapper.pickFallbackIndiaZoneId(12.9716, 77.5946))
        assertEquals("northern-zone", MapGridSnapper.pickFallbackIndiaZoneId(28.6139, 77.2090))
        assertEquals("western-zone", MapGridSnapper.pickFallbackIndiaZoneId(19.0760, 72.8777))
        assertEquals("eastern-zone", MapGridSnapper.pickFallbackIndiaZoneId(22.5726, 88.3639))
    }
}
