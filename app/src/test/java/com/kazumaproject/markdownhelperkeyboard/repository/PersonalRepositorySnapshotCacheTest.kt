package com.kazumaproject.markdownhelperkeyboard.repository

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacro
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacroDao
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacroImportCounts
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplateDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalRepositorySnapshotCacheTest {

    @Test
    fun userTemplateSnapshotCachesOrderingAndInvalidatesOnWrite() = runBlocking {
        var getAllCalls = 0
        val rows = mutableListOf(
            UserTemplate(id = 1, word = "古い挨拶", reading = "あいさつ", posIndex = 0, posScore = 0),
            UserTemplate(id = 3, word = "新しい挨拶", reading = "あいさつ", posIndex = 0, posScore = 0),
            UserTemplate(id = 2, word = "中間挨拶", reading = "あいさつ", posIndex = 0, posScore = 0),
        )
        val dao = object : UserTemplateDao {
            override suspend fun editEntry(entry: UserTemplate): Int {
                val idx = rows.indexOfFirst { it.id == entry.id }
                if (idx < 0) return 0
                rows[idx] = entry
                return 1
            }

            override suspend fun insertStrict(entry: UserTemplate) {
                rows.add(entry)
            }

            override fun getAll(): LiveData<List<UserTemplate>> = MutableLiveData(rows.toList())
            override suspend fun getAllSuspend(): List<UserTemplate> {
                getAllCalls += 1
                return rows.toList()
            }

            override fun searchByReadingExact(reading: String): LiveData<List<UserTemplate>> =
                MutableLiveData(rows.filter { it.reading == reading })

            override suspend fun searchByReadingExactSuspend(reading: String, limit: Int): List<UserTemplate> =
                error("Should serve from snapshot")

            override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean = false
            override suspend fun insert(userTemplate: UserTemplate) { rows.add(userTemplate) }
            override suspend fun insertAll(templates: List<UserTemplate>) { rows.addAll(templates) }
            override suspend fun update(userTemplate: UserTemplate) {
                val idx = rows.indexOfFirst { it.id == userTemplate.id }
                if (idx >= 0) rows[idx] = userTemplate
            }

            override suspend fun delete(id: Int) { rows.removeAll { it.id == id } }
            override suspend fun deleteAll() { rows.clear() }
        }

        val repo = UserTemplateRepository(dao)
        assertNull(repo.searchByReadingIfCached("あいさつ", 8))

        val first = repo.searchByReading("あいさつ", 2)
        assertEquals(listOf("新しい挨拶", "中間挨拶"), first.map { it.word })
        assertEquals(1, getAllCalls)

        // Cached lookups do not touch DAO again
        assertEquals(listOf("新しい挨拶", "中間挨拶", "古い挨拶"), repo.searchByReadingIfCached("あいさつ", 8)?.map { it.word })
        assertEquals(emptyList<UserTemplate>(), repo.searchByReadingIfCached("なし", 8))
        assertEquals(1, getAllCalls)

        // Mutation invalidates cache immediately
        repo.insert(UserTemplate(id = 4, word = "最新挨拶", reading = "あいさつ", posIndex = 0, posScore = 0))
        assertNull(repo.searchByReadingIfCached("あいさつ", 8))
        assertEquals(listOf("最新挨拶", "新しい挨拶"), repo.searchByReading("あいさつ", 2).map { it.word })
        assertEquals(2, getAllCalls)

        repo.delete(4)
        assertNull(repo.searchByReadingIfCached("あいさつ", 8))
    }

    @Test
    fun textMacroSnapshotCachesEnabledByReadingAndInvalidatesOnWrite() = runBlocking {
        var getAllEnabledCalls = 0
        val rows = mutableListOf(
            TextMacro(id = 1L, name = "Alpha", reading = "まくろ", body = "A", enabled = true),
            TextMacro(id = 2L, name = "Beta", reading = "まくろ", body = "B", enabled = false),
            TextMacro(id = 3L, name = "Gamma", reading = null, body = "G", enabled = true),
        )
        val dao = object : TextMacroDao {
            override fun observeAll(): Flow<List<TextMacro>> = flowOf(rows.toList())
            override fun search(query: String): Flow<List<TextMacro>> = flowOf(emptyList())
            override suspend fun getAll(): List<TextMacro> = rows.toList()
            override suspend fun getAllEnabled(): List<TextMacro> {
                getAllEnabledCalls += 1
                return rows.filter { it.enabled }.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
            }

            override suspend fun getById(id: Long): TextMacro? = rows.find { it.id == id }
            override suspend fun getByName(name: String): TextMacro? = rows.find { it.name.equals(name, ignoreCase = true) }
            override suspend fun getEnabledByReading(reading: String, limit: Int): List<TextMacro> =
                error("Should serve from snapshot")

            override suspend fun getEnabledSelectionMacros(limit: Int): List<TextMacro> = emptyList()
            override suspend fun insert(macro: TextMacro): Long {
                val id = (rows.maxOfOrNull { it.id } ?: 0L) + 1L
                rows.add(macro.copy(id = id))
                return id
            }

            override suspend fun update(macro: TextMacro) {
                val idx = rows.indexOfFirst { it.id == macro.id }
                if (idx >= 0) rows[idx] = macro
            }

            override suspend fun delete(macro: TextMacro) { rows.removeAll { it.id == macro.id } }
            override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }
            override suspend fun deleteAll() { rows.clear() }
            override suspend fun setEnabled(id: Long, enabled: Boolean) {
                val idx = rows.indexOfFirst { it.id == id }
                if (idx >= 0) rows[idx] = rows[idx].copy(enabled = enabled)
            }

            override suspend fun applyByName(macros: List<TextMacro>): TextMacroImportCounts =
                TextMacroImportCounts(0, 0)
        }

        val repo = TextMacroRepository(dao)
        assertNull(repo.getEnabledByReadingIfCached("まくろ", 8))

        repo.warmEnabledByReadingSnapshot()
        assertEquals(1, getAllEnabledCalls)
        assertEquals(listOf("Alpha"), repo.getEnabledByReadingIfCached("まくろ", 8)?.map { it.name })
        assertEquals(emptyList<TextMacro>(), repo.getEnabledByReadingIfCached("なし", 8))
        assertEquals(1, getAllEnabledCalls)

        repo.setEnabled(2L, true)
        assertNull(repo.getEnabledByReadingIfCached("まくろ", 8))
        assertEquals(listOf("Alpha", "Beta"), repo.getEnabledByReading("まくろ", 8).map { it.name })
        assertEquals(2, getAllEnabledCalls)
    }

    @Test
    fun userDictionaryPrefixFastPathRespectsColdWarmAndWildcards() = runBlocking {
        val words = listOf(UserWord(id = 1, word = "隅礼", reading = "すみれ", posIndex = 0, posScore = 100))
        val dao = java.lang.reflect.Proxy.newProxyInstance(
            UserWordDao::class.java.classLoader,
            arrayOf(UserWordDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAll" -> MutableLiveData(words)
                "getAllSuspend" -> words
                else -> emptyList<UserWord>()
            }
        } as UserWordDao

        val repo = UserDictionaryRepository(dao)
        // Cold -> must not claim empty
        assertFalse(repo.isPrefixGuaranteedEmptyIfCached("あした"))

        repo.warmConversionSnapshot()
        assertTrue(repo.isPrefixGuaranteedEmptyIfCached("あした"))
        assertFalse(repo.isPrefixGuaranteedEmptyIfCached("すみ"))
        assertFalse(repo.isPrefixGuaranteedEmptyIfCached("す%"))
        assertFalse(repo.isPrefixGuaranteedEmptyIfCached("す_"))
    }

    @Test
    fun learnRepositoryWarmAllBucketsMarksMissingCharsEmptyAndRespectsInvalidation() = runBlocking {
        val entries = mutableListOf(
            LearnEntity(input = "すみれ", out = "隅礼", score = 100, lastUsedEventSeq = 5L),
        )
        val dao = java.lang.reflect.Proxy.newProxyInstance(
            LearnDao::class.java.classLoader,
            arrayOf(LearnDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "maxLastUsedEventSeq" -> entries.maxOfOrNull { it.lastUsedEventSeq } ?: 0L
                "getAllSuspend" -> entries.toList()
                "findByInputPrefix" -> {
                    val prefix = args?.get(0) as String
                    entries.filter { it.input.startsWith(prefix) }
                }
                "insertStrict" -> {
                    entries.add(args?.get(0) as LearnEntity)
                    Unit
                }
                "deleteById" -> {
                    entries.clear()
                    Unit
                }
                else -> emptyList<Any>()
            }
        } as LearnDao

        val repo = LearnRepository(dao)
        // Before warm: must not claim empty
        assertFalse(repo.isPredictionGuaranteedEmptyIfCached("あした", 8, LearningStrength.HIGH))

        repo.warmAllBucketsSnapshot()
        // Char 'あ' has no learned words -> guaranteed empty without SQLite!
        assertTrue(repo.isPredictionGuaranteedEmptyIfCached("あした", 8, LearningStrength.HIGH))
        // Char 'す' has max length 3 -> length 2/3 not empty, length 4 guaranteed empty!
        assertFalse(repo.isPredictionGuaranteedEmptyIfCached("すみ", 8, LearningStrength.HIGH))
        assertFalse(repo.isPredictionGuaranteedEmptyIfCached("すみれ", 8, LearningStrength.HIGH))
        assertTrue(repo.isPredictionGuaranteedEmptyIfCached("すみれの", 8, LearningStrength.HIGH))

        // Writing a new word starting with 'あ' invalidates ONLY 'あ'
        repo.insertStrict(LearnEntity(input = "あしたはれ", out = "明日晴れ", score = 100, lastUsedEventSeq = 6L))
        assertFalse(repo.isPredictionGuaranteedEmptyIfCached("あした", 8, LearningStrength.HIGH))
        // Unrelated char 'け' remains guaranteed empty
        assertTrue(repo.isPredictionGuaranteedEmptyIfCached("けいたい", 8, LearningStrength.HIGH))

        // Full invalidation clears allBucketsLoaded
        repo.deleteById(1)
        assertFalse(repo.isPredictionGuaranteedEmptyIfCached("けいたい", 8, LearningStrength.HIGH))
    }
}
