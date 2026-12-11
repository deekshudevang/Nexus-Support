package com.meshlink.app.mesh.transport

import android.util.Base64
import com.meshlink.app.crypto.storage.TinkSecureStorage
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
import timber.log.Timber

/**
 * Manages the local BLE SOS HMAC secret and known peers' shared beacon secrets.
 * Peer secrets are persisted inside [TinkSecureStorage] and only exchanged after an
 * authenticated ECDH Nearby handshake succeeds.
 */
class SosBeaconKeyStore(
    private val secureStorage: TinkSecureStorage? = null
) {
    companion object {
        private const val KEY_LOCAL_SECRET = "local_ble_beacon_hmac_secret"
        private const val KEY_PEER_SECRETS = "known_peer_ble_beacon_secrets"
        private const val SECRET_BYTES = 32
    }

    private val random = SecureRandom()
    private val lock = Any()
    private val inMemoryPeers = ConcurrentHashMap<String, SosBeaconCodec.PeerBeaconKey>()

    @Volatile
    private var cachedLocalSecret: ByteArray? = null

    init {
        loadPeersFromStorage()
    }

    fun getOrCreateLocalSecret(): ByteArray {
        cachedLocalSecret?.let { return it }
        synchronized(lock) {
            cachedLocalSecret?.let { return it }
            val stored = secureStorage?.getString(KEY_LOCAL_SECRET)
            val decoded = stored?.let {
                try {
                    Base64.decode(it, Base64.NO_WRAP).takeIf { bytes -> bytes.size == SECRET_BYTES }
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            val secret = decoded ?: ByteArray(SECRET_BYTES).also { bytes ->
                random.nextBytes(bytes)
                secureStorage?.putString(KEY_LOCAL_SECRET, Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
            cachedLocalSecret = secret
            return secret
        }
    }

    fun registerPeerBeaconSecret(deviceId: String, displayName: String, secret: ByteArray) {
        if (secret.size < 16) return
        val copy = secret.copyOf()
        inMemoryPeers[deviceId] = SosBeaconCodec.PeerBeaconKey(
            deviceId = deviceId,
            displayName = displayName.ifBlank { deviceId },
            secret = copy
        )
        persistPeersToStorage()
    }

    fun getCandidatesForHash(deviceIdHash: Int): List<SosBeaconCodec.PeerBeaconKey> {
        return inMemoryPeers.values.filter {
            SosBeaconCodec.crc32(it.deviceId.toByteArray()) == deviceIdHash
        }
    }

    fun getAllPeerKeys(): List<SosBeaconCodec.PeerBeaconKey> = inMemoryPeers.values.toList()

    private fun loadPeersFromStorage() {
        val raw = secureStorage?.getString(KEY_PEER_SECRETS) ?: return
        try {
            val json = JSONObject(raw)
            val keys = json.keys()
            while (keys.hasNext()) {
                val deviceId = keys.next()
                val obj = json.optJSONObject(deviceId) ?: continue
                val secretB64 = obj.optString("secret", "")
                val name = obj.optString("name", deviceId)
                if (secretB64.isNotBlank()) {
                    val bytes = Base64.decode(secretB64, Base64.NO_WRAP)
                    if (bytes.size >= 16) {
                        inMemoryPeers[deviceId] = SosBeaconCodec.PeerBeaconKey(deviceId, name, bytes)
                    }
                }
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse stored peer beacon secrets")
        }
    }

    private fun persistPeersToStorage() {
        val storage = secureStorage ?: return
        try {
            val root = JSONObject()
            for ((deviceId, peer) in inMemoryPeers) {
                val entry = JSONObject()
                entry.put("name", peer.displayName)
                entry.put("secret", Base64.encodeToString(peer.secret, Base64.NO_WRAP))
                root.put(deviceId, entry)
            }
            storage.putString(KEY_PEER_SECRETS, root.toString())
        } catch (e: Exception) {
            Timber.w(e, "Failed to persist peer beacon secrets")
        }
    }
}
