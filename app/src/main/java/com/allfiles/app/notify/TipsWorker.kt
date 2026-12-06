package com.allfiles.app.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.allfiles.app.R
import com.allfiles.app.appContainer
import java.util.concurrent.TimeUnit

/**
 * Shows one tip a week at most, each tip once. When every tip was shown, the job cancels itself.
 */
class TipsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = ctx.appContainer.settings
        val tips = ctx.resources.getStringArray(R.array.tips)
        val index = settings.tipIndex()
        if (index >= tips.size) {
            cancel(ctx)
            return Result.success()
        }
        if (!settings.tipsEnabledNow() || !Notifications.canPost(ctx)) return Result.success()
        if (System.currentTimeMillis() - settings.lastTipAt() < TimeUnit.DAYS.toMillis(6)) return Result.success()
        Notifications.show(
            ctx, Notifications.ID_TIP,
            Notifications.builder(ctx, Notifications.CHANNEL_TIPS, ctx.getString(R.string.tip_title), tips[index])
                .setContentIntent(Notifications.openAppIntent(ctx, Notifications.ID_TIP)),
        )
        settings.setTipIndex(index + 1)
        settings.setLastTipAt(System.currentTimeMillis())
        return Result.success()
    }

    companion object {
        private const val NAME = "weekly-tips"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<TipsWorker>(7, TimeUnit.DAYS)
                .setInitialDelay(3, TimeUnit.DAYS) // not right after installing
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
