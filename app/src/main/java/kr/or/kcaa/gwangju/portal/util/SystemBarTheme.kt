package kr.or.kcaa.gwangju.portal.util

import java.util.Locale

/**
 * 시스템 바(상태바·내비게이션 바) 색상·아이콘 밝기 및 설정 FAB 노출 규칙.
 * Android 프레임워크 의존성을 분리해 JVM 단위 테스트에서 직접 검증합니다.
 */
object SystemBarTheme {

    const val LIGHT_STATUS_BAR_COLOR: Int = 0xFFFFFFFF.toInt()
    const val LIGHT_NAV_BAR_COLOR: Int = 0xFFF6F7F9.toInt()
    const val DARK_STATUS_BAR_COLOR: Int = 0xFF161B22.toInt()
    const val DARK_NAV_BAR_COLOR: Int = 0xFF0D1117.toInt()

    data class Appearance(
        val statusBarColor: Int,
        val navBarColor: Int,
        val lightStatusBars: Boolean,
        val lightNavigationBars: Boolean
    )

    /** 웹 JS 브릿지(`onThemeChange`)에서 전달된 문자열을 다크모드 여부로 정규화합니다. */
    fun parseWebTheme(theme: String?): Boolean? = when (theme?.trim()?.lowercase(Locale.ROOT)) {
        "dark" -> true
        "light" -> false
        else -> null
    }

    const val STORED_LIGHT: String = "light"
    const val STORED_DARK: String = "dark"
    const val STORED_SYSTEM: String = "system"

    /**
     * `SharedPreferences`에 저장된 수동 테마(`light` | `dark` | `system`)를 복원합니다.
     * `system`·미저장·알 수 없는 값은 모두 null(OS 테마 추종)입니다.
     */
    fun parseStoredTheme(stored: String?): Boolean? = when (stored?.trim()?.lowercase(Locale.ROOT)) {
        STORED_DARK -> true
        STORED_LIGHT -> false
        else -> null
    }

    /** 수동 테마를 저장용 문자열로 변환합니다. null 은 `system`. */
    fun toStoredTheme(dark: Boolean?): String = when (dark) {
        true -> STORED_DARK
        false -> STORED_LIGHT
        null -> STORED_SYSTEM
    }

    /**
     * 현재 화면 상태(로딩/오류 오버레이 여부, OS 다크모드, 웹 테마 전달값)에 맞는
     * 상태바·내비게이션 바 색상과 아이콘 밝기를 계산합니다.
     */
    fun resolve(
        overlayShown: Boolean,
        systemDark: Boolean,
        webDarkOverride: Boolean?
    ): Appearance {
        if (overlayShown) {
            val bg = if (systemDark) DARK_NAV_BAR_COLOR else LIGHT_NAV_BAR_COLOR
            val lightIcons = !systemDark
            return Appearance(
                statusBarColor = bg,
                navBarColor = bg,
                lightStatusBars = lightIcons,
                lightNavigationBars = lightIcons
            )
        }

        val dark = webDarkOverride ?: systemDark
        return if (dark) {
            Appearance(
                statusBarColor = DARK_STATUS_BAR_COLOR,
                navBarColor = DARK_NAV_BAR_COLOR,
                lightStatusBars = false,
                lightNavigationBars = false
            )
        } else {
            Appearance(
                statusBarColor = LIGHT_STATUS_BAR_COLOR,
                navBarColor = LIGHT_NAV_BAR_COLOR,
                lightStatusBars = true,
                lightNavigationBars = true
            )
        }
    }

    const val SWIPE_REFRESH_ACCENT_LIGHT: Int = 0xFF2563EB.toInt()
    const val SWIPE_REFRESH_ACCENT_DARK: Int = 0xFF60A5FA.toInt()

    /** 당겨서 새로고침 인디케이터 색: (배경 원, 진행 색). 웹 수동 테마가 없으면 OS 테마를 따릅니다. */
    fun resolveSwipeRefresh(systemDark: Boolean, webDarkOverride: Boolean?): Pair<Int, Int> =
        if (webDarkOverride ?: systemDark) DARK_STATUS_BAR_COLOR to SWIPE_REFRESH_ACCENT_DARK
        else LIGHT_STATUS_BAR_COLOR to SWIPE_REFRESH_ACCENT_LIGHT

    /**
     * 우하단 `fabSettings` 노출 여부.
     * 포털 메인 및 모든 내부 모듈(`INTERNAL_ORIGINS`) 화면은 헤더 `.kc-actions` 내 `설정` 버튼을 사용하므로
     * `fabSettings`를 숨기고, 웹을 불러오지 못한 오류 화면에서만 보조 수단으로 표시합니다.
     */
    fun shouldShowSettingsFab(
        loadingShown: Boolean,
        keyboardVisible: Boolean,
        errorShown: Boolean
    ): Boolean = !loadingShown && !keyboardVisible && errorShown
}
