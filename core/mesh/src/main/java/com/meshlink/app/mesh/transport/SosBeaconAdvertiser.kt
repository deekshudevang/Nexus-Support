package com.meshlink.app.mesh.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import timber.log.Timber

/**
 * BLE advertiser/scanner for passive SOS beacon broadcasting.
 *
 * Broadcasts encoded SOS data (from [SosBeaconCodec]) as BLE manufacturer data
 * so that nearby devices can detect the distress signal even without an active
 * Nearby Connections link. Any device scanning for our service UUID will pick up
 * the beacon and decode the SOS payload.
 *
 * Inspired by RESCUE-MESH's BleMeshService beacon advertising approach.
 */
@SuppressLint("MissingPermission") // Caller must ensure BT permissions
class SosBeaconAdvertiser(private val context: Context) {

    companion object {
        /** Custom service UUID for MeshLink SOS beacons. */
        val SOS_SERVICE_UUID: UUID = UUID.fromString("a1b2c3d4-e5f6-7890-abcd-ef1234567890")
    }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null

    private val _detectedBeacons = MutableSharedFlow<SosBeaconCodec.SosBeacon>(extraBufferCapacity = 32)
    val detectedBeacons: SharedFlow<SosBeaconCodec.SosBeacon> = _detectedBeacons

    @Volatile private var isAdvertising = false

    @Volatile private var lastAdvertisedPayload: ByteArray? = null

    @Volatile private var suspendedPayload: ByteArray? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            Timber.i("SOS beacon advertising started")
            isAdvertising = true
        }

        override fun onStartFailure(errorCode: Int) {
            Timber.e("SOS beacon advertising failed: $errorCode")
            isAdvertising = false
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result?.scanRecord?.getManufacturerSpecificData(SosBeaconCodec.MANUFACTURER_ID)?.let { data ->
                val beacon = SosBeaconCodec.decode(data)
                if (beacon != null) {
                    Timber.i("Detected SOS beacon: type=${beacon.emergencyType}, severity=${beacon.severity}")
                    _detectedBeacons.tryEmit(beacon)
                }
            }
        }
    }

    /**
     * Start broadcasting an SOS beacon with the given parameters.
     */
    fun startAdvertising(beaconData: ByteArray) {
        suspendedPayload = null
        if (isAdvertising && lastAdvertisedPayload?.contentEquals(beaconData) == true) return
        if (isAdvertising) {
            stopAdvertisingInternal(clearSuspended = false)
        }

        val adv = bluetoothManager?.adapter?.bluetoothLeAdvertiser ?: bluetoothAdapter?.bluetoothLeAdvertiser ?: run {
            Timber.w("BLE advertiser not available")
            suspendedPayload = beaconData.copyOf()
            return
        }
        advertiser = adv

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0) // Advertise indefinitely
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(SOS_SERVICE_UUID))
            .addManufacturerData(SosBeaconCodec.MANUFACTURER_ID, beaconData)
            .build()

        try {
            lastAdvertisedPayload = beaconData.copyOf()
            adv.startAdvertising(settings, data, advertiseCallback)
        } catch (se: SecurityException) {
            lastAdvertisedPayload = null
            Timber.w(se, "Missing BLE advertise permission; SOS beacon advertising skipped")
        }
    }

    fun stopAdvertising() {
        stopAdvertisingInternal(clearSuspended = true)
    }

    /**
     * Preserves any active SOS beacon payload when Bluetooth hardware disables so
     * [resumeAdvertisingIfSuspended] can restart it as soon as the radio returns ON.
     */
    fun pauseAdvertisingForRadioOff() {
        val activePayload = lastAdvertisedPayload ?: suspendedPayload
        if (activePayload != null) {
            suspendedPayload = activePayload.copyOf()
        }
        stopAdvertisingInternal(clearSuspended = false)
    }

    /**
     * Re-starts an active SOS BLE beacon after Bluetooth transitions from OFF back to ON.
     */
    fun resumeAdvertisingIfSuspended(): Boolean {
        val payload = suspendedPayload ?: return false
        isAdvertising = false
        lastAdvertisedPayload = null
        startAdvertising(payload)
        return true
    }

    fun hasSuspendedBeacon(): Boolean = suspendedPayload != null

    private fun stopAdvertisingInternal(clearSuspended: Boolean) {
        if (clearSuspended) {
            suspendedPayload = null
        }
        if (!isAdvertising) {
            lastAdvertisedPayload = null
            return
        }
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (se: SecurityException) {
            Timber.w(se, "Missing BLE permission stopping SOS beacon advertising")
        } finally {
            isAdvertising = false
            lastAdvertisedPayload = null
        }
        Timber.i("SOS beacon advertising stopped")
    }

    /**
     * Start scanning for SOS beacons from other devices.
     */
    fun startScanning() {
        val scan = bluetoothAdapter?.bluetoothLeScanner ?: return
        scanner = scan

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SOS_SERVICE_UUID))
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scan.startScan(listOf(filter), settings, scanCallback)
            Timber.i("SOS beacon scanning started")
        } catch (se: SecurityException) {
            Timber.w(se, "Missing BLE scan permission; SOS beacon scanning skipped")
        }
    }

    fun stopScanning() {
        try {
            scanner?.stopScan(scanCallback)
            Timber.i("SOS beacon scanning stopped")
        } catch (se: SecurityException) {
            Timber.w(se, "Missing BLE permission stopping SOS beacon scan")
        }
    }

    fun cleanup() {
        stopAdvertising()
        stopScanning()
    }
}
