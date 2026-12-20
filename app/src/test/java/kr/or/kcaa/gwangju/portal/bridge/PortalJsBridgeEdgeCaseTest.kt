package kr.or.kcaa.gwangju.portal.bridge

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 신뢰 경계 전환 시점과 테마/동작 콜백의 경계값. */
@RunWith(RobolectricTestRunner::class)
class PortalJsBridgeEdgeCaseTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val themes = mutableListOf<Boolean>()
    private val calls = mutableListOf<String>()
    private var trusted = true

    private val bridge = PortalJsBridge(
        context = context,
        isTrustedContext = { trusted },
        onReloadRequested = { calls += "reload" },
        onClearCacheRequested = { calls += "clear" },
        onRequestNotificationPermission = {},
        onOpenNotificationSettings = {},
        onSendTestNotification = {},
        onModalStateChanged = { calls += "modal:$it" },
        onPushTypeResult = { _, _, _ -> },
        onOpenSettings = { calls += "settings" },
        onPortalAdminChanged = {},
        onPortalSessionChanged = {},
        onPortalLinksChanged = { calls += "links:${it.length}" },
        onBlobFileReady = {},
        onThemeChanged = { themes += it }
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun onThemeChange_normalizesAndIgnoresInvalidValues() {
        listOf("dark", " Light ", "DARK", "system", "", "null", "sepia").forEach { bridge.onThemeChange(it) }
        idle()
        assertEquals(listOf(true, false, true), themes)
    }

    @Test
    fun onThemeChange_fromUntrustedPageNeverReachesApp() {
        trusted = false
        bridge.onThemeChange("dark")
        bridge.onThemeChange("light")
        idle()
        assertEquals(emptyList<Boolean>(), themes)
    }

    @Test
    fun actionsAfterTrustLoss_areAllDropped() {
        // 신뢰를 잃은 뒤의 호출은 어떤 것도 실행되지 않는다.
        trusted = false
        bridge.reloadPortal()
        bridge.openAppSettings()
        bridge.setModalOpen(true)
        bridge.clearSessionAndCache()
        idle()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun setPortalLinks_handlesEmptyAndExactBoundary() {
        bridge.setPortalLinks("")
        bridge.setPortalLinks("x".repeat(4000))
        bridge.setPortalLinks("x".repeat(4001))
        idle()
        assertEquals(listOf("links:0", "links:4000", "links:4000"), calls)
    }

    @Test
    fun showToast_andPushSetters_acceptEmptyInputWithoutCrashing() {
        bridge.showToast("")
        bridge.showToast("가".repeat(500))
        bridge.setPushRole("")
        bridge.setPushRole("'; drop")
        idle()
    }

    @Test
    fun isNativeApp_isConstantAndLeaksNothing() {
        trusted = false
        assertEquals(true, bridge.isNativeApp())
    }

    @Test
    fun bridgeNames_areStable() {
        assertEquals("AndroidPortalBridge", PortalJsBridge.BRIDGE_NAME)
        assertEquals("AndroidBridge", PortalJsBridge.ALIAS_BRIDGE_NAME)
    }
}
