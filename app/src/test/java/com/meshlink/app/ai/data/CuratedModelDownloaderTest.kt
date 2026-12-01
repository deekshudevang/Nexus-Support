package com.meshlink.app.ai.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.ai.domain.ModelAssetManager
import com.meshlink.app.ai.model.AiError
import com.meshlink.app.ai.model.AiResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CuratedModelDownloaderTest {

    private lateinit var app: Application
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "ai_models/downloads").deleteRecursively()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `resumes partial download via HTTP Range 206, verifies SHA-256, and activates via ModelAssetManager`() = runTest {
        val fullPayload = ByteArray(4096) { idx -> (idx % 251).toByte() }
        val expectedSha = sha256Hex(fullPayload)
        val prefix = fullPayload.copyOfRange(0, 1500)
        val remainder = fullPayload.copyOfRange(1500, fullPayload.size)

        val dlDir = File(app.filesDir, "ai_models/downloads").apply { mkdirs() }
        val partFile = File(dlDir, "gemma-test.task")
        partFile.writeBytes(prefix)

        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 1500-${fullPayload.size - 1}/${fullPayload.size}")
                .setBody(Buffer().write(remainder))
        )

        val assetManager = mockk<ModelAssetManager>()
        val installed = File(app.filesDir, "ai_models/slots/active/gemma-test.task")
        coEvery { assetManager.importModelFromUri(any(), expectedSha, any()) } returns AiResult.Success(installed)

        val entry = CuratedModelEntry(
            modelId = "gemma-test",
            displayName = "Gemma Test",
            revision = "1.0",
            format = "mediapipe_task",
            runtime = "tasks-genai",
            fileName = "gemma-test.task",
            sizeBytes = fullPayload.size.toLong(),
            sha256Checksum = expectedSha,
            downloadUrl = server.url("/models/gemma-test.task").toString(),
            license = "Test",
            capabilities = listOf("rag"),
            minRamMb = 1024L,
        )

        val downloader = CuratedModelDownloader(app, assetManager, OkHttpClient())
        val result = downloader.downloadAndInstall(entry)

        assertTrue(result is AiResult.Success)
        val recorded = server.takeRequest()
        assertEquals("bytes=1500-", recorded.getHeader("Range"))
        coVerify(exactly = 1) { assetManager.importModelFromUri(any(), expectedSha, any()) }
        assertFalse("Partial download file should be cleaned after verified import", partFile.exists())
    }

    @Test
    fun `rejects tampered payload on SHA-256 mismatch and deletes corrupt part file`() = runTest {
        val badPayload = ByteArray(2048) { 0x5A }
        val wrongSha = "0".repeat(64)

        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(badPayload)))

        val assetManager = mockk<ModelAssetManager>(relaxed = true)
        val entry = CuratedModelEntry(
            modelId = "gemma-corrupt",
            displayName = "Corrupt Test",
            revision = "1.0",
            format = "mediapipe_task",
            runtime = "tasks-genai",
            fileName = "gemma-corrupt.task",
            sizeBytes = badPayload.size.toLong(),
            sha256Checksum = wrongSha,
            downloadUrl = server.url("/models/gemma-corrupt.task").toString(),
            license = "Test",
            capabilities = emptyList(),
            minRamMb = 1024L,
        )

        val downloader = CuratedModelDownloader(app, assetManager, OkHttpClient())
        val result = downloader.downloadAndInstall(entry)

        assertTrue(result is AiResult.Failure)
        assertTrue((result as AiResult.Failure).error is AiError.ModelCorrupt)
        coVerify(exactly = 0) { assetManager.importModelFromUri(any(), any(), any()) }
        assertFalse(File(app.filesDir, "ai_models/downloads/gemma-corrupt.task").exists())
    }

    @Test
    fun `parses curated_models json catalog cleanly`() {
        val catalog = CuratedModelCatalog(app).loadCatalog()
        assertTrue(catalog.isNotEmpty())
        assertEquals(64, catalog.first().sha256Checksum.length)
    }
}
