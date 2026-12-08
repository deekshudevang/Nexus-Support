package com.meshlink.app.data.remote

import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.BuildConfig
import com.meshlink.app.domain.repository.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.CertificatePinner
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okio.Buffer
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    internal const val PLACEHOLDER_HOST = "meshlink.local"
    private const val PLACEHOLDER_BASE_URL = "https://$PLACEHOLDER_HOST/"

    private fun isPlaceholderPin(pin: String): Boolean {
        val body = pin.removePrefix("sha256/").trim().trimEnd('=')
        return body.isEmpty() || body.toSet().size <= 1
    }

    @androidx.annotation.VisibleForTesting
    fun buildCertificatePinner(
        host: String,
        primaryPin: String,
        backupPin: String,
        enforcePinning: Boolean
    ): CertificatePinner? {
        if (!enforcePinning) return null
        val cleanHost = host.trim()
        val cleanPrimary = primaryPin.trim()
        val cleanBackup = backupPin.trim()
        require(cleanHost.isNotEmpty()) { "TLS pinning host must be configured in non-debug builds" }
        require(cleanPrimary.startsWith("sha256/") && cleanPrimary.length > 16 && !isPlaceholderPin(cleanPrimary)) {
            "Primary TLS SPKI pin must be a real non-placeholder sha256/... pin"
        }
        require(cleanBackup.startsWith("sha256/") && cleanBackup.length > 16 && cleanBackup != cleanPrimary && !isPlaceholderPin(cleanBackup)) {
            "Backup TLS SPKI pin must be a real distinct non-placeholder sha256/... pin"
        }
        return CertificatePinner.Builder()
            .add(cleanHost, cleanPrimary, cleanBackup)
            .build()
    }

    private fun defaultCertificatePinner(): CertificatePinner? =
        buildCertificatePinner(
            host = BuildConfig.TLS_PIN_HOST,
            primaryPin = BuildConfig.TLS_PIN_PRIMARY,
            backupPin = BuildConfig.TLS_PIN_BACKUP,
            enforcePinning = BuildConfig.ENABLE_TLS_PINNING
        )

    fun provideOkHttpClient(settingsRepository: SettingsRepository): OkHttpClient =
        buildOkHttpClient(
            settingsRepository = settingsRepository,
            keyProvider = null,
            certificatePinner = defaultCertificatePinner()
        )

    @Provides
    @Singleton
    fun provideOkHttpClient(
        settingsRepository: SettingsRepository,
        keyProvider: KeyProvider
    ): OkHttpClient = buildOkHttpClient(
        settingsRepository = settingsRepository,
        keyProvider = keyProvider,
        certificatePinner = defaultCertificatePinner()
    )

    @androidx.annotation.VisibleForTesting(otherwise = androidx.annotation.VisibleForTesting.NONE)
    fun createOkHttpClient(
        settingsRepository: SettingsRepository,
        keyProvider: KeyProvider? = null,
        certificatePinner: CertificatePinner? = defaultCertificatePinner()
    ): OkHttpClient = buildOkHttpClient(
        settingsRepository = settingsRepository,
        keyProvider = keyProvider,
        certificatePinner = certificatePinner
    )

    private fun buildOkHttpClient(
        settingsRepository: SettingsRepository,
        keyProvider: KeyProvider?,
        certificatePinner: CertificatePinner?
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
        if (certificatePinner != null) {
            builder.certificatePinner(certificatePinner)
        }
        return builder
            .addInterceptor { chain ->
                val original = chain.request()
                val targetBaseStr = settingsRepository.getEffectiveBackendBaseUrl()
                    .ifBlank { BuildConfig.BACKEND_BASE_URL }
                @Suppress("DEPRECATION")
                val targetBase = HttpUrl.parse(targetBaseStr)

                val requestBuilder = original.newBuilder()
                @Suppress("DEPRECATION")
                val origUrl = original.url()
                var resolvedUrl = origUrl

                @Suppress("DEPRECATION")
                val isPlaceholderHost = origUrl.host() == PLACEHOLDER_HOST
                @Suppress("DEPRECATION")
                if (targetBase != null && isPlaceholderHost) {
                    val basePathSegments = targetBase.encodedPathSegments().filter { it.isNotEmpty() }
                    val reqPathSegments = origUrl.encodedPathSegments().filter { it.isNotEmpty() }
                    val mergedPath = "/" + (basePathSegments + reqPathSegments).joinToString("/")

                    resolvedUrl = origUrl.newBuilder()
                        .scheme(targetBase.scheme())
                        .host(targetBase.host())
                        .port(targetBase.port())
                        .encodedPath(mergedPath)
                        .build()
                    requestBuilder.url(resolvedUrl)
                }

                @Suppress("DEPRECATION")
                val isBackendRequest = targetBase != null && (
                    isPlaceholderHost ||
                        (
                            resolvedUrl.scheme() == targetBase.scheme() &&
                                resolvedUrl.host() == targetBase.host() &&
                                resolvedUrl.port() == targetBase.port()
                            )
                    )

                if (isBackendRequest) {
                    // Attach per-device ECDSA request signature (with timestamp + nonce anti-replay) when KeyProvider is available
                    if (keyProvider != null && original.header("X-Device-Signature") == null) {
                        val bodyBytes = original.body()?.let { body ->
                            val buffer = Buffer()
                            body.writeTo(buffer)
                            buffer.readByteArray()
                        } ?: ByteArray(0)
                        val bodyHashHex = MessageDigest.getInstance("SHA-256")
                            .digest(bodyBytes)
                            .joinToString("") { "%02x".format(it) }
                        val ts = (System.currentTimeMillis() / 1000L).toString()
                        val nonce = UUID.randomUUID().toString()
                        @Suppress("DEPRECATION")
                        val path = resolvedUrl.encodedPath()
                        val canonical = "${original.method().uppercase()}:$path:$ts:$nonce:$bodyHashHex"
                        val sig = keyProvider.sign(canonical.toByteArray(Charsets.UTF_8))

                        if (original.header("X-Device-Id") == null) {
                            requestBuilder.header("X-Device-Id", keyProvider.deviceId)
                        }
                        requestBuilder.header("X-Device-Timestamp", ts)
                        requestBuilder.header("X-Device-Nonce", nonce)
                        requestBuilder.header("X-Device-Signature", sig)
                    }

                    val effectiveKey = settingsRepository.getEffectiveGatewayKey()
                        .ifBlank { BuildConfig.GATEWAY_KEY }
                        .trim()
                    if (effectiveKey.isNotEmpty()) {
                        if (original.header("X-Gateway-Key") == null) {
                            requestBuilder.header("X-Gateway-Key", effectiveKey)
                        }
                        if (original.header("Authorization") == null) {
                            requestBuilder.header("Authorization", "Bearer $effectiveKey")
                        }
                    }
                    if (original.header("Accept") == null) {
                        requestBuilder.header("Accept", "application/json")
                    }
                }

                chain.proceed(requestBuilder.build())
            }
            .build()
    }

    @Provides
    @Singleton
    fun provideMeshBackendService(okHttpClient: OkHttpClient): MeshBackendService {
        return Retrofit.Builder()
            .baseUrl(PLACEHOLDER_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)
    }
}
