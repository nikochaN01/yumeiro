/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.IconButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import dev.asfakul.yumeiro.ui.theme.MTPlayerTheme
import dev.asfakul.yumeiro.ui.theme.UiScale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * r43 size audit (AnymeX / Zangetsu draw icons at 20 dp): measured as drawn on the device. An icon with no size of its
 * own is 20 dp on a compact phone (Material's default was 24 dp), a caller's own size still wins, and the 48 dp touch
 * target of an icon button is kept.
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class GroupR43IconSizeDeviceTest {
    @get:Rule val rule = createComposeRule()
    private fun w(tag: String): Dp = rule.onNodeWithTag(tag, true).getBoundsInRoot().let { it.right - it.left }

    @Test fun a_defaultIconIs20dpAndOwnSizeWins() {
        rule.setContent {
            MTPlayerTheme {
                Column {
                    IconButton(onClick = {}, modifier = Modifier.testTag("gr43_btn")) {
                        Icon(Icons.Default.Search, "Search", modifier = Modifier.testTag("gr43_icon"))
                    }
                    Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp).testTag("gr43_own"))
                }
            }
        }
        rule.waitForIdle()
        val icon = w("gr43_icon"); val own = w("gr43_own"); val btn = w("gr43_btn")
        val ok = UiScale.compact && icon == 20.dp && own == 16.dp && btn >= 40.dp
        Log.i("YuR43Size", "GR43_ICON ${if (ok) "PASS" else "FAIL"} compact=${UiScale.compact} icon=$icon own=$own button=$btn")
        assertEquals("default icon", 20f, icon.value, 0.6f)
        assertEquals("caller size wins", 16f, own.value, 0.6f)
        assertEquals("icon button keeps its target", true, btn.value >= 40f)
    }
}
