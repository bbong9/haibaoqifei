package com.shilapi.xcertplay.hud

import android.content.res.Resources

/** A durable promise to restore a radio observed ON before our disable command. */
internal interface BluetoothRestoreJournal {
    fun pending(): Boolean
    fun write(pending: Boolean): Boolean
}

internal enum class BluetoothAdapterCall {
    ACCEPTED,
    REJECTED,
    UNAVAILABLE,
}

internal enum class BluetoothRadioPath {
    SHELL,
    ADAPTER_NO_ADB,
    ADAPTER_AFTER_SHELL_UNCHANGED,
    CANCELLED,
    FAILED_ADAPTER_DISALLOWED,
    FAILED_ADAPTER_UNAVAILABLE,
    FAILED_ADAPTER_REJECTED,
    FAILED_STAYED_UNCHANGED,
}

internal data class BluetoothRadioResult(
    val changed: Boolean,
    val path: BluetoothRadioPath,
    val shellReplied: Boolean,
)

/** Pure policy gates for calling BluetoothAdapter.enable()/disable() without triggering system dialogs. */
internal object BluetoothAdapterPolicy {
    private const val SDK_ANDROID_12 = 31
    private const val SDK_ANDROID_13 = 33
    private val CONSENT_RESOURCES = listOf(
        "config_permissionReviewRequired",
        "config_wirelessConsentRequired",
    )

    fun adapterAllowed(
        sdkInt: Int,
        consentRequired: Boolean,
        bluetoothConnectGranted: Boolean,
    ): Boolean {
        if (sdkInt >= SDK_ANDROID_13) return false
        if (consentRequired) return false
        if (sdkInt >= SDK_ANDROID_12 && !bluetoothConnectGranted) return false
        return true
    }

    fun wirelessConsentRequired(resources: Resources?): Boolean =
        if (resources == null) {
            false
        } else {
            wirelessConsentRequired(
                resolveId = { name -> resources.getIdentifier(name, "bool", "android") },
                readBoolean = { id -> resources.getBoolean(id) },
            )
        }

    fun wirelessConsentRequired(
        resolveId: (String) -> Int,
        readBoolean: (Int) -> Boolean,
    ): Boolean {
        for (name in CONSENT_RESOURCES) {
            val id = resolveId(name)
            if (id == 0) continue
            val required = runCatching { readBoolean(id) }.getOrElse { return true }
            if (required) return true
        }
        return false
    }
}

/**
 * Switches Android Bluetooth via ADB shell first, then symmetrically falls back to
 * BluetoothAdapter when ADB gives no reply OR leaves the radio state unchanged.
 */
internal class BluetoothRadioSwitch(
    private val runShell: (Boolean) -> String?,
    private val adapterAllowed: () -> Boolean,
    private val invokeAdapter: (Boolean) -> BluetoothAdapterCall,
    private val awaitRadio: (Boolean, Long, () -> Boolean) -> Boolean,
    private val shellWaitMillis: Long = DEFAULT_SHELL_WAIT_MILLIS,
    private val adapterWaitMillis: Long = DEFAULT_ADAPTER_WAIT_MILLIS,
) {
    fun setEnabled(target: Boolean, shouldAbort: () -> Boolean = { false }): BluetoothRadioResult {
        if (shouldAbort()) {
            return BluetoothRadioResult(changed = false, path = BluetoothRadioPath.CANCELLED, shellReplied = false)
        }
        val reply = runCatching { runShell(target) }.getOrNull()
        val shellReplied = reply != null
        if (shellReplied) {
            if (runCatching { awaitRadio(target, shellWaitMillis, shouldAbort) }.getOrDefault(false)) {
                return BluetoothRadioResult(changed = true, path = BluetoothRadioPath.SHELL, shellReplied = true)
            }
            if (shouldAbort()) {
                return BluetoothRadioResult(changed = false, path = BluetoothRadioPath.CANCELLED, shellReplied = true)
            }
        }
        if (shouldAbort()) {
            return BluetoothRadioResult(changed = false, path = BluetoothRadioPath.CANCELLED, shellReplied = shellReplied)
        }
        if (!runCatching { adapterAllowed() }.getOrDefault(false)) {
            return BluetoothRadioResult(
                changed = false,
                path = BluetoothRadioPath.FAILED_ADAPTER_DISALLOWED,
                shellReplied = shellReplied,
            )
        }
        val call = runCatching { invokeAdapter(target) }.getOrDefault(BluetoothAdapterCall.UNAVAILABLE)
        return when (call) {
            BluetoothAdapterCall.UNAVAILABLE -> BluetoothRadioResult(
                changed = false,
                path = BluetoothRadioPath.FAILED_ADAPTER_UNAVAILABLE,
                shellReplied = shellReplied,
            )
            BluetoothAdapterCall.REJECTED -> BluetoothRadioResult(
                changed = false,
                path = BluetoothRadioPath.FAILED_ADAPTER_REJECTED,
                shellReplied = shellReplied,
            )
            BluetoothAdapterCall.ACCEPTED -> {
                if (runCatching { awaitRadio(target, adapterWaitMillis, shouldAbort) }.getOrDefault(false)) {
                    val path = if (shellReplied) {
                        BluetoothRadioPath.ADAPTER_AFTER_SHELL_UNCHANGED
                    } else {
                        BluetoothRadioPath.ADAPTER_NO_ADB
                    }
                    BluetoothRadioResult(changed = true, path = path, shellReplied = shellReplied)
                } else if (shouldAbort()) {
                    BluetoothRadioResult(changed = false, path = BluetoothRadioPath.CANCELLED, shellReplied = shellReplied)
                } else {
                    BluetoothRadioResult(
                        changed = false,
                        path = BluetoothRadioPath.FAILED_STAYED_UNCHANGED,
                        shellReplied = shellReplied,
                    )
                }
            }
        }
    }

    companion object {
        const val DEFAULT_SHELL_WAIT_MILLIS = 3_000L
        const val DEFAULT_ADAPTER_WAIT_MILLIS = 4_500L
    }
}

/** Cancellation stays fast even when an already-issued radio command is blocked. */
internal class BluetoothSuspendLease(
    private val journal: BluetoothRestoreJournal,
    private val readEnabled: () -> Boolean?,
    private val requestEnabled: (Boolean) -> Unit,
    private val awaitEnabled: (Boolean) -> Boolean,
) {
    private val stateLock = Any()
    private val commandLock = Any()
    private var owner: Any? = null
    private var generation = 0L
    @Volatile private var activeTicket: Long? = null

    fun begin(requester: Any): Long? = synchronized(stateLock) {
        if (owner === requester) return null
        owner = requester
        ++generation
    }

    fun end(requester: Any): Long? = synchronized(stateLock) {
        if (owner !== requester) return null
        owner = null
        ++generation
    }

    /** Opening settings during a live session must not release that session's lease. */
    fun recoveryOnAppOpen(): Long? = synchronized(stateLock) {
        if (owner != null) return null
        // Non-owning cleanup has the same recovery goal as an already queued handshake.
        // Reuse its ticket so a late old-controller close cannot make that handshake fail.
        generation
    }

    /** A new wireless handshake also retires an older pending disable. */
    fun beforeHandshake(): Long = synchronized(stateLock) {
        owner = null
        ++generation
    }

    fun isSuspended(): Boolean = pending() == true && enabled() == false

    /** For the report: the radio state the pause starts from, and whether [ticket] still owns it. */
    fun radioEnabled(): Boolean? = enabled()
    fun isCurrent(ticket: Long): Boolean = current(ticket)
    fun isSuspendCancelled(): Boolean = activeTicket?.let { !current(it) } ?: false

    fun suspend(ticket: Long): Boolean = synchronized(commandLock) {
        if (!current(ticket)) return false
        // Reconcile an interrupted older lease before observing this session's original state.
        if (!restoreOwned()) return false
        if (!current(ticket) || enabled() != true) return false
        // commit(), not apply(): process death after the command must leave recovery evidence.
        if (!runCatching { journal.write(true) }.getOrDefault(false)) return false
        if (!current(ticket)) {
            restoreOwned()
            return false
        }
        activeTicket = ticket
        try {
            runCatching { requestEnabled(false) }
            val disabled = runCatching { awaitEnabled(false) }.getOrDefault(false)
            if (!disabled || !current(ticket)) {
                // A cancelled command may already have executed. Compensate while still serialized.
                restoreOwned()
                return false
            }
            return true
        } finally {
            activeTicket = null
        }
    }

    fun restore(ticket: Long): Boolean = synchronized(commandLock) {
        if (!currentRecovery(ticket)) return false
        restoreOwned()
    }

    private fun current(ticket: Long): Boolean = synchronized(stateLock) {
        generation == ticket && owner != null
    }

    private fun currentRecovery(ticket: Long): Boolean = synchronized(stateLock) {
        generation == ticket && owner == null
    }

    private fun pending(): Boolean? = runCatching { journal.pending() }.getOrNull()
    private fun enabled(): Boolean? = runCatching { readEnabled() }.getOrNull()

    private fun restoreOwned(): Boolean {
        val owned = pending() ?: return false
        if (!owned) return true
        when (enabled()) {
            true -> Unit // It never turned off, or somebody already restored the original state.
            false -> {
                runCatching { requestEnabled(true) }
                if (!runCatching { awaitEnabled(true) }.getOrDefault(false)) return false
            }
            null -> return false // Unknown state is not permission to enable a user's radio.
        }
        return runCatching { journal.write(false) }.getOrDefault(false)
    }
}

/** One report line for each pause attempt, so a report shows why calls still ring on the car (#18). */
internal object BluetoothPauseOutcome {
    fun describe(
        paused: Boolean,
        radioBefore: Boolean?,
        stillCurrent: Boolean,
        adbAccess: String?,
        result: BluetoothRadioResult? = null,
    ): String = when {
        paused -> when (result?.path) {
            BluetoothRadioPath.SHELL ->
                "car Bluetooth paused via ADB shell: Android Bluetooth is off until CarPlay ends"
            BluetoothRadioPath.ADAPTER_NO_ADB ->
                "car Bluetooth paused via adapter fallback (no ADB reply): Android Bluetooth is off until CarPlay ends"
            BluetoothRadioPath.ADAPTER_AFTER_SHELL_UNCHANGED ->
                "car Bluetooth paused via adapter fallback (ADB shell left radio on): Android Bluetooth is off until CarPlay ends"
            else -> "car Bluetooth paused: Android Bluetooth is off until CarPlay ends"
        }
        !stillCurrent -> "car Bluetooth pause cancelled: CarPlay ended first"
        radioBefore == false -> "car Bluetooth pause skipped: Android Bluetooth was already off"
        radioBefore == null -> "car Bluetooth pause skipped: Android Bluetooth state unknown"
        result?.path == BluetoothRadioPath.FAILED_ADAPTER_DISALLOWED ->
            "car Bluetooth pause failed: ${adbPrefix(adbAccess, result.shellReplied, stayedState = "on")}adapter fallback disallowed"
        result?.path == BluetoothRadioPath.FAILED_ADAPTER_UNAVAILABLE ->
            "car Bluetooth pause failed: ${adbPrefix(adbAccess, result.shellReplied, stayedState = "on")}adapter unavailable"
        result?.path == BluetoothRadioPath.FAILED_ADAPTER_REJECTED ->
            "car Bluetooth pause failed: ${adbPrefix(adbAccess, result.shellReplied, stayedState = "on")}adapter fallback rejected"
        result?.path == BluetoothRadioPath.FAILED_STAYED_UNCHANGED ->
            "car Bluetooth pause failed: ${adbPrefix(adbAccess, result.shellReplied, stayedState = "on")}Android Bluetooth stayed on after adapter fallback"
        adbAccess != null && adbAccess != "READY" -> "car Bluetooth pause failed: ADB access $adbAccess"
        else -> "car Bluetooth pause failed: Android Bluetooth stayed on"
    }

    fun describeRestore(
        restored: Boolean,
        result: BluetoothRadioResult? = null,
        adbAccess: String? = null,
    ): String = if (restored) {
        when (result?.path) {
            BluetoothRadioPath.SHELL -> "car Bluetooth back on via ADB shell"
            BluetoothRadioPath.ADAPTER_NO_ADB -> "car Bluetooth back on via adapter fallback (no ADB reply)"
            BluetoothRadioPath.ADAPTER_AFTER_SHELL_UNCHANGED ->
                "car Bluetooth back on via adapter fallback (ADB shell left radio off)"
            else -> "car Bluetooth back on"
        }
    } else {
        when (result?.path) {
            BluetoothRadioPath.FAILED_ADAPTER_DISALLOWED ->
                "car Bluetooth recovery incomplete (${adbPrefix(adbAccess, result.shellReplied, stayedState = "off")}adapter fallback disallowed); DiPlay retries when it opens again"
            BluetoothRadioPath.FAILED_ADAPTER_UNAVAILABLE ->
                "car Bluetooth recovery incomplete (${adbPrefix(adbAccess, result.shellReplied, stayedState = "off")}adapter unavailable); DiPlay retries when it opens again"
            BluetoothRadioPath.FAILED_ADAPTER_REJECTED ->
                "car Bluetooth recovery incomplete (${adbPrefix(adbAccess, result.shellReplied, stayedState = "off")}adapter fallback rejected); DiPlay retries when it opens again"
            BluetoothRadioPath.FAILED_STAYED_UNCHANGED ->
                "car Bluetooth recovery incomplete (${adbPrefix(adbAccess, result.shellReplied, stayedState = "off")}Android Bluetooth stayed off after adapter fallback); DiPlay retries when it opens again"
            else -> "car Bluetooth recovery incomplete; DiPlay retries when it opens again"
        }
    }

    private fun adbPrefix(adbAccess: String?, shellReplied: Boolean, stayedState: String): String = when {
        shellReplied -> "ADB shell left radio $stayedState; "
        adbAccess != null && adbAccess != "READY" -> "ADB access $adbAccess; "
        else -> "no ADB reply; "
    }
}
