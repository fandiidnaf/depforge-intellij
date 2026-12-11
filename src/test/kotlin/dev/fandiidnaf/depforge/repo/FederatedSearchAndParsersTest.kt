package dev.fandiidnaf.depforge.repo

import dev.fandiidnaf.depforge.model.ArtifactKind
import dev.fandiidnaf.depforge.model.RepoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FederatedSearchAndParsersTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `parses pom metadata dependencyManagement BOM and resolves properties`() {
        val bomXml = """
            <project>
              <groupId>io.insert-koin</groupId>
              <artifactId>koin-bom</artifactId>
              <version>4.0.2</version>
              <packaging>pom</packaging>
              <name>Koin BOM</name>
              <description>Pragmatic Kotlin DI framework BOM</description>
              <url>https://insert-koin.io</url>
              <licenses><license><name>Apache-2.0</name></license></licenses>
              <scm><url>https://github.com/InsertKoinIO/koin</url></scm>
              <properties>
                <koin.version>4.0.2</koin.version>
              </properties>
              <dependencyManagement>
                <dependencies>
                  <dependency>
                    <groupId>io.insert-koin</groupId>
                    <artifactId>koin-core</artifactId>
                    <version>${'$'}{koin.version}</version>
                  </dependency>
                  <dependency>
                    <groupId>io.insert-koin</groupId>
                    <artifactId>koin-android</artifactId>
                    <version>${'$'}{project.version}</version>
                  </dependency>
                </dependencies>
              </dependencyManagement>
            </project>
        """.trimIndent()

        val pom = PomParser.parse(bomXml)
        assertNotNull(pom)
        assertTrue(pom!!.isBom)
        assertEquals("Pragmatic Kotlin DI framework BOM", pom.description)
        assertEquals(listOf("Apache-2.0"), pom.licenses)
        assertEquals(2, pom.managedDependencies.size)
        assertEquals("4.0.2", pom.managedDependencies[0].version)
        assertEquals("4.0.2", pom.managedDependencies[1].version)
    }

    @Test
    fun `parses gradle module metadata for kmp targets and suggests matching source set`() {
        val moduleJson = """
            {
              "variants": [
                {
                  "name": "metadataApiElements",
                  "attributes": {
                    "org.jetbrains.kotlin.platform.type": "common"
                  },
                  "dependencies": [
                    { "group": "org.jetbrains.kotlinx", "module": "kotlinx-coroutines-core", "version": { "requires": "1.10.1" } }
                  ]
                },
                {
                  "name": "releaseApiElements-published",
                  "attributes": {
                    "org.jetbrains.kotlin.platform.type": "androidJvm",
                    "org.gradle.jvm.version": 11
                  }
                },
                {
                  "name": "iosArm64ApiElements-published",
                  "attributes": {
                    "org.jetbrains.kotlin.platform.type": "native",
                    "org.jetbrains.kotlin.native.target": "ios_arm64"
                  }
                }
              ]
            }
        """.trimIndent()

        val info = ModuleMetadataParser.parse(moduleJson)
        assertTrue(info.hasGradleMetadata)
        assertEquals(listOf("commonMain", "androidMain", "iosMain"), info.kmpTargets)
        assertEquals("11", info.minJvmVersion)
        assertEquals("1.10.1", info.variantDependencies.first().version)

        val moduleSets = listOf("commonMain", "commonTest", "androidMain", "iosMain")
        assertEquals("commonMain", ModuleMetadataParser.suggestSourceSet(moduleSets, info, "runtime"))
        assertEquals("commonTest", ModuleMetadataParser.suggestSourceSet(moduleSets, info, "kotlinx-coroutines-test"))
        val androidOnly = ModuleMetadataInfo(kmpTargets = listOf("androidMain"), hasGradleMetadata = true)
        assertEquals("androidMain", ModuleMetadataParser.suggestSourceSet(moduleSets, androidOnly, "android-driver"))
        val iosOnly = ModuleMetadataInfo(kmpTargets = listOf("iosMain"), hasGradleMetadata = true)
        assertEquals("iosMain", ModuleMetadataParser.suggestSourceSet(moduleSets, iosOnly, "native-driver"))
    }

    @Test
    fun `federated search queries live repositories directly and deduplicates plugin markers`() {
        val responses = mapOf(
            "https://search.maven.org/solrsearch/select?q=sqldelight&rows=25&wt=json" to """
                {
                  "response": {
                    "docs": [
                      { "g": "app.cash.sqldelight", "a": "runtime", "latestVersion": "2.0.2", "p": "jar" },
                      { "g": "app.cash.sqldelight", "a": "android-driver", "latestVersion": "2.0.2", "p": "jar" },
                      { "g": "app.cash.sqldelight", "a": "app.cash.sqldelight.gradle.plugin", "latestVersion": "2.0.2", "p": "pom" }
                    ]
                  }
                }
            """.trimIndent(),
            "https://plugins.gradle.org/m2/app/cash/sqldelight/app.cash.sqldelight.gradle.plugin/maven-metadata.xml" to """
                <metadata><versioning><versions><version>2.0.2</version></versions></versioning></metadata>
            """.trimIndent(),
            "https://plugins.gradle.org/search?term=sqldelight" to """
                <a href="/plugin/app.cash.sqldelight">SQLDelight</a>
            """.trimIndent(),
            "https://dl.google.com/dl/android/maven2/master-index.xml" to "<metadata/>"
        )

        val fakeTransport = object : HttpTransport {
            override fun get(url: String, headers: Map<String, String>): String? = responses[url]
        }

        val service = FederatedSearchService(fakeTransport, DiskCache(tempFolder.newFolder("cache")))
        val results = service.search("sqldelight")

        assertTrue(results.any { it.coordinate == "app.cash.sqldelight:runtime" && it.repoSource == RepoSource.MAVEN_CENTRAL })
        assertTrue(results.any { it.coordinate == "app.cash.sqldelight:android-driver" })
        val plugins = results.filter { it.kind == ArtifactKind.GRADLE_PLUGIN && it.pluginId == "app.cash.sqldelight" }
        assertEquals(1, plugins.size)
    }

    @Test
    fun `version comparator ranks stable above prerelease and classifies bumps`() {
        val sorted = listOf("2.0.0-alpha01", "2.0.0", "2.0.0-rc01", "1.9.9").sortedWith(VersionComparator.reversed())
        assertEquals(listOf("2.0.0", "2.0.0-rc01", "2.0.0-alpha01", "1.9.9"), sorted)
        assertEquals(VersionBump.PATCH, VersionComparator.classifyBump("2.0.1", "2.0.2"))
        assertEquals(VersionBump.MINOR, VersionComparator.classifyBump("2.0.2", "2.1.0"))
        assertEquals(VersionBump.MAJOR, VersionComparator.classifyBump("2.1.0", "3.0.0"))
    }
}
