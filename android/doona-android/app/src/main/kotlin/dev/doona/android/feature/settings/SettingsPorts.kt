package dev.doona.android.feature.settings

import dev.doona.android.feature.model.RvAppearance
import dev.doona.android.feature.model.RvDisguise
import dev.doona.android.feature.model.RvLiveChipMode
import dev.doona.android.feature.model.RvLiveNotificationStyle
import kotlinx.coroutines.flow.Flow

/**
 * The app's own settings as 設定 reads and sets them. The app's is its preference store, the quick settings tile's
 * record and the per-app locale list; a test gives fixed ones.
 *
 * Each set returns at once and the store writes in a scope of its own that outlives every page, so a choice made just
 * before the user leaves the page is still stored; writes land in the order they were asked for.
 */
internal interface SettingsStore {
    /** Whether a dropped connection posts a notice. */
    val notifyOnDrop: Flow<Boolean>

    /** Whether subscriptions post reminders. */
    val subscriptionReminders: Flow<Boolean>

    /** How often a new subscription refreshes, in seconds (0: never by itself). */
    val subscriptionInterval: Flow<Int>

    fun setSubscriptionInterval(seconds: Int, saved: (Boolean) -> Unit = {})

    /** The theme page's choices; 設定 shows the mode on 主題's row. */
    val appearance: Flow<RvAppearance>

    /** Stores the theme page's choices; the app's theme follows them. */
    fun setAppearance(appearance: RvAppearance, saved: (Boolean) -> Unit = {})

    /** Whether the quick settings tile was recorded as added. */
    val tileAdded: Flow<Boolean>

    /** The release date (`YYYY-MM-DD`) of the GeoIP and GeoSite data the APK carries, which the core reports as no release. */
    val shippedGeoDate: String

    /** The app's per-app locale list, empty when it follows the phone's; Android changes it, so it is read each time. */
    fun languageTags(): String

    /** Sets the per-app locale list ([RvLanguage.tag][dev.doona.android.feature.model.RvLanguage.tag]); Android then shows the app again. */
    fun setLanguageTags(tags: String)

    /** The icon and name the home screen shows, which Android keeps. */
    fun disguise(): RvDisguise

    fun setDisguise(disguise: RvDisguise)

    fun setNotifyOnDrop(enabled: Boolean, saved: (Boolean) -> Unit = {})

    /** Android 16+ Live Notification (promoted ongoing / Fluid Cloud) switch. */
    val liveNotificationEnabled: Flow<Boolean>

    fun setLiveNotificationEnabled(enabled: Boolean, saved: (Boolean) -> Unit = {})

    /** What the Android 16+ Live Notification status-bar chip displays while connected. */
    val liveChipMode: Flow<RvLiveChipMode>

    fun setLiveChipMode(mode: RvLiveChipMode, saved: (Boolean) -> Unit = {})

    /** Which notification template Android 16+ Live Notification posts. */
    val liveNotificationStyle: Flow<RvLiveNotificationStyle>

    fun setLiveNotificationStyle(style: RvLiveNotificationStyle, saved: (Boolean) -> Unit = {})

    fun setSubscriptionReminders(enabled: Boolean, saved: (Boolean) -> Unit = {})

    /** 切換後中斷舊連線. */
    val closeOnSwitch: Flow<Boolean>

    fun setCloseOnSwitch(enabled: Boolean, saved: (Boolean) -> Unit = {})

    /** 關閉 IPv6 as stored; a running tunnel is rebuilt when it changes. */
    val ipv6Off: Flow<Boolean>

    fun setIpv6Off(off: Boolean, saved: (Boolean) -> Unit = {})

    /** 實驗室's 效能模式 as stored, which the core reads only when it starts. */
    val performanceMode: Flow<Boolean>

    /** Null until honk has opened successfully. */
    val appliedPerformanceMode: Flow<Boolean?>

    fun setPerformanceMode(enabled: Boolean, saved: (Boolean) -> Unit = {})
}

/** How the system answered 加到快速設定: the tile was added, the dialog was dismissed, or the request failed. */
internal enum class TileAnswer { Added, Kept, Failed }

/**
 * What 設定 hands to Android: its VPN settings, where always-on is turned on (D14); the releases page, in the browser,
 * where a newer release is downloaded (the app downloads nothing itself, owner 2026-11-23 21:35); the repository's page,
 * for 關於's GitHub 專案, and its privacy notice, for 關於's 隱私; and the request to add the quick settings tile, which answers [TileAnswer.Failed] where Android
 * has no such request (before 13), so the page tells how to add it by hand.
 */
internal interface SettingsSystem {
    fun openVpnSettings()

    /** Whether Android lets doona post notifications; the user can turn them off in the system settings at any time. */
    fun notificationsAllowed(): Boolean = true

    /** The app's notification page in the system settings, where notifications turned off can be allowed again. */
    fun openNotificationSettings() {}

    /** Whether this Android version supports native Live Updates (API 36+). */
    fun liveNotificationSupported(): Boolean = false

    /** Whether the OS lets doona post promoted ongoing (Live Update / Fluid Cloud) notifications. */
    fun liveNotificationsAllowed(): Boolean = true

    /** Opens the system's Live Updates / promoted notification settings page, falling back to app notifications. */
    fun openLiveNotificationSettings() = openNotificationSettings()

    /** Asks a running VPN service to repost its notification after permissions change. */
    fun refreshVpnNotification() {}

    fun openReleases()

    fun openRepository()

    fun openPrivacy()

    fun requestTile(onAnswer: (TileAnswer) -> Unit)
}

/**
 * 檢查更新's question to GitHub: the tag of the app's latest published release, null when none is published yet, or a
 * failure when GitHub gave no usable answer (offline, refused, not a release).
 */
internal fun interface ReleaseCheck {
    suspend fun latest(): Result<String?>
}

/**
 * The pages 設定 opens, which the app's navigation owns: 依 App, the DNS server, the effective config, 回報問題, 日誌等級,
 * GeoIP/GeoSite and its 自動更新, 關於, 主題, 語言, 偽裝圖示, 更新間隔, 實驗室 and 診斷.
 */
internal class SettingsNav(
    val perApp: () -> Unit,
    val dns: () -> Unit,
    val effectiveConfig: () -> Unit,
    val report: () -> Unit,
    val logLevel: () -> Unit,
    val geoInterval: () -> Unit,
    val about: () -> Unit,
    val theme: () -> Unit,
    val language: () -> Unit,
    val interval: () -> Unit,
    val lab: () -> Unit,
    val config: () -> Unit,
    val diagnostics: () -> Unit,
    val background: () -> Unit = {},
    val geoData: () -> Unit = {},
    val disguise: () -> Unit = {},
)
