package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Card35DiagnosticsRedactionTest {
    @Test fun teardownSummaryPassesRedactorWhilePayloadBodyHexAndTraceStayBlocked() {
        val allowed = listOf(
            "airplay TEARDOWN types=[102] activeBefore=[130, 111, 110, 102] bytes=54",
            "airplay TEARDOWN types=all activeBefore=[130, 111, 110, 102] bytes=0",
        )
        for (line in allowed) {
            assertEquals(line, line, DiagnosticRedactor.redact(line))
        }

        val blocked = listOf(
            "airplay TEARDOWN types=[102] activeBefore=[130, 102] body=54 bytes payload={streams=[{type=102}]}",
            "airplay TEARDOWN payload={streams=[{type=102}]}",
            "airplay TEARDOWN raw4Hex=62706c69",
            "TRACE airplay TEARDOWN payload={streams=[{type=102}]} raw4Hex=62706c69",
        )
        for (line in blocked) {
            assertNull(line, DiagnosticRedactor.redact(line))
        }
    }

    @Test fun bluetoothFallbackAndDelegatedFocusLinesPassRedactorIntact() {
        val lines = listOf(
            "car Bluetooth paused via ADB shell: Android Bluetooth is off until CarPlay ends",
            "car Bluetooth paused via adapter fallback (no ADB reply): Android Bluetooth is off until CarPlay ends",
            "car Bluetooth paused via adapter fallback (ADB shell left radio on): Android Bluetooth is off until CarPlay ends",
            "car Bluetooth pause failed: ADB shell left radio on; adapter fallback rejected",
            "car Bluetooth pause failed: ADB access UNAVAILABLE; adapter unavailable",
            "car Bluetooth pause failed: no ADB reply; adapter fallback disallowed",
            "car Bluetooth pause failed: ADB shell left radio on; Android Bluetooth stayed on after adapter fallback",
            "car Bluetooth back on via ADB shell",
            "car Bluetooth back on via adapter fallback (no ADB reply)",
            "car Bluetooth back on via adapter fallback (ADB shell left radio off)",
            "car Bluetooth recovery incomplete (ADB shell left radio off; adapter fallback rejected); DiPlay retries when it opens again",
            "Audio: focus delegated channel=MEDIA activeTracks=1",
            "Audio: focus released channel=CALL activeTracks=1 externalMedia=true",
        )
        for (line in lines) {
            assertEquals(line, line, DiagnosticRedactor.redact(line))
        }
    }
}
