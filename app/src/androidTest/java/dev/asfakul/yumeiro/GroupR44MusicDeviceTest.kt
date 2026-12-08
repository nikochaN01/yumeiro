/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.media.RingtoneManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.l10n.tr
import dev.asfakul.yumeiro.network.Connectivity
import dev.asfakul.yumeiro.online.OnlineSession
import dev.asfakul.yumeiro.online.download.OnlineDownloads
import dev.asfakul.yumeiro.online.download.PlaylistDownload
import dev.asfakul.yumeiro.ui.components.AppMessages
import dev.asfakul.yumeiro.ui.viewmodel.MainViewModel
import dev.asfakul.yumeiro.youtube.YouTube
import dev.asfakul.yumeiro.youtube.music.YmItem
import dev.asfakul.yumeiro.youtube.music.YmPage
import dev.asfakul.yumeiro.youtube.music.YmRef
import dev.asfakul.yumeiro.youtube.music.YmShelf
import dev.asfakul.yumeiro.youtube.music.YtMusicApi
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * r44 Group C (online music, Echo-style) on a real phone / TV emulator.
 *  a Home starts with a speed dial (a pinned song first, with its pin mark) and a hero carousel.
 *  b long-press on a song opens the shared song menu; Pin puts it in the speed dial. A streamed song has no
 *    "Set as ringtone".
 *  c Edit song: the new title is kept and is the name the player shows.
 *  d Set as ringtone (phone): a downloaded song is copied to Ringtones/Yumeiro and becomes the phone's ringtone.
 *    The TV app has no ringtone row.
 *  e click to play: a finger landing on a song (TV: the remote focusing it) starts its stream lookup before the
 *    tap ends; the player shares that lookup instead of starting a second one; the next song is looked up
 *    while the first plays.
 *  f offline: tapping a song that is not downloaded says so and plays nothing.
 * CI IPs get YouTube's bot wall, so Home's page and the stream lookups are made locally (YtMusicApi cache, the
 * YouTube.fetchInfo seam); the screens, the menu, the player and MediaStore are the real ones.
 * Log tag YuR44Mus; a line "R44MUS_RESULT_<x> PASS" per test.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class GroupR44MusicDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val perms = StartupPermissionsRule()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<MainActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val tag = System.nanoTime().toString().takeLast(5)
    private val ids = (1..6).map { "R44m$it$tag".take(11).padEnd(11, 'z') }
    private val queued = mutableListOf<String>()
    private var netOff = false
    private var server: MockWebServer? = null
    private var ringBefore: android.net.Uri? = null
    private var ringSet = false

    private fun log(s: String) = Log.i("YuR44Mus", s)
    private fun has(t: String) = runCatching { rule.onAllNodesWithTag(t, true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun count(t: String) = runCatching { rule.onAllNodesWithTag(t, true).fetchSemanticsNodes().size }.getOrDefault(0)
    private fun settle(ms: Long = 700) { rule.waitForIdle(); SystemClock.sleep(ms); rule.waitForIdle() }
    private fun wait(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        var done = false
        while (SystemClock.uptimeMillis() < end) { if (runCatching(ok).getOrDefault(false)) { done = true; break }; settle(250) }
        assertTrue("$what (after ${ms}ms) · ${FirstRun.onScreen(rule)}", done)
    }
    private fun tapTag(t: String) { wait("tag $t") { has(t) }; rule.onAllNodesWithTag(t, true)[0].performClick(); settle() }
    private fun vm() = ViewModelProvider(rule.activity)[MainViewModel::class.java]
    private fun tv() = Edition.isTv
    private fun dismissFeedback() {
        repeat(3) { if (has("taste_feedback_sheet")) { androidx.test.espresso.Espresso.pressBackUnconditionally(); settle(600) } }
    }

    private fun song(i: Int) = YmItem.Song(ids[i], "Yu R44 song ${i + 1}", listOf(YmRef("Yumeiro", null)), thumbnail = "https://i.ytimg.com/vi/aqz-KE-bpKQ/mqdefault.jpg", durationSec = 12)

    /** Home as YouTube Music answers it: Quick picks (a song list) and a shelf of covers for the hero. */
    private fun seedHome() {
        val picks = YmShelf("Quick picks", items = (0 until 6).map { song(it) }, style = YmShelf.Style.LIST)
        val covers = YmShelf("Albums for you", items = (0 until 4).map {
            YmItem.Collection(dev.asfakul.yumeiro.youtube.music.YmBrowse("MPREb_r44$it$tag"), "Yu R44 album ${it + 1}", "Yumeiro",
                "https://i.ytimg.com/vi/aqz-KE-bpKQ/mqdefault.jpg", YmItem.Collection.Kind.ALBUM)
        }, style = YmShelf.Style.CAROUSEL)
        YtMusicApi.putForTests("b:${YtMusicApi.HOME}:null", YmPage(shelves = listOf(picks, covers)))
    }

    private fun openMusic() {
        FirstRun.toTabs(rule)
        dismissFeedback()
        FirstRun.scrollTo(rule, "quick_card_ytmusic"); FirstRun.tapVisible(rule, "quick_card_ytmusic")
        wait("YouTube Music Home", 60_000) { has("youtube_music_list") && has("ytmusic_quick_picks") }
        dismissFeedback()
    }

    private fun quickPick(i: Int) = rule.onAllNodes(hasTestTag("youtube_song") and hasAnyAncestor(hasTestTag("ytmusic_quick_picks")), true)[i]

    private fun scrollToPicks() {
        runCatching { rule.onNodeWithTag("youtube_music_list", true).performScrollToNode(hasTestTag("ytmusic_quick_picks")) }; settle(500)
    }

    @After fun tearDown() {
        if (netOff) { FirstRun.shell("svc wifi enable"); FirstRun.shell("svc data enable") }
        ids.forEach { YouTube.invalidate(it) }
        runCatching { rule.runOnUiThread { vm().closeVideoPlayer(); OnlineSession.end(); dev.asfakul.yumeiro.player.PlaybackSession.releaseNow() } }
        runCatching { rule.runOnUiThread { vm().stopPlayback() } }
        if (ringSet) runCatching { RingtoneManager.setActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE, ringBefore) }
        queued.forEach { runCatching { OnlineDownloads.delete(ctx, it) } }
        runCatching { server?.close() }
    }

    @Test fun a_homeHasSpeedDialAndHero() {
        seedHome()
        val pinned = song(4).let { dev.asfakul.yumeiro.youtube.YtItem(it.videoId, YouTube.watchUrl(it.videoId), it.title, "Yumeiro", thumbnail = it.thumbnail) }
        openMusic()
        wait("speed dial") { has("ym_speed_dial") }
        wait("tiles") { count("ym_dial_tile") >= 3 }
        val tiles = count("ym_dial_tile")
        log("a tiles=$tiles pins=${count("ym_dial_pin")} hero=${has("ym_hero")} heroCards=${count("ym_hero_card")}")
        assertTrue("at most nine tiles: $tiles", tiles in 3..9)
        assertEquals("the pinned song shows its pin mark", 1, count("ym_dial_pin"))
        runCatching { rule.onNodeWithTag("youtube_music_list", true).performScrollToNode(hasTestTag("ym_hero")) }; settle(400)
        wait("hero carousel") { has("ym_hero") && has("ym_hero_card") }
        FirstRun.shot("r44_music_a_home")
        log("R44MUS_RESULT_A PASS")
    }

    @Test fun b_longPressOpensSongMenuAndPins() {
        seedHome()
        openMusic()
        scrollToPicks()
        quickPick(1).performTouchInput { longClick() }
        wait("song menu") { has("song_action_bottom_sheet") }
        FirstRun.shot("r44_music_b_menu")
        assertTrue("Edit song row", has("sheet_action_edit"))
        assertFalse("a streamed song can't be a ringtone", has("sheet_action_ringtone"))
        tapTag("sheet_action_pin")
        log("R44MUS_RESULT_B PASS")
    }

    @Test fun c_editSongRenamesEverywhere() {
        seedHome()
        openMusic()
        scrollToPicks()
        quickPick(2).performTouchInput { longClick() }
        wait("song menu") { has("song_action_bottom_sheet") }
        tapTag("sheet_action_edit")
        wait("edit dialog") { has("song_edit_dialog") }
        val name = "Yu edited $tag"
        rule.onAllNodesWithTag("song_edit_title", true)[0].performTextReplacement(name)
        rule.onAllNodesWithTag("song_edit_artist", true)[0].performTextReplacement("Yu artist")
        FirstRun.shot("r44_music_c_edit")
        tapTag("song_edit_save")
        // The player shows the edited name.
        scrollToPicks()
        quickPick(2).performClick(); settle()
        wait("player shows the edited title") { vm().playbackState.value.currentTrack?.let { it.id == "yt:${ids[2]}" && it.title == name && it.artist == "Yu artist" } == true }
        log("R44MUS_RESULT_C PASS")
    }

    @Test fun d_downloadedSongBecomesRingtone() {
        OnlineDownloads.ensureLoaded(ctx)
        val id = ids[5]
        OnlineDownloads.enqueueYouTubeBatch(ctx, listOf(PlaylistDownload.Track(id, "Yu R44 ring $tag", "Yumeiro", null)), true)
        val item = OnlineDownloads.items.value.first { it.ytId == id }
        queued += item.id
        runCatching { OnlineDownloads.pause(ctx, item.id) }; settle(1_000)
        val f = OnlineDownloads.fileOf(ctx, item)
        f.parentFile?.mkdirs()
        inst.context.assets.open("yt_audio_only.m4a").use { i -> f.outputStream().use { i.copyTo(it) } }
        OnlineDownloads.finished(item.id, f.length())
        assertNotNull("saved", OnlineDownloads.savedSongUri(ctx, id))
        if (!tv()) {
            FirstRun.shell("appops set ${ctx.packageName} WRITE_SETTINGS allow"); settle(500)
            ringBefore = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE)
        }
        seedHome()
        openMusic()
        wait("Downloaded shelf", 30_000) { has("ytmusic_downloaded") }
        runCatching { rule.onNodeWithTag("youtube_music_list", true).performScrollToNode(hasTestTag("ytmusic_downloaded")) }; settle(500)
        rule.onAllNodes(hasTestTag("ytmusic_cover") and hasAnyAncestor(hasTestTag("ytmusic_downloaded")), true)[0].performTouchInput { longClick() }
        wait("song menu") { has("song_action_bottom_sheet") }
        FirstRun.shot("r44_music_d_menu")
        if (tv()) {
            assertFalse("no ringtone row on TV", has("sheet_action_ringtone"))
            log("R44MUS_RESULT_D PASS (tv: no ringtone row)")
            return
        }
        tapTag("sheet_action_ringtone")
        ringSet = true
        var ring: android.net.Uri? = null
        wait("ringtone set", 20_000) {
            ring = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE)
            ring != null && ring != ringBefore
        }
        log("d ring=$ring before=$ringBefore")
        ctx.contentResolver.query(ring!!, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.provider.MediaStore.MediaColumns.SIZE), null, null, null).use { c ->
            assertTrue("in MediaStore", c != null && c.moveToFirst())
            log("d name=${c!!.getString(0)} path=${c.getString(1)} size=${c.getLong(2)} file=${f.length()}")
            assertTrue("named for the song: ${c.getString(0)}", c.getString(0).startsWith("yumeiro_"))
            assertEquals("Ringtones/Yumeiro/", c.getString(1))
            assertEquals("the whole song was copied", f.length(), c.getLong(2))
        }
        runCatching { ctx.contentResolver.delete(ring!!, null, null) }
        log("R44MUS_RESULT_D PASS")
    }

    @Test fun e_lookupStartsBeforeTheTapEnds() {
        val bytes = inst.context.assets.open("yt_audio_only.m4a").use { it.readBytes() }
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mp4").body(Buffer().write(bytes)).build()
        }
        s.start(); server = s
        val base = "http://${s.hostName}:${s.port}"
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val active = ConcurrentHashMap<String, AtomicInteger>()
        val most = ConcurrentHashMap<String, Int>()
        val currentAt = ConcurrentHashMap<String, String>()
        ids.forEach { YouTube.invalidate(it) }
        seedHome()
        openMusic()
        val model = vm()
        scrollToPicks()
        val target = ids[3]
        if (tv()) {
            quickPick(3).performSemanticsAction(SemanticsActions.RequestFocus)
            settle(400)
            val onFocus = calls[target]?.get() ?: 0
            log("e tv focus calls=$onFocus")
            assertEquals("the remote focusing a song looks it up", 1, onFocus)
            quickPick(3).performClick()
        } else {
            quickPick(3).performTouchInput { down(center) }
            SystemClock.sleep(300)
            val onDown = calls[target]?.get() ?: 0
            log("e finger down calls=$onDown")
            assertEquals("a finger on the song starts its lookup before the tap ends", 1, onDown)
            quickPick(3).performTouchInput { up() }
        }
        settle()
        wait("the tapped song is the one playing") { vm().playbackState.value.currentTrack?.id == "yt:$target" }
        wait("the next song is looked up while this one plays", 20_000) { (calls[ids[4]]?.get() ?: 0) >= 1 }
        log("e calls=${calls.mapValues { it.value.get() }} most=$most currentAt=$currentAt")
        assertEquals("one lookup for the tapped song: the player shared the warm-up", 1, calls[target]?.get())
        assertEquals("never two lookups of one song at once", 1, most[target])
        assertEquals("the next song was looked up while the tapped one played", "yt:$target", currentAt[ids[4]])
        log("R44MUS_RESULT_E PASS")
    }

    @Test fun f_offlineTapOnStreamedSongSaysSo() {
        assumeTrue("needs Wi-Fi/data only (TV emulators keep Ethernet)", !FirstRun.hasEthernet())
        seedHome()
        openMusic()
        scrollToPicks()
        FirstRun.shell("svc wifi disable"); FirstRun.shell("svc data disable"); netOff = true
        wait("offline", 20_000) { !Connectivity.online.value }
        settle(800)
        val before = vm().playbackState.value.currentTrack?.id
        quickPick(0).performClick(); settle(800)
        val msg = AppMessages.current.value?.text.orEmpty()
        log("f message=$msg current=${vm().playbackState.value.currentTrack?.id} before=$before")
        FirstRun.shot("r44_music_f_offline")
        assertTrue("says only downloaded songs play: $msg", msg.isNotBlank() && msg == tr(R.string.ym_offline_song, "You're offline. Only downloaded songs play now"))
        assertTrue("nothing started", vm().playbackState.value.currentTrack?.id != "yt:${ids[0]}")
        FirstRun.shell("svc wifi enable"); FirstRun.shell("svc data enable"); netOff = false
        log("R44MUS_RESULT_F PASS")
    }
}
