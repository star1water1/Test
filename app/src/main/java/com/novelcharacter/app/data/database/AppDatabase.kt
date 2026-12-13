package com.novelcharacter.app.data.database

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject
import com.novelcharacter.app.util.PresetTemplates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.novelcharacter.app.data.dao.CharacterDao
import com.novelcharacter.app.data.dao.CharacterFieldValueDao
import com.novelcharacter.app.data.dao.CharacterQuoteDao
import com.novelcharacter.app.data.dao.CharacterStateChangeDao
import com.novelcharacter.app.data.dao.CharacterTagDao
import com.novelcharacter.app.data.dao.FieldDefinitionDao
import com.novelcharacter.app.data.dao.NovelDao
import com.novelcharacter.app.data.dao.TimelineDao
import com.novelcharacter.app.data.dao.UniverseDao
import com.novelcharacter.app.data.dao.CharacterRelationshipDao
import com.novelcharacter.app.data.dao.NameBankDao
import com.novelcharacter.app.data.dao.RecentActivityDao
import com.novelcharacter.app.data.dao.SearchPresetDao
import com.novelcharacter.app.data.dao.CharacterRelationshipChangeDao
import com.novelcharacter.app.data.dao.UserPresetTemplateDao
import com.novelcharacter.app.data.dao.FactionDao
import com.novelcharacter.app.data.dao.FactionMembershipDao
import com.novelcharacter.app.data.dao.FactionRelationshipDao
import com.novelcharacter.app.data.dao.TrashSnapshotDao
import com.novelcharacter.app.data.model.Faction
import com.novelcharacter.app.data.model.FactionMembership
import com.novelcharacter.app.data.model.FactionRelationship
import com.novelcharacter.app.data.model.TrashSnapshot
import com.novelcharacter.app.data.dao.EventFieldValueDao
import com.novelcharacter.app.data.dao.NovelFieldValueDao
import com.novelcharacter.app.data.model.EventFieldValue
import com.novelcharacter.app.data.model.NovelFieldValue
import com.novelcharacter.app.data.dao.GradeSystemDao
import com.novelcharacter.app.data.model.GradeSystem
import com.novelcharacter.app.data.dao.DefaultFieldTemplateDao
import com.novelcharacter.app.data.model.DefaultFieldTemplate
import com.novelcharacter.app.data.dao.DuelAxisDao
import com.novelcharacter.app.data.dao.DuelMatchDao
import com.novelcharacter.app.data.dao.DuelCounterVerdictDao
import com.novelcharacter.app.data.model.DuelAxis
import com.novelcharacter.app.data.model.DuelMatch
import com.novelcharacter.app.data.model.DuelCounterVerdict
import com.novelcharacter.app.data.dao.OperationLogDao
import com.novelcharacter.app.data.model.OperationLog
import com.novelcharacter.app.data.dao.CharacterListPresetDao
import com.novelcharacter.app.data.model.CharacterListPreset
import com.novelcharacter.app.data.dao.ImageMetaDao
import com.novelcharacter.app.data.dao.ImageTagDao
import com.novelcharacter.app.data.model.ImageMeta
import com.novelcharacter.app.data.model.ImageTag
import com.novelcharacter.app.data.dao.FieldValueEntryDao
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.data.model.generateEntityCode
import com.novelcharacter.app.data.model.RecentActivity
import com.novelcharacter.app.data.model.UserPresetTemplate
import com.novelcharacter.app.data.model.SearchPreset
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.NaturalBatchAppliedOperation
import com.novelcharacter.app.data.model.NaturalBatchRowChange
import com.novelcharacter.app.data.dao.NaturalBatchJournalDao
import com.novelcharacter.app.data.dao.CharacterColorOverrideDao
import com.novelcharacter.app.data.dao.NovelColorOverrideDao
import com.novelcharacter.app.data.dao.EventColorOverrideDao
import com.novelcharacter.app.data.dao.ColorNameMemoryDao
import com.novelcharacter.app.data.dao.TemporalRecordDao
import com.novelcharacter.app.data.dao.TimelineFactDao
import com.novelcharacter.app.data.model.ColorNameMemory
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.model.TemporalProfileLink
import com.novelcharacter.app.data.model.TemporalNovelCalendar
import com.novelcharacter.app.data.model.TemporalOperation
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalTrashReference
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.NovelColorOverride
import com.novelcharacter.app.data.model.EventColorOverride
import com.novelcharacter.app.data.model.CharacterQuote
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.CharacterTag
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.data.model.NameBankEntry
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.util.stringOr

@Database(
    entities = [
        Novel::class,
        Character::class,
        TimelineEvent::class,
        TimelineCharacterCrossRef::class,
        TimelineEventNovelCrossRef::class,
        Universe::class,
        FieldDefinition::class,
        CharacterFieldValue::class,
        CharacterStateChange::class,
        CharacterQuote::class,
        CharacterTag::class,
        NameBankEntry::class,
        CharacterRelationship::class,
        CharacterRelationshipChange::class,
        RecentActivity::class,
        SearchPreset::class,
        UserPresetTemplate::class,
        Faction::class,
        FactionMembership::class,
        FactionRelationship::class,
        TrashSnapshot::class,
        EventFieldValue::class,
        OperationLog::class,
        CharacterListPreset::class,
        ImageMeta::class,
        ImageTag::class,
        FieldValueEntry::class,
        NovelFieldValue::class,
        GradeSystem::class,
        DuelAxis::class,
        DuelMatch::class,
        DuelCounterVerdict::class,
        DefaultFieldTemplate::class,
        NaturalBatchAppliedOperation::class,
        NaturalBatchRowChange::class,
        CharacterColorOverride::class,
        NovelColorOverride::class,
        EventColorOverride::class,
        ColorNameMemory::class,
        TemporalCalendar::class,
        TemporalBasis::class,
        TemporalOrderLink::class,
        TemporalAttributeRecord::class,
        TemporalTrashReference::class,
        TemporalNovelCalendar::class,
        TemporalEventReference::class,
        TemporalEventBasis::class,
        TemporalProfileLink::class,
        TemporalOperation::class
    ],
    version = 73,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun novelDao(): NovelDao
    abstract fun characterDao(): CharacterDao
    abstract fun timelineDao(): TimelineDao
    abstract fun universeDao(): UniverseDao
    abstract fun fieldDefinitionDao(): FieldDefinitionDao
    abstract fun characterFieldValueDao(): CharacterFieldValueDao
    abstract fun characterStateChangeDao(): CharacterStateChangeDao
    abstract fun characterQuoteDao(): CharacterQuoteDao
    abstract fun characterTagDao(): CharacterTagDao
    abstract fun nameBankDao(): NameBankDao
    abstract fun characterRelationshipDao(): CharacterRelationshipDao
    abstract fun recentActivityDao(): RecentActivityDao
    abstract fun searchPresetDao(): SearchPresetDao
    abstract fun characterRelationshipChangeDao(): CharacterRelationshipChangeDao
    abstract fun userPresetTemplateDao(): UserPresetTemplateDao
    abstract fun factionDao(): FactionDao
    abstract fun factionMembershipDao(): FactionMembershipDao
    abstract fun factionRelationshipDao(): FactionRelationshipDao
    abstract fun trashSnapshotDao(): TrashSnapshotDao
    abstract fun eventFieldValueDao(): EventFieldValueDao
    abstract fun novelFieldValueDao(): NovelFieldValueDao
    abstract fun operationLogDao(): OperationLogDao
    abstract fun characterListPresetDao(): CharacterListPresetDao
    abstract fun imageMetaDao(): ImageMetaDao
    abstract fun imageTagDao(): ImageTagDao
    abstract fun fieldValueEntryDao(): FieldValueEntryDao
    abstract fun gradeSystemDao(): GradeSystemDao
    abstract fun defaultFieldTemplateDao(): DefaultFieldTemplateDao
    abstract fun duelAxisDao(): DuelAxisDao
    abstract fun duelMatchDao(): DuelMatchDao
    abstract fun duelCounterVerdictDao(): DuelCounterVerdictDao
    abstract fun naturalBatchJournalDao(): NaturalBatchJournalDao
    abstract fun characterColorOverrideDao(): CharacterColorOverrideDao
    abstract fun novelColorOverrideDao(): NovelColorOverrideDao
    abstract fun eventColorOverrideDao(): EventColorOverrideDao
    abstract fun colorNameMemoryDao(): ColorNameMemoryDao
    abstract fun temporalRecordDao(): TemporalRecordDao
    abstract fun timelineFactDao(): TimelineFactDao

    companion object {
        private const val TAG = "AppDatabase"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        // ──────────────────────────────────────────────────────────────────
        // 마이그레이션 — 여기서만 필드 타입을 **생문자열로 적는다** (B-55, 2026.08.13)
        //
        // 앱의 나머지 자리는 전부 `FieldDefinition.fieldType`(= `FieldType` enum)으로 분기하고,
        // 생문자열이 되돌아오면 `tools/check_field_type_branch.sh`가 막는다. **이 블록만 예외이고,
        // 그 예외에는 이유가 있다.**
        //
        // 마이그레이션은 **이미 일어난 일을 재생하는 코드**다. `MIGRATION_23_24`는 2026년의 그
        // 시점에 `"BODY_SIZE"`라는 글자를 심었고, 그 글자를 그때 심은 기기의 DB에 지금도 그대로
        // 들어 있다. 여기를 `FieldType.BODY_SIZE.name`으로 바꾸면 **enum 상수 이름을 고치는 순간
        // 과거가 함께 바뀐다** — 옛 버전에서 올라오는 기기가 그때와 다른 글자를 받고, 그 행은
        // 어떤 화면에서도 자기 타입으로 안 읽힌다(모르는 타입 = `fieldType`이 null).
        //
        // 즉 enum을 참조하는 것이 여기서는 **안전이 아니라 위험**이다. enum은 "지금 앱이 아는
        // 타입"이고 마이그레이션이 필요로 하는 것은 "그때 적힌 글자"이며, 둘은 같아 보일 뿐
        // 같은 것이 아니다. 새 마이그레이션도 같은 규칙을 따른다 — 글자를 그대로 적을 것.
        // ──────────────────────────────────────────────────────────────────

        /**
         * Migration from version 1 to 2:
         * Added universes, field_definitions, character_field_values,
         * character_state_changes tables and timeline_character_cross_ref.
         * Added universeId column to novels and timeline_events.
         */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 1 to 2")

                // Create universes table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `universes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `createdAt` INTEGER NOT NULL DEFAULT 0
                    )
                """)

                // Add universeId column to novels
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `universeId` INTEGER DEFAULT NULL REFERENCES `universes`(`id`) ON DELETE SET NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_universeId` ON `novels` (`universeId`)")

                // Add universeId column to timeline_events
                db.execSQL("ALTER TABLE `timeline_events` ADD COLUMN `universeId` INTEGER DEFAULT NULL REFERENCES `universes`(`id`) ON DELETE SET NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_events_universeId` ON `timeline_events` (`universeId`)")

                // Create field_definitions table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `field_definitions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `universeId` INTEGER NOT NULL,
                        `key` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `config` TEXT NOT NULL DEFAULT '{}',
                        `groupName` TEXT NOT NULL DEFAULT '기본 정보',
                        `displayOrder` INTEGER NOT NULL DEFAULT 0,
                        `isRequired` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_field_definitions_universeId` ON `field_definitions` (`universeId`)")

                // Create character_field_values table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `character_field_values` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `characterId` INTEGER NOT NULL,
                        `fieldDefinitionId` INTEGER NOT NULL,
                        `value` TEXT NOT NULL DEFAULT '',
                        FOREIGN KEY(`characterId`) REFERENCES `characters`(`id`) ON DELETE CASCADE,
                        FOREIGN KEY(`fieldDefinitionId`) REFERENCES `field_definitions`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_field_values_characterId_fieldDefinitionId` ON `character_field_values` (`characterId`, `fieldDefinitionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_field_values_characterId` ON `character_field_values` (`characterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_field_values_fieldDefinitionId` ON `character_field_values` (`fieldDefinitionId`)")

                // Create character_state_changes table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `character_state_changes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `characterId` INTEGER NOT NULL,
                        `year` INTEGER NOT NULL,
                        `month` INTEGER,
                        `day` INTEGER,
                        `fieldKey` TEXT NOT NULL,
                        `newValue` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`characterId`) REFERENCES `characters`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_state_changes_characterId` ON `character_state_changes` (`characterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_state_changes_year` ON `character_state_changes` (`year`)")

                // Create timeline_character_cross_ref table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `timeline_character_cross_ref` (
                        `eventId` INTEGER NOT NULL,
                        `characterId` INTEGER NOT NULL,
                        PRIMARY KEY(`eventId`, `characterId`),
                        FOREIGN KEY(`eventId`) REFERENCES `timeline_events`(`id`) ON DELETE CASCADE,
                        FOREIGN KEY(`characterId`) REFERENCES `characters`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_character_cross_ref_characterId` ON `timeline_character_cross_ref` (`characterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_character_cross_ref_eventId` ON `timeline_character_cross_ref` (`eventId`)")

                Log.i(TAG, "Migration from version 1 to 2 completed successfully")
            }
        }

        /**
         * Migration from version 2 to 3:
         * - Added memo column to characters table
         * - Added character_tags table
         * - Added name_bank table
         * - Added character_relationships table
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 2 to 3")

                // Feature 5: Add memo column to characters
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `memo` TEXT NOT NULL DEFAULT ''")

                // Feature 4: Create character_tags table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `character_tags` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `characterId` INTEGER NOT NULL,
                        `tag` TEXT NOT NULL,
                        FOREIGN KEY(`characterId`) REFERENCES `characters`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_tags_characterId` ON `character_tags` (`characterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_tags_tag` ON `character_tags` (`tag`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_tags_characterId_tag` ON `character_tags` (`characterId`, `tag`)")

                // Feature 8: Create name_bank table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `name_bank` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `gender` TEXT NOT NULL DEFAULT '',
                        `origin` TEXT NOT NULL DEFAULT '',
                        `notes` TEXT NOT NULL DEFAULT '',
                        `isUsed` INTEGER NOT NULL DEFAULT 0,
                        `usedByCharacterId` INTEGER DEFAULT NULL,
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`usedByCharacterId`) REFERENCES `characters`(`id`) ON DELETE SET NULL
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_name_bank_isUsed` ON `name_bank` (`isUsed`)")

                // Feature 1: Create character_relationships table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `character_relationships` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `characterId1` INTEGER NOT NULL,
                        `characterId2` INTEGER NOT NULL,
                        `relationshipType` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`characterId1`) REFERENCES `characters`(`id`) ON DELETE CASCADE,
                        FOREIGN KEY(`characterId2`) REFERENCES `characters`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_characterId1` ON `character_relationships` (`characterId1`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_characterId2` ON `character_relationships` (`characterId2`)")

                Log.i(TAG, "Migration from version 2 to 3 completed successfully")
            }
        }

        /**
         * Migration from version 3 to 4:
         * - Added missing indexes on createdAt columns for universes, novels,
         *   character_relationships, and name_bank tables.
         * - Added missing indexes on universes.name and name_bank.usedByCharacterId.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 3 to 4")

                // Add indexes on universes table
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_name` ON `universes` (`name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_createdAt` ON `universes` (`createdAt`)")

                // Add createdAt index on novels table
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_createdAt` ON `novels` (`createdAt`)")

                // Add createdAt index on character_relationships table
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_createdAt` ON `character_relationships` (`createdAt`)")

                // Add missing indexes on name_bank table
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_name_bank_usedByCharacterId` ON `name_bank` (`usedByCharacterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_name_bank_createdAt` ON `name_bank` (`createdAt`)")

                Log.i(TAG, "Migration from version 3 to 4 completed successfully")
            }
        }

        /**
         * Migration from version 4 to 5:
         * - Added code column to universes, novels, and characters tables
         *   for stable identity-based Excel round-tripping.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 4 to 5")

                // Add code columns
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `code` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `code` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `code` TEXT NOT NULL DEFAULT ''")

                // Backfill existing rows with unique codes using SQLite's randomblob
                // Use randomblob(8) for 16 hex chars to avoid birthday-paradox collisions
                // with large datasets (randomblob(4) has ~1% collision chance at ~9300 rows)
                db.execSQL("UPDATE `universes` SET `code` = lower(hex(randomblob(8))) WHERE `code` = ''")
                db.execSQL("UPDATE `novels` SET `code` = lower(hex(randomblob(8))) WHERE `code` = ''")
                db.execSQL("UPDATE `characters` SET `code` = lower(hex(randomblob(8))) WHERE `code` = ''")

                // Create unique indexes
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_universes_code` ON `universes` (`code`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_novels_code` ON `novels` (`code`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_characters_code` ON `characters` (`code`)")

                Log.i(TAG, "Migration from version 4 to 5 completed successfully")
            }
        }

        /**
         * Migration from version 5 to 6:
         * - Added displayOrder column to universes, novels, and characters
         *   for user-defined card ordering.
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 5 to 6")

                // Add displayOrder columns
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `displayOrder` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `displayOrder` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `displayOrder` INTEGER NOT NULL DEFAULT 0")

                // Backfill: set displayOrder based on existing sort order
                // Universe/Novel: createdAt DESC -> assign ascending order
                db.execSQL("""
                    UPDATE `universes` SET `displayOrder` = (
                        SELECT COUNT(*) FROM `universes` u2 WHERE u2.`createdAt` > `universes`.`createdAt`
                            OR (u2.`createdAt` = `universes`.`createdAt` AND u2.`id` < `universes`.`id`)
                    )
                """)
                db.execSQL("""
                    UPDATE `novels` SET `displayOrder` = (
                        SELECT COUNT(*) FROM `novels` n2 WHERE n2.`createdAt` > `novels`.`createdAt`
                            OR (n2.`createdAt` = `novels`.`createdAt` AND n2.`id` < `novels`.`id`)
                    )
                """)
                // Character: name ASC
                db.execSQL("""
                    UPDATE `characters` SET `displayOrder` = (
                        SELECT COUNT(*) FROM `characters` c2 WHERE c2.`name` < `characters`.`name`
                            OR (c2.`name` = `characters`.`name` AND c2.`id` < `characters`.`id`)
                    )
                """)

                Log.i(TAG, "Migration from version 5 to 6 completed successfully")
            }
        }

        /**
         * Migration from version 6 to 7:
         * - Added anotherName column to characters for aliases/alternate names.
         */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 6 to 7")

                db.execSQL("ALTER TABLE `characters` ADD COLUMN `anotherName` TEXT NOT NULL DEFAULT ''")

                Log.i(TAG, "Migration from version 6 to 7 completed successfully")
            }
        }

        /**
         * Migration from version 7 to 8:
         * - Added borderColor, borderWidthDp to universes for card border customization
         * - Added borderColor, borderWidthDp, inheritUniverseBorder to novels
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 7 to 8")

                // Universe border customization
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `borderColor` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `borderWidthDp` REAL NOT NULL DEFAULT 1.5")

                // Novel border customization with inheritance
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `borderColor` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `borderWidthDp` REAL NOT NULL DEFAULT 1.5")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `inheritUniverseBorder` INTEGER NOT NULL DEFAULT 1")

                Log.i(TAG, "Migration from version 7 to 8 completed successfully")
            }
        }

        /**
         * Migration from version 8 to 9:
         * - Added unique index on field_definitions(universeId, key)
         * - Added unique index on character_relationships(characterId1, characterId2, relationshipType)
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 8 to 9")

                // Unique constraint: one field key per universe
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_field_definitions_universeId_key` ON `field_definitions` (`universeId`, `key`)")

                // Unique constraint: no duplicate relationships between same pair with same type
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_relationships_characterId1_characterId2_relationshipType` ON `character_relationships` (`characterId1`, `characterId2`, `relationshipType`)")

                Log.i(TAG, "Migration from version 8 to 9 completed successfully")
            }
        }

        /**
         * Migration from version 9 to 10:
         * - Added isPinned column to characters and novels
         * - Created recent_activities table for recent work tracking
         */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 9 to 10")

                // Add isPinned to characters and novels
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `isPinned` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `isPinned` INTEGER NOT NULL DEFAULT 0")

                // Create recent_activities table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `recent_activities` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `entityId` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `accessedAt` INTEGER NOT NULL DEFAULT 0
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recent_activities_entityType_entityId` ON `recent_activities` (`entityType`, `entityId`)")

                Log.i(TAG, "Migration from version 9 to 10 completed successfully")
            }
        }

        /**
         * Migration from version 10 to 11:
         * - Created search_presets table for search preset storage
         */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 10 to 11")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `search_presets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `query` TEXT NOT NULL DEFAULT '',
                        `filtersJson` TEXT NOT NULL DEFAULT '{}',
                        `sortMode` TEXT NOT NULL DEFAULT 'relevance',
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        `updatedAt` INTEGER NOT NULL DEFAULT 0,
                        `isDefault` INTEGER NOT NULL DEFAULT 0
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_search_presets_name` ON `search_presets` (`name`)")

                Log.i(TAG, "Migration from version 10 to 11 completed successfully")
            }
        }

        /**
         * Migration from version 11 to 12:
         * - Created character_relationship_changes table for temporal relationship tracking
         * - Added displayOrder and isTemporary columns to timeline_events
         */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 11 to 12")

                // Create character_relationship_changes table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `character_relationship_changes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `relationshipId` INTEGER NOT NULL,
                        `year` INTEGER NOT NULL,
                        `month` INTEGER,
                        `day` INTEGER,
                        `relationshipType` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `intensity` INTEGER NOT NULL DEFAULT 5,
                        `isBidirectional` INTEGER NOT NULL DEFAULT 1,
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`relationshipId`) REFERENCES `character_relationships`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationship_changes_relationshipId` ON `character_relationship_changes` (`relationshipId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationship_changes_year` ON `character_relationship_changes` (`year`)")

                // Add displayOrder and isTemporary to timeline_events
                db.execSQL("ALTER TABLE `timeline_events` ADD COLUMN `displayOrder` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `timeline_events` ADD COLUMN `isTemporary` INTEGER NOT NULL DEFAULT 0")

                // Backfill displayOrder based on year ordering
                db.execSQL("""
                    UPDATE `timeline_events` SET `displayOrder` = (
                        SELECT COUNT(*) FROM `timeline_events` t2
                        WHERE t2.`year` < `timeline_events`.`year`
                            OR (t2.`year` = `timeline_events`.`year` AND t2.`id` < `timeline_events`.`id`)
                    )
                """)

                Log.i(TAG, "Migration from version 11 to 12 completed successfully")
            }
        }

        /**
         * Migration from version 12 to 13:
         * - Added updatedAt column to characters table
         * Note: Column may already exist if the app was fresh-installed at version 12
         * (Room auto-creates all columns from entity definition on fresh install).
         */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 12 to 13")

                // Check if column already exists before adding (idempotent migration)
                val cursor = db.query("PRAGMA table_info(characters)")
                val columns = mutableSetOf<String>()
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0) {
                        columns.add(cursor.getString(nameIndex))
                    }
                }
                cursor.close()

                if ("updatedAt" !in columns) {
                    db.execSQL("ALTER TABLE `characters` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
                    // Backfill: set updatedAt = createdAt for existing rows
                    db.execSQL("UPDATE `characters` SET `updatedAt` = `createdAt` WHERE `updatedAt` = 0")
                }

                Log.i(TAG, "Migration from version 12 to 13 completed successfully")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 13 to 14")

                // 1. 사용자 정의 프리셋 템플릿 테이블
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `user_preset_templates` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `fieldsJson` TEXT NOT NULL DEFAULT '[]',
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        `updatedAt` INTEGER NOT NULL DEFAULT 0
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_preset_templates_name` ON `user_preset_templates` (`name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_preset_templates_createdAt` ON `user_preset_templates` (`createdAt`)")

                // 2. 세계관에 이미지 필드 추가
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `imagePath` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `imageMode` TEXT NOT NULL DEFAULT 'none'")

                // 3. 작품에 이미지 필드 추가
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `imagePath` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `imageMode` TEXT NOT NULL DEFAULT 'none'")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `imageCharacterId` INTEGER DEFAULT NULL")

                Log.i(TAG, "Migration from version 13 to 14 completed successfully")
            }
        }

        /**
         * Migration from version 14 to 15:
         * - Added firstName, lastName columns to characters for name splitting
         */
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 14 to 15")

                db.execSQL("ALTER TABLE `characters` ADD COLUMN `firstName` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `lastName` TEXT NOT NULL DEFAULT ''")

                Log.i(TAG, "Migration from version 14 to 15 completed successfully")
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 15 to 16")

                // Add index on fieldKey for CharacterStateChange queries
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_state_changes_fieldKey` ON `character_state_changes` (`fieldKey`)")

                Log.i(TAG, "Migration from version 15 to 16 completed successfully")
            }
        }

        /**
         * Migration from version 16 to 17:
         * 천칭의 마법사 프리셋 6대 능력치 체계 반영
         * - 기존 3개 GRADE 필드 (aura_affinity, body_control, mana_affinity) 이름/등급스케일/그룹 업데이트
         * - total_combat → total_potential 키/이름/수식 변경
         * - 신규 필드 3개 (special, intelligence, mana_control) + spec_potential 추가
         * - 그룹명 "마법 능력치" → "잠재 능력치"
         * - 세계관 설명 "오라" → "오러" 표기 수정
         */
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 16 to 17")

                // 1. 천칭의 마법사 세계관 ID 조회
                val cursor = db.query("SELECT id FROM universes WHERE name = '천칭의 마법사'")
                val universeIds = mutableListOf<Long>()
                while (cursor.moveToNext()) {
                    universeIds.add(cursor.getLong(0))
                }
                cursor.close()

                if (universeIds.isEmpty()) {
                    Log.i(TAG, "No 천칭의 마법사 universes found, skipping field migration")
                    return
                }

                for (universeId in universeIds) {
                    Log.i(TAG, "Updating 천칭의 마법사 universe id=$universeId")
                    val uid = arrayOf<Any>(universeId)

                    // 2. 세계관 설명 업데이트: "오라" → "오러"
                    db.execSQL(
                        "UPDATE universes SET description = ? WHERE id = ?",
                        arrayOf("오러·마나·신체 기반 마법 체계와 등급 시스템이 있는 세계관", universeId)
                    )

                    // 3. 기존 필드 업데이트: 이름, 등급 스케일, 그룹명 변경
                    db.execSQL(
                        "UPDATE field_definitions SET name = ?, config = ?, groupName = ? WHERE universeId = ? AND `key` = ?",
                        arrayOf("오러친화", """{"grades":{"C":0.5,"B":1,"A":2,"S":3},"allowNegative":false}""", "잠재 능력치", universeId, "aura_affinity")
                    )
                    db.execSQL(
                        "UPDATE field_definitions SET name = ?, config = ?, groupName = ? WHERE universeId = ? AND `key` = ?",
                        arrayOf("신체제어", """{"grades":{"C":0.5,"B":1,"A":2,"S":3},"allowNegative":false}""", "잠재 능력치", universeId, "body_control")
                    )
                    db.execSQL(
                        "UPDATE field_definitions SET name = ?, config = ?, groupName = ? WHERE universeId = ? AND `key` = ?",
                        arrayOf("마나친화", """{"grades":{"C":0.5,"B":1,"A":2,"S":3},"allowNegative":false}""", "잠재 능력치", universeId, "mana_affinity")
                    )

                    // 4. total_combat → total_potential: 키/이름/수식 변경
                    db.execSQL(
                        "UPDATE field_definitions SET `key` = ?, name = ?, config = ?, groupName = ? WHERE universeId = ? AND `key` = ?",
                        arrayOf("total_potential", "종합잠재력", """{"formula":"field('special')+field('intelligence')+field('mana_affinity')+field('mana_control')+field('aura_affinity')+field('body_control')"}""", "잠재 능력치", universeId, "total_combat")
                    )

                    // character_state_changes의 fieldKey도 업데이트
                    db.execSQL(
                        """UPDATE character_state_changes SET fieldKey = 'total_potential'
                        WHERE fieldKey = 'total_combat' AND characterId IN (
                            SELECT c.id FROM characters c JOIN novels n ON c.novelId = n.id WHERE n.universeId = ?
                        )""",
                        uid
                    )

                    // 5. 신규 GRADE 필드 추가 (displayOrder는 뒤에서 일괄 재정렬)
                    db.execSQL(
                        "INSERT OR IGNORE INTO field_definitions (universeId, `key`, name, type, config, groupName, displayOrder, isRequired) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf(universeId, "special", "특수", "GRADE", """{"grades":{"C":1,"B":2,"A":3,"S":4},"allowNegative":true}""", "잠재 능력치", 10, 0)
                    )
                    db.execSQL(
                        "INSERT OR IGNORE INTO field_definitions (universeId, `key`, name, type, config, groupName, displayOrder, isRequired) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf(universeId, "intelligence", "지력", "GRADE", """{"grades":{"C":1,"B":2,"A":3,"S":4},"allowNegative":false}""", "잠재 능력치", 11, 0)
                    )
                    db.execSQL(
                        "INSERT OR IGNORE INTO field_definitions (universeId, `key`, name, type, config, groupName, displayOrder, isRequired) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf(universeId, "mana_control", "마나제어", "GRADE", """{"grades":{"C":1,"B":2,"A":3,"S":4},"allowNegative":false}""", "잠재 능력치", 13, 0)
                    )
                    db.execSQL(
                        "INSERT OR IGNORE INTO field_definitions (universeId, `key`, name, type, config, groupName, displayOrder, isRequired) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf(universeId, "spec_potential", "특화잠재력", "CALCULATED", """{"formula":"max(field('mana_affinity')+field('mana_control'),field('aura_affinity')+field('body_control'))"}""", "잠재 능력치", 17, 0)
                    )

                    // 6. displayOrder 재정렬 (프리셋 순서에 맞춤)
                    val orderMap = mapOf(
                        "birth_year" to 0, "age" to 1, "gender" to 2, "race" to 3,
                        "height" to 4, "body_size" to 5, "alive" to 6,
                        "job_title" to 7, "affiliation" to 8, "residence" to 9,
                        "special" to 10, "intelligence" to 11, "mana_affinity" to 12,
                        "mana_control" to 13, "aura_affinity" to 14, "body_control" to 15,
                        "total_potential" to 16, "spec_potential" to 17,
                        "magic_type" to 18, "special_magic" to 19, "authority" to 20,
                        "personality" to 21, "likes" to 22, "dislikes" to 23,
                        "appearance" to 24, "special_notes" to 25
                    )
                    for ((key, order) in orderMap) {
                        db.execSQL(
                            "UPDATE field_definitions SET displayOrder = ? WHERE universeId = ? AND `key` = ?",
                            arrayOf(order, universeId, key)
                        )
                    }
                }

                Log.i(TAG, "Migration from version 16 to 17 completed successfully")
            }
        }

        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 17 to 18")
                // 세계관별 커스텀 관계 유형 컬럼 추가
                db.execSQL("ALTER TABLE universes ADD COLUMN customRelationshipTypes TEXT NOT NULL DEFAULT ''")
                Log.i(TAG, "Migration from version 17 to 18 completed successfully")
            }
        }

        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 18 to 19")
                // 세계관 select_character 이미지 모드를 위한 캐릭터 ID 컬럼 추가
                db.execSQL("ALTER TABLE universes ADD COLUMN imageCharacterId INTEGER DEFAULT NULL")
                Log.i(TAG, "Migration from version 18 to 19 completed successfully")
            }
        }

        /**
         * 빌트인 프리셋을 DB에 시드하는 콜백 — **한 번만 심는다.**
         *
         * ## 멱등의 기준이 '지금 행이 있는가'였다
         *
         * 종전에는 `existing.any { it.isBuiltIn }` 하나만 보고 0이면 다시 심었다. 그 기준은
         * **사용자가 지운 것**과 **아직 안 심음**을 구별하지 못한다. 그래서 빌트인 프리셋을
         * 지우고 앱을 다시 켜면 **되살아났고**, 하나만 지우면 유지되는데 둘 다 지우면 둘 다
         * 돌아와 사용자가 규칙을 짐작할 수도 없었다(원칙 01 · 개발 의도 3번 — 쓸모는
         * 사용자가 가린다).
         *
         * 같은 앱의 대조군이 그 짝을 보여 준다 — 검색 기본 프리셋도 같은 모양으로 심지만
         * **편집·삭제를 화면에서 막아 둔다**(*"자동 재생성"*과 *"삭제 금지"*가 짝이다).
         * 세계관 빌트인만 삭제를 열어 두고 자동 재생성까지 했고, 되살리는 길이 사용자 조작으로
         * 따로 서 있다(프리셋 시트의 [기본 프리셋 복원] — *"복원할 기본 프리셋이 없습니다"*
         * 문구까지 갖췄다). 자동으로 돌아온다면 그 버튼은 재시작 전까지만 의미 있는 반쪽이다.
         *
         * 그래서 기준을 **'심은 적이 있는가'**로 옮긴다. 이 저장소가 이미 쓰는 관용구다
         * (`app_migrations` prefs — 자동 링크 백필·값 라이브러리 시드가 같은 꼴).
         * 심기에 성공했을 때만 표식을 세워 중단 시 다음 실행에 다시 시도한다.
         */
        /** 시드 표식이 사는 곳 — 이 저장소가 이미 쓰는 자리다(자동 링크 백필·값 라이브러리). */
        private const val SEED_PREFS = "app_migrations"

        /**
         * 빌트인 프리셋을 **심은 적이 있는가**. 앱 초기화가 이 표식을 지워야 다시 심긴다 —
         * 그 자리는 `SettingsFragment`의 초기화가 든다(데이터를 통째로 비우는 조작이라
         * *처음 설치 상태*로 돌아가는 것이 맞다).
         */
        const val KEY_BUILT_IN_PRESETS_SEEDED = "built_in_presets_seeded"

        private class SeedCallback(private val context: Context) : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                CoroutineScope(Dispatchers.IO).launch {
                    // 루트 코루틴이라 예외가 새면 프로세스가 죽는다 — 시드 실패는 치명이 아니므로 로그로 격리
                    try {
                        // INSTANCE는 build() 완료 후 설정되므로 여기서 getDatabase()로 안전하게 참조
                        val database = getDatabase(context)
                        seedBuiltInPresets(database)
                    } catch (e: Exception) {
                        Log.w(TAG, "Built-in preset seeding failed (non-fatal)", e)
                    }
                }
            }

            private suspend fun seedBuiltInPresets(db: AppDatabase) {
                val prefs = context.getSharedPreferences(SEED_PREFS, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_BUILT_IN_PRESETS_SEEDED, false)) return

                val dao = db.userPresetTemplateDao()
                // 표식이 없는데 이미 있다면 이 판 이전에 심긴 것이다 — 다시 심지 않고
                // 표식만 세운다(그래야 그다음 삭제가 존중된다).
                if (dao.getAllTemplatesList().any { it.isBuiltIn }) {
                    prefs.edit().putBoolean(KEY_BUILT_IN_PRESETS_SEEDED, true).apply()
                    return
                }

                // 빌트인 프리셋을 DB에 삽입
                val builtInTemplates = PresetTemplates.getBuiltInTemplates()
                builtInTemplates.forEach { template ->
                    val fieldsJson = PresetTemplates.fieldsToJson(template.fields)
                    dao.insert(UserPresetTemplate(
                        name = template.universe.name,
                        description = template.universe.description,
                        fieldsJson = fieldsJson,
                        isBuiltIn = true
                    ))
                }
                // **성공한 뒤에 세운다** — 중간에 죽으면 다음 실행이 다시 시도한다.
                prefs.edit().putBoolean(KEY_BUILT_IN_PRESETS_SEEDED, true).apply()
                Log.i(TAG, "Seeded ${builtInTemplates.size} built-in presets to DB")
            }
        }

        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 19 to 20")
                // 사용자 프리셋에 isBuiltIn 필드 추가 (빌트인 프리셋 DB 이관)
                db.execSQL("ALTER TABLE user_preset_templates ADD COLUMN isBuiltIn INTEGER NOT NULL DEFAULT 0")
                Log.i(TAG, "Migration from version 19 to 20 completed successfully")
            }
        }

        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 20 to 21")
                // novels.imageCharacterId에 FK 제약 추가 (Character.id 참조, SET_NULL on delete)
                // SQLite는 ALTER TABLE로 FK를 추가할 수 없으므로 테이블 재생성 필요

                // 1. 댕글링 참조 정리 (존재하지 않는 캐릭터 참조 null 처리)
                db.execSQL(
                    "UPDATE novels SET imageCharacterId = NULL " +
                    "WHERE imageCharacterId IS NOT NULL " +
                    "AND imageCharacterId NOT IN (SELECT id FROM characters)"
                )

                // 2. 새 테이블 생성 (FK 포함)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `novels_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `universeId` INTEGER DEFAULT NULL,
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        `code` TEXT NOT NULL DEFAULT '',
                        `displayOrder` INTEGER NOT NULL DEFAULT 0,
                        `borderColor` TEXT NOT NULL DEFAULT '',
                        `borderWidthDp` REAL NOT NULL DEFAULT 1.5,
                        `inheritUniverseBorder` INTEGER NOT NULL DEFAULT 1,
                        `isPinned` INTEGER NOT NULL DEFAULT 0,
                        `imagePath` TEXT NOT NULL DEFAULT '',
                        `imageMode` TEXT NOT NULL DEFAULT 'none',
                        `imageCharacterId` INTEGER DEFAULT NULL,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
                        FOREIGN KEY(`imageCharacterId`) REFERENCES `characters`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                """)

                // 3. 데이터 복사
                db.execSQL("""
                    INSERT INTO `novels_new` (
                        `id`, `title`, `description`, `universeId`, `createdAt`, `code`,
                        `displayOrder`, `borderColor`, `borderWidthDp`, `inheritUniverseBorder`,
                        `isPinned`, `imagePath`, `imageMode`, `imageCharacterId`
                    ) SELECT
                        `id`, `title`, `description`, `universeId`, `createdAt`, `code`,
                        `displayOrder`, `borderColor`, `borderWidthDp`, `inheritUniverseBorder`,
                        `isPinned`, `imagePath`, `imageMode`, `imageCharacterId`
                    FROM `novels`
                """)

                // 4. 기존 테이블 삭제 및 이름 변경
                db.execSQL("DROP TABLE `novels`")
                db.execSQL("ALTER TABLE `novels_new` RENAME TO `novels`")

                // 5. 인덱스 재생성
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_universeId` ON `novels` (`universeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_createdAt` ON `novels` (`createdAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_novels_code` ON `novels` (`code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_imageCharacterId` ON `novels` (`imageCharacterId`)")

                Log.i(TAG, "Migration from version 20 to 21 completed successfully")
            }
        }

        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 21 to 22")
                db.execSQL("ALTER TABLE `character_relationships` ADD COLUMN `intensity` INTEGER NOT NULL DEFAULT 5")
                db.execSQL("ALTER TABLE `character_relationships` ADD COLUMN `isBidirectional` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `customRelationshipColors` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `character_relationship_changes` ADD COLUMN `eventId` INTEGER DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationship_changes_eventId` ON `character_relationship_changes` (`eventId`)")
                db.execSQL("ALTER TABLE `character_relationships` ADD COLUMN `displayOrder` INTEGER NOT NULL DEFAULT 0")
                Log.i(TAG, "Migration from version 21 to 22 completed successfully")
            }
        }

        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 22 to 23")
                db.execSQL("ALTER TABLE `universes` ADD COLUMN `imageNovelId` INTEGER DEFAULT NULL")
                Log.i(TAG, "Migration from version 22 to 23 completed successfully")
            }
        }

        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 23 to 24")

                // 1. Novel에 standardYear 컬럼 추가
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `standardYear` INTEGER DEFAULT NULL")

                // 2. 기존 프리셋 세계관에 birth_date 필드 추가
                addBirthDateField(db, "별님대모험")
                addBirthDateField(db, "천칭의 마법사")

                // 3. 기존 age/height/body_type 필드에 semanticRole 추가
                // SQLite JSON1 확장이 미지원 기기가 있으므로 Kotlin에서 파싱 후 업데이트
                addSemanticRoleToFields(db, "age", "NUMBER", "age")
                addSemanticRoleToFields(db, "height", "TEXT", "height")
                addSemanticRoleToFields(db, "height", "NUMBER", "height")
                addSemanticRoleToFields(db, "body_size", "BODY_SIZE", "body_size")
                addSemanticRoleToFields(db, "body_type", "BODY_SIZE", "body_size")

                Log.i(TAG, "Migration from version 23 to 24 completed successfully")
            }
        }

        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 24 to 25")

                // DATA-1: FK 제약 추가 — character_relationship_changes.eventId → timeline_events.id SET_NULL
                // SQLite는 ALTER TABLE로 FK를 추가할 수 없으므로 테이블 재생성
                db.execSQL("""CREATE TABLE IF NOT EXISTS `character_relationship_changes_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `relationshipId` INTEGER NOT NULL,
                    `year` INTEGER NOT NULL,
                    `month` INTEGER,
                    `day` INTEGER,
                    `relationshipType` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `intensity` INTEGER NOT NULL DEFAULT 5,
                    `isBidirectional` INTEGER NOT NULL DEFAULT 1,
                    `eventId` INTEGER,
                    `createdAt` INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY(`relationshipId`) REFERENCES `character_relationships`(`id`) ON DELETE CASCADE,
                    FOREIGN KEY(`eventId`) REFERENCES `timeline_events`(`id`) ON DELETE SET NULL
                )""")
                db.execSQL("""INSERT INTO `character_relationship_changes_new`
                    (id, relationshipId, year, month, day, relationshipType, description, intensity, isBidirectional, eventId, createdAt)
                    SELECT id, relationshipId, year, month, day, relationshipType, description, intensity, isBidirectional, eventId, createdAt
                    FROM `character_relationship_changes`""")
                db.execSQL("DROP TABLE `character_relationship_changes`")
                db.execSQL("ALTER TABLE `character_relationship_changes_new` RENAME TO `character_relationship_changes`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationship_changes_relationshipId` ON `character_relationship_changes` (`relationshipId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationship_changes_year` ON `character_relationship_changes` (`year`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationship_changes_eventId` ON `character_relationship_changes` (`eventId`)")

                // DATA-1: FK 제약 추가 — universes.imageCharacterId → characters.id SET_NULL
                //                         universes.imageNovelId → novels.id SET_NULL
                db.execSQL("""CREATE TABLE IF NOT EXISTS `universes_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `createdAt` INTEGER NOT NULL DEFAULT 0,
                    `code` TEXT NOT NULL DEFAULT '',
                    `displayOrder` INTEGER NOT NULL DEFAULT 0,
                    `borderColor` TEXT NOT NULL DEFAULT '',
                    `borderWidthDp` REAL NOT NULL DEFAULT 1.5,
                    `imagePath` TEXT NOT NULL DEFAULT '',
                    `imageMode` TEXT NOT NULL DEFAULT 'none',
                    `imageCharacterId` INTEGER,
                    `imageNovelId` INTEGER,
                    `customRelationshipTypes` TEXT NOT NULL DEFAULT '',
                    `customRelationshipColors` TEXT NOT NULL DEFAULT '',
                    FOREIGN KEY(`imageCharacterId`) REFERENCES `characters`(`id`) ON DELETE SET NULL,
                    FOREIGN KEY(`imageNovelId`) REFERENCES `novels`(`id`) ON DELETE SET NULL
                )""")
                // 댕글링 참조 정리 (FK 추가 전 무결성 확보)
                db.execSQL("UPDATE `universes` SET imageCharacterId = NULL WHERE imageCharacterId IS NOT NULL AND imageCharacterId NOT IN (SELECT id FROM characters)")
                db.execSQL("UPDATE `universes` SET imageNovelId = NULL WHERE imageNovelId IS NOT NULL AND imageNovelId NOT IN (SELECT id FROM novels)")

                db.execSQL("""INSERT INTO `universes_new`
                    (id, name, description, createdAt, code, displayOrder, borderColor, borderWidthDp, imagePath, imageMode, imageCharacterId, imageNovelId, customRelationshipTypes, customRelationshipColors)
                    SELECT id, name, description, createdAt, code, displayOrder, borderColor, borderWidthDp, imagePath, imageMode, imageCharacterId, imageNovelId, customRelationshipTypes, customRelationshipColors
                    FROM `universes`""")
                db.execSQL("DROP TABLE `universes`")
                db.execSQL("ALTER TABLE `universes_new` RENAME TO `universes`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_name` ON `universes` (`name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_createdAt` ON `universes` (`createdAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_universes_code` ON `universes` (`code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_imageCharacterId` ON `universes` (`imageCharacterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_imageNovelId` ON `universes` (`imageNovelId`)")

                // DATA-2: 복합 인덱스 추가
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_characters_novelId_isPinned_displayOrder` ON `characters` (`novelId`, `isPinned`, `displayOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_characters_isPinned_displayOrder` ON `characters` (`isPinned`, `displayOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_universeId_isPinned_displayOrder` ON `novels` (`universeId`, `isPinned`, `displayOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_isPinned_displayOrder` ON `novels` (`isPinned`, `displayOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_name_bank_isUsed_createdAt` ON `name_bank` (`isUsed`, `createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_displayOrder_createdAt` ON `character_relationships` (`displayOrder`, `createdAt`)")

                Log.i(TAG, "Migration from version 24 to 25 completed successfully")
            }
        }

        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 25 to 26")

                // novels: imagePath(단일 경로) → imagePaths(JSON 배열) 변환
                db.execSQL("""CREATE TABLE IF NOT EXISTS `novels_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `title` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `universeId` INTEGER DEFAULT NULL,
                    `createdAt` INTEGER NOT NULL DEFAULT 0,
                    `code` TEXT NOT NULL DEFAULT '',
                    `displayOrder` INTEGER NOT NULL DEFAULT 0,
                    `borderColor` TEXT NOT NULL DEFAULT '',
                    `borderWidthDp` REAL NOT NULL DEFAULT 1.5,
                    `inheritUniverseBorder` INTEGER NOT NULL DEFAULT 1,
                    `isPinned` INTEGER NOT NULL DEFAULT 0,
                    `imagePaths` TEXT NOT NULL DEFAULT '[]',
                    `imageMode` TEXT NOT NULL DEFAULT 'none',
                    `imageCharacterId` INTEGER DEFAULT NULL,
                    `standardYear` INTEGER DEFAULT NULL,
                    FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
                    FOREIGN KEY(`imageCharacterId`) REFERENCES `characters`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                )""")
                db.execSQL("""INSERT INTO `novels_new`
                    (id, title, description, universeId, createdAt, code, displayOrder,
                     borderColor, borderWidthDp, inheritUniverseBorder, isPinned,
                     imagePaths, imageMode, imageCharacterId, standardYear)
                    SELECT id, title, description, universeId, createdAt, code, displayOrder,
                     borderColor, borderWidthDp, inheritUniverseBorder, isPinned,
                     CASE WHEN imagePath IS NOT NULL AND imagePath != '' THEN '["' || REPLACE(REPLACE(imagePath, '\', '\\'), '"', '\"') || '"]' ELSE '[]' END,
                     imageMode, imageCharacterId, standardYear
                    FROM `novels`""")
                db.execSQL("DROP TABLE `novels`")
                db.execSQL("ALTER TABLE `novels_new` RENAME TO `novels`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_universeId` ON `novels` (`universeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_createdAt` ON `novels` (`createdAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_novels_code` ON `novels` (`code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_imageCharacterId` ON `novels` (`imageCharacterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_universeId_isPinned_displayOrder` ON `novels` (`universeId`, `isPinned`, `displayOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novels_isPinned_displayOrder` ON `novels` (`isPinned`, `displayOrder`)")

                // universes: imagePath(단일 경로) → imagePaths(JSON 배열) 변환
                db.execSQL("""CREATE TABLE IF NOT EXISTS `universes_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `createdAt` INTEGER NOT NULL DEFAULT 0,
                    `code` TEXT NOT NULL DEFAULT '',
                    `displayOrder` INTEGER NOT NULL DEFAULT 0,
                    `borderColor` TEXT NOT NULL DEFAULT '',
                    `borderWidthDp` REAL NOT NULL DEFAULT 1.5,
                    `imagePaths` TEXT NOT NULL DEFAULT '[]',
                    `imageMode` TEXT NOT NULL DEFAULT 'none',
                    `imageCharacterId` INTEGER,
                    `imageNovelId` INTEGER,
                    `customRelationshipTypes` TEXT NOT NULL DEFAULT '',
                    `customRelationshipColors` TEXT NOT NULL DEFAULT '',
                    FOREIGN KEY(`imageCharacterId`) REFERENCES `characters`(`id`) ON DELETE SET NULL,
                    FOREIGN KEY(`imageNovelId`) REFERENCES `novels`(`id`) ON DELETE SET NULL
                )""")
                db.execSQL("""INSERT INTO `universes_new`
                    (id, name, description, createdAt, code, displayOrder, borderColor, borderWidthDp,
                     imagePaths, imageMode, imageCharacterId, imageNovelId, customRelationshipTypes, customRelationshipColors)
                    SELECT id, name, description, createdAt, code, displayOrder, borderColor, borderWidthDp,
                     CASE WHEN imagePath IS NOT NULL AND imagePath != '' THEN '["' || REPLACE(REPLACE(imagePath, '\', '\\'), '"', '\"') || '"]' ELSE '[]' END,
                     imageMode, imageCharacterId, imageNovelId, customRelationshipTypes, customRelationshipColors
                    FROM `universes`""")
                db.execSQL("DROP TABLE `universes`")
                db.execSQL("ALTER TABLE `universes_new` RENAME TO `universes`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_name` ON `universes` (`name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_createdAt` ON `universes` (`createdAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_universes_code` ON `universes` (`code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_imageCharacterId` ON `universes` (`imageCharacterId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_universes_imageNovelId` ON `universes` (`imageNovelId`)")

                Log.i(TAG, "Migration from version 25 to 26 completed successfully")
            }
        }

        /**
         * 프리셋 세계관에 birth_date 필드를 추가하고 displayOrder를 재정렬하는 헬퍼.
         */
        private fun addBirthDateField(db: SupportSQLiteDatabase, universeName: String) {
            val cursor = db.query("SELECT id FROM universes WHERE name = ?", arrayOf(universeName))
            try {
                if (cursor.moveToFirst()) {
                    val uid = cursor.getLong(0)
                    db.execSQL(
                        "INSERT OR IGNORE INTO field_definitions (universeId, `key`, name, type, config, groupName, displayOrder, isRequired) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf(uid, "birth_date", "생일(월/일)", "TEXT", """{"semanticRole":"birth_date","placeholder":"MM-DD"}""", "기본 정보", 1, 0)
                    )
                    db.execSQL(
                        "UPDATE field_definitions SET displayOrder = displayOrder + 1 WHERE universeId = ? AND `key` != ? AND `key` != ? AND displayOrder >= 1",
                        arrayOf(uid, "birth_year", "birth_date")
                    )
                }
            } finally {
                cursor.close()
            }
        }

        /**
         * field_definitions에서 지정된 key/type에 해당하는 행의 config JSON에 semanticRole을 추가.
         * SQLite JSON1 확장에 의존하지 않고 Kotlin의 org.json.JSONObject로 안전하게 파싱/수정.
         */
        private fun addSemanticRoleToFields(
            db: SupportSQLiteDatabase,
            fieldKey: String,
            fieldType: String,
            semanticRole: String
        ) {
            val cursor = db.query(
                "SELECT id, config FROM field_definitions WHERE `key` = ? AND type = ?",
                arrayOf(fieldKey, fieldType)
            )
            try {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val config = cursor.getString(1) ?: ""
                    val json = try {
                        if (config.isBlank()) JSONObject() else JSONObject(config)
                    } catch (e: Exception) {
                        JSONObject()
                    }
                    if (!json.has("semanticRole")) {
                        json.put("semanticRole", semanticRole)
                        db.execSQL(
                            "UPDATE field_definitions SET config = ? WHERE id = ?",
                            arrayOf(json.toString(), id)
                        )
                    }
                }
            } finally {
                cursor.close()
            }
        }

        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 26 to 27")

                // 세력(Faction) 테이블
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `factions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `universeId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL DEFAULT '',
                        `color` TEXT NOT NULL DEFAULT '#2196F3',
                        `autoRelationType` TEXT NOT NULL,
                        `autoRelationIntensity` INTEGER NOT NULL DEFAULT 5,
                        `code` TEXT NOT NULL,
                        `displayOrder` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_factions_code` ON `factions` (`code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_factions_universeId` ON `factions` (`universeId`)")

                // 세력 멤버십(FactionMembership) 테이블
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `faction_memberships` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `factionId` INTEGER NOT NULL,
                        `characterId` INTEGER NOT NULL,
                        `joinYear` INTEGER,
                        `leaveYear` INTEGER,
                        `leaveType` TEXT,
                        `departedRelationType` TEXT,
                        `departedIntensity` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        FOREIGN KEY(`factionId`) REFERENCES `factions`(`id`) ON DELETE CASCADE,
                        FOREIGN KEY(`characterId`) REFERENCES `characters`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_faction_memberships_factionId` ON `faction_memberships` (`factionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_faction_memberships_characterId` ON `faction_memberships` (`characterId`)")

                // 기존 관계 테이블에 factionId 컬럼 추가 (FK 포함을 위해 테이블 재생성)
                db.execSQL("""CREATE TABLE IF NOT EXISTS `character_relationships_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `characterId1` INTEGER NOT NULL,
                    `characterId2` INTEGER NOT NULL,
                    `relationshipType` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `intensity` INTEGER NOT NULL DEFAULT 5,
                    `isBidirectional` INTEGER NOT NULL DEFAULT 1,
                    `displayOrder` INTEGER NOT NULL DEFAULT 0,
                    `createdAt` INTEGER NOT NULL DEFAULT 0,
                    `factionId` INTEGER DEFAULT NULL,
                    FOREIGN KEY(`characterId1`) REFERENCES `characters`(`id`) ON DELETE CASCADE,
                    FOREIGN KEY(`characterId2`) REFERENCES `characters`(`id`) ON DELETE CASCADE,
                    FOREIGN KEY(`factionId`) REFERENCES `factions`(`id`) ON DELETE SET NULL
                )""")
                db.execSQL("""INSERT INTO `character_relationships_new`
                    (id, characterId1, characterId2, relationshipType, description, intensity, isBidirectional, displayOrder, createdAt, factionId)
                    SELECT id, characterId1, characterId2, relationshipType, description, intensity, isBidirectional, displayOrder, createdAt, NULL
                    FROM `character_relationships`""")
                db.execSQL("DROP TABLE `character_relationships`")
                db.execSQL("ALTER TABLE `character_relationships_new` RENAME TO `character_relationships`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_characterId1` ON `character_relationships` (`characterId1`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_characterId2` ON `character_relationships` (`characterId2`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_createdAt` ON `character_relationships` (`createdAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_relationships_characterId1_characterId2_relationshipType` ON `character_relationships` (`characterId1`, `characterId2`, `relationshipType`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_displayOrder_createdAt` ON `character_relationships` (`displayOrder`, `createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_factionId` ON `character_relationships` (`factionId`)")

                Log.i(TAG, "Migration from version 26 to 27 completed successfully")
            }
        }

        /**
         * Migration from version 27 to 28:
         * - Rebuild character_relationships table to add missing FK constraint on factionId
         *   (ALTER TABLE ADD COLUMN cannot add FK in SQLite, so v26→27 left FK missing)
         */
        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 27 to 28")

                // character_relationships 테이블 재생성 (factionId FK 포함)
                db.execSQL("""CREATE TABLE IF NOT EXISTS `character_relationships_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `characterId1` INTEGER NOT NULL,
                    `characterId2` INTEGER NOT NULL,
                    `relationshipType` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `intensity` INTEGER NOT NULL DEFAULT 5,
                    `isBidirectional` INTEGER NOT NULL DEFAULT 1,
                    `displayOrder` INTEGER NOT NULL DEFAULT 0,
                    `createdAt` INTEGER NOT NULL DEFAULT 0,
                    `factionId` INTEGER DEFAULT NULL,
                    FOREIGN KEY(`characterId1`) REFERENCES `characters`(`id`) ON DELETE CASCADE,
                    FOREIGN KEY(`characterId2`) REFERENCES `characters`(`id`) ON DELETE CASCADE,
                    FOREIGN KEY(`factionId`) REFERENCES `factions`(`id`) ON DELETE SET NULL
                )""")
                db.execSQL("""INSERT INTO `character_relationships_new`
                    (id, characterId1, characterId2, relationshipType, description, intensity, isBidirectional, displayOrder, createdAt, factionId)
                    SELECT id, characterId1, characterId2, relationshipType, description, intensity, isBidirectional, displayOrder, createdAt, factionId
                    FROM `character_relationships`""")
                db.execSQL("DROP TABLE `character_relationships`")
                db.execSQL("ALTER TABLE `character_relationships_new` RENAME TO `character_relationships`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_characterId1` ON `character_relationships` (`characterId1`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_characterId2` ON `character_relationships` (`characterId2`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_createdAt` ON `character_relationships` (`createdAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_relationships_characterId1_characterId2_relationshipType` ON `character_relationships` (`characterId1`, `characterId2`, `relationshipType`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_displayOrder_createdAt` ON `character_relationships` (`displayOrder`, `createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_character_relationships_factionId` ON `character_relationships` (`factionId`)")

                Log.i(TAG, "Migration from version 27 to 28 completed successfully")
            }
        }

        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 28 to 29")
                // 동명이인 감지 성능 향상을 위한 name 컬럼 인덱스 추가
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_characters_name` ON `characters` (`name`)")
                Log.i(TAG, "Migration from version 28 to 29 completed successfully")
            }
        }

        private val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 29 to 30")

                // 1. alive 필드에 semanticRole 추가 (아직 없는 경우)
                val cursor = db.query("""
                    SELECT id, config FROM field_definitions
                    WHERE key = 'alive' AND type = 'SELECT'
                    AND config LIKE '%생존%'
                    AND config NOT LIKE '%semanticRole%'
                """)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val config = cursor.getString(1)
                    try {
                        val json = JSONObject(config)
                        json.put("semanticRole", "alive")
                        // options에서 aliveValue/deadValue 추론
                        val options = json.optJSONArray("options")
                        if (options != null) {
                            for (i in 0 until options.length()) {
                                val opt = options.stringOr(i)
                                if (opt == "생존" && !json.has("aliveValue")) json.put("aliveValue", "생존")
                                if (opt == "사망" && !json.has("deadValue")) json.put("deadValue", "사망")
                            }
                        }
                        db.execSQL(
                            "UPDATE field_definitions SET config = ? WHERE id = ?",
                            arrayOf(json.toString(), id)
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to update config for field_definition $id", e)
                    }
                }
                cursor.close()

                // 2. __death가 있는 캐릭터의 alive 필드를 "사망"으로, __birth만 있으면 "생존"으로
                val aliveCursor = db.query("""
                    SELECT id, universeId FROM field_definitions
                    WHERE config LIKE '%"semanticRole":"alive"%'
                """)
                try {
                while (aliveCursor.moveToNext()) {
                    val fieldDefId = aliveCursor.getLong(0)
                    val universeId = aliveCursor.getLong(1)

                    val charCursor = db.query("""
                        SELECT c.id FROM characters c
                        JOIN novels n ON c.novelId = n.id
                        WHERE n.universeId = ?
                    """, arrayOf(universeId.toString()))

                    try {
                    while (charCursor.moveToNext()) {
                        val charId = charCursor.getLong(0)
                        val hasDeath = db.query(
                            "SELECT 1 FROM character_state_changes WHERE characterId = ? AND fieldKey = '__death' LIMIT 1",
                            arrayOf(charId.toString())
                        ).use { it.moveToFirst() }

                        val hasBirth = db.query(
                            "SELECT 1 FROM character_state_changes WHERE characterId = ? AND fieldKey = '__birth' LIMIT 1",
                            arrayOf(charId.toString())
                        ).use { it.moveToFirst() }

                        val currentValue = db.query(
                            "SELECT value FROM character_field_values WHERE characterId = ? AND fieldDefinitionId = ?",
                            arrayOf(charId.toString(), fieldDefId.toString())
                        ).use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }

                        val newAliveValue = when {
                            hasDeath && currentValue.isNullOrEmpty() -> "사망"
                            !hasDeath && hasBirth && currentValue.isNullOrEmpty() -> "생존"
                            else -> null
                        }

                        if (newAliveValue != null) {
                            if (currentValue != null) {
                                db.execSQL(
                                    "UPDATE character_field_values SET value = ? WHERE characterId = ? AND fieldDefinitionId = ?",
                                    arrayOf(newAliveValue, charId, fieldDefId)
                                )
                            } else {
                                db.execSQL(
                                    "INSERT INTO character_field_values (characterId, fieldDefinitionId, value) VALUES (?, ?, ?)",
                                    arrayOf(charId, fieldDefId, newAliveValue)
                                )
                            }

                            // __alive 상태변화 삽입
                            val hasAliveChange = db.query(
                                "SELECT 1 FROM character_state_changes WHERE characterId = ? AND fieldKey = '__alive' LIMIT 1",
                                arrayOf(charId.toString())
                            ).use { it.moveToFirst() }

                            if (!hasAliveChange) {
                                val status = if (newAliveValue == "사망") "dead" else "alive"
                                db.execSQL(
                                    "INSERT INTO character_state_changes (characterId, year, fieldKey, newValue, description, createdAt) VALUES (?, 0, '__alive', ?, '', ?)",
                                    arrayOf(charId, status, System.currentTimeMillis())
                                )
                            }
                        }
                    }
                    } finally {
                        charCursor.close()
                    }
                }
                } finally {
                    aliveCursor.close()
                }

                Log.i(TAG, "Migration from version 29 to 30 completed successfully")
            }
        }

        private val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 30 to 31")
                db.execSQL("ALTER TABLE timeline_events ADD COLUMN eventType TEXT NOT NULL DEFAULT ''")
                Log.i(TAG, "Migration from version 30 to 31 completed successfully")
            }
        }

        private val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 31 to 32 — TimelineEvent novelId → M2M cross-ref")

                // 1) 크로스레프 테이블 생성
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `timeline_event_novel_cross_ref` (
                        `eventId` INTEGER NOT NULL,
                        `novelId` INTEGER NOT NULL,
                        PRIMARY KEY(`eventId`, `novelId`),
                        FOREIGN KEY(`eventId`) REFERENCES `timeline_events`(`id`) ON DELETE CASCADE,
                        FOREIGN KEY(`novelId`) REFERENCES `novels`(`id`) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_event_novel_cross_ref_eventId` ON `timeline_event_novel_cross_ref`(`eventId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_event_novel_cross_ref_novelId` ON `timeline_event_novel_cross_ref`(`novelId`)")

                // 2) 기존 novelId 데이터를 크로스레프로 이전
                db.execSQL("""
                    INSERT INTO `timeline_event_novel_cross_ref` (`eventId`, `novelId`)
                    SELECT `id`, `novelId` FROM `timeline_events` WHERE `novelId` IS NOT NULL
                """)

                // 3) timeline_events에서 novelId 컬럼 제거 (Room은 ALTER DROP COLUMN 미지원 → 테이블 재생성)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `timeline_events_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `year` INTEGER NOT NULL,
                        `month` INTEGER,
                        `day` INTEGER,
                        `calendarType` TEXT NOT NULL DEFAULT '천개력',
                        `description` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL DEFAULT '',
                        `universeId` INTEGER,
                        `displayOrder` INTEGER NOT NULL DEFAULT 0,
                        `isTemporary` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON DELETE SET NULL
                    )
                """)
                db.execSQL("""
                    INSERT INTO `timeline_events_new` (`id`, `year`, `month`, `day`, `calendarType`, `description`, `eventType`, `universeId`, `displayOrder`, `isTemporary`, `createdAt`)
                    SELECT `id`, `year`, `month`, `day`, `calendarType`, `description`, `eventType`, `universeId`, `displayOrder`, `isTemporary`, `createdAt`
                    FROM `timeline_events`
                """)
                db.execSQL("DROP TABLE `timeline_events`")
                db.execSQL("ALTER TABLE `timeline_events_new` RENAME TO `timeline_events`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_events_year` ON `timeline_events`(`year`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timeline_events_universeId` ON `timeline_events`(`universeId`)")

                Log.i(TAG, "Migration from version 31 to 32 completed successfully")
            }
        }

        private val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 32 to 33 — faction_relationships + trash_snapshots")

                // 세력 간 관계 (B-3)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `faction_relationships` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `factionId1` INTEGER NOT NULL,
                        `factionId2` INTEGER NOT NULL,
                        `relationType` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `intensity` INTEGER NOT NULL,
                        `isBidirectional` INTEGER NOT NULL,
                        `displayOrder` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        FOREIGN KEY(`factionId1`) REFERENCES `factions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`factionId2`) REFERENCES `factions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_faction_relationships_factionId1` ON `faction_relationships`(`factionId1`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_faction_relationships_factionId2` ON `faction_relationships`(`factionId2`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_faction_relationships_factionId1_factionId2_relationType` ON `faction_relationships`(`factionId1`, `factionId2`, `relationType`)")

                // 휴지통 스냅샷 (B-7) — FK 없는 독립 테이블
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `trash_snapshots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `entityName` TEXT NOT NULL,
                        `payload` TEXT NOT NULL,
                        `imagePaths` TEXT NOT NULL,
                        `deletedAt` INTEGER NOT NULL
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trash_snapshots_deletedAt` ON `trash_snapshots`(`deletedAt`)")

                Log.i(TAG, "Migration from version 32 to 33 completed successfully")
            }
        }

        private val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 33 to 34 — field entityType + event_field_values")

                // 필드 정의에 대상 구분 추가 (기존 필드는 전부 캐릭터 필드)
                db.execSQL("ALTER TABLE field_definitions ADD COLUMN entityType TEXT NOT NULL DEFAULT 'character'")
                // 유니크 인덱스를 (universeId, key) → (universeId, entityType, key)로 교체
                db.execSQL("DROP INDEX IF EXISTS `index_field_definitions_universeId_key`")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_field_definitions_universeId_entityType_key` ON `field_definitions`(`universeId`, `entityType`, `key`)")

                // 사건 필드값 (B-10)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `event_field_values` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventId` INTEGER NOT NULL,
                        `fieldDefinitionId` INTEGER NOT NULL,
                        `value` TEXT NOT NULL,
                        FOREIGN KEY(`eventId`) REFERENCES `timeline_events`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`fieldDefinitionId`) REFERENCES `field_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_event_field_values_eventId` ON `event_field_values`(`eventId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_event_field_values_fieldDefinitionId` ON `event_field_values`(`fieldDefinitionId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_event_field_values_eventId_fieldDefinitionId` ON `event_field_values`(`eventId`, `fieldDefinitionId`)")

                Log.i(TAG, "Migration from version 33 to 34 completed successfully")
            }
        }

        private val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 34 to 35 — 사건/상태변화/관계변화 안정 식별자(code)")

                // 엑셀 왕복 시 자연키(설명·연도·값) 편집이 "중복 생성"으로 이어지지 않도록,
                // 캐릭터·세계관 등과 동일한 code(UUID 16자) 체계를 세 엔티티로 확장한다.
                // 순서: 컬럼 추가 → 전 행 백필 → 유니크 인덱스 (백필이 먼저라 충돌 불가)
                val tables = listOf(
                    "timeline_events" to "index_timeline_events_code",
                    "character_state_changes" to "index_character_state_changes_code",
                    "character_relationship_changes" to "index_character_relationship_changes_code"
                )
                for ((table, indexName) in tables) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `code` TEXT")
                    // **id를 먼저 다 읽고 나서 쓴다** — 커서를 연 채 그 커서의 `WHERE`를
                    // 무효화하면 안 된다. 안드로이드 `SQLiteCursor`는 결과를 `CursorWindow`
                    // 단위로 담고, 창을 넘는 위치로 `moveToNext`가 가면 **같은 문장을 다시
                    // 실행해** 절대 위치 N으로 건너뛴다. 그 시점에는 앞서 처리한 N행이 이미
                    // `code IS NOT NULL`이라 결과에서 빠져 있으므로 **그 사이 행이 통째로
                    // 건너뛰어지고**, 캐시된 `mCount` 때문에 루프도 일찍 끝난다. 남은 행은
                    // `code = NULL`인데 뒤이은 유니크 인덱스가 막지 못한다(SQLite는 NULL끼리를
                    // 서로 다르게 본다) — 예외도 로그도 없이 통과하고 주석이 약속한
                    // *"전 행 백필"*만 거짓이 된다. 읽기와 쓰기가 안 겹치면 창 재채움이
                    // 결과를 바꿀 수 없다. `tools/verify_room_migration.py`가 재현하는 형태이기도 하다.
                    val ids = ArrayList<Long>()
                    db.query("SELECT id FROM `$table` WHERE code IS NULL").use { c ->
                        while (c.moveToNext()) ids.add(c.getLong(0))
                    }
                    for (id in ids) {
                        db.execSQL(
                            "UPDATE `$table` SET code = ? WHERE id = ?",
                            arrayOf(generateEntityCode(), id)
                        )
                    }
                    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `$indexName` ON `$table`(`code`)")
                }

                Log.i(TAG, "Migration from version 34 to 35 completed successfully")
            }
        }

        private val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 35 to 36 — operation_logs (작업 이력)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `operation_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `category` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `detail` TEXT,
                        `success` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_logs_createdAt` ON `operation_logs`(`createdAt`)")
                Log.i(TAG, "Migration from version 35 to 36 completed successfully")
            }
        }

        private val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 36 to 37 — character_list_presets (캐릭터 탭 필터/정렬 프리셋)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `character_list_presets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `tagsJson` TEXT NOT NULL DEFAULT '[]',
                        `fieldFiltersJson` TEXT NOT NULL DEFAULT '{}',
                        `sortKind` TEXT NOT NULL DEFAULT 'manual',
                        `sortFieldKey` TEXT,
                        `sortAscending` INTEGER NOT NULL DEFAULT 1,
                        `bodySizePartIndex` INTEGER,
                        `isDefault` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_list_presets_name` ON `character_list_presets`(`name`)")
                Log.i(TAG, "Migration from version 36 to 37 completed successfully")
            }
        }

        private val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 37 to 38 — 이름 은행 안정 식별자(code) (F3-D)")
                db.execSQL("ALTER TABLE `name_bank` ADD COLUMN `code` TEXT NOT NULL DEFAULT ''")
                // 기존 행 백필 (유니크 인덱스 생성 전에 각 행에 고유 코드 부여 — 충돌 방지)
                // 읽기와 쓰기를 겹치지 않게 가른다 — 사유는 MIGRATION_34_35의 같은 자리에 있다.
                // **이쪽은 더 나쁘게 끝난다:** 컬럼이 `NOT NULL DEFAULT ''`라 건너뛴 행은
                // NULL이 아니라 `''`로 남고, 그러면 아래 유니크 인덱스가 `''` 중복으로 **실패해**
                // 마이그레이션이 죽는다(파괴적 폴백이 없으니 기동 불가로 나타난다).
                val ids = ArrayList<Long>()
                db.query("SELECT id FROM `name_bank` WHERE code IS NULL OR code = ''").use { c ->
                    while (c.moveToNext()) ids.add(c.getLong(0))
                }
                for (id in ids) {
                    db.execSQL(
                        "UPDATE `name_bank` SET code = ? WHERE id = ?",
                        arrayOf(generateEntityCode(), id)
                    )
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_name_bank_code` ON `name_bank`(`code`)")
                Log.i(TAG, "Migration from version 37 to 38 completed successfully")
            }
        }

        private val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 38 to 39 — 캐릭터 목록 프리셋에 작품 필터(novelIdsJson) 컬럼 추가")
                db.execSQL("ALTER TABLE `character_list_presets` ADD COLUMN `novelIdsJson` TEXT NOT NULL DEFAULT '[]'")
                Log.i(TAG, "Migration from version 38 to 39 completed successfully")
            }
        }

        private val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 39 to 40 — image_meta/image_tags (이미지 라이브러리)")
                // image_meta 먼저(image_tags가 FK 참조)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `image_meta` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `path` TEXT NOT NULL,
                        `linkGroupId` TEXT,
                        `importedAt` INTEGER NOT NULL
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_image_meta_path` ON `image_meta`(`path`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_image_meta_linkGroupId` ON `image_meta`(`linkGroupId`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `image_tags` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `imageId` INTEGER NOT NULL,
                        `tag` TEXT NOT NULL,
                        FOREIGN KEY(`imageId`) REFERENCES `image_meta`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_image_tags_imageId` ON `image_tags`(`imageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_image_tags_tag` ON `image_tags`(`tag`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_image_tags_imageId_tag` ON `image_tags`(`imageId`, `tag`)")
                Log.i(TAG, "Migration from version 39 to 40 completed successfully")
            }
        }

        private val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 40 to 41 — field_value_entries (필드 데이터 라이브러리)")
                // 테이블 생성만 — 기존 값 백필은 Kotlin 토큰화가 필요해 앱 시작 시드 잡에서 수행
                // (NovelCharacterApp.seedFieldValueLibraryIfNeeded). DEFAULT 절 없음: 엔티티도
                // @ColumnInfo(defaultValue) 미사용이라 Room 스키마 검증과 일치해야 한다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `field_value_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fieldDefinitionId` INTEGER NOT NULL,
                        `value` TEXT NOT NULL,
                        `displayLabel` TEXT NOT NULL,
                        `aliasesJson` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `isHidden` INTEGER NOT NULL,
                        `source` TEXT NOT NULL,
                        `usageCount` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`fieldDefinitionId`) REFERENCES `field_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_field_value_entries_fieldDefinitionId` ON `field_value_entries`(`fieldDefinitionId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_field_value_entries_fieldDefinitionId_value` ON `field_value_entries`(`fieldDefinitionId`, `value`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_field_value_entries_code` ON `field_value_entries`(`code`)")
                Log.i(TAG, "Migration from version 40 to 41 completed successfully")
            }
        }

        private val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 41 to 42 — character_relationships 안정 식별자(code)")

                // 관계의 자연키는 (캐릭터1, 캐릭터2, 관계 유형)이라 엑셀에서 유형을 고치면 rename인지
                // 신규인지 구별할 수 없었다(구 관계가 이력을 쥔 채 남아 중복 간선 발생).
                // 사건·상태변화·관계변화에 code를 부여한 MIGRATION_34_35와 **동일한 절차**를 따른다:
                // 컬럼 추가 → 전 행 백필 → 유니크 인덱스 (백필이 먼저라 유니크 충돌 불가).
                // nullable TEXT로 두는 이유: DEFAULT 절 없는 ALTER TABLE ADD COLUMN 결과가
                // 엔티티(code: String?, @ColumnInfo 미사용)의 기대 스키마와 정확히 일치한다.
                // 컬럼 존재 여부를 먼저 확인한다 — 중간 빌드를 거친 기기에서 이미 컬럼이 있으면
                // ALTER TABLE이 "duplicate column name"으로 실패해 시작 시마다 크래시가 반복된다.
                // (파괴적 폴백을 쓰지 않으므로 실패는 데이터 유실이 아니라 기동 불가로 나타난다)
                val hasCode = db.query("PRAGMA table_info(`character_relationships`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    var found = false
                    while (c.moveToNext()) {
                        if (c.getString(nameIdx) == "code") { found = true; break }
                    }
                    found
                }
                if (!hasCode) {
                    db.execSQL("ALTER TABLE `character_relationships` ADD COLUMN `code` TEXT")
                }
                // 읽기와 쓰기를 겹치지 않게 가른다 — 사유는 MIGRATION_34_35의 같은 자리에 있다.
                // 이 표가 셋 중 가장 커질 수 있는 축이라(관계는 캐릭터 수의 제곱에 붙는다)
                // 창을 넘길 여지도 여기가 가장 크다.
                val ids = ArrayList<Long>()
                db.query("SELECT id FROM `character_relationships` WHERE code IS NULL").use { c ->
                    while (c.moveToNext()) ids.add(c.getLong(0))
                }
                for (id in ids) {
                    db.execSQL(
                        "UPDATE `character_relationships` SET code = ? WHERE id = ?",
                        arrayOf(generateEntityCode(), id)
                    )
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_character_relationships_code` ON `character_relationships`(`code`)")

                Log.i(TAG, "Migration from version 41 to 42 completed successfully")
            }
        }

        private val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 42 to 43 — trash_snapshots 작업 단위(operationId)")

                // 휴지통이 캐릭터 전용에서 세계관·작품·세력·사건까지 확대되면서(B-1) 한 번의 삭제가
                // 만드는 스냅샷이 하나가 아니게 됐다. 묶음을 중간에서 자르면 "세계관은 되살아나는데
                // 캐릭터 71명은 없는" 반쪽 백업이 되므로 정리·복원 단위를 작업으로 올린다(B-14).
                //
                // nullable TEXT로 두는 이유: DEFAULT 절 없는 ALTER TABLE ADD COLUMN 결과가
                // 엔티티(operationId: String?, @ColumnInfo 미사용)의 기대 스키마와 정확히 일치한다.
                // 구버전 행은 null로 남고, 그때는 행 하나가 곧 하나의 작업이다
                // (`COALESCE(operationId, 'row:' || id)`) — 종전과 동일하게 동작한다.
                // 백필하지 않는 이유가 이것이다: null이 이미 올바른 의미를 갖는다.
                //
                // 컬럼 존재 여부를 먼저 확인한다 — 중간 빌드를 거친 기기에서 이미 컬럼이 있으면
                // ALTER TABLE이 "duplicate column name"으로 실패해 시작 시마다 크래시가 반복된다
                // (MIGRATION_41_42와 동일 절차).
                val hasOperationId = db.query("PRAGMA table_info(`trash_snapshots`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    var found = false
                    while (c.moveToNext()) {
                        if (c.getString(nameIdx) == "operationId") { found = true; break }
                    }
                    found
                }
                if (!hasOperationId) {
                    db.execSQL("ALTER TABLE `trash_snapshots` ADD COLUMN `operationId` TEXT")
                }
                // 작업의 종류(삭제/편집 직전 백업) — 구버전 행은 null이고 그때는 삭제로 읽는다.
                // v43 이전에는 편집 백업도 행마다 독립이라 묶음 자체가 만들어지지 않았으므로
                // null이 이미 올바른 의미다(백필 불필요).
                val hasOperationKind = db.query("PRAGMA table_info(`trash_snapshots`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    var found = false
                    while (c.moveToNext()) {
                        if (c.getString(nameIdx) == "operationKind") { found = true; break }
                    }
                    found
                }
                if (!hasOperationKind) {
                    db.execSQL("ALTER TABLE `trash_snapshots` ADD COLUMN `operationKind` TEXT")
                }
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trash_snapshots_operationId` ON `trash_snapshots`(`operationId`)")

                Log.i(TAG, "Migration from version 42 to 43 completed successfully")
            }
        }

        private val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 43 to 44 — image_meta 입양 주체(adoptSource)")

                // 캐릭터 자동 링크(G4)는 링크 토큰을 얹기 위해 meta 행이 없는 이미지를 자동
                // 입양한다. 그 행을 사용자 입양과 구별하지 못하면, 링크가 풀린 뒤에도 행이 남아
                // 편집창 제거 정책(LIBRARY_ONLY)의 "라이브러리는 보존" 범위가 조용히 전체
                // 이미지로 넓어진다 — 삭제를 고른 사용자의 설정이 무의미해진다. 그래서 자동
                // 입양 행만 'auto'로 표시하고, 자동 링크가 풀리면 태그·링크 없는 자동 행은
                // 반납(삭제)해 종전 정책 동작을 보존한다.
                //
                // nullable TEXT로 두는 이유: DEFAULT 절 없는 ALTER TABLE ADD COLUMN 결과가
                // 엔티티(adoptSource: String?, @ColumnInfo 미사용)의 기대 스키마와 정확히
                // 일치한다. 구버전 행은 null로 남고, null이 이미 올바른 의미다 — 기존 행은
                // 전부 사용자 경로(임포트·태그·수동 링크·입양)가 만든 것이므로 보호 대상이다.
                //
                // 컬럼 존재 여부를 먼저 확인한다 — 중간 빌드를 거친 기기에서 이미 컬럼이 있으면
                // ALTER TABLE이 "duplicate column name"으로 실패해 시작 시마다 크래시가 반복된다
                // (MIGRATION_41_42와 동일 절차).
                val hasAdoptSource = db.query("PRAGMA table_info(`image_meta`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    var found = false
                    while (c.moveToNext()) {
                        if (c.getString(nameIdx) == "adoptSource") { found = true; break }
                    }
                    found
                }
                if (!hasAdoptSource) {
                    db.execSQL("ALTER TABLE `image_meta` ADD COLUMN `adoptSource` TEXT")
                }

                Log.i(TAG, "Migration from version 43 to 44 completed successfully")
            }
        }

        private val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 44 to 45 — 작품 커스텀 필드(확-3)")

                // 작품 커스텀 필드값. character_field_values·event_field_values와 **동형**이며
                // 컬럼·인덱스 이름까지 Room이 엔티티에서 생성하는 것과 정확히 맞춘다
                // (어긋나면 Room이 시작 시 스키마 불일치로 거부한다).
                //
                // 기존 행을 건드리지 않는 순수 추가라 되돌릴 데이터가 없다 — 표 하나와 인덱스
                // 셋을 만들 뿐이고, 구버전 앱으로 내려가도 이 표를 모를 뿐 기존 표는 그대로다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `novel_field_values` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `novelId` INTEGER NOT NULL,
                        `fieldDefinitionId` INTEGER NOT NULL,
                        `value` TEXT NOT NULL,
                        FOREIGN KEY(`novelId`) REFERENCES `novels`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`fieldDefinitionId`) REFERENCES `field_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novel_field_values_novelId` ON `novel_field_values`(`novelId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_novel_field_values_fieldDefinitionId` ON `novel_field_values`(`fieldDefinitionId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_novel_field_values_novelId_fieldDefinitionId` ON `novel_field_values`(`novelId`, `fieldDefinitionId`)")

                Log.i(TAG, "Migration from version 44 to 45 completed successfully")
            }
        }

        private val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 45 to 46 — 세계관 등급 체계(U-1)")

                // 등급 체계 테이블. 컬럼·인덱스 이름은 Room이 GradeSystem 엔티티에서 생성하는
                // 것과 정확히 맞춘다(어긋나면 Room이 시작 시 스키마 불일치로 거부한다).
                //
                // 기존 행을 건드리지 않는 순수 추가다 — 기존 GRADE 필드는 config의 실효 표
                // (`grades`)로 그대로 동작하고, 체계 참조는 사용자가 만들 때부터 생긴다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `grade_systems` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `universeId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `gradesJson` TEXT NOT NULL,
                        `displayOrder` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_grade_systems_universeId` ON `grade_systems`(`universeId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_grade_systems_universeId_name` ON `grade_systems`(`universeId`, `name`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_grade_systems_code` ON `grade_systems`(`code`)")

                Log.i(TAG, "Migration from version 45 to 46 completed successfully")
            }
        }

        private val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 46 to 47 — 캐릭터 대표 이미지(B-103)")

                // 순수 추가다. 기존 행은 빈 문자열 = 지정 없음이 되어 종전과 같이 랜덤 표시로
                // 동작한다(소급 지정 없음 — 지금까지 '첫 번째'가 암묵적 대표였을 뿐 사용자가
                // 고른 적이 없으므로, 0번을 대표로 심으면 정하지 않은 것을 정해 주는 것이 된다).
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `representativeImagePath` TEXT NOT NULL DEFAULT ''")

                Log.i(TAG, "Migration from version 46 to 47 completed successfully")
            }
        }

        private val MIGRATION_47_48 = object : Migration(47, 48) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 47 to 48 — 뗀 이미지 표식(B-107)")

                // 둘 다 **nullable**이다 — null이 곧 "뗀 적 없음"이라 기존 행에 채울 값이 없다.
                // NOT NULL + 기본값으로 두면 "안 뗀 것"을 나타내는 특수값(0·빈 문자열)이 필요해지고,
                // 그 값을 아는 자리가 코드 전체로 퍼진다. 여기서는 null 하나가 상태다.
                //
                // 소급하지 않는 것이 확정 사항이다 — 지금까지 뗀 이미지는 기록이 없으므로
                // 시각을 지어낼 수 없고, 지어내면 "3일 전에 뗐다"는 거짓을 화면이 말하게 된다.
                // 이 마이그레이션 이후에 뗀 것부터 서랍에 들어온다.
                db.execSQL("ALTER TABLE `image_meta` ADD COLUMN `detachedAt` INTEGER")
                db.execSQL("ALTER TABLE `image_meta` ADD COLUMN `detachedFromCode` TEXT")

                Log.i(TAG, "Migration from version 47 to 48 completed successfully")
            }
        }

        private val MIGRATION_48_49 = object : Migration(48, 49) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 48 to 49 — 대결(B-104) 데이터 계층")

                // 표 셋을 새로 만드는 **순수 추가**다. 기존 행은 하나도 건드리지 않으므로
                // 소급 문제가 없다 — 지금까지 대결은 존재하지 않았고, 없던 것을 지어내지 않는다.
                //
                // 컬럼·인덱스 이름은 Room이 엔티티에서 생성하는 것과 정확히 맞춘다
                // (어긋나면 Room이 시작 시 스키마 불일치로 거부한다).
                // 검증은 tools/verify_room_migration_49.py가 실제 SQLite로 돌린다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `duel_axes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `universeId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `targetType` TEXT NOT NULL,
                        `displayOrder` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_duel_axes_universeId` ON `duel_axes`(`universeId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_duel_axes_universeId_targetType_name` ON `duel_axes`(`universeId`, `targetType`, `name`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_duel_axes_code` ON `duel_axes`(`code`)")

                // 판. 참가자는 **코드**로 담는다(R-1) — id로 담으면 휴지통에서 되살아난 캐릭터의
                // 판이 안 붙거나 옛 id를 물려받은 남의 캐릭터에 붙는다(오배정은 생략보다 나쁘다).
                // 그래서 캐릭터 쪽으로 나가는 FK가 **없는 것이 설계다**: 캐릭터가 지워져도 판은
                // 남아 적합에서만 빠지고(고아로 세어 알린다), 복원하면 그대로 되살아난다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `duel_matches` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `axisId` INTEGER NOT NULL,
                        `aCode` TEXT NOT NULL,
                        `bCode` TEXT NOT NULL,
                        `winnerCode` TEXT,
                        `groupId` TEXT,
                        `decidedAt` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        FOREIGN KEY(`axisId`) REFERENCES `duel_axes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_duel_matches_axisId` ON `duel_matches`(`axisId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_duel_matches_axisId_aCode` ON `duel_matches`(`axisId`, `aCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_duel_matches_axisId_bCode` ON `duel_matches`(`axisId`, `bCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_duel_matches_groupId` ON `duel_matches`(`groupId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_duel_matches_code` ON `duel_matches`(`code`)")

                // 층 B의 사용자 처분. 파생이 아니라 **판정**이라 저장한다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `duel_counter_verdicts` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `axisId` INTEGER NOT NULL,
                        `kind` TEXT NOT NULL,
                        `shape` TEXT NOT NULL,
                        `memberCodes` TEXT NOT NULL,
                        `memberKey` TEXT NOT NULL,
                        `decidedAt` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        FOREIGN KEY(`axisId`) REFERENCES `duel_axes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_duel_counter_verdicts_axisId` ON `duel_counter_verdicts`(`axisId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_duel_counter_verdicts_axisId_memberKey` ON `duel_counter_verdicts`(`axisId`, `memberKey`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_duel_counter_verdicts_code` ON `duel_counter_verdicts`(`code`)")

                Log.i(TAG, "Migration from version 48 to 49 completed successfully")
            }
        }

        private val MIGRATION_49_50 = object : Migration(49, 50) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 49 to 50 — 대결 축↔필드 연결(B-104 층 C)")

                // 칸 둘을 더하는 **순수 추가**다. 기존 축은 `[]`(연결 없음)이 되어 종전과 똑같이
                // 동작한다 — 소급해서 필드를 이어 주지 않는 것은, 어느 필드가 그 축의 재료였는지
                // 앱이 알 길이 없고 지어내면 사용자가 정하지 않은 것을 정해 주는 것이 되기 때문이다.
                //
                // 둘을 한 칸으로 합치지 않은 것은 **방향이 반대**여서다: 영향 필드는 승패를 가르는
                // 재료(필드 → 대결)이고 산출 필드는 대결이 만들어 내는 값(대결 → 필드)이라,
                // 대결 화면에 보이는지부터 갈린다(산출 필드를 보이면 물음과 답이 한 화면에 놓인다).
                // 한 칸에 담고 표식으로 가르면 그 표식을 아는 자리가 코드 전체로 퍼진다.
                db.execSQL("ALTER TABLE `duel_axes` ADD COLUMN `influenceFieldKeys` TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE `duel_axes` ADD COLUMN `outcomeFieldKeys` TEXT NOT NULL DEFAULT '[]'")

                Log.i(TAG, "Migration from version 49 to 50 completed successfully")
            }
        }

        private val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 50 to 51 — 목록 프리셋의 대결 정렬 축(B-117)")

                // 칸 하나를 더하는 **순수 추가**다. 기존 프리셋은 NULL(대결 정렬이 아님)이 되어
                // 종전과 똑같이 동작한다.
                //
                // **NULL을 허용하는 것이 요점이다.** 형제 칸인 `sortFieldKey`도 그렇고, 뜻이
                // *"이 프리셋은 대결로 정렬하지 않는다"*라 빈 문자열로 채우면 **코드가 빈 축을
                // 가리키는 상태**와 구별되지 않는다. 저장 형식이 두 사실을 갈라 두어야
                // 정렬이 "축을 못 찾았다"를 사용자에게 말할 수 있다(개발 의도 2번).
                db.execSQL("ALTER TABLE `character_list_presets` ADD COLUMN `sortDuelAxisCode` TEXT")

                Log.i(TAG, "Migration from version 50 to 51 completed successfully")
            }
        }

        private val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 51 to 52 — 대결 축의 프로필 필드(B-122)")

                // 칸 하나를 더하는 **순수 추가**다. 기존 축은 `[]`(프로필 없음)이 되어 종전과
                // 똑같이 동작한다 — 소급해서 필드를 이어 주지 않는 것은 v49→50과 같은 근거다:
                // 어느 필드가 그 축의 *알아보는 재료*였는지 앱이 알 길이 없고, 지어내면
                // 사용자가 정하지 않은 것을 정해 주는 것이 된다.
                //
                // **영향·산출과 한 칸에 합치지 않는 것**도 그때와 같은 근거다. 셋은 쓰임이
                // 갈리고(프로필은 보이되 예측에 안 들어간다), 한 칸에 담고 표식으로 가르면
                // 그 표식을 아는 자리가 코드 전체로 퍼진다.
                db.execSQL("ALTER TABLE `duel_axes` ADD COLUMN `profileFieldKeys` TEXT NOT NULL DEFAULT '[]'")

                Log.i(TAG, "Migration from version 51 to 52 completed successfully")
            }
        }

        private val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 52 to 53 — 전역 기본 필드 템플릿(B-119)")

                // **표 하나를 더하는 순수 추가다.** 기존 필드는 아무것도 달라지지 않는다 —
                // 연결 표식은 `field_definitions.config` 안의 키라(DefaultFieldRef) 필드 쪽
                // 스키마 변경이 없고, 표식이 없는 기존 필드는 그냥 *연결 없음*이다.
                //
                // 여기서 **템플릿을 하나도 만들지 않는 것**은 v49→50·v51→52와 같은 근거다:
                // 어느 필드가 "모든 세계관이 가져야 할 것"인지 앱이 알 길이 없고, 지어내면
                // 사용자가 정하지 않은 것을 전 세계관에 심는 셈이 된다. 승격은 사용자가 한다.
                //
                // 유니크 둘의 근거는 엔티티 KDoc에 있다 — `code`는 R-1의 안정 식별자이고,
                // `(entityType, key)`는 **같은 자리를 노리는 템플릿 둘이 어느 세계관에서든
                // 반드시 삽입에 실패**하므로 그 충돌을 만드는 순간에 막는 것이다.
                // ⚠️ 삼중따옴표 뒤에 `.trimIndent()`를 붙이지 말 것 — 하네스의 추출 정규식은
                // 여는 괄호와 삼중따옴표가 곧바로 닫히는 형태만 읽으므로, 붙이면 **이 문장이
                // 조용히 검사에서 빠진다**(다른 마이그레이션이 전부 이 형태인 이유).
                // SQLite는 들여쓰기를 신경 쓰지 않는다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `default_field_templates` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `key` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `config` TEXT NOT NULL,
                        `groupName` TEXT NOT NULL,
                        `displayOrder` INTEGER NOT NULL,
                        `isRequired` INTEGER NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `code` TEXT NOT NULL
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_default_field_templates_code` ON `default_field_templates` (`code`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_default_field_templates_entityType_key` ON `default_field_templates` (`entityType`, `key`)")

                Log.i(TAG, "Migration from version 52 to 53 completed successfully")
            }
        }

        private val MIGRATION_53_54 = object : Migration(53, 54) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 53 to 54 — 전역 필드의 무소속 구역(B-119 확장)")

                // **이것은 순수 추가가 아니라 표 재건이다** — 이 저장소의 첫 재건 마이그레이션
                // (2026.08.07 사용자 확정: "전역필드라면 세계관 소속이 없더라도 가지게").
                // `universeId`의 NOT NULL을 푸는 것인데 SQLite는 제약 변경을 못 하므로
                // 새 표를 짓고 옮긴다. 절차는 SQLite 공식 12단계 중 Room이 요구하는 핵심 —
                // 새 표 → 복사 → 옛 표 삭제 → 개명 → 색인 재생성. FK는 표 정의에 그대로 싣는다
                // (nullable 칼럼의 FK는 NULL을 통과시킨다 — 전역 구역이 그 통로다).
                //
                // ⚠️ 칼럼 목록을 SELECT *로 적지 않는 것은 일부러다 — 옛 표의 칼럼 순서에
                // 기대면, 어떤 이유로든 순서가 다른 기기에서 **값이 옆 칸으로 밀려 들어간다**
                // (조용한 오배정 — 이 마이그레이션에서 가장 나쁜 실패). 이름으로 짝을 박는다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `field_definitions_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `universeId` INTEGER,
                        `key` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `config` TEXT NOT NULL,
                        `groupName` TEXT NOT NULL,
                        `displayOrder` INTEGER NOT NULL,
                        `isRequired` INTEGER NOT NULL,
                        `entityType` TEXT NOT NULL,
                        FOREIGN KEY(`universeId`) REFERENCES `universes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("""
                    INSERT INTO `field_definitions_new`
                        (`id`, `universeId`, `key`, `name`, `type`, `config`, `groupName`, `displayOrder`, `isRequired`, `entityType`)
                    SELECT `id`, `universeId`, `key`, `name`, `type`, `config`, `groupName`, `displayOrder`, `isRequired`, `entityType`
                    FROM `field_definitions`
                """)
                db.execSQL("DROP TABLE `field_definitions`")
                db.execSQL("ALTER TABLE `field_definitions_new` RENAME TO `field_definitions`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_field_definitions_universeId` ON `field_definitions` (`universeId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_field_definitions_universeId_entityType_key` ON `field_definitions` (`universeId`, `entityType`, `key`)")

                // 전역 구역 첫 심기는 여기서 하지 않는다 — 템플릿 → 필드 변환(순서·config 정규화)은
                // `DefaultFieldPlan`이 단일 소스이고, SQL로 그 절반을 다시 쓰면 두 벌이 된다.
                // 다음 실행 시 저장소 계층이 심는다(DefaultFieldTemplateRepository.globalFields의
                // 멱등 폴백 — 몇 번 돌아도 같다).

                Log.i(TAG, "Migration from version 53 to 54 completed successfully")
            }
        }

        private val MIGRATION_54_55 = object : Migration(54, 55) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 54 to 55 — 대결 축의 후보 필터(B-168)")

                // 칸 하나를 더하는 **순수 추가**다. 기존 축은 NULL(필터 없음 = 세계관 전원이
                // 후보)이 되어 종전과 똑같이 동작한다 — 소급해서 필터를 지어 주지 않는 것은
                // v49→50과 같은 근거다.
                //
                // **NULL 허용에 기본값을 두지 않는 것이 요점이다.** 형제 칸 `sortDuelAxisCode`
                // (v50→51)와 같은 모양이고, `'{}'` 기본값을 박으면 휴지통 payload(Gson)가
                // 구버전 스냅샷을 되살릴 때의 null과 저장 형식이 갈려 두 표기가 공존한다 —
                // 해석기(`DuelCandidateFilter.parse`)가 null·빈 값·`{}`를 전부 *필터 없음*으로
                // 읽으므로 저장은 한 가지(null)로 둔다.
                db.execSQL("ALTER TABLE `duel_axes` ADD COLUMN `candidateFiltersJson` TEXT")

                Log.i(TAG, "Migration from version 54 to 55 completed successfully")
            }
        }

        private val MIGRATION_55_56 = object : Migration(55, 56) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 55 to 56 — 대결 기준 축(B-104 ⓑ·ⓒ)")

                // 칸 하나를 더하는 **순수 추가**다. 기존 축은 0(기준 아님)이 되어 종전과
                // 똑같이 동작한다 — 대표 추첨은 균등 그대로이고 걸러낼 후보는 아무것도
                // 제안하지 않는다. **소급해서 아무 축이나 기준으로 세우지 않는 것**이 요점이다:
                // 이 값은 대표 그림을 좌우하므로, 앱이 골라 주면 사용자가 지정한 적 없는
                // 기준으로 그림이 바뀐다(개발 의도 3번 — 쓸모는 사용자가 가린다).
                //
                // **형제 칸들과 달리 NOT NULL + 기본값 0이다.** 여기서 NULL을 허용하면
                // *"기준 아님"*의 표기가 NULL과 0 둘이 되는데, 이 칸은 스위치라 중간 상태가
                // 없다(`candidateFiltersJson`이 nullable인 것은 *없는 열*과 *빈 필터*를 갈라야
                // 했기 때문이고, 여기는 가를 것이 없다). 휴지통 payload(Gson)가 구버전
                // 스냅샷을 되살릴 때도 Boolean 칸은 false로 채워져 같은 뜻이 된다(R-2).
                db.execSQL("ALTER TABLE `duel_axes` ADD COLUMN `isBasisAxis` INTEGER NOT NULL DEFAULT 0")

                Log.i(TAG, "Migration from version 55 to 56 completed successfully")
            }
        }

        private val MIGRATION_56_57 = object : Migration(56, 57) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 56 to 57 — 캐릭터 명대사")

                // **표 하나를 새로 세우는 순수 추가**다. 옛 기기에는 명대사가 하나도 없고,
                // 명대사를 읽는 자리는 전부 *"없으면 그 줄이 빠진다"*로 서 있어(생일 모달의
                // 대사 줄 · 대결 카드의 `sys:quote`) 갱신 직후 화면이 어제와 같다.
                //
                // **`code`에 유니크를 거는 것은 엑셀 왕복 때문이다** — 사람이 대사 글자를
                // 고쳐도 같은 행임을 잇는 기준이 이 칸이고(상태 변화·관계와 같은 규약),
                // 유니크가 없으면 같은 파일을 두 번 들이는 것만으로 대사가 두 벌이 된다.
                // nullable이라 SQLite가 NULL끼리는 서로 다르게 보는데, 그것이 맞다:
                // 코드 없는 옛 스냅샷 행이 서로를 막으면 안 된다(R-57 — 유일성을 실제로
                // 지키는 것은 코드가 있는 행뿐이고, 없는 행은 자연키로 잇는다).
                //
                // 전역키 보증(character_quotes.code): 코드가 있는 행의 유일성은 이 색인이
                // 지키고, 코드가 빈 행은 `ImportIdentityIndexes`의 자연키가 잇는다.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `character_quotes` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`characterId` INTEGER NOT NULL, " +
                        "`text` TEXT NOT NULL, " +
                        "`occasionKey` TEXT NOT NULL, " +
                        "`note` TEXT NOT NULL, " +
                        "`sortOrder` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`code` TEXT, " +
                        "FOREIGN KEY(`characterId`) REFERENCES `characters`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_character_quotes_characterId` " +
                        "ON `character_quotes` (`characterId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_character_quotes_occasionKey` " +
                        "ON `character_quotes` (`occasionKey`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_character_quotes_code` " +
                        "ON `character_quotes` (`code`)"
                )

                Log.i(TAG, "Migration from version 56 to 57 completed successfully")
            }
        }

        private val MIGRATION_57_58 = object : Migration(57, 58) {
            override fun migrate(db: SupportSQLiteDatabase) {
                Log.i(TAG, "Migrating database from version 57 to 58 — faction_relationships 안정 식별자(code)")

                // **형제가 v42에 받은 칸을 이 표만 못 받고 있었다.** 세력 관계의 자연키는
                // (세력1, 세력2, 관계 유형)이라 엑셀에서 유형을 고치면 rename인지 신규인지
                // 구별할 수 없었고, 가져오기는 새 관계를 만들며 옛 관계를 그대로 남겼다 —
                // 한 쌍이 두 줄이 된다(사용자 파일에 이미 그 모양이 있었다).
                //
                // 절차는 `MIGRATION_41_42`(character_relationships)와 **글자 그대로 같다**:
                // 칼럼 존재 확인 → 추가 → 전 행 백필 → 유니크 인덱스. 백필이 먼저라 유니크
                // 충돌이 불가능하고, nullable TEXT라 `DEFAULT` 절 없는 ALTER TABLE 결과가
                // 엔티티 선언(`code: String?`)과 정확히 맞는다.
                //
                // 존재 확인을 먼저 하는 이유도 그쪽과 같다 — 중간 빌드를 거친 기기에서 이미
                // 칼럼이 있으면 ALTER TABLE이 "duplicate column name"으로 실패해, 파괴적
                // 폴백을 쓰지 않는 이 앱에서는 **시작 시마다 기동 불가**로 나타난다.
                val hasCode = db.query("PRAGMA table_info(`faction_relationships`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    var found = false
                    while (c.moveToNext()) {
                        if (c.getString(nameIdx) == "code") { found = true; break }
                    }
                    found
                }
                if (!hasCode) {
                    db.execSQL("ALTER TABLE `faction_relationships` ADD COLUMN `code` TEXT")
                }
                // 읽기와 쓰기를 겹치지 않게 가른다 — 사유는 MIGRATION_34_35의 같은 자리에 있다.
                // 이 표는 세력 수의 제곱에 붙지만 세력은 캐릭터보다 훨씬 적어, 셋 중 가장 작다.
                val ids = ArrayList<Long>()
                db.query("SELECT id FROM `faction_relationships` WHERE code IS NULL").use { c ->
                    while (c.moveToNext()) ids.add(c.getLong(0))
                }
                for (id in ids) {
                    db.execSQL(
                        "UPDATE `faction_relationships` SET code = ? WHERE id = ?",
                        arrayOf(generateEntityCode(), id)
                    )
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_faction_relationships_code` ON `faction_relationships`(`code`)")

                Log.i(TAG, "Migration from version 57 to 58 completed successfully")
            }
        }

        /**
         * 이 DB가 아는 마이그레이션 **전부** — 앱과 시험이 **같은 목록**을 본다 (B-9).
         *
         * 종전에는 `addMigrations(...)` 인자에만 있어서, 마이그레이션을 하나 만들고
         * **거기 등재하는 것을 잊어도 아무것도 알려 주지 않았다** — 증상은 그 버전에서
         * 앱이 죽는 것이고, 그때는 이미 사용자 기기다. 목록을 밖으로 빼면
         * `AppDatabaseMigrationTest`가 실제 Room으로 그 사슬을 끝까지 밟아 본다.
         *
         * **시험이 같은 목록을 쓰는 것이 요점이다.** 시험이 자기 목록을 따로 들면
         * 두 벌이 되고, 빠뜨린 쪽이 어느 쪽인지 아무도 모르게 된다.
         */
        private val MIGRATION_58_59 = object : Migration(58, 59) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `natural_batch_operations` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `operationKey` TEXT NOT NULL, `executionId` TEXT NOT NULL,
                    `sessionId` TEXT NOT NULL, `scopeRevision` INTEGER NOT NULL,
                    `inputRevision` INTEGER NOT NULL, `operationId` TEXT NOT NULL,
                    `characterId` INTEGER NOT NULL, `characterNovelId` INTEGER,
                    `fieldId` INTEGER NOT NULL, `fieldUniverseId` INTEGER,
                    `fieldKey` TEXT NOT NULL, `fieldType` TEXT NOT NULL,
                    `fieldConfig` TEXT NOT NULL,
                    `undone` INTEGER NOT NULL, `appliedAt` INTEGER NOT NULL)""")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_natural_batch_operations_operationKey` ON `natural_batch_operations` (`operationKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_natural_batch_operations_executionId` ON `natural_batch_operations` (`executionId`)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `natural_batch_row_changes` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `operationKey` TEXT NOT NULL, `rowKind` TEXT NOT NULL,
                    `rowId` INTEGER NOT NULL, `beforeJson` TEXT, `afterJson` TEXT,
                    FOREIGN KEY(`operationKey`) REFERENCES `natural_batch_operations`(`operationKey`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_natural_batch_row_changes_operationKey` ON `natural_batch_row_changes` (`operationKey`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_natural_batch_row_changes_operationKey_rowKind_rowId` ON `natural_batch_row_changes` (`operationKey`, `rowKind`, `rowId`)")
            }
        }

        /** Preserve both the existing field journal and its children while allowing non-field records. */
        private val MIGRATION_59_60 = object : Migration(59, 60) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TEMP TABLE natural_batch_changes_copy AS SELECT * FROM natural_batch_row_changes")
                db.execSQL("DROP TABLE natural_batch_row_changes")
                db.execSQL("""CREATE TABLE `natural_batch_operations_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `operationKey` TEXT NOT NULL, `executionId` TEXT NOT NULL,
                    `sessionId` TEXT NOT NULL, `scopeRevision` INTEGER NOT NULL,
                    `inputRevision` INTEGER NOT NULL, `operationId` TEXT NOT NULL,
                    `characterId` INTEGER NOT NULL, `characterNovelId` INTEGER,
                    `fieldId` INTEGER, `fieldUniverseId` INTEGER,
                    `fieldKey` TEXT NOT NULL, `fieldType` TEXT NOT NULL, `fieldConfig` TEXT NOT NULL,
                    `undone` INTEGER NOT NULL, `appliedAt` INTEGER NOT NULL,
                    `entityKind` TEXT NOT NULL DEFAULT 'field', `guardJson` TEXT)""")
                db.execSQL("""INSERT INTO natural_batch_operations_new
                    (id, operationKey, executionId, sessionId, scopeRevision, inputRevision, operationId,
                     characterId, characterNovelId, fieldId, fieldUniverseId, fieldKey, fieldType, fieldConfig, undone, appliedAt)
                    SELECT id, operationKey, executionId, sessionId, scopeRevision, inputRevision, operationId,
                     characterId, characterNovelId, fieldId, fieldUniverseId, fieldKey, fieldType, fieldConfig, undone, appliedAt
                    FROM natural_batch_operations""")
                db.execSQL("DROP TABLE natural_batch_operations")
                db.execSQL("ALTER TABLE natural_batch_operations_new RENAME TO natural_batch_operations")
                db.execSQL("CREATE UNIQUE INDEX `index_natural_batch_operations_operationKey` ON `natural_batch_operations` (`operationKey`)")
                db.execSQL("CREATE INDEX `index_natural_batch_operations_executionId` ON `natural_batch_operations` (`executionId`)")
                db.execSQL("""CREATE TABLE `natural_batch_row_changes` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `operationKey` TEXT NOT NULL, `rowKind` TEXT NOT NULL,
                    `rowId` INTEGER NOT NULL, `beforeJson` TEXT, `afterJson` TEXT,
                    FOREIGN KEY(`operationKey`) REFERENCES `natural_batch_operations`(`operationKey`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO natural_batch_row_changes SELECT * FROM natural_batch_changes_copy")
                db.execSQL("DROP TABLE natural_batch_changes_copy")
                db.execSQL("CREATE INDEX `index_natural_batch_row_changes_operationKey` ON `natural_batch_row_changes` (`operationKey`)")
                db.execSQL("CREATE UNIQUE INDEX `index_natural_batch_row_changes_operationKey_rowKind_rowId` ON `natural_batch_row_changes` (`operationKey`, `rowKind`, `rowId`)")
            }
        }

        /**
         * **양방향 관계 호칭** (2026.11.29 사용자 요청) — 관계 한 행에 *말하는 쪽마다* 호칭 한 칸.
         *
         * 두 열은 nullable이라 `ALTER TABLE ADD COLUMN` 두 줄로 끝난다(그 nullable이 규약인
         * 이유는 [com.novelcharacter.app.data.model.CharacterRelationship.labelFrom1]의 KDoc —
         * R-2). 기존 행은 null로 남고, 그것이 *호칭이 없다*는 뜻이다. 인덱스는 건드리지 않는다 —
         * 이 두 칸은 자연키도 참조도 아니다.
         */
        private val MIGRATION_60_61 = object : Migration(60, 61) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `character_relationships` ADD COLUMN `labelFrom1` TEXT")
                db.execSQL("ALTER TABLE `character_relationships` ADD COLUMN `labelFrom2` TEXT")
            }
        }

        /**
         * **말에 색 짝짓기** (2026.12.05 사용자 요청) — 값 라이브러리 엔트리에 사용자가 정한 색 한 칸.
         *
         * nullable 열 하나라 `ALTER TABLE ADD COLUMN` 한 줄로 끝난다. 기존 행은 null로 남고 그것이
         * *색을 정하지 않았다*는 뜻이다([com.novelcharacter.app.data.model.FieldValueEntry.colorCode]).
         * 자연키도 참조도 아니라 인덱스는 건드리지 않는다.
         */
        private val MIGRATION_61_62 = object : Migration(61, 62) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `field_value_entries` ADD COLUMN `colorCode` TEXT")
            }
        }

        private val MIGRATION_72_73 = object : Migration(72, 73) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 되돌리기 자료는 이 판부터 남긴다. 종전 기록은 작업 전 상태를 알 수 없어 목록에 올리지 않는다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_operations (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, characterId INTEGER NOT NULL, kind TEXT NOT NULL,
                        changes TEXT NOT NULL, undone INTEGER NOT NULL, appliedAt INTEGER NOT NULL,
                        FOREIGN KEY(characterId) REFERENCES characters(id) ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_operations_characterId ON temporal_operations (characterId)")
            }
        }

        private val MIGRATION_71_72 = object : Migration(71, 72) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 날짜가 같다는 이유로 기존 기록을 사건에 묶지 않는다. 연결은 사용자가 고를 때 생긴다.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_event_bases (
                        basisCode TEXT NOT NULL PRIMARY KEY, eventId INTEGER, eventCode TEXT NOT NULL, deletionSnapshotId INTEGER,
                        FOREIGN KEY(basisCode) REFERENCES temporal_bases(code) ON DELETE CASCADE,
                        FOREIGN KEY(eventId) REFERENCES timeline_events(id) ON DELETE SET NULL,
                        FOREIGN KEY(deletionSnapshotId) REFERENCES trash_snapshots(id) ON DELETE SET NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_temporal_event_bases_eventId ON temporal_event_bases (eventId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_event_bases_deletionSnapshotId ON temporal_event_bases (deletionSnapshotId)")
            }
        }

        private val MIGRATION_70_71 = object : Migration(70, 71) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 종전에는 관련 인물 전원이 당사자였다. 날짜로 확인되는 인물만 당사자로 옮기고 나머지는 미정으로 둔다.
                db.execSQL("ALTER TABLE timeline_character_cross_ref ADD COLUMN isSubject INTEGER")
                db.execSQL("""
                    UPDATE timeline_character_cross_ref SET isSubject = 1
                    WHERE EXISTS (
                        SELECT 1 FROM timeline_events e INNER JOIN character_state_changes s
                            ON s.characterId = timeline_character_cross_ref.characterId
                            AND s.fieldKey = CASE e.eventType WHEN 'birth' THEN '__birth' ELSE '__death' END
                        WHERE e.id = timeline_character_cross_ref.eventId AND e.eventType IN ('birth', 'death')
                            AND s.year = e.year AND (s.month IS NULL OR e.month IS NULL OR s.month = e.month)
                            AND (s.day IS NULL OR e.day IS NULL OR s.day = e.day)
                    )
                """.trimIndent())
            }
        }

        private val MIGRATION_69_70 = object : Migration(69, 70) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // No item follows its records until the author turns that on.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_profile_links (
                        characterId INTEGER NOT NULL, subject TEXT NOT NULL, aspect TEXT NOT NULL,
                        fieldDefinitionId INTEGER, applied TEXT NOT NULL, PRIMARY KEY(characterId, subject),
                        FOREIGN KEY(characterId) REFERENCES characters(id) ON DELETE CASCADE,
                        FOREIGN KEY(fieldDefinitionId) REFERENCES field_definitions(id) ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_profile_links_fieldDefinitionId ON temporal_profile_links(fieldDefinitionId)")
                db.execSQL("ALTER TABLE temporal_trash_references ADD COLUMN profileApplied TEXT")
            }
        }

        private val MIGRATION_68_69 = object : Migration(68, 69) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Every earlier record describes a field.
                db.execSQL("ALTER TABLE temporal_attribute_records ADD COLUMN aspect TEXT NOT NULL DEFAULT 'FIELD'")
            }
        }

        private val MIGRATION_67_68 = object : Migration(67, 68) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_event_references (
                        recordCode TEXT NOT NULL PRIMARY KEY, eventId INTEGER, eventCode TEXT NOT NULL, deletionSnapshotId INTEGER,
                        FOREIGN KEY(recordCode) REFERENCES temporal_attribute_records(code) ON DELETE CASCADE,
                        FOREIGN KEY(eventId) REFERENCES timeline_events(id) ON DELETE SET NULL,
                        FOREIGN KEY(deletionSnapshotId) REFERENCES trash_snapshots(id) ON DELETE SET NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_event_references_eventId ON temporal_event_references (eventId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_event_references_deletionSnapshotId ON temporal_event_references (deletionSnapshotId)")
            }
        }

        private val MIGRATION_66_67 = object : Migration(66, 67) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_novel_calendars (
                        novelId INTEGER NOT NULL PRIMARY KEY, calendarCode TEXT, revision INTEGER NOT NULL,
                        FOREIGN KEY(novelId) REFERENCES novels(id) ON DELETE CASCADE,
                        FOREIGN KEY(calendarCode) REFERENCES temporal_calendars(code)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_novel_calendars_calendarCode ON temporal_novel_calendars (calendarCode)")
            }
        }

        private val MIGRATION_65_66 = object : Migration(65, 66) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_trash_references (
                        snapshotId INTEGER NOT NULL, recordCode TEXT NOT NULL, revision INTEGER NOT NULL,
                        oldFieldId INTEGER, PRIMARY KEY(snapshotId, recordCode),
                        FOREIGN KEY(snapshotId) REFERENCES trash_snapshots(id) ON DELETE CASCADE,
                        FOREIGN KEY(recordCode) REFERENCES temporal_attribute_records(code) ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_trash_references_recordCode ON temporal_trash_references (recordCode)")
            }
        }

        private val MIGRATION_64_65 = object : Migration(64, 65) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Pass existing rows through unchanged. Only explicitly authored records use the new tables.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_calendars (
                        code TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_bases (
                        code TEXT NOT NULL PRIMARY KEY, calendarCode TEXT,
                        kind TEXT NOT NULL, year INTEGER, month INTEGER, day INTEGER, periodKey TEXT,
                        revision INTEGER NOT NULL,
                        FOREIGN KEY(calendarCode) REFERENCES temporal_calendars(code)
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_temporal_bases_calendarCode_periodKey ON temporal_bases (calendarCode, periodKey)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_order_links (
                        code TEXT NOT NULL PRIMARY KEY, earlierBasisCode TEXT NOT NULL, earlierPhase TEXT NOT NULL,
                        laterBasisCode TEXT NOT NULL, laterPhase TEXT NOT NULL, revision INTEGER NOT NULL,
                        withdrawn INTEGER NOT NULL,
                        FOREIGN KEY(earlierBasisCode) REFERENCES temporal_bases(code),
                        FOREIGN KEY(laterBasisCode) REFERENCES temporal_bases(code)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_order_links_earlierBasisCode ON temporal_order_links (earlierBasisCode)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_order_links_laterBasisCode ON temporal_order_links (laterBasisCode)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS temporal_attribute_records (
                        code TEXT NOT NULL PRIMARY KEY, characterId INTEGER, characterCode TEXT NOT NULL,
                        fieldDefinitionId INTEGER, fieldKeyAtCreation TEXT NOT NULL, fieldUniverseCode TEXT,
                        basisCode TEXT NOT NULL, phase TEXT NOT NULL, kind TEXT NOT NULL, valueKind TEXT NOT NULL,
                        rawText TEXT, note TEXT NOT NULL, revision INTEGER NOT NULL, withdrawn INTEGER NOT NULL,
                        FOREIGN KEY(characterId) REFERENCES characters(id) ON DELETE SET NULL,
                        FOREIGN KEY(fieldDefinitionId) REFERENCES field_definitions(id) ON DELETE SET NULL,
                        FOREIGN KEY(basisCode) REFERENCES temporal_bases(code)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_attribute_records_characterId_fieldDefinitionId_withdrawn ON temporal_attribute_records (characterId, fieldDefinitionId, withdrawn)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_attribute_records_fieldDefinitionId ON temporal_attribute_records (fieldDefinitionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_temporal_attribute_records_basisCode ON temporal_attribute_records (basisCode)")
            }
        }

        /**
         * 자동 색 기억(설계 docs/color_name_memory_design_2026-12.md 2장) — 색 사전이 말에 처음 답한 색.
         * 새 표 하나뿐이다. 채우기는 앱이 켜질 때 저장된 색상 값을 훑어 한다(3장) — SQL로는 사전을 읽을 수 없다.
         */
        private val MIGRATION_63_64 = object : Migration(63, 64) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `color_name_memory` (`wordKey` TEXT NOT NULL, `word` TEXT NOT NULL, " +
                        "`colorCode` TEXT NOT NULL, `source` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`wordKey`))"
                )
            }
        }

        /**
         * 주인의 색. 캐릭터·작품·사건마다 한 색상 필드의 한 칸·한 말에 붙인 색.
         * 주인과 필드 FK는 CASCADE이며 기존 행은 바꾸지 않는다.
         */
        private val MIGRATION_62_63 = object : Migration(62, 63) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for ((table, owner, parent) in listOf(
                    Triple("character_color_overrides", "characterId", "characters"),
                    Triple("novel_color_overrides", "novelId", "novels"),
                    Triple("event_color_overrides", "eventId", "timeline_events")
                )) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `$table` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`$owner` INTEGER NOT NULL, `fieldDefinitionId` INTEGER NOT NULL, `slot` TEXT NOT NULL, " +
                            "`wordKey` TEXT NOT NULL, `word` TEXT NOT NULL, `colorCode` TEXT NOT NULL, " +
                            "`updatedAt` INTEGER NOT NULL, " +
                            "FOREIGN KEY(`$owner`) REFERENCES `$parent`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                            "FOREIGN KEY(`fieldDefinitionId`) REFERENCES `field_definitions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_${table}_fieldDefinitionId` ON `$table` (`fieldDefinitionId`)")
                    db.execSQL(
                        "CREATE UNIQUE INDEX IF NOT EXISTS `index_${table}_${owner}_fieldDefinitionId_slot_wordKey` " +
                            "ON `$table` (`$owner`, `fieldDefinitionId`, `slot`, `wordKey`)"
                    )
                }
            }
        }

        @JvmField
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30,
            MIGRATION_30_31,
            MIGRATION_31_32,
            MIGRATION_32_33,
            MIGRATION_33_34,
            MIGRATION_34_35,
            MIGRATION_35_36,
            MIGRATION_36_37,
            MIGRATION_37_38,
            MIGRATION_38_39,
            MIGRATION_39_40,
            MIGRATION_40_41,
            MIGRATION_41_42,
            MIGRATION_42_43,
            MIGRATION_43_44,
            MIGRATION_44_45,
            MIGRATION_45_46,
            MIGRATION_46_47,
            MIGRATION_47_48,
            MIGRATION_48_49,
            MIGRATION_49_50,
            MIGRATION_50_51,
            MIGRATION_51_52,
            MIGRATION_52_53,
            MIGRATION_53_54,
            MIGRATION_54_55,
            MIGRATION_55_56,
            MIGRATION_56_57,
            MIGRATION_57_58,
            MIGRATION_58_59,
            MIGRATION_59_60,
            MIGRATION_60_61,
            MIGRATION_61_62,
            MIGRATION_62_63,
            MIGRATION_63_64,
            MIGRATION_64_65,
            MIGRATION_65_66,
            MIGRATION_66_67,
            MIGRATION_67_68,
            MIGRATION_68_69,
            MIGRATION_69_70, MIGRATION_70_71, MIGRATION_71_72, MIGRATION_72_73
        )

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "novel_character_database"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .addCallback(SeedCallback(context.applicationContext))
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
