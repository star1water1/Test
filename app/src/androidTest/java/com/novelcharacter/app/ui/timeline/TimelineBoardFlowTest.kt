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
import androidx.navigation.fragment.NavHostFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.appbar.MaterialToolbar
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalEventTimes
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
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

/** 연표 `전체`에서 사건 아래에 기록이 펼쳐지고, 사건에서 바로 변화를 적으러 간다. */
@RunWith(AndroidJUnit4::class)
class TimelineBoardFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int, vararg args: Any) = instrumentation.targetContext.getString(id, *args)
    private fun name(first: String) = Value.Text(TemporalName(first, "", first).encode())

    @Test fun recordsUnfoldUnderTheirEventAndAChangeStartsFromIt() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val prefs = instrumentation.targetContext.getSharedPreferences("timeline_ui_state", Context.MODE_PRIVATE)
        val (clock, other) = "clock-$suffix" to "other-$suffix"
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world))
        val hero = db.characterDao().insert(Character(name = "Hero $suffix", novelId = novel))
        val rival = db.characterDao().insert(Character(name = "Rival $suffix", novelId = novel))
        val fire = TimelineEvent(year = 1300, month = 5, description = "Fire $suffix", universeId = world, code = "fire-$suffix")
        val fireId = db.timelineDao().insert(fire)
        val quietId = db.timelineDao().insert(TimelineEvent(year = 1303, description = "Quiet $suffix", universeId = world, code = "quiet-$suffix"))
        for (id in listOf(fireId, quietId)) db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(id, novel))
        db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(fireId, rival))
        val repo = TemporalRecordRepository(db)
        val target = Target(hero, TemporalSubject.NAME)
        try {
            repo.registerCalendar(TemporalCalendar(clock, "Clock $suffix"))
            repo.registerCalendar(TemporalCalendar(other, "Other $suffix"))
            repo.applyNovelCalendar(repo.planNovelCalendar(novel, CalendarSelection.Existing(clock)))
            repo.create("after-$suffix", target, Kind.CHANGE, Content(Time.NewOccurrence("burn-$suffix", clock, Date(1300, 5), Phase.AFTER), name("Ignis")))
            repo.create("before-$suffix", target, Kind.OBSERVATION, Content(Time.Occurrence("burn-$suffix", Phase.BEFORE), name("Flame")))
            TemporalEventTimes(db).occurAt(checkNotNull(db.temporalRecordDao().basis("burn-$suffix")), fire.copy(id = fireId), checkNotNull(fire.code), clock)
            repo.create("alone-$suffix", target, Kind.OBSERVATION, Content(Time.PeriodEnd(clock, Date(1301)), name("Ignis")))
            repo.create("undated-$suffix", target, Kind.CHANGE, Content(Time.NewOccurrence("someday-$suffix", clock, null, Phase.AFTER), name("Ash")))
            for (year in 1..5) {
                repo.create("other-$year-$suffix", target, Kind.OBSERVATION, Content(Time.PeriodEnd(other, Date(year)), name("Old $year")))
            }
            prefs.edit().putLong("filter_novel_id", novel).remove("filter_character_id").putInt("center_year", 1301).putInt("zoom_level", 4)
                .putBoolean("sort_descending", false).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.timelineFragment) }
                await(scenario) { rows(it) == listOf("Fire $suffix", "Quiet $suffix") }
                show(scenario, R.string.timeline_content_all)
                val board = listOf("Fire $suffix", "> Flame", "> Ignis", "Ignis", "Quiet $suffix", "# ${text(R.string.temporal_history_date_unknown)} · 1개",
                    "Ash", "# Other $suffix · 5개", "Old 1", "Old 2", "Old 3", "# ${text(R.string.timeline_records_more, 2)}")
                await(scenario) { rows(it) == board }
                await(scenario) { toolbar(it).subtitle.toString() == "사건 2 · 변화 2 · 값 확인 7" }
                screenshot("board")

                // 접어 둔 나머지를 편다.
                scenario.onActivity { activity -> item(activity, board.lastIndex).performClick() }
                await(scenario) { rows(it) == board.dropLast(1) + listOf("Old 4", "Old 5") }

                // 검색은 사건과 기록을 따로 찾는다. 사건이 걸러져도 그 기록은 제 날짜에 남는다.
                scenario.onActivity { timeline(it)!!.findViewById<TextView>(R.id.searchEdit).text = "Flame" }
                await(scenario) { rows(it) == listOf("Flame") }
                scenario.onActivity { timeline(it)!!.findViewById<TextView>(R.id.searchEdit).text = "" }
                await(scenario) { rows(it).size == board.size + 1 }

                // 사건을 보던 자리에서 바로 변화를 적으러 간다. 관련 인물이 먼저 나온다.
                scenario.onActivity { activity -> item(activity, 0).performLongClick() }
                tapText(text(R.string.timeline_record_change))
                awaitText(text(R.string.timeline_record_change_related, "Rival $suffix · Book $suffix"))
                screenshot("who")
                tapText("Hero $suffix · Book $suffix")
                await(scenario) { form(it, R.id.changeTarget) == "Hero $suffix" }
                await(scenario) { form(it, R.id.changeEvent)?.contains("Fire $suffix") == true }
                screenshot("change")
                scenario.onActivity { navHost(it).navController.navigateUp() }
                await(scenario) { timeline(it) != null && toolbar(it).title == text(R.string.timeline_content_heading, text(R.string.timeline_content_all)) }

                // 연대 묶음에서도 기록 수를 함께 센다.
                scenario.onActivity { timeline(it)!!.findViewById<View>(R.id.btnZoomOut).performClick() }
                await(scenario) { rows(it).firstOrNull() == "${text(R.string.event_count_format, 2)} · ${text(R.string.timeline_group_records, 3)}" }
                show(scenario, R.string.timeline_content_events)
                await(scenario) { rows(it) == listOf(text(R.string.event_count_format, 2)) }
            }
        } finally {
            prefs.edit().remove("filter_novel_id").remove("center_year").remove("zoom_level").commit()
            val sqlite = db.openHelper.writableDatabase
            for (person in listOf(hero, rival)) sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf<Any>(person))
            for (id in listOf(fireId, quietId)) sqlite.execSQL("DELETE FROM timeline_events WHERE id = ?", arrayOf<Any>(id))
            for (person in listOf(hero, rival)) db.characterDao().deleteById(person)
            db.novelDao().deleteById(novel)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
            for (calendar in listOf(clock, other)) {
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf<Any>(calendar))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf<Any>(calendar))
            }
        }
    }

    /** 사건은 설명, 기록은 값, 사건에 묶인 기록은 `>`, 구역과 더 보기는 `#`으로 적은 목록. */
    private fun rows(activity: MainActivity): List<String> {
        val list = timeline(activity)?.findViewById<RecyclerView>(R.id.timelineRecyclerView) ?: return emptyList()
        val adapter = list.adapter ?: return emptyList()
        val (plain, nested) = listOf(R.dimen.timeline_record_start, R.dimen.timeline_nested_record_start).map(activity.resources::getDimensionPixelSize)
        return (0 until adapter.itemCount).map { position ->
            val holder = adapter.createViewHolder(list, adapter.getItemViewType(position)).also { adapter.bindViewHolder(it, position) }.itemView
            val value = holder.findViewById<TextView>(R.id.recordValue)
            when {
                value == null -> holder.findViewById<TextView>(R.id.descriptionText).text.toString()
                value.visibility != View.VISIBLE -> "# ${holder.findViewById<TextView>(R.id.recordDate).text}"
                holder.paddingStart == nested -> "> ${value.text}"
                else -> value.text.toString().also { assertEquals(plain, holder.paddingStart) }
            }
        }
    }

    private fun item(activity: MainActivity, position: Int): View {
        val list = checkNotNull(timeline(activity)).findViewById<RecyclerView>(R.id.timelineRecyclerView)
        val adapter = checkNotNull(list.adapter)
        return adapter.createViewHolder(list, adapter.getItemViewType(position)).also { adapter.bindViewHolder(it, position) }.itemView
    }

    private fun show(scenario: ActivityScenario<MainActivity>, choice: Int) {
        scenario.onActivity { assertTrue(toolbar(it).menu.performIdentifierAction(R.id.action_timeline_content, 0)) }
        // 작은 화면에서는 지금 고른 종류가 맨 위로 와서 앞의 종류가 가려진다.
        awaitText(text(R.string.timeline_content_menu))
        for (direction in listOf(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            var steps = 0
            while (find { it.text?.toString() == text(choice) } == null && steps++ < 8) {
                find { it.isScrollable }?.performAction(direction)
                Thread.sleep(200)
            }
        }
        tapText(text(choice))
    }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun current(activity: MainActivity) = navHost(activity).childFragmentManager.primaryNavigationFragment
    private fun timeline(activity: MainActivity): View? = (current(activity) as? TimelineFragment)?.view
    private fun toolbar(activity: MainActivity): MaterialToolbar = checkNotNull(timeline(activity)).findViewById(R.id.toolbar)
    private fun form(activity: MainActivity, id: Int): String? = current(activity)?.view?.findViewById<TextView>(id)?.text?.toString()

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var seen: List<String> = emptyList()
        while (SystemClock.uptimeMillis() < deadline) {
            var met = false
            scenario.onActivity { met = condition(it); seen = rows(it) }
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
        File(instrumentation.targetContext.getExternalFilesDir(null), "board-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
