package kr.or.kcaa.gwangju.portal.util

import android.net.Uri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PortalHostsTest {

    @Test
    fun isTrusted_acceptsOnlyHttpsPortalHosts() {
        assertTrue(PortalHosts.isTrusted("https://gwangju-work-portal.pages.dev/"))
        assertTrue(PortalHosts.isTrusted("HTTPS://GWANGJU-HR-MIGRATION.pages.dev/hr"))

        listOf(
            null,
            "",
            "http://gwangju-work-portal.pages.dev/",
            "https://gwangju-work-portal.pages.dev.evil.example/",
            "https://evil.example/https://gwangju-work-portal.pages.dev/",
            "https://gwangju-work-portal.pages.dev@evil.example/",
            "javascript:alert(1)"
        ).forEach { assertFalse("$it", PortalHosts.isTrusted(it)) }
    }

    @Test
    fun isNotificationTarget_excludesTrustedHostsThatNeverSendPushes() {
        assertTrue(PortalHosts.isNotificationTarget("https://gwangju-orders-migration.pages.dev/orders"))
        assertFalse(PortalHosts.isNotificationTarget("https://gwangju-hr-migration.pages.dev/hr"))
        assertFalse(PortalHosts.isNotificationTarget("https://evil.example/"))
        assertFalse(PortalHosts.isNotificationTarget(null))
    }

    @Test
    fun isSmbAdminTarget_acceptsOnlyTheAdminWebPath() {
        val base = "https://smb.kcookart8.dpdns.org"
        assertTrue(PortalHosts.isSmbAdminTarget("$base/admin-web/"))
        assertTrue(PortalHosts.isSmbAdminTarget("$base:443/admin-web/#requests"))

        listOf(
            "http://smb.kcookart8.dpdns.org/admin-web/",
            "$base:8443/admin-web/",
            "$base/admin-web/?next=1",
            "$base/admin-web/../secret",
            "$base/admin-web/%2e%2e/secret",
            "$base/other/",
            "https://user@smb.kcookart8.dpdns.org/admin-web/",
            "https://smb.kcookart8.dpdns.org.evil.example/admin-web/"
        ).forEach { assertFalse(it, PortalHosts.isSmbAdminTarget(it)) }
        // 외부 브라우저 전용: WebView 신뢰 목록에는 없어야 합니다.
        assertFalse(PortalHosts.isTrusted("$base/admin-web/"))
    }

    /** 이전한 구 호스트는 더 이상 열지 않습니다. */
    @Test
    fun isSmbAdminTarget_rejectsTheRetiredHost() {
        assertFalse(PortalHosts.isSmbAdminTarget("https://kcaa-smb-admin.blofinder.com/admin-web/"))
    }

    @Test
    fun blobIsTrustedOnlyWhenItsOriginIsAPortalHost() {
        assertTrue(BlobFileOpener.isTrustedBlob(Uri.parse("blob:https://gwangju-work-portal.pages.dev/1-2")))
        assertFalse(BlobFileOpener.isTrustedBlob(Uri.parse("blob:https://evil.example/1-2")))
        assertFalse(BlobFileOpener.isTrustedBlob(Uri.parse("https://gwangju-work-portal.pages.dev/a.pdf")))
        assertFalse(BlobFileOpener.isTrustedBlob(null))
    }

    /** 딥링크로 받는 도메인이 신뢰 목록에서 빠지면 링크를 눌러도 홈만 열립니다. */
    @Test
    fun everyManifestDeepLinkHostIsTrusted() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val hosts = Regex("android:host=\"([^\"]+)\"").findAll(manifest).map { it.groupValues[1] }.toList()
        assertTrue(hosts.isNotEmpty())
        hosts.forEach { assertTrue(it, PortalHosts.isTrusted("https://$it/")) }
    }
}
