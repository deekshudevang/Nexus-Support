package com.meshlink.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatViewModelDeepLinkTest {

    @Test
    fun `sanitizeDeepLinkArg strips control and bidi chars and enforces length`() {
        val dirty = " \u202Epeer-123\r\n\u0000 "
        assertEquals("peer-123", ChatViewModel.sanitizeDeepLinkArg(dirty))

        val oversized = "x".repeat(250)
        assertEquals(128, ChatViewModel.sanitizeDeepLinkArg(oversized, maxLen = 128).length)

        assertEquals("unknown-peer", ChatViewModel.sanitizeDeepLinkArg("   \n\t ", fallback = "unknown-peer"))
        assertEquals("unknown-peer", ChatViewModel.sanitizeDeepLinkArg(null, fallback = "unknown-peer"))
    }
}
