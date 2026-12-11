package dev.fandiidnaf.depforge

import org.junit.Assert.assertEquals
import org.junit.Test

class DepForgeIdentityTest {
    @Test
    fun `plugin metadata constants match marketplace identity`() {
        assertEquals("dev.fandiidnaf.depforge", DepForgeIdentity.PLUGIN_ID)
        assertEquals("DepForge", DepForgeIdentity.PLUGIN_NAME)
    }
}
