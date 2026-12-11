package com.novelcharacter.app.ui.character

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.navigation.fragment.NavHostFragment
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CharacterTimeViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database
    private var originalAccessibilityFlags = 0

    @Before fun prepareInteractiveWindows() {
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            automation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val info = automation.serviceInfo
        originalAccessibilityFlags = info.flags
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
    }

    @After fun restoreAccessibilityFlags() {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        info.flags = originalAccessibilityFlags
        automation.serviceInfo = info
    }

    @Test
    fun directYearWithoutRecordsSurvivesRecreationAndRefreshesWhenHistoryArrives() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val fieldKey = "temporal_test_$suffix"
        var universeId = 0L
        var novelId = 0L
        var characterId = 0L
        val universe = Universe(name = "Time test $suffix")
        db.withTransaction {
            universeId = db.universeDao().insert(universe)
            novelId = db.novelDao().insert(Novel(title = "Time test", universeId = universeId, standardYear = 1283))
            characterId = db.characterDao().insert(Character(name = "Time test", novelId = novelId))
            val fieldId = db.fieldDefinitionDao().insert(
                FieldDefinition(universeId = universeId, key = fieldKey, name = "Time test field", type = FieldType.TEXT.name)
            )
            db.characterFieldValueDao().insert(
                CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldId, value = "Base")
            )
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    navHost(activity).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId))
                }
                await(scenario) { it.findViewById<View>(R.id.btnChooseTimeYear)?.isEnabled == true }
                scenario.onActivity { it.findViewById<View>(R.id.btnChooseTimeYear).performClick() }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val fragment = navHost(activity).childFragmentManager.primaryNavigationFragment!!
                    val dialog = fragment.childFragmentManager.findFragmentByTag(CharacterTimeYearDialog.TAG)
                        as CharacterTimeYearDialog
                    val window = dialog.requireDialog().window!!
                    descendants(window.decorView).filterIsInstance<EditText>().single().setText("0")
                }
                scenario.recreate()
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val fragment = navHost(activity).childFragmentManager.primaryNavigationFragment!!
                    val dialog = fragment.childFragmentManager.findFragmentByTag(CharacterTimeYearDialog.TAG)
                        as CharacterTimeYearDialog
                    val alert = dialog.requireDialog() as AlertDialog
                    val input = descendants(alert.window!!.decorView).filterIsInstance<EditText>().single()
                    assertEquals("0", input.text.toString())
                    assertTrue(alert.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) { yearShown(it, 0) && fieldShown(it, "Base") }

                db.characterStateChangeDao().insert(
                    CharacterStateChange(characterId = characterId, year = 0, fieldKey = fieldKey, newValue = "Changed")
                )
                await(scenario) { yearShown(it, 0) && fieldShown(it, "Changed") }
                scenario.recreate()
                await(scenario) { yearShown(it, 0) && fieldShown(it, "Changed") }

                scenario.onActivity { it.findViewById<View>(R.id.btnResetTimeView).performClick() }
                await(scenario) { activity ->
                    contextLabel(activity) == activity.getString(R.string.character_time_baseline, 1283) &&
                        fieldShown(activity, "Base")
                }
            }
        } finally {
            db.withTransaction {
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
            }
        }
    }

    @Test
    fun changeEditorOffersConfiguredValuesAndRestoresDraftBeforeSaving() = runBlocking {
        val universe = Universe(name = "Change editor ${UUID.randomUUID()}")
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Change editor", universeId = universeId))
        val characterId = db.characterDao().insert(Character(name = "Change editor", novelId = novelId))
        try {
            db.fieldDefinitionDao().insert(
                FieldDefinition(
                    universeId = universeId, key = "title", name = "Change test title",
                    type = FieldType.SELECT.name, config = """{"options":["Squire","Knight"]}"""
                )
            )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    navHost(activity).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId))
                }
                await(scenario) { it.findViewById<View>(R.id.btnAddStateChange) != null }
                scenario.onActivity { it.findViewById<View>(R.id.btnAddStateChange).performClick() }
                await(scenario) { editor(it)?.findViewById<Spinner>(R.id.spinnerFieldKey)?.isEnabled == true }
                scenario.onActivity { activity ->
                    val dialog = editor(activity)!!
                    val fields = dialog.findViewById<Spinner>(R.id.spinnerFieldKey)!!
                    fields.setSelection((0 until fields.count).single { fields.getItemAtPosition(it) == "Change test title" })
                    dialog.findViewById<EditText>(R.id.editYear)!!.setText("1284")
                }
                await(scenario) {
                    editor(it)?.findViewById<View>(R.id.layoutNewValue)
                        ?.findViewById<View>(com.google.android.material.R.id.text_input_end_icon)?.isShown == true
                }
                scenario.onActivity { activity ->
                    val layout = editor(activity)!!.findViewById<View>(R.id.layoutNewValue)!!
                    val icon = layout.findViewById<View>(com.google.android.material.R.id.text_input_end_icon)
                    assertTrue(icon.isShown && icon.performClick())
                }
                val knight = awaitAccessibilityText("Knight")
                val bounds = Rect().also(knight::getBoundsInScreen)
                val time = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                        bounds.exactCenterX(), bounds.exactCenterY(), 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                }
                await(scenario) { editor(it)?.findViewById<EditText>(R.id.editNewValue)?.text?.toString() == "Knight" }

                scenario.recreate()
                await(scenario) {
                    val dialog = editor(it)
                    dialog?.findViewById<Spinner>(R.id.spinnerFieldKey)?.selectedItem == "Change test title" &&
                        dialog.findViewById<EditText>(R.id.editNewValue)?.text?.toString() == "Knight"
                }
                scenario.onActivity { activity ->
                    val dialog = editor(activity)!!
                    assertEquals("1284", dialog.findViewById<EditText>(R.id.editYear)!!.text.toString())
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) { activity ->
                    val list = activity.findViewById<View>(R.id.stateChangesRecyclerView)
                    list != null && list.visibility == View.VISIBLE
                }
                val record = db.characterStateChangeDao().getChangesByCharacterList(characterId).single()
                assertEquals("title", record.fieldKey)
                assertEquals(1284, record.year)
                assertEquals("Knight", record.newValue)
            }
        } finally {
            db.withTransaction {
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
            }
        }
    }

    @Test
    fun correctingTheDateOfAnOrphanRecordPreservesItsIdentityAndRawValue() = runBlocking {
        val characterId = db.characterDao().insert(Character(name = "Time test ${UUID.randomUUID()}"))
        val source = CharacterStateChange(
            characterId = characterId, year = 1200, fieldKey = "missing_${UUID.randomUUID()}",
            newValue = "  legacy value  ", description = "  original note  "
        )
        val id = db.characterStateChangeDao().insert(source)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    navHost(activity).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId))
                }
                await(scenario) {
                    it.findViewById<ViewGroup>(R.id.stateChangesRecyclerView)?.childCount?.let { count -> count > 0 } == true
                }
                scenario.onActivity { activity ->
                    val detail = navHost(activity).childFragmentManager.primaryNavigationFragment!!
                    StateChangeEditDialog.newInstance(characterId, source.copy(id = id), "Removed field")
                        .showNow(detail.childFragmentManager, StateChangeEditDialog.TAG)
                }
                await(scenario) { editor(it)?.findViewById<Spinner>(R.id.spinnerFieldKey)?.isEnabled == true }
                scenario.onActivity { activity ->
                    val dialog = editor(activity)!!
                    assertEquals(source.newValue, dialog.findViewById<EditText>(R.id.editNewValue)!!.text.toString())
                    dialog.findViewById<EditText>(R.id.editYear)!!.setText("1250")
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                val deadline = SystemClock.elapsedRealtime() + 5_000
                var record = db.characterStateChangeDao().getChangesByCharacterList(characterId).single()
                while (record.year != 1250 && SystemClock.elapsedRealtime() < deadline) {
                    kotlinx.coroutines.delay(30)
                    record = db.characterStateChangeDao().getChangesByCharacterList(characterId).single()
                }
                assertEquals(source.copy(id = id, year = 1250), record)
            }
        } finally {
            db.characterDao().deleteById(characterId)
        }
    }

    private fun editor(activity: MainActivity): AlertDialog? {
        val detail = navHost(activity).childFragmentManager.primaryNavigationFragment
        val fragment = detail?.childFragmentManager?.findFragmentByTag(StateChangeEditDialog.TAG) as? StateChangeEditDialog
        return fragment?.dialog as? AlertDialog
    }

    private fun awaitAccessibilityText(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline) {
            instrumentation.uiAutomation.windows.asSequence()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .flatMap { it.root?.findAccessibilityNodeInfosByText(text).orEmpty().asSequence() }
                .firstOrNull { it.isVisibleToUser && it.text?.toString() == text }
                ?.let { return it }
            Thread.sleep(40)
        }
        error("The dialog option was not available: $text")
    }

    private fun navHost(activity: MainActivity) =
        activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment

    private fun contextLabel(activity: MainActivity) =
        activity.findViewById<TextView>(R.id.timeContextLabel)?.text?.toString()

    private fun yearShown(activity: MainActivity, year: Int) =
        contextLabel(activity) == activity.getString(R.string.character_time_scope, year)

    private fun fieldShown(activity: MainActivity, text: String): Boolean {
        val fields = activity.findViewById<View>(R.id.dynamicFieldsContainer) ?: return false
        return fields.isShown && descendants(fields).filterIsInstance<TextView>().any {
            it.text.toString() == text || it.text.toString().endsWith(": $text")
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            Thread.sleep(25)
        }
        var label: String? = null
        scenario.onActivity { label = contextLabel(it) }
        fail("The expected time view was not rendered. Last context: $label")
    }
}
