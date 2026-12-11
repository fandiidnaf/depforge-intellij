package dev.fandiidnaf.depforge

import dev.fandiidnaf.depforge.bom.BomService
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.compat.CompatibilityEngine
import dev.fandiidnaf.depforge.compat.CompatibilityStatus
import dev.fandiidnaf.depforge.docs.DocsPreviewService
import dev.fandiidnaf.depforge.model.ArtifactCoordinate
import dev.fandiidnaf.depforge.model.ProjectConstraints
import dev.fandiidnaf.depforge.model.RepoSource
import dev.fandiidnaf.depforge.project.ProjectAnalyzer
import dev.fandiidnaf.depforge.repo.DiskCache
import dev.fandiidnaf.depforge.repo.HttpTransport
import dev.fandiidnaf.depforge.repo.ModuleMetadataInfo
import dev.fandiidnaf.depforge.repo.PomParser
import dev.fandiidnaf.depforge.writer.InsertionPlanRequest
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import dev.fandiidnaf.depforge.writer.PlannedDependencyInsert
import dev.fandiidnaf.depforge.writer.PlannedPluginInsert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase4EnginesTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `compatibility engine aligns ksp for both legacy and 2_3 standalone kotlin`() {
        val kspVersions = listOf("2.3.5", "2.3.0", "2.1.20-1.0.32", "2.0.21-1.0.28")
        assertEquals("2.1.20-1.0.32", CompatibilityEngine.suggestKspVersion("2.1.20", kspVersions))
        assertEquals("2.3.5", CompatibilityEngine.suggestKspVersion("2.3.10", kspVersions))

        val jvmWarning = CompatibilityEngine.evaluate(
            groupId = "com.example",
            artifactId = "lib",
            version = "1.0.0",
            constraints = ProjectConstraints(jvmTarget = "11"),
            moduleMeta = ModuleMetadataInfo(minJvmVersion = "17")
        )
        assertEquals(CompatibilityStatus.WARNING, jvmWarning.status)
    }

    @Test
    fun `insertion planner handles 2-file plugin, shared KMP source sets, and BOM members`() {
        val root = tempFolder.newFolder("kmp-planner-test")
        File(root, "gradle").mkdirs()
        File(root, "gradle/libs.versions.toml").writeText(VersionCatalogEngine.createEmptyCatalog())
        File(root, "settings.gradle.kts").writeText("include(\":shared\")\n")
        File(root, "build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "2.1.20" apply false
            }
            """.trimIndent() + "\n"
        )
        val shared = File(root, "shared").apply { mkdirs() }
        File(shared, "build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
            }
            kotlin {
                androidTarget()
                iosArm64()
                sourceSets {
                    commonMain.dependencies {
                    }
                }
            }
            """.trimIndent() + "\n"
        )

        val snapshot = ProjectAnalyzer.analyze(root)
        val sharedMod = snapshot.modules.first { it.gradlePath == ":shared" }

        val previews = InsertionPlanner.plan(
            InsertionPlanRequest(
                snapshot = snapshot,
                targetModule = sharedMod,
                plugins = listOf(
                    PlannedPluginInsert(
                        pluginId = "app.cash.sqldelight",
                        version = "2.0.2",
                        preferredAlias = "sqldelight",
                        declareInRootApplyFalse = true,
                        applyInTargetModule = true
                    )
                ),
                dependencies = listOf(
                    PlannedDependencyInsert(
                        groupId = "app.cash.sqldelight",
                        artifactId = "runtime",
                        version = "2.0.2",
                        targetSourceSet = "commonMain",
                        preferredAlias = "sqldelight-runtime",
                        sharedVersionKey = "sqldelight"
                    ),
                    PlannedDependencyInsert(
                        groupId = "io.insert-koin",
                        artifactId = "koin-bom",
                        version = "4.0.2",
                        targetSourceSet = "commonMain",
                        isBomPlatform = true,
                        preferredAlias = "koin-bom"
                    ),
                    PlannedDependencyInsert(
                        groupId = "io.insert-koin",
                        artifactId = "koin-core",
                        version = null,
                        targetSourceSet = "commonMain",
                        isBomManagedMember = true,
                        preferredAlias = "koin-core"
                    )
                )
            )
        )

        assertEquals(3, previews.size)
        InsertionPlanner.applyChanges(previews)

        val rootText = File(root, "build.gradle.kts").readText()
        val sharedText = File(shared, "build.gradle.kts").readText()
        val tomlText = File(root, "gradle/libs.versions.toml").readText()

        assertTrue(rootText.contains("alias(libs.plugins.sqldelight) apply false"))
        assertTrue(sharedText.contains("alias(libs.plugins.sqldelight)"))
        assertTrue(sharedText.contains("implementation(platform(libs.koin.bom))"))
        assertTrue(sharedText.contains("implementation(libs.sqldelight.runtime)"))
        assertTrue(sharedText.contains("implementation(libs.koin.core)"))

        val catalog = VersionCatalogEngine.parse(tomlText)
        val koinCore = catalog.findLibraryByAlias("koin-core")
        assertNull(koinCore?.versionRef)
        assertEquals("2.0.2", catalog.resolveVersion("sqldelight", null))
    }

    @Test
    fun `docs preview and bom service extract metadata and readme summary`() {
        val pom = PomParser.parse(
            """
            <project>
              <groupId>com.squareup.okhttp3</groupId>
              <artifactId>okhttp-bom</artifactId>
              <version>4.12.0</version>
              <packaging>pom</packaging>
              <description>OkHttp BOM</description>
              <scm><url>https://github.com/square/okhttp</url></scm>
              <dependencyManagement>
                <dependencies>
                  <dependency><groupId>com.squareup.okhttp3</groupId><artifactId>okhttp</artifactId><version>4.12.0</version></dependency>
                </dependencies>
              </dependencyManagement>
            </project>
            """.trimIndent()
        )
        assertTrue(BomService.isBomArtifact("com.squareup.okhttp3", "okhttp-bom", pom))
        assertEquals(1, BomService.extractMembers(pom).size)

        val fakeHttp = object : HttpTransport {
            override fun get(url: String, headers: Map<String, String>): String? =
                if (url.contains("raw.githubusercontent.com/square/okhttp/main/README.md")) "# OkHttp\nAn HTTP client for Android and Kotlin." else null
        }
        val docs = DocsPreviewService(fakeHttp, DiskCache(tempFolder.newFolder("doccache"))).buildDocumentation(
            artifact = ArtifactCoordinate("com.squareup.okhttp3", "okhttp-bom", "4.12.0", repoSource = RepoSource.MAVEN_CENTRAL),
            version = "4.12.0",
            pom = pom,
            moduleMeta = null
        )
        assertTrue(docs.isBom)
        assertTrue(docs.readmeSummary?.contains("An HTTP client") == true)
    }
}
