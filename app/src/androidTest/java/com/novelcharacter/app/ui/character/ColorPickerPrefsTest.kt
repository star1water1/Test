package com.novelcharacter.app.ui.character

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.ColorFieldConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 설계 3-C '나중에 바꾼 쪽이 이긴다' — 창의 맞추기 기억과 필드 기본값. */
@RunWith(AndroidJUnit4::class)
class ColorPickerPrefsTest {
    private val prefs = ColorPickerPrefs(InstrumentationRegistry.getInstrumentation().targetContext)
    private val fieldId = 987_654L

    private fun config(snap: Boolean, changedAt: Long) = ColorFieldConfig(snapDefault = snap, snapDefaultChangedAt = changedAt)

    @Test fun windowChoiceMadeAfterTheDefaultWins() {
        prefs.setSnap(fieldId, true, now = 200)
        assertTrue(prefs.snap(fieldId, config(false, 100)))
    }

    /** 코덱스 재현: 기본 끔에서 창이 켬 → 기본 켬(창 열기) → 기본 끔. 예전 기억이 되살아나면 안 된다. */
    @Test fun defaultChangedBackDoesNotReviveTheOldChoice() {
        prefs.setSnap(fieldId, true, now = 100)
        assertTrue(prefs.snap(fieldId, config(true, 200)))
        assertFalse(prefs.snap(fieldId, config(false, 300)))
    }

    /** 창을 한 번도 열지 않고 기본값을 두 번 바꿔 원래대로 돌아와도 설정이 나중이다. */
    @Test fun defaultToggledTwiceWithoutOpeningStillWins() {
        prefs.setSnap(fieldId, true, now = 100)
        assertFalse(prefs.snap(fieldId, config(false, 300)))
    }

    @Test fun discardedChoiceStaysDiscarded() {
        prefs.setSnap(fieldId, true, now = 100)
        assertFalse(prefs.snap(fieldId, config(false, 300)))
        // 기억을 지웠으므로 시각이 없는 옛 설정(0)으로 돌아와도 되살아나지 않는다.
        assertFalse(prefs.snap(fieldId, config(false, 0)))
    }

    @Test fun changedAtSurvivesTheConfigRoundTrip() {
        val json = JSONObject().also { config(true, 1_700_000_000_123L).writeTo(it) }.toString()
        assertEquals(1_700_000_000_123L, ColorFieldConfig.fromConfig(json).snapDefaultChangedAt)
        val cleared = JSONObject(json).also { config(true, 0L).writeTo(it) }
        assertFalse(cleared.getJSONObject(ColorFieldConfig.KEY).has("snapDefaultChangedAt"))
    }
}
