package com.novelcharacter.app.ui.character

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.appbar.MaterialToolbar
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.FieldDefinition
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

/** 상세에서 보고 있는 해의 모습이 시점 기록을 읽고, 그 모습 그대로 공유된다(설계 11.1). */
@RunWith(AndroidJUnit4::class)
class CharacterYearShareTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val db = (instrumentation.targetContext.applicationContext as NovelCharacterApp).database
    private val suffix = UUID.randomUUID().toString().take(8)
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test fun theYearOnScreenReadsTheRecordsAndIsSharedAsItIs(): Unit = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val now = image("now", Color.BLUE)
        val young = image("young", Color.RED)
        val world = db.universeDao().insert(Universe(name = "World $suffix"))
        val novel = db.novelDao().insert(Novel(title = "Book $suffix", universeId = world, standardYear = 1283))
        val hero = db.characterDao().insert(Character(name = "Ignis", novelId = novel, anotherName = "Ash",
            imagePaths = """["${now.path}","${young.path}"]""", representativeImagePath = now.path))
        val (friend, mentor) = listOf("Friend", "Mentor").map { db.characterDao().insert(Character(name = "$it $suffix", novelId = novel)) }
        suspend fun field(key: String, name: String, value: String?, type: String = "TEXT", config: String = "{}"): Long =
            db.fieldDefinitionDao().insert(FieldDefinition(universeId = world, key = key, name = name, type = type, config = config)).also { id ->
                value?.let { db.characterFieldValueDao().insert(CharacterFieldValue(characterId = hero, fieldDefinitionId = id, value = it)) }
            }
        val title = field("title", "Title", "King")
        val power = field("power", "Power", null, "NUMBER")
        field("home", "Home", "Tower")
        field("double", "Double", null, "CALCULATED", """{"formula":"field('power') * 2"}""")
        val monitor = Instrumentation.ActivityMonitor(IntentFilter(Intent.ACTION_CHOOSER), Instrumentation.ActivityResult(Activity.RESULT_OK, null), true)
        instrumentation.addMonitor(monitor)
        try {
            val repo = TemporalRecordRepository(db)
            suspend fun change(code: String, target: Target, year: Int?, value: Value) = repo.create("$code-$suffix", target, Kind.CHANGE,
                Content(Time.NewOccurrence("$code-when-$suffix", "clock-$suffix", year?.let(::Date), Phase.AFTER), value))
            repo.registerCalendar(TemporalCalendar("clock-$suffix", "Clock $suffix"))
            change("knight", Target(hero, title), 1230, Value.Text("Knight"))
            val bonds = listOf(friend, mentor).map {
                db.characterRelationshipDao().insert(CharacterRelationship(characterId1 = hero, characterId2 = it, relationshipType = "Ally")) }
            db.characterRelationshipChangeDao().insert(CharacterRelationshipChange(relationshipId = bonds[0], year = 1220, relationshipType = "Rival"))

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to hero)) }
                await(scenario) { it.findViewById<View>(R.id.btnChooseTimeYear)?.isEnabled == true }
                scenario.onActivity { fragment(it).childFragmentManager.setFragmentResult(CharacterTimeYearDialog.TAG, bundleOf(CharacterTimeYearDialog.YEAR to 1234)) }

                // 작품에 달력이 없으면 기록과 견줄 수 없다고 말하고 기준 프로필을 보인다.
                await(scenario) { label(it) == text(R.string.character_time_scope_unread, 1234) && "Title: King" in rows(it) }
                repo.applyNovelCalendar(repo.planNovelCalendar(novel, CalendarSelection.Existing("clock-$suffix")))
                await(scenario) { label(it) == text(R.string.character_time_scope, 1234) && "Title: Knight" in rows(it) && "Home: Tower" in rows(it) }

                // 저장하는 대로 화면에 온다. 정해지지 않은 값은 고르지 않고 계산에도 전한다.
                change("young", Target(hero, TemporalSubject.NAME), 1200, Value.Text(TemporalName("Flame").encode()))
                change("face", Target(hero, TemporalSubject.IMAGE), 1200, Value.Text(young.path))
                change("three", Target(hero, power), 1210, Value.Text("3"))
                change("four", Target(hero, power), null, Value.Text("4"))
                await(scenario) { activity ->
                    val shown = rows(activity)
                    text(R.string.character_time_row, text(R.string.character_name), "Flame") in shown && "Power: -" in shown && "Double: -" in shown &&
                        shown.any { "확정되지 않음 (3 / 4)" in it || "확정되지 않음 (4 / 3)" in it } && shown.any { "계산에 쓰는 값" in it && "Power" in it } &&
                        views(activity).any { it is ImageView && it.contentDescription == context.temporalImageLabel(young.path) && it.drawable != null }
                }
                screenshot("year-view")
                scenario.recreate()
                await(scenario) { "Title: Knight" in rows(it) && "Power: -" in rows(it) }

                // 다른 해를 보고 있으면 어느 시점을 공유할지 고른다.
                share(scenario)
                screenshot("year-choice")
                click(text(R.string.share_time_year, 1234))
                click(text(R.string.share_card_theme_light))
                val card = File(context.cacheDir, "exports/character_card_$hero.png")
                await(scenario) { monitor.hits == 1 && card.length() > 0 }
                card.copyTo(File(context.getExternalFilesDir(null), "year-card.png"), overwrite = true)

                // 기준 프로필로 돌아오면 묻지 않는다.
                scenario.onActivity { it.findViewById<View>(R.id.btnResetTimeView).performClick() }
                await(scenario) { "Title: Knight" !in rows(it) && label(it) == text(R.string.character_time_baseline, 1283) }
                share(scenario)
                click(text(R.string.share_card_theme_light))
                await(scenario) { monitor.hits == 2 }
            }
            assertEquals("King", db.characterFieldValueDao().getValue(hero, title)?.value)

            val config = PdfConfig(universeId = world, novelIds = listOf(novel), characterIds = listOf(hero))
            val then = PdfExporter(context).generateHtml(config.copy(profileYear = 1234))
            for (part in listOf("<div class='profile-name'>Flame</div>", "1234년까지의 기록 · * 기준 프로필 참고", "<td>Title</td><td>Knight</td>",
                "<td>Home</td><td>Tower *</td>", "<td>Power</td><td>-", "<td>Double</td><td>-", "Friend $suffix(Rival)", "Mentor $suffix(Ally) *")) assertTrue(part, part in then)
            val baseline = PdfExporter(context).generateHtml(config)
            for (part in listOf("<div class='profile-name'>Ignis</div>", "작품 기준연도 1283년", "<td>Title</td><td>King", "1283년 기록은 Knight",
                "Friend $suffix(Ally)", "Mentor $suffix(Ally)")) assertTrue(part, part in baseline)
            assertFalse(baseline, "기준 프로필 참고" in baseline || "$suffix(Ally) *" in baseline)
            assertFalse(then, "Friend $suffix(Rival) *" in then)
        } finally {
            instrumentation.removeMonitor(monitor)
            for (id in listOf(hero, friend, mentor)) db.characterDao().deleteById(id)
            db.novelDao().deleteById(novel)
            db.universeDao().getUniverseById(world)?.let { db.universeDao().delete(it) }
            db.openHelper.writableDatabase.apply {
                execSQL("DELETE FROM temporal_attribute_records WHERE code LIKE ?", arrayOf("%-$suffix"))
                execSQL("DELETE FROM temporal_bases WHERE code LIKE ?", arrayOf("%-$suffix"))
                execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf("clock-$suffix"))
            }
            now.delete()
            young.delete()
        }
    }

    private fun image(name: String, color: Int) = File(context.filesDir, "$name-$suffix.png").also { file ->
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            .let { bitmap -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun share(scenario: ActivityScenario<MainActivity>) = scenario.onActivity { activity ->
        assertTrue(views(fragment(activity).requireView()).filterIsInstance<MaterialToolbar>().first().menu.performIdentifierAction(R.id.action_share_card, 0))
    }

    private fun click(label: String) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var node: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText(label).orEmpty().firstOrNull { it.isVisibleToUser && it.text?.toString() == label }
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            Thread.sleep(80)
        }
        fail("The option was not available: $label")
    }

    private fun navHost(activity: MainActivity) = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    private fun fragment(activity: MainActivity) = navHost(activity).childFragmentManager.primaryNavigationFragment!!
    private fun label(activity: MainActivity) = activity.findViewById<TextView>(R.id.timeContextLabel)?.text?.toString()
    private fun views(activity: MainActivity) = activity.findViewById<View>(R.id.dynamicFieldsContainer)?.takeIf { it.isShown }?.let { views(it) }.orEmpty()
    private fun rows(activity: MainActivity) = views(activity).filterIsInstance<TextView>().map { it.text.toString() }.toList()
    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }

    private fun screenshot(name: String) {
        Thread.sleep(700)
        instrumentation.uiAutomation.takeScreenshot()?.let { shot ->
            File(context.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var last: String? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it); last = "${label(it)} / ${rows(it)}" }
            if (ready) return
            Thread.sleep(40)
        }
        fail("The expected year was not rendered. Last: $last")
    }
}
