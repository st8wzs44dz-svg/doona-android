package dev.doona.android.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.Engine
import dev.doona.android.engine.Status
import dev.doona.android.feature.activity.awayLabel
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.RvAppearance
import dev.doona.android.feature.model.RvDisguise
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.model.RvLanguage
import dev.doona.android.feature.model.RvLiveChipMode
import dev.doona.android.feature.model.RvLiveNotificationStyle
import dev.doona.android.feature.model.RvSettingsState
import dev.doona.android.feature.passing
import dev.doona.android.feature.policies.readDns
import dev.doona.android.feature.rereads
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What 設定 shows: the page's state ([settings], null until the store has answered, so the page never shows a switch or
 * an interval the user may not have set), whether the per-app policy and the DNS servers have been read ([perAppLoaded],
 * [dnsLoaded]; until then each row has no second line rather than a value the user may not have), the GeoIP/GeoSite
 * row, where 檢查更新 stands ([update]), and the level the core logs at ([logLevel], 日誌等級's row).
 */
internal data class SettingsUiState(
    val settings: RvSettingsState?,
    val perAppLoaded: Boolean,
    val dnsLoaded: Boolean,
    val geoData: RvGeoData,
    val update: RvUpdate = RvUpdate.Idle,
    val logLevel: RvLogLevel = RvLogLevel.Info,
    val configRev: Long? = null,
)

/**
 * 設定 over the app's [store], [honk] and the [engine]: the switches set the store, 依 App's row reads the engine's
 * policy, the DNS row the servers the core reports in its effective config. The GeoIP/GeoSite row and 自動更新's row
 * read honk ([load]: at the start, when the page shows again, and after an update), and 更新 asks honk to update,
 * reading where it stands every [poll] until honk reports the attempt or [followFor] has passed, which the row then
 * shows as a failure (重試 asks again). Until honk answers the row shows the APK's date, and until the VPN runs 未連線. 檢查更新 asks [releases] for the latest release when the user taps it, and only then. 日誌等級's row
 * follows the core's [levels], which 除錯's return to 資訊 changes by itself; a test that does not look at it gets a
 * core that stays at 資訊.
 */
internal class SettingsViewModel(
    private val engine: Engine,
    private val honk: NativeSettings,
    private val store: SettingsStore,
    private val releases: ReleaseCheck = ReleaseCheck { Result.success(null) },
    private val levels: LogLevels = InfoLevels,
    private val poll: Duration = 1.seconds,
    private val followFor: Duration = 10.minutes,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val local = MutableStateFlow(Local(language = RvLanguage.of(store.languageTags()), disguise = store.disguise()))
    private var geoJob: Job? = null
    private var subscriptionAutoUpdateWrite: Job? = null

    private val prefs = combine(store.notifyOnDrop, store.appearance, store.tileAdded, store.subscriptionReminders, store.closeOnSwitch, ::Prefs)

    private val livePrefs = combine(store.liveNotificationEnabled, store.liveChipMode, store.liveNotificationStyle, ::LivePrefs)

    val uiState: StateFlow<SettingsUiState> =
        combine(prefs, engine.settings, engine.perAppLoaded, local, engine.status) { prefs, settings, loaded, local, status ->
            SettingsUiState(
                RvSettingsState(
                    notifyOnDrop = prefs.notifyOnDrop,
                    subscriptionReminders = prefs.subscriptionReminders,
                    perApp = rvPerApp(settings.perApp),
                    appearance = prefs.appearance,
                    dns = rvDnsUpstream(local.dnsServer),
                    language = local.language,
                    disguise = local.disguise,
                    tileAdded = prefs.tileAdded,
                    geoInterval = local.geoInterval,
                    tileSheet = local.tileSheet,
                    subscriptionAutoUpdate = local.subscriptionAutoUpdate,
                    closeOnSwitch = prefs.closeOnSwitch,
                ),
                perAppLoaded = loaded,
                dnsLoaded = local.dnsServer != null,
                configRev = local.configRev,
                geoData = geoData(local, status),
                update = local.update,
            )
        }.combine(levels.level) { state, level -> state.copy(logLevel = level) }
            .combine(store.subscriptionInterval) { state, interval -> state.copy(settings = state.settings?.copy(subscriptionInterval = interval)) }
            .combine(store.ipv6Off) { state, off -> state.copy(settings = state.settings?.copy(ipv6Off = off)) }
            .combine(livePrefs) { state, live ->
                state.copy(
                    settings = state.settings?.copy(
                        liveNotificationEnabled = live.enabled,
                        liveChipMode = live.chipMode,
                        liveNotificationStyle = live.style,
                    ),
                )
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initialState())

    val failedNotification = MutableStateFlow<Boolean?>(null)
    val failedLiveNotification = MutableStateFlow<Boolean?>(null)
    val failedLiveChipMode = MutableStateFlow<RvLiveChipMode?>(null)
    val failedLiveStyle = MutableStateFlow<RvLiveNotificationStyle?>(null)
    val failedReminders = MutableStateFlow<Boolean?>(null)
    val failedCloseOnSwitch = MutableStateFlow<Boolean?>(null)
    val failedIpv6Off = MutableStateFlow<Boolean?>(null)

    init {
        // A read made before honk opened, or while it was in recovery, failed: read again once it answers.
        viewModelScope.launch { engine.ready.drop(1).filter { it }.collect { load() } }
    }

    fun setNotification(value: Boolean) = store.setNotifyOnDrop(value) { saved -> failedNotification.value = value.takeUnless { saved } }

    fun setLiveNotification(value: Boolean) = store.setLiveNotificationEnabled(value) { saved -> failedLiveNotification.value = value.takeUnless { saved } }

    fun setLiveChipMode(mode: RvLiveChipMode) = store.setLiveChipMode(mode) { saved -> failedLiveChipMode.value = mode.takeUnless { saved } }

    fun setLiveNotificationStyle(style: RvLiveNotificationStyle) = store.setLiveNotificationStyle(style) { saved -> failedLiveStyle.value = style.takeUnless { saved } }

    fun setReminders(value: Boolean) = store.setSubscriptionReminders(value) { saved -> failedReminders.value = value.takeUnless { saved } }

    fun setCloseOnSwitch(value: Boolean) = store.setCloseOnSwitch(value) { saved -> failedCloseOnSwitch.value = value.takeUnless { saved } }

    fun setIpv6Off(value: Boolean) = store.setIpv6Off(value) { saved -> failedIpv6Off.value = value.takeUnless { saved } }

    /**
     * The page's switches and the manual tile sheet: the field the user turned on the page [drawn] ([changed] differs
     * from it there) goes where it is kept. It is compared with what the page drew, not with the latest state, so a
     * second turn the page sends before it shows the first one does not write the first field back.
     */
    fun onChange(drawn: RvSettingsState, changed: RvSettingsState) {
        if (changed.notifyOnDrop != drawn.notifyOnDrop) setNotification(changed.notifyOnDrop)
        if (changed.liveNotificationEnabled != drawn.liveNotificationEnabled) setLiveNotification(changed.liveNotificationEnabled)
        if (changed.liveChipMode != drawn.liveChipMode) setLiveChipMode(changed.liveChipMode)
        if (changed.liveNotificationStyle != drawn.liveNotificationStyle) setLiveNotificationStyle(changed.liveNotificationStyle)
        if (changed.subscriptionReminders != drawn.subscriptionReminders) setReminders(changed.subscriptionReminders)
        if (changed.closeOnSwitch != drawn.closeOnSwitch) setCloseOnSwitch(changed.closeOnSwitch)
        if (changed.ipv6Off != drawn.ipv6Off) setIpv6Off(changed.ipv6Off)
        if (changed.tileSheet != drawn.tileSheet) local.update { it.copy(tileSheet = changed.tileSheet) }
        changed.subscriptionAutoUpdate?.takeIf { it != drawn.subscriptionAutoUpdate }?.let(::setSubscriptionAutoUpdate)
    }

    /**
     * Turns honk's scheduled subscription fetches [on] or off; a refusal turns the switch back. A change honk did not
     * confirm may have landed, so the switch shows what honk reads afterwards, or a dash when that read fails too.
     */
    private fun setSubscriptionAutoUpdate(on: Boolean) {
        local.update { it.copy(subscriptionAutoUpdate = on) }
        val previous = subscriptionAutoUpdateWrite
        subscriptionAutoUpdateWrite = viewModelScope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            val failure = runCatching { withContext(io) { honk.setSubscriptionAutoUpdate(on) } }.exceptionOrNull() ?: return@launch
            val shown = if (failure.errorCode().rereads) runCatching { withContext(io) { honk.subscriptionAutoUpdate() } }.getOrNull() else !on
            if (subscriptionAutoUpdateWrite === coroutineContext.job) local.update { it.copy(subscriptionAutoUpdate = shown) }
        }
        subscriptionAutoUpdateWrite?.start()
    }

    /** The system's answer to 加到快速設定: an added tile hides the row (the store records it), a failed request opens the sheet. */
    fun tileAnswer(answer: TileAnswer) {
        if (answer == TileAnswer.Failed) local.update { it.copy(tileSheet = true) }
    }

    /**
     * The page shows again: the language may have changed in Android's settings meanwhile, the icon on 偽裝圖示, the
     * DNS servers on DNS's page, and honk may have started, stopped or updated the data by itself.
     */
    fun onResume() {
        local.update { it.copy(language = RvLanguage.of(store.languageTags()), disguise = store.disguise()) }
        load()
    }

    /** Follows a GeoIP/GeoSite update to the end. honk downloads by the configuration's download route. */
    fun updateGeo() {
        if (geoJob?.isActive == true) return
        geoJob = viewModelScope.launch {
            local.update { it.copy(geoAsked = RvGeoUpdate.Updating) }
            val updated = honk.followGeoUpdate(io, poll, followFor) { local.update { it.copy(geoAsked = null) } }
            local.update { it.copy(geo = updated ?: it.geo, geoAsked = RvGeoUpdate.Failed.takeIf { updated == null }) }
        }
    }

    /**
     * 檢查更新 (or its 重試) for the app's [version]: asks GitHub for the latest release and shows what it found; a tap
     * while it asks is the same check.
     *
     * Ruled, not open: the app asks GitHub itself. Decision 2026-11-23 21:35 had the row only open the releases page;
     * q-failform (2026-11-24 21:02) and the approved states (checking, 已是最新, a newer release, red 重試 on failure)
     * need an answer to show, so the in-app check stays. A newer release still opens the releases page
     * ([SettingsSystem.openReleases]); the app downloads nothing.
     */
    fun checkUpdate(version: String) {
        if (local.value.update == RvUpdate.Checking) return
        local.update { it.copy(update = RvUpdate.Checking) }
        viewModelScope.launch {
            val found = releases.latest().fold({ rvUpdate(version, it) }, { RvUpdate.Failed })
            local.update { it.copy(update = found) }
        }
    }

    /** Reads the DNS servers and honk's data and schedule; a read that fails for a passing reason keeps what was known. */
    private fun load() {
        viewModelScope.launch {
            val (dns, revision) = withContext(io) {
                val config = runCatching { NativeConfig(honk.api).config() }
                config.mapCatching { readDns(honk.api, it)?.address } to config.map { it.revision }
            }
            local.update { it.copy(dnsServer = dns.orKept(it.dnsServer), configRev = revision.orKept(it.configRev)) }
        }
        viewModelScope.launch {
            // Whether honk takes an update request: the row has no action where it does not. A query that fails leaves what was known.
            val canUpdate = runCatching { withContext(io) { honk.geoCanUpdate() } }.getOrNull()
            canUpdate?.let { known -> local.update { it.copy(geoCanUpdate = known) } }
            val geo = runCatching { withContext(io) { honk.geoData() } }
            // An update under way keeps its own state until it ends.
            if (geoJob?.isActive == true) return@launch
            local.update { it.copy(geo = geo.orKept(it.geo), geoAsked = null) }
        }
        viewModelScope.launch {
            val write = subscriptionAutoUpdateWrite
            val writing = write?.isActive == true
            val read = runCatching { withContext(io) { honk.settings() } }
            if (read.exceptionOrNull()?.errorCode()?.passing == true) return@launch
            val settings = read.getOrNull()
            // A read that ran beside a write of the switch may hold the value from before it.
            val current = !writing && subscriptionAutoUpdateWrite === write
            local.update {
                it.copy(
                    geoInterval = honk.geoInterval(settings?.geodata?.autoUpdate),
                    subscriptionAutoUpdate = if (current) settings?.subscriptions?.autoUpdate else it.subscriptionAutoUpdate,
                )
            }
        }
    }

    /** What was read; after a read that failed for a passing reason, the [known] value. */
    private fun <T> Result<T?>.orKept(known: T?): T? = fold({ it }) { error -> known.takeIf { error.errorCode().passing } }

    /** honk answers with the VPN off too, but an update downloads only while the tunnel runs. */
    private fun geoData(local: Local, status: Status): RvGeoData {
        val read = rvGeoData(local.geo, store.shippedGeoDate)
        val connected = read.connected && status is Status.Running
        val data = read.copy(connected = connected, away = if (connected) read.away else status.awayLabel, canUpdate = local.geoCanUpdate)
        return local.geoAsked?.let { data.copy(update = it) } ?: data
    }

    private fun initialState() = SettingsUiState(
        settings = null,
        perAppLoaded = engine.perAppLoaded.value,
        dnsLoaded = false,
        geoData = geoData(local.value, engine.status.value),
        logLevel = levels.level.value,
    )

    /** The store's values the page shows. */
    private data class Prefs(
        val notifyOnDrop: Boolean,
        val appearance: RvAppearance,
        val tileAdded: Boolean,
        val subscriptionReminders: Boolean,
        val closeOnSwitch: Boolean,
    )

    private data class LivePrefs(
        val enabled: Boolean,
        val chipMode: RvLiveChipMode,
        val style: RvLiveNotificationStyle,
    )

    /**
     * What the ViewModel itself holds: the language and the icon as last read, the tile sheet, the fallback DNS server ([dnsServer],
     * null until read), honk's geo data as last read (null while honk does not answer), its schedule ([geoInterval],
     * null until honk first answers), the update's own outcome while it runs or after it failed ([geoAsked]), whether honk takes an update request ([geoCanUpdate], true until honk says it does not), honk's
     * switch for scheduled subscription fetches (null while honk has none), and where 檢查更新 stands ([update]).
     */
    private data class Local(
        val language: RvLanguage,
        val disguise: RvDisguise,
        val tileSheet: Boolean = false,
        val dnsServer: String? = null,
        val configRev: Long? = null,
        val geo: RvGeoData? = null,
        val geoInterval: RvGeoInterval? = null,
        val geoAsked: RvGeoUpdate? = null,
        val geoCanUpdate: Boolean = true,
        val subscriptionAutoUpdate: Boolean? = null,
        val update: RvUpdate = RvUpdate.Idle,
    )

    companion object {
        fun factory(engine: Engine, honk: NativeSettings, store: SettingsStore, releases: ReleaseCheck, levels: LogLevels): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { SettingsViewModel(engine, honk, store, releases, levels = levels) }
            }
    }
}

/** A core that logs at 資訊 and takes no other level: the [SettingsViewModel] default for tests of other rows. */
private object InfoLevels : LogLevels {
    override val level: StateFlow<RvLogLevel> = MutableStateFlow(RvLogLevel.Info)

    override suspend fun set(level: RvLogLevel): Result<Unit> = Result.failure(UnsupportedOperationException("a fixed level"))
}
