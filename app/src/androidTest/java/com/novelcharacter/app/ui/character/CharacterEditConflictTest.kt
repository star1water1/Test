package com.novelcharacter.app.ui.character

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterTag
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.ui.supplement.RandomSupplementFragment
import com.novelcharacter.app.ui.supplement.SupplementFragment
import com.novelcharacter.app.ui.supplement.SupplementViewModel
import com.novelcharacter.app.util.CharacterDraftPrefs
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 편집 화면을 연 뒤 다른 곳에서 같은 캐릭터를 고친 저장. 손대지 않은 값은 되돌리지 않고 겹친 값은 묻는다. */
@RunWith(AndroidJUnit4::class)
class CharacterEditConflictTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val db = (context.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(8)
    private var world = 0L
    private var novel = 0L
    private var hero = 0L
    private val fields = HashMap<String, Long>()

    @Before fun setup() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        world = db.universeDao().insert(Universe(name = "World $suffix"))
        novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world))
        for (key in listOf("hair", "eye", "job")) {
            fields[key] = db.fieldDefinitionDao().insert(FieldDefinition(universeId = world, key = key, name = key, type = FieldType.TEXT.name))
        }
        hero = db.characterDao().insert(Character(name = "Flame $suffix", memo = " first", novelId = novel, imagePaths = "[\"/old.png\"]"))
        put("hair", "gold "); put("eye", "blue")
        db.characterTagDao().insert(CharacterTag(characterId = hero, tag = "mage"))
        Unit
    }

    @After fun cleanup() = runBlocking {
        CharacterDraftPrefs.clear(context, hero)
        db.characterDao().deleteById(hero)
        db.novelDao().deleteById(novel)
        db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
        Unit
    }

    private suspend fun put(key: String, value: String) = db.characterFieldValueDao()
        .upsert(CharacterFieldValue(characterId = hero, fieldDefinitionId = fields.getValue(key), value = value))
    private suspend fun values() = db.characterFieldValueDao().getValuesByCharacterList(hero)
        .associate { v -> fields.entries.single { it.value == v.fieldDefinitionId }.key to v.value }
    private suspend fun character() = checkNotNull(db.characterDao().getCharacterById(hero))

    /** PC 편집이나 기록의 자동 반영처럼 이 화면 밖에서 바뀐 것. */
    private suspend fun changeElsewhere() {
        db.characterDao().update(character().copy(name = "Ignis $suffix", isPinned = true, imagePaths = "[\"/old.png\",\"/new.png\"]"))
        put("eye", "red")
        db.characterTagDao().insert(CharacterTag(characterId = hero, tag = "king"))
    }

    private suspend fun assertNothingLost() {
        assertEquals(mapOf("hair" to "gold ", "eye" to "red", "job" to "knight"), values())
        character().let {
            assertEquals(listOf("Ignis $suffix", " first", true, "[\"/old.png\",\"/new.png\"]"), listOf(it.name, it.memo, it.isPinned, it.imagePaths))
        }
        assertEquals(setOf("mage", "king"), db.characterTagDao().getTagsByCharacterList(hero).map { it.tag }.toSet())
    }

    @Test fun savingWritesOnlyWhatThisFormEdited(): Unit = runBlocking {
        launch().use { scenario ->
            open(scenario)
            type(scenario, "job", "knight")
            changeElsewhere()
            save(scenario)
            await(scenario) { edit(it) == null }
            assertNothingLost()
        }
    }

    @Test fun theOpeningStateSurvivesRecreation(): Unit = runBlocking {
        launch().use { scenario ->
            open(scenario)
            type(scenario, "job", "knight")
            changeElsewhere()
            scenario.recreate()
            ready(scenario)
            await(scenario) { field(it, "job") == "knight" }
            save(scenario)
            await(scenario) { edit(it) == null }
            assertNothingLost()
        }
    }

    @Test fun anUntouchedFormThatWasRecreatedDoesNotBringOldValuesBack(): Unit = runBlocking {
        launch().use { scenario ->
            open(scenario)
            changeElsewhere()
            put("job", "knight")
            scenario.recreate()
            ready(scenario)
            save(scenario)
            await(scenario) { edit(it) == null }
            assertNothingLost()
        }
    }

    @Test fun anOldDraftIsComparedWithTheStateItWasWrittenOver(): Unit = runBlocking {
        launch().use { scenario ->
            open(scenario)
            type(scenario, "job", "knight")
        }
        changeElsewhere()
        launch().use { scenario ->
            open(scenario)
            tap(R.string.draft_restore_apply)
            await(scenario) { field(it, "job") == "knight" }
            save(scenario)
            await(scenario) { edit(it) == null }
            assertNothingLost()
        }
    }

    @Test fun differentEditsWaitForAChoice(): Unit = runBlocking {
        launch().use { scenario ->
            open(scenario)
            type(scenario, "job", "knight")
            type(scenario, "eye", "green")
            type(scenario, "hair", "silver")
            put("eye", "red"); put("hair", "black")
            save(scenario)
            awaitNode(context.getString(R.string.form_conflict_title))
            assertFalse(awaitNode(context.getString(R.string.form_conflict_save)).isEnabled)
            tap(R.string.form_conflict_form, "green")
            tap(R.string.form_conflict_now, "black")
            screenshot("conflict")
            assertEquals(mapOf("hair" to "black", "eye" to "red"), values())

            // 고르는 사이 또 바뀐 항목은 다시 묻고, 이미 고른 항목은 다시 묻지 않는다.
            put("eye", "violet")
            tap(R.string.form_conflict_save)
            tap(R.string.form_conflict_form, "green")
            awaitNode(context.getString(R.string.form_conflict_now, "violet"))
            assertEquals(null, find(context.getString(R.string.form_conflict_now, "black")))
            tap(R.string.form_conflict_save)
            await(scenario) { edit(it) == null }
            assertEquals(mapOf("hair" to "black", "eye" to "green", "job" to "knight"), values())
        }
    }

    /** 겹친 항목이 많고 값이 길어도 버튼이 남고 마지막 항목까지 고를 수 있다. */
    @Test fun manyLongConflictsCanAllBeChosen(): Unit = runBlocking {
        val long = "long value ".repeat(30).trim()
        launch().use { scenario ->
            open(scenario)
            for (key in fields.keys) { type(scenario, key, "$long $key form"); put(key, "$long $key elsewhere") }
            save(scenario)
            awaitNode(context.getString(R.string.form_conflict_save))
            screenshot("long")
            for (key in fields.keys) {
                val text = context.getString(R.string.form_conflict_form, "$long $key form")
                val deadline = SystemClock.uptimeMillis() + 10_000
                var node = find(text)
                while (SystemClock.uptimeMillis() < deadline && node?.isChecked != true) {
                    node?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Thread.sleep(100)
                    node = find(text)
                }
                assertTrue("$key not chosen", node?.isChecked == true)
            }
            assertTrue(awaitNode(context.getString(R.string.form_conflict_save)).isVisibleToUser)
            tap(R.string.form_conflict_save)
            await(scenario) { edit(it) == null }
            assertEquals(fields.keys.associateWith { "$long $it form" }, values())
        }
    }

    @Test fun keepEditingLeavesTheFormAndTheRecordAlone(): Unit = runBlocking {
        launch().use { scenario ->
            open(scenario)
            type(scenario, "eye", "green")
            put("eye", "red")
            save(scenario)
            tap(R.string.form_conflict_keep_editing)
            await(scenario) { edit(it)?.findViewById<View>(R.id.btnSave)?.isEnabled == true }
            scenario.onActivity { assertEquals("green", field(it, "eye")) }
            assertEquals("red", values()["eye"])
        }
    }

    /** 보충 탭은 저장한 뒤에도 편집을 잇는다 — 다음 저장이 앞 저장의 기준으로 되돌리지 않아야 한다. */
    @Test fun inlineEditingContinuesFromTheSavedState(): Unit = runBlocking {
        launch().use { scenario ->
            scenario.onActivity { navHost(it).navController.navigate(R.id.supplementFragment) }
            await(scenario) { activity ->
                supplement(activity)?.let { ViewModelProvider(it)[SupplementViewModel::class.java].showCharacterById(hero) } == true
            }
            scenario.onActivity { inline(it)!!.findViewById<MaterialSwitch>(R.id.switchEditMode).isChecked = true }
            await(scenario) { inline(it)!!.findViewById<View>(R.id.btnSaveInline).isEnabled && field(it, "eye") == "blue" }
            type(scenario, "job", "knight")
            changeElsewhere()
            scenario.onActivity { assertTrue(inline(it)!!.findViewById<View>(R.id.btnSaveInline).performClick()) }
            await(scenario) { field(it, "eye") == "red" && inline(it)!!.findViewById<TextView>(R.id.editName).text.toString() == "Ignis $suffix" }
            assertNothingLost()
            scenario.onActivity { assertEquals("king, mage".split(", ").toSet(), inline(it)!!.findViewById<TextView>(R.id.editTags).text.split(", ").toSet()) }

            type(scenario, "job", "king")
            put("eye", "violet")
            scenario.onActivity { assertTrue(inline(it)!!.findViewById<View>(R.id.btnSaveInline).performClick()) }
            await(scenario) { field(it, "eye") == "violet" }
            assertEquals(mapOf("hair" to "gold ", "eye" to "violet", "job" to "king"), values())
            scenario.onActivity { inline(it)!!.findViewById<MaterialSwitch>(R.id.switchEditMode).isChecked = false }
        }
    }

    private fun launch() = ActivityScenario.launch(MainActivity::class.java)

    private fun open(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { navHost(it).navController.navigate(R.id.characterEditFragment, bundleOf("characterId" to hero)) }
        ready(scenario)
    }

    private fun ready(scenario: ActivityScenario<MainActivity>) =
        await(scenario) { edit(it)?.findViewById<View>(R.id.btnSave)?.isEnabled == true && field(it, "hair") != null }

    private fun save(scenario: ActivityScenario<MainActivity>) =
        scenario.onActivity { assertTrue(edit(it)!!.findViewById<View>(R.id.btnSave).performClick()) }

    private fun type(scenario: ActivityScenario<MainActivity>, name: String, value: String) =
        scenario.onActivity { input(it, name)!!.editText!!.setText(value) }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun current(activity: MainActivity) = navHost(activity).childFragmentManager.primaryNavigationFragment
    private fun edit(activity: MainActivity): View? = (current(activity) as? CharacterEditFragment)?.view
    private fun supplement(activity: MainActivity) = current(activity) as? SupplementFragment
    private fun inline(activity: MainActivity): View? =
        supplement(activity)?.childFragmentManager?.fragments?.filterIsInstance<RandomSupplementFragment>()?.firstOrNull()?.view

    private fun input(activity: MainActivity, name: String): TextInputLayout? = (edit(activity) ?: inline(activity))
        ?.findViewById<View>(R.id.dynamicFormContainer)?.let(::descendants)?.filterIsInstance<TextInputLayout>()
        ?.firstOrNull { it.hint?.toString()?.startsWith(name) == true }
    private fun field(activity: MainActivity, name: String): String? = input(activity, name)?.editText?.text?.toString()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var met = false
            scenario.onActivity { met = condition(it) }
            if (met) return
            Thread.sleep(40)
        }
        screenshot("timeout")
        var seen = ""
        scenario.onActivity { a -> seen = "${current(a)?.javaClass?.simpleName} ${fields.keys.associateWith { field(a, it) }}" }
        fail("Timed out at $seen")
    }

    private fun find(text: String): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.toString() == text) return node
            for (index in 0 until node.childCount) search(node.getChild(index))?.let { return it }
            return null
        }
        return search(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun awaitNode(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            find(text)?.let { return it }
            Thread.sleep(40)
        }
        screenshot("timeout")
        throw AssertionError("No text $text")
    }

    private fun tap(id: Int, vararg args: Any) {
        val node = awaitNode(context.getString(id, *args))
        assertTrue(generateSequence(node) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(400)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(context.getExternalFilesDir(null), "edit-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
