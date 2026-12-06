package com.allfiles.app.notify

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
import com.allfiles.app.MainActivity
import com.allfiles.app.R

/** Notification channels (the user can turn each one off in Android's settings) and helpers. */
object Notifications {
    const val CHANNEL_UPDATES = "updates"
    const val CHANNEL_AI_DONE = "ai_done"
    const val CHANNEL_TIPS = "tips"
    const val CHANNEL_ANNOUNCEMENTS = "announcements"

    /** Silent channel for the "AI is working" notification shown while an AI edit runs in the background. */
    const val CHANNEL_AI_PROGRESS = "ai_progress"

    const val ID_UPDATE = 1001
    const val ID_TIP = 1002
    const val ID_AI_PROGRESS = 1003
    const val ID_AI_DONE_BASE = 2000
    const val ID_ANNOUNCEMENT_BASE = 3000

    /** Extra on the launch intent: the Recents id of the file to open when the notification is tapped. */
    const val EXTRA_OPEN_RECENT = "open_recent_id"
    const val EXTRA_OPEN_UPDATE = "open_update"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        fun ch(id: String, name: Int, desc: Int, importance: Int) = NotificationChannel(id, context.getString(name), importance).apply {
            description = context.getString(desc)
            if (importance <= NotificationManager.IMPORTANCE_LOW) setSound(null, null)
        }
        nm.createNotificationChannels(
            listOf(
                ch(CHANNEL_UPDATES, R.string.channel_updates, R.string.channel_updates_desc, NotificationManager.IMPORTANCE_DEFAULT),
                ch(CHANNEL_AI_DONE, R.string.channel_ai_done, R.string.channel_ai_done_desc, NotificationManager.IMPORTANCE_DEFAULT),
                ch(CHANNEL_TIPS, R.string.channel_tips, R.string.channel_tips_desc, NotificationManager.IMPORTANCE_LOW),
                ch(CHANNEL_ANNOUNCEMENTS, R.string.channel_announcements, R.string.channel_announcements_desc, NotificationManager.IMPORTANCE_DEFAULT),
                ch(CHANNEL_AI_PROGRESS, R.string.channel_ai_progress, R.string.channel_ai_progress_desc, NotificationManager.IMPORTANCE_MIN),
            ),
        )
    }

    fun canPost(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun openAppIntent(context: Context, requestCode: Int, extras: Intent.() -> Unit = {}): PendingIntent =
        PendingIntent.getActivity(
            context, requestCode,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP).apply(extras),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun builder(context: Context, channel: String, title: String, text: String): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)

    /** Shows a notification if allowed; never throws. */
    fun show(context: Context, id: Int, builder: NotificationCompat.Builder) {
        if (!canPost(context)) return
        try {
            NotificationManagerCompat.from(context).notify(id, builder.build())
        } catch (e: SecurityException) {
            // Permission was revoked between the check and the call.
        }
    }
}
