package com.novelcharacter.app.data.repository

import android.util.Log
import com.novelcharacter.app.data.database.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate

/**
 * Keeps following profile values in step with their records. The standard year, a character's novel, calendars,
 * restores and imports all have their own ways of being written, so this reads what they committed instead of asking
 * each of them to remember the profile. The first pass after a start also finishes one the process did not live to see.
 */
internal class TemporalProfileReflector(private val db: AppDatabase) {
    private val records = TemporalRecordRepository(db)
    private val library = FieldValueLibraryRepository(db)

    suspend fun run() = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "character_field_values", "temporal_attribute_records",
        "temporal_bases", "temporal_order_links", "temporal_novel_calendars", "temporal_profile_links"
    ).conflate().collect {
        try {
            for (characterId in records.reflectProfiles()) library.harvestForCharacter(characterId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.e("TemporalProfile", "Reflecting records on profiles", error)
        }
    }
}
