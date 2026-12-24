package com.xiyunmn.cwmhook.core.glass

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.RadioGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/** Native Skia compiles/rasterizes the real programs; device rendering has a separate acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassLensShaderTest {
    @Test
    fun idleCapsuleStaysInsideEachVisibleSlotAfterClickAndRelease() {
        val density = 4f
        val bar = GlassBarMotion(density)
        for (count in 2..5) for (height in listOf(192, 232, 272)) for (scale in listOf(0.75f, 1f, 1.15f, 1.25f)) {
            val slot = 1296f / count
            bar.configure(1296, height, true, true, 1f, scale, 0.6f)
            bar.setSelectionTravelRange(slot / 2, 1296 - slot / 2)
            bar.setSelection(0f, 0f, slot, height.toFloat())
            repeat(180) { bar.advance(1f / 60f) }
            val first = bar.selectionRect
            assertTrue(first.left >= 7.99f && first.top >= 7.99f)
            if (height == 232 && scale == 1f) assertEquals(210f, first.height(), 0.01f)
            assertTrue(bar.beginSelectionDrag(slot / 2, 0L))
            bar.moveSelectionDrag(1296f, 120L)
            bar.setSelection(1296 - slot, 0f, 1296f, height.toFloat())
            bar.releaseSelectionDrag()
            repeat(180) { bar.advance(1f / 60f) }
            assertEquals(1f, bar.scaleX, 0.001f)
            assertEquals(1f, bar.scaleY, 0.001f)
            val last = bar.selectionRect
            assertTrue(last.right <= 1288.01f && last.bottom <= height - 7.99f)
            assertTrue(bar.hitSelection(last.centerX(), last.centerY()))
            assertFalse(bar.hitSelection(1295f, last.centerY()))
        }
        bar.close()
    }

    @Test
    fun mainLayersUseOneFrameClockAndReleaseThePressOnSuspension() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val source = View(activity)
        val tabs = RadioGroup(activity)
        val glass = GlassBackdropView(activity, source, tabs) { throw AssertionError(it) }
        try {
            val front: View = requireNotNull(glass.foreground)
            glass.configure(320, 60, GlassEffectsSpec(tilt = false), false)
            root.addView(source, 320, 480)
            root.addView(glass, 320 + 2 * glass.halo, 60 + 2 * glass.halo)
            root.addView(tabs, 320, 60)
            root.addView(front, 320 + 2 * glass.halo, 60 + 2 * glass.halo)
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            glass.motion.setSelection(4f, 4f, 76f, 56f)
            val location = IntArray(2)
            tabs.getLocationOnScreen(location)
            glass.observeTouch(MotionEvent.ACTION_DOWN, location[0] + 40f, location[1] + 30f)
            assertTrue(glass.motion.running)
            main.idleFor(Duration.ofMillis(250))
            assertTrue(glass.motion.progress > 0.9f)
            glass.dispatchWindowFocusChanged(false)
            assertFalse(glass.motion.running)
            assertEquals(0f, glass.motion.progress, 0f)
            glass.dispatchWindowFocusChanged(true)
            val positions = mutableListOf<Float>()
            glass.onSelectionPositionChanged = { positions += requireNotNull(glass.selectionCenterX) }
            glass.motion.setSelection(244f, 4f, 316f, 56f)
            assertTrue("Selection should start on focus gain", glass.motion.running)
            main.idleFor(Duration.ofMillis(150))
            assertTrue("Expected intermediate selection positions, got $positions", positions.any { it in 41f..279f })
            glass.close()
            assertFalse(glass.motion.running)
            assertNull(glass.motion.onChanged)
        } finally {
            glass.close()
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [28])
    fun olderAndroidUsesOneTranslucentLayerAndRetainsSelectionGeometry() {
        val context = RuntimeEnvironment.getApplication()
        val tabs = RadioGroup(context)
        GlassBackdropView(context, View(context), tabs) { throw AssertionError(it) }.use { glass ->
            glass.configure(320, 60, GlassEffectsSpec(), false)
            glass.motion.setSelection(4f, 4f, 76f, 56f)
            assertEquals(40f, requireNotNull(glass.selectionCenterX), 0.001f)
            assertNull(glass.foreground)
            val image = Bitmap.createBitmap(320 + 2 * glass.halo, 60 + 2 * glass.halo, Bitmap.Config.ARGB_8888)
            glass.layout(0, 0, image.width, image.height)
            fun backgroundAlpha(opacity: Float, night: Boolean): Int {
                glass.configure(320, 60, GlassEffectsSpec(surfaceOpacity = opacity), night)
                image.eraseColor(Color.TRANSPARENT)
                glass.draw(Canvas(image))
                return Color.alpha(image.getPixel(glass.halo + 160, glass.halo + 30))
            }
            assertEquals(0xD9, backgroundAlpha(0.5f, false))
            assertEquals(0xD9, backgroundAlpha(0.5f, true))
            assertEquals(0, backgroundAlpha(0f, false))
            assertEquals(0x1A, Color.alpha(image.getPixel(glass.halo + 40, glass.halo + 30)))
            assertEquals(255, backgroundAlpha(1f, true))
            image.recycle()
        }
    }

    private fun canvas(bitmap: Bitmap): Canvas = Canvas(bitmap).also {
        ReflectionHelpers.callInstanceMethod<Unit>(
            it, "setHwFeaturesInSwModeEnabled", ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
    }

    @Test
    fun lensPreservesItsCenterRefractsTheRimAndClipsAtTheFinalOutline() {
        val width = 224
        val height = 124
        val background = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) for (x in 0 until width) {
            background.setPixel(x, y, if (x / 3 % 2 == 0) Color.RED else Color.BLUE)
        }
        val shader = RuntimeShader(GLASS_LENS_AGSL)
        shader.setInputShader("content", BitmapShader(background, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        shader.setFloatUniform("size", 160f, 60f)
        shader.setFloatUniform("offset", -32f, -32f)
        shader.setFloatUniform("radius", 30f)
        shader.setFloatUniform("bevel", 24f)
        shader.setFloatUniform("depth", 0f)
        shader.setFloatUniform("dispersion", 0f)
        shader.setFloatUniform("sampleLo", 0.5f, 0.5f)
        shader.setFloatUniform("sampleHi", width - 0.5f, height - 0.5f)
        val outline = Path().apply { addRoundRect(32f, 32f, 192f, 92f, 30f, 30f, Path.Direction.CW) }
        fun render(amount: Float): Bitmap {
            shader.setFloatUniform("refraction", amount)
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                canvas(bitmap).apply {
                    clipPath(outline)
                    drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply { this.shader = shader })
                }
            }
        }
        val flat = render(0f)
        val lens = render(-24f)
        assertEquals(0, Color.alpha(lens.getPixel(0, 0)))
        assertEquals(background.getPixel(112, 62), lens.getPixel(112, 62))
        assertTrue((34..42).any { x -> flat.getPixel(x, 62) != lens.getPixel(x, 62) })
        shader.setFloatUniform("depth", 1f)
        shader.setFloatUniform("dispersion", 0.5f)
        shader.setFloatUniform("bevel", 10f)
        val pressed = render(-14f)
        assertEquals(background.getPixel(112, 62), pressed.getPixel(112, 62))
        assertTrue((34..44).all { x -> Color.alpha(pressed.getPixel(x, 62)) >= 250 })
        assertTrue((40..55).any { x -> lens.getPixel(x, 47) != pressed.getPixel(x, 47) })
        listOf(background, flat, lens, pressed).forEach(Bitmap::recycle)
    }

    @Test
    fun interactiveBloomIsPremultipliedAndNeverTurnsItsTwelvePercentPeakOpaque() {
        val shader = RuntimeShader(GLASS_BLOOM_AGSL)
        shader.setFloatUniform("alpha", 0.12f)
        shader.setFloatUniform("radius", 30f)
        shader.setFloatUniform("position", 50f, 50f)
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        canvas(bitmap).drawRect(0f, 0f, 100f, 100f, Paint().apply { this.shader = shader })
        assertTrue(Color.alpha(bitmap.getPixel(50, 50)) in 29..32)
        assertEquals(0, Color.alpha(bitmap.getPixel(0, 0)))
        bitmap.recycle()
    }

    @Test
    fun specularShaderHasFiniteOutputAtStraightEdgesAndCapsuleCenters() {
        val shader = RuntimeShader(GlassLighting.SHADER)
        shader.setFloatUniform("halfView", 80f, 30f)
        shader.setFloatUniform("halfViewFloor", 80f, 30f)
        shader.setFloatUniform("radius", 30f)
        shader.setFloatUniform("strokeWidth", 1f)
        shader.setFloatUniform("innerBlurRadius", 2f)
        shader.setFloatUniform("highlightAlpha", 0.75f)
        shader.setFloatUniform("pressPosition", 80f, 0f)
        shader.setFloatUniform("pressProgress", 0.5f)
        shader.setFloatUniform("lightDir1", 0.7f, -0.7f, -0.05f)
        shader.setFloatUniform("lightDir2", 0f, 0.2f, -0.98f)
        val bitmap = Bitmap.createBitmap(160, 60, Bitmap.Config.ARGB_8888)
        canvas(bitmap).drawRect(0f, 0f, 160f, 60f, Paint().apply { this.shader = shader })
        assertEquals(0, Color.alpha(bitmap.getPixel(80, 30)))
        assertTrue((1..3).any { y -> Color.alpha(bitmap.getPixel(80, y)) > 0 })
        bitmap.recycle()
    }

    @Test
    fun tabRimFollowsTheLightAndSelectedIconRetainsWhiteDetails() {
        val rim = RuntimeShader(TAB_GLASS_RIM_AGSL)
        rim.setFloatUniform("size", 160f, 60f)
        rim.setFloatUniform("strokeWidth", 1f)
        rim.setFloatUniform("blurRadius", 0.5f)
        rim.setFloatUniform("direction", 0f, 1f)
        rim.setFloatUniform("alpha", 0.5f)
        val bitmap = Bitmap.createBitmap(160, 60, Bitmap.Config.ARGB_8888)
        canvas(bitmap).drawPaint(Paint().apply { shader = rim })
        assertTrue(Color.alpha(bitmap.getPixel(80, 0)) > 0)
        assertEquals(0, Color.alpha(bitmap.getPixel(80, 30)))
        assertTrue(Color.alpha(bitmap.getPixel(0, 30)) < Color.alpha(bitmap.getPixel(80, 0)))

        val icon = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
        icon.setPixel(0, 0, Color.RED)
        icon.setPixel(1, 0, Color.WHITE)
        val ink = RuntimeShader(GLASS_TAB_INK_AGSL)
        ink.setInputShader("content", BitmapShader(icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        ink.setColorUniform("inkColor", Color.BLUE)
        ink.setColorUniform("brandColor", Color.RED)
        ink.setFloatUniform("origin", 0f, 0f)
        ink.setFloatUniform("selectedBounds", 0f, 0f, 2f, 1f)
        ink.setFloatUniform("night", 0f)
        canvas(bitmap).drawPaint(Paint().apply { shader = ink })
        assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
        assertEquals(Color.WHITE, bitmap.getPixel(1, 0))
        icon.recycle()
        bitmap.recycle()
    }
}
