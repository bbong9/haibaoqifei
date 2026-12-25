package com.shilapi.xcertplay.media

import kotlin.math.roundToInt

/**
 * Tracks mid-playback silence or PCM starvation on the audio worker thread while iPhone NowPlaying
 * reports active playback. Pure diagnostic observer: never alters decoding or AudioTrack behavior.
 */
internal class MediaSilenceTracker {
    private var audibleSeen = false
    private var lastPcmNs = 0L
    private var lastAudibleDropped = 0
    private var lastAudibleUnderruns = 0
    private var lastAudibleHeadFrames = -1L

    private var silentSinceNs: Long? = null
    private var startDropped = 0
    private var startUnderruns = 0
    private var startHeadFrames = -1L
    private var rxPkts = 0
    private var pktBytesSum = 0L
    private var minPktBytes = Int.MAX_VALUE
    private var maxRms = 0.0
    private var maxGapMs = 0L

    fun onPacket(packetBytes: Int, arrivalGapMs: Long) {
        if (silentSinceNs == null) return
        rxPkts++
        pktBytesSum += packetBytes.coerceAtLeast(0)
        if (packetBytes in 0 until minPktBytes) minPktBytes = packetBytes
        val gap = arrivalGapMs.coerceAtLeast(0L)
        if (gap > maxGapMs) maxGapMs = gap
    }

    fun onPcm(
        nowNs: Long,
        rms: Double,
        playingNow: Boolean,
        droppedTotal: Int,
        underrunsTotal: Int,
        playbackHeadFrames: Long,
    ): String? {
        lastPcmNs = nowNs
        if (!playingNow) {
            val out = finish("paused", nowNs, droppedTotal, underrunsTotal, playbackHeadFrames, 0L)
            audibleSeen = false
            return out
        }
        if (rms >= SILENCE_RMS_THRESHOLD) {
            val out = finish("recovered", nowNs, droppedTotal, underrunsTotal, playbackHeadFrames, 0L)
            audibleSeen = true
            lastAudibleDropped = droppedTotal
            lastAudibleUnderruns = underrunsTotal
            lastAudibleHeadFrames = playbackHeadFrames
            return out
        }
        if (!audibleSeen) return null
        if (silentSinceNs == null) begin(nowNs, droppedTotal, underrunsTotal, playbackHeadFrames)
        if (rms > maxRms) maxRms = rms
        return null
    }

    fun onTick(
        nowNs: Long,
        playingNow: Boolean,
        droppedTotal: Int,
        underrunsTotal: Int,
        playbackHeadFrames: Long,
        lastArrivalNs: Long,
    ): String? {
        if (!playingNow) {
            val out = finish("paused", nowNs, droppedTotal, underrunsTotal, playbackHeadFrames, lastArrivalNs)
            audibleSeen = false
            return out
        }
        if (!audibleSeen) return null
        if (silentSinceNs == null && lastPcmNs > 0L && nowNs - lastPcmNs >= STARVATION_START_NS) {
            begin(lastPcmNs, lastAudibleDropped, lastAudibleUnderruns, lastAudibleHeadFrames)
        }
        if (silentSinceNs != null && lastArrivalNs > 0L) {
            val sinceRxMs = ((nowNs - lastArrivalNs) / 1_000_000L).coerceAtLeast(0L)
            if (sinceRxMs > maxGapMs) maxGapMs = sinceRxMs
        }
        return null
    }

    fun onStop(
        nowNs: Long,
        droppedTotal: Int,
        underrunsTotal: Int,
        playbackHeadFrames: Long,
        lastArrivalNs: Long,
    ): String? {
        val out = finish("stopped", nowNs, droppedTotal, underrunsTotal, playbackHeadFrames, lastArrivalNs)
        audibleSeen = false
        lastPcmNs = 0L
        return out
    }

    private fun begin(sinceNs: Long, droppedTotal: Int, underrunsTotal: Int, headFrames: Long) {
        silentSinceNs = sinceNs
        startDropped = droppedTotal
        startUnderruns = underrunsTotal
        startHeadFrames = headFrames
        rxPkts = 0
        pktBytesSum = 0L
        minPktBytes = Int.MAX_VALUE
        maxRms = 0.0
        maxGapMs = 0L
    }

    private fun finish(
        reason: String,
        nowNs: Long,
        droppedTotal: Int,
        underrunsTotal: Int,
        playbackHeadFrames: Long,
        lastArrivalNs: Long,
    ): String? {
        val startNs = silentSinceNs ?: return null
        silentSinceNs = null
        val durationMs = ((nowNs - startNs) / 1_000_000L).coerceAtLeast(0L)
        if (durationMs < MIN_SILENCE_MS) return null
        val sinceRxMs = if (lastArrivalNs > 0L) ((nowNs - lastArrivalNs) / 1_000_000L).coerceAtLeast(0L) else 0L
        val finalMaxGapMs = maxOf(maxGapMs, sinceRxMs)
        val avgPktBytes = if (rxPkts > 0) pktBytesSum / rxPkts else 0L
        val minBytes = if (rxPkts > 0 && minPktBytes != Int.MAX_VALUE) minPktBytes else 0
        val maxRmsE4 = (maxRms * 10_000.0).roundToInt()
        val droppedDelta = (droppedTotal - startDropped).coerceAtLeast(0)
        val underrunsDelta = (underrunsTotal - startUnderruns).coerceAtLeast(0)
        val headAdvanceFrames = if (startHeadFrames >= 0L && playbackHeadFrames >= 0L) {
            (playbackHeadFrames - startHeadFrames) and 0xffff_ffffL
        } else {
            -1L
        }
        return "Audio anomaly: kind=silenceWhilePlaying reason=$reason durationMs=$durationMs " +
            "rxPkts=$rxPkts avgPktBytes=$avgPktBytes minPktBytes=$minBytes maxRmsE4=$maxRmsE4 " +
            "dropped=$droppedDelta underruns=$underrunsDelta maxGapMs=$finalMaxGapMs " +
            "headAdvanceFrames=$headAdvanceFrames"
    }

    companion object {
        const val SILENCE_RMS_THRESHOLD = 0.0005
        const val MIN_SILENCE_MS = 2_000L
        const val STARVATION_START_NS = 600_000_000L
    }
}
