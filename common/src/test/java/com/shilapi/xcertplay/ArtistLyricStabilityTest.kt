package com.shilapi.xcertplay

import android.graphics.Bitmap
import android.os.Looper
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class ArtistLyricStabilityTest {
    private val controller = mock(CarPlayController::class.java)
    private val context get() = RuntimeEnvironment.getApplication()
    private val bitmaps = mutableListOf<Bitmap>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun set(name: String, value: Any?) = ReflectionHelpers.setField(CarPlayMediaKeys, name, value)
    private fun <T> field(name: String): T = ReflectionHelpers.getField(CarPlayMediaKeys, name)
    @Suppress("UNCHECKED_CAST")
    private fun <T> anyNonNull(): T {
        any<T>()
        return null as T
    }

    private fun deliver(update: CarPlayNowPlaying) {
        `when`(controller.nowPlayingSnapshot()).thenReturn(update)
        CarPlayMediaKeys.javaClass.getDeclaredMethod("onNowPlayingChanged", CarPlayController::class.java)
            .apply { isAccessible = true }
            .invoke(CarPlayMediaKeys, controller)
        idle()
    }

    private fun seedMediaKeys(song: CarPlayNowPlaying, withCachedColor: Boolean): Bitmap {
        val art = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).also(bitmaps::add)
        ClusterMusicSettings.saveEnabled(context, true)
        set("controller", controller)
        set("appContext", context)
        set("nowPlaying", song)
        set("artworkOwner", Any())
        set("artwork", art)
        set("initialAlbumRecovery", InitialAlbumRecovery())
        val transferId = song.artworkTransferId
        if (transferId != null) {
            field<MutableMap<Int, Bitmap?>>("artworkCache")[transferId] = art
            if (withCachedColor) {
                field<MutableMap<Int, Int?>>("ambientColorCache")[transferId] = 5
            } else {
                field<MutableMap<Int, Int?>>("ambientColorCache").remove(transferId)
            }
        }
        ClusterMusicState.publish(song, art)
        idle()
        return art
    }

    @Before fun reset() {
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        ClusterMusicState.publish(CarPlayNowPlaying(), null)
        idle()
    }

    @After fun clear() {
        CarPlayMediaKeys.detach(controller)
        ClusterMusicState.publish(CarPlayNowPlaying(), null)
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        idle()
        bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        bitmaps.clear()
    }

    @Test fun isSameTrackArtistOnlyUpdateBoundaryMatrix() {
        val base = CarPlayNowPlaying(
            title = "海屿你",
            artist = "歌手",
            album = "海屿你",
            sourceApp = "Player",
            artworkTransferId = 7,
            durationMillis = 210_000,
            elapsedMillis = 30_000,
            playing = true,
        )

        assertTrue(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "第一句歌词")))
        assertTrue(
            "Late sourceApp arrival (null -> Player) with artist lyric update must still count as same track",
            CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(
                base.copy(sourceApp = null),
                base.copy(sourceApp = "Player", artist = "第一句歌词"),
            ),
        )
        assertTrue(
            "Boundary elapsedMillis 15_000 -> 0 is not > 15_000",
            CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(
                base.copy(elapsedMillis = 15_000),
                base.copy(artist = "第一句歌词", elapsedMillis = 0),
            ),
        )
        assertTrue(
            "Boundary elapsedMillis 30_000 -> 3_000 is not < 3_000",
            CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(
                base.copy(elapsedMillis = 30_000),
                base.copy(artist = "第一句歌词", elapsedMillis = 3_000),
            ),
        )

        // Title blank/null/changed
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base.copy(title = null), base.copy(title = null, artist = "第一句")))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base.copy(title = "   "), base.copy(title = "   ", artist = "第一句")))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(title = "另一首歌", artist = "第一句")))

        // Artist null/blank/unchanged
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base.copy(artist = null), base.copy(artist = "第一句")))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base.copy(artist = "  "), base.copy(artist = "第一句")))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = null)))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "   ")))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base))

        // Track identity field changes
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "第一句", artworkTransferId = 8)))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "第一句", artworkTransferId = null)))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "第一句", album = "其他专辑")))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "第一句", durationMillis = 240_000)))
        assertFalse(CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(base, base.copy(artist = "第一句", sourceApp = "OtherApp")))

        // Mid-track restart (> 15_000 -> < 3_000)
        assertFalse(
            CarPlayMediaKeys.isSameTrackArtistOnlyUpdate(
                base.copy(elapsedMillis = 30_000),
                base.copy(artist = "第一句", elapsedMillis = 1_000),
            ),
        )
    }

    @Test fun artistLyricsKeepColorCacheProgressAndAvoidTwoSecondRecoveryResubscribe() {
        val song = CarPlayNowPlaying(
            title = "海屿你",
            artist = "歌手",
            album = "海屿你",
            sourceApp = "Player",
            artworkTransferId = 7,
            durationMillis = 210_000,
            elapsedMillis = 30_000,
            playing = true,
        )
        val art = seedMediaKeys(song, withCachedColor = true)
        var snapshot = ClusterMusicState.Snapshot()
        val stop = ClusterMusicState.observe { snapshot = it }
        try {
            val initialRevision = snapshot.lyrics.trackRevision
            val startedAt = snapshot.elapsedAt

            advance(2_600)
            deliver(song.copy(artist = "第一句歌词"))
            assertEquals(5, field<MutableMap<Int, Int?>>("ambientColorCache")[7])
            assertSame(art, field<MutableMap<Int, Bitmap?>>("artworkCache")[7])
            assertEquals(initialRevision, snapshot.lyrics.trackRevision)
            assertEquals(ClusterLyricState.Field.NONE, snapshot.lyrics.lyricField)
            assertEquals(32_600L, snapshot.positionMillis(startedAt + 2_600))

            advance(2_600)
            deliver(song.copy(artist = "第二句歌词"))
            assertEquals(5, field<MutableMap<Int, Int?>>("ambientColorCache")[7])
            assertSame(art, field<MutableMap<Int, Bitmap?>>("artworkCache")[7])
            assertEquals(initialRevision, snapshot.lyrics.trackRevision)
            assertEquals(ClusterLyricState.Field.ARTIST, snapshot.lyrics.lyricField)
            assertEquals(35_200L, snapshot.positionMillis(startedAt + 5_200))

            advance(2_600)
            deliver(song.copy(artist = "第三句歌词"))
            assertEquals(5, field<MutableMap<Int, Int?>>("ambientColorCache")[7])
            assertSame(art, field<MutableMap<Int, Bitmap?>>("artworkCache")[7])
            assertEquals(initialRevision, snapshot.lyrics.trackRevision)
            assertEquals(ClusterLyricState.Field.ARTIST, snapshot.lyrics.lyricField)
            assertEquals(37_800L, snapshot.positionMillis(startedAt + 7_800))

            advance(3_000)
            assertNull(field<Runnable?>("initialAlbumRetry"))
            verify(controller, never()).refreshInitialNowPlaying(anyNonNull(), anyNonNull(), anyNonNull())
        } finally {
            stop()
        }
    }

    @Test fun realTrackChangesStillClearOldColorAndResetProgressAfterArtistLyrics() {
        val song = CarPlayNowPlaying(
            title = "海屿你",
            artist = "歌手",
            album = "海屿你",
            sourceApp = "Player",
            artworkTransferId = 7,
            durationMillis = 210_000,
            elapsedMillis = 30_000,
            playing = true,
        )
        val cases = listOf<Pair<String, (CarPlayNowPlaying) -> CarPlayNowPlaying>>(
            "artworkTransferId" to { it.copy(artist = "新歌手", artworkTransferId = 8) },
            "album" to { it.copy(artist = "新歌手", album = "新专辑") },
            "durationMillis" to { it.copy(artist = "新歌手", durationMillis = 250_000) },
            "titleAndRestart" to { it.copy(title = "下一首歌", artist = "新歌手", elapsedMillis = 0) },
        )
        for ((label, nextTrack) in cases) {
            CarPlayMediaKeys.detach(controller)
            ClusterMusicState.publish(CarPlayNowPlaying(), null)
            idle()
            seedMediaKeys(song, withCachedColor = true)
            var snapshot = ClusterMusicState.Snapshot()
            val stop = ClusterMusicState.observe { snapshot = it }
            try {
                deliver(song.copy(artist = "第一句"))
                val lyricState = song.copy(artist = "第二句")
                deliver(lyricState)
                assertEquals(label, ClusterLyricState.Field.ARTIST, snapshot.lyrics.lyricField)
                val revisionBefore = snapshot.lyrics.trackRevision

                advance(2_000)
                deliver(nextTrack(lyricState))
                assertFalse(label, field<MutableMap<Int, Int?>>("ambientColorCache").containsKey(7))
                assertEquals(label, revisionBefore + 1, snapshot.lyrics.trackRevision)
                assertEquals(label, 0L, snapshot.positionMillis(snapshot.elapsedAt))
            } finally {
                stop()
            }
        }
    }

    @Test fun titleLyricModeArtistChangeStillClearsColorAndResetsProgress() {
        val song = CarPlayNowPlaying(
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            sourceApp = "QQMusic",
            artworkTransferId = 7,
            durationMillis = 269_000,
            elapsedMillis = 30_000,
            playing = true,
        )
        seedMediaKeys(song, withCachedColor = true)
        var snapshot = ClusterMusicState.Snapshot()
        val stop = ClusterMusicState.observe { snapshot = it }
        try {
            deliver(song.copy(title = "故事的小黄花"))
            val secondLine = song.copy(title = "从出生那年就飘着")
            deliver(secondLine)
            assertEquals(ClusterLyricState.Field.TITLE, snapshot.lyrics.lyricField)
            val revisionBefore = snapshot.lyrics.trackRevision

            advance(2_000)
            deliver(secondLine.copy(artist = "另一位歌手"))
            assertFalse(field<MutableMap<Int, Int?>>("ambientColorCache").containsKey(7))
            assertEquals(revisionBefore + 1, snapshot.lyrics.trackRevision)
            assertEquals(0L, snapshot.positionMillis(snapshot.elapsedAt))
        } finally {
            stop()
        }
    }

    @Test fun missingCoverRecoveryStillFiresOnceAtTwoSecondsAcrossArtistLyricUpdates() {
        val song = CarPlayNowPlaying(
            title = "海屿你",
            artist = "歌手",
            album = "海屿你",
            sourceApp = "Player",
            artworkTransferId = 7,
            durationMillis = 210_000,
            elapsedMillis = 30_000,
            playing = true,
        )
        val calls = AtomicInteger(0)
        val latch = CountDownLatch(1)
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val stillNeeded = invocation.getArgument<() -> Boolean>(0)
            @Suppress("UNCHECKED_CAST")
            val beforeSend = invocation.getArgument<() -> Boolean>(1)
            @Suppress("UNCHECKED_CAST")
            val onFinished = invocation.getArgument<(CarPlayController.InitialAlbumRefreshResult) -> Unit>(2)
            if (stillNeeded() && beforeSend()) {
                calls.incrementAndGet()
                onFinished(CarPlayController.InitialAlbumRefreshResult.SENT)
                latch.countDown()
            } else {
                onFinished(CarPlayController.InitialAlbumRefreshResult.CANCELLED)
            }
            null
        }.`when`(controller).refreshInitialNowPlaying(anyNonNull(), anyNonNull(), anyNonNull())

        seedMediaKeys(song, withCachedColor = false)
        deliver(song)
        val scheduledRetry = field<Runnable?>("initialAlbumRetry")
        assertTrue("Expected initial album recovery timer to be scheduled", scheduledRetry != null)

        advance(1_000)
        deliver(song.copy(artist = "第一句歌词"))
        assertSame(
            "Artist lyric update must not reset or postpone an already-scheduled initial cover recovery",
            scheduledRetry,
            field<Runnable?>("initialAlbumRetry"),
        )
        assertEquals(0, calls.get())

        advance(1_200)
        assertTrue("Expected scheduled recovery to invoke refreshInitialNowPlaying after 2s", latch.await(2, TimeUnit.SECONDS))
        assertEquals(1, calls.get())

        // Subsequent artist lyric updates after the one-shot recovery must not schedule another retry.
        advance(2_500)
        deliver(song.copy(artist = "第二句歌词"))
        advance(2_500)
        assertEquals(1, calls.get())
    }
}
