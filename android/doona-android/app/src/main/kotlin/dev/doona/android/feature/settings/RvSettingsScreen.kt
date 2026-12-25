package dev.doona.android.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NAV_SETTINGS
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvAction
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvBarSpacer
import dev.doona.android.designsystem.rv.RvDuckMark
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvInfoSheet
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageEnd
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSettingsAlpha
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsColumn
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSettingsRadioCard
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSettingsSection
import dev.doona.android.designsystem.rv.RvSettingsSize
import dev.doona.android.designsystem.rv.RvSettingsSpace
import dev.doona.android.designsystem.rv.RvSheet
import dev.doona.android.designsystem.rv.RvSheetBody
import dev.doona.android.designsystem.rv.RvSheetHead
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvSwitchRow
import dev.doona.android.designsystem.rv.RvText
import dev.doona.android.designsystem.rv.rvActionRowFit
import dev.doona.android.designsystem.rv.rvActionsStack
import dev.doona.android.designsystem.rv.rvBarHeight
import dev.doona.android.designsystem.rv.rvDotMap
import dev.doona.android.designsystem.rv.rvOnBlack
import dev.doona.android.feature.model.RvAppPolicy
import dev.doona.android.feature.model.RvDnsUpstream
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvLiveChipMode
import dev.doona.android.feature.model.RvLiveNotificationStyle
import dev.doona.android.feature.model.RvPerApp
import dev.doona.android.feature.model.RvSettingsState
import dev.doona.android.icons.R as IconsR

/**
 * The 設定 tab in Revolut's settings language (§13, with the Security page's hero), the owner's S1 (rv-fix-4e): the
 * doona mark beside the centred title on a faint dot map, two round actions under it, then a card for each group of
 * settings with a section title over it and, where it helps, a footer under it, all scrolling under the floating nav.
 * There is no search capsule; the title collapses into the bar as the page scrolls. [version] is the app's version name. The state is the caller's, so the
 * switches turn, and until it is read (null) the hero stands alone; the rows open [routes], 主題 opens [onOpenTheme] and the nav's tabs [onTab].
 * 進階 lists 設定檔 with the applied revision when known ([configRev]), and opens the configuration's
 * overview ([RvSettingsRoutes.config]). Just before 關於, the last group, 更新 holds 檢查更新 and the GeoIP/GeoSite row
 * ([RvUpdateGroup]; [geoData], whose 更新 runs [RvSettingsRoutes.geoUpdate]). Where the [update] check stands shows on
 * the hero's 檢查更新 action, on its row and, for a newer release, in the banner under the hero ([rvUpdateNotice]); a
 * failed check only on its row. Until the per-app policy has been read ([perAppLoaded]), 依 App's row has no second
 * line, nor the DNS row until the core's servers have ([dnsLoaded]). 日誌等級's row names the core's [logLevel]. Over the page, the sheet that tells how to add the quick settings tile by hand while the state holds it open.
 */
@Composable
internal fun RvSettingsScreen(
    state: RvSettingsState?,
    version: String,
    onChange: (RvSettingsState) -> Unit,
    onOpenTheme: () -> Unit,
    onTab: (Int) -> Unit = {},
    routes: RvSettingsRoutes,
    configRev: Long? = null,
    geoData: RvGeoData,
    update: RvUpdate = RvUpdate.Idle,
    perAppLoaded: Boolean = true,
    dnsLoaded: Boolean = true,
    logLevel: RvLogLevel = RvLogLevel.Info,
    saveFailure: RvNotice? = null,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val scroll = rememberScrollState()
    var chipSheetOpen by remember { mutableStateOf(false) }
    var styleSheetOpen by remember { mutableStateOf(false) }
    RvScrollPage(
        stringResource(R.string.hub_settings),
        insets,
        scroll = scroll,
        overlay = { glass -> RvFloatingNav(RV_NAV_SETTINGS, onTab, glass, scroll, insets, Modifier.align(Alignment.BottomCenter)) },
        end = RvPageEnd.Nav,
    ) { titleBlock ->
        Hero(titleBlock, insets, routes, update)
        // A banner stands where the first section title would, which then keeps its own gap above it (as 回報問題's): a
        // failed save first, then the update. Each source keeps its slot: its banner comes and goes as a row does, the
        // gap above it with it, so the sections move instead of jumping.
        listOf(SAVE_BANNER to saveFailure, UPDATE_BANNER to rvUpdateNotice(update, version, routes.release)).forEach { (slot, notice) ->
            RvItems(listOfNotNull(notice), { slot }) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(RvSpace.sectionAbove))
                    RvBannerSlot(it, gapBelow = RvSpace.none)
                }
            }
        }
        RvSkeletonFade(state == null, {}) {
            if (state != null) {
                RvSettingsColumn {
                    ConnectionGroup(
                        state = state,
                        onChange = onChange,
                        routes = routes,
                        perAppLoaded = perAppLoaded,
                        onOpenLiveChip = { chipSheetOpen = true },
                        onOpenLiveStyle = { styleSheetOpen = true },
                    )
                    SubscriptionGroup(state, onChange, routes)
                    AppearanceGroup(state, onOpenTheme, routes)
                    AdvancedGroup(state, routes, configRev, dnsLoaded, logLevel)
                    RvUpdateGroup(version, update, routes.checkUpdate, geoData, routes.geoUpdate, routes.lab, state.geoInterval, routes.geoInterval, routes.geoData)
                    RvAboutEntry(version, routes.about)
                }
            }
        }
    }
    val manual = stringResource(R.string.rv_settings_quick_tile_manual)
    if (state != null) {
        RvInfoSheet(state.tileSheet, stringResource(R.string.rv_settings_quick_tile), manual, stringResource(R.string.rv_done)) { onChange(state.copy(tileSheet = false)) }
        RvSheet(chipSheetOpen, { chipSheetOpen = false }, RvSheetHead(stringResource(R.string.rv_settings_live_chip))) {
            RvSheetBody(
                null,
                block = {
                    RvSettingsRadioCard {
                        RvLiveChipMode.entries.forEach { mode ->
                            RvRadioRow(null, stringResource(mode.label), mode == state.liveChipMode) {
                                onChange(state.copy(liveChipMode = mode))
                                chipSheetOpen = false
                            }
                        }
                    }
                },
            )
        }
        RvSheet(styleSheetOpen, { styleSheetOpen = false }, RvSheetHead(stringResource(R.string.rv_settings_live_style))) {
            RvSheetBody(
                null,
                block = {
                    RvSettingsRadioCard {
                        RvLiveNotificationStyle.entries.forEach { style ->
                            RvRadioRow(null, stringResource(style.label), style == state.liveNotificationStyle) {
                                onChange(state.copy(liveNotificationStyle = style))
                                styleSheetOpen = false
                            }
                        }
                    }
                },
            )
        }
    }
}

/**
 * The mark beside the centred title ([titleBlock]), on a faint dot texture that runs up behind the bar, and the two
 * round actions under it, their labels one size ([rvActionRowFit]); 匯出診斷 opens 回報問題, and 檢查更新 runs the
 * update check, drawn as [rvUpdateActionLabel], read as [rvUpdateLabel] (named by its [update]) and busy, deaf to a
 * second tap, while it asks.
 */
@Composable
private fun Hero(titleBlock: Modifier, insets: WindowInsets, routes: RvSettingsRoutes, update: RvUpdate) {
    val status = with(LocalDensity.current) { insets.getTop(this).toDp() }
    Box(Modifier.fillMaxWidth()) {
        // No dot on the status bar's clock (S8-08): the map starts under it, as 活動's does.
        val dots = Modifier.rvDotMap(null, Rv.colors.dots, status + rvBarHeight() + RvSettingsSpace.mapDrop, fadeTop = status, onBlack = rvOnBlack)
        val mapTrim = RvSettingsSpace.titleToActions - RvSettingsSpace.mapTitleToActions
        Box(Modifier.matchParentSize().padding(bottom = mapTrim).graphicsLayer { alpha = RvSettingsAlpha.HERO_DOTS }.then(dots))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            RvBarSpacer(insets)
            Spacer(Modifier.height(RvSettingsSpace.heroTop))
            Row(titleBlock, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(RvSettingsSpace.markGap)) {
                RvDuckMark(RvSettingsSize.mark)
                RvText(stringResource(R.string.hub_settings), Rv.type.largeTitle, Modifier.semantics { heading() })
            }
            Spacer(Modifier.height(RvSettingsSpace.titleToActions))
            val labels = listOf(stringResource(R.string.rv_settings_export_diagnostics), rvUpdateActionLabel(update))
            HeroPair(labels, routes, update)
        }
    }
}

/**
 * The hero's two round actions, side by side in [RvSettingsSpace.actionColumn] each; at a larger font each takes half the
 * page, and the two stack where a label is not whole even there, so the labels grow with the font.
 */
@Composable
private fun HeroPair(labels: List<String>, routes: RvSettingsRoutes, update: RvUpdate) {
    val checking = update == RvUpdate.Checking
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = RvSpace.gutter), contentAlignment = Alignment.TopCenter) {
        val half = (maxWidth - RvSettingsSpace.actionGap) / 2
        val stacked = rvActionsStack(labels, half)
        val width = when {
            LocalDensity.current.fontScale <= 1f -> RvSettingsSpace.actionColumn
            stacked -> maxWidth
            else -> half
        }
        val style = rvActionRowFit(labels, width)
        val column = Modifier.width(width)
        val report: @Composable () -> Unit = { RvAction(R.drawable.rv_sym_ios_share, labels[0], routes.report, column, labelStyle = style) }
        val check: @Composable () -> Unit = {
            RvAction(R.drawable.rv_settings_ic_update, labels[1], routes.checkUpdate, column, busy = checking, labelStyle = style, enabled = !checking, description = rvUpdateLabel(update))
        }
        if (stacked) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(RvSpace.controlToControl)) {
                report()
                check()
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(RvSettingsSpace.actionGap)) {
                report()
                check()
            }
        }
    }
}

/**
 * Where 設定 leads beyond the theme: the system's VPN settings, where always-on is turned on (Android owns that switch, D14), 依 App, the DNS picker, the effective config, 回報問題 from 進階's row
 * and the hero's 匯出診斷, 日誌等級 ([logLevel]), 關於 doona (which holds the licences), and the configuration's overview; and 加到快速設定
 * ([addTile]), the system's dialog or the sheet that tells how; the GeoIP/GeoSite update ([geoUpdate], with its sample flag); and
 * how often that data updates by itself ([geoInterval], the page GeoIP/GeoSite 自動更新's row opens); the update check ([checkUpdate], the hero's action) and a newer release's GitHub page ([release]); and the
 * language page ([language]), the update interval page for new subscriptions ([interval]) and 實驗室 ([lab]). The app downloads nothing: the
 * release opens in the browser.
 */
internal class RvSettingsRoutes(
    val alwaysOn: () -> Unit,
    val addTile: () -> Unit,
    val perApp: () -> Unit,
    val dns: () -> Unit,
    val effectiveConfig: () -> Unit,
    val report: () -> Unit,
    val logLevel: () -> Unit,
    val geoInterval: () -> Unit,
    val about: () -> Unit,
    val config: () -> Unit,
    val geoUpdate: () -> Unit,
    val checkUpdate: () -> Unit,
    val release: () -> Unit,
    val language: () -> Unit,
    val interval: () -> Unit,
    val lab: () -> Unit,
    val diagnostics: () -> Unit,
    val notifySettings: () -> Unit = {},
    val liveNotifySettings: () -> Unit = {},
    val background: () -> Unit = {},
    val geoData: () -> Unit = {},
    val disguise: () -> Unit = {},
)

/**
 * 連線: always-on as a row that opens the system's VPN settings, since Android, not the app, turns it on; until the
 * quick settings tile is added, 加到快速設定 under it, the other row that hands over to the system, with 活動's power
 * glyph since the tile connects and disconnects as that action does; the apps that use the tunnel, which opens 依 App;
 * 關閉 IPv6, which rebuilds a running tunnel; then 切換後中斷舊連線 and the drop notice, last as the card's one-line rows (rows with a second line first, owner, 2026-12-01). The LAN always
 * stays outside the tunnel (D25), so there is no switch for it; the footnote says so.
 */
@Composable
private fun ConnectionGroup(
    state: RvSettingsState,
    onChange: (RvSettingsState) -> Unit,
    routes: RvSettingsRoutes,
    perAppLoaded: Boolean,
    onOpenLiveChip: () -> Unit,
    onOpenLiveStyle: () -> Unit,
) {
    RvSettingsSection(stringResource(R.string.rv_settings_group_connection))
    RvSettingsCard {
        RvSettingsNavRow(
            stringResource(R.string.rv_settings_always_on),
            R.drawable.rv_sym_vpn_lock,
            routes.alwaysOn,
            subtitle = stringResource(R.string.rv_settings_always_on_sub),
        )
        RvSettingsNavRow(
            stringResource(R.string.rv_bg_title),
            R.drawable.rv_sym_sync_alt,
            routes.background,
            subtitle = stringResource(R.string.rv_settings_background_sub),
        )
        // Once the tile is added its entry folds away as a row does, and the rows under it move up.
        RvItems(listOfNotNull(QUICK_TILE.takeUnless { state.tileAdded }), { it }) {
            RvSettingsNavRow(
                stringResource(R.string.rv_settings_quick_tile),
                R.drawable.rv_sym_power,
                routes.addTile,
                subtitle = stringResource(R.string.rv_settings_quick_tile_sub),
            )
        }
        RvSettingsNavRow(stringResource(R.string.rv_settings_per_app), R.drawable.rv_sym_apps, routes.perApp, perAppValue(state.perApp).takeIf { perAppLoaded })
        RvSwitchRow(
            R.drawable.rv_sym_link_off,
            stringResource(R.string.rv_settings_ipv6_off),
            state.ipv6Off,
            subtitle = stringResource(R.string.rv_settings_ipv6_off_sub),
            onChange = { onChange(state.copy(ipv6Off = it)) },
        )
        RvSwitchRow(R.drawable.rv_sym_link, stringResource(R.string.rv_settings_close_on_switch), state.closeOnSwitch, onChange = { onChange(state.copy(closeOnSwitch = it)) })
        if (state.notificationsBlocked) {
            NotificationsBlockedRow(stringResource(R.string.rv_settings_notify_drop), routes.notifySettings)
        } else {
            RvSwitchRow(R.drawable.rv_settings_ic_notifications, stringResource(R.string.rv_settings_notify_drop), state.notifyOnDrop, onChange = { onChange(state.copy(notifyOnDrop = it)) })
        }
        if (state.liveNotificationSupported) {
            LiveNotificationRows(state, onChange, routes, onOpenLiveChip, onOpenLiveStyle)
        }
    }
    RvFootnote(stringResource(R.string.rv_settings_connection_footer))
}

@Composable
private fun LiveNotificationRows(
    state: RvSettingsState,
    onChange: (RvSettingsState) -> Unit,
    routes: RvSettingsRoutes,
    onOpenLiveChip: () -> Unit,
    onOpenLiveStyle: () -> Unit,
) {
    val liveTitle = stringResource(R.string.rv_settings_live_notify)
    when {
        state.notificationsBlocked -> NotificationsBlockedRow(liveTitle, routes.notifySettings)

        state.liveNotificationBlocked -> RvSettingsNavRow(
            liveTitle,
            R.drawable.rv_settings_ic_notifications,
            routes.liveNotifySettings,
            subtitle = stringResource(R.string.rv_live_notify_denied),
        )

        else -> {
            RvSwitchRow(
                R.drawable.rv_settings_ic_notifications,
                liveTitle,
                state.liveNotificationEnabled,
                subtitle = stringResource(R.string.rv_settings_live_notify_sub),
                onChange = { onChange(state.copy(liveNotificationEnabled = it)) },
            )
            if (state.liveNotificationEnabled) {
                RvSettingsNavRow(
                    stringResource(R.string.rv_settings_live_chip),
                    R.drawable.rv_sym_info,
                    onOpenLiveChip,
                    stringResource(state.liveChipMode.label),
                )
                RvSettingsNavRow(
                    stringResource(R.string.rv_settings_live_style),
                    R.drawable.rv_sym_rule,
                    onOpenLiveStyle,
                    stringResource(state.liveNotificationStyle.label),
                )
            }
        }
    }
}

/**
 * A notification switch while Android blocks doona's notifications: whatever it was set to, nothing is posted, so it
 * is a row that says so and opens the system's notification settings, as 永遠開啟 opens the VPN settings.
 */
@Composable
private fun NotificationsBlockedRow(title: String, onClick: () -> Unit) =
    RvSettingsNavRow(title, R.drawable.rv_settings_ic_notifications, onClick, subtitle = stringResource(R.string.rv_notify_denied))

@Composable
private fun SubscriptionGroup(state: RvSettingsState, onChange: (RvSettingsState) -> Unit, routes: RvSettingsRoutes) {
    RvSettingsSection(stringResource(R.string.rv_settings_group_subscription))
    RvSettingsCard {
        // The interval's row has a second line; 自動更新 has one only with honk's switch, so it goes last (owner, 2026-12-01).
        RvSettingsNavRow(stringResource(R.string.rv_settings_update_interval), R.drawable.rv_sym_schedule, routes.interval, rvIntervalLabel(state.subscriptionInterval))
        if (state.notificationsBlocked) {
            NotificationsBlockedRow(stringResource(R.string.rv_settings_sub_reminders), routes.notifySettings)
        } else {
            RvSwitchRow(
                R.drawable.rv_settings_ic_notifications,
                stringResource(R.string.rv_settings_sub_reminders),
                state.subscriptionReminders,
                stringResource(R.string.rv_settings_sub_reminders_sub),
            ) { onChange(state.copy(subscriptionReminders = it)) }
        }
        val auto = state.subscriptionAutoUpdate
        if (auto != null) {
            RvSwitchRow(R.drawable.rv_sym_rss_feed, stringResource(R.string.rv_settings_auto_update), auto, stringResource(R.string.rv_settings_auto_update_sub)) {
                onChange(state.copy(subscriptionAutoUpdate = it))
            }
        } else {
            // honk keeps the switch only with its state database.
            RvSettingsRow(stringResource(R.string.rv_settings_auto_update), icon = R.drawable.rv_sym_rss_feed, enabled = false) {
                RvText(RV_NO_VALUE, Rv.type.rowValue)
            }
        }
    }
}

@Composable
private fun AppearanceGroup(state: RvSettingsState, onOpenTheme: () -> Unit, routes: RvSettingsRoutes) {
    RvSettingsSection(stringResource(R.string.rv_settings_group_appearance))
    RvSettingsCard {
        RvSettingsNavRow(stringResource(R.string.rv_settings_theme), R.drawable.rv_settings_ic_palette, onOpenTheme, stringResource(state.appearance.mode.label))
        RvSettingsNavRow(stringResource(R.string.rv_settings_language), R.drawable.rv_settings_ic_language, routes.language, stringResource(state.language.label))
        RvSettingsNavRow(stringResource(R.string.rv_settings_disguise), IconsR.drawable.sym_theater_comedy, routes.disguise, stringResource(state.disguise.label))
    }
}

/**
 * 進階: the rows with a second line first, those with one line last, so the two heights do not alternate (owner, 2026-12-01).
 * Two lines: the DNS server (the picker); 日誌等級, the core's [logLevel] as its value (owner, 2026-11-26 07:13, q-p6a-logrow),
 * with the log page's 除錯 glyph; the config and its revision. One line: 回報問題, the report page, with the hero's 匯出診斷
 * glyph; 診斷, the diagnostic pages' 總覽; the effective config, read-only.
 */
@Composable
private fun AdvancedGroup(state: RvSettingsState, routes: RvSettingsRoutes, configRev: Long?, dnsLoaded: Boolean, logLevel: RvLogLevel) {
    RvSettingsSection(stringResource(R.string.rv_settings_group_advanced))
    RvSettingsCard {
        RvSettingsNavRow(stringResource(R.string.rv_settings_dns), R.drawable.rv_sym_dns, routes.dns, dnsValue(state.dns).takeIf { dnsLoaded })
        RvSettingsNavRow(stringResource(R.string.rv_settings_log_level), R.drawable.rv_settings_ic_description, routes.logLevel, stringResource(logLevel.label))
        RvSettingsNavRow(stringResource(R.string.rv_config_title), R.drawable.rv_sym_edit, routes.config, configRev?.let { stringResource(R.string.rv_config_revision, it) } ?: RV_NO_VALUE)
        RvSettingsNavRow(stringResource(R.string.rv_report_title), R.drawable.rv_sym_ios_share, routes.report)
        RvSettingsNavRow(stringResource(R.string.rv_diag_title), R.drawable.rv_sym_info, routes.diagnostics)
        RvSettingsNavRow(stringResource(R.string.rv_effective_open), R.drawable.rv_sym_rule, routes.effectiveConfig)
    }
}

/** The DNS row's second line: the preset's name, or 自訂 for servers no preset names. */
@Composable
private fun dnsValue(dns: RvDnsUpstream?): String = stringResource(dns?.label ?: R.string.rv_settings_dns_custom)

/** 依 App's policy as its row's second line: every app, or how many apps it takes or keeps out. */
@Composable
private fun perAppValue(perApp: RvPerApp): String = when (perApp.policy) {
    RvAppPolicy.All -> stringResource(R.string.perapp_policy_all)
    RvAppPolicy.Only -> pluralStringResource(R.plurals.rv_settings_per_app_value, perApp.packages.size, perApp.packages.size)
    RvAppPolicy.Except -> pluralStringResource(R.plurals.rv_settings_per_app_except, perApp.packages.size, perApp.packages.size)
}

/** The settings page's banner slots, one per source, and the quick tile entry's one row. */
private const val SAVE_BANNER = "save"
private const val UPDATE_BANNER = "update"
private const val QUICK_TILE = "tile"
