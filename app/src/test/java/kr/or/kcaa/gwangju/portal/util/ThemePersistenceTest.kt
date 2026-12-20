package kr.or.kcaa.gwangju.portal.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 수동 테마 영속화, 웹 테마 vs OS 다크모드, SwipeRefresh 색 매핑, 오버레이 상태의 시스템 바. */
class ThemePersistenceTest {

    @Test
    fun storedTheme_roundTrips() {
        listOf(true, false, null).forEach {
            assertEquals(it, SystemBarTheme.parseStoredTheme(SystemBarTheme.toStoredTheme(it)))
        }
        assertEquals("system", SystemBarTheme.toStoredTheme(null))
    }

    @Test
    fun parseStoredTheme_toleratesCaseWhitespaceAndGarbage() {
        assertEquals(true, SystemBarTheme.parseStoredTheme(" DARK "))
        assertEquals(false, SystemBarTheme.parseStoredTheme("Light"))
        listOf(null, "", "system", "SYSTEM", "sepia", "true", "1", "darkk").forEach {
            assertNull(it, SystemBarTheme.parseStoredTheme(it))
        }
    }

    @Test
    fun parseWebTheme_rejectsStoredOnlyAndInvalidValues() {
        // 웹이 "system" 을 보내도 브릿지 콜백은 호출되지 않아야 한다(null).
        listOf("system", "auto", "darkmode", "dark;", "\u0000", "d").forEach {
            assertNull(it, SystemBarTheme.parseWebTheme(it))
        }
    }

    @Test
    fun swipeRefresh_webOverrideBeatsSystemTheme() {
        assertEquals(
            SystemBarTheme.DARK_STATUS_BAR_COLOR to SystemBarTheme.SWIPE_REFRESH_ACCENT_DARK,
            SystemBarTheme.resolveSwipeRefresh(systemDark = false, webDarkOverride = true)
        )
        assertEquals(
            SystemBarTheme.LIGHT_STATUS_BAR_COLOR to SystemBarTheme.SWIPE_REFRESH_ACCENT_LIGHT,
            SystemBarTheme.resolveSwipeRefresh(systemDark = true, webDarkOverride = false)
        )
    }

    @Test
    fun swipeRefresh_withoutOverrideFollowsSystem() {
        assertEquals(
            SystemBarTheme.resolveSwipeRefresh(true, true),
            SystemBarTheme.resolveSwipeRefresh(true, null)
        )
        assertEquals(
            SystemBarTheme.resolveSwipeRefresh(false, false),
            SystemBarTheme.resolveSwipeRefresh(false, null)
        )
    }

    @Test
    fun swipeRefresh_matchesSystemBarSurface() {
        // 시스템 바 상태바 색과 인디케이터 배경이 항상 같은 surface 여야 흰 원이 안 보인다.
        listOf(true, false).forEach { dark ->
            val bars = SystemBarTheme.resolve(overlayShown = false, systemDark = false, webDarkOverride = dark)
            assertEquals(bars.statusBarColor, SystemBarTheme.resolveSwipeRefresh(!dark, dark).first)
        }
    }

    @Test
    fun overlay_ignoresWebOverrideAndFollowsSystem() {
        // 로딩/오류 화면은 웹 테마가 아니라 OS 테마 기준 (저장된 수동 테마가 있어도 동일).
        listOf(true, false, null).forEach { web ->
            assertEquals(
                SystemBarTheme.resolve(true, true, null),
                SystemBarTheme.resolve(true, true, web)
            )
            assertEquals(
                SystemBarTheme.resolve(true, false, null),
                SystemBarTheme.resolve(true, false, web)
            )
        }
    }

    @Test
    fun resetOverrideToNull_restoresSystemAppearance() {
        // 신뢰하지 않는 페이지로 이동하면 override 가 null → OS 테마로 복귀.
        val withOverride = SystemBarTheme.resolve(false, systemDark = false, webDarkOverride = true)
        val reset = SystemBarTheme.resolve(false, systemDark = false, webDarkOverride = null)
        assertEquals(SystemBarTheme.LIGHT_STATUS_BAR_COLOR, reset.statusBarColor)
        assertEquals(SystemBarTheme.DARK_STATUS_BAR_COLOR, withOverride.statusBarColor)
    }
}
