package com.meshlink.app.mesh.routing

import com.meshlink.app.mesh.util.BloomFilterDedup
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hybrid deduplication cache for mesh packet loop prevention.
 *
 * Two-layer design (inspired by RESCUE-MESH's BloomFilter approach):
 *   1. **BloomFilter** — space-efficient probabilistic check (~4KB for 10,000 entries).
 *      Catches the vast majority of duplicates with zero per-entry overhead.
 *   2. **LRU cache** — small exact-match set of the most recent 200 messageIds.
 *      Rescues false positives from the Bloom filter for very recent traffic and supports
 *      optional atomic snapshot persistence across process restarts via [snapshotFile].
 *
 * Each entry in the LRU also carries a TTL. Entries older than 10 minutes are
 * treated as unseen, allowing retransmission after long offline periods.
 *
 * Thread safety: all public methods are @Synchronized.
 */
@Singleton
class SeenMessageCache(
    private val clock: () -> Long,
    private val snapshotFile: File? = null
) {
    constructor() : this({ System.currentTimeMillis() }, null)
    constructor(clock: () -> Long) : this(clock, null)

    companion object {
        private const val LRU_CAPACITY   = 200
        private const val DEFAULT_TTL_MS = 10 * 60 * 1_000L  // 10 minutes
    }

    private val bloomFilter = BloomFilterDedup(expectedInsertions = 10_000, falsePositiveRate = 0.01)

    private data class Entry(val seenAt: Long)

    private val lruCache = object : LinkedHashMap<String, Entry>(
        LRU_CAPACITY + 1, 0.75f, false
    ) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Entry>): Boolean =
            size > LRU_CAPACITY
    }

    init {
        loadSnapshot()
    }

    private fun loadSnapshot() {
        val file = snapshotFile ?: return
        if (!file.exists() || !file.isFile) return
        val now = clock()
        runCatching {
            file.readLines(Charsets.UTF_8).forEach { line ->
                val idx = line.indexOf('|')
                if (idx <= 0) return@forEach
                val seenAt = line.substring(0, idx).toLongOrNull() ?: return@forEach
                val id = line.substring(idx + 1)
                if (id.isNotBlank() && now - seenAt <= DEFAULT_TTL_MS) {
                    lruCache[id] = Entry(seenAt = seenAt)
                    bloomFilter.put(id)
                }
            }
        }.onFailure { err ->
            Timber.w(err, "SeenCache: failed loading persisted LRU snapshot")
        }
    }

    private fun persistSnapshot() {
        val file = snapshotFile ?: return
        runCatching {
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            val content = lruCache.entries.joinToString("\n") { (id, entry) ->
                "${entry.seenAt}|$id"
            }
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.onFailure { err ->
            Timber.w(err, "SeenCache: failed persisting LRU snapshot")
        }
    }

    /**
     * Returns true if this [messageId] was likely seen recently.
     * Uses Bloom filter first, then falls back to LRU for exact check.
     */
    @Synchronized
    fun isAlreadySeen(messageId: String, isCritical: Boolean = false): Boolean {
        // Fast check: LRU exact match (handles TTL expiry)
        val entry = lruCache[messageId]
        if (entry != null) {
            val age = clock() - entry.seenAt
            if (age > DEFAULT_TTL_MS) {
                lruCache.remove(messageId)
                // Defined behavior: entry has expired its 10-minute TTL, allow retransmission
                return false
            } else {
                return true
            }
        }
        
        if (isCritical) {
            return false
        }

        // Probabilistic check: Bloom filter (no TTL, but auto-rotates at capacity)
        return bloomFilter.mightContain(messageId)
    }

    /**
     * Records [messageId] as seen right now.
     */
    @Synchronized
    fun markSeen(messageId: String) {
        val sanitizedId = messageId.replace("\n", "").replace("\r", "")
        lruCache[sanitizedId] = Entry(seenAt = clock())
        bloomFilter.put(sanitizedId)
        persistSnapshot()
        Timber.v("SeenCache: marked seen $sanitizedId (lru=${lruCache.size})")
    }
}
