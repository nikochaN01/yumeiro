package dev.asfakul.yumeiro.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Updater task: the streaming downloader only ever gets official links (GitHub release files or the Yumeiro mirror),
 * and an update with none is refused before anything is queued (UpdateMainThreadDeviceTest case a on a device).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamUrlsTest {
    private fun asset(browser: String, api: String = "", mirrors: List<String> = emptyList()) =
        ApkAsset(id = 1, name = "y.apk", sizeBytes = 10, apiUrl = api, browserUrl = browser, sha256 = null, mirrorUrls = mirrors)

    @Test fun offGitHubLinksAreDropped_officialOnesKept_mirrorFirst() {
        val gh = "https://github.com/siamform/yumeiro/releases/download/v1/y.apk"
        val api = "https://api.github.com/repos/siamform/yumeiro/releases/assets/1"
        val mirror = "https://dl.yumeiro.click/v1/y.apk"
        assertEquals(listOf(mirror, gh, api), streamUrls(asset(gh, api, listOf(mirror, "https://evil.example/y.apk"))))
        assertTrue(streamUrls(asset("http://127.0.0.1:9/yumeiro-999.apk")).isEmpty())
        assertTrue(streamUrls(asset("http://github.com/siamform/yumeiro/releases/download/v1/y.apk")).isEmpty()) // not https
        assertTrue(streamUrls(asset("https://dl.yumeiro.click.evil.example/y.apk")).isEmpty())
    }
}
