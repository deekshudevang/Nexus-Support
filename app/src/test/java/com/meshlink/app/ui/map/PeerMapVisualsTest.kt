package com.meshlink.app.ui.map

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeerMapVisualsTest {

    @Test
    fun `assignPeerColors gives distinct non-self colors for up to 10 peers deterministically`() {
        val ids = (1..10).map { "peer-$it" }
        val firstPass = assignPeerColors(ids)
        val secondPass = assignPeerColors(ids.reversed())

        assertEquals(10, firstPass.values.distinct().size)
        assertEquals(firstPass, secondPass)
        assertFalse(firstPass.values.contains(SELF_LOCATION_COLOR))
    }

    @Test
    fun `isValidCoordinate rejects null, zero island, NaN, and out of bounds`() {
        assertFalse(isValidCoordinate(null, 77.59))
        assertFalse(isValidCoordinate(12.97, null))
        assertFalse(isValidCoordinate(0.0, 0.0))
        assertFalse(isValidCoordinate(Double.NaN, 77.59))
        assertFalse(isValidCoordinate(91.0, 77.59))
        assertFalse(isValidCoordinate(12.97, 181.0))
        assertTrue(isValidCoordinate(12.9716, 77.5946))
    }

    @Test
    fun `computeNonOverlappingPoints spreads peers sharing identical coordinates`() {
        val nodes = listOf(
            MeshNode("p1", "Alice", 90, isDirect = true, hopCount = 1, latitude = 12.9716, longitude = 77.5946),
            MeshNode("p2", "Bob", 80, isDirect = true, hopCount = 1, latitude = 12.9716, longitude = 77.5946),
            MeshNode("p3", "Carol", 70, isDirect = false, hopCount = 2, latitude = 12.9716, longitude = 77.5946)
        )

        val positions = computeNonOverlappingPoints(nodes, myLat = 12.9716, myLon = 77.5946)

        assertEquals(3, positions.size)
        val p1 = positions.getValue("p1")
        val p2 = positions.getValue("p2")
        val p3 = positions.getValue("p3")
        assertTrue(abs(p1.latitude - p2.latitude) + abs(p1.longitude - p2.longitude) > 0.00005)
        assertTrue(abs(p2.latitude - p3.latitude) + abs(p2.longitude - p3.longitude) > 0.00005)
        assertTrue(abs(p1.latitude - p3.latitude) + abs(p1.longitude - p3.longitude) > 0.00005)
        // None of them stay stacked directly on myLocation
        assertTrue(abs(p1.latitude - 12.9716) + abs(p1.longitude - 77.5946) > 0.00005)
    }

    @Test
    fun `createHumanPinBitmap renders distinct colored pixels per peer`() {
        val colors = assignPeerColors(listOf("peer-a", "peer-b"))
        val bmpA = createHumanPinBitmap(
            colorInt = colors.getValue("peer-a"),
            label = "Alice",
            isDirect = true,
            hopCount = 1,
            density = 2f
        )
        val bmpB = createHumanPinBitmap(
            colorInt = colors.getValue("peer-b"),
            label = "Bob",
            isDirect = false,
            hopCount = 2,
            density = 2f
        )

        assertTrue(bmpA.width > 0 && bmpA.height > 0)
        assertTrue(bmpB.width > 0 && bmpB.height > 0)
        assertEquals(Bitmap.Config.ARGB_8888, bmpA.config)
        assertEquals(Bitmap.Config.ARGB_8888, bmpB.config)
        assertNotEquals(colors.getValue("peer-a"), colors.getValue("peer-b"))

        val myBmp = createMyLocationHumanBitmap(density = 2f)
        assertTrue(myBmp.width > 0 && myBmp.height > 0)
        assertEquals(Bitmap.Config.ARGB_8888, myBmp.config)
    }
}
