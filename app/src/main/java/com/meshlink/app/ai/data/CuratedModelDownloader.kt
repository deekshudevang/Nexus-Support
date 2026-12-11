package com.meshlink.app.ai.data

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import com.meshlink.app.ai.domain.ModelAssetManager
import com.meshlink.app.ai.model.AiError
import com.meshlink.app.ai.model.AiResult
import com.meshlink.app.ai.security.AiLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class ModelDownloadProgress(
    val modelId: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val isDownloading: Boolean = true
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

/**
 * Resumable HTTP Range downloader for curated offline AI models with mandatory SHA-256
 * verification prior to staging and activation. Keeps partial `.part` files on network interruption
 * and deletes corrupt downloads immediately on hash mismatch.
 */
@Singleton
class CuratedModelDownloader private constructor(
    private val context: Context,
    private val modelAssetManager: ModelAssetManager,
    private val httpClient: OkHttpClient,
    @Suppress("UNUSED_PARAMETER") unused: Unit
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        modelAssetManager: ModelAssetManager
    ) : this(
        context = context,
        modelAssetManager = modelAssetManager,
        httpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build(),
        unused = Unit
    )

    @VisibleForTesting
    constructor(
        context: Context,
        modelAssetManager: ModelAssetManager,
        httpClient: OkHttpClient
    ) : this(context, modelAssetManager, httpClient, Unit)

    private val _progress = MutableStateFlow<ModelDownloadProgress?>(null)
    val progress: StateFlow<ModelDownloadProgress?> = _progress.asStateFlow()

    suspend fun downloadAndInstall(entry: CuratedModelEntry): AiResult<File> = withContext(Dispatchers.IO) {
        val downloadDir = File(context.filesDir, "ai_models/downloads").apply { mkdirs() }
        val partFile = File(downloadDir, entry.fileName)
        var existingBytes = if (partFile.exists()) partFile.length() else 0L

        if (entry.sizeBytes > 0L && existingBytes > entry.sizeBytes) {
            partFile.delete()
            existingBytes = 0L
        }

        try {
            if (entry.sizeBytes <= 0L || existingBytes < entry.sizeBytes) {
                val reqBuilder = Request.Builder().url(entry.downloadUrl).get()
                if (existingBytes > 0L) {
                    reqBuilder.addHeader("Range", "bytes=$existingBytes-")
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    when {
                        resp.code == 416 && entry.sizeBytes > 0L && existingBytes >= entry.sizeBytes -> {
                            AiLogger.i("CuratedModelDownloader: partial file already complete (${existingBytes}B)")
                        }
                        !resp.isSuccessful -> {
                            return@withContext AiResult.Failure(
                                AiError.RuntimeError(
                                    "Download failed (HTTP ${resp.code}). Keep partial download to resume later or use Import Model (SAF)."
                                )
                            )
                        }
                        else -> {
                            val append = resp.code == 206 && existingBytes > 0L
                            if (!append && partFile.exists()) {
                                partFile.delete()
                                existingBytes = 0L
                            }
                            val body = resp.body ?: return@withContext AiResult.Failure(
                                AiError.RuntimeError("Empty response body from model host")
                            )
                            val reportedRemaining = body.contentLength().takeIf { it > 0L } ?: 0L
                            val totalExpected = if (entry.sizeBytes > 0L) entry.sizeBytes else existingBytes + reportedRemaining

                            var downloaded = existingBytes
                            _progress.value = ModelDownloadProgress(entry.modelId, downloaded, totalExpected, true)

                            val buf = ByteArray(65536)
                            body.byteStream().use { input ->
                                FileOutputStream(partFile, append).use { output ->
                                    var read: Int
                                    while (input.read(buf).also { read = it } != -1) {
                                        output.write(buf, 0, read)
                                        downloaded += read
                                        _progress.value = ModelDownloadProgress(entry.modelId, downloaded, totalExpected, true)
                                    }
                                    output.flush()
                                }
                            }
                        }
                    }
                }
            }

            val actualSha = computeSha256(partFile)
            if (!actualSha.equals(entry.sha256Checksum, ignoreCase = true)) {
                partFile.delete()
                return@withContext AiResult.Failure(
                    AiError.ModelCorrupt(
                        "SHA-256 verification failed for ${entry.displayName}: expected ${entry.sha256Checksum.take(
                            12
                        )}..., got ${actualSha.take(12)}..."
                    )
                )
            }

            return@withContext modelAssetManager.importModelFromUri(
                sourceUri = Uri.fromFile(partFile),
                expectedSha256 = entry.sha256Checksum,
                manifest = entry.toModelManifest()
            ).also { result ->
                if (result.isSuccess) {
                    partFile.delete()
                }
            }
        } catch (e: Exception) {
            AiLogger.w("CuratedModelDownloader interrupted for ${entry.modelId}: ${e.message}")
            return@withContext AiResult.Failure(
                AiError.RuntimeError(
                    "Download interrupted (${e.message ?: "network error"}). Progress saved for resume, or use Import Model (SAF)."
                )
            )
        } finally {
            _progress.value = null
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        file.inputStream().use { input ->
            var read: Int
            while (input.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
