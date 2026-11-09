package com.shilapi.xcertplay

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import java.io.File
import java.time.Duration
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterMusicTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    @Before fun clear() {
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        ClusterMusicState.publish(CarPlayNowPlaying(), null)
        idle()
    }

    @Test fun temporaryExpiresDespitePositionAndLateArtworkThenNewTrackShowsAgain() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        controller.get().setContentView(view)
        assertFalse(ClusterMusicSettings.enabled(context))
        ClusterMusicSettings.saveEnabled(context, true)
        val track = CarPlayNowPlaying(title = "Song", artist = "Artist", playing = true)
        ClusterMusicState.publish(track, null); idle()
        assertEquals(View.VISIBLE, view.visibility)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        ClusterMusicState.publish(track.copy(elapsedMillis = 6_000), null); idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(View.GONE, view.visibility)
        val art = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        ClusterMusicState.publish(track.copy(artworkTransferId = 7), art); idle()
        assertEquals(View.GONE, view.visibility)
        ClusterMusicState.publish(track.copy(title = "Next song"), null); idle()
        assertEquals(View.VISIBLE, view.visibility)
        ClusterMusicState.publish(CarPlayNowPlaying(), null); idle()
        assertEquals(View.GONE, view.visibility)
        controller.pause().stop().destroy()
    }

    @Test fun durationDefaultsToEightAndRejectsUnsupportedValues() {
        assertEquals(8, ClusterMusicSettings.temporarySeconds(context))
        assertEquals(8_000L, ClusterMusicSettings.temporaryMillis(context))
        ClusterMusicSettings.saveTemporarySeconds(context, 4)
        assertEquals(8, ClusterMusicSettings.temporarySeconds(context))
        assertEquals(8, context.getSharedPreferences("xcertplay_airplay", 0).getInt("cluster_music_seconds", -1))
        context.getSharedPreferences("xcertplay_airplay", 0).edit().putInt("cluster_music_seconds", 4).commit()
        assertEquals(8, ClusterMusicSettings.temporarySeconds(context))
        ClusterMusicSettings.saveTemporarySeconds(context, 5)
        assertEquals(5_000L, ClusterMusicSettings.temporaryMillis(context))
    }

    @Test fun temporaryTrackIsVisibleUntilTheSelectedThreeSecondDeadline() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        controller.get().setContentView(view)
        ClusterMusicSettings.saveEnabled(context, true)
        ClusterMusicSettings.saveTemporarySeconds(context, 3)
        ClusterMusicState.publish(CarPlayNowPlaying(title = "Three seconds"), null); idle()
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals(400L, ClusterMusicView.FADE_MILLIS)
        val snapshot = ReflectionHelpers.getField<ClusterMusicState.Snapshot>(view, "snapshot")
        val deadline = ReflectionHelpers.getField<Long>(view, "visibleUntil")
        assertEquals(snapshot.changedAt + 3_000L, deadline)
        val remaining = deadline - SystemClock.elapsedRealtime()
        assertTrue("remaining=$remaining", remaining in 1L..3_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(remaining - 1))
        assertEquals("deadline=$deadline now=${SystemClock.elapsedRealtime()}", View.VISIBLE, view.visibility)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(View.GONE, view.visibility)
        controller.pause().stop().destroy()
    }

    @Test fun permanentArtworkStaysAfterTheSelectedCaptionDeadline() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        controller.get().setContentView(view)
        ClusterMusicSettings.saveEnabled(context, true)
        ClusterMusicSettings.savePermanent(context, true)
        ClusterMusicSettings.saveTemporarySeconds(context, 3)
        val artwork = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        ClusterMusicState.publish(CarPlayNowPlaying(title = "Permanent"), artwork); idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(View.VISIBLE, view.visibility)
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        val snapshot = ReflectionHelpers.getField<ClusterMusicState.Snapshot>(view, "snapshot")
        assertSame(artwork, snapshot.artwork)
        controller.pause().stop().destroy()
    }

    @Test fun changingDurationAppliesImmediatelyToTheCurrentTrack() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        controller.get().setContentView(view)
        ClusterMusicSettings.saveEnabled(context, true)
        ClusterMusicState.publish(CarPlayNowPlaying(title = "Current"), null); idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val beforeChange = SystemClock.elapsedRealtime()
        ClusterMusicSettings.saveTemporarySeconds(context, 3); idle()
        val afterChange = SystemClock.elapsedRealtime()
        val deadline = ReflectionHelpers.getField<Long>(view, "visibleUntil")
        assertTrue("before=$beforeChange after=$afterChange deadline=$deadline",
            deadline in (beforeChange + 3_000L)..(afterChange + 3_000L))
        val remaining = deadline - afterChange
        assertTrue("remaining=$remaining", remaining in 1L..3_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(remaining - 1))
        assertEquals("deadline=$deadline now=${SystemClock.elapsedRealtime()}", View.VISIBLE, view.visibility)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(View.GONE, view.visibility)
        controller.pause().stop().destroy()
    }

    @Test fun permanentSurvivesPauseButDisableAndDisconnectClearItAndReattachKeepsDeadline() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        controller.get().setContentView(view)
        ClusterMusicSettings.saveEnabled(context, true)
        ClusterMusicSettings.savePermanent(context, true)
        val track = CarPlayNowPlaying(title = "Paused song", artist = "Artist", playing = false)
        ClusterMusicState.publish(track, null); idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(View.VISIBLE, view.visibility)
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        ClusterMusicState.publish(track.copy(artworkTransferId = 7), Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)); idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        ClusterMusicState.publish(track.copy(title = "New song"), null); idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(View.VISIBLE, view.visibility)
        assertTrue(ReflectionHelpers.getField<Boolean>(view, "captionVisible"))
        ClusterMusicSettings.saveEnabled(context, false); idle()
        assertEquals(View.GONE, view.visibility)
        ClusterMusicSettings.saveEnabled(context, true); idle()
        assertEquals(View.VISIBLE, view.visibility)
        ClusterMusicState.publish(CarPlayNowPlaying(), null); idle()
        assertEquals(View.GONE, view.visibility)
        ClusterMusicSettings.savePermanent(context, false); idle()
        ClusterMusicState.publish(track, null); idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        val replacement = ClusterMusicView(controller.get())
        controller.get().setContentView(replacement); idle()
        assertEquals(View.GONE, replacement.visibility)
        controller.pause().stop().destroy()
    }

    @Test fun sameMillisecondTrackChangesHaveDistinctRevisionAndSettingsClamp() {
        val captured = mutableListOf<ClusterMusicState.Snapshot>()
        val stop = ClusterMusicState.observe { captured.add(it) }
        ClusterMusicState.publish(CarPlayNowPlaying(title = "A"), null)
        ClusterMusicState.publish(CarPlayNowPlaying(title = "B"), null); idle()
        assertNotEquals(captured[captured.lastIndex - 1].revision, captured.last().revision)
        stop()
        ClusterMusicSettings.save(context, "x", 999)
        ClusterMusicSettings.save(context, "y", -5)
        ClusterMusicSettings.save(context, "size", 999)
        assertEquals(95, ClusterMusicSettings.x(context))
        assertEquals(5, ClusterMusicSettings.y(context))
        assertEquals(300, ClusterMusicSettings.size(context))
    }

    @Test fun rendersRealSettingsCompactFullAndRtlWithLargeFontsAndClusterCard() {
        for ((locale, width, rtl) in listOf(Triple("zh-rCN", 600, false), Triple("en", 1280, false), Triple("en", 600, true))) {
            RuntimeEnvironment.setQualifiers("$locale-w${width}dp-h960dp")
            val old = Configuration(context.resources.configuration)
            context.resources.updateConfiguration(Configuration(old).apply { fontScale = 1.5f }, context.resources.displayMetrics)
            ClusterMusicSettings.saveEnabled(context, true)
            val controller = Robolectric.buildActivity(DiPlayActivity::class.java,
                Intent(context, DiPlayActivity::class.java).putExtra("page", "settings")).setup()
            val activity = controller.get()
            activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.rgb(20, 27, 38))
                layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            }
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "clusterMusicControls",
                ReflectionHelpers.ClassParameter(LinearLayout::class.java, card))
            val px = (width * context.resources.displayMetrics.density).toInt()
            card.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            for (i in 0 until card.childCount) assertTrue(card.getChildAt(i).height > 0)
            write(card, "$locale-$width-${if (rtl) "rtl" else "ltr"}-settings")
            controller.pause().stop().destroy()
            context.resources.updateConfiguration(old, context.resources.displayMetrics)
        }
        RuntimeEnvironment.setQualifiers("zh-rCN")
        ClusterMusicSettings.savePermanent(context, true)
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val card = ClusterMusicView(controller.get())
        controller.get().setContentView(card)
        val art = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(92, 70, 164)) }
        ClusterMusicState.publish(CarPlayNowPlaying(title = "Canción de prueba", artist = "Artista de prueba"), art); idle()
        card.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, 1280, 480)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        write(card, "cluster-1280x480")
        ClusterMusicSettings.save(context, "size", 300); idle()
        write(card, "cluster-1280x480-size-300")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(View.VISIBLE, card.visibility)
        assertTrue(ReflectionHelpers.getField<Boolean>(card, "captionVisible"))
        write(card, "cluster-1280x480-cover-only")
        controller.pause().stop().destroy()
    }

    @Test fun defaultCardUsesWindowHeightAndFitsNarrowProjection() {
        val view = ClusterMusicView(context)
        view.layout(0, 0, 1280, 480)
        assertEquals(480f * .388f, view.cardLayout().card.height(), .01f)
        ClusterMusicSettings.save(context, "size", 150)
        view.layout(0, 0, 60, 200)
        assertTrue(view.cardLayout().card.width() <= 60f)
    }

    @Test fun missingCoverKeepsLastImageUntilReplacementAndDisconnectClearsIt() {
        val states = mutableListOf<ClusterMusicState.Snapshot>()
        val stop = ClusterMusicState.observe { states.add(it) }
        val art = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val nextArt = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val song = CarPlayNowPlaying(title = "Song", artist = "Artist", artworkTransferId = 7)
        ClusterMusicState.publish(song, art); idle()
        ClusterMusicState.publish(song.copy(elapsedMillis = 90_000), null); idle()
        assertSame(art, states.last().artwork)
        ClusterMusicState.publish(song.copy(title = "Next", artworkTransferId = 8), null); idle()
        assertSame(art, states.last().artwork)
        ClusterMusicState.publish(song.copy(title = "Next", artworkTransferId = 8), nextArt); idle()
        assertSame(nextArt, states.last().artwork)
        ClusterMusicState.publish(CarPlayNowPlaying(), null); idle()
        assertNull(states.last().artwork)
        stop()
    }

    @Test fun coverCrossfadeHasIntermediatePixelsAndPositionUpdatesDoNotRestartIt() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        controller.get().setContentView(view)
        ClusterMusicSettings.saveEnabled(context, true)
        ClusterMusicSettings.savePermanent(context, true)
        view.layout(0, 0, 1280, 480)
        val red = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val blue = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val song = CarPlayNowPlaying(title = "A", artworkTransferId = 7)
        ClusterMusicState.publish(song, red); idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        fun pixel(y: Int = 400): Int {
            view.layout(0, 0, 1280, 480)
            val image = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            return image.getPixel(640, y).also { image.recycle() }
        }
        assertEquals(Color.RED, pixel())
        ClusterMusicState.publish(song.copy(title = "B", artworkTransferId = 8), blue); idle()
        val start = ReflectionHelpers.getField<Long>(view, "artworkChangedAt")
        val beginning = pixel() // The first simulated display frame may already be 16 ms in.
        assertTrue(Color.red(beginning) > 230)
        assertTrue(Color.blue(beginning) < 25)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        ClusterMusicState.publish(song.copy(title = "B", artworkTransferId = 8, elapsedMillis = 200), null); idle()
        assertEquals(start, ReflectionHelpers.getField<Long>(view, "artworkChangedAt"))
        val middle = pixel()
        assertTrue(Color.red(middle) in 80..180)
        assertTrue(Color.blue(middle) in 80..180)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        assertEquals(Color.BLUE, pixel())
        assertNull(ReflectionHelpers.getField<Bitmap?>(view, "previousArtwork"))
        assertEquals(Color.BLUE, pixel(300)) // The cover is not darkened by the caption.
        val layout = view.cardLayout()
        assertTrue(layout.text.left >= layout.artwork.right)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(
            start + 7_800 - android.os.SystemClock.elapsedRealtime()))
        assertEquals(Color.BLUE, pixel(300))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(Color.BLUE, pixel(300))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals(Color.BLUE, pixel())
        controller.pause().stop().destroy()
    }

    @Test fun sizeAndPositionPersistSinglePercentStepsAndLargeCardFits() {
        ClusterMusicSettings.save(context, "size", 251)
        ClusterMusicSettings.save(context, "x", 51)
        ClusterMusicSettings.save(context, "y", 74)
        assertEquals(251, ClusterMusicSettings.size(context))
        assertEquals(51, ClusterMusicSettings.x(context))
        assertEquals(74, ClusterMusicSettings.y(context))
        ClusterMusicSettings.save(context, "size", 300)
        val view = ClusterMusicView(context)
        view.layout(0, 0, 1280, 480)
        assertEquals(480f, view.cardLayout().card.height(), .01f)
        view.layout(0, 0, 60, 200)
        assertEquals(60f, view.cardLayout().card.width(), .01f)
    }

    private fun write(view: View, name: String) {
        assertTrue(view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val directory = File("build/reports/cluster-music-ui").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
