package com.meshlink.app.mesh.util

import com.meshlink.app.domain.model.MeshPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import kotlin.system.measureTimeMillis

/**
 * Property-based, malformed-corpus, and fuzz tests for [MeshPacketSerializer] (`toBytes` / `toMeshPacket`).
 *
 * Uses fixed seed (`FUZZ_SEED`) and configurable iteration budget (`FUZZ_ITERATIONS`, default 500 in PR CI,
 * scaled up by nightly fuzz workflow).
 */
class MeshPacketFuzzTest {

    private val seed: Long = (System.getProperty("fuzz.seed") ?: System.getenv("FUZZ_SEED"))?.toLongOrNull() ?: 20261208L
    private val iterations: Int = (System.getProperty("fuzz.iterations") ?: System.getenv("FUZZ_ITERATIONS"))?.toIntOrNull() ?: 500

    @Test
    fun `property roundtrip preserves all valid packets and enforces routeHistory cap`() {
        val rng = Random(seed)
        val packetTypes = MeshPacket.PacketType.entries

        repeat(iterations) { iter ->
            val routeLen = rng.nextInt(0, MAX_ROUTE_HOPS + 20)
            val routeHistory = List(routeLen) { "hop-${rng.nextInt(1000)}" }
            val packet = MeshPacket(
                messageId = "msg-$iter-${rng.nextInt(100_000)}",
                senderId = "sender-${rng.nextInt(10_000)}",
                receiverId = if (rng.nextBoolean()) MeshPacket.BROADCAST_DEST else "dest-${rng.nextInt(10_000)}",
                content = randomSafeString(rng, rng.nextInt(0, 512)),
                timestamp = rng.nextLong(1L, 4_000_000_000_000L),
                type = packetTypes[rng.nextInt(packetTypes.size)],
                originId = "origin-${rng.nextInt(10_000)}",
                finalDestId = "final-${rng.nextInt(10_000)}",
                hopCount = rng.nextInt(0, 64),
                maxHops = rng.nextInt(1, 64),
                priority = rng.nextInt(-10, 100),
                routeHistory = routeHistory,
                senderName = if (rng.nextBoolean()) "" else randomSafeString(rng, rng.nextInt(1, 48))
            )

            val encoded = packet.toBytes()
            val decoded = encoded.toMeshPacket()
            assertNotNull("Valid randomized packet iter=$iter must deserialize cleanly", decoded)
            decoded!!
            assertEquals(packet.messageId, decoded.messageId)
            assertEquals(packet.senderId, decoded.senderId)
            assertEquals(packet.receiverId, decoded.receiverId)
            assertEquals(packet.content, decoded.content)
            assertEquals(packet.timestamp, decoded.timestamp)
            assertEquals(packet.type, decoded.type)
            assertEquals(packet.originId, decoded.originId)
            assertEquals(packet.finalDestId, decoded.finalDestId)
            assertEquals(packet.hopCount.coerceAtLeast(0), decoded.hopCount)
            assertEquals(packet.maxHops.coerceIn(0, MAX_ROUTE_HOPS), decoded.maxHops)
            assertEquals(packet.priority, decoded.priority)
            assertTrue(decoded.routeHistory.size <= MAX_ROUTE_HOPS)
            assertEquals(packet.routeHistory.take(MAX_ROUTE_HOPS), decoded.routeHistory)
            assertEquals(packet.senderName, decoded.senderName)

            val jsonDecoded = packet.toJsonBytes().toMeshPacket()
            assertNotNull("JSON v0 compat packet iter=$iter must deserialize cleanly", jsonDecoded)
            assertEquals(packet.messageId, jsonDecoded!!.messageId)
        }
    }

    @Test
    fun `malformed corpus never crashes and returns null safely`() {
        val malformedCorpus: List<ByteArray> = listOf(
            ByteArray(0),
            byteArrayOf(0x00, 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()),
            "{}".toByteArray(),
            "[]".toByteArray(),
            "null".toByteArray(),
            "\"plain-json-string\"".toByteArray(),
            """{"senderId":"a"}""".toByteArray(),
            """{"senderId":"a","receiverId":"b","content":"c","timestamp":"not-a-number"}""".toByteArray(),
            """{"senderId":"a","receiverId":"b","content":"c","timestamp":123,"type":"NOT_A_PACKET_TYPE"}""".toByteArray(),
            """{"senderId":"a","receiverId":"b","content":"c","timestamp":123,"routeHistory":"not-an-array"}""".toByteArray(),
            """{"senderId":"a","receiverId":"b","content":"c","timestamp":123,"routeHistory":[123,null,{"k":"v"}]}""".toByteArray(),
            ("""{"senderId":"a","receiverId":"b","content":"c","timestamp":123,"senderName":null}""").toByteArray(),
            // Pathological deep JSON nesting bomb under MAX_PACKET_BYTES
            ("{\"a\":" + "[".repeat(500) + "0" + "]".repeat(500) + "}").toByteArray(),
            ("{\"a\":" + "{\"b\":".repeat(500) + "1" + "}".repeat(500) + "}").toByteArray(),
            // Invalid UTF-8 sequences inside JSON-looking wrapper
            byteArrayOf('{'.code.toByte(), 0xC3.toByte(), 0x28, '}'.code.toByte())
        )

        malformedCorpus.forEachIndexed { idx, bytes ->
            val decoded = bytes.toMeshPacket()
            if (idx !in 9..11) {
                assertNull("Corpus sample #$idx must be rejected as null", decoded)
            } else {
                // Samples #9-#11 have valid required fields with malformed optional fields;
                // parser may return null or tolerate them with empty/bounded values (never literal "null" or unbounded lists).
                if (decoded != null) {
                    assertTrue(decoded.routeHistory.size <= MAX_ROUTE_HOPS)
                    if (idx == 9) assertTrue(decoded.routeHistory.isEmpty())
                    if (idx == 11) assertEquals("", decoded.senderName)
                }
            }
        }
    }

    @Test
    fun `random byte fuzz and bit-mutated frames never throw uncaught exceptions`() {
        val rng = Random(seed + 17L)
        val baseline = MeshPacket(
            messageId = "fuzz-base-1",
            senderId = "node-a",
            receiverId = "node-b",
            content = "SOS Medical emergency at sector 4",
            timestamp = 1_750_000_000_000L,
            type = MeshPacket.PacketType.SOS,
            routeHistory = listOf("node-a"),
            senderName = "Field Medic"
        ).toBytes()

        repeat(iterations) {
            val raw = if (rng.nextBoolean()) {
                // Completely random arbitrary frame length 0..2048
                ByteArray(rng.nextInt(0, 2048)).also { rng.nextBytes(it) }
            } else {
                // Mutated serialized frame (truncation, single-byte overwrite, or splice)
                val copy = baseline.copyOf()
                when (rng.nextInt(3)) {
                    0 -> copy.copyOf(rng.nextInt(0, copy.size))
                    1 -> copy.apply {
                        val pos = rng.nextInt(size)
                        this[pos] = rng.nextInt(256).toByte()
                    }
                    else -> copy + ByteArray(rng.nextInt(1, 64)).also { rng.nextBytes(it) }
                }
            }
            val parsed = raw.toMeshPacket()
            if (parsed != null) {
                assertTrue(parsed.routeHistory.size <= MAX_ROUTE_HOPS)
                assertTrue(parsed.hopCount >= 0)
            }
        }
    }

    @Test
    fun `oversized payloads reject in bounded time and bounded memory`() {
        val runtime = Runtime.getRuntime()
        System.gc()
        val beforeBytes = runtime.totalMemory() - runtime.freeMemory()

        val sizes = listOf(MAX_PACKET_BYTES + 1, 512 * 1024, 4 * 1024 * 1024)
        val elapsedMs = measureTimeMillis {
            for (sz in sizes) {
                val payload = ByteArray(sz) { '{'.code.toByte() }
                repeat(20) {
                    assertNull(payload.toMeshPacket())
                }
            }
        }

        val afterBytes = runtime.totalMemory() - runtime.freeMemory()
        val deltaMb = (afterBytes - beforeBytes) / (1024.0 * 1024.0)
        assertTrue("Oversized rejection took ${elapsedMs}ms (expected < 500ms)", elapsedMs < 500L)
        assertTrue("Memory growth bounded during oversized packet rejection (delta=${deltaMb}MB)", deltaMb < 32.0)
    }

    private fun randomSafeString(rng: Random, len: Int): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 _-.,:;!?/\n\"\\[]{}"
        return buildString(len) {
            repeat(len) {
                append(alphabet[rng.nextInt(alphabet.length)])
            }
        }
    }
}
