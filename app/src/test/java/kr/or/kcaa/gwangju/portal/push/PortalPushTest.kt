package kr.or.kcaa.gwangju.portal.push

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class PortalPushTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setStoredRole(role: String) =
        context.getSharedPreferences("portal_push_prefs", Context.MODE_PRIVATE)
            .edit().putString("role", role).commit()

    @Test
    fun hasPermission_followsRoleHierarchyAndDeniesUnknownRequirements() {
        assertTrue(PortalPush.hasPermission("super_admin", "admin"))
        assertTrue(PortalPush.hasPermission("admin", "staff"))
        assertFalse(PortalPush.hasPermission("admin", "super_admin"))
        assertFalse(PortalPush.hasPermission("nobody", "admin"))
        assertFalse(PortalPush.hasPermission("super_admin", "owner"))
    }

    @Test
    fun onSessionCleared_dropsTheAdminRoleAndKeepsTheDeviceId() {
        val id = PortalPush.deviceId(context)
        setStoredRole("super_admin")

        PortalPush.onSessionCleared(context)

        assertEquals("staff", PortalPush.role(context))
        assertEquals(id, PortalPush.deviceId(context))
    }

    @Test
    fun shouldDisplay_hidesAdminTypesFromStaff() {
        assertTrue(PortalPush.shouldDisplay(context, "order"))
        assertTrue(PortalPush.shouldDisplay(context, "future"))
        assertFalse(PortalPush.shouldDisplay(context, "orderAdmin"))

        setStoredRole("admin")
        assertTrue(PortalPush.shouldDisplay(context, "orderAdmin"))
        assertFalse(PortalPush.shouldDisplay(context, "opsAdmin"))
    }

    @Test
    fun unknownTypesFallBackToNotice() {
        assertEquals(PortalPush.CHANNEL_NOTICE, PortalPush.channelFor("future"))
        assertEquals("notice", PortalPush.settingTypeFor("future"))
        assertEquals("order", PortalPush.settingTypeFor("order"))
    }

    @Test
    fun permittedTypes_growWithRole() {
        assertEquals(listOf("notice", "order", "support", "certificate", "session"), PortalPush.permittedTypes(context))

        setStoredRole("admin")
        assertTrue(PortalPush.permittedTypes(context).containsAll(listOf("orderAdmin", "inventoryAdmin", "deviceAdmin")))
        assertFalse("smbAdmin" in PortalPush.permittedTypes(context))

        setStoredRole("super_admin")
        assertEquals(PortalPush.TYPES, PortalPush.permittedTypes(context))

        setStoredRole("broken")
        assertEquals("staff", PortalPush.role(context))
    }

    @Test
    fun stateJson_omitsTypesTheRoleMayNotSee() {
        val types = JSONObject(PortalPush.stateJson(context)).getJSONObject("types")
        assertTrue(types.has("notice"))
        assertFalse(types.has("orderAdmin"))
    }

    @Test
    fun deviceId_isStableAndOnlyItsHashIsShown() {
        val id = PortalPush.deviceId(context)
        assertTrue(Regex("[0-9a-f]{64}").matches(id))
        assertEquals(id, PortalPush.deviceId(context))

        val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(hash.take(8), PortalPush.deviceIdShort(context))
    }

    @Test
    fun setTypeEnabled_refusesATypeAboveTheRole() {
        var result: Boolean? = null
        PortalPush.setTypeEnabled(context, "orderAdmin", false) { result = it }

        assertEquals(false, result)
        assertTrue(PortalPush.isTypeEnabled(context, "orderAdmin"))
    }

    @Test
    fun setTypeEnabled_restoresThePreviousValueWhenSavingFails() {
        // Firebase 설정이 없는 빌드에서는 서버에 저장할 수 없습니다.
        assumeFalse(PortalPush.isAvailable(context))
        var result: Boolean? = null
        PortalPush.setTypeEnabled(context, "order", false) { result = it }

        assertEquals(false, result)
        assertTrue(PortalPush.isTypeEnabled(context, "order"))
    }
}
