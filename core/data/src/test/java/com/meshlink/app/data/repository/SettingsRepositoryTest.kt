package com.meshlink.app.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    @get:Rule
    val tmpFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private lateinit var dataStoreFile: File
    private lateinit var repository: SettingsRepositoryImpl

    @Before
    fun setUp() {
        dataStoreFile = tmpFolder.newFile("test_settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { dataStoreFile }
        )
        repository = SettingsRepositoryImpl(dataStore)
    }

    @Test
    fun defaultValues_areExpected() = runTest(testDispatcher) {
        assertTrue("useNearby should default to true", repository.useNearby.first())
        assertFalse("useMeshtastic should default to false", repository.useMeshtastic.first())
        assertTrue("batteryOptimization should default to true", repository.batteryOptimization.first())
        assertFalse("crashReportingOptIn should default to false", repository.crashReportingOptIn.first())
    }

    @Test
    fun updateSettings_emitsUpdatedValues() = runTest(testDispatcher) {
        repository.setUseNearby(false)
        assertFalse(repository.useNearby.first())

        repository.setUseMeshtastic(true)
        assertTrue(repository.useMeshtastic.first())

        repository.setBatteryOptimization(false)
        assertFalse(repository.batteryOptimization.first())

        repository.setCrashReportingOptIn(true)
        assertTrue(repository.crashReportingOptIn.first())

        repository.setThemeMode(com.meshlink.app.domain.model.ThemeMode.SUNLIGHT)
        assertEquals(com.meshlink.app.domain.model.ThemeMode.SUNLIGHT, repository.themeMode.first())
    }

    @Test
    fun updateSettings_persistsValuesAcrossReload() = runTest(testDispatcher) {
        val reloadFile = tmpFolder.newFile("reload_settings.preferences_pb")
        val scope1 = CoroutineScope(Dispatchers.Unconfined + Job())
        val store1 = PreferenceDataStoreFactory.create(scope = scope1, produceFile = { reloadFile })
        val repo1 = SettingsRepositoryImpl(store1)

        repo1.setUseNearby(false)
        repo1.setUseMeshtastic(true)
        repo1.setBatteryOptimization(false)
        repo1.setCrashReportingOptIn(true)
        repo1.setThemeMode(com.meshlink.app.domain.model.ThemeMode.SUNLIGHT)

        // Cancel scope1 to release DataStore lock before opening reloadFile in a new store
        scope1.cancel()

        val scope2 = CoroutineScope(Dispatchers.Unconfined + Job())
        val store2 = PreferenceDataStoreFactory.create(scope = scope2, produceFile = { reloadFile })
        val repo2 = SettingsRepositoryImpl(store2)

        assertFalse("Persisted useNearby should be false", repo2.useNearby.first())
        assertTrue("Persisted useMeshtastic should be true", repo2.useMeshtastic.first())
        assertFalse("Persisted batteryOptimization should be false", repo2.batteryOptimization.first())
        assertTrue("Persisted crashReportingOptIn should be true", repo2.crashReportingOptIn.first())
        assertEquals(
            "Persisted themeMode should be SUNLIGHT",
            com.meshlink.app.domain.model.ThemeMode.SUNLIGHT,
            repo2.themeMode.first()
        )

        scope2.cancel()
    }

    @Test
    fun normalizeBackendBaseUrl_rejectsCleartextWhenDisallowedAndAppendsTrailingSlash() {
        val https = SettingsRepositoryImpl.normalizeBackendBaseUrl("https://api.example.org/gateway", allowCleartext = false)
        assertEquals("https://api.example.org/gateway/", https)

        var rejected = false
        try {
            SettingsRepositoryImpl.normalizeBackendBaseUrl("http://192.168.1.4:8000", allowCleartext = false)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("Cleartext HTTP must be rejected when allowCleartext=false", rejected)
    }

    @Test
    fun syncTelemetryAndBackendUrl_persistCorrectly() = runTest(testDispatcher) {
        repository.setBackendBaseUrl("https://meshlink.example.org:8443")
        assertEquals("https://meshlink.example.org:8443/", repository.getEffectiveBackendBaseUrl())

        // Verify cleartext HTTP normalization behavior matches allowCleartext flag regardless of variant BuildConfig
        assertEquals(
            "http://192.168.1.4:8000/",
            SettingsRepositoryImpl.normalizeBackendBaseUrl("http://192.168.1.4:8000", allowCleartext = true)
        )

        repository.recordSyncResult(
            timestampMs = 1795840000000L,
            success = true,
            syncedCount = 3,
            httpStatus = 200
        )
        val telemetry = repository.syncTelemetry.first()
        assertEquals(1795840000000L, telemetry.lastSyncSuccessMs)
        assertEquals(3, telemetry.lastSyncedCount)
        assertEquals(200, telemetry.lastHttpStatus)
    }
}
