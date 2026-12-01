package com.meshlink.app.data.security

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AdminSessionStoreTest {

    @Test
    fun `encrypts, restores, expires, and clears admin session via TinkSecureStorage`() {
        val store = AdminSessionStore(ApplicationProvider.getApplicationContext())
        store.clear()

        store.saveSession(
            authHeader = "Bearer jwt.test.session",
            username = "ops_commander",
            role = "commander",
            nowMs = 1_000_000L
        )
        val restored = store.readSession(maxAgeMs = 60_000L, nowMs = 1_010_000L)
        assertNotNull(restored)
        assertEquals("Bearer jwt.test.session", restored!!.authHeader)
        assertEquals("ops_commander", restored.username)
        assertEquals("commander", restored.role)

        // Expired session must auto-clear
        assertNull(store.readSession(maxAgeMs = 5_000L, nowMs = 1_010_000L))
        assertNull(store.readSession(maxAgeMs = 60_000L, nowMs = 1_010_000L))
    }
}
