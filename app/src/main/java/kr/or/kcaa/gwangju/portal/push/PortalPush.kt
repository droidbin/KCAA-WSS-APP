package kr.or.kcaa.gwangju.portal.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kr.or.kcaa.gwangju.portal.BuildConfig
import kr.or.kcaa.gwangju.portal.R
import kr.or.kcaa.gwangju.portal.session.PortalLogout
import kr.or.kcaa.gwangju.portal.util.PortalHosts
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * 네이티브 푸시(FCM) 공통 처리. 서버 계약은 포털 알림 허브(`/api/push/device`, `/api/push/preferences`)를 따릅니다.
 *
 * - 기기 식별자(deviceId): 앱이 만든 무작위 값. 포털 계열 도메인에 쿠키([DEVICE_COOKIE])로 심어,
 *   서버가 "이 기기에서 낸 발주·업무요청·증명서 수정요청"과 "관리자 로그인한 기기"를 알 수 있게 합니다.
 *   서버는 해시만 저장하므로 원문을 로그에 남기지 않습니다.
 * - FCM 토큰과 알림 종류별 수신 설정은 포털 `/api/push/device` 에 등록합니다.
 * - 서버에 기기가 남아 있는지, 관리자 역할이 유지되는지는 `/api/push/preferences`(GET)로 확인합니다.
 * - `app/google-services.json` 없이 빌드하면 Firebase 가 초기화되지 않으며, 이때 푸시는 꺼진 상태로 동작합니다.
 */
object PortalPush {

    const val DEVICE_COOKIE = "kcaa_app_device"

    /** 알림 채널: 공지 / 발주 / 업무요청 / 증명서 / 관리자 */
    const val CHANNEL_NOTICE = "kcaa_notice"
    private const val CHANNEL_ORDER = "kcaa_order"
    private const val CHANNEL_SUPPORT = "kcaa_support"
    private const val CHANNEL_CERTIFICATE = "kcaa_certificate"
    private const val CHANNEL_ADMIN = "kcaa_admin"

    /** v1.5.0 까지 쓰던 단일 채널 (채널을 나누면서 삭제) */
    private const val LEGACY_CHANNEL_ID = "kcaa_portal_notice_channel"

    private const val TYPE_NOTICE = "notice"

    /** 권한 계층: 일반직원 < 일반관리자 < 통합관리자 */
    private val ROLE_LEVEL = mapOf("staff" to 0, "admin" to 1, "super_admin" to 2)
    private const val DEFAULT_ROLE = "staff"

    /**
     * 알림 종류와 그 설정을 다룰 수 있는 최소 권한 (portal_custom.js 의 PUSH_SECTIONS 와 같은 값).
     * 공지 / 발주 처리상태 / 업무요청 답변 / 증명서 수정요청 결과 / 새 발주 접수 / 새 증명서 수정요청 / 재고 입·출고 / 새 기기 승인 요청 / SMB Manager 요청(통합 관리자 전용) / 운영 감시(통합 관리자 전용) / 로그인 만료 안내
     * (서버 응답의 adminKinds 는 읽지 않고 이 표와 기기에서 확인한 권한으로 정하므로, 모르는 종류는 무시됩니다.)
     */
    private val TYPE_MIN_ROLE = linkedMapOf(
        TYPE_NOTICE to "staff",
        "order" to "staff",
        "support" to "staff",
        "certificate" to "staff",
        "orderAdmin" to "admin",
        "certificateAdmin" to "super_admin",
        "inventoryAdmin" to "admin",
        "deviceAdmin" to "admin",
        "smbAdmin" to "super_admin",
        "opsAdmin" to "super_admin",
        "session" to "staff"
    )

    private val TYPE_CHANNEL = mapOf(
        TYPE_NOTICE to CHANNEL_NOTICE,
        "order" to CHANNEL_ORDER,
        "support" to CHANNEL_SUPPORT,
        "certificate" to CHANNEL_CERTIFICATE,
        "orderAdmin" to CHANNEL_ADMIN,
        "certificateAdmin" to CHANNEL_ADMIN,
        "inventoryAdmin" to CHANNEL_ADMIN,
        "deviceAdmin" to CHANNEL_ADMIN,
        "smbAdmin" to CHANNEL_ADMIN,
        "opsAdmin" to CHANNEL_ADMIN,
        "session" to CHANNEL_NOTICE
    )

    val TYPES: List<String> = TYPE_MIN_ROLE.keys.toList()

    fun hasPermission(userRole: String, requiredRole: String): Boolean =
        (ROLE_LEVEL[userRole] ?: 0) >= (ROLE_LEVEL[requiredRole] ?: Int.MAX_VALUE)

    private const val TAG = "PortalPush"
    private const val PREFS = "portal_push_prefs"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_TOKEN = "fcm_token"
    private const val KEY_SYNC_HASH = "sync_hash"
    private const val KEY_SYNC_AT = "sync_at"
    private const val KEY_SYNC_SCHEMA = "sync_schema"
    /** 등록 기록 형식. 1.12.6 이하는 서버가 저장하지 않은(deferred) 응답도 기록했으므로 이 값이 다르면 다시 등록합니다. */
    private const val SYNC_SCHEMA = 2
    private const val KEY_SERVER_READY = "server_ready"
    private const val KEY_ROLE = "role"
    private const val KEY_TYPE_PREFIX = "type_"
    private const val KEY_STATE_AT = "server_state_at"
    private const val KEY_RETRY_AT = "register_retry_at"
    private const val KEY_UNREGISTERED = "unregistered"
    /** 로그아웃·세션 정리 뒤 서버 기기 등록 해제가 아직 확인되지 않음. 해제되기 전에는 새로 등록하지 않습니다. */
    private const val KEY_RESET_PENDING = "session_reset_pending"
    private const val KEY_REGISTER_ERROR = "register_error"
    private const val RESYNC_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000
    private const val STATE_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val RATE_LIMIT_WAIT_MS = 10L * 60 * 1000
    private const val REGISTER_PATH = "api/push/device"
    private const val STATE_PATH = "api/push/preferences"
    private const val VERIFY_PATH = "api/app/verification"
    private const val KEY_VERIFY = "verify_state"
    private const val KEY_VERIFY_NAME = "verify_name"
    private const val VERIFY_MIN_INTERVAL_MS = 30_000L

    /** 등록 오류 표시값: 기기 수 한도(503) / 요청 제한(429) */
    private const val ERROR_LIMIT = "limit"
    private const val ERROR_BUSY = "busy"

    private val executor = Executors.newSingleThreadExecutor()

    /** 권한·등록 상태가 바뀌었을 때 호출됩니다. (호출 스레드는 정해져 있지 않음) */
    @Volatile
    var stateListener: (() -> Unit)? = null

    private fun notifyStateChanged() {
        stateListener?.invoke()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Firebase 설정(google-services.json)이 포함된 빌드인지 여부 */
    fun isAvailable(context: Context): Boolean = try {
        FirebaseApp.getApps(context.applicationContext).isNotEmpty()
    } catch (e: Exception) {
        false
    }

    /** 알림 종류에 맞는 채널. 모르는 종류는 공지 채널로 표시합니다. */
    fun channelFor(type: String): String = TYPE_CHANNEL[type] ?: CHANNEL_NOTICE

    /** 수신 설정을 따를 알림 종류. 모르는 종류는 공지 설정을 따릅니다. */
    fun settingTypeFor(type: String): String = if (type in TYPE_MIN_ROLE) type else TYPE_NOTICE

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = listOf(
            Triple(CHANNEL_NOTICE, R.string.notif_channel_notice, R.string.notif_channel_notice_desc),
            Triple(CHANNEL_ORDER, R.string.notif_channel_order, R.string.notif_channel_order_desc),
            Triple(CHANNEL_SUPPORT, R.string.notif_channel_support, R.string.notif_channel_support_desc),
            Triple(CHANNEL_CERTIFICATE, R.string.notif_channel_certificate, R.string.notif_channel_certificate_desc),
            Triple(CHANNEL_ADMIN, R.string.notif_channel_admin, R.string.notif_channel_admin_desc)
        )
        channels.forEach { (id, name, description) ->
            manager.createNotificationChannel(
                NotificationChannel(id, context.getString(name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    this.description = context.getString(description)
                }
            )
        }
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
    }

    @Synchronized
    fun deviceId(context: Context): String {
        val store = prefs(context)
        store.getString(KEY_DEVICE_ID, null)?.let { return it }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val id = bytes.joinToString("") { "%02x".format(it) }
        store.edit().putString(KEY_DEVICE_ID, id).apply()
        return id
    }

    /** 포털 계열 도메인에 기기 식별 쿠키를 심습니다. (쿠키 정리 후에도 다시 호출) */
    fun applyDeviceCookie(context: Context) {
        if (!isAvailable(context)) return
        val cookie = "$DEVICE_COOKIE=${deviceId(context)}; Path=/; Max-Age=31536000; Secure; HttpOnly; SameSite=Lax"
        val manager = CookieManager.getInstance()
        PortalHosts.hosts.forEach { host -> manager.setCookie("https://$host", cookie) }
        manager.flush()
    }

    /**
     * 포털 기기 승인 화면이 기기를 구분하는 값: SHA-256(kcaa_app_device 쿠키 값)의 앞 8자리(16진수 소문자).
     * 원문 ID는 화면·로그에 노출하지 않습니다.
     */
    fun deviceIdShort(context: Context): String =
        MessageDigest.getInstance("SHA-256")
            .digest(deviceId(context).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(8)

    fun isTypeEnabled(context: Context, type: String): Boolean =
        prefs(context).getBoolean(KEY_TYPE_PREFIX + type, true)

    /** 이 기기 사용자의 권한. 포털 관리자 세션으로 확인하며, 세션이 끝나도 서버가 관리자 역할을 유지하는 동안은 남습니다. */
    fun role(context: Context): String =
        prefs(context).getString(KEY_ROLE, DEFAULT_ROLE)?.takeIf { it in ROLE_LEVEL } ?: DEFAULT_ROLE

    /**
     * 설정 화면이 포털 관리자 세션으로 확인한 권한을 알려 줍니다.
     * 관리자였던 기기가 일반직원으로 확인되면(세션 만료 또는 로그아웃) 서버에 관리자 역할이 남아 있는지 물어,
     * 남아 있으면(로그인 후 30일) 관리자 알림 설정을 유지하고 로그아웃으로 해제됐으면 일반직원으로 내립니다.
     */
    fun setRole(context: Context, role: String) {
        val appContext = context.applicationContext
        val current = role(appContext)
        if (role !in ROLE_LEVEL || role == current) return
        if (role != DEFAULT_ROLE) {
            prefs(appContext).edit().putString(KEY_ROLE, role).apply()
            sync(appContext) { notifyStateChanged() }
            return
        }
        executor.execute {
            // 서버 확인에 실패하면(오프라인 등) 권한을 그대로 두고, 서버가 관리자가 아니라고 답했을 때만 내립니다.
            val state = fetchServerState(appContext)
            if (state == null) {
                notifyStateChanged()
            } else if (state.optBoolean("admin", false)) {
                applyServerRole(appContext, state)
                notifyStateChanged()
            } else {
                prefs(appContext).edit().putString(KEY_ROLE, DEFAULT_ROLE).apply()
                sync(appContext) { notifyStateChanged() }
            }
        }
    }

    /**
     * 로그아웃·[캐시·세션 정리] 때 호출합니다. 이 기기의 권한을 일반직원으로 바로 내리고 서버 푸시 등록을 해제합니다.
     * 기기 ID 는 포털 기기 승인에 쓰이므로 바꾸지 않습니다. 해제에 실패하면(오프라인 등) 다음 동기화에서 다시 시도합니다.
     */
    fun onSessionCleared(context: Context) {
        val appContext = context.applicationContext
        val store = prefs(appContext)
        val reset = store.edit().putString(KEY_ROLE, DEFAULT_ROLE).remove(KEY_SYNC_HASH).remove(KEY_SYNC_AT)
        if (isAvailable(appContext)) reset.putBoolean(KEY_RESET_PENDING, true)
        reset.apply()
        executor.execute {
            // 앞서 대기하던 서버 확인이 관리자 역할을 되살렸을 수 있어 같은 실행 순서에서 한 번 더 내립니다.
            store.edit().putString(KEY_ROLE, DEFAULT_ROLE).apply()
            finishPendingReset(appContext)
            notifyStateChanged()
        }
    }

    /** 앱 시작 때 호출해, 오프라인 등으로 끝내지 못한 등록 해제를 마저 합니다. */
    fun retryPendingReset(context: Context) {
        val appContext = context.applicationContext
        if (!prefs(appContext).getBoolean(KEY_RESET_PENDING, false)) return
        executor.execute { finishPendingReset(appContext) }
    }

    /** 대기 중인 해제가 없거나 방금 끝냈으면 true. (네트워크를 쓰므로 백그라운드에서 호출) */
    internal fun finishPendingReset(
        context: Context,
        connect: (String, String) -> HttpURLConnection = ::open
    ): Boolean {
        val store = prefs(context)
        if (!store.getBoolean(KEY_RESET_PENDING, false)) return true
        if (!unregister(context, force = true, connect = connect)) return false
        store.edit().remove(KEY_RESET_PENDING).apply()
        return true
    }

    /**
     * 받은 알림을 표시할지 여부. 수신 설정이 켜져 있고 현재 권한으로 다룰 수 있는 종류여야 합니다.
     * (서버 해제 전에 도착한 관리자 알림이 로그아웃한 기기에 뜨지 않게 합니다.)
     */
    fun shouldDisplay(context: Context, type: String): Boolean {
        val setting = settingTypeFor(type)
        return isTypeEnabled(context, setting) && setting in permittedTypes(context)
    }

    /** 서버가 알려 준 관리자 역할(`unified`/`reader`)로 이 기기의 권한을 맞춥니다. 모르는 값은 무시합니다. */
    private fun applyServerRole(context: Context, state: JSONObject) {
        val mapped = when (state.optString("role")) {
            "unified" -> "super_admin"
            "reader" -> "admin"
            else -> return
        }
        if (mapped != role(context)) prefs(context).edit().putString(KEY_ROLE, mapped).apply()
    }

    /** 현재 권한으로 다룰 수 있는 알림 종류 */
    fun permittedTypes(context: Context): List<String> {
        val userRole = role(context)
        return TYPES.filter { type -> hasPermission(userRole, TYPE_MIN_ROLE.getValue(type)) }
    }

    /**
     * 알림 종류별 수신 설정을 바꾸고 포털에 저장합니다.
     * 저장에 실패하면 이전 값으로 되돌리고 [onResult] 에 false 를 전달합니다. (호출 스레드는 정해져 있지 않음)
     */
    fun setTypeEnabled(context: Context, type: String, enabled: Boolean, onResult: (Boolean) -> Unit = {}) {
        if (type !in permittedTypes(context)) {
            onResult(false)
            return
        }
        val previous = isTypeEnabled(context, type)
        prefs(context).edit().putBoolean(KEY_TYPE_PREFIX + type, enabled).apply()
        sync(context) { saved ->
            if (!saved) prefs(context).edit().putBoolean(KEY_TYPE_PREFIX + type, previous).apply()
            onResult(saved)
        }
    }

    /** 설정 화면에 표시할 상태(JSON 문자열). 권한 밖의 알림 종류는 넣지 않습니다. */
    fun stateJson(context: Context): String = JSONObject().apply {
        val store = prefs(context)
        put("supported", isAvailable(context))
        // 마지막 기기 등록 때 서버가 알림 발송 준비가 되어 있었는지 여부
        put("serverReady", store.getBoolean(KEY_SERVER_READY, true))
        // 마지막 기기 등록이 막힌 이유: "limit"(기기 수 한도) / "busy"(요청 제한) / ""(없음)
        put("registerError", store.getString(KEY_REGISTER_ERROR, "").orEmpty())
        put("role", role(context))
        put("types", JSONObject().apply {
            permittedTypes(context).forEach { type -> put(type, isTypeEnabled(context, type)) }
        })
    }.toString()

    fun onNewToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_TOKEN, token).apply()
        sync(context)
    }

    /** 토큰·수신 설정을 포털에 등록합니다. 내용이 같고 최근에 등록했으면 건너뜁니다. */
    fun sync(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        val appContext = context.applicationContext
        if (!isAvailable(appContext)) {
            onResult?.invoke(false)
            return
        }
        // 기기 알림이 꺼져 있으면 서버 등록을 해제합니다. 다시 켜면 아래에서 새로 등록합니다.
        if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
            executor.execute { onResult?.invoke(finishPendingReset(appContext) && unregister(appContext)) }
            return
        }
        try {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    if (token.isNullOrBlank()) {
                        onResult?.invoke(false)
                    } else {
                        prefs(appContext).edit().putString(KEY_TOKEN, token).apply()
                        executor.execute {
                            val saved = finishPendingReset(appContext) && register(appContext, token)
                            onResult?.invoke(saved)
                        }
                    }
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "token unavailable: ${error.message}")
                    onResult?.invoke(false)
                }
        } catch (e: Exception) {
            Log.w(TAG, "sync skipped: ${e.message}")
            onResult?.invoke(false)
        }
    }

    private fun open(path: String, method: String): HttpURLConnection =
        (URL(BuildConfig.PORTAL_BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "KCAAWssAndroid/${BuildConfig.VERSION_NAME}")
        }

    /**
     * 서버에 저장된 이 기기의 상태(`{device, kind, admin, types}`)를 읽습니다. 읽지 못하면 null.
     * 서버가 기기를 지웠으면(FCM 토큰 만료 등) `{"device": false}` 가 옵니다.
     */
    private fun fetchServerState(
        context: Context,
        connect: (String, String) -> HttpURLConnection = ::open
    ): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = connect(STATE_PATH, "GET").apply {
                setRequestProperty("Cookie", "$DEVICE_COOKIE=${deviceId(context)}")
            }
            if (connection.responseCode !in 200..299) return null
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } catch (e: Exception) {
            Log.w(TAG, "device state unavailable: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** 포털 성명·이메일 인증 상태. 표시용이며 서버가 지원하지 않거나 읽지 못하면 null(행 숨김). */
    fun verificationLabel(context: Context): String? {
        val store = prefs(context)
        return when (store.getString(KEY_VERIFY, null)) {
            "yes" -> "인증됨" + store.getString(KEY_VERIFY_NAME, "").orEmpty().let { if (it.isBlank()) "" else ": $it" }
            "no" -> "미인증"
            else -> null
        }
    }

    /**
     * `GET /api/app/verification` → `{verified, name?}` 를 읽어 저장합니다. 값이 바뀌면 설정 화면을 갱신합니다.
     * 404 등 미지원이면 저장값을 지워 행을 숨깁니다. 설정 화면이 열릴 때마다 호출되므로 30초 안에는 다시 읽지 않습니다.
     */
    fun refreshVerification(context: Context) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastVerifyAt < VERIFY_MIN_INTERVAL_MS) return
        lastVerifyAt = now
        executor.execute {
            var connection: HttpURLConnection? = null
            var status: String? = null
            var name = ""
            try {
                connection = open(VERIFY_PATH, "GET").apply {
                    setRequestProperty("Cookie", "$DEVICE_COOKIE=${deviceId(appContext)}")
                }
                if (connection.responseCode in 200..299) {
                    val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                    status = if (json.optBoolean("verified", false)) "yes" else "no"
                    name = json.optString("name", "")
                } else if (connection.responseCode != 404) {
                    return@execute // 일시 오류는 기존 값을 유지
                }
            } catch (e: Exception) {
                Log.w(TAG, "verification state unavailable: ${e.message}")
                return@execute
            } finally {
                connection?.disconnect()
            }
            val store = prefs(appContext)
            if (store.getString(KEY_VERIFY, null) == status && store.getString(KEY_VERIFY_NAME, "") == name) return@execute
            store.edit().apply {
                if (status == null) remove(KEY_VERIFY) else putString(KEY_VERIFY, status)
                putString(KEY_VERIFY_NAME, name)
            }.apply()
            notifyStateChanged()
        }
    }

    @Volatile
    private var lastVerifyAt = 0L

    /**
     * 서버의 이 앱 기기 등록을 해제합니다. (`DELETE /api/push/device`, 기기 쿠키 또는 본문 deviceId 로 식별)
     * 이미 해제했으면 다시 보내지 않습니다. 해제하면 다음 등록이 반드시 서버로 가도록 등록 기록을 지웁니다.
     * 해제 API가 없는 서버(404/405)이면 등록 기록을 그대로 두고, 서버가 `notificationsEnabled` 로 발송을 거릅니다.
     */
    private fun unregister(
        context: Context,
        force: Boolean = false,
        connect: (String, String) -> HttpURLConnection = ::open
    ): Boolean {
        val store = prefs(context)
        if (!force && store.getBoolean(KEY_UNREGISTERED, false)) return true
        var connection: HttpURLConnection? = null
        return try {
            connection = connect(REGISTER_PATH, "DELETE").apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            connection.outputStream.use {
                it.write(JSONObject().put("deviceId", deviceId(context)).toString().toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            if (status in 200..299) {
                store.edit().putBoolean(KEY_UNREGISTERED, true).remove(KEY_SYNC_HASH).remove(KEY_SYNC_AT).apply()
                true
            } else {
                Log.w(TAG, "device unregistration failed: HTTP $status")
                // 해제 API 가 없는 서버라면 다시 시도해도 같으므로, 세션 정리 뒤의 새 등록을 막지 않습니다.
                force && (status == 404 || status == 405)
            }
        } catch (e: Exception) {
            Log.w(TAG, "device unregistration failed: ${e.message}")
            false
        } finally {
            connection?.disconnect()
        }
    }

    private fun setRegisterError(context: Context, error: String) {
        val store = prefs(context)
        if (store.getString(KEY_REGISTER_ERROR, "") == error) return
        store.edit().putString(KEY_REGISTER_ERROR, error).apply()
        notifyStateChanged()
    }

    /**
     * 포털에 저장되었거나 이미 같은 내용이 저장되어 있으면 true.
     * 서버가 저장을 미룬 경우(`deferred`)도 true 이지만(수신 설정은 다음 등록 때 함께 보냅니다) 등록 완료로 기록하지 않습니다.
     */
    internal fun register(
        context: Context,
        token: String,
        connect: (String, String) -> HttpURLConnection = ::open
    ): Boolean {
        val payload = JSONObject().apply {
            put("deviceId", deviceId(context))
            put("token", token)
            put("platform", "android")
            put("appVersion", BuildConfig.VERSION_NAME)
            put("notificationsEnabled", NotificationManagerCompat.from(context).areNotificationsEnabled())
            // 권한 밖의 알림 종류는 보내지 않습니다.
            put("types", JSONObject().apply {
                permittedTypes(context).forEach { type -> put(type, isTypeEnabled(context, type)) }
            })
        }.toString()

        val hash = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val store = prefs(context)
        val now = System.currentTimeMillis()
        val recentlySynced = now - store.getLong(KEY_SYNC_AT, 0L) < RESYNC_INTERVAL_MS
        val currentSchema = store.getInt(KEY_SYNC_SCHEMA, 0) == SYNC_SCHEMA
        if (currentSchema && hash == store.getString(KEY_SYNC_HASH, null) && recentlySynced) {
            // 같은 내용이 등록되어 있어도, 서버가 기기를 지웠으면 다시 등록합니다. (가끔만 확인)
            val lastCheck = store.getLong(KEY_STATE_AT, 0L)
            if (now - lastCheck in 0 until STATE_CHECK_INTERVAL_MS) return true
            val state = fetchServerState(context, connect) ?: return true
            store.edit().putLong(KEY_STATE_AT, now).apply()
            if (state.optBoolean("admin", false)) applyServerRole(context, state)
            if (state.optBoolean("device", true)) return true
        }

        // 요청 제한(429)을 받은 뒤에는 잠시 기다립니다.
        if (now < store.getLong(KEY_RETRY_AT, 0L)) return false

        var connection: HttpURLConnection? = null
        return try {
            // 서버는 회원·관리자 세션 쿠키가 있어야 토큰을 저장합니다.
            val cookie = PortalLogout.buildCookieHeader(
                CookieManager.getInstance().getCookie(BuildConfig.PORTAL_BASE_URL),
                deviceId(context)
            )
            connection = connect(REGISTER_PATH, "POST").apply {
                // 세션 쿠키가 다른 주소로 따라가지 않게 합니다.
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Cookie", cookie)
            }
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status in 200..299) {
                val answer = connection.inputStream.bufferedReader().use { it.readText() }
                val json = runCatching { JSONObject(answer) }.getOrNull()
                if (json != null && (json.optBoolean("deferred", false) || !json.optBoolean("registered", true))) {
                    // 서버가 저장하지 않았습니다. 이전 기록도 지워, 로그인한 뒤 다음 동기화에서 바로 다시 등록합니다.
                    store.edit().remove(KEY_SYNC_HASH).remove(KEY_SYNC_AT).apply()
                    Log.w(TAG, "device registration deferred by the portal")
                } else {
                    // 서버에 FCM 발송 설정이 없으면 등록은 되어도 알림이 오지 않습니다.
                    val serverReady = json?.optBoolean("configured", true) ?: true
                    val editor = store.edit().putBoolean(KEY_SERVER_READY, serverReady)
                    if (serverReady) {
                        editor.putString(KEY_SYNC_HASH, hash).putLong(KEY_SYNC_AT, now).putLong(KEY_STATE_AT, now)
                            .putInt(KEY_SYNC_SCHEMA, SYNC_SCHEMA)
                            .putBoolean(KEY_UNREGISTERED, false)
                    } else {
                        // 등록 완료로 기록하지 않아, 서버가 준비되면 다음 실행 때 다시 확인합니다.
                        Log.w(TAG, "portal push delivery is not configured on the server")
                    }
                    editor.apply()
                }
                setRegisterError(context, "")
                true
            } else {
                Log.w(TAG, "device registration failed: HTTP $status")
                when (status) {
                    429 -> {
                        store.edit().putLong(KEY_RETRY_AT, now + RATE_LIMIT_WAIT_MS).apply()
                        setRegisterError(context, ERROR_BUSY)
                    }
                    503 -> setRegisterError(context, ERROR_LIMIT)
                }
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "device registration failed: ${e.message}")
            false
        } finally {
            connection?.disconnect()
        }
    }
}
