package com.shilapi.xcertplay

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import java.io.File
import java.time.Duration
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.After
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
@Config(sdk = [29], qualifiers = "en", manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterNextLyricViewTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun publish(info: CarPlayNowPlaying, artwork: Bitmap? = null) {
        ClusterMusicState.publish(info, artwork)
        idle()
    }
    private fun size(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 720)
    }

    @Before fun reset() {
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        publish(CarPlayNowPlaying())
    }

    @After fun clear() {
        ClusterCardDiagnostics.listener = null
        publish(CarPlayNowPlaying())
    }

    @Test fun bothIntroConventionsKeepProgressWhenTheFirstLyricArrives() {
        var snapshot = ClusterMusicState.Snapshot()
        val stop = ClusterMusicState.observe { snapshot = it }
        try {
            for (introArtist in listOf("Singer", "Song · Singer")) {
                publish(CarPlayNowPlaying())
                val intro = CarPlayNowPlaying(title = "Song", artist = introArtist, album = "Album",
                    sourceApp = "Player", artworkTransferId = 7, durationMillis = 180_000,
                    elapsedMillis = 30_000, playing = true)
                publish(intro)
                val revision = snapshot.lyrics.trackRevision
                advance(2_000)
                val before = requireNotNull(snapshot.positionMillis(SystemClock.elapsedRealtime()))
                val first = intro.copy(title = "A ‖ B", artist = "Song · Singer")
                publish(first)
                assertEquals(revision, snapshot.lyrics.trackRevision)
                assertTrue(requireNotNull(snapshot.positionMillis(SystemClock.elapsedRealtime())) >= before)
                assertTrue(requireNotNull(snapshot.positionMillis(SystemClock.elapsedRealtime())) >= 32_000)
                publish(first.copy(title = "B ‖ C", elapsedMillis = 43_000))
                assertEquals(43_000L, snapshot.positionMillis(snapshot.elapsedAt))
                publish(first.copy(title = "C", elapsedMillis = 44_000))
                assertEquals(44_000L, snapshot.positionMillis(snapshot.elapsedAt))
                assertEquals(revision, snapshot.lyrics.trackRevision)
                publish(first.copy(title = "Other song", album = "Other album", elapsedMillis = 44_000))
                assertEquals(0L, snapshot.positionMillis(snapshot.elapsedAt))
            }
        } finally { stop() }
    }

    @Test fun layoutDropsNextThenInformationAndAlwaysKeepsTheMainLines() {
        val view = ClusterMusicView(context)
        size(view)
        val main = "First line\nSecond line\nThird line"
        for (hasProgress in listOf(false, true)) for (night in listOf(false, true)) {
            val info = CarPlayNowPlaying(durationMillis = if (hasProgress) 180_000 else null,
                elapsedMillis = if (hasProgress) 30_000 else null)
            ReflectionHelpers.setField(view, "snapshot", ClusterMusicState.Snapshot(info = info,
                elapsedPosition = info.elapsedMillis))
            val geometry = view.cardLayout()
            val tall = RectF(geometry.text.left, 0f, geometry.text.right, 2_000f)
            val palette = ClusterCardPalette.of(night)
            fun layout(bounds: RectF, next: String? = "Next line", detail: String? = "Song · Singer") =
                view.layoutText(bounds, geometry.card.height(), main, null, detail, true, palette, 1f, true, next)
            val full = layout(tall)
            assertEquals(3, full.main.lineCount)
            assertNull(full.previous)
            assertTrue(requireNotNull(full.next).top >= full.mainTop + full.main.height)
            assertTrue(requireNotNull(full.detail).top >= requireNotNull(full.next).top + requireNotNull(full.next).height)
            assertEquals(palette.previousLyric, requireNotNull(full.next).paint.color)
            assertEquals(palette.previousLyricAlpha, requireNotNull(full.next).paint.alpha)
            val gap = geometry.card.height() * .03f
            val noNext = layout(RectF(tall.left, 0f, tall.right,
                full.main.height + requireNotNull(full.detail).height + gap + .1f))
            assertNull(noNext.next)
            assertNotNull(noNext.detail)
            assertEquals(3, noNext.main.lineCount)
            val mainOnly = layout(RectF(tall.left, 0f, tall.right, full.main.height + .1f))
            assertNull(mainOnly.next)
            assertNull(mainOnly.detail)
            assertEquals(3, mainOnly.main.lineCount)
            val smaller = layout(RectF(tall.left, 0f, tall.right, full.main.height - 5f))
            assertEquals(3, smaller.main.lineCount)
            assertTrue(smaller.main.paint.textSize < full.main.paint.textSize)
            val actual = layout(geometry.text)
            assertEquals(3, actual.main.lineCount)
            assertTrue(actual.mainTop + actual.main.height <= geometry.text.bottom + .1f)
            geometry.progressRow?.let { assertTrue(geometry.text.bottom <= it.top) }
            val longNext = layout(tall, "A long upcoming lyric that must be shortened on this single line")
            assertTrue(requireNotNull(longNext.next).text.endsWith("…"))
            val noOtherLines = layout(tall, next = null, detail = null)
            assertNull(noOtherLines.next)
            assertNull(noOtherLines.detail)
            assertEquals(3, noOtherLines.main.lineCount)
        }
    }

    @Test fun qqLayoutStillPutsPreviousBeforeCurrentAndInformation() {
        val view = ClusterMusicView(context)
        size(view)
        val bounds = RectF(0f, 0f, 300f, 300f)
        val layout = view.layoutText(bounds, 280f, "Current", "Previous", "Singer", true,
            ClusterCardPalette.of(false), 1f)
        assertNull(layout.next)
        assertTrue(requireNotNull(layout.previous).top + requireNotNull(layout.previous).height <= layout.mainTop)
        assertTrue(requireNotNull(layout.detail).top >= layout.mainTop + layout.main.height)
    }

    @Test fun measuringAnUnattachedViewDoesNotRetainItInDiagnostics() {
        val view = ClusterMusicView(context)
        size(view)
        val views = ReflectionHelpers.getField<Map<Any, *>>(ClusterCardDiagnostics, "views")
        assertFalse(views.containsKey(view))
    }

    @Test fun sourceAndVisibleLyricCountAreReportedWithoutMediaText() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        val events = mutableListOf<String>()
        ClusterCardDiagnostics.listener = { events += it }
        try {
            controller.get().setContentView(view)
            size(view)
            ClusterMusicSettings.saveEnabled(context, true)
            ClusterMusicSettings.savePermanent(context, true)
            val song = CarPlayNowPlaying(title = "PrivateSong", artist = "PrivateArtist", album = "PrivateAlbum")
            publish(song)
            assertTrue(ClusterCardDiagnostics.musicReport().contains("lyricSource=none"))
            val first = song.copy(title = "PrivateCurrent ‖ PrivateNext", artist = "PrivateSong · PrivateArtist")
            publish(first)
            assertTrue(ClusterCardDiagnostics.musicReport().contains("lyricSource=delimiter"))
            assertTrue(ClusterCardDiagnostics.report().contains("lyricLines=2"))
            publish(first.copy(title = "PrivateLast"))
            assertTrue(ClusterCardDiagnostics.report().contains("lyricLines=1"))
            publish(CarPlayNowPlaying())
            publish(song)
            publish(song.copy(title = "PrivateQQFirst"))
            publish(song.copy(title = "PrivateQQSecond"))
            assertTrue(ClusterCardDiagnostics.musicReport().contains("lyricSource=detected"))
            assertTrue(ClusterCardDiagnostics.report().contains("lyricLines=2"))
            for (event in events + ClusterCardDiagnostics.summary()) {
                assertFalse(event, event.contains("Private"))
                assertEquals(event, DiagnosticRedactor.redact(event))
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun expiredCoverReopensForTheFirstLineAndCrossfadesLaterLines() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = ClusterMusicView(controller.get())
        try {
            controller.get().setContentView(view)
            size(view)
            ClusterMusicSettings.saveEnabled(context, true)
            ClusterMusicSettings.saveTemporarySeconds(context, 3)
            val song = CarPlayNowPlaying(title = "Song", artist = "Singer", album = "Album")
            publish(song)
            val deadline = ReflectionHelpers.getField<Long>(view, "visibleUntil")
            advance(3_100)
            assertEquals(View.GONE, view.visibility)
            val first = song.copy(title = "First ‖ Second", artist = "Song · Singer")
            publish(first)
            assertEquals(View.VISIBLE, view.visibility)
            assertEquals(deadline, ReflectionHelpers.getField<Long>(view, "visibleUntil"))
            advance(500)
            publish(first.copy(title = "Second ‖ Third"))
            assertEquals("First", ReflectionHelpers.getField<String>(view, "previousLyric"))
            val previous = ReflectionHelpers.getField<ClusterLyricState>(view, "previousLyricState")
            assertEquals("Second", previous.next)
            advance(200)
            val started = ReflectionHelpers.getField<Long>(view, "textChangedAt")
            assertTrue(ClusterMusicView.progress(SystemClock.elapsedRealtime(), started) in .4f.. .6f)
            advance(250)
            val frame = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
            try { view.draw(Canvas(frame)) } finally { frame.recycle() }
            assertNull(ReflectionHelpers.getField<String?>(view, "previousLyric"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun screenshotsShowBothLanguagesThemesProgressAndQqRegression() {
        val directory = File("../build/seal-card33")
        assertTrue(directory.isDirectory || directory.mkdirs())
        for (language in listOf("en", "zh-rCN")) {
            val chinese = language == "zh-rCN"
            val cases = listOf(
                Capture("one-day-progress", false, true, if (chinese) "星光照亮归途" else "Driving home", false, 1),
                Capture("three-night-progress", true, true, if (chinese) "夜色慢慢落下\n风从远方吹来\n我们继续向前" else "Night falls\nThe wind returns\nWe carry on", false, 3),
                Capture("three-day-no-progress", false, false, if (chinese) "夜色慢慢落下\n风从远方吹来\n我们继续向前" else "Night falls\nThe wind returns\nWe carry on", false, 3),
                Capture("last-night-no-progress", true, false, if (chinese) "最后一句歌词" else "The final line", true, 1),
                Capture("qq-day-progress", false, true, if (chinese) "熟悉的旋律" else "A familiar song", false, 1, qq = true),
            )
            RuntimeEnvironment.setQualifiers(language)
            for (case in cases) {
                publish(CarPlayNowPlaying())
                val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
                val view = ClusterMusicView(controller.get())
                val art = artwork()
                try {
                    controller.get().setContentView(view)
                    size(view)
                    view.setNightMode(case.night)
                    ClusterMusicSettings.saveEnabled(context, true)
                    ClusterMusicSettings.savePermanent(context, true)
                    val artist = if (chinese) "歌曲 · 歌手" else "Song · Singer"
                    val upcoming = if (chinese) "下一句随风而来" else "The road ahead"
                    val song = CarPlayNowPlaying(title = if (chinese) "歌曲" else "Song",
                        artist = if (case.qq) artist else "Singer", album = "Album", artworkTransferId = 7,
                        durationMillis = if (case.progress) 221_000 else null,
                        elapsedMillis = if (case.progress) 84_000 else null)
                    publish(song, art)
                    if (case.qq) {
                        publish(song.copy(title = if (chinese) "上一句歌词" else "Previous lyric"), art)
                        publish(song.copy(title = case.current), art)
                    } else {
                        val first = song.copy(title = if (case.last) "Before ‖ Last" else "${case.current} ‖ $upcoming",
                            artist = artist)
                        publish(first, art)
                        if (case.last) publish(first.copy(title = case.current), art)
                    }
                    advance(500)
                    size(view)
                    val state = ReflectionHelpers.getField<ClusterMusicState.Snapshot>(view, "snapshot")
                    val geometry = view.cardLayout()
                    val text = view.layoutText(geometry.text, geometry.card.height(), state.lyrics.current.orEmpty(),
                        if (state.lyrics.delimiterMode) null else state.lyrics.previous,
                        state.lyrics.information(state.info), true, ClusterCardPalette.of(case.night), 1f,
                        case.progress || state.lyrics.delimiterMode, state.lyrics.next)
                    assertEquals("${language}-${case.name}", case.lines, text.main.lineCount)
                    assertEquals(0, text.main.getEllipsisCount(text.main.lineCount - 1))
                    if (case.qq) assertNotNull(text.previous)
                    else if (!case.last) assertNotNull("${language}-${case.name}", text.next)
                    if (case.last) assertNull(text.next)
                    val frame = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
                    frame.eraseColor(Color.rgb(33, 38, 41))
                    view.draw(Canvas(frame))
                    val card = view.cardLayout().card
                    val left = (floor(card.left).toInt() - 10).coerceAtLeast(0)
                    val top = (floor(card.top).toInt() - 10).coerceAtLeast(0)
                    val right = (ceil(card.right).toInt() + 10).coerceAtMost(frame.width)
                    val bottom = (ceil(card.bottom).toInt() + 10).coerceAtMost(frame.height)
                    val crop = Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
                    File(directory, "${language}-${case.name}.png").outputStream().use {
                        assertTrue(crop.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    crop.recycle()
                    frame.recycle()
                } finally {
                    controller.pause().stop().destroy()
                    publish(CarPlayNowPlaying())
                    art.recycle()
                }
            }
        }
    }

    private data class Capture(val name: String, val night: Boolean, val progress: Boolean,
        val current: String, val last: Boolean, val lines: Int, val qq: Boolean = false)

    private fun artwork(): Bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
        val canvas = Canvas(this)
        canvas.drawColor(Color.rgb(26, 99, 110))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(242, 194, 120) }
        canvas.drawCircle(64f, 54f, 31f, paint)
        paint.color = Color.rgb(31, 48, 70)
        canvas.drawRect(0f, 82f, 128f, 128f, paint)
    }
}
