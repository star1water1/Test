package com.novelcharacter.app.ui.novel

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.EventParticipant
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.ui.character.batch.BatchEditViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 작품 편집과 일괄 편집에서 탄생 사건과 달라지는 날짜를 묻고, 고른 대로 저장하거나 아무것도 저장하지 않는 흐름. */
@RunWith(AndroidJUnit4::class)
class LifeDateFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as NovelCharacterApp
    private val db = app.database
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int) = instrumentation.targetContext.getString(id)

    private class World(val id: Long, val novel: Long, val birth: Long, val age: Long, val people: List<Long>, val events: List<Long>)

    private fun inWorld(block: suspend World.() -> Unit) = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world, standardYear = 1283))
        val (birth, age) = listOf("birth_year", "age").map { role -> db.fieldDefinitionDao().insert(FieldDefinition(
            universeId = world, key = role, name = role, type = "NUMBER", config = """{"semanticRole":"$role"}""")) }
        val people = listOf("Flame", "Ignis").map { db.characterDao().insert(Character(name = "$it $suffix", novelId = novel)) }
        val writer = TimelineEventWriter(db, app.characterRepository, app.universeRepository, app.novelRepository)
        val events = people.zip(listOf(1144, 1200)).map { (person, year) -> writer.save(TimelineEventWriter.Draft(
            TimelineEvent(year = year, description = "Born $year $suffix", eventType = TimelineEvent.TYPE_BIRTH, universeId = world,
                code = "born-$year-$suffix"), listOf(EventParticipant(person, true)), listOf(novel))).eventId }
        try {
            World(world, novel, birth, age, people, events).block()
        } finally {
            events.forEach { id -> db.timelineDao().getEventById(id)?.let { db.timelineDao().delete(it) } }
            people.forEach { db.characterDao().deleteById(it) }
            db.novelDao().deleteById(novel)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
        }
    }

    private suspend fun World.standardYear() = db.novelDao().getNovelById(novel)?.standardYear
    private suspend fun World.eventYears() = events.map { db.timelineDao().getEventById(it)?.year }
    private suspend fun World.values(field: Long) = people.map { db.characterFieldValueDao().getValue(it, field)?.value }

    @Test fun theQuestionSurvivesRotationAndNothingIsSavedWithoutAnAnswer() = inWorld {
        assertEquals(listOf("139", "83"), values(age))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { navHost(it).navController.navigate(R.id.novelListFragment, bundleOf("universeId" to id)) }
            await(scenario) { (current(it) as? NovelListFragment)?.view != null }
            val stored = checkNotNull(db.novelDao().getNovelById(novel))
            scenario.onActivity { NovelListFragment::class.java.getDeclaredMethod("showNovelEditDialog", Novel::class.java)
                .apply { isAccessible = true }.invoke(current(it), stored) }
            setText("1283", "1284")
            tapText(text(R.string.save))

            // 아무것도 골라져 있지 않고, 모두 고르기 전에는 저장할 수 없다.
            awaitText(text(R.string.life_date_title))
            screenshot("question")
            assertTrue(radios().none { it.isChecked })
            assertFalse(saveButton().isEnabled)

            // 닫으면 아무것도 저장하지 않고 적던 창으로 돌아온다.
            tapText(text(R.string.cancel))
            awaitText("1284")
            assertEquals(1283 to listOf<Int?>(1144, 1200), standardYear() to eventYears())

            // 하나만 고르고 화면을 돌려도 고른 것이 남는다.
            tapText(text(R.string.save))
            awaitText(text(R.string.life_date_title))
            tap(choice(text(R.string.life_date_keep_birth)))
            assertFalse(saveButton().isEnabled)
            scenario.recreate()
            awaitText(text(R.string.life_date_title))
            awaitData("돌린 뒤 남은 선택") { radios().count { it.isChecked } == 1 }
            assertFalse(saveButton().isEnabled)
            scrollTo { radios().size > 3 || radios().lastOrNull()?.text?.startsWith(text(R.string.life_date_keep_birth)) == true }
            tap(checkNotNull(nodes().lastOrNull { it.isCheckable && it.text?.startsWith(text(R.string.life_date_move)) == true }))
            awaitData("모두 고른 뒤 저장 버튼") { saveButton().isEnabled }
            scrollTo { false }
            screenshot("chosen")
            tapText(text(R.string.form_conflict_save))
            awaitData("새 표준연도") { standardYear() == 1284 }
            assertEquals(listOf<Int?>(1144, 1201), eventYears())
            assertEquals(listOf("1144", "1201") to listOf("140", "83"), values(birth) to values(age))

            // 일괄 편집도 같은 창으로 묻는다.
            scenario.onActivity { navHost(it).navController.navigate(R.id.characterListFragment, bundleOf("novelId" to novel)) }
            await(scenario) { current(it)?.javaClass?.simpleName == "CharacterListFragment" && current(it)?.view != null }
            fun batch() = scenario.onActivity {
                ViewModelProvider(it)[BatchEditViewModel::class.java].apply {
                    replaceSelection(people.toSet())
                    setFieldValue(birth, "1150")
                }
            }
            batch()
            awaitText(text(R.string.life_date_title))
            screenshot("batch")
            tapText(text(R.string.cancel))
            awaitData("닫힌 질문 창") { find { it.text?.toString() == text(R.string.life_date_title) } == null }
            assertEquals(listOf("1144", "1201"), values(birth))
            await(scenario) { ViewModelProvider(it)[BatchEditViewModel::class.java].isProcessing.value != true }
            batch()
            awaitText(text(R.string.life_date_title))
            tapText(text(R.string.life_date_all_release))
            awaitData("일괄 선택 뒤 저장 버튼") { saveButton().isEnabled }
            tapText(text(R.string.form_conflict_save))
            awaitData("일괄로 바꾼 출생연도") { values(birth) == listOf("1150", "1150") }
            assertEquals(listOf<Int?>(1144, 1201), eventYears())
            assertTrue(events.flatMap { db.timelineDao().getCrossRefsByEventIds(listOf(it)) }.all { it.isSubject == false })
        }
    }

    /** 폼은 나이와 출생연도를 먼저 맞춘 뒤 사건을 묻는다. 그만두면 적던 폼이 남는다. */
    @Test fun theFormKeepsWhatWasTypedUntilTheEventIsSettled() = inWorld {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { navHost(it).navController.navigate(R.id.characterEditFragment, bundleOf("characterId" to people.first())) }
            await(scenario) { current(it)?.javaClass?.simpleName == "CharacterEditFragment" && current(it)?.view != null }
            setText("139", "130")
            fun save() {
                scenario.onActivity { checkNotNull(current(it)?.view?.findViewById<View>(R.id.btnSave)).performClick() }
                awaitText(text(R.string.age_linkage_conflict_title))
                tapText(text(R.string.apply))
                awaitText(text(R.string.life_date_title))
            }
            save()
            screenshot("form")
            tapText(text(R.string.cancel))
            awaitText("130")
            assertEquals("1144" to "139", values(birth).first() to values(age).first())
            save()
            tap(choice(text(R.string.life_date_move)))
            tapText(text(R.string.form_conflict_save))
            awaitData("폼에서 옮긴 사건") { eventYears() == listOf<Int?>(1153, 1200) }
            assertEquals("1153" to "130", values(birth).first() to values(age).first())
        }
    }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun current(activity: MainActivity): Fragment? = navHost(activity).childFragmentManager.primaryNavigationFragment

    private fun nodes(root: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow): Sequence<AccessibilityNodeInfo> = sequence {
        if (root == null) return@sequence
        yield(root)
        for (index in 0 until root.childCount) yieldAll(nodes(root.getChild(index) ?: continue))
    }
    private fun find(match: (AccessibilityNodeInfo) -> Boolean) = nodes().firstOrNull(match)
    private fun radios() = nodes().filter { it.isCheckable && it.className == "android.widget.RadioButton" }.toList()
    private fun saveButton() = awaitText(text(R.string.form_conflict_save))
    private fun choice(title: String) = checkNotNull(scrollTo { find { it.isCheckable && it.text?.startsWith(title) == true } != null }
        .let { find { it.isCheckable && it.text?.startsWith(title) == true } })

    /** 좁은 화면에서는 접근성 나무에 보이는 부분만 실린다. 찾는 것이 나올 때까지 창을 내린다. */
    private fun scrollTo(found: () -> Boolean) {
        repeat(12) {
            if (found()) return
            val area = find { it.isScrollable } ?: return
            if (!area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return
            instrumentation.waitForIdleSync()
            Thread.sleep(300)
        }
    }

    private fun awaitText(value: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            find { it.text?.toString() == value }?.let { return it }
            Thread.sleep(50)
        }
        error("화면에 없습니다: $value")
    }
    private fun setText(from: String, to: String) {
        assertTrue(awaitText(from).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, to)
        }))
        awaitText(to)
    }
    private fun tap(node: AccessibilityNodeInfo) {
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
        Thread.sleep(200)
    }
    private fun tapText(value: String) = tap(awaitText(value))

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(400)
        val file = File(instrumentation.targetContext.getExternalFilesDir(null), "life-date-$name.png")
        instrumentation.uiAutomation.takeScreenshot()?.let { shot -> file.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private suspend fun awaitData(what: String, condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) { if (condition()) return; Thread.sleep(50) }
        fail("나타나지 않았습니다: $what")
    }
    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            Thread.sleep(25)
        }
        fail("기다린 화면이 나타나지 않았습니다.")
    }
}
