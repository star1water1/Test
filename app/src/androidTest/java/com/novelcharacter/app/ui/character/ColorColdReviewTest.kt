package com.novelcharacter.app.ui.character

import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import com.google.android.material.textfield.TextInputEditText
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import org.junit.Assert.*
import org.junit.Test

class ColorColdReviewTest {
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { p -> (0 until p.childCount).flatMap { views(p.getChildAt(it)) } } ?: emptyList())
    @Test fun relationMustBeVisibleWhenPairMatches() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val fields = listOf(1L, 2L).map { FieldDefinition(id=it, universeId=null, key="c$it", name="c$it", type="COLOR") }
            val header = ColorPaletteHeader(context, "colors", fields)
            header.bind { "#B8322A" }
            val line = header.getChildAt(2) as ViewGroup
            assertTrue("Relationship was calculated", (line.getChildAt(0) as ViewGroup).childCount > 0)
            assertEquals("Calculated relationship must be visible", View.VISIBLE, line.visibility)
            header.bind { "#777777" }
            assertEquals(View.GONE, line.visibility)
            assertEquals(0, (line.getChildAt(0) as ViewGroup).childCount)
            header.bind { "#B8322A" }
            assertEquals(View.VISIBLE, line.visibility)
        }
    }
    @Test fun replacingFirstDuplicateMustPreserveUnassignedDuplicate() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val form = ColorFieldInput(context, "eyes", ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf("left")), {}) {}
            form.setValue("left: #112233, left: #445566")
            val input = views(form).filterIsInstance<TextInputEditText>().single()
            input.setText("")
            input.setText("#778899")
            assertTrue("Unassigned duplicate was overwritten: ${form.raw}", form.raw.contains("#445566"))
        }
    }
    @Test fun emptyDuplicateTargetSurvivesPresentationRefreshAndRestoration() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val config = ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf("left", "right"))
            val form = ColorFieldInput(context, "eyes", config, {}) {}
            form.setValue("left: #112233, left: #445566, right: #AABBCC")
            views(form).filterIsInstance<TextInputEditText>()[0].setText("")
            form.setPresentation(null, emptyList())
            assertEquals("", views(form).filterIsInstance<TextInputEditText>()[0].text.toString())
            val restored = ColorFieldInput(context, "eyes", config, {}) {}
            restored.setValue(form.raw)
            restored.restoreEditorSnapshot(form.editorSnapshot())
            val inputs = views(restored).filterIsInstance<TextInputEditText>()
            assertEquals(listOf("", "#AABBCC"), inputs.map { it.text.toString() })
            inputs[1].setText("파랑")
            inputs[0].setText("#778899")
            assertEquals("left: #778899, left: #445566, right: 파랑", restored.raw)
        }
    }

    @Test fun paletteResolvesPersonalNamesBeforeDictionaryAndKeepsApproximateOutOfRelations() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val fields = listOf(1L, 2L).map { FieldDefinition(id=it, universeId=null, key="c$it", name="c$it", type="COLOR") }
            val header = ColorPaletteHeader(context, "colors", fields)
            header.bind { "HarborTint" }
            val dictionary = com.novelcharacter.app.util.color.ColorDictionary(listOf(
                com.novelcharacter.app.util.color.ColorPack("test", "test", "", listOf(
                    com.novelcharacter.app.util.color.ColorEntry(0x112233, "HarborTint")))))
            header.setPresentation(dictionary, mapOf(1L to listOf(
                com.novelcharacter.app.data.model.FieldValueEntry(fieldDefinitionId=1L, value="#445566", displayLabel="HarborTint"))))
            val swatches = (header.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup
            val colors = (0..1).map { index ->
                val text = swatches.getChildAt(index) as android.widget.TextView
                (text.compoundDrawablesRelative[0] as android.graphics.drawable.GradientDrawable).color!!.defaultColor and 0xFFFFFF
            }
            assertEquals(listOf(0x445566, 0x112233), colors)
            assertEquals(View.GONE, header.getChildAt(2).visibility)
        }
    }
    @Test fun paletteHeaderKeepsTheClearedTargetAndDuplicateSeparate() {
        val test = InstrumentationRegistry.getInstrumentation()
        test.runOnMainSync {
            val context = ContextThemeWrapper(test.targetContext, R.style.Theme_NovelCharacter)
            val config = ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf("left"))
            val json = org.json.JSONObject().also(config::writeTo).toString()
            val field = FieldDefinition(id=1L, universeId=null, key="eyes", name="eyes", type="COLOR", config=json)
            val form = ColorFieldInput(context, "eyes", config, {}) {}
            form.setValue("left: #112233, left: #445566")
            views(form).filterIsInstance<TextInputEditText>().single().setText("")
            val header = ColorPaletteHeader(context, "colors", listOf(field), stateOf = { form.currentState() })
            header.bind { form.raw }
            val swatches = (header.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup
            assertEquals(2, swatches.childCount)
            val first = (swatches.getChildAt(0) as android.widget.TextView).compoundDrawablesRelative[0] as android.graphics.drawable.GradientDrawable
            val second = (swatches.getChildAt(1) as android.widget.TextView).compoundDrawablesRelative[0] as android.graphics.drawable.GradientDrawable
            assertNull(first.color)
            assertEquals(0x445566, second.color!!.defaultColor and 0xFFFFFF)
            form.currentState().assignSlot(1, 0)
            header.bind { form.raw }
            assertEquals(1, swatches.childCount)
        }
    }
}
