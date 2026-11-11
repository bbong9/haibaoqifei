package com.shilapi.xcertplay

import android.graphics.Bitmap
import android.os.Looper
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class ClusterNextLyricDeliveryTest {
    private val controller = mock(CarPlayController::class.java)
    private val context get() = RuntimeEnvironment.getApplication()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun set(name: String, value: Any?) = ReflectionHelpers.setField(CarPlayMediaKeys, name, value)
    private fun <T> field(name: String): T = ReflectionHelpers.getField(CarPlayMediaKeys, name)

    @Before fun reset() {
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        ClusterMusicState.publish(CarPlayNowPlaying(), null)
        idle()
    }

    @After fun clear() {
        CarPlayMediaKeys.detach(controller)
        ClusterMusicState.publish(CarPlayNowPlaying(), null)
        idle()
    }

    @Test fun mediaDeliveryRetainsCoverAndProgressForBothIntroConventions() {
        for (artistChanges in listOf(true, false)) {
            val intro = CarPlayNowPlaying(title = "Song", artist = if (artistChanges) "Singer" else "Song · Singer",
                album = "Album", sourceApp = "Player", artworkTransferId = 7,
                durationMillis = 180_000, elapsedMillis = 30_000)
            val first = intro.copy(title = "First ‖ Second", artist = "Song · Singer")
            val art = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val owner = Any()
            set("controller", controller)
            set("appContext", context)
            set("nowPlaying", intro)
            set("artworkOwner", owner)
            set("artwork", art)
            field<MutableMap<Int, Bitmap?>>("artworkCache")[7] = art
            field<MutableMap<Int, Int?>>("ambientColorCache")[7] = 3
            var snapshot = ClusterMusicState.Snapshot()
            val stop = ClusterMusicState.observe { snapshot = it }
            try {
                ClusterMusicState.publish(intro, art); idle()
                val revision = snapshot.lyrics.trackRevision
                assertEquals(artistChanges, albumTrackChanged(intro, first))
                `when`(controller.nowPlayingSnapshot()).thenReturn(first)
                CarPlayMediaKeys.javaClass.getDeclaredMethod("onNowPlayingChanged", CarPlayController::class.java)
                    .apply { isAccessible = true }.invoke(CarPlayMediaKeys, controller)
                idle()
                assertSame(owner, field<Any>("artworkOwner"))
                assertSame(art, field<MutableMap<Int, Bitmap?>>("artworkCache")[7])
                assertSame(art, snapshot.artwork)
                assertEquals(!artistChanges, field<MutableMap<Int, Int?>>("ambientColorCache").containsKey(7))
                assertEquals(revision, snapshot.lyrics.trackRevision)
                assertEquals(ClusterLyricState.Source.DELIMITER, snapshot.lyrics.source)
                assertEquals("First", snapshot.lyrics.current)
                assertEquals("Second", snapshot.lyrics.next)
                assertEquals(30_000L, snapshot.positionMillis(snapshot.elapsedAt))
            } finally {
                stop()
                CarPlayMediaKeys.detach(controller)
                idle()
                art.recycle()
            }
        }
    }
}
