package kr.or.kcaa.gwangju.portal

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 네트워크가 꺼진 기기에서만 실행합니다. (CI 는 테스트 전에 에뮬레이터 네트워크를 끕니다) */
@RunWith(AndroidJUnit4::class)
class MainActivityOfflineTest {

    @Before
    fun requireOffline() {
        val connectivity = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(ConnectivityManager::class.java)
        assumeTrue("device is online", connectivity.activeNetwork == null)
    }

    @Test
    fun showsTheErrorScreenWithAWayIntoSettings() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.errorContainer)).check(matches(isDisplayed()))
            onView(withId(R.id.btnRetry)).check(matches(isDisplayed()))

            onView(withId(R.id.fabSettings)).perform(click())
            onView(withId(R.id.tvSettingsTitle)).check(matches(withText("설정")))
        }
    }
}
