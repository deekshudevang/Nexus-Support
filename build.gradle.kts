plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.protobuf) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kover)
}

subprojects {
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    if (path != ":benchmark") {
        apply(plugin = "org.jlleitschuh.gradle.ktlint")
        apply(plugin = "io.gitlab.arturbosch.detekt")
        apply(plugin = "org.jetbrains.kotlinx.kover")

        configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
            android.set(true)
            ignoreFailures.set(false)
            filter {
                exclude("**/generated/**")
                exclude { element -> element.file.path.contains("${java.io.File.separator}build${java.io.File.separator}") }
            }
        }

        configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
            buildUponDefaultConfig = true
            config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            val baselineFile = project.file("detekt-baseline.xml")
            if (baselineFile.exists()) {
                baseline = baselineFile
            }
            parallel = true
        }

        tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
            jvmTarget = "17"
            exclude("**/build/**", "**/generated/**")
        }

        tasks.withType<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>().configureEach {
            jvmTarget = "17"
            baseline.set(project.file("detekt-baseline.xml"))
            exclude("**/build/**", "**/generated/**")
        }

        val coverageFloors = mapOf(
            ":app" to 47,
            ":core:domain" to 60,
            ":core:crypto" to 72,
            ":core:data" to 21,
            ":core:mesh" to 51,
        )
        val floor = coverageFloors[path]
        if (floor != null) {
            configure<kotlinx.kover.gradle.plugin.dsl.KoverProjectExtension> {
                reports {
                    filters {
                        excludes {
                            classes(
                                "*.BuildConfig",
                                "*_*Factory*",
                                "*_MembersInjector*",
                                "Hilt_*",
                                "*_HiltModules*",
                                "*_Impl*",
                                "*ComposableSingletons*",
                                "dagger.hilt.*",
                                "hilt_aggregated_deps.*",
                                "com.meshlink.app.mesh.proto.*",
                            )
                        }
                    }
                    verify {
                        rule {
                            minBound(floor)
                        }
                    }
                }
            }
        }
    }
}

dependencies {
    kover(project(":app"))
    kover(project(":core:domain"))
    kover(project(":core:crypto"))
    kover(project(":core:data"))
    kover(project(":core:mesh"))
}

kover {
    reports {
        filters {
            excludes {
                classes(
                    "*.BuildConfig",
                    "*_*Factory*",
                    "*_MembersInjector*",
                    "Hilt_*",
                    "*_HiltModules*",
                    "*_Impl*",
                    "*ComposableSingletons*",
                    "dagger.hilt.*",
                    "hilt_aggregated_deps.*",
                    "com.meshlink.app.mesh.proto.*",
                )
            }
        }
    }
}
