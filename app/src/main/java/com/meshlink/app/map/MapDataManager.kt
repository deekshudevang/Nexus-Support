package com.meshlink.app.map

import android.content.Context
import android.os.StatFs
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.dao.OfflineMapRegionDao
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.data.remote.MapRegionRequestDto
import com.meshlink.app.data.remote.MapRegionResponseDto
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.domain.map.MapBoundingBox
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

data class MapRegion(
    val id: String,
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

sealed class DownloadState {
    object Idle : DownloadState()
    data class Downloading(val progress: Float, val downloadedBytes: Long = 0L, val totalBytes: Long = 0L) : DownloadState()
    object Paused : DownloadState()
    object Success : DownloadState()
    data class Error(val message: String, val isLowStorage: Boolean = false) : DownloadState()
}

@Singleton
class MapDataManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val offlineMapRegionDao: OfflineMapRegionDao? = null,
    private val backendService: MeshBackendService? = null,
    private val settingsRepository: SettingsRepository? = null,
    private val okHttpClient: OkHttpClient? = null,
    @Named("localDeviceId") private val localDeviceId: String = "android-device",
    private val keyProvider: KeyProvider? = null
) {
    /** Secondary constructor preserving pure unit test compatibility. */
    constructor(context: Context) : this(context, null, null, null, null, "test-device", null)

    private val mapsDir = File(context.filesDir, "offline_maps").apply {
        if (!exists()) mkdirs()
    }

    private val _downloadStates = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val downloadStates: StateFlow<Map<String, DownloadState>> = _downloadStates.asStateFlow()

    private val pausedRegions = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val cancelledRegions = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val regionsFlow: Flow<List<OfflineMapRegionEntity>>
        get() = offlineMapRegionDao?.getAllRegionsFlow() ?: flowOf(emptyList())

    companion object {
        private const val MAPSFORGE_MAGIC = "mapsforge binary OSM"
        private const val MIN_STORAGE_HEADROOM_BYTES = 32L * 1024L * 1024L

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

        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(65536)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    // India-only fallback zone catalog (used only if per-cell generator backend is unreachable/unconfigured)
    val availableRegions = listOf(
        MapRegion("central-zone", "India - Central Zone", "https://download.mapsforge.org/maps/v5/asia/india/central-zone.map", 331095995),
        MapRegion("eastern-zone", "India - Eastern Zone", "https://download.mapsforge.org/maps/v5/asia/india/eastern-zone.map", 222254830),
        MapRegion(
            "north-eastern-zone",
            "India - North-Eastern Zone",
            "https://download.mapsforge.org/maps/v5/asia/india/north-eastern-zone.map",
            122382938
        ),
        MapRegion(
            "northern-zone",
            "India - Northern Zone",
            "https://download.mapsforge.org/maps/v5/asia/india/northern-zone.map",
            217782259
        ),
        MapRegion(
            "southern-zone",
            "India - Southern Zone",
            "https://download.mapsforge.org/maps/v5/asia/india/southern-zone.map",
            545560318
        ),
        MapRegion("western-zone", "India - Western Zone", "https://download.mapsforge.org/maps/v5/asia/india/western-zone.map", 213018151)
    )

    fun availableStorageBytes(): Long {
        return try {
            StatFs(mapsDir.absolutePath).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    fun hasEnoughFreeSpace(expectedBytes: Long): Boolean {
        val needed = expectedBytes.coerceAtLeast(10L * 1024L * 1024L) + MIN_STORAGE_HEADROOM_BYTES
        return availableStorageBytes() >= needed
    }

    fun totalOfflineStorageBytes(): Long = getAvailableOfflineMaps().sumOf { it.length() }

    suspend fun getReadyRegionRecords(): List<OfflineMapRegionEntity> = offlineMapRegionDao?.getReadyRegions()?.filter {
        File(mapsDir, it.fileName).let { f -> isValidMapsforgeFile(f) }
    } ?: emptyList()

    fun pauseDownload(regionId: String) {
        pausedRegions.add(regionId)
        updateState(regionId, DownloadState.Paused)
    }

    fun cancelDownload(regionId: String) {
        cancelledRegions.add(regionId)
        pausedRegions.remove(regionId)
        File(mapsDir, "$regionId.map.tmp").delete()
        updateState(regionId, DownloadState.Idle)
    }

    suspend fun deleteRegion(regionId: String) {
        withContext(Dispatchers.IO) {
            cancelledRegions.add(regionId)
            File(mapsDir, "$regionId.map").delete()
            File(mapsDir, "$regionId.map.tmp").delete()
            offlineMapRegionDao?.deleteById(regionId)
            updateState(regionId, DownloadState.Idle)
        }
    }

    suspend fun touchRegionAccessed(regionId: String) {
        offlineMapRegionDao?.touchLastAccessed(regionId, System.currentTimeMillis() / 1000L)
    }

    /**
     * Privacy-preserving area download:
     * Snaps [lat]/[lon] to an ~8.9 km grid cell locally before contacting backend.
     * Polls build status, downloads with HTTP Range resume, verifies SHA-256 + header, and swaps atomically.
     */
    suspend fun downloadCellRegionForLocation(
        lat: Double,
        lon: Double,
        radiusKm: Int = MapGridSnapper.DEFAULT_RADIUS_KM,
        onProgress: ((Float, Long, Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val api = backendService ?: return@withContext false
        val settings = settingsRepository ?: return@withContext false
        val cell = MapGridSnapper.snapToCell(lat, lon)
        val r = MapGridSnapper.clampRadiusKm(radiusKm)
        val regionId = MapGridSnapper.buildRegionId(cell, r)
        val (latIdx, lonIdx) = MapGridSnapper.parseCellId(cell)
        val localBbox = MapGridSnapper.computeCellBbox(latIdx, lonIdx, r)

        pausedRegions.remove(regionId)
        cancelledRegions.remove(regionId)

        val hasEcdsaIdentity = keyProvider != null && okHttpClient != null
        val gatewayKey = if (hasEcdsaIdentity) "" else settings.getEffectiveGatewayKey().trim()
        val effectiveDeviceId = keyProvider?.deviceId?.takeIf { it.isNotBlank() } ?: localDeviceId
        val now = System.currentTimeMillis() / 1000L

        try {
            updateState(regionId, DownloadState.Downloading(0f))
            upsertMeta(
                id = regionId,
                cellId = cell,
                displayName = "My Area ($r km)",
                radiusKm = r,
                status = "QUEUED",
                bbox = localBbox,
                sizeBytes = 0L,
                downloadedBytes = 0L,
                sha256 = null,
                dataVersion = "pending",
                createdAt = now
            )

            // 1. Enqueue/check build (only snapped cell sent!)
            val reqResp = api.requestMapRegion(
                req = MapRegionRequestDto(cell = cell, radiusKm = r),
                gatewayKey = gatewayKey.ifBlank { null },
                deviceId = effectiveDeviceId
            )
            if (!reqResp.isSuccessful || reqResp.body() == null) {
                val detail = runCatching {
                    val raw = reqResp.errorBody()?.string().orEmpty()
                    Regex(""""detail"\s*:\s*"([^"]+)"""").find(raw)?.groupValues?.getOrNull(1)?.take(180)
                }.getOrNull()
                val msg = if (reqResp.code() == 503) {
                    "Per-cell generator unseeded on server (HTTP 503); use regional fallback zone"
                } else {
                    detail?.let { "Backend HTTP ${reqResp.code()}: $it" } ?: "Backend HTTP ${reqResp.code()}"
                }
                updateFailure(regionId, cell, r, localBbox, msg)
                return@withContext false
            }

            var statusDto: MapRegionResponseDto = reqResp.body()!!
            // 2. Poll until ready or failed (bounded wait)
            var attempts = 0
            while (statusDto.status in setOf("queued", "building") && attempts < 180) {
                if (regionId in cancelledRegions) return@withContext false
                if (regionId in pausedRegions) {
                    upsertProgress(regionId, "PAUSED", 0L, null)
                    return@withContext false
                }
                upsertProgress(regionId, statusDto.status.uppercase(), 0L, null)
                delay(2000L)
                statusDto = api.getMapRegionStatus(regionId, gatewayKey = gatewayKey.ifBlank { null }, deviceId = effectiveDeviceId)
                attempts++
            }

            if (statusDto.status != "ready") {
                val err = statusDto.errorMessage ?: "Generator status=${statusDto.status}"
                updateFailure(regionId, cell, r, localBbox, err)
                return@withContext false
            }

            // Free space check BEFORE streaming download
            if (!hasEnoughFreeSpace(statusDto.sizeBytes)) {
                val mbNeeded = ((statusDto.sizeBytes + MIN_STORAGE_HEADROOM_BYTES) / (1024 * 1024)).coerceAtLeast(50)
                val msg = "Low storage: free at least $mbNeeded MB to save offline map"
                updateState(regionId, DownloadState.Error(msg, isLowStorage = true))
                upsertProgress(regionId, "FAILED", 0L, msg)
                return@withContext false
            }

            // 3. Stream download with Range resume + SHA-256 + Mapsforge header check
            val baseUrl = settings.getEffectiveBackendBaseUrl().trimEnd('/')
            val downloadUrl = "$baseUrl/api/v1/maps/regions/$regionId/download"
            val downloadHeaders = buildMap {
                if (gatewayKey.isNotBlank()) put("X-Gateway-Key", gatewayKey)
                put("X-Device-Id", effectiveDeviceId)
            }
            val ok = downloadFileWithResume(
                regionId = regionId,
                downloadUrl = downloadUrl,
                expectedSize = statusDto.sizeBytes,
                expectedSha256 = statusDto.sha256,
                extraHeaders = downloadHeaders,
                onProgress = onProgress
            )
            if (!ok) return@withContext false

            // 4. Persist verified READY metadata & prune superseded versions + LRU eviction
            val finalFile = File(mapsDir, "$regionId.map")
            val bboxObj = if (statusDto.bbox.size == 4) {
                MapBoundingBox(statusDto.bbox[0], statusDto.bbox[1], statusDto.bbox[2], statusDto.bbox[3])
            } else {
                localBbox
            }
            upsertMeta(
                id = regionId,
                cellId = cell,
                displayName = "My Area ($r km)",
                radiusKm = r,
                status = "READY",
                bbox = bboxObj,
                sizeBytes = finalFile.length(),
                downloadedBytes = finalFile.length(),
                sha256 = statusDto.sha256 ?: computeSha256(finalFile),
                dataVersion = statusDto.dataVersion,
                createdAt = now,
                expiresAt = statusDto.expiresAt
            )
            pruneSupersededCells(cell = cell, keepRegionId = regionId)
            enforceLruCacheBudget()
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Timber.w(e, "MapDataManager: per-cell download failed for $regionId")
            updateFailure(regionId, cell, r, localBbox, e.localizedMessage ?: "Download error")
            false
        }
    }

    suspend fun downloadRegionalMap(regionId: String, downloadUrl: String): Boolean {
        val zoneName = availableRegions.firstOrNull { it.id == regionId }?.name ?: regionId
        val sizeEstimate = availableRegions.firstOrNull { it.id == regionId }?.sizeBytes ?: 0L
        if (!hasEnoughFreeSpace(sizeEstimate)) {
            updateState(regionId, DownloadState.Error("Low device storage", isLowStorage = true))
            return false
        }
        val now = System.currentTimeMillis() / 1000L
        upsertMeta(
            id = regionId,
            cellId = regionId,
            displayName = zoneName,
            radiusKm = 30,
            status = "DOWNLOADING",
            bbox = MapBoundingBox(6.0, 68.0, 37.5, 97.5),
            sizeBytes = sizeEstimate,
            downloadedBytes = 0L,
            sha256 = null,
            dataVersion = "india-zone",
            createdAt = now
        )
        val ok = downloadFileWithResume(
            regionId = regionId,
            downloadUrl = downloadUrl,
            expectedSize = sizeEstimate,
            expectedSha256 = null,
            extraHeaders = emptyMap(),
            onProgress = null
        )
        if (ok) {
            val f = File(mapsDir, "$regionId.map")
            val finish = System.currentTimeMillis() / 1000L
            upsertMeta(
                id = regionId,
                cellId = regionId,
                displayName = zoneName,
                radiusKm = 30,
                status = "READY",
                bbox = MapBoundingBox(6.0, 68.0, 37.5, 97.5),
                sizeBytes = f.length(),
                downloadedBytes = f.length(),
                sha256 = computeSha256(f),
                dataVersion = "india-zone",
                createdAt = finish
            )
            enforceLruCacheBudget()
        }
        return ok
    }

    suspend fun downloadFileWithResume(
        regionId: String,
        downloadUrl: String,
        expectedSize: Long,
        expectedSha256: String?,
        extraHeaders: Map<String, String>,
        onProgress: ((Float, Long, Long) -> Unit)?
    ): Boolean = withContext(Dispatchers.IO) {
        val destFile = File(mapsDir, "$regionId.map")
        val tempFile = File(mapsDir, "$regionId.map.tmp")

        if (isValidMapsforgeFile(destFile) && (expectedSha256.isNullOrBlank() || computeSha256(destFile) == expectedSha256)) {
            updateState(regionId, DownloadState.Success)
            return@withContext true
        }
        if (destFile.exists() && !isValidMapsforgeFile(destFile)) destFile.delete()

        pausedRegions.remove(regionId)
        cancelledRegions.remove(regionId)

        val existingBytes = if (tempFile.exists()) tempFile.length() else 0L
        try {
            updateState(
                regionId,
                DownloadState.Downloading(if (expectedSize > 0) existingBytes.toFloat() / expectedSize else 0f, existingBytes, expectedSize)
            )

            if (okHttpClient != null) {
                fun buildOkHttpRequest(rangeOffset: Long): Request {
                    val b = Request.Builder()
                        .url(downloadUrl)
                        .header("User-Agent", "NexusSupport/1.0")
                    if (rangeOffset > 0L) {
                        b.header("Range", "bytes=$rangeOffset-")
                    }
                    extraHeaders.forEach { (k, v) -> b.header(k, v) }
                    return b.build()
                }

                var resumeOffset = existingBytes
                var resp = okHttpClient.newCall(buildOkHttpRequest(resumeOffset)).execute()
                if (resp.code == 416 && resumeOffset > 0L) {
                    resp.close()
                    tempFile.delete()
                    resumeOffset = 0L
                    resp = okHttpClient.newCall(buildOkHttpRequest(0L)).execute()
                }

                resp.use { activeResp ->
                    if (!activeResp.isSuccessful && activeResp.code != 206) {
                        val msg = "HTTP ${activeResp.code}"
                        updateState(regionId, DownloadState.Error(msg))
                        upsertProgress(regionId, "FAILED", resumeOffset, msg)
                        return@withContext false
                    }
                    val isPartial = activeResp.code == 206
                    val appendOffset = if (isPartial) resumeOffset else 0L
                    val body = checkNotNull(activeResp.body) { "Empty response body" }
                    val contentLen = body.contentLength()
                    val totalSize = when {
                        expectedSize > 0 -> expectedSize
                        isPartial && contentLen > 0 -> appendOffset + contentLen
                        contentLen > 0 -> contentLen
                        else -> 0L
                    }

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile, isPartial).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var downloaded = appendOffset
                            var bytesRead: Int
                            var lastTick = System.currentTimeMillis()
                            while (input.read(buf).also { bytesRead = it } != -1) {
                                if (regionId in cancelledRegions) {
                                    tempFile.delete()
                                    return@withContext false
                                }
                                if (regionId in pausedRegions) {
                                    output.flush()
                                    upsertProgress(regionId, "PAUSED", downloaded, null)
                                    return@withContext false
                                }
                                output.write(buf, 0, bytesRead)
                                downloaded += bytesRead
                                val now = System.currentTimeMillis()
                                if (now - lastTick > 150) {
                                    val prog = if (totalSize > 0) (downloaded.toFloat() / totalSize).coerceIn(0f, 1f) else 0f
                                    updateState(regionId, DownloadState.Downloading(prog, downloaded, totalSize))
                                    upsertProgress(regionId, "DOWNLOADING", downloaded, null)
                                    onProgress?.invoke(prog, downloaded, totalSize)
                                    lastTick = now
                                }
                            }
                            output.fd.sync()
                        }
                    }
                }
            } else {
                // Standard HttpURLConnection fallback
                fun openUrlConn(rangeOffset: Long): HttpURLConnection = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "NexusSupport/1.0")
                    if (rangeOffset > 0L) setRequestProperty("Range", "bytes=$rangeOffset-")
                    extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                    connect()
                }

                var resumeOffset = existingBytes
                var conn = openUrlConn(resumeOffset)
                if (conn.responseCode == 416 && resumeOffset > 0L) {
                    conn.disconnect()
                    tempFile.delete()
                    resumeOffset = 0L
                    conn = openUrlConn(0L)
                }
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    updateState(regionId, DownloadState.Error("HTTP $code"))
                    return@withContext false
                }
                val isPartial = code == HttpURLConnection.HTTP_PARTIAL
                val appendOffset = if (isPartial) resumeOffset else 0L
                val totalSize = if (expectedSize > 0) expectedSize else (appendOffset + conn.contentLengthLong).coerceAtLeast(0L)
                conn.inputStream.use { input ->
                    FileOutputStream(tempFile, isPartial).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var downloaded = appendOffset
                        var bytesRead: Int
                        var lastTick = System.currentTimeMillis()
                        while (input.read(buf).also { bytesRead = it } != -1) {
                            if (regionId in cancelledRegions) {
                                tempFile.delete()
                                return@withContext false
                            }
                            if (regionId in pausedRegions) {
                                output.flush()
                                return@withContext false
                            }
                            output.write(buf, 0, bytesRead)
                            downloaded += bytesRead
                            val now = System.currentTimeMillis()
                            if (now - lastTick > 150 && totalSize > 0) {
                                val prog = (downloaded.toFloat() / totalSize).coerceIn(0f, 1f)
                                updateState(regionId, DownloadState.Downloading(prog, downloaded, totalSize))
                                onProgress?.invoke(prog, downloaded, totalSize)
                                lastTick = now
                            }
                        }
                        output.fd.sync()
                    }
                }
            }

            // Strict integrity verification before atomic rename
            if (!isValidMapsforgeFile(tempFile)) {
                tempFile.delete()
                val msg = "Invalid Mapsforge file header"
                updateState(regionId, DownloadState.Error(msg))
                upsertProgress(regionId, "FAILED", 0L, msg)
                return@withContext false
            }
            if (expectedSize > 0 && tempFile.length() != expectedSize) {
                tempFile.delete()
                val msg = "Downloaded size mismatch (${tempFile.length()} != $expectedSize)"
                updateState(regionId, DownloadState.Error(msg))
                upsertProgress(regionId, "FAILED", 0L, msg)
                return@withContext false
            }
            if (!expectedSha256.isNullOrBlank()) {
                val actualSha = computeSha256(tempFile)
                if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                    tempFile.delete()
                    val msg = "Checksum mismatch"
                    updateState(regionId, DownloadState.Error(msg))
                    upsertProgress(regionId, "FAILED", 0L, msg)
                    return@withContext false
                }
            }

            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }
            updateState(regionId, DownloadState.Success)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Timber.e(e, "MapDataManager: download failed for $regionId")
            val msg = e.localizedMessage ?: "Download failed"
            updateState(regionId, DownloadState.Error(msg))
            upsertProgress(regionId, "FAILED", tempFile.takeIf { it.exists() }?.length() ?: 0L, msg)
            false
        }
    }

    suspend fun pruneSupersededCells(cell: String, keepRegionId: String) {
        val dao = offlineMapRegionDao ?: return
        val existing = dao.getAllRegions().filter { it.cellId == cell && it.id != keepRegionId && it.status == "READY" }
        for (old in existing) {
            File(mapsDir, old.fileName).delete()
            dao.deleteById(old.id)
        }
    }

    suspend fun enforceLruCacheBudget() {
        val dao = offlineMapRegionDao ?: return
        val maxMb = settingsRepository?.offlineMapCacheMaxMb?.first() ?: 512
        val maxBytes = maxMb.toLong() * 1024L * 1024L
        val oldestFirst = dao.getReadyOldestFirst()
        var total = oldestFirst.sumOf { File(mapsDir, it.fileName).takeIf { f -> f.exists() }?.length() ?: it.sizeBytes }
        for (region in oldestFirst) {
            if (total <= maxBytes) break
            val f = File(mapsDir, region.fileName)
            val len = if (f.exists()) f.length() else region.sizeBytes
            f.delete()
            dao.deleteById(region.id)
            total -= len
        }
    }

    private suspend fun upsertMeta(
        id: String,
        cellId: String,
        displayName: String,
        radiusKm: Int,
        status: String,
        bbox: MapBoundingBox,
        sizeBytes: Long,
        downloadedBytes: Long,
        sha256: String?,
        dataVersion: String,
        createdAt: Long,
        expiresAt: Long? = null
    ) {
        val dao = offlineMapRegionDao ?: return
        val now = System.currentTimeMillis() / 1000L
        dao.upsert(
            OfflineMapRegionEntity(
                id = id,
                cellId = cellId,
                displayName = displayName,
                radiusKm = radiusKm,
                status = status,
                bboxMinLat = bbox.minLat,
                bboxMinLon = bbox.minLon,
                bboxMaxLat = bbox.maxLat,
                bboxMaxLon = bbox.maxLon,
                fileName = "$id.map",
                sizeBytes = sizeBytes,
                downloadedBytes = downloadedBytes,
                sha256 = sha256,
                dataVersion = dataVersion,
                createdAt = createdAt,
                updatedAt = now,
                lastAccessedAt = now,
                expiresAt = expiresAt
            )
        )
    }

    private suspend fun upsertProgress(regionId: String, status: String, downloadedBytes: Long, error: String?) {
        offlineMapRegionDao?.updateProgress(regionId, status, downloadedBytes, System.currentTimeMillis() / 1000L, error)
    }

    private suspend fun updateFailure(regionId: String, cell: String, r: Int, bbox: MapBoundingBox, msg: String) {
        updateState(regionId, DownloadState.Error(msg))
        upsertMeta(
            id = regionId,
            cellId = cell,
            displayName = "My Area ($r km)",
            radiusKm = r,
            status = "FAILED",
            bbox = bbox,
            sizeBytes = 0L,
            downloadedBytes = 0L,
            sha256 = null,
            dataVersion = "india-v1",
            createdAt = System.currentTimeMillis() / 1000L
        )
        upsertProgress(regionId, "FAILED", 0L, msg)
    }

    private fun updateState(regionId: String, state: DownloadState) {
        val currentMap = _downloadStates.value.toMutableMap()
        currentMap[regionId] = state
        _downloadStates.value = currentMap
    }

    fun isDownloaded(regionId: String): Boolean = isValidMapsforgeFile(File(mapsDir, "$regionId.map"))

    fun getAvailableOfflineMaps(): List<File> = mapsDir.listFiles { file -> isValidMapsforgeFile(file) }?.toList() ?: emptyList()
}
