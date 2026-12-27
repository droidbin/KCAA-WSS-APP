package kr.or.kcaa.gwangju.portal.util

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.WebView
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

@RunWith(RobolectricTestRunner::class)
class BlobFileOpenerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pdf = "%PDF-1.7 test".toByteArray()
    private val dataUrl = "data:application/octet-stream;base64," + Base64.encodeToString(pdf, Base64.NO_WRAP)

    @Before
    fun setUp() {
        clearFileProviderCache()
        shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("pdf", "application/pdf")
    }

    /**
     * FileProvider 는 처음 읽은 cacheDir 를 static 으로 기억하는데 Robolectric 은 테스트마다 cacheDir 를 새로 만듭니다.
     * 비우지 않으면 두 번째 테스트부터 getUriForFile 이 실패합니다.
     */
    private fun clearFileProviderCache() {
        val field = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (field.get(null) as MutableMap<*, *>).clear()
    }

    /** request() 가 페이지에 넘긴 스크립트에서 1회용 토큰을 꺼냅니다. */
    private fun issueToken(): String {
        val webView = WebView(context)
        BlobFileOpener.request(webView, Uri.parse("blob:https://gwangju-work-portal.pages.dev/1-2"), "Bridge")
        val script = shadowOf(webView).lastEvaluatedJavascript
        return Regex("\"([0-9a-f]{8}-[0-9a-f-]{27})\"\\);").find(script)!!.groupValues[1]
    }

    @Test
    fun saveFromBridge_savesPdfByContentEvenWhenDeclaredAsBinary() {
        val uri = BlobFileOpener.saveFromBridge(context, issueToken(), dataUrl, "application/octet-stream")

        assertNotNull(uri)
        val saved = File(context.cacheDir, "shared").listFiles()!!.single()
        assertEquals("pdf", saved.extension)
        assertArrayEquals(pdf, saved.readBytes())
    }

    @Test
    fun saveDataUrl_takesTheMimeTypeFromTheUrlWhenNoneIsGiven() {
        val uri = BlobFileOpener.saveDataUrl(context, dataUrl.replace("application/octet-stream", "application/pdf"), "")

        assertNotNull(uri)
        assertEquals("pdf", File(context.cacheDir, "shared").listFiles()!!.single().extension)
    }

    @Test
    fun saveDataUrl_percentDecodesNonBase64Payloads() {
        assertNotNull(BlobFileOpener.saveDataUrl(context, "data:text/csv;charset=utf-8,a+b%2C%ED%95%9C%FF,글"))

        val expected = "a+b,한".toByteArray() + 0xFF.toByte() + ",글".toByteArray()
        assertArrayEquals(expected, File(context.cacheDir, "shared").listFiles()!!.single().readBytes())
    }

    @Test
    fun saveDataUrl_rejectsMalformedInput() {
        assertNull(BlobFileOpener.saveDataUrl(context, "data:text/plain,%zz"))
        assertNull(BlobFileOpener.saveDataUrl(context, "data:text/plain"))
        assertNull(BlobFileOpener.saveDataUrl(context, "https://gwangju-work-portal.pages.dev/a.pdf"))
    }

    @Test
    fun saveFromBridge_rejectsATokenTheAppDidNotIssue() {
        assertNull(BlobFileOpener.saveFromBridge(context, "forged", dataUrl, "application/pdf"))
    }

    @Test
    fun saveFromBridge_acceptsEachTokenOnce() {
        val token = issueToken()
        BlobFileOpener.saveFromBridge(context, token, dataUrl, "application/pdf")

        assertNull(BlobFileOpener.saveFromBridge(context, token, dataUrl, "application/pdf"))
    }

    @Test
    fun saveFromBridge_rejectsEmptyOrNonDataPayloads() {
        assertNull(BlobFileOpener.saveFromBridge(context, issueToken(), "", ""))
        assertNull(BlobFileOpener.saveFromBridge(context, issueToken(), "https://evil.example/a", ""))
        assertNull(BlobFileOpener.saveFromBridge(context, issueToken(), "data:text/plain;base64", ""))
    }
}
