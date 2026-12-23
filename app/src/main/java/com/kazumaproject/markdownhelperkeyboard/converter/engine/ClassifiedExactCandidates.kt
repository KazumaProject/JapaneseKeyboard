package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.ScoredWholeInputCandidate
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory

/** Whole-input matches compete in the main conversion group, independently of search limits. */
internal object ClassifiedExactCandidates {
    private data class MergeResult(
        val candidates: List<Candidate>,
        val wholeInputSurfaces: Set<String> = emptySet(),
        val matched: Set<String> = emptySet(),
    )

    fun merge(
        input: String,
        candidates: List<Candidate>,
        dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
        enabledCategories: Set<DictionaryCategory>,
        scoreCandidate: (Candidate) -> ScoredWholeInputCandidate,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        primaryCandidateCount: Int = candidates.size,
        classifiedIndex: ClassifiedDictionarySearchIndex? = null,
    ): List<Candidate> = mergeCandidates(input, candidates, dictionaries, enabledCategories,
        scoreCandidate, candidateSegmentCollector, primaryCandidateCount, emptySet(), classifiedIndex).candidates

    fun merge(
        input: String,
        result: BunsetsuCandidateResult,
        dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
        enabledCategories: Set<DictionaryCategory>,
        scoreCandidate: (Candidate) -> ScoredWholeInputCandidate,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        primaryCandidateCount: Int = result.candidates.size,
        classifiedIndex: ClassifiedDictionarySearchIndex? = null,
    ): BunsetsuCandidateResult {
        val merged = mergeCandidates(input, result.candidates, dictionaries, enabledCategories,
            scoreCandidate, candidateSegmentCollector, primaryCandidateCount, result.systemNgramMatchedCandidates, classifiedIndex)
        if (merged.candidates === result.candidates) return result
        val patterns = if (merged.wholeInputSurfaces.isEmpty()) result.splitPatternByCandidateString else {
            result.splitPatternByCandidateString.toMutableMap().apply {
                merged.wholeInputSurfaces.forEach { put(it, emptyList()) }
            }
        }
        return result.copy(candidates = merged.candidates, splitPatternByCandidateString = patterns,
            systemNgramMatchedCandidates = result.systemNgramMatchedCandidates + merged.matched)
    }

    fun mergePrecomputedMatches(
        input: String,
        candidates: List<Candidate>,
        finalMatches: Map<String, Candidate>,
        selectedNodeMatches: Set<String> = emptySet(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        primaryCandidateCount: Int = candidates.size,
    ): List<Candidate> = applyPrecomputedMatches(
        input = input,
        candidates = candidates,
        finalMatches = finalMatches,
        selectedNodeMatches = selectedNodeMatches,
        candidateSegmentCollector = candidateSegmentCollector,
        primaryCandidateCount = primaryCandidateCount,
        systemNgramMatched = emptySet(),
    ).candidates

    fun mergePrecomputedMatches(
        input: String,
        result: BunsetsuCandidateResult,
        finalMatches: Map<String, Candidate>,
        selectedNodeMatches: Set<String> = emptySet(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        primaryCandidateCount: Int = result.candidates.size,
    ): BunsetsuCandidateResult {
        val merged = applyPrecomputedMatches(
            input = input,
            candidates = result.candidates,
            finalMatches = finalMatches,
            selectedNodeMatches = selectedNodeMatches,
            candidateSegmentCollector = candidateSegmentCollector,
            primaryCandidateCount = primaryCandidateCount,
            systemNgramMatched = result.systemNgramMatchedCandidates,
        )
        if (merged.candidates === result.candidates) return result
        val patterns = if (merged.wholeInputSurfaces.isEmpty()) result.splitPatternByCandidateString else {
            result.splitPatternByCandidateString.toMutableMap().apply {
                merged.wholeInputSurfaces.forEach { put(it, emptyList()) }
            }
        }
        return result.copy(
            candidates = merged.candidates,
            splitPatternByCandidateString = patterns,
            systemNgramMatchedCandidates = result.systemNgramMatchedCandidates + merged.matched,
        )
    }

    private fun mergeCandidates(
        input: String,
        candidates: List<Candidate>,
        dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
        enabledCategories: Set<DictionaryCategory>,
        scoreCandidate: (Candidate) -> ScoredWholeInputCandidate,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        primaryCandidateCount: Int,
        systemNgramMatched: Set<String>,
        classifiedIndex: ClassifiedDictionarySearchIndex? = null,
    ): MergeResult {
        if (input.isEmpty() || enabledCategories.isEmpty() || dictionaries.isEmpty()) return MergeResult(candidates)
        val index = classifiedIndex ?: ClassifiedDictionarySearchIndex.build(dictionaries)
        val bucket = index.bucketFor(input[0]) ?: return MergeResult(candidates)
        val entries = index.entries
        val isSingleChar = input.length == 1
        val w1: Int
        val m1: Long
        val w2: Int
        val m2: Long
        if (!isSingleChar) {
            val h1 = ClassifiedDictionarySearchIndex.bloomHash1(input[0], input[1])
            val h2 = ClassifiedDictionarySearchIndex.bloomHash2(input[0], input[1])
            w1 = h1 ushr 6
            m1 = 1L shl (h1 and 63)
            w2 = h2 ushr 6
            m2 = 1L shl (h2 and 63)
        } else {
            w1 = 0; m1 = 0L; w2 = 0; m2 = 0L
        }
        var matches: LinkedHashMap<String, Candidate>? = null
        var selectedNodeMatches: HashSet<String>? = null
        var k = 0
        while (k < bucket.size) {
            val entry = entries[bucket[k]]
            val d1Node = bucket[k + 1]
            val d1Leaf = bucket[k + 2] != 0
            k += ClassifiedDictionarySearchIndex.BUCKET_STRIDE
            val category = entry.category
            if (category !in enabledCategories) continue
            val node = if (isSingleChar) {
                if (d1Leaf) d1Node else -1
            } else {
                if (!entry.mayHavePrefix2(w1, m1, w2, m2)) continue
                entry.data.yomiTrie.getNodeIndexFromDepth1(d1Node, input, entry.data.succinctBitVectorLBSYomi)
            }
            if (node <= 0) continue
            val data = entry.data
            val term = data.yomiTrie.getTermId(node, data.succinctBitVectorIsLeafYomi)
            if (term < 0) continue
            val labels = entry.categoryLabels
            val matchMap = matches ?: LinkedHashMap<String, Candidate>().also { matches = it }
            val selectedSet = selectedNodeMatches ?: HashSet<String>().also { selectedNodeMatches = it }
            for (token in data.tokenArray.getListDictionaryByYomiTermId(term, data.succinctBitVectorTokenArray)) {
                val pos = token.posTableIndex.toInt()
                val surface = data.surfaceFor(token.nodeId, input)
                val scored = scoreCandidate(Candidate(
                    string = surface, type = 1, length = input.length.toUByte(),
                    score = token.wordCost.toInt(), yomi = input,
                    leftId = data.tokenArray.leftIds[pos], rightId = data.tokenArray.rightIds[pos],
                    dictionaryCategories = labels,
                ))
                val previous = matchMap[surface]
                val categories = previous?.dictionaryCategories?.plus(category) ?: labels
                val useScored = previous == null || scored.candidate.score < previous.score
                if (useScored) {
                    if (scored.systemNgramMatched) selectedSet.add(surface) else selectedSet.remove(surface)
                }
                val winner = if (useScored) scored.candidate else requireNotNull(previous)
                val standalone = previous?.standaloneUnigramMatched == true || scored.candidate.standaloneUnigramMatched
                if (standalone) selectedSet.add(surface)
                matchMap[surface] = if (winner.dictionaryCategories == categories && winner.standaloneUnigramMatched == standalone) winner
                    else winner.copy(dictionaryCategories = categories, standaloneUnigramMatched = standalone)
            }
        }
        val finalMatches = matches ?: return MergeResult(candidates)
        return applyPrecomputedMatches(
            input = input,
            candidates = candidates,
            finalMatches = finalMatches,
            selectedNodeMatches = selectedNodeMatches ?: emptySet(),
            candidateSegmentCollector = candidateSegmentCollector,
            primaryCandidateCount = primaryCandidateCount,
            systemNgramMatched = systemNgramMatched,
        )
    }

    private fun applyPrecomputedMatches(
        input: String,
        candidates: List<Candidate>,
        finalMatches: Map<String, Candidate>,
        selectedNodeMatches: Set<String>,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        primaryCandidateCount: Int,
        systemNgramMatched: Set<String>,
    ): MergeResult {
        if (finalMatches.isEmpty()) return MergeResult(candidates)
        val matched = systemNgramMatched.toMutableSet()
        if (selectedNodeMatches.isNotEmpty()) {
            matched.addAll(selectedNodeMatches)
        }
        val comparator = compareByDescending<Candidate> { it.standaloneUnigramMatched || it.string in matched }
            .thenBy { it.score }.thenBy { it.string }
        val bestExisting = HashMap<String, Int>()
        for (index in 0 until primaryCandidateCount) {
            val candidate = candidates[index]
            if (candidate.string !in finalMatches || candidate.sourceId != null || candidate.presentation != null ||
                candidate.commitText != candidate.string || candidate.effectiveLength != input.length ||
                (candidate.yomi != null && candidate.yomi != input)) continue
            val previous = bestExisting[candidate.string]
            if (previous == null || comparator.compare(candidate, candidates[previous]) < 0) bestExisting[candidate.string] = index
        }
        val primary = ArrayList<Candidate>(primaryCandidateCount + finalMatches.size)
        primary.addAll(candidates.subList(0, primaryCandidateCount))
        val wholeInput = LinkedHashSet<String>()
        for ((surface, exact) in finalMatches) {
            val index = bestExisting[surface]
            val existing = index?.let { candidates[it] }
            val labels = exact.dictionaryCategories + existing?.dictionaryCategories.orEmpty()
            if (existing != null && comparator.compare(existing, exact) <= 0) {
                val standalone = existing.standaloneUnigramMatched || exact.standaloneUnigramMatched
                if (existing.dictionaryCategories != labels || standalone != existing.standaloneUnigramMatched) {
                    primary[index] = existing.copy(dictionaryCategories = labels, standaloneUnigramMatched = standalone)
                }
            } else {
                val winner = if (labels == exact.dictionaryCategories) exact else exact.copy(dictionaryCategories = labels)
                if (index == null) primary.add(winner) else primary[index] = winner
                wholeInput.add(surface)
                candidateSegmentCollector?.put(surface, listOf(CandidateConversionSegment(0, input.length, surface)))
            }
        }
        primary.sortWith(comparator)
        primary.addAll(candidates.subList(primaryCandidateCount, candidates.size))
        return MergeResult(primary, wholeInput, matched)
    }
}
