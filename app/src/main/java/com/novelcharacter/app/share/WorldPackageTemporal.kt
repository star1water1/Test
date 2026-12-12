package com.novelcharacter.app.share

import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.model.FieldDefinition

/** A world's records and the dates and ordering links used by those records. */
data class WorldPackageTemporal(
    val snapshot: TemporalBackupSnapshot,
    val detachedFieldLinks: Int
) {
    data class Summary(
        val records: Int, val orderLinks: Int, val referenceOnlyBases: Int, val detachedFieldLinks: Int,
        val unresolvedEventReferences: Int = 0
    )

    fun summary(): Summary = Summary(
        snapshot.records.size, snapshot.order.size,
        snapshot.bases.size - snapshot.records.map { it.fact.basisCode }.distinct().size, detachedFieldLinks,
        snapshot.eventReferences.orEmpty().count { !it.attached }
    )

    internal fun requireScope(contents: WorldPackageContents) {
        snapshot.requireValid()
        require(!snapshot.isEmpty)
        require((contents.manifest.schemaVersion >= WorldPackageEntries.EVENT_REFERENCE_SCHEMA_VERSION) ==
            !snapshot.eventReferences.isNullOrEmpty())
        require(detachedFieldLinks in 0..snapshot.records.count { it.fieldReference == null })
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
