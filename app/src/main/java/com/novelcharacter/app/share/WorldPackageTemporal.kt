package com.novelcharacter.app.share

import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.repository.recordedDate
import com.novelcharacter.app.data.repository.withDate
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TemporalAspect

/** A world's records and the dates and ordering links used by those records. */
data class WorldPackageTemporal(
    val snapshot: TemporalBackupSnapshot,
    val detachedFieldLinks: Int,
    /** Recorded images outside the characters' current lists, in the order of their `images/temporal_*` entries. */
    val images: List<String>? = null
) {
    val schemaVersion: Int get() = when {
        !snapshot.eventBases.isNullOrEmpty() -> WorldPackageEntries.EVENT_BASIS_SCHEMA_VERSION
        !snapshot.profileLinks.isNullOrEmpty() -> WorldPackageEntries.PROFILE_LINK_SCHEMA_VERSION
        snapshot.hasCharacterAspects -> WorldPackageEntries.CHARACTER_ASPECT_SCHEMA_VERSION
        !snapshot.eventReferences.isNullOrEmpty() -> WorldPackageEntries.EVENT_REFERENCE_SCHEMA_VERSION
        else -> WorldPackageEntries.TEMPORAL_SCHEMA_VERSION
    }

    data class Summary(
        val records: Int, val orderLinks: Int, val referenceOnlyBases: Int, val detachedFieldLinks: Int,
        val unresolvedEventReferences: Int = 0
    )

    fun summary(): Summary = Summary(
        snapshot.records.size, snapshot.order.size,
        snapshot.bases.size - snapshot.records.map { it.fact.basisCode }.distinct().size, detachedFieldLinks,
        snapshot.eventReferences.orEmpty().count { !it.attached } + snapshot.eventBases.orEmpty().count { !it.attached }
    )

    internal fun requireScope(contents: WorldPackageContents) {
        snapshot.requireValid()
        require(!snapshot.isEmpty)
        require(contents.manifest.schemaVersion == schemaVersion)
        require(images.orEmpty().let { it.size == it.distinct().size && snapshot.imagePaths.containsAll(it) })
        require(detachedFieldLinks in 0..snapshot.records.count {
            it.fieldReference == null && it.fact.aspect == TemporalAspect.FIELD
        })
        val universeCode = contents.universe.code
        require(universeCode.isNotBlank())
        val novelsByCode = contents.novels.groupBy { it.code }
        val novelIds = contents.novels.filter { it.universeId == contents.universe.id }.mapTo(hashSetOf()) { it.id }
        val charactersByCode = contents.characters.groupBy { it.code }
        val fieldsByKey = contents.fieldDefinitions.filter {
            it.entityType == FieldDefinition.ENTITY_CHARACTER && it.universeId == contents.universe.id
        }.groupBy { it.key }
        require(novelIds.size == contents.novels.size)
        require(contents.characters.map { it.id }.distinct().size == contents.characters.size)
        require(contents.fieldDefinitions.map { it.id }.distinct().size == contents.fieldDefinitions.size)
        require(contents.fieldDefinitions.all { it.universeId == contents.universe.id })
        require(contents.fieldDefinitions.map { it.entityType to it.key }.distinct().size == contents.fieldDefinitions.size)
        for (row in snapshot.records) {
            require(row.hasCharacterReference)
            val character = requireNotNull(charactersByCode[row.fact.characterCode]?.singleOrNull())
            require(character.novelId?.let(novelIds::contains) == true)
            row.fieldReference?.let {
                require(it.universeCode == universeCode && fieldsByKey[it.key]?.size == 1)
            }
        }
        val bindings = snapshot.novelCalendars.orEmpty()
        require(bindings.all { novelsByCode[it.novelCode]?.size == 1 })
        val eventsByCode = contents.events.groupBy { it.code }
        for (reference in snapshot.eventReferences.orEmpty()) {
            if (reference.attached) require(eventsByCode[reference.eventCode]?.size == 1)
        }
        val basesByCode = snapshot.bases.associateBy { it.code }
        for (owned in snapshot.eventBases.orEmpty().filter { it.attached }) {
            val event = requireNotNull(eventsByCode[owned.eventCode]?.singleOrNull())
            val basis = basesByCode.getValue(owned.basisCode)
            require(basis == basis.withDate(event.recordedDate()))
        }
        val neighbors = mutableMapOf<String, MutableSet<String>>()
        for (link in snapshot.order) {
            neighbors.getOrPut(link.earlierBasisCode) { hashSetOf() }.add(link.laterBasisCode)
            neighbors.getOrPut(link.laterBasisCode) { hashSetOf() }.add(link.earlierBasisCode)
        }
        val visited = snapshot.records.mapTo(linkedSetOf()) { it.fact.basisCode }
        val queue = ArrayDeque(visited)
        while (queue.isNotEmpty()) {
            for (neighbor in neighbors[queue.removeFirst()].orEmpty()) {
                if (visited.add(neighbor)) queue.addLast(neighbor)
            }
        }
        require(visited == snapshot.bases.mapTo(hashSetOf()) { it.code })
        val calendars = snapshot.bases.mapNotNullTo(hashSetOf()) { it.calendarCode }
        bindings.mapNotNullTo(calendars) { it.calendarCode }
        require(calendars == snapshot.calendars.mapTo(hashSetOf()) { it.code })
    }
}
