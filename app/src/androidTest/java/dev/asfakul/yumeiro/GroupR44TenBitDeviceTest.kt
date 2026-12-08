/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.data.model.VideoItem
import dev.asfakul.yumeiro.player.PlaybackDiagnostics
import dev.asfakul.yumeiro.player.PlaybackSession
import dev.asfakul.yumeiro.ui.viewmodel.MainViewModel
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * r44 N12 (owner: "10-bit Telegram videos are not playing; audit Hikari and TMPlayer"). Telegram videos reach the
 * same player as local files (a progressive stream from the local server), so the decode is tested with real 10-bit
 * files: 6 s 640x360 H.264 High 10 in MKV (the usual anime upload, which no Android decoder plays) and HEVC Main 10
 * in MP4. Each must show its first frame and play past 2 s under the default decoder setting (Auto). The decoder in
 * use is logged. Log tag YuR44TenBit; "GR44_TENBIT PASS".
 */
@RunWith(AndroidJUnit4::class)
class GroupR44TenBitDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private fun log(s: String) = Log.i("YuR44TenBit", s)

    private fun position(): Long { var p = 0L; inst.runOnMainSync { p = PlaybackSession.playerForTest?.currentPosition ?: 0L }; return p }

    private fun play(asset: String): String {
        val dir = File(ctx.getExternalFilesDir(null), "r44tenbit").apply { mkdirs() }
        val f = File(dir, asset).apply { writeBytes(inst.context.assets.open(asset).use { it.readBytes() }) }
        var decoder = "?"
        val item = VideoItem(id = "r44-$asset", title = asset, durationMs = 6_000L, uri = Uri.fromFile(f).toString(), playbackPositionMs = 0L)
        rule.runOnUiThread { ViewModelProvider(rule.activity)[MainViewModel::class.java].playVideo(item) }
        val listener = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(e: AnalyticsListener.EventTime, name: String, at: Long, took: Long) { decoder = name }
        }
        var attached = false
        // waitUntil drives the Compose test clock (a Thread.sleep loop never let the player screen compose at all).
        runCatching {
            rule.waitUntil(60_000) {
                if (!attached) inst.runOnMainSync { PlaybackSession.playerForTest?.let { it.addAnalyticsListener(listener); attached = true } }
                val st = PlaybackDiagnostics.state.value
                st.uri.contains(asset) && st.firstFrame && position() >= 2_000
            }
        }
        val st = PlaybackDiagnostics.state.value
        val ok = st.uri.contains(asset) && st.firstFrame && position() >= 2_000
        val line = "$asset ok=$ok frame=${st.firstFrame} ${st.width}x${st.height} pos=${position()} decoder=$decoder err=${st.error}"
        log(line)
        inst.runOnMainSync { PlaybackSession.playerForTest?.removeAnalyticsListener(listener) }
        rule.runOnUiThread { ViewModelProvider(rule.activity)[MainViewModel::class.java].closeVideoPlayer() }
        Thread.sleep(800)
        f.delete()
        return if (ok) "" else line
    }

    @Test fun tenBitVideosPlay() {
        FirstRun.toTabs(rule)
        val fails = listOf("r44_hi10_h264.mkv", "r44_main10_hevc.mp4").map { play(it) }.filter { it.isNotEmpty() }
        log("GR44_TENBIT ${if (fails.isEmpty()) "PASS" else "FAIL $fails"}")
        assertTrue(fails.toString(), fails.isEmpty())
    }
}
