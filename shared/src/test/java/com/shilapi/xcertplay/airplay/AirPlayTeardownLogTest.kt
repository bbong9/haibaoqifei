package com.shilapi.xcertplay.airplay

import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AirPlayTeardownLogTest {
    @Test fun teardownEmitsRedactionSafeSummaryAndMovesPayloadToTrace() {
        val logsWithoutTrace = mutableListOf<String>()
        val noTraceSession = session(wantsTrace = false, logs = logsWithoutTrace)
        val body = BplistCodec.encode(mapOf("streams" to listOf(mapOf("type" to 102L))))
        try {
            seedActiveStreams(noTraceSession, listOf(130, 111, 110, 102))
            invokeTeardown(noTraceSession, body)
        } finally {
            noTraceSession.close()
        }

        assertEquals(1, logsWithoutTrace.size)
        val summary = logsWithoutTrace.single()
        assertEquals(
            "airplay TEARDOWN types=[102] activeBefore=[130, 111, 110, 102] bytes=${body.size}",
            summary,
        )
        assertFalse(summary.contains("body="))
        assertFalse(summary.contains("payload="))
        assertFalse(summary.contains("hex=", ignoreCase = true))

        val logsWithTrace = mutableListOf<String>()
        val traceSession = session(wantsTrace = true, logs = logsWithTrace)
        try {
            seedActiveStreams(traceSession, listOf(130, 111, 110, 102))
            invokeTeardown(traceSession, body)
        } finally {
            traceSession.close()
        }

        assertEquals(2, logsWithTrace.size)
        assertEquals(summary, logsWithTrace[0])
        assertTrue(logsWithTrace[1].startsWith("TRACE airplay TEARDOWN payload="))
        assertTrue(logsWithTrace[1].contains("raw${body.size}Hex="))
    }

    @Test fun emptyTeardownLogsAllTypesSummary() {
        val logs = mutableListOf<String>()
        val session = session(wantsTrace = false, logs = logs)
        try {
            seedActiveStreams(session, listOf(130, 102))
            invokeTeardown(session, ByteArray(0))
        } finally {
            session.close()
        }

        assertEquals(listOf("airplay TEARDOWN types=all activeBefore=[130, 102] bytes=0"), logs)
    }

    @Suppress("UNCHECKED_CAST")
    private fun seedActiveStreams(session: AirPlaySession, streams: List<Int>) {
        val field = AirPlaySession::class.java.getDeclaredField("activeStreams").apply { isAccessible = true }
        val active = field.get(session) as MutableSet<Int>
        active.clear()
        active.addAll(streams)
    }

    private fun invokeTeardown(session: AirPlaySession, body: ByteArray) {
        AirPlaySession::class.java.getDeclaredMethod("handle", RtspMessage.Request::class.java)
            .apply { isAccessible = true }
            .invoke(session, RtspMessage.Request("TEARDOWN", "/stream", "RTSP/1.0", emptyMap(), body))
    }

    private fun session(wantsTrace: Boolean, logs: MutableList<String>): AirPlaySession = AirPlaySession(
        socket = Socket(),
        config = AirPlayConfig(
            "test",
            "02:00:00:00:00:02",
            "02:00:00:00:00:01",
            "1.0",
            main = AirPlayDisplayConfig(800, 480),
        ),
        identity = AirPlayIdentity.generate(),
        pairings = PairingStore(),
        mfi = null,
        listener = object : AirPlaySessionListener {
            override val wantsTrace: Boolean = wantsTrace
            override fun onDebugLog(message: String) {
                logs += message
            }
        },
        media = object : AirPlayMediaHandler {},
    )
}
