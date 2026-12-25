package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import org.json.JSONArray
import org.json.JSONObject

/**
 * Detects same-track playback progress rollbacks from iPhone iAP2 NowPlayingUpdate (0x5001)
 * events. Pure diagnostic observer: never modifies playback state or UI.
 */
internal class NowPlayingProgressAnomalyTracker {
    private var lastPlaying = false
    private var lastElapsedMs: Long? = null
    private var lastElapsedAtMs = 0L
    private var lastRollbackAtMs = 0L

    fun reset() {
        lastPlaying = false
        lastElapsedMs = null
        lastElapsedAtMs = 0L
        lastRollbackAtMs = 0L
    }

    fun onUpdate(
        next: CarPlayNowPlaying,
        trackChanged: Boolean,
        nowRealtimeMs: Long,
        detect: Boolean = true,
    ): String? {
        val initialElapsed = next.elapsedMillis
        if (!detect || trackChanged || !next.playing || initialElapsed == null) {
            lastPlaying = next.playing
            lastElapsedMs = initialElapsed
            lastElapsedAtMs = if (initialElapsed != null) nowRealtimeMs else 0L
            return null
        }
        val prevPlaying = lastPlaying
        val prevMs = lastElapsedMs
        val prevAtMs = lastElapsedAtMs
        if (!prevPlaying || prevMs == null || prevAtMs <= 0L) {
            lastPlaying = true
            lastElapsedMs = initialElapsed
            lastElapsedAtMs = nowRealtimeMs
            return null
        }
        val nextMs: Long = initialElapsed
        if (nextMs == prevMs) {
            // Keep anchor at prevAtMs so lyric/non-elapsed updates do not reset extrapolation.
            return null
        }
        val updateGapMs = (nowRealtimeMs - prevAtMs).coerceAtLeast(0L)
        val rawEstMs = prevMs + updateGapMs
        val durationMs = next.durationMillis
        val estMs = if (durationMs != null && durationMs > 0L) rawEstMs.coerceAtMost(durationMs) else rawEstMs
        val jumpMs = nextMs - estMs
        val rawDeltaMs = nextMs - prevMs
        lastPlaying = true
        lastElapsedMs = nextMs
        lastElapsedAtMs = nowRealtimeMs

        if (durationMs != null &&
            durationMs > MIN_REPEAT_DURATION_MS &&
            prevMs >= durationMs - REPEAT_END_MARGIN_MS &&
            nextMs < REPEAT_START_WINDOW_MS
        ) {
            return null
        }
        val estThresholdMs = maxOf(ROLLBACK_THRESHOLD_MS, updateGapMs / 50L)
        val rolledBack = rawDeltaMs <= -ROLLBACK_THRESHOLD_MS || jumpMs <= -estThresholdMs
        if (!rolledBack) return null
        if (lastRollbackAtMs > 0L && nowRealtimeMs - lastRollbackAtMs < ROLLBACK_COOLDOWN_MS) return null
        lastRollbackAtMs = nowRealtimeMs
        return "Audio anomaly: kind=progressRollback prevMs=$prevMs estMs=$estMs nextMs=$nextMs " +
            "jumpMs=$jumpMs rawDeltaMs=$rawDeltaMs updateGapMs=$updateGapMs durationMs=${durationMs ?: -1L}"
    }

    companion object {
        const val ROLLBACK_THRESHOLD_MS = 2_000L
        const val ROLLBACK_COOLDOWN_MS = 1_500L
        const val REPEAT_END_MARGIN_MS = 5_000L
        const val REPEAT_START_WINDOW_MS = 3_000L
        const val MIN_REPEAT_DURATION_MS = 10_000L
    }
}

/**
 * Bounded persistent store for automatic audio silence and progress-rollback diagnostics so
 * anomalies survive session log rotation on long drives.
 */
internal object AudioPlaybackAnomalyStore {
    const val PREFIX = "Audio anomaly: "
    private const val PREFS = "diplay_audio_anomalies"
    private const val KEY_EVENTS = "events"
    private const val MAX_HISTORY = 20

    data class Event(val atMillis: Long, val line: String)

    @Synchronized
    fun record(context: Context, line: String, atMillis: Long = System.currentTimeMillis()) {
        val safe = DiagnosticRedactor.redact(line) ?: return
        val events = (recent(context) + Event(atMillis, safe))
            .sortedBy { it.atMillis }
            .takeLast(MAX_HISTORY)
        val array = JSONArray()
        events.forEach { array.put(JSONObject().put("at", it.atMillis).put("line", it.line)) }
        prefs(context).edit().putString(KEY_EVENTS, array.toString()).apply()
    }

    fun recordAndLog(context: Context, line: String, atMillis: Long = System.currentTimeMillis()) {
        SessionDiagnosticLog.append(context, line)
        record(context, line, atMillis)
    }

    @Synchronized
    fun recent(context: Context): List<Event> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_EVENTS, "[]"))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val at = item.optLong("at", -1L)
            val line = item.optString("line")
            if (at >= 0L && line.isNotBlank()) Event(at, line) else null
        }.sortedBy { it.atMillis }.takeLast(MAX_HISTORY)
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear(context: Context) = prefs(context).edit().clear().apply()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
