package kr.or.kcaa.gwangju.portal.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemBarThemeTest {

    @Test
    fun parseWebTheme_acceptsDarkAndLightCaseInsensitively() {
        assertEquals(true, SystemBarTheme.parseWebTheme("dark"))
        assertEquals(true, SystemBarTheme.parseWebTheme(" DARK "))
        assertEquals(false, SystemBarTheme.parseWebTheme("light"))
        assertEquals(false, SystemBarTheme.parseWebTheme(" Light "))
        assertNull(SystemBarTheme.parseWebTheme(""))
        assertNull(SystemBarTheme.parseWebTheme("system"))
        assertNull(SystemBarTheme.parseWebTheme(null))
    }

    @Test
    fun resolve_webDarkTheme_usesDarkSystemBarColorsAndLightIcons() {
        val appearance = SystemBarTheme.resolve(
            overlayShown = false,
            systemDark = false,
            webDarkOverride = true
        )

        assertEquals(0xFF161B22.toInt(), appearance.statusBarColor)
        assertEquals(0xFF0D1117.toInt(), appearance.navBarColor)
        assertFalse(appearance.lightStatusBars)
        assertFalse(appearance.lightNavigationBars)
    }

    @Test
    fun resolve_webLightTheme_restoresLightColorsEvenInOsDarkMode() {
        val appearance = SystemBarTheme.resolve(
            overlayShown = false,
            systemDark = true,
            webDarkOverride = false
        )

        assertEquals(0xFFFFFFFF.toInt(), appearance.statusBarColor)
        assertEquals(0xFFF6F7F9.toInt(), appearance.navBarColor)
        assertTrue(appearance.lightStatusBars)
        assertTrue(appearance.lightNavigationBars)
    }

    @Test
    fun resolve_withoutWebOverride_followsSystemDarkMode() {
        val dark = SystemBarTheme.resolve(
            overlayShown = false,
            systemDark = true,
            webDarkOverride = null
        )
        assertEquals(0xFF161B22.toInt(), dark.statusBarColor)
        assertEquals(0xFF0D1117.toInt(), dark.navBarColor)
        assertFalse(dark.lightStatusBars)
        assertFalse(dark.lightNavigationBars)

        val light = SystemBarTheme.resolve(
            overlayShown = false,
            systemDark = false,
            webDarkOverride = null
        )
        assertEquals(0xFFFFFFFF.toInt(), light.statusBarColor)
        assertEquals(0xFFF6F7F9.toInt(), light.navBarColor)
        assertTrue(light.lightStatusBars)
        assertTrue(light.lightNavigationBars)
    }

    @Test
    fun resolve_overlayShown_followsSystemPalette() {
        val darkOverlay = SystemBarTheme.resolve(
            overlayShown = true,
            systemDark = true,
            webDarkOverride = false
        )
        assertEquals(0xFF0D1117.toInt(), darkOverlay.statusBarColor)
        assertEquals(0xFF0D1117.toInt(), darkOverlay.navBarColor)
        assertFalse(darkOverlay.lightStatusBars)
        assertFalse(darkOverlay.lightNavigationBars)

        val lightOverlay = SystemBarTheme.resolve(
            overlayShown = true,
            systemDark = false,
            webDarkOverride = true
        )
        assertEquals(0xFFF6F7F9.toInt(), lightOverlay.statusBarColor)
        assertEquals(0xFFF6F7F9.toInt(), lightOverlay.navBarColor)
        assertTrue(lightOverlay.lightStatusBars)
        assertTrue(lightOverlay.lightNavigationBars)
    }

    @Test
    fun parseStoredTheme_restoresManualThemeAndTreatsOthersAsSystem() {
        assertEquals(true, SystemBarTheme.parseStoredTheme("dark"))
        assertEquals(true, SystemBarTheme.parseStoredTheme(" DARK "))
        assertEquals(false, SystemBarTheme.parseStoredTheme("light"))
        assertNull(SystemBarTheme.parseStoredTheme("system"))
        assertNull(SystemBarTheme.parseStoredTheme("garbage"))
        assertNull(SystemBarTheme.parseStoredTheme(""))
        assertNull(SystemBarTheme.parseStoredTheme(null))
    }

    @Test
    fun toStoredTheme_roundTripsThroughParseStoredTheme() {
        assertEquals("dark", SystemBarTheme.toStoredTheme(true))
        assertEquals("light", SystemBarTheme.toStoredTheme(false))
        assertEquals("system", SystemBarTheme.toStoredTheme(null))
        for (value in listOf(true, false, null)) {
            assertEquals(value, SystemBarTheme.parseStoredTheme(SystemBarTheme.toStoredTheme(value)))
        }
    }

    @Test
    fun resolve_restoredManualDarkWinsOverLightOs_onColdStart() {
        val stored = SystemBarTheme.parseStoredTheme("dark")
        val appearance = SystemBarTheme.resolve(
            overlayShown = false,
            systemDark = false,
            webDarkOverride = stored
        )
        assertEquals(0xFF161B22.toInt(), appearance.statusBarColor)
        assertFalse(appearance.lightStatusBars)
    }

    @Test
    fun resolve_restoredManualLightWinsOverDarkOs_onColdStart() {
        val stored = SystemBarTheme.parseStoredTheme("light")
        val appearance = SystemBarTheme.resolve(
            overlayShown = false,
            systemDark = true,
            webDarkOverride = stored
        )
        assertEquals(0xFFFFFFFF.toInt(), appearance.statusBarColor)
        assertTrue(appearance.lightStatusBars)
    }

    @Test
    fun systemBarColors_matchPortalSurfaceAndPageTokens() {
        assertEquals(0xFFFFFFFF.toInt(), SystemBarTheme.LIGHT_STATUS_BAR_COLOR)
        assertEquals(0xFFF6F7F9.toInt(), SystemBarTheme.LIGHT_NAV_BAR_COLOR)
        assertEquals(0xFF161B22.toInt(), SystemBarTheme.DARK_STATUS_BAR_COLOR)
        assertEquals(0xFF0D1117.toInt(), SystemBarTheme.DARK_NAV_BAR_COLOR)
    }

    @Test
    fun shouldShowSettingsFab_hiddenOnPortalAndModulePagesShownOnlyOnError() {
        assertFalse(
            SystemBarTheme.shouldShowSettingsFab(
                loadingShown = false,
                keyboardVisible = false,
                errorShown = false
            )
        )
        assertTrue(
            SystemBarTheme.shouldShowSettingsFab(
                loadingShown = false,
                keyboardVisible = false,
                errorShown = true
            )
        )
        assertFalse(
            SystemBarTheme.shouldShowSettingsFab(
                loadingShown = true,
                keyboardVisible = false,
                errorShown = true
            )
        )
        assertFalse(
            SystemBarTheme.shouldShowSettingsFab(
                loadingShown = false,
                keyboardVisible = true,
                errorShown = true
            )
        )
    }
}
