package dev.fandiidnaf.depforge.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionCatalogEngineTest {

    @Test
    fun `alias normalizer treats kebab camel snake and dots identically`() {
        val norm = AliasNormalizer.normalize("compose-bom")
        assertEquals(norm, AliasNormalizer.normalize("composeBom"))
        assertEquals(norm, AliasNormalizer.normalize("compose_bom"))
        assertEquals(norm, AliasNormalizer.normalize("compose.bom"))
    }

    @Test
    fun `positional insert prevents duplicate coordinates under different aliases`() {
        val initial = """
            [versions]
            sqldelight = "2.0.2"

            [libraries]
            sqldelight-runtime = { group = "app.cash.sqldelight", name = "runtime", version.ref = "sqldelight" }
        """.trimIndent() + "\n"

        val updated = VersionCatalogEngine.insertLibrary(
            content = initial,
            alias = "sqlDelightRuntime",
            groupId = "app.cash.sqldelight",
            artifactId = "runtime",
            versionRef = "sqldelight"
        )
        assertEquals(initial, updated)
    }

    @Test
    fun `bom member entries can be inserted without version ref`() {
        val initial = VersionCatalogEngine.createEmptyCatalog()
        val withBomVer = VersionCatalogEngine.upsertVersion(initial, "composeBom", "2025.02.00")
        val withBomLib = VersionCatalogEngine.insertLibrary(
            withBomVer,
            alias = "androidx-compose-bom",
            groupId = "androidx.compose",
            artifactId = "compose-bom",
            versionRef = "composeBom"
        )
        val withMember = VersionCatalogEngine.insertLibrary(
            withBomLib,
            alias = "androidx-compose-ui",
            groupId = "androidx.compose.ui",
            artifactId = "ui",
            versionRef = null
        )

        val parsed = VersionCatalogEngine.parse(withMember)
        val ui = parsed.findLibraryByAlias("androidx-compose-ui")
        assertNotNull(ui)
        assertNull(ui?.versionRef)
        assertNull(ui?.inlineVersion)
    }

    @Test
    fun `organize sorts alphabetically A-Z while preserving custom comments`() {
        val messy = """
            [versions]
            retrofit = "2.11.0"
            androidxCore = "1.15.0"
            sqldelight = "2.0.2"

            [libraries]
            # Core AndroidX utilities
            androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "androidxCore" }
            retrofit = { group = "com.squareup.retrofit2", name = "retrofit", version.ref = "retrofit" }
            sqldelight-runtime = { group = "app.cash.sqldelight", name = "runtime", version.ref = "sqldelight" }

            [plugins]
            sqldelight = { id = "app.cash.sqldelight", version.ref = "sqldelight" }
            android-application = { id = "com.android.application", version = "8.7.0" }
        """.trimIndent()

        val sorted = VersionCatalogEngine.organize(messy)
        assertTrue(!sorted.contains("# ---"))
        assertTrue(sorted.contains("# Core AndroidX utilities"))
        val retrofitIdx = sorted.indexOf("retrofit = {")
        val coreIdx = sorted.indexOf("androidx-core-ktx = {")
        assertTrue(coreIdx in 1 until retrofitIdx)
        val androidPluginIdx = sorted.indexOf("android-application =")
        val sqlPluginIdx = sorted.indexOf("sqldelight = { id =")
        assertTrue(androidPluginIdx in 1 until sqlPluginIdx)
    }
}
