package com.meshlink.app.ai.data

import android.content.Context
import com.meshlink.app.ai.model.ModelFileDescriptor
import com.meshlink.app.ai.model.ModelManifest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

data class CuratedModelEntry(
    val modelId: String,
    val displayName: String,
    val revision: String,
    val format: String,
    val runtime: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256Checksum: String,
    val downloadUrl: String,
    val license: String,
    val capabilities: List<String>,
    val minRamMb: Long
) {
    fun toModelManifest(): ModelManifest = ModelManifest(
        schemaVersion = 1,
        modelId = modelId,
        revision = revision,
        format = format,
        runtime = runtime,
        files = listOf(ModelFileDescriptor(fileName = fileName, sizeBytes = sizeBytes, sha256Checksum = sha256Checksum)),
        licence = license,
        capabilities = capabilities,
        minRamMb = minRamMb,
        source = downloadUrl
    )
}

/**
 * Loads the curated checksummed offline AI model manifest catalog from packaged assets
 * or JSON text.
 */
@Singleton
class CuratedModelCatalog @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun loadCatalog(): List<CuratedModelEntry> {
        return runCatching {
            val raw = context.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
            parseCatalogJson(raw)
        }.getOrDefault(emptyList())
    }

    companion object {
        const val ASSET_PATH = "ai/curated_models.json"

        fun parseCatalogJson(jsonText: String): List<CuratedModelEntry> {
            val root = JSONObject(jsonText)
            val arr = root.optJSONArray("models") ?: return emptyList()
            val out = mutableListOf<CuratedModelEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val sha = obj.optString("sha256Checksum", "").trim().lowercase()
                val url = obj.optString("downloadUrl", "").trim()
                val modelId = obj.optString("modelId", "").trim()
                val fileName = obj.optString("fileName", "").trim()
                val hasValidUrl = url.startsWith("https://") || url.startsWith("http://")
                if (modelId.isBlank() || fileName.isBlank() || sha.length != 64 || !hasValidUrl) {
                    continue
                }
                val capsArr = obj.optJSONArray("capabilities")
                val caps = buildList {
                    if (capsArr != null) {
                        for (c in 0 until capsArr.length()) {
                            add(capsArr.optString(c))
                        }
                    }
                }
                out += CuratedModelEntry(
                    modelId = modelId,
                    displayName = obj.optString("displayName", modelId),
                    revision = obj.optString("revision", "1.0.0"),
                    format = obj.optString("format", "mediapipe_task"),
                    runtime = obj.optString("runtime", "tasks-genai"),
                    fileName = fileName,
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    sha256Checksum = sha,
                    downloadUrl = url,
                    license = obj.optString("license", "Gemma Terms of Use"),
                    capabilities = caps,
                    minRamMb = obj.optLong("minRamMb", 2048L)
                )
            }
            return out
        }
    }
}
