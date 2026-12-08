/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.data.model.VideoItem
import dev.asfakul.yumeiro.player.PlaybackDiagnostics
import dev.asfakul.yumeiro.player.PlaybackSession
import dev.asfakul.yumeiro.ui.viewmodel.MainViewModel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * r44 N13 (owner: "the seekbar is fat in height; see how AnymeX and Zangetsu size theirs and make it thin"). AnymeX's
 * and Zangetsu's bars are about 5 dp; Material's default track is 16 dp. A real local video plays, is paused at
 * half way, and the drawn track is measured on a screenshot: the played part's thickness one quarter along the bar
 * must be at most 6 dp. Log tag YuR44Seek; "GR44_SEEK PASS".
 */
@RunWith(AndroidJUnit4::class)
class GroupR44SeekBarDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private fun has(tag: String) = rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty()
    private fun log(s: String) = Log.i("YuR44Seek", s)

    @Test fun seekBarIsThin() {
        FirstRun.toTabs(rule)
        val dir = File(ctx.getExternalFilesDir(null), "r44seek").apply { mkdirs() }
        val f = File(dir, "plain.mp4").apply { writeBytes(inst.context.assets.open("seek_plain60.mp4").use { it.readBytes() }) }
        val item = VideoItem(id = "r44-seek", title = "Seek bar", durationMs = 60_000L, uri = Uri.fromFile(f).toString(), playbackPositionMs = 0L)
        rule.runOnUiThread { ViewModelProvider(rule.activity)[MainViewModel::class.java].playVideo(item) }
        rule.waitUntil(120_000) { PlaybackDiagnostics.state.value.firstFrame }
        inst.runOnMainSync { PlaybackSession.playerForTest?.pause() }
        if (!has("video_seekbar")) { rule.onNodeWithTag("video_player_root", true).performClick(); rule.waitUntil(10_000) { has("video_seekbar") } }
        rule.onAllNodesWithTag("video_seekbar", true)[0].performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        Thread.sleep(1200); rule.waitForIdle()
        if (!has("video_seekbar")) { rule.onNodeWithTag("video_player_root", true).performClick(); rule.waitUntil(10_000) { has("video_seekbar") } }
        val r = rule.onAllNodesWithTag("video_seekbar", true)[0].fetchSemanticsNode().boundsInRoot
        inst.waitForIdleSync()
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot()
        File(dir, "gr44_seek.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        // The root's origin is the window's; the player is full screen, so screen = root coordinates (plus any offset
        // of the content view, read from the activity).
        val loc = IntArray(2); rule.activity.window.decorView.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(loc)
        val x = (loc[0] + r.left + r.width * 0.25f).toInt().coerceIn(0, bmp.width - 1)
        val cy = (loc[1] + r.top + r.height / 2f).toInt().coerceIn(0, bmp.height - 1)
        val c = bmp.getPixel(x, cy)
        fun near(p: Int) = abs(Color.red(p) - Color.red(c)) + abs(Color.green(p) - Color.green(c)) + abs(Color.blue(p) - Color.blue(c)) < 60
        var up = cy; while (up > 0 && near(bmp.getPixel(x, up - 1))) up--
        var down = cy; while (down < bmp.height - 1 && near(bmp.getPixel(x, down + 1))) down++
        val density = ctx.resources.displayMetrics.density
        val thickDp = (down - up + 1) / density
        val line = "track=${"%.1f".format(thickDp)}dp at x=$x y=$cy colour=#${Integer.toHexString(c)} bar=${r.height / density}dp"
        val pass = thickDp in 2f..6f
        log("GR44_SEEK ${if (pass) "PASS" else "FAIL"} $line")
        f.delete()
        assertTrue(line, pass)
    }
}
