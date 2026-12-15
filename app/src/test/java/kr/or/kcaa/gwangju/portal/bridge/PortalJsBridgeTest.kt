package kr.or.kcaa.gwangju.portal.bridge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kr.or.kcaa.gwangju.portal.BuildConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import android.os.Looper

/** 브릿지는 포털 도메인이 아닌 페이지에서 호출해도 아무 일도 하지 않아야 합니다. */
@RunWith(RobolectricTestRunner::class)
class PortalJsBridgeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val calls = mutableListOf<String>()
    private var trusted = false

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
        onBlobFileReady = { calls += "blob" },
        onThemeChanged = { calls += "theme:$it" }
    )

    private fun callEveryAction() {
        bridge.reloadPortal()
        bridge.openAppSettings()
        bridge.setPortalAdmin(true)
        bridge.setPortalSession(true)
        bridge.setPortalLinks("x".repeat(5000))
        bridge.setModalOpen(true)
        bridge.onThemeChange("dark")
        bridge.onThemeChange("sepia")
        bridge.sendTestNotification()
        bridge.requestNotificationPermission()
        bridge.openNotificationSettings()
        bridge.receiveBlobFile("forged", "", "")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun untrustedPage_getsNoDataAndTriggersNothing() {
        callEveryAction()

        assertEquals(emptyList<String>(), calls)
        assertEquals("{}", bridge.getAppInfo())
        assertEquals("{}", bridge.getPushState())
        assertFalse(bridge.isNotificationEnabled())
    }

    @Test
    fun trustedPage_reachesTheAppWithBoundedInput() {
        trusted = true
        callEveryAction()

        assertEquals(
            listOf(
                "reload", "settings", "admin:true", "session:true", "links:4000", "modal:true", "theme:true",
                "test", "permission", "notificationSettings", "blob"
            ),
            calls
        )
        assertEquals(BuildConfig.VERSION_NAME, JSONObject(bridge.getAppInfo()).getString("versionName"))
    }
}
