package com.kazumaproject.markdownhelperkeyboard.converter.candidate

/**
 * Balances exact-reading clean candidates (`correctionMask == 0`) and `PURE_OMISSION`
 * candidates (`correctionMask == ConversionCorrection.OMISSION`) inside a fixed rerank/display
 * quota when the Rank #1 exact-length incumbent is already clean.
 *
 * Why this is needed:
 * - Reserving all 5 non-prediction slots strictly for `correctionMask == 0` starves valid
 *   dakuten/sokuon omission rescues (`国産の` + `だいすで` -> `大豆で`, `たんたいで` -> `団体で`,
 *   `こうけい` -> `合計`, `しんく` -> `寝具`).
 * - Leaving slots purely in raw Viterbi order lets multi-node omission splices (`第ずで`,
 *   `第ずデ`, `第ず出`) consume 4 of 5 slots and starve exact-reading homophones (`台子で`, etc.)
 *   out of Nazuna's K=5 pool under both prediction ON and OFF.
 *
 * Policy (only when `candidates[0].correctionMask == ConversionCorrection.NONE` and
 * `targetSlots >= 3`):
 * 1. Always keep `candidates[0]` as Rank #1.
 * 2. Guarantee at least [MIN_CLEAN_QUOTA] (3, capped to `targetSlots`) clean exact-reading
 *    candidates inside the first [targetSlots] entries whenever available.
 * 3. Fill remaining quota slots in original Viterbi order from remaining clean candidates and
 *    stem-diverse `PURE_OMISSION` candidates (up to `targetSlots - minClean`), so distinct
 *    omission homophones (`大豆で`) are not crowded out by near-duplicate omission splices
 *    (`第ずデ`, `第ず出`).
 * 4. Fill any leftover slots with deferred duplicate-stem omissions, then `JAPANESE_FLICK` /
 *    other corrected candidates.
 * 5. Preserve the original relative Viterbi ordering among the selected [targetSlots] entries,
 *    followed by all remaining candidates in their original order.
 */
internal object CleanOmissionQuotaPolicy {

    const val MIN_CLEAN_QUOTA: Int = 3

    fun prioritize(
        candidates: List<Candidate>,
        targetSlots: Int,
        minCleanQuota: Int = MIN_CLEAN_QUOTA,
    ): List<Candidate> {
        if (candidates.size <= 2 || targetSlots <= 2) return candidates
        val top = candidates[0]
        if (top.correctionMask != ConversionCorrection.NONE) return candidates

        val effectiveTarget = minOf(targetSlots, candidates.size)
        val effectiveMinClean = minCleanQuota.coerceIn(1, effectiveTarget)

        val selectedIndices = LinkedHashSet<Int>(effectiveTarget * 2)
        val selectedSurfaces = HashSet<String>(effectiveTarget * 2)
        fun trySelect(idx: Int): Boolean {
            if (selectedIndices.size >= effectiveTarget) return false
            val surface = candidates[idx].string
            if (!selectedSurfaces.add(surface)) return false
            selectedIndices.add(idx)
            return true
        }

        // 1. Always pin Rank #1 clean incumbent.
        trySelect(0)

        // 2. Guarantee up to `effectiveMinClean` exact-reading clean candidates.
        var cleanSelected = 1
        for (i in 1 until candidates.size) {
            if (cleanSelected >= effectiveMinClean || selectedIndices.size >= effectiveTarget) break
            if (candidates[i].correctionMask == ConversionCorrection.NONE && trySelect(i)) {
                cleanSelected++
            }
        }

        // 3. Fill remaining quota slots in Viterbi order with remaining clean candidates and
        //    stem-diverse PURE_OMISSION candidates (deferring duplicate-stem omissions and flicks).
        val seenOmissionStems = HashSet<String>(4)
        val deferredOmissionIndices = ArrayList<Int>(4)
        val flickOrOtherIndices = ArrayList<Int>(4)
        for (i in 1 until candidates.size) {
            if (selectedIndices.size >= effectiveTarget) break
            if (i in selectedIndices) continue
            val c = candidates[i]
            when (c.correctionMask) {
                ConversionCorrection.NONE -> trySelect(i)
                ConversionCorrection.OMISSION -> {
                    val stem = omissionStemKey(c.string)
                    if (stem != null && !seenOmissionStems.add(stem)) {
                        deferredOmissionIndices.add(i)
                    } else {
                        trySelect(i)
                    }
                }
                else -> flickOrOtherIndices.add(i)
            }
        }

        // 4. Fill any still-open quota slots from deferred duplicate-stem omissions, then flicks.
        for (i in deferredOmissionIndices) {
            if (selectedIndices.size >= effectiveTarget) break
            trySelect(i)
        }
        for (i in flickOrOtherIndices) {
            if (selectedIndices.size >= effectiveTarget) break
            trySelect(i)
        }

        // Fast path: if selection is already the exact prefix [0 until selectedIndices.size], keep list.
        val sortedSelected = selectedIndices.sorted()
        var isIdentityPrefix = true
        for (pos in sortedSelected.indices) {
            if (sortedSelected[pos] != pos) {
                isIdentityPrefix = false
                break
            }
        }
        if (isIdentityPrefix) return candidates

        // 5. Emit selected quota in original relative Viterbi order, then all remaining candidates.
        val out = ArrayList<Candidate>(candidates.size)
        for (idx in sortedSelected) {
            out.add(candidates[idx])
        }
        for (i in candidates.indices) {
            if (i !in selectedIndices) {
                out.add(candidates[i])
            }
        }
        return out
    }

    private fun omissionStemKey(surface: String): String? =
        if (surface.length >= 3) surface.substring(0, surface.length - 1) else null
}
