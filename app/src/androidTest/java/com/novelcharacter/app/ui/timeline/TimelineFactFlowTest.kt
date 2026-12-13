package com.novelcharacter.app.ui.timeline

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CompoundButton
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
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
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.Faction
import com.novelcharacter.app.data.model.FactionMembership
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.Universe
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 연표에서 생애·관계·소속의 원본을 찾고, 고치는 창까지 간다. */
@RunWith(AndroidJUnit4::class)
class TimelineFactFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int, vararg args: Any) = instrumentation.targetContext.getString(id, *args)

    @Test fun lifeRelationshipsAndMembershipsStandAmongEventsAndOpenTheirEditors(): Unit = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val prefs = instrumentation.targetContext.getSharedPreferences("timeline_ui_state", Context.MODE_PRIVATE)
        val before = prefs.all
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world))
        val elsewhere = db.novelDao().insert(Novel(title = "Other $suffix", universeId = world))
        val hero = db.characterDao().insert(Character(name = "Hero $suffix", novelId = novel))
        val rival = db.characterDao().insert(Character(name = "Rival $suffix", novelId = elsewhere))
        val birthEvent = db.timelineDao().insert(TimelineEvent(year = 1300, month = 5, description = "Birth $suffix",
            eventType = TimelineEvent.TYPE_BIRTH, universeId = world))
        val feast = db.timelineDao().insert(TimelineEvent(year = 1302, description = "Feast $suffix", universeId = world))
        try {
            for (id in listOf(birthEvent, feast)) db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(id, novel))
            db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(birthEvent, hero, isSubject = true))
            val changes = db.characterStateChangeDao()
            changes.insert(CharacterStateChange(characterId = hero, year = 1300, month = 5, day = 3, fieldKey = CharacterStateChange.KEY_BIRTH, newValue = "1300"))
            // 0년 사망은 '모름'이고, 일반 생존 표식과 다른 작품 인물의 생애는 여기에 없다.
            changes.insert(CharacterStateChange(characterId = hero, year = 0, fieldKey = CharacterStateChange.KEY_DEATH, newValue = "0"))
            changes.insert(CharacterStateChange(characterId = hero, year = 1301, fieldKey = CharacterStateChange.KEY_ALIVE, newValue = "alive"))
            changes.insert(CharacterStateChange(characterId = rival, year = 1301, fieldKey = CharacterStateChange.KEY_BIRTH, newValue = "1301"))
            val bond = db.characterRelationshipDao().insert(
                CharacterRelationship(characterId1 = rival, characterId2 = hero, relationshipType = "라이벌", isBidirectional = false))
            val history = db.characterRelationshipChangeDao()
            history.insert(CharacterRelationshipChange(relationshipId = bond, year = 1302, relationshipType = "친구", intensity = 7, eventId = feast))
            // 연결한 사건과 해가 다르면 자기 해에 선다.
            history.insert(CharacterRelationshipChange(relationshipId = bond, year = 1304, relationshipType = "연인", intensity = 9,
                description = "고백", isBidirectional = false, eventId = feast))
            val guild = db.factionDao().insert(Faction(universeId = world, name = "Guild $suffix", autoRelationType = "동료"))
            val order = db.factionDao().insert(Faction(universeId = world, name = "Order $suffix", autoRelationType = "동료"))
            db.factionMembershipDao().insert(FactionMembership(factionId = guild, characterId = hero, joinYear = 1301, leaveYear = 1303,
                leaveType = FactionMembership.LEAVE_DEPARTED))
            db.factionMembershipDao().insert(FactionMembership(factionId = order, characterId = hero))

            prefs.edit().putLong("filter_novel_id", novel).remove("filter_character_id").putInt("center_year", 1302).putInt("zoom_level", 4)
                .putBoolean("sort_descending", false).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.timelineFragment) }
                await(scenario) { rows(it) == listOf("Birth $suffix", "Feast $suffix") }
                show(scenario, R.string.timeline_content_all)
                val left = "1301~1303년 · ${text(R.string.faction_member_state_departed)}"
                val unknown = text(R.string.faction_span_unknown)
                val (friend, lover) = "친구 · 강도 7" to text(R.string.temporal_history_entry_note, "연인 · 강도 9", "고백")
                val born = "Book $suffix · Hero $suffix · ${text(R.string.life_info_birth)}"
                await(scenario) { rows(it) == listOf("Birth $suffix", "> =$born", left, "Feast $suffix", "> $friend", left, lover,
                    "# ${text(R.string.temporal_history_date_unknown)} · 2개",
                    "=Book $suffix · Hero $suffix · ${text(R.string.life_info_death)}", unknown) }
                // 가입과 탈퇴가 따로 놓여도 소속은 둘이다.
                await(scenario) { toolbar(it).subtitle.toString() == "사건 2 · 생애 2 · 관계 2 · 소속 2" }
                screenshot("board")

                show(scenario, R.string.timeline_content_life)
                await(scenario) { rows(it).size == 2 && rows(it).first() == "=$born" }
                show(scenario, R.string.relationship_label)
                await(scenario) { rows(it) == listOf(friend, lover) }
                scenario.onActivity { activity ->
                    assertEquals("Other $suffix/Book $suffix · Rival $suffix → Hero $suffix · 관계", item(activity, 1).findViewById<TextView>(R.id.recordTitle).text)
                }
                // 작품과 캐릭터는 관계의 같은 쪽이 함께 맞아야 한다. 상대가 그 작품에 있다고 들어오지 않는다.
                filterCharacter(scenario, rival)
                await(scenario) { rows(it).isEmpty() }
                filterCharacter(scenario, null)
                await(scenario) { rows(it) == listOf(friend, lover) }
                show(scenario, R.string.timeline_content_factions)
                await(scenario) { rows(it) == listOf(left, left, unknown) }

                // 날짜 범위는 사건과 같은 연도로 묻는다. 달력을 고르는 종류로 옮기면 풀린다.
                scenario.onActivity { assertTrue(toolbar(it).menu.performIdentifierAction(R.id.action_timeline_record_dates, 0)) }
                scenario.onActivity { activity ->
                    val dialog = checkNotNull((current(activity)!!.childFragmentManager.findFragmentByTag(TimelineRecordDateDialog.TAG)
                        as TimelineRecordDateDialog).dialog)
                    assertEquals(View.GONE, dialog.findViewById<View>(R.id.recordWindowCalendar).visibility)
                    dialog.findViewById<TextView>(R.id.recordWindowStart).text = "1302"
                    dialog.findViewById<TextView>(R.id.recordWindowEnd).text = "1400"
                    dialog.findViewById<CompoundButton>(R.id.recordWindowUndated).isChecked = false
                }
                screenshot("dates")
                tapText(text(R.string.apply))
                await(scenario) { rows(it) == listOf(left, left) && toolbar(it).subtitle == "1302~1400년" }
                scenario.recreate()
                await(scenario) { timeline(it) != null && rows(it) == listOf(left, left) && toolbar(it).subtitle == "1302~1400년" }
                show(scenario, R.string.temporal_history_change)
                await(scenario) { toolbar(it).subtitle == null }

                show(scenario, R.string.timeline_content_all)
                scenario.onActivity { timeline(it)!!.findViewById<TextView>(R.id.searchEdit).text = "Guild" }
                await(scenario) { rows(it) == listOf(left, left) }
                scenario.onActivity { item(it, 0).performClick() }
                awaitText(text(R.string.faction_departure_edit))
                screenshot("membership")
                tapText(text(R.string.cancel))
                // 다시 그려도 창이 또 뜨지 않고, 돌아가면 보던 연표다.
                scenario.recreate()
                await(scenario) { current(it)?.view?.findViewById<View>(R.id.factionSection) != null }
                Thread.sleep(800)
                assertTrue(find { it.text?.toString() == text(R.string.faction_departure_edit) } == null)
                scenario.onActivity { navHost(it).navController.navigateUp() }
                await(scenario) { rows(it) == listOf(left, left) }

                scenario.onActivity { timeline(it)!!.findViewById<TextView>(R.id.searchEdit).text = "연인" }
                await(scenario) { rows(it) == listOf(lover) }
                scenario.onActivity { item(it, 0).performClick() }
                awaitText("1304")
                tapText(text(R.string.cancel))
                scenario.onActivity { navHost(it).navController.navigateUp() }
                await(scenario) { rows(it) == listOf(lover) }

                scenario.onActivity { timeline(it)!!.findViewById<TextView>(R.id.searchEdit).text = text(R.string.life_info_birth) }
                await(scenario) { rows(it) == listOf("=$born") }
                scenario.onActivity { item(it, 0).performClick() }
                awaitText(text(R.string.edit_or_delete))
                screenshot("life")
                tapText(text(R.string.cancel))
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
            for (id in listOf(birthEvent, feast)) sqlite.execSQL("DELETE FROM timeline_events WHERE id = ?", arrayOf<Any>(id))
            for (person in listOf(hero, rival)) db.characterDao().deleteById(person)
            for (id in listOf(novel, elsewhere)) db.novelDao().deleteById(id)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
        }
    }

    /** 사건은 설명, 기록은 값(값이 없으면 `=제목`), 사건에 묶인 기록은 `>`, 구역과 더 보기는 `#`으로 적은 목록. */
    private fun rows(activity: MainActivity): List<String> {
        val list = timeline(activity)?.findViewById<RecyclerView>(R.id.timelineRecyclerView) ?: return emptyList()
        val adapter = list.adapter ?: return emptyList()
        val nested = activity.resources.getDimensionPixelSize(R.dimen.timeline_nested_record_start)
        return (0 until adapter.itemCount).map { position ->
            val holder = adapter.createViewHolder(list, adapter.getItemViewType(position)).also { adapter.bindViewHolder(it, position) }.itemView
            val value = holder.findViewById<TextView>(R.id.recordValue)
            val title = holder.findViewById<TextView>(R.id.recordTitle)
            val text = value?.takeIf { it.visibility == View.VISIBLE }?.text ?: "=${title?.text}"
            when {
                value == null -> holder.findViewById<TextView>(R.id.descriptionText).text.toString()
                title.visibility != View.VISIBLE -> "# ${holder.findViewById<TextView>(R.id.recordDate).text}"
                else -> (if (holder.paddingStart == nested) "> " else "") + text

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

    private fun filterCharacter(scenario: ActivityScenario<MainActivity>, characterId: Long?) = scenario.onActivity {
        ViewModelProvider(checkNotNull(current(it)))[TimelineViewModel::class.java].setFilterCharacter(characterId)
    }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun current(activity: MainActivity) = navHost(activity).childFragmentManager.primaryNavigationFragment
    private fun timeline(activity: MainActivity): View? = (current(activity) as? TimelineFragment)?.view
    private fun toolbar(activity: MainActivity): MaterialToolbar = checkNotNull(timeline(activity)).findViewById(R.id.toolbar)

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
        File(instrumentation.targetContext.getExternalFilesDir(null), "facts-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
