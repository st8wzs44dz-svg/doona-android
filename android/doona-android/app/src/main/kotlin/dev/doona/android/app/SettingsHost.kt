package dev.doona.android.app

import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.data.settings.LiveChipMode
import dev.doona.android.data.settings.LiveNotificationStyle
import dev.doona.android.data.settings.LogLevelController
import dev.doona.android.data.settings.ThemeAccent
import dev.doona.android.data.settings.ThemeAppearance
import dev.doona.android.data.settings.ThemeMode
import dev.doona.android.data.settings.UpdateCheck
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvSettingsPage
import dev.doona.android.designsystem.rv.rvSystemSchemes
import dev.doona.android.engine.BuildInfo
import dev.doona.android.engine.Engine
import dev.doona.android.feature.background.BackgroundRoute
import dev.doona.android.feature.background.BackgroundSystem
import dev.doona.android.feature.diagnostics.DiagFlowMapRoute
import dev.doona.android.feature.diagnostics.DiagFlowRoute
import dev.doona.android.feature.diagnostics.DiagNav
import dev.doona.android.feature.diagnostics.DiagOverviewRoute
import dev.doona.android.feature.diagnostics.DiagPageRoute
import dev.doona.android.feature.diagnostics.DnsCacheEntryRoute
import dev.doona.android.feature.diagnostics.DnsRecordRoute
import dev.doona.android.feature.diagnostics.RecordingRoute
import dev.doona.android.feature.diagnostics.RvDiagPageKind
import dev.doona.android.feature.model.RvAppearance
import dev.doona.android.feature.model.RvDisguise
import dev.doona.android.feature.model.RvLiveChipMode
import dev.doona.android.feature.model.RvLiveNotificationStyle
import dev.doona.android.feature.model.RvThemeMode
import dev.doona.android.feature.report.AppReportFacts
import dev.doona.android.feature.report.ReportRoute
import dev.doona.android.feature.settings.DisguiseRoute
import dev.doona.android.feature.settings.DnsRoute
import dev.doona.android.feature.settings.DnsRuleEditRoute
import dev.doona.android.feature.settings.DnsRulesRoute
import dev.doona.android.feature.settings.DnsServersRoute
import dev.doona.android.feature.settings.GeoDataRoute
import dev.doona.android.feature.settings.GeoIntervalRoute
import dev.doona.android.feature.settings.IntervalRoute
import dev.doona.android.feature.settings.LabRoute
import dev.doona.android.feature.settings.LanguageRoute
import dev.doona.android.feature.settings.LogLevelRoute
import dev.doona.android.feature.settings.LogLevels
import dev.doona.android.feature.settings.ReleaseCheck
import dev.doona.android.feature.settings.RvAboutRoutes
import dev.doona.android.feature.settings.RvAboutScreen
import dev.doona.android.feature.settings.RvAboutVersions
import dev.doona.android.feature.settings.RvLicenseText
import dev.doona.android.feature.settings.RvLicensesScreen
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.feature.settings.SettingsNav
import dev.doona.android.feature.settings.SettingsRoute
import dev.doona.android.feature.settings.SettingsStore
import dev.doona.android.feature.settings.SettingsSystem
import dev.doona.android.feature.settings.ThemeRoute
import dev.doona.android.feature.settings.TileAnswer
import dev.doona.android.feature.settings.rvLicenseEntries
import dev.doona.android.honk.NativeSettings
import dev.doona.android.vpn.DoonaVpnService
import dev.doona.android.vpn.QuickTile
import dev.doona.android.vpn.QuickTileResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * 設定's store in the app: [settings] for the switches and theme, [tile] for the quick settings
 * tile, Android's per-app locale list for the language, [LauncherIcon] for 偽裝圖示. Each set is launched in [writes], the app's main-thread scope:
 * a page's own scope is cancelled when the user leaves it, which could drop a choice made just before; a launch there
 * starts at once, so DataStore queues the edits in the order they were asked for.
 */
internal class AppSettingsStore(
    private val context: Context,
    private val settings: AppSettings,
    private val tile: QuickTile,
    private val writes: CoroutineScope,
    override val appliedPerformanceMode: Flow<Boolean?>,
) : SettingsStore {
    override val shippedGeoDate: String = BuildInfo.GEO_SHIPPED_DATE
    override val notifyOnDrop: Flow<Boolean> = settings.notifyOnDrop
    override val subscriptionReminders: Flow<Boolean> = settings.subscriptionReminders
    override val appearance: Flow<RvAppearance> = settings.appearance.map(::rvAppearance)
    override val subscriptionInterval: Flow<Int> = settings.subscriptionInterval

    override fun setSubscriptionInterval(seconds: Int, saved: (Boolean) -> Unit) = write(saved) { settings.setSubscriptionInterval(seconds) }

    override fun setAppearance(appearance: RvAppearance, saved: (Boolean) -> Unit) = write(saved) { settings.setAppearance(themeAppearance(appearance)) }
    override val tileAdded: Flow<Boolean> = tile.added

    override fun languageTags(): String = LanguageSettings.languageTags(context)

    override fun setLanguageTags(tags: String) {
        LanguageSettings.setLanguageTags(context, tags)
    }

    override fun disguise(): RvDisguise = LauncherIcon.current(context)

    override fun setDisguise(disguise: RvDisguise) = LauncherIcon.set(context, disguise)

    override fun setNotifyOnDrop(enabled: Boolean, saved: (Boolean) -> Unit) = write(saved) { settings.setNotifyOnDrop(enabled) }

    override val liveNotificationEnabled: Flow<Boolean> = settings.liveNotification.map { it.enabled }

    override fun setLiveNotificationEnabled(enabled: Boolean, saved: (Boolean) -> Unit) =
        write(saved) { settings.setLiveNotificationEnabled(enabled) }

    override val liveChipMode: Flow<RvLiveChipMode> = settings.liveNotification.map { rvLiveChipMode(it.chipMode) }

    override fun setLiveChipMode(mode: RvLiveChipMode, saved: (Boolean) -> Unit) =
        write(saved) { settings.setLiveChipMode(liveChipMode(mode)) }

    override val liveNotificationStyle: Flow<RvLiveNotificationStyle> = settings.liveNotification.map { rvLiveNotificationStyle(it.style) }

    override fun setLiveNotificationStyle(style: RvLiveNotificationStyle, saved: (Boolean) -> Unit) =
        write(saved) { settings.setLiveNotificationStyle(liveNotificationStyle(style)) }

    override fun setSubscriptionReminders(enabled: Boolean, saved: (Boolean) -> Unit) = write(saved) { settings.setSubscriptionReminders(enabled) }

    override val closeOnSwitch: Flow<Boolean> = settings.closeOnSwitch

    override fun setCloseOnSwitch(enabled: Boolean, saved: (Boolean) -> Unit) = write(saved) { settings.setCloseOnSwitch(enabled) }

    override val ipv6Off: Flow<Boolean> = settings.ipv6Off

    override fun setIpv6Off(off: Boolean, saved: (Boolean) -> Unit) = write(saved) { settings.setIpv6Off(off) }

    override val performanceMode: Flow<Boolean> = settings.performanceMode

    override fun setPerformanceMode(enabled: Boolean, saved: (Boolean) -> Unit) = write(saved) { settings.setPerformanceMode(enabled) }

    private fun write(saved: (Boolean) -> Unit, edit: suspend () -> Unit) {
        writes.launch {
            val success = try {
                edit()
                true
            } catch (_: IOException) {
                false
            }
            saved(success)
        }
    }
}

/** 主題's choices as the page shows them: the accent is the swatch's place, the system's first. */
internal fun rvAppearance(theme: ThemeAppearance) = RvAppearance(
    when (theme.mode) {
        ThemeMode.System -> RvThemeMode.System
        ThemeMode.Light -> RvThemeMode.Light
        ThemeMode.Dark -> RvThemeMode.Dark
        ThemeMode.Black -> RvThemeMode.Black
    },
    theme.accent.ordinal,
)

/** The page's choices as the store keeps them; [rvAppearance]'s inverse. */
internal fun themeAppearance(appearance: RvAppearance) = ThemeAppearance(
    when (appearance.mode) {
        RvThemeMode.System -> ThemeMode.System
        RvThemeMode.Light -> ThemeMode.Light
        RvThemeMode.Dark -> ThemeMode.Dark
        RvThemeMode.Black -> ThemeMode.Black
    },
    ThemeAccent.entries[appearance.accent],
)

internal fun rvLiveChipMode(mode: LiveChipMode): RvLiveChipMode = when (mode) {
    LiveChipMode.Speed -> RvLiveChipMode.Speed
    LiveChipMode.Node -> RvLiveChipMode.Node
    LiveChipMode.Mode -> RvLiveChipMode.Mode
}

internal fun liveChipMode(mode: RvLiveChipMode): LiveChipMode = when (mode) {
    RvLiveChipMode.Speed -> LiveChipMode.Speed
    RvLiveChipMode.Node -> LiveChipMode.Node
    RvLiveChipMode.Mode -> LiveChipMode.Mode
}

internal fun rvLiveNotificationStyle(style: LiveNotificationStyle): RvLiveNotificationStyle = when (style) {
    LiveNotificationStyle.Standard -> RvLiveNotificationStyle.Standard
    LiveNotificationStyle.Progress -> RvLiveNotificationStyle.Progress
}

internal fun liveNotificationStyle(style: RvLiveNotificationStyle): LiveNotificationStyle = when (style) {
    RvLiveNotificationStyle.Standard -> LiveNotificationStyle.Standard
    RvLiveNotificationStyle.Progress -> LiveNotificationStyle.Progress
}

/** What 設定 hands to Android from [activity]: its VPN settings, the releases, repository and privacy pages, and the quick settings [tile]'s request. */
internal class ActivitySettingsSystem(private val activity: Activity, private val tile: QuickTile) : SettingsSystem {
    override fun openVpnSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            return
        }
    }

    override fun notificationsAllowed(): Boolean = activity.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    override fun openNotificationSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
        } catch (_: ActivityNotFoundException) {
            return
        }
    }

    override fun liveNotificationSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    override fun liveNotificationsAllowed(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        activity.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
    } else {
        false
    }

    override fun openLiveNotificationSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName),
                )
                return
            } catch (_: ActivityNotFoundException) {
                // Fall back to the app's general notification settings page below.
            }
        }
        openNotificationSettings()
    }

    override fun refreshVpnNotification() {
        DoonaVpnService.refreshNotification(activity)
    }

    override fun openReleases() {
        UpdateCheck.openReleases(activity)
    }

    override fun openRepository() {
        UpdateCheck.openRepository(activity)
    }

    override fun openPrivacy() {
        UpdateCheck.openPrivacy(activity)
    }

    override fun requestTile(onAnswer: (TileAnswer) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return onAnswer(TileAnswer.Failed)
        tile.request(activity) { result ->
            onAnswer(
                when (result) {
                    QuickTileResult.Added -> TileAnswer.Added
                    QuickTileResult.Kept -> TileAnswer.Kept
                    QuickTileResult.Failed -> TileAnswer.Failed
                },
            )
        }
    }
}

/** 日誌等級's levels: the app's process-wide [controller]. */
internal class AppLogLevels(private val controller: LogLevelController) : LogLevels {
    override val level: StateFlow<RvLogLevel> get() = controller.level

    override suspend fun set(level: RvLogLevel): Result<Unit> = controller.set(level)
}

/** 檢查更新 in the app: GitHub's releases API, asked only when the user taps it. */
internal val APP_RELEASES = ReleaseCheck { UpdateCheck.latestRelease() }

/** The shortened revision for 關於, 8 characters like the one honk reports to 診斷. */
internal val HONK_REVISION = BuildInfo.HONK_REVISION.take(8)

/**
 * 設定 and the pages it opens, as the app's back stack entries: 回報問題, 日誌等級, GeoIP/GeoSite's 自動更新, 關於, 主題,
 * 語言, 偽裝圖示, 更新間隔, 實驗室, DNS, 授權 and each licence's text; 生效設定 opens P4's page, the app's [EffectiveConfigKey].
 * 關於's 隱私 opens the repository's privacy notice in the browser.
 */
internal fun EntryProviderScope<NavKey>.settingsEntries(backStack: MutableList<NavKey>, engine: Engine, version: String, onTab: (Int) -> Unit, onSystemSettings: (SystemSettings) -> Unit = {}) {
    entry<SettingsKey> {
        val nav = remember(backStack) {
            SettingsNav(
                perApp = { backStack.push(PerAppKey) },
                dns = { backStack.push(DnsKey) },
                effectiveConfig = { backStack.push(EffectiveConfigKey) },
                config = { backStack.push(ConfigKey) },
                report = { backStack.push(ReportKey) },
                logLevel = { backStack.push(LogLevelKey) },
                geoInterval = { backStack.push(GeoIntervalKey) },
                geoData = { backStack.push(GeoDataKey) },
                about = { backStack.push(AboutKey) },
                theme = { backStack.push(ThemeKey) },
                language = { backStack.push(LanguageKey) },
                disguise = { backStack.push(DisguiseKey) },
                interval = { backStack.push(IntervalKey) },
                lab = { backStack.push(LabKey) },
                diagnostics = { backStack.push(DiagnosticsKey) },
                background = { backStack.push(BackgroundKey) },
            )
        }
        SettingsRoute(engine, rememberNativeSettings(), rememberSettingsStore(), APP_RELEASES, rememberLogLevels(), rememberSettingsSystem(), nav, version, onTab)
    }
    diagnosticsEntries(backStack)
    entry<LogLevelKey> { key -> LogLevelRoute(rememberLogLevels(), onBack = { backStack.pop(key) }) }
    entry<BackgroundKey> { key -> BackgroundRoute(rememberBackgroundSystem(), onBack = { backStack.pop(key) }) }
    entry<GeoIntervalKey> { key -> GeoIntervalRoute(engine, rememberNativeSettings(), onBack = { backStack.pop(key) }) }
    entry<GeoDataKey> { key -> GeoDataRoute(engine, rememberNativeSettings(), onBack = { backStack.pop(key) }) }
    entry<ReportKey> { key ->
        val context = LocalContext.current
        val container = container()
        val facts = remember(context, container) { AppReportFacts(context.applicationContext, container.crashFiles) }
        ReportRoute(container.reportExporter, facts, onBack = { backStack.pop(key) })
    }
    entry<AboutKey> { key ->
        val system = rememberSettingsSystem()
        val routes = remember(backStack, system) {
            RvAboutRoutes(github = system::openRepository, report = { backStack.push(ReportKey) }, licenses = { backStack.push(LicensesKey) }, privacy = system::openPrivacy)
        }
        RvAboutScreen(RvAboutVersions(version.ifBlank { RV_NO_VALUE }, HONK_REVISION), onBack = { backStack.pop(key) }, routes)
    }
    entry<ThemeKey> { key ->
        ThemeRoute(rememberSettingsStore(), rvSystemSchemes(), APP_THEME_PREVIEW, onBack = { backStack.pop(key) })
    }
    entry<DnsKey> { key ->
        val network by engine.network.collectAsStateWithLifecycle()
        DnsRoute(
            nativeApi(),
            onBack = { backStack.pop(key) },
            onServers = { backStack.push(DnsServersKey) },
            onRules = { backStack.push(DnsRulesKey) },
            privateDns = network.privateDns,
            onNetworkSettings = { onSystemSettings(SystemSettings.Network) },
        )
    }
    entry<DnsServersKey> { key -> DnsServersRoute(nativeApi(), onBack = { backStack.pop(key) }, onRules = { backStack.push(DnsRulesKey) }) }
    entry<DnsRulesKey> { key ->
        DnsRulesRoute(
            nativeApi(),
            onBack = { backStack.pop(key) },
            onOpen = { query, id -> backStack.push(DnsRuleEditKey(dnsList(query), id)) },
            onAdd = { backStack.push(DnsRuleEditKey(dnsList(it), null)) },
            onOpenSource = { path, line -> backStack.push(ConfigSourceKey(path, line)) },
        )
    }
    entry<DnsRuleEditKey> { key ->
        DnsRuleEditRoute(nativeApi(), key.list == dnsList(true), key.ruleId, onBack = { backStack.pop(key) }, onOpenSource = { path, line -> backStack.push(ConfigSourceKey(path, line)) })
    }
    entry<LanguageKey> { key -> LanguageRoute(rememberSettingsStore(), onBack = { backStack.pop(key) }) }
    entry<DisguiseKey> { key -> DisguiseRoute(rememberSettingsStore(), onBack = { backStack.pop(key) }) }
    entry<IntervalKey> { key -> IntervalRoute(rememberSettingsStore(), onBack = { backStack.pop(key) }) }
    entry<LabKey> { key ->
        val context = LocalContext.current
        LabRoute(rememberSettingsStore(), onBack = { backStack.pop(key) }, onRestart = { restartApp(context) })
    }
    entry<LicensesKey> { key -> RvLicensesScreen(onOpen = { backStack.push(LicenseTextKey(it)) }, onBack = { backStack.pop(key) }, onOthers = { backStack.push(OtherLicensesKey) }) }
    entry<OtherLicensesKey> { key -> RvLicensesScreen(onOpen = { backStack.push(LicenseTextKey(it)) }, onBack = { backStack.pop(key) }, others = true) }
    entry<LicenseTextKey> { key ->
        val back: () -> Unit = { backStack.pop(key) }
        rvLicenseEntries()?.let { RvLicenseText(it[key.index], onBack = back) } ?: RvSettingsPage("", onBack = back) {}
    }
}

@Composable
private fun container(): AppContainer = (LocalContext.current.applicationContext as DoonaApplication).container

@Composable
internal fun rememberSettingsStore(): AppSettingsStore = container().settingsStore

@Composable
private fun rememberNativeSettings(): NativeSettings = container().nativeSettings

@Composable
private fun rememberLogLevels(): LogLevels {
    val container = container()
    return remember(container) { AppLogLevels(container.logLevels) }
}

@Composable
private fun rememberBackgroundSystem(): BackgroundSystem {
    val context = LocalContext.current
    return remember(context) { ActivityBackgroundSystem(context as Activity) }
}

@Composable
private fun rememberSettingsSystem(): SettingsSystem {
    val context = LocalContext.current
    val container = container()
    return remember(context, container) { ActivitySettingsSystem(context as Activity, container.quickTile) }
}

/** honk's name of a DNS list: `request` for queries, `response`. */
private fun dnsList(query: Boolean) = if (query) "request" else "response"

/** 診斷: 總覽, the pages it opens with their steps, and a flow's page, on honk's routes; they lead out to a connection, a new rule and DNS. */
private fun EntryProviderScope<NavKey>.diagnosticsEntries(backStack: MutableList<NavKey>) {
    fun nav() = DiagNav(
        onPage = { backStack.push(DiagPageKey(it.name)) },
        onFlow = { backStack.push(FlowKey(it)) },
        onFlowMap = { backStack.push(DiagFlowMapKey) },
        onRecording = { backStack.push(RecordingKey) },
        onDnsRecord = { backStack.push(DnsRecordKey(it)) },
        onDnsCacheEntry = { domain, type -> backStack.push(DnsCacheEntryKey(domain, type)) },
        onConnection = { backStack.push(ConnectionKey(it)) },
        onAddRule = { backStack.push(RuleEditKey(null, destination = it)) },
        onDnsConfig = { backStack.push(DnsKey) },
    )
    entry<DiagnosticsKey> { key ->
        DiagOverviewRoute(
            nativeApi(),
            onBack = { backStack.pop(key) },
            onPage = { backStack.push(DiagPageKey(it.name)) },
            onHistory = { backStack.push(ConfigHistoryKey) },
        )
    }
    entry<DiagPageKey> { key -> DiagPageRoute(nativeApi(), RvDiagPageKind.valueOf(key.page), remember(backStack) { nav() }, onBack = { backStack.pop(key) }) }
    entry<DiagFlowMapKey> { key -> DiagFlowMapRoute(nativeApi(), onBack = { backStack.pop(key) }) }
    entry<RecordingKey> { key ->
        RecordingRoute(rememberNativeSettings(), rememberLogLevels(), onBack = { backStack.pop(key) }, onLogLevel = { backStack.push(LogLevelKey) })
    }
    entry<DnsRecordKey> { key -> DnsRecordRoute(nativeApi(), key.index, remember(backStack) { nav() }, onBack = { backStack.pop(key) }) }
    entry<DnsCacheEntryKey> { key -> DnsCacheEntryRoute(nativeApi(), key.domain, key.type, onBack = { backStack.pop(key) }) }
    entry<FlowKey> { key -> DiagFlowRoute(nativeApi(), container().installedApps, key.flowId, remember(backStack) { nav() }, onBack = { backStack.pop(key) }) }
}
