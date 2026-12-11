package dev.fandiidnaf.depforge.writer

import dev.fandiidnaf.depforge.model.BuildScriptDsl
import dev.fandiidnaf.depforge.model.SortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildScriptWriterTest {

    @Test
    fun `inserts 2-file plugin declaration in root with apply false and target module without apply false`() {
        val rootBuild = """
            plugins {
                alias(libs.plugins.android.application) apply false
            }
        """.trimIndent()

        val updatedRoot = BuildScriptWriter.insertPlugin(
            content = rootBuild,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            catalogAlias = "sqldelight",
            pluginId = "app.cash.sqldelight",
            applyFalse = true
        )
        assertTrue(updatedRoot.contains("alias(libs.plugins.sqldelight) apply false"))

        // Idempotent deduplication
        val dedupRoot = BuildScriptWriter.insertPlugin(
            content = updatedRoot,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            catalogAlias = "sqldelight",
            pluginId = "app.cash.sqldelight",
            applyFalse = true
        )
        assertEquals(updatedRoot, dedupRoot)

        val moduleBuild = """
            plugins {
                alias(libs.plugins.kotlin.multiplatform)
            }
        """.trimIndent()
        val updatedModule = BuildScriptWriter.insertPlugin(
            content = moduleBuild,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            catalogAlias = "sqldelight",
            pluginId = "app.cash.sqldelight",
            applyFalse = false
        )
        assertTrue(updatedModule.contains("alias(libs.plugins.sqldelight)"))
        assertTrue(!updatedModule.contains("alias(libs.plugins.sqldelight) apply false"))
    }

    @Test
    fun `routes kmp source set deps to sourceSets and ksp to top-level dependencies`() {
        val kmpBuild = """
            kotlin {
                androidTarget()
                sourceSets {
                    commonMain.dependencies {
                        implementation(libs.kotlinx.coroutines.core)
                    }
                }
            }
        """.trimIndent()

        val withCommon = BuildScriptWriter.insertDependency(
            content = kmpBuild,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            configuration = "implementation",
            expression = "libs.sqldelight.runtime",
            targetSourceSet = "commonMain",
            isKmpModule = true
        )
        assertTrue(withCommon.contains("implementation(libs.sqldelight.runtime)"))

        val withAndroid = BuildScriptWriter.insertDependency(
            content = withCommon,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            configuration = "implementation",
            expression = "libs.sqldelight.android.driver",
            targetSourceSet = "androidMain",
            isKmpModule = true
        )
        assertTrue(withAndroid.contains("androidMain.dependencies"))

        val withKsp = BuildScriptWriter.insertDependency(
            content = withAndroid,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            configuration = "ksp",
            expression = "libs.room.compiler",
            targetSourceSet = "commonMain",
            isKmpModule = true
        )
        val topDepsIdx = withKsp.lastIndexOf("dependencies {")
        assertTrue(topDepsIdx > withKsp.indexOf("sourceSets {"))
        assertTrue(withKsp.contains("ksp(libs.room.compiler)"))
    }

    @Test
    fun `pins platform BOM first and organizes dependencies alphabetically by configuration`() {
        val messy = """
            dependencies {
                testImplementation(libs.junit)
                implementation(libs.compose.ui)
                api(libs.ktor.core)
                implementation(platform(libs.compose.bom))
                implementation(libs.androidx.core)
            }
        """.trimIndent()

        val organized = BuildScriptWriter.organizeDependencies(messy, SortMode.GROUPED_ALPHA)
        val bomIdx = organized.indexOf("platform(libs.compose.bom)")
        val apiIdx = organized.indexOf("api(libs.ktor.core)")
        val coreIdx = organized.indexOf("implementation(libs.androidx.core)")
        val uiIdx = organized.indexOf("implementation(libs.compose.ui)")
        val testIdx = organized.indexOf("testImplementation(libs.junit)")

        assertTrue(bomIdx in 1 until apiIdx)
        assertTrue(apiIdx < coreIdx)
        assertTrue(coreIdx < uiIdx)
        assertTrue(uiIdx < testIdx)
    }

    @Test
    fun `supports groovy dsl plugins and hardcoded dependency updates`() {
        val groovy = """
            plugins {
                id 'com.android.application'
            }
            dependencies {
                implementation 'com.squareup.retrofit2:retrofit:2.9.0'
            }
        """.trimIndent()

        val withPlugin = BuildScriptWriter.insertPlugin(
            content = groovy,
            dsl = BuildScriptDsl.GROOVY_DSL,
            pluginId = "app.cash.sqldelight",
            version = "2.0.2",
            applyFalse = true
        )
        assertTrue(withPlugin.contains("id 'app.cash.sqldelight' version '2.0.2' apply false"))

        val updated = BuildScriptWriter.updateHardcodedDependencyVersion(
            content = withPlugin,
            groupId = "com.squareup.retrofit2",
            artifactId = "retrofit",
            newVersion = "2.11.0"
        )
        assertTrue(updated.contains("implementation 'com.squareup.retrofit2:retrofit:2.11.0'"))
    }

    @Test
    fun `inserts into existing root plugins block even when comments contain apostrophes`() {
        val kmpRoot = """
            plugins {
                // this is necessary to avoid the plugins to be loaded multiple times
                // in each subproject's classloader
                alias(libs.plugins.androidApplication) apply false
                alias(libs.plugins.kotlinMultiplatform) apply false
            }
        """.trimIndent()

        val updated = BuildScriptWriter.insertPlugin(
            content = kmpRoot,
            dsl = BuildScriptDsl.KOTLIN_DSL,
            catalogAlias = "sqldelight",
            pluginId = "app.cash.sqldelight",
            applyFalse = true
        )

        assertEquals(1, Regex("""(?m)^\s*plugins\s*\{""").findAll(updated).count())
        assertTrue(updated.contains("alias(libs.plugins.sqldelight) apply false"))
    }
}
