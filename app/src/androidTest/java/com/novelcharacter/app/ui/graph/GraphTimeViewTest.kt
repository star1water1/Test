package com.novelcharacter.app.ui.graph

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.share.PdfConfig
import com.novelcharacter.app.share.PdfExporter
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 관계도의 시간 보기가 그해의 기록된 이름을 쓴다. */
@RunWith(AndroidJUnit4::class)
class GraphTimeViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val db = (context.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(6)

    @Test fun theYearChoosesTheRecordedName(): Unit = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val prefs = context.getSharedPreferences("graph_ui_state", Context.MODE_PRIVATE)
        val before = prefs.all
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world, standardYear = 1285))
        val hero = db.characterDao().insert(Character(name = "Ignis $suffix", novelId = novel))
        val rival = db.characterDao().insert(Character(name = "Rival $suffix", novelId = novel))
        val calendar = "clock-$suffix"
        try {
            val friends = db.characterRelationshipDao().insert(
                CharacterRelationship(characterId1 = hero, characterId2 = rival, relationshipType = "친구"))
            // 첫 이름 기록보다 앞선 해도 슬라이더 범위에 들게 한다.
            db.characterRelationshipChangeDao().insert(
                CharacterRelationshipChange(relationshipId = friends, year = 1270, relationshipType = "친구"))
            val repo = TemporalRecordRepository(db)
            repo.applyNovelCalendar(repo.planNovelCalendar(novel, CalendarSelection.Create(TemporalCalendar(calendar, "Clock $suffix"))))
            for ((year, name) in listOf(1280 to "Flame $suffix", 1290 to "Ignis $suffix")) {
                repo.create("$year-$suffix", Target(hero, TemporalSubject.NAME), Kind.OBSERVATION,
                    Content(Time.PeriodEnd(calendar, Date(year)), Value.Text(TemporalName(name).encode())))
            }
            // PDF도 프로필 값은 그대로 두고 기준연도의 기록이 다르다고 적는다.
            val html = PdfExporter(context).generateHtml(PdfConfig(world, listOf(novel), listOf(hero)))
            assertTrue(html, "작품 기준연도 1285년" in html && "1285년 기록은 Flame $suffix" in html && ">Ignis $suffix<" in html)

            prefs.edit().clear().putLong("universe_id", world).putLong("novel_id", novel).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.analysisFragment, bundleOf("startTab" to 1)) }
                await(scenario) { labels(it) == setOf("Ignis $suffix", "Rival $suffix") }
                scenario.onActivity { assertEquals(View.GONE, view(it)!!.findViewById<View>(R.id.graphNameNotice).visibility) }

                show(scenario, 1284f)
                await(scenario) { labels(it) == setOf("Flame $suffix", "Rival $suffix") }
                await(scenario) { notice(it) == context.getString(R.string.graph_recorded_names, 1) }
                screenshot("recorded")

                // 첫 기록보다 앞선 해는 기록이 답하지 않는다 — 지금 이름을 쓰고 그렇다고 말한다.
                show(scenario, 1279f)
                await(scenario) { labels(it) == setOf("Ignis $suffix", "Rival $suffix") && notice(it) == context.getString(R.string.graph_recorded_names_undecided, 0, 1) }
                show(scenario, 1290f)
                await(scenario) { labels(it) == setOf("Ignis $suffix", "Rival $suffix") && notice(it) == context.getString(R.string.graph_recorded_names, 1) }

                scenario.onActivity { view(it)!!.findViewById<MaterialSwitch>(R.id.switchTimeView).isChecked = false }
                await(scenario) { view(it)!!.findViewById<View>(R.id.graphNameNotice).visibility == View.GONE }
            }
        } finally {
            prefs.edit().clear().apply {
                for ((key, value) in before) when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value)
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                    is Float -> putFloat(key, value)
                }
            }.commit()
            val sqlite = db.openHelper.writableDatabase
            sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf<Any>(hero))
            for (id in listOf(hero, rival)) db.characterDao().deleteById(id)
            db.novelDao().deleteById(novel)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
            sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf<Any>(calendar))
            sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf<Any>(calendar))
        }
    }

    /** 슬라이더의 해는 시간 보기를 켤 때 읽힌다. */
    private fun show(scenario: ActivityScenario<MainActivity>, year: Float) = scenario.onActivity {
        val switch = view(it)!!.findViewById<MaterialSwitch>(R.id.switchTimeView)
        switch.isChecked = false
        view(it)!!.findViewById<Slider>(R.id.graphYearSlider).value = year
        switch.isChecked = true
    }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun view(activity: MainActivity): View? = navHost(activity).childFragmentManager.primaryNavigationFragment
        ?.childFragmentManager?.fragments?.filterIsInstance<RelationshipGraphFragment>()?.firstOrNull()?.view
    private fun notice(activity: MainActivity) = view(activity)?.findViewById<TextView>(R.id.graphNameNotice)?.text?.toString()

    @Suppress("UNCHECKED_CAST")
    private fun labels(activity: MainActivity): Set<String> {
        val graph = view(activity)?.findViewById<RelationshipGraphView>(R.id.graphView) ?: return emptySet()
        val nodes = RelationshipGraphView::class.java.getDeclaredField("nodes").apply { isAccessible = true }.get(graph) as List<GraphNode>
        return nodes.mapTo(hashSetOf()) { it.label }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var met = false
            scenario.onActivity { met = condition(it) }
            if (met) return
            Thread.sleep(50)
        }
        screenshot("timeout")
        var seen = ""
        scenario.onActivity { seen = "${labels(it)} ${notice(it)}" }
        fail("Timed out at $seen")
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(500)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(context.getExternalFilesDir(null), "graph-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
