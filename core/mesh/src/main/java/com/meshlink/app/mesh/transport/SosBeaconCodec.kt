package com.meshlink.app.mesh.transport

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Compact binary SOS beacon codec for BLE advertising payloads.
 *
 * Supports:
 * - Legacy V0 (18 bytes) and V1 (19 bytes, +1-byte nonce): unauthenticated CRC-16 frames
 * - Authenticated V2 (24 bytes): V1 19-byte body + 5-byte truncated HMAC-SHA256 tag
 *   using a shared peer beacon secret and 16-bit epoch-second timestamp.
 */
object SosBeaconCodec {

    const val BEACON_SIZE = 18
    const val BEACON_V1_SIZE = 19
    const val AUTH_TAG_SIZE = 5
    const val BEACON_V2_AUTH_SIZE = BEACON_V1_SIZE + AUTH_TAG_SIZE
    const val DEFAULT_MAX_CLOCK_SKEW_SEC = 300
    private val V2_DOMAIN_SEPARATOR = "MESHLINK_BLE_SOS_V2".toByteArray(Charsets.UTF_8)

    /** BLE manufacturer ID — use 0xFFFF (reserved for testing/development). */
    const val MANUFACTURER_ID = 0xFFFF

    enum class EmergencyType(val code: Byte) {
        MEDICAL(0),
        FIRE(1),
        FLOOD(2),
        EARTHQUAKE(3),
        SECURITY(4),
        TRAPPED(5),
        LOST(6),
        OTHER(7);

        companion object {
            fun fromCode(code: Byte): EmergencyType = entries.firstOrNull { it.code == code } ?: OTHER
        }
    }

    data class SosBeacon(
        val deviceIdHash: Int,
        val latitude: Float?,
        val longitude: Float?,
        val emergencyType: EmergencyType,
        val severity: Int,
        val timestampDelta: Int,
        val nonce: Byte? = null,
        val authTagHex: String? = null,
        val rawBodyHex: String? = null
    ) {
        val hasValidLocation: Boolean
            get() = latitude != null && longitude != null

        val isAuthenticatedFormat: Boolean
            get() = !authTagHex.isNullOrEmpty() && !rawBodyHex.isNullOrEmpty()
    }

    data class PeerBeaconKey(
        val deviceId: String,
        val displayName: String,
        val secret: ByteArray
    )

    fun encode(
        deviceId: String,
        latitude: Double?,
        longitude: Double?,
        emergencyType: EmergencyType,
        severity: Int,
        nowMs: Long = System.currentTimeMillis(),
        nonce: Byte? = null,
        authSecret: ByteArray? = null
    ): ByteArray {
        val useV2Auth = authSecret != null
        val effectiveNonce = if (useV2Auth) (nonce ?: 0) else nonce
        val size = when {
            useV2Auth -> BEACON_V2_AUTH_SIZE
            effectiveNonce != null -> BEACON_V1_SIZE
            else -> BEACON_SIZE
        }
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

        buf.putInt(crc32(deviceId.toByteArray()))

        val isValidLat = latitude != null && !latitude.isNaN() && !latitude.isInfinite() && latitude in -90.0..90.0
        val isValidLon = longitude != null && !longitude.isNaN() && !longitude.isInfinite() && longitude in -180.0..180.0
        val isNullIsland = latitude == 0.0 && longitude == 0.0

        if (isValidLat && isValidLon && !isNullIsland) {
            buf.putFloat(latitude!!.toFloat())
            buf.putFloat(longitude!!.toFloat())
        } else {
            // Out-of-bounds / unavailable sentinel: Float.NaN in IEEE 754 float slots
            buf.putFloat(Float.NaN)
            buf.putFloat(Float.NaN)
        }

        buf.put(emergencyType.code)
        buf.put(severity.coerceIn(1, 5).toByte())

        val delta = if (useV2Auth) {
            // Modular 16-bit epoch-second counter (~18.2h cycle) avoids midnight clamp saturation
            ((nowMs / 1000L) and 0xFFFFL).toInt()
        } else {
            val midnightMs = nowMs - (nowMs % 86_400_000L)
            ((nowMs - midnightMs) / 1000).toInt().coerceIn(0, 65535)
        }
        buf.putShort(delta.toShort())

        // CRC-16 over first 16 bytes
        val payload = buf.array()
        val crc = crc16(payload, 0, 16)
        buf.putShort(crc)

        if (effectiveNonce != null) {
            buf.put(effectiveNonce)
        }

        if (authSecret != null) {
            val bodyWithNonce = payload.copyOfRange(0, BEACON_V1_SIZE)
            val tag = computeAuthTag(bodyWithNonce, authSecret)
            buf.put(tag)
        }

        return payload
    }

    fun decode(data: ByteArray): SosBeacon? {
        if (data.size != BEACON_SIZE && data.size != BEACON_V1_SIZE && data.size != BEACON_V2_AUTH_SIZE) return null

        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        // Verify CRC-16 integrity over bytes 0-15
        val expectedCrc = crc16(data, 0, 16)
        val actualCrc = ByteBuffer.wrap(data, 16, 2).order(ByteOrder.LITTLE_ENDIAN).short
        if (expectedCrc != actualCrc) return null

        val hash = buf.int
        val rawLat = buf.float
        val rawLon = buf.float
        val type = EmergencyType.fromCode(buf.get())
        val sev = (buf.get().toInt() and 0xFF).coerceIn(1, 5)
        val delta = buf.short.toInt() and 0xFFFF
        val nonce = if (data.size >= BEACON_V1_SIZE) data[18] else null
        val authTagHex = if (data.size == BEACON_V2_AUTH_SIZE) {
            data.copyOfRange(BEACON_V1_SIZE, BEACON_V2_AUTH_SIZE).toHex()
        } else {
            null
        }
        val rawBodyHex = if (data.size == BEACON_V2_AUTH_SIZE) {
            data.copyOfRange(0, BEACON_V1_SIZE).toHex()
        } else {
            null
        }

        val isValidLat = !rawLat.isNaN() && !rawLat.isInfinite() && rawLat in -90.0f..90.0f
        val isValidLon = !rawLon.isNaN() && !rawLon.isInfinite() && rawLon in -180.0f..180.0f
        val isNullIsland = rawLat == 0.0f && rawLon == 0.0f

        val (lat, lon) = if (isValidLat && isValidLon && !isNullIsland) {
            rawLat to rawLon
        } else {
            null to null
        }

        return SosBeacon(
            deviceIdHash = hash,
            latitude = lat,
            longitude = lon,
            emergencyType = type,
            severity = sev,
            timestampDelta = delta,
            nonce = nonce,
            authTagHex = authTagHex,
            rawBodyHex = rawBodyHex
        )
    }

    fun computeAuthTag(bodyWithNonce19: ByteArray, authSecret: ByteArray): ByteArray {
        require(bodyWithNonce19.size == BEACON_V1_SIZE) { "Expected 19-byte V1 body for HMAC-SHA256 tag" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(authSecret, "HmacSHA256"))
        mac.update(V2_DOMAIN_SEPARATOR)
        val digest = mac.doFinal(bodyWithNonce19)
        return digest.copyOfRange(0, AUTH_TAG_SIZE)
    }

    fun isTimestampFreshV2(
        timestampDelta: Int,
        nowMs: Long = System.currentTimeMillis(),
        maxClockSkewSec: Int = DEFAULT_MAX_CLOCK_SKEW_SEC
    ): Boolean {
        val currentSec16 = ((nowMs / 1000L) and 0xFFFFL).toInt()
        val forward = (currentSec16 - timestampDelta) and 0xFFFF
        val backward = (timestampDelta - currentSec16) and 0xFFFF
        return minOf(forward, backward) <= maxClockSkewSec
    }

    fun verifyAuthTag(
        beacon: SosBeacon,
        candidateKeys: List<PeerBeaconKey>,
        nowMs: Long = System.currentTimeMillis(),
        maxClockSkewSec: Int = DEFAULT_MAX_CLOCK_SKEW_SEC
    ): PeerBeaconKey? {
        val tagHex = beacon.authTagHex ?: return null
        val bodyHex = beacon.rawBodyHex ?: return null
        val providedTag = hexToBytes(tagHex) ?: return null
        val bodyBytes = hexToBytes(bodyHex) ?: return null
        if (providedTag.size != AUTH_TAG_SIZE || bodyBytes.size != BEACON_V1_SIZE) return null
        if (!isTimestampFreshV2(beacon.timestampDelta, nowMs, maxClockSkewSec)) return null

        for (candidate in candidateKeys) {
            if (crc32(candidate.deviceId.toByteArray()) != beacon.deviceIdHash) continue
            val expectedTag = computeAuthTag(bodyBytes, candidate.secret)
            if (MessageDigest.isEqual(providedTag, expectedTag)) {
                return candidate
            }
        }
        return null
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return try {
            ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    fun crc32(data: ByteArray): Int {
        val crc = java.util.zip.CRC32()
        crc.update(data)
        return crc.value.toInt()
    }

    private fun crc16(data: ByteArray, offset: Int, length: Int): Short {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc.toShort()
    }
}
