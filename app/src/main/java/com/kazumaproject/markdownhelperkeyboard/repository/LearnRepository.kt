package com.kazumaproject.markdownhelperkeyboard.repository

import android.database.sqlite.SQLiteConstraintException
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.PersonalCandidateMerger
import com.kazumaproject.markdownhelperkeyboard.learning.LearningEligibilityPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.session.CompletedLearningSession
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import com.kazumaproject.markdownhelperkeyboard.learning.session.LastLearnedCommitGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LearnRepository @Inject constructor(
    private val learnDao: LearnDao
) {

    private class ConversionBucket(
        val byLength: Map<Int, Map<String, List<LearnEntity>>>,
        val lengthsDescending: IntArray,
    )

    private class ConversionSnapshotState(
        val buckets: Map<Char, ConversionBucket>,
        val allBucketsLoaded: Boolean,
        val invalidatedChars: Set<Char>,
    ) {
        fun bucketOrEmptyIfKnown(firstCharacter: Char): ConversionBucket? {
            buckets[firstCharacter]?.let { return it }
            return if (allBucketsLoaded && firstCharacter !in invalidatedChars) EMPTY_BUCKET else null
        }
    }

    private val writesSinceLastPrune = AtomicInteger(0)

    suspend fun editEntry(
        id: Int,
        input: String,
        output: String,
        score: Int,
        isManualScore: Boolean = true,
    ) {
        check(learnDao.editEntry(id, input, output, score, isManualScore) == 1)
        invalidateConversionSnapshot()
    }

    suspend fun deleteById(id: Int) {
        ensureEventSeqInitialized()
        learnDao.deleteById(id)
        invalidateConversionSnapshot()
    }

    suspend fun insertStrict(entry: LearnEntity) {
        learnDao.insertStrict(entry)
        recordExplicitEventSeqIfPresent(entry.lastUsedEventSeq)
        invalidateConversionBucketsForInputs(listOf(entry.input))
    }

    @Volatile
    private var conversionSnapshotState = ConversionSnapshotState(
        buckets = emptyMap(),
        allBucketsLoaded = false,
        invalidatedChars = emptySet(),
    )

    private val conversionRevisionCounter = AtomicLong(0L)
    val conversionRevision: Long
        get() = conversionRevisionCounter.get()

    private val eventSeqCounter = AtomicLong(0L)
    @Volatile
    private var eventSeqInitialized: Boolean = false
    private val eventSeqMutex = Mutex()

    /** Current monotonic learning-commit sequence counter for event-based LRU decay. */
    val currentEventSeq: Long
        get() = eventSeqCounter.get()

    /** Ensures the persisted event sequence counter is loaded from Room and returns it. */
    suspend fun getCurrentEventSeq(): Long = ensureEventSeqInitialized()

    private suspend fun ensureEventSeqInitialized(): Long {
        if (eventSeqInitialized) return eventSeqCounter.get()
        return eventSeqMutex.withLock {
            ensureEventSeqInitializedLocked()
        }
    }

    private suspend fun ensureEventSeqInitializedLocked(): Long {
        if (!eventSeqInitialized) {
            val maxTableSeq = try {
                learnDao.maxLastUsedEventSeq().coerceAtLeast(0L)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                0L
            }
            val persistedSeq = try {
                (learnDao.getPersistedEventSeq() ?: 0L).coerceAtLeast(0L)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                0L
            }
            val baseline = maxOf(maxTableSeq, persistedSeq)
            eventSeqCounter.updateAndGet { current -> maxOf(current, baseline) }
            if (baseline > persistedSeq) {
                try {
                    learnDao.persistEventSeq(baseline)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
            }
            eventSeqInitialized = true
        }
        return eventSeqCounter.get()
    }

    private suspend fun recordExplicitEventSeqIfPresent(maxSeq: Long) {
        if (maxSeq <= 0L) return
        eventSeqMutex.withLock {
            val current = ensureEventSeqInitializedLocked()
            if (maxSeq > current) {
                eventSeqCounter.updateAndGet { existing -> maxOf(existing, maxSeq) }
                learnDao.persistEventSeq(maxSeq)
            }
        }
    }

    private val snapshotStateLock = Any()
    private val bucketRevisions = HashMap<Char, Long>()
    private var globalInvalidationRevision: Long = 0L
    private val conversionSnapshotMutex = Mutex()

    suspend fun insertLearnedData(learnData: LearnEntity) {
        learnDao.insert(learnData)
        recordExplicitEventSeqIfPresent(learnData.lastUsedEventSeq)
        invalidateConversionBucketsForInputs(listOf(learnData.input))
    }

    suspend fun insertAll(learnDataList: List<LearnEntity>) {
        learnDao.insertAll(learnDataList)
        recordExplicitEventSeqIfPresent(learnDataList.maxOfOrNull { it.lastUsedEventSeq } ?: 0L)
        invalidateConversionSnapshot()
    }

    suspend fun mergeImportedEntries(
        learnDataList: List<LearnEntity>,
        importedEventSeqBaseline: Long = 0L,
    ) {
        if (learnDataList.isEmpty()) return
        eventSeqMutex.withLock {
            val localSeq = ensureEventSeqInitializedLocked()
            val entriesMaxSeq = learnDataList.maxOfOrNull { it.lastUsedEventSeq }?.coerceAtLeast(0L) ?: 0L
            val importedMaxSeq = maxOf(entriesMaxSeq, importedEventSeqBaseline.coerceAtLeast(0L))
            val localShiftDelta: Long
            val normalizedEntries: List<LearnEntity>
            when {
                importedMaxSeq <= 0L || localSeq <= 0L -> {
                    localShiftDelta = 0L
                    normalizedEntries = learnDataList
                }
                importedMaxSeq > localSeq -> {
                    // Shift existing local entries UP onto importedMaxSeq so neither local nor
                    // imported relative event ages are distorted or clamped.
                    localShiftDelta = importedMaxSeq - localSeq
                    normalizedEntries = learnDataList
                }
                else -> {
                    // Local baseline is >= importedMaxSeq: shift imported entries UP onto localSeq
                    // while preserving relative event ages and legacy 0L rows.
                    localShiftDelta = 0L
                    val importShiftDelta = localSeq - importedMaxSeq
                    normalizedEntries = if (importShiftDelta == 0L) {
                        learnDataList
                    } else {
                        learnDataList.map { entry ->
                            if (entry.lastUsedEventSeq <= 0L) {
                                entry
                            } else {
                                entry.copy(lastUsedEventSeq = entry.lastUsedEventSeq + importShiftDelta)
                            }
                        }
                    }
                }
            }
            val targetEventSeq = maxOf(localSeq, importedMaxSeq)
            learnDao.mergeImportedEntriesWithLocalShift(
                learnDataList = normalizedEntries,
                localShiftDelta = localShiftDelta,
                targetEventSeq = targetEventSeq,
            )
            if (targetEventSeq > localSeq) {
                eventSeqCounter.updateAndGet { current -> maxOf(current, targetEventSeq) }
            }
        }
        invalidateConversionSnapshot()
    }

    suspend fun findLearnDataByInput(input: String): List<LearnResult>? =
        learnDao.findByInput(input)?.sortedBy { it.score }

    suspend fun findLearnDataByInputAndOutput(input: String, output: String): LearnEntity? =
        learnDao.findByInputAndOutput(input, output)

    suspend fun existsDuplicateForUpdate(input: String, output: String, excludeId: Int): Boolean =
        learnDao.existsDuplicateForUpdate(input, output, excludeId)

    suspend fun upsertLearnedData(
        learnData: LearnEntity,
        allowJapaneseWithSymbolsAndNumbers: Boolean = true,
    ) = upsertLearnedDataBatch(
        learnDataList = listOf(learnData),
        allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
    )

    suspend fun upsertLearnedDataBatch(
        learnDataList: List<LearnEntity>,
        allowJapaneseWithSymbolsAndNumbers: Boolean,
    ) {
        upsertLearnedDataBatchWithResult(
            learnDataList = learnDataList,
            allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
        )
    }

    /**
     * Upserts eligible entries and returns the subset of `(input, out)` keys that were newly inserted.
     */
    suspend fun upsertLearnedDataBatchWithResult(
        learnDataList: List<LearnEntity>,
        allowJapaneseWithSymbolsAndNumbers: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Set<Pair<String, String>> {
        val eligibleEntries = learnDataList.filter { entry ->
            LearningEligibilityPolicy.isEligible(
                input = entry.input,
                output = entry.out,
                allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
            )
        }
        return upsertEligibleEntries(eligibleEntries, nowMs)
    }

    // The session already checked the source types, which LearnEntity does not retain.
    internal suspend fun upsertCompletedSession(
        session: CompletedLearningSession,
        nowMs: Long,
    ): Set<Pair<String, String>> = upsertEligibleEntries(session.entries, nowMs)

    private suspend fun upsertEligibleEntries(
        eligibleEntries: List<LearnEntity>,
        nowMs: Long,
    ): Set<Pair<String, String>> {
        if (eligibleEntries.isEmpty()) return emptySet()
        val (stampedEntries, insertedKeys) = eventSeqMutex.withLock {
            ensureEventSeqInitializedLocked()
            val commitEventSeq = eventSeqCounter.incrementAndGet()
            val stamped = eligibleEntries.map { entry ->
                if (entry.lastUsedEventSeq > 0L) entry else entry.copy(lastUsedEventSeq = commitEventSeq)
            }
            val maxStampedSeq = stamped.maxOfOrNull { it.lastUsedEventSeq } ?: commitEventSeq
            if (maxStampedSeq > commitEventSeq) {
                eventSeqCounter.updateAndGet { current -> maxOf(current, maxStampedSeq) }
            }
            val inserted = learnDao.upsertLearningEntriesWithResult(stamped)
            stamped to inserted
        }
        invalidateConversionBucketsForInputs(stampedEntries.map { it.input })
        if (writesSinceLastPrune.incrementAndGet() >= PRUNE_CHECK_INTERVAL_WRITES) {
            writesSinceLastPrune.set(0)
            pruneIfOverLimit(nowMs = nowMs)
        }
        return insertedKeys
    }

    suspend fun rollbackMislearnedCommit(
        plan: LastLearnedCommitGuard.RollbackPlan,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (plan.isEmpty) return
        ensureEventSeqInitialized()
        val affectedInputs = HashSet<String>()
        for ((input, output) in plan.toDelete) {
            if (learnDao.deleteByInputAndOutput(input, output) > 0) {
                affectedInputs.add(input)
            }
        }
        for ((input, output) in plan.toPenalize) {
            if (learnDao.applyNegativeFeedback(input, output, nowMs)) {
                affectedInputs.add(input)
            }
        }
        if (affectedInputs.isNotEmpty()) {
            invalidateConversionBucketsForInputs(affectedInputs)
        }
    }

    suspend fun applyNegativeFeedback(
        input: String,
        output: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (input.isEmpty() || output.isEmpty()) return false
        val updated = learnDao.applyNegativeFeedback(input, output, nowMs)
        if (updated) {
            invalidateConversionBucketsForInputs(listOf(input))
        }
        return updated
    }

    suspend fun applyNegativeFeedbackBatch(
        rejectedPairs: List<Pair<String, String>>,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        if (rejectedPairs.isEmpty()) return 0
        val affectedInputs = HashSet<String>()
        var count = 0
        for ((input, output) in rejectedPairs.distinct()) {
            if (input.isEmpty() || output.isEmpty()) continue
            if (learnDao.applyNegativeFeedback(input, output, nowMs)) {
                affectedInputs.add(input)
                count++
            }
        }
        if (affectedInputs.isNotEmpty()) {
            invalidateConversionBucketsForInputs(affectedInputs)
        }
        return count
    }

    suspend fun pruneIfOverLimit(
        maxEntries: Int = MAX_UNIGRAM_ENTRIES,
        targetEntries: Int = PRUNE_TARGET_ENTRIES,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        var total = learnDao.countAll()
        if (total <= maxEntries) return 0

        var removed = 0
        removed += learnDao.deleteRejectedEntries()
        total = learnDao.countAll()

        if (total > targetEntries) {
            val staleCutoff = nowMs - STALE_ONE_SHOT_PHRASE_TTL_MS
            removed += learnDao.deleteStaleOneShotPhrases(staleCutoff)
            total = learnDao.countAll()
        }

        if (total > targetEntries) {
            val excess = (total - targetEntries).coerceAtLeast(0)
            if (excess > 0) {
                removed += learnDao.deleteOldestLowUsageEntries(excess)
            }
        }

        if (removed > 0) {
            invalidateConversionSnapshot()
        }
        return removed
    }

    suspend fun warmAllBucketsSnapshot() {
        ensureEventSeqInitialized()
        val current = conversionSnapshotState
        if (current.allBucketsLoaded && current.invalidatedChars.isEmpty()) return
        conversionSnapshotMutex.withLock {
            val lockedCurrent = conversionSnapshotState
            if (lockedCurrent.allBucketsLoaded && lockedCurrent.invalidatedChars.isEmpty()) return
            while (true) {
                var expectedGlobalRevision = 0L
                lateinit var expectedBucketRevisions: Map<Char, Long>
                synchronized(snapshotStateLock) {
                    expectedGlobalRevision = globalInvalidationRevision
                    expectedBucketRevisions = HashMap(bucketRevisions)
                }
                val grouped = HashMap<Char, MutableList<LearnEntity>>()
                for (row in learnDao.getAllSuspend()) {
                    val ch = row.input.firstOrNull() ?: continue
                    grouped.getOrPut(ch) { ArrayList(4) }.add(row)
                }
                val built = HashMap<Char, ConversionBucket>(grouped.size)
                for ((ch, rows) in grouped) {
                    built[ch] = buildConversionBucket(rows)
                }
                val committed = synchronized(snapshotStateLock) {
                    if (globalInvalidationRevision == expectedGlobalRevision &&
                        bucketRevisions == expectedBucketRevisions
                    ) {
                        conversionSnapshotState = ConversionSnapshotState(
                            buckets = built,
                            allBucketsLoaded = true,
                            invalidatedChars = emptySet(),
                        )
                        true
                    } else {
                        false
                    }
                }
                if (committed) return
            }
        }
    }

    fun isPredictionGuaranteedEmptyIfCached(
        prefix: String,
        limit: Int,
        strength: LearningStrength = LearningStrength.HIGH,
    ): Boolean {
        if (prefix.isEmpty() || limit <= 0 || !strength.isEnabled) return true
        if (!eventSeqInitialized) return false
        val bucket = conversionSnapshotState.bucketOrEmptyIfKnown(prefix[0]) ?: return false
        return bucket.lengthsDescending.isEmpty() || bucket.lengthsDescending[0] < prefix.length
    }

    /**
     * Predictive search ranked dynamically with [LearningScorePolicy.predictionRankCost] so
     * time-decayed recency and frequency stay accurate without mutating DB rows on read.
     */
    suspend fun predictiveSearchByInput(
        prefix: String,
        limit: Int,
        nowMs: Long = System.currentTimeMillis(),
        strength: LearningStrength = LearningStrength.HIGH,
    ): List<LearnEntity> {
        if (prefix.isEmpty() || limit <= 0 || !strength.isEnabled) return emptyList()
        val bucket = getConversionBucket(prefix[0])
        if (bucket.lengthsDescending.isEmpty() || bucket.lengthsDescending[0] < prefix.length) {
            return emptyList()
        }
        val strengthLevel = when (strength) {
            LearningStrength.HIGH -> 0
            LearningStrength.MEDIUM -> 1
            LearningStrength.LOW -> 2
            LearningStrength.OFF -> return emptyList()
        }
        val allowOneShotPhrase =
            if (prefix.length >= PersonalCandidateMerger.ONE_SHOT_PHRASE_PREDICTION_MIN_INPUT_LENGTH) 1 else 0
        val allowMediumShortExplicit =
            if (prefix.length >= PersonalCandidateMerger.MEDIUM_EXPLICIT_PREDICTION_MIN_INPUT_LENGTH) 1 else 0
        val raw = learnDao.predictiveSearchByInputForStrength(
            prefix = prefix,
            prefixUpperBound = prefix.upperBound(),
            strengthLevel = strengthLevel,
            allowOneShotPhrase = allowOneShotPhrase,
            allowMediumShortExplicit = allowMediumShortExplicit,
        )
        if (raw.isEmpty()) return emptyList()
        val eventSeq = ensureEventSeqInitialized()
        return rankAndSelectPredictions(
            raw = raw,
            prefix = prefix,
            limit = limit,
            strength = strength,
            rankCostOf = { entry ->
                LearningScorePolicy.predictionRankCost(entry, prefix.length, nowMs, strength, eventSeq)
            },
        )
    }

    private class RankedPrediction(
        val entity: LearnEntity,
        val rankCost: Int,
    )

    private inline fun rankAndSelectPredictions(
        raw: List<LearnEntity>,
        prefix: String,
        limit: Int,
        strength: LearningStrength,
        rankCostOf: (LearnEntity) -> Int,
    ): List<LearnEntity> {
        val prefixLimit = if (strength == LearningStrength.LOW) {
            minOf(limit, PersonalCandidateMerger.LOW_PREDICTION_MAX_CANDIDATES)
        } else {
            limit
        }
        if (limit <= TOP_K_INSERTION_THRESHOLD) {
            val bestExacts = ArrayList<RankedPrediction>(limit)
            val bestPrefixes = ArrayList<RankedPrediction>(prefixLimit)
            for (entry in raw) {
                if (!PersonalCandidateMerger.isEligibleLearnedPrediction(prefix, entry, strength)) {
                    continue
                }
                val isExact = entry.input == prefix
                val target = if (isExact) bestExacts else bestPrefixes
                val maxSize = if (isExact) limit else prefixLimit
                if (maxSize <= 0) continue
                val rankCost = rankCostOf(entry)
                insertBoundedTopPrediction(target, maxSize, entry, rankCost)
            }
            if (bestExacts.isEmpty() && bestPrefixes.isEmpty()) return emptyList()
            val resultSize = minOf(limit, bestExacts.size + bestPrefixes.size)
            val result = ArrayList<LearnEntity>(resultSize)
            for (item in bestExacts) {
                if (result.size >= limit) break
                result.add(item.entity)
            }
            for (item in bestPrefixes) {
                if (result.size >= limit) break
                result.add(item.entity)
            }
            return result
        }

        val exacts = ArrayList<RankedPrediction>()
        val prefixes = ArrayList<RankedPrediction>()
        for (entry in raw) {
            if (!PersonalCandidateMerger.isEligibleLearnedPrediction(prefix, entry, strength)) {
                continue
            }
            val ranked = RankedPrediction(entry, rankCostOf(entry))
            if (entry.input == prefix) {
                exacts.add(ranked)
            } else {
                prefixes.add(ranked)
            }
        }
        if (exacts.isEmpty() && prefixes.isEmpty()) return emptyList()
        exacts.sortWith(RANKED_PREDICTION_COMPARATOR)
        prefixes.sortWith(RANKED_PREDICTION_COMPARATOR)
        val result = ArrayList<LearnEntity>(minOf(limit, exacts.size + minOf(prefixes.size, prefixLimit)))
        for (item in exacts) {
            if (result.size >= limit) break
            result.add(item.entity)
        }
        val prefixTake = minOf(prefixes.size, prefixLimit)
        for (idx in 0 until prefixTake) {
            if (result.size >= limit) break
            result.add(prefixes[idx].entity)
        }
        return result
    }

    private fun insertBoundedTopPrediction(
        selected: ArrayList<RankedPrediction>,
        maxSize: Int,
        entry: LearnEntity,
        rankCost: Int,
    ) {
        val currentSize = selected.size
        if (currentSize == maxSize) {
            val worst = selected[currentSize - 1]
            if (compareRankedPrediction(rankCost, entry, worst.rankCost, worst.entity) >= 0) {
                return
            }
        }
        var insertion = currentSize
        while (insertion > 0) {
            val prev = selected[insertion - 1]
            if (compareRankedPrediction(rankCost, entry, prev.rankCost, prev.entity) >= 0) {
                break
            }
            insertion--
        }
        if (currentSize == maxSize) {
            selected.removeAt(maxSize - 1)
        }
        selected.add(insertion, RankedPrediction(entry, rankCost))
    }

    private fun compareRankedPrediction(
        costA: Int,
        a: LearnEntity,
        costB: Int,
        b: LearnEntity,
    ): Int {
        if (costA != costB) return costA.compareTo(costB)
        if (a.lastUsedAt != b.lastUsedAt) return b.lastUsedAt.compareTo(a.lastUsedAt)
        val lenCmp = a.input.length.compareTo(b.input.length)
        if (lenCmp != 0) return lenCmp
        if (a.score != b.score) return a.score.compareTo(b.score)
        return (b.id ?: 0).compareTo(a.id ?: 0)
    }

    suspend fun findCommonPrefixes(searchTerm: String): List<LearnEntity> {
        val firstCharacter = searchTerm.firstOrNull() ?: return emptyList()
        val bucket = getConversionBucket(firstCharacter)
        val termLength = searchTerm.length
        var result: MutableList<LearnEntity>? = null
        for (len in bucket.lengthsDescending) {
            if (len > termLength) continue
            val matches = bucket.byLength[len]?.get(searchTerm.substring(0, len)) ?: continue
            val target = result ?: ArrayList<LearnEntity>(matches.size).also { result = it }
            target.addAll(matches)
        }
        return result ?: emptyList()
    }

    suspend fun findExactMatchesForConversion(input: String): List<LearnEntity> {
        val firstCharacter = input.firstOrNull() ?: return emptyList()
        val bucket = getConversionBucket(firstCharacter)
        return bucket.byLength[input.length]?.get(input).orEmpty()
    }

    fun isSupportedForResidentSuffix(): Boolean = true

    /**
     * Zero-substring-on-miss lookup of all learned entries ending at [endPos] inside [fullInput].
     * Returns pairs of (sPos, LearnEntity).
     */
    suspend fun findSuffixMatchesForConversion(
        fullInput: String,
        endPos: Int,
    ): List<Pair<Int, LearnEntity>> {
        if (endPos <= 0 || endPos > fullInput.length) return emptyList()
        var result: MutableList<Pair<Int, LearnEntity>>? = null
        for (sPos in 0 until endPos) {
            val len = endPos - sPos
            val bucket = getConversionBucket(fullInput[sPos])
            val mapForLen = bucket.byLength[len] ?: continue
            val sub = fullInput.substring(sPos, endPos)
            val matches = mapForLen[sub] ?: continue
            val target = result ?: ArrayList<Pair<Int, LearnEntity>>(matches.size).also { result = it }
            for (entity in matches) {
                target.add(sPos to entity)
            }
        }
        return result ?: emptyList()
    }

    fun all(): Flow<List<LearnEntity>> = learnDao.all()

    suspend fun allSuspend(): List<LearnEntity> = learnDao.getAllSuspend()

    suspend fun delete(learnData: LearnEntity) {
        ensureEventSeqInitialized()
        learnDao.delete(learnData)
        invalidateConversionBucketsForInputs(listOf(learnData.input))
    }

    suspend fun deleteAll() {
        eventSeqMutex.withLock {
            learnDao.deleteAllWithEventSeqReset()
            eventSeqCounter.set(0L)
            eventSeqInitialized = true
        }
        invalidateConversionSnapshot()
    }

    suspend fun deleteByInput(input: String): Int {
        ensureEventSeqInitialized()
        return learnDao.deleteByInput(input)
            .also { invalidateConversionBucketsForInputs(listOf(input)) }
    }

    suspend fun deleteByInputAndOutput(input: String, output: String): Int {
        ensureEventSeqInitialized()
        return learnDao.deleteByInputAndOutput(input, output)
            .also { invalidateConversionBucketsForInputs(listOf(input)) }
    }

    suspend fun deleteMatchingEntries(pairs: List<Pair<String, String>>): List<Pair<String, String>> {
        if (pairs.isEmpty()) return emptyList()
        ensureEventSeqInitialized()
        val deleted = mutableListOf<Pair<String, String>>()
        for ((input, output) in pairs.distinct()) {
            if (input.isEmpty() || output.isEmpty()) continue
            if (learnDao.deleteByInputAndOutput(input, output) > 0) {
                deleted += input to output
            }
        }
        if (deleted.isNotEmpty()) {
            invalidateConversionBucketsForInputs(deleted.map { it.first })
        }
        return deleted
    }

    suspend fun update(learnData: LearnEntity) {
        learnDao.updateLearnedData(learnData)
        invalidateConversionSnapshot()
    }

    suspend fun updateSafely(learnData: LearnEntity): LearnUpdateResult {
        return try {
            val id = learnData.id ?: return LearnUpdateResult.Error
            if (existsDuplicateForUpdate(learnData.input, learnData.out, id)) {
                return LearnUpdateResult.Duplicate
            }
            update(learnData)
            LearnUpdateResult.Updated
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteConstraintException) {
            LearnUpdateResult.Duplicate
        } catch (_: Exception) {
            LearnUpdateResult.Error
        }
    }

    private suspend fun getConversionBucket(firstCharacter: Char): ConversionBucket {
        if (!eventSeqInitialized) {
            ensureEventSeqInitialized()
        }
        conversionSnapshotState.bucketOrEmptyIfKnown(firstCharacter)?.let { return it }
        conversionSnapshotMutex.withLock {
            conversionSnapshotState.bucketOrEmptyIfKnown(firstCharacter)?.let { return it }
            while (true) {
                var expectedGlobalRevision = 0L
                var expectedBucketRevision = 0L
                synchronized(snapshotStateLock) {
                    expectedGlobalRevision = globalInvalidationRevision
                    expectedBucketRevision = bucketRevisions[firstCharacter] ?: 0L
                }
                val bucket = buildConversionBucket(
                    learnDao.findByInputPrefix(
                        firstCharacter.toString(),
                        firstCharacter.toString().upperBound(),
                    )
                )
                val committed = synchronized(snapshotStateLock) {
                    if (
                        globalInvalidationRevision == expectedGlobalRevision &&
                        (bucketRevisions[firstCharacter] ?: 0L) == expectedBucketRevision
                    ) {
                        val prev = conversionSnapshotState
                        conversionSnapshotState = ConversionSnapshotState(
                            buckets = prev.buckets + (firstCharacter to bucket),
                            allBucketsLoaded = prev.allBucketsLoaded,
                            invalidatedChars = if (firstCharacter in prev.invalidatedChars) {
                                prev.invalidatedChars - firstCharacter
                            } else {
                                prev.invalidatedChars
                            },
                        )
                        true
                    } else {
                        false
                    }
                }
                if (committed) return bucket
            }
        }
    }

    private fun buildConversionBucket(words: List<LearnEntity>): ConversionBucket {
        if (words.isEmpty()) {
            return EMPTY_BUCKET
        }
        val byLength = HashMap<Int, HashMap<String, MutableList<LearnEntity>>>()
        for (word in words) {
            val lenMap = byLength.getOrPut(word.input.length) { HashMap() }
            lenMap.getOrPut(word.input) { ArrayList(2) }.add(word)
        }
        val lengthsDescending = byLength.keys.sortedDescending().toIntArray()
        return ConversionBucket(byLength = byLength, lengthsDescending = lengthsDescending)
    }

    private suspend fun invalidateConversionBucketsForInputs(inputs: Iterable<String>) {
        val affectedChars = inputs.mapNotNullTo(HashSet()) { it.firstOrNull() }
        if (affectedChars.isEmpty()) {
            conversionRevisionCounter.incrementAndGet()
            return
        }
        synchronized(snapshotStateLock) {
            conversionRevisionCounter.incrementAndGet()
            for (ch in affectedChars) {
                bucketRevisions[ch] = (bucketRevisions[ch] ?: 0L) + 1L
            }
            val prev = conversionSnapshotState
            if (prev.buckets.isNotEmpty() || prev.allBucketsLoaded) {
                val updatedBuckets = if (prev.buckets.isNotEmpty()) {
                    HashMap(prev.buckets).apply {
                        for (ch in affectedChars) {
                            remove(ch)
                        }
                    }
                } else {
                    prev.buckets
                }
                val updatedInvalidated = if (prev.allBucketsLoaded) {
                    prev.invalidatedChars + affectedChars
                } else {
                    prev.invalidatedChars
                }
                conversionSnapshotState = ConversionSnapshotState(
                    buckets = updatedBuckets,
                    allBucketsLoaded = prev.allBucketsLoaded,
                    invalidatedChars = updatedInvalidated,
                )
            }
        }
    }

    private fun invalidateConversionSnapshot() {
        synchronized(snapshotStateLock) {
            conversionRevisionCounter.incrementAndGet()
            globalInvalidationRevision++
            conversionSnapshotState = ConversionSnapshotState(
                buckets = emptyMap(),
                allBucketsLoaded = false,
                invalidatedChars = emptySet(),
            )
        }
    }

    companion object {
        private val EMPTY_BUCKET = ConversionBucket(byLength = emptyMap(), lengthsDescending = IntArray(0))
        const val MAX_UNIGRAM_ENTRIES = 8_000
        const val PRUNE_TARGET_ENTRIES = 7_000
        const val PRUNE_CHECK_INTERVAL_WRITES = 50
        const val STALE_ONE_SHOT_PHRASE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        private const val TOP_K_INSERTION_THRESHOLD = 64
        private val RANKED_PREDICTION_COMPARATOR = Comparator<RankedPrediction> { a, b ->
            if (a.rankCost != b.rankCost) return@Comparator a.rankCost.compareTo(b.rankCost)
            if (a.entity.lastUsedAt != b.entity.lastUsedAt) {
                return@Comparator b.entity.lastUsedAt.compareTo(a.entity.lastUsedAt)
            }
            val lenCmp = a.entity.input.length.compareTo(b.entity.input.length)
            if (lenCmp != 0) return@Comparator lenCmp
            if (a.entity.score != b.entity.score) return@Comparator a.entity.score.compareTo(b.entity.score)
            (b.entity.id ?: 0).compareTo(a.entity.id ?: 0)
        }
    }
}

private fun String.upperBound(): String = this + '\uFFFF'

enum class LearnUpdateResult {
    Updated,
    Duplicate,
    Error,
}
