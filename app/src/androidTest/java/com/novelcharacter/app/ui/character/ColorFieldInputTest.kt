package com.novelcharacter.app.ui.character

import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputEditText
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.util.color.ColorValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ColorFieldInputTest {
    @Test
    fun editingOneNamedSlotPreservesTheOtherSlotAndImportedOrphan() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val mode = ColorFieldConfig.Mode.SLOTS
            val pickers = mutableListOf<Int>()
            val edits = mutableListOf<Boolean>()
            val form = ColorFieldInput(context, "눈색", ColorFieldConfig(mode, listOf("왼눈", "오른눈")), pickers::add) { changed ->
                edits.add(changed)
            }
            val imported = "\"왼눈: rgb(1, 2, 3)\", 옛 칸: 무지개빛"
            form.setValue(imported)
            assertEquals(imported, form.raw)
            val inputs = form.descendants<TextInputEditText>()
            assertEquals(listOf("rgb(1, 2, 3)", ""), inputs.map { it.text.toString() })
            val icon = form.findViewById<View>(com.google.android.material.R.id.text_input_start_icon)
            assertTrue(icon.performClick())
            assertEquals(listOf(0), pickers)
            inputs[1].setText("파랑")
            assertEquals(listOf(false, true), edits)
            assertEquals(listOf(
                ColorValue.Token("왼눈", "rgb(1, 2, 3)"), ColorValue.Token("옛 칸", "무지개빛"), ColorValue.Token("오른눈", "파랑")
            ), ColorValue.parseList(form.raw, mode))
        }
    }

    @Test
    fun listChipsOpenTheirColorAndRemoveOnlyTheSelectedToken() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val targets = mutableListOf<Int>()
            val form = ColorFieldInput(context, "의상 색", ColorFieldConfig(ColorFieldConfig.Mode.LIST), targets::add) {}
            form.setValue("#abc, 파랑")
            val chips = form.descendants<Chip>()
            assertEquals(3, chips.size)
            assertTrue(chips[1].performClick())
            assertTrue(chips[2].performClick())
            assertEquals(listOf(1, 2), targets)
            assertTrue(chips[0].performCloseIconClick())
            assertEquals("파랑", form.raw)
        }
    }

    private fun View.allViews(): Sequence<View> = sequence {
        yield(this@allViews)
        val parent = this@allViews as? ViewGroup ?: return@sequence
        for (index in 0 until parent.childCount) yieldAll(parent.getChildAt(index).allViews())
    }

    private inline fun <reified T : View> View.descendants(): List<T> = allViews().filterIsInstance<T>().toList()
}
