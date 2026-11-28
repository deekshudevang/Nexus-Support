package com.meshlink.app.mesh.util

import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.meshlink.app.domain.model.MeshErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyErrorMapperTest {

    @Test
    fun `maps Nearby status codes to user-friendly MeshErrorCodes`() {
        assertEquals(
            MeshErrorCode.BLUETOOTH_OFF,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR).first
        )
        assertEquals(
            MeshErrorCode.LOCATION_OFF,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.MISSING_SETTING_LOCATION_MUST_BE_ON).first
        )
        assertEquals(
            MeshErrorCode.CONNECTION_REJECTED,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED).first
        )
        assertEquals(
            MeshErrorCode.CONNECTION_TIMEOUT,
            NearbyErrorMapper.mapStatusCode(CommonStatusCodes.TIMEOUT).first
        )
        assertEquals(
            MeshErrorCode.CONNECTION_LOST,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.STATUS_NOT_CONNECTED_TO_ENDPOINT).first
        )
        assertEquals(
            MeshErrorCode.TRANSMISSION_FAILED,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.STATUS_ENDPOINT_IO_ERROR).first
        )
        assertEquals(
            MeshErrorCode.DEVICE_NOT_DISCOVERED,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.STATUS_ENDPOINT_UNKNOWN).first
        )
        assertEquals(
            MeshErrorCode.PERMISSIONS_MISSING,
            NearbyErrorMapper.mapStatusCode(ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_SCAN).first
        )
        assertEquals(
            MeshErrorCode.PLAY_SERVICES_UNAVAILABLE,
            NearbyErrorMapper.mapStatusCode(CommonStatusCodes.API_NOT_CONNECTED).first
        )
    }

    @Test
    fun `maps SecurityException to PERMISSIONS_MISSING`() {
        val (code, msg) = NearbyErrorMapper.mapException(SecurityException("missing bt"))
        assertEquals(MeshErrorCode.PERMISSIONS_MISSING, code)
        assertTrue(msg.contains("Permission denied"))
    }
}
