/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.app.Instrumentation
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.sources.SourceHub
import dev.asfakul.yumeiro.sources.manga.MangaChapter
import dev.asfakul.yumeiro.sources.manga.MangaDetails
import dev.asfakul.yumeiro.sources.manga.MangaImage
import dev.asfakul.yumeiro.sources.manga.MangaListPage
import dev.asfakul.yumeiro.sources.manga.MangaPageRef
import dev.asfakul.yumeiro.sources.manga.MangaProvider
import dev.asfakul.yumeiro.ui.screens.manga.MangaDetailScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * r44 (owner): "open manga in external browser". The manga page shows an Open in browser button
 * when the source has a website; tapping it sends ACTION_VIEW (BROWSABLE) for the title's page.
 * A source with no website shows no button. Fake sources are published to SourceHub; the browser
 * launch is caught with a blocking ActivityMonitor so no real browser opens.
 *
 * Log tag YuMgWeb: MGW_RESULT PASS.
 */
@RunWith(AndroidJUnit4::class)
class GroupR44MangaBrowserDeviceTest {
    @get:Rule val compose = createComposeRule()
    private fun log(s: String) = Log.i("YuMgWeb", s)
    private fun hasText(t: String) = compose.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun fake(pid: String, base: String?) = object : MangaProvider {
        override val id = pid
        override val name = "YuMgWeb source"
        override val lang = "en"
        override val ecosystem = "test"
        override val nsfw = false
        override val supportsLatest = false
        override val baseUrl: String? = base
        override suspend fun popular(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun latest(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun search(query: String, page: Int) = MangaListPage(emptyList(), false)
        override suspend fun details(url: String) = MangaDetails(id, url, "YuMgWeb Loaded", null, author = "YuMgWeb Author")
        override suspend fun chapters(url: String) = listOf(MangaChapter("$url/1", "YuMgWeb Chapter 1", 1f))
        override suspend fun pages(chapterUrl: String) = emptyList<MangaPageRef>()
        override suspend fun image(page: MangaPageRef) = MangaImage(ByteArray(0), null)
    }

    @After fun tearDown() { runCatching { SourceHub.remove("yu_test_mgweb_bridge") } }

    @Test fun openInBrowserSendsTheTitlePage() {
        val p = fake("yu_test_mgweb", "https://yumeiro-test.example/")
        SourceHub.publishManga("yu_test_mgweb_bridge", listOf(p))
        val inst = InstrumentationRegistry.getInstrumentation()
        // Catches the browser launch (and blocks it) before any activity starts.
        val caught = java.util.concurrent.atomic.AtomicReference<Intent?>(null)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_VIEW) { caught.set(intent); Instrumentation.ActivityResult(0, null) } else null
        }
        inst.addMonitor(monitor)
        try {
            compose.setContent { Box(Modifier.fillMaxSize()) { MangaDetailScreen(providerId = p.id, url = "/title/42", title = "YuMgWeb Title", onBack = {}, onRead = { _, _ -> }) } }
            compose.waitUntil(20_000) { hasText("YuMgWeb Loaded") }
            val shown = compose.onAllNodesWithTag("manga_open_browser", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            log("MGW button shown=$shown")
            assertTrue("Open in browser is not on the manga page", shown)
            compose.onNodeWithTag("manga_open_browser", useUnmergedTree = true).performClick()
            compose.waitForIdle()
            val deadline = System.currentTimeMillis() + 5_000
            while (caught.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val sent = caught.get()
            log("MGW intent=${sent?.action} data=${sent?.dataString}")
            assertNotNull("the browser was not asked to open the page", sent)
            assertEquals(Intent.ACTION_VIEW, sent!!.action)
            assertEquals("https://yumeiro-test.example/title/42", sent.dataString)
            assertTrue(sent.hasCategory(Intent.CATEGORY_BROWSABLE))
            log("MGW_RESULT PASS open")
        } finally { inst.removeMonitor(monitor) }
    }

    @Test fun noButtonWhenTheSourceHasNoWebsite() {
        val p = fake("yu_test_mgweb", null)
        SourceHub.publishManga("yu_test_mgweb_bridge", listOf(p))
        compose.setContent { Box(Modifier.fillMaxSize()) { MangaDetailScreen(providerId = p.id, url = "/title/42", title = "YuMgWeb Title", onBack = {}, onRead = { _, _ -> }) } }
        compose.waitUntil(20_000) { hasText("YuMgWeb Loaded") }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("manga_save", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val shown = compose.onAllNodesWithTag("manga_open_browser", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        log("MGW no-site button shown=$shown")
        assertTrue("a source without a website shows Open in browser", !shown)
        log("MGW_RESULT PASS none")
    }
}
