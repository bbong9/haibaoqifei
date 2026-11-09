package com.shilapi.xcertplay

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.shilapi.xcertplay.host.R
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** Review captures use simulated Android views, not a real head unit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SealCard32ScreenshotsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var activity: DiPlayActivity? = null

    @After fun tearDown() {
        activity?.finish()
        RuntimeEnvironment.setFontScale(1f)
        AppAppearanceRuntime.resetForTest()
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
    }

    @Test @Config(qualifiers = "en-w480dp-h800dp-mdpi")
    fun englishCompact() = capture("en-compact")
    @Test @Config(qualifiers = "en-w1280dp-h800dp-mdpi")
    fun englishFull() = capture("en-full")
    @Test @Config(qualifiers = "zh-rCN-w480dp-h800dp-mdpi")
    fun chineseCompact() = capture("zh-compact")
    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-mdpi")
    fun chineseFull() = capture("zh-full")

    private fun capture(name: String) {
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        RuntimeEnvironment.setFontScale(1.3f)
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java,
            Intent(context, DiPlayActivity::class.java).putExtra("page", "settings"))
        val screen = controller.get().apply { sealEditionCheck = { true } }
        activity = screen
        controller.setup()
        for ((category, label) in listOf(SettingsCategory.CONNECTION to R.string.connection_setup,
            SettingsCategory.AUDIO to R.string.settings_car_bluetooth_audio)) {
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "openSettingsCategory",
                ReflectionHelpers.ClassParameter(SettingsCategory::class.java, category))
            val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val metrics = screen.resources.displayMetrics
            root.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
            shadowOf(Looper.getMainLooper()).idle()
            val expected = screen.getString(label)
            assertFalse("$name $category label is blank", expected.isBlank())
            val texts = descendants(root).filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue("$name $category missing $expected", texts.any { it.contains(expected) })
            assertTrue("$name $category contains a resource ID", texts.none { it.matches(Regex("0x7f[0-9a-fA-F]{6}")) })
            val scroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")
            val maxScroll = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
            val step = (scroll.height * 4 / 5).coerceAtLeast(1)
            var position = 0
            var page = 0
            while (true) {
                scroll.scrollTo(0, position)
                shadowOf(Looper.getMainLooper()).idle()
                writeImage(root, scroll, "$name-${category.name.lowercase()}-${page.toString().padStart(2, '0')}.png")
                if (position == maxScroll) break
                position = (position + step).coerceAtMost(maxScroll)
                page++
            }
        }
        controller.pause().stop().destroy()
        activity = null
    }

    private fun writeImage(view: View, scroll: ScrollView, name: String) {
        assertTrue("$name dimensions", view.width > 0 && view.height > 0)
        val base = File(requireNotNull(System.getProperty("user.dir")))
        val project = if (base.name == "common") base.parentFile else base
        val output = File(project, "build/seal-card32/$name")
        requireNotNull(output.parentFile).mkdirs()
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val background = view.background
            if (view === scroll) {
                background?.setBounds(0, 0, view.width, view.height)
                background?.draw(canvas)
                view.background = null
                canvas.translate(0f, -scroll.scrollY.toFloat())
            }
            try { view.draw(canvas) } finally { if (view === scroll) view.background = background }
            output.outputStream().use { assertTrue(name, bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
