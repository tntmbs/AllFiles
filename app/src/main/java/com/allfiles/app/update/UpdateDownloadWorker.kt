package com.allfiles.app.update

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.notify.Notifications
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * Downloads an update in the background, so it keeps going when the user leaves the app. Shows its progress
 * (with Cancel) as a notification, then a "ready to install" notification. Android still asks before installing.
 */
class UpdateDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val updater = ctx.appContainer.updater
        val info = runCatching { Json.decodeFromString(UpdateInfo.serializer(), inputData.getString(KEY_INFO) ?: "") }.getOrNull()
            ?: return Result.failure()
        runCatching { setForeground(foregroundInfo(info.versionName, 0f)) }
        coroutineScope {
            val progress = launch {
                updater.state.collectLatest { s ->
                    if (s is UpdateState.Downloading) runCatching { setForeground(foregroundInfo(info.versionName, s.progress)) }
                }
            }
            updater.download(info)
            progress.cancel()
        }
        when (val s = updater.state.value) {
            is UpdateState.Ready -> Notifications.show(
                ctx, Notifications.ID_UPDATE,
                Notifications.builder(ctx, Notifications.CHANNEL_UPDATES, ctx.getString(R.string.update_ready_notif_title), ctx.getString(R.string.update_ready, s.info.versionName))
                    .setContentIntent(Notifications.openAppIntent(ctx, Notifications.ID_UPDATE) { putExtra(Notifications.EXTRA_OPEN_UPDATE, true) }),
            )
            is UpdateState.Failed -> Notifications.show(
                ctx, Notifications.ID_UPDATE,
                Notifications.builder(ctx, Notifications.CHANNEL_UPDATES, ctx.getString(R.string.update_notif_title), ctx.getString(s.messageRes))
                    .setContentIntent(Notifications.openAppIntent(ctx, Notifications.ID_UPDATE) { putExtra(Notifications.EXTRA_OPEN_UPDATE, true) }),
            )
            else -> Unit
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("", 0f)

    private fun foregroundInfo(version: String, progress: Float): ForegroundInfo {
        val ctx = applicationContext
        val cancel = WorkManager.getInstance(ctx).createCancelPendingIntent(id)
        val pct = (progress * 100).toInt().coerceIn(0, 100)
        val n = NotificationCompat.Builder(ctx, Notifications.CHANNEL_AI_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ctx.getString(R.string.update_downloading_title, version))
            .setContentText(ctx.getString(R.string.update_downloading, pct))
            .setProgress(100, pct, progress <= 0f)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(Notifications.openAppIntent(ctx, ID_PROGRESS) { putExtra(Notifications.EXTRA_OPEN_UPDATE, true) })
            .addAction(0, ctx.getString(R.string.action_cancel), cancel)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(ID_PROGRESS, n)
    }

    companion object {
        private const val NAME = "update-download"
        private const val KEY_INFO = "info"
        private const val ID_PROGRESS = 1004

        fun start(context: Context, info: UpdateInfo) {
            val request = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
                .setInputData(workDataOf(KEY_INFO to Json.encodeToString(UpdateInfo.serializer(), info)))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
