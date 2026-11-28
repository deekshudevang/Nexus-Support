package com.meshlink.app.domain.model

enum class ThemeMode {
    DARK,
    LIGHT,
    SUNLIGHT;

    companion object {
        fun fromString(raw: String?): ThemeMode = when (raw?.uppercase()?.trim()) {
            "LIGHT" -> LIGHT
            "SUNLIGHT" -> SUNLIGHT
            else -> DARK
        }
    }
}
