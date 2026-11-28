package com.meshlink.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapDataManagerTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun `catalog contains only India Mapsforge v5 URLs`() {
        val manager = MapDataManager(RuntimeEnvironment.getApplication())
        assertEquals(6, manager.availableRegions.size)
        assertTrue(manager.availableRegions.all { it.name.startsWith("India - ") })
        assertTrue(manager.availableRegions.all { it.downloadUrl.startsWith("https://download.mapsforge.org/maps/v5/asia/india/") })
    }

    @Test
    fun `isValidMapsforgeFile accepts genuine binary header and rejects empty or corrupt files`() {
        val validFile = File(tmpDir.root, "southern-zone.map")
        validFile.writeBytes("mapsforge binary OSM\u0000\u0000\u0000\u0005".toByteArray(Charsets.US_ASCII) + ByteArray(64))
        assertTrue(MapDataManager.isValidMapsforgeFile(validFile))

        val corruptHtml = File(tmpDir.root, "corrupt.map")
        corruptHtml.writeText("<html>404 Not Found</html>")
        assertFalse(MapDataManager.isValidMapsforgeFile(corruptHtml))

        val emptyFile = File(tmpDir.root, "empty.map")
        emptyFile.createNewFile()
        assertFalse(MapDataManager.isValidMapsforgeFile(emptyFile))
    }
}
