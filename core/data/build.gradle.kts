import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.hilt)
}

val localProps = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProps.load(it) }
}
val gatewayDevKey: String = System.getenv("MESHLINK_GATEWAY_KEY")
    ?: (project.findProperty("MESHLINK_GATEWAY_KEY") as? String)
    ?: localProps.getProperty("meshlink.gateway.key", "meshlink_gw_dev_secret")
val backendDevUrl: String = System.getenv("MESHLINK_BACKEND_URL")
    ?: (project.findProperty("MESHLINK_BACKEND_URL") as? String)
    ?: localProps.getProperty("meshlink.backend.url", "http://10.0.2.2:8000/")
val backendStagingUrl: String = System.getenv("MESHLINK_STAGING_URL")
    ?: (project.findProperty("MESHLINK_STAGING_URL") as? String)
    ?: localProps.getProperty("meshlink.staging.url", "https://staging.meshlink.app/")
val backendProdUrl: String = System.getenv("MESHLINK_PROD_URL")
    ?: (project.findProperty("MESHLINK_PROD_URL") as? String)
    ?: localProps.getProperty("meshlink.prod.url", "https://unconfigured.meshlink.invalid/")
val tlsPinHost: String = System.getenv("MESHLINK_TLS_HOST")
    ?: (project.findProperty("MESHLINK_TLS_HOST") as? String)
    ?: localProps.getProperty("meshlink.tls.host")
    ?: URI.create(backendProdUrl).host
    ?: "unconfigured.meshlink.invalid"
val tlsPinPrimary: String = System.getenv("MESHLINK_TLS_PIN_PRIMARY")
    ?: (project.findProperty("MESHLINK_TLS_PIN_PRIMARY") as? String)
    ?: localProps.getProperty("meshlink.tls.pin.primary", "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
val tlsPinBackup: String = System.getenv("MESHLINK_TLS_PIN_BACKUP")
    ?: (project.findProperty("MESHLINK_TLS_PIN_BACKUP") as? String)
    ?: localProps.getProperty("meshlink.tls.pin.backup", "sha256/BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=")

fun isPlaceholderTlsPin(pin: String): Boolean {
    val body = pin.removePrefix("sha256/").trim().trimEnd('=')
    return body.isEmpty() || body.toSet().size <= 1
}

android {
    namespace = "com.meshlink.app.data"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Production builds authenticate via per-device ECDSA keys (never compile static shared secrets)
            buildConfigField("String", "GATEWAY_KEY", "\"\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"$backendProdUrl\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_HTTP", "false")
            buildConfigField("boolean", "ENABLE_TLS_PINNING", "true")
            buildConfigField("String", "TLS_PIN_HOST", "\"$tlsPinHost\"")
            buildConfigField("String", "TLS_PIN_PRIMARY", "\"$tlsPinPrimary\"")
            buildConfigField("String", "TLS_PIN_BACKUP", "\"$tlsPinBackup\"")
        }
        create("staging") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug", "release")
            buildConfigField("String", "GATEWAY_KEY", "\"\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"$backendStagingUrl\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_HTTP", "false")
            buildConfigField("boolean", "ENABLE_TLS_PINNING", "true")
            buildConfigField("String", "TLS_PIN_HOST", "\"${URI.create(backendStagingUrl).host ?: tlsPinHost}\"")
            buildConfigField("String", "TLS_PIN_PRIMARY", "\"$tlsPinPrimary\"")
            buildConfigField("String", "TLS_PIN_BACKUP", "\"$tlsPinBackup\"")
        }
        debug {
            buildConfigField("String", "GATEWAY_KEY", "\"$gatewayDevKey\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"$backendDevUrl\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_HTTP", "true")
            buildConfigField("boolean", "ENABLE_TLS_PINNING", "false")
            buildConfigField("String", "TLS_PIN_HOST", "\"\"")
            buildConfigField("String", "TLS_PIN_PRIMARY", "\"\"")
            buildConfigField("String", "TLS_PIN_BACKUP", "\"\"")
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("test").assets.srcDirs("$projectDir/schemas")
    }

    buildFeatures {
        buildConfig = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:crypto"))

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)

    api(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.sqlcipher.android)
    implementation(libs.tink.android)
    api(libs.androidx.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.room.testing)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

gradle.taskGraph.whenReady {
    val wantsReleaseArtifact = allTasks.any { task ->
        task.project.path == ":app" &&
            (
                task.name.equals("assembleRelease", ignoreCase = true) ||
                    task.name.equals("bundleRelease", ignoreCase = true)
                )
    }
    val allowPlaceholder = project.hasProperty("allowUnsignedRelease") ||
        project.hasProperty("allowPlaceholderTlsPins")
    if (wantsReleaseArtifact && !allowPlaceholder) {
        if (backendProdUrl.contains("unconfigured.meshlink.invalid", ignoreCase = true)) {
            throw GradleException(
                "Release build aborted (fail-closed): set MESHLINK_PROD_URL (or meshlink.prod.url) to a real HTTPS backend URL " +
                    "(pass -PallowPlaceholderTlsPins or -PallowUnsignedRelease only for local dry runs)."
            )
        }
        val cleanHost = tlsPinHost.trim()
        val cleanPrimary = tlsPinPrimary.trim()
        val cleanBackup = tlsPinBackup.trim()
        val validPins = cleanHost.isNotEmpty() &&
            !cleanHost.contains("unconfigured.meshlink.invalid", ignoreCase = true) &&
            cleanPrimary.startsWith("sha256/") &&
            cleanPrimary.length > 16 &&
            !isPlaceholderTlsPin(cleanPrimary) &&
            cleanBackup.startsWith("sha256/") &&
            cleanBackup.length > 16 &&
            !isPlaceholderTlsPin(cleanBackup) &&
            cleanBackup != cleanPrimary
        if (!validPins) {
            throw GradleException(
                "Release build aborted (fail-closed): configure non-placeholder MESHLINK_TLS_HOST, MESHLINK_TLS_PIN_PRIMARY, " +
                    "and distinct MESHLINK_TLS_PIN_BACKUP SPKI hashes before assembling a release APK/AAB."
            )
        }
    }
}
