package com.novelcharacter.app.ui.character

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.navigation.fragment.NavHostFragment
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.novelcharacter.app.MainActivity
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.ui.novel.NovelCalendarDialog
import com.novelcharacter.app.ui.timeline.TimelineRecordDateDialog
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun savedFactsCanBeReadAtDateEndAndAroundTheirOccurrence() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val calendar = "calendar-$suffix"
        val occurrence = "occurrence-$suffix"
        val observed = "observed-$suffix"
        val changed = "changed-$suffix"
        val universe = Universe(name = "Recorded time $suffix")
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Recorded time", universeId = universeId))
        val characterId = db.characterDao().insert(Character(name = "Record test", novelId = novelId))
        val fieldId = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "display-name", name = "Activity name", type = FieldType.TEXT.name)
        )
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldId, value = "Profile"))
        val repo = TemporalRecordRepository(db)
        try {
            repo.registerCalendar(TemporalCalendar(calendar, "Fixture calendar"))
            val target = Target(characterId, fieldId)
            repo.create(observed, target, Kind.OBSERVATION,
                Content(Time.NewOccurrence(occurrence, calendar, Date(0, 3, 2), Phase.BEFORE), Value.Text("Flame")))
            repo.create(changed, target, Kind.CHANGE,
                Content(Time.Occurrence(occurrence, Phase.AFTER), Value.Text("Ignis")))

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    navHost(activity).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId))
                }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { activity -> historyView(activity)?.findViewById<View>(R.id.resolveHistoryDate)?.isEnabled == true }
                scenario.onActivity { activity ->
                    val sheet = checkNotNull(historyView(activity))
                    sheet.findViewById<EditText>(R.id.historyYear).setText("0")
                    sheet.findViewById<EditText>(R.id.historyMonth).setText("3")
                    sheet.findViewById<EditText>(R.id.historyDay).setText("2")
                    assertTrue(sheet.findViewById<View>(R.id.resolveHistoryDate).performClick())
                }
                await(scenario) { activity -> historyResult(activity)?.contains("Ignis") == true }
                scenario.recreate()
                await(scenario) { activity -> historyResult(activity)?.contains("Fixture calendar") == true }
                scenario.onActivity { activity ->
                    val sheet = checkNotNull(historyView(activity))
                    assertEquals("2", sheet.findViewById<EditText>(R.id.historyDay).text.toString())
                    val entries = sheet.findViewById<ViewGroup>(R.id.historyEntries)
                    val row = descendants(entries).filterIsInstance<TextView>().first { it.text.contains("Flame") }
                    assertTrue(row.performClick())
                }
                val before = instrumentation.targetContext.getString(R.string.temporal_history_before_action)
                clickAccessibilityText(before)
                await(scenario) { activity -> historyResult(activity)?.let { "Flame" in it && "Ignis" !in it } == true }
            }
            assertEquals("Profile", db.characterFieldValueDao().getValuesByCharacterList(characterId).single().value)
            assertEquals(setOf(observed, changed), repo.history(characterId).single().entries.map { it.record.code }.toSet())
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE code IN (?, ?)", arrayOf(observed, changed))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE code = ?", arrayOf(occurrence))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
            }
        }
    }

    @Test
    fun firstChangeIsAuthoredFromCharacterHistoryAndCanBeReadAtBothBoundaries() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val name = "Flame $suffix"
        val universe = Universe(name = name)
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Flame", universeId = universeId, standardYear = 0))
        val characterId = db.characterDao().insert(Character(name = name, novelId = novelId))
        val formField = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "form", name = "Form", type = FieldType.TEXT.name)
        )
        val title = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "rank", name = "Rank", type = FieldType.SELECT.name,
                config = """{"options":["Knight","Mage"]}""")
        )
        val calendar = "first-change-$suffix"
        val repo = TemporalRecordRepository(db)
        try {
            val selection = CalendarSelection.Create(TemporalCalendar(calendar, "Flame calendar"))
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, selection))
            db.characterFieldValueDao().insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = formField, value = "Profile"))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.openTemporalChange)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalChange).performClick()) }
                await(scenario) { it.findViewById<View>(R.id.addChangeField)?.isEnabled == true }
                scenario.onActivity { activity ->
                    assertTrue(activity.findViewById<TextView>(R.id.changeCalendar).text.contains("Flame calendar"))
                    activity.findViewById<EditText>(R.id.changeYear).setText("0")
                    activity.findViewById<EditText>(R.id.changeMonth).setText("13")
                    activity.findViewById<EditText>(R.id.changeDay).setText("32")
                    assertTrue(activity.findViewById<View>(R.id.addChangeField).performClick())
                }
                clickAccessibilityText("Form")
                await(scenario) { it.findViewById<LinearLayout>(R.id.changeItems)?.childCount == 1 }
                scenario.onActivity { activity ->
                    val form = activity.findViewById<LinearLayout>(R.id.changeItems).getChildAt(0)
                    form.findViewById<View>(R.id.changeAfterValue).findViewById<EditText>(R.id.editNewValue).setText("Ignis")
                    assertTrue(form.findViewById<View>(R.id.changeBeforeMode).performClick())
                }
                clickAccessibilityText(instrumentation.targetContext.getString(R.string.temporal_change_enter_value))
                await(scenario) { it.findViewById<View>(R.id.changeBeforeValue)?.isShown == true }
                scenario.onActivity { activity ->
                    val row = activity.findViewById<LinearLayout>(R.id.changeItems).getChildAt(0)
                    row.findViewById<View>(R.id.changeBeforeValue).findViewById<EditText>(R.id.editNewValue).setText("Flame")
                    assertTrue(activity.findViewById<View>(R.id.addChangeField).performClick())
                }
                clickAccessibilityText("Rank")
                await(scenario) { it.findViewById<LinearLayout>(R.id.changeItems)?.childCount == 2 }
                scenario.onActivity { activity ->
                    val row = activity.findViewById<LinearLayout>(R.id.changeItems).getChildAt(1)
                    val layout = row.findViewById<View>(R.id.changeAfterValue)
                        .findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layoutNewValue)
                    assertTrue(layout.findViewById<View>(com.google.android.material.R.id.text_input_end_icon).performClick())
                }
                clickAccessibilityText("Mage")
                await(scenario) {
                    val row = it.findViewById<LinearLayout>(R.id.changeItems)?.getChildAt(1)
                    row?.findViewById<View>(R.id.changeAfterValue)
                        ?.findViewById<EditText>(R.id.editNewValue)?.text?.toString() == "Mage"
                }
                scenario.recreate()
                await(scenario) { it.findViewById<View>(R.id.reviewChange)?.isEnabled == true }
                scenario.onActivity {
                    assertEquals("0", it.findViewById<EditText>(R.id.changeYear).text.toString())
                    assertTrue(it.findViewById<View>(R.id.reviewChange).performClick())
                }
                val savedValue = instrumentation.targetContext.getString(R.string.temporal_change_after_mode, "Ignis")
                awaitAccessibilityText(savedValue, matchWhole = false)
                assertTrue(repo.history(characterId).isEmpty())
                clickAccessibilityText(instrumentation.targetContext.getString(R.string.save))
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.chooseHistoryField)?.isShown == true }
                scenario.onActivity {
                    assertTrue(historyView(it)!!.findViewById<View>(R.id.chooseHistoryField).performClick())
                }
                clickAccessibilityText("Form")
                await(scenario) { activity -> historyView(activity)?.findViewById<View>(R.id.resolveHistoryDate)?.isEnabled == true }
                scenario.onActivity {
                    val history = checkNotNull(historyView(it))
                    history.findViewById<EditText>(R.id.historyYear).setText("0")
                    history.findViewById<EditText>(R.id.historyMonth).setText("13")
                    history.findViewById<EditText>(R.id.historyDay).setText("32")
                    assertTrue(history.findViewById<View>(R.id.resolveHistoryDate).performClick())
                }
                await(scenario) { historyResult(it)?.contains("Ignis") == true }
            }
            val history = repo.history(characterId)
            val basis = history.flatMap { it.entries }.map { it.basis }.distinct().single()
            assertEquals(calendar, basis.calendarCode)
            assertEquals(0, basis.year)
            assertEquals(13, basis.month)
            assertEquals(32, basis.day)
            assertEquals(Value.Text("Flame"), (repo.resolve(Target(characterId, formField),
                Time.Occurrence(basis.code, Phase.BEFORE)) as Result.Determined).value)
            assertEquals(Value.Text("Ignis"), (repo.resolve(Target(characterId, formField),
                Time.Occurrence(basis.code, Phase.AFTER)) as Result.Determined).value)
            assertEquals(Value.Text("Mage"), history.single { it.definition?.id == title }.entries.single().value)
            assertEquals("Profile", db.characterFieldValueDao().getValuesByCharacterList(characterId).single().value)
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun historyEditsAnIndividualClaimAndMovesItsSharedDateWithoutRestoringIt() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val calendar = "edit-$suffix"
        val basisCode = "basis-$suffix"
        val anchorCode = "anchor-$suffix"
        val linkCode = "direct-order-$suffix"
        val recordCode = "claim-$suffix"
        val characterName = "Flame $suffix"
        val universe = Universe(name = characterName)
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Flame", universeId = universeId, standardYear = 3))
        val characterId = db.characterDao().insert(Character(name = characterName, novelId = novelId))
        val formField = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "form", name = "Form", type = FieldType.TEXT.name, displayOrder = 1)
        )
        val titleField = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "rank", name = "Rank", type = FieldType.TEXT.name, displayOrder = 2)
        )
        val repo = TemporalRecordRepository(db)
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(TemporalCalendar(calendar, "Edit calendar"))))
            val target = Target(characterId, formField)
            val prior = repo.create("prior-$suffix", target, Kind.OBSERVATION,
                Content(Time.NewOccurrence(basisCode, calendar, Date(3), Phase.BEFORE), Value.Text("Flame")))
            val selected = repo.create(recordCode, target, Kind.CHANGE,
                Content(Time.Occurrence(basisCode, Phase.AFTER), Value.Text("Ingis"), "Wrong spelling"))
            val sibling = repo.create("sibling-$suffix", Target(characterId, titleField), Kind.CHANGE,
                Content(Time.Occurrence(basisCode, Phase.AFTER), Value.Text("Mage")))
            val directOrder = repo.createOrder(linkCode, Time.Occurrence(basisCode, Phase.AFTER),
                Time.NewOccurrence(anchorCode, calendar, Date(7)))

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                historyAction(scenario, "Ingis", R.string.temporal_record_correct_value)
                await(scenario) { historyAlert(it, TemporalRecordEditDialog.TAG)?.findViewById<EditText>(R.id.editNewValue)?.isShown == true }
                scenario.onActivity {
                    val dialog = checkNotNull(historyAlert(it, TemporalRecordEditDialog.TAG))
                    dialog.findViewById<EditText>(R.id.editNewValue)!!.setText("Ignis")
                    dialog.findViewById<EditText>(R.id.editRecordNote)!!.setText("Spelling corrected")
                }
                scenario.recreate()
                await(scenario) { historyAlert(it, TemporalRecordEditDialog.TAG)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val dialog = checkNotNull(historyAlert(it, TemporalRecordEditDialog.TAG))
                    assertEquals("Ignis", dialog.findViewById<EditText>(R.id.editNewValue)!!.text.toString())
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                commitHistoryAction(scenario, TemporalRecordEditDialog.TAG, R.string.save)
                await(scenario) { historyRow(it, "Spelling corrected") != null }
                val corrected = checkNotNull(db.temporalRecordDao().record(recordCode))
                assertEquals(selected.copy(rawText = "Ignis", note = "Spelling corrected", revision = 1), corrected)
                assertEquals(prior, db.temporalRecordDao().record(prior.code))
                assertEquals(sibling, db.temporalRecordDao().record(sibling.code))

                historyAction(scenario, "Spelling corrected", R.string.temporal_record_withdraw)
                commitHistoryAction(scenario, TemporalRecordEditDialog.TAG, R.string.temporal_record_withdraw)
                await(scenario) { historyRow(it, "Spelling corrected")?.text?.contains(it.getString(R.string.temporal_history_withdrawn, "" ).trim()) == true }
                val withdrawn = corrected.copy(withdrawn = true, revision = 2)
                assertEquals(withdrawn, db.temporalRecordDao().record(recordCode))

                historyAction(scenario, "Spelling corrected", R.string.temporal_record_correct_date)
                await(scenario) { historyAlert(it, TemporalBasisEditDialog.TAG)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val dialog = checkNotNull(historyAlert(it, TemporalBasisEditDialog.TAG))
                    dialog.findViewById<EditText>(R.id.changeYear)!!.setText("4")
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) {
                    val status = historyAlert(it, TemporalBasisEditDialog.TAG)
                        ?.findViewById<TextView>(R.id.editBasisStatus)?.text?.toString().orEmpty()
                    it.getString(R.string.temporal_record_date_impact, 3, 1, 1) in status &&
                        it.getString(R.string.temporal_record_date_impact_field, characterName, "Rank", 3) in status
                }
                commitHistoryAction(scenario, TemporalBasisEditDialog.TAG, R.string.save)
                await(scenario) { historyRow(it, "Spelling corrected")?.text?.contains("4") == true }
                assertEquals(withdrawn, db.temporalRecordDao().record(recordCode))

                historyAction(scenario, "Spelling corrected", R.string.temporal_record_restore)
                commitHistoryAction(scenario, TemporalRecordEditDialog.TAG, R.string.temporal_record_restore)
                await(scenario) { historyAlert(it, TemporalRecordEditDialog.TAG) == null }

                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalEvidence).performClick()) }
                val reference = instrumentation.targetContext.getString(R.string.temporal_evidence_reference_only)
                val anchor = checkNotNull(db.temporalRecordDao().basis(anchorCode))
                val anchorTitle = instrumentation.targetContext.temporalBoundaryLabel(anchor, Phase.AT, "Edit calendar")
                awaitAccessibilityText("$anchorTitle\n$reference")
                scenario.recreate()
                clickAccessibilityText("$anchorTitle\n$reference")
                clickAccessibilityText(instrumentation.targetContext.getString(R.string.temporal_record_correct_date))
                fun anchorEdit(activity: MainActivity): AlertDialog? {
                    val evidence = historySheet(activity)?.childFragmentManager?.findFragmentByTag(TemporalEvidenceDialog.TAG)
                    return (evidence?.childFragmentManager?.findFragmentByTag(TemporalBasisEditDialog.TAG) as? DialogFragment)
                        ?.dialog as? AlertDialog
                }
                await(scenario) { anchorEdit(it)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val editor = checkNotNull(anchorEdit(it))
                    editor.findViewById<EditText>(R.id.changeYear)!!.setText("6")
                    assertTrue(editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) { anchorEdit(it)?.getButton(AlertDialog.BUTTON_POSITIVE)?.text == it.getString(R.string.save) }
                scenario.onActivity { assertTrue(anchorEdit(it)!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
                val changedTitle = instrumentation.targetContext.temporalBoundaryLabel(anchor.copy(year = 6), Phase.AT, "Edit calendar")
                awaitAccessibilityText("$changedTitle\n$reference")
                assertEquals(6, db.temporalRecordDao().basis(anchorCode)?.year)
                assertEquals(directOrder, db.temporalRecordDao().orderLink(linkCode))
                assertEquals(setOf(basisCode, anchorCode), repo.historyTimeEvidence(characterId).bases.mapTo(hashSetOf()) { it.basis.code })
            }
            assertEquals(selected.copy(rawText = "Ignis", note = "Spelling corrected", revision = 3), db.temporalRecordDao().record(recordCode))
            assertEquals(4, db.temporalRecordDao().basis(basisCode)?.year)
            assertEquals(Value.Text("Ignis"), (repo.resolve(target, Time.Occurrence(basisCode, Phase.AFTER)) as Result.Determined).value)
            assertEquals(Value.NoRecord, (repo.resolve(target, Time.PeriodEnd(calendar, Date(3))) as Result.Determined).value)
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_order_links WHERE code = ?", arrayOf(linkCode))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE code IN (?, ?)", arrayOf(basisCode, anchorCode))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun timeEvidenceReviewsOrderCreationAndWithdrawsOnlyTheLink() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val calendar = "direct-order-$suffix"
        val basis = "unknown-ignis-$suffix"
        val novelId = db.novelDao().insert(Novel(title = "Flame $suffix", standardYear = 4))
        val characterId = db.characterDao().insert(Character(name = "Flame $suffix", novelId = novelId))
        val formId = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "form-$suffix", name = "Form", type = FieldType.TEXT.name))
        val titleId = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "title-$suffix", name = "Title", type = FieldType.TEXT.name))
        val repo = TemporalRecordRepository(db)
        val target = Target(characterId, formId)
        val year = Time.PeriodEnd(calendar, Date(4))
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(TemporalCalendar(calendar, "Order clock"))))
            val change = repo.create("form-$suffix", target, Kind.CHANGE,
                Content(Time.NewOccurrence(basis, calendar, null, Phase.AFTER), Value.Text("Ignis")))
            val fixed = repo.create("title-$suffix", Target(characterId, titleId), Kind.OBSERVATION, Content(year, Value.Text("Mage")))
            val context = instrumentation.targetContext
            val points = repo.historyTimeEvidence(characterId).bases.associateBy { it.basis.code }
            fun label(code: String, phase: Phase) = context.temporalBoundaryLabel(points.getValue(code).basis, phase, "Order clock")
            val edge = context.getString(R.string.temporal_history_constraint, label(basis, Phase.AFTER), label(fixed.basisCode, Phase.AT))
            assertTrue(repo.resolve(target, year) is Result.OrderUnknown)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun editor(activity: MainActivity): AlertDialog? {
                    val evidence = historySheet(activity)?.childFragmentManager?.findFragmentByTag(TemporalEvidenceDialog.TAG)
                    return (evidence?.childFragmentManager?.findFragmentByTag(TemporalOrderEditDialog.TAG) as? DialogFragment)
                        ?.dialog as? AlertDialog
                }
                fun clickPositive(label: Int) {
                    await(scenario) { activity ->
                        val button = editor(activity)?.getButton(AlertDialog.BUTTON_POSITIVE)
                        button?.isEnabled == true && button.text.toString() == activity.getString(label)
                    }
                    scenario.onActivity { assertTrue(editor(it)!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
                }
                fun clickOrderRow(state: Int, relation: String) {
                    val label = "${context.getString(state)}\n$relation"
                    fun position(activity: MainActivity): Int {
                        val list = historyAlert(activity, TemporalEvidenceDialog.TAG)?.listView ?: return -1
                        return (0 until list.count).firstOrNull { list.adapter.getItem(it).toString() == label } ?: -1
                    }
                    await(scenario) { position(it) >= 0 }
                    scenario.onActivity { historyAlert(it, TemporalEvidenceDialog.TAG)!!.listView.setSelection(position(it)) }
                    clickAccessibilityText(label)
                }
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.openTemporalEvidence)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalEvidence).performClick()) }
                clickAccessibilityText(context.getString(R.string.temporal_order_add))

                await(scenario) { editor(it)?.findViewById<View>(R.id.earlierBoundary)?.isEnabled == true }
                scenario.onActivity { assertTrue(editor(it)!!.findViewById<View>(R.id.earlierBoundary)!!.performClick()) }
                clickAccessibilityText(label(basis, Phase.AT))
                clickAccessibilityText(label(basis, Phase.AFTER))
                scenario.onActivity { assertTrue(editor(it)!!.findViewById<View>(R.id.laterBoundary)!!.performClick()) }
                clickAccessibilityText(label(fixed.basisCode, Phase.AT))
                scenario.recreate()
                clickPositive(R.string.temporal_change_review)
                await(scenario) { editor(it)?.findViewById<TextView>(R.id.orderReview)?.text
                    ?.contains(it.getString(R.string.temporal_record_after_apply, "Ignis")) == true }
                assertTrue(repo.historyTimeEvidence(characterId).links.isEmpty())
                clickPositive(R.string.save)
                await(scenario) { editor(it) == null }
                val link = repo.historyTimeEvidence(characterId).links.single()
                assertEquals(Value.Text("Ignis"), (repo.resolve(target, year) as Result.Determined).value)

                clickOrderRow(R.string.temporal_evidence_order, edge)
                clickAccessibilityText(context.getString(R.string.temporal_order_withdraw))
                clickPositive(R.string.temporal_change_review)
                clickPositive(R.string.temporal_order_withdraw)
                await(scenario) { editor(it) == null }
                assertEquals(link.copy(withdrawn = true, revision = 1), db.temporalRecordDao().orderLink(link.code))
                assertTrue(repo.resolve(target, year) is Result.OrderUnknown)

                clickOrderRow(R.string.temporal_evidence_withdrawn_order, edge)
                clickAccessibilityText(context.getString(R.string.temporal_order_restore))
                clickPositive(R.string.temporal_change_review)
                clickPositive(R.string.temporal_order_restore)
                await(scenario) { editor(it) == null }
                assertEquals(link.copy(revision = 2), db.temporalRecordDao().orderLink(link.code))

                clickOrderRow(R.string.temporal_evidence_order, edge)
                clickAccessibilityText(context.getString(R.string.temporal_order_change))
                await(scenario) { editor(it)?.findViewById<View>(R.id.earlierBoundary)?.isEnabled == true }
                scenario.onActivity { assertTrue(editor(it)!!.findViewById<View>(R.id.earlierBoundary)!!.performClick()) }
                clickAccessibilityText(label(basis, Phase.AT))
                clickAccessibilityText(label(basis, Phase.AT))
                clickPositive(R.string.temporal_change_review)
                clickPositive(R.string.save)
                await(scenario) { editor(it) == null }
                assertEquals(link.copy(revision = 3, earlierPhase = Phase.AT), db.temporalRecordDao().orderLink(link.code))
                val middle = Time.NewOccurrence("middle-$suffix", calendar, null)
                repo.createOrder("before-middle-$suffix", Time.Occurrence(basis), middle)
                repo.createOrder("after-middle-$suffix", Time.Occurrence(middle.code), year)
                val occurrences = TemporalEvidenceText(context, repo.historyTimeEvidence(characterId).bases)
                val revised = checkNotNull(db.temporalRecordDao().orderLink(link.code))
                clickOrderRow(R.string.temporal_evidence_order, occurrences.order(revised))
                clickAccessibilityText(context.getString(R.string.temporal_order_withdraw))
                clickPositive(R.string.temporal_change_review)
                await(scenario) { editor(it)?.findViewById<TextView>(R.id.orderReview)?.text
                    ?.contains(it.getString(R.string.temporal_order_review_remaining_path)) == true }
                clickAccessibilityText(context.getString(R.string.cancel))
                await(scenario) { editor(it) == null }
                assertEquals(revised, db.temporalRecordDao().orderLink(link.code))
                assertEquals(change, db.temporalRecordDao().record(change.code))
                assertEquals(fixed, db.temporalRecordDao().record(fixed.code))
            }
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_order_links WHERE earlierBasisCode IN (SELECT code FROM temporal_bases WHERE calendarCode = ?)",
                    arrayOf(calendar))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.fieldDefinitionDao().getFieldById(formId)?.let { db.fieldDefinitionDao().delete(it) }
                db.fieldDefinitionDao().getFieldById(titleId)?.let { db.fieldDefinitionDao().delete(it) }
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun timelineFindsAnUndatedConfirmationAndOpensItsOwnHistory() = runBlocking<Unit> {
        val suffix = UUID.randomUUID().toString()
        val name = "Flame $suffix"
        val calendar = "timeline-clock-$suffix"
        val novel = db.novelDao().insert(Novel(title = "Flame timeline $suffix"))
        val character = db.characterDao().insert(Character(name = name, novelId = novel))
        val form = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "form-$suffix",
            name = "Shown form", type = FieldType.TEXT.name, displayOrder = 0))
        val title = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "title-$suffix",
            name = "Confirmed title", type = FieldType.TEXT.name, displayOrder = 1))
        val eventLabel = "Existing event $suffix"
        val event = db.timelineDao().insert(TimelineEvent(year = 0, description = eventLabel))
        val repo = TemporalRecordRepository(db)
        val memo = "Independent confirmation $suffix"
        instrumentation.targetContext.getSharedPreferences("timeline_ui_state", android.content.Context.MODE_PRIVATE)
            .edit().remove("center_year").commit()
        try {
            db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(eventId = event, novelId = novel))
            repo.registerCalendar(TemporalCalendar(calendar, "Timeline clock"))
            repo.create("dated-$suffix", Target(character, form), Kind.CHANGE,
                Content(Time.PeriodEnd(calendar, Date(0)), Value.Text("Flame")))
            val confirmation = repo.create("confirmed-$suffix", Target(character, title), Kind.OBSERVATION,
                Content(Time.NewOccurrence("unknown-$suffix", calendar, null), Value.Text("Ignis"), memo))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun timeline(activity: MainActivity): View? = navHost(activity).childFragmentManager.primaryNavigationFragment?.view
                fun confirmationRow(activity: MainActivity): TextView? = timeline(activity)?.findViewById<View>(R.id.timelineRecyclerView)
                    ?.let(::descendants)?.filterIsInstance<TextView>()?.firstOrNull { it.id == R.id.recordValue && memo in it.text }
                fun selectRecords(choice: Int) {
                    scenario.onActivity {
                        val toolbar = checkNotNull(timeline(it)?.findViewById<MaterialToolbar>(R.id.toolbar))
                        assertTrue(toolbar.menu.performIdentifierAction(R.id.action_timeline_content, 0))
                    }
                    clickAccessibilityText(instrumentation.targetContext.getString(choice))
                    await(scenario) { activity ->
                        val title = if (choice == R.string.timeline_content_events) activity.getString(R.string.tab_timeline)
                        else activity.getString(R.string.timeline_content_heading, activity.getString(choice))
                        timeline(activity)?.findViewById<MaterialToolbar>(R.id.toolbar)?.title == title
                    }
                }
                fun dateFilter(activity: MainActivity): AlertDialog? = (navHost(activity).childFragmentManager
                    .primaryNavigationFragment?.childFragmentManager?.findFragmentByTag(TimelineRecordDateDialog.TAG)
                    as? DialogFragment)?.dialog as? AlertDialog
                fun openDateFilter() {
                    scenario.onActivity {
                        val menu = checkNotNull(timeline(it)?.findViewById<MaterialToolbar>(R.id.toolbar)).menu
                        assertTrue(menu.performIdentifierAction(R.id.action_timeline_record_dates, 0))
                    }
                    await(scenario) { dateFilter(it)?.findViewById<View>(R.id.recordWindowCalendar)?.isEnabled == true }
                }
                scenario.onActivity { navHost(it).navController.navigate(R.id.timelineFragment) }
                await(scenario) { timeline(it)?.findViewById<View>(R.id.searchEdit)?.isShown == true }
                scenario.onActivity { activity ->
                    timeline(activity)?.findViewById<View>(R.id.btnClearFilter)?.takeIf { it.isShown }?.performClick()
                    timeline(activity)!!.findViewById<EditText>(R.id.searchEdit).setText(eventLabel)
                }
                awaitAccessibilityText(eventLabel)
                selectRecords(R.string.temporal_history_observation)
                scenario.onActivity { timeline(it)!!.findViewById<EditText>(R.id.searchEdit).setText(memo) }
                await(scenario) { confirmationRow(it)?.isShown == true }
                openDateFilter()
                scenario.onActivity { assertTrue(dateFilter(it)!!.findViewById<View>(R.id.recordWindowCalendar)!!.performClick()) }
                clickAccessibilityText("Timeline clock")
                scenario.onActivity {
                    val dialog = checkNotNull(dateFilter(it))
                    dialog.findViewById<EditText>(R.id.recordWindowStart)!!.setText("-1")
                    dialog.findViewById<EditText>(R.id.recordWindowEnd)!!.setText("0")
                    dialog.findViewById<CheckBox>(R.id.recordWindowUndated)!!.isChecked = false
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                scenario.recreate()
                await(scenario) { activity ->
                    timeline(activity)?.findViewById<MaterialToolbar>(R.id.toolbar)?.subtitle ==
                        activity.getString(R.string.timeline_records_date_window, "Timeline clock", -1, 0) &&
                        timeline(activity)?.findViewById<TextView>(R.id.emptyTitle)?.text == activity.getString(R.string.timeline_temporal_empty)
                }
                openDateFilter()
                scenario.onActivity { assertTrue(dateFilter(it)!!.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()) }
                await(scenario) { confirmationRow(it)?.isShown == true }
                scenario.onActivity {
                    val row = checkNotNull(confirmationRow(it))
                    assertEquals("Ignis\n$memo", row.text.toString())
                    assertTrue((row.parent as View).performClick())
                }
                await(scenario) { historyRow(it, memo) != null }
                await(scenario) { historyView(it)?.findViewById<TextView>(R.id.chooseHistoryField)?.text
                    ?.contains("Confirmed title") == true }
                assertEquals(confirmation, db.temporalRecordDao().record(confirmation.code))

                historyAction(scenario, memo, R.string.temporal_reference_event_title)
                await(scenario) { historyAlert(it, TemporalEventReferenceDialog.TAG)?.findViewById<View>(R.id.chooseReferenceEvent)?.isEnabled == true }
                scenario.onActivity {
                    assertTrue(historyAlert(it, TemporalEventReferenceDialog.TAG)!!.findViewById<View>(R.id.chooseReferenceEvent)!!.performClick())
                }
                val eventRow = checkNotNull(db.timelineDao().getEventById(event))
                val context = instrumentation.targetContext
                val date = context.getString(R.string.temporal_history_with_calendar, eventRow.calendarType, context.temporalDateLabel(0, null, null))
                clickAccessibilityText(context.getString(R.string.temporal_reference_event_option, date, eventLabel))
                scenario.onActivity {
                    val dialog = historyAlert(it, TemporalEventReferenceDialog.TAG)!!
                    assertTrue(dialog.findViewById<CompoundButton>(R.id.eventOccurs)!!.isChecked)
                    dialog.findViewById<View>(R.id.eventCites)!!.performClick()
                }
                commitHistoryAction(scenario, TemporalEventReferenceDialog.TAG, R.string.save)
                await(scenario) { historyRow(it, memo)?.text?.contains(eventLabel) == true }
                assertEquals(event, db.temporalRecordDao().eventReference(confirmation.code)?.eventId)
                assertEquals(confirmation, db.temporalRecordDao().record(confirmation.code))
                assertTrue(db.timelineDao().getCharacterIdsForEvent(event).isEmpty())

                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.closeHistory).performClick()) }
                await(scenario) { historySheet(it) == null }
                selectRecords(R.string.timeline_content_events)
                scenario.onActivity { timeline(it)!!.findViewById<EditText>(R.id.searchEdit).setText(eventLabel) }
                awaitAccessibilityText(eventLabel)
                val citationLabel = context.getString(R.string.temporal_reference_records_count, 1)
                await(scenario) { activity ->
                    timeline(activity)?.findViewById<View>(R.id.timelineRecyclerView)?.let(::descendants)
                        ?.any { it.id == R.id.recordReferenceText && it.isShown && (it as TextView).text.toString() == citationLabel } == true
                }
                scenario.onActivity { activity ->
                    val label = descendants(timeline(activity)!!.findViewById(R.id.timelineRecyclerView))
                        .first { it.id == R.id.descriptionText && (it as TextView).text.toString() == eventLabel }
                    assertTrue(generateSequence(label) { it.parent as? View }.first { it.isLongClickable }.performClick())
                }
                // 사건과 날짜가 다른 확인이라 자기 날짜를 그대로 보인다.
                val citation = context.temporalBoundaryLabel(checkNotNull(db.temporalRecordDao().basis("unknown-$suffix")),
                    confirmation.phase, "Timeline clock")
                clickAccessibilityText(citation)
                await(scenario) { historyRow(it, memo)?.isShown == true }
                assertEquals(confirmation, db.temporalRecordDao().record(confirmation.code))
            }
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(character))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                sqlite.execSQL("DELETE FROM timeline_events WHERE id = ?", arrayOf(event))
                db.characterDao().deleteById(character)
                db.novelDao().deleteById(novel)
                db.fieldDefinitionDao().getFieldById(form)?.let { db.fieldDefinitionDao().delete(it) }
                db.fieldDefinitionDao().getFieldById(title)?.let { db.fieldDefinitionDao().delete(it) }
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun aChangeWrittenAtAnEventFollowsItUntilTheLinkIsEnded() = runBlocking<Unit> {
        val suffix = UUID.randomUUID().toString().take(8)
        val context = instrumentation.targetContext
        val name = "Flame $suffix"
        val universe = Universe(name = name)
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "War $suffix", universeId = universeId, standardYear = 1350))
        val characterId = db.characterDao().insert(Character(name = name, novelId = novelId))
        val form = db.fieldDefinitionDao().insert(FieldDefinition(universeId = universeId, key = "form", name = "Form", type = FieldType.TEXT.name))
        val war = TimelineEvent(year = 1300, month = 5, day = 3, description = "War $suffix", universeId = universeId, code = "war-$suffix")
        val event = db.timelineDao().insert(war)
        val calendar = "war-clock-$suffix"
        val repo = TemporalRecordRepository(db)
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(TemporalCalendar(calendar, "War calendar"))))
            val eventLabel = context.temporalEventLabel(war)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun openHistory() {
                    await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                    scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                }
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                openHistory()
                await(scenario) { historyView(it)?.findViewById<View>(R.id.openTemporalChange)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalChange).performClick()) }
                await(scenario) { it.findViewById<View>(R.id.changeEvent)?.isEnabled == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.changeEvent).performClick()) }
                clickAccessibilityText(eventLabel)
                await(scenario) { it.findViewById<View>(R.id.changeDateInputs)?.isShown == false }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.addChangeField).performClick()) }
                clickAccessibilityText("Form")
                await(scenario) { it.findViewById<LinearLayout>(R.id.changeItems)?.childCount == 1 }
                scenario.onActivity { it.findViewById<LinearLayout>(R.id.changeItems).getChildAt(0).findViewById<View>(R.id.changeAfterValue)
                    .findViewById<EditText>(R.id.editNewValue).setText("Ignis") }
                scenario.recreate()
                val chosen = context.getString(R.string.temporal_change_event_chosen, eventLabel)
                await(scenario) { it.findViewById<View>(R.id.reviewChange)?.isEnabled == true &&
                    it.findViewById<TextView>(R.id.changeEvent).text.toString() == chosen && !it.findViewById<View>(R.id.changeDateInputs).isShown }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.reviewChange).performClick()) }
                awaitAccessibilityText(context.getString(R.string.temporal_change_event_chosen, war.description), matchWhole = false)
                clickAccessibilityText(context.getString(R.string.save))
                openHistory()

                val occurs = context.getString(R.string.temporal_event_occurs_current, war.description)
                historyAction(scenario, occurs, R.string.temporal_record_correct_date)
                clickAccessibilityText(context.getString(R.string.confirm))
                historyAction(scenario, occurs, R.string.temporal_reference_event_title)
                await(scenario) { historyAlert(it, TemporalEventReferenceDialog.TAG)?.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled == true }
                scenario.onActivity { historyAlert(it, TemporalEventReferenceDialog.TAG)!!.findViewById<View>(R.id.eventCites)!!.performClick() }
                await(scenario) { historyAlert(it, TemporalEventReferenceDialog.TAG)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.recreate()
                await(scenario) { historyAlert(it, TemporalEventReferenceDialog.TAG)?.findViewById<CompoundButton>(R.id.eventCites)?.isChecked == true }
                commitHistoryAction(scenario, TemporalEventReferenceDialog.TAG, R.string.save)
                await(scenario) { historyRow(it, context.getString(R.string.temporal_reference_event_current, war.description)) != null }
            }
            val entry = repo.history(characterId).single { it.definition?.id == form }.entries.single()
            assertEquals(listOf(1300, 5, 3), listOf(entry.basis.year, entry.basis.month, entry.basis.day))
            assertEquals(null, entry.timeOwner)
            assertEquals(null, db.temporalRecordDao().eventBasisOf(event))
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                sqlite.execSQL("DELETE FROM timeline_events WHERE id = ?", arrayOf(event))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun confirmationFromAnEmptyHistoryUsesTheSelectedWorkYearAndKeepsItsRawValue() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val calendar = "confirmation-$suffix"
        val universe = Universe(name = "Confirmation $suffix")
        val universeId = db.universeDao().insert(universe)
        val work = Novel(title = "Flame", universeId = universeId, standardYear = 0)
        val novelId = db.novelDao().insert(work)
        val characterId = db.characterDao().insert(Character(name = "Flame", novelId = novelId))
        val fieldId = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "form", name = "Form", type = FieldType.TEXT.name)
        )
        val manual = "  Flame  "
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldId, value = manual))
        val repo = TemporalRecordRepository(db)
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId,
                CalendarSelection.Create(TemporalCalendar(calendar, "Confirmation calendar"))))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.chooseHistoryField)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.chooseHistoryField).performClick()) }
                clickAccessibilityText("Form")
                await(scenario) { historyView(it)?.findViewById<View>(R.id.resolveHistoryWorkYear)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.resolveHistoryWorkYear).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.confirmHistoryValue)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.confirmHistoryValue).performClick()) }
                await(scenario) { historyAlert(it, TemporalRecordEditDialog.TAG)?.findViewById<View>(R.id.useProfileValue)?.isShown == true }
                scenario.onActivity {
                    val dialog = checkNotNull(historyAlert(it, TemporalRecordEditDialog.TAG))
                    assertEquals("", dialog.findViewById<EditText>(R.id.editNewValue)!!.text.toString())
                    assertTrue(dialog.findViewById<View>(R.id.useProfileValue)!!.performClick())
                    dialog.findViewById<EditText>(R.id.editRecordNote)!!.setText("Confirmed this value")
                }
                scenario.recreate()
                await(scenario) { historyAlert(it, TemporalRecordEditDialog.TAG)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val dialog = checkNotNull(historyAlert(it, TemporalRecordEditDialog.TAG))
                    assertEquals(manual, dialog.findViewById<EditText>(R.id.editNewValue)!!.text.toString())
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) {
                    historyAlert(it, TemporalRecordEditDialog.TAG)?.getButton(AlertDialog.BUTTON_POSITIVE)
                        ?.text?.toString() == it.getString(R.string.save)
                }
                assertTrue(repo.history(characterId).isEmpty())
                commitHistoryAction(scenario, TemporalRecordEditDialog.TAG, R.string.save)
                await(scenario) { historyRow(it, "Confirmed this value") != null }
                val original = repo.history(characterId).single().entries.single()
                assertEquals(0, original.basis.year)
                historyAction(scenario, "Confirmed this value", R.string.temporal_record_move_period)
                await(scenario) { historyAlert(it, TemporalBasisEditDialog.TAG)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val dialog = checkNotNull(historyAlert(it, TemporalBasisEditDialog.TAG))
                    dialog.findViewById<EditText>(R.id.changeYear)!!.setText("2")
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) {
                    historyAlert(it, TemporalBasisEditDialog.TAG)?.findViewById<TextView>(R.id.editBasisStatus)
                        ?.text?.contains(it.getString(R.string.temporal_record_move_destination)) == true
                }
                assertEquals(0, repo.history(characterId).single().entries.single().basis.year)
                commitHistoryAction(scenario, TemporalBasisEditDialog.TAG, R.string.save)
                val moved = repo.history(characterId).single().entries.single()
                assertEquals(original.record.code, moved.record.code)
                assertEquals(0, db.temporalRecordDao().basis(original.basis.code)?.year)
                assertEquals(2, moved.basis.year)
            }
            val observation = repo.history(characterId).single().entries.single()
            assertEquals(Kind.OBSERVATION, observation.record.kind)
            assertEquals(Value.Text(manual), observation.value)
            assertEquals("Confirmed this value", observation.record.note)
            assertEquals(2, observation.basis.year)
            assertEquals(manual, db.characterFieldValueDao().getValue(characterId, fieldId)?.value)
            db.novelDao().update(work.copy(id = novelId, standardYear = 5))
            assertEquals(2, repo.history(characterId).single().entries.single().basis.year)
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun workYearViewRefreshesTheRecordAndSavedProfileFromTheirOwnSources() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val calendar = "projected-$suffix"
        val basis = "basis-$suffix"
        val universe = Universe(name = "Projection $suffix")
        val universeId = db.universeDao().insert(universe)
        val novel = Novel(title = "Flame", universeId = universeId, standardYear = 1)
        val novelId = db.novelDao().insert(novel)
        val characterId = db.characterDao().insert(Character(name = "Flame", novelId = novelId))
        val fieldId = db.fieldDefinitionDao().insert(
            FieldDefinition(universeId = universeId, key = "form", name = "Form", type = FieldType.TEXT.name)
        )
        val profile = CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldId, value = "Manual profile")
        val profileId = db.characterFieldValueDao().insert(profile)
        val repo = TemporalRecordRepository(db)
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId,
                CalendarSelection.Create(TemporalCalendar(calendar, "Projection calendar"))))
            repo.create("projection-$suffix", Target(characterId, fieldId), Kind.CHANGE,
                Content(Time.NewOccurrence(basis, calendar, Date(1)), Value.Text("Ignis")))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.resolveHistoryWorkYear)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.resolveHistoryWorkYear).performClick()) }
                val manualLabel = instrumentation.targetContext.getString(R.string.temporal_history_work_year_profile, "Manual profile")
                await(scenario) { historyResult(it)?.let { manualLabel in it && "Ignis" in it } == true }
                assertEquals("Manual profile", db.characterFieldValueDao().getValue(characterId, fieldId)?.value)

                db.novelDao().update(novel.copy(id = novelId, standardYear = 0))
                db.characterFieldValueDao().update(profile.copy(id = profileId, value = "Edited profile"))
                val noRecord = instrumentation.targetContext.getString(R.string.temporal_history_value_no_record)
                val editedLabel = instrumentation.targetContext.getString(R.string.temporal_history_work_year_profile, "Edited profile")
                await(scenario) { historyResult(it)?.let { editedLabel in it && noRecord in it && "Ignis" !in it } == true }
                scenario.recreate()
                await(scenario) { historyResult(it)?.let { editedLabel in it && noRecord in it } == true }
                scenario.onActivity {
                    val history = checkNotNull(historyView(it))
                    history.findViewById<EditText>(R.id.historyYear).setText("1")
                    assertTrue(history.findViewById<View>(R.id.resolveHistoryDate).performClick())
                }
                await(scenario) { historyResult(it)?.let { "Ignis" in it && editedLabel !in it } == true }
                db.novelDao().update(novel.copy(id = novelId, standardYear = -1))
                await(scenario) {
                    val workYear = historyView(it)?.findViewById<TextView>(R.id.resolveHistoryWorkYear)?.text
                    workYear?.toString() == it.getString(R.string.temporal_history_work_year, -1) &&
                        historyResult(it)?.contains("Ignis") == true
                }
            }
            assertEquals("Edited profile", db.characterFieldValueDao().getValue(characterId, fieldId)?.value)
            assertEquals(1, db.temporalRecordDao().basis(basis)?.year)
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE code = ?", arrayOf(basis))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun workCalendarDialogRestoresTheDraftAndRequiresReviewBeforeChangingTheDefault() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val original = "work-calendar-$suffix"
        val novelId = db.novelDao().insert(Novel(title = "Calendar edit $suffix", standardYear = 0))
        val characterId = db.characterDao().insert(Character(name = "Flame", novelId = novelId))
        val field = FieldDefinition(universeId = null, key = "calendar-test-$suffix", name = "Form", type = FieldType.TEXT.name)
        val fieldId = db.fieldDefinitionDao().insert(field)
        val record = "work-record-$suffix"
        val occurrence = "work-basis-$suffix"
        val name = "Ignis calendar $suffix"
        val repo = TemporalRecordRepository(db)
        try {
            repo.registerCalendar(TemporalCalendar(original, "Flame calendar"))
            repo.create(record, Target(characterId, fieldId), Kind.CHANGE,
                Content(Time.NewOccurrence(occurrence, original, Date(0, 3, 2)), Value.Text("Ignis")))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    NovelCalendarDialog.newInstance(novelId).showNow(activity.supportFragmentManager, NovelCalendarDialog.TAG)
                }
                await(scenario) { calendarDialog(it)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    assertTrue(calendarDialog(it)!!.findViewById<View>(R.id.selectCalendar)!!.performClick())
                }
                clickAccessibilityText(instrumentation.targetContext.getString(R.string.novel_temporal_calendar_create))
                await(scenario) { calendarDialog(it)?.findViewById<View>(R.id.calendarName)?.isShown == true }
                scenario.onActivity {
                    calendarDialog(it)!!.findViewById<EditText>(R.id.calendarName)!!.setText(name)
                }
                scenario.recreate()
                await(scenario) { calendarDialog(it)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val dialog = checkNotNull(calendarDialog(it))
                    assertEquals(name, dialog.findViewById<EditText>(R.id.calendarName)!!.text.toString())
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                val summary = instrumentation.targetContext.getString(R.string.novel_temporal_calendar_review_summary, name, 1, 1)
                await(scenario) {
                    val dialog = calendarDialog(it) ?: return@await false
                    val status = dialog.findViewById<TextView>(R.id.calendarStatus)!!
                    val action = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    status.isShown && action.isEnabled
                }
                scenario.onActivity {
                    val dialog = checkNotNull(calendarDialog(it))
                    assertEquals(summary, dialog.findViewById<TextView>(R.id.calendarStatus)!!.text.toString())
                    assertEquals(it.getString(R.string.save), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                }
                assertEquals(null, repo.novelCalendar(novelId))
                scenario.onActivity { assertTrue(calendarDialog(it)!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
                await(scenario) { calendarDialog(it) == null }
            }
            assertEquals(name, repo.novelCalendar(novelId)?.name)
            assertEquals(original, db.temporalRecordDao().basis(occurrence)?.calendarCode)
            assertEquals(0, db.novelDao().getNovelById(novelId)?.standardYear)
        } finally {
            db.withTransaction {
                val created = repo.novelCalendar(novelId)?.code
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE code = ?", arrayOf(record))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE code = ?", arrayOf(occurrence))
                db.characterDao().deleteById(characterId)
                db.fieldDefinitionDao().delete(field.copy(id = fieldId))
                db.novelDao().deleteById(novelId)
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code IN (?, ?)", arrayOf(original, created))
            }
        }
    }

    private fun calendarDialog(activity: MainActivity): AlertDialog? =
        activity.supportFragmentManager.findFragmentByTag(NovelCalendarDialog.TAG)?.let {
            (it as NovelCalendarDialog).dialog as? AlertDialog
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
                clickAccessibilityText("Knight")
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

    @Test
    fun nameAndImageAreAuthoredTogetherAndComparedAtTwoBoundaries() = runBlocking {
        val context = instrumentation.targetContext
        val suffix = UUID.randomUUID().toString()
        val universe = Universe(name = "Compare $suffix")
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Compare", universeId = universeId, standardYear = 4))
        val images = listOf("flame" to Color.RED, "ignis" to Color.BLUE).map { (name, color) ->
            File(context.filesDir, "char_compare_${name}_$suffix.png").also { file ->
                val image = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        val characterId = db.characterDao().insert(Character(name = "Flame", novelId = novelId,
            imagePaths = JSONArray(images.map { it.absolutePath }).toString()))
        val profile = db.characterDao().getCharacterById(characterId)
        val calendar = "compare-$suffix"
        val repo = TemporalRecordRepository(db)
        val nameLabel = context.getString(R.string.character_name)
        val imageLabel = context.getString(R.string.temporal_subject_image)
        fun compareDialog(activity: MainActivity) = historySheet(activity)?.childFragmentManager
            ?.findFragmentByTag(TemporalCompareDialog.TAG) as? TemporalCompareDialog
        fun compareView(activity: MainActivity) = compareDialog(activity)?.view
        fun cell(activity: MainActivity, row: Int, side: Int): TextView? =
            compareView(activity)?.findViewById<View>(row)?.findViewById(side)
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(TemporalCalendar(calendar, "Compare clock"))))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.openTemporalChange)?.isShown == true }
                scenario.onActivity {
                    assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalComparison).visibility == View.GONE)
                    assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalChange).performClick())
                }
                await(scenario) { it.findViewById<View>(R.id.addChangeField)?.isEnabled == true }
                scenario.onActivity {
                    it.findViewById<CheckBox>(R.id.changeUndated).isChecked = true
                    assertTrue(it.findViewById<View>(R.id.addChangeField).performClick())
                }
                clickAccessibilityText(nameLabel)
                fun after(activity: MainActivity, index: Int): View? = activity.findViewById<LinearLayout>(R.id.changeItems)
                    ?.getChildAt(index)?.findViewById(R.id.changeAfterValue)
                fun nameInputs(activity: MainActivity) = after(activity, 0)?.findViewById<View>(R.id.typedValueContainer)
                    ?.let(::descendants)?.filterIsInstance<EditText>()?.toList().orEmpty()
                await(scenario) { nameInputs(it).size == 3 }
                scenario.onActivity {
                    nameInputs(it)[0].setText("Ignis")
                    assertTrue(it.findViewById<View>(R.id.addChangeField).performClick())
                }
                clickAccessibilityText(imageLabel)
                await(scenario) { after(it, 1)?.findViewById<View>(R.id.chooseTemporalImage) != null }
                scenario.onActivity { assertTrue(after(it, 1)!!.findViewById<View>(R.id.chooseTemporalImage).performClick()) }
                fun choices(activity: MainActivity): ViewGroup? = (navHost(activity).childFragmentManager.primaryNavigationFragment
                    ?.childFragmentManager?.findFragmentByTag(TemporalImagePicker.TAG) as? DialogFragment)
                    ?.dialog?.findViewById(R.id.imageChoices)
                await(scenario) { choices(it)?.childCount == 2 }
                scenario.onActivity { assertTrue(choices(it)!!.getChildAt(1).performClick()) }
                await(scenario) { after(it, 1)?.findViewById<View>(R.id.temporalImagePreview)?.isShown == true }
                scenario.recreate()
                await(scenario) { it.findViewById<View>(R.id.reviewChange)?.isEnabled == true }
                scenario.onActivity {
                    assertEquals("Ignis", nameInputs(it)[0].text.toString())
                    assertTrue(after(it, 1)!!.findViewById<View>(R.id.temporalImagePreview).isShown)
                    assertTrue(it.findViewById<View>(R.id.reviewChange).performClick())
                }
                awaitAccessibilityText(context.getString(R.string.temporal_change_after_mode, "Ignis"), matchWhole = false)
                clickAccessibilityText(context.getString(R.string.save))
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                assertEquals(profile, db.characterDao().getCharacterById(characterId))

                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyView(it)?.findViewById<View>(R.id.openTemporalComparison)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalComparison).performClick()) }
                val noRecord = context.getString(R.string.temporal_history_value_no_record)
                await(scenario) { cell(it, R.id.compareName, R.id.comparedRight)?.text?.contains("Ignis") == true }
                fun statuses(activity: MainActivity) = compareView(activity)!!.findViewById<ViewGroup>(R.id.compareImages)
                    .let(::descendants).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
                await(scenario) { statuses(it) == listOf(context.getString(R.string.temporal_compare_image_none)) }
                scenario.onActivity { activity ->
                    assertTrue(cell(activity, R.id.compareName, R.id.comparedLeft)!!.text.contains(noRecord))
                    val view = compareView(activity)!!
                    // The only change lies in the name and the image, so the field list has nothing to add.
                    assertEquals(View.GONE, view.findViewById<View>(R.id.compareEmpty).visibility)
                    view.findViewById<View>(R.id.compareAll).performClick()
                    assertEquals(View.VISIBLE, view.findViewById<View>(R.id.compareEmpty).visibility)
                    assertTrue(view.findViewById<View>(R.id.compareShowLeft).performClick())
                    assertEquals(100f, view.findViewById<Slider>(R.id.compareDivider).value)
                }
                // At either end the handle must remain reachable, and dragging it moves the same position as the slider.
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val view = compareView(activity)!!
                    val frame = view.findViewById<TemporalImageComparisonView>(R.id.compareImages)
                    val time = SystemClock.uptimeMillis()
                    fun touch(action: Int, x: Float) = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, frame.height / 2f, 0)
                        .let { event -> frame.dispatchTouchEvent(event).also { event.recycle() } }
                    assertFalse(touch(MotionEvent.ACTION_DOWN, frame.width * 0.25f))
                    val grip = frame.width - 2f
                    assertTrue(touch(MotionEvent.ACTION_DOWN, grip))
                    touch(MotionEvent.ACTION_MOVE, grip - frame.width * 0.75f)
                    touch(MotionEvent.ACTION_UP, grip - frame.width * 0.75f)
                    assertEquals(25f, view.findViewById<Slider>(R.id.compareDivider).value, 1f)
                }
                scenario.recreate()
                await(scenario) { cell(it, R.id.compareName, R.id.comparedRight)?.text?.contains("Ignis") == true }
                scenario.onActivity { activity ->
                    val view = compareView(activity)!!
                    assertEquals(25f, view.findViewById<Slider>(R.id.compareDivider).value, 1f)
                    assertTrue(view.findViewById<MaterialButton>(R.id.compareAll).isChecked)
                    assertTrue(view.findViewById<View>(R.id.compareLeftPoint).performClick())
                }
                clickAccessibilityText(context.getString(R.string.temporal_compare_enter_date))
                fun pointDialog(activity: MainActivity) = (compareDialog(activity)?.childFragmentManager
                    ?.findFragmentByTag(TemporalPointDialog.TAG) as? DialogFragment)?.dialog as? AlertDialog
                await(scenario) { pointDialog(it)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true }
                scenario.onActivity {
                    val dialog = pointDialog(it)!!
                    dialog.findViewById<EditText>(R.id.changeYear)!!.setText("9")
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) {
                    compareView(it)?.findViewById<TextView>(R.id.compareLeftPoint)?.text?.contains("9") == true &&
                        cell(it, R.id.compareName, R.id.comparedLeft)?.text?.contains("Ignis") == true
                }
                // An undated change may lie before or after year 9, so neither image is chosen for that side.
                await(scenario) { context.getString(R.string.temporal_compare_image_none) !in statuses(it) }
                scenario.onActivity { assertTrue(cell(it, R.id.compareName, R.id.comparedRight)!!.performClick()) }
                await(scenario) { activity ->
                    val evidence = compareDialog(activity)?.childFragmentManager?.findFragmentByTag(TemporalHistorySheet.TAG)?.view
                    evidence?.findViewById<TextView>(R.id.historyResult)?.text?.contains("Ignis") == true &&
                        !evidence.findViewById<View>(R.id.openTemporalComparison).isShown
                }
            }
        } finally {
            images.forEach { it.delete() }
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun aRecordedValueReachesTheProfileOnlyAfterItIsTurnedOn() = runBlocking {
        val context = instrumentation.targetContext
        val suffix = UUID.randomUUID().toString()
        val universe = Universe(name = "Follow $suffix")
        val universeId = db.universeDao().insert(universe)
        val novel = Novel(title = "Follow", universeId = universeId, standardYear = 4)
        val novelId = db.novelDao().insert(novel)
        val fieldId = db.fieldDefinitionDao().insert(FieldDefinition(universeId = universeId, key = "form", name = "Form", type = "TEXT"))
        val characterId = db.characterDao().insert(Character(name = "Flame", novelId = novelId))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldId, value = "Ember"))
        val calendar = "follow-$suffix"
        val repo = TemporalRecordRepository(db)
        fun saved() = runBlocking { db.characterFieldValueDao().getValue(characterId, fieldId)?.value }
        fun toggle(activity: MainActivity) = historyView(activity)?.findViewById<CompoundButton>(R.id.followRecords)
        fun status(activity: MainActivity) = historyView(activity)?.findViewById<TextView>(R.id.followStatus)?.text?.toString().orEmpty()
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(TemporalCalendar(calendar, "Follow clock"))))
            for ((year, value) in listOf(1 to "Spark", 9 to "Blaze")) repo.create("follow-$year-$suffix", Target(characterId, fieldId),
                Kind.CHANGE, Content(Time.PeriodEnd(calendar, Date(year)), Value.Text(value)))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { toggle(it)?.isShown == true && toggle(it)?.isChecked == false }
                assertEquals("Ember", saved())
                scenario.onActivity { toggle(it)!!.performClick() }
                clickAccessibilityText(context.getString(R.string.temporal_profile_replace))
                await(scenario) { toggle(it)?.isChecked == true && saved() == "Spark" }

                db.novelDao().update(checkNotNull(db.novelDao().getNovelById(novelId)).copy(standardYear = 9))
                await(scenario) { saved() == "Blaze" && status(it) == context.getString(R.string.temporal_profile_following, 9) }

                db.characterFieldValueDao().update(checkNotNull(db.characterFieldValueDao().getValue(characterId, fieldId)).copy(value = "Torch"))
                await(scenario) { activity ->
                    "Torch" in status(activity) && historyView(activity)!!.findViewById<View>(R.id.useRecordedValue).isShown &&
                        activity.findViewById<TextView>(R.id.btnTemporalHistory).text ==
                            context.getString(R.string.temporal_profile_held_count, 1)
                }
                assertEquals("Torch", saved())
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.useRecordedValue).performClick()) }
                clickAccessibilityText(context.getString(R.string.temporal_profile_replace))
                await(scenario) { saved() == "Blaze" && !historyView(it)!!.findViewById<View>(R.id.useRecordedValue).isShown }
            }
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    @Test
    fun someRecordsLeaveASharedDateAndTheMoveIsUndoneAndPutOnAgain() = runBlocking {
        val context = instrumentation.targetContext
        val suffix = UUID.randomUUID().toString()
        val universe = Universe(name = "Undo $suffix")
        val universeId = db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Undo", universeId = universeId, standardYear = 4))
        val formId = db.fieldDefinitionDao().insert(FieldDefinition(universeId = universeId, key = "form", name = "Form", type = "TEXT", displayOrder = 1))
        val rankId = db.fieldDefinitionDao().insert(FieldDefinition(universeId = universeId, key = "rank", name = "Rank", type = "TEXT", displayOrder = 2))
        val characterId = db.characterDao().insert(Character(name = "Flame", novelId = novelId))
        val calendar = "undo-$suffix"
        val shared = "fall-$suffix"
        val form = "form-$suffix"
        val repo = TemporalRecordRepository(db)
        fun year(code: String) = runBlocking { db.temporalRecordDao().let { it.basis(it.record(code)!!.basisCode)?.year } }
        try {
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(TemporalCalendar(calendar, "Undo clock"))))
            repo.create(form, Target(characterId, formId), Kind.CHANGE,
                Content(Time.NewOccurrence(shared, calendar, Date(3), Phase.AFTER), Value.Text("Ignis")))
            repo.create("rank-$suffix", Target(characterId, rankId), Kind.CHANGE,
                Content(Time.Occurrence(shared, Phase.AFTER), Value.Text("Mage")))
            repo.createOrder("order-$suffix", Time.NewOccurrence("oath-$suffix", calendar, Date(1)), Time.Occurrence(shared, Phase.BEFORE))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { navHost(it).navController.navigate(R.id.characterDetailFragment, bundleOf("characterId" to characterId)) }
                await(scenario) { it.findViewById<View>(R.id.btnTemporalHistory)?.isShown == true }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.btnTemporalHistory).performClick()) }
                await(scenario) { historyRow(it, "Ignis") != null }
                scenario.onActivity { assertFalse(historyView(it)!!.findViewById<View>(R.id.openTemporalOperations).isShown) }
                historyAction(scenario, "Ignis", R.string.temporal_record_correct_date)
                fun dateEdit(activity: MainActivity) = historyAlert(activity, TemporalBasisEditDialog.TAG)
                await(scenario) { dateEdit(it)?.findViewById<TextView>(R.id.editBasisRecords)?.text == it.getString(R.string.temporal_separate_all, 2) }
                scenario.onActivity { assertTrue(dateEdit(it)!!.findViewById<View>(R.id.editBasisRecords)!!.performClick()) }
                clickAccessibilityText(context.getString(R.string.temporal_separate_record, "Flame", "Rank",
                    context.getString(R.string.temporal_history_change), "Mage"))
                clickAccessibilityText(context.getString(R.string.confirm))
                await(scenario) { dateEdit(it)?.findViewById<TextView>(R.id.editBasisRecords)?.text == it.getString(R.string.temporal_separate_some, 1, 2) }
                scenario.recreate()
                await(scenario) {
                    dateEdit(it)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled == true &&
                        dateEdit(it)?.findViewById<TextView>(R.id.editBasisRecords)?.text == it.getString(R.string.temporal_separate_some, 1, 2)
                }
                scenario.onActivity {
                    val dialog = checkNotNull(dateEdit(it))
                    assertTrue(dialog.findViewById<CompoundButton>(R.id.editBasisKeepOrders)!!.run { isShown && isChecked })
                    dialog.findViewById<EditText>(R.id.changeYear)!!.setText("5")
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await(scenario) { context.getString(R.string.temporal_separate_scope, 1, 1) in
                    dateEdit(it)?.findViewById<TextView>(R.id.editBasisStatus)?.text?.toString().orEmpty() }
                assertEquals(3, year(form))
                commitHistoryAction(scenario, TemporalBasisEditDialog.TAG, R.string.save)
                assertEquals(5, year(form))
                assertEquals(3, year("rank-$suffix"))
                clickAccessibilityText(context.getString(R.string.temporal_undo))
                await(scenario) { year(form) == 3 }
                assertEquals(listOf("order-$suffix"), repo.historyTimeEvidence(characterId).links.map { it.code })

                await(scenario) { historyView(it)?.findViewById<View>(R.id.openTemporalOperations)?.isShown == true }
                scenario.onActivity { assertTrue(historyView(it)!!.findViewById<View>(R.id.openTemporalOperations).performClick()) }
                fun operation(activity: MainActivity) = historyAlert(activity, TemporalOperationsDialog.TAG)?.listView
                    ?.adapter?.takeIf { it.count == 1 }?.getItem(0)?.toString().orEmpty()
                val undone = context.getString(R.string.temporal_operation_undone, "").trim()
                await(scenario) { undone in operation(it) }
                var row = ""
                scenario.onActivity { row = operation(it) }
                assertTrue(row, row.startsWith(context.getString(R.string.temporal_operation_separation) + " · Form"))
                clickAccessibilityText(row)
                clickAccessibilityText(context.getString(R.string.temporal_redo))
                await(scenario) { year(form) == 5 && undone !in operation(it) }

                // What was added since is named instead of being carried along.
                val separated = checkNotNull(db.temporalRecordDao().record(form))
                repo.correct(form, separated.revision, Content(Time.Occurrence(separated.basisCode, Phase.AFTER), Value.Text("Ignis II")))
                scenario.onActivity { row = operation(it) }
                clickAccessibilityText(row)
                clickAccessibilityText(context.getString(R.string.temporal_undo))
                awaitAccessibilityText(context.getString(R.string.temporal_undo_edited), matchWhole = false)
                assertEquals(5, year(form))
            }
        } finally {
            db.withTransaction {
                val sqlite = db.openHelper.writableDatabase
                sqlite.execSQL("DELETE FROM temporal_attribute_records WHERE characterId = ?", arrayOf(characterId))
                sqlite.execSQL("DELETE FROM temporal_order_links WHERE earlierBasisCode = ?", arrayOf("oath-$suffix"))
                sqlite.execSQL("DELETE FROM temporal_bases WHERE calendarCode = ?", arrayOf(calendar))
                db.characterDao().deleteById(characterId)
                db.novelDao().deleteById(novelId)
                db.universeDao().delete(universe.copy(id = universeId))
                sqlite.execSQL("DELETE FROM temporal_calendars WHERE code = ?", arrayOf(calendar))
            }
        }
    }

    private fun editor(activity: MainActivity): AlertDialog? {
        val detail = navHost(activity).childFragmentManager.primaryNavigationFragment
        val fragment = detail?.childFragmentManager?.findFragmentByTag(StateChangeEditDialog.TAG) as? StateChangeEditDialog
        return fragment?.dialog as? AlertDialog
    }

    private fun historySheet(activity: MainActivity) = navHost(activity).childFragmentManager
        .primaryNavigationFragment?.childFragmentManager?.findFragmentByTag(TemporalHistorySheet.TAG)

    private fun historyView(activity: MainActivity): View? = historySheet(activity)?.view

    private fun historyAlert(activity: MainActivity, tag: String): AlertDialog? =
        (historySheet(activity)?.childFragmentManager?.findFragmentByTag(tag) as? DialogFragment)?.dialog as? AlertDialog

    private fun historyRow(activity: MainActivity, token: String): TextView? =
        historyView(activity)?.findViewById<View>(R.id.historyEntries)?.let(::descendants)
            ?.filterIsInstance<TextView>()?.firstOrNull { it.text.contains(token) }

    private fun historyAction(scenario: ActivityScenario<MainActivity>, token: String, label: Int) {
        await(scenario) { historyRow(it, token) != null }
        scenario.onActivity { assertTrue(historyRow(it, token)!!.performClick()) }
        clickAccessibilityText(instrumentation.targetContext.getString(label))
    }

    private fun commitHistoryAction(scenario: ActivityScenario<MainActivity>, tag: String, label: Int) {
        await(scenario) {
            val action = historyAlert(it, tag)?.getButton(AlertDialog.BUTTON_POSITIVE)
            action?.isEnabled == true && action.text.toString() == it.getString(label)
        }
        scenario.onActivity { assertTrue(historyAlert(it, tag)!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
        await(scenario) { historyAlert(it, tag) == null }
    }

    private fun historyResult(activity: MainActivity): String? = historyView(activity)
        ?.findViewById<TextView>(R.id.historyResult)?.text?.toString()

    private fun clickAccessibilityText(text: String) {
        val node = awaitAccessibilityText(text)
        val clickable = generateSequence(node) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
        if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
            instrumentation.waitForIdleSync()
            return
        }
        val bounds = Rect().also(node::getBoundsInScreen)
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        instrumentation.waitForIdleSync()
    }

    /** A list dialog renders only the rows that fit, so on a small screen a later option exists only after scrolling. */
    private fun scrollDialogList(forward: Boolean): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        fun lists(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
            if (node.isScrollable && node.className == "android.widget.ListView") yield(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let { yieldAll(lists(it)) }
        }
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return lists(root).firstOrNull()?.performAction(action) == true
    }

    private fun awaitAccessibilityText(text: String, matchWhole: Boolean = true): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        val scrollFrom = SystemClock.elapsedRealtime() + 600
        var forward = true
        while (SystemClock.elapsedRealtime() < deadline) {
            instrumentation.uiAutomation.windows.asSequence()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isActive }.thenByDescending { it.layer })
                .flatMap { it.root?.findAccessibilityNodeInfosByText(text).orEmpty().asSequence() }
                .firstOrNull {
                    it.isVisibleToUser && it.text?.toString()?.let { value ->
                        if (matchWhole) value == text else text in value
                    } == true
                }
                ?.let { return it }
            // The option may simply not be drawn yet, so a list passed over while waiting is swept back again.
            if (SystemClock.elapsedRealtime() >= scrollFrom) {
                if (!scrollDialogList(forward)) forward = !forward
                Thread.sleep(160)
            }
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
        var timeline: String? = null
        scenario.onActivity { activity ->
            label = contextLabel(activity)
            timeline = navHost(activity).childFragmentManager.primaryNavigationFragment?.view?.let { view ->
                val list = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.timelineRecyclerView) ?: return@let null
                "${view.findViewById<MaterialToolbar>(R.id.toolbar)?.title}, search '${view.findViewById<EditText>(R.id.searchEdit)?.text}', " +
                    "${list.adapter?.itemCount} rows shown=${list.isShown}, '${view.findViewById<TextView>(R.id.emptyTitle)?.text}'"
            }
        }
        fail("The expected time view was not rendered. Last context: $label. Timeline: $timeline")
    }
}
