package com.meshlink.app.mesh.routing

import android.app.NotificationManager
import android.content.Context
import com.meshlink.app.domain.model.PendingMessage
import com.meshlink.app.domain.repository.PendingMessageRepository
import io.mockk.every
import io.mockk.mockk
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Repeatable micro-benchmark for P10 SOS preemption inside [MeshRouter.buildSos]
 * when the store-and-forward queue is saturated at capacity (100 pending packets).
 */
class MeshRouterPreemptionBenchmarkTest {

    private class InMemoryPendingRepo : PendingMessageRepository {
        private val items = ArrayList<PendingMessage>(104)
        private val countFlow = MutableStateFlow(0)

        fun seed(template: List<PendingMessage>) {
            items.clear()
            items.addAll(template)
            countFlow.value = items.size
        }

        fun snapshot(): List<PendingMessage> = items.toList()

        override suspend fun enqueue(message: PendingMessage) {
            items.add(message)
            countFlow.value = items.size
        }

        override suspend fun getPendingFor(targetDeviceId: String): List<PendingMessage> =
            items.filter { it.targetDeviceId == targetDeviceId }

        override suspend fun getAllPending(): List<PendingMessage> = items.toList()

        override suspend fun remove(id: String) {
            items.removeAll { it.id == id }
            countFlow.value = items.size
        }

        override suspend fun deleteExpired(beforeEpochMillis: Long) {
            items.removeAll { it.expiresAt < beforeEpochMillis }
            countFlow.value = items.size
        }

        override fun getPendingCountFlow(): Flow<Int> = countFlow
    }

    @Test
    fun `benchmark P10 SOS preemption under saturated 100-entry queue`() {
        val ctx = mockk<Context>(relaxed = true)
        val nm = mockk<NotificationManager>(relaxed = true)
        every { ctx.getSystemService(Context.NOTIFICATION_SERVICE) } returns nm

        val pendingRepo = InMemoryPendingRepo()
        val meshRouter = MeshRouter(
            context = ctx,
            myDeviceId = "NODE_LOCAL",
            routingTable = RoutingTable("NODE_LOCAL"),
            seenMessageCache = SeenMessageCache(),
            encryptionService = mockk(relaxed = true),
            eciesService = mockk(relaxed = true),
            sessionKeyStore = mockk(relaxed = true),
            messageRepository = mockk(relaxed = true),
            deviceRepository = mockk(relaxed = true),
            pendingMessageRepository = pendingRepo,
            userProfileManager = mockk(relaxed = true)
        )

        val baseTime = 1_700_000_000_000L
        val saturatedTemplate = (0 until 100).map { idx ->
            PendingMessage(
                id = "bg-$idx",
                packetJson = """{"content":"bg-$idx"}""",
                targetDeviceId = "NODE_PEER",
                enqueuedAt = baseTime + idx,
                expiresAt = baseTime + 48 * 3600_000L,
                // priorities 0, 1, 2; oldest lowest-priority is bg-0
                priority = idx % 3
            )
        }
        val peers = mapOf("ep_peer" to "NODE_PEER")
        val payload = """{"uuid":"sos-bench","message":"Critical triage"}"""

        // Warmup JIT
        repeat(500) {
            pendingRepo.seed(saturatedTemplate)
            meshRouter.buildSos(content = payload, connectedPeers = peers)
        }

        val runs = 1000
        val samplesUs = DoubleArray(runs)
        repeat(runs) { i ->
            pendingRepo.seed(saturatedTemplate)
            val startNs = System.nanoTime()
            val result = meshRouter.buildSos(content = payload, connectedPeers = peers)
            val elapsedNs = System.nanoTime() - startNs
            samplesUs[i] = elapsedNs / 1_000.0
            assertTrue(result is RoutingResult.Processed)
        }

        // Verify post-condition on final run: capacity respected, bg-0 evicted, P10 SOS retained
        val finalQueue = pendingRepo.snapshot()
        assertEquals(100, finalQueue.size)
        assertFalse("Oldest priority-0 entry bg-0 must be evicted", finalQueue.any { it.id == "bg-0" })
        assertTrue("P10 SOS must be queued", finalQueue.any { it.priority == 10 })

        val sorted = samplesUs.sorted()
        val meanUs = samplesUs.average()
        val p50Us = sorted[(runs * 0.50).toInt()]
        val p95Us = sorted[((runs * 0.95).toInt()).coerceAtMost(runs - 1)]
        val maxUs = sorted.last()

        println(
            String.format(
                Locale.US,
                "BENCHMARK_P10_PREEMPTION jvm=%s os=%s cores=%d queueCap=100 warmup=500 " +
                    "runs=%d mean_us=%.2f p50_us=%.2f p95_us=%.2f max_us=%.2f",
                System.getProperty("java.version"),
                System.getProperty("os.name"),
                Runtime.getRuntime().availableProcessors(),
                runs,
                meanUs,
                p50Us,
                p95Us,
                maxUs
            )
        )
        assertTrue("Expected sub-10ms P10 preemption p95, got ${p95Us}us", p95Us < 10_000.0)
    }
}
