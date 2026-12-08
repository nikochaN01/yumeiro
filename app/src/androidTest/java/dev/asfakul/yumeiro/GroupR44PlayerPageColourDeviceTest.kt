/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.ui.theme.AppThemeLayer
import dev.asfakul.yumeiro.ui.theme.ForceDarkTheme
import dev.asfakul.yumeiro.ui.theme.LocalMtPalette
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import dev.asfakul.yumeiro.ui.theme.PosterTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * r44 N1 (owner): the player took the poster's colours only over the video; the watch page under it (details,
 * sources, episodes) stayed in the plain theme. A red poster: the colours inside the watch page's layer must turn
 * to its hue, like the controls. Log tag YuR44Col; "GR44_COLOUR PASS".
 */
@RunWith(AndroidJUnit4::class)
class GroupR44PlayerPageColourDeviceTest {
    @get:Rule val hang = HangDumpRule()
    @get:Rule val rule = createComposeRule()
    private fun log(s: String) = Log.i("YuR44Col", s)
    private fun hue(c: Color) = FloatArray(3).also { android.graphics.Color.RGBToHSV((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), it) }[0]

    @Test fun watchPageTakesThePosterColours() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        PosterTheme.enabled.value = true
        val f = File(ctx.cacheDir, "gr44_red_poster.png")
        Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(200, 30, 40)) }
            .compress(Bitmap.CompressFormat.PNG, 100, f.outputStream())
        var appAccent = Color.Unspecified; var controls = Color.Unspecified; var page = Color.Unspecified
        rule.setContent {
            MTPlayerTheme {
                appAccent = LocalMtPalette.current.accent
                ForceDarkTheme(posterUrl = f.toURI().toString()) {
                    val c = LocalMtPalette.current.accent
                    SideEffect { controls = c }
                    AppThemeLayer {
                        val a = LocalMtPalette.current.accent
                        SideEffect { page = a }
                    }
                }
            }
        }
        val end = SystemClock.uptimeMillis() + 15_000
        fun red(c: Color) = c != Color.Unspecified && hue(c).let { it < 20f || it > 340f }
        while (SystemClock.uptimeMillis() < end && !(red(controls) && red(page))) { rule.waitForIdle(); SystemClock.sleep(200) }
        val line = "app=${hue(appAccent)} controls=${hue(controls)} page=${hue(page)}"
        log(line)
        val pass = red(controls) && red(page) && page != appAccent
        log("GR44_COLOUR ${if (pass) "PASS" else "FAIL"} $line")
        assertTrue(line, pass)
    }
}
