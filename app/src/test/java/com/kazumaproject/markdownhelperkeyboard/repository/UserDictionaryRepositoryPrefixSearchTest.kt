package com.kazumaproject.markdownhelperkeyboard.repository

import androidx.lifecycle.MutableLiveData
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class UserDictionaryRepositoryPrefixSearchTest {

    @Test
    fun asciiCaseInsensitivePrefixMatchesDaoLikeSemantics() {
        runBlocking {
            val dao = mock<UserWordDao>()
            val github = UserWord(id = 1, word = "開発", reading = "GitHub", posIndex = 0, posScore = 100)
            val camel = UserWord(id = 2, word = "テスト", reading = "gitLab", posIndex = 0, posScore = 100)
            val mixed = UserWord(id = 3, word = "混在", reading = "あGit", posIndex = 0, posScore = 100)
            val titleCase = UserWord(id = 4, word = "ジャングル", reading = "\u01C5ungla", posIndex = 0, posScore = 100)

            whenever(dao.getAllSuspend()).thenReturn(listOf(github, camel, mixed, titleCase))
            whenever(dao.searchByReadingPrefixSuspend("git", 10)).thenReturn(listOf(github, camel))
            whenever(dao.searchByReadingPrefixSuspend("GITL", 10)).thenReturn(listOf(camel))
            whenever(dao.searchByReadingPrefixSuspend("あgit", 10)).thenReturn(listOf(mixed))
            whenever(dao.searchByReadingPrefixSuspend("\u01C5u", 10)).thenReturn(listOf(titleCase))
            whenever(dao.searchByReadingPrefixSuspend("%Hub", 10)).thenReturn(listOf(github))

            val repo = UserDictionaryRepository(dao)

            assertEquals(listOf(github, camel), repo.searchByReadingPrefixSuspend("git", 10))
            assertEquals(listOf(camel), repo.searchByReadingPrefixSuspend("GITL", 10))
            assertEquals(listOf(mixed), repo.searchByReadingPrefixSuspend("あgit", 10))
            assertEquals(listOf(titleCase), repo.searchByReadingPrefixSuspend("\u01C5u", 10))
            assertEquals(listOf(github), repo.searchByReadingPrefixSuspend("%Hub", 10))
            assertTrue(repo.searchByReadingPrefixSuspend("とう", 10).isEmpty())
            verify(dao, never()).searchByReadingPrefixSuspend("とう", 10)
        }
    }

    @Test
    fun emptyDictionarySkipsDaoEvenForWildcardPrefix() {
        runBlocking {
            val dao = mock<UserWordDao>()
            whenever(dao.getAllSuspend()).thenReturn(emptyList())

            val repo = UserDictionaryRepository(dao)

            assertTrue(repo.searchByReadingPrefixSuspend("%", 10).isEmpty())
            verify(dao, never()).searchByReadingPrefixSuspend("%", 10)
        }
    }

    @Test
    fun concurrentInsertDuringSnapshotLoadDoesNotPoisonCache() {
        runBlocking {
            val backing = CopyOnWriteArrayList<UserWord>()
            val firstReadStarted = CompletableDeferred<Unit>()
            val allowFirstReadToFinish = CompletableDeferred<Unit>()
            val getAllCalls = AtomicInteger(0)

            val fakeDao = object : UserWordDao {
                override suspend fun editEntry(entry: UserWord): Int = 0
                override suspend fun insertStrict(entry: UserWord) {
                    backing.add(entry)
                }
                override fun getAll() = MutableLiveData<List<UserWord>>(emptyList())
                override suspend fun getAllSuspend(): List<UserWord> {
                    val call = getAllCalls.incrementAndGet()
                    val snapshot = backing.toList()
                    if (call == 1) {
                        firstReadStarted.complete(Unit)
                        allowFirstReadToFinish.await()
                    }
                    return snapshot
                }
                override fun searchByReadingPrefix(prefix: String) = throw UnsupportedOperationException()
                override suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> =
                    backing.filter { it.reading.startsWith(prefix, ignoreCase = true) }.take(limit)
                override suspend fun searchByReadingExactSuspend(reading: String): List<UserWord> =
                    backing.filter { it.reading == reading }
                override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean = false
                override suspend fun commonPrefixSearchInUserDict(inputStr: String): List<UserWord> =
                    backing.filter { inputStr.startsWith(it.reading) }
                override suspend fun insert(userWord: UserWord) {
                    backing.add(userWord)
                }
                override suspend fun insertAll(words: List<UserWord>) {
                    backing.addAll(words)
                }
                override suspend fun update(userWord: UserWord) = Unit
                override suspend fun delete(id: Int) = Unit
                override suspend fun deleteAll() {
                    backing.clear()
                }
            }

            val repo = UserDictionaryRepository(fakeDao)
            val newWord = UserWord(id = 10, word = "新語", reading = "しんご", posIndex = 0, posScore = 100)

            // Start a lookup that reads the old (empty) DB snapshot and suspends before caching.
            val inflightLookup = async {
                repo.searchByReadingPrefixSuspend("しん", 10)
            }
            firstReadStarted.await()

            // Register the new word while the first DB read is in flight.
            repo.insert(newWord)
            allowFirstReadToFinish.complete(Unit)

            // Both the resumed lookup and subsequent prefix/exact lookups must see the new word.
            assertEquals(listOf(newWord), inflightLookup.await())
            assertEquals(listOf(newWord), repo.searchByReadingPrefixSuspend("しん", 10))
            assertEquals(listOf(newWord), repo.searchByReadingExactMatchSuspend("しんご"))
        }
    }
}
