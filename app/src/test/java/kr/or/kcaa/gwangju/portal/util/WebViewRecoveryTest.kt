package kr.or.kcaa.gwangju.portal.util

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 오프라인/오류 화면에서 다시 시도할 주소 선택(안전한 URL 검증) 테스트. */
@RunWith(RobolectricTestRunner::class)
class WebViewRecoveryTest {

    private val base = "https://gwangju-work-portal.pages.dev/"

    @Test
    fun recoveryUrl_keepsTrustedFailedUrl() {
        val failed = "https://gwangju-orders-migration.pages.dev/list?page=2"
        assertEquals(failed, PortalHosts.recoveryUrl(failed, base))
    }

    @Test
    fun recoveryUrl_fallsBackToBaseWhenMissing() {
        assertEquals(base, PortalHosts.recoveryUrl(null, base))
        assertEquals(base, PortalHosts.recoveryUrl("", base))
        assertEquals(base, PortalHosts.recoveryUrl("   ", base))
    }

    @Test
    fun recoveryUrl_neverRetriesUntrustedOrMalformedUrls() {
        listOf(
            "about:blank",
            "http://gwangju-work-portal.pages.dev/",
            "https://attacker.test/",
            "https://gwangju-work-portal.pages.dev.attacker.test/",
            "javascript:alert(1)",
            "file:///sdcard/a.html",
            "intent://x#Intent;end",
            "not a url"
        ).forEach { assertEquals(it, base, PortalHosts.recoveryUrl(it, base)) }
    }
}
