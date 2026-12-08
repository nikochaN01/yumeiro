/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.sources.SourceHub
import dev.asfakul.yumeiro.sources.manga.MangaChapter
import dev.asfakul.yumeiro.sources.manga.MangaDetails
import dev.asfakul.yumeiro.sources.manga.MangaImage
import dev.asfakul.yumeiro.sources.manga.MangaItem
import dev.asfakul.yumeiro.sources.manga.MangaListPage
import dev.asfakul.yumeiro.sources.manga.MangaPageRef
import dev.asfakul.yumeiro.sources.manga.MangaProvider
import dev.asfakul.yumeiro.ui.screens.manga.MangaDetailScreen
import dev.asfakul.yumeiro.ui.screens.manga.MangaHomeScreen
import dev.asfakul.yumeiro.ui.screens.manga.MangaReaderScreen
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.Collections

/**
 * r44 (owner, message 17, manga): 1 scanlation group choice, 2a the source's own filters, 2b the source's own
 * settings (Mihon ConfigurableSource), 3 auto scroll, and the DeepSync study's page colour (dim / greyscale / invert).
 * A fake source stands in for an extension: real Filter objects and a real androidx PreferenceScreen. Log tag
 * YuR44Mng; R44MNG_RESULT_<x> PASS.
 */
@RunWith(AndroidJUnit4::class)
class GroupR44MangaDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val rule = createComposeRule()
    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pid = "yu_test_r44mng"
    private val bridge = "yu_test_r44mng_bridge"
    private val mangaUrl = "/yumng/1"
    private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    private var readerBackup: Map<String, *> = emptyMap<String, Any>()

    private fun log(s: String) = Log.i("YuR44Mng", s)
    private fun has(tag: String) = runCatching { rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun hasLabel(t: String) = runCatching { rule.onAllNodes(hasText(t, substring = true), true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun settle(ms: Long = 500) { rule.waitForIdle(); SystemClock.sleep(ms); rule.waitForIdle() }
    private fun wait(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val done = runCatching { rule.waitUntil(ms) { runCatching(ok).getOrDefault(false) }; true }.getOrDefault(false)
        if (!done) FirstRun.shot("r44_mng_fail_" + what.filter { it.isLetterOrDigit() }.take(30))
        assertTrue("$what (after ${ms}ms) · asked=$asked", done)
    }
    private fun tapTag(tag: String) {
        wait("tag $tag") { has(tag) }
        rule.onAllNodesWithTag(tag, true).onFirst().also { runCatching { it.performScrollTo() } }.performClick(); settle()
    }
    private fun clickText(t: String) {
        wait("text $t") { hasLabel(t) }
        rule.onAllNodes(hasText(t, substring = true), true).onFirst().performClick(); settle()
    }

    // ---- the fake extension ----
    private class Status : Filter.Select<String>("Status", arrayOf("Any", "Ongoing", "Completed"))
    private class Action : Filter.TriState("Action")
    private class Free : Filter.CheckBox("Only free")
    private class Order : Filter.Sort("Order", arrayOf("Popular", "Latest"), Selection(0, false))
    private fun filters() = FilterList(Filter.Header("YuMng header"), Status(), Action(), Free(), Order())
    @Volatile private var chosen: FilterList? = null

    private fun buildSettings(screen: PreferenceScreen) {
        screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "yu_switch"; title = "YuMng switch"; setDefaultValue(false) })
        screen.addPreference(ListPreference(screen.context).apply {
            key = "yu_list"; title = "YuMng list"; entries = arrayOf("One", "Two"); entryValues = arrayOf("1", "2"); setDefaultValue("1"); summary = "%s"
            setOnPreferenceChangeListener { _, v -> asked += "listener:$v"; true }
        })
        screen.addPreference(EditTextPreference(screen.context).apply { key = "yu_text"; title = "YuMng text"; setDefaultValue("") })
    }

    private fun page(i: Int): ByteArray {
        val b = Bitmap.createBitmap(360, 1400, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(if (i % 2 == 0) Color.rgb(230, 230, 230) else Color.rgb(200, 210, 230)); drawText("YuMng page $i", 40f, 200f, Paint().apply { textSize = 48f }) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val provider = object : MangaProvider {
        override val id = pid
        override val name = "AAA YuMng source"
        override val lang = "en"
        override val ecosystem = "test"
        override val nsfw = false
        override val supportsLatest = false
        override val baseUrl: String? = null
        override suspend fun popular(page: Int) = MangaListPage(listOf(MangaItem(pid, mangaUrl, "YuMng Popular title", null)), false)
        override suspend fun latest(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun search(query: String, page: Int): MangaListPage {
            val f = chosen?.list
            asked += "search:'$query':status=${(f?.getOrNull(1) as? Filter.Select<*>)?.state ?: 0}:action=${(f?.getOrNull(2) as? Filter.TriState)?.state ?: 0}"
            return MangaListPage(listOf(MangaItem(pid, "/yumng/f", "YuMng Filtered title", null)), false)
        }
        override suspend fun details(url: String) = MangaDetails(id, url, "YuMng Title", null, author = "YuMng Author")
        // The source lists each chapter once per group (newest first), as many Mihon sources do.
        override suspend fun chapters(url: String) = (3 downTo 1).flatMap { n ->
            listOf(MangaChapter("$url/a$n", "Chapter $n (Alpha)", n.toFloat(), 0L, "Alpha Scans"), MangaChapter("$url/b$n", "Chapter $n (Beta)", n.toFloat(), 0L, "Beta Team"))
        }
        override suspend fun pages(chapterUrl: String) = (0 until 8).map { MangaPageRef(it, "$chapterUrl#$it", null) }
        override suspend fun image(page: MangaPageRef) = MangaImage(page(page.index), "image/png")
        override fun sourceFilters(): FilterList? = filters().also { f -> chosen?.let { dev.asfakul.yumeiro.sources.tachiyomi.SourceFilterState.copy(it.list, f.list) } } // R44M-NEW
        override fun useFilters(filters: FilterList?) { chosen = filters } // R44M-NEW
        override fun filtersInUse(): Int = chosen?.let { dev.asfakul.yumeiro.sources.tachiyomi.SourceFilterState.changed(filters().list, it.list) } ?: 0 // R44M-NEW
        override fun settingsKey(): String? = "source_$pid" // R44M-NEW
        override fun setupSettings(screen: PreferenceScreen) = buildSettings(screen) // R44M-NEW
    }

    @Before fun setUp() {
        SourceHub.publishManga(bridge, listOf(provider))
        ctx.getSharedPreferences("manga_scanlators_v1", 0).edit().clear().commit()
        ctx.getSharedPreferences("source_$pid", 0).edit().clear().commit()
        ctx.getSharedPreferences("manga_home", 0).edit().putString("source", pid).commit()
        readerBackup = ctx.getSharedPreferences("manga_reader", 0).all.toMap()
        ctx.getSharedPreferences("manga_reader", 0).edit().putBoolean("vertical", true).remove("dim").remove("invert").remove("grayscale").commit()
    }

    @After fun tearDown() {
        runCatching { SourceHub.remove(bridge) }
        ctx.getSharedPreferences("manga_scanlators_v1", 0).edit().clear().commit()
        ctx.getSharedPreferences("source_$pid", 0).edit().clear().commit()
        ctx.getSharedPreferences("manga_home", 0).edit().remove("source").commit()
        ctx.getSharedPreferences("manga_reader", 0).edit().apply {
            clear()
            for ((k, v) in readerBackup) when (v) { is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is String -> putString(k, v); is Long -> putLong(k, v); is Float -> putFloat(k, v) }
        }.commit()
    }

    @Test fun a_scanlationGroupsFilterTheListAndTheNextChapter() {
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaDetailScreen(pid, mangaUrl, "YuMng Title", onBack = {}, onRead = { _, _ -> }) } } }
        wait("chapters listed", 30_000) { hasLabel("Chapter 3 (Beta)") }
        FirstRun.shot("r44_mng_a_before")
        assertTrue("the chapter list offers a scanlation group choice when a source lists two groups", has("manga_scanlators"))
        tapTag("manga_scanlators")
        wait("group sheet") { has("manga_scanlator_sheet") }
        assertTrue(hasLabel("Alpha Scans") && hasLabel("Beta Team"))
        clickText("Beta Team")
        wait("the hidden group is kept for the title") {
            ctx.getSharedPreferences("manga_scanlators_v1", 0).getString("$pid|$mangaUrl", null)?.contains("Beta Team") == true
        }
        settle(800)
        wait("Beta chapters leave the list") { !hasLabel("Chapter 3 (Beta)") && !hasLabel("Chapter 1 (Beta)") && hasLabel("Chapter 1 (Alpha)") }
        FirstRun.shot("r44_mng_a_after")
        log("R44MNG_RESULT_A PASS")
    }

    @Test fun a2_theReaderSkipsHiddenGroups() {
        ctx.getSharedPreferences("manga_scanlators_v1", 0).edit().putString("$pid|$mangaUrl", "[\"Beta Team\"]").commit()
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaReaderScreen(pid, mangaUrl, "YuMng Title", "$mangaUrl/a1", "Chapter 1 (Alpha)", onBack = {}) } } }
        wait("reader pages", 30_000) { has("reader_strip") }
        if (!has("reader_next")) { rule.onAllNodesWithTag("manga_reader", true).onFirst().performTouchInput { click(center) }; settle() }
        tapTag("reader_next")
        wait("Next opens chapter 2 of the same group, not Beta's", 20_000) { hasLabel("Chapter 2 (Alpha)") }
        assertTrue("never Beta's copy", !hasLabel("Chapter 2 (Beta)") && !hasLabel("Chapter 1 (Beta)"))
        log("R44MNG_RESULT_A2 PASS")
    }

    @Test fun b_theSourcesOwnFiltersBrowseWithoutSearchWords() {
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaHomeScreen(onBack = {}, onOpenTitle = {}, onOpenSources = {}) } } }
        wait("home with the fake source", 30_000) { hasLabel("YuMng Popular title") }
        settle(800)
        FirstRun.shot("r44_mng_b_home")
        assertTrue("the manga home offers the source's own filters", has("manga_source_filters"))
        tapTag("manga_source_filters")
        wait("filter sheet") { has("source_filter_sheet") }
        assertTrue("the header and filters are drawn", hasLabel("YuMng header") && hasLabel("Status") && hasLabel("Action") && hasLabel("Only free"))
        tapTag("sfx_1"); tapTag("sfx_1_opt_2")
        wait("select shows Completed") { hasLabel("Completed") }
        tapTag("sfx_2")
        wait("tri-state shows Include") { hasLabel("Include") }
        FirstRun.shot("r44_mng_b_sheet")
        tapTag("source_filter_apply")
        wait("the source is searched with its filters and no words") { asked.contains("search:'':status=2:action=1") }
        wait("filtered titles shown") { hasLabel("YuMng Filtered title") }
        wait("the pill counts the filters in use") { hasLabel("Source filters · 2") }
        FirstRun.shot("r44_mng_b_results")
        log("R44MNG_RESULT_B PASS")
    }

    @Test fun c_theSourcesOwnSettingsAreShownAndSaved() {
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaHomeScreen(onBack = {}, onOpenTitle = {}, onOpenSources = {}) } } }
        wait("home with the fake source", 30_000) { hasLabel("YuMng Popular title") }
        assertTrue("the manga home offers the source's own settings", has("manga_source_settings"))
        tapTag("manga_source_settings")
        wait("settings sheet") { has("source_settings_sheet") && hasLabel("YuMng switch") }
        val prefs = ctx.getSharedPreferences("source_$pid", 0)
        tapTag("sst_yu_switch_switch")
        wait("switch saved in the source's own file") { prefs.getBoolean("yu_switch", false) }
        assertTrue("list summary shows the default", hasLabel("One"))
        tapTag("sst_yu_list"); tapTag("sst_opt_1")
        wait("list saved through the source's listener") { prefs.getString("yu_list", null) == "2" && asked.contains("listener:2") }
        wait("summary follows") { hasLabel("Two") }
        tapTag("sst_yu_text")
        rule.onAllNodesWithTag("sst_text", true).onFirst().performTextReplacement("yumng-value"); settle()
        tapTag("sst_ok")
        wait("text saved") { prefs.getString("yu_text", null) == "yumng-value" }
        FirstRun.shot("r44_mng_c_settings")
        log("R44MNG_RESULT_C PASS")
    }

    private fun stripOffset(): Float = rule.onAllNodesWithTag("reader_strip", true).onFirst().fetchSemanticsNode()
        .config[SemanticsProperties.VerticalScrollAxisRange].value()

    @Test fun d_autoScrollMovesTheStripByItself() {
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaReaderScreen(pid, mangaUrl, "YuMng Title", "$mangaUrl/a1", "Chapter 1 (Alpha)", onBack = {}) } } }
        wait("reader pages", 30_000) { has("reader_strip") }
        settle(3_500) // the menu hides by itself
        val still = stripOffset(); settle(1_500)
        assertEquals("the strip doesn't move on its own before auto scroll", still, stripOffset(), 1f)
        if (!has("reader_autoscroll")) { rule.onAllNodesWithTag("manga_reader", true).onFirst().performTouchInput { click(center) }; settle() }
        assertTrue("the reader bar has an auto scroll button", has("reader_autoscroll"))
        tapTag("reader_autoscroll")
        val start = stripOffset()
        settle(3_000)
        val moved = stripOffset() - start
        log("auto scroll moved $moved px in 3 s")
        FirstRun.shot("r44_mng_d_auto")
        assertTrue("auto scroll moves the strip (moved $moved px)", moved > 100f)
        // Opening the menu pauses it.
        rule.onAllNodesWithTag("manga_reader", true).onFirst().performTouchInput { click(center) }; settle(600)
        val paused = stripOffset(); settle(1_500)
        assertEquals("the menu pauses auto scroll", paused, stripOffset(), 2f)
        log("R44MNG_RESULT_D PASS")
    }

    @Test fun e_pageColourDimAndInvert() {
        ctx.getSharedPreferences("manga_reader", 0).edit().putInt("dim", 40).commit()
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaReaderScreen(pid, mangaUrl, "YuMng Title", "$mangaUrl/a1", "Chapter 1 (Alpha)", onBack = {}) } } }
        wait("reader pages", 30_000) { has("reader_strip") }
        wait("the pages are dimmed") { has("reader_dim") }
        if (!has("reader_settings")) { rule.onAllNodesWithTag("manga_reader", true).onFirst().performTouchInput { click(center) }; settle() }
        tapTag("reader_settings")
        wait("dim shown") { hasLabel("40%") }
        tapTag("reader_opt_invert")
        wait("invert saved") { ctx.getSharedPreferences("manga_reader", 0).getBoolean("invert", false) }
        FirstRun.shot("r44_mng_e_colour")
        log("R44MNG_RESULT_E PASS")
    }
}
