package com.meshlink.app.mesh.transport

import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback

/**
 * Thin transport abstraction over Google Nearby [ConnectionsClient].
 * Allows deterministic unit testing with a fake Nearby client without altering
 * the Google Nearby Connections protocol or Strategy.
 */
interface NearbyClient {
    fun startAdvertising(
        name: String,
        serviceId: String,
        lifecycleCallback: ConnectionLifecycleCallback,
        options: AdvertisingOptions,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    )

    fun stopAdvertising()

    fun startDiscovery(
        serviceId: String,
        discoveryCallback: EndpointDiscoveryCallback,
        options: DiscoveryOptions,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    )

    fun stopDiscovery()

    fun requestConnection(
        name: String,
        endpointId: String,
        lifecycleCallback: ConnectionLifecycleCallback,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    )

    fun acceptConnection(
        endpointId: String,
        payloadCallback: PayloadCallback,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    )

    fun rejectConnection(
        endpointId: String,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    )

    fun sendPayload(
        endpointId: String,
        payload: Payload,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    )

    fun disconnectFromEndpoint(endpointId: String)

    fun stopAllEndpoints()
}

/**
 * Production [NearbyClient] backed directly by Play Services [ConnectionsClient].
 */
class GoogleNearbyClient(
    private val connectionsClient: ConnectionsClient
) : NearbyClient {

    override fun startAdvertising(
        name: String,
        serviceId: String,
        lifecycleCallback: ConnectionLifecycleCallback,
        options: AdvertisingOptions,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val task = connectionsClient.startAdvertising(name, serviceId, lifecycleCallback, options)
        task.addOnSuccessListener { onSuccess() }
        task.addOnFailureListener { onFailure(it) }
    }

    override fun stopAdvertising() {
        connectionsClient.stopAdvertising()
    }

    override fun startDiscovery(
        serviceId: String,
        discoveryCallback: EndpointDiscoveryCallback,
        options: DiscoveryOptions,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val task = connectionsClient.startDiscovery(serviceId, discoveryCallback, options)
        task.addOnSuccessListener { onSuccess() }
        task.addOnFailureListener { onFailure(it) }
    }

    override fun stopDiscovery() {
        connectionsClient.stopDiscovery()
    }

    override fun requestConnection(
        name: String,
        endpointId: String,
        lifecycleCallback: ConnectionLifecycleCallback,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val task = connectionsClient.requestConnection(name, endpointId, lifecycleCallback)
        task.addOnSuccessListener { onSuccess() }
        task.addOnFailureListener { onFailure(it) }
    }

    override fun acceptConnection(
        endpointId: String,
        payloadCallback: PayloadCallback,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val task = connectionsClient.acceptConnection(endpointId, payloadCallback)
        task.addOnSuccessListener { onSuccess() }
        task.addOnFailureListener { onFailure(it) }
    }

    override fun rejectConnection(
        endpointId: String,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val task = connectionsClient.rejectConnection(endpointId)
        task.addOnSuccessListener { onSuccess() }
        task.addOnFailureListener { onFailure(it) }
    }

    override fun sendPayload(
        endpointId: String,
        payload: Payload,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val task = connectionsClient.sendPayload(endpointId, payload)
        task.addOnSuccessListener { onSuccess() }
        task.addOnFailureListener { onFailure(it) }
    }

    override fun disconnectFromEndpoint(endpointId: String) {
        connectionsClient.disconnectFromEndpoint(endpointId)
    }

    override fun stopAllEndpoints() {
        connectionsClient.stopAllEndpoints()
    }
}
