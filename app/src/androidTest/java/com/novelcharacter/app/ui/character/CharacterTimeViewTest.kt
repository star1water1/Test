package com.novelcharacter.app.ui.character

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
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
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CharacterTimeViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database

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
