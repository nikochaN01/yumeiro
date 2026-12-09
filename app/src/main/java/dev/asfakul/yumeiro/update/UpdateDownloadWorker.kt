/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * Updater task: runs the update download ([ApkDownloader]) as WorkManager work, so it keeps going when the update
 * window is closed or the app is in the background, and starts again (resuming the `.part` file) after the process
 * is killed. Progress and the end result go straight to [UpdateManager]; WorkManager never retries on its own.
 */
class UpdateDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        UpdateManager.get(applicationContext).runStreamDownload(
            isStopped = { isStopped },
            foreground = { tag, done, total, waiting ->
                // Android 12+ may refuse a foreground start from the background: the work then runs as normal work.
                runCatching { setForeground(info(applicationContext, tag, done, total, waiting)) }.isSuccess
            },
        )
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(applicationContext, "", 0, 0, true)

    companion object {
        const val WORK_NAME = "yumeiro_update_download"

        fun info(context: Context, tag: String, done: Long, total: Long, waiting: Boolean): ForegroundInfo {
            val n = UpdateNotifier.progressNotification(context, tag, done, total, waiting)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(UpdateNotifier.FOREGROUND_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else ForegroundInfo(UpdateNotifier.FOREGROUND_ID, n)
        }

        /** KEEP: a download already running (or waiting for the network) is never started twice. */
        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(WORK_NAME)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
