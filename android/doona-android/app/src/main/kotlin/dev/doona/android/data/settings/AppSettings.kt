package dev.doona.android.data.settings

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.doona.android.feature.model.NodeListChoice
import dev.doona.android.feature.model.NodeListSettings
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.honk.SavedMode
import dev.doona.android.honk.nativeJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File

interface DropNoticeSettings {
    val notifyOnDrop: Flow<Boolean>

    suspend fun setNotifyOnDrop(enabled: Boolean)
}

enum class LiveChipMode { Speed, Node, Mode }

enum class LiveNotificationStyle { Standard, Progress }

data class LiveNotificationConfig(
    val enabled: Boolean = true,
    val chipMode: LiveChipMode = LiveChipMode.Speed,
    val style: LiveNotificationStyle = LiveNotificationStyle.Standard,
)

interface LiveNotificationSettings {
    val liveNotification: Flow<LiveNotificationConfig>

    suspend fun setLiveNotificationEnabled(enabled: Boolean)

    suspend fun setLiveChipMode(mode: LiveChipMode)

    suspend fun setLiveNotificationStyle(style: LiveNotificationStyle)
}

enum class ThemeMode { System, Light, Dark, Black }

enum class ThemeAccent { System, Teal, Blue, Purple, Orange, Pink }

data class ThemeAppearance(val mode: ThemeMode, val accent: ThemeAccent)

/** App preferences only; the engine still owns the subscriptions and the platform owns app locales. */
class AppSettings internal constructor(private val store: DataStore<Preferences>) :
    DropNoticeSettings,
    LiveNotificationSettings,
    DebugCaptureStore,
    NodeListSettings {
    override val notifyOnDrop = preference { it[NOTIFY_ON_DROP] ?: true }
    override val liveNotification = preference { prefs ->
        val chip = LiveChipMode.entries.firstOrNull { it.name == prefs[LIVE_CHIP_MODE] } ?: LiveChipMode.Speed
        val style = LiveNotificationStyle.entries.firstOrNull { it.name == prefs[LIVE_NOTIFICATION_STYLE] } ?: LiveNotificationStyle.Standard
        LiveNotificationConfig(
            enabled = prefs[LIVE_NOTIFICATION_ENABLED] ?: true,
            chipMode = chip,
            style = style,
        )
    }

    /** Whether the one-time offer of 背景執行 after the first connection was answered; it is not made again. */
    val backgroundPromptDismissed = preference { it[BACKGROUND_PROMPT_DISMISSED] ?: false }

    /** Whether a subscription close to its end or its quota posts a notice. */
    val subscriptionReminders = preference { it[SUBSCRIPTION_REMINDERS] ?: true }

    /** How often a new subscription refreshes, in seconds (0: never by itself); honk's own default until chosen. */
    val subscriptionInterval = preference { it[SUBSCRIPTION_INTERVAL] ?: DEFAULT_SUBSCRIPTION_INTERVAL }
    val appearance = preference { prefs ->
        val name = prefs[ACCENT]
        val accent = ThemeAccent.entries.firstOrNull { it.name == name } ?: ThemeAccent.System
        ThemeAppearance(mode(prefs), accent)
    }

    /** More core threads for more throughput over several flows, at the cost of CPU and power; read when the core opens. */
    val performanceMode = preference { it[PERFORMANCE_MODE] ?: false }

    /** Whether doona has asked for the notification permission, explained or not: it asks once, after a connection. */
    val notifyAsked = preference { it[NOTIFY_ASKED] ?: false }

    /** Whether a switch of node, group or mode closes the connections it leaves on their old route. */
    val closeOnSwitch = preference { it[CLOSE_ON_SWITCH] ?: true }

    /** 關閉 IPv6; the tun reads it at each start. */
    val ipv6Off = preference { it[IPV6_OFF] ?: false }

    private fun <T> preference(read: (Preferences) -> T): Flow<T> = store.data.map(read).distinctUntilChanged()

    private suspend fun <T> set(key: Preferences.Key<T>, value: T) {
        store.edit { it[key] = value }
    }

    override suspend fun setNotifyOnDrop(enabled: Boolean) = set(NOTIFY_ON_DROP, enabled)

    override suspend fun setLiveNotificationEnabled(enabled: Boolean) = set(LIVE_NOTIFICATION_ENABLED, enabled)

    override suspend fun setLiveChipMode(mode: LiveChipMode) = set(LIVE_CHIP_MODE, mode.name)

    override suspend fun setLiveNotificationStyle(style: LiveNotificationStyle) = set(LIVE_NOTIFICATION_STYLE, style.name)

    suspend fun dismissBackgroundPrompt() = set(BACKGROUND_PROMPT_DISMISSED, true)

    suspend fun setSubscriptionReminders(enabled: Boolean) = set(SUBSCRIPTION_REMINDERS, enabled)

    suspend fun setSubscriptionInterval(seconds: Int) = set(SUBSCRIPTION_INTERVAL, seconds)

    /** The reminders already posted whose condition still holds, by their keys. */
    suspend fun reminded(): Set<String> = store.data.first()[REMINDED].orEmpty()

    suspend fun setReminded(keys: Set<String>) = set(REMINDED, keys)

    /** Stores 主題's two choices in one edit, so [appearance] never shows a mix of the old and the new. */
    suspend fun setAppearance(appearance: ThemeAppearance) {
        store.edit {
            it[THEME_MODE] = appearance.mode.name
            it[ACCENT] = appearance.accent.name
        }
    }

    suspend fun setCloseOnSwitch(enabled: Boolean) = set(CLOSE_ON_SWITCH, enabled)

    suspend fun setIpv6Off(off: Boolean) = set(IPV6_OFF, off)

    suspend fun setPerformanceMode(enabled: Boolean) = set(PERFORMANCE_MODE, enabled)

    /** The mode the user chose last, sent to honk as it starts and as it loads a configuration; null until chosen once. */
    internal suspend fun routeMode(): SavedMode? = store.data.first()[ROUTE_MODE]?.let { nativeJson.decodeFromString(SavedMode.serializer(), it) }

    internal suspend fun setRouteMode(saved: SavedMode) = set(ROUTE_MODE, nativeJson.encodeToString(SavedMode.serializer(), saved))

    suspend fun recordNotifyAsked() = set(NOTIFY_ASKED, true)

    override suspend fun nodeList(): NodeListChoice = store.data.first().let { NodeListChoice(it[NODE_SORT], it[HIDE_FAILED_NODES] ?: false) }

    override suspend fun setNodeSort(name: String) = set(NODE_SORT, name)

    override suspend fun setHideFailedNodes(hide: Boolean) = set(HIDE_FAILED_NODES, hide)

    override suspend fun debugUntil(): Long? = store.data.first()[DEBUG_UNTIL]

    override suspend fun setDebugUntil(wallMs: Long?) {
        store.edit { if (wallMs == null) it.remove(DEBUG_UNTIL) else it[DEBUG_UNTIL] = wallMs }
    }

    override suspend fun level(): RvLogLevel? = store.data.first()[LOG_LEVEL]?.let { name -> RvLogLevel.entries.firstOrNull { it.name == name } }

    override suspend fun setLevel(level: RvLogLevel?) {
        store.edit { if (level == null) it.remove(LOG_LEVEL) else it[LOG_LEVEL] = level.name }
    }

    companion object {
        /** honk's own refresh interval for a subscription that sets none, in seconds. */
        private const val DEFAULT_SUBSCRIPTION_INTERVAL = 86_400
        private val SUBSCRIPTION_INTERVAL = intPreferencesKey("subscription_interval")
        private val NOTIFY_ON_DROP = booleanPreferencesKey("notify_on_drop")
        private val LIVE_NOTIFICATION_ENABLED = booleanPreferencesKey("live_notification_enabled")
        private val LIVE_CHIP_MODE = stringPreferencesKey("live_chip_mode")
        private val LIVE_NOTIFICATION_STYLE = stringPreferencesKey("live_notification_style")
        private val CLOSE_ON_SWITCH = booleanPreferencesKey("close_on_switch")
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        private val ACCENT = stringPreferencesKey("accent")
        private val PERFORMANCE_MODE = booleanPreferencesKey("performance_mode")
        private val BACKGROUND_PROMPT_DISMISSED = booleanPreferencesKey("background_prompt_dismissed")
        private val NOTIFY_ASKED = booleanPreferencesKey("notify_asked")
        private val DEBUG_UNTIL = longPreferencesKey("debug_log_until")
        private val LOG_LEVEL = stringPreferencesKey("log_level")
        private val SUBSCRIPTION_REMINDERS = booleanPreferencesKey("subscription_reminders")
        private val REMINDED = stringSetPreferencesKey("subscription_reminded")
        private val NODE_SORT = stringPreferencesKey("node_sort")
        private val HIDE_FAILED_NODES = booleanPreferencesKey("hide_failed_nodes")
        private val ROUTE_MODE = stringPreferencesKey("route_mode")
        private val IPV6_OFF = booleanPreferencesKey("ipv6_off")

        private var instance: AppSettings? = null
        private var owner: Context? = null

        /**
         * The settings of [context]'s application, one instance for it. Keyed by the application, so a new one, as
         * each Robolectric test makes over its own files, gets its own store rather than the first test's.
         */
        @Synchronized
        fun get(context: Context): AppSettings {
            val app = context.applicationContext
            instance?.takeIf { owner === app }?.let { return it }
            return AppSettings(store { app.preferencesDataStoreFile("app_settings") }).also {
                owner = app
                instance = it
            }
        }

        /** Makes [settings] the ones [get] returns for [context]'s application; tests give a store of their own. */
        @VisibleForTesting
        @Synchronized
        internal fun use(context: Context, settings: AppSettings) {
            owner = context.applicationContext
            instance = settings
        }

        internal fun store(scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()), file: () -> File): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                storage = FileStorage(PreferencesFileSerializer, produceFile = file),
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            )

        private fun mode(prefs: Preferences): ThemeMode {
            val name = prefs[THEME_MODE]
            return ThemeMode.entries.firstOrNull { it.name == name } ?: ThemeMode.System
        }
    }
}
