package com.novelcharacter.app.ui.timeline

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.children
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.EventFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalEventTimes
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.ui.character.TemporalCompareDialog
import com.novelcharacter.app.ui.character.TemporalHistorySheet
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 사건을 누르면 편집이 아니라 읽기 화면이 열리고, 거기서 기록·전후 비교·편집으로 갔다가 돌아온다(설계 4.4). */
@RunWith(AndroidJUnit4::class)
class EventDetailFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int, vararg args: Any) = instrumentation.targetContext.getString(id, *args)

    @Test fun anEventIsReadBeforeItIsEditedAndItsRecordsLeadBackToIt(): Unit = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val prefs = instrumentation.targetContext.getSharedPreferences("timeline_ui_state", Context.MODE_PRIVATE)
        val before = prefs.all
        val clock = "clock-$suffix"
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world))
        val (hero, rival, witness) = listOf("Hero", "Rival", "Witness").map { db.characterDao().insert(Character(name = "$it $suffix", novelId = novel)) }
        val title = db.fieldDefinitionDao().insert(FieldDefinition(universeId = world, key = "title", name = "Title", type = "TEXT"))
        val place = db.fieldDefinitionDao().insert(FieldDefinition(universeId = world, key = "place", name = "Place", type = "TEXT",
            entityType = FieldDefinition.ENTITY_EVENT))
        val fire = TimelineEvent(year = 1300, month = 5, description = "Fire $suffix", universeId = world, code = "fire-$suffix")
        val fireId = db.timelineDao().insert(fire)
        val quietId = db.timelineDao().insert(TimelineEvent(year = 1300, description = "Quiet $suffix", universeId = world))
        try {
            for (id in listOf(fireId, quietId)) db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(id, novel))
            db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(fireId, witness))
            db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(quietId, witness))
            // 카드에 표시하지 않는 필드도 상세에서는 읽힌다.
            db.eventFieldValueDao().insertAll(listOf(EventFieldValue(eventId = fireId, fieldDefinitionId = place, value = "Tower")))
            val repo = TemporalRecordRepository(db)
            repo.registerCalendar(TemporalCalendar(clock, "Clock $suffix"))
            suspend fun record(code: String, person: Long, kind: Kind, time: Time, value: String) =
                repo.create("$code-$suffix", Target(person, title), kind, Content(time, Value.Text(value)))
            record("after", hero, Kind.CHANGE, Time.NewOccurrence("burn-$suffix", clock, Date(1300, 5), Phase.AFTER), "Ignis")
            record("before", hero, Kind.OBSERVATION, Time.Occurrence("burn-$suffix", Phase.BEFORE), "Flame")
            record("rival", rival, Kind.CHANGE, Time.Occurrence("burn-$suffix", Phase.AFTER), "Rex")
            TemporalEventTimes(db).occurAt(checkNotNull(db.temporalRecordDao().basis("burn-$suffix")), fire.copy(id = fireId), checkNotNull(fire.code), clock)
            val later = record("later", hero, Kind.OBSERVATION, Time.PeriodEnd(clock, Date(1301)), "Ash")
            TemporalEventReferenceRepository(db).let { links ->
                links.change(links.choices(hero, later.code, 0).source, EventSelection(fireId, checkNotNull(fire.code), occurs = false))
            }
            val bond = db.characterRelationshipDao().insert(CharacterRelationship(characterId1 = rival, characterId2 = hero, relationshipType = "라이벌"))
            // 같은 사건에 연결해도 날짜가 다르면 거기서 일어난 변화가 아니라 참고다.
            for ((year, type) in listOf(1300 to "친구", 1304 to "연인")) db.characterRelationshipChangeDao().insert(
                CharacterRelationshipChange(relationshipId = bond, year = year, relationshipType = type, intensity = 7, eventId = fireId))
            val (friend, lover) = "친구 · 강도 7" to "연인 · 강도 7"

            prefs.edit().putLong("filter_novel_id", novel).remove("filter_character_id").putInt("center_year", 1300).putInt("zoom_level", 4)
                .putBoolean("sort_descending", false).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.timelineFragment) }
                // 시험이 방금 넣은 인물이 목록에 온 뒤에 고른다.
                await(scenario) { activity -> model(activity)?.filteredCharacters?.value?.any { it.id == hero } == true }
                scenario.onActivity { model(it)!!.setFilterCharacter(hero) }
                tapEvent(scenario, R.id.timelineRecyclerView, "Fire $suffix")
                val closed = text(R.string.event_detail_others_show, 1)
                await(scenario) { list(it, R.id.eventRecords) == listOf("Flame", friend, "Ignis", "# $closed") }
                scenario.onActivity {
                    assertEquals(setOf("Ash", lover), list(it, R.id.eventCitations).toSet())
                    assertEquals("Fire $suffix", shown(it, R.id.eventText))
                    assertEquals(text(R.string.card_field_line_format, "Place", "Tower"), shown(it, R.id.eventFields))
                    assertEquals("Witness $suffix", shown(it, R.id.eventPeople))
                    assertEquals(null, shown(it, R.id.eventRecordsEmpty))
                }
                screenshot("open")

                // 다른 인물의 기록은 펼쳐야 보이고, 다시 그려도 펼친 채다.
                scenario.onActivity { row(it, R.id.eventRecords, 3).performClick() }
                val opened = listOf("Flame", friend, "Ignis", "# ${text(R.string.event_detail_others_hide, 1)}", "Rex")
                await(scenario) { list(it, R.id.eventRecords) == opened }
                scenario.recreate()
                await(scenario) { list(it, R.id.eventRecords) == opened }

                // 보고 있던 인물의 직전과 직후를 바로 견준다.
                tap(scenario, R.id.compareAroundEvent)
                await(scenario) { activity -> dialog(activity, TemporalCompareDialog.TAG)?.let { view ->
                    // 좁은 화면에서는 값 앞에 어느 쪽인지 함께 적는다.
                    listOf("Flame", "Ignis").all { value -> all(view).any { it.endsWith(value) } }
                } == true }
                screenshot("compare")
                close(scenario, TemporalCompareDialog.TAG)

                // 기록에서 변화를 적으러 갔다가 돌아오면 사건이 그대로 열려 있다.
                scenario.onActivity { row(it, R.id.eventRecords, 2).performClick() }
                await(scenario) { dialog(it, TemporalHistorySheet.TAG)?.findViewById<View>(R.id.openTemporalChange)?.isShown == true }
                scenario.onActivity { dialog(it, TemporalHistorySheet.TAG)!!.findViewById<View>(R.id.openTemporalChange).performClick() }
                await(scenario) { form(it, R.id.changeTarget) == "Hero $suffix" }
                back(scenario)
                await(scenario) { list(it, R.id.eventRecords) == opened && dialog(it, TemporalHistorySheet.TAG) == null }
                tap(scenario, R.id.recordEventChange)
                await(scenario) { form(it, R.id.changeTarget) == "Hero $suffix" && form(it, R.id.changeEvent)?.contains("Fire $suffix") == true }
                back(scenario)
                await(scenario) { list(it, R.id.eventRecords) == opened }

                // 관계의 원본은 그 편집 창이 있는 캐릭터 상세에서 연다.
                scenario.onActivity { activity ->
                    row(activity, R.id.eventCitations, list(activity, R.id.eventCitations).indexOf(lover)).performClick()
                }
                awaitText("1304")
                tapText(text(R.string.cancel))
                back(scenario)
                await(scenario) { list(it, R.id.eventRecords) == opened }

                // 편집 창은 그 위에 열리고, 저장된 내용은 바로 보인다.
                tap(scenario, R.id.editEvent)
                await(scenario) { dialog(it, EventEditDialogFragment.TAG) != null }
                close(scenario, EventEditDialogFragment.TAG)
                db.timelineDao().update(fire.copy(id = fireId, description = "Blaze $suffix"))
                await(scenario) { shown(it, R.id.eventText) == "Blaze $suffix" }
                close(scenario, EventDetailSheet.TAG)

                // 일어난 기록이 없는 사건은 전후를 나눌 수 없다고 말한다.
                tapCharacterEvent(scenario, witness, "Quiet $suffix")
                await(scenario) { shown(it, R.id.compareUnavailable) != null && shown(it, R.id.eventRecordsEmpty) == text(R.string.event_detail_records_empty) }
                close(scenario, EventDetailSheet.TAG)
                tapEvent(scenario, R.id.eventsRecyclerView, "Blaze $suffix")
                await(scenario) { list(it, R.id.eventRecords) == listOf("# ${text(R.string.event_detail_others_show, 4)}") }
                scenario.onActivity {
                    assertEquals(text(R.string.event_detail_records_others_only), shown(it, R.id.eventRecordsEmpty))
                    assertEquals(listOf("# ${text(R.string.event_detail_others_show, 2)}"), list(it, R.id.eventCitations))
                }
                screenshot("others")
                // 관련 인물은 기록이 없어도 같은 사건의 앞뒤를 볼 수 있다.
                tap(scenario, R.id.compareAroundEvent)
                await(scenario) { activity -> dialog(activity, TemporalCompareDialog.TAG)?.let { "Witness $suffix" in all(it) } == true }
                close(scenario, TemporalCompareDialog.TAG)
                db.timelineDao().deleteById(fireId)
                await(scenario) { dialog(it, EventDetailSheet.TAG) == null }
            }
        } finally {
            prefs.edit().clear().apply {
                for ((key, value) in before) when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value)
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                }
            }.commit()
            val sqlite = db.openHelper.writableDatabase
            for (person in listOf(hero, rival)) sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf<Any>(person))
            for (id in listOf(fireId, quietId)) sqlite.execSQL("DELETE FROM timeline_events WHERE id = ?", arrayOf<Any>(id))
            for (person in listOf(hero, rival, witness)) db.characterDao().deleteById(person)
            db.novelDao().deleteById(novel)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
            sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf<Any>(clock))
            sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf<Any>(clock))
        }
    }

    private fun model(activity: MainActivity): TimelineViewModel? =
        (current(activity) as? TimelineFragment)?.takeIf { it.view != null }?.let { ViewModelProvider(it)[TimelineViewModel::class.java] }

    private fun tapCharacterEvent(scenario: ActivityScenario<MainActivity>, person: Long, description: String) {
        scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to person)) }
        tapEvent(scenario, R.id.eventsRecyclerView, description)
    }

    private fun tapEvent(scenario: ActivityScenario<MainActivity>, list: Int, description: String) {
        fun find(activity: MainActivity): View? {
            val view = current(activity)?.view?.findViewById<RecyclerView>(list) ?: return null
            val adapter = view.adapter ?: return null
            return (0 until adapter.itemCount).map { position ->
                adapter.createViewHolder(view, adapter.getItemViewType(position)).also { adapter.bindViewHolder(it, position) }.itemView
            }.firstOrNull { it.findViewById<TextView>(R.id.descriptionText)?.text?.toString() == description }
        }
        await(scenario) { find(it) != null }
        scenario.onActivity { find(it)!!.performClick() }
    }

    private fun dialog(activity: MainActivity, tag: String): View? =
        (current(activity)?.childFragmentManager?.findFragmentByTag(tag) as? DialogFragment)?.dialog?.window?.decorView
    private fun sheet(activity: MainActivity) = dialog(activity, EventDetailSheet.TAG)

    /** 값, 값이 없으면 `=제목`, 펼치고 접는 줄은 `#`으로 적은 목록. */
    private fun list(activity: MainActivity, id: Int): List<String> = sheet(activity)?.findViewById<ViewGroup>(id)?.children?.map { row ->
        val (date, title, value) = listOf(R.id.recordDate, R.id.recordTitle, R.id.recordValue).map { row.findViewById<TextView>(it) }
        when {
            title.visibility != View.VISIBLE -> "# ${date.text}"
            value.visibility != View.VISIBLE -> "=${title.text}"
            else -> value.text.toString()
        }
    }?.toList().orEmpty()

    private fun row(activity: MainActivity, id: Int, position: Int): View = checkNotNull(sheet(activity)).findViewById<ViewGroup>(id).getChildAt(position)
    private fun shown(activity: MainActivity, id: Int): String? =
        sheet(activity)?.findViewById<TextView>(id)?.takeIf { it.isShown }?.text?.toString()
    private fun all(view: View): List<String> = when (view) {
        is ViewGroup -> view.children.flatMap { all(it) }.toList()
        is TextView -> listOf(view.text.toString())
        else -> emptyList()
    }

    private fun tap(scenario: ActivityScenario<MainActivity>, id: Int) {
        await(scenario) { sheet(it)?.findViewById<View>(id)?.isShown == true }
        scenario.onActivity { assertTrue(sheet(it)!!.findViewById<View>(id).performClick()) }
    }

    private fun close(scenario: ActivityScenario<MainActivity>, tag: String) {
        scenario.onActivity { (current(it)!!.childFragmentManager.findFragmentByTag(tag) as DialogFragment).dismiss() }
        await(scenario) { dialog(it, tag) == null }
    }

    private fun back(scenario: ActivityScenario<MainActivity>) = scenario.onActivity { navHost(it).navController.navigateUp() }.let { }

    private fun form(activity: MainActivity, id: Int): String? = current(activity)?.view?.findViewById<TextView>(id)?.text?.toString()

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun current(activity: MainActivity) = navHost(activity).childFragmentManager.primaryNavigationFragment

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var seen: List<String> = emptyList()
        while (SystemClock.uptimeMillis() < deadline) {
            var met = false
            scenario.onActivity { met = condition(it); seen = list(it, R.id.eventRecords) }
            if (met) return
            Thread.sleep(80)
        }
        screenshot("timeout")
        fail("Timed out with $seen")
    }

    private fun find(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (match(node)) return node
            for (index in 0 until node.childCount) search(node.getChild(index))?.let { return it }
            return null
        }
        return search(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun awaitText(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            find { it.text?.toString() == text }?.let { return it }
            Thread.sleep(80)
        }
        screenshot("timeout")
        throw AssertionError("No text $text")
    }

    private fun tapText(text: String) {
        val clickable = generateSequence(awaitText(text)) { it.parent }.first { it.isClickable }
        assertTrue(clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(400)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(instrumentation.targetContext.getExternalFilesDir(null), "detail-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
