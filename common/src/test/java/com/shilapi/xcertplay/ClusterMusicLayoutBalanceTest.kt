package com.shilapi.xcertplay

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.text.TextPaint
import android.view.View
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import java.io.File
import java.time.Duration
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
@Config(sdk = [29], qualifiers = "zh-rCN", manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterMusicLayoutBalanceTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun idle() { shadowOf(Looper.getMainLooper()).idle() }
    private fun advance(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
    private fun publish(info: CarPlayNowPlaying, artwork: Bitmap? = null) {
        ClusterMusicState.publish(info, artwork); idle()
    }

    @Before fun reset() {
        context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
        publish(CarPlayNowPlaying())
    }

    @After fun clear() { publish(CarPlayNowPlaying()) }

    @Test fun fourSideMarginsInnerGapsAlignmentAndCornerRadiiAreBalanced() {
        val view = ClusterMusicView(context)
        val withProgress = CarPlayNowPlaying(title = "指纹", artist = "杜宣达",
            durationMillis = 240_000, elapsedMillis = 202_000)
        for ((width, height) in listOf(1920 to 720, 1280 to 480)) {
            size(view, width, height)
            for (percent in listOf(50, 100, 200, 300)) {
                ClusterMusicSettings.save(context, "size", percent)
                setSnapshot(view, withProgress)
                val layout = view.cardLayout()
                val h = layout.card.height()
                val expectedPad = h * ClusterMusicView.CARD_PADDING
                val expectedGap = h * ClusterMusicView.TEXT_GAP
                val row = requireNotNull(layout.progressRow)
                val label = "${width}x$height size=$percent"

                // Four outer margins equal 0.070f * H
                assertEquals(label, expectedPad, layout.artwork.top - layout.card.top, .01f)
                assertEquals(label, expectedPad, layout.text.top - layout.card.top, .01f)
                assertEquals(label, expectedPad, layout.card.bottom - row.bottom, .01f)
                assertEquals(label, expectedPad, layout.artwork.left - layout.card.left, .01f)
                assertEquals(label, expectedPad, row.left - layout.card.left, .01f)
                assertEquals(label, expectedPad, layout.card.right - layout.text.right, .01f)
                assertEquals(label, expectedPad, layout.card.right - row.right, .01f)

                // Symmetric inner gaps equal 0.055f * H
                val textGap = layout.text.left - layout.artwork.right
                val rowGap = row.top - layout.artwork.bottom
                assertEquals(label, expectedGap, textGap, .01f)
                assertEquals(label, expectedGap, rowGap, .01f)
                assertEquals(label, textGap, rowGap, .01f)

                // Artwork and text vertically aligned
                assertEquals(label, layout.artwork.top, layout.text.top, .01f)
                assertEquals(label, layout.artwork.bottom, layout.text.bottom, .01f)
                assertEquals(label, layout.artwork.centerY(), layout.text.centerY(), .01f)

                // Concentric outer/inner corner radii
                val cardRadius = h * ClusterMusicView.CARD_CORNER_FRACTION
                val artworkRadius = h * ClusterMusicView.ARTWORK_CORNER_FRACTION
                assertTrue(label, artworkRadius > 0f && artworkRadius < cardRadius)
            }
        }
    }

    @Test fun absentProgressKeepsArtworkCenteredAndSymmetricMargins() {
        val view = ClusterMusicView(context)
        val noProgress = CarPlayNowPlaying(title = "指纹", artist = "杜宣达")
        val withProgress = noProgress.copy(durationMillis = 240_000, elapsedMillis = 202_000)
        size(view, 1920, 720)
        for (percent in listOf(50, 100, 200, 300)) {
            ClusterMusicSettings.save(context, "size", percent)
            setSnapshot(view, noProgress)
            val without = view.cardLayout()
            val h = without.card.height()
            val pad = h * ClusterMusicView.CARD_PADDING
            val gap = h * ClusterMusicView.TEXT_GAP
            assertNull(without.progressRow)
            assertEquals(without.card.centerY(), without.artwork.centerY(), .01f)
            assertEquals(without.artwork.top - without.card.top,
                without.card.bottom - without.artwork.bottom, .01f)
            assertEquals(pad, without.artwork.left - without.card.left, .01f)
            assertEquals(pad, without.text.top - without.card.top, .01f)
            assertEquals(pad, without.card.bottom - without.text.bottom, .01f)
            assertEquals(pad, without.card.right - without.text.right, .01f)
            assertEquals(gap, without.text.left - without.artwork.right, .01f)

            setSnapshot(view, withProgress)
            val with = view.cardLayout()
            assertEquals(without.card, with.card)
            assertEquals(without.artwork.width(), with.artwork.width(), .01f)
            assertEquals(without.artwork.height(), with.artwork.height(), .01f)
            assertEquals(without.text.width(), with.text.width(), .01f)
        }
    }

    @Test fun fiftyPercentProgressTextStaysInsideVerticalClipWithoutClipping() {
        val view = ClusterMusicView(context)
        size(view, 1920, 720)
        ClusterMusicSettings.save(context, "size", 50)
        setSnapshot(view, CarPlayNowPlaying(title = "指纹", artist = "杜宣达",
            durationMillis = 240_000, elapsedMillis = 202_000))
        val layout = view.cardLayout()
        val row = requireNotNull(layout.progressRow)
        val progress = view.progressLayout(row, layout.card.height(), 240_000)
        val progressPaint = ReflectionHelpers.getField<TextPaint>(view, "progressTextPaint")
        val baseline = row.centerY() - (progressPaint.ascent() + progressPaint.descent()) / 2f
        val textTop = baseline + progressPaint.ascent()
        val textBottom = baseline + progressPaint.descent()
        assertTrue("textTop=$textTop < artwork.bottom=${layout.artwork.bottom}",
            textTop >= layout.artwork.bottom)
        assertTrue("textBottom=$textBottom > card.bottom=${layout.card.bottom}",
            textBottom <= layout.card.bottom)
        assertTrue(progress.bar.top >= layout.artwork.bottom && progress.bar.bottom <= layout.card.bottom)
    }

    @Test fun screenshotsCoverXiyueCoverAndQqScenarios() {
        val directory = File("../build/seal-card38")
        assertTrue(directory.isDirectory || directory.mkdirs())
        val cases = listOf(
            Scenario("xiyue-2line-day", night = false, progress = true, mode = Mode.XIYUE,
                current = "爱过几番 恨过几轮", next = "越仔细越疼",
                title = "指纹", artist = "杜宣达", detail = "指纹 · 杜宣达",
                durationMillis = 240_000L, elapsedMillis = 202_000L, expectedLines = null),
            Scenario("xiyue-2line-night", night = true, progress = true, mode = Mode.XIYUE,
                current = "爱过几番 恨过几轮", next = "越仔细越疼",
                title = "指纹", artist = "杜宣达", detail = "指纹 · 杜宣达",
                durationMillis = 240_000L, elapsedMillis = 202_000L, expectedLines = null),
            Scenario("xiyue-3line-day", night = false, progress = true, mode = Mode.XIYUE,
                current = "夜色慢慢落下\n风从远方吹来\n我们继续向前", next = "下一句随风而来",
                title = "指纹", artist = "杜宣达", detail = "指纹 · 杜宣达",
                durationMillis = 240_000L, elapsedMillis = 120_000L, expectedLines = 3),
            Scenario("cover-day-progress", night = false, progress = true, mode = Mode.COVER,
                current = null, next = null,
                title = "指纹", artist = "杜宣达", detail = null,
                durationMillis = 240_000L, elapsedMillis = 202_000L, expectedLines = null),
            Scenario("cover-day-no-progress", night = false, progress = false, mode = Mode.COVER,
                current = null, next = null,
                title = "指纹", artist = "杜宣达", detail = null,
                durationMillis = null, elapsedMillis = null, expectedLines = null),
            Scenario("qq-lyric-night-progress", night = true, progress = true, mode = Mode.QQ,
                current = "我面无表情 看孤独的风景", next = null,
                title = "夜曲", artist = "周杰伦", detail = null,
                durationMillis = 226_000L, elapsedMillis = 95_000L, expectedLines = null,
                previous = "一群嗜血的蚂蚁 被腐肉所吸引"),
        )
        for (scenario in cases) {
            publish(CarPlayNowPlaying())
            val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
            val view = ClusterMusicView(controller.get())
            val art = artwork()
            try {
                controller.get().setContentView(view)
                size(view, 1920, 720)
                view.setNightMode(scenario.night)
                ClusterMusicSettings.saveEnabled(context, true)
                ClusterMusicSettings.savePermanent(context, true)
                val base = CarPlayNowPlaying(
                    title = scenario.title,
                    artist = scenario.artist,
                    album = scenario.title,
                    artworkTransferId = 7,
                    durationMillis = scenario.durationMillis,
                    elapsedMillis = scenario.elapsedMillis,
                )
                publish(base, art)
                when (scenario.mode) {
                    Mode.COVER -> Unit
                    Mode.XIYUE -> {
                        val combined = "${requireNotNull(scenario.current)} ‖ ${requireNotNull(scenario.next)}"
                        publish(base.copy(title = combined, artist = requireNotNull(scenario.detail)), art)
                    }
                    Mode.QQ -> {
                        publish(base.copy(title = requireNotNull(scenario.previous)), art)
                        publish(base.copy(title = requireNotNull(scenario.current)), art)
                    }
                }
                advance(500)
                size(view, 1920, 720)
                val state = ReflectionHelpers.getField<ClusterMusicState.Snapshot>(view, "snapshot")
                val geometry = view.cardLayout()
                if (scenario.progress) assertNotNull(scenario.name, geometry.progressRow)
                else assertNull(scenario.name, geometry.progressRow)
                if (scenario.mode != Mode.COVER) {
                    val text = view.layoutText(geometry.text, geometry.card.height(),
                        state.lyrics.current.orEmpty(),
                        if (state.lyrics.delimiterMode) null else state.lyrics.previous,
                        state.lyrics.information(state.info), true,
                        ClusterCardPalette.of(scenario.night), 1f,
                        scenario.progress || state.lyrics.delimiterMode, state.lyrics.next)
                    scenario.expectedLines?.let { assertEquals(scenario.name, it, text.main.lineCount) }
                    assertEquals(scenario.name, 0, text.main.getEllipsisCount(text.main.lineCount - 1))
                    if (scenario.mode == Mode.XIYUE) assertNotNull(scenario.name, text.next)
                    if (scenario.mode == Mode.QQ) assertNotNull(scenario.name, text.previous)
                    assertNotNull(scenario.name, text.detail)
                }
                val frame = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
                frame.eraseColor(if (scenario.night) Color.rgb(18, 22, 26) else Color.rgb(33, 38, 41))
                view.draw(Canvas(frame))
                val card = geometry.card
                val left = (floor(card.left).toInt() - 10).coerceAtLeast(0)
                val top = (floor(card.top).toInt() - 10).coerceAtLeast(0)
                val right = (ceil(card.right).toInt() + 10).coerceAtMost(frame.width)
                val bottom = (ceil(card.bottom).toInt() + 10).coerceAtMost(frame.height)
                val crop = Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
                File(directory, "${scenario.name}.png").outputStream().use {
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

    private enum class Mode { COVER, XIYUE, QQ }

    private data class Scenario(
        val name: String,
        val night: Boolean,
        val progress: Boolean,
        val mode: Mode,
        val current: String?,
        val next: String?,
        val title: String,
        val artist: String,
        val detail: String?,
        val durationMillis: Long?,
        val elapsedMillis: Long?,
        val expectedLines: Int?,
        val previous: String? = null,
    )

    private fun size(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
    }

    private fun setSnapshot(view: ClusterMusicView, info: CarPlayNowPlaying) {
        ReflectionHelpers.setField(view, "snapshot", ClusterMusicState.Snapshot(info = info,
            elapsedPosition = info.elapsedMillis))
    }

    private fun artwork(): Bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
        val canvas = Canvas(this)
        canvas.drawColor(Color.rgb(26, 99, 110))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(242, 194, 120) }
        canvas.drawCircle(64f, 54f, 31f, paint)
        paint.color = Color.rgb(31, 48, 70)
        canvas.drawRect(0f, 82f, 128f, 128f, paint)
    }
}
