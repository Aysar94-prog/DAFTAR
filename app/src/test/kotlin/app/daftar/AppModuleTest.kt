package app.daftar

import app.daftar.data.DataModule
import app.daftar.domain.DomainModule
import org.junit.Assert.assertEquals
import org.junit.Test

class AppModuleTest {

    @Test
    fun appSeesDomainAndData() {
        assertEquals("core:domain", DomainModule.NAME)
        assertEquals("core:data", DataModule.NAME)
    }
}
