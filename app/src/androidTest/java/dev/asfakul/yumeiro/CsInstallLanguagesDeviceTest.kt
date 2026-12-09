/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.content.res.Configuration
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.l10n.Tr
import dev.asfakul.yumeiro.online.ExtensionManager
import dev.asfakul.yumeiro.online.ExtensionReview
import dev.asfakul.yumeiro.online.ExtensionScanner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.Locale

/**
 * Owner bug 9 Dec 2026: with the app in Indonesian, every CloudStream extension failed to install with "s72" (the
 * scanner looked its rules up by translated text). This builds the scanner's rules with the device's own Indonesian,
 * Bangla and Arabic resources and installs the extensions from the owner's screenshot (Phisher repository) in Indonesian.
 */
@RunWith(AndroidJUnit4::class)
class CsInstallLanguagesDeviceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun useLanguage(tag: String) {
        val conf = Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        Tr.use(ctx.createConfigurationContext(conf))
    }

    @After fun back() = Tr.use(ctx)

    @Test fun scannerRulesBuildInIndonesianBanglaArabic() {
        Tr.use(ctx)
        val english = ExtensionScanner.buildRules()
        for (tag in listOf("in", "bn", "ar")) {
            useLanguage(tag)
            val rules = ExtensionScanner.buildRules()
            assertEquals(tag, english.size, rules.size)
            assertTrue("$tag titles are translated", rules.map { it.title } != english.map { it.title })
            Log.i("MTDeviceTest", "scanner rules $tag ok: ${rules.first().title}")
        }
    }

    @Test fun screenshotExtensionsInstallInIndonesian() = runBlocking<Unit> {
        useLanguage("in")
        ExtensionManager.start(ctx); ExtensionManager.ensureLoaded(ctx)
        val failures = mutableListOf<String>()
        var installed = 0
        for ((name, url) in EXTENSIONS) {
            val r = runCatching { ExtensionManager.installFromUrl(ctx, url, ExtensionReview.Mode.AUTO) }
            r.onSuccess { installed++; Log.i("MTDeviceTest", "$name installed in Indonesian") }
            r.onFailure { t ->
                if (generateSequence(t) { it.cause }.any { it is IOException }) Log.w("MTDeviceTest", "$name: download failed: $t")
                else { failures += "$name: $t"; Log.e("MTDeviceTest", "$name failed", t) }
            }
        }
        assertTrue("installs failed in Indonesian: $failures", failures.isEmpty())
        assertTrue("nothing could be downloaded", installed > 0)
    }

    companion object {
        val EXTENSIONS = listOf(
            "AnimeDekho" to "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/builds/AnimeDekhoProvider.cs3",
            "AnimePahe" to "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/builds/AnimePahe.cs3",
            "Donghuastream" to "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/builds/Donghuastream.cs3",
        )
    }
}
