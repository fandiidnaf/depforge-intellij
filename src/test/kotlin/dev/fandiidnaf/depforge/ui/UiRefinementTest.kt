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
    fun `batch planner merges multi-module forge queue across kmp shared and androidApp`() {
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

        val queue = ForgeQueueModel()
        queue.addOrReplace(
            StagedForgeItem(
                id = "sql",
                label = "SQLDelight -> :shared",
                targetModule = sharedMod,
                plugins = listOf(PlannedPluginInsert("app.cash.sqldelight", "2.0.2", "sqldelight")),
                dependencies = listOf(
                    PlannedDependencyInsert("app.cash.sqldelight", "runtime", "2.0.2", targetSourceSet = "commonMain", preferredAlias = "sqldelight-runtime", sharedVersionKey = "sqldelight")
                )
            )
        )
        queue.addOrReplace(
            StagedForgeItem(
                id = "compose",
                label = "Compose BOM -> :androidApp",
                targetModule = appMod,
                plugins = emptyList(),
                dependencies = listOf(
                    PlannedDependencyInsert("androidx.compose", "compose-bom", "2025.02.00", isBomPlatform = true, preferredAlias = "androidx-compose-bom"),
                    PlannedDependencyInsert("androidx.compose.material3", "material3", null, isBomManagedMember = true, preferredAlias = "androidx-compose-material3")
                )
            )
        )

        assertEquals(2, queue.size())
        val previews = InsertionPlanner.planBatch(
            queue.all().map { item ->
                InsertionPlanRequest(
                    snapshot = snapshot,
                    targetModule = item.targetModule,
                    plugins = item.plugins,
                    dependencies = item.dependencies
                )
            }
        )

        assertEquals(4, previews.size) // libs.versions.toml, root, shared, androidApp
        val html = DiffHtmlRenderer.renderMultiFilePreview(previews)
        assertTrue(html.contains("sqldelight"))
        assertTrue(html.contains("compose-bom"))
        assertTrue(html.contains("apply&nbsp;false"))
    }
}
