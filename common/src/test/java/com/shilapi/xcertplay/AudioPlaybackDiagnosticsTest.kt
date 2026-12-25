package com.shilapi.xcertplay

import android.content.Context
import android.os.Looper
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import java.io.File
import java.util.Locale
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
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class AudioPlaybackDiagnosticsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controllers = mutableListOf<CarPlayController>()

    @Before
    fun setUp() {
        AudioPlaybackAnomalyStore.clear(app)
        LastConnectionProblem.clear(app)
        File(app.filesDir, "logs/diplay.log").delete()
    }

    @After
    fun tearDown() {
        controllers.forEach(CarPlayMediaKeys::detach)
        shadowOf(Looper.getMainLooper()).idle()
        AudioPlaybackAnomalyStore.clear(app)
        LastConnectionProblem.clear(app)
        SessionDiagnosticLog.awaitIdle(2_000)
        File(app.filesDir, "logs/diplay.log").delete()
    }

    @Test
    fun progressTrackerDetectsDirectBackwardJumpAndStallJumpAndSkipsBenignCases() {
        val tracker = NowPlayingProgressAnomalyTracker()
        val track = CarPlayNowPlaying(title = "SongA", artist = "Singer", durationMillis = 240_000L, elapsedMillis = 120_000L, playing = true)

        assertNull(tracker.onUpdate(track, trackChanged = false, nowRealtimeMs = 1_000L))
        // Normal 2 Hz advance.
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 125_000L), trackChanged = false, nowRealtimeMs = 6_000L))

        // Direct backward rollback while playing.
        val rawJump = tracker.onUpdate(track.copy(elapsedMillis = 118_500L), trackChanged = false, nowRealtimeMs = 6_500L)
        assertNotNull(rawJump)
        assertTrue(rawJump!!, rawJump.startsWith("Audio anomaly: kind=progressRollback"))
        assertTrue(rawJump, rawJump.contains("prevMs=125000 estMs=125500 nextMs=118500 jumpMs=-7000 rawDeltaMs=-6500 updateGapMs=500 durationMs=240000"))
        assertSafe(listOf(rawJump))

        // Cooldown suppresses immediate second rollback within 1.5s.
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 115_000L), trackChanged = false, nowRealtimeMs = 7_000L))

        // Stall where player barely advances (120000 -> 120500 over 6000ms).
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 120_000L), trackChanged = false, nowRealtimeMs = 10_000L))
        val stallJump = tracker.onUpdate(track.copy(elapsedMillis = 120_500L), trackChanged = false, nowRealtimeMs = 16_000L)
        assertNotNull(stallJump)
        assertTrue(stallJump!!, stallJump.contains("prevMs=120000 estMs=126000 nextMs=120500 jumpMs=-5500 rawDeltaMs=500 updateGapMs=6000"))
        assertSafe(listOf(stallJump))

        // Lyric-only updates keeping elapsedMillis unchanged do NOT shift the anchor, nor falsely alert.
        assertNull(tracker.onUpdate(track.copy(artist = "Line 1", elapsedMillis = 120_500L), trackChanged = false, nowRealtimeMs = 17_000L))
        assertNull(tracker.onUpdate(track.copy(artist = "Line 2", elapsedMillis = 120_500L), trackChanged = false, nowRealtimeMs = 18_000L))
        assertNull(tracker.onUpdate(track.copy(artist = "Line 3", elapsedMillis = 123_000L), trackChanged = false, nowRealtimeMs = 18_500L))

        // Long podcast clock drift within 2% over 30 minutes does not false-positive.
        val longTrack = track.copy(durationMillis = 3_600_000L, elapsedMillis = 10_000L)
        assertNull(tracker.onUpdate(longTrack, trackChanged = true, nowRealtimeMs = 20_000L))
        assertNull(tracker.onUpdate(longTrack.copy(elapsedMillis = 1_800_000L), trackChanged = false, nowRealtimeMs = 1_820_000L))

        // Repeat-one loop near track end -> start is ignored.
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 237_000L), trackChanged = true, nowRealtimeMs = 2_000_000L))
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 500L), trackChanged = false, nowRealtimeMs = 2_003_000L))

        // Pause then resume later does not emit.
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 80_000L, playing = false), trackChanged = false, nowRealtimeMs = 2_010_000L))
        assertNull(tracker.onUpdate(track.copy(elapsedMillis = 75_000L, playing = true), trackChanged = false, nowRealtimeMs = 2_020_000L))

        // Track change resets baseline cleanly.
        assertNull(tracker.onUpdate(track.copy(title = "SongB", elapsedMillis = 0L), trackChanged = true, nowRealtimeMs = 2_025_000L))
    }

    @Test
    fun storePersistsLatestTwentyRedactsUnsafeLinesAndRendersInReport() {
        AudioPlaybackAnomalyStore.record(app, "Audio anomaly: title=MySong name=SecretPhone", atMillis = 1_000L)
        assertTrue(AudioPlaybackAnomalyStore.recent(app).isEmpty())

        repeat(25) { index ->
            val line = "Audio anomaly: kind=progressRollback prevMs=${100_000 + index} estMs=${101_000 + index} nextMs=${95_000 + index} jumpMs=-6000 rawDeltaMs=-5000 updateGapMs=1000 durationMs=200000"
            AudioPlaybackAnomalyStore.record(app, line, atMillis = 10_000L + index * 1_000L)
        }
        val silenceSample = "Audio anomaly: kind=silenceWhilePlaying reason=recovered durationMs=2600 rxPkts=100 avgPktBytes=42 minPktBytes=42 maxRmsE4=0 dropped=0 underruns=0 maxGapMs=402 headAdvanceFrames=124800"
        AudioPlaybackAnomalyStore.record(app, silenceSample, atMillis = 50_000L)
        assertSafe(listOf(silenceSample))

        val stored = AudioPlaybackAnomalyStore.recent(app)
        assertEquals(20, stored.size)
        assertEquals(16_000L, stored.first().atMillis)
        assertEquals(50_000L, stored.last().atMillis)
        assertTrue(LastConnectionProblem.recentProblems(app).isEmpty())

        val activity = Robolectric.buildActivity(DiPlayActivity::class.java).get()
        val report = ReflectionHelpers.callInstanceMethod<String>(activity, "diagnosticReportText", from(Context::class.java, app))
        assertTrue(report.contains("--- Recent audio anomalies ---"))
        val anomalyLines = report.lines().dropWhile { it != "--- Recent audio anomalies ---" }.drop(1)
            .takeWhile { !it.startsWith("--- ") }
        assertEquals(20, anomalyLines.size)
        assertTrue(anomalyLines.first().contains("kind=silenceWhilePlaying"))
        assertTrue(anomalyLines.last().contains("prevMs=100006"))
    }

    @Test
    fun carPlayMediaKeysWiresPlayingFlagAndLogsSameTrackRollbackAutomatically() {
        var currentSnapshot = CarPlayNowPlaying(
            title = "TrackOne",
            artist = "ArtistOne",
            artworkTransferId = 1,
            durationMillis = 200_000L,
            elapsedMillis = 120_000L,
            playing = true,
        )
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        `when`(controller.nowPlayingSnapshot()).thenAnswer { currentSnapshot }
        `when`(controller.matchingArtworkSnapshot(1)).thenReturn(null)

        CarPlayMediaKeys.attach(app, controller)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(CarPlayMediaKeys.isNowPlayingActive())

        val onNowPlayingChanged = CarPlayMediaKeys.javaClass
            .getDeclaredMethod("onNowPlayingChanged", CarPlayController::class.java)
            .apply { isAccessible = true }

        shadowOf(Looper.getMainLooper()).idleFor(5, java.util.concurrent.TimeUnit.SECONDS)
        currentSnapshot = currentSnapshot.copy(elapsedMillis = 125_000L)
        onNowPlayingChanged.invoke(CarPlayMediaKeys, controller)
        shadowOf(Looper.getMainLooper()).idle()

        shadowOf(Looper.getMainLooper()).idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        currentSnapshot = currentSnapshot.copy(elapsedMillis = 119_000L)
        onNowPlayingChanged.invoke(CarPlayMediaKeys, controller)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(SessionDiagnosticLog.awaitIdle(2_000))
        val stored = AudioPlaybackAnomalyStore.recent(app)
        assertEquals(1, stored.size)
        assertTrue(stored.single().line, stored.single().line.contains("kind=progressRollback prevMs=125000"))
        val logged = File(app.filesDir, "logs/diplay.log").readLines().filter { it.contains("Audio anomaly: kind=progressRollback") }
        assertEquals(1, logged.size)
        assertSafe(stored.map { it.line })

        CarPlayMediaKeys.detach(controller)
        assertFalse(CarPlayMediaKeys.isNowPlayingActive())
    }

    private fun assertSafe(lines: List<String>) {
        val forbidden = listOf("SongA", "SongB", "TrackOne", "ArtistOne", "192.168.1.2", "AA:BB:CC:DD:EE:FF")
        for (line in lines) {
            assertEquals(line, DiagnosticRedactor.redact(line))
            forbidden.forEach { assertFalse(line, line.contains(it)) }
            Regex("([A-Za-z][A-Za-z0-9]*)=([^\\s]+)").findAll(line).forEach { match ->
                val key = match.groupValues[1].lowercase(Locale.ROOT)
                assertFalse(key, key.endsWith("name") || listOf("ssid", "pass", "token", "host").any(key::contains))
                assertTrue(match.value, match.groupValues[2].matches(Regex("[A-Za-z][A-Za-z0-9]*|-?\\d+")))
            }
        }
    }
}
