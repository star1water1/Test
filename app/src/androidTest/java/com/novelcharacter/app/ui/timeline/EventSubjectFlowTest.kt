package com.novelcharacter.app.ui.timeline

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 탄생·사망 사건의 당사자를 고르고, 날짜가 어긋나면 묻고, 지울 때 정보를 남기거나 고르는 흐름. */
@RunWith(AndroidJUnit4::class)
class EventSubjectFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(8)
    private val victimName = "Victim $suffix"
    private val witnessName = "Witness $suffix"
    private fun text(id: Int, vararg args: Any) = instrumentation.targetContext.getString(id, *args)

    @Test fun choosingMovingAndDeletingTheSubjectOfADeath() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world))
        val victim = db.characterDao().insert(Character(name = victimName, novelId = novel))
        val witness = db.characterDao().insert(Character(name = witnessName, novelId = novel))
        val code = "fall-$suffix"
        val id = db.timelineDao().insert(TimelineEvent(year = 1300, month = 5, day = 3, description = "Fall $suffix",
            eventType = TimelineEvent.TYPE_DEATH, universeId = world, code = code))
        db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(id, novel))
        for (person in listOf(victim, witness)) db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(id, person))
        suspend fun stored() = checkNotNull(db.timelineDao().getEventById(id))
        suspend fun died(person: Long) = db.characterStateChangeDao().getChangesByField(person, CharacterStateChange.KEY_DEATH).singleOrNull()
        suspend fun subjects() = db.timelineDao().getCrossRefsByEventIds(listOf(id)).associate { it.characterId to it.isSubject }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.timelineFragment) }
                await(scenario) { timeline(it)?.view != null }

                // 미확인 두 명 중 한 명을 고르고, 회전해도 고른 것이 남는다.
                edit(scenario, stored())
                await(scenario) { chips(it).map { chip -> chip.text.toString() }.toSet() ==
                    setOf(text(R.string.event_subject_undecided, victimName), text(R.string.event_subject_undecided, witnessName)) }
                tapChip(scenario, victimName)
                tapChip(scenario, witnessName)
                tapChip(scenario, witnessName)
                capture(scenario, "subjects")
                scenario.recreate()
                await(scenario) { chips(it).associate { chip -> chip.text.toString() to chip.isChecked } ==
                    mapOf(victimName to true, witnessName to false) }
                save(scenario)
                awaitData { subjects() == mapOf(victim to true, witness to false) }
                assertEquals(1300, died(victim)?.year)
                assertEquals(null, died(witness))

                // 캐릭터 쪽 날짜를 다르게 고친 뒤 사건을 옮기면 묻는다.
                db.characterStateChangeDao().update(checkNotNull(died(victim)).copy(year = 1305, newValue = "1305"))
                awaitClosed(scenario)
                edit(scenario, stored())
                await(scenario) { chips(it).size == 2 }
                scenario.onActivity { dialogView(it)!!.findViewById<TextView>(R.id.editMonth).text = "6" }
                save(scenario)
                awaitText(text(R.string.event_date_conflict_title))
                screenshot("conflict")
                tapText(text(R.string.event_date_conflict_adopt))
                awaitData { died(victim)?.let { it.year == 1300 && it.month == 6 } == true }
                awaitClosed(scenario)

                // 기본은 사건만 지운다. 창을 취소하면 아무것도 바뀌지 않는다.
                val event = stored()
                confirmDelete(scenario, event)
                awaitText(text(R.string.event_delete_life_hint))
                screenshot("delete")
                val row = find { it.text?.startsWith(victimName) == true && it.isCheckable }
                assertFalse(checkNotNull(row).isChecked)
                assertEquals(null, find { it.text?.startsWith(witnessName) == true && it.isCheckable })
                tapText(text(R.string.cancel))
                assertEquals(event, db.timelineDao().getEventById(id))
                confirmDelete(scenario, event)
                awaitText(text(R.string.event_delete_life_hint))
                tapButton(text(R.string.delete))
                awaitData { db.timelineDao().getEventById(id) == null }
                assertEquals(1300, died(victim)?.year)
            }
        } finally {
            db.timelineDao().getAllEventsList().filter { it.code == code }.forEach { db.timelineDao().delete(it) }
            for (person in listOf(victim, witness)) db.characterDao().deleteById(person)
            db.novelDao().getNovelById(novel)?.let { db.novelDao().delete(it) }
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
        }
    }

    /** 시점 기록의 순서와 어긋나는 날짜는 저장하지 않고, 편집 창과 입력을 그대로 둔다. */
    @Test fun aDateThatBreaksAStatedOrderStaysInTheEditor() = runBlocking<Unit> {
        val calendar = "clock-$suffix"
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world))
        val person = db.characterDao().insert(Character(name = victimName, novelId = novel))
        val field = db.fieldDefinitionDao().insert(FieldDefinition(universeId = world, key = "form", name = "Form", type = "TEXT"))
        val war = TimelineEvent(year = 1300, month = 5, day = 3, description = "War $suffix", universeId = world, code = "war-$suffix")
        val id = db.timelineDao().insert(war)
        db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(id, novel))
        val records = TemporalRecordRepository(db)
        suspend fun month() = db.timelineDao().getEventById(id)?.month
        try {
            records.registerCalendar(TemporalCalendar(calendar, "Clock $suffix"))
            suspend fun change(code: String, date: Date) = records.create("$code-$suffix", Target(person, field), Kind.CHANGE,
                Content(Time.NewOccurrence("$code-basis-$suffix", calendar, date, Phase.AFTER), Value.Text(code)))
            val first = change("first", Date(1300))
            change("second", Date(1300, 6))
            val links = TemporalEventReferenceRepository(db)
            links.change(links.choices(person, first.code, 0).source, EventSelection(id, war.code, occurs = true))
            records.createOrder("order-$suffix", Time.Occurrence("first-basis-$suffix", Phase.AFTER), Time.Occurrence("second-basis-$suffix", Phase.BEFORE))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.timelineFragment) }
                await(scenario) { timeline(it)?.view != null }
                edit(scenario, checkNotNull(db.timelineDao().getEventById(id)))
                await(scenario) { dialogView(it)?.findViewById<TextView>(R.id.editMonth)?.text?.toString() == "5" }
                scenario.onActivity { dialogView(it)!!.findViewById<TextView>(R.id.editMonth).text = "7" }
                save(scenario)
                awaitText(text(R.string.event_order_conflict_title))
                screenshot("order")
                tapText(text(R.string.confirm))
                assertEquals(5, month())
                await(scenario) { dialogView(it)?.findViewById<TextView>(R.id.editMonth)?.text?.toString() == "7" }
                scenario.onActivity { dialogView(it)!!.findViewById<TextView>(R.id.editMonth).text = "4" }
                save(scenario)
                awaitData { month() == 4 }
                awaitClosed(scenario)
                assertEquals(4, db.temporalRecordDao().basis("first-basis-$suffix")?.month)
            }
        } finally {
            val sqlite = db.openHelper.writableDatabase
            sqlite.execSQL("DELETE FROM temporal_order_links WHERE code = ?", arrayOf("order-$suffix"))
            sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(person))
            sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
            sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            sqlite.execSQL("DELETE FROM timeline_events WHERE id = ?", arrayOf(id))
            db.characterDao().deleteById(person)
            db.novelDao().deleteById(novel)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
        }
    }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun timeline(activity: MainActivity): Fragment? =
        navHost(activity).childFragmentManager.primaryNavigationFragment.takeIf { it is TimelineFragment }
    private fun editor(activity: MainActivity): AlertDialog? =
        (timeline(activity)?.childFragmentManager?.findFragmentByTag(EventEditDialogFragment.TAG) as? EventEditDialogFragment)?.dialog as? AlertDialog
    private fun dialogView(activity: MainActivity): View? = editor(activity)?.window?.decorView
    private fun chips(activity: MainActivity): List<Chip> = dialogView(activity)?.findViewById<ChipGroup>(R.id.eventSubjectGroup)
        ?.let { group: ViewGroup -> (0 until group.childCount).map { group.getChildAt(it) as Chip } }.orEmpty()

    private fun edit(scenario: ActivityScenario<MainActivity>, event: TimelineEvent) =
        scenario.onActivity { EventEditDialogFragment.show(timeline(it)!!.childFragmentManager, event) }.let { }

    private fun tapChip(scenario: ActivityScenario<MainActivity>, name: String) {
        scenario.onActivity { activity -> chips(activity).single { name in it.text }.performClick() }
        instrumentation.waitForIdleSync()
    }

    private fun save(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { assertTrue(editor(it)!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
        instrumentation.waitForIdleSync()
    }

    private fun awaitClosed(scenario: ActivityScenario<MainActivity>) = await(scenario) { editor(it) == null }

    private fun confirmDelete(scenario: ActivityScenario<MainActivity>, event: TimelineEvent) = scenario.onActivity {
        TimelineFragment::class.java.getDeclaredMethod("confirmDeleteEvent", TimelineEvent::class.java)
            .apply { isAccessible = true }.invoke(timeline(it), event)
    }.let { }

    private fun nodes(root: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (root == null) return@sequence
        yield(root)
        for (index in 0 until root.childCount) yieldAll(nodes(root.getChild(index)))
    }
    private fun find(match: (AccessibilityNodeInfo) -> Boolean) = nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull(match)

    private fun awaitText(value: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            find { it.text?.toString() == value }?.let { return it }
            Thread.sleep(50)
        }
        error("화면에 없습니다: $value")
    }
    private fun tapText(value: String) {
        assertTrue(awaitText(value).performAction(AccessibilityNodeInfo.ACTION_CLICK, Bundle()))
        instrumentation.waitForIdleSync()
    }
    private fun tapButton(value: String) {
        val button = checkNotNull(find { it.text?.toString() == value && it.className == "android.widget.Button" })
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun capture(scenario: ActivityScenario<MainActivity>, name: String) {
        scenario.onActivity { activity -> dialogView(activity)!!.findViewById<View>(R.id.eventSubjectGroup)
            .let { it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height), true) } }
        screenshot(name)
    }
    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(400)
        val file = File(instrumentation.targetContext.getExternalFilesDir(null), "event-subject-$name.png")
        instrumentation.uiAutomation.takeScreenshot()?.let { shot -> file.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private suspend fun awaitData(condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) { if (condition()) return; Thread.sleep(50) }
        fail("저장 결과가 나타나지 않았습니다.")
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
