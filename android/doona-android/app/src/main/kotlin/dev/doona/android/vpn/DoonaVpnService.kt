package dev.doona.android.vpn

import android.app.ActivityManager
import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.Settings
import dev.doona.android.R
import dev.doona.android.app.DoonaApplication
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.data.network.activeBootstrapDns
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.LiveNotificationConfig
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.honk.RestoreOffer
import dev.doona.android.report.STALE_NOTIFICATION_STOP
import dev.doona.android.report.VpnStopCause
import dev.doona.android.report.connectionOwnerUid
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Whether another app's VPN is up. */
@Suppress("DEPRECATION") // allNetworks: a callback reports no network that is absent, and callers ask once or for a few seconds only.
internal fun ConnectivityManager.otherVpnUp(): Boolean = allNetworks.any { network ->
    val capabilities = getNetworkCapabilities(network)
    capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && capabilities.ownerUid != Process.myUid()
}

/**
 * The foreground VPN service. It holds no tunnel logic: start, stop and revoke go to the [TunnelController], and the
 * service follows the controller's status, staying in the foreground while a session lasts and stopping itself after.
 */
internal class DoonaVpnService :
    VpnService(),
    TunHost {
    // In the app the container's engine is a ServiceEngine; FakeEngine serves only previews and screenshot tests.
    private val engine get() = (application as DoonaApplication).container.engine as ServiceEngine
    private val scope = MainScope()
    private lateinit var notifications: VpnNotifications
    private lateinit var session: ServiceSession
    private lateinit var connectivity: ConnectivityManager

    @Volatile
    private var foreground = false

    @Volatile
    private var liveConfig = LiveNotificationConfig()

    // The opening start owns subsequent IDs until disconnect or until its terminal notice has been posted.
    @Volatile
    private var openingId = 0

    @Volatile
    private var pendingId = 0

    // Starts and notifications run on main; establishment and per-app saves run on the command lane.
    private val policyLock = Any()

    @Volatile
    private var sessionPolicy: VpnPolicy? = null
        set(value) {
            field = value
            engine.sessionLockdown.value = value?.lockdown == true
        }

    /**
     * A second binding on the intent system_server's VPN binds with (Vpn.establish). When this process dies, the tun goes
     * and system_server unbinds before Android has handled the death; were its binding the only one, Android would send
     * the unbind to the dead process, fail, and drop the service from the process (ActiveServices.removeConnectionLocked),
     * so the restart START_STICKY asks for is never scheduled and the 已連線 notification stays. While this binding lasts
     * that unbind is not sent. Flags 0: it neither creates the service nor keeps it alive.
     */
    private val holder = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }
    private var holding = false

    private val lockdownObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (session.open) refreshVpnPolicy()
        }
    }

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            val name = intent.data?.schemeSpecificPart ?: return
            scope.launch { engine.syncAppRoutingForPackageChange(name) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        notifications = VpnNotifications(this, initiallyLive = false)
        notifications.createChannel()
        val liveSettings = AppSettings.get(this).liveNotification
        session = ServiceSession(engine.controller)
        connectivity = getSystemService(ConnectivityManager::class.java)
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        registerReceiver(packages, packageFilter)
        // Android can change lockdown without sending another SERVICE_INTERFACE start. Observe, never read, the setting.
        contentResolver.registerContentObserver(Settings.Secure.getUriFor("always_on_vpn_lockdown"), false, lockdownObserver)
        scope.launch { liveSettings.collect { liveConfig = it } }
        scope.launch { session.follow(held = ::held, end = ::end) }
        scope.launch {
            notifications.keepCurrent(
                session = engine.controller.session,
                traffic = ratesWhileSeen(liveSettings),
                liveConfig = liveSettings,
                onChannelChanged = { notification ->
                    if (foreground) postForeground(notification)
                },
            )
        }
    }

    /** Rates for the notification, collected only while someone can read it, so a hidden one requests no samples. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun ratesWhileSeen(liveSettings: Flow<LiveNotificationConfig>): Flow<Traffic?> =
        notifications.seen(liveSettings).flatMapLatest { seen -> if (seen) engine.traffic else flowOf(null) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        pendingId = startId
        var restart = START_STICKY
        when (intent?.action) {
            ACTION_START -> handleUserStart(intent, startId)
            null -> handleStickyRestart(startId)
            SERVICE_INTERFACE -> restart = handleSystemStart(startId)
            ACTION_STOP -> stopRequestedSession(intent)
            ACTION_REFRESH -> handleRefresh()
            ACTION_RESTORE -> handleRestore(intent)
        }
        if (openingId == 0) stopPendingStart()
        // A revoke invalidates the request now but keeps the service until end() reports its outcome.
        return if (openingId != 0 && engine.controller.currentRequest != 0L) restart else START_NOT_STICKY
    }

    private fun handleUserStart(intent: Intent, startId: Int) {
        val block = goForeground(engine.controller.currentRequest)
        if (session.start(this, intent.getLongExtra(EXTRA_GENERATION, 0), block)) opened(startId)
    }

    // The restart START_STICKY asks for: this process's predecessor died in a session the user started and never
    // stopped. Without consent nothing connects, and the death notice Application.onCreate posts tells of the drop.
    private fun handleStickyRestart(startId: Int) {
        if (!session.open && VpnService.prepare(this) == null && session.startSystem(this, ::goForeground)) opened(startId)
    }

    // The notification permission came after the foreground start, so the notification was dropped: post it again.
    private fun handleRefresh() {
        val request = engine.controller.currentRequest
        if (foreground && request != 0L && (!notifications.posted() || notifications.needsChannelRefresh(liveConfig))) {
            goForeground(request)
        }
    }

    private fun handleRestore(intent: Intent) {
        val (offer, request) = restoreRequest(intent) ?: return
        if (request == engine.controller.currentRequest && engine.status.value != Status.Stopping) engine.restore(offer, request)
    }

    private fun handleSystemStart(startId: Int): Int {
        if (session.startSystem(this) { request -> if (session.open) null else goForeground(request) }) {
            opened(startId)
            // Android redelivers the system start after process death; an explicit stop cancels it.
            return START_REDELIVER_INTENT
        }
        if (session.open) refreshVpnPolicy()
        return START_STICKY
    }

    // The save already has a routing swap queued. If it sees lockdown first, wait for the rebuild instead.
    override fun refreshVpnPolicyForSave(): Long? = refreshVpnPolicy(syncRouting = false)

    private fun refreshVpnPolicy(syncRouting: Boolean = true): Long? {
        if (!scope.isActive) return null
        val enteringLockdown = synchronized(policyLock) {
            val previous = sessionPolicy
            val policy = vpnPolicy()
            if (policy == previous) return null
            sessionPolicy = policy
            policy.lockdown && previous?.lockdown == false
        }
        // Recovery can reuse the tun after Stopping, so update the gate even when routing must wait.
        if (!engine.status.value.active) return null
        // A policy swap alone leaves existing AppDirect connections open.
        if (enteringLockdown) return engine.controller.rebuild()
        if (syncRouting) engine.controller.syncAppRouting()
        return null
    }

    private fun stopRequestedSession(intent: Intent) {
        val request = engine.controller.currentRequest
        if (request != 0L && intent.identifier == stopKey(request)) {
            engine.controller.stop(VpnStopCause.Notification, request)
        } else {
            VpnLog.warn(STALE_NOTIFICATION_STOP)
            if (!session.open && !foreground && engine.status.value.ended) notifications.cancel()
        }
    }

    /** A session of this service's began: an earlier drop is old news, and a process death from here on is a drop. */
    private fun opened(startId: Int) {
        openingId = startId
        notifications.cancelDrop()
        notifications.markSession(open = true)
        if (holding) return
        val intent = Intent(SERVICE_INTERFACE).setClassName(packageName, DoonaVpnService::class.java.name)
        holding = bindService(intent, holder, 0)
    }

    private fun letGo() {
        if (holding) unbindService(holder)
        holding = false
    }

    /** Must run before onStartCommand returns, even for a repeated start: it came from startForegroundService. */
    private fun goForeground(request: Long): VpnStartBlock? {
        if (!session.open) synchronized(policyLock) { sessionPolicy = vpnPolicy() }
        val config = liveConfig
        val notification = notifications.ongoing(engine.status.value.takeIf { it.active } ?: Status.Starting, request, config)
        notifications.resume(notification.channelId)
        val block = postForeground(notification)
        if (block == null && foreground) notifications.logPromotionState(request, config, notification)
        return block
    }

    private fun postForeground(notification: android.app.Notification): VpnStartBlock? {
        foreground = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(VpnNotifications.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            } else {
                startForeground(VpnNotifications.ID, notification)
            }
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            foreground = false
            return VpnStartBlock.ForegroundStartNotAllowed
        } catch (e: IllegalStateException) {
            // Without VPN consent the systemExempted type is refused; establish then fails the start.
            VpnLog.warn("startForeground threw ${e.javaClass.simpleName}")
            false
        } catch (e: SecurityException) {
            VpnLog.warn("startForeground threw ${e.javaClass.simpleName}")
            false
        }
        return null
    }

    private fun detachOngoingNotification() {
        val wasForeground = foreground
        foreground = false
        if (wasForeground) stopForeground(STOP_FOREGROUND_REMOVE)
        // Also posted when startForeground was refused, in which case stopForeground leaves it.
        notifications.cancel()
    }

    override fun cancelRestart() {
        openingId = 0
        detachOngoingNotification()
        notifications.markSession(open = false)
        stopPendingStart()
    }

    private fun stopPendingStart() {
        if (pendingId != 0) stopSelfResult(pendingId)
        pendingId = 0
    }

    private suspend fun held(failed: Session?) {
        if (failed != null && notifications.showConfigRepair(failed, engine::restoreOffer) { engine.controller.session.value == failed }) return
        notifications.cancelDrop()
    }

    private fun end(ended: Session) {
        letGo()
        // The policy itself stays: it tells why the VPN stopped.
        engine.sessionLockdown.value = false
        detachOngoingNotification()
        notifications.markSession(open = false)
        val owner = openingId
        scope.launch {
            try {
                notifications.showDrop(ended, AppSettings.get(this@DoonaVpnService), engine::restoreOffer) {
                    engine.controller.session.value == ended
                }
            } finally {
                if (openingId == owner) {
                    openingId = 0
                    stopPendingStart()
                }
            }
        }
    }

    override fun onRevoke() {
        engine.controller.revoke(this, policyStopCause(VpnStopCause.SystemRevoked)) {
            // Android revokes before the other app establishes its VPN. Fence retries now and classify the stop later.
            do delay(TAKEOVER_POLL_MS) while (!connectivity.otherVpnUp())
            true
        }
    }

    private data class VpnPolicy(val alwaysOn: Boolean, val lockdown: Boolean)

    private fun vpnPolicy() = VpnPolicy(isAlwaysOn, isLockdownEnabled)

    private fun policyStopCause(otherwise: VpnStopCause): VpnStopCause =
        if (sessionPolicy?.let { it != vpnPolicy() } == true) VpnStopCause.VpnPolicyChanged else otherwise

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(lockdownObserver)
        unregisterReceiver(packages)
        scope.cancel()
        detachOngoingNotification()
        if (session.open) notifications.cancelDrop()
        letGo()
        // Only the session this instance took: a start requested after this instance stopped itself is not its own.
        if (engine.controller.release(this, policyStopCause(VpnStopCause.ServiceDestroyed))) notifications.markSession(open = false)
        engine.sessionLockdown.value = false
        super.onDestroy()
    }

    override val selfPackage: String get() = packageName

    override val mtu: Int get() = tunMtu()

    override fun packageUid(name: String): Int? = try {
        @Suppress("DEPRECATION") // The flags overload needs API 33.
        packageManager.getPackageUid(name, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    override fun bootstrapDns(): BootstrapDns = connectivity.activeBootstrapDns()

    override val hostResolver = HostResolver { host -> engine.underlyingNetwork.resolveHost(host) }

    override val protector = SocketProtector { fd, purpose ->
        if (purpose == SocketProtector.PURPOSE_APP_DIRECT) {
            if (sessionPolicy?.lockdown == true) return@SocketProtector false
            val net = engine.underlyingNetwork.current() ?: return@SocketProtector false
            bindAndProtect(fd, net)
        } else {
            protect(fd)
        }
    }

    /** AOSP FwmarkServer ordering: bindSocket (SELECT_NETWORK) first, protect(fd) (PROTECT_FROM_VPN) second. */
    internal fun bindAndProtect(fd: Int, net: Network): Boolean {
        val bound = try {
            // fromFd() dups fd; bindSocket applies to shared struct sock; close() releases only the dup.
            ParcelFileDescriptor.fromFd(fd).use { pfd -> net.bindSocket(pfd.fileDescriptor) }
            true
        } catch (_: Exception) {
            false
        }
        return bound && protect(fd)
    }

    // Android answers only the app that owns the running VPN, so a lookup outside one finds no owner.
    override val owners = ConnectionOwners { protocol, localIp, localPort, remoteIp, remotePort ->
        if (!engine.needsOwnerLookup()) return@ConnectionOwners Process.INVALID_UID
        try {
            connectionOwnerUid(protocol, localIp, localPort, remoteIp, remotePort, connectivity::getConnectionOwnerUid)
        } catch (_: SecurityException) {
            Process.INVALID_UID
        }
    }

    override fun establish(ipv6Off: Boolean, mtu: Int, nat64: Ipv6Prefix?): Tun? {
        if (!foreground) return null
        val tun = tunBuilder(ipv6Off, mtu, nat64).establish() ?: return null
        // AOSP answers the policy getters only for the established owner. Read them before honk can open sockets.
        try {
            synchronized(policyLock) { sessionPolicy = vpnPolicy() }
        } catch (e: RuntimeException) {
            tun.close()
            throw e
        }
        return ParcelTun(tun)
    }

    /** The tun's configuration, apart from [establish] so that a test can read what the builder receives. */
    internal fun tunBuilder(ipv6Off: Boolean, mtu: Int, nat64: Ipv6Prefix? = null): Builder {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(mtu)
            .addAddress(ipv4(TunRoutes.ADDRESS), TunRoutes.PREFIX)
            .addDnsServer(ipv4(TunRoutes.DNS))
            // Since API 29 a VPN counts as metered unless told otherwise; this makes it follow the underlying network.
            .setMetered(false)
        // LAN, link-local, loopback and multicast stay outside the tunnel (Android 17 local-network permission).
        TunRoutes.IPV4.forEach { builder.addRoute(it.inetAddress, it.length) }
        // With no IPv6 address or route Android blocks IPv6 for the apps in the tunnel, so none goes around it.
        if (!ipv6Off) {
            builder.addAddress(ipv6(TunRoutes.ADDRESS6), TunRoutes.PREFIX6)
            (TunRoutes.IPV6 + listOfNotNull(nat64)).forEach { builder.addRoute(it.inetAddress, it.length) }
        }
        // Keep doona's own sockets permanently excluded; all user per-app rules hot-swap inside honk.
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            VpnLog.warn("tun: self package vanished")
        }
        return builder
    }

    private class ParcelTun(private val pfd: ParcelFileDescriptor) : Tun {
        override val fd: Int get() = pfd.fd

        override fun close() = pfd.close()
    }

    companion object {
        private const val ACTION_START = "dev.doona.android.vpn.START"
        private const val ACTION_STOP = "dev.doona.android.vpn.STOP"
        private const val ACTION_RESTORE = "dev.doona.android.vpn.RESTORE"
        private const val ACTION_REFRESH = "dev.doona.android.vpn.REFRESH"
        private const val EXTRA_GENERATION = "generation"
        private const val EXTRA_HEAD = "head"
        private const val EXTRA_TARGET = "target"
        private const val EXTRA_REQUEST = "request"

        private const val TAKEOVER_POLL_MS = 100L

        /**
         * Takes the start [TunnelController.requestStart] returned [generation] for; false when the system finds no service
         * to start. The caller holds VPN consent.
         */
        fun start(context: Context, generation: Long): Boolean {
            val intent = Intent(context, DoonaVpnService::class.java).setAction(ACTION_START).putExtra(EXTRA_GENERATION, generation)
            return context.startForegroundService(intent) != null
        }

        /** Starts the service as START_STICKY does after a process death, with no action. The caller holds VPN consent. */
        fun restart(context: Context) {
            context.startForegroundService(Intent(context, DoonaVpnService::class.java))
        }

        /** Asks a running service to post its notification again if it is not showing, as once notifications are allowed. */
        fun refreshNotification(context: Context) {
            try {
                context.startService(Intent(context, DoonaVpnService::class.java).setAction(ACTION_REFRESH))
            } catch (e: IllegalStateException) {
                VpnLog.warn("refresh: service not started (${e.javaClass.simpleName})")
            }
        }

        private fun stopKey(request: Long) = "$processId:$request"

        internal fun stopIntent(context: Context, request: Long): Intent = Intent(context, DoonaVpnService::class.java)
            .setAction(ACTION_STOP).setIdentifier(stopKey(request))

        /**
         * Stops what a process killed in a session left of this service. Android can keep it in the foreground with no
         * process and no start to run (after a SIGKILL that system_server's unbind outran, until a force stop or the next
         * session; [holder] prevents it while a session is open), and an
         * app may not cancel a foreground service's notification, so its 已連線 stays. A start waiting to run, such as a
         * system start Android redelivers, is left alone. Call it once this process has attached, as a post from
         * Application.onCreate runs: a start that waited for this process is then listed as this process's.
         */
        fun stopLeftover(context: Context) {
            val name = DoonaVpnService::class.java.name

            // Deprecated because it no longer lists other apps' services; this app's own are all it needs here. It leaves
            // out a service with no process that waits for no restart, which is what the leftover is, so only a start
            // waiting to run shows up here.
            @Suppress("DEPRECATION")
            val services = context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            if (services.none { it.service.className == name && it.started }) {
                context.stopService(Intent(context, DoonaVpnService::class.java))
            }
        }

        private val processId = java.util.UUID.randomUUID().toString()

        private fun restoreKey(offer: RestoreOffer, request: Long) = "${offer.head}:${offer.target}:$request"

        /** Reject offers from a previous process, where request numbers belonged to different sessions. */
        internal fun restoreRequest(intent: Intent): Pair<RestoreOffer, Long>? {
            val offer = RestoreOffer(intent.getLongExtra(EXTRA_HEAD, 0), intent.getLongExtra(EXTRA_TARGET, 0))
            val request = intent.getLongExtra(EXTRA_REQUEST, VpnNotifications.NO_REQUEST)
            return if (intent.identifier == "$processId:${restoreKey(offer, request)}") offer to request else null
        }

        /** 還原上一版 as [offer] made it, for the user's start [request] honk refused, or [VpnNotifications.NO_REQUEST]. */
        internal fun restoreIntent(context: Context, offer: RestoreOffer, request: Long): Intent = Intent(context, DoonaVpnService::class.java)
            .setAction(ACTION_RESTORE).setIdentifier("$processId:${restoreKey(offer, request)}")
            .putExtra(EXTRA_HEAD, offer.head)
            .putExtra(EXTRA_TARGET, offer.target)
            .putExtra(EXTRA_REQUEST, request)
    }
}
