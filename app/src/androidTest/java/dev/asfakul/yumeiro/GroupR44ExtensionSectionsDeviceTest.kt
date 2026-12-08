/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import dev.asfakul.yumeiro.online.OnlineRepository
import dev.asfakul.yumeiro.ui.screens.online.HuePage
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * r44 N4 (owner): an extension picked in "Show videos from" showed one stream of titles, not its sections. A site with
 * 10 sections (the mixed feed asks only 4): its page must show all 10 as shelves while scrolling, with no "See all",
 * and a shelf must load its next pages when swiped to its end. Log tag YuR44Sec; "GR44_SECTIONS PASS".
 */
@RunWith(AndroidJUnit4::class)
class GroupR44ExtensionSectionsDeviceTest {
    @get:Rule val hang = HangDumpRule()
    @get:Rule val rule = createComposeRule()
    private fun log(s: String) = Log.i("YuR44Sec", s)
    private val calls = ConcurrentHashMap<String, AtomicInteger>()

    private inner class Site : MainAPI() {
        override var name = "Yu R44 Sections"
        override var mainUrl = "https://yu-r44-sections.invalid"
        override val supportedTypes = setOf(TvType.Movie)
        override val hasMainPage = true
        override val mainPage = mainPageOf(*(1..SECTIONS).map { "$mainUrl/s$it" to "Section $it" }.toTypedArray())
        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
            calls.getOrPut(request.name) { AtomicInteger() }.incrementAndGet()
            val list = (1..PER_PAGE).map { i -> newMovieSearchResponse("${request.name} p$page #$i", "${request.data}/$page/$i", TvType.Movie) }
            return newHomePageResponse(request.name, list, hasNext = page < LAST_PAGE)
        }
        override suspend fun load(url: String): LoadResponse = newMovieLoadResponse("Yu", url, TvType.Movie, url)
    }

    @Test fun everySectionIsAShelfAndShelvesPage() {
        val api = Site()
        OnlineRepository.clearCaches()
        val rows = runBlocking { OnlineRepository.home(api, force = true) }
        log("home rows: ${rows.map { it.title }}")
        rule.setContent {
            MTPlayerTheme {
                Box(Modifier.fillMaxSize()) {
                    HuePage(name = api.name, api = api, rows = rows, loading = false, error = null, listState = rememberLazyListState(),
                        strip = {}, onSearch = {}, onRetry = {}, openItem = {}, openInfo = {}, onOpenRow = {})
                }
            }
        }
        rule.waitForIdle()
        val shelves0 = rule.onAllNodesWithTag("hue_shelf", true).fetchSemanticsNodes().size
        val end = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < end) {
            val total = runCatching { rule.onNodeWithTag("online_home_list").fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].rowCount }.getOrDefault(-1)
            runCatching { rule.onNodeWithTag("online_home_list").performScrollToIndex(if (total > 0) total - 1 else 30) }
            rule.waitForIdle(); SystemClock.sleep(300)
            if (rule.onAllNodesWithTag("hue_feed_end", true).fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithTag("hue_sections_loading", true).fetchSemanticsNodes().isEmpty()) break
        }
        val asked = calls.keys.size
        FirstRun.shot("gr44sec_page_end")
        val seeAll = rule.onAllNodesWithTag("online_see_all", true).fetchSemanticsNodes().size
        // A shelf's own paging: swipe the first one to its end a few times.
        rule.onNodeWithTag("online_home_list").performScrollToIndex(0); rule.waitForIdle()
        val firstSection = rows.first().title
        val before = calls[firstSection]?.get() ?: 0
        repeat(LAST_PAGE + 2) {
            runCatching {
                val rowLists = rule.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("hue_shelf")), true)
                val n = rowLists.fetchSemanticsNodes().firstOrNull() ?: return@runCatching
                val count = n.config[SemanticsProperties.CollectionInfo].columnCount.coerceAtLeast(1)
                rowLists[0].performScrollToIndex(count - 1)
            }
            rule.waitForIdle(); SystemClock.sleep(400)
        }
        val shelfPages = (calls[firstSection]?.get() ?: 0) - before
        val line = "shelvesAtOpen=$shelves0 sectionsAsked=$asked/$SECTIONS seeAll=$seeAll firstShelfPages=$shelfPages"
        log(line)
        val pass = asked == SECTIONS && seeAll == 0 && shelfPages >= LAST_PAGE - 1
        log("GR44_SECTIONS ${if (pass) "PASS" else "FAIL"} $line")
        assertTrue(line, pass)
    }

    companion object {
        const val SECTIONS = 10
        const val PER_PAGE = 6
        const val LAST_PAGE = 4
    }
}
