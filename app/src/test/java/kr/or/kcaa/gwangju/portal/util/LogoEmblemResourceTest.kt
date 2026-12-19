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

    @Test
    fun nightLogo_exists_andDiffersFromLightLogo() {
        val light = res("drawable/logo_emblem.png")
        val night = res("drawable-night/logo_emblem.png")
        assertTrue("drawable/logo_emblem.png 필요", light.exists())
        assertTrue("drawable-night/logo_emblem.png 필요", night.exists())
        assertTrue(!light.readBytes().contentEquals(night.readBytes()))
    }
}
