/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import dev.asfakul.yumeiro.l10n.tr
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.asfakul.yumeiro.MainActivity
import dev.asfakul.yumeiro.R

/** Posts "update ready" / "update failed" notifications for background downloads. */
internal object UpdateNotifier {

    private const val CHANNEL_ID = "yumeiro_updates_v3"
    private val OLD_CHANNEL_IDS = listOf("app_updates", "yumeiro_updates")
    private const val NOTIFICATION_ID = 7301

    const val ACTION_OPEN_UPDATE = "dev.asfakul.yumeiro.update.action.OPEN_UPDATE"

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return // no channels before Android 8
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, tr(R.string.app_updates, "App updates"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = tr(R.string.notifies_you_when_a_new_yumeiro, "Notifies you when a new Yumeiro version is ready to install")
                    setShowBadge(true)
                    setSound(
                        dev.asfakul.yumeiro.notify.AppNotifier.soundUri(context),
                        android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                    )
                }
            )
        }
        OLD_CHANNEL_IDS.forEach { id -> runCatching { if (nm.getNotificationChannel(id) != null) nm.deleteNotificationChannel(id) } }
    }

    internal fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, NOTIFICATION_ID, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Item 50: the update's download progress, Yumeiro's own notification. The system download notification it
     * replaces can't open the app (a tap only sends a broadcast, and Android doesn't let that start a screen), so
     * tapping the progress did nothing. A tap here brings the update window back, as it was.
     */
    fun notifyProgress(context: Context, tagName: String, downloaded: Long, total: Long, waiting: Boolean) {
        if (!canNotify(context)) return
        val n = progressNotification(context, tagName, downloaded, total, waiting)
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) { }
    }

    /** Updater task: the foreground notification of [UpdateDownloadWorker] (own id: WorkManager removes it at the end). */
    const val FOREGROUND_ID = 7302

    fun progressNotification(context: Context, tagName: String, downloaded: Long, total: Long, waiting: Boolean): android.app.Notification {
        ensureChannel(context)
        val pct = if (total > 0) (downloaded * 100 / total).toInt().coerceIn(0, 100) else 0
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Yumeiro $tagName")
            .setContentText(tr(R.string.downloading_update, "Downloading update…"))
            .setProgress(100, pct, waiting || total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent(context))
            .build()
    }

    fun notifyReady(context: Context, versionName: String) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(tr(R.string.yumeiro_v_is_ready, "Yumeiro v%1\$s is ready", versionName))
            .setContentText(tr(R.string.download_complete_tap_to_install_the, "Download complete. Tap to install the update."))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) { /* permission revoked mid-flight */ }
    }

    fun notifyUpdated(context: Context, versionName: String) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(UpdateStatusText.COMPLETED_TITLE)
            .setContentText(UpdateStatusText.completedBody(versionName))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) { }
    }

    fun notifyFailed(context: Context, message: String) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(tr(R.string.update_download_failed, "Update download failed"))
            .setContentText(message)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) { }
    }

    fun cancel(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
}
