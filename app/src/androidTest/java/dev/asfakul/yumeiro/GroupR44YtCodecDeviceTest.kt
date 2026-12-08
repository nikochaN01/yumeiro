/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.online.download.OnlineDownloads
import dev.asfakul.yumeiro.online.download.YtDownloadOptions
import dev.asfakul.yumeiro.online.download.YtDownloads
import dev.asfakul.yumeiro.youtube.YouTube
import dev.asfakul.yumeiro.youtube.YtItem
import dev.asfakul.yumeiro.youtube.YtPrefs
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

/**
 * r44 N7 (owner): the YouTube download popup showed no audio format and Settings → YouTube's codec had no effect.
 * With VP9 set in Settings, a video offering H.264 / VP9 / AV1 + AAC / Opus: the popup opens on VP9, each codec chip
 * names its audio ("VP9 + Opus"), audio-only choices name their codec, and Download without touching a chip queues
 * VP9. (CI IPs get YouTube's bot wall, so the stream list is built locally as in GroupR39MediaDeviceTest; the popup
 * and the queue are the real ones.) Log tag YuR44Yt; "GR44_YT PASS".
 */
@RunWith(AndroidJUnit4::class)
class GroupR44YtCodecDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val perms = StartupPermissionsRule()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<MainActivity>()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val queued = mutableListOf<String>()
    private var before = YtDownloadOptions.Codec.AUTO
    private fun log(s: String) = Log.i("YuR44Yt", s)
    private fun has(t: String) = runCatching { rule.onAllNodesWithTag(t, true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun settle(ms: Long = 500) { rule.waitForIdle(); SystemClock.sleep(ms); rule.waitForIdle() }
    private fun waitFor(ms: Long = 20_000, ok: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { if (runCatching(ok).getOrDefault(false)) return true; settle(250) }
        return false
    }
    private fun stream(n: Int, w: Int, h: Int, codec: String, fmt: MediaFormat) = VideoStream.Builder()
        .setId("$n").setContent("https://invalid.example/yumeiro-r44/v$n", true)
        .setMediaFormat(fmt).setIsVideoOnly(true).setResolution("${h}p")
        .setItagItem(ItagItem.getItag(n).apply { width = w; height = h; setCodec(codec); bitrate = h * 2_000 }).build()
    private fun chips(prefix: String) = rule.onAllNodes(SemanticsMatcher("chip") { n -> n.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith(prefix) }, false)
        .fetchSemanticsNodes().map { n -> Triple(n.config.getOrElse(SemanticsProperties.TestTag) { "" }, n.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString { it.text }, n.config.getOrElse(SemanticsProperties.Selected) { false }) }

    @After fun tearDown() {
        runCatching { YtPrefs.setCodec(ctx, before) }
        runCatching { dev.asfakul.yumeiro.ui.screens.downloads.DownloadPrompt.dismiss() }
        queued.forEach { id -> runCatching { OnlineDownloads.delete(ctx, id) } }
    }

    @Test fun popupFollowsSettingsAndShowsRealFormats() {
        FirstRun.toTabs(rule)
        YtPrefs.init(ctx); before = YtPrefs.codec.value
        YtPrefs.setCodec(ctx, YtDownloadOptions.Codec.VP9)
        val id = "YumeiroR44y"
        val info = StreamInfo(0, YouTube.watchUrl(id), YouTube.watchUrl(id), StreamType.VIDEO_STREAM, id, "Yu R44 codecs", 0)
        info.videoOnlyStreams = listOf(
            stream(137, 1920, 1080, "avc1.640028", MediaFormat.MPEG_4), stream(248, 1920, 1080, "vp9", MediaFormat.WEBM),
            stream(399, 1920, 1080, "av01.0.08M.08", MediaFormat.MPEG_4),
        )
        info.videoStreams = emptyList()
        info.audioStreams = listOf(
            AudioStream.Builder().setId("140").setContent("https://invalid.example/yumeiro-r44/a140", true)
                .setMediaFormat(MediaFormat.M4A).setAverageBitrate(128).setItagItem(ItagItem.getItag(140)).build(),
            AudioStream.Builder().setId("251").setContent("https://invalid.example/yumeiro-r44/a251", true)
                .setMediaFormat(MediaFormat.WEBMA_OPUS).setAverageBitrate(160).setItagItem(ItagItem.getItag(251)).build(),
        )
        val choices = YtDownloads.options(info)
        val item = YtItem(id = id, url = YouTube.watchUrl(id), title = "Yu R44 codecs", channel = "Yumeiro")
        rule.runOnUiThread { dev.asfakul.yumeiro.ui.screens.online.askYouTubeInSharedPopup(ctx, item, choices) }
        val popup = waitFor { has("download_track_codec") }
        val codecChips = chips("download_track_codec_")
        val audioChips = chips("download_track_audio_")
        FirstRun.shot("gr44_yt_popup")
        log("codec=$codecChips audio=$audioChips")
        val selected = codecChips.firstOrNull { it.third }?.second.orEmpty()
        if (popup) { rule.onAllNodesWithTag("download_confirm_start", true)[0].performClick(); settle() }
        val q = if (waitFor(15_000) { OnlineDownloads.items.value.any { it.ytId == id } }) OnlineDownloads.items.value.first { it.ytId == id } else null
        q?.let { queued += it.id }
        val line = "popup=$popup selected='$selected' codecChips=${codecChips.map { it.second }} audioChips=${audioChips.map { it.second }} queuedVideo=${q?.videoItag} audio=${q?.audioItag}"
        log(line)
        val pass = popup && selected.startsWith("VP9") &&
            codecChips.any { it.second == "VP9 + Opus" } && codecChips.any { it.second == "H.264 + AAC" } &&
            audioChips.any { it.second.contains("Opus") } && audioChips.any { it.second.contains("AAC") } &&
            q?.videoItag == 248 && q.audioItag == 251
        log("GR44_YT ${if (pass) "PASS" else "FAIL"} $line")
        assertTrue(line, pass)
    }
}
