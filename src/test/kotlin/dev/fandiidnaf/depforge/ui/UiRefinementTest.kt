package dev.fandiidnaf.depforge.ui

import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.project.ProjectAnalyzer
import dev.fandiidnaf.depforge.writer.InsertionPlanRequest
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import dev.fandiidnaf.depforge.writer.PlannedDependencyInsert
import dev.fandiidnaf.depforge.writer.PlannedPluginInsert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UiRefinementTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `batch planner merges multi-module changes and renders clean diff html`() {
        val root = tempFolder.newFolder("forge-batch")
        File(root, "gradle").mkdirs()
        File(root, "gradle/libs.versions.toml").writeText(VersionCatalogEngine.createEmptyCatalog())
        File(root, "settings.gradle.kts").writeText("include(\":shared\", \":androidApp\")\n")
        File(root, "build.gradle.kts").writeText("plugins {\n}\n")

        val shared = File(root, "shared").apply { mkdirs() }
        File(shared, "build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
            }
            kotlin {
                sourceSets {
                    commonMain.dependencies { }
                }
            }
            """.trimIndent() + "\n"
        )
        val app = File(root, "androidApp").apply { mkdirs() }
        File(app, "build.gradle.kts").writeText(
            """
            plugins {
                id("com.android.application")
            }
            dependencies {
            }
            """.trimIndent() + "\n"
        )

        val snapshot = ProjectAnalyzer.analyze(root)
        val sharedMod = snapshot.modules.first { it.gradlePath == ":shared" }
        val appMod = snapshot.modules.first { it.gradlePath == ":androidApp" }

        val previews = InsertionPlanner.planBatch(
            listOf(
                InsertionPlanRequest(
                    snapshot = snapshot,
                    targetModule = sharedMod,
                    plugins = listOf(PlannedPluginInsert("app.cash.sqldelight", "2.0.2", "sqldelight")),
                    dependencies = listOf(
                        PlannedDependencyInsert(
                            groupId = "app.cash.sqldelight",
                            artifactId = "runtime",
                            version = "2.0.2",
                            targetSourceSet = "commonMain",
                            preferredAlias = "sqldelight-runtime",
                            sharedVersionKey = "sqldelight"
                        )
                    )
                ),
                InsertionPlanRequest(
                    snapshot = snapshot,
                    targetModule = appMod,
                    plugins = emptyList(),
                    dependencies = listOf(
                        PlannedDependencyInsert(
                            groupId = "androidx.compose",
                            artifactId = "compose-bom",
                            version = "2025.02.00",
                            isBomPlatform = true,
                            preferredAlias = "androidx-compose-bom"
                        ),
                        PlannedDependencyInsert(
                            groupId = "androidx.compose.material3",
                            artifactId = "material3",
                            version = null,
                            isBomManagedMember = true,
                            preferredAlias = "androidx-compose-material3"
                        )
                    )
                )
            )
        )

        assertEquals(4, previews.size) // libs.versions.toml, root, shared, androidApp
        val tomlDiff = DiffHtmlRenderer.renderSingleFile(previews.first { it.relativePath.endsWith(".toml") })
        assertTrue(tomlDiff.contains("sqldelight"))
        assertTrue(tomlDiff.contains("compose-bom"))
    }
}
