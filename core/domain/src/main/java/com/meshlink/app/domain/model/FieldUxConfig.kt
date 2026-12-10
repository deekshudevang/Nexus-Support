package com.meshlink.app.domain.model

/**
 * Hardware-button quick SOS trigger gesture available while the app or lock-screen
 * SOS surface is active. Power-button interception is restricted by Android OS policies.
 */
enum class HardwareSosGesture {
    DISABLED,
    TRIPLE_VOLUME_DOWN,
    VOLUME_CHORD;

    companion object {
        fun fromString(raw: String?): HardwareSosGesture =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: TRIPLE_VOLUME_DOWN
    }
}

/**
 * Field battery / power mode governing background mesh scanning and heavy AI/map jobs.
 */
enum class PowerOperationMode {
    BALANCED,
    BATTERY_SAVER,
    SOS_ONLY;

    companion object {
        fun fromString(raw: String?): PowerOperationMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: BALANCED
    }
}
