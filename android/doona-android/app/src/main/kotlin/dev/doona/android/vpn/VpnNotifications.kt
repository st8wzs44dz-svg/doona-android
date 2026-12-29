package dev.doona.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import dev.doona.android.R
import dev.doona.android.app.DoonaApplication
import dev.doona.android.app.MainActivity
import dev.doona.android.data.settings.DropNoticeSettings
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.data.settings.LiveChipMode
import dev.doona.android.data.settings.LiveNotificationConfig
import dev.doona.android.data.settings.LiveNotificationStyle
import dev.doona.android.designsystem.rv.RvFormat
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.engine.vpnTrafficPaused
import dev.doona.android.feature.activity.MainOutbound
import dev.doona.android.feature.activity.label
import dev.doona.android.feature.activity.readMainOutbound
import dev.doona.android.honk.RestoreOffer
import dev.doona.android.honk.configUnusableText
import dev.doona.android.honk.configUnusableTitle
import dev.doona.android.honk.startFailureText
import dev.doona.android.report.VpnDeath
import dev.doona.android.report.VpnDeaths
import dev.doona.android.report.vpnDeath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Opens doona's own launcher activity: a build with a second launcher (the design sample) must not answer for the app. */
internal fun launchIntent(context: Context): Intent =
    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** 活動's mode and main node, read from honk on [DoonaApplication.io]; null when honk cannot be read. */
internal suspend fun DoonaApplication.mainOutbound(): MainOutbound? = withContext(io) {
    try {
        readMainOutbound(container.nativeApi)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        VpnLog.warn("main node unreadable (${e.javaClass.simpleName})")
        null
    }
}

/** The notifications [ServiceEngine] posts itself, apart from the service's. */
internal interface EngineNotices {
    /** 設定無法使用 for honk opened in recovery (plan D7), offering [offer] when there is one. */
    fun showRecovery(offer: RestoreOffer?)

    /** Takes 設定無法使用 away once its restore ran, or its offer no longer matches honk's revisions. */
    fun dismissUnusable()

    /** Android refused the foreground start a restore asked for: the VPN stays off until the user connects. */
    fun showStartRefused()
}

/** The VPN notification: status, outbound and live rates while a session lasts, and the reason when one fails. */
internal class VpnNotifications(
    private val base: Context,
    private val initiallyLive: Boolean = true,
    private val canPostPromoted: (() -> Boolean)? = null,
) : EngineNotices {
    private var context = LanguageSettings.localized(base)
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** What the ongoing notification says; an update that would not change it is skipped. */
    data class Text(
        val title: String,
        val body: String?,
        val disconnect: String,
        val shortChip: String? = null,
        val chronometer: Boolean = false,
        val progress: Int = LIVE_PROGRESS_IDLE,
    )

    private data class DiagKey(val request: Long, val useLive: Boolean, val style: LiveNotificationStyle, val channel: String)

    @Volatile
    private var startedRequest: Long = 0L

    @Volatile
    private var startedAtMs: Long = 0L

    @Volatile
    private var lastDiagKey: DiagKey? = null

    private val postLock = Any()

    @Volatile
    private var lastPostedChannel: String? = null

    fun createChannel() {
        val name = context.getString(R.string.vpn_channel_name)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW))
        createLiveNotificationChannel(context, manager)
        val dropName = context.getString(R.string.vpn_drop_channel_name)
        manager.createNotificationChannel(NotificationChannel(DROP_CHANNEL, dropName, NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Whether this Android version supports native Live Updates (API 36 / Android 16+). */
    fun isLiveSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    /** Whether the OS currently allows this app to post promoted ongoing notifications. */
    fun canPostLive(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        canPostPromoted?.invoke() ?: manager.canPostPromotedNotifications()
    } else {
        false
    }

    fun needsChannelRefresh(config: LiveNotificationConfig): Boolean =
        lastPostedChannel != null && lastPostedChannel != activeChannel(config)

    fun useLive(config: LiveNotificationConfig): Boolean = config.enabled && canPostLive()

    fun activeChannel(config: LiveNotificationConfig): String = if (useLive(config)) CHANNEL_LIVE else CHANNEL

    /**
     * Null once the session has ended. While running, the title names [outbound]'s mode and node, if honk gave a mode,
     * and the rates show if [traffic] is given.
     */
    fun text(
        status: Status,
        traffic: Traffic?,
        outbound: MainOutbound? = null,
        chipMode: LiveChipMode = LiveChipMode.Speed,
    ): Text? {
        if (status.ended) return null
        val title = when (status) {
            Status.Starting -> context.getString(R.string.vpn_status_starting)
            is Status.Running -> outbound?.let(::outboundTitle) ?: context.getString(R.string.vpn_status_running)
            Status.Stopping -> context.getString(R.string.vpn_status_stopping)
            is Status.Failed -> context.getString(R.string.vpn_status_failed)
            Status.Stopped -> return null
        }
        // Written as 活動 writes a live rate (`0.0 kB/s`), not as Android writes a file size.
        val rates = traffic?.takeIf { status is Status.Running }?.let {
            val format = RvFormat(context.resources.configuration.locales[0])
            context.getString(R.string.vpn_rates, format.liveRate(it.upRate.toDouble()).toString(), format.liveRate(it.downRate.toDouble()).toString())
        }
        val body = when (status) {
            is Status.Failed -> context.getString(if (status.routesCovered) R.string.vpn_failure_traffic_held else R.string.vpn_failure_start_failed)
            else -> rates
        }
        val chip = shortChip(status, traffic, outbound, chipMode)
        val progress = when (status) {
            is Status.Running -> LIVE_PROGRESS_CONNECTED
            Status.Starting -> LIVE_PROGRESS_CONNECTING
            else -> LIVE_PROGRESS_IDLE
        }
        return Text(
            title = title,
            body = body,
            disconnect = context.getString(R.string.vpn_action_disconnect),
            shortChip = chip,
            chronometer = status is Status.Running,
            progress = progress,
        )
    }

    internal fun shortChip(
        status: Status,
        traffic: Traffic?,
        outbound: MainOutbound?,
        chipMode: LiveChipMode,
    ): String = formatShortChip(context, status, traffic, outbound, chipMode)

    private fun outboundTitle(outbound: MainOutbound): String? {
        val mode = context.getString(outbound.mode?.label ?: return null)
        return outbound.node?.let { context.getString(R.string.vpn_outbound, mode, it) } ?: mode
    }

    private fun sessionStartedAt(request: Long, status: Status? = null): Long {
        if (status is Status.Running && status.sinceEpochMs > 0L) {
            startedRequest = request
            startedAtMs = status.sinceEpochMs
            return startedAtMs
        }
        if (startedRequest != request || startedAtMs <= 0L) {
            startedRequest = request
            startedAtMs = System.currentTimeMillis()
        }
        return startedAtMs
    }

    /** The ongoing notification for an active [status], before any rates are known. */
    fun ongoing(
        status: Status,
        request: Long,
        config: LiveNotificationConfig = LiveNotificationConfig(),
    ): Notification = ongoing(
        checkNotNull(text(status, traffic = null, outbound = null, chipMode = config.chipMode)),
        request,
        config,
        whenMs = sessionStartedAt(request, status),
    )

    fun ongoing(
        text: Text,
        request: Long,
        config: LiveNotificationConfig = LiveNotificationConfig(),
        whenMs: Long = sessionStartedAt(request),
    ): Notification {
        val promoted = useLive(config)
        val channel = if (promoted) CHANNEL_LIVE else CHANNEL
        val noteBuilder = builder(channel)
            .setContentTitle(text.title)
            .setContentText(text.body)
            .setOngoing(true)
        if (request != 0L) {
            val stop = PendingIntent.getService(context, 0, DoonaVpnService.stopIntent(context, request), PendingIntent.FLAG_IMMUTABLE)
            noteBuilder.addAction(Notification.Action.Builder(null, text.disconnect, stop).setAuthenticationRequired(true).build())
        }
        if (promoted) applyLivePromotion(noteBuilder, text, config, whenMs)
        return noteBuilder.build()
    }

    /** Logs promotion diagnostics unconditionally once per `(request, useLive, style, channel)`. */
    internal fun logPromotionState(request: Long, config: LiveNotificationConfig, notification: Notification) {
        val promoted = useLive(config)
        val channel = notification.channelId ?: activeChannel(config)
        val key = DiagKey(request, promoted, config.style, channel)
        if (lastDiagKey == key) return
        lastDiagKey = key
        logLivePromotionDiagnostics(manager, config, canPostLive(), isLiveSupported(), notification)
    }

    /** Configuration repair is available whether the failed start ended the session or left traffic held. */
    suspend fun showConfigRepair(session: Session, offer: suspend () -> RestoreOffer?, isCurrent: () -> Boolean): Boolean {
        val error = session.startError?.takeIf(::isConfigError) ?: return false
        val restore = offer()
        if (isCurrent()) showUnusable(context.startFailureText(error), restore, session.request)
        return true
    }

    /**
     * Tells why [session] ended. A start honk refused for its configuration shows 設定無法使用 instead, whatever the drop
     * setting, offering 還原上一版 when [offer] finds an earlier revision; any other refusal is an ordinary drop in honk's words.
     */
    suspend fun showDrop(session: Session, settings: DropNoticeSettings, offer: suspend () -> RestoreOffer?, isCurrent: () -> Boolean) {
        val reason = (session.status as? Status.Failed)?.reason ?: return
        if (showConfigRepair(session, offer, isCurrent)) return
        val error = session.startError
        val blocked = session.startBlock != null || reason == FailureReason.VpnNotEstablished
        if (!blocked && !dropEnabled(settings)) return
        if (!isCurrent()) return
        val body = when (session.startBlock) {
            VpnStartBlock.ForegroundStartNotAllowed -> context.getString(R.string.vpn_failure_foreground_refused)
            null -> error?.let { context.startFailureText(it) } ?: context.getString(reasonText(reason))
        }
        val title = if (blocked) R.string.vpn_start_blocked_title else R.string.vpn_failed_title
        manager.notify(DROP_ID, dropNotice(context.getString(title), body).build())
    }

    /**
     * At process start, clears what a process killed with the VPN up left behind. None of its code ran at that end, so
     * Android can keep its ongoing notification in the shade (seen on Android 17 after a SIGKILL) and the user was never
     * told of the drop. The drop notice follows 中斷連線時通知 and is skipped when [down] says a session started meanwhile;
     * [settings] are opened only for it.
     */
    fun afterProcessStart(settings: () -> DropNoticeSettings, down: () -> Boolean) {
        // No service of this process has run yet, so a foreground service's notification here is a killed process's. cancel
        // cannot take it; stopping the service it belongs to does.
        val leftover = manager.activeNotifications.any { it.id == ID && it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 }
        cancel()
        if (leftover) marks.launch(Dispatchers.Main) { DoonaVpnService.stopLeftover(base) }
        // Main.immediate queues the mark's read now, ahead of the mark a service started with this process writes.
        marks.launch(Dispatchers.Main.immediate) { showDeath(settings, down) }
    }

    /**
     * Tells of the drop when the previous process marked a session and never ended it, in the words of why Android ended
     * that process; the mark is taken either way. The drop goes into 事件 and the report whatever the notice does.
     */
    internal suspend fun showDeath(settings: () -> DropNoticeSettings, down: () -> Boolean) {
        // Set on markIo, so that previousDeath finds it there.
        val death = withContext(markIo) { takeDeath()?.also { VpnDeaths.last.value = it } } ?: return
        VpnLog.warn(death.cause.eventText, death.atEpochMs)
        if (!dropEnabled(settings()) || !down()) return
        // A notice already there, such as 設定無法使用 for honk opened in recovery, says more than this one.
        if (manager.activeNotifications.any { it.id == DROP_ID }) return
        createChannel()
        val body = context.getString(death.cause.text)
        manager.notify(DROP_ID, dropNotice(context.getString(R.string.vpn_failed_title), body).build())
    }

    /** The death of the session the previous process left marked, taking the mark; null when there is none. Blocking. */
    private fun takeDeath(): VpnDeath? {
        val mark = sessionMark(base)
        val pid = if (mark.exists()) mark.readText().toIntOrNull() else null
        return if (mark.delete()) vpnDeath(base, pid ?: 0) else null
    }

    /** Marks a session as begun ([open]) or ended, in the order asked, so the next process knows if this one died in one. */
    fun markSession(open: Boolean) {
        marks.launch {
            val mark = sessionMark(base)
            try {
                if (!open) {
                    mark.delete()
                } else if (mark.createNewFile()) {
                    mark.writeText("${Process.myPid()}")
                }
            } catch (e: IOException) {
                VpnLog.warn("session mark: ${e.javaClass.simpleName}")
            }
        }
    }

    /** honk gives no reason for a recovery, so the text is the generic one; no start of the user's is waiting on it. */
    override fun showRecovery(offer: RestoreOffer?) {
        createChannel()
        showUnusable(context.configUnusableText(null), offer, NO_REQUEST)
    }

    override fun dismissUnusable() = cancelDrop()

    override fun showStartRefused() {
        createChannel()
        val body = context.getString(R.string.vpn_failure_foreground_refused)
        manager.notify(DROP_ID, dropNotice(context.getString(R.string.vpn_start_blocked_title), body).build())
    }

    /**
     * 設定無法使用 saying [text], with 還原上一版 for [restore] when there is one; [request] is the user's start honk
     * refused, which the restore starts again, or [NO_REQUEST].
     */
    private fun showUnusable(text: String, restore: RestoreOffer?, request: Long) {
        val builder = dropNotice(context.configUnusableTitle(), text)
        if (restore != null) {
            val action = PendingIntent.getService(
                context,
                RESTORE_REQUEST,
                DoonaVpnService.restoreIntent(context, restore, request),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.vpn_action_restore), action).setAuthenticationRequired(true).build())
        }
        manager.notify(DROP_ID, builder.build())
    }

    private suspend fun dropEnabled(settings: DropNoticeSettings): Boolean = try {
        settings.notifyOnDrop.first()
    } catch (e: IOException) {
        VpnLog.warn("drop notification: settings read failed (${e.javaClass.simpleName})")
        false
    }

    fun cancelDrop() = manager.cancel(DROP_ID)

    /** False once [cancel] ran and until [resume]: a late update of an ended session must not bring the notification back. */
    @Volatile
    private var live = initiallyLive

    fun cancel() {
        synchronized(postLock) {
            live = false
            lastPostedChannel = null
            lastDiagKey = null
            manager.cancel(ID)
        }
    }

    /** A foreground start is posting the ongoing notification again, so updates may follow. */
    fun resume(channel: String? = null) {
        synchronized(postLock) {
            live = true
            if (channel != null) lastPostedChannel = channel
        }
    }

    /** Whether the ongoing notification is showing; it is not when Android dropped the foreground one for want of the permission. */
    fun posted(): Boolean = manager.activeNotifications.any { it.id == ID }

    /** Whether the ongoing notification can be read now; see [isNotificationSeen]. */
    fun seen(liveConfig: Flow<LiveNotificationConfig> = flowOf(LiveNotificationConfig())): Flow<Boolean> =
        notificationSeen(context, liveConfig.map(::activeChannel))

    /** Updates status immediately; only rate updates are limited to one every 2 s. */
    suspend fun keepCurrent(
        session: StateFlow<Session>,
        traffic: Flow<Traffic?>,
        outbound: Flow<MainOutbound?>? = null,
        liveConfig: Flow<LiveNotificationConfig> = flowOf(LiveNotificationConfig()),
        onChannelChanged: ((Notification) -> Unit)? = null,
    ) {
        val language = LanguageSettings.contexts(base).onEach { localized ->
            val changed = context.resources.configuration.locales != localized.resources.configuration.locales
            context = localized
            if (changed) createChannel()
        }
        val rates = flow {
            traffic.conflate().collect {
                emit(it)
                delay(MIN_UPDATE_MS)
            }
        }
        val activeOutbound = outbound ?: outboundWhileSeen(session, liveConfig)
        combine(session, rates, activeOutbound, language, liveConfig) { current, latest, node, _, config ->
            val status = if (current.recovering) Status.Starting else current.status
            UpdatePayload(current.request, status, status.vpnTrafficPaused, text(status, latest, node, config.chipMode), config)
        }.distinctUntilChanged().collect { (request, status, paused, text, config) ->
            if (text == null || (status == Status.Stopping && request == 0L)) return@collect
            var postedNotification: Notification? = null
            synchronized(postLock) {
                // A queued update must still belong to this session and describe its route coverage.
                val current = session.value
                val stillValid = live && current.request == request && (current.recovering || !current.status.ended) && (!paused || current.status.vpnTrafficPaused)
                if (stillValid) {
                    val notification = ongoing(text, request, config, sessionStartedAt(request, status))
                    val channel = notification.channelId
                    if (lastPostedChannel != null && lastPostedChannel != channel && onChannelChanged != null) {
                        onChannelChanged(notification)
                    } else {
                        manager.notify(ID, notification)
                    }
                    lastPostedChannel = channel
                    postedNotification = notification
                }
            }
            postedNotification?.let { logPromotionState(request, config, it) }
        }
    }

    private data class UpdatePayload(
        val request: Long,
        val status: Status,
        val paused: Boolean,
        val text: Text?,
        val config: LiveNotificationConfig,
    )

    /**
     * The running session's mode and main node, read every [OUTBOUND_MS] while the notification can be read: honk tells
     * no selection change. A hidden notification or a failed read keeps the last one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun outboundWhileSeen(
        session: StateFlow<Session>,
        liveConfig: Flow<LiveNotificationConfig>,
    ): Flow<MainOutbound?> =
        combine(session, seen(liveConfig)) { current, seen -> (current.status is Status.Running) to seen }
            .distinctUntilChanged()
            .flatMapLatest { (running, seen) ->
                when {
                    !running -> flowOf<MainOutbound?>(null)

                    !seen -> emptyFlow<MainOutbound?>()

                    else -> flow<MainOutbound?> {
                        while (true) {
                            (base.applicationContext as DoonaApplication).mainOutbound()?.let { emit(it) }
                            delay(OUTBOUND_MS)
                        }
                    }
                }
            }
            .onStart { emit(null) }

    /** A notice on the drop channel that alerts each time and goes away when tapped. */
    private fun dropNotice(title: String, body: String): Notification.Builder = builder(DROP_CHANNEL)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(Notification.BigTextStyle().bigText(body))
        .setOnlyAlertOnce(false)
        .setAutoCancel(true)

    private fun builder(channel: String = CHANNEL): Notification.Builder = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_duck)
        .setContentIntent(PendingIntent.getActivity(context, 0, launchIntent(context), PendingIntent.FLAG_IMMUTABLE))
        .setOnlyAlertOnce(true)
        .setShowWhen(false)

    private fun reasonText(reason: FailureReason) = when (reason) {
        FailureReason.NoAllowedApps -> R.string.vpn_failure_no_allowed_apps
        FailureReason.StartFailed -> R.string.vpn_failure_start_failed
        FailureReason.IncompatibleCore -> R.string.vpn_failure_incompatible_core
        FailureReason.CoreStopped -> R.string.vpn_failure_core_stopped
        FailureReason.Revoked -> R.string.vpn_drop_revoked
        FailureReason.VpnNotEstablished -> R.string.vpn_failure_not_established
    }

    companion object {
        const val ID = 1
        internal const val CHANNEL = "vpn"
        internal const val CHANNEL_LIVE = LIVE_CHANNEL_ID
        internal const val EXTRA_REQUEST_PROMOTED_ONGOING = dev.doona.android.vpn.EXTRA_REQUEST_PROMOTED_ONGOING
        private const val DROP_CHANNEL = "vpn-drop"
        private const val DROP_ID = 2
        private const val MIN_UPDATE_MS = 2_000L
        private const val OUTBOUND_MS = 5_000L
        private const val RESTORE_REQUEST = 1

        internal fun compactSpeed(traffic: Traffic): String = compactSpeedChip(traffic)

        internal fun compactNode(outbound: MainOutbound?): String? = compactNodeChip(outbound)

        /** One mark write at a time, in the order asked, in a scope no service's end cancels. */
        private val markIo = Dispatchers.IO.limitedParallelism(1)
        private val marks = CoroutineScope(SupervisorJob() + markIo)

        /** Exists while a session is open; left behind only by a process that died in one. */
        private fun sessionMark(context: Context) = File(context.noBackupFilesDir, "vpn-session")

        /** The death of the session the previous process held, if any. Waits for the read of its mark that [afterProcessStart] queued. */
        suspend fun previousDeath(): VpnDeath? = withContext(markIo) { VpnDeaths.last.value }

        /** Drains queued mark writes on [markIo] and deletes the session mark before an intentional exit. */
        suspend fun clearSessionMark(context: Context) {
            withContext(markIo) { runCatching { sessionMark(context).delete() } }
        }

        /** A restore that names no start of the user's, as for honk opened in recovery: it connects nothing. */
        const val NO_REQUEST = 0L
    }
}
