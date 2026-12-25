package dev.doona.android.feature.model

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import dev.doona.android.R
import java.util.Locale

/** The app's languages, each named in itself, as a language list names them; [System] follows the phone's. */
internal enum class RvLanguage(@StringRes val label: Int, val tag: String) {
    System(R.string.rv_settings_theme_system, ""),
    English(R.string.rv_language_english, "en"),
    TraditionalChinese(R.string.rv_language_zh_hant, "zh-TW"),
    SimplifiedChinese(R.string.rv_language_zh_hans, "zh-CN"),
    ;

    companion object {
        /**
         * The choice a per-app locale list ([tag]s as `LanguageSettings.languageTags` gives them) stands for: none is
         * [System]; Chinese is Traditional when its script is Hant or its region Taiwan, Hong Kong or Macao, else
         * Simplified; any other language shows the app's English.
         */
        fun of(tags: String): RvLanguage {
            val first = tags.substringBefore(',').trim()
            if (first.isEmpty()) return System
            val locale = Locale.forLanguageTag(first)
            if (locale.language != "zh") return English
            val traditional = locale.script == "Hant" || (locale.script.isEmpty() && locale.country in TRADITIONAL_REGIONS)
            return if (traditional) TraditionalChinese else SimplifiedChinese
        }

        private val TRADITIONAL_REGIONS = setOf("TW", "HK", "MO")
    }
}

/** What the home screen shows the app as: doona's own icon and name, or another app's ([icon], [label]). */
internal enum class RvDisguise(@DrawableRes val icon: Int, @StringRes val label: Int) {
    Doona(R.mipmap.ic_launcher, R.string.app_name),
    Calculator(R.mipmap.ic_disguise_calculator, R.string.rv_disguise_calculator),
    Notes(R.mipmap.ic_disguise_notes, R.string.rv_disguise_notes),
    Weather(R.mipmap.ic_disguise_weather, R.string.rv_disguise_weather),
    Clock(R.mipmap.ic_disguise_clock, R.string.rv_disguise_clock),
    Compass(R.mipmap.ic_disguise_compass, R.string.rv_disguise_compass),
    Files(R.mipmap.ic_disguise_files, R.string.rv_disguise_files),
    Flashlight(R.mipmap.ic_disguise_flashlight, R.string.rv_disguise_flashlight),
}

/** Which theme the app wears: the system's, light, dark, or dark on pure black. */
internal enum class RvThemeMode(@StringRes val label: Int) {
    System(R.string.rv_settings_theme_system),
    Light(R.string.rv_settings_theme_light),
    Dark(R.string.rv_settings_theme_dark),
    Black(R.string.rv_settings_theme_black),
}

/**
 * The theme page's choices: the mode and the accent's swatch: 0 follows the system (the scheme's own primary), 1 to 4 are
 * the theme page's fixed accent colours.
 */
@Immutable
internal data class RvAppearance(val mode: RvThemeMode, val accent: Int)

/** What 主題's ↺ stages, as the store reads with nothing stored: 跟隨系統 for both the theme and the mode. */
internal val RV_DEFAULT_APPEARANCE = RvAppearance(RvThemeMode.System, accent = 0)

/** The address shown in the picker and the complete endpoint written to honk's configuration. */
internal enum class RvDnsUpstream(@StringRes val label: Int, val address: String, tlsName: String) {
    Cloudflare(R.string.rv_settings_dns_cloudflare, "1.1.1.1", "cloudflare-dns.com"),
    Google(R.string.rv_settings_dns_google, "8.8.8.8", "dns.google"),
    Quad9(R.string.rv_settings_dns_quad9, "9.9.9.9", "dns.quad9.net"),
    AliDns(R.string.rv_settings_dns_alidns, "223.5.5.5", "dns.alidns.com"),
    ;

    val endpoint = "https://$address/dns-query?tls_server_name=$tlsName"
}

/**
 * The effective GeoIP/GeoSite schedule or its unavailable state.
 */
internal enum class RvGeoInterval(@StringRes val label: Int) {
    Off(R.string.ui_off),
    Daily(R.string.rv_geo_interval_daily),
    Weekly(R.string.rv_geo_interval_weekly),
    Custom(R.string.rv_geo_interval_custom),
    Unavailable(R.string.rv_geo_interval_unavailable),
}

/** What the Android 16+ Live Notification status-bar chip shows while connected. */
internal enum class RvLiveChipMode(@StringRes val label: Int) {
    Speed(R.string.rv_settings_live_chip_speed),
    Node(R.string.rv_settings_live_chip_node),
    Mode(R.string.rv_settings_live_chip_mode),
}

/** Which notification template Android 16+ Live Notification uses (for OEM Fluid Cloud compatibility). */
internal enum class RvLiveNotificationStyle(@StringRes val label: Int) {
    Standard(R.string.rv_settings_live_style_standard),
    Progress(R.string.rv_settings_live_style_progress),
}

/**
 * What the settings page shows. The appearance is the theme page's state, so the 主題 row reads what the page sets;
 * [perApp] is what 依 App saved; [dns] the preset the core's DNS servers are, null for servers no preset names
 * (自訂). Until the quick settings tile is [tileAdded], 連線 offers 加到快速設定; [tileSheet] is
 * the sheet that tells how to add it by hand. While Android blocks doona's notifications ([notificationsBlocked]), the
 * notification switches give way to rows that open the system's notification settings. [geoInterval] is how often the GeoIP/GeoSite data updates by itself.
 */
@Immutable
internal data class RvSettingsState(
    val notifyOnDrop: Boolean,
    val perApp: RvPerApp,
    val appearance: RvAppearance,
    val dns: RvDnsUpstream?,
    val language: RvLanguage = RvLanguage.TraditionalChinese,
    val disguise: RvDisguise = RvDisguise.Doona,
    val tileAdded: Boolean = true,
    val tileSheet: Boolean = false,
    val geoInterval: RvGeoInterval? = null,
    val subscriptionAutoUpdate: Boolean? = null,
    val subscriptionReminders: Boolean = true,
    val closeOnSwitch: Boolean = true,
    val ipv6Off: Boolean = false,
    /** 更新間隔 for new subscriptions, in seconds (0: never by itself). */
    val subscriptionInterval: Int = 86_400,
    val notificationsBlocked: Boolean = false,
    val liveNotificationSupported: Boolean = false,
    val liveNotificationBlocked: Boolean = false,
    val liveNotificationEnabled: Boolean = true,
    val liveChipMode: RvLiveChipMode = RvLiveChipMode.Speed,
    val liveNotificationStyle: RvLiveNotificationStyle = RvLiveNotificationStyle.Standard,
)
