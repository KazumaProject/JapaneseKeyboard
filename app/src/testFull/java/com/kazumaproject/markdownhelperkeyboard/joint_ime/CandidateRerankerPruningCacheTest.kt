package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateRerankerPruningCacheTest {

    private fun item(surface: String, score: Int, reading: String = "りょういきです") = RerankCandidateInput(
        candidate = Candidate(
            string = surface,
            type = CANDIDATE_TYPE_CONVERSION,
            length = reading.length.toUByte(),
            score = score,
            yomi = reading,
            fullLength = reading.length,
        ),
        surface = surface,
        reading = reading,
        viterbiCost = score,
        typoChannelCost = 0f,
        predictedExtraChars = 0,
        isUserOrLearnedExact = false,
        isStandaloneUnigram = false,
    )

    @Test
    fun cachedRerankOutcome_hitsWhenPrunedSurfacesFormExactPartition() {
        val good1 = item("領域です", 5000)
        val good2 = item("領域ですか", 5500)
        val bad = item("料域です", 7500)
        val candidates = listOf(good1, good2, bad)
        val kept = listOf(good1.candidate, good2.candidate)
        val entry = CandidateRerankerProvider.CachedRerankEntry(
            selections = CandidateRerankerProvider.encodeRerankCacheSelection(kept, candidates),
            prunedSurfaces = setOf("料域です"),
        )

        val resolved = CandidateRerankerProvider.resolveRerankCacheOutcome(entry, candidates)
        assertNotNull("Expected cache hit when kept + pruned == candidates.size", resolved)
        assertEquals(listOf("領域です", "領域ですか"), resolved!!.candidates.map { it.string })
        assertEquals(setOf("料域です"), resolved.prunedSurfaces)

        // Legacy selection-only check would miss because kept.size < candidates.size
        assertNull(CandidateRerankerProvider.resolveRerankCacheSelection(entry.selections, candidates))

        // Invalid entry where pruned surface overlaps kept selection must miss safely
        val overlapping = entry.copy(prunedSurfaces = setOf("領域です"))
        assertNull(CandidateRerankerProvider.resolveRerankCacheOutcome(overlapping, candidates))

        // Invalid entry missing a surface must miss safely
        val missingSurface = entry.copy(prunedSurfaces = setOf("存在しない"))
        assertNull(CandidateRerankerProvider.resolveRerankCacheOutcome(missingSurface, candidates))

        // Incomplete partition (kept + pruned != candidates.size) must miss safely
        val incomplete = entry.copy(prunedSurfaces = emptySet())
        assertNull(CandidateRerankerProvider.resolveRerankCacheOutcome(incomplete, candidates))
    }

    @Test
    fun cachedExclusionsInvalidateWhenPruningProtectionChanges() {
        val first = item("領域です", 5000)
        val second = item("料域です", 7500)
        val table = PosClassTable(
            LongArray(10) { if (it == 7) PosClassFlags.PROPER_NOUN_PERSON else 0L },
            ShortArray(10),
        )
        fun key(c: RerankCandidateInput) = CandidateRerankerProvider.buildRerankCacheKey(
            "", "", first.reading, "standard", listOf(first, c), table,
        )
        fun pruned(c: RerankCandidateInput) = JointCandidateFusion.fuseAndRankWithPruning(
            candidates = listOf(first, c),
            lmScores = floatArrayOf(-8f, -17.5f),
            posClassTable = table,
        )!!.prunedSurfaces

        assertEquals(setOf(second.surface), pruned(second))
        for (protected in listOf(
            second.candidate.copy(hasProperNounPerson = true),
            second.candidate.copy(leftId = 7),
            second.candidate.copy(type = CANDIDATE_TYPE_LEARNED_DICTIONARY),
            second.candidate.copy(dictionaryOrigins = setOf(CandidateDictionaryOrigin.LEARNED_DICTIONARY)),
        )) {
            val updated = second.copy(candidate = protected)
            assertTrue(pruned(updated).isEmpty())
            assertNotEquals(key(second), key(updated))
        }
    }

    @Test
    fun boundedLruCachePattern_capsAt64EntriesAndClearsCleanly() {
        val cache = object : LinkedHashMap<String, CandidateRerankerProvider.CachedRerankEntry>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CandidateRerankerProvider.CachedRerankEntry>?,
            ): Boolean = size > 64
        }
        repeat(200) { idx ->
            cache["key-$idx"] = CandidateRerankerProvider.CachedRerankEntry(
                selections = listOf(CandidateRerankerProvider.CachedRerankSelection("候補$idx", 0)),
                prunedSurfaces = setOf("破綻$idx"),
            )
        }
        assertEquals("LRU cache must stay bounded at 64 entries", 64, cache.size)
        assertTrue("Oldest keys must be evicted", "key-0" !in cache)
        assertTrue("Newest keys must remain", "key-199" in cache)
        cache.clear()
        assertEquals(0, cache.size)
    }
}
