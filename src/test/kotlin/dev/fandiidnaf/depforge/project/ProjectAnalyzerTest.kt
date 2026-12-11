package dev.fandiidnaf.depforge.project

import dev.fandiidnaf.depforge.model.BuildScriptDsl
import dev.fandiidnaf.depforge.model.ModuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectAnalyzerTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `analyzes kmp and android multi-module project with constraints and custom repos`() {
        val root = tempFolder.newFolder("sample-kmp")
        File(root, "gradle/wrapper").mkdirs()
        File(root, "gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.3-bin.zip\n"
        )
        File(root, "gradle/libs.versions.toml").writeText(
            """
            [versions]
            agp = "8.8.0"
            kotlin = "2.1.20"
            sqldelight = "2.0.2"

            [libraries]
            sqldelight-runtime = { group = "app.cash.sqldelight", name = "runtime", version.ref = "sqldelight" }

            [plugins]
            android-application = { id = "com.android.application", version.ref = "agp" }
            kotlin-multiplatform = { id = "org.jetbrains.kotlin.multiplatform", version.ref = "kotlin" }
            """.trimIndent()
        )
        File(root, "settings.gradle.kts").writeText(
            """
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                    maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
                }
            }
            include(":androidApp", ":shared")
            """.trimIndent()
        )
        File(root, "build.gradle.kts").writeText(
            """
            plugins {
                alias(libs.plugins.android.application) apply false
                alias(libs.plugins.kotlin.multiplatform) apply false
            }
            """.trimIndent()
        )

        val androidApp = File(root, "androidApp").apply { mkdirs() }
        File(androidApp, "build.gradle.kts").writeText(
            """
            plugins {
                alias(libs.plugins.android.application)
            }
            android {
                compileSdk = 35
                defaultConfig {
                    minSdk = 24
                    targetSdk = 35
                }
            }
            dependencies {
                implementation(project(":shared"))
            }
            """.trimIndent()
        )

        val shared = File(root, "shared").apply { mkdirs() }
        File(shared, "build.gradle.kts").writeText(
            """
            plugins {
                alias(libs.plugins.kotlin.multiplatform)
            }
            kotlin {
                androidTarget()
                iosArm64()
                sourceSets {
                    commonMain.dependencies {
                        implementation(libs.sqldelight.runtime)
                    }
                }
            }
            """.trimIndent()
        )

        val snapshot = ProjectAnalyzer.analyze(root)
        assertEquals("9.9.3", snapshot.constraints.gradleVersion)
        assertEquals("2.1.20", snapshot.constraints.kotlinVersion)
        assertEquals("8.8.0", snapshot.constraints.agpVersion)
        assertEquals(35, snapshot.constraints.compileSdk)
        assertEquals(24, snapshot.constraints.minSdk)
        assertTrue(snapshot.constraints.usesVersionCatalog)
        assertEquals(1, snapshot.customRepositories.size)

        val appMod = snapshot.modules.first { it.gradlePath == ":androidApp" }
        assertEquals(ModuleType.ANDROID_APP, appMod.type)
        assertEquals(BuildScriptDsl.KOTLIN_DSL, appMod.dsl)

        val sharedMod = snapshot.modules.first { it.gradlePath == ":shared" }
        assertEquals(ModuleType.KMP, sharedMod.type)
        assertTrue(sharedMod.sourceSets.contains("commonMain"))
        assertTrue(sharedMod.sourceSets.contains("androidMain"))
        assertTrue(sharedMod.sourceSets.contains("iosMain"))
        val sqlDep = sharedMod.declaredDependencies.firstOrNull { it.artifactId == "runtime" }
        assertNotNull(sqlDep)
        assertEquals("commonMain", sqlDep?.sourceSet)
    }
}
