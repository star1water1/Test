package com.novelcharacter.app.share

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TrashSnapshot
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.OrderEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorldPackageTemporalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val db get() = (context as NovelCharacterApp).database

    @Test
    fun selectedWorldRoundTripsItsOwnFactsAndKeepsItsOrderingDependencies() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val repo = TemporalRecordRepository(db)
        val oldTime = repo.backupSnapshot()
        val worlds = mutableListOf<Long>()
        val trashIds = mutableListOf<Long>()
        val extract = File(context.cacheDir, "temporal-package-$suffix").apply { mkdirs() }
        var file: File? = null
        var plainFile: File? = null
        try {
            val worldId = db.universeDao().insert(Universe(name = "Fire $suffix", code = "fire-$suffix")).also(worlds::add)
            val externalWorld = db.universeDao().insert(Universe(name = "Outside $suffix", code = "outside-$suffix")).also(worlds::add)
            val world = checkNotNull(db.universeDao().getUniverseById(worldId))
            val selectedWork = db.novelDao().insert(Novel(title = "Selected work", universeId = worldId, standardYear = 4))
            val unselectedWork = db.novelDao().insert(Novel(title = "Other work", universeId = worldId))
            val externalWork = db.novelDao().insert(Novel(title = "External work", universeId = externalWorld))
            val character = db.characterDao().insert(Character(name = "Flame", novelId = selectedWork))
            val omittedCharacter = db.characterDao().insert(Character(name = "Other character", novelId = unselectedWork))
            val externalCharacter = db.characterDao().insert(Character(name = "External character", novelId = externalWork))
            val relocated = db.characterDao().insert(Character(name = "Relocated", novelId = externalWork))
            val field = db.fieldDefinitionDao().insert(FieldDefinition(universeId = worldId, key = "form", name = "Form", type = "TEXT"))
            val externalField = db.fieldDefinitionDao().insert(
                FieldDefinition(universeId = externalWorld, key = "form", name = "External form", type = "TEXT")
            )
            val clock = "clock-$suffix"
            val transition = "fire-basis-$suffix"
            val boundary = Time.PeriodEnd(clock, Date(4))
            val future = Time.PeriodEnd(clock, Date(7))
            repo.applyNovelCalendar(repo.planNovelCalendar(selectedWork,
                CalendarSelection.Create(TemporalCalendar(clock, "Shared clock"))))
            val target = Target(character, field)
            val before = repo.create("before-$suffix", target, Kind.OBSERVATION,
                Content(Time.NewOccurrence(transition, clock, null, Phase.BEFORE), Value.Text("Flame")))
            val after = repo.create("after-$suffix", target, Kind.CHANGE,
                Content(Time.Occurrence(transition, Phase.AFTER), Value.Text("  Ignis  "), "Kept note"))
            val inactive = repo.create("inactive-$suffix", target, Kind.OBSERVATION,
                Content(Time.PeriodEnd(clock, Date(-1)), Value.Unknown))
            repo.withdraw(inactive.code, 0)
            val externalFact = repo.create("external-fact-$suffix", Target(externalCharacter, externalField), Kind.OBSERVATION,
                Content(boundary, Value.Text("PRIVATE OUTSIDE VALUE"), "PRIVATE OUTSIDE NOTE"))
            val order = repo.createOrder("edge-$suffix", Time.Occurrence(transition, Phase.AFTER), boundary)
            val inactiveOrder = repo.createOrder("inactive-edge-$suffix", boundary, future)
            repo.applyOrder(repo.planOrder(inactiveOrder.code, OrderEdit.Withdraw))
            repo.create("omitted-fact-$suffix", Target(omittedCharacter, field), Kind.OBSERVATION,
                Content(Time.PeriodEnd(clock, Date(2)), Value.Text("UNSELECTED WORK VALUE")))
            val archived = repo.create("archived-$suffix", Target(relocated, externalField), Kind.OBSERVATION,
                Content(Time.PeriodEnd(clock, Date(3)), Value.Text("Kept archived value")))
            val eventReferences = TemporalEventReferenceRepository(db)
            val includedEvent = TimelineEvent(year = 7, description = "Public fire", universeId = worldId, code = "public-event-$suffix")
            val outsideEvent = TimelineEvent(year = 8, description = "PRIVATE OUTSIDE EVENT", universeId = externalWorld, code = "outside-event-$suffix")
            val includedEventId = db.timelineDao().insert(includedEvent)
            val outsideEventId = db.timelineDao().insert(outsideEvent)
            eventReferences.change(eventReferences.choices(character, after.code, after.revision).source, EventSelection(includedEventId, includedEvent.code))
            eventReferences.change(eventReferences.choices(relocated, archived.code, archived.revision).source, EventSelection(outsideEventId, outsideEvent.code))
            val relocatedRow = checkNotNull(db.characterDao().getCharacterById(relocated))
            db.characterDao().update(relocatedRow.copy(novelId = selectedWork))

            val plainWorld = db.universeDao().insert(Universe(name = "Plain $suffix", code = "plain-$suffix")).also(worlds::add)
            val exporter = WorldPackageExporter(context, db)
            val plainResult = exporter.export(WorldPackageExporter.ExportConfig(plainWorld, includeImages = false))
            plainFile = plainResult.file
            assertNull(plainResult.temporal)
            val reader = WorldPackageImporter(context)
            val plain = reader.read(plainResult.file, extract) as WorldPackageImporter.ReadResult.Ok
            assertEquals(WorldPackageEntries.BASE_SCHEMA_VERSION, plain.contents.manifest.schemaVersion)
            assertNull(plain.contents.temporal)
            val exported = exporter.export(WorldPackageExporter.ExportConfig(worldId, listOf(selectedWork), includeImages = false))
            file = exported.file
            assertEquals(WorldPackageTemporal.Summary(4, 2, 2, 1, 1), exported.temporal)
            ZipFile(exported.file).use { archive ->
                val entry = checkNotNull(archive.getEntry(WorldPackageEntries.TEMPORAL_HISTORY))
                val data = archive.getInputStream(entry).bufferedReader().use { it.readText() }
                assertFalse(data.contains("PRIVATE OUTSIDE VALUE"))
                assertFalse(data.contains("PRIVATE OUTSIDE NOTE"))
                assertFalse(data.contains("UNSELECTED WORK VALUE"))
                assertFalse(data.contains(externalFact.characterCode))
                assertFalse(data.contains(externalFact.code))
                assertFalse(data.contains(outsideEvent.description))
            }
            val packageContents = (reader.read(exported.file, extract) as WorldPackageImporter.ReadResult.Ok).contents
            assertEquals(WorldPackageEntries.EVENT_REFERENCE_SCHEMA_VERSION, packageContents.manifest.schemaVersion)
            assertEquals(listOf("Selected work"), packageContents.novels.map { it.title })
            assertEquals(listOf(includedEvent.description), packageContents.events.map { it.description })
            val payload = checkNotNull(packageContents.temporal)
            val copied = reader.import(packageContents, WorldPackageImporter.Mode.AS_NEW, null, extract, emptySet())
            assertEquals(exported.temporal, copied.temporal)
            val copiedWorld = db.universeDao().getAllUniversesList().single { it.name == copied.universeName }.also { worlds.add(it.id) }
            val work = db.novelDao().getNovelsByUniverseList(copiedWorld.id).single()
            val copiedCharacters = db.characterDao().getCharactersByNovelList(work.id)
            val copiedFlame = copiedCharacters.single { it.name == "Flame" }
            val copiedField = db.fieldDefinitionDao().getFieldsByUniverseList(copiedWorld.id).single()
            val copiedClock = checkNotNull(repo.novelCalendar(work.id)).code
            assertNotEquals(clock, copiedClock)
            assertNotEquals(after.characterCode, copiedFlame.code)
            val copiedTarget = Target(copiedFlame.id, copiedField.id)
            val originalResult = repo.resolve(target, boundary) as Result.Determined
            val copiedResult = repo.resolve(copiedTarget, Time.PeriodEnd(copiedClock, Date(4))) as Result.Determined
            assertEquals(Value.Text("  Ignis  "), originalResult.value)
            assertEquals(originalResult.value, copiedResult.value)
            assertEquals(1, copiedResult.constraints.size)
            assertTrue(order.code !in copiedResult.constraints)
            val copiedEntries = repo.history(copiedFlame.id).single().entries
            val copiedBefore = copiedEntries.single { it.record.phase == Phase.BEFORE }
            assertNotEquals(before.basisCode, copiedBefore.basis.code)
            assertEquals(Value.Text("Flame"), copiedBefore.value)
            assertEquals("Kept note", copiedEntries.single { it.record.phase == Phase.AFTER }.record.note)
            val copiedAfter = copiedEntries.single { it.record.phase == Phase.AFTER }
            val copiedEventReference = checkNotNull(db.temporalRecordDao().eventReference(copiedAfter.record.code))
            assertEquals(includedEvent.description, copiedAfter.relatedEvent?.description)
            assertNotEquals(includedEventId, copiedEventReference.eventId)
            assertNotEquals(includedEvent.code, copiedEventReference.eventCode)
            assertTrue(copiedEntries.single { it.record.kind == Kind.OBSERVATION && it.record.phase == Phase.AT }.record.withdrawn)
            val copiedArchived = repo.history(copiedCharacters.single { it.name == "Relocated" }.id).single()
            assertFalse(copiedArchived.canResolve)
            assertNull(copiedArchived.entries.single().record.fieldDefinitionId)
            assertEquals(archived.rawText, copiedArchived.entries.single().record.rawText)
            val copiedOutside = checkNotNull(db.temporalRecordDao().eventReference(copiedArchived.entries.single().record.code))
            assertNull(copiedOutside.eventId)
            assertEquals(outsideEvent.code, copiedOutside.eventCode)

            val oldOperations = db.trashSnapshotDao().getOperationsOldestFirst()
            val beforeOverwrite = repo.backupSnapshot()
            val invalid = payload.copy(snapshot = payload.snapshot.copy(order = payload.snapshot.order + order.copy(
                code = "cycle-$suffix", earlierBasisCode = order.laterBasisCode, earlierPhase = order.laterPhase,
                laterBasisCode = order.earlierBasisCode, laterPhase = order.earlierPhase
            )))
            try {
                reader.import(packageContents.copy(temporal = invalid), WorldPackageImporter.Mode.OVERWRITE, world, extract, emptySet())
                fail("A package with contradictory ordering must fail")
            } catch (_: TemporalRecordRepository.InvalidOrder) {
                // A failed replacement rolls the original world and its trash references back together.
            }
            assertEquals(world, db.universeDao().getUniverseById(worldId))
            assertNotNull(db.characterDao().getCharacterById(character))
            assertEquals(beforeOverwrite, repo.backupSnapshot())
            assertEquals(oldOperations, db.trashSnapshotDao().getOperationsOldestFirst())

            val replaced = reader.import(packageContents, WorldPackageImporter.Mode.OVERWRITE, world, extract, emptySet())
            val newWorld = db.universeDao().getAllUniversesList().single { it.name == replaced.universeName }
                .also { worlds.add(it.id) }
            val priorKeys = oldOperations.mapTo(hashSetOf()) { it.opKey }
            val operation = db.trashSnapshotDao().getOperationsOldestFirst().single { it.opKey !in priorKeys }
            val trashRows = db.trashSnapshotDao().getByOperation(operation.opKey, -1)
            trashIds.addAll(trashRows.map { it.id })
            assertEquals(exported.temporal, replaced.temporal)
            assertNull(db.universeDao().getUniverseById(worldId))
            assertEquals(world.code, newWorld.code)
            assertTrue(trashRows.any { it.entityType == TrashSnapshot.TYPE_UNIVERSE && it.entityName == world.name })
            val deletedCharacter = trashRows.single { it.entityType == TrashSnapshot.TYPE_CHARACTER && it.entityName == "Flame" }
            val references = db.temporalRecordDao().trashReferences(deletedCharacter.id)
            assertEquals(setOf(before.code, after.code, inactive.code), references.mapTo(hashSetOf()) { it.recordCode })
            val replacementWork = db.novelDao().getNovelsByUniverseList(newWorld.id).single()
            val replacementFlame = db.characterDao().getCharactersByNovelList(replacementWork.id).single { it.name == "Flame" }
            val replacementField = db.fieldDefinitionDao().getFieldsByUniverseList(newWorld.id).single()
            val replacementCalendar = checkNotNull(repo.novelCalendar(replacementWork.id))
            val replacementValue = repo.resolve(Target(replacementFlame.id, replacementField.id),
                Time.PeriodEnd(replacementCalendar.code, Date(4))) as Result.Determined
            assertEquals(originalResult.value, replacementValue.value)
        } finally {
            removeFixture(worlds, trashIds, oldTime, repo)
            extract.deleteRecursively()
            file?.parentFile?.deleteRecursively()
            plainFile?.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun namesAndPastImagesTravelWithTheirFiles() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val repo = TemporalRecordRepository(db)
        val oldTime = repo.backupSnapshot()
        val oldFiles = context.filesDir.listFiles().orEmpty().toSet()
        val worlds = mutableListOf<Long>()
        val extract = File(context.cacheDir, "temporal-images-$suffix").apply { mkdirs() }
        val packages = mutableListOf<File>()
        try {
            val current = File(context.filesDir, "char_current_$suffix.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val past = File(context.filesDir, "char_past_$suffix.png").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
            val worldId = db.universeDao().insert(Universe(name = "Images $suffix", code = "images-$suffix")).also(worlds::add)
            val work = db.novelDao().insert(Novel(title = "Images", universeId = worldId))
            val character = db.characterDao().insert(Character(name = "Flame", novelId = work,
                imagePaths = JSONArray(listOf(current.absolutePath)).toString()))
            val clock = "image-clock-$suffix"
            repo.applyNovelCalendar(repo.planNovelCalendar(work, CalendarSelection.Create(TemporalCalendar(clock, "Clock"))))
            val image = Target(character, TemporalSubject.IMAGE)
            val name = TemporalName("Ignis", "Ig", "nis").encode()
            repo.create("image-past-$suffix", image, Kind.OBSERVATION, Content(Time.PeriodEnd(clock, Date(1)), Value.Text(past.absolutePath)))
            repo.create("image-now-$suffix", image, Kind.OBSERVATION, Content(Time.PeriodEnd(clock, Date(2)), Value.Text(current.absolutePath)))
            repo.create("name-$suffix", Target(character, TemporalSubject.NAME), Kind.CHANGE,
                Content(Time.PeriodEnd(clock, Date(1)), Value.Text(name)))
            db.novelDao().update(checkNotNull(db.novelDao().getNovelById(work)).copy(standardYear = 2))
            repo.followRecords(checkNotNull(repo.readProfile(image)))

            val reader = WorldPackageImporter(context)
            val folders = mutableMapOf<WorldPackageContents, File>()
            suspend fun exported(images: Boolean): WorldPackageContents {
                val folder = File(extract, "images-$images").apply { mkdirs() }
                val result = WorldPackageExporter(context, db).export(WorldPackageExporter.ExportConfig(worldId, includeImages = images))
                packages.add(result.file)
                return (reader.read(result.file, folder) as WorldPackageImporter.ReadResult.Ok).contents.also { folders[it] = folder }
            }
            val contents = exported(images = true)
            assertEquals(WorldPackageEntries.PROFILE_LINK_SCHEMA_VERSION, contents.manifest.schemaVersion)
            // The current image already travels with the character.
            assertEquals(listOf(past.absolutePath), contents.temporal?.images)

            suspend fun copyOf(source: WorldPackageContents): Map<Int?, File> {
                val copied = reader.import(source, WorldPackageImporter.Mode.AS_NEW, null, folders.getValue(source), emptySet())
                val world = db.universeDao().getAllUniversesList().single { it.name == copied.universeName }.also { worlds.add(it.id) }
                val owner = db.characterDao().getCharactersByUniverseList(world.id).single()
                val history = repo.history(owner.id)
                assertEquals(Value.Text(name), history.single { it.subject == TemporalSubject.NAME }.entries.single().value)
                val recorded = history.single { it.subject == TemporalSubject.IMAGE }.entries
                    .associate { it.basis.year to File((it.value as Value.Text).raw) }
                if (source === contents) assertEquals(listOf(recorded.getValue(2).path), JSONArray(owner.imagePaths).let { paths ->
                    List(paths.length()) { paths.getString(it) }
                })
                // The copy follows its own records and starts in step with its own file.
                val placed = checkNotNull(repo.readProfile(Target(owner.id, TemporalSubject.IMAGE)))
                assertTrue(placed.follows && !placed.held)
                if (source === contents) assertEquals(recorded.getValue(2).path, placed.applied)
                return recorded
            }
            val copied = copyOf(contents)
            assertNotEquals(past.path, copied.getValue(1).path)
            assertArrayEquals(past.readBytes(), copied.getValue(1).readBytes())
            assertArrayEquals(current.readBytes(), copied.getValue(2).readBytes())

            // Without images the evidence still arrives, and nothing else takes the missing file's place.
            val textOnly = exported(images = false)
            assertEquals(past.name, copyOf(textOnly).getValue(1).name)
        } finally {
            removeFixture(worlds, emptyList(), oldTime, repo)
            extract.deleteRecursively()
            packages.forEach { it.parentFile?.deleteRecursively() }
            context.filesDir.listFiles().orEmpty().filter { it !in oldFiles && it.isFile && it.name.startsWith("char_") }.forEach { it.delete() }
        }
    }

    @Test
    fun recordsThatHappenedAtAnEventTravelWithIt() = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val repo = TemporalRecordRepository(db)
        val oldTime = repo.backupSnapshot()
        val worlds = mutableListOf<Long>()
        val extract = File(context.cacheDir, "event-package-$suffix").apply { mkdirs() }
        var file: File? = null
        try {
            val world = db.universeDao().insert(Universe(name = "War $suffix", code = "war-$suffix")).also(worlds::add)
            val work = db.novelDao().insert(Novel(title = "War book", universeId = world, standardYear = 1350))
            val person = db.characterDao().insert(Character(name = "Flame", novelId = work))
            val field = db.fieldDefinitionDao().insert(FieldDefinition(universeId = world, key = "rank", name = "Rank", type = "TEXT"))
            val clock = "war-clock-$suffix"
            repo.applyNovelCalendar(repo.planNovelCalendar(work, CalendarSelection.Create(TemporalCalendar(clock, "War clock"))))
            val event = TimelineEvent(year = 1300, month = 5, day = 3, description = "War", universeId = world, code = "war-event-$suffix")
            val eventId = db.timelineDao().insert(event)
            val record = repo.create("war-rank-$suffix", Target(person, field), Kind.CHANGE,
                Content(Time.NewOccurrence("war-basis-$suffix", clock, null, Phase.AFTER), Value.Text("Captain")))
            val links = TemporalEventReferenceRepository(db)
            links.change(links.choices(person, record.code, 0).source, EventSelection(eventId, event.code, occurs = true))

            val exported = WorldPackageExporter(context, db).export(WorldPackageExporter.ExportConfig(world, includeImages = false))
            file = exported.file
            assertEquals(0, exported.temporal?.unresolvedEventReferences)
            val reader = WorldPackageImporter(context)
            val contents = (reader.read(exported.file, extract) as WorldPackageImporter.ReadResult.Ok).contents
            assertEquals(WorldPackageEntries.EVENT_BASIS_SCHEMA_VERSION, contents.manifest.schemaVersion)
            val copied = reader.import(contents, WorldPackageImporter.Mode.AS_NEW, null, extract, emptySet())
            val copy = db.universeDao().getAllUniversesList().single { it.name == copied.universeName }.also { worlds.add(it.id) }
            val copiedEvent = db.timelineDao().getEventsByUniverseList(copy.id).single()
            val copiedBasis = checkNotNull(db.temporalRecordDao().eventBasisOf(copiedEvent.id))
            assertNotEquals("war-basis-$suffix", copiedBasis.basisCode)
            assertEquals("Captain", db.temporalRecordDao().recordsOn(listOf(copiedBasis.basisCode)).single().rawText)
            assertEquals(eventId, db.temporalRecordDao().eventBasis("war-basis-$suffix")?.eventId)
        } finally {
            removeFixture(worlds, emptyList(), oldTime, repo)
            extract.deleteRecursively()
            file?.parentFile?.deleteRecursively()
        }
    }

    private suspend fun removeFixture(
        worlds: List<Long>, trashIds: List<Long>, oldTime: TemporalBackupSnapshot, repo: TemporalRecordRepository
    ) {
        db.withTransaction {
            for (id in trashIds) db.trashSnapshotDao().deleteById(id)
            val now = repo.backupSnapshot()
            val sqlite = db.openHelper.writableDatabase
            fun remove(table: String, codes: Set<String>, retained: Set<String>) {
                for (code in codes - retained) sqlite.execSQL("DELETE FROM $table WHERE code = ?", arrayOf(code))
            }
            remove("temporal_attribute_records", now.records.mapTo(hashSetOf()) { it.fact.code },
                oldTime.records.mapTo(hashSetOf()) { it.fact.code })
            remove("temporal_order_links", now.order.mapTo(hashSetOf()) { it.code }, oldTime.order.mapTo(hashSetOf()) { it.code })
            remove("temporal_bases", now.bases.mapTo(hashSetOf()) { it.code }, oldTime.bases.mapTo(hashSetOf()) { it.code })
            for (id in worlds) {
                db.timelineDao().deleteAllByUniverse(id)
                for (character in db.characterDao().getCharactersByUniverseList(id)) db.characterDao().deleteById(character.id)
                for (novel in db.novelDao().getNovelsByUniverseList(id)) db.novelDao().deleteById(novel.id)
                db.universeDao().getUniverseById(id)?.let { db.universeDao().delete(it) }
            }
            remove("temporal_calendars", now.calendars.mapTo(hashSetOf()) { it.code }, oldTime.calendars.mapTo(hashSetOf()) { it.code })
        }
    }
}
