package kr.or.kcaa.gwangju.portal.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PortalLogoutTest {

    @Test
    fun originOf_dropsPathAndDefaultPort() {
        assertEquals("https://gwangju-work-portal.pages.dev", PortalLogout.originOf("https://gwangju-work-portal.pages.dev/"))
        assertEquals("https://a.example", PortalLogout.originOf("https://a.example:443/x"))
        assertEquals("https://a.example:8443", PortalLogout.originOf("https://a.example:8443/"))
    }

    @Test
    fun cookieHeader_keepsSessionCookiesAndForcesAppDevice() {
        val header = PortalLogout.buildCookieHeader(
            "__Host-kcaa-sid=abc; kcaa_app_device=old; __Host-portal-admin=xyz",
            "dev123"
        )
        assertEquals("kcaa_app_device=dev123; __Host-kcaa-sid=abc; __Host-portal-admin=xyz", header)
    }

    @Test
    fun cookieHeader_addsDeviceWhenWebViewHasNoCookies() {
        assertEquals("kcaa_app_device=dev123", PortalLogout.buildCookieHeader(null, "dev123"))
    }

    @Test
    fun cookieHeader_withoutDeviceIdKeepsWebViewCookies() {
        assertEquals("kcaa_app_device=w; a=b", PortalLogout.buildCookieHeader("kcaa_app_device=w; a=b", null))
        assertEquals("", PortalLogout.buildCookieHeader(null, null))
    }

    @Test
    fun isSuccess_requiresOkTrueAnd2xx() {
        assertTrue(PortalLogout.isSuccess(200, "{\"ok\":true}"))
        assertFalse(PortalLogout.isSuccess(200, "{\"ok\":false}"))
        assertFalse(PortalLogout.isSuccess(200, "<html>"))
        assertFalse(PortalLogout.isSuccess(200, null))
        assertFalse(PortalLogout.isSuccess(403, "{\"error\":\"x\"}"))
        assertFalse(PortalLogout.isSuccess(302, "{\"ok\":true}"))
    }

    @Test
    fun isRetryable_onlyTransientStatuses() {
        assertTrue(PortalLogout.isRetryable(503))
        assertTrue(PortalLogout.isRetryable(429))
        assertFalse(PortalLogout.isRetryable(403))
        assertFalse(PortalLogout.isRetryable(404))
    }
}
