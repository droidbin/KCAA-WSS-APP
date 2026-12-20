package kr.or.kcaa.gwangju.portal.bridge

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 신뢰 상태가 호출 시점마다 다시 평가되는지, 입력이 제한되는지 검증합니다. */
@RunWith(RobolectricTestRunner::class)
class PortalJsBridgeTrustTransitionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val calls = mutableListOf<String>()
    private var trusted = true

    private val bridge = PortalJsBridge(
        context = context,
        isTrustedContext = { trusted },
        onReloadRequested = { calls += "reload" },
        onClearCacheRequested = { calls += "clear" },
        onRequestNotificationPermission = { calls += "permission" },
        onOpenNotificationSettings = { calls += "notificationSettings" },
        onSendTestNotification = { calls += "test" },
        onModalStateChanged = { calls += "modal:$it" },
        onPushTypeResult = { type, _, _ -> calls += "push:$type" },
        onOpenSettings = { calls += "settings" },
        onPortalAdminChanged = { calls += "admin:$it" },
        onPortalSessionChanged = { calls += "session:$it" },
        onPortalLinksChanged = { calls += "links:${it.length}" },
        onBlobFileReady = { uri -> calls += "blob:${uri == null}" },
        onThemeChanged = { calls += "theme:$it" }
    )

    @Test
    fun trustIsReevaluatedOnEveryCall() {
        bridge.setPortalSession(true)
        trusted = false // 포털 → 외부 페이지 이동 직후
        bridge.setPortalSession(false)
        bridge.setPortalAdmin(true)
        trusted = true
        bridge.setPortalAdmin(false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("session:true", "admin:false"), calls)
    }

    @Test
    fun portalLinks_areTruncatedAtFourThousandChars() {
        bridge.setPortalLinks("y".repeat(10_000))
        bridge.setPortalLinks("")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("links:4000", "links:0"), calls)
    }

    @Test
    fun unknownThemeValues_areIgnored() {
        listOf("", "<script>", "sepia").forEach { bridge.onThemeChange(it) }
        bridge.onThemeChange(" Light ") // trim + 대소문자 무시
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("theme:false"), calls)
    }

    @Test
    fun forgedBlobToken_neverReachesTheViewer() {
        bridge.receiveBlobFile("not-issued-by-app", "data:application/pdf;base64,AAAA", "application/pdf")
        shadowOf(Looper.getMainLooper()).idle()
        // 발급되지 않은 토큰은 null URI 로만 전달된다 (BlobFileOpener.open 이 실패 토스트 처리).
        assertEquals(listOf("blob:true"), calls)
    }

    @Test
    fun appInfo_isEmptyObjectAfterTrustIsLost() {
        trusted = false
        assertEquals("{}", bridge.getAppInfo())
        assertEquals("{}", bridge.getPushState())
    }
}
