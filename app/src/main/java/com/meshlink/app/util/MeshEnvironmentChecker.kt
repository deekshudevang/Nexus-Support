package com.meshlink.app.util

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

data class MeshEnvironmentStatus(
    val requiredPermissions: List<String> = emptyList(),
    val missingPermissions: List<String> = emptyList(),
    val permanentlyDeniedPermissions: List<String> = emptyList(),
    val permissionStatuses: Map<String, Boolean> = emptyMap(),
    val bluetoothEnabled: Boolean = true,
    val wifiEnabled: Boolean = true,
    val locationEnabled: Boolean = true,
    val playServicesAvailable: Boolean = true,
    val playServicesStatusCode: Int = ConnectionResult.SUCCESS,
    val ignoringBatteryOptimizations: Boolean = true
) {
    val allPermissionsGranted: Boolean get() = missingPermissions.isEmpty()

    val firstBlockingIssue: String?
        get() = when {
            missingPermissions.isNotEmpty() ->
                "Missing permissions: ${missingPermissions.joinToString { it.substringAfterLast('.') }}"
            !playServicesAvailable ->
                "Google Play Services is missing or outdated (code $playServicesStatusCode)."
            !bluetoothEnabled ->
                "Bluetooth is OFF. Turn ON Bluetooth for Nearby discovery and BLE SOS."
            !wifiEnabled ->
                "Wi-Fi is OFF. Turn ON Wi-Fi (no internet network needed) for Nearby high-bandwidth links."
            !locationEnabled ->
                "Location Services are OFF. Turn ON system Location for Nearby discovery and SOS GPS."
            else -> null
        }
}

object MeshEnvironmentChecker {

    /**
     * Pure API-level permission mapping for Nearby Connections + foreground service + SOS GPS.
     * - Android 13+ (API 33–36): BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT,
     *   NEARBY_WIFI_DEVICES, POST_NOTIFICATIONS, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION
     * - Android 12/12L (API 31–32): BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT,
     *   ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION
     * - Android 11 & below (API 26–30): ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION
     *   (legacy BLUETOOTH, BLUETOOTH_ADMIN, ACCESS_WIFI_STATE, CHANGE_WIFI_STATE are manifest install-time)
     */
    fun requiredNearbyPermissionsForApi(sdkInt: Int): List<String> = buildList {
        if (sdkInt >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /**
     * Critical permissions required before starting NearbyService foreground connectedDevice service.
     */
    fun criticalMeshPermissionsForApi(sdkInt: Int): List<String> =
        requiredNearbyPermissionsForApi(sdkInt).filter { it != Manifest.permission.POST_NOTIFICATIONS }

    fun hasNearbyRuntimePermissions(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        criticalMeshPermissionsForApi(sdkInt).all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }

    fun inspect(
        context: Context,
        activity: Activity? = null,
        hasRequestedOnce: Boolean = false
    ): MeshEnvironmentStatus {
        val perms = requiredNearbyPermissionsForApi(Build.VERSION.SDK_INT)
        val statusMap = perms.associateWith { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
        val missing = statusMap.filterValues { !it }.keys.toList()
        val permDenied = if (activity != null && hasRequestedOnce) {
            missing.filter { perm -> !ActivityCompat.shouldShowRequestPermissionRationale(activity, perm) }
        } else {
            emptyList()
        }

        val btAdapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val bluetoothEnabled = btAdapter?.isEnabled ?: false

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiEnabled = wifiManager?.isWifiEnabled ?: false

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locationEnabled = locationManager?.let { LocationManagerCompat.isLocationEnabled(it) } ?: false

        val gaa = GoogleApiAvailability.getInstance()
        val gmsCode = runCatching { gaa.isGooglePlayServicesAvailable(context) }.getOrDefault(ConnectionResult.SERVICE_MISSING)
        val gmsAvailable = gmsCode == ConnectionResult.SUCCESS

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true

        return MeshEnvironmentStatus(
            requiredPermissions = perms,
            missingPermissions = missing,
            permanentlyDeniedPermissions = permDenied,
            permissionStatuses = statusMap,
            bluetoothEnabled = bluetoothEnabled,
            wifiEnabled = wifiEnabled,
            locationEnabled = locationEnabled,
            playServicesAvailable = gmsAvailable,
            playServicesStatusCode = gmsCode,
            ignoringBatteryOptimizations = ignoringBattery
        )
    }

    fun openAppSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun openBluetoothSettingsIntent(): Intent =
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openWifiSettingsIntent(): Intent =
        Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openLocationSettingsIntent(): Intent =
        Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openBatteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
