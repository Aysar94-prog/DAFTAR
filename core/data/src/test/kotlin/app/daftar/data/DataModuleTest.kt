package app.daftar.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DataModuleTest {

    @Test
    fun dataDependsOnDomain() {
        assertEquals("core:domain", DataModule.dependsOn)
    }
}
