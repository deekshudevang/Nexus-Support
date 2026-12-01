package com.meshlink.app.crypto.storage

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

data class DegradedKeystoreComponent(
    val component: String,
    val reason: String,
    val timestampMs: Long
)

data class KeystoreSecurityStatus(
    val isDegraded: Boolean = false,
    val degradedComponents: List<DegradedKeystoreComponent> = emptyList()
) {
    fun summaryMessage(): String {
        if (!isDegraded || degradedComponents.isEmpty()) {
            return "Hardware AndroidKeyStore active"
        }
        val names = degradedComponents.joinToString(", ") { it.component }
        return "Software keyset fallback active for: $names. Keys are not hardware-backed."
    }
}

/**
 * Tracks whether Tink AEAD keysets and database passphrases are protected by
 * hardware AndroidKeyStore or have fallen back to a software keyset.
 *
 * Software fallback is never silent: every fallback logs an error and updates
 * [status] so the UI displays a persistent security warning banner.
 */
object KeystoreSecurityMonitor {

    private val degradedByComponent = ConcurrentHashMap<String, DegradedKeystoreComponent>()
    private val _status = MutableStateFlow(KeystoreSecurityStatus())
    val status: StateFlow<KeystoreSecurityStatus> = _status.asStateFlow()

    fun reportHardwareKeystoreActive(component: String) {
        if (degradedByComponent.remove(component) != null) {
            publishLocked()
        }
    }

    fun reportSoftwareKeysetFallback(
        component: String,
        reason: String,
        throwable: Throwable? = null
    ) {
        val cleanReason = reason.ifBlank { "AndroidKeyStore unavailable" }
        Timber.e(
            throwable,
            "SECURITY DEGRADATION: component=%s fell back to software Tink keyset (%s)",
            component,
            cleanReason
        )
        degradedByComponent[component] = DegradedKeystoreComponent(
            component = component,
            reason = cleanReason,
            timestampMs = System.currentTimeMillis()
        )
        publishLocked()
    }

    private fun publishLocked() {
        val items = degradedByComponent.values.sortedBy { it.component }
        _status.value = KeystoreSecurityStatus(
            isDegraded = items.isNotEmpty(),
            degradedComponents = items
        )
    }

    @VisibleForTesting
    fun resetForTesting() {
        degradedByComponent.clear()
        _status.value = KeystoreSecurityStatus()
    }
}
