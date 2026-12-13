package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalNovelCalendarReference
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value

/** Local row IDs are stripped before this snapshot leaves the database. */
data class TemporalBackupSnapshot(
    val calendars: List<TemporalCalendar>,
    val bases: List<TemporalBasis>,
    val order: List<TemporalOrderLink>,
    val records: List<Record>,
    val novelCalendars: List<TemporalNovelCalendarReference>? = null,
    val eventReferences: List<EventReference>? = null,
    val profileLinks: List<ProfileLink>? = null,
    val eventBases: List<EventBasis>? = null
) {
    data class FieldReference(val universeCode: String?, val key: String)
    data class EventReference(val recordCode: String, val eventCode: String, val attached: Boolean)

    /** The occurrence whose date an event decides. Unattached when the event is gone or outside the exported scope. */
    data class EventBasis(val basisCode: String, val eventCode: String, val attached: Boolean)

    /** An item whose profile value follows its records, with the value it last received. */
    data class ProfileLink(val characterCode: String, val aspect: TemporalAspect, val fieldReference: FieldReference?, val applied: String)

    data class Record(
        val fact: TemporalAttributeRecord,
        val hasCharacterReference: Boolean,
        val fieldReference: FieldReference?
    ) {
        init {
            require(fact.characterId == null && fact.fieldDefinitionId == null)
        }
    }

    val isEmpty: Boolean
        get() = calendars.isEmpty() && bases.isEmpty() && order.isEmpty() && records.isEmpty() &&
            novelCalendars.isNullOrEmpty() && eventReferences.isNullOrEmpty()

    /** Everything a restore brings back on its own, so that two snapshots can be set side by side. */
    internal fun rowsByKey(): Map<Pair<String, String>, Any> = buildMap {
        calendars.forEach { put("calendar" to it.code, it) }
        bases.forEach { put("basis" to it.code, it) }
        order.forEach { put("order" to it.code, it) }
        records.forEach { put("record" to it.fact.code, it) }
        novelCalendars.orEmpty().forEach { put("novel" to it.novelCode, it) }
    }

    /** Records about a name or image need a reader that knows them: an older one would treat them as field records. */
    val hasCharacterAspects: Boolean get() = records.any { it.fact.aspect != TemporalAspect.FIELD }

    /** Files written before records had an aspect describe fields only; the missing property arrives as null. */
    @Suppress("USELESS_CAST")
    internal fun fromFieldOnlyFormat(): TemporalBackupSnapshot = copy(records = records.map { row ->
        require((row.fact.aspect as TemporalAspect?).let { it == null || it == TemporalAspect.FIELD })
        row.copy(fact = row.fact.copy(aspect = TemporalAspect.FIELD))
    })

    val imagePaths: List<String>
        get() = records.mapNotNull { it.fact.takeIf { fact -> fact.aspect == TemporalAspect.IMAGE }?.rawText }.distinct()

    /** Following is a setting beside the recorded history, and its last value moves without any record being edited. */
    internal fun sameHistory(other: TemporalBackupSnapshot): Boolean =
        copy(profileLinks = null) == other.copy(profileLinks = null)

    /** Image files get new locations on the device that receives them. Unlisted paths are kept as missing evidence. */
    internal fun withImagePaths(paths: Map<String, String>): TemporalBackupSnapshot = mapImages { paths[it] ?: it }

    /** A copy restored elsewhere differs in file locations only, which are not part of the recorded history. */
    internal fun withoutImageLocations(): TemporalBackupSnapshot = mapImages { "" }

    /**
     * These rows as they take the place of [stored]. One that says the same keeps its stored revision; one that differs
     * gets a newer revision than either side, so an editor opened before notices. What the app has attached since stays
     * attached, and an image the app has moved is kept where it is.
     */
    internal fun over(stored: TemporalBackupSnapshot, imageExists: (String) -> Boolean): TemporalBackupSnapshot {
        fun <T> merged(rows: List<T>, known: List<T>, code: (T) -> String, revision: (T) -> Long, with: (T, Long) -> T): List<T> {
            val byCode = known.associateBy(code)
            return rows.map { row ->
                val old = byCode[code(row)] ?: return@map row
                if (with(row, revision(old)) == old) old else with(row, maxOf(revision(row), revision(old)) + 1)
            }
        }
        val known = stored.records.associateBy { it.fact.code }
        val attached = records.map { row ->
            val old = known[row.fact.code] ?: return@map row
            var fact = row.fact
            if (!row.hasCharacterReference && old.hasCharacterReference) fact = fact.copy(characterCode = old.fact.characterCode)
            val path = fact.rawText
            val oldPath = old.fact.rawText
            if (fact.aspect == TemporalAspect.IMAGE && path != null && oldPath != null && path != oldPath &&
                !imageExists(path) && imageExists(oldPath)
            ) fact = fact.copy(rawText = oldPath)
            Record(fact, row.hasCharacterReference || old.hasCharacterReference, row.fieldReference ?: old.fieldReference)
        }
        return copy(
            bases = merged(bases, stored.bases, { it.code }, { it.revision }, { row, revision -> row.copy(revision = revision) }),
            order = merged(order, stored.order, { it.code }, { it.revision }, { row, revision -> row.copy(revision = revision) }),
            records = merged(attached, stored.records, { it.fact.code }, { it.fact.revision },
                { row, revision -> row.copy(fact = row.fact.copy(revision = revision)) }),
            novelCalendars = novelCalendars?.let { rows ->
                merged(rows, stored.novelCalendars.orEmpty(), { it.novelCode }, { it.revision }, { row, revision -> row.copy(revision = revision) })
            }
        )
    }

    private fun mapImages(location: (String) -> String): TemporalBackupSnapshot = if (!hasCharacterAspects) this else
        copy(records = records.map { row ->
            val path = row.fact.rawText
            if (row.fact.aspect != TemporalAspect.IMAGE || path == null) row
            else row.copy(fact = row.fact.copy(rawText = location(path)))
        }, profileLinks = profileLinks?.map { link ->
            if (link.aspect != TemporalAspect.IMAGE || link.applied.isEmpty()) link else link.copy(applied = location(link.applied))
        })

    internal fun requireValid() {
        val calendarCodes = calendars.mapTo(hashSetOf()) {
            require(it.code.isNotBlank() && it.name.isNotBlank())
            it.code
        }
        require(calendarCodes.size == calendars.size)
        fun requireCalendar(code: String?) = require(code == null || code in calendarCodes)

        val basesByCode = bases.associateBy { it.code }
        val periods = hashSetOf<Pair<String, String>>()
        require(basesByCode.size == bases.size)
        for (basis in bases) {
            require(basis.code.isNotBlank() && basis.revision >= 0)
            requireCalendar(basis.calendarCode)
            require(basis.year != null || (basis.month == null && basis.day == null))
            val date = basis.year?.let { Date(it, basis.month, basis.day) }
            require(basis.kind in TemporalBasisKind.entries)
            when (basis.kind) {
                TemporalBasisKind.OCCURRENCE -> require(basis.periodKey == null)
                TemporalBasisKind.PERIOD_END -> {
                    val calendar = requireNotNull(basis.calendarCode)
                    val key = requireNotNull(date).periodKey()
                    require(basis.periodKey == key && periods.add(calendar to key))
                }
            }
        }
        fun requireBoundary(code: String, phase: Phase) {
            val basis = requireNotNull(basesByCode[code])
            require(phase in Phase.entries && (basis.kind == TemporalBasisKind.OCCURRENCE || phase == Phase.AT))
        }
        require(order.map { it.code }.distinct().size == order.size)
        for (link in order) {
            require(link.code.isNotBlank() && link.revision >= 0)
            requireBoundary(link.earlierBasisCode, link.earlierPhase)
            requireBoundary(link.laterBasisCode, link.laterPhase)
        }
        val recordCodes = records.mapTo(hashSetOf()) { it.fact.code }
        require(recordCodes.size == records.size)
        for ((fact, _, field) in records) {
            require(fact.characterId == null && fact.fieldDefinitionId == null)
            require(fact.code.isNotBlank() && fact.characterCode.isNotBlank() && fact.fieldKeyAtCreation.isNotBlank())
            require(fact.revision >= 0 && fact.kind in Kind.entries && fact.valueKind in TemporalValueKind.entries)
            require((fact.rawText != null) == (fact.valueKind == TemporalValueKind.TEXT))
            requirePresent(fact.note)
            requirePresent(fact.aspect)
            when (fact.aspect) {
                TemporalAspect.FIELD -> Unit
                TemporalAspect.NAME, TemporalAspect.IMAGE -> {
                    require(field == null && fact.fieldKeyAtCreation == fact.aspect.reservedKey && fact.fieldUniverseCode == null)
                    val subject = if (fact.aspect == TemporalAspect.NAME) TemporalSubject.NAME else TemporalSubject.IMAGE
                    fact.rawText?.let { require(subject.accepts(Value.Text(it))) }
                }
            }
            requireBoundary(fact.basisCode, fact.phase)
            require(field == null || field.key.isNotBlank())
        }
        val bindings = novelCalendars.orEmpty()
        require(bindings.map { it.novelCode }.distinct().size == bindings.size)
        for (binding in bindings) {
            require(binding.novelCode.isNotBlank() && binding.revision >= 0)
            requireCalendar(binding.calendarCode)
        }
        val referenced = hashSetOf<String>()
        for (reference in eventReferences.orEmpty()) {
            require(reference.recordCode in recordCodes && reference.eventCode.isNotBlank() && referenced.add(reference.recordCode))
        }
        val owned = eventBases.orEmpty()
        require(owned.distinctBy { it.basisCode }.size == owned.size)
        require(owned.filter { it.attached }.let { attached -> attached.distinctBy { it.eventCode }.size == attached.size })
        for (link in owned) {
            val basis = requireNotNull(basesByCode[link.basisCode])
            require(link.eventCode.isNotBlank() && basis.kind == TemporalBasisKind.OCCURRENCE && basis.calendarCode != null && basis.year != null)
        }
        requireProfileLinks()
    }

    private fun requireProfileLinks() {
        val recorded = records.filter { it.hasCharacterReference && (it.fact.aspect != TemporalAspect.FIELD || it.fieldReference != null) }
            .mapTo(hashSetOf()) { Triple(it.fact.characterCode, it.fact.aspect, it.fieldReference) }
        val seen = hashSetOf<Triple<String, TemporalAspect, FieldReference?>>()
        for (link in profileLinks.orEmpty()) {
            val item = Triple(link.characterCode, link.aspect, link.fieldReference)
            requirePresent(link.applied)
            require(item in recorded && seen.add(item))
        }
    }

    private fun requirePresent(value: Any?) {
        requireNotNull(value)
    }
}
