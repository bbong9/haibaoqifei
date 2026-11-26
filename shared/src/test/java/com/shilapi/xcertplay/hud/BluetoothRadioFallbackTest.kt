package com.shilapi.xcertplay.hud

import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothRadioFallbackTest {
    private class JournalFixture : BluetoothRestoreJournal {
        var recorded = false
        override fun pending(): Boolean = recorded
        override fun write(pending: Boolean): Boolean {
            recorded = pending
            return true
        }
    }

    @Test fun shellSuccessSkipsAdapterForBothPauseAndRestore() {
        var radio: Boolean? = true
        val shellCommands = mutableListOf<Boolean>()
        val adapterCommands = mutableListOf<Boolean>()
        val radioSwitch = BluetoothRadioSwitch(
            runShell = { target ->
                shellCommands += target
                radio = target
                ""
            },
            adapterAllowed = { true },
            invokeAdapter = { target ->
                adapterCommands += target
                BluetoothAdapterCall.ACCEPTED
            },
            awaitRadio = { target, _, _ -> radio == target },
        )
        val journal = JournalFixture()
        var lastPause: BluetoothRadioResult? = null
        var lastRestore: BluetoothRadioResult? = null
        val lease = BluetoothSuspendLease(
            journal = journal,
            readEnabled = { radio },
            requestEnabled = { target ->
                val result = radioSwitch.setEnabled(target)
                if (target) lastRestore = result else lastPause = result
            },
            awaitEnabled = { target ->
                val recorded = if (target) lastRestore else lastPause
                recorded?.changed == true || radio == target
            },
        )
        val owner = Any()

        assertTrue(lease.suspend(lease.begin(owner)!!))
        assertEquals(BluetoothRadioPath.SHELL, lastPause?.path)
        assertEquals(false, radio)
        assertTrue(adapterCommands.isEmpty())
        assertEquals(
            "car Bluetooth paused via ADB shell: Android Bluetooth is off until CarPlay ends",
            BluetoothPauseOutcome.describe(true, true, true, "READY", lastPause),
        )

        assertTrue(lease.restore(lease.end(owner)!!))
        assertEquals(BluetoothRadioPath.SHELL, lastRestore?.path)
        assertEquals(true, radio)
        assertFalse(journal.recorded)
        assertEquals(listOf(false, true), shellCommands)
        assertTrue(adapterCommands.isEmpty())
        assertEquals(
            "car Bluetooth back on via ADB shell",
            BluetoothPauseOutcome.describeRestore(true, lastRestore, "READY"),
        )
    }

    @Test fun missingAdbReplyFallsBackToAdapterForBothPauseAndRestore() {
        var radio: Boolean? = true
        val adapterCommands = mutableListOf<Boolean>()
        val radioSwitch = BluetoothRadioSwitch(
            runShell = { null },
            adapterAllowed = { true },
            invokeAdapter = { target ->
                adapterCommands += target
                radio = target
                BluetoothAdapterCall.ACCEPTED
            },
            awaitRadio = { target, _, _ -> radio == target },
        )
        val journal = JournalFixture()
        var lastPause: BluetoothRadioResult? = null
        var lastRestore: BluetoothRadioResult? = null
        val lease = BluetoothSuspendLease(
            journal = journal,
            readEnabled = { radio },
            requestEnabled = { target ->
                val result = radioSwitch.setEnabled(target)
                if (target) lastRestore = result else lastPause = result
            },
            awaitEnabled = { target ->
                val recorded = if (target) lastRestore else lastPause
                recorded?.changed == true || radio == target
            },
        )
        val owner = Any()

        assertTrue(lease.suspend(lease.begin(owner)!!))
        assertEquals(BluetoothRadioPath.ADAPTER_NO_ADB, lastPause?.path)
        assertEquals(false, radio)
        assertEquals(
            "car Bluetooth paused via adapter fallback (no ADB reply): Android Bluetooth is off until CarPlay ends",
            BluetoothPauseOutcome.describe(true, true, true, "NOT_APPROVED", lastPause),
        )

        assertTrue(lease.restore(lease.end(owner)!!))
        assertEquals(BluetoothRadioPath.ADAPTER_NO_ADB, lastRestore?.path)
        assertEquals(true, radio)
        assertFalse(journal.recorded)
        assertEquals(listOf(false, true), adapterCommands)
        assertEquals(
            "car Bluetooth back on via adapter fallback (no ADB reply)",
            BluetoothPauseOutcome.describeRestore(true, lastRestore, "NOT_APPROVED"),
        )
    }

    @Test fun adbReplyLeavingRadioUnchangedFallsBackSymmetricallyForPauseAndRestore() {
        var radio: Boolean? = true
        val shellCommands = mutableListOf<Boolean>()
        val adapterCommands = mutableListOf<Boolean>()
        val waitTimeouts = mutableListOf<Pair<Boolean, Long>>()
        val radioSwitch = BluetoothRadioSwitch(
            runShell = { target ->
                shellCommands += target
                // Simulate DiLink 4 firmware: ADB returns a non-null reply without toggling Bluetooth.
                ""
            },
            adapterAllowed = { true },
            invokeAdapter = { target ->
                adapterCommands += target
                radio = target
                BluetoothAdapterCall.ACCEPTED
            },
            awaitRadio = { target, timeout, _ ->
                waitTimeouts += target to timeout
                radio == target
            },
            shellWaitMillis = 3_000L,
            adapterWaitMillis = 4_500L,
        )
        val journal = JournalFixture()
        var lastPause: BluetoothRadioResult? = null
        var lastRestore: BluetoothRadioResult? = null
        val lease = BluetoothSuspendLease(
            journal = journal,
            readEnabled = { radio },
            requestEnabled = { target ->
                val result = radioSwitch.setEnabled(target)
                if (target) lastRestore = result else lastPause = result
            },
            awaitEnabled = { target ->
                val recorded = if (target) lastRestore else lastPause
                recorded?.changed == true || radio == target
            },
        )
        val owner = Any()

        assertTrue(lease.suspend(lease.begin(owner)!!))
        assertEquals(BluetoothRadioPath.ADAPTER_AFTER_SHELL_UNCHANGED, lastPause?.path)
        assertTrue(lastPause?.shellReplied == true)
        assertEquals(false, radio)
        assertTrue(lease.isSuspended())
        assertEquals(
            "car Bluetooth paused via adapter fallback (ADB shell left radio on): Android Bluetooth is off until CarPlay ends",
            BluetoothPauseOutcome.describe(true, true, true, "READY", lastPause),
        )

        assertTrue(lease.restore(lease.end(owner)!!))
        assertEquals(BluetoothRadioPath.ADAPTER_AFTER_SHELL_UNCHANGED, lastRestore?.path)
        assertTrue(lastRestore?.shellReplied == true)
        assertEquals(true, radio)
        assertFalse(journal.recorded)
        assertEquals(listOf(false, true), shellCommands)
        assertEquals(listOf(false, true), adapterCommands)
        assertEquals(
            listOf(false to 3_000L, false to 4_500L, true to 3_000L, true to 4_500L),
            waitTimeouts,
        )
        assertEquals(
            "car Bluetooth back on via adapter fallback (ADB shell left radio off)",
            BluetoothPauseOutcome.describeRestore(true, lastRestore, "READY"),
        )
    }

    @Test fun adapterFailureModesReportDistinctCausesAndPreserveJournalOnFailedRestore() {
        val rejectedSwitch = BluetoothRadioSwitch(
            runShell = { "" },
            adapterAllowed = { true },
            invokeAdapter = { BluetoothAdapterCall.REJECTED },
            awaitRadio = { _, _, _ -> false },
        )
        val rejected = rejectedSwitch.setEnabled(false)
        assertFalse(rejected.changed)
        assertEquals(BluetoothRadioPath.FAILED_ADAPTER_REJECTED, rejected.path)
        assertEquals(
            "car Bluetooth pause failed: ADB shell left radio on; adapter fallback rejected",
            BluetoothPauseOutcome.describe(false, true, true, "READY", rejected),
        )

        val unavailableSwitch = BluetoothRadioSwitch(
            runShell = { null },
            adapterAllowed = { true },
            invokeAdapter = { BluetoothAdapterCall.UNAVAILABLE },
            awaitRadio = { _, _, _ -> false },
        )
        val unavailable = unavailableSwitch.setEnabled(false)
        assertEquals(BluetoothRadioPath.FAILED_ADAPTER_UNAVAILABLE, unavailable.path)
        assertEquals(
            "car Bluetooth pause failed: ADB access UNAVAILABLE; adapter unavailable",
            BluetoothPauseOutcome.describe(false, true, true, "UNAVAILABLE", unavailable),
        )

        val disallowedSwitch = BluetoothRadioSwitch(
            runShell = { null },
            adapterAllowed = { false },
            invokeAdapter = { error("adapter must not be called when disallowed") },
            awaitRadio = { _, _, _ -> false },
        )
        val disallowed = disallowedSwitch.setEnabled(false)
        assertEquals(BluetoothRadioPath.FAILED_ADAPTER_DISALLOWED, disallowed.path)
        assertEquals(
            "car Bluetooth pause failed: no ADB reply; adapter fallback disallowed",
            BluetoothPauseOutcome.describe(false, true, true, null, disallowed),
        )

        val stayedSwitch = BluetoothRadioSwitch(
            runShell = { "" },
            adapterAllowed = { true },
            invokeAdapter = { BluetoothAdapterCall.ACCEPTED },
            awaitRadio = { _, _, _ -> false },
        )
        val stayedOn = stayedSwitch.setEnabled(false)
        assertEquals(BluetoothRadioPath.FAILED_STAYED_UNCHANGED, stayedOn.path)
        assertEquals(
            "car Bluetooth pause failed: ADB shell left radio on; Android Bluetooth stayed on after adapter fallback",
            BluetoothPauseOutcome.describe(false, true, true, "READY", stayedOn),
        )

        val journal = JournalFixture().apply { recorded = true }
        var lastRestore: BluetoothRadioResult? = null
        val failedRestoreLease = BluetoothSuspendLease(
            journal = journal,
            readEnabled = { false },
            requestEnabled = { target -> lastRestore = rejectedSwitch.setEnabled(target) },
            awaitEnabled = { lastRestore?.changed == true },
        )
        assertFalse(failedRestoreLease.restore(failedRestoreLease.recoveryOnAppOpen()!!))
        assertTrue("Failed restore must keep recovery journal pending", journal.recorded)
        assertEquals(
            "car Bluetooth recovery incomplete (ADB shell left radio off; adapter fallback rejected); DiPlay retries when it opens again",
            BluetoothPauseOutcome.describeRestore(false, lastRestore, "READY"),
        )
    }

    @Test fun cancellationDuringShellWaitPreventsLateAdapterDisable() {
        var cancelled = false
        var adapterCalled = false
        val radioSwitch = BluetoothRadioSwitch(
            runShell = { "" },
            adapterAllowed = { true },
            invokeAdapter = {
                adapterCalled = true
                BluetoothAdapterCall.ACCEPTED
            },
            awaitRadio = { _, _, shouldAbort ->
                cancelled = true
                assertTrue(shouldAbort())
                false
            },
        )
        val result = radioSwitch.setEnabled(false, shouldAbort = { cancelled })
        assertFalse(result.changed)
        assertEquals(BluetoothRadioPath.CANCELLED, result.path)
        assertFalse("Cancelled pause must not invoke BluetoothAdapter.disable()", adapterCalled)
    }

    @Test fun adapterAllowedEnforcesApiAndConsentBoundaries() {
        assertTrue(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 29, consentRequired = false, bluetoothConnectGranted = false))
        assertFalse(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 29, consentRequired = true, bluetoothConnectGranted = true))
        assertTrue(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 30, consentRequired = false, bluetoothConnectGranted = false))

        assertFalse(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 31, consentRequired = false, bluetoothConnectGranted = false))
        assertTrue(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 31, consentRequired = false, bluetoothConnectGranted = true))
        assertFalse(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 31, consentRequired = true, bluetoothConnectGranted = true))

        assertFalse(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 32, consentRequired = false, bluetoothConnectGranted = false))
        assertTrue(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 32, consentRequired = false, bluetoothConnectGranted = true))

        assertFalse(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 33, consentRequired = false, bluetoothConnectGranted = true))
        assertFalse(BluetoothAdapterPolicy.adapterAllowed(sdkInt = 34, consentRequired = false, bluetoothConnectGranted = true))
    }

    @Test fun wirelessConsentRequiredChecksBothSystemResourcesAndFailsClosedOnReadError() {
        assertFalse(BluetoothAdapterPolicy.wirelessConsentRequired(null))

        assertFalse(
            BluetoothAdapterPolicy.wirelessConsentRequired(
                resolveId = { 0 },
                readBoolean = { error("must not read missing resource") },
            ),
        )

        assertFalse(
            BluetoothAdapterPolicy.wirelessConsentRequired(
                resolveId = { name -> if (name == "config_permissionReviewRequired") 1 else 2 },
                readBoolean = { false },
            ),
        )

        assertTrue(
            BluetoothAdapterPolicy.wirelessConsentRequired(
                resolveId = { name -> if (name == "config_permissionReviewRequired") 1 else 0 },
                readBoolean = { id -> id == 1 },
            ),
        )

        assertTrue(
            BluetoothAdapterPolicy.wirelessConsentRequired(
                resolveId = { name -> if (name == "config_wirelessConsentRequired") 2 else 0 },
                readBoolean = { id -> id == 2 },
            ),
        )

        assertTrue(
            BluetoothAdapterPolicy.wirelessConsentRequired(
                resolveId = { name -> if (name == "config_wirelessConsentRequired") 2 else 0 },
                readBoolean = { throw Resources.NotFoundException("blocked") },
            ),
        )
    }
}
