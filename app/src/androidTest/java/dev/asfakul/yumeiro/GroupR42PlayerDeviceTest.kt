/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.data.model.VideoItem
import dev.asfakul.yumeiro.ui.screens.video.ResumePill
import dev.asfakul.yumeiro.ui.screens.video.VideoPlayerActionRow
import dev.asfakul.yumeiro.ui.screens.video.VideoPlayerCenterControls
import dev.asfakul.yumeiro.ui.screens.video.VideoPlayerTopBar
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import dev.asfakul.yumeiro.ui.theme.Palettes
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * r42 (owner, 08:51 / 08:55): the player at AnymeX's measures, no dot under an active button, a small centred resume
 * notice, and long sheets that stop under the status bar. Real layout on the emulator (bounds in dp, pixels for the dot).
 * Log tag YuPlayer42, metrics line "GR42_PLAYER".
 */
@RunWith(AndroidJUnit4::class)
class GroupR42PlayerDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val density get() = rule.activity.resources.displayMetrics.density
    private fun log(s: String) = Log.i("YuPlayer42", s)
    private fun dp(tag: String): Pair<Float, Float> {
        val r = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        return (r.width / density) to (r.height / density)
    }
    private val video = VideoItem(id = "t", title = "A long episode title that runs past the bar", durationMs = 60_000, uri = "content://t", resolution = "1080p", folderName = "Series")

    @Test fun a_playerButtonsAtAnymexMeasures() {
        rule.setContent {
            MTPlayerTheme(Palettes.Dark) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    VideoPlayerTopBar(
                        video = video, currentSpeed = 1f, isPipSupported = false, onBackClick = {}, onAudioTrackClick = {},
                        onSubtitleClick = {}, onSpeedClick = {}, onAspectRatioClick = {}, onPipClick = {}, onInfoClick = {},
                        onLockClick = {}, actionsBelow = true, modifier = Modifier.align(Alignment.TopCenter),
                    )
                    VideoPlayerCenterControls(
                        isPlaying = false, onRewind10s = {}, onPlayPause = {}, onForward10s = {},
                        hasPrevious = true, hasNext = true, modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
        rule.waitForIdle()
        val back = dp("video_player_back_btn")
        val play = dp("video_play_pause_btn")
        log("GR42_PLAYER back=$back play=$play")
        assertTrue("Back is AnymeX's 48 dp primary tile: $back", abs(back.first - 48f) <= 1f && abs(back.second - 48f) <= 1f)
        assertTrue("play / pause is an 80 dp target: $play", abs(play.first - 80f) <= 1f)
    }

    /** The CC button is on (accent); under its tile (the slot's bottom 4 dp) no accent pixel may show: no dot. */
    @Test fun b_noDotUnderAnActiveButton() {
        rule.setContent {
            MTPlayerTheme(Palettes.Dark) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    VideoPlayerActionRow(
                        currentSpeed = 1.5f, isPipSupported = false, qualityLabel = null, captionsOn = true, sleepLabel = null,
                        enhanceLabel = null, rotationDegrees = 0, onQualityClick = {}, onAudioTrackClick = {}, onCaptionsToggle = {},
                        onSubtitleClick = {}, onSpeedClick = {}, onSpeedLongClick = {}, onAspectRatioClick = {}, onPipClick = {},
                        onInfoClick = {}, onRotateClick = {}, onRotateReset = {}, onLockClick = {}, onSleepTimerClick = {},
                        onEnhanceClick = {}, onOpenInClick = null,
                    )
                }
            }
        }
        rule.waitForIdle()
        val img = rule.onNodeWithTag("video_cc_btn", useUnmergedTree = true).captureToImage()
        val px = IntArray(img.width * img.height); img.readPixels(px)
        val accent = Palettes.Dark.accent.toArgb()
        fun near(c: Int) = abs(((c shr 16) and 255) - ((accent shr 16) and 255)) < 40 &&
            abs(((c shr 8) and 255) - ((accent shr 8) and 255)) < 40 && abs((c and 255) - (accent and 255)) < 40 &&
            ((c shr 8) and 255) > 90
        val band = (4 * density).toInt().coerceAtMost(img.height)
        var hits = 0
        for (y in img.height - band until img.height) for (x in 0 until img.width) if (near(px[y * img.width + x])) hits++
        var iconHits = 0
        for (p in px) if (near(p)) iconHits++
        log("GR42_PLAYER dot band=${band}px hits=$hits iconAccent=$iconHits size=${img.width}x${img.height}")
        assertTrue("the active button is tinted (accent pixels: $iconHits)", iconHits > 20)
        assertTrue("no accent dot under the active button ($hits accent pixels in the bottom 4 dp)", hits == 0)
    }

    @Test fun c_resumeNoticeIsSmall() {
        rule.setContent {
            MTPlayerTheme(Palettes.Dark) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    ResumePill(playbackPositionMs = 754_000L, onRestart = {}, onDismiss = {})
                }
            }
        }
        rule.waitForIdle()
        val pill = dp("video_resume_pill")
        log("GR42_PLAYER resume=$pill")
        assertTrue("the resume notice is at most 36 dp tall: $pill", pill.second <= 36f)
    }

    /** A sheet taller than the screen stops well under the status bar (it used to reach the top bezel). */
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun d_longSheetStopsUnderTheStatusBar() {
        rule.runOnUiThread { rule.activity.enableEdgeToEdge() }
        rule.setContent {
            MTPlayerTheme(Palettes.Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF202020))) {
                    dev.asfakul.yumeiro.ui.components.YuSheet(onDismissRequest = {}, frost = false) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("r42_long_body")) {
                            repeat(40) { Box(Modifier.fillMaxWidth().height(64.dp)) }
                        }
                    }
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("r42_long_body", true).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle(); android.os.SystemClock.sleep(1_200); rule.waitForIdle()
        val top = rule.onNodeWithTag("r42_long_body", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.top
        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(rule.activity.window.decorView)
        val bar = insets?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())?.top ?: 0
        val gapDp = (top - bar) / density
        log("GR42_PLAYER sheetTop=${top / density}dp statusBar=${bar / density}dp gap=${gapDp}dp")
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        assertTrue("the sheet's content starts at least 32 dp under the status bar (gap $gapDp dp)", gapDp >= 32f)
    }
}

/**
 * r42 (owner, 08:55): "all the toast is shown in the middle of the screen; it should be at the bottom, over the bottom
 * nav". In the real app on Home: the message's bottom edge must sit just over the dock (2..20 dp above its top).
 */
@RunWith(AndroidJUnit4::class)
class GroupR42ToastDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val perms = StartupPermissionsRule()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<MainActivity>()
    private fun log(s: String) = Log.i("YuPlayer42", s)
    private fun has(tag: String) = runCatching { rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    @Test fun a_toastSitsOverTheDock() {
        FirstRun.toTabs(rule)
        if (Edition.isTv) return // the TV layout has no bottom dock (rail on the left); its place is unchanged
        FirstRun.touchMode()
        rule.waitUntil(20_000) { has("app_dock") }
        rule.waitForIdle(); android.os.SystemClock.sleep(800)
        rule.runOnUiThread { dev.asfakul.yumeiro.ui.components.AppMessages.show(rule.activity, "r42 toast place") }
        rule.waitUntil(10_000) { has("app_message") }
        rule.waitForIdle(); android.os.SystemClock.sleep(900); rule.waitForIdle()
        val d = rule.activity.resources.displayMetrics.density
        val msg = rule.onAllNodesWithTag("app_message", true).fetchSemanticsNodes().first().boundsInWindow
        val dock = rule.onAllNodesWithTag("app_dock", true).fetchSemanticsNodes().first().boundsInWindow
        val screenH = rule.activity.window.decorView.height
        val gap = (dock.top - msg.bottom) / d
        log("GR42_TOAST msgBottom=${msg.bottom / d} dockTop=${dock.top / d} screen=${screenH / d} gap=$gap")
        FirstRun.shot("r42_toast_place")
        assertTrue("the message sits just over the dock (gap $gap dp)", gap in 2f..20f)
        assertTrue("the message is in the bottom part of the screen", msg.bottom > screenH * 0.70f)
    }
}
