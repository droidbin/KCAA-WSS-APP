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

    private class FakeConnection(private val answer: String, private val status: Int = 200) :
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
        override fun getResponseCode() = status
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

    private fun finishReset(status: Int): Boolean =
        PortalPush.finishPendingReset(context) { _, method ->
            FakeConnection(OK, status).also {
                it.requestMethod = method
                requests.add(it)
            }
        }

    @Test
    fun pendingReset_staysUntilTheServerConfirmsTheUnregistration() {
        store.edit().putBoolean("session_reset_pending", true).putBoolean("unregistered", true).commit()

        assertFalse(finishReset(500))
        assertTrue(store.getBoolean("session_reset_pending", false))

        assertTrue(finishReset(200))
        assertFalse(store.contains("session_reset_pending"))
        // 이전에 해제한 기록이 있어도 다시 보냅니다.
        assertEquals(listOf("DELETE", "DELETE"), requests.map { it.requestMethod })

        assertTrue(finishReset(200))
        assertEquals(2, requests.size)
    }

    @Test
    fun pendingReset_doesNotBlockRegistrationOnAServerWithoutTheDeleteApi() {
        store.edit().putBoolean("session_reset_pending", true).commit()

        assertTrue(finishReset(404))
        assertFalse(store.contains("session_reset_pending"))
    }

    private companion object {
        const val OK = """{"ok":true,"configured":true}"""
    }
}
