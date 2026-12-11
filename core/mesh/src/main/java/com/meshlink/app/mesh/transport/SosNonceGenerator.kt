package com.meshlink.app.mesh.transport

import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates unique per-activation nonces for SOS beacons.
 */
@Singleton
class SosNonceGenerator @Inject constructor(
    private val random: java.util.Random = SecureRandom()
) {
    /**
     * Generates an 8-bit cryptographically random nonce for an SOS activation.
     * Note: As proven in defect N4 analysis, an 8-bit nonce (256 values) cannot guarantee
     * collision resistance under repeated emissions; it serves solely as an ephemeral
     * correlation hint alongside the authoritative 128-bit mesh UUID.
     */
    @Synchronized
    fun nextNonce(): Byte {
        val b = ByteArray(1)
        random.nextBytes(b)
        return b[0]
    }
}
