package dev.doona.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import dev.doona.android.R
import dev.doona.android.data.settings.LiveChipMode
import dev.doona.android.data.settings.LiveNotificationConfig
import dev.doona.android.data.settings.LiveNotificationStyle
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.feature.activity.MainOutbound
import dev.doona.android.feature.activity.label
import java.util.Locale
import kotlin.math.roundToInt

internal const val LIVE_CHANNEL_ID = "vpn-live"

// Matches Notification.EXTRA_REQUEST_PROMOTED_ONGOING (public from API 36.1 / 37; extra key read since API 36.0).
// Calling Builder.setRequestPromotedOngoing(true) directly throws NoSuchMethodError on base Android 16.0.
internal const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

internal const val LIVE_PROGRESS_MAX = 100
internal const val LIVE_PROGRESS_CONNECTED = 100
internal const val LIVE_PROGRESS_CONNECTING = 30
internal const val LIVE_PROGRESS_IDLE = 0
private const val MAX_CHIP_CODE_POINTS = 7
private const val MAX_NODE_CODE_POINTS = 6

internal fun createLiveNotificationChannel(context: Context, manager: NotificationManager) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
    val name = context.getString(R.string.vpn_live_channel_name)
    val channel = NotificationChannel(LIVE_CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT).apply {
        setSound(null, null)
        enableVibration(false)
        setShowBadge(false)
    }
    manager.createNotificationChannel(channel)
}

internal fun formatShortChip(
    context: Context,
    status: Status,
    traffic: Traffic?,
    outbound: MainOutbound?,
    chipMode: LiveChipMode,
): String {
    val raw = when (status) {
        Status.Starting -> context.getString(R.string.vpn_live_chip_starting)
        Status.Stopping -> context.getString(R.string.vpn_live_chip_stopping)
        is Status.Failed -> context.getString(if (status.routesCovered) R.string.vpn_live_chip_paused else R.string.vpn_live_chip_failed)
        Status.Stopped -> return ""
        is Status.Running -> runningChipText(context, traffic, outbound, chipMode)
    }
    return truncateCodePoints(raw.trim(), MAX_CHIP_CODE_POINTS)
}

private fun runningChipText(
    context: Context,
    traffic: Traffic?,
    outbound: MainOutbound?,
    chipMode: LiveChipMode,
): String = when (chipMode) {
    LiveChipMode.Speed -> traffic?.let(::compactSpeedChip) ?: context.getString(R.string.vpn_live_chip_connected)
    LiveChipMode.Node -> compactNodeChip(outbound) ?: outboundModeLabel(context, outbound)
    LiveChipMode.Mode -> outboundModeLabel(context, outbound)
}

private fun outboundModeLabel(context: Context, outbound: MainOutbound?): String =
    outbound?.mode?.let { context.getString(it.label) } ?: context.getString(R.string.vpn_live_chip_connected)

internal fun applyLivePromotion(
    builder: Notification.Builder,
    text: VpnNotifications.Text,
    config: LiveNotificationConfig,
    whenMs: Long,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
    builder
        .addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        .setShowWhen(true)
        .setUsesChronometer(text.chronometer)
        .setWhen(whenMs)
    text.shortChip?.takeIf { it.isNotEmpty() }?.let { builder.setShortCriticalText(it) }
    if (config.style == LiveNotificationStyle.Progress) {
        val progressStyle = Notification.ProgressStyle()
            .setStyledByProgress(false)
            .setProgressSegments(listOf(Notification.ProgressStyle.Segment(LIVE_PROGRESS_MAX)))
            .setProgress(text.progress.coerceIn(0, LIVE_PROGRESS_MAX))
        builder.setStyle(progressStyle)
    }
}

internal fun logLivePromotionDiagnostics(
    manager: NotificationManager,
    config: LiveNotificationConfig,
    canPost: Boolean,
    isSupported: Boolean,
    notification: Notification,
) {
    val channel = notification.channelId ?: if (config.enabled && canPost) LIVE_CHANNEL_ID else VpnNotifications.CHANNEL
    val importance = manager.getNotificationChannel(channel)?.importance
    val promotable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        notification.hasPromotableCharacteristics()
    } else {
        false
    }
    val activePromoted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        manager.activeNotifications
            .firstOrNull { it.id == VpnNotifications.ID }
            ?.notification
            ?.let { it.flags and Notification.FLAG_PROMOTED_ONGOING != 0 }
    } else {
        false
    }
    val msg = "live notification: sdk=${Build.VERSION.SDK_INT} enabled=${config.enabled} canPost=$canPost " +
        "channel=$channel importance=$importance style=${config.style.name} " +
        "promotable=$promotable activePromoted=$activePromoted"
    if (config.enabled && isSupported && (!canPost || !promotable || activePromoted != true)) {
        VpnLog.warn(msg)
    } else {
        VpnLog.info(msg)
    }
}

/** Compact single-direction speed chip such as `↓1.2M`, `↓512K`, `↑48K`, or `↓0K`. */
internal fun compactSpeedChip(traffic: Traffic): String {
    val down = traffic.downRate.coerceAtLeast(0L)
    val up = traffic.upRate.coerceAtLeast(0L)
    val (arrow, bps) = if (down >= up) "↓" to down else "↑" to up
    val value = when {
        bps >= 1_000_000_000L -> formatRateUnit(bps / 1_000_000_000.0, "G")
        bps >= 1_000_000L -> formatRateUnit(bps / 1_000_000.0, "M")
        bps >= 1_000L -> "${(bps / 1_000.0).roundToInt()}K"
        else -> "0K"
    }
    return "$arrow$value"
}

private fun formatRateUnit(amount: Double, unit: String): String = if (amount >= 10.0) {
    "${amount.roundToInt()}$unit"
} else {
    String.format(Locale.US, "%.1f%s", amount, unit)
}

/** Strips leading regional-indicator flag emojis and whitespace for compact chip display. */
internal fun compactNodeChip(outbound: MainOutbound?): String? {
    val name = outbound?.node?.trim().orEmpty()
    if (name.isEmpty()) return null
    val cleaned = buildString {
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            val charCount = Character.charCount(cp)
            val skip = cp in 0x1F1E6..0x1F1FF || cp in 0x1F300..0x1FAFF || cp == 0xFE0F || cp == 0x200D
            if (!skip) appendCodePoint(cp)
            i += charCount
        }
    }.trim()
    return truncateCodePoints(cleaned.ifEmpty { name }, MAX_NODE_CODE_POINTS)
}

internal fun truncateCodePoints(text: String, maxCodePoints: Int): String {
    if (text.codePointCount(0, text.length) <= maxCodePoints) return text
    return text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
}
