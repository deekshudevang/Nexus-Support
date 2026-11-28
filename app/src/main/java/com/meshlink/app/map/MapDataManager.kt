package com.meshlink.app.map

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MapRegion(
    val id: String,
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

sealed class DownloadState {
    object Idle : DownloadState()
    data class Downloading(val progress: Float) : DownloadState()
    object Success : DownloadState()
    data class Error(val message: String) : DownloadState()
}

@Singleton
class MapDataManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val mapsDir = File(context.filesDir, "offline_maps").apply {
        if (!exists()) mkdirs()
    }

    private val _downloadStates = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val downloadStates: StateFlow<Map<String, DownloadState>> = _downloadStates.asStateFlow()

    companion object {
        private const val MAPSFORGE_MAGIC = "mapsforge binary OSM"

        /**
         * Verifies that [file] exists, is non-empty, and starts with the Mapsforge v3+ binary header.
         */
        fun isValidMapsforgeFile(file: File): Boolean {
            if (!file.exists() || !file.isFile || file.length() < MAPSFORGE_MAGIC.length) return false
            return try {
                val buf = ByteArray(MAPSFORGE_MAGIC.length)
                file.inputStream().use { input ->
                    val read = input.read(buf)
                    read == MAPSFORGE_MAGIC.length && String(buf, Charsets.US_ASCII) == MAPSFORGE_MAGIC
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    // India-only regional extracts hosted on the official Mapsforge v5 CDN.
    val availableRegions = listOf(
        MapRegion("central-zone", "India - Central Zone", "https://download.mapsforge.org/maps/v5/asia/india/central-zone.map", 331095995),
        MapRegion("eastern-zone", "India - Eastern Zone", "https://download.mapsforge.org/maps/v5/asia/india/eastern-zone.map", 222254830),
        MapRegion("north-eastern-zone", "India - North-Eastern Zone", "https://download.mapsforge.org/maps/v5/asia/india/north-eastern-zone.map", 122382938),
        MapRegion("northern-zone", "India - Northern Zone", "https://download.mapsforge.org/maps/v5/asia/india/northern-zone.map", 217782259),
        MapRegion("southern-zone", "India - Southern Zone", "https://download.mapsforge.org/maps/v5/asia/india/southern-zone.map", 545560318),
        MapRegion("western-zone", "India - Western Zone", "https://download.mapsforge.org/maps/v5/asia/india/western-zone.map", 213018151)
    )

    suspend fun downloadRegionalMap(regionId: String, downloadUrl: String): Boolean {
        return withContext(Dispatchers.IO) {
            val destFile = File(mapsDir, "$regionId.map")
            val tempFile = File(mapsDir, "$regionId.map.tmp")

            if (isValidMapsforgeFile(destFile)) {
                updateState(regionId, DownloadState.Success)
                return@withContext true
            }
            if (destFile.exists()) destFile.delete()
            if (tempFile.exists()) tempFile.delete()

            try {
                updateState(regionId, DownloadState.Downloading(0f))
                val url = URL(downloadUrl)
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "NexusSupport/1.0")
                    connect()
                }

                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    updateState(regionId, DownloadState.Error("HTTP ${connection.responseCode}"))
                    return@withContext false
                }

                val fileLength = connection.contentLengthLong
                connection.inputStream.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total: Long = 0
                        var bytesRead: Int
                        var lastProgressUpdate = System.currentTimeMillis()

                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            total += bytesRead
                            output.write(buffer, 0, bytesRead)

                            val now = System.currentTimeMillis()
                            if (fileLength > 0 && now - lastProgressUpdate > 150) {
                                val progress = (total.toFloat() / fileLength.toFloat()).coerceIn(0f, 1f)
                                updateState(regionId, DownloadState.Downloading(progress))
                                lastProgressUpdate = now
                            }
                        }
                        output.fd.sync()
                    }
                }

                if (!isValidMapsforgeFile(tempFile)) {
                    tempFile.delete()
                    updateState(regionId, DownloadState.Error("Invalid Mapsforge file header"))
                    return@withContext false
                }

                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
                updateState(regionId, DownloadState.Success)
                true
            } catch (e: Exception) {
                Timber.e(e, "MapDataManager: Failed to download map for $regionId")
                if (tempFile.exists()) tempFile.delete()
                if (destFile.exists()) destFile.delete()
                updateState(regionId, DownloadState.Error(e.localizedMessage ?: "Download failed"))
                false
            }
        }
    }

    private fun updateState(regionId: String, state: DownloadState) {
        val currentMap = _downloadStates.value.toMutableMap()
        currentMap[regionId] = state
        _downloadStates.value = currentMap
    }

    fun isDownloaded(regionId: String): Boolean {
        return isValidMapsforgeFile(File(mapsDir, "$regionId.map"))
    }

    fun getAvailableOfflineMaps(): List<File> {
        return mapsDir.listFiles { file -> isValidMapsforgeFile(file) }?.toList() ?: emptyList()
    }
}
