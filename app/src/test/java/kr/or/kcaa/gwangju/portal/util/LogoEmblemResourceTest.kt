package kr.or.kcaa.gwangju.portal.util

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 다크모드(어두운 배경)에서 로딩/오류 화면 로고가 묻히지 않도록 night 변형 리소스가 있는지 검증합니다.
 * (Android 유닛 테스트 classpath에는 javax.imageio가 없어 픽셀 디코딩 대신 파일 존재·구분만 확인)
 */
class LogoEmblemResourceTest {

    private fun res(path: String) = File("src/main/res/$path")

    private fun assertNightVariant(name: String) {
        val light = res("drawable/$name")
        val night = res("drawable-night/$name")
        assertTrue("drawable/$name 필요", light.exists())
        assertTrue("drawable-night/$name 필요", night.exists())
        assertTrue(!light.readBytes().contentEquals(night.readBytes()))
    }

    @Test
    fun nightLogo_exists_andDiffersFromLightLogo() = assertNightVariant("logo_emblem.png")

    @Test
    fun nightSplashLogo_exists_andDiffersFromLightSplashLogo() = assertNightVariant("ic_splash_logo.png")
}
