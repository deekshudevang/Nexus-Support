plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.meshlink.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.meshlink.app"
        minSdk = 26
        targetSdk = 36
        versionCode = System.getenv("MESHLINK_VERSION_CODE")?.toIntOrNull()
            ?: (project.findProperty("meshlink.versionCode") as? String)?.toIntOrNull()
            ?: 2
        versionName = "1.0.1"

        testInstrumentationRunner = "com.meshlink.app.HiltTestRunner"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("MESHLINK_KEYSTORE_PATH")
                ?: System.getenv("MESHLINK_KEYSTORE_FILE")
                ?: (project.findProperty("meshlink.keystore.path") as? String)
            val storePass = System.getenv("MESHLINK_KEYSTORE_PASSWORD")
                ?: (project.findProperty("meshlink.keystore.password") as? String)
            val alias = System.getenv("MESHLINK_KEY_ALIAS")
                ?: (project.findProperty("meshlink.key.alias") as? String)
            val keyPass = System.getenv("MESHLINK_KEY_PASSWORD")
                ?: (project.findProperty("meshlink.key.password") as? String)

            if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        create("staging") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".staging"
            versionNameSuffix = "-staging"
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            matchingFallbacks += listOf("release", "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md"
            )
        }
    }
}

hilt {
    enableAggregatingTask = false
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:mesh"))
    implementation(project(":core:crypto"))

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    // Navigation
    implementation(libs.compose.navigation)
    implementation(libs.kotlinx.serialization.json)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // WorkManager + Hilt-Work integration
    implementation(libs.work.runtime.ktx)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)

    // Lifecycle
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.timber)
    implementation(libs.play.services.location)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.osmdroid.android)
    implementation(libs.retrofit)
    implementation(libs.osmdroid.mapsforge)
    implementation(libs.mapsforge.map.android)
    implementation(libs.mapsforge.map.reader)
    implementation(libs.mapsforge.themes)
    implementation(libs.osmbonuspack)
    implementation(libs.mlkit.image.labeling)
    implementation(libs.mediapipe.tasks.genai)

    // Testing — unit tests
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.org.json)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.retrofit)
    testImplementation(libs.retrofit.converter.gson)
    testImplementation(libs.navigation.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    // Testing — instrumented / Compose UI tests
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.mockk.android)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
    debugImplementation(libs.compose.ui.test.manifest)
}

gradle.taskGraph.whenReady {
    val wantsRelease = allTasks.any {
        it.project == project &&
            (it.name.contains("assembleRelease", ignoreCase = true) ||
                it.name.contains("bundleRelease", ignoreCase = true))
    }
    if (wantsRelease &&
        android.signingConfigs.getByName("release").storeFile == null &&
        !project.hasProperty("allowUnsignedRelease")
    ) {
        throw GradleException(
            "Release build aborted (fail-closed): set MESHLINK_KEYSTORE_PATH or -Pmeshlink.keystore.path (pass -PallowUnsignedRelease to override)."
        )
    }
}
