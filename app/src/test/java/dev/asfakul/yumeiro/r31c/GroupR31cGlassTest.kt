/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.r31c

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.asfakul.yumeiro.ui.components.YuSheetDefaults
import dev.asfakul.yumeiro.ui.theme.LiquidGlass
import dev.asfakul.yumeiro.ui.theme.MtPalette
import dev.asfakul.yumeiro.ui.theme.Palettes
import dev.asfakul.yumeiro.ui.theme.liquidSurfaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * r31 corrections group M: item 2 (liquid glass app-wide, feed under the dock, one backdrop, colour
 * combinations), item 7 theme part (player cards follow the theme) and item 11 modal part (one modal fill).
 */
class GroupR31cGlassTest {
    private val all = listOf(Palettes.Dark, Palettes.Light, Palettes.Afterglow, Palettes.Morning, Palettes.Noon, Palettes.Afternoon, Palettes.Evening, Palettes.Midnight)
    private val main = File("src/main/java/dev/asfakul/yumeiro")
    private fun src(path: String) = File(main, path).readText()

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f; val lb = b.luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    /** The label inks that sit on chrome / sheets. */
    private fun inks(p: MtPalette) = listOf(p.textPrimary, p.textSecondary, if (p.isDark) p.accentBright else p.accent)

    @Test fun a_chromeAndSheetsAreGlassOnEveryTheme() {
        for (p in all) {
            val s = p.liquidSurfaces()
            assertTrue("${p.scene} glass", s.glass.alpha < 1f)
            assertTrue("${p.scene} dock", s.navBar.alpha < 1f)
            assertTrue("${p.scene} music bar", s.miniPlayer.alpha < 1f)
            assertTrue("${p.scene} blurred chrome", LiquidGlass.fill(p, LiquidGlass.Level.CHROME, blur = true).alpha < 1f)
            if (p.isDark) assertTrue("${p.scene} sheet", YuSheetDefaults.container(p).alpha < 1f)
            // The tone stays: dark themes keep dark glass, light themes light glass.
            assertEquals(p.isDark, s.navBar.copy(alpha = 1f).luminance() < 0.5f)
        }
    }

    /** Worst case: the bar over a pure white (dark theme) or pure black (light theme) poster, without blur. */
    @Test fun b_chromeTextKeeps4_5ToOneOverAnyPoster() {
        for (p in all) {
            val worst = if (p.isDark) Color.White else Color.Black
            val bar = LiquidGlass.fill(p, LiquidGlass.Level.CHROME, blur = false).compositeOver(worst)
            for (ink in inks(p)) assertTrue("${p.scene} ${contrast(ink, bar)}", contrast(ink, bar) >= 4.5f)
        }
    }

    /** Worst case for a sheet: a dark sheet over a white page under the scrim, a light sheet over a black video. */
    @Test fun c_sheetTextKeeps4_5ToOne() {
        for (p in all) {
            val behind = if (p.isDark) Color.Black.copy(alpha = 0.56f).compositeOver(Color.White) else Color.Black
            val sheet = YuSheetDefaults.container(p).compositeOver(behind)
            for (ink in inks(p)) assertTrue("${p.scene} ${contrast(ink, sheet)}", contrast(ink, sheet) >= 4.5f)
        }
    }

    /** r41 item 62: a frosted sheet (page blurred behind, lighter dim) still keeps 4.5:1 over a white page. */
    @Test fun c2_frostedSheetTextKeeps4_5ToOne() {
        for (p in all) {
            val dim = YuSheetDefaults.glassDim(p.isDark, frosted = true)
            // r42: light frosted sheets sit on their white wash over the page; the worst page is black.
            val behind = if (p.isDark) Color.Black.copy(alpha = dim).compositeOver(Color.White)
                else YuSheetDefaults.glassWash(false).compositeOver(Color.Black)
            val sheet = YuSheetDefaults.container(p, frosted = true).compositeOver(behind)
            assertTrue("${p.scene} frosted sheet is glass", YuSheetDefaults.container(p, frosted = true).alpha < 0.9f)
            for (ink in inks(p)) assertTrue("${p.scene} frosted ${contrast(ink, sheet)}", contrast(ink, sheet) >= 4.5f)
        }
    }

    @Test fun d_blurOnlyOnAndroid12AndNotOnLowRam() {
        assertFalse(LiquidGlass.blurAllowed(30, lowRam = false))
        assertFalse(LiquidGlass.blurAllowed(34, lowRam = true))
        assertTrue(LiquidGlass.blurAllowed(31, lowRam = false))
    }

    /** One modal style: no ambient wash in dialogs, YuSheet fills from the one glass token with the rim. */
    @Test fun e_oneModalStyle() {
        val dialog = src("ui/components/TsukiDialog.kt")
        assertFalse("dialog sheets must not paint their own wash", dialog.contains("sheetWash"))
        val sheet = src("ui/components/YuSheet.kt")
        assertTrue(sheet.contains("val fill = YuSheetDefaults.container(palette, frosted, ambient)"))
        // r42: the blur is the app's own (a blurred copy of the page, like the dock), never the window manager's.
        assertTrue(sheet.contains(".frostBackdrop(backdrop"))
        assertFalse(sheet.contains("FLAG_BLUR_BEHIND"))
        assertTrue(sheet.contains("GlassStyle.rimBrush(palette"))
    }

    /** No solid parent behind the dock: the Yumix feed runs under it and the chrome blurs the pages. */
    @Test fun f_feedRunsUnderTheGlassDock() {
        val app = src("ui/screens/MTPlayerApp.kt")
        // r32 item 18: every phone tab page (Yumix included) runs under the see-through dock.
        assertTrue(app.contains("if (!tvLayout) 0.dp else maxOf(tabBottomH"))
        assertTrue(app.contains(".hazeSource(glassHaze)"))
        assertTrue("the one dock blurs the tab pages", app.contains("LocalGlassHaze provides (if (dockOnHome) glassHaze else null)"))
        assertTrue(app.contains("Modifier.hazeEffect(glassHaze)"))
        val bar = src("ui/components/MTBottomBar.kt")
        assertTrue(bar.contains(".liquidChrome()"))
        assertFalse("a shadow under see-through glass reads as a slab", bar.contains(".shadow("))
        assertTrue(src("ui/components/MiniPlayerBar.kt").contains(".liquidChrome()"))
        assertTrue(src("ui/screens/online/OnlineHomeScreen.kt").contains("bottom = maxOf(160.dp, bottomInset + 24.dp)"))
    }

    /** One constant background: these pages used a flat page colour instead of the shared backdrop. */
    @Test fun g_pagesUseTheOneBackdrop() {
        val pages = listOf(
            "ui/screens/sites/TelegramChannelScreen.kt", "ui/screens/sites/RedditScreen.kt", "ui/screens/sites/TelegramAccountScreen.kt",
            "ui/screens/sites/TelegramLibraryUi.kt", "ui/screens/extras/SetupGuide.kt", "ui/screens/online/BrowserCheckHost.kt",
            "ui/screens/extras/AppLockGate.kt", "ui/screens/profiles/ProfileUi.kt",
        )
        val flat = Regex("""fillMaxSize\(\)\s*\.background\((p\.background|MaterialTheme\.colorScheme\.background|DarkBackground)\)""")
        for (f in pages) {
            val s = src(f)
            assertTrue("$f uses pageBackground", s.contains(".pageBackground()"))
            assertFalse("$f still paints a flat page colour", flat.containsMatchIn(s))
        }
        val eq = src("ui/screens/equalizer/EqualizerScreen.kt")
        val box = eq.substring(eq.indexOf(".height(120.dp)")).take(120)
        assertTrue("Equalizer box is glass", box.contains(".glass("))
    }

    /** Item 7: player cards take the theme's tone, so their text must be the theme's ink, not white. */
    @Test fun h_playerCardsUseThemeInk() {
        val controls = src("ui/screens/video/VideoPlayerControls.kt")
        val upNext = controls.substring(controls.indexOf("fun UpNextCard("), controls.indexOf("fun VideoPlayerBottomBar("))
        assertFalse(upNext.contains("Color.White"))
        val hud = src("ui/screens/video/VideoPlayerHUD.kt")
        val at = hud.indexOf("fun ResumePill(")
        assertTrue("ResumePill exists", at >= 0)
        val resume = hud.substring(at, minOf(hud.length, at + 2200))
        assertFalse(resume.contains("Color.White"))
        assertFalse(src("ui/screens/video/SubtitleStyleDialog.kt").contains("Color.White.copy(alpha = 0.3f), CircleShape"))
    }

    /** Font / tab audit, moved one step down by r33 item 25 (owner: slightly smaller than AnymeX / Zangetsu). */
    @Test fun i_sizesAtTheBenchmarkAverage() {
        val type = src("ui/theme/Type.kt")
        for (t in listOf("titleLarge = d(17, 23,", "titleMedium = s(14, 20,", "bodyLarge = s(15, 21,", "bodyMedium = s(14, 20,", "labelLarge = s(13, 18,"))
            assertTrue(t, type.contains(t))
        val bar = src("ui/components/MTBottomBar.kt")
        assertTrue(bar.contains("val Icon = 20.dp")); assertTrue(bar.contains("val LabelSize = 10.5.sp")) // r41 item 53: one more step down
    }
}
