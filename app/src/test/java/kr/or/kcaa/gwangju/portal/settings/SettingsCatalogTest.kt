package kr.or.kcaa.gwangju.portal.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsCatalogTest {

    private class FakeHost(
        override val isAdmin: Boolean,
        private val links: Map<String, String> = emptyMap()
    ) : SettingsHost {
        override val context: Context = ApplicationProvider.getApplicationContext()
        override val busy = false
        val actions = mutableListOf<Pair<String, String?>>()

        override fun link(key: String) = links[key]
        override fun navigate(pageId: String) = Unit
        override fun refresh() = Unit
        override fun setBusy(busy: Boolean) = Unit
        override fun toast(message: String) = Unit
        override fun copyToClipboard(label: String, text: String) = Unit
        override fun requestMainAction(action: String, url: String?) { actions += action to url }
        override fun requestNotificationPermission() = Unit
        override fun sendTestNotification() = Unit
        override fun openSystemNotificationSettings() = Unit
        override fun confirm(message: String, onConfirmed: () -> Unit) = onConfirmed()
    }

    private fun items(page: String, host: SettingsHost) = SettingsCatalog.page(page).build(host)

    private fun tiles(items: List<SettingsItem>) =
        items.filterIsInstance<SettingsItem.Tiles>().flatMap { listOfNotNull(it.left, it.right) }

    @Test
    fun unknownPageFallsBackToRoot() {
        assertEquals(SettingsCatalog.ROOT, SettingsCatalog.page("nope").id)
    }

    @Test
    fun adminToolsAreHiddenUntilLoggedIn() {
        assertTrue(tiles(items("admin", FakeHost(isAdmin = false))).isEmpty())
        assertEquals(6, tiles(items("admin", FakeHost(isAdmin = true))).size)
    }

    @Test
    fun everyAdminButtonIdIsReachableFromTheAdminPage() {
        val host = FakeHost(isAdmin = true)
        val page = items("admin", host)
        tiles(page).forEach { it.onClick() }
        page.filterIsInstance<SettingsItem.ActionButton>().forEach { it.onClick() }

        val requested = host.actions.map { it.first }.toSet()
        assertTrue(requested.containsAll(SettingsContract.ADMIN_BUTTON_IDS.keys))
    }

    @Test
    fun shortcuts_preferThePortalLinkAndAddStaffSystemsForAdmins() {
        val host = FakeHost(isAdmin = false, links = mapOf("orders" to "https://example.test/orders"))
        val rows = items("shortcuts", host).filterIsInstance<SettingsItem.Row>()
        rows.first { it.id == "shortcut_orders" }.onClick!!()

        assertEquals(SettingsContract.ACTION_OPEN_URL to "https://example.test/orders", host.actions.single())
        assertEquals(4, rows.size)
        assertEquals(6, items("shortcuts", FakeHost(isAdmin = true)).filterIsInstance<SettingsItem.Row>().size)
    }

    @Test
    fun tilesArePairedLeavingTheLastRightSideEmpty() {
        val tile = SettingsItem.Tile(id = "a", title = "a", iconRes = 0, onClick = {})
        val paired = SettingsItem.Tiles.of(listOf(tile, tile, tile))

        assertEquals(2, paired.size)
        assertEquals(null, paired.last().right)
    }
}
