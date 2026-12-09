/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.online

import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import dev.asfakul.yumeiro.R
import dev.asfakul.yumeiro.l10n.Tr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Owner bug (9 Dec 2026): in Indonesian (and every other non-English language) no CloudStream extension installed, the
 * toast said only "s72". The scanner looked its fingerprints up by the TRANSLATED rule title, so building its rules
 * threw while the object loaded; the release build then reported NoClassDefFoundError with the minified name "s72".
 * The rules must build, and match, in every language the app ships.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExtensionScannerLanguagesTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    @After fun tearDown() = Tr.reset()

    private fun useLanguage(tag: String) {
        val conf = Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        Tr.use(ctx.createConfigurationContext(conf))
    }

    @Test fun rulesBuildInEveryShippedLanguage() {
        val tags = listOf("in", "bn", "bn-IN", "hi", "ar", "es", "fr", "de", "ru", "zh-Hans", "ja", "ko", "pt", "tr", "vi", "th", "ur", "ms", "fa", "it", "nl", "pl", "uk", "en")
        val broken = mutableListOf<String>()
        Tr.reset()
        val english = ExtensionScanner.buildRules().size
        assertTrue(english > 10)
        for (tag in tags) {
            useLanguage(tag)
            val rules = runCatching { ExtensionScanner.buildRules() }.getOrElse { broken += "$tag: $it"; continue }
            assertEquals(tag, english, rules.size)
        }
        if (broken.isNotEmpty()) fail("Scanner rules don't build in:\n" + broken.joinToString("\n"))
    }

    @Test fun indonesianRuleMatchesAndReadsIndonesian() {
        useLanguage("in")
        val title = ctx.createConfigurationContext(Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag("in")) })
            .getString(R.string.runs_system_commands)
        assertTrue("an Indonesian translation exists for this check", title != "Runs system commands")
        val shell = ExtensionScanner.buildRules().single { it.title == title }
        assertTrue(shell.match(ExtensionScanner.Dex(setOf("Lcom/lagradost/cloudstream3/MainAPI;"), setOf("Ljava/lang/Runtime;->exec"), emptyList())))
    }

    @Test fun aClassThatFailedToStartIsNeverShownByItsMinifiedName() {
        Tr.reset()
        val generic = OnlineRuntime.friendly(RuntimeException())
        assertEquals(generic, OnlineRuntime.friendly(NoClassDefFoundError("s72")))
        assertEquals(generic, OnlineRuntime.friendly(NoClassDefFoundError("Ls72;")))
        assertEquals(generic, OnlineRuntime.friendly(NoClassDefFoundError("Could not initialize class s72")))
        assertEquals(generic, OnlineRuntime.friendly(ExceptionInInitializerError(NoSuchElementException("Key Jalankan is missing in the map."))))
        // an extension's missing CloudStream class keeps its name: the user can act on it
        val ext = OnlineRuntime.friendly(NoClassDefFoundError("Lcom/lagradost/cloudstream3/NewThing;"))
        assertTrue(ext, "NewThing" in ext)
    }
}
