package com.shilapi.xcertplay.hud

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Optional radio pause using local ADB shell with symmetric BluetoothAdapter fallback; pairing is never changed. */
object BydBluetoothSuspend {
    private const val TAG = "DiPlay-BT-Suspend"
    private const val PREFS = "diplay_bt_suspend"
    private const val KEY_RESTORE_ENABLED = "restore_initially_enabled"
    private const val STATE_TIMEOUT_MILLIS = 8_000L
    private val shell = BydAdbShell(TAG)
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "diplay-bt-suspend").apply { isDaemon = true }
    }
    private val gate = Any()
    private var lease: BluetoothSuspendLease? = null
    private var pending: ScheduledFuture<*>? = null
    @Volatile private var lastPauseResult: BluetoothRadioResult? = null
    @Volatile private var lastRestoreResult: BluetoothRadioResult? = null

    private fun lease(context: Context): BluetoothSuspendLease = synchronized(gate) {
        lease ?: run {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var created: BluetoothSuspendLease? = null
            val radioSwitch = BluetoothRadioSwitch(
                runShell = { enabled ->
                    // A non-null shell reply is not evidence that the radio changed state.
                    shell.run(app, if (enabled) "svc bluetooth enable" else "svc bluetooth disable")
                },
                adapterAllowed = {
                    BluetoothAdapterPolicy.adapterAllowed(
                        sdkInt = Build.VERSION.SDK_INT,
                        consentRequired = BluetoothAdapterPolicy.wirelessConsentRequired(Resources.getSystem()),
                        bluetoothConnectGranted = hasBluetoothConnectPermission(app),
                    )
                },
                invokeAdapter = { enabled -> invokeAdapter(app, enabled) },
                awaitRadio = { enabled, timeoutMillis, shouldAbort ->
                    awaitRadio(app, enabled, timeoutMillis, shouldAbort)
                },
            )
            BluetoothSuspendLease(
                journal = object : BluetoothRestoreJournal {
                    override fun pending(): Boolean = prefs.getBoolean(KEY_RESTORE_ENABLED, false)
                    override fun write(pending: Boolean): Boolean = prefs.edit()
                        .putBoolean(KEY_RESTORE_ENABLED, pending).commit()
                },
                readEnabled = { radioEnabled(app) },
                requestEnabled = { enabled ->
                    val shouldAbort: () -> Boolean = if (!enabled) {
                        { created?.isSuspendCancelled() == true }
                    } else {
                        { false }
                    }
                    val result = radioSwitch.setEnabled(enabled, shouldAbort)
                    if (enabled) lastRestoreResult = result else lastPauseResult = result
                },
                awaitEnabled = { enabled ->
                    val recorded = if (enabled) lastRestoreResult else lastPauseResult
                    recorded?.changed == true || radioEnabled(app) == enabled
                },
            ).also {
                created = it
                lease = it
            }
        }
    }

    /**
     * [stillActive] is checked under the same lock as [resume]: an owner that closes, or a session
     * that ends, before the pause begins never leaves a lease that nothing will release.
     */
    fun suspend(
        context: Context,
        owner: Any,
        delayMillis: Long = 10_000L,
        log: (String) -> Unit = {},
        stillActive: () -> Boolean = { true },
    ) {
        synchronized(gate) {
            if (!stillActive()) return
            val state = lease(context)
            val ticket = state.begin(owner) ?: return
            pending?.cancel(false)
            val delay = delayMillis.coerceAtLeast(0)
            log("car Bluetooth pause in ${TimeUnit.MILLISECONDS.toSeconds(delay)} s")
            pending = worker.schedule({
                val radioBefore = state.radioEnabled()
                lastPauseResult = null
                val paused = state.suspend(ticket)
                val outcome = BluetoothPauseOutcome.describe(
                    paused = paused,
                    radioBefore = radioBefore,
                    stillCurrent = paused || state.isCurrent(ticket),
                    adbAccess = shell.lastAccess?.name,
                    result = lastPauseResult,
                )
                if (paused) Log.i(TAG, outcome) else Log.w(TAG, "$outcome; recovery retained if needed")
                log(outcome)
            }, delay, TimeUnit.MILLISECONDS)
        }
    }

    /** Retire only this controller's work; a late old-controller close cannot release a new one. */
    fun resume(context: Context, owner: Any, log: (String) -> Unit = {}) {
        synchronized(gate) {
            val state = lease(context)
            val ticket = state.end(owner) ?: state.recoveryOnAppOpen() ?: return
            pending?.cancel(false)
            pending = null
            worker.execute { restore(state, ticket, log) }
        }
    }

    fun onAppOpened(context: Context) {
        synchronized(gate) {
            val state = lease(context)
            val ticket = state.recoveryOnAppOpen() ?: return
            pending?.cancel(false)
            pending = null
            worker.execute { restore(state, ticket) }
        }
    }

    /** Bounded recovery before wireless bootstrap; never enables a radio that was already OFF. */
    fun resumeAndWait(context: Context, adapter: BluetoothAdapter?, timeoutMillis: Long = STATE_TIMEOUT_MILLIS): Boolean {
        val task = synchronized(gate) {
            val state = lease(context)
            val ticket = state.beforeHandshake()
            pending?.cancel(false)
            pending = null
            worker.submit<Boolean> {
                lastRestoreResult = null
                state.restore(ticket)
            }
        }
        return runCatching {
            task.get(timeoutMillis.coerceAtLeast(1), TimeUnit.MILLISECONDS) && adapter?.isEnabled == true
        }.getOrDefault(false)
    }

    fun isSuspendedByUs(context: Context): Boolean {
        val app = context.applicationContext
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESTORE_ENABLED, false) && radioEnabled(app) == false
    }

    private fun restore(state: BluetoothSuspendLease, ticket: Long, log: (String) -> Unit = {}) {
        val wasPaused = state.isSuspended()
        lastRestoreResult = null
        val restored = state.restore(ticket)
        if (!restored) {
            val line = BluetoothPauseOutcome.describeRestore(false, lastRestoreResult, shell.lastAccess?.name)
            Log.w(TAG, "Bluetooth recovery incomplete or superseded: $line")
            if (wasPaused) log(line)
        } else if (wasPaused) {
            val line = BluetoothPauseOutcome.describeRestore(true, lastRestoreResult, shell.lastAccess?.name)
            Log.i(TAG, line)
            log(line)
        }
    }

    private fun hasBluetoothConnectPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) true
        else context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothAdapter(context: Context): BluetoothAdapter? = runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
    }.getOrNull()

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun invokeAdapter(context: Context, enabled: Boolean): BluetoothAdapterCall {
        val adapter = bluetoothAdapter(context) ?: return BluetoothAdapterCall.UNAVAILABLE
        return try {
            val accepted = if (enabled) adapter.enable() else adapter.disable()
            if (accepted) BluetoothAdapterCall.ACCEPTED else BluetoothAdapterCall.REJECTED
        } catch (_: SecurityException) {
            BluetoothAdapterCall.REJECTED
        } catch (_: Throwable) {
            BluetoothAdapterCall.UNAVAILABLE
        }
    }

    private fun radioEnabled(context: Context): Boolean? = runCatching {
        val adapter = bluetoothAdapter(context) ?: return@runCatching null
        when (adapter.state) {
            BluetoothAdapter.STATE_ON -> true
            BluetoothAdapter.STATE_OFF -> false
            else -> null
        }
    }.getOrNull()

    private fun awaitRadio(
        context: Context,
        enabled: Boolean,
        timeoutMillis: Long = STATE_TIMEOUT_MILLIS,
        shouldAbort: () -> Boolean = { false },
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis.coerceAtLeast(0)
        while (SystemClock.elapsedRealtime() < deadline) {
            if (radioEnabled(context) == enabled) return true
            if (shouldAbort()) return false
            SystemClock.sleep(100)
        }
        return radioEnabled(context) == enabled
    }
}
