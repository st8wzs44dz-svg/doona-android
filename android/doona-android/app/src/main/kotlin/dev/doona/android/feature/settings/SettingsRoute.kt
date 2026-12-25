package dev.doona.android.feature.settings

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvSettingsPage
import dev.doona.android.engine.Engine
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.activity.awayLabel
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.model.RvLanguage
import dev.doona.android.feature.rereads
import dev.doona.android.feature.rvAnswered
import dev.doona.android.honk.NativeSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The 設定 tab: builds the ViewModel over the [engine], [honk], the app's [store], [releases] (檢查更新) and the core's log
 * [levels] (日誌等級's row) and shows the page;
 * [system] takes what Android does, [nav] the pages 設定 opens, and [onTab] the floating nav's tabs. [version] is the
 * app's version name, a dash when the shell has none.
 */
@Composable
internal fun SettingsRoute(
    engine: Engine,
    honk: NativeSettings,
    store: SettingsStore,
    releases: ReleaseCheck,
    levels: LogLevels,
    system: SettingsSystem,
    nav: SettingsNav,
    version: String,
    onTab: (Int) -> Unit,
) {
    val viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(engine, honk, store, releases, levels))
    SettingsPage(viewModel, system, nav, version, onTab)
}

/** The page on [viewModel]'s state, collected while the page is started; the goldens drive their own ViewModel through it. */
@Composable
internal fun SettingsPage(viewModel: SettingsViewModel, system: SettingsSystem, nav: SettingsNav, version: String, onTab: (Int) -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Asked of the system off the main thread (a binder call), when the page resumes, first time and each return: the user may
    // have changed it in the system settings meanwhile. Until it answers the row shows allowed, so no frame waits for it.
    var notificationsBlocked by remember(system) { mutableStateOf(false) }
    val liveSupported = remember(system) { system.liveNotificationSupported() }
    var liveNotificationBlocked by remember(system) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val refreshNotifications: () -> Unit = {
        scope.launch {
            val wasBlocked = notificationsBlocked
            val wasLiveBlocked = liveNotificationBlocked
            val (blocked, liveBlocked) = withContext(Dispatchers.Default) {
                !system.notificationsAllowed() to (liveSupported && !system.liveNotificationsAllowed())
            }
            notificationsBlocked = blocked
            liveNotificationBlocked = liveBlocked
            if ((wasBlocked && !blocked) || (wasLiveBlocked && !liveBlocked)) {
                system.refreshVpnNotification()
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onResume() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshNotifications() }
    val routes = remember(viewModel, system, nav, version) {
        RvSettingsRoutes(
            alwaysOn = system::openVpnSettings,
            addTile = { system.requestTile(viewModel::tileAnswer) },
            perApp = nav.perApp,
            dns = nav.dns,
            effectiveConfig = nav.effectiveConfig,
            report = nav.report,
            logLevel = nav.logLevel,
            geoInterval = nav.geoInterval,
            about = nav.about,
            config = nav.config,
            geoUpdate = viewModel::updateGeo,
            checkUpdate = { viewModel.checkUpdate(version) },
            release = system::openReleases,
            language = nav.language,
            interval = nav.interval,
            lab = nav.lab,
            diagnostics = nav.diagnostics,
            notifySettings = system::openNotificationSettings,
            liveNotifySettings = system::openLiveNotificationSettings,
            background = nav.background,
            geoData = nav.geoData,
            disguise = nav.disguise,
        )
    }
    val failedNotification = viewModel.failedNotification.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedNotification)
    val failedLiveNotification = viewModel.failedLiveNotification.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedLiveNotification)
    val failedLiveChipMode = viewModel.failedLiveChipMode.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedLiveChipMode)
    val failedLiveStyle = viewModel.failedLiveStyle.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedLiveStyle)
    val failedReminders = viewModel.failedReminders.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedReminders)
    val failedClose = viewModel.failedCloseOnSwitch.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedClose)
    val failedIpv6 = viewModel.failedIpv6Off.collectAsStateWithLifecycle().value
    RvRejectHaptic(failedIpv6)
    val saveFailed = stringResource(R.string.rv_save_failed)
    // 更新, 檢查更新 and 加到快速設定 are felt when honk, GitHub or Android answers.
    RvActionHaptic(state.geoData.update) { before, now -> rvAnswered(before == RvGeoUpdate.Updating, now == RvGeoUpdate.Failed) }
    RvActionHaptic(state.update) { before, now -> rvAnswered(before == RvUpdate.Checking, now == RvUpdate.Failed) }
    RvActionHaptic(state.settings?.tileAdded) { before, now -> HapticFeedbackType.Confirm.takeIf { before == false && now == true } }
    val drawn = state.settings
    // The page's switches send the state they were drawn from, so the ViewModel writes only the field turned.
    RvSettingsScreen(
        drawn?.copy(
            notificationsBlocked = notificationsBlocked,
            liveNotificationSupported = liveSupported,
            liveNotificationBlocked = liveNotificationBlocked,
        ),
        // A shell that could not read its version shows a dash, as every row with no value does.
        version.ifBlank { RV_NO_VALUE },
        { change -> drawn?.let { viewModel.onChange(it, change) } },
        nav.theme,
        onTab,
        routes,
        configRev = state.configRev,
        geoData = state.geoData,
        perAppLoaded = state.perAppLoaded,
        dnsLoaded = state.dnsLoaded,
        update = state.update,
        logLevel = state.logLevel,
        saveFailure = failedNotification?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setNotification(it) } }
            ?: failedLiveNotification?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setLiveNotification(it) } }
            ?: failedLiveChipMode?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setLiveChipMode(it) } }
            ?: failedLiveStyle?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setLiveNotificationStyle(it) } }
            ?: failedReminders?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setReminders(it) } }
            ?: failedClose?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setCloseOnSwitch(it) } }
            ?: failedIpv6?.let { changeBanner(saveFailed, ErrorCode.WriteFailed) { viewModel.setIpv6Off(it) } },
    )
}

/** 更新間隔 for new subscriptions, kept in the [store]; each subscription's own is set on its page. */
@Composable
internal fun IntervalRoute(store: SettingsStore, onBack: () -> Unit) {
    val seconds = store.subscriptionInterval.collectAsStateWithLifecycle(null).value ?: return RvSettingsPage(stringResource(R.string.rv_settings_update_interval), onBack) {}
    var failed by remember(store) { mutableStateOf<Int?>(null) }
    RvRejectHaptic(failed)
    val save = { value: Int -> store.setSubscriptionInterval(value) { saved -> failed = value.takeUnless { saved } } }
    val banner = failed?.let { changeBanner(stringResource(R.string.rv_save_failed), ErrorCode.WriteFailed) { save(it) } }
    RvIntervalScreen(
        intervalHours(seconds),
        SUBSCRIPTION_INTERVAL_HOURS,
        { save(it * SECONDS_PER_HOUR) },
        onBack,
        banner,
        stringResource(R.string.rv_settings_interval_footer),
    )
}

/**
 * 語言: the app's per-app locale, which Android keeps; a choice goes to Android, which shows the app again in that
 * language. [system] is the language the phone's setting gives, which 跟隨系統 names.
 */
@Composable
internal fun LanguageRoute(store: SettingsStore, onBack: () -> Unit, system: RvLanguage = rvSystemLanguage()) {
    val activity = LocalActivity.current
    var selected by remember(store) { mutableStateOf(RvLanguage.of(store.languageTags())) }
    RvLanguageScreen(selected, system, { language ->
        store.setLanguageTags(language.tag)
        selected = RvLanguage.of(store.languageTags())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) activity?.recreate()
    }, onBack)
}

/** 偽裝圖示: the launcher entry Android has enabled; a confirmed choice goes to Android, and the page shows what it then has. */
@Composable
internal fun DisguiseRoute(store: SettingsStore, onBack: () -> Unit) {
    var selected by remember(store) { mutableStateOf(store.disguise()) }
    RvDisguiseScreen(selected, {
        store.setDisguise(it)
        selected = store.disguise()
    }, onBack)
}

/** GeoIP/GeoSite's 自動更新 over [honk]'s schedule: a choice goes to honk, and the page shows what honk then reports. */
@Composable
internal fun GeoIntervalRoute(engine: Engine, honk: NativeSettings, onBack: () -> Unit) {
    val status by engine.status.collectAsStateWithLifecycle()
    GeoIntervalPage(viewModel(factory = GeoIntervalViewModel.factory(honk)), onBack, status.awayLabel ?: R.string.rv_reason_read_failed)
}

/**
 * 自動更新 on [viewModel]'s schedule, the page's title alone until the first read ends, then disabled with [unread]
 * when honk did not answer; the goldens drive their own ViewModel through it.
 */
@Composable
internal fun GeoIntervalPage(viewModel: GeoIntervalViewModel, onBack: () -> Unit, unread: Int = R.string.status_stopped) {
    val state = viewModel.state.collectAsStateWithLifecycle().value ?: return RvSettingsPage(stringResource(R.string.rv_settings_geo_auto_update), onBack) {}
    RvRejectHaptic(state.failure)
    val banner = state.failure?.let { (choice, code) -> changeBanner(stringResource(R.string.rv_save_failed), code) { if (code.rereads) viewModel.load() else viewModel.select(choice) } }
        ?: state.readFailure?.let { readBanner(it, viewModel::load) }
    RvGeoIntervalScreen(state.selected, viewModel::select, onBack, banner, unread)
}

/** 日誌等級 over the app's [levels]. */
@Composable
internal fun LogLevelRoute(levels: LogLevels, onBack: () -> Unit) {
    val viewModel: LogLevelViewModel = viewModel(factory = LogLevelViewModel.factory(levels))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    RvRejectHaptic(state.refused)
    RvLogLevelScreen(state.level, viewModel::select, onBack, retry = if (state.refused != null) viewModel::retry else null, unconfirmed = state.unconfirmed)
}

/**
 * 實驗室 over the [store]: 效能模式 is stored at once, and the core reads it when it starts (owner, 2026-11-25 15:20).
 * While the switch differs from what this run started with, the page offers 重開 App, which runs [onRestart]. Until
 * the store answers, the page's title alone.
 */
@Composable
internal fun LabRoute(store: SettingsStore, onBack: () -> Unit, onRestart: () -> Unit) {
    val viewModel: LabViewModel = viewModel(factory = LabViewModel.factory(store))
    val state = viewModel.uiState.collectAsStateWithLifecycle().value ?: return RvSettingsPage(stringResource(R.string.rv_settings_lab), onBack) {}
    val failed = viewModel.failed.collectAsStateWithLifecycle().value
    RvRejectHaptic(failed)
    val banner = failed?.let { changeBanner(stringResource(R.string.rv_save_failed), ErrorCode.WriteFailed) { viewModel.setPerformance(it) } }
    RvLabScreen(state.performance, viewModel::setPerformance, onBack, restart = onRestart.takeIf { state.restartPending }, saveFailure = banner)
}
