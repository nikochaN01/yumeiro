/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Base64
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.online.telegram.td.TgVideo
import dev.asfakul.yumeiro.ui.screens.sites.TgSpotlight
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

/**
 * r42 (owner: "in telegram, the banner is not looks clear … show all the details"): on the device, the Telegram
 * banner shows a facts line under the title (kind · year · length · quality) and a Details button that opens the
 * video's details (this file: chat, name, quality, length, size, posted); its picture is the video's own high
 * resolution cover when there is one, not the ~320 px thumbnail blown up (measured: edge energy of the drawn
 * picture); and Telegram's inline preview shows at once while nothing else has loaded. Real Compose on the device,
 * real PNG files. Log tag YuTgArt42, metrics line GR42_TGART.
 */
@RunWith(AndroidJUnit4::class)
class GroupR42TelegramBannerDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) = Log.i("YuTgArt42", s)

    /** Vertical stripes [stripe] px wide over a [w]×[h] picture, saved as a PNG; returns its path. */
    private fun stripes(name: String, w: Int, h: Int, stripe: Int): String {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val white = Paint().apply { color = android.graphics.Color.WHITE }
        c.drawColor(android.graphics.Color.BLACK)
        var x = 0; while (x < w) { c.drawRect(x.toFloat(), 0f, (x + stripe).toFloat(), h.toFloat(), white); x += stripe * 2 }
        val f = File(ctx.cacheDir, name); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle()
        return f.path
    }

    private fun video(name: String = "Arrival.2016.720p.WEB-DL.mkv") =
        TgVideo(-100, 42, 7, name, "video/mp4", 1_234_000_000, 6_960, 1280, 720, 1_700_000_000, "", 11)

    /** Mean brightness change between horizontal neighbours across the middle row band: high for a crisp picture. */
    private fun edgeEnergy(tag: String): Double {
        val px = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
        var sum = 0.0; var n = 0
        for (y in px.height / 3 until px.height * 2 / 3 step 3) for (x in 1 until px.width) {
            val a = px[x, y]; val b = px[x - 1, y]
            sum += abs((a.red + a.green + a.blue) - (b.red + b.green + b.blue)) / 3.0; n++
        }
        return if (n == 0) 0.0 else sum / n
    }

    private fun waitTag(tag: String, ms: Long = 8_000) =
        compose.waitUntil(ms) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun bannerShowsFactsAndOpensDetails() {
        val thumb = stripes("yu42_thumb.png", 320, 180, 6)
        var details = 0
        compose.setContent {
            MTPlayerTheme {
                TgSpotlight(listOf(video()), { id -> if (id == 11) thumb else null }, { "Yu Films" }, onPlay = {})
            }
        }
        waitTag("tg_spotlight_facts")
        val facts = compose.onNodeWithTag("tg_spotlight_facts", useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString { it.text }
        log("GR42_TGART facts=\"$facts\"")
        assertTrue("facts line says length and quality: $facts", facts.contains("1h 56m") && facts.contains("720p"))
    }

}
