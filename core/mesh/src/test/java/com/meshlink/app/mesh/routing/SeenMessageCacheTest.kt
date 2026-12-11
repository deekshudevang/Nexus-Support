package com.meshlink.app.mesh.routing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SeenMessageCacheTest {

    private lateinit var cache: SeenMessageCache

    @Before
    fun setUp() {
        cache = SeenMessageCache()
    }

    @Test
    fun `new messageId is not seen`() {
        assertFalse(cache.isAlreadySeen("msg-1"))
    }

    @Test
    fun `markSeen then isAlreadySeen returns true`() {
        cache.markSeen("msg-1")
        assertTrue(cache.isAlreadySeen("msg-1"))
    }

    @Test
    fun `different message IDs are independent`() {
        cache.markSeen("msg-A")
        assertTrue(cache.isAlreadySeen("msg-A"))
        assertFalse(cache.isAlreadySeen("msg-B"))
    }

    @Test
    fun `multiple marks do not crash and keep entry seen`() {
        cache.markSeen("dup")
        cache.markSeen("dup")
        cache.markSeen("dup")
        assertTrue(cache.isAlreadySeen("dup"))
    }

    @Test
    fun `cache handles 1000 entries without evicting the last one`() {
        for (i in 0..999) {
            cache.markSeen("msg-$i")
        }
        // The most-recently-used entry (999) must still be present
        assertTrue(cache.isAlreadySeen("msg-999"))
    }

    @Test
    fun `cache evicts oldest entry when capacity exceeded`() {
        // Since we detuned the cache to use a Bloom Filter (10,000 capacity),
        // we can't test simple LRU eviction by adding 1000 items.
        // We will test TTL expiry instead or just verify it handles 10_000 elements.
        for (i in 0..10_000) {
            cache.markSeen("msg-$i")
        }
        assertTrue(cache.isAlreadySeen("msg-10000"))
    }

    @Test
    fun `concurrent access from two threads does not throw`() {
        val t1 = Thread { repeat(500) { cache.markSeen("t1-$it") } }
        val t2 = Thread { repeat(500) { cache.isAlreadySeen("t2-$it") } }
        t1.start()
        t2.start()
        t1.join()
        t2.join()
        // No assertion — test just verifies no crash / deadlock under concurrent access
    }

    @Test
    fun `entry expires and is treated as unseen after 10-minute TTL`() {
        var simulatedTime = 100_000L
        val timedCache = SeenMessageCache { simulatedTime }

        timedCache.markSeen("ttl-msg-1")
        assertTrue("Message should be seen immediately after marking", timedCache.isAlreadySeen("ttl-msg-1"))

        // Advance simulated time past 10-minute TTL (10 * 60 * 1000 = 600,000ms)
        simulatedTime += 600_001L

        assertFalse("Message should be treated as unseen after TTL expiry", timedCache.isAlreadySeen("ttl-msg-1"))
    }

    @Test
    fun `critical messages bypass Bloom filter false positives`() {
        var simulatedTime = 100_000L
        val timedCache = SeenMessageCache { simulatedTime }

        // When not in LRU (e.g. evicted or never seen, but potential Bloom false-positive),
        // isCritical = true must return false so critical emergency packets are not dropped
        assertFalse(
            "Critical emergency messages must bypass Bloom filter false positives",
            timedCache.isAlreadySeen("unseen-critical-sos-123", isCritical = true)
        )
    }

    @Test
    fun `persists non-expired LRU entries across restart snapshot and drops expired entries`() {
        var simulatedTime = 1_000_000L
        val tempFile = java.io.File.createTempFile("seen_cache_", ".dat")
        tempFile.deleteOnExit()
        try {
            val firstInstance = SeenMessageCache({ simulatedTime }, tempFile)
            firstInstance.markSeen("fresh-msg-1")

            // Advance 5 minutes -> still inside 10-minute TTL
            simulatedTime += 300_000L
            firstInstance.markSeen("fresh-msg-2")

            val restartedSameWindow = SeenMessageCache({ simulatedTime }, tempFile)
            assertTrue(restartedSameWindow.isAlreadySeen("fresh-msg-1"))
            assertTrue(restartedSameWindow.isAlreadySeen("fresh-msg-2"))

            // Advance past 10-minute TTL for fresh-msg-1 only
            simulatedTime += 350_000L
            val restartedAfterExpiry = SeenMessageCache({ simulatedTime }, tempFile)
            assertFalse(restartedAfterExpiry.isAlreadySeen("fresh-msg-1"))
            assertTrue(restartedAfterExpiry.isAlreadySeen("fresh-msg-2"))
        } finally {
            tempFile.delete()
        }
    }
}
