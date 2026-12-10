package com.meshlink.app.ui.sos

import android.view.KeyEvent
import com.meshlink.app.domain.model.HardwareSosGesture

/**
 * Pure, deterministic state machine detecting configurable hardware-button SOS gestures
 * while guarding against repeated key-held events and rapid duplicate fires.
 *
 * Only intercepts hardware keys while [MainActivity] or [LockScreenSosActivity] is foreground;
 * background OS power/volume key interception is intentionally not used.
 */
class HardwareSosGestureDetector(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val triplePressWindowMs: Long = 1_500L,
    private val chordWindowMs: Long = 600L,
    private val triggerCooldownMs: Long = 2_000L
) {
    private val downTimestamps = ArrayDeque<Long>()
    private var lastVolUpDownAtMs: Long = -1L
    private var lastVolDownDownAtMs: Long = -1L
    private var lastTriggeredAtMs: Long = Long.MIN_VALUE

    /**
     * Feeds a key event edge for the currently selected [gesture].
     * @return `true` if a complete gesture fired on this event.
     */
    fun onKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        gesture: HardwareSosGesture
    ): Boolean {
        if (gesture == HardwareSosGesture.DISABLED) return false
        if (action != KeyEvent.ACTION_DOWN || repeatCount > 0) return false
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP) {
            return false
        }

        val now = clockMs()
        if (lastTriggeredAtMs != Long.MIN_VALUE && now - lastTriggeredAtMs < triggerCooldownMs) {
            return false
        }

        return when (gesture) {
            HardwareSosGesture.DISABLED -> false
            HardwareSosGesture.TRIPLE_VOLUME_DOWN -> {
                if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
                    downTimestamps.clear()
                    return false
                }
                downTimestamps.addLast(now)
                while (downTimestamps.isNotEmpty() && now - downTimestamps.first() > triplePressWindowMs) {
                    downTimestamps.removeFirst()
                }
                if (downTimestamps.size >= 3) {
                    reset()
                    lastTriggeredAtMs = now
                    true
                } else {
                    false
                }
            }
            HardwareSosGesture.VOLUME_CHORD -> {
                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    lastVolUpDownAtMs = now
                } else {
                    lastVolDownDownAtMs = now
                }
                val upRecent = lastVolUpDownAtMs >= 0L && now - lastVolUpDownAtMs <= chordWindowMs
                val downRecent = lastVolDownDownAtMs >= 0L && now - lastVolDownDownAtMs <= chordWindowMs
                if (upRecent && downRecent) {
                    reset()
                    lastTriggeredAtMs = now
                    true
                } else {
                    false
                }
            }
        }
    }

    fun reset() {
        downTimestamps.clear()
        lastVolUpDownAtMs = -1L
        lastVolDownDownAtMs = -1L
    }
}
