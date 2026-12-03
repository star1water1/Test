package com.novelcharacter.app.ui.character

import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.util.color.ColorHarmony
import com.novelcharacter.app.util.color.ColorSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class ColorWheelViewTest {
    /** 설계 10-4-a v0.22 — 밝기 막대에 손만 댔다 떼면 고르기가 아니다(맞추기 끝 처리도 오지 않는다). */
    @Test
    fun touchingBrightnessWithoutChangeDoesNotPick() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val wheel = ColorWheelView(instrumentation.targetContext)
            wheel.showColor(0x2E5A9C, false)
            val picks = ArrayList<Boolean>()
            wheel.onPick = { _, finished -> picks.add(finished) }

            wheel.startBrightnessDrag()
            wheel.changeBrightness(wheel.brightness, true)
            assertTrue(picks.isEmpty())

            wheel.startBrightnessDrag()
            wheel.changeBrightness(0.3f, false)
            wheel.changeBrightness(0.3f, true)
            assertEquals(listOf(false, true), picks)

            picks.clear()
            wheel.startBrightnessDrag()
            wheel.changeBrightness(0.3f, true)
            assertTrue(picks.isEmpty())
        }
    }

    @Test
    fun touchingGuideAtLowBrightnessSelectsItsRelation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val reference = 0xB8322A
        val brightness = 0.2f
        val guides = ColorHarmony.wheelGuides(reference, brightness)
        assertTrue(guides.isNotEmpty())
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val dp = context.resources.displayMetrics.density
            val size = (224 * dp).roundToInt()
            val wheel = ColorWheelView(context)
            FrameLayout(context).addView(wheel)
            wheel.layout(0, 0, size, size)
            wheel.reference = "머리" to reference
            wheel.changeBrightness(brightness, true)
            val base = ColorSpace.toLch(reference)
            val center = size / 2f
            val radius = center - 12 * dp
            var chosen: Int? = null
            wheel.onPick = { rgb, finished -> if (finished) chosen = rgb }
            for (guide in guides) {
                val angle = Math.toRadians(guide.hue.toDouble())
                val x = center + (cos(angle) * radius * guide.saturation).toFloat()
                val y = center + (sin(angle) * radius * guide.saturation).toFloat()
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, x, y, 0)
                    try { assertTrue(wheel.onTouchEvent(event)) } finally { event.recycle() }
                }
                assertEquals(guide.relation, ColorHarmony.relationOf(base, ColorSpace.toLch(requireNotNull(chosen))))
            }
        }
    }
}
