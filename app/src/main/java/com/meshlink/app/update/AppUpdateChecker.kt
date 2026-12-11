package com.meshlink.app.update

import com.meshlink.app.data.remote.AppVersionDto
import com.meshlink.app.data.remote.MeshBackendService
import java.io.IOException
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.HttpException

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val versionName: String, val versionCode: Int) : AppUpdateState
    data class UpdateAvailable(
        val latestVersionName: String,
        val latestVersionCode: Int,
        val updateUrl: String?,
        val releaseNotes: String
    ) : AppUpdateState
    data class UpdateRequired(
        val latestVersionName: String,
        val latestVersionCode: Int,
        val minSupportedVersionCode: Int,
        val updateUrl: String?
    ) : AppUpdateState
    data class UnavailableOffline(val reason: String) : AppUpdateState
}

/**
 * Compares local build metadata against the optional `/api/v1/app/version` endpoint.
 * Never throws or blocks offline mesh SOS operation when the network is unavailable.
 */
object AppUpdateChecker {

    fun evaluate(currentVersionCode: Int, currentVersionName: String, remote: AppVersionDto): AppUpdateState {
        val safeUrl = remote.updateUrl?.takeIf { it.startsWith("https://") }
        return when {
            currentVersionCode < remote.minSupportedVersionCode -> AppUpdateState.UpdateRequired(
                latestVersionName = remote.latestVersionName,
                latestVersionCode = remote.latestVersionCode,
                minSupportedVersionCode = remote.minSupportedVersionCode,
                updateUrl = safeUrl
            )
            currentVersionCode < remote.latestVersionCode -> AppUpdateState.UpdateAvailable(
                latestVersionName = remote.latestVersionName,
                latestVersionCode = remote.latestVersionCode,
                updateUrl = safeUrl,
                releaseNotes = remote.releaseNotes
            )
            else -> AppUpdateState.UpToDate(
                versionName = currentVersionName,
                versionCode = currentVersionCode
            )
        }
    }

    suspend fun check(backendService: MeshBackendService, currentVersionCode: Int, currentVersionName: String): AppUpdateState {
        return try {
            val remote = backendService.getAppVersion()
            evaluate(currentVersionCode, currentVersionName, remote)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: HttpException) {
            AppUpdateState.UnavailableOffline("HTTP ${e.code()}")
        } catch (e: SSLException) {
            AppUpdateState.UnavailableOffline("TLS: ${e.message ?: "certificate error"}")
        } catch (e: IOException) {
            AppUpdateState.UnavailableOffline(e.message ?: e::class.java.simpleName)
        } catch (e: Exception) {
            AppUpdateState.UnavailableOffline(e.message ?: e::class.java.simpleName)
        }
    }
}
