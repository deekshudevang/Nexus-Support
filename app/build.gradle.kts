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
        applicationId = "com.nexussupport.app"
        minSdk = 26
        targetSdk = 36
        versionCode = System.getenv("MESHLINK_VERSION_CODE")?.toIntOrNull()
            ?: (project.findProperty("meshlink.versionCode") as? String)?.toIntOrNull()
            ?: 2
        versionName = System.getenv("MESHLINK_VERSION_NAME")?.takeIf { it.isNotBlank() }
            ?: (project.findProperty("meshlink.versionName") as? String)?.takeIf { it.isNotBlank() }
            ?: "1.0.1"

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
            isPseudoLocalesEnabled = true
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
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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

    lint {
        lintConfig = file("lint.xml")
        abortOnError = true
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
    implementation(libs.androidx.profileinstaller)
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
            (
                it.name.contains("assembleRelease", ignoreCase = true) ||
                    it.name.contains("bundleRelease", ignoreCase = true)
                )
    }
    if (wantsRelease &&
        android.signingConfigs.getByName("release").storeFile == null &&
        !project.hasProperty("allowUnsignedRelease")
    ) {
        throw GradleException(
            "Release build aborted (fail-closed): set MESHLINK_KEYSTORE_PATH or -Pmeshlink.keystore.path " +
                "(pass -PallowUnsignedRelease to override)."
        )
    }
}

val verifyComposeStringsLint by tasks.registering {
    group = "verification"
    description = "Fails on hardcoded user-facing Compose UI string literals or missing locale keys."
    doLast {
        val uiRoot = file("src/main/java")
        val callPrefixes = listOf(
            """Text\s*\(\s*(?:text\s*=\s*)?""",
            """EmptyStateView\s*\([^)]*(?:title|message)\s*=""",
            """DiagnosticCard\s*\([^)]*title\s*=""",
            """SelectionPill\s*\([^)]*text\s*=""",
            """SelectionCard\s*\([^)]*text\s*=""",
            """NexusButton\s*\([^)]*text\s*=""",
            """TacticalButton\s*\([^)]*text\s*=""",
            """QuickActionChip\s*\([^)]*text\s*=""",
            """ProfileInputField\s*\([^)]*placeholder\s*=""",
            """SectionLabel\s*\(""",
            """MetricBadge\s*\([^)]*text\s*=""",
            """contentDescription\s*=\s*""",
            """onClick\s*\(\s*label\s*=\s*"""
        ).joinToString("|")
        val literalPattern = Regex("""(?:$callPrefixes)"([^"\n]*)"""")
        val interpolationCleanup = Regex("""\$\{?[\w.()]+\}?""")
        val hasLetters = Regex("""[A-Za-z]{2,}""")
        val violations = mutableListOf<String>()

        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { ktFile ->
                val text = ktFile.readText(Charsets.UTF_8)
                if (!text.contains("@Composable")) return@forEach
                literalPattern.findAll(text).forEach { match ->
                    val raw = match.groupValues[1]
                    val cleaned = interpolationCleanup.replace(raw, "")
                    if (hasLetters.containsMatchIn(cleaned)) {
                        val lineNum = text.substring(0, match.range.first).count { it == '\n' } + 1
                        violations += "${ktFile.relativeTo(projectDir)}:$lineNum -> ${match.value.replace('\n', ' ')}"
                    }
                }
            }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Hardcoded Compose UI strings detected (${violations.size}):\n" +
                    violations.joinToString("\n")
            )
        }

        val resDir = file("src/main/res")
        val stringNameRegex = Regex("""<string\s+name="([a-zA-Z0-9_]+)">""")
        val baseKeys = stringNameRegex.findAll(resDir.resolve("values/strings.xml").readText(Charsets.UTF_8))
            .map { it.groupValues[1] }
            .toSet()

        val requiredLocales = listOf("hi", "kn", "ta", "te", "bn", "mr")
        requiredLocales.forEach { loc ->
            val locFile = resDir.resolve("values-$loc/strings.xml")
            if (!locFile.exists()) {
                throw GradleException("Missing locale resource file: ${locFile.relativeTo(projectDir)}")
            }
            val locKeys = stringNameRegex.findAll(locFile.readText(Charsets.UTF_8))
                .map { it.groupValues[1] }
                .toSet()
            val missing = baseKeys - locKeys
            val extra = locKeys - baseKeys
            if (missing.isNotEmpty() || extra.isNotEmpty()) {
                throw GradleException(
                    "Locale values-$loc parity failed: missing=${missing.size} $missing, extra=${extra.size} $extra"
                )
            }
        }
    }
}

tasks.named("check") {
    dependsOn(verifyComposeStringsLint)
}

tasks.matching { it.name.startsWith("lint") }.configureEach {
    dependsOn(verifyComposeStringsLint)
}
