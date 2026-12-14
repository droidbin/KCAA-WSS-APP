package kr.or.kcaa.gwangju.portal

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kr.or.kcaa.gwangju.portal.settings.SettingsActivity
import kr.or.kcaa.gwangju.portal.settings.SettingsContract
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsActivityTest {

    private fun intent(admin: Boolean = false, links: String = "") =
        Intent(ApplicationProvider.getApplicationContext<Context>(), SettingsActivity::class.java)
            .putExtra(SettingsContract.EXTRA_IS_ADMIN, admin)
            .putExtra(SettingsContract.EXTRA_LINKS_JSON, links)

    private fun clickInList(text: String) {
        onView(withId(R.id.settingsList))
            .perform(RecyclerViewActions.scrollTo<RecyclerView.ViewHolder>(hasDescendant(withText(text))))
        onView(withText(text)).perform(click())
    }

    private fun assertTitle(title: String) {
        onView(withId(R.id.tvSettingsTitle)).check(matches(withText(title)))
    }

    @Test
    fun opensASubPageAndReturnsWithBack() {
        ActivityScenario.launch<SettingsActivity>(intent()).use {
            assertTitle("설정")
            clickInList("정보")
            assertTitle("정보")
            onView(withText("v${BuildConfig.VERSION_NAME}")).check(matches(isDisplayed()))

            pressBack()
            assertTitle("설정")
        }
    }

    @Test
    fun keepsTheOpenPageAcrossRecreation() {
        ActivityScenario.launch<SettingsActivity>(intent()).use { scenario ->
            clickInList("바로가기")
            scenario.recreate()
            assertTitle("바로가기")

            onView(withId(R.id.btnBack)).perform(click())
            assertTitle("설정")
        }
    }

    @Test
    fun shortcutReturnsThePortalLinkToTheMainScreen() {
        val links = """{"orders":"https://gwangju-orders-migration.pages.dev/test"}"""
        ActivityScenario.launchActivityForResult<SettingsActivity>(intent(links = links)).use { scenario ->
            clickInList("바로가기")
            clickInList("발주요청서 작성")

            val result = scenario.result
            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals(
                SettingsContract.ACTION_OPEN_URL,
                result.resultData.getStringExtra(SettingsContract.EXTRA_ACTION)
            )
            assertEquals(
                "https://gwangju-orders-migration.pages.dev/test",
                result.resultData.getStringExtra(SettingsContract.EXTRA_URL)
            )
        }
    }

    @Test
    fun adminTileReturnsItsAction() {
        ActivityScenario.launchActivityForResult<SettingsActivity>(intent(admin = true)).use { scenario ->
            clickInList("관리자 메뉴")
            clickInList("의무교육 URL")

            assertEquals(
                SettingsContract.ACTION_ADMIN_EDU,
                scenario.result.resultData.getStringExtra(SettingsContract.EXTRA_ACTION)
            )
        }
    }

    @Test
    fun logoutAsksForConfirmationFirst() {
        ActivityScenario.launchActivityForResult<SettingsActivity>(intent()).use { scenario ->
            // "로그아웃"은 관리자 카드의 상태 칩에도 있어, 버튼 ID 로 특정합니다.
            onView(withId(R.id.settingsList))
                .perform(RecyclerViewActions.scrollTo<RecyclerView.ViewHolder>(hasDescendant(withId(R.id.actionButton))))
            onView(withId(R.id.actionButton)).perform(click())
            onView(withText(R.string.settings_confirm)).inRoot(isDialog()).perform(click())

            assertEquals(
                SettingsContract.ACTION_LOGOUT,
                scenario.result.resultData.getStringExtra(SettingsContract.EXTRA_ACTION)
            )
        }
    }
}
