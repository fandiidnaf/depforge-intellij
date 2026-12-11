package dev.fandiidnaf.depforge

import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.RepoSource
import dev.fandiidnaf.depforge.project.ProjectAnalyzer
import dev.fandiidnaf.depforge.repo.DiskCache
import dev.fandiidnaf.depforge.repo.FederatedSearchService
import dev.fandiidnaf.depforge.repo.HttpTransport
import dev.fandiidnaf.depforge.repo.VersionBump
import dev.fandiidnaf.depforge.tree.HybridDependencyTreeService
import dev.fandiidnaf.depforge.updater.CentralUpdateScanner
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase5UpdaterAndTreeTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `update scanner finds updates in version catalog and hardcoded coords and applies cleanly`() {
        val root = tempFolder.newFolder("updater-test")
        File(root, "gradle").mkdirs()
        File(root, "gradle/libs.versions.toml").writeText(
            """
            [versions]
            sqldelight = "2.0.1"

            [libraries]
            sqldelight-runtime = { group = "app.cash.sqldelight", name = "runtime", version.ref = "sqldelight" }

            [plugins]
            sqldelight = { id = "app.cash.sqldelight", version.ref = "sqldelight" }
            """.trimIndent() + "\n"
        )
        File(root, "settings.gradle.kts").writeText("include(\":app\")\n")
        val app = File(root, "app").apply { mkdirs() }
        File(app, "build.gradle.kts").writeText(
            """
            dependencies {
                implementation(libs.sqldelight.runtime)
                implementation("com.squareup.retrofit2:retrofit:2.9.0")
            }
            """.trimIndent() + "\n"
        )

        val responses = mapOf(
            "https://repo1.maven.org/maven2/app/cash/sqldelight/runtime/maven-metadata.xml" to
                "<metadata><versioning><versions><version>2.0.1</version><version>2.0.2</version></versions></versioning></metadata>",
            "https://repo1.maven.org/maven2/com/squareup/retrofit2/retrofit/maven-metadata.xml" to
                "<metadata><versioning><versions><version>2.9.0</version><version>2.11.0</version></versions></versioning></metadata>"
        )
        val fakeHttp = object : HttpTransport {
            override fun get(url: String, headers: Map<String, String>): String? = responses[url]
        }
        val search = FederatedSearchService(fakeHttp, DiskCache(tempFolder.newFolder("cache")))
        val snapshot = ProjectAnalyzer.analyze(root)
        val scanner = CentralUpdateScanner(search)

        val updates = scanner.scan(snapshot)
        assertEquals(2, updates.size)
        val sqlUpdate = updates.first { it.targetKeyOrAlias == "sqldelight" }
        assertEquals("2.0.2", sqlUpdate.latestVersion)
        assertEquals(VersionBump.PATCH, sqlUpdate.bump)

        val retroUpdate = updates.first { it.coordinateOrPluginId == "com.squareup.retrofit2:retrofit" }
        assertEquals("2.11.0", retroUpdate.latestVersion)
        assertEquals(VersionBump.MINOR, retroUpdate.bump)

        val previews = scanner.planUpdates(snapshot, updates)
        assertEquals(2, previews.size)
        InsertionPlanner.applyChanges(previews)

        val updatedToml = VersionCatalogEngine.parse(File(root, "gradle/libs.versions.toml").readText())
        assertEquals("2.0.2", updatedToml.resolveVersion("sqldelight", null))
        assertTrue(File(app, "build.gradle.kts").readText().contains("com.squareup.retrofit2:retrofit:2.11.0"))
    }

    @Test
    fun `hybrid tree builds remote POM tree, instant project tree, and parses gradle CLI output`() {
        val responses = mapOf(
            "https://repo1.maven.org/maven2/app/cash/sqldelight/runtime/2.0.2/runtime-2.0.2.pom" to """
                <project>
                  <groupId>app.cash.sqldelight</groupId>
                  <artifactId>runtime</artifactId>
                  <version>2.0.2</version>
                  <dependencies>
                    <dependency>
                      <groupId>org.jetbrains.kotlinx</groupId>
                      <artifactId>kotlinx-coroutines-core</artifactId>
                      <version>1.9.0</version>
                    </dependency>
                  </dependencies>
                </project>
            """.trimIndent()
        )
        val fakeHttp = object : HttpTransport {
            override fun get(url: String, headers: Map<String, String>): String? = responses[url]
        }
        val treeService = HybridDependencyTreeService(FederatedSearchService(fakeHttp, DiskCache(tempFolder.newFolder("tcache"))))

        val remote = treeService.buildRemoteTransitiveTree("app.cash.sqldelight", "runtime", "2.0.2", RepoSource.MAVEN_CENTRAL)
        assertEquals(1, remote.children.size)
        assertEquals("org.jetbrains.kotlinx:kotlinx-coroutines-core", remote.children[0].coordinate)

        val gradleOutput = """
            releaseRuntimeClasspath - Runtime classpath of compilation 'release'.
            +--- app.cash.sqldelight:runtime:2.0.2
            |    \--- org.jetbrains.kotlin:kotlin-stdlib:2.0.21
            \--- org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0 -> 1.10.1
                 \--- org.jetbrains.kotlin:kotlin-stdlib:2.0.21 (*)
        """.trimIndent()
        val parsed = treeService.parseGradleDependenciesOutput(":app", gradleOutput)
        assertEquals(1, parsed.children.size)
        val cfgNode = parsed.children[0]
        assertEquals("releaseRuntimeClasspath", cfgNode.label)
        assertEquals(2, cfgNode.children.size)
        assertTrue(cfgNode.children[1].hasConflict)
        assertEquals("1.10.1", cfgNode.children[1].resolvedVersion)
        assertTrue(cfgNode.children[1].children[0].isRepeated)
    }
}
