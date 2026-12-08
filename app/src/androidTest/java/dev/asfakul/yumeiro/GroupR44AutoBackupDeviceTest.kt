package dev.asfakul.yumeiro

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.backup.AutoBackupWorker
import dev.asfakul.yumeiro.backup.Backup
import dev.asfakul.yumeiro.backup.BackupMeta
import dev.asfakul.yumeiro.backup.BackupStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * r44 N16 (owner: "it creates many backup files ... consistently backing up again and again"): on a real device,
 * automatic and safety backups must not pile up, and settings saved again with the same values must not count as a change.
 */
@RunWith(AndroidJUnit4::class)
class GroupR44AutoBackupDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val sections = setOf(Backup.Section.SETTINGS)
    private val made = mutableListOf<BackupStore.Item>()
    private fun count(kind: String) = runBlocking { BackupStore.list(ctx).count { it.kind == kind } }

    @After fun clean() = runBlocking {
        BackupStore.list(ctx).filter { it.kind != "manual" }.forEach { BackupStore.delete(ctx, it) }
        made.forEach { BackupStore.delete(ctx, it) }
        ctx.getSharedPreferences("yu_r44_bk_probe", Context.MODE_PRIVATE).edit().clear().commit()
        Unit
    }

    /** a: six automatic backups with Keep = 3 leave three. */
    @Test fun a_autoBackupsKeepOnlyTheKeepCount() = runBlocking<Unit> {
        BackupMeta.setAutoKeep(ctx, 3)
        repeat(6) { made += BackupStore.save(ctx, "auto", sections); Thread.sleep(1100) }
        val n = count("auto")
        Log.i("YuR44Bk", "GR44_BK_A auto=$n")
        assertEquals("GR44_BK_A auto=$n", 3, n)
        Log.i("YuR44Bk", "GR44_BK_A_RESULT PASS")
    }

    /** b: safety copies (before each restore / reset) are cleaned too. */
    @Test fun b_safetyCopiesDoNotPileUp() = runBlocking<Unit> {
        repeat(5) { made += BackupStore.save(ctx, "safety", sections); Thread.sleep(1100) }
        val n = count("safety")
        Log.i("YuR44Bk", "GR44_BK_B safety=$n")
        assertTrue("GR44_BK_B safety=$n", n in 1..3)
        Log.i("YuR44Bk", "GR44_BK_B_RESULT PASS")
    }

    /** c: settings written again with the same values are not a change, so no new automatic backup. */
    @Test fun c_sameSettingsRewrittenIsNotAChange() {
        val p = ctx.getSharedPreferences("yu_r44_bk_probe", Context.MODE_PRIVATE)
        p.edit().putString("k", "v").commit()
        val before = AutoBackupWorker.fingerprint(ctx, sections)
        Thread.sleep(1500)
        p.edit().putString("k", "x").commit(); p.edit().putString("k", "v").commit() // same content, newer file time
        val same = AutoBackupWorker.fingerprint(ctx, sections)
        p.edit().putString("k", "changed").commit()
        val changed = AutoBackupWorker.fingerprint(ctx, sections)
        Log.i("YuR44Bk", "GR44_BK_C same=${before == same} changed=${before != changed}")
        assertEquals("GR44_BK_C rewrite counted as a change", before, same)
        assertTrue("GR44_BK_C a real change was missed", before != changed)
        Log.i("YuR44Bk", "GR44_BK_C_RESULT PASS")
    }
}
