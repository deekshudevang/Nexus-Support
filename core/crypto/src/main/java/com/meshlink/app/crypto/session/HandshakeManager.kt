package com.meshlink.app.crypto.session

import android.util.Base64
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.repository.DeviceRepository
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID

/**
 * Manages the ECDH handshake protocol between two devices.
 *
 * Protocol (both sides run simultaneously after Nearby connection is established):
 *
 *   1. [createHandshakePacket] — wraps own public key in a HANDSHAKE MeshPacket.
 *   2. [processHandshake]      — on receiving peer's HANDSHAKE packet:
 *        a. Decode peer public key from packet.content
 *        b. ECDH → shared secret (32 bytes, P-256)
 *        c. HKDF-SHA256 → 32-byte AES-256 session key
 *           (salt = min(A,B) || max(A,B) so both sides derive the same key)
 *        d. Store in [SessionKeyStore] under the peer's endpointId
 *        e. Mark session as CONNECTED-ready
 *
 * Session keys are never persisted — see [SessionKeyStore].
 */
@Singleton
class HandshakeManager @Inject constructor(
    private val keyManager: KeyProvider,
    private val sessionKeyStore: SessionKeyStore,
    private val deviceRepository: DeviceRepository
) {
    companion object {
        private const val HKDF_INFO = "MeshLink_v1_AES256GCM_Session"
        private const val SESSION_KEY_BYTES = 32   // AES-256

        /**
         * Returns a short 64-bit hex fingerprint (`XXXX XXXX XXXX XXXX`) of a peer's X.509 public key.
         */
        fun computeKeyFingerprint(publicKeyBytes: ByteArray): String {
            if (publicKeyBytes.isEmpty()) return ""
            val hash = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
            val hex = (0 until 8).joinToString("") { "%02X".format(hash[it]) }
            return hex.chunked(4).joinToString(" ")
        }

        /**
         * Builds the canonical QR payload for out-of-band peer identity verification.
         */
        fun buildVerificationQrPayload(
            deviceId: String,
            sasCode: String,
            keyFingerprint: String
        ): String {
            val cleanId = deviceId.trim().take(32)
            val cleanSas = sasCode.filter { it.isDigit() }
            val cleanFp = keyFingerprint.replace(" ", "").uppercase(java.util.Locale.ROOT)
            return "meshlink://v1?id=$cleanId&sas=$cleanSas&fp=$cleanFp"
        }

        /**
         * Verifies user-entered 6-digit SAS or scanned/pasted QR payload (`meshlink://v1?...`)
         * against expected peer credentials. Blank input returns false (callers treat blank as unconfirmed/manual only).
         */
        fun matchesVerificationInput(
            input: String,
            expectedSas: String,
            expectedDeviceId: String? = null,
            expectedFingerprint: String? = null
        ): Boolean {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return false
            val expectedDigits = expectedSas.filter { it.isDigit() }
            if (expectedDigits.length != 6) return false

            if (trimmed.startsWith("meshlink://", ignoreCase = true)) {
                val query = trimmed.substringAfter('?', "")
                if (query.isEmpty()) return false
                val params = query.split('&').mapNotNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx <= 0) null
                    else pair.substring(0, idx).lowercase(java.util.Locale.ROOT) to pair.substring(idx + 1)
                }.toMap()

                val qrSas = params["sas"]?.filter { it.isDigit() } ?: return false
                if (qrSas != expectedDigits) return false

                val qrId = params["id"]?.trim().orEmpty()
                if (!expectedDeviceId.isNullOrBlank() && qrId.isNotEmpty()) {
                    val expectedShortId = expectedDeviceId.trim().take(32)
                    if (qrId != expectedDeviceId.trim() && qrId != expectedShortId) return false
                }

                val qrFp = params["fp"]?.replace(" ", "")?.uppercase(java.util.Locale.ROOT).orEmpty()
                if (!expectedFingerprint.isNullOrBlank() && qrFp.isNotEmpty()) {
                    val expectedCleanFp = expectedFingerprint.replace(" ", "").uppercase(java.util.Locale.ROOT)
                    if (qrFp != expectedCleanFp) return false
                }
                return true
            }

            val digitsOnly = trimmed.filter { it.isDigit() }
            return digitsOnly == expectedDigits && trimmed.none { it.isLetter() }
        }
    }


    /**
     * Creates the HANDSHAKE packet this device should send immediately after
     * a Nearby Connections session is established.
     */
    fun createHandshakePacket(localDeviceId: String, remoteEndpointId: String): MeshPacket =
        MeshPacket(
            senderId   = localDeviceId,
            receiverId = remoteEndpointId,
            content    = Base64.encodeToString(keyManager.publicKeyBytes, Base64.NO_WRAP),
            timestamp  = System.currentTimeMillis(),
            type       = MeshPacket.PacketType.HANDSHAKE,
            messageId  = UUID.randomUUID().toString()
        )


    /**
     * Processes a HANDSHAKE packet received from [endpointId].
     * [peerPublicKeyBase64] is the Base64-encoded X.509 public key from the packet.
     *
     * @return true if the session key was successfully derived and stored.
     */
    suspend fun processHandshake(endpointId: String, peerDeviceId: String, peerPublicKeyBase64: String): Boolean {
        return try {
            val peerPubKeyBytes = Base64.decode(peerPublicKeyBase64, Base64.NO_WRAP)
            
            // TOFU pinning
            // NOTE: TOFU pinning is inherently vulnerable to first-contact MITM. 
            // SAS UI verification (computeSAS) must be completed by the user to actually close this gap.
            val existingDevice = deviceRepository.getDeviceById(peerDeviceId)
            if (existingDevice != null && !existingDevice.publicKey.contentEquals(peerPubKeyBytes)) {
                Timber.e("MITM alert: Key mismatch for device $peerDeviceId at endpoint $endpointId!")
                return false
            }

            // 1. ECDH shared secret
            val sharedSecret = keyManager.computeSharedSecret(peerPubKeyBytes)

            // 2. HKDF-SHA256 — deterministic salt = smaller_key || larger_key
            //    so both A and B always compute the same HKDF output regardless
            //    of which side initiated.
            val (first, second) = sortKeys(keyManager.publicKeyBytes, peerPubKeyBytes)
            val salt = first + second

            val sessionKeyBytes = hkdf(
                inputKeyMaterial = sharedSecret,
                salt             = salt,
                info             = HKDF_INFO.toByteArray(Charsets.UTF_8),
                length           = SESSION_KEY_BYTES
            )

            // 3. Wipe intermediate secret from memory (best-effort on JVM)
            sharedSecret.fill(0)

            val sessionKey: SecretKey = SecretKeySpec(sessionKeyBytes, "AES")
            sessionKeyBytes.fill(0)   // wipe derived key bytes after wrapping

            sessionKeyStore.storeSessionKey(endpointId, sessionKey)
            Timber.i("Handshake complete for $endpointId — AES-256 session key ready")
            true
        } catch (e: Exception) {
            Timber.e(e, "Handshake failed for $endpointId")
            false
        }
    }


    fun isHandshakeComplete(endpointId: String): Boolean =
        sessionKeyStore.isHandshakeComplete(endpointId)

    fun clearSession(endpointId: String) = sessionKeyStore.clearSession(endpointId)


    /**
     * RFC 5869 HKDF using HMAC-SHA256.
     * No external library required — uses only javax.crypto.Mac.
     */
    private fun hkdf(
        inputKeyMaterial: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int
    ): ByteArray {
        // Extract: PRK = HMAC-SHA256(salt, IKM)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(inputKeyMaterial)

        // Expand: T(1) = HMAC-SHA256(PRK, "" || info || 0x01)
        //         T(2) = HMAC-SHA256(PRK, T(1) || info || 0x02)  …etc.
        val output = ByteArrayOutputStream()
        var prev = ByteArray(0)
        var counter = 1
        while (output.size() < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(prev)
            mac.update(info)
            mac.update(counter.toByte())
            prev = mac.doFinal()
            output.write(prev)
            counter++
        }
        return output.toByteArray().copyOfRange(0, length)
    }


    /**
     * Computes a Short Authentication String (SAS) from the two public keys.
     * Used for out-of-band verification to prevent MITM attacks.
     */
    fun computeSAS(peerPublicKey: ByteArray): String {
        val (first, second) = sortKeys(keyManager.publicKeyBytes, peerPublicKey)
        val md = MessageDigest.getInstance("SHA-256")
        md.update(first)
        md.update(second)
        val hash = md.digest()
        
        // Extract 4 bytes and format as a 6-digit number
        val num = ((hash[0].toInt() and 0xFF) shl 24) or
                  ((hash[1].toInt() and 0xFF) shl 16) or
                  ((hash[2].toInt() and 0xFF) shl 8) or
                  (hash[3].toInt() and 0xFF)
        val positiveNum = num and 0x7FFFFFFF
        return String.format(java.util.Locale.ROOT, "%06d", positiveNum % 1000000)
    }


    /**
     * Lexicographic sort: ensures HKDF salt is identical on both devices,
     * regardless of which side is "initiator" vs "responder".
     */
    private fun sortKeys(a: ByteArray, b: ByteArray): Pair<ByteArray, ByteArray> {
        for (i in 0 until minOf(a.size, b.size)) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff < 0) return Pair(a, b)
            if (diff > 0) return Pair(b, a)
        }
        return if (a.size <= b.size) Pair(a, b) else Pair(b, a)
    }
}
