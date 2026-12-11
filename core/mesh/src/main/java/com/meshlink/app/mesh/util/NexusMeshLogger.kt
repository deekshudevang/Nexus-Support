package com.meshlink.app.mesh.util

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshErrorEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import timber.log.Timber

/**
 * Structured mesh logger using a consistent `NexusMesh` tag.
 *
 * Security rule: NEVER pass plaintext SOS descriptions, encryption keys, or full payloads
 * into this logger. Only metadata (event name, endpointId, messageId, status codes) is logged.
 * In release builds, Timber only emits if a debug tree is planted.
 */
class NexusMeshLogger(
    private val maxLogs: Int = 60,
    private val maxErrors: Int = 20
) {
    companion object {
        const val TAG = "NexusMesh"
    }

    private val logs = CopyOnWriteArrayList<String>()
    private val errors = CopyOnWriteArrayList<MeshErrorEvent>()

    fun logEvent(event: String, detail: String = "") {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = if (detail.isBlank()) "[$ts] $event" else "[$ts] $event | $detail"
        Timber.tag(TAG).i(line)
        logs.add(line)
        while (logs.size > maxLogs) {
            logs.removeAt(0)
        }
    }

    fun logError(
        code: MeshErrorCode,
        userMessage: String,
        endpointId: String? = null,
        detail: String = "",
        throwable: Throwable? = null
    ): MeshErrorEvent {
        val now = System.currentTimeMillis()
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now))
        val epPart = endpointId?.let { " ep=$it" } ?: ""
        val detailPart = if (detail.isBlank()) "" else " ($detail)"
        val line = "[$ts] ERROR code=${code.name}$epPart$detailPart"

        if (throwable != null) {
            Timber.tag(TAG).w(throwable, line)
        } else {
            Timber.tag(TAG).w(line)
        }

        logs.add(line)
        while (logs.size > maxLogs) {
            logs.removeAt(0)
        }

        val event = MeshErrorEvent(
            timestampMs = now,
            code = code,
            userMessage = userMessage,
            endpointId = endpointId,
            detail = detail
        )
        errors.add(event)
        while (errors.size > maxErrors) {
            errors.removeAt(0)
        }
        return event
    }

    fun recentLogsSnapshot(): List<String> = logs.toList()

    fun recentErrorsSnapshot(): List<MeshErrorEvent> = errors.toList()
}

/**
 * Maps Google Nearby Connections exceptions & status codes to user-friendly error events.
 */
object NearbyErrorMapper {

    fun mapStatusCode(statusCode: Int, statusMessage: String? = null): Pair<MeshErrorCode, String> {
        return when (statusCode) {
            ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR ->
                MeshErrorCode.BLUETOOTH_OFF to "Bluetooth/Radio error. Verify Bluetooth and Wi-Fi are turned ON and retry."
            ConnectionsStatusCodes.MISSING_SETTING_LOCATION_MUST_BE_ON ->
                MeshErrorCode.LOCATION_OFF to "Location services must be turned ON for Nearby device discovery."
            ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED ->
                MeshErrorCode.CONNECTION_REJECTED to "Connection rejected by the remote device."
            ConnectionsStatusCodes.STATUS_NOT_CONNECTED_TO_ENDPOINT ->
                MeshErrorCode.CONNECTION_LOST to "Not connected to peer. Reconnect and try again."
            ConnectionsStatusCodes.STATUS_ENDPOINT_IO_ERROR,
            ConnectionsStatusCodes.STATUS_PAYLOAD_IO_ERROR ->
                MeshErrorCode.TRANSMISSION_FAILED to "Nearby radio transfer failed. Keep devices close and retry."
            ConnectionsStatusCodes.STATUS_ENDPOINT_UNKNOWN ->
                MeshErrorCode.DEVICE_NOT_DISCOVERED to "Device is no longer in range. Rescan to discover it."
            ConnectionsStatusCodes.STATUS_OUT_OF_ORDER_API_CALL,
            ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING,
            ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING,
            ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT,
            ConnectionsStatusCodes.STATUS_ALREADY_HAVE_ACTIVE_STRATEGY ->
                MeshErrorCode.UNKNOWN to "Nearby radio state reset required. Please retry."
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADMIN,
            ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_WIFI_STATE,
            ConnectionsStatusCodes.MISSING_PERMISSION_CHANGE_WIFI_STATE,
            ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_COARSE_LOCATION,
            ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_FINE_LOCATION,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_SCAN,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADVERTISE,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_CONNECT,
            ConnectionsStatusCodes.MISSING_PERMISSION_NEARBY_WIFI_DEVICES ->
                MeshErrorCode.PERMISSIONS_MISSING to "Required Bluetooth, Wi-Fi, or Location permission is missing."
            ConnectionsStatusCodes.API_CONNECTION_FAILED_ALREADY_IN_USE,
            CommonStatusCodes.SIGN_IN_REQUIRED,
            CommonStatusCodes.API_NOT_CONNECTED,
            CommonStatusCodes.NETWORK_ERROR ->
                MeshErrorCode.PLAY_SERVICES_UNAVAILABLE to "Google Play Services is missing, disabled, or needs an update."
            CommonStatusCodes.TIMEOUT ->
                MeshErrorCode.CONNECTION_TIMEOUT to "Connection attempt timed out. Move closer and retry."
            else ->
                MeshErrorCode.UNKNOWN to (
                    statusMessage?.takeIf { it.isNotBlank() }
                        ?: "Nearby error (code $statusCode). Please retry."
                    )
        }
    }

    fun mapException(e: Exception): Pair<MeshErrorCode, String> {
        return if (e is ApiException) {
            mapStatusCode(e.statusCode, e.statusMessage)
        } else if (e is SecurityException) {
            MeshErrorCode.PERMISSIONS_MISSING to "Permission denied by Android OS. Grant Nearby & Location permissions."
        } else {
            MeshErrorCode.UNKNOWN to (e.message?.takeIf { it.isNotBlank() } ?: "Nearby operation failed.")
        }
    }
}
