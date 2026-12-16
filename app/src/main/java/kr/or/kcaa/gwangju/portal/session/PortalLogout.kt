package kr.or.kcaa.gwangju.portal.session

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import kr.or.kcaa.gwangju.portal.BuildConfig
import kr.or.kcaa.gwangju.portal.push.PortalPush
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 앱 설정 [로그아웃]의 서버 쪽 처리. 웹 포털 상단바 로그아웃과 같은 `POST /api/kcaa/logout` 을 호출해
 * 서버가 이 기기의 인증 기록·기기 승인(승인 대기로 되돌림)·회원/관리자 세션·푸시 허브 관리자 권한을 한꺼번에 회수하게 합니다.
 *
 * 서버 계약(gwangju-work-portal `gate.mjs`):
 * - `POST` 이고 `Origin` 헤더가 포털 origin 과 같아야 함(아니면 403)
 * - 쿠키 `kcaa_app_device`(기기), `__Host-kcaa-sid`(회원 세션), `__Host-portal-admin`(관리자)로 대상을 정함
 * - 성공 시 `{"ok":true}`
 *
 * 쿠키는 WebView 쿠키 저장소(HttpOnly 포함)에서 읽고, 기기 쿠키는 앱이 관리하는 값으로 보장합니다.
 */
object PortalLogout {

    private const val TAG = "PortalLogout"
    const val LOGOUT_PATH = "api/kcaa/logout"
    const val TIMEOUT_MS = 8_000
    const val MAX_ATTEMPTS = 2

    private val executor = Executors.newSingleThreadExecutor()

    /** 요청 결과: 서버가 회수를 확인했을 때만 [Result.SUCCESS]. */
    enum class Result { SUCCESS, FAILED }

    /** `https://host/` 같은 주소에서 `https://host` (서버가 비교하는 url.origin) 를 만듭니다. */
    fun originOf(baseUrl: String): String {
        val url = URL(baseUrl)
        val port = if (url.port == -1 || url.port == url.defaultPort) "" else ":${url.port}"
        return "${url.protocol}://${url.host}$port"
    }

    /**
     * 로그아웃 요청의 Cookie 헤더. WebView 쿠키 문자열을 그대로 쓰되,
     * 앱 기기 ID([deviceId])가 있으면 `kcaa_app_device` 를 그 값으로 확실히 한 번만 넣습니다.
     */
    fun buildCookieHeader(webViewCookies: String?, deviceId: String?): String {
        val prefix = "${PortalPush.DEVICE_COOKIE}="
        val parts = webViewCookies.orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }
            .filterNot { !deviceId.isNullOrEmpty() && it.startsWith(prefix) }
            .toMutableList()
        if (!deviceId.isNullOrEmpty()) parts.add(0, prefix + deviceId)
        return parts.joinToString("; ")
    }

    /** 2xx 이고 본문이 `{"ok":true}` 일 때만 성공으로 봅니다. */
    fun isSuccess(status: Int, body: String?): Boolean {
        if (status !in 200..299) return false
        return runCatching { JSONObject(body.orEmpty()).optBoolean("ok", false) }.getOrDefault(false)
    }

    /** 비2xx 중 다시 시도해 볼 만한 것(서버 일시 오류·요청 제한). 403 등은 재시도해도 같으므로 제외. */
    fun isRetryable(status: Int): Boolean = status == 429 || status in 500..599

    /** 백그라운드 스레드에서 실행하고 [onResult] 는 같은 백그라운드 스레드에서 호출됩니다. */
    fun logout(context: Context, onResult: (Result) -> Unit) {
        val app = context.applicationContext
        executor.execute { onResult(logoutBlocking(app)) }
    }

    private fun logoutBlocking(context: Context): Result {
        val base = BuildConfig.PORTAL_BASE_URL
        val device = if (PortalPush.isAvailable(context)) PortalPush.deviceId(context) else null
        val cookie = buildCookieHeader(CookieManager.getInstance().getCookie(base), device)
        repeat(MAX_ATTEMPTS) { attempt ->
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(base + LOGOUT_PATH).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    instanceFollowRedirects = false
                    doOutput = true
                    setFixedLengthStreamingMode(0)
                    setRequestProperty("Origin", originOf(base))
                    setRequestProperty("Cookie", cookie)
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "KCAAWssAndroid/${BuildConfig.VERSION_NAME}")
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }
                if (isSuccess(status, body)) return Result.SUCCESS
                Log.w(TAG, "server logout rejected: HTTP $status (attempt ${attempt + 1})")
                if (!isRetryable(status)) return Result.FAILED
            } catch (e: Exception) {
                Log.w(TAG, "server logout failed: ${e.javaClass.simpleName} (attempt ${attempt + 1})")
            } finally {
                connection?.disconnect()
            }
        }
        return Result.FAILED
    }
}
