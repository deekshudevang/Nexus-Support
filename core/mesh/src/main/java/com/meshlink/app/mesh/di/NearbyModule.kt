package com.meshlink.app.mesh.di

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.crypto.storage.TinkSecureStorage
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.repository.NearbyRepositoryImpl
import com.meshlink.app.mesh.transport.GoogleNearbyClient
import com.meshlink.app.mesh.transport.NearbyClient
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NearbyProvideModule {

    @Provides
    @Singleton
    fun provideConnectionsClient(@ApplicationContext context: Context): ConnectionsClient =
        Nearby.getConnectionsClient(context)

    @Provides
    @Singleton
    fun provideNearbyClient(connectionsClient: ConnectionsClient): NearbyClient =
        GoogleNearbyClient(connectionsClient)

    @Provides
    @Named("autoConnectOnDiscovery")
    fun provideAutoConnectOnDiscovery(): Boolean = false

    @Provides
    @Named("autoAcceptConnections")
    fun provideAutoAcceptConnections(): Boolean = false

    /**
     * Phase 3: device identity is now derived from the EC P-256 public key.
     * deviceId = SHA-256(publicKey).take(16 hex chars)
     * This replaces the previous ANDROID_ID approach — identities are now
     * cryptographically bound to the key pair stored in EncryptedSharedPreferences.
     */
    @Provides
    @Singleton
    @Named("localDeviceId")
    fun provideLocalDeviceId(keyManager: KeyProvider): String = keyManager.deviceId

    @Provides
    @Singleton
    fun provideAdaptiveScanController(): AdaptiveScanController = AdaptiveScanController()

    @Provides
    @Singleton
    fun provideMeshtasticTransport(@ApplicationContext context: Context): com.meshlink.app.mesh.transport.MeshtasticTransport =
        com.meshlink.app.mesh.transport.MeshtasticBleTransport(context)

    @Provides
    @Singleton
    fun provideSosBeaconAdvertiser(@ApplicationContext context: Context): com.meshlink.app.mesh.transport.SosBeaconAdvertiser =
        com.meshlink.app.mesh.transport.SosBeaconAdvertiser(context)

    @Provides
    @Singleton
    fun provideSosNonceGenerator(@ApplicationContext context: Context): com.meshlink.app.mesh.transport.SosNonceGenerator =
        com.meshlink.app.mesh.transport.SosNonceGenerator(context)

    @Provides
    @Singleton
    fun provideSosBeaconKeyStore(@ApplicationContext context: Context): com.meshlink.app.mesh.transport.SosBeaconKeyStore =
        com.meshlink.app.mesh.transport.SosBeaconKeyStore(
            TinkSecureStorage(context, "meshlink_beacon_keys", "meshlink_beacon_master_key")
        )

    @Provides
    @Singleton
    fun provideSosBeaconAuthenticator(
        keyStore: com.meshlink.app.mesh.transport.SosBeaconKeyStore
    ): com.meshlink.app.mesh.transport.SosBeaconAuthenticator =
        com.meshlink.app.mesh.transport.SosBeaconAuthenticator(keyStore)

    @Provides
    @Singleton
    fun provideSeenMessageCache(@ApplicationContext context: Context): com.meshlink.app.mesh.routing.SeenMessageCache =
        com.meshlink.app.mesh.routing.SeenMessageCache(
            clock = { System.currentTimeMillis() },
            snapshotFile = java.io.File(context.filesDir, "seen_mesh_lru.cache")
        )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NearbyBindModule {

    @Binds
    @Singleton
    abstract fun bindNearbyRepository(impl: NearbyRepositoryImpl): NearbyRepository
}
