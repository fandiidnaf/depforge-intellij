package dev.fandiidnaf.depforge.catalog

import dev.fandiidnaf.depforge.model.SortMode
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
    fun `organize supports grouped alpha and flat alpha while preserving custom comments`() {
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

        val grouped = VersionCatalogEngine.organize(messy, SortMode.GROUPED_ALPHA)
        assertTrue(grouped.contains("# --- AndroidX & Core ---"))
        assertTrue(grouped.contains("# --- Networking & Serialization ---"))
        assertTrue(grouped.contains("# --- Database & Storage ---"))
        assertTrue(grouped.contains("# Core AndroidX utilities"))

        val flat = VersionCatalogEngine.organize(messy, SortMode.FLAT_ALPHA)
        assertTrue(!flat.contains("# ---"))
        val retrofitIdx = flat.indexOf("retrofit = {")
        val coreIdx = flat.indexOf("androidx-core-ktx = {")
        assertTrue(coreIdx in 1 until retrofitIdx)
        val androidPluginIdx = flat.indexOf("android-application =")
        val sqlPluginIdx = flat.indexOf("sqldelight = { id =")
        assertTrue(androidPluginIdx in 1 until sqlPluginIdx)
    }
}
