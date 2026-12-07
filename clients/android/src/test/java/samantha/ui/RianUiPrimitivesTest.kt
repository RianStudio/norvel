package app.rianstudio.norvel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RianUiPrimitivesTest {
    @Test
    fun themeModeResolvesStorageAndSystemDarkFallback() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorage(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorage("unknown"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage("light"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorage("dark"))

        assertFalse(ThemeMode.SYSTEM.isDark(systemDark = false))
        assertTrue(ThemeMode.SYSTEM.isDark(systemDark = true))
        assertFalse(ThemeMode.LIGHT.isDark(systemDark = true))
        assertTrue(ThemeMode.DARK.isDark(systemDark = false))
    }

    @Test
    fun windowClassMatchesRianStudioBreakpoints() {
        assertEquals(NorvelWindowClass.COMPACT, norvelWindowClass(360))
        assertEquals(NorvelWindowClass.COMPACT, norvelWindowClass(599))
        assertEquals(NorvelWindowClass.MEDIUM, norvelWindowClass(600))
        assertEquals(NorvelWindowClass.MEDIUM, norvelWindowClass(839))
        assertEquals(NorvelWindowClass.EXPANDED, norvelWindowClass(840))
        assertEquals(NorvelWindowClass.EXPANDED, norvelWindowClass(1280))
    }
}
