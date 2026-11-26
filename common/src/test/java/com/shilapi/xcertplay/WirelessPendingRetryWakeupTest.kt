package com.shilapi.xcertplay

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import com.shilapi.xcertplay.network.WifiP2pGroupManager
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.transport.BluetoothRadioCheck
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.util.concurrent.PausedExecutorService
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class WirelessPendingRetryWakeupTest {
    private lateinit var activity: CarPlayHostActivity
    private lateinit var teardown: PausedExecutorService
    private lateinit var log: File
    private val rfcommFailure = CarPlayStatus.Failed("read failed, socket might closed or timeout, read ret: -1")
    private val selected = "12:34:56:78:9A:BC"

    @Before fun setUp() {
        CarPlayBackgroundSession.clear()
        activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        activity.getSharedPreferences("diplay", Context.MODE_PRIVATE).edit().remove("phone_address").commit()
        ReflectionHelpers.setField(CarPlayBackgroundSession, "owner", activity)
        ReflectionHelpers.setField(activity, "wirelessEnabled", true)
        ReflectionHelpers.setField(activity, "startupRetryButton", Button(activity).apply { visibility = View.GONE })
        ReflectionHelpers.getField<ExecutorService>(activity, "teardownExecutor").shutdownNow()
        teardown = PausedExecutorService()
        ReflectionHelpers.setField(activity, "teardownExecutor", teardown)
        val sizeClass = Class.forName("com.shilapi.xcertplay.CarPlayHostActivity\$DisplaySize")
        val size = sizeClass.getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(1920, 990)
        ReflectionHelpers.setField(activity, "activeDisplaySize", size)
        ReflectionHelpers.setField(activity, "controller", mock(CarPlayController::class.java))
        log = File.createTempFile("pending-retry", ".log", activity.filesDir)
        ReflectionHelpers.setField(activity, "sessionLog", SessionLogFile(log))
    }

    @After fun tearDown() {
        ReflectionHelpers.getField<Handler>(activity, "mainHandler").removeCallbacksAndMessages(null)
        teardown.shutdownNow()
        ReflectionHelpers.getField<ExecutorService>(activity, "airPlayCommandExecutor").shutdownNow()
        CarPlayBackgroundSession.clear()
    }

    private fun report(status: CarPlayStatus = rfcommFailure) {
        val generation = ReflectionHelpers.getField<Int>(activity, "restartGeneration")
        ReflectionHelpers.callInstanceMethod<(CarPlayStatus) -> Unit>(
            activity,
            "createStatusReporter",
            from(Int::class.javaPrimitiveType, generation),
        )(status)
    }

    private fun generation(): Int = ReflectionHelpers.getField(activity, "restartGeneration")
    private fun attempts(): Int = ReflectionHelpers.getField(activity, "reconnectAttempts")
    private fun pendingReconnect(): Runnable? = ReflectionHelpers.getField(activity, "pendingReconnect")
    private fun slowRetry(): Runnable? = ReflectionHelpers.getField(activity, "slowRetry")
    private fun pendingDelay(): Long = ReflectionHelpers.getField(activity, "pendingReconnectDelayMillis")
    private fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)
    private fun awaitLog() = assertTrue(
        "session log writer did not drain",
        ReflectionHelpers.getField<SessionLogFile>(activity, "sessionLog").awaitIdle(2_000),
    )

    private fun acl(address: String) {
        @Suppress("DEPRECATION")
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address)
        ReflectionHelpers.getField<BroadcastReceiver>(activity, "bluetoothConnectedReceiver").onReceive(
            activity,
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
    }

    private fun enterLongOrdinaryBackoff() {
        // 2s -> 4s -> 8s -> 16s; leave a 30s ordinary backoff pending with slowRetry == null.
        for (delay in listOf(2L, 4L, 8L, 16L)) {
            report()
            assertNull(slowRetry())
            assertNotNull(pendingReconnect())
            idle(delay)
            teardown.runAll()
            shadowOf(Looper.getMainLooper()).idle()
        }
        report()
        assertNull(slowRetry())
        assertNotNull(pendingReconnect())
        assertEquals(30_000L, pendingDelay())
    }

    @Test fun targetBluetoothAclWakesOrdinaryBackoffResetsAttemptsAndOmitsAddress() {
        assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
        val previous = ReflectionHelpers.getStaticField<SessionLogFile?>(StartupTimeline::class.java, "target")
        val timeline = File.createTempFile("early-wakeup-timeline", ".log", activity.filesDir)
        ReflectionHelpers.setStaticField(StartupTimeline::class.java, "target", SessionLogFile(timeline))
        try {
            enterLongOrdinaryBackoff()
            val genBefore = generation()
            DiPlayPreferences.savePhone(activity, selected.lowercase(), "iPhone")

            // Non-target device must not wake the pending ordinary backoff.
            acl("AA:BB:CC:DD:EE:FF")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(genBefore, generation())
            assertNotNull(pendingReconnect())

            // Target iPhone ACL wakes immediately, resets backoff attempts, and logs without MAC/name.
            acl(selected)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(genBefore + 1, generation())
            assertEquals(0, attempts())
            assertNull(pendingReconnect())

            assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
            awaitLog()
            val timelineLines = timeline.readLines().filter { it.contains("HOST_RETRY_EARLY") }
            assertTrue(timelineLines.any { it.contains("trigger=bluetooth") })
            timelineLines.forEach { assertEquals(it, DiagnosticRedactor.redact(it)) }
            assertFalse(timeline.readText().contains(selected, ignoreCase = true))
            assertTrue(log.readText().contains("wireless reconnect early wakeup trigger=bluetooth"))
            assertFalse(log.readText().contains(selected, ignoreCase = true))

            // Next failure starts fresh from 2000ms instead of repeating 30000ms.
            teardown.runAll()
            shadowOf(Looper.getMainLooper()).idle()
            report()
            assertEquals(2_000L, pendingDelay())
        } finally {
            ReflectionHelpers.setStaticField(StartupTimeline::class.java, "target", previous)
        }
    }

    @Test fun onResumeWakesLongOrdinaryBackoffButKeepsInitialDelayAndRadioOrMenuGuards() {
        // Initial 2s retry (not yet long backoff) is left alone by onResume.
        report()
        assertEquals(2_000L, pendingDelay())
        assertEquals(1, attempts())
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onResume")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, generation())
        assertNotNull(pendingReconnect())

        idle(2)
        teardown.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        // Second failure enters 4s backoff (> RECONNECT_DELAY_MILLIS, attempts == 2).
        report()
        assertEquals(4_000L, pendingDelay())
        assertEquals(2, attempts())
        val genBeforeResume = generation()

        // Menu open blocks early wakeup.
        ReflectionHelpers.setField(activity, "menuOpen", true)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onResume")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(genBeforeResume, generation())
        ReflectionHelpers.setField(activity, "menuOpen", false)

        // Normal foreground resume wakes the long ordinary backoff immediately.
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onResume")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(genBeforeResume + 1, generation())
        assertEquals(0, attempts())
        awaitLog()
        assertTrue(log.readText().contains("wireless reconnect early wakeup trigger=resume"))
    }

    @Test fun radioWaitGuardsAreNotBypassedByAclOrOnResume() {
        // Waiting for Bluetooth radio OFF -> onResume & ACL must not bypass bluetoothOnReceiver.
        ReflectionHelpers.setField(activity, "reconnectAttempts", 3)
        report(CarPlayStatus.Failed(BluetoothRadioCheck.RADIO_OFF_MARK))
        assertTrue(ReflectionHelpers.getField(activity, "reconnectWaitsForBluetooth"))
        val genBt = generation()
        acl(selected)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onResume")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(genBt, generation())
        assertNotNull(pendingReconnect())

        idle(30)
        teardown.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        // Waiting for Wi-Fi radio OFF -> onResume & ACL must not bypass wifiP2pOnReceiver.
        ReflectionHelpers.setField(activity, "reconnectAttempts", 3)
        report(CarPlayStatus.Failed(WifiP2pGroupManager.WIFI_OFF_MARK))
        assertTrue(ReflectionHelpers.getField(activity, "reconnectWaitsForWifi"))
        val genWifi = generation()
        acl(selected)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "onResume")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(genWifi, generation())
        assertNotNull(pendingReconnect())
    }

    @Test
    @Config(sdk = [31, 33])
    fun selectedBluetoothDeviceAclRequiresConnectPermissionOnApi31Plus() {
        enterLongOrdinaryBackoff()
        val genBefore = generation()
        DiPlayPreferences.savePhone(activity, selected, "iPhone")
        shadowOf(activity.application).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        acl(selected)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(genBefore, generation())
        assertNotNull(pendingReconnect())

        shadowOf(activity.application).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        acl(selected)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(genBefore + 1, generation())
        assertEquals(0, attempts())
    }
}
