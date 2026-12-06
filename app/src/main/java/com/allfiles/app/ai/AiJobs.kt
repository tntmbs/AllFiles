package com.allfiles.app.ai

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.auth.AuthException
import com.allfiles.app.notify.Notifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/** What the worker needs, saved to a file (WorkManager's own data is limited to 10 KB). */
@Serializable
data class AiJobInput(val recentId: Long, val fileName: String, val instruction: String, val language: String, val payload: AiPayload)

/**
 * AI edits run as expedited WorkManager jobs, so they finish even if the user leaves the screen or the app.
 * Input and result are kept in files under filesDir/ai/ (private to the app), one job per file.
 */
object AiJobs {
    private fun dir(context: Context) = File(context.filesDir, "ai").apply { mkdirs() }
    private fun inputFile(context: Context, recentId: Long) = File(dir(context), "$recentId.request.json")
    private fun outcomeFile(context: Context, recentId: Long) = File(dir(context), "$recentId.result.json")
    fun workName(recentId: Long) = "ai-$recentId"

    suspend fun start(context: Context, input: AiJobInput) = withContext(Dispatchers.IO) {
        outcomeFile(context, input.recentId).delete()
        inputFile(context, input.recentId).writeText(aiJson.encodeToString(AiJobInput.serializer(), input))
        val request = OneTimeWorkRequestBuilder<AiWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(KEY_RECENT to input.recentId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(input.recentId), ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context, recentId: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(recentId))
        inputFile(context, recentId).delete()
    }

    /** True while a job for this file is waiting or running. */
    fun running(context: Context, recentId: Long): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workName(recentId)).map { list ->
            list.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.BLOCKED }
        }

    /** A finished job's outcome, if any (kept until [clear]). */
    suspend fun outcome(context: Context, recentId: Long): AiOutcome? = withContext(Dispatchers.IO) {
        val f = outcomeFile(context, recentId)
        if (!f.exists()) null else runCatching { aiJson.decodeFromString(AiOutcome.serializer(), f.readText()) }.getOrNull()
    }

    suspend fun clear(context: Context, recentId: Long) = withContext(Dispatchers.IO) {
        outcomeFile(context, recentId).delete()
        inputFile(context, recentId).delete()
    }

    internal fun readInput(context: Context, recentId: Long): AiJobInput? =
        runCatching { aiJson.decodeFromString(AiJobInput.serializer(), inputFile(context, recentId).readText()) }.getOrNull()

    internal fun writeOutcome(context: Context, outcome: AiOutcome) {
        val f = outcomeFile(context, outcome.recentId)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(aiJson.encodeToString(AiOutcome.serializer(), outcome))
        tmp.renameTo(f)
        inputFile(context, outcome.recentId).delete()
    }

    const val KEY_RECENT = "recent_id"

    /** The file whose screen is open right now (set by FileScreen), so its result isn't also notified. */
    @Volatile var visibleRecent: Long? = null
}

class AiWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        // Needed on older Android versions, where expedited work runs as a foreground service.
        val n = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_AI_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.ai_working))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(Notifications.ID_AI_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(Notifications.ID_AI_PROGRESS, n)
        }
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val recentId = inputData.getLong(AiJobs.KEY_RECENT, -1)
        val input = AiJobs.readInput(ctx, recentId) ?: return Result.failure()
        val outcome = try {
            val response = AiClient().edit(AiRequest.of(input.payload, input.instruction, input.fileName, input.language), token())
            if (!response.matches(input.payload)) throw AiException(AiErrors.BAD_RESULT)
            AiOutcome(recentId, input.instruction, result = response.toPayload(input.payload.keepCount))
        } catch (e: AiException) {
            AiOutcome(recentId, input.instruction, error = e.code)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AiOutcome(recentId, input.instruction, error = AiErrors.FAILED)
        }
        AiJobs.writeOutcome(ctx, outcome)
        notifyIfInBackground(input, outcome)
        return Result.success()
    }

    /** A fresh ID token of a signed-in user with a confirmed e-mail. */
    private suspend fun token(): String {
        val auth = applicationContext.appContainer.auth
        if (!auth.available) throw AiException(AiErrors.NOT_CONFIGURED)
        try {
            val account = auth.reload() ?: throw AiException(AiErrors.SIGN_IN)
            if (!account.verified) throw AiException(AiErrors.VERIFY)
            return auth.idToken(forceRefresh = true) ?: throw AiException(AiErrors.SIGN_IN)
        } catch (e: AuthException) {
            throw AiException(if (e.messageRes == R.string.error_no_internet) AiErrors.NETWORK else AiErrors.SIGN_IN)
        }
    }

    private fun notifyIfInBackground(input: AiJobInput, outcome: AiOutcome) {
        val foreground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (foreground && AiJobs.visibleRecent == input.recentId) return // the open screen shows the result itself
        val ctx = applicationContext
        val id = Notifications.ID_AI_DONE_BASE + (input.recentId % 1000).toInt()
        val text = ctx.getString(if (outcome.error == null) R.string.ai_done_body else R.string.ai_failed_body, input.fileName)
        Notifications.show(
            ctx, id,
            Notifications.builder(ctx, Notifications.CHANNEL_AI_DONE, ctx.getString(R.string.ai_done_title), text)
                .setContentIntent(Notifications.openAppIntent(ctx, id) { putExtra(Notifications.EXTRA_OPEN_RECENT, input.recentId) }),
        )
    }
}
