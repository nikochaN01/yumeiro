/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.ui.screens.online

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Owner crash report, 2.6.0 release, 9 Dec 2026: IllegalArgumentException: Key "MultiMovies" was already used.
 * "Show videos from" lists a pinned extension in Pinned AND under its provider (r44 N8); both rows used the bare
 * name as their lazy-list key, so opening the provider of a pinned extension crashed the app.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class PinnedUnderProviderKeyTest {
    @get:Rule val rule = createComposeRule()

    private val eco = mapOf("MultiMovies" to "CloudStream", "HiAnime" to "CloudStream", "VegaMovies" to "Vega", "SkyFlix" to "SkyStream")
    private val names = eco.keys.toList()

    private fun rows() = rule.onAllNodesWithTag("online_filter_MultiMovies").fetchSemanticsNodes().size

    @Test fun pinnedExtensionWhoseProviderIsOpenShowsTwiceWithoutCrashing() {
        rule.setContent {
            MTPlayerTheme {
                SourceFilterSheet(names, "MultiMovies", status = { SourceStatus.Ready(5) }, onPick = {}, onDismiss = {},
                    pins = listOf("MultiMovies"), onTogglePin = {}, group = eco::get)
            }
        }
        rule.waitForIdle()
        assertEquals("in Pinned and under its open provider", 2, rows())
    }

    @Test fun openingTheProviderOfAPinnedExtensionDoesNotCrash() {
        rule.setContent {
            MTPlayerTheme {
                SourceFilterSheet(names, null, status = { SourceStatus.Ready(5) }, onPick = {}, onDismiss = {},
                    pins = listOf("MultiMovies"), onTogglePin = {}, group = eco::get, origin = { "GitHub · owner/repo" })
            }
        }
        rule.waitForIdle()
        assertEquals("only in Pinned while CloudStream is shut", 1, rows())
        rule.onNodeWithTag("online_filter_provider_CloudStream").performClick()
        rule.waitForIdle()
        assertEquals(2, rows())
    }
}
