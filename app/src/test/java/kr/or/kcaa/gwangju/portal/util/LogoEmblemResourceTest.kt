package kr.or.kcaa.gwangju.portal.util

import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertTrue
import org.junit.Test

/** 로딩/오류 화면 로고가 다크모드(어두운 배경)에서 묻히지 않도록 night 변형 리소스를 검증합니다. */
class LogoEmblemResourceTest {

    private fun res(path: String) = File("src/main/res/$path")

    /** 불투명도 가중 평균 밝기(0~255). */
    private fun meanLuma(file: File): Double {
        val img = ImageIO.read(file)
        var sum = 0.0
        var weight = 0.0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val argb = img.getRGB(x, y)
            val a = (argb ushr 24) / 255.0
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            sum += a * (0.2126 * r + 0.7152 * g + 0.0722 * b)
            weight += a
        }
        return sum / weight
    }

    @Test
    fun lightLogo_isDark_forLightBackground() {
        assertTrue(meanLuma(res("drawable/logo_emblem.png")) < 100)
    }

    @Test
    fun nightLogo_exists_andIsLight_forDarkBackground() {
        val night = res("drawable-night/logo_emblem.png")
        assertTrue("drawable-night/logo_emblem.png 필요", night.exists())
        assertTrue(meanLuma(night) > 200)
    }
}
