package com.meshlink.app.update

import com.meshlink.app.data.remote.AppVersionDto
import com.meshlink.app.data.remote.MeshBackendService
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class AppUpdateCheckerTest {

    @Test
    fun `evaluate returns UpToDate when installed meets latest`() {
        val dto = AppVersionDto(
            latestVersionCode = 2,
            latestVersionName = "1.0.1",
            minSupportedVersionCode = 2,
            updateUrl = "https://play.google.com/store/apps/details?id=com.nexussupport.app"
        )
        val result = AppUpdateChecker.evaluate(currentVersionCode = 2, currentVersionName = "1.0.1", remote = dto)
        assertEquals(AppUpdateState.UpToDate("1.0.1", 2), result)
    }

    @Test
    fun `evaluate returns UpdateAvailable and rejects non-https URL`() {
        val dto = AppVersionDto(
            latestVersionCode = 5,
            latestVersionName = "1.1.0",
            minSupportedVersionCode = 2,
            updateUrl = "http://insecure.example.com/app.apk",
            releaseNotes = "Better battery scheduling"
        )
        val result = AppUpdateChecker.evaluate(currentVersionCode = 3, currentVersionName = "1.0.2", remote = dto)
        assertTrue(result is AppUpdateState.UpdateAvailable)
        val avail = result as AppUpdateState.UpdateAvailable
        assertEquals("1.1.0", avail.latestVersionName)
        assertEquals(5, avail.latestVersionCode)
        assertNull("Non-HTTPS update URL must be stripped", avail.updateUrl)
    }

    @Test
    fun `evaluate returns UpdateRequired when below minimum supported version`() {
        val dto = AppVersionDto(
            latestVersionCode = 8,
            latestVersionName = "1.2.0",
            minSupportedVersionCode = 5,
            updateUrl = "https://releases.nexussupport.app/v1.2.0"
        )
        val result = AppUpdateChecker.evaluate(currentVersionCode = 4, currentVersionName = "1.0.3", remote = dto)
        assertTrue(result is AppUpdateState.UpdateRequired)
        val req = result as AppUpdateState.UpdateRequired
        assertEquals(5, req.minSupportedVersionCode)
        assertEquals("https://releases.nexussupport.app/v1.2.0", req.updateUrl)
    }

    @Test
    fun `check maps IOException SSLException and HttpException to UnavailableOffline`() = runTest {
        val svcIo = mockk<MeshBackendService>()
        coEvery { svcIo.getAppVersion() } throws IOException("No route to host")
        val ioRes = AppUpdateChecker.check(svcIo, 2, "1.0.1")
        assertTrue(ioRes is AppUpdateState.UnavailableOffline)

        val svcTls = mockk<MeshBackendService>()
        coEvery { svcTls.getAppVersion() } throws SSLHandshakeException("Pin mismatch")
        val tlsRes = AppUpdateChecker.check(svcTls, 2, "1.0.1")
        assertTrue(tlsRes is AppUpdateState.UnavailableOffline)
        assertTrue((tlsRes as AppUpdateState.UnavailableOffline).reason.contains("TLS"))

        val svcHttp = mockk<MeshBackendService>()
        val resp = Response.error<AppVersionDto>(503, "down".toResponseBody("text/plain".toMediaType()))
        coEvery { svcHttp.getAppVersion() } throws HttpException(resp)
        val httpRes = AppUpdateChecker.check(svcHttp, 2, "1.0.1")
        assertTrue(httpRes is AppUpdateState.UnavailableOffline)
        assertTrue((httpRes as AppUpdateState.UnavailableOffline).reason.contains("503"))
    }

    @Test(expected = CancellationException::class)
    fun `check rethrows CancellationException cleanly`() = runTest {
        val svc = mockk<MeshBackendService>()
        coEvery { svc.getAppVersion() } throws CancellationException("cancelled")
        AppUpdateChecker.check(svc, 2, "1.0.1")
    }
}
