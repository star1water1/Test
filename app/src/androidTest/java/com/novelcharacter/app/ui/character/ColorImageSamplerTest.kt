package com.novelcharacter.app.ui.character

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.util.ImageOrientationIo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ColorImageSamplerTest {
    @Test
    fun selectsTheDisplayedCornerAfterExifRotationAndReflection() {
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val file = File.createTempFile("color-orientation-", ".jpg", files)
        try {
            val original = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
            try {
                for (y in 0 until 40) for (x in 0 until 80) {
                    original.setPixel(x, y, when {
                        x < 40 && y < 20 -> Color.RED
                        y < 20 -> Color.GREEN
                        x < 40 -> Color.BLUE
                        else -> Color.WHITE
                    })
                }
                file.outputStream().use { check(original.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            } finally {
                original.recycle()
            }
            for ((orientation, dominantShift) in listOf(6 to 0, 5 to 16)) {
                // API 26의 내장 ExifInterface는 EXIF 없는 JPEG에 태그를 쓰지 못한다 — 앱(ImageRotation)도 이 경우를
                // 실패로 보고 다른 길로 간다. 쓸 수 없는 기기에서는 이 시험의 전제가 없으므로 건너뛴다(CI migration 26).
                assumeTrue("이 기기는 EXIF 방향 태그를 쓰지 못한다", ImageOrientationIo.writeOrientation(file.path, orientation))
                val rgb = requireNotNull(ColorImageSampler.sampleSource(file.path, files, 0.25f, 0.25f))
                assertTrue(rgb shr dominantShift and 255 >= 250)
                assertTrue(rgb and (255 shl dominantShift).inv() <= 0x010101)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun averagesFiveByFiveOriginalPixelsOnOversizedImage() {
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val file = File.createTempFile("color-sample-", ".png", files)
        try {
            val original = Bitmap.createBitmap(2500, 1800, Bitmap.Config.ARGB_8888)
            try {
                original.eraseColor(Color.BLACK)
                for (y in 898..902) for (x in 1248..1252) original.setPixel(x, y, Color.rgb(50, 100, 150))
                original.setPixel(1250, 900, Color.BLACK)
                file.outputStream().use { check(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                original.recycle()
            }
            assertEquals(0x306090, ColorImageSampler.sampleSource(file.path, files, 0.5f, 0.5f))
        } finally {
            file.delete()
        }
    }
}
