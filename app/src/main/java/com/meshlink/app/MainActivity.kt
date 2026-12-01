package com.meshlink.app

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import com.meshlink.app.crypto.storage.KeystoreSecurityMonitor
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.domain.repository.SettingsRepository
import android.Manifest
import com.meshlink.app.map.OfflineMapSyncWorker
import com.meshlink.app.service.NearbyService
import com.meshlink.app.ui.components.KeystoreDegradationBanner
import com.meshlink.app.ui.navigation.MeshLinkNavHost
import com.meshlink.app.ui.navigation.MeshBottomNavBar
import com.meshlink.app.ui.navigation.bottomNavItems
import com.meshlink.app.ui.theme.MeshLinkTheme
import com.meshlink.app.util.MeshEnvironmentChecker
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private var permissionsGranted by mutableStateOf(false)
    private var hasPermanentlyDenied by mutableStateOf(false)
    private var missingPermissionNames by mutableStateOf<List<String>>(emptyList())
    private var hasRequestedPermissionsOnce = false
    private var hasScheduledMapAutoSync = false

    private val requiredPermissions: Array<String>
        get() = MeshEnvironmentChecker.requiredNearbyPermissionsForApi(Build.VERSION.SDK_INT).toTypedArray()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            hasRequestedPermissionsOnce = true
            refreshPermissionsAndService()
        }

    private fun refreshPermissionsAndService() {
        val status = MeshEnvironmentChecker.inspect(
            context = this,
            activity = this,
            hasRequestedOnce = hasRequestedPermissionsOnce
        )
        missingPermissionNames = status.missingPermissions.map { it.substringAfterLast('.') }
        val criticalMissing = MeshEnvironmentChecker.criticalMeshPermissionsForApi(Build.VERSION.SDK_INT)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        permissionsGranted = criticalMissing.isEmpty()
        hasPermanentlyDenied = status.missingPermissions.any { perm ->
            hasRequestedPermissionsOnce &&
                !ActivityCompat.shouldShowRequestPermissionRationale(this, perm)
        }
        if (permissionsGranted) {
            NearbyService.start(this)
        }
        val hasLocationPermission = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasLocationPermission && !hasScheduledMapAutoSync) {
            hasScheduledMapAutoSync = true
            OfflineMapSyncWorker.enqueueOneTime(this, manualTrigger = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissionsAndService()

        setContent {
            val themeMode by settingsRepository.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DARK)
            val keystoreStatus by KeystoreSecurityMonitor.status.collectAsStateWithLifecycle()
            MeshLinkTheme(themeMode = themeMode) {
                if (permissionsGranted) {
                    val navController = rememberNavController()
                    val navBackStack  by navController.currentBackStackEntryAsState()
                    val currentDestination = navBackStack?.destination

                    val currentNavItem = bottomNavItems.firstOrNull { item ->
                        currentDestination?.hasRoute(item.screen::class) == true ||
                            currentDestination?.route == item.route
                    }
                    val showBottomBar = currentNavItem != null

                    Scaffold(
                        containerColor = MaterialTheme.colorScheme.background,
                        bottomBar = {
                            AnimatedVisibility(
                                visible = showBottomBar,
                                enter   = slideInVertically { it },
                                exit    = slideOutVertically { it }
                            ) {
                                MeshBottomNavBar(
                                    currentDestination = currentDestination,
                                    onNavigate         = { targetScreen ->
                                        navController.navigate(targetScreen) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState    = true
                                        }
                                    }
                                )
                            }
                        }
                    ) { innerPadding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            KeystoreDegradationBanner(status = keystoreStatus)
                            MeshLinkNavHost(
                                navController = navController,
                                modifier      = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                } else {
                    Scaffold(containerColor = MaterialTheme.colorScheme.background) { innerPadding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text  = "Nearby & Location Permissions Required",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text      = "MeshLink requires Bluetooth, Nearby Wi-Fi, and Location permissions to discover nearby phones offline.",
                                style     = MaterialTheme.typography.bodyMedium,
                                color     = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            if (missingPermissionNames.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text      = "Missing: ${missingPermissionNames.joinToString(", ")}",
                                    style     = MaterialTheme.typography.labelMedium,
                                    color     = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center
                                )
                            }
                            Spacer(modifier = Modifier.height(24.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Button(
                                    onClick = { permissionLauncher.launch(requiredPermissions) },
                                    shape   = RoundedCornerShape(12.dp),
                                    colors  = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary
                                    )
                                ) {
                                    Text(
                                        "Allow Permissions",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                if (hasPermanentlyDenied || hasRequestedPermissionsOnce) {
                                    Spacer(modifier = Modifier.width(12.dp))
                                    OutlinedButton(
                                        onClick = {
                                            startActivity(MeshEnvironmentChecker.openAppSettingsIntent(this@MainActivity))
                                        },
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text(
                                            "Open App Settings",
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsAndService()
    }
}
