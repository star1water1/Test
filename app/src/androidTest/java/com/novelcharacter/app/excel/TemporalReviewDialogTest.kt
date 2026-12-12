package com.novelcharacter.app.excel

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.excel.TemporalRecordSheet.Part
import com.novelcharacter.app.excel.TemporalSheetImport.Choices
import com.novelcharacter.app.excel.TemporalSheetImport.Review
import com.novelcharacter.app.excel.TemporalSheetMerge.Conflict
import com.novelcharacter.app.ui.common.ReviewUiTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 앱과 파일이 다르게 고친 항목을 나란히 보여 주고 고르게 하는 창. */
@RunWith(AndroidJUnit4::class)
class TemporalReviewDialogTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val hair = Conflict("hair/VALUE", "시엘 · 머리색 · 1300년 직후", Part.VALUE, "갈색", "백금발", 1)
    private val date = Conflict("dye/DATE", "시엘 · 머리색 · 1299년 직후", Part.DATE, "1299년", "1305년", 2)

    @Test fun bothValuesAreShownAndTheAppsStayUntilTheFilesIsChosen() {
        val answer = ask(conflicts = listOf(hair, date)) { dialog ->
            val choices = views(dialog).filterIsInstance<RadioButton>()
            assertEquals(listOf("앱: 갈색", "파일: 백금발", "앱: 1299년", "파일: 1305년"), choices.map { it.text.toString() })
            assertEquals(listOf(true, false, true, false), choices.map { it.isChecked })
            assertTrue(views(dialog).filterIsInstance<TextView>().any { it.text.toString() == "같은 때의 기록 2개가 함께 옮겨집니다." })
            choices[3].performClick()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        }
        assertEquals(listOf(Choices(accepted = setOf(date))), answer)
    }

    @Test fun nothingChosenKeepsTheAppAndAllCanBeChosenAtOnce() {
        assertEquals(listOf(Choices()), ask(conflicts = listOf(hair, date)) { it.getButton(AlertDialog.BUTTON_POSITIVE).performClick() })
        assertEquals(listOf(Choices(accepted = setOf(hair, date))), ask(conflicts = listOf(hair, date)) { dialog ->
            views(dialog).filterIsInstance<TextView>().single { it.text.toString() == "모두 파일의 값" }.performClick()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        })
    }

    @Test fun anEmptyAppOffersTheWholeHistoryAndLeavingAnswersNothing() {
        assertEquals(listOf(Choices(restoreAll = true)), ask(restorable = 4) { it.getButton(AlertDialog.BUTTON_POSITIVE).performClick() })
        assertEquals(listOf(Choices()), ask(restorable = 4) { dialog ->
            views(dialog).filterIsInstance<CheckBox>().single { it !is RadioButton }.performClick()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        })
        assertNull(ask(restorable = 4) { it.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }.single())
    }

    @Test fun aLongListLeavesTheButtonsOnScreen() {
        val many = (1..40).map { hair.copy(key = "hair-$it/VALUE", file = "백금발 ".repeat(30)) }
        ask(conflicts = many) { dialog ->
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val visible = android.graphics.Rect()
            assertTrue(button.getGlobalVisibleRect(visible))
            assertEquals(button.height, visible.height())
            button.performClick()
        }
    }

    private fun ask(conflicts: List<Conflict> = emptyList(), restorable: Int = 0, act: (AlertDialog) -> Unit): List<Choices?> {
        val answers = mutableListOf<Choices?>()
        val intent = Intent(instrumentation.targetContext, ReviewUiTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<ReviewUiTestActivity>(intent).use { scenario ->
            lateinit var dialog: AlertDialog
            scenario.onActivity {
                it.review.dismiss()
                dialog = TemporalReviewDialog.show(it, Review(emptyList(), conflicts, emptyList(), 0, emptyList(), 0, 0, restorable)) { choice ->
                    answers.add(choice)
                }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { act(dialog) }
            instrumentation.waitForIdleSync()
        }
        return answers
    }

    private fun views(dialog: AlertDialog) = all(checkNotNull(dialog.window).decorView)

    private fun all(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
}
