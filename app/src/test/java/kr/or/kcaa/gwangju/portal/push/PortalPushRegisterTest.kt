package kr.or.kcaa.gwangju.portal.push

import android.content.Context
import android.webkit.CookieManager
import androidx.test.core.app.ApplicationProvider
import kr.or.kcaa.gwangju.portal.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** `POST /api/push/device` 의 쿠키 첨부와 등록 기록(7일 캐시) 처리. 실제 서버에는 접속하지 않습니다. */
@RunWith(RobolectricTestRunner::class)
class PortalPushRegisterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = context.getSharedPreferences("portal_push_prefs", Context.MODE_PRIVATE)
    private val requests = mutableListOf<FakeConnection>()

    private class FakeConnection(private val answer: String) :
        HttpURLConnection(URL("https://portal.invalid/")) {
        val headers = mutableMapOf<String, String>()
        override fun setRequestProperty(key: String, value: String) {
            headers[key] = value
        }
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = answer.byteInputStream()
        override fun getResponseCode() = 200
    }

    private fun register(answer: String = OK): Boolean =
        PortalPush.register(context, "fcm-token-0123456789abcdef") { _, method ->
            FakeConnection(answer).also {
                it.requestMethod = method
                requests.add(it)
            }
        }

    private fun assertNotCached() {
        assertFalse(store.contains("sync_hash"))
        assertFalse(store.contains("sync_at"))
    }

    @Test
    fun post_sendsTheWebViewSessionCookiesAndTheAppDeviceId() {
        val cookies = CookieManager.getInstance()
        cookies.setCookie(BuildConfig.PORTAL_BASE_URL, "__Host-kcaa-sid=member; Path=/; Secure")
        cookies.setCookie(BuildConfig.PORTAL_BASE_URL, "__Host-portal-admin=admin; Path=/; Secure")

        register()

        val request = requests.single()
        assertEquals("POST", request.requestMethod)
        assertFalse(request.instanceFollowRedirects)
        val sent = request.headers.getValue("Cookie").split("; ")
        assertTrue("__Host-kcaa-sid=member" in sent)
        assertTrue("__Host-portal-admin=admin" in sent)
        assertTrue("kcaa_app_device=${PortalPush.deviceId(context)}" in sent)
    }

    @Test
    fun deferredAnswer_isNotCachedAndTheNextSyncPostsAgain() {
        assertTrue(register("""{"ok":true,"deferred":true}"""))
        assertNotCached()

        register()
        assertEquals(listOf("POST", "POST"), requests.map { it.requestMethod })
    }

    @Test
    fun registeredFalse_isNotCached() {
        register("""{"ok":true,"registered":false}""")
        assertNotCached()
    }

    @Test
    fun deferredAnswer_clearsAnEarlierRecord() {
        register()
        store.edit().remove("sync_schema").commit()

        register("""{"ok":true,"deferred":true}""")

        assertNotCached()
    }

    @Test
    fun storedAnswer_isCachedAndNotPostedAgain() {
        assertTrue(register("""{"ok":true,"deferred":false,"configured":true}"""))
        assertTrue(store.contains("sync_hash"))
        assertTrue(store.getLong("sync_at", 0L) > 0L)
        assertEquals(2, store.getInt("sync_schema", 0))

        assertTrue(register())
        assertEquals(1, requests.size)
    }

    @Test
    fun recordWithoutTheCurrentSchema_isRegisteredAgain() {
        register()
        // 1.12.6 이하가 남긴 기록: 내용 해시와 시각은 최신이지만 형식 표시가 없습니다.
        store.edit().remove("sync_schema").commit()

        register()

        assertEquals(listOf("POST", "POST"), requests.map { it.requestMethod })
        assertEquals(2, store.getInt("sync_schema", 0))
    }

    private companion object {
        const val OK = """{"ok":true,"configured":true}"""
    }
}
