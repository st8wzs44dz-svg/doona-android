package dev.doona.android.vpn

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.settings.LiveChipMode
import dev.doona.android.data.settings.LiveNotificationConfig
import dev.doona.android.data.settings.LiveNotificationStyle
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.feature.activity.MainOutbound
import dev.doona.android.feature.model.RvRouteMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class VpnLiveNotificationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notifications = VpnNotifications(context)

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    fun api36CreatesSilentDefaultLiveChannel() {
        notifications.createChannel()
        val liveChannel = manager.getNotificationChannel(VpnNotifications.CHANNEL_LIVE)
        assertNotNull(liveChannel)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, liveChannel.importance)
        assertNull(liveChannel.sound)
        assertFalse(liveChannel.shouldVibrate())
        assertFalse(liveChannel.canShowBadge())

        val legacy = manager.getNotificationChannel(VpnNotifications.CHANNEL)
        assertEquals(NotificationManager.IMPORTANCE_LOW, legacy.importance)
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN")
    fun api35DoesNotCreateLiveChannelAndFallsBack() {
        notifications.createChannel()
        assertFalse(notifications.isLiveSupported())
        assertFalse(notifications.canPostLive())
        assertNull(manager.getNotificationChannel(VpnNotifications.CHANNEL_LIVE))
        val config = LiveNotificationConfig(enabled = true)
        assertEquals(VpnNotifications.CHANNEL, notifications.activeChannel(config))
        val note = notifications.ongoing(Status.Running(sinceEpochMs = 1_000L), request = 1, config = config)
        assertEquals(VpnNotifications.CHANNEL, note.channelId)
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    fun shortChipFormattingStaysCompact() {
        val running = Status.Running(sinceEpochMs = 10_000L)
        assertEquals("↓0K", VpnNotifications.compactSpeed(Traffic(0, 0)))
        assertEquals("↓512K", VpnNotifications.compactSpeed(Traffic(100, 512_000)))
        assertEquals("↑2.3M", VpnNotifications.compactSpeed(Traffic(2_340_000, 500_000)))
        assertEquals("↓12M", VpnNotifications.compactSpeed(Traffic(100, 12_300_000)))
        assertEquals("↓1.5G", VpnNotifications.compactSpeed(Traffic(0, 1_500_000_000)))

        val samples = listOf(
            notifications.shortChip(Status.Starting, null, null, LiveChipMode.Speed),
            notifications.shortChip(Status.Stopping, null, null, LiveChipMode.Speed),
            notifications.shortChip(Status.Failed(FailureReason.StartFailed, trafficHeld = true), null, null, LiveChipMode.Speed),
            notifications.shortChip(Status.Failed(FailureReason.StartFailed, trafficHeld = false), null, null, LiveChipMode.Speed),
            notifications.shortChip(running, Traffic(100, 1_234_567), null, LiveChipMode.Speed),
            notifications.shortChip(running, null, MainOutbound(RvRouteMode.Rule, "🇭🇰香港•移联01-超长节点名"), LiveChipMode.Node),
            notifications.shortChip(running, null, MainOutbound(RvRouteMode.Rule, "HK-01"), LiveChipMode.Mode),
        )
        samples.forEach { chip ->
            assertTrue("chip '$chip' must be non-empty", chip.isNotEmpty())
            assertTrue("chip '$chip' exceeds 7 code points", chip.codePointCount(0, chip.length) <= 7)
        }
        assertEquals("香港•移联0", VpnNotifications.compactNode(MainOutbound(RvRouteMode.Rule, "🇭🇰香港•移联01-超长节点名")))
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    fun api36PromotedOngoingBuildsWithoutCrashAndFallsBackWhenDisabled() {
        val liveNotifications = VpnNotifications(context) { true }
        liveNotifications.createChannel()
        assertTrue(liveNotifications.isLiveSupported())
        assertTrue(liveNotifications.canPostLive())

        val running = Status.Running(sinceEpochMs = 42_000L)
        val traffic = Traffic(upRate = 12_000, downRate = 1_234_567)
        val outbound = MainOutbound(RvRouteMode.Rule, "SG-01")

        for (style in LiveNotificationStyle.entries) {
            val config = LiveNotificationConfig(enabled = true, chipMode = LiveChipMode.Speed, style = style)
            val text = checkNotNull(liveNotifications.text(running, traffic, outbound, config.chipMode))
            val note = liveNotifications.ongoing(text, request = 7, config = config, whenMs = 42_000L)
            assertEquals(VpnNotifications.CHANNEL_LIVE, note.channelId)
            assertTrue(note.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertTrue(note.extras.getBoolean(VpnNotifications.EXTRA_REQUEST_PROMOTED_ONGOING))
            assertEquals("↓1.2M", note.shortCriticalText)
            assertEquals(42_000L, note.`when`)
        }

        val disabled = LiveNotificationConfig(enabled = false)
        val fallbackNote = liveNotifications.ongoing(running, request = 7, config = disabled)
        assertEquals(VpnNotifications.CHANNEL, fallbackNote.channelId)
        assertFalse(fallbackNote.extras.getBoolean(VpnNotifications.EXTRA_REQUEST_PROMOTED_ONGOING))
    }

    @Test
    @Config(sdk = [37], qualifiers = "zh-rCN")
    fun api37PromotedOngoingIsPromotableForStandardAndProgressStyles() {
        val liveNotifications = VpnNotifications(context) { true }
        liveNotifications.createChannel()
        assertTrue(liveNotifications.isLiveSupported())

        val running = Status.Running(sinceEpochMs = 42_000L)
        val traffic = Traffic(upRate = 12_000, downRate = 1_234_567)
        val outbound = MainOutbound(RvRouteMode.Rule, "SG-01")

        for (style in LiveNotificationStyle.entries) {
            val config = LiveNotificationConfig(enabled = true, chipMode = LiveChipMode.Speed, style = style)
            val text = checkNotNull(liveNotifications.text(running, traffic, outbound, config.chipMode))
            val note = liveNotifications.ongoing(text, request = 7, config = config, whenMs = 42_000L)
            assertEquals(VpnNotifications.CHANNEL_LIVE, note.channelId)
            assertTrue(note.extras.getBoolean(VpnNotifications.EXTRA_REQUEST_PROMOTED_ONGOING))
            assertEquals("↓1.2M", note.shortCriticalText)
            assertTrue("style $style must be promotable on API 37", note.hasPromotableCharacteristics())
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    fun api36PermissionDeniedFallsBackToLegacyChannel() {
        val deniedNotifications = VpnNotifications(context) { false }
        deniedNotifications.createChannel()
        assertTrue(deniedNotifications.isLiveSupported())
        assertFalse(deniedNotifications.canPostLive())
        val config = LiveNotificationConfig(enabled = true)
        assertEquals(VpnNotifications.CHANNEL, deniedNotifications.activeChannel(config))
        val note = deniedNotifications.ongoing(Status.Running(sinceEpochMs = 42_000L), request = 8, config = config)
        assertEquals(VpnNotifications.CHANNEL, note.channelId)
        assertFalse(note.extras.getBoolean(VpnNotifications.EXTRA_REQUEST_PROMOTED_ONGOING))
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    fun chronometerTimestampStaysStableAcrossRateUpdates() {
        val liveNotifications = VpnNotifications(context) { true }
        liveNotifications.createChannel()
        val running = Status.Running(sinceEpochMs = 123_456L)
        val config = LiveNotificationConfig(enabled = true)
        val first = liveNotifications.ongoing(running, request = 9, config = config)
        val second = liveNotifications.ongoing(running, request = 9, config = config)
        assertEquals(first.`when`, second.`when`)
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    fun ongoingWithZeroRequestOmitsDisconnectAction() {
        val liveNotifications = VpnNotifications(context) { true }
        liveNotifications.createChannel()
        val config = LiveNotificationConfig(enabled = true)
        val withoutRequest = liveNotifications.ongoing(Status.Stopping, request = 0L, config = config)
        assertTrue(withoutRequest.actions.isNullOrEmpty())

        val withRequest = liveNotifications.ongoing(Status.Stopping, request = 1L, config = config)
        assertEquals(1, withRequest.actions?.size)
    }

    @Test
    @Config(sdk = [36], qualifiers = "zh-rCN")
    @OptIn(ExperimentalCoroutinesApi::class)
    fun keepCurrentSkipsTerminatingStoppingUpdateWithZeroRequest() = runTest {
        val liveNotifications = VpnNotifications(context) { true }
        liveNotifications.createChannel()
        val session = MutableStateFlow(Session(1, Status.Running(sinceEpochMs = 10_000L), request = 1L))
        val config = LiveNotificationConfig(enabled = true)
        backgroundScope.launch { liveNotifications.keepCurrent(session, flowOf(null), flowOf(null), flowOf(config)) }
        testScheduler.runCurrent()

        val initial = manager.activeNotifications.single { it.id == VpnNotifications.ID }.notification
        assertEquals(VpnNotifications.CHANNEL_LIVE, initial.channelId)
        assertEquals(1, initial.actions?.size)

        liveNotifications.cancel()
        session.value = Session(2, Status.Stopping, request = 0L)
        testScheduler.runCurrent()
        assertTrue(manager.activeNotifications.none { it.id == VpnNotifications.ID })

        // Even if resumed without a real active request, a request=0 Stopping emission must not post "断开中".
        liveNotifications.resume()
        session.value = Session(3, Status.Stopping, request = 0L)
        testScheduler.runCurrent()
        assertTrue(manager.activeNotifications.none { it.id == VpnNotifications.ID })
    }
}
