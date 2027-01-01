package com.kazumaproject.markdownhelperkeyboard.repository

import androidx.lifecycle.LiveData
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ユーザー辞書データへのアクセスを抽象化するリポジトリ。
 * ViewModelはDAOを直接操作する代わりにこのリポジトリを使用します。
 *
 * @param userWordDao Hiltによって注入されるデータアクセスオブジェクト。
 */
@Singleton
class UserDictionaryRepository @Inject constructor(
    private val userWordDao: UserWordDao
) {

    suspend fun editEntry(entry: UserWord) {
        check(userWordDao.editEntry(entry) == 1)
        invalidateConversionSnapshot()
    }

    suspend fun insertStrict(entry: UserWord) {
        userWordDao.insertStrict(entry)
        invalidateConversionSnapshot()
    }
    @Volatile
    private var conversionSnapshot: Map<Char, List<UserWord>>? = null
    @Volatile
    private var surfaceToReadingsCache: Pair<Long, Map<String, List<String>>>? = null
    private val conversionRevisionCounter = AtomicLong(0L)
    val conversionRevision: Long
        get() = conversionRevisionCounter.get()
    private val snapshotStateLock = Any()
    private val conversionSnapshotMutex = Mutex()

    val allWords: LiveData<List<UserWord>> = userWordDao.getAll()

    fun searchByReadingPrefix(prefix: String): LiveData<List<UserWord>> {
        return userWordDao.searchByReadingPrefix(prefix)
    }

    suspend fun warmConversionSnapshot() {
        getConversionSnapshot()
    }

    suspend fun getSurfaceToReadingsMap(): Map<String, List<String>> {
        val rev = conversionRevisionCounter.get()
        surfaceToReadingsCache?.let { (cachedRev, map) ->
            if (cachedRev == rev) return map
        }
        val snapshot = getConversionSnapshot()
        if (snapshot.isEmpty()) return emptyMap()
        val result = HashMap<String, MutableList<String>>()
        for (bucket in snapshot.values) {
            for (word in bucket) {
                if (word.word.isNotEmpty() && word.reading.isNotEmpty()) {
                    result.getOrPut(word.word) { mutableListOf() }.add(word.reading)
                }
            }
        }
        surfaceToReadingsCache = conversionRevisionCounter.get() to result
        return result
    }

    fun isPrefixGuaranteedEmptyIfCached(prefix: String): Boolean {
        if (prefix.isEmpty()) return true
        val snapshot = conversionSnapshot ?: return false
        return !mayMatchReadingPrefixInSnapshot(snapshot, prefix)
    }

    suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        if (!mayMatchReadingPrefix(prefix)) return emptyList()
        return userWordDao.searchByReadingPrefixSuspend(prefix, limit)
    }

    private suspend fun mayMatchReadingPrefix(prefix: String): Boolean =
        mayMatchReadingPrefixInSnapshot(getConversionSnapshot(), prefix)

    private fun mayMatchReadingPrefixInSnapshot(
        snapshot: Map<Char, List<UserWord>>,
        prefix: String,
    ): Boolean {
        if (snapshot.isEmpty()) return false
        // SQLite LIKE treats '%' and '_' as wildcards; defer directly to DAO when present.
        if (prefix.contains('%') || prefix.contains('_')) return true
        val first = prefix[0]
        val exactBucket = snapshot[first]
        if (exactBucket != null && exactBucket.any { it.reading.startsWith(prefix, ignoreCase = true) }) {
            return true
        }
        // SQLite LIKE is case-insensitive for ASCII letters ('a'..'z' / 'A'..'Z').
        val oppositeAscii = when (first) {
            in 'a'..'z' -> (first.code - 32).toChar()
            in 'A'..'Z' -> (first.code + 32).toChar()
            else -> return false
        }
        val oppositeBucket = snapshot[oppositeAscii]
        return oppositeBucket != null && oppositeBucket.any { it.reading.startsWith(prefix, ignoreCase = true) }
    }

    suspend fun searchByReadingExactMatchSuspend(prefix: String): List<UserWord> {
        if (prefix.isEmpty()) return emptyList()
        val bucket = getConversionSnapshot()[prefix[0]] ?: return emptyList()
        if (bucket.none { it.reading == prefix }) return emptyList()
        return userWordDao.searchByReadingExactSuspend(prefix)
    }

    suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean {
        return userWordDao.existsDuplicateForUpdate(word, reading, excludeId)
    }

    suspend fun commonPrefixSearchInUserDict(prefix: String): List<UserWord> {
        val firstCharacter = prefix.firstOrNull() ?: return emptyList()
        return getConversionSnapshot()[firstCharacter]
            ?.asSequence()
            ?.filter { prefix.startsWith(it.reading) }
            ?.toList()
            .orEmpty()
    }

    /**
     * Incremental lattice append only needs entries whose reading ends at the new input tail.
     * Earlier, shorter common-prefix matches are already present in the committed graph.
     */
    suspend fun exactMatchesForConversion(reading: String): List<UserWord> {
        val firstCharacter = reading.firstOrNull() ?: return emptyList()
        return getConversionSnapshot()[firstCharacter]
            ?.asSequence()
            ?.filter { it.reading == reading }
            ?.toList()
            .orEmpty()
    }

    suspend fun isEmptyForConversionOrNull(): Boolean? = getConversionSnapshot().isEmpty()

    /**
     * Synchronous lock-free snapshot emptiness probe:
     * `1` = snapshot cached and empty, `-1` = snapshot cached and non-empty,
     * `0` = snapshot not yet cached (or unstubbed Mockito mock default `int` return).
     */
    fun peekEmptyStateForConversion(): Int {
        val snap = conversionSnapshot ?: return 0
        return if (snap.isEmpty()) 1 else -1
    }

    /**
     * Synchronous lock-free exact reading lookup against the cached [conversionSnapshot].
     * Returns `false` if the snapshot has not been warmed yet.
     */
    fun peekHasExactMatchForConversion(reading: String): Boolean {
        val firstCharacter = reading.firstOrNull() ?: return false
        val snap = conversionSnapshot ?: return false
        return snap[firstCharacter]?.any { it.reading == reading } == true
    }

    /**
     * Zero-substring-on-miss lookup of all user dictionary entries ending at [endPos] in [fullInput].
     * Returns pairs of (sPos, UserWord).
     */
    suspend fun exactSuffixMatchesForConversion(
        fullInput: String,
        endPos: Int,
    ): List<Pair<Int, UserWord>> {
        if (endPos <= 0 || endPos > fullInput.length) return emptyList()
        val snapshot = getConversionSnapshot()
        if (snapshot.isEmpty()) return emptyList()
        var result: MutableList<Pair<Int, UserWord>>? = null
        for (sPos in 0 until endPos) {
            val words = snapshot[fullInput[sPos]] ?: continue
            val len = endPos - sPos
            for (word in words) {
                if (word.reading.length == len && fullInput.regionMatches(sPos, word.reading, 0, len)) {
                    val target = result ?: ArrayList<Pair<Int, UserWord>>(2).also { result = it }
                    target.add(sPos to word)
                }
            }
        }
        return result ?: emptyList()
    }

    suspend fun allWordsSuspend(): List<UserWord> {
        return userWordDao.getAllSuspend()
    }

    suspend fun insert(userWord: UserWord) {
        userWordDao.insert(userWord)
        invalidateConversionSnapshot()
    }

    suspend fun insertAll(words: List<UserWord>) {
        userWordDao.insertAll(words)
        invalidateConversionSnapshot()
    }

    suspend fun update(userWord: UserWord) {
        userWordDao.update(userWord)
        invalidateConversionSnapshot()
    }

    suspend fun delete(id: Int) {
        userWordDao.delete(id)
        invalidateConversionSnapshot()
    }

    suspend fun deleteAll() {
        userWordDao.deleteAll()
        invalidateConversionSnapshot()
    }

    private suspend fun getConversionSnapshot(): Map<Char, List<UserWord>> {
        conversionSnapshot?.let { return it }
        conversionSnapshotMutex.withLock {
            conversionSnapshot?.let { return it }
            while (true) {
                val revisionBeforeRead = conversionRevisionCounter.get()
                val loaded = userWordDao.getAllSuspend()
                    .asSequence()
                    .filter { it.reading.isNotEmpty() }
                    .groupBy { it.reading.first() }
                    .mapValues { (_, words) -> words.sortedByDescending { it.reading.length } }
                val committed = synchronized(snapshotStateLock) {
                    if (conversionRevisionCounter.get() == revisionBeforeRead) {
                        conversionSnapshot = loaded
                        true
                    } else {
                        false
                    }
                }
                if (committed) return loaded
            }
        }
    }

    private fun invalidateConversionSnapshot() {
        synchronized(snapshotStateLock) {
            conversionRevisionCounter.incrementAndGet()
            conversionSnapshot = null
        }
    }

}
