package com.allfiles.app.notify

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.allfiles.app.appContainer
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.allfiles.app.auth.await
import java.util.Locale

/**
 * Announcements are sent to everybody with Firebase Cloud Messaging "topics" (no user list is kept):
 * "announcements" plus "announcements_he" or "announcements_en" for the app's language.
 */
object Announcements {
    const val TOPIC = "announcements"

    /** New versions: a silent data message {type: "update"} makes the app check GitHub right away. */
    const val UPDATES_TOPIC = "updates"

    private fun messaging(context: Context): FirebaseMessaging? =
        if (runCatching { FirebaseApp.getApps(context).isNotEmpty() }.getOrDefault(false)) runCatching { FirebaseMessaging.getInstance() }.getOrNull() else null

    /** "he" or "en": the language the app is shown in. */
    fun appLanguage(): String {
        val locales = AppCompatDelegate.getApplicationLocales()
        val lang = if (locales.isEmpty) Locale.getDefault().language else locales[0]?.language ?: Locale.getDefault().language
        return if (lang == "he" || lang == "iw") "he" else "en"
    }

    /** Brings the topic subscriptions in line with the settings and language. Safe to call any time. */
    suspend fun sync(context: Context) {
        val fm = messaging(context) ?: return
        val settings = context.appContainer.settings
        // The updates topic follows the "check for updates" setting.
        runCatching {
            if (settings.updatesEnabledNow()) fm.subscribeToTopic(UPDATES_TOPIC).await() else fm.unsubscribeFromTopic(UPDATES_TOPIC).await()
        }
        val enabled = settings.announcementsEnabledNow()
        val previous = settings.topicLanguage()
        try {
            if (!enabled) {
                fm.unsubscribeFromTopic(TOPIC).await()
                fm.unsubscribeFromTopic("${TOPIC}_he").await()
                fm.unsubscribeFromTopic("${TOPIC}_en").await()
                settings.setTopicLanguage(null)
                return
            }
            val lang = appLanguage()
            if (previous == lang) return
            fm.subscribeToTopic(TOPIC).await()
            fm.subscribeToTopic("${TOPIC}_$lang").await()
            if (previous != null) fm.unsubscribeFromTopic("${TOPIC}_$previous").await()
            settings.setTopicLanguage(lang)
        } catch (e: Exception) {
            // Offline: try again next time the app starts.
        }
    }
}

/** Receives announcements and shows them on the Announcements channel. */
class AllFilesMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] == "update") {
            com.allfiles.app.update.UpdateWorker.checkNow(this)
            return
        }
        // Messages with a "notification" part are shown by Android itself while the app is in the background;
        // this runs for data messages and for any message while the app is open.
        val title = message.notification?.title ?: message.data["title"] ?: return
        val body = message.notification?.body ?: message.data["body"] ?: ""
        val id = Notifications.ID_ANNOUNCEMENT_BASE + (message.messageId?.hashCode()?.and(0xFFF) ?: 0)
        Notifications.show(
            this, id,
            Notifications.builder(this, Notifications.CHANNEL_ANNOUNCEMENTS, title, body)
                .setContentIntent(Notifications.openAppIntent(this, id)),
        )
    }

    override fun onNewToken(token: String) {
        // Topics don't need the token; nothing is sent to any server.
    }
}
