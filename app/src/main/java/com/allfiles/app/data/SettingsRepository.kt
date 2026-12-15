package com.allfiles.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK }

private val Context.settingsStore by preferencesDataStore(name = "settings")

/** App settings stored with DataStore. (The language is stored by AppCompat's per-app language support.) */
class SettingsRepository(private val context: Context) {
    private val store get() = context.settingsStore

    private val themeKey = stringPreferencesKey("theme")
    private val skippedSignInKey = booleanPreferencesKey("skipped_sign_in")
    private val tipsKey = booleanPreferencesKey("notify_tips")
    private val announcementsKey = booleanPreferencesKey("notify_announcements")
    private val updatesKey = booleanPreferencesKey("notify_updates")
    private val permissionAskedKey = booleanPreferencesKey("notification_permission_asked")
    private val openedFileKey = booleanPreferencesKey("opened_a_file")
    private val tipIndexKey = intPreferencesKey("tip_index")
    private val lastTipKey = longPreferencesKey("last_tip_at")
    private val topicLanguageKey = stringPreferencesKey("topic_language")
    private val aiNoticeKey = booleanPreferencesKey("ai_notice_seen")
    private val lastUpdateCheckKey = longPreferencesKey("last_update_check")
    private val notifiedUpdateKey = intPreferencesKey("notified_update")
    private val voiceAutoSendKey = booleanPreferencesKey("voice_auto_send")
    private val privateModeKey = booleanPreferencesKey("private_mode")

    private fun <T> flow(key: Preferences.Key<T>, default: T): Flow<T> = store.data.map { it[key] ?: default }
    private suspend fun <T> set(key: Preferences.Key<T>, value: T) { store.edit { it[key] = value } }
    private suspend fun <T> get(key: Preferences.Key<T>, default: T): T = store.data.first()[key] ?: default

    val themeMode: Flow<ThemeMode> = store.data.map { prefs ->
        prefs[themeKey]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM
    }

    suspend fun setThemeMode(mode: ThemeMode) = set(themeKey, mode.name)

    /** The user chose "Continue without account" on the sign-in screen. */
    val skippedSignIn: Flow<Boolean> = flow(skippedSignInKey, false)
    suspend fun setSkippedSignIn(v: Boolean) = set(skippedSignInKey, v)

    val tipsEnabled: Flow<Boolean> = flow(tipsKey, true)
    suspend fun setTipsEnabled(v: Boolean) = set(tipsKey, v)
    suspend fun tipsEnabledNow() = get(tipsKey, true)

    val announcementsEnabled: Flow<Boolean> = flow(announcementsKey, true)
    suspend fun setAnnouncementsEnabled(v: Boolean) = set(announcementsKey, v)
    suspend fun announcementsEnabledNow() = get(announcementsKey, true)

    val updatesEnabled: Flow<Boolean> = flow(updatesKey, true)
    suspend fun setUpdatesEnabled(v: Boolean) = set(updatesKey, v)
    suspend fun updatesEnabledNow() = get(updatesKey, true)

    val permissionAsked: Flow<Boolean> = flow(permissionAskedKey, false)
    suspend fun setPermissionAsked() = set(permissionAskedKey, true)

    /** Set the first time any file is opened: a moment to ask for the notification permission. */
    val openedAFile: Flow<Boolean> = flow(openedFileKey, false)
    suspend fun setOpenedAFile() = set(openedFileKey, true)

    suspend fun tipIndex() = get(tipIndexKey, 0)
    suspend fun setTipIndex(i: Int) = set(tipIndexKey, i)
    suspend fun lastTipAt() = get(lastTipKey, 0L)
    suspend fun setLastTipAt(t: Long) = set(lastTipKey, t)

    /** Which language's announcement topic we're subscribed to ("he" / "en"), to switch when it changes. */
    suspend fun topicLanguage(): String? = store.data.first()[topicLanguageKey]
    suspend fun setTopicLanguage(v: String?) {
        store.edit { if (v == null) it.remove(topicLanguageKey) else it[topicLanguageKey] = v }
    }

    val aiNoticeSeen: Flow<Boolean> = flow(aiNoticeKey, false)
    suspend fun setAiNoticeSeen() = set(aiNoticeKey, true)

    suspend fun lastUpdateCheck() = get(lastUpdateCheckKey, 0L)
    suspend fun setLastUpdateCheck(t: Long) = set(lastUpdateCheckKey, t)

    /** The newest version code we already showed an update notification for. */
    suspend fun notifiedUpdate() = get(notifiedUpdateKey, 0)
    suspend fun setNotifiedUpdate(code: Int) = set(notifiedUpdateKey, code)

    /** Voice messages in the AI chat are sent by themselves when the user stops talking. */
    val voiceAutoSend: Flow<Boolean> = flow(voiceAutoSendKey, true)
    suspend fun setVoiceAutoSend(v: Boolean) = set(voiceAutoSendKey, v)

    /** Private mode: files opened now leave no trace in Recents or search. */
    val privateMode: Flow<Boolean> = flow(privateModeKey, false)
    suspend fun privateModeNow() = get(privateModeKey, false)
    suspend fun setPrivateMode(v: Boolean) = set(privateModeKey, v)
}
