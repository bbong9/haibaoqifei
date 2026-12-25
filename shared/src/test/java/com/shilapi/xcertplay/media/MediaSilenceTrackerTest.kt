package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSilenceTrackerTest {
    private val ms = 1_000_000L

    @Test fun silentPacketsFollowedByRecoveryReportSilenceWhilePlaying() {
        val tracker = MediaSilenceTracker()
        assertNull(tracker.onPcm(100 * ms, rms = 0.08, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 4_800))

        // First silent PCM starts tracking.
        assertNull(tracker.onPcm(1_000 * ms, rms = 0.0, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 48_000))
        repeat(100) { index ->
            val tNs = (1_025 + index * 25L) * ms
            tracker.onPacket(packetBytes = 42, arrivalGapMs = if (index == 50) 402L else 21L)
            assertNull(tracker.onPcm(tNs, rms = 0.0, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 48_000 + index * 1_200L))
        }

        val line = tracker.onPcm(3_600 * ms, rms = 0.10, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 172_800)
        assertNotNull(line)
        assertTrue(line!!, line.contains("Audio anomaly: kind=silenceWhilePlaying reason=recovered"))
        assertTrue(line, line.contains("durationMs=2600"))
        assertTrue(line, line.contains("rxPkts=100 avgPktBytes=42 minPktBytes=42 maxRmsE4=0"))
        assertTrue(line, line.contains("dropped=0 underruns=0 maxGapMs=402 headAdvanceFrames=124800"))
    }

    @Test fun shortSilencePreAudibleSilenceAndPausedSilenceDoNotEmit() {
        val tracker = MediaSilenceTracker()
        // Pre-audible silence is ignored.
        assertNull(tracker.onPcm(100 * ms, rms = 0.0, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 4_800))
        assertNull(tracker.onPcm(3_000 * ms, rms = 0.05, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 144_000))

        // Short silence (< 2s) does not emit.
        assertNull(tracker.onPcm(3_100 * ms, rms = 0.0, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 148_800))
        assertNull(tracker.onPcm(4_800 * ms, rms = 0.06, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 230_400))

        // Paused silence does not emit.
        assertNull(tracker.onPcm(5_000 * ms, rms = 0.0, playingNow = false, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 240_000))
        assertNull(tracker.onPcm(8_000 * ms, rms = 0.06, playingNow = false, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 240_000))
    }

    @Test fun starvationTracksUnderrunBeforeThresholdAndReportsMaxGapOnRecovery() {
        val tracker = MediaSilenceTracker()
        assertNull(tracker.onPcm(1_000 * ms, rms = 0.09, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 48_000))

        // Before STARVATION_START_NS (600ms), underrunCount increases to 1 while packets stop arriving.
        assertNull(tracker.onTick(1_300 * ms, playingNow = true, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 62_400, lastArrivalNs = 1_000 * ms))
        // At +700ms (>= 600ms), starvation begins using the audible baseline (underruns=0).
        assertNull(tracker.onTick(1_700 * ms, playingNow = true, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 62_400, lastArrivalNs = 1_000 * ms))
        assertNull(tracker.onTick(3_500 * ms, playingNow = true, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 62_400, lastArrivalNs = 1_000 * ms))

        val recovered = tracker.onPcm(3_600 * ms, rms = 0.11, playingNow = true, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 62_400)
        assertNotNull(recovered)
        assertTrue(recovered!!, recovered.contains("reason=recovered durationMs=2600"))
        assertTrue(recovered, recovered.contains("rxPkts=0 avgPktBytes=0 minPktBytes=0"))
        assertTrue(recovered, recovered.contains("dropped=0 underruns=1"))
        assertTrue(recovered, recovered.contains("headAdvanceFrames=14400"))

        // Also check maxGapMs tracked during tick when recovery comes from tick -> stop.
        assertNull(tracker.onTick(4_300 * ms, playingNow = true, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 96_000, lastArrivalNs = 3_600 * ms))
        assertNull(tracker.onTick(6_200 * ms, playingNow = true, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 96_000, lastArrivalNs = 3_600 * ms))
        val stopped = tracker.onStop(6_300 * ms, droppedTotal = 0, underrunsTotal = 1, playbackHeadFrames = 96_000, lastArrivalNs = 3_600 * ms)
        assertNotNull(stopped)
        assertTrue(stopped!!, stopped.contains("reason=stopped durationMs=2700"))
        assertTrue(stopped, stopped.contains("maxGapMs=2700"))
    }

    @Test fun ongoingSilenceFlushesOnPauseAndStop() {
        val tracker = MediaSilenceTracker()
        assertNull(tracker.onPcm(100 * ms, rms = 0.12, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 4_800))
        assertNull(tracker.onPcm(1_000 * ms, rms = 0.0, playingNow = true, droppedTotal = 0, underrunsTotal = 0, playbackHeadFrames = 48_000))
        tracker.onPacket(packetBytes = 42, arrivalGapMs = 20L)

        val pausedLine = tracker.onPcm(3_200 * ms, rms = 0.0, playingNow = false, droppedTotal = 1, underrunsTotal = 0, playbackHeadFrames = 153_600)
        assertNotNull(pausedLine)
        assertTrue(pausedLine!!, pausedLine.contains("reason=paused durationMs=2200"))
        assertTrue(pausedLine, pausedLine.contains("dropped=1"))

        assertNull(tracker.onPcm(4_000 * ms, rms = 0.15, playingNow = true, droppedTotal = 1, underrunsTotal = 0, playbackHeadFrames = 192_000))
        assertNull(tracker.onPcm(5_000 * ms, rms = 0.0, playingNow = true, droppedTotal = 1, underrunsTotal = 0, playbackHeadFrames = 240_000))
        val stoppedLine = tracker.onStop(7_500 * ms, droppedTotal = 1, underrunsTotal = 0, playbackHeadFrames = 360_000, lastArrivalNs = 7_400 * ms)
        assertNotNull(stoppedLine)
        assertEquals(
            "Audio anomaly: kind=silenceWhilePlaying reason=stopped durationMs=2500 rxPkts=0 avgPktBytes=0 minPktBytes=0 maxRmsE4=0 dropped=0 underruns=0 maxGapMs=100 headAdvanceFrames=120000",
            stoppedLine,
        )
    }
}
