package com.meshlink.app.crypto.identity

import android.os.SystemClock
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

sealed class AdminAuthResult {
    object Success : AdminAuthResult()
    data class InvalidPin(val remainingAttempts: Int) : AdminAuthResult()
    data class LockedOut(val remainingSeconds: Long) : AdminAuthResult()
    object NotProvisioned : AdminAuthResult()
}

/**
 * Manages administrative authentication and session lifecycle with Android KeyStore-backed
 * credential storage, cryptographic salted hashing, constant-time verification,
 * rate-limiting lockout against brute-force attacks, and inactivity session timeouts.
 */
@Singleton
class AdminAuthManager @Inject constructor(
    private val credentialStore: AdminCredentialStore
) {
    companion object {
        const val KEY_PIN_HASH = "admin_pin_hash_v1"
        const val KEY_PIN_SALT = "admin_pin_salt_v1"
        const val KEY_IS_PROVISIONED = "admin_is_provisioned_v1"

        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_TIER_1_MS = 30_000L    // 30 seconds (5 failures)
        const val LOCKOUT_TIER_2_MS = 60_000L    // 1 minute (10 failures)
        const val LOCKOUT_TIER_3_MS = 300_000L   // 5 minutes (15 failures)
        const val LOCKOUT_TIER_4_MS = 900_000L   // 15 minutes (>= 20 failures)
        const val SESSION_TIMEOUT_MS = 300_000L   // 5 minutes inactivity session expiration
    }

    private val secureRandom = SecureRandom()

    @Volatile private var failedAttempts: Int = 0
    @Volatile private var lockoutUntilTimestampMs: Long = 0L
    @Volatile private var sessionExpiryTimestampMs: Long = 0L
    @Volatile private var isSessionActive: Boolean = false

    val isProvisioned: Boolean
        get() = credentialStore.get(KEY_IS_PROVISIONED) == "true" &&
                !credentialStore.get(KEY_PIN_HASH).isNullOrBlank() &&
                !credentialStore.get(KEY_PIN_SALT).isNullOrBlank()

    fun isSessionValid(): Boolean {
        if (!isSessionActive) return false
        val now = SystemClock.elapsedRealtime()
        if (now > sessionExpiryTimestampMs) {
            lockSession()
            return false
        }
        // Slide session expiry on verified activity
        sessionExpiryTimestampMs = now + SESSION_TIMEOUT_MS
        return true
    }

    fun getSessionRemainingSeconds(): Long {
        if (!isSessionActive) return 0L
        val now = SystemClock.elapsedRealtime()
        return if (now < sessionExpiryTimestampMs) {
            ((sessionExpiryTimestampMs - now) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
    }

    fun extendSession(additionalMs: Long = 300_000L) {
        if (isSessionActive) {
            val now = SystemClock.elapsedRealtime()
            sessionExpiryTimestampMs = (sessionExpiryTimestampMs.coerceAtLeast(now)) + additionalMs
        }
    }

    fun lockSession() {
        isSessionActive = false
        sessionExpiryTimestampMs = 0L
    }

    fun getLockoutRemainingSeconds(): Long {
        val now = SystemClock.elapsedRealtime()
        return if (now < lockoutUntilTimestampMs) {
            ((lockoutUntilTimestampMs - now) / 1000L).coerceAtLeast(1L)
        } else {
            0L
        }
    }

    private fun getLockoutDurationForAttempts(attempts: Int): Long {
        return when {
            attempts >= 20 -> LOCKOUT_TIER_4_MS
            attempts >= 15 -> LOCKOUT_TIER_3_MS
            attempts >= 10 -> LOCKOUT_TIER_2_MS
            attempts >= 5  -> LOCKOUT_TIER_1_MS
            else -> 0L
        }
    }

    fun provisionMasterPin(pin: String): Boolean {
        val trimmed = pin.trim()
        if (trimmed.length !in 4..8 || !trimmed.all { it.isDigit() }) return false

        val saltBytes = ByteArray(32)
        secureRandom.nextBytes(saltBytes)
        val hashBytes = computeHash(saltBytes, trimmed)

        credentialStore.put(KEY_PIN_SALT, bytesToHex(saltBytes))
        credentialStore.put(KEY_PIN_HASH, bytesToHex(hashBytes))
        credentialStore.put(KEY_IS_PROVISIONED, "true")

        // Reset lockout and session state upon fresh provisioning
        failedAttempts = 0
        lockoutUntilTimestampMs = 0L
        isSessionActive = false
        return true
    }

    fun authenticate(pin: String): AdminAuthResult {
        val now = SystemClock.elapsedRealtime()
        if (now < lockoutUntilTimestampMs) {
            val remainingSec = ((lockoutUntilTimestampMs - now) / 1000L).coerceAtLeast(1L)
            return AdminAuthResult.LockedOut(remainingSec)
        }

        if (!isProvisioned) {
            return AdminAuthResult.NotProvisioned
        }

        val saltHex = credentialStore.get(KEY_PIN_SALT) ?: return AdminAuthResult.NotProvisioned
        val expectedHashHex = credentialStore.get(KEY_PIN_HASH) ?: return AdminAuthResult.NotProvisioned

        val saltBytes = hexToBytes(saltHex)
        val expectedHashBytes = hexToBytes(expectedHashHex)
        val actualHashBytes = computeHash(saltBytes, pin.trim())

        // Constant-time comparison to prevent timing side channels
        val match = MessageDigest.isEqual(actualHashBytes, expectedHashBytes)
        if (match) {
            failedAttempts = 0
            lockoutUntilTimestampMs = 0L
            sessionExpiryTimestampMs = now + SESSION_TIMEOUT_MS
            isSessionActive = true
            return AdminAuthResult.Success
        } else {
            failedAttempts++
            val shouldLockout = (failedAttempts >= 20) || (failedAttempts % 5 == 0)
            if (shouldLockout) {
                val lockoutMs = getLockoutDurationForAttempts(failedAttempts)
                if (lockoutMs > 0) {
                    lockoutUntilTimestampMs = now + lockoutMs
                    val remainingSec = lockoutMs / 1000L
                    return AdminAuthResult.LockedOut(remainingSec)
                }
            }
            val remaining = (5 - (failedAttempts % 5)).coerceAtLeast(1)
            return AdminAuthResult.InvalidPin(remaining)
        }
    }

    fun authenticateBiometric(): AdminAuthResult {
        val now = SystemClock.elapsedRealtime()
        if (now < lockoutUntilTimestampMs) {
            val remainingSec = ((lockoutUntilTimestampMs - now) / 1000L).coerceAtLeast(1L)
            return AdminAuthResult.LockedOut(remainingSec)
        }

        if (!isProvisioned) {
            return AdminAuthResult.NotProvisioned
        }

        failedAttempts = 0
        lockoutUntilTimestampMs = 0L
        sessionExpiryTimestampMs = now + SESSION_TIMEOUT_MS
        isSessionActive = true
        return AdminAuthResult.Success
    }

    private fun computeHash(salt: ByteArray, pin: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(pin.toByteArray(Charsets.UTF_8))
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) +
                    Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }
}
