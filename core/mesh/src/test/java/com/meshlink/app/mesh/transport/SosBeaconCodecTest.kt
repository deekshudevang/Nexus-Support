package com.meshlink.app.mesh.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SosBeaconCodecTest {

    @Test
    fun `encode and decode symmetric test`() {
        val encoded = SosBeaconCodec.encode(
            deviceId = "test-device-123",
            latitude = 37.7749,
            longitude = -122.4194,
            emergencyType = SosBeaconCodec.EmergencyType.MEDICAL,
            severity = 4
        )

        assertEquals(18, encoded.size)

        val decoded = SosBeaconCodec.decode(encoded)
        assertNotNull(decoded)
        
        // Use a small delta for float comparison
        assertEquals(37.7749f, decoded!!.latitude!!, 0.001f)
        assertEquals(-122.4194f, decoded.longitude!!, 0.001f)
        assertEquals(SosBeaconCodec.EmergencyType.MEDICAL, decoded.emergencyType)
        assertEquals(4, decoded.severity)
    }

    @Test
    fun `decode returns null for bad size`() {
        val badData = ByteArray(10)
        assertNull(SosBeaconCodec.decode(badData))
    }

    @Test
    fun `decode returns null for bad CRC`() {
        val encoded = SosBeaconCodec.encode(
            deviceId = "test-device",
            latitude = 0.0,
            longitude = 0.0,
            emergencyType = SosBeaconCodec.EmergencyType.OTHER,
            severity = 1
        )
        
        // Corrupt a byte in the payload
        encoded[5] = (encoded[5].toInt() xor 0xFF).toByte()
        
        assertNull(SosBeaconCodec.decode(encoded))
    }

    @Test
    fun `encode and decode v1 with nonce test`() {
        val nonce: Byte = 0x42
        val encoded = SosBeaconCodec.encode(
            deviceId = "test-device-v1",
            latitude = 40.7128,
            longitude = -74.0060,
            emergencyType = SosBeaconCodec.EmergencyType.FIRE,
            severity = 5,
            nonce = nonce
        )

        assertEquals(19, encoded.size)

        val decoded = SosBeaconCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(40.7128f, decoded!!.latitude!!, 0.001f)
        assertEquals(-74.0060f, decoded.longitude!!, 0.001f)
        assertEquals(SosBeaconCodec.EmergencyType.FIRE, decoded.emergencyType)
        assertEquals(5, decoded.severity)
        assertEquals(nonce, decoded.nonce)
    }

    @Test
    fun `decode returns null for non-18 non-19 sizes`() {
        assertNull(SosBeaconCodec.decode(ByteArray(17)))
        assertNull(SosBeaconCodec.decode(ByteArray(20)))
        assertNull(SosBeaconCodec.decode(ByteArray(23)))
    }

    @Test
    fun `encode and decode v2 authenticated beacon verifies matching peer key and rejects tamper`() {
        val nowMs = 1_750_000_120_000L
        val peerSecret = ByteArray(32) { (it + 7).toByte() }
        val encoded = SosBeaconCodec.encode(
            deviceId = "peer-alpha",
            latitude = 12.9716,
            longitude = 77.5946,
            emergencyType = SosBeaconCodec.EmergencyType.SECURITY,
            severity = 5,
            nowMs = nowMs,
            nonce = 0x1A,
            authSecret = peerSecret
        )

        assertEquals(SosBeaconCodec.BEACON_V2_AUTH_SIZE, encoded.size)
        val decoded = SosBeaconCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(true, decoded!!.isAuthenticatedFormat)

        val peerKey = SosBeaconCodec.PeerBeaconKey("peer-alpha", "Alpha", peerSecret)
        val matched = SosBeaconCodec.verifyAuthTag(decoded, listOf(peerKey), nowMs = nowMs + 15_000L)
        assertNotNull(matched)
        assertEquals("peer-alpha", matched!!.deviceId)

        // Wrong secret rejected
        val wrongKey = SosBeaconCodec.PeerBeaconKey("peer-alpha", "Alpha", ByteArray(32) { 0x11 })
        assertNull(SosBeaconCodec.verifyAuthTag(decoded, listOf(wrongKey), nowMs = nowMs))

        // Expired timestamp (>300s clock skew) rejected
        assertNull(SosBeaconCodec.verifyAuthTag(decoded, listOf(peerKey), nowMs = nowMs + 600_000L))
    }
}
