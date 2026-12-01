package com.meshlink.app.mesh.transport

import com.meshlink.app.domain.model.QuarantinedSosBeacon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Cryptographically verifies incoming BLE SOS beacons and quarantines unauthenticated,
 * forged, expired, or replayed beacons into an isolated rate-limited list with zero
 * alarm/sound notification escalation.
 */
class SosBeaconAuthenticator(
    private val keyStore: SosBeaconKeyStore = SosBeaconKeyStore(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val REPLAY_WINDOW_MS = 10 * 60_000L
        const val QUARANTINE_PER_SOURCE_COOLDOWN_MS = 30_000L
        const val MAX_QUARANTINED_PER_MINUTE = 5
        const val MAX_QUARANTINED_LIST_SIZE = 25
    }

    sealed class VerificationOutcome {
        data class Verified(
            val deviceId: String,
            val displayName: String,
            val beacon: SosBeaconCodec.SosBeacon
        ) : VerificationOutcome()

        data class Quarantined(
            val reason: String,
            val beacon: SosBeaconCodec.SosBeacon,
            val acceptedIntoList: Boolean
        ) : VerificationOutcome()
    }

    private val seenVerifiedReplayKeys = ConcurrentHashMap<String, Long>()
    private val quarantineSourceLastSeen = ConcurrentHashMap<Int, Long>()
    private val quarantineGlobalWindow = ConcurrentLinkedQueue<Long>()
    private val _quarantinedBeacons = MutableStateFlow<List<QuarantinedSosBeacon>>(emptyList())
    val quarantinedBeacons: StateFlow<List<QuarantinedSosBeacon>> = _quarantinedBeacons.asStateFlow()

    @Synchronized
    fun verifyAndClassify(beacon: SosBeaconCodec.SosBeacon): VerificationOutcome {
        val now = clock()
        pruneReplayCache(now)

        if (!beacon.isAuthenticatedFormat) {
            return quarantine(beacon, "Missing cryptographic MAC tag", now)
        }

        if (!SosBeaconCodec.isTimestampFreshV2(beacon.timestampDelta, now)) {
            return quarantine(beacon, "Expired or future beacon timestamp", now)
        }

        val candidates = keyStore.getCandidatesForHash(beacon.deviceIdHash)
        if (candidates.isEmpty()) {
            return quarantine(beacon, "Unknown sender (no verified handshake key)", now)
        }

        val matchedPeer = SosBeaconCodec.verifyAuthTag(beacon, candidates, now)
            ?: return quarantine(beacon, "Forged or invalid HMAC authentication tag", now)

        val replayKey = "${matchedPeer.deviceId}:${beacon.timestampDelta}:${beacon.nonce}:${beacon.authTagHex}"
        if (seenVerifiedReplayKeys.containsKey(replayKey)) {
            return quarantine(beacon, "Replayed BLE SOS beacon", now)
        }
        seenVerifiedReplayKeys[replayKey] = now + REPLAY_WINDOW_MS

        return VerificationOutcome.Verified(
            deviceId = matchedPeer.deviceId,
            displayName = matchedPeer.displayName,
            beacon = beacon
        )
    }

    private fun quarantine(
        beacon: SosBeaconCodec.SosBeacon,
        reason: String,
        now: Long
    ): VerificationOutcome.Quarantined {
        val lastFromSource = quarantineSourceLastSeen[beacon.deviceIdHash] ?: 0L
        if (now - lastFromSource < QUARANTINE_PER_SOURCE_COOLDOWN_MS) {
            Timber.d("SosBeaconAuthenticator: Rate-limited unauthenticated beacon from hash=%s (%s)", beacon.deviceIdHash, reason)
            return VerificationOutcome.Quarantined(reason, beacon, acceptedIntoList = false)
        }

        while (quarantineGlobalWindow.peek()?.let { now - it > 60_000L } == true) {
            quarantineGlobalWindow.poll()
        }
        if (quarantineGlobalWindow.size >= MAX_QUARANTINED_PER_MINUTE) {
            Timber.w("SosBeaconAuthenticator: Global unauthenticated beacon rate limit reached ($MAX_QUARANTINED_PER_MINUTE/min)")
            return VerificationOutcome.Quarantined(reason, beacon, acceptedIntoList = false)
        }

        quarantineSourceLastSeen[beacon.deviceIdHash] = now
        quarantineGlobalWindow.add(now)

        val entry = QuarantinedSosBeacon(
            id = "quar-${beacon.deviceIdHash}-${beacon.timestampDelta}-${beacon.nonce ?: 0}-$now",
            deviceIdHash = beacon.deviceIdHash,
            emergencyType = beacon.emergencyType.name,
            severity = beacon.severity,
            latitude = beacon.latitude?.toDouble(),
            longitude = beacon.longitude?.toDouble(),
            receivedAtMs = now,
            reason = reason
        )

        val updated = (listOf(entry) + _quarantinedBeacons.value).take(MAX_QUARANTINED_LIST_SIZE)
        _quarantinedBeacons.value = updated
        Timber.w("SosBeaconAuthenticator: Quarantined unauthenticated BLE beacon hash=%s reason=%s", beacon.deviceIdHash, reason)
        return VerificationOutcome.Quarantined(reason, beacon, acceptedIntoList = true)
    }

    @Synchronized
    fun clearQuarantined() {
        _quarantinedBeacons.value = emptyList()
    }

    private fun pruneReplayCache(now: Long) {
        val it = seenVerifiedReplayKeys.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= now) {
                it.remove()
            }
        }
    }
}
