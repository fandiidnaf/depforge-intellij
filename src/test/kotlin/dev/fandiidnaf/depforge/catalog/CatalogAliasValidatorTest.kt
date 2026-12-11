package dev.fandiidnaf.depforge.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogAliasValidatorTest {

    private val catalog = VersionCatalogEngine.parse(
        """
        [versions]
        sqldelight = "2.1.0"
        googleServices = "4.4.2"

        [libraries]
        sqldelight-runtime = { group = "app.cash.sqldelight", name = "runtime", version.ref = "sqldelight" }

        [plugins]
        google-services = { id = "com.google.gms.google-services", version.ref = "googleServices" }
        """.trimIndent()
    )

    @Test
    fun `rejects empty reserved and malformed aliases`() {
        assertTrue(CatalogAliasValidator.validateLibraryAlias("", "io.ktor", "ktor-core", catalog).blocksApply)
        assertTrue(CatalogAliasValidator.validateLibraryAlias("bundles", "io.ktor", "ktor-core", catalog).blocksApply)
        assertTrue(CatalogAliasValidator.validateLibraryAlias("123bad", "io.ktor", "ktor-core", catalog).blocksApply)
        assertTrue(CatalogAliasValidator.validateLibraryAlias("bad--alias", "io.ktor", "ktor-core", catalog).blocksApply)
        assertTrue(CatalogAliasValidator.validateLibraryAlias("bad.alias.", "io.ktor", "ktor-core", catalog).blocksApply)
    }

    @Test
    fun `detects normalized collision with different coordinate and allows reuse for same coordinate`() {
        val collision = CatalogAliasValidator.validateLibraryAlias(
            "sqldelightRuntime",
            "app.cash.sqldelight",
            "android-driver",
            catalog
        )
        assertEquals(ValidationSeverity.ERROR, collision.severity)
        assertTrue(collision.blocksApply)

        val reuseSame = CatalogAliasValidator.validateLibraryAlias(
            "sqldelightRuntime",
            "app.cash.sqldelight",
            "runtime",
            catalog
        )
        assertEquals(ValidationSeverity.INFO_REUSE, reuseSame.severity)
        assertFalse(reuseSame.blocksApply)
    }

    @Test
    fun `validates plugin aliases and existing version key reuse`() {
        val pluginReuse = CatalogAliasValidator.validatePluginAlias(
            "googleServices",
            "com.google.gms.google-services",
            catalog
        )
        assertEquals(ValidationSeverity.INFO_REUSE, pluginReuse.severity)

        val verSame = CatalogAliasValidator.validateVersionKey("sqldelight", "2.1.0", catalog)
        assertEquals(ValidationSeverity.INFO_REUSE, verSame.severity)

        val verDiff = CatalogAliasValidator.validateVersionKey("sqldelight", "2.2.0", catalog)
        assertEquals(ValidationSeverity.WARNING, verDiff.severity)
        assertFalse(verDiff.blocksApply)
    }
}
