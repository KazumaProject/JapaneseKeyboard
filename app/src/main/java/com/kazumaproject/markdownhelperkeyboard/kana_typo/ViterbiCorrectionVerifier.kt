package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.graph.KanaFlickLayout

/**
 * Model-agnostic hybrid verifier that validates Top-K neural reading candidates using
 * `KanaKanjiEngine` Viterbi conversion costs (`Candidate.score`, lower = better).
 *
 * Rules:
 * 1. If the original reading contains unconverted ASCII romaji residue (`a-z`) and a corrected
 *    reading resolves it to clean kana, accept candidates ranked by Viterbi cost + neural prior.
 * 2. Otherwise (both readings are kana):
 *    - Require a clear Viterbi cost improvement (`originalScore - correctedScore >= minImprovement`)
 *      for medium-confidence, 2-axis, or Top-K branched candidates — rejecting spurious edits on clean text.
 *    - For very high neural confidence (`>= highConfidenceThreshold`), still reject edits that
 *      severely degrade Viterbi conversion cost (`costDelta < -highConfidenceMaxPenalty`).
 * 3. Rank surviving candidates by combined Viterbi + neural score and emit up to [maxCorrectionCandidates]
 *    distinct `[校正]` candidates.
 */
object ViterbiCorrectionVerifier {

    data class Config(
        /** Minimum Viterbi cost improvement (`originalScore - correctedScore`) for medium/branched candidates. */
        val minViterbiImprovement: Int = 200,
        /** Strict Viterbi improvement required for soft dakuten/handakuten rescue candidates (`viaSoftRescue`). */
        val softRescueMinImprovement: Int = 2400,
        /** Neural confidence above which minor Viterbi cost fluctuations are tolerated (e.g. dakuten/length edits). */
        val highConfidenceThreshold: Float = 0.90f,
        /** Maximum allowed Viterbi cost worsening even for very high neural confidence. */
        val highConfidenceMaxPenalty: Int = 1200,
        /** Extra allowance per inserted character (`lengthDelta > 0`) when per-char cost improves clearly. */
        val omissionLengthAllowance: Int = 120,
        /** Minimum per-char Viterbi cost improvement required to grant [omissionLengthAllowance]. */
        val minPerCharOmissionImprovement: Int = 90,
        /** Minimum per-char Viterbi cost improvement required for `$DELETE` (`lengthDelta < 0`) to prevent length-bias deletions on clean words. */
        val minPerCharDeleteImprovement: Int = 185,
        /** Require strong Viterbi improvement when an exploratory low-confidence branch edits a low-cost proper-noun/clean reading. */
        val healthyReadingMaxPerCharCost: Int = 1550,
        val healthyReadingMinUncertainImprovement: Int = 2600,
        /** Minimum Viterbi improvement for medium-confidence branched edits (`0.60 <= conf < 0.80`). */
        val mediumBranchMinImprovement: Int = 1100,
        /** Minimum Viterbi improvement for low-confidence exploratory branches (`conf < 0.60`). */
        val lowBranchMinImprovement: Int = 2500,
        /** Short-word (`<= 6` chars) minimum Viterbi improvement unless high-confidence primary edit. */
        val shortWordMinUncertainImprovement: Int = 2800,
        /** Estimated Layer-2 LOUDS/omission offset per char diff so neural compares apples-to-apples against already-fixed Layer-2 matches. */
        val layer2OffsetPerEditEstimate: Int = 2900,
        /** Maximum Layer-2 offset deduction cap. */
        val layer2OffsetMaxDeduction: Int = 6500,
        /** Weight converting neural confidence (0..1) into Viterbi-scale ranking bonus (lower = better). */
        val neuralScoreBonusScale: Float = 1500f,
        /** Extra penalty if a candidate fails to resolve ASCII letters that existed in the input. */
        val unresolvedAsciiPenalty: Int = 8000,
        /** Maximum number of `[校正]` candidates to return. */
        val maxCorrectionCandidates: Int = KanaTypoCandidateMerger.MAX_CORRECTION_CANDIDATES,
    )

    data class EvaluatedReading(
        val readingCandidate: ReadingCandidate,
        val convertedCandidates: List<Candidate>,
    )

    data class VerifiedCandidate(
        val candidate: Candidate,
        val readingCandidate: ReadingCandidate,
        val viterbiScore: Int,
        val costImprovement: Int,
        val combinedRankScore: Int,
        val suggestionOnly: Boolean = false,
    )

    // The initial particle discount ranks alternative segmentations of one reading.
    // Compare different readings on their unadjusted connection costs instead.
    private fun Candidate.forVerification(): Candidate {
        if (initialParticleDiscount == 0) return this
        return copy(
            score = (score.toLong() + initialParticleDiscount).toCost(),
            initialParticleDiscount = 0,
        )
    }

    private fun Long.toCost(): Int = coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    fun verifyAndSelect(
        originalInput: String,
        originalNormalized: String,
        originalConverted: List<Candidate>,
        evaluatedReadings: List<EvaluatedReading>,
        config: Config = Config(),
    ): List<VerifiedCandidate> {
        if (evaluatedReadings.isEmpty()) return emptyList()

        val originalBest = bestFullCandidate(originalConverted)?.forVerification()
        val rawOriginalScore = originalBest?.score ?: FALLBACK_ORIGINAL_SCORE
        val layer2ResolvedYomi = originalBest?.yomi
        val layer2EditCount = if (
            layer2ResolvedYomi != null &&
            layer2ResolvedYomi.isNotEmpty() &&
            layer2ResolvedYomi != originalNormalized &&
            layer2ResolvedYomi.length == originalNormalized.length
        ) {
            countPositionalDiffs(originalNormalized, layer2ResolvedYomi)
        } else {
            0
        }
        val originalScore = rawOriginalScore
        // Estimated unpenalized Layer-2 score, used ONLY when comparing neural same-length
        // replacements (or uncertain branches) against an already-resolved Layer-2 match,
        // so neural structural fixes (`$APPEND`/`$DELETE`/`$SWAP_NEXT` with >= 0.85 confidence)
        // are NEVER blocked by a desperate Layer-2 hack (`ばすでいきす` -> `バス停キス`).
        val fairLayer2Score = if (layer2EditCount > 0) {
            val deduction = (layer2EditCount * config.layer2OffsetPerEditEstimate)
                .coerceAtMost(config.layer2OffsetMaxDeduction)
            (rawOriginalScore - deduction).coerceAtLeast(rawOriginalScore / 2)
        } else {
            rawOriginalScore
        }
        val originalHasAscii = containsAsciiLower(originalNormalized)
        val candidateLength = originalInput.length.coerceIn(0, UByte.MAX_VALUE.toInt()).toUByte()

        // Best Viterbi score among confident (non-soft-rescue) candidates, used as baseline so a
        // soft-rescue candidate extending a primary edit must beat the primary edit itself by a wide margin.
        val bestNonSoftScore = evaluatedReadings
            .asSequence()
            .filter { !it.readingCandidate.viaSoftRescue }
            .mapNotNull { bestFullCandidate(it.convertedCandidates)?.forVerification()?.score }
            .minOrNull() ?: Int.MAX_VALUE
        val softBaselineScore = minOf(originalScore, bestNonSoftScore)

        val accepted = ArrayList<VerifiedCandidate>()

        for (eval in evaluatedReadings) {
            val rc = eval.readingCandidate
            if (rc.reading.isBlank() || rc.reading == originalNormalized || rc.reading == originalInput) {
                continue
            }
            // If Layer 2 already resolved to the exact same reading, no need to duplicate or re-rank.
            if (layer2EditCount > 0 && rc.reading == layer2ResolvedYomi) {
                continue
            }
            val fullConverted = eval.convertedCandidates.mapNotNull { candidate ->
                if (candidate.type == CANDIDATE_TYPE_PARTIAL || candidate.string.isBlank()) null
                else candidate.forVerification()
            }
            val topConverted = fullConverted.firstOrNull() ?: continue
            val correctedScore = topConverted.score
            val correctedHasAscii = containsAsciiLower(rc.reading)
            val resolvedAsciiResidue = originalHasAscii && !correctedHasAscii
            val lengthDelta = if (rc.lengthDelta != 0) rc.lengthDelta else (rc.reading.length - originalNormalized.length)
            val origLen = originalNormalized.length.coerceAtLeast(1)
            val corrLen = rc.reading.length.coerceAtLeast(1)
            val isStructuralEdit = lengthDelta != 0 || rc.hasSwapEdit
            val isConfidentPrimary = !rc.viaBranch && !rc.viaTwoAxis && rc.confidence >= 0.80f
            val isUltraHighConfDakuten = !rc.viaBranch &&
                rc.confidence >= 0.97f &&
                isDakutenOnlyEdit(originalNormalized, rc.reading, maxDiffs = 2)
            val isMultiEditSpatialFix = rc.viaSpatialRescue && rc.editCount > layer2EditCount
            // Apply fair Layer-2 offset deduction whenever neural is NOT a high-confidence structural fix,
            // ultra-high-confidence dakuten fix, or multi-edit physical spatial rescue.
            val useFairLayer2Baseline = layer2EditCount > 0 &&
                !isUltraHighConfDakuten &&
                !isMultiEditSpatialFix &&
                (!isStructuralEdit || !isConfidentPrimary || rc.confidence < 0.85f)
            val effectiveOrigScore = if (useFairLayer2Baseline) fairLayer2Score else originalScore
            val costImprovement = (effectiveOrigScore.toLong() - correctedScore).toCost()
            val origPerChar = effectiveOrigScore / origLen
            val corrPerChar = correctedScore / corrLen
            val isShortWord = origLen <= 6
            val isForwardCompletion = lengthDelta == 1 &&
                rc.reading.startsWith(originalNormalized) &&
                !rc.hasSwapEdit &&
                !rc.hasDeleteEdit
            val isTrailingEdgeSensitive = rc.touchesTrailingEdge &&
                !isForwardCompletion &&
                (!isConfidentPrimary || rc.confidence < 0.92f)
            val isBounceDelete = lengthDelta < 0 && isBounceOrSokuonDelete(originalNormalized, rc.reading)

            val isAccepted = when {
                // Soft dakuten/handakuten rescue: MUST beat both original AND any confident primary
                // candidate by a large Viterbi margin, and never overwrite short words or trailing
                // mid-typing prefixes (blocks clean compound/prefix hijacks like ぎゅうたん→きゅうたん).
                rc.viaSoftRescue -> !rc.touchesTrailingEdge &&
                    !isShortWord &&
                    (softBaselineScore.toLong() - correctedScore) >= config.softRescueMinImprovement

                // Case 1: Stray ASCII romaji residue was cleanly resolved to hiragana
                resolvedAsciiResidue -> true

                // Physical touch-boundary spatial rescue (`viaSpatialRescue`): if neural prob was low,
                // require a clear Viterbi margin (`>= 1200`) to confirm the border-crossed fix safely.
                rc.viaSpatialRescue && rc.confidence < 0.45f ->
                    costImprovement >= 1200

                // Protect clean leading words (`きしから` -> `れきしから`) from medium-confidence
                // `<BOS>+$APPEND` hallucination when the original reading already parses cleanly.
                rc.hasLeadingBosAppend &&
                    rc.confidence < 0.90f &&
                    origPerChar <= (config.healthyReadingMaxPerCharCost + 200) ->
                    costImprovement >= 2200

                // Protect mid-typing composing prefixes: non-completion edits touching the trailing edge
                // require either very high primary confidence (`>= 0.92`) or a massive Viterbi rescue.
                isTrailingEdgeSensitive ->
                    rc.confidence >= 0.68f &&
                        costImprovement >= 3400 &&
                        (lengthDelta >= 0 || (origPerChar - corrPerChar) >= config.minPerCharDeleteImprovement)

                // If Layer 2 ALREADY resolved a dictionary match, never allow an uncertain neural branch
                // to hijack it unless it beats the unpenalized Layer-2 score by a wide margin.
                useFairLayer2Baseline && rc.viaBranch && !rc.viaTwoAxis && !rc.viaSpatialRescue ->
                    costImprovement >= 1800

                // Short-word non-bounce `$DELETE` protection (`<= 6` chars): blocks clean proper-noun /
                // short-word deletions (`まつもりです->つもりです`, `すぎさる->すぎる`, `きのあう->きのう`)
                // while allowing clear double-tap bounce deletions (`くく`, `っ`).
                isShortWord && lengthDelta < 0 && !isBounceDelete ->
                    rc.confidence >= 0.94f &&
                        costImprovement >= 2600 &&
                        (origPerChar - corrPerChar) >= 220

                // Short-word protection (`<= 6` chars): short clean proper nouns and mid-typing prefixes
                // naturally have high per-char Viterbi cost due to BOS/EOS transitions; require either
                // high primary confidence (stricter `>= 0.90` for ultra-short `<= 4` chars) or a massive Viterbi drop.
                isShortWord && !(isConfidentPrimary && rc.confidence >= (if (origLen <= 4) 0.90f else 0.84f) && rc.maxKeepProbAtEdits <= 0.12f) ->
                    rc.confidence >= 0.40f &&
                        costImprovement >= config.shortWordMinUncertainImprovement &&
                        (lengthDelta >= 0 || (origPerChar - corrPerChar) >= config.minPerCharDeleteImprovement)

                // Length-aware guard for `$DELETE` (`lengthDelta < 0`):
                // Removing a character naturally lowers raw sum cost by ~1500-2500, so require
                // a clear per-char cost improvement to avoid deleting valid characters from proper nouns.
                lengthDelta < 0 -> {
                    val reqPerCharDrop = when {
                        isConfidentPrimary && rc.confidence >= 0.88f -> 60
                        !rc.viaBranch && rc.confidence >= 0.80f -> 130
                        rc.confidence >= 0.60f -> config.minPerCharDeleteImprovement
                        else -> 240
                    }
                    val reqRawDrop = when {
                        isConfidentPrimary -> config.minViterbiImprovement
                        rc.confidence >= 0.60f -> config.mediumBranchMinImprovement
                        else -> config.lowBranchMinImprovement
                    }
                    costImprovement >= reqRawDrop &&
                        (origPerChar - corrPerChar) >= reqPerCharDrop
                }

                // Guard exploratory uncertain branches (`viaBranch && !viaTwoAxis && confidence < 0.78f`)
                // when the original reading already parses at a healthy low per-char cost.
                rc.viaBranch &&
                    !rc.viaTwoAxis &&
                    rc.confidence < 0.78f &&
                    origPerChar <= config.healthyReadingMaxPerCharCost ->
                    costImprovement >= config.healthyReadingMinUncertainImprovement

                // Low-confidence exploratory branches (`< 0.60f`) must show a massive Viterbi drop even
                // on higher-cost readings so unseen proper nouns are not overwritten.
                rc.viaBranch && !rc.viaTwoAxis && rc.confidence < 0.60f ->
                    costImprovement >= config.lowBranchMinImprovement

                // Medium-confidence branches (`0.60 <= conf < 0.80`) require a clear margin (`>= 900`)
                rc.viaBranch && !rc.viaTwoAxis && rc.confidence < 0.80f ->
                    costImprovement >= config.mediumBranchMinImprovement

                // Case 2: Clear Viterbi dictionary/connection improvement for confident / two-axis edits
                costImprovement >= config.minViterbiImprovement -> true

                // Length-normalized omission rescue (`lengthDelta > 0`): adding a missing char may
                // add ~100 to raw total cost while slashing per-char cost cleanly.
                lengthDelta > 0 &&
                    rc.confidence >= 0.45f &&
                    rc.maxKeepProbAtEdits <= 0.22f &&
                    costImprovement >= -(config.omissionLengthAllowance * lengthDelta) &&
                    (origPerChar - corrPerChar) >= config.minPerCharOmissionImprovement -> true

                // Case 3: Very high primary neural confidence without severe Viterbi degradation
                !useFairLayer2Baseline &&
                    !rc.viaBranch &&
                    !rc.viaTwoAxis &&
                    rc.confidence >= config.highConfidenceThreshold &&
                    costImprovement >= -config.highConfidenceMaxPenalty -> true

                // Otherwise: reject spurious / unverified edit
                else -> false
            }

            if (!isAccepted) continue

            // Evaluate top 1 (and optionally #2 if strong) converted surface for this reading
            val neuralBonus = (rc.confidence * config.neuralScoreBonusScale).toInt()
            val spatialBonus = if (rc.viaSpatialRescue) 2200 else 0
            val asciiPenalty = if (correctedHasAscii) config.unresolvedAsciiPenalty else 0
            val branchPenalty = when {
                rc.viaSoftRescue -> 300
                rc.viaSpatialRescue -> 0
                rc.viaBranch -> 150
                else -> 0
            }

            for ((surfaceIdx, surface) in fullConverted.take(2).withIndex()) {
                if (surface.string == originalInput) continue
                // Only emit a secondary surface (#2) if it genuinely beats the original score
                // (or resolves ASCII) and stays close to the top surface — never emit worse runner-ups.
                if (surfaceIdx > 0) {
                    val beatsOriginal = resolvedAsciiResidue || surface.score < originalScore
                    val closeToTop = (surface.score.toLong() - topConverted.score) <= SECONDARY_SURFACE_MAX_GAP
                    if (!beatsOriginal || !closeToTop) continue
                }
                val rankScore = (surface.score.toLong() - neuralBonus - spatialBonus + asciiPenalty + branchPenalty).toCost()
                accepted.add(
                    VerifiedCandidate(
                        candidate = Candidate(
                            string = surface.string,
                            type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                            length = candidateLength,
                            score = Int.MIN_VALUE,
                            yomi = rc.reading,
                        ),
                        readingCandidate = rc,
                        viterbiScore = surface.score,
                        costImprovement = (originalScore.toLong() - surface.score).toCost(),
                        combinedRankScore = rankScore,
                    )
                )
            }
        }

        if (accepted.isEmpty()) return emptyList()

        // Sort ascending by combinedRankScore (lower = better), deduplicate surface strings
        accepted.sortBy { it.combinedRankScore }
        val seen = LinkedHashSet<String>()
        val selected = ArrayList<VerifiedCandidate>(config.maxCorrectionCandidates)
        for (item in accepted) {
            if (seen.add(item.candidate.string)) {
                val rc = item.readingCandidate
                val isHighConfSameLenReplace = rc.lengthDelta == 0 &&
                    !rc.hasSwapEdit &&
                    !rc.viaBranch &&
                    rc.confidence >= 0.95f &&
                    item.costImprovement >= 1800
                val isHighConfTrailingSwap = rc.hasSwapEdit &&
                    !rc.viaBranch &&
                    rc.confidence >= 0.98f &&
                    item.costImprovement >= 2800
                val isHighConfBlockTransposition = rc.lengthDelta == 0 &&
                    rc.hasDeleteEdit &&
                    !rc.viaBranch &&
                    rc.confidence >= 0.90f &&
                    item.costImprovement >= 2200
                val isStrongSpatialTrailingFix = rc.viaSpatialRescue &&
                    rc.confidence >= 0.28f &&
                    item.costImprovement >= 1400
                val isHighConfTrailingDakutenFix = rc.lengthDelta == 0 &&
                    !rc.hasSwapEdit &&
                    !rc.viaBranch &&
                    isDakutenOnlyEdit(originalNormalized, rc.reading, maxDiffs = 2) &&
                    (
                        (rc.confidence >= 0.96f && item.costImprovement >= 400) ||
                            (rc.confidence >= 0.99f && item.costImprovement >= 100) ||
                            (rc.confidence >= 0.94f && item.costImprovement >= 900)
                        )
                val isHighConfPenultimateStructuralFix = rc.lengthDelta != 0 &&
                    !rc.viaBranch &&
                    rc.confidence >= 0.95f &&
                    originalNormalized.length >= 6 &&
                    originalNormalized.lastOrNull() == rc.reading.lastOrNull() &&
                    (rc.reading.endsWith("ます") || rc.reading.endsWith("です") || rc.reading.endsWith("さい")) &&
                    item.costImprovement >= 2000
                val origLenNorm = originalNormalized.length.coerceAtLeast(1)
                val corrLenNorm = rc.reading.length.coerceAtLeast(1)
                val perCharImprovement = (originalScore / origLenNorm) - (item.viterbiScore / corrLenNorm)
                val appendedTail = rc.reading.lastOrNull()
                val isMashiToMashita = originalNormalized.endsWith("まし") &&
                    appendedTail == 'た' &&
                    rc.confidence >= 0.94f &&
                    item.costImprovement >= -200
                val isUltraConfidentPoliteCompletion = rc.confidence >= 0.97f &&
                    item.costImprovement >= 200
                val isConfidentTrailingCompletion = rc.lengthDelta == 1 &&
                    rc.reading.startsWith(originalNormalized) &&
                    !rc.hasSwapEdit &&
                    !rc.hasDeleteEdit &&
                    originalNormalized.length >= 6 &&
                    appendedTail != null &&
                    appendedTail in POLITE_TRAILING_COMPLETION_ENDINGS &&
                    (
                        (rc.confidence >= 0.85f && (item.costImprovement >= 900 || perCharImprovement >= 140)) ||
                            isMashiToMashita ||
                            isUltraConfidentPoliteCompletion
                        )
                val uncertainPrimaryMargin = if (rc.lengthDelta != 0) 2400 else 1600
                val isUncertainBranchLowMargin = rc.viaBranch &&
                    !rc.viaTwoAxis &&
                    !rc.viaSpatialRescue &&
                    rc.confidence < 0.78f &&
                    item.costImprovement < uncertainPrimaryMargin
                val suggestionOnly = !originalHasAscii && originalBest != null &&
                    shouldPreserveReading(originalNormalized, originalBest, item, config)
                val placeAtSecondary = suggestionOnly || rc.viaSoftRescue ||
                    isUncertainBranchLowMargin ||
                    (rc.touchesTrailingEdge &&
                        !isHighConfSameLenReplace &&
                        !isHighConfTrailingSwap &&
                        !isHighConfBlockTransposition &&
                        !isStrongSpatialTrailingFix &&
                        !isHighConfTrailingDakutenFix &&
                        !isHighConfPenultimateStructuralFix &&
                        !isConfidentTrailingCompletion)
                val baseScore = if (placeAtSecondary) {
                    KanaTypoCandidateMerger.SCORE_SECONDARY_CORRECTION_BASE
                } else {
                    KanaTypoCandidateMerger.SCORE_PRIMARY_CORRECTION_BASE
                }
                selected.add(
                    item.copy(
                        candidate = item.candidate.copy(score = baseScore + selected.size),
                        suggestionOnly = suggestionOnly,
                    )
                )
                if (selected.size >= config.maxCorrectionCandidates) break
            }
        }
        return selected
    }

    // A more frequent spelling can win both dictionary and language-model scores even
    // when the original reading is valid. Keep the edit available for explicit selection.
    private fun shouldPreserveReading(
        input: String,
        original: Candidate,
        verified: VerifiedCandidate,
        config: Config,
    ): Boolean {
        val edit = verified.readingCandidate
        val yomi = original.yomi ?: return false
        if (edit.hasSwapEdit || edit.viaSpatialRescue || edit.viaSoftRescue) return false
        when (original.correctionMask) {
            0 -> if (yomi != input) return false
            ConversionCorrection.TAIL_PREDICTION -> if (!yomi.startsWith(input)) return false
            else -> return false
        }
        val uncertain = !edit.viaTwoAxis && edit.confidence < config.highConfidenceThreshold
        // A prediction can both append a kana and replace one inside the typed prefix.
        // Only protect the latter. Pure completions and missing interior kana stay eligible.
        val extra = edit.reading.length - input.length
        // A complete path is not necessarily plausible: the lattice can cover an
        // ungrammatical inflection by splitting it into unrelated words. Only lift the
        // guard when the decoder and the normalized path costs agree on an interior
        // repair. Leave short inputs, exact words and completions protected.
        if (extra in -1..0 && edit.editCount == 1 && !edit.touchesTrailingEdge &&
            input.length > 6 && original.correctionMask == 0 &&
            input.regionMatches(0, edit.reading, 0, 2) &&
            !original.standaloneUnigramMatched && !KanaTypoUserProtection.isProtectedCandidate(original)
        ) {
            val healthy = verified.viterbiScore / edit.reading.length <= config.healthyReadingMaxPerCharCost
            val primary = edit.isPrimary && !edit.viaBranch
            val margin = verified.costImprovement
            val strong = margin >= config.healthyReadingMinUncertainImprovement
            val weakPath = original.score / input.length > config.healthyReadingMaxPerCharCost
            val lowKeep = edit.maxKeepProbAtEdits <= 0.22f
            if (healthy && lowKeep && primary && uncertain && strong &&
                !original.hasProperNounPerson && weakPath
            ) return false

            // A deletion already saves the cost of one input character. Require additional
            // evidence before shortening a grammatical expression, even on a double tap.
            val deletion = extra == -1
            val corroborated = if (deletion) {
                // Compare over the same typed span. We charge the removed
                // character in the margin instead of charging it a second time.
                verified.viterbiScore / input.length <= config.healthyReadingMaxPerCharCost &&
                    margin.toLong() >= config.healthyReadingMaxPerCharCost.toLong() +
                        config.healthyReadingMinUncertainImprovement
            } else {
                // Two-axis decoding alone does not establish confidence. Require
                // an independent neural margin or a gain on both cost scales.
                val decisive = edit.confidence >= 0.97f && margin >= config.healthyReadingMaxPerCharCost
                val perCharGain = margin / input.length
                healthy && primary && !original.hasProperNounPerson &&
                    (decisive || strong && perCharGain >= config.minPerCharOmissionImprovement)
            }
            if (healthy && !original.hasProperNounPerson) {
                val before = original.string
                val after = verified.candidate.string
                if (deletion && weakPath && corroborated &&
                    (isBounceOrSokuonDelete(input, edit.reading) ||
                        lowKeep && edit.viaBranch && before.firstOrNull() == after.firstOrNull() &&
                            before.lastOrNull() == after.lastOrNull())
                ) return false
                if (!deletion && primary && !uncertain && edit.maxKeepProbAtEdits <= 0.05f &&
                    margin >= config.mediumBranchMinImprovement && isFragmentRepair(before, after)
                ) return false
            }
            if (lowKeep && corroborated) {
                if (isLocalKanaRepair(input, original, verified, deletion)) return false
                if (!deletion && strong && edit.maxKeepProbAtEdits <= 0.05f &&
                    restoresOkurigana(input, original.string, verified.candidate.string, edit.reading)
                ) return false
            }
        }
        if (extra == -1) return edit.editCount == 1 && uncertain
        if (extra !in 0..1 || edit.editCount != 1 + extra) return false
        val index = input.indices.firstOrNull { input[it] != edit.reading[it] } ?: return false
        if (extra == 1 && (!edit.touchesTrailingEdge || index == input.lastIndex ||
                !input.regionMatches(index + 1, edit.reading, index + 1, input.lastIndex - index))) return false
        if (KanaFlickLayout.baseOf(input[index]) == KanaFlickLayout.baseOf(edit.reading[index])) return false
        val interior = extra == 1 || (!edit.touchesTrailingEdge && !original.tailIncompleteSignal)
        return uncertain || (interior && original.score / yomi.length <= config.healthyReadingMaxPerCharCost)
    }

    // Re-segmentation can absorb an isolated noun or katakana fragment.
    // Preserve ordinary changes of inflection and written verb stems: they
    // can express a different intended meaning even with a high model score.
    private fun isFragmentRepair(before: String, after: String): Boolean {
        val start = before.commonPrefixWith(after).length
        val tail = before.commonSuffixWith(after).length
        val oldEnd = before.length - tail
        val newEnd = after.length - tail
        if (start == 0 || tail == 0 || oldEnd <= start || newEnd <= start) return false
        val removed = before.substring(start, oldEnd)
        val added = after.substring(start, newEnd)
        if (removed.all { it in 'ぁ'..'ん' } && added.all { it in 'ぁ'..'ん' }) {
            return removed.length != added.length
        }
        if (before[start] in '一'..'鿿' && before[start + 1] in 'ぁ'..'ん' &&
            after[start] in 'ぁ'..'ん'
        ) return false
        return true
    }

    // A single substitution may cause a noun or a katakana fragment to
    // replace an inflected word. Require an unchanged context on both sides
    // and a written kana ending at exactly the changed position in the reading.
    private fun restoresOkurigana(input: String, before: String, after: String, corrected: String): Boolean {
        val offset = input.indices.firstOrNull { input[it] != corrected[it] } ?: return false
        if (!input.regionMatches(offset + 1, corrected, offset + 1, input.lastIndex - offset)) return false
        val start = before.commonPrefixWith(after).length
        val tail = before.commonSuffixWith(after).length
        val oldEnd = before.length - tail
        val newEnd = after.length - tail
        if (start == 0 || tail == 0 || oldEnd <= start || newEnd <= start + 1 ||
            after[start] !in '一'..'鿿' || after[newEnd - 1] != corrected[offset] ||
            corrected[offset] !in 'ぁ'..'ん'
        ) return false
        val fragment = before.substring(start, oldEnd)
        return (fragment.length == 1 && fragment.first() in '一'..'鿿' ||
            fragment.all { it in 'ァ'..'ー' }) && after.substring(start + 1, newEnd).all { it in 'ぁ'..'ん' }
    }

    // Whole-sentence averages can hide a stray kana. Both the reading and the
    // written form must show the same single edit, with the rest unchanged.
    private fun isLocalKanaRepair(
        input: String, original: Candidate, verified: VerifiedCandidate, deletion: Boolean,
    ): Boolean {
        val before = original.string
        val after = verified.candidate.string
        val corrected = verified.readingCandidate.reading
        val removed = input.length - corrected.length
        if (before.length - after.length != removed) return false
        val i = after.indices.firstOrNull { before[it] != after[it] } ?: return false
        val offset = corrected.indices.firstOrNull { input[it] != corrected[it] } ?: return false
        if (i == 0 || i == before.lastIndex || before[i] !in 'ぁ'..'ん' ||
            before[i] != input[offset] || (!deletion && after[i] != corrected[offset]) ||
            !before.regionMatches(i + 1, after, i + 1 - removed, before.lastIndex - i) ||
            !input.regionMatches(offset + 1, corrected, offset + 1 - removed, input.lastIndex - offset)
        ) return false
        if (deletion) {
            // A name elsewhere in the sentence is only safe if we leave its
            // spelling intact and remove a repeated kana outside it.
            val doubled = before[i - 1] == before[i] && input[offset - 1] == input[offset]
            return before[i] !in "ぁぃぅぇぉっゃゅょゎ" &&
                (doubled || !original.hasProperNounPerson && before[i - 1] == 'っ')
        }
        if (after[i] !in 'ぁ'..'ん') return false
        // A neighbouring written word anchors the kana boundary. Inside a
        // kana span contractions can be intentional, so require low keep
        // probability and leave nasal / geminate sequences alone.
        val prev = before[i - 1]
        val next = before[i + 1]
        return prev in '一'..'鿿' || next in '一'..'鿿' ||
            (prev in 'ぁ'..'ん' && prev != 'っ' && prev != 'ん' && next in 'ぁ'..'ん' &&
                verified.readingCandidate.maxKeepProbAtEdits <= 0.05f)
    }

    /**
     * Returns true when a 1-character deletion removes a duplicate adjacent character
     * (double-tap bounce, e.g. `くく -> く`) or an accidental `っ` insertion.
     */
    private fun isBounceOrSokuonDelete(original: String, corrected: String): Boolean {
        if (original.length != corrected.length + 1) return false
        var i = 0
        while (i < corrected.length && original[i] == corrected[i]) i++
        if (original.substring(i + 1) != corrected.substring(i)) return false
        val deleted = original[i]
        if (deleted == 'っ') return true
        val prevSame = i > 0 && original[i - 1] == deleted
        val nextSame = i + 1 < original.length && original[i + 1] == deleted
        return prevSame || nextSame
    }

    private fun isDakutenOnlyEdit(original: String, corrected: String, maxDiffs: Int = 2): Boolean {
        if (original.length != corrected.length) return false
        var diffs = 0
        for (i in original.indices) {
            if (original[i] != corrected[i]) {
                diffs++
                if (diffs > maxDiffs) return false
                val group = DAKUTEN_CHAR_GROUPS[original[i]] ?: return false
                if (corrected[i] !in group) return false
            }
        }
        return diffs in 1..maxDiffs
    }

    private fun countPositionalDiffs(a: String, b: String): Int {
        val len = minOf(a.length, b.length)
        var diffs = kotlin.math.abs(a.length - b.length)
        for (i in 0 until len) {
            if (a[i] != b[i]) diffs++
        }
        return diffs
    }

    private fun bestFullCandidate(candidates: List<Candidate>): Candidate? =
        candidates.firstOrNull { it.type != CANDIDATE_TYPE_PARTIAL && it.string.isNotBlank() }

    private fun containsAsciiLower(text: String): Boolean {
        for (i in text.indices) {
            if (text[i] in 'a'..'z') return true
        }
        return false
    }

    private const val FALLBACK_ORIGINAL_SCORE: Int = 10_000
    private const val SECONDARY_SURFACE_MAX_GAP: Int = 1_500
    private val POLITE_TRAILING_COMPLETION_ENDINGS = setOf('す', 'た', 'い', 'ん', 'る', 'よ', 'か')
    private val DAKUTEN_CHAR_GROUPS: Map<Char, Set<Char>> = buildMap {
        val groups = listOf(
            setOf('か', 'が'), setOf('き', 'ぎ'), setOf('く', 'ぐ'), setOf('け', 'げ'), setOf('こ', 'ご'),
            setOf('さ', 'ざ'), setOf('し', 'じ'), setOf('す', 'ず'), setOf('せ', 'ぜ'), setOf('そ', 'ぞ'),
            setOf('た', 'だ'), setOf('ち', 'ぢ'), setOf('つ', 'づ'), setOf('て', 'で'), setOf('と', 'ど'),
            setOf('は', 'ば', 'ぱ'), setOf('ひ', 'び', 'ぴ'), setOf('ふ', 'ぶ', 'ぷ'), setOf('へ', 'べ', 'ぺ'), setOf('ほ', 'ぼ', 'ぽ'),
            setOf('う', 'ゔ'),
        )
        for (group in groups) {
            for (ch in group) put(ch, group)
        }
    }
}
