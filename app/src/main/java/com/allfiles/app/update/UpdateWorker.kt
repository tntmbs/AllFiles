package com.allfiles.app.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.notify.Notifications
import java.util.concurrent.TimeUnit

/** Checks GitHub for a new version once a day and shows one notification per new version. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val container = ctx.appContainer
        if (!container.updater.configured || !container.settings.updatesEnabledNow()) return Result.success()
        val info = try {
            container.updater.fetch()
        } catch (e: Exception) {
            return Result.success() // try again tomorrow
        }
        container.settings.setLastUpdateCheck(System.currentTimeMillis())
        if (info == null || container.settings.notifiedUpdate() >= info.versionCode) return Result.success()
        container.settings.setNotifiedUpdate(info.versionCode)
        Notifications.show(
            ctx, Notifications.ID_UPDATE,
            Notifications.builder(
                ctx, Notifications.CHANNEL_UPDATES,
                ctx.getString(R.string.update_notif_title),
                ctx.getString(R.string.update_notif_body, info.versionName),
            ).setContentIntent(Notifications.openAppIntent(ctx, Notifications.ID_UPDATE) { putExtra(Notifications.EXTRA_OPEN_UPDATE, true) }),
        )
        return Result.success()
    }

    companion object {
        private const val NAME = "update-check"

        /** Checks right away (a push said a new version is out). Same rules: once per version, respects the setting. */
        fun checkNow(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<UpdateWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("update-check-now", androidx.work.ExistingWorkPolicy.REPLACE, request)
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(2, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
