package kr.or.kcaa.gwangju.portal.util

import android.net.Uri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 호스트 허용 목록 우회 시도(스킴·서브도메인·사용자 정보·포트·유니코드 등) 회귀 테스트. */
@RunWith(RobolectricTestRunner::class)
class PortalHostsEdgeCaseTest {

    @Test
    fun isTrusted_rejectsSchemeAndHostBypassAttempts() {
        listOf(
            "ftp://gwangju-work-portal.pages.dev/",
            "file:///sdcard/a.html",
            "content://gwangju-work-portal.pages.dev/x",
            "intent://gwangju-work-portal.pages.dev/#Intent;scheme=https;end",
            "about:blank",
            "data:text/html,<script>1</script>",
            "https://sub.gwangju-work-portal.pages.dev/",
            "https://gwangju-work-portal.pages.dev.attacker.test/",
            "https://attacker.test/?u=https://gwangju-work-portal.pages.dev/",
            "https://attacker.test#@gwangju-work-portal.pages.dev/",
            "https://gwangju%2Dwork%2Dportal.pages.dev@attacker.test/",
            "https://pages.dev/",
            "https:///gwangju-work-portal.pages.dev/",
            "  ",
            "//gwangju-work-portal.pages.dev/"
        ).forEach { assertFalse(it, PortalHosts.isTrusted(it)) }
        // 백슬래시는 Android Uri·Chromium 모두 호스트 뒤 경로로 해석(호스트 = 포털)하므로 우회가 아니다.
        assertTrue(PortalHosts.isTrusted("https://gwangju-work-portal.pages.dev\\@attacker.test/"))
        assertFalse(PortalHosts.isTrusted(null as Uri?))
        assertFalse(PortalHosts.isTrusted(null as String?))
    }

    @Test
    fun isTrusted_everyListedHostIsHttpsOnly() {
        PortalHosts.hosts.forEach { host ->
            assertTrue(host, PortalHosts.isTrusted("https://$host/path?q=1#h"))
            assertFalse(host, PortalHosts.isTrusted("http://$host/"))
        }
    }

    @Test
    fun hosts_areExactPagesDevProjects() {
        assertTrue(PortalHosts.hosts.isNotEmpty())
        PortalHosts.hosts.forEach { assertTrue(it, Regex("^gwangju-[a-z-]+\\.pages\\.dev$").matches(it)) }
    }

    @Test
    fun isNotificationTarget_isSubsetOfTrusted_andRejectsBypass() {
        assertTrue(PortalHosts.isNotificationTarget("https://gwangju-inventory.pages.dev/inbound"))
        assertFalse(PortalHosts.isNotificationTarget("http://gwangju-inventory.pages.dev/"))
        assertFalse(PortalHosts.isNotificationTarget("https://gwangju-training-migration.pages.dev/"))
        assertFalse(PortalHosts.isNotificationTarget("javascript:alert(1)"))
        assertFalse(PortalHosts.isNotificationTarget("https://gwangju-inventory.pages.dev@attacker.test/"))
        assertFalse(PortalHosts.isNotificationTarget("   "))
    }

    @Test
    fun isSmbAdminTarget_rejectsEncodedTraversalAndOddInputs() {
        val base = "https://smb.kcookart8.dpdns.org"
        listOf(
            "$base/admin-web",
            "$base/admin-web/%2E%2E/x",
            "$base/admin-webx/",
            "$base/ADMIN-WEB/",
            "$base:80/admin-web/",
            "https://SMB.KCOOKART8.DPDNS.ORG.evil.test/admin-web/",
            "javascript:alert(1)",
            ""
        ).forEach { assertFalse(it, PortalHosts.isSmbAdminTarget(it)) }
        assertFalse(PortalHosts.isSmbAdminTarget(null))
        // 호스트 대소문자는 무시
        assertTrue(PortalHosts.isSmbAdminTarget("https://SMB.KCOOKART8.DPDNS.ORG/admin-web/x"))
    }
}
