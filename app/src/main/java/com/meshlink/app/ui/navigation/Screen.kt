package com.meshlink.app.ui.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe navigation routes for MeshLink Navigation Compose (2.8+).
 * Each route is represented by a @Serializable object or data class.
 */
@Serializable
sealed interface Screen {
    val route: String

    /** Bottom-tab: Conversation list */
    @Serializable
    data object Home : Screen {
        override val route: String get() = "home"
    }

    /** Bottom-tab: Emergency device discovery */
    @Serializable
    data object Discovery : Screen {
        override val route: String get() = "discovery"
    }

    /** Bottom-tab: SOS / emergency broadcast */
    @Serializable
    data object Sos : Screen {
        override val route: String get() = "sos"
    }

    /** Bottom-tab: Live Mesh Map */
    @Serializable
    data object Map : Screen {
        override val route: String get() = "map"
    }

    /** Full-screen: Medical profile */
    @Serializable
    data object MedicalProfile : Screen {
        override val route: String get() = "medical_profile"
    }

    /** Full-screen: App and mesh settings */
    @Serializable
    data object Settings : Screen {
        override val route: String get() = "settings"
    }

    /** Full-screen: Broadcast message to all peers */
    @Serializable
    data object Broadcast : Screen {
        override val route: String get() = "broadcast"
    }

    /** Full-screen: Diagnostics */
    @Serializable
    data object Diagnostics : Screen {
        override val route: String get() = "diagnostics"
    }

    /** Full-screen: Debug Dashboard for QA testers */
    @Serializable
    data object DebugDashboard : Screen {
        override val route: String get() = "debug_dashboard"
    }

    /** Full-screen: Map Download UI */
    @Serializable
    data object MapDownload : Screen {
        override val route: String get() = "map_download"
    }

    /** Full-screen: Emergency Guide Knowledge Base */
    @Serializable
    data object EmergencyGuide : Screen {
        override val route: String get() = "emergency_guide"
    }

    /** Full-screen: Mesh Node Dashboard */
    @Serializable
    data object NodeDashboard : Screen {
        override val route: String get() = "node_dashboard"
    }

    /** Full-screen: AI Assistant (Voice + RAG) */
    @Serializable
    data object AiAssistant : Screen {
        override val route: String get() = "ai_assistant"
    }

    /** Full-screen: Tactical assignments / field dispatch */
    @Serializable
    data object Assignments : Screen {
        override val route: String get() = "assignments"
    }

    /** Full-screen: Mobile Admin & Command Dashboard */
    @Serializable
    data object AdminDashboard : Screen {
        override val route: String get() = "admin_dashboard"
    }

    /** Full-screen: Individual chat with type-safe parameters */
    @Serializable
    data class Chat(
        val deviceId: String,
        val deviceName: String
    ) : Screen {
        override val route: String get() = "chat/$deviceId/$deviceName"

        companion object {
            const val ROUTE_PATTERN = "chat/{deviceId}/{deviceName}"
            fun createRoute(deviceId: String, deviceName: String): Chat = Chat(deviceId = deviceId, deviceName = deviceName)
        }
    }
}
