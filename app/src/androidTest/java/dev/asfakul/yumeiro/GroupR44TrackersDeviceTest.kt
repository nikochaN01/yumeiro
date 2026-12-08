/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.online.OnlineSettings
import dev.asfakul.yumeiro.sources.SourceHub
import dev.asfakul.yumeiro.sources.manga.MangaChapter
import dev.asfakul.yumeiro.sources.manga.MangaDetails
import dev.asfakul.yumeiro.sources.manga.MangaImage
import dev.asfakul.yumeiro.sources.manga.MangaListPage
import dev.asfakul.yumeiro.sources.manga.MangaPageRef
import dev.asfakul.yumeiro.sources.manga.MangaProvider
import dev.asfakul.yumeiro.tracking.TrackerLists
import dev.asfakul.yumeiro.ui.navigation.NavRequests
import dev.asfakul.yumeiro.ui.screens.manga.MangaDetailScreen
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * r44 (owner, message 17): "the details page only shows MAL tracking, but Yumeiro has lots of trackers". The title
 * page's tracking button must list every tracker for the kind of title (manga: AniList, MyAnimeList, Kitsu), show
 * each one's state, send a signed-out one to Settings → Tracking, and, signed in, show the title's list entry and
 * save a new status / progress. AniList is a local MockWebServer answering its real GraphQL shapes; the token is a
 * test value removed after. Log tag YuR44Trk; R44TRK_RESULT_<x> PASS.
 */
@RunWith(AndroidJUnit4::class)
class GroupR44TrackersDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val rule = createComposeRule()
    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val keys = listOf("anilist_token", "anilist_user", "kitsu_token", "kitsu_uid", "kitsu_user", "kitsu_expires", "kitsu_refresh")
    private val saved = HashMap<String, String?>()
    private val pid = "yu_test_r44trk"
    private val title = "YuTrk Frieren Journey"

    private fun log(s: String) = Log.i("YuR44Trk", s)
    private fun has(tag: String) = runCatching { rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun hasLabel(t: String) = runCatching { rule.onAllNodes(hasText(t, substring = true), true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun settle(ms: Long = 500) { rule.waitForIdle(); SystemClock.sleep(ms); rule.waitForIdle() }
    private fun wait(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val done = runCatching { rule.waitUntil(ms) { runCatching(ok).getOrDefault(false) }; true }.getOrDefault(false)
        if (!done) FirstRun.shot("r44_trk_fail_" + what.filter { it.isLetterOrDigit() }.take(30))
        assertTrue("$what (after ${ms}ms) · asked=$asked", done)
    }
    private fun click(tag: String) {
        wait("tag $tag") { has(tag) }
        rule.onAllNodesWithTag(tag, true).onFirst().also { runCatching { it.performScrollTo() } }.performClick(); settle()
    }

    private val provider = object : MangaProvider {
        override val id = pid
        override val name = "YuTrk source"
        override val lang = "en"
        override val ecosystem = "test"
        override val nsfw = false
        override val supportsLatest = false
        override val baseUrl: String? = null
        override suspend fun popular(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun latest(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun search(query: String, page: Int) = MangaListPage(emptyList(), false)
        override suspend fun details(url: String) = MangaDetails(id, url, title, null, author = "YuTrk Author")
        override suspend fun chapters(url: String) = (1..3).map { MangaChapter("$url/$it", "YuTrk Chapter $it", it.toFloat()) }
        override suspend fun pages(chapterUrl: String) = emptyList<MangaPageRef>()
        override suspend fun image(page: MangaPageRef) = MangaImage(ByteArray(0), null)
    }

    /** AniList's MediaListCollection with this title CURRENT at 3 / 12 (media id 901). */
    private val list = """{"data":{"MediaListCollection":{"lists":[{"entries":[{"status":"CURRENT","progress":3,"media":{"id":901,"episodes":null,
        "chapters":12,"seasonYear":2020,"title":{"userPreferred":"$title"},"coverImage":{"large":null}}},{"status":"PLANNING","progress":0,
        "media":{"id":902,"episodes":null,"chapters":40,"seasonYear":2019,"title":{"userPreferred":"YuTrk Another Manga"},"coverImage":{"large":null}}}]}]}}}"""

    @Before fun setUp() {
        keys.forEach { saved[it] = OnlineSettings.secret(it); OnlineSettings.setSecret(ctx, it, null) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body?.utf8().orEmpty()
                val auth = request.headers["Authorization"].orEmpty() == "Bearer r44-trk-anilist"
                if (request.url.encodedPath != "/anilist") return MockResponse.Builder().code(404).body("{}").build()
                val answer = when {
                    body.contains("SaveMediaListEntry") -> {
                        val v = JSONObject(body).optJSONObject("variables")
                        asked += "save:${v?.optInt("id")}:${v?.optString("s")}:${v?.optInt("p")}:$auth"
                        """{"data":{"SaveMediaListEntry":{"id":77}}}"""
                    }
                    body.contains("MediaListCollection") -> { asked += "list:" + (if (body.contains("\"MANGA\"")) "MANGA" else "ANIME") + ":$auth"; list }
                    else -> { asked += "other"; """{"data":{}}""" }
                }
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(answer).build()
            }
        }
        server.start()
        TrackerLists.hosts = TrackerLists.Hosts(anilist = "http://${server.hostName}:${server.port}/anilist")
        TrackerLists.forget()
        SourceHub.publishManga("yu_test_r44trk_bridge", listOf(provider))
        ctx.getSharedPreferences("title_track_v1", 0).edit().clear().commit()
    }

    @After fun tearDown() {
        keys.forEach { OnlineSettings.setSecret(ctx, it, saved[it]) }
        TrackerLists.hosts = TrackerLists.Hosts(); TrackerLists.forget()
        runCatching { SourceHub.remove("yu_test_r44trk_bridge") }
        ctx.getSharedPreferences("title_track_v1", 0).edit().clear().commit()
        runCatching { server.close() }
    }

    private fun openSheet() {
        rule.setContent { MTPlayerTheme { Box(Modifier.fillMaxSize()) { MangaDetailScreen(pid, "/yutrk/1", title, onBack = {}, onRead = { _, _ -> }) } } }
        wait("manga page loaded", 30_000) { hasLabel("YuTrk Author") }
        settle(800)
        val onlyMal = !has("track_button") && has("mal_track_button")
        log("buttons: track=${has("track_button")} mal=${has("mal_track_button")}")
        assertFalse("the title page only offers MyAnimeList tracking (no AniList / Kitsu)", onlyMal)
        click("track_button")
        wait("the tracking sheet") { has("track_sheet") }
    }

    @Test fun a_everyMangaTrackerIsListedAndSignedOutOnesGoToSettings() {
        openSheet()
        for (t in listOf("anilist", "mal", "kitsu")) wait("row $t") { has("track_row_$t") }
        assertFalse("Simkl is a film/series tracker, not for manga", has("track_row_simkl"))
        assertFalse("Trakt is a film/series tracker, not for manga", has("track_row_trakt"))
        assertTrue("AniList shows it is signed out", hasLabel("Not signed in"))
        FirstRun.shot("r44_trk_a_sheet")
        val routes = Collections.synchronizedList(ArrayList<String>())
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch { NavRequests.requests.collect { routes += it } }
        settle(300)
        click("track_signin_anilist")
        wait("Sign in opens Settings → Tracking") { routes.contains("settings/tracking") }
        scope.cancel()
        log("R44TRK_RESULT_A PASS")
    }

    @Test fun b_signedInShowsTheListEntryAndSavesProgress() {
        OnlineSettings.setSecret(ctx, "anilist_token", "r44-trk-anilist")
        OnlineSettings.setSecret(ctx, "anilist_user", "yur44trk")
        openSheet()
        wait("AniList finds the title on the list", 30_000) { asked.contains("list:MANGA:true") && has("track_progress_anilist") }
        assertTrue("on the list", hasLabel("On your list"))
        assertEquals("3 / 12", rule.onAllNodesWithTag("track_progress_anilist", true).onFirst().fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text })
        FirstRun.shot("r44_trk_b_entry")
        click("track_plus_anilist"); click("track_plus_anilist")
        wait("progress 5") { hasLabel("5 / 12") }
        click("track_save_anilist")
        wait("AniList received the new progress with the account token") { asked.contains("save:901:CURRENT:5:true") }
        // Completed fills the progress to the total.
        click("track_status_anilist_completed")
        wait("completed fills 12 / 12") { hasLabel("12 / 12") }
        click("track_save_anilist")
        wait("AniList received Completed") { asked.contains("save:901:COMPLETED:12:true") }
        FirstRun.shot("r44_trk_b_saved")
        log("asked=$asked")
        log("R44TRK_RESULT_B PASS")
    }
}
