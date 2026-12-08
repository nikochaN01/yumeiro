/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.profiles.Profiles
import dev.asfakul.yumeiro.ui.components.YU_SHEET_TAG
import dev.asfakul.yumeiro.ui.theme.AccentTone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * r42 (owner, 08:34): "why is the modal transparent, not blurred like the bottom nav bar?" Measured on the screen,
 * in the real app: the PIN sheet opens over the Profiles page and the sheet's top strip (the drag-handle row, no
 * content there) is compared with the same strip of the page shot just before.
 *
 * - glass: the page must show through (the strip's column brightness follows the page's, r >= 0.5, and varies);
 * - frosted: the page's sharp edges must be gone (edge energy under 8 % of the page's).
 *
 * A dense sheet fails "glass"; thin glass over a sharp page (r41 on phones that report window blur and never draw
 * it) fails "frosted". Screenshots r42_frost_*; log tag YuFrost42; GR42_FROST_RESULT PASS.
 */
@RunWith(AndroidJUnit4::class)
class GroupR42FrostDeviceTest {
    @get:Rule(order = 0) val hang = HangDumpRule()
    @get:Rule(order = 1) val perms = StartupPermissionsRule()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<MainActivity>()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var added: String? = null
    private fun log(s: String) = Log.i("YuFrost42", s)
    private fun has(tag: String) = runCatching { rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun wait(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val done = runCatching { rule.waitUntil(ms) { runCatching(ok).getOrDefault(false) }; true }.getOrDefault(false)
        if (!done) FirstRun.shot("r42_frost_fail_" + what.filter { it.isLetterOrDigit() }.take(30))
        assertTrue("$what (after ${ms}ms) · ${FirstRun.onScreen(rule)}", done)
    }
    private fun screen(): Bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        .copy(Bitmap.Config.ARGB_8888, false)

    @After fun tearDown() { added?.let { runCatching { Profiles.remove(ctx, it) } } }

    @Test fun a_sheetIsFrostedGlassLikeTheDock() {
        val p = Profiles.add(ctx, "Frost", AccentTone.entries.first()); added = p.id
        assertTrue("PIN set", Profiles.setPin(ctx, p.id, "4826"))
        FirstRun.toTabs(rule)
        if (!Edition.isTv) FirstRun.touchMode()
        FirstRun.tapVisible(rule, if (Edition.isTv) "tv_nav_settings" else "nav_tab_settings")
        wait("Settings") { has("settings_home") }
        FirstRun.scrollTo(rule, "settings_cat_profiles")
        FirstRun.tapVisible(rule, "settings_cat_profiles")
        wait("Profiles page") { has("profiles_settings") }
        FirstRun.scrollTo(rule, "profile_row_${p.id}")
        rule.waitForIdle(); SystemClock.sleep(1_200)
        val page = screen()
        FirstRun.shot("r42_frost_0_page")
        repeat(3) { if (!has("pin_pad")) { FirstRun.tapVisible(rule, "profile_row_${p.id}"); runCatching { rule.waitUntil(5_000) { has("pin_pad") } } } }
        wait("the PIN pad sits in the Yumeiro sheet") { has("pin_pad") && has(YU_SHEET_TAG) }
        rule.waitForIdle(); SystemClock.sleep(1_800)
        val sheet = screen()
        FirstRun.shot("r42_frost_1_sheet")
        val m = FrostMeter.measure(page, sheet, ctx.resources.displayMetrics.density, handleRow = !Edition.isTv)
        log("GR42_FROST sdk=${android.os.Build.VERSION.SDK_INT} tv=${Edition.isTv} $m")
        assertTrue("found the sheet's top edge · $m", m.top > 0)
        assertTrue("the page behind the strip has detail to blur · $m", m.pageEdges >= 1.5)
        assertTrue("glass: the page shows through the sheet (r=${"%.2f".format(m.r)}, sd=${"%.2f".format(m.sd)}) · $m", m.r >= 0.5 && m.sd >= 0.6)
        assertTrue("frosted: the page's sharp edges are gone (${"%.3f".format(m.ratio)} of the page's) · $m", m.ratio <= 0.08)
        log("GR42_FROST_RESULT PASS")
    }
}

/** Pure pixel maths for [GroupR42FrostDeviceTest]. */
object FrostMeter {
    data class M(val top: Int, val y0: Int, val y1: Int, val pageEdges: Double, val sheetEdges: Double, val ratio: Double, val r: Double, val sd: Double)

    private fun luma(c: Int): Double = 0.2126 * ((c shr 16) and 255) + 0.7152 * ((c shr 8) and 255) + 0.0722 * (c and 255)

    /** The first row (from 25 % of the height down) where the sheet shot stops being the page under a uniform dim. */
    fun sheetTop(page: Bitmap, sheet: Bitmap): Int {
        val w = minOf(page.width, sheet.width); val h = minOf(page.height, sheet.height)
        val rowP = IntArray(w); val rowS = IntArray(w)
        var run = 0
        for (y in h / 4 until h - 4) {
            page.getPixels(rowP, 0, w, 0, y, w, 1); sheet.getPixels(rowS, 0, w, 0, y, w, 1)
            var sp = 0.0; var pp = 0.0
            for (x in w / 10 until w - w / 10) { val a = luma(rowP[x]); val b = luma(rowS[x]); sp += a * b; pp += a * a }
            val k = if (pp > 0) sp / pp else 0.0
            var res = 0.0; var n = 0
            for (x in w / 10 until w - w / 10) { res += abs(luma(rowS[x]) - k * luma(rowP[x])); n++ }
            if (res / n > 6.0) { run++; if (run >= 3) return y - 2 } else run = 0
        }
        return -1
    }

    fun measure(page: Bitmap, sheet: Bitmap, density: Float, handleRow: Boolean): M {
        val top = sheetTop(page, sheet)
        if (top < 0) return M(-1, 0, 0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val w = minOf(page.width, sheet.width)
        val y0 = top + (3 * density).toInt(); val y1 = top + ((if (handleRow) 9 else 7) * density).toInt()
        // The strip: clear of the rounded corners and (phones) of the handle in the middle.
        val xs = (w * 12 / 100 until w * 88 / 100).filter { !handleRow || it < w * 38 / 100 || it > w * 62 / 100 }
        fun edges(b: Bitmap): Double {
            var e = 0.0; var n = 0
            for (y in y0 until y1) for (x in xs) {
                if (x + 1 >= w) continue
                val c = luma(b.getPixel(x, y))
                e += abs(c - luma(b.getPixel(x + 1, y))) + abs(c - luma(b.getPixel(x, y + 1))); n++
            }
            return if (n == 0) 0.0 else e / n
        }
        val pe = edges(page); val se = edges(sheet)
        // Column brightness: the sheet's, against the page's softened by the blur radius.
        val cols = xs.toIntArray()
        fun col(b: Bitmap, x: Int): Double { var s = 0.0; for (y in y0 until y1) s += luma(b.getPixel(x, y)); return s / (y1 - y0) }
        val pRaw = DoubleArray(w) { col(page, it) }
        val rad = (28 * density / 2).toInt().coerceAtLeast(1)
        val pSoft = cols.map { x -> var s = 0.0; var n = 0; for (i in (x - rad)..(x + rad)) if (i in 0 until w) { s += pRaw[i]; n++ }; s / n }
        val sCol = cols.map { col(sheet, it) }
        val ma = pSoft.average(); val mb = sCol.average()
        var cov = 0.0; var va = 0.0; var vb = 0.0
        for (i in cols.indices) { val a = pSoft[i] - ma; val b = sCol[i] - mb; cov += a * b; va += a * a; vb += b * b }
        val r = if (va > 0 && vb > 0) cov / sqrt(va * vb) else 0.0
        val sd = sqrt(vb / cols.size)
        return M(top, y0, y1, pe, se, if (pe > 0) se / pe else 1.0, r, sd)
    }
}
