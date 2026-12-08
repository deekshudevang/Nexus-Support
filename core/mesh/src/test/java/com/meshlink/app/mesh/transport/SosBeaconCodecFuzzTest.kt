package com.meshlink.app.mesh.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import kotlin.system.measureTimeMillis

/**
 * Property-based, malformed-corpus, bit-flip, and fuzz tests for [SosBeaconCodec].
 */
class SosBeaconCodecFuzzTest {

    private val seed: Long = (System.getProperty("fuzz.seed") ?: System.getenv("FUZZ_SEED"))?.toLongOrNull() ?: 20261208L
    private val iterations: Int = (System.getProperty("fuzz.iterations") ?: System.getenv("FUZZ_ITERATIONS"))?.toIntOrNull() ?: 500

    @Test
    fun `property roundtrip preserves bounded severity and location invariants across V0 V1 V2`() {
        val rng = Random(seed)
        val types = SosBeaconCodec.EmergencyType.entries

        repeat(iterations) { iter ->
            val lat = when (rng.nextInt(5)) {
                0 -> Double.NaN
                1 -> Double.POSITIVE_INFINITY
                2 -> 180.0
                3 -> 0.0
                else -> rng.nextDouble(-89.9, 89.9)
            }
            val lon = when {
                lat == 0.0 -> 0.0
                rng.nextInt(4) == 0 -> null
                else -> rng.nextDouble(-179.9, 179.9)
            }
            val severityRaw = rng.nextInt(-50, 200)
            val emergency = types[rng.nextInt(types.size)]
            val nowMs = 1_750_000_000_000L + rng.nextLong(0L, 10_000_000L)
            val mode = rng.nextInt(3)
            val nonce = if (mode >= 1) rng.nextInt(256).toByte() else null
            val secret = if (mode == 2) ByteArray(32).also { rng.nextBytes(it) } else null

            val encoded = SosBeaconCodec.encode(
                deviceId = "fuzz-node-$iter",
                latitude = lat,
                longitude = lon,
                emergencyType = emergency,
                severity = severityRaw,
                nowMs = nowMs,
                nonce = nonce,
                authSecret = secret
            )
            val decoded = SosBeaconCodec.decode(encoded)
            assertNotNull("Valid encoded beacon must decode (mode=$mode, iter=$iter)", decoded)
            decoded!!

            assertEquals(emergency, decoded.emergencyType)
            assertTrue("Decoded severity must be bounded in 1..5", decoded.severity in 1..5)
            assertEquals(severityRaw.coerceIn(1, 5), decoded.severity)

            val expectCoords = lat != null && lon != null && !lat.isNaN() && !lat.isInfinite() &&
                lat in -90.0..90.0 && !lon.isNaN() && !lon.isInfinite() && lon in -180.0..180.0 &&
                !(lat == 0.0 && lon == 0.0)
            assertEquals(expectCoords, decoded.hasValidLocation)
            if (mode == 2 && secret != null) {
                val peerKey = SosBeaconCodec.PeerBeaconKey("fuzz-node-$iter", "Node $iter", secret)
                assertNotNull(SosBeaconCodec.verifyAuthTag(decoded, listOf(peerKey), nowMs = nowMs))
            }
        }
    }

    @Test
    fun `single-bit flip on any byte of CRC-covered payload rejects or detects V2 HMAC tamper`() {
        val secret = ByteArray(32) { (it + 13).toByte() }
        val nowMs = 1_750_000_100_000L
        val raw = SosBeaconCodec.encode(
            deviceId = "bitflip-node",
            latitude = 12.9716,
            longitude = 77.5946,
            emergencyType = SosBeaconCodec.EmergencyType.EARTHQUAKE,
            severity = 5,
            nowMs = nowMs,
            nonce = 0x5A,
            authSecret = secret
        )
        val peerKey = SosBeaconCodec.PeerBeaconKey("bitflip-node", "Quake Node", secret)

        for (byteIdx in raw.indices) {
            for (bit in 0..7) {
                val mutated = raw.copyOf()
                mutated[byteIdx] = (mutated[byteIdx].toInt() xor (1 shl bit)).toByte()
                val decoded = SosBeaconCodec.decode(mutated)
                if (byteIdx < 18) {
                    assertNull("Bit flip inside CRC-16 span byte=$byteIdx bit=$bit must fail CRC", decoded)
                } else if (decoded != null) {
                    // Nonce (byte 18) and HMAC tag (bytes 19..23) are covered by HMAC-SHA256 verification
                    assertNull(
                        "Bit flip in byte=$byteIdx bit=$bit must fail HMAC verification",
                        SosBeaconCodec.verifyAuthTag(decoded, listOf(peerKey), nowMs = nowMs)
                    )
                }
            }
        }
    }

    @Test
    fun `random malformed corpus and arbitrary sizes never throw and bound oversized frames`() {
        val rng = Random(seed + 99L)
        repeat(iterations) {
            val len = rng.nextInt(0, 128)
            val garbage = ByteArray(len).also { rng.nextBytes(it) }
            val decoded = SosBeaconCodec.decode(garbage)
            if (decoded != null) {
                assertTrue(decoded.severity in 1..5)
            }
        }

        val elapsedMs = measureTimeMillis {
            val giant = ByteArray(2 * 1024 * 1024) { 0x55 }
            repeat(100) {
                assertNull(SosBeaconCodec.decode(giant))
            }
        }
        assertTrue("Oversized beacon rejection took ${elapsedMs}ms (expected < 200ms)", elapsedMs < 200L)
    }
}
