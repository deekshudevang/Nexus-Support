package com.meshlink.app.map

import android.content.Context
import com.meshlink.app.data.local.dao.OfflineMapRegionDao
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.domain.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapDataManagerTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private lateinit var appContext: Context
    private lateinit var mapsDir: File
    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setup() {
        appContext = RuntimeEnvironment.getApplication()
        mapsDir = File(appContext.filesDir, "offline_maps").apply {
            deleteRecursively()
            mkdirs()
        }
        ShadowStatFs.registerStats(mapsDir.absolutePath, 100_000, 80_000, 80_000)
        mockWebServer = MockWebServer()
    }

    @After
    fun teardown() {
        runCatching { mockWebServer.shutdown() }
        mapsDir.deleteRecursively()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun createBackend(baseUrl: String): MeshBackendService = Retrofit.Builder()
        .baseUrl(baseUrl)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(MeshBackendService::class.java)

    private fun fakeSettings(baseUrl: String, maxMb: Int = 512): SettingsRepository {
        val repo = mockk<SettingsRepository>(relaxed = true)
        every { repo.getEffectiveBackendBaseUrl() } returns baseUrl
        every { repo.getEffectiveGatewayKey() } returns "meshlink_gw_dev_secret"
        every { repo.offlineMapCacheMaxMb } returns flowOf(maxMb)
        return repo
    }

    @Test
    fun `catalog contains only India Mapsforge v5 URLs`() {
        val manager = MapDataManager(appContext)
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

    @Test
    fun `downloadCellRegionForLocation sends only snapped cell never raw coords and verifies sha256`() = runTest {
        val lat = 12.9716
        val lon = 77.5946
        val cell = MapGridSnapper.snapToCell(lat, lon)
        val regionId = MapGridSnapper.buildRegionId(cell, 20)
        val header = "mapsforge binary OSM\u0000\u0000\u0000\u0005".toByteArray(Charsets.US_ASCII)
        val mapBytes = header + ByteArray(256) { (it % 127).toByte() }
        val sha = sha256Hex(mapBytes)
        var capturedPostBody = ""

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/v1/maps/regions" -> {
                        capturedPostBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "region_id": "$regionId",
                              "cell": "$cell",
                              "radius_km": 20,
                              "status": "ready",
                              "size_bytes": ${mapBytes.size},
                              "sha256": "$sha",
                              "bbox": [12.75, 77.38, 13.20, 77.82],
                              "data_version": "india-2026-11",
                              "updated_at": 1700000000,
                              "expires_at": 1702592000
                            }
                            """.trimIndent()
                        )
                    }
                    "/api/v1/maps/regions/$regionId/download" -> {
                        MockResponse().setResponseCode(200)
                            .setHeader("Content-Length", mapBytes.size)
                            .setBody(okio.Buffer().write(mapBytes))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        mockWebServer.start()
        val baseUrl = mockWebServer.url("/").toString()
        val dao = mockk<OfflineMapRegionDao>(relaxed = true)
        coEvery { dao.getAllRegions() } returns emptyList()
        coEvery { dao.getReadyOldestFirst() } returns emptyList()

        val manager = MapDataManager(
            context = appContext,
            offlineMapRegionDao = dao,
            backendService = createBackend(baseUrl),
            settingsRepository = fakeSettings(baseUrl),
            okHttpClient = OkHttpClient(),
            localDeviceId = "test-dev-1"
        )

        val ok = manager.downloadCellRegionForLocation(lat, lon, 20)
        assertTrue("Expected cell download to succeed", ok)
        assertTrue(manager.isDownloaded(regionId))
        assertTrue(capturedPostBody.contains(cell))
        assertFalse("Must never leak exact latitude", capturedPostBody.contains("12.9716"))
        assertFalse("Must never leak exact longitude", capturedPostBody.contains("77.5946"))
        coVerify { dao.upsert(match { it.id == regionId && it.status == "READY" && it.sha256 == sha }) }
    }

    @Test
    fun `downloadFileWithResume resumes via HTTP Range 206 and rejects checksum mismatch`() = runTest {
        val fullBytes = "mapsforge binary OSM\u0000\u0000\u0000\u0005".toByteArray(Charsets.US_ASCII) + ByteArray(200) { 42 }
        val sha = sha256Hex(fullBytes)
        val regionId = "cell_162_969_r10"
        val partialTmp = File(mapsDir, "$regionId.map.tmp")
        partialTmp.writeBytes(fullBytes.copyOfRange(0, 64))
        var seenRangeHeader: String? = null

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenRangeHeader = request.getHeader("Range")
                if (request.path == "/dl-ok") {
                    val rest = fullBytes.copyOfRange(64, fullBytes.size)
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 64-${fullBytes.size - 1}/${fullBytes.size}")
                        .setBody(okio.Buffer().write(rest))
                }
                if (request.path == "/dl-corrupt") {
                    return MockResponse().setResponseCode(200).setBody("<html>bad gateway</html>")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        mockWebServer.start()

        val manager = MapDataManager(
            context = appContext,
            offlineMapRegionDao = mockk(relaxed = true),
            backendService = null,
            settingsRepository = fakeSettings(mockWebServer.url("/").toString()),
            okHttpClient = OkHttpClient(),
            localDeviceId = "test-dev-2"
        )

        val resumed = manager.downloadFileWithResume(
            regionId = regionId,
            downloadUrl = mockWebServer.url("/dl-ok").toString(),
            expectedSize = fullBytes.size.toLong(),
            expectedSha256 = sha,
            extraHeaders = emptyMap(),
            onProgress = null
        )
        assertTrue(resumed)
        assertEquals("bytes=64-", seenRangeHeader)
        assertTrue(manager.isDownloaded(regionId))

        val badOk = manager.downloadFileWithResume(
            regionId = "cell_163_969_r10",
            downloadUrl = mockWebServer.url("/dl-corrupt").toString(),
            expectedSize = 18L,
            expectedSha256 = sha,
            extraHeaders = emptyMap(),
            onProgress = null
        )
        assertFalse(badOk)
        assertFalse(manager.isDownloaded("cell_163_969_r10"))
    }

    @Test
    fun `enforceLruCacheBudget deletes oldest accessed map files over cap`() = runTest {
        val oldFile = File(mapsDir, "cell_10_10_r10.map").apply { writeBytes(ByteArray(1_200_000)) }
        val newFile = File(mapsDir, "cell_11_11_r10.map").apply { writeBytes(ByteArray(800_000)) }
        val oldEntity = OfflineMapRegionEntity(
            "cell_10_10_r10",
            "cell_10_10",
            "Old",
            10,
            "READY",
            10.0,
            10.0,
            11.0,
            11.0,
            oldFile.name,
            oldFile.length(),
            oldFile.length(),
            createdAt = 100,
            updatedAt = 100,
            lastAccessedAt = 100
        )
        val newEntity = OfflineMapRegionEntity(
            "cell_11_11_r10",
            "cell_11_11",
            "New",
            10,
            "READY",
            11.0,
            11.0,
            12.0,
            12.0,
            newFile.name,
            newFile.length(),
            newFile.length(),
            createdAt = 200,
            updatedAt = 200,
            lastAccessedAt = 999
        )

        val dao = mockk<OfflineMapRegionDao>(relaxed = true)
        coEvery { dao.getReadyOldestFirst() } returns listOf(oldEntity, newEntity)
        val manager = MapDataManager(
            context = appContext,
            offlineMapRegionDao = dao,
            backendService = null,
            settingsRepository = fakeSettings("http://localhost/", maxMb = 1),
            okHttpClient = OkHttpClient(),
            localDeviceId = "test-dev-3"
        )

        manager.enforceLruCacheBudget()
        assertFalse(oldFile.exists())
        assertTrue(newFile.exists())
        coVerify { dao.deleteById("cell_10_10_r10") }
    }

    @Test
    fun `skips static gateway key header when ECDSA KeyProvider and OkHttpClient are present`() = runTest {
        val mapBytes = "mapsforge binary OSM\u0000\u0000\u0000\u0005".toByteArray(Charsets.US_ASCII) + ByteArray(64)
        val sha = sha256Hex(mapBytes)
        var capturedDownloadGwHeader: String? = "UNSET"

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path == "/api/v1/maps/regions" -> MockResponse().setResponseCode(200).setBody(
                        "{\"region_id\":\"cell_162_969_r10\",\"cell\":\"cell_162_969\",\"radius_km\":10," +
                            "\"status\":\"ready\",\"bbox\":[12.9,77.5,13.0,77.6],\"size_bytes\":${mapBytes.size}," +
                            "\"sha256\":\"$sha\",\"data_version\":\"2026\",\"expires_at\":9999999999}"
                    )
                    request.path?.endsWith("/download") == true -> {
                        capturedDownloadGwHeader = request.getHeader("X-Gateway-Key")
                        MockResponse().setResponseCode(200).setBody(okio.Buffer().write(mapBytes))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        mockWebServer.start()

        val keyProvider = mockk<com.meshlink.app.crypto.identity.KeyProvider>(relaxed = true)
        every { keyProvider.deviceId } returns "ecdsa-dev-123456"
        val mockApi = mockk<MeshBackendService>()
        coEvery { mockApi.requestMapRegion(any(), any(), any()) } returns retrofit2.Response.success(
            com.meshlink.app.data.remote.MapRegionResponseDto(
                regionId = "cell_162_969_r10",
                cell = "cell_162_969",
                radiusKm = 10,
                status = "ready",
                bbox = listOf(12.9, 77.5, 13.0, 77.6),
                sizeBytes = mapBytes.size.toLong(),
                sha256 = sha,
                dataVersion = "2026",
                expiresAt = 9999999999L
            )
        )

        val manager = MapDataManager(
            context = appContext,
            offlineMapRegionDao = mockk(relaxed = true),
            backendService = mockApi,
            settingsRepository = fakeSettings(mockWebServer.url("/").toString()),
            okHttpClient = OkHttpClient(),
            localDeviceId = "ecdsa-dev-123456",
            keyProvider = keyProvider
        )

        assertTrue(manager.downloadCellRegionForLocation(12.9716, 77.5946, 10))
        coVerify { mockApi.requestMapRegion(any(), null, "ecdsa-dev-123456") }
        assertEquals(null, capturedDownloadGwHeader)
    }

    @Test
    fun `reports actionable message on HTTP 503 when server OSM extract is unseeded`() = runTest {
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(503)
                    .setBody("""{"detail":"OSM extract not seeded"}""")
            }
        }
        mockWebServer.start()
        val baseUrl = mockWebServer.url("/").toString()
        val dao = mockk<OfflineMapRegionDao>(relaxed = true)

        val manager = MapDataManager(
            context = appContext,
            offlineMapRegionDao = dao,
            backendService = createBackend(baseUrl),
            settingsRepository = fakeSettings(baseUrl),
            okHttpClient = OkHttpClient(),
            localDeviceId = "test-dev-503"
        )

        val ok = manager.downloadCellRegionForLocation(12.9716, 77.5946, 10)
        assertFalse(ok)
        val errState = manager.downloadStates.value["cell_162_969_r10"] as? DownloadState.Error
        assertTrue(errState?.message?.contains("503") == true)
        assertTrue(errState?.message?.contains("fallback") == true)
    }
}
