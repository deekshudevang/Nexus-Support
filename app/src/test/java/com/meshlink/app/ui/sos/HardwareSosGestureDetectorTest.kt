package com.meshlink.app.ui.sos

import android.view.KeyEvent
import com.meshlink.app.domain.model.HardwareSosGesture
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareSosGestureDetectorTest {

    @Test
    fun `DISABLED gesture ignores all hardware key events`() {
        var now = 1_000L
        val detector = HardwareSosGestureDetector(clockMs = { now })

        repeat(5) {
            assertFalse(
                detector.onKeyEvent(
                    KeyEvent.KEYCODE_VOLUME_DOWN,
                    KeyEvent.ACTION_DOWN,
                    0,
                    HardwareSosGesture.DISABLED
                )
            )
            now += 100L
        }
    }

    @Test
    fun `TRIPLE_VOLUME_DOWN fires on 3rd non-repeat press inside window and enforces cooldown`() {
        var now = 10_000L
        val detector = HardwareSosGestureDetector(clockMs = { now })

        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        // Repeated hold event (repeatCount > 0) and ACTION_UP must not advance streak
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 1, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))

        now += 300L
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))

        now += 300L
        assertTrue(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))

        // Immediate follow-up presses within 2000ms cooldown must be ignored
        now += 400L
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        now += 200L
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        now += 200L
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
    }

    @Test
    fun `TRIPLE_VOLUME_DOWN drops expired presses outside time window`() {
        var now = 5_000L
        val detector = HardwareSosGestureDetector(clockMs = { now }, triplePressWindowMs = 1_500L)

        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        now += 1_600L // First press expired
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        now += 200L
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
        now += 200L
        assertTrue(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.TRIPLE_VOLUME_DOWN))
    }

    @Test
    fun `VOLUME_CHORD requires both volume keys inside chord window`() {
        var now = 20_000L
        val detector = HardwareSosGestureDetector(clockMs = { now }, chordWindowMs = 600L)

        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.VOLUME_CHORD))
        now += 800L // Expired
        assertFalse(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.VOLUME_CHORD))

        // Now press both within 250ms
        now += 250L
        assertTrue(detector.onKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, HardwareSosGesture.VOLUME_CHORD))
    }
}
