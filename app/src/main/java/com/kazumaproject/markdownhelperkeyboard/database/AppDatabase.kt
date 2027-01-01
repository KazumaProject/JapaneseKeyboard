package com.kazumaproject.markdownhelperkeyboard.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.kazumaproject.data.clicked_symbol.ClickedSymbol
import com.kazumaproject.markdownhelperkeyboard.candidate_order.database.CandidateOrderOverrideDao
import com.kazumaproject.markdownhelperkeyboard.candidate_order.database.CandidateOrderOverrideEntity
import com.kazumaproject.markdownhelperkeyboard.clicked_symbol.database.ClickedSymbolDao
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryDao
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemTypeConverter
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardInputModeState
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CircularFlickMapping
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FlickMapping
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyDefinition
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.LongPressFlickMapping
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.SpacerDefinition
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.TfbiFlickDirectionConverter
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.TwoStepFlickMapping
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.TwoStepLongPressMappingEntity
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.database.KeyboardLayoutDao
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.MapTypeConverter
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapDao
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity
import com.kazumaproject.markdownhelperkeyboard.delete_key_flick.database.DeleteKeyFlickDeleteTarget
import com.kazumaproject.markdownhelperkeyboard.delete_key_flick.database.DeleteKeyFlickDeleteTargetDao
import com.kazumaproject.markdownhelperkeyboard.gemma.database.GemmaPromptTemplate
import com.kazumaproject.markdownhelperkeyboard.gemma.database.GemmaPromptTemplateDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEventSeqMeta
import com.kazumaproject.markdownhelperkeyboard.ngram_rule.database.NgramRuleDao
import com.kazumaproject.markdownhelperkeyboard.ngram_rule.database.NgramRuleEntity
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordDao
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchModeConverter
import com.kazumaproject.markdownhelperkeyboard.physical_keyboard.shortcut.database.PhysicalKeyboardShortcutDao
import com.kazumaproject.markdownhelperkeyboard.physical_keyboard.shortcut.database.PhysicalKeyboardShortcutItem
import com.kazumaproject.markdownhelperkeyboard.short_cut.data.ShortcutItem
import com.kazumaproject.markdownhelperkeyboard.short_cut.database.ShortcutDao
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.database.SumireSpecialKeyActionOverrideDao
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.database.SumireSpecialKeyActionOverrideEntity
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.database.SumireSpecialKeyPlacementOverrideDao
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.database.SumireSpecialKeyPlacementOverrideEntity
import com.kazumaproject.markdownhelperkeyboard.system_user_dictionary.database.SystemUserDictionaryDao
import com.kazumaproject.markdownhelperkeyboard.system_user_dictionary.database.SystemUserDictionaryEntry
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacro
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacroDao
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplateDao
import com.kazumaproject.markdownhelperkeyboard.zeroquery.custom.CustomZeroQueryDao
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRule
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRuleDao
import com.kazumaproject.markdownhelperkeyboard.zeroquery.custom.CustomZeroQueryEntry

@Database(
    entities = [
        LearnEntity::class,
        LearnEventSeqMeta::class,
        LearnBigramEntity::class,
        ClickedSymbol::class,
        UserWord::class,
        CustomKeyboardLayout::class,
        CustomKeyboardInputModeState::class,
        KeyDefinition::class,
        FlickMapping::class,
        CircularFlickMapping::class,
        TwoStepFlickMapping::class,
        LongPressFlickMapping::class,
        TwoStepLongPressMappingEntity::class,
        UserTemplate::class,
        ClipboardHistoryItem::class,
        RomajiMapEntity::class,
        NgWord::class,
        ShortcutItem::class,
        SystemUserDictionaryEntry::class,
        NgramRuleEntity::class,
        GemmaPromptTemplate::class,
        DeleteKeyFlickDeleteTarget::class,
        PhysicalKeyboardShortcutItem::class,
        SpacerDefinition::class,
        CandidateOrderOverrideEntity::class,
        SumireSpecialKeyActionOverrideEntity::class,
        SumireSpecialKeyPlacementOverrideEntity::class,
        CustomZeroQueryEntry::class,
        TextMacro::class,
        RomajiEnglishBoundaryRule::class,
    ],
    version = 59,
    exportSchema = false
)
@TypeConverters(
    ItemTypeConverter::class,
    MapTypeConverter::class,
    TfbiFlickDirectionConverter::class,
    NgWordMatchModeConverter::class,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun learnDao(): LearnDao
    abstract fun learnBigramDao(): LearnBigramDao
    abstract fun clickedSymbolDao(): ClickedSymbolDao
    abstract fun userWordDao(): UserWordDao
    abstract fun keyboardLayoutDao(): KeyboardLayoutDao
    abstract fun userTemplateDao(): UserTemplateDao
    abstract fun clipboardHistoryDao(): ClipboardHistoryDao
    abstract fun romajiMapDao(): RomajiMapDao
    abstract fun ngWordDao(): NgWordDao
    abstract fun shortcutDao(): ShortcutDao
    abstract fun systemUserDictionaryDao(): SystemUserDictionaryDao
    abstract fun ngramRuleDao(): NgramRuleDao
    abstract fun gemmaPromptTemplateDao(): GemmaPromptTemplateDao
    abstract fun deleteKeyFlickDeleteTargetDao(): DeleteKeyFlickDeleteTargetDao
    abstract fun physicalKeyboardShortcutDao(): PhysicalKeyboardShortcutDao
    abstract fun candidateOrderOverrideDao(): CandidateOrderOverrideDao
    abstract fun sumireSpecialKeyActionOverrideDao(): SumireSpecialKeyActionOverrideDao
    abstract fun sumireSpecialKeyPlacementOverrideDao(): SumireSpecialKeyPlacementOverrideDao
    abstract fun customZeroQueryDao(): CustomZeroQueryDao
    abstract fun textMacroDao(): TextMacroDao
    abstract fun romajiEnglishBoundaryRuleDao(): RomajiEnglishBoundaryRuleDao

    companion object {
        val MIGRATION_58_59 = object : Migration(58, 59) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `romaji_english_boundary_rule` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `word` TEXT NOT NULL,
                        `targetLang` TEXT NOT NULL,
                        `strength` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `softDelta` REAL NOT NULL,
                        `canonicalDisplay` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_romaji_english_boundary_rule_word` ON `romaji_english_boundary_rule` (`word`)"
                )
            }
        }

        val MIGRATION_57_58 = object : Migration(57, 58) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custom_keyboard_input_modes` (
                        `ownerLayoutId` INTEGER NOT NULL,
                        `lastRomajiMode` INTEGER,
                        `lastDirectMode` INTEGER,
                        PRIMARY KEY(`ownerLayoutId`),
                        FOREIGN KEY(`ownerLayoutId`) REFERENCES `keyboard_layouts`(`layoutId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_56_57 = object : Migration(56, 57) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `keyboard_layouts` ADD COLUMN `romajiMapId` INTEGER")
            }
        }

        val MIGRATION_55_56 = object : Migration(55, 56) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `learn_event_seq_meta` (
                        `id` INTEGER NOT NULL,
                        `lastEventSeq` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `learn_event_seq_meta` (`id`, `lastEventSeq`)
                    SELECT 1, COALESCE(MAX(`lastUsedEventSeq`), 0) FROM `learn_table`
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_54_55 = object : Migration(54, 55) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `lastUsedEventSeq` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_53_54 = object : Migration(53, 54) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `learn_bigram_table` (
                        `prevOut` TEXT NOT NULL,
                        `nextInput` TEXT NOT NULL,
                        `nextOut` TEXT NOT NULL,
                        `usageCount` INTEGER NOT NULL,
                        `lastUsedAt` INTEGER NOT NULL,
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_learn_bigram_table_prevOut_nextInput_nextOut` ON `learn_bigram_table` (`prevOut`, `nextInput`, `nextOut`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_learn_bigram_table_prevOut_lastUsedAt` ON `learn_bigram_table` (`prevOut`, `lastUsedAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_learn_bigram_table_prevOut_nextInput` ON `learn_bigram_table` (`prevOut`, `nextInput`)"
                )
            }
        }

        val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `baseScore` INTEGER NOT NULL DEFAULT 4500")
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `explicitCount` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `penaltyCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `isManualScore` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE `learn_table`
                    SET `baseScore` = CASE
                            WHEN `score` < 2500 THEN 4500
                            WHEN `score` > 7500 THEN 7500
                            ELSE `score`
                        END,
                        `explicitCount` = CASE
                            WHEN `usageCount` > 1 THEN `usageCount`
                            ELSE 1
                        END
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `longPressAction` TEXT")
            }
        }

        val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Rebuild for SQLite versions before DROP COLUMN (Android 7+).
                // Dropping the parent cascades, so preserve all five mapping tables first.
                val mappingTables = listOf("flick_mappings", "circular_flick_mappings",
                    "two_step_flick_mappings", "long_press_flick_mappings", "two_step_long_press_mappings")
                mappingTables.forEach { table ->
                    db.execSQL("CREATE TEMP TABLE `backup_$table` AS SELECT * FROM `$table`")
                }
                val columns = mutableListOf<String>()
                val definitions = mutableListOf<String>()
                db.query("PRAGMA table_info(`key_definitions`)").use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1)
                        if (name == "hierarchicalFlickJson") continue
                        columns += "`$name`"
                        definitions += buildString {
                            append("`$name` ${cursor.getString(2)}")
                            if (cursor.getInt(5) != 0) append(" PRIMARY KEY AUTOINCREMENT")
                            if (cursor.getInt(3) != 0) append(" NOT NULL")
                            if (!cursor.isNull(4)) append(" DEFAULT ${cursor.getString(4)}")
                        }
                    }
                }
                definitions += "`popupMapConfigJson` TEXT"
                definitions += "FOREIGN KEY(`ownerLayoutId`) REFERENCES `keyboard_layouts`(`layoutId`) ON DELETE CASCADE ON UPDATE NO ACTION"
                db.execSQL("CREATE TABLE `key_definitions_new` (${definitions.joinToString()})")
                db.execSQL("INSERT INTO `key_definitions_new` (${columns.joinToString()}) SELECT ${columns.joinToString()} FROM `key_definitions`")
                db.execSQL("UPDATE `key_definitions_new` SET `keyType` = 'NORMAL' WHERE `keyType` = 'HIERARCHICAL_FLICK'")
                db.execSQL("DROP TABLE `key_definitions`")
                db.execSQL("ALTER TABLE `key_definitions_new` RENAME TO `key_definitions`")
                db.execSQL("CREATE INDEX `index_key_definitions_ownerLayoutId` ON `key_definitions` (`ownerLayoutId`)")
                mappingTables.forEach { table ->
                    db.execSQL("INSERT OR REPLACE INTO `$table` SELECT * FROM `backup_$table`")
                    db.execSQL("DROP TABLE `backup_$table`")
                }
            }
        }

        val MIGRATION_49_50 = object : Migration(49, 50) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `qwertyConfigJson` TEXT")
            }
        }


        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clicked_symbol_history` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `mode` TEXT NOT NULL,
                      `symbol` TEXT NOT NULL,
                      `timestamp` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_word` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `word` TEXT NOT NULL,
                      `reading` TEXT NOT NULL,
                      `posIndex` INTEGER NOT NULL,
                      `posScore` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * The new migration from version 3 to 4.
         * This migration adds an index to the `reading` column of the `user_word` table
         * to significantly improve query performance for prefix searches.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_word_reading` ON `user_word`(`reading`)")
            }
        }

        /**
         * バージョン4から5へのマイグレーション。
         * ユーザーによるキーボードレイアウトのカスタマイズ機能をサポートするため、
         * 3つの新しいテーブル (keyboard_layouts, key_definitions, flick_mappings) を追加します。
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `keyboard_layouts` (
                        `layoutId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, 
                        `name` TEXT NOT NULL, 
                        `columnCount` INTEGER NOT NULL, 
                        `rowCount` INTEGER NOT NULL, 
                        `createdAt` INTEGER NOT NULL
                    )
                """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `key_definitions` (
                        `keyId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, 
                        `ownerLayoutId` INTEGER NOT NULL, 
                        `label` TEXT NOT NULL, 
                        `row` INTEGER NOT NULL, 
                        `column` INTEGER NOT NULL, 
                        `rowSpan` INTEGER NOT NULL, 
                        `colSpan` INTEGER NOT NULL, 
                        `keyType` TEXT NOT NULL, 
                        `isSpecialKey` INTEGER NOT NULL, 
                        `drawableResId` INTEGER, 
                        `keyIdentifier` TEXT NOT NULL, 
                        FOREIGN KEY(`ownerLayoutId`) REFERENCES `keyboard_layouts`(`layoutId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_key_definitions_ownerLayoutId` ON `key_definitions`(`ownerLayoutId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `flick_mappings` (
                        `ownerKeyId` INTEGER NOT NULL, 
                        `stateIndex` INTEGER NOT NULL, 
                        `flickDirection` TEXT NOT NULL, 
                        `actionType` TEXT NOT NULL, 
                        `actionValue` TEXT, 
                        PRIMARY KEY(`ownerKeyId`, `stateIndex`, `flickDirection`), 
                        FOREIGN KEY(`ownerKeyId`) REFERENCES `key_definitions`(`keyId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                """.trimIndent()
                )
            }
        }

        /**
         * バージョン5から6へのマイグレーション。
         * key_definitions テーブルに action 列を追加します。
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `action` TEXT")
            }
        }

        /**
         * バージョン6から7へのマイグレーション。
         * 定型文機能をサポートするため、user_template テーブルを追加します。
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_template` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `word` TEXT NOT NULL,
                      `reading` TEXT NOT NULL,
                      `posIndex` INTEGER NOT NULL,
                      `posScore` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_template_reading` ON `user_template`(`reading`)")
            }
        }

        /**
         * バージョン7から8へのマイグレーション。
         * learn_table に leftId と rightId カラムを追加します。
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `leftId` INTEGER")
                db.execSQL("ALTER TABLE `learn_table` ADD COLUMN `rightId` INTEGER")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clipboard_history` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `itemType` TEXT NOT NULL,
                      `textData` TEXT,
                      `imageData` BLOB,
                      `timestamp` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `romaji_maps` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `mapData` TEXT NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `isDeletable` INTEGER NOT NULL
                    )
                """.trimIndent()
                )
            }
        }

        /**
         * バージョン10から11へのマイグレーション。
         * keyboard_layoutsテーブルにisRomajiカラムを追加します。
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE keyboard_layouts ADD COLUMN isRomaji INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ng_word` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `yomi` TEXT NOT NULL,
                      `tango` TEXT NOT NULL
                    )
                """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_ng_word_yomi`
                    ON `ng_word`(`yomi`)
                """.trimIndent()
                )
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shortcut_items` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `typeId` TEXT NOT NULL,
                      `sortOrder` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * バージョン13から14へのマイグレーション。
         * TWO_STEP_FLICK の永続化のために two_step_flick_mappings テーブルを追加します。
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `two_step_flick_mappings` (
                        `ownerKeyId` INTEGER NOT NULL,
                        `firstDirection` TEXT NOT NULL,
                        `secondDirection` TEXT NOT NULL,
                        `output` TEXT NOT NULL,
                        PRIMARY KEY(`ownerKeyId`, `firstDirection`, `secondDirection`),
                        FOREIGN KEY(`ownerKeyId`) REFERENCES `key_definitions`(`keyId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_two_step_flick_mappings_ownerKeyId`
                    ON `two_step_flick_mappings`(`ownerKeyId`)
                    """.trimIndent()
                )
            }
        }

        /**
         * バージョン14から15へのマイグレーション。
         * user_word, learn_table, user_template の3テーブルに対し、
         * 重複データを削除した上で、複合ユニークインデックスを作成します。
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {

                // --- 1. UserWord (user_word) ---
                // 重複削除: (word, reading) が同じなら id が最小のもの以外削除
                db.execSQL(
                    """
                    DELETE FROM user_word
                    WHERE id NOT IN (
                        SELECT MIN(id)
                        FROM user_word
                        GROUP BY word, reading
                    )
                    """.trimIndent()
                )
                // ユニークインデックス作成
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_word_word_reading` ON `user_word`(`word`, `reading`)")


                // --- 2. LearnEntity (learn_table) ---
                // 重複削除: (input, out) が同じなら id が最小のもの以外削除
                db.execSQL(
                    """
                    DELETE FROM learn_table
                    WHERE id NOT IN (
                        SELECT MIN(id)
                        FROM learn_table
                        GROUP BY input, out
                    )
                    """.trimIndent()
                )
                // ユニークインデックス作成
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_learn_table_input_out` ON `learn_table`(`input`, `out`)")


                // --- 3. UserTemplate (user_template) ---
                // 重複削除: (word, reading) が同じなら id が最小のもの以外削除
                db.execSQL(
                    """
                    DELETE FROM user_template
                    WHERE id NOT IN (
                        SELECT MIN(id)
                        FROM user_template
                        GROUP BY word, reading
                    )
                    """.trimIndent()
                )
                // ユニークインデックス作成
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_template_word_reading` ON `user_template`(`word`, `reading`)")
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // keyboard_layouts に sortOrder を追加（既存行は 0）
                db.execSQL("ALTER TABLE keyboard_layouts ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 旧テーブルを削除（BLOBデータが含まれており、移行中のCursorWindow制限を避けるため）
                db.execSQL("DROP TABLE IF EXISTS `clipboard_history`")
                // 新しいスキーマで再作成
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clipboard_history` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `itemType` TEXT NOT NULL,
                      `preview` TEXT NOT NULL,
                      `contentPath` TEXT NOT NULL,
                      `timestamp` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `system_user_dictionary_entry` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `yomi` TEXT NOT NULL,
                      `tango` TEXT NOT NULL,
                      `score` INTEGER NOT NULL,
                      `leftId` INTEGER NOT NULL,
                      `rightId` INTEGER NOT NULL,
                      `createdAt` INTEGER NOT NULL,
                      `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_system_user_dictionary_entry_yomi`
                    ON `system_user_dictionary_entry`(`yomi`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_system_user_dictionary_entry_tango`
                    ON `system_user_dictionary_entry`(`tango`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_system_user_dictionary_entry_yomi_tango_leftId_rightId`
                    ON `system_user_dictionary_entry`(`yomi`, `tango`, `leftId`, `rightId`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `two_node_rule` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `prevWord` TEXT NOT NULL,
                      `prevLeftId` INTEGER NOT NULL,
                      `prevRightId` INTEGER NOT NULL,
                      `currentWord` TEXT NOT NULL,
                      `currentLeftId` INTEGER NOT NULL,
                      `currentRightId` INTEGER NOT NULL,
                      `adjustment` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_two_node_rule_prevWord_prevLeftId_prevRightId_currentWord_currentLeftId_currentRightId`
                    ON `two_node_rule`(`prevWord`, `prevLeftId`, `prevRightId`, `currentWord`, `currentLeftId`, `currentRightId`)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `three_node_rule` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `firstWord` TEXT NOT NULL,
                      `firstLeftId` INTEGER NOT NULL,
                      `firstRightId` INTEGER NOT NULL,
                      `secondWord` TEXT NOT NULL,
                      `secondLeftId` INTEGER NOT NULL,
                      `secondRightId` INTEGER NOT NULL,
                      `thirdWord` TEXT NOT NULL,
                      `thirdLeftId` INTEGER NOT NULL,
                      `thirdRightId` INTEGER NOT NULL,
                      `adjustment` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_three_node_rule_firstWord_firstLeftId_firstRightId_secondWord_secondLeftId_secondRightId_thirdWord_thirdLeftId_thirdRightId`
                    ON `three_node_rule`(`firstWord`, `firstLeftId`, `firstRightId`, `secondWord`, `secondLeftId`, `secondRightId`, `thirdWord`, `thirdLeftId`, `thirdRightId`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `gemma_prompt_template` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `title` TEXT NOT NULL,
                      `prompt` TEXT NOT NULL,
                      `isEnabled` INTEGER NOT NULL,
                      `sortOrder` INTEGER NOT NULL,
                      `createdAt` INTEGER NOT NULL,
                      `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_gemma_prompt_template_sortOrder`
                    ON `gemma_prompt_template`(`sortOrder`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_gemma_prompt_template_isEnabled`
                    ON `gemma_prompt_template`(`isEnabled`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `long_press_flick_mappings` (
                        `ownerKeyId` INTEGER NOT NULL,
                        `flickDirection` TEXT NOT NULL,
                        `output` TEXT NOT NULL,
                        PRIMARY KEY(`ownerKeyId`, `flickDirection`),
                        FOREIGN KEY(`ownerKeyId`) REFERENCES `key_definitions`(`keyId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_long_press_flick_mappings_ownerKeyId`
                    ON `long_press_flick_mappings`(`ownerKeyId`)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `two_step_long_press_mappings` (
                        `ownerKeyId` INTEGER NOT NULL,
                        `firstDirection` TEXT NOT NULL,
                        `secondDirection` TEXT NOT NULL,
                        `output` TEXT NOT NULL,
                        PRIMARY KEY(`ownerKeyId`, `firstDirection`, `secondDirection`),
                        FOREIGN KEY(`ownerKeyId`) REFERENCES `key_definitions`(`keyId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_two_step_long_press_mappings_ownerKeyId`
                    ON `two_step_long_press_mappings`(`ownerKeyId`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_two_step_long_press_mappings_ownerKeyId`")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `two_step_long_press_mappings_new` (
                        `ownerKeyId` INTEGER NOT NULL,
                        `firstDirection` TEXT NOT NULL,
                        `secondDirection` TEXT NOT NULL,
                        `output` TEXT NOT NULL,
                        PRIMARY KEY(`ownerKeyId`, `firstDirection`, `secondDirection`),
                        FOREIGN KEY(`ownerKeyId`) REFERENCES `key_definitions`(`keyId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `two_step_long_press_mappings_new` (
                        `ownerKeyId`,
                        `firstDirection`,
                        `secondDirection`,
                        `output`
                    )
                    SELECT
                        `ownerKeyId`,
                        `firstDirection`,
                        `secondDirection`,
                        `output`
                    FROM `two_step_long_press_mappings`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `two_step_long_press_mappings`")
                db.execSQL(
                    "ALTER TABLE `two_step_long_press_mappings_new` RENAME TO `two_step_long_press_mappings`"
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_two_step_long_press_mappings_ownerKeyId`
                    ON `two_step_long_press_mappings`(`ownerKeyId`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `clipboard_history` ADD COLUMN `isPinned` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `delete_key_flick_delete_targets` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `symbol` TEXT NOT NULL,
                      `sortOrder` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_delete_key_flick_delete_targets_symbol`
                    ON `delete_key_flick_delete_targets` (`symbol`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `physical_keyboard_shortcut_items` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `context` TEXT NOT NULL,
                      `keyCode` INTEGER NOT NULL,
                      `scanCode` INTEGER,
                      `ctrl` INTEGER NOT NULL,
                      `shift` INTEGER NOT NULL,
                      `alt` INTEGER NOT NULL,
                      `meta` INTEGER NOT NULL,
                      `actionId` TEXT NOT NULL,
                      `enabled` INTEGER NOT NULL,
                      `sortOrder` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_physical_keyboard_shortcut_items_context_keyCode_scanCode_ctrl_shift_alt_meta`
                    ON `physical_keyboard_shortcut_items` (`context`, `keyCode`, `scanCode`, `ctrl`, `shift`, `alt`, `meta`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `circular_flick_mappings` (
                        `ownerKeyId` INTEGER NOT NULL,
                        `stateIndex` INTEGER NOT NULL,
                        `circularDirection` TEXT NOT NULL,
                        `actionType` TEXT NOT NULL,
                        `actionValue` TEXT,
                        PRIMARY KEY(`ownerKeyId`, `stateIndex`, `circularDirection`),
                        FOREIGN KEY(`ownerKeyId`) REFERENCES `key_definitions`(`keyId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `keyboard_layouts` ADD COLUMN `stableId` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `keyboard_layouts` ADD COLUMN `isDirectMode` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `rowUnits` INTEGER")
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `columnUnits` INTEGER")
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `rowSpanUnits` INTEGER")
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `columnSpanUnits` INTEGER")
            }
        }

        /**
         * バージョン29から30へのマイグレーション。
         * KeyboardLayout に行内 Spacer (SpacerItem) を永続化するための
         * `spacer_definitions` テーブルを追加します。
         *
         * これにより QWERTY / AZERTY / Dvorak / Colemak テンプレートの
         * 「Shift | spacer | 文字キー | spacer | Delete」のような
         * 行途中の Spacer 配置も DB ↔ アプリ間でラウンドトリップ可能になります。
         */
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `spacer_definitions` (
                        `spacerId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `ownerLayoutId` INTEGER NOT NULL,
                        `itemIdentifier` TEXT NOT NULL,
                        `rowUnits` INTEGER NOT NULL,
                        `columnUnits` INTEGER NOT NULL,
                        `rowSpanUnits` INTEGER NOT NULL,
                        `columnSpanUnits` INTEGER NOT NULL,
                        `sortOrder` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`ownerLayoutId`) REFERENCES `keyboard_layouts`(`layoutId`) ON DELETE CASCADE ON UPDATE NO ACTION
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_spacer_definitions_ownerLayoutId`
                    ON `spacer_definitions`(`ownerLayoutId`)
                    """.trimIndent()
                )
            }
        }

        /**
         * バージョン30から31へのマイグレーション。
         *
         * KeyAction.MoveToCustomKeyboard が参照する CustomKeyboardLayout.stableId に
         * unique index を張る。インデックスを張る前に既存データを修復する:
         *
         * 1. blank / null 相当の stableId に決定的なユニーク値を割り当てる
         *    (`auto-stable-{layoutId}` 形式)。既存ユーザーの DB に残った旧データを
         *    壊さないように、UUID ではなく layoutId 由来の値を使う。
         * 2. 重複する stableId を持つ row のうち、layoutId が最小の row 以外には
         *    `auto-stable-dup-{layoutId}` を割り当てて衝突を解消する。
         *    (旧バージョンに stableId が空のまま保存されていた場合や、
         *    バックアップのインポートで重複が混入したケースを想定)
         * 3. unique index を作成する。
         *
         * このマイグレーションは破壊的に layoutId / 既存の有効な stableId を上書きしない。
         * 修復処理によって stableId が変わった場合、その row を参照していた
         * MoveToCustomKeyboard は「削除済みのカスタムキーボード」と表示されるが、
         * これは元から不整合な状態だったレイアウトに限られる。正常なレイアウトの
         * stableId は維持される。
         */
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1) blank / null stableId を決定的に埋める
                db.execSQL(
                    """
                    UPDATE keyboard_layouts
                    SET stableId = 'auto-stable-' || layoutId
                    WHERE stableId IS NULL OR stableId = ''
                    """.trimIndent()
                )

                // 2) 重複する stableId を解消する
                //    layoutId が最小のものを「残す」候補とし、それ以外には
                //    `auto-stable-dup-<layoutId>` を割り当てる。
                db.execSQL(
                    """
                    UPDATE keyboard_layouts
                    SET stableId = 'auto-stable-dup-' || layoutId
                    WHERE layoutId NOT IN (
                        SELECT MIN(layoutId)
                        FROM keyboard_layouts
                        GROUP BY stableId
                    )
                    """.trimIndent()
                )

                // 3) unique index 作成
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_keyboard_layouts_stableId`
                    ON `keyboard_layouts`(`stableId`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `keyboard_layouts` ADD COLUMN `isFlexiblePlacementLayout` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `keyboard_layouts` ADD COLUMN `usageMode` TEXT NOT NULL DEFAULT 'Normal'"
                )
            }
        }

        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `candidate_order_override` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `input` TEXT NOT NULL,
                        `candidate` TEXT NOT NULL,
                        `rank` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_candidate_order_override_input`
                    ON `candidate_order_override`(`input`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_candidate_order_override_input_candidate`
                    ON `candidate_order_override`(`input`, `candidate`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sumire_special_key_action_overrides` (
                        `layout_type` TEXT NOT NULL,
                        `input_mode` TEXT NOT NULL,
                        `key_id` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `override_type` TEXT NOT NULL,
                        `action_string` TEXT,
                        `input_text` TEXT,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`layout_type`, `input_mode`, `key_id`, `direction`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sumire_special_key_placement_overrides` (
                        `layout_type` TEXT NOT NULL,
                        `input_mode` TEXT NOT NULL,
                        `key_id` TEXT NOT NULL,
                        `row_units` INTEGER NOT NULL,
                        `column_units` INTEGER NOT NULL,
                        `row_span_units` INTEGER NOT NULL,
                        `column_span_units` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`layout_type`, `input_mode`, `key_id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `iconType` TEXT")
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `iconValue` TEXT")
                db.execSQL("ALTER TABLE `flick_mappings` ADD COLUMN `iconType` TEXT")
                db.execSQL("ALTER TABLE `flick_mappings` ADD COLUMN `iconValue` TEXT")
                db.execSQL("ALTER TABLE `circular_flick_mappings` ADD COLUMN `iconType` TEXT")
                db.execSQL("ALTER TABLE `circular_flick_mappings` ADD COLUMN `iconValue` TEXT")
            }
        }

        val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custom_zero_query_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `lookupKey` TEXT NOT NULL,
                        `displayKey` TEXT NOT NULL,
                        `candidate` TEXT NOT NULL,
                        `rank` INTEGER NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_custom_zero_query_entries_lookupKey_enabled`
                    ON `custom_zero_query_entries`(`lookupKey`, `enabled`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_custom_zero_query_entries_lookupKey_candidate`
                    ON `custom_zero_query_entries`(`lookupKey`, `candidate`)
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ngram_rule` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `nodeCount` INTEGER NOT NULL,
                        `node1Word` TEXT NOT NULL,
                        `node1LeftId` INTEGER NOT NULL,
                        `node1RightId` INTEGER NOT NULL,
                        `node2Word` TEXT NOT NULL,
                        `node2LeftId` INTEGER NOT NULL,
                        `node2RightId` INTEGER NOT NULL,
                        `node3Word` TEXT NOT NULL,
                        `node3LeftId` INTEGER NOT NULL,
                        `node3RightId` INTEGER NOT NULL,
                        `node4Word` TEXT NOT NULL,
                        `node4LeftId` INTEGER NOT NULL,
                        `node4RightId` INTEGER NOT NULL,
                        `node5Word` TEXT NOT NULL,
                        `node5LeftId` INTEGER NOT NULL,
                        `node5RightId` INTEGER NOT NULL,
                        `adjustment` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `ngram_rule` (
                        `nodeCount`,
                        `node1Word`, `node1LeftId`, `node1RightId`,
                        `node2Word`, `node2LeftId`, `node2RightId`,
                        `node3Word`, `node3LeftId`, `node3RightId`,
                        `node4Word`, `node4LeftId`, `node4RightId`,
                        `node5Word`, `node5LeftId`, `node5RightId`,
                        `adjustment`
                    )
                    SELECT
                        2,
                        `prevWord`, `prevLeftId`, `prevRightId`,
                        `currentWord`, `currentLeftId`, `currentRightId`,
                        '', -1, -1,
                        '', -1, -1,
                        '', -1, -1,
                        `adjustment`
                    FROM `two_node_rule`
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `ngram_rule` (
                        `nodeCount`,
                        `node1Word`, `node1LeftId`, `node1RightId`,
                        `node2Word`, `node2LeftId`, `node2RightId`,
                        `node3Word`, `node3LeftId`, `node3RightId`,
                        `node4Word`, `node4LeftId`, `node4RightId`,
                        `node5Word`, `node5LeftId`, `node5RightId`,
                        `adjustment`
                    )
                    SELECT
                        3,
                        `firstWord`, `firstLeftId`, `firstRightId`,
                        `secondWord`, `secondLeftId`, `secondRightId`,
                        `thirdWord`, `thirdLeftId`, `thirdRightId`,
                        '', -1, -1,
                        '', -1, -1,
                        `adjustment`
                    FROM `three_node_rule`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `two_node_rule`")
                db.execSQL("DROP TABLE `three_node_rule`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ngram_rule_nodeCount_id` ON `ngram_rule` (`nodeCount`, `id`)"
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS
                    `index_ngram_rule_nodeCount_node1Word_node1LeftId_node1RightId_node2Word_node2LeftId_node2RightId_node3Word_node3LeftId_node3RightId_node4Word_node4LeftId_node4RightId_node5Word_node5LeftId_node5RightId`
                    ON `ngram_rule` (
                        `nodeCount`,
                        `node1Word`, `node1LeftId`, `node1RightId`,
                        `node2Word`, `node2LeftId`, `node2RightId`,
                        `node3Word`, `node3LeftId`, `node3RightId`,
                        `node4Word`, `node4LeftId`, `node4RightId`,
                        `node5Word`, `node5LeftId`, `node5RightId`
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `key_definitions` ADD COLUMN `specialKeyColorStyle` TEXT NOT NULL DEFAULT 'SPECIAL'"
                )
            }
        }

        val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `learn_table` ADD COLUMN `usageCount` INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE `learn_table` ADD COLUMN `lastUsedAt` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `learn_table` ADD COLUMN `isPhrase` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `inputModality` TEXT NOT NULL DEFAULT 'TEXT'"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `taskKind` TEXT NOT NULL DEFAULT 'CUSTOM'"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `outputMode` TEXT NOT NULL DEFAULT 'SINGLE_TEXT'"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `outputLanguage` TEXT NOT NULL DEFAULT 'AUTO'"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `candidateCount` INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `showInActionMenu` INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `isBuiltIn` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `gemma_prompt_template` ADD COLUMN `builtInKey` TEXT"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_gemma_prompt_template_inputModality_isEnabled` ON `gemma_prompt_template` (`inputModality`, `isEnabled`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_gemma_prompt_template_builtInKey` ON `gemma_prompt_template` (`builtInKey`)"
                )
            }
        }

        val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `key_definitions` ADD COLUMN `doubleTapAction` TEXT"
                )
                db.execSQL(
                    "ALTER TABLE `key_definitions` ADD COLUMN `doubleTapPolicy` TEXT"
                )
                db.execSQL(
                    """
                    UPDATE `key_definitions`
                    SET `doubleTapAction` = 'CapLockKey',
                        `doubleTapPolicy` = 'PROMOTE'
                    WHERE `action` = 'ShiftKeyPressed'
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Character keys must keep repeated taps as repeated text input.
                db.execSQL(
                    """
                    UPDATE `key_definitions`
                    SET `doubleTapAction` = NULL,
                        `doubleTapPolicy` = NULL
                    WHERE `isSpecialKey` = 0
                    """.trimIndent()
                )
                // Resolution policy is an implementation detail: only Shift promotes its first tap.
                db.execSQL(
                    """
                    UPDATE `key_definitions`
                    SET `doubleTapPolicy` = CASE
                        WHEN `action` = 'ShiftKeyPressed'
                            AND `doubleTapAction` = 'CapLockKey' THEN 'PROMOTE'
                        ELSE 'EXCLUSIVE'
                    END
                    WHERE `isSpecialKey` = 1
                        AND `doubleTapAction` IS NOT NULL
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE `key_definitions`
                    SET `doubleTapPolicy` = NULL
                    WHERE `doubleTapAction` IS NULL
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `candidate_order_override` ADD COLUMN `scope` TEXT NOT NULL DEFAULT 'EXACT_INPUT'"
                )
                db.execSQL(
                    "DROP INDEX IF EXISTS `index_candidate_order_override_input_candidate`"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_candidate_order_override_input_scope` ON `candidate_order_override` (`input`, `scope`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_candidate_order_override_input_scope_candidate` ON `candidate_order_override` (`input`, `scope`, `candidate`)"
                )
            }
        }

        /** Adds dynamic text macros without reading or rewriting legacy user_template rows. */
        val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `text_macro` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `reading` TEXT,
                        `body` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_text_macro_name` ON `text_macro` (`name`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_text_macro_reading` ON `text_macro` (`reading`)"
                )
            }
        }

        val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `key_definitions` ADD COLUMN `textInputBehavior` TEXT NOT NULL DEFAULT 'NORMAL'"
                )
            }
        }

        val MIGRATION_48_49 = object : Migration(48, 49) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `key_definitions` ADD COLUMN `hierarchicalFlickJson` TEXT")
            }
        }

        val MIGRATION_47_48 = object : Migration(47, 48) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE romaji_maps ADD COLUMN autoSokuon INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE romaji_maps ADD COLUMN autoN INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `ng_word` ADD COLUMN `matchMode` TEXT NOT NULL DEFAULT 'PARTIAL'"
                )
            }
        }
    }
}
