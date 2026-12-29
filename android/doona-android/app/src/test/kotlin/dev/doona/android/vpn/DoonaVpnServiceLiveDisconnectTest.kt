package dev.doona.android.vpn

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.engine.Status
import dev.doona.android.testing.runBlockingWithMainLooper
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVpnService
import java.util.concurrent.CountDownLatch

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "zh-rCN", application = TestVpnApplication::class, shadows = [TestVpnPolicy::class, TestVpnBuilder::class])
class DoonaVpnServiceLiveDisconnectTest {
    @Before
    fun setUp() {
        ShadowVpnService.setPrepareResult(null)
    }

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestVpnApplication>()
        runBlocking { app.scope.coroutineContext.job.cancelAndJoin() }
    }

    @Test
    fun notificationDisconnectCancelsLiveNotificationEvenIfServiceDestroyedWhileStopping() {
        val app = ApplicationProvider.getApplicationContext<TestVpnApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setLiveNotificationEnabled(true) }
        val manager = app.getSystemService(NotificationManager::class.java)
        val engine = app.container.engine as ServiceEngine

        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        val service = lifecycle.get()
        val release = CountDownLatch(1)
        try {
            service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE).setPackage(service.packageName), 0, 1)
            engine.awaitSession { it.status is Status.Running }
            shadowOf(Looper.getMainLooper()).idle()

            val active = shadowOf(service).lastForegroundNotification
            val stopIntent = shadowOf(active.actions.single().actionIntent).savedIntent

            app.core.stopGate = release
            service.onStartCommand(stopIntent, 0, 2)
            assertEquals(Status.Stopping, engine.status.value)
            assertEquals(2, shadowOf(service).stopSelfResultId)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "ongoing notification must be removed immediately on disconnect",
                manager.activeNotifications.none { it.id == VpnNotifications.ID },
            )

            // Simulate system_server destroying the service after TUN close while stopCore() is still blocked.
            lifecycle.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(manager.activeNotifications.none { it.id == VpnNotifications.ID })
        } finally {
            release.countDown()
        }

        engine.awaitSession { it.status == Status.Stopped }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manager.activeNotifications.none { it.id == VpnNotifications.ID })
    }

    @Test
    fun staleStopIntentOnFreshServiceDoesNotPostStoppingNotification() {
        val app = ApplicationProvider.getApplicationContext<TestVpnApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setLiveNotificationEnabled(true) }
        val manager = app.getSystemService(NotificationManager::class.java)
        val engine = app.container.engine as ServiceEngine

        val firstLifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        val firstService = firstLifecycle.get()
        val release = CountDownLatch(1)
        var staleStop: Intent
        try {
            firstService.onStartCommand(Intent(VpnService.SERVICE_INTERFACE).setPackage(firstService.packageName), 0, 1)
            val running = engine.awaitSession { it.status is Status.Running }
            staleStop = DoonaVpnService.stopIntent(firstService, running.request)
            app.core.stopGate = release
            engine.disconnect()
            assertEquals(Status.Stopping, engine.status.value)
            firstLifecycle.destroy()
        } finally {
            // Keep stopGate held while the second service processes the stale stop intent.
        }

        val secondLifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        try {
            secondLifecycle.get().onStartCommand(staleStop, 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "fresh service handling stale ACTION_STOP must not post Stopping notification",
                manager.activeNotifications.none { it.id == VpnNotifications.ID },
            )
        } finally {
            secondLifecycle.destroy()
            release.countDown()
        }

        engine.awaitSession { it.status == Status.Stopped }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manager.activeNotifications.none { it.id == VpnNotifications.ID })
    }

    private fun ServiceEngine.awaitSession(ready: (Session) -> Boolean): Session = runBlocking {
        withTimeout(5_000) { controller.session.first(ready) }
    }
}
