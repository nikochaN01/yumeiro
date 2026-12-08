/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.content.Context
import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.online.ExtensionManager
import dev.asfakul.yumeiro.online.ExtensionReview
import dev.asfakul.yumeiro.online.ExtensionSources
import dev.asfakul.yumeiro.online.OnlineSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * r44 N2/N8 (owner): "Show videos from" listed only about 30 extensions while 100+ CloudStream extensions were
 * installed. Installs two real public CloudStream repositories (Phisher 94, CNCVerse 47), then counts the extension
 * rows that the real Yumix sheet can show. Log tag YuR44Show, result line GR44_SHOW.
 */
@RunWith(AndroidJUnit4::class)
class GroupR44ShowVideosDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val perms = StartupPermissionsRule()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<MainActivity>()
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private fun log(m: String) = Log.i("YuR44Show", m)
    private fun has(tag: String) = rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty()
    private fun wait(what: String, ms: Long = 30_000, ok: () -> Boolean) {
        val done = runCatching { rule.waitUntil(ms) { runCatching(ok).getOrDefault(false) }; true }.getOrDefault(false)
        if (!done) FirstRun.shot("gr44show_fail_" + what.filter { it.isLetterOrDigit() }.take(30))
        assertTrue("$what (after ${ms}ms) · ${FirstRun.onScreen(rule)}", done)
    }

    private val repos = listOf(
        "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/builds/repo.json",
        "https://raw.githubusercontent.com/NivinCNC/CNCVerse-Cloud-Stream-Extension/builds/repo.json",
    )

    private fun installRepos(): Int = runBlocking {
        ExtensionManager.ensureLoaded(ctx)
        val have = ExtensionManager.state.value.installed.map { it.key }.toHashSet()
        val remote = repos.flatMap { url ->
            runCatching { ExtensionManager.addRepository(ctx, url) }.onFailure { log("repo $url: $it") }
            runCatching { ExtensionSources.repoPlugins(url).second }.getOrDefault(emptyList())
        }.filter { it.status != 0 && it.key !in have }.distinctBy { it.key }
        log("remote extensions to install: ${remote.size}")
        val gate = Semaphore(4)
        val ok = withContext(Dispatchers.IO) {
            remote.map { r -> async { gate.withPermit { runCatching { ExtensionManager.install(ctx, r, ExtensionReview.Mode.AUTO) }.isSuccess } } }.awaitAll()
        }.count { it }
        log("installed $ok of ${remote.size}")
        ok
    }

    /** Rows of the sheet: every "online_filter_<name>" row tag that names a feed provider. */
    private fun rowsSeen(names: Set<String>): Set<String> {
        val seen = HashSet<String>()
        fun collect() {
            rule.onAllNodes(SemanticsMatcher("tag") { it.config.contains(SemanticsProperties.TestTag) }, true).fetchSemanticsNodes().forEach { n ->
                val t = n.config[SemanticsProperties.TestTag]
                if (t.startsWith("online_filter_")) t.removePrefix("online_filter_").let { if (it in names) seen += it }
            }
        }
        collect()
        val list = rule.onAllNodes(hasScrollToIndexAction(), true)
        val lists = list.fetchSemanticsNodes()
        if (lists.isEmpty()) return seen
        val idx = lists.indices.maxByOrNull { lists[it].size.height } ?: 0
        var i = 0
        while (i < names.size + 40) {
            runCatching { rule.onAllNodes(hasScrollToIndexAction(), true)[idx].performScrollToIndex(i) }.onFailure { return seen.also { collect() } }
            rule.waitForIdle(); collect(); i += 6
        }
        return seen
    }

    @Test fun a_everyInstalledExtensionIsInShowVideosFrom() {
        installRepos()
        wait("extensions loaded", 600_000) { ExtensionManager.state.value.ready }
        val installed = ExtensionManager.state.value.installed.count { it.enabled }
        val feed = ExtensionManager.feedProviders(OnlineSettings.adult.value, OnlineSettings.adultPrivate.value).map { it.name }
        log("installed(enabled)=$installed providers=${ExtensionManager.providers().size} feed=${feed.size}")
        FirstRun.toTabs(rule)
        FirstRun.tapVisible(rule, "nav_tab_yumix"); rule.waitForIdle()
        FirstRun.tapVisible(rule, "quick_card_hues"); rule.waitForIdle()
        wait("Yumix with its filter", 180_000) { has("online_filter") }
        FirstRun.tapVisible(rule, "online_filter")
        wait("the Show videos from sheet") { has("online_filter_sheet") }
        FirstRun.shot("gr44show_sheet_top")
        // r44 N8: provider headers first (CloudStream, Yumeiro, ...); open every one so all rows can be counted.
        rule.onAllNodes(SemanticsMatcher("tag") { it.config.contains(SemanticsProperties.TestTag) && it.config[SemanticsProperties.TestTag].startsWith("online_filter_provider_") }, true)
            .fetchSemanticsNodes().size.let { log("provider headers: $it") }
        openAllProviders()
        val seen = rowsSeen(feed.toSet())
        FirstRun.shot("gr44show_sheet_end")
        val line = "installed=$installed feed=${feed.size} rows=${seen.size} missing=${(feed - seen).take(10)}"
        log(line)
        val pass = feed.size >= 100 && seen.size >= feed.size
        log("GR44_SHOW ${if (pass) "PASS" else "FAIL"} $line")
        assertTrue("every feed extension is a row in Show videos from: $line", pass)
    }

    /**
     * r44 N3 (owner: "start empty, only Yumeiro by default"): a new profile sees none of the main profile's
     * CloudStream extensions, only Yumeiro's own sources; back on the main profile everything is there again.
     */
    @Test fun b_newProfileStartsWithOnlyYumeiro() {
        installRepos()
        val adult = OnlineSettings.adult.value; val priv = OnlineSettings.adultPrivate.value
        runBlocking { ExtensionManager.ensureLoaded(ctx) }
        val mainCount = ExtensionManager.feedProviders(adult, priv).size
        val prof = dev.asfakul.yumeiro.profiles.Profiles.add(ctx, "R44 Second", dev.asfakul.yumeiro.profiles.Profiles.all(ctx).first().tone)
        try {
            dev.asfakul.yumeiro.profiles.Profiles.select(ctx, prof.id)
            runBlocking { ExtensionManager.unloadAllForSpeedTest(); ExtensionManager.ensureLoaded(ctx) }
            val second = ExtensionManager.feedProviders(adult, priv)
            val desc = second.map { it.name + "=" + dev.asfakul.yumeiro.sources.SourceHub.ecosystemOf(it).label }
            val foreign = second.filter { it.sourcePlugin != null }
            log("main=$mainCount second=${second.size} $desc")
            val ok = mainCount >= 100 && foreign.isEmpty()
            log("GR44_PROFILE ${if (ok) "PASS" else "FAIL"} main=$mainCount second=${second.size} foreignCloudStream=${foreign.size}")
            assertTrue("a new profile has none of the main profile's CloudStream extensions: $desc", ok)
        } finally {
            dev.asfakul.yumeiro.profiles.Profiles.select(ctx, dev.asfakul.yumeiro.profiles.Profiles.DEFAULT)
            runBlocking { ExtensionManager.unloadAllForSpeedTest(); ExtensionManager.ensureLoaded(ctx) }
            runCatching { dev.asfakul.yumeiro.profiles.Profiles.remove(ctx, prof.id) }
        }
        val back = ExtensionManager.feedProviders(adult, priv).size
        log("GR44_PROFILE_BACK main again=$back (was $mainCount)")
        assertTrue("the main profile keeps its extensions: $back vs $mainCount", back >= mainCount)
    }

    private fun openAllProviders() {
        val tags = rule.onAllNodes(SemanticsMatcher("tag") { it.config.contains(SemanticsProperties.TestTag) && it.config[SemanticsProperties.TestTag].startsWith("online_filter_provider_") }, true)
            .fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
        tags.forEach { t ->
            val n = rule.onAllNodesWithTag(t, true)
            if (n.fetchSemanticsNodes().isNotEmpty() && n[0].fetchSemanticsNode().config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Collapsed") { n[0].performClick(); rule.waitForIdle() }
        }
    }
}
