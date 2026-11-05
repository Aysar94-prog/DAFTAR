package app.daftar.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class DomainModuleTest {

    @Test
    fun moduleIsPresent() {
        assertEquals("core:domain", DomainModule.NAME)
    }

    // M01-P01-T01 acceptance: :core:domain cannot use the Android framework.
    @Test
    fun androidFrameworkIsNotOnTheClasspath() {
        try {
            Class.forName("android.app.Activity")
            fail("android.* must not be available to :core:domain")
        } catch (expected: ClassNotFoundException) {
            // Expected: the module is pure JVM.
        }
    }
}
