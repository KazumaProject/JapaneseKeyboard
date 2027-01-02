package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.graph.KanaFlickLayout
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion.CASE_PARTICLES
import com.kazumaproject.markdownhelperkeyboard.joint_ime.LexicalEdgeScorerProvider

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
        val protectLexicalEnding: Boolean = false,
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
        lexicalScorer: LexicalEdgeScorer = LexicalEdgeScorerProvider.getOrNoOp(),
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
        val comparableReadings = evaluatedReadings.map { eval ->
            val surfaces = eval.convertedCandidates.filter {
                it.type != CANDIDATE_TYPE_PARTIAL && it.string.isNotBlank()
            }
            // Restoring a within-reading discount can invert the first two
            // surfaces. Use the same stable order for both verification passes.
            if (surfaces.any { it.initialParticleDiscount != 0 }) {
                eval.copy(convertedCandidates = surfaces.map { it.forVerification() }.sortedBy { it.score })
            } else {
                eval.copy(convertedCandidates = surfaces)
            }
        }
        val bestNonSoftScore = comparableReadings
            .asSequence()
            .filter { !it.readingCandidate.viaSoftRescue }
            .mapNotNull { it.convertedCandidates.firstOrNull()?.score }
            .minOrNull() ?: Int.MAX_VALUE
        val softBaselineScore = minOf(originalScore, bestNonSoftScore)

        val accepted = ArrayList<VerifiedCandidate>()

        for (eval in comparableReadings) {
            val rc = eval.readingCandidate
            if (rc.reading.isBlank() || rc.reading == originalNormalized || rc.reading == originalInput) {
                continue
            }
            // If Layer 2 already resolved to the exact same reading, no need to duplicate or re-rank.
            if (layer2EditCount > 0 && rc.reading == layer2ResolvedYomi) {
                continue
            }
            val fullConverted = eval.convertedCandidates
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
                rc.viaSpatialRescue && rc.confidence < 0.45f -> {
                    // An extra touch substitution must earn its own margin. Otherwise it
                    // inherits the gain from an unrelated, already successful repair.
                    val parent = if (rc.editCount > 1) comparableReadings.firstOrNull {
                        val other = it.readingCandidate
                        other.isPrimary && other.editCount == rc.editCount - 1 &&
                            other.reading.length == rc.reading.length &&
                            countPositionalDiffs(other.reading, rc.reading) == 1
                    } else null
                    val parentScore = parent?.convertedCandidates?.firstOrNull()?.score
                    val baseline = minOf(effectiveOrigScore, parentScore ?: effectiveOrigScore)
                    baseline.toLong() - correctedScore >= 1200
                }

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
        val bestReading = accepted.first().readingCandidate.reading
        val singleReading = accepted.all { it.readingCandidate.reading == bestReading }
        val secondaryProtectedByReading = HashMap<String, Boolean>()
        // If even the best edit loses to the typed reading, neither a
        // different spelling nor a lower-ranked edit may bypass that decision.
        val preserveBest = !originalHasAscii && originalBest != null &&
            shouldPreserveReading(originalNormalized, originalBest, accepted.first(), config)
        val protectBestEnding = !originalHasAscii && originalBest != null &&
            dropsLexicalEnding(originalNormalized, originalBest, accepted.first(), config, lexicalScorer)
        // Assess a structural edit using its best spelling. A weaker spelling may
        // change the shared stem, masking an edit confined to the final particles.
        val allowTrailingRepair = singleReading && originalBest != null &&
            accepted.first().readingCandidate.touchesTrailingEdge &&
            !rewritesOnlyKanaEnding(originalBest, accepted.first().candidate.string) &&
            hasRepairEvidence(originalNormalized, originalBest, accepted.first(), config)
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
                val isHighConfTrailingSwap = isStrongSwap(item)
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
                    rc.confidence >= PENULTIMATE_CONFIDENCE &&
                    originalNormalized.length >= 6 &&
                    originalNormalized.lastOrNull() == rc.reading.lastOrNull() &&
                    (hasPoliteEnding(rc.reading) ||
                        (singleReading && originalBest != null &&
                            restoresInflectedTail(originalNormalized, originalBest, accepted.first()))) &&
                    item.costImprovement >= 2000
                val origLenNorm = originalNormalized.length.coerceAtLeast(1)
                val corrLenNorm = rc.reading.length.coerceAtLeast(1)
                val perCharImprovement = (originalScore / origLenNorm) - (item.viterbiScore / corrLenNorm)
                val appendedTail = rc.reading.lastOrNull()
                val isMashiToMashita = originalNormalized.endsWith("まし") &&
                    appendedTail == 'た' &&
                    rc.confidence >= 0.94f &&
                    item.costImprovement >= -200
                val isUltraConfidentPoliteCompletion = rc.confidence >= POLITE_COMPLETION_CONFIDENCE &&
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
                val suggestionOnly = preserveBest || (rc.reading != bestReading &&
                    !originalHasAscii && originalBest != null &&
                    shouldPreserveReading(originalNormalized, originalBest, item, config))
                val supportedStructuralEdit = allowTrailingRepair && rc.touchesTrailingEdge &&
                    canRepairTrailingStructure(originalNormalized, originalBest, item, config)
                val placeAtSecondary = suggestionOnly || rc.viaSoftRescue ||
                    isUncertainBranchLowMargin ||
                    (rc.touchesTrailingEdge &&
                        !supportedStructuralEdit &&
                        !isHighConfSameLenReplace &&
                        !isHighConfTrailingSwap &&
                        !isHighConfBlockTransposition &&
                        !isStrongSpatialTrailingFix &&
                        !isHighConfTrailingDakutenFix &&
                        !isHighConfPenultimateStructuralFix &&
                        !isConfidentTrailingCompletion)
                val rerankSuggestionOnly = suggestionOnly || (placeAtSecondary &&
                    secondaryProtectedByReading.getOrPut(rc.reading) {
                        !originalHasAscii && originalBest != null &&
                            protectsSecondaryReading(
                                originalNormalized,
                                originalBest,
                                if (singleReading) accepted else accepted.filter { it.readingCandidate.reading == rc.reading },
                                config,
                            )
                    })
                val protectEnding = protectBestEnding || (rc.reading != bestReading &&
                    !originalHasAscii && originalBest != null &&
                    dropsLexicalEnding(originalNormalized, originalBest, item, config, lexicalScorer))
                val baseScore = if (placeAtSecondary || protectEnding) {
                    KanaTypoCandidateMerger.SCORE_SECONDARY_CORRECTION_BASE
                } else {
                    KanaTypoCandidateMerger.SCORE_PRIMARY_CORRECTION_BASE
                }
                selected.add(
                    item.copy(
                        candidate = item.candidate.copy(score = baseScore + selected.size),
                        suggestionOnly = rerankSuggestionOnly,
                        protectLexicalEnding = protectEnding,
                    )
                )
                if (selected.size >= config.maxCorrectionCandidates) break
            }
        }
        return selected
    }

    // Case, coordinate and topic markers between nominal units.
    private const val NOMINAL_CONNECTORS = CASE_PARTICLES + "とやのはも"

    // Propagate lexical protection across all spellings of a secondary structural
    // edit so downstream LM reranking keeps intact dictionary-backed words first.
    private fun protectsSecondaryReading(
        input: String,
        original: Candidate,
        spellings: List<VerifiedCandidate>,
        config: Config,
    ): Boolean {
        val top = spellings.first()
        val edit = top.readingCandidate
        val delta = edit.reading.length - input.length
        val isStructural = edit.hasSwapEdit || delta != 0
        if (!isStructural) return shouldPreserveReading(input, original, top, config)
        if (spellings.any { shouldPreserveReading(input, original, it, config) }) return true
        if (edit.viaSpatialRescue || edit.viaSoftRescue ||
            original.correctionMask != 0 || original.tailIncompleteSignal || original.yomi != input
        ) return false
        if (original.standaloneUnigramMatched) return !isBounceOrSokuonDelete(input, edit.reading)

        val literal = original.string
        val healthy = original.score / input.length <= config.healthyReadingMaxPerCharCost
        if (delta == -1 && !isBounceOrSokuonDelete(input, edit.reading)) {
            val nearHealthy = original.score / input.length - config.minPerCharDeleteImprovement <=
                config.healthyReadingMaxPerCharCost
            val weakGain = top.costImprovement.toLong() - config.healthyReadingMaxPerCharCost <
                config.healthyReadingMinUncertainImprovement
            return nearHealthy && weakGain && spellings.any { item ->
                val proposed = item.candidate.string
                val start = literal.commonPrefixWith(proposed).length
                start <= proposed.length && literal.length == proposed.length + 1 &&
                    start < Long.SIZE_BITS && (original.lexicalKanaDeletionMask and (1L shl start)) != 0L &&
                    literal.regionMatches(start + 1, proposed, start, proposed.length - start)
            }
        }
        val i = input.commonPrefixWith(edit.reading).length
        val markedNoun = delta == 1 && i == input.lastIndex && input.last() in CASE_PARTICLES &&
            literal.length >= 2 && literal.last() == input.last() &&
            literal[literal.lastIndex - 1] in '一'..'鿿'
        if (markedNoun && (spellings.any { replacesKanjiWithKana(literal, it.candidate.string) } ||
                (healthy && top.costImprovement < config.healthyReadingMinUncertainImprovement))
        ) return true
        val start = literal.commonPrefixWith(top.candidate.string).length
        return healthy && start < minOf(literal.lastIndex, Long.SIZE_BITS) &&
            (original.lexicalKanaDeletionMask and (1L shl start)) != 0L &&
            replacesKanjiWithKana(literal, top.candidate.string)
    }

    // An insertion or transposition can make a rarer word more frequent
    // without fixing any typo. On an exact, complete path require evidence
    // of a broken word boundary as well as the language-model cost gain.
    // This applies only to extra automatic repairs, never to manual choices.
    private fun hasRepairEvidence(
        input: String,
        original: Candidate,
        best: VerifiedCandidate,
        config: Config,
    ): Boolean {
        if (original.correctionMask != 0 || original.tailIncompleteSignal || original.yomi != input) {
            return true
        }
        val text = original.string
        val repaired = best.candidate.string
        if (text.length !in 2..Long.SIZE_BITS || repaired.isEmpty()) return false
        val end = text.lastIndex
        val bits = original.lexicalKanaDeletionMask
        val bound = bits and (1L shl end) != 0L
        val common = text.commonPrefixWith(repaired).length
        if (common == 0 || common >= text.length || common >= repaired.length) return false

        // An unbound final ideograph following a noun and a particle can
        // be the mis-conversion of part of a grammatical ending. It is not
        // evidence for replacing one noun with another.
        if (text.last() in '一'..'鿿') {
            if (bound) return false
            if (common == end && end >= 2 && text[end - 1] in NOMINAL_CONNECTORS &&
                text[end - 2] in '一'..'鿿' && (common until repaired.length).all { repaired[it] in 'ぁ'..'ん' }
            ) return true
            // A run of kanji ending in a detached character can hide a
            // missing boundary. Require a restored particle between nouns.
            return original.score / input.length > config.healthyReadingMaxPerCharCost &&
                text.all { it in '一'..'鿿' } && repaired[common] in NOMINAL_CONNECTORS &&
                common + 1 < repaired.length && (common + 1 until repaired.length).all { repaired[it] in '一'..'鿿' }
        }

        if (original.score / input.length <= config.healthyReadingMaxPerCharCost) return false
        if (text.last() == 'っ' && input.last() == 'っ' && isStrongSwap(best)) return true

        // Keep the completed inflection of a converted word. For phonetic
        // residue accept recovery of a new stem or an internal insertion
        // preserving the entire written kana word, not a new particle.
        val start = text.indexOfLast { it !in 'ぁ'..'ん' } + 1
        if (start > common || text.length - start < 2) return false
        // A kana stem written exactly as typed is valid on its own. Only
        // reconsider it if the decoder already changed its spelling.
        val remaining = text.length - common
        if (remaining >= 2 && repaired[common] in '一'..'鿿' &&
            repaired.last() in 'ぁ'..'ん' && text.last() == repaired.last() &&
            !input.regionMatches(input.length - remaining, text, common, remaining)
        ) return true
        return bound && common == end && start < end &&
            (start until end).all { bits and (1L shl it) != 0L } &&
            repaired.length == text.length + 1 && repaired[common] in 'ぁ'..'ん' &&
            repaired.last() == text.last()
    }

    // At the cursor a prefix and a typo can be indistinguishable. Consider
    // only edits preserving every typed kana: an adjacent transposition, or
    // a missing internal kana with a typed anchor after it. Neither may
    // extend the input at the cursor or shorten a valid expression.
    private fun canRepairTrailingStructure(
        input: String,
        original: Candidate,
        verified: VerifiedCandidate,
        config: Config,
    ): Boolean {
        val edit = verified.readingCandidate
        if (input.length <= 6 || original.standaloneUnigramMatched ||
            original.hasProperNounPerson || KanaTypoUserProtection.isProtectedCandidate(original) ||
            edit.editCount != 1 || !edit.isPrimary || edit.viaBranch || edit.viaSoftRescue ||
            edit.viaTwoAxis || edit.viaSpatialRescue || edit.confidence < config.highConfidenceThreshold ||
            edit.maxKeepProbAtEdits > 0.22f ||
            verified.costImprovement < config.healthyReadingMinUncertainImprovement
        ) return false
        val corrected = edit.reading
        val i = input.commonPrefixWith(corrected).length
        if (i == 0 || i == input.length) return false
        return when (corrected.length - input.length) {
            0 -> edit.hasSwapEdit && i < input.lastIndex &&
                input[i] == corrected[i + 1] && input[i + 1] == corrected[i] &&
                input.regionMatches(i + 2, corrected, i + 2, input.length - i - 2)
            1 -> {
                if (!input.regionMatches(i, corrected, i + 1, input.length - i)) return false
                // A case marker anchors the preceding noun, not a missing
                // inflection. Other trailing kana can themselves be the end
                // of the incomplete word (including an unconverted suffix).
                val literal = original.string
                val markedNoun = i == input.lastIndex && input.last() in CASE_PARTICLES &&
                    literal.length >= 2 && literal.last() == input.last() &&
                    literal[literal.lastIndex - 1] in '一'..'鿿'
                !markedNoun || !replacesKanjiWithKana(literal, verified.candidate.string)
            }
            else -> false
        }
    }

    // An unfinished clause and a typo can have the same high-confidence
    // edit. Two uncovered kana may be a particle and the first character
    // of the next word. A short katakana term can also be a partial word.
    // Neither is strong evidence for inserting or transposing a kana to
    // obtain a more common grammatical ending.
    private fun rewritesOnlyKanaEnding(original: Candidate, proposed: String): Boolean {
        val literal = original.string
        val lexical = original.lexicalKanaDeletionMask
        if (lexical == 0L || literal.length !in 3..Long.SIZE_BITS) return false
        val start = literal.commonPrefixWith(proposed).length
        if (start == 0 || start >= proposed.length || start >= literal.length ||
            (start until proposed.length).any { proposed[it] !in 'ぁ'..'ん' }
        ) return false
        val tail = lexical ushr (literal.length - 2) and 3L
        return when (tail) {
            0L -> start == literal.lastIndex && literal.last() in 'ぁ'..'ん' &&
                literal[start - 1] in 'ぁ'..'ん'
            3L -> start == literal.length - 2 && literal[start - 1] !in 'ァ'..'ー' &&
                literal[start] in 'ァ'..'ー' && literal.last() in 'ァ'..'ー'
            else -> false
        }
    }

    // An unchanged kana at the cursor may just be a particle. Preserving
    // that kana is insufficient if an entire written stem disappears.
    private fun replacesKanjiWithKana(literal: String, proposed: String): Boolean {
        val start = literal.commonPrefixWith(proposed).length
        if (start == literal.length || start == proposed.length || literal[start] !in '一'..'鿿') return false
        val suffix = literal.length - start - 1
        val end = proposed.length - suffix
        return end > start && literal.regionMatches(start + 1, proposed, end, suffix) &&
            (start until end).all { proposed[it] in 'ぁ'..'ん' }
    }

    private fun hasPoliteEnding(text: String): Boolean =
        text.endsWith("ます") || text.endsWith("です") || text.endsWith("さい")

    // A missing kana in an auxiliary can make the decoder attach a short
    // katakana noun to the preceding word. Require a typed final particle,
    // an unchanged stem and a single internal insertion. A kana ending
    // already matching the input can be the start of the next word.
    private fun restoresInflectedTail(input: String, original: Candidate, best: VerifiedCandidate): Boolean {
        val edit = best.readingCandidate
        if (!edit.isPrimary || edit.editCount != 1 || edit.lengthDelta != 1 ||
            !edit.touchesTrailingEdge || edit.hasSwapEdit || edit.hasDeleteEdit ||
            edit.viaSoftRescue || edit.viaSpatialRescue || edit.viaTwoAxis ||
            original.yomi != input || original.correctionMask != 0 ||
            original.standaloneUnigramMatched || original.hasProperNounPerson ||
            KanaTypoUserProtection.isProtectedCandidate(original)
        ) return false
        return isInflectedTail(input, edit.reading, original.string, best.candidate.string)
    }

    internal fun isInflectedTail(input: String, corrected: String, surface: String, replacement: String): Boolean {
        if (input.length < 2 || input.last() !in "かねよなわぞさ" || corrected.length != input.length + 1 ||
            input.last() != corrected.last() ||
            !corrected.startsWith(input.dropLast(1)) || !hasPoliteEnding(corrected.dropLast(1))
        ) return false
        val stem = surface.indexOfLast { it !in 'ァ'..'ヶ' }
        if (stem < 0 || surface.length - stem != 3) return false
        return replacement.length == surface.length + 1 &&
            surface.regionMatches(0, replacement, 0, stem + 1) &&
            replacement.endsWith(corrected.takeLast(3)) &&
            surface[stem + 1] - ('ァ' - 'ぁ') == input[input.lastIndex - 1] &&
            surface.last() - ('ァ' - 'ぁ') == input.last()
    }

    private fun isStrongSwap(item: VerifiedCandidate): Boolean =
        item.readingCandidate.hasSwapEdit && !item.readingCandidate.viaBranch &&
            item.readingCandidate.confidence >= 0.98f && item.costImprovement >= 2800

    // Decide once for the best reading, before ranking its spellings. An
    // alternative spelling must not bypass protection of the typed ending.
    private fun wouldRewriteExistingEnding(
        input: String,
        original: Candidate,
        verified: VerifiedCandidate,
        config: Config,
    ): Boolean {
        val edit = verified.readingCandidate
        val literal = original.string
        val proposed = verified.candidate.string
        val cost = original.score / input.length
        val healthy = cost <= config.healthyReadingMaxPerCharCost
        val uncertain = edit.confidence < PENULTIMATE_CONFIDENCE
        if (edit.hasSwapEdit) {
            // Swapping the last two taps should not reparse a complete
            // nominal expression from its first character on weak evidence.
            if (healthy && uncertain && literal.all { it in '一'..'鿿' } &&
                literal.firstOrNull() != proposed.firstOrNull()
            ) return true
            // A dangling sokuon can be the first half of an inflection.
            // A strongly supported final-pair swap that moves it before the
            // last kana does not split a completed ending.
            if (!healthy && isStrongSwap(verified) && input.endsWith('っ') && literal.endsWith('っ') &&
                edit.reading.getOrNull(input.length - 2) == 'っ' &&
                canRepairTrailingStructure(input, original, verified, config)
            ) return false
            // Do not split a kana word outside the transposed pair to
            // introduce another isolated kanji between kana.
            val shared = literal.commonPrefixWith(proposed).length
            val lastKanji = proposed.indexOfLast { it in '一'..'鿿' }
            return lastKanji > shared && lastKanji < proposed.length - 2 &&
                proposed[lastKanji - 1] in 'ぁ'..'ん' && proposed[lastKanji + 1] in 'ぁ'..'ん' &&
                literal.indexOfLast { it in '一'..'鿿' } == shared &&
                TypedPredicateBoundary.kanaEndingLength(literal, shared) >= 3
        }
        val i = input.commonPrefixWith(edit.reading).length
        if (i == 0 || i != input.lastIndex || edit.reading.length != input.length + 1 ||
            edit.reading.last() != input.last() || literal.lastOrNull() != input.last() ||
            proposed.lastOrNull() != input.last()
        ) return false
        val prefix = literal.commonPrefixWith(proposed).length
        if (prefix == 0 || prefix >= literal.length || prefix >= proposed.length) return false
        // Inserting one kana can silently expand a colloquial contraction.
        // A fragment with a poor dictionary parse is still eligible for repair.
        if (prefix == literal.lastIndex && proposed.length == literal.length + 1 &&
            literal[prefix - 1] in 'ぁ'..'ん' && proposed[prefix] in 'ぁ'..'ん'
        ) {
            if (uncertain && cost <= config.healthyReadingMaxPerCharCost + config.minPerCharDeleteImprovement) {
                return true
            }
            // Prefer the existing inflection when consecutive dictionary
            // units already account for the stem and its okurigana.
            val stem = literal.indexOfLast { it in '一'..'鿿' }
            if (stem >= 0 && prefix < Long.SIZE_BITS && prefix - stem >= 3 &&
                literal[prefix - 1] != 'っ' && edit.confidence < POLITE_COMPLETION_CONFIDENCE &&
                TypedPredicateBoundary.kanaEndingLength(literal, stem) == literal.lastIndex - stem &&
                original.lexicalKanaDeletionMask and (1L shl prefix) == 0L &&
                (stem until prefix).all { original.lexicalKanaDeletionMask and (1L shl it) != 0L }
            ) return true
        }
        if (!healthy) return false
        if (uncertain && literal[prefix - 1] in CASE_PARTICLES &&
            replacesKanjiWithKana(literal, proposed)
        ) return true
        // Replacing a complete kana ending with a new compound before
        // a shared particle changes the segmentation as well as the reading.
        return input.last() in CASE_PARTICLES && literal[prefix - 1] in 'ぁ'..'ん' &&
            literal.lastIndex - prefix >= 2 && proposed.lastIndex - prefix >= 2 &&
            (prefix until literal.lastIndex).all { literal[it] in 'ぁ'..'ん' } &&
            (prefix until proposed.lastIndex).all { proposed[it] in '一'..'鿿' }
    }

    // An insertion can turn a complete opening word into an unrelated, more
    // frequent one without changing the rest of the phrase. Require a clear
    // dictionary gain before doing that automatically.
    private fun wouldRewriteInitialWord(
        input: String,
        original: Candidate,
        verified: VerifiedCandidate,
        config: Config,
    ): Boolean {
        val edit = verified.readingCandidate
        if (edit.touchesTrailingEdge || edit.hasDeleteEdit || input.isEmpty() ||
            original.correctionMask != 0 || original.tailIncompleteSignal ||
            original.score / input.length > config.healthyReadingMaxPerCharCost
        ) return false

        val uncertain = !edit.viaTwoAxis && edit.confidence < config.highConfidenceThreshold
        // Even a confident edit needs at least one character's worth of
        // improvement. Less certain edits need the usual healthy-reading margin.
        val requiredGain = if (uncertain) {
            config.healthyReadingMinUncertainImprovement
        } else {
            config.healthyReadingMaxPerCharCost
        }
        if (verified.costImprovement >= requiredGain) return false

        val literal = original.string
        val proposed = verified.candidate.string
        if (literal.firstOrNull() == proposed.firstOrNull() || edit.reading.startsWith(input)) return false
        var originalEnd = literal.length
        var proposedEnd = proposed.length
        while (originalEnd > 0 && proposedEnd > 0 && literal[originalEnd - 1] == proposed[proposedEnd - 1]) {
            originalEnd--
            proposedEnd--
        }
        // The common suffix anchors the rest of the phrase. The mask describes
        // surface positions, so only test the changed kanji on the original path.
        if (originalEnd == literal.length || originalEnd !in 2..Long.SIZE_BITS || proposedEnd < 2) return false
        for (i in 0 until originalEnd) {
            if (literal[i] !in '一'..'鿿' || original.lexicalKanaDeletionMask and (1L shl i) == 0L) return false
        }
        for (i in 0 until proposedEnd) if (proposed[i] !in '一'..'鿿') return false
        return true
    }

    // A swap and a deletion can net out to the same single deletion as a
    // primary edit. Compare the resulting readings before considering the edit
    // trace. The lexical mask is indexed by surface position, not kana offset.
    private fun dropsLexicalEnding(
        input: String,
        original: Candidate,
        verified: VerifiedCandidate,
        config: Config,
        lexicon: LexicalEdgeScorer,
    ): Boolean {
        val edit = verified.readingCandidate
        val corrected = edit.reading
        if (!edit.hasDeleteEdit || edit.viaSpatialRescue || edit.viaSoftRescue ||
            original.correctionMask != 0 || original.yomi != input || original.tailIncompleteSignal ||
            input.length != corrected.length + 1 || input.isEmpty() ||
            original.score / input.length - config.minPerCharDeleteImprovement > config.healthyReadingMaxPerCharCost ||
            verified.costImprovement.toLong() - config.healthyReadingMaxPerCharCost >=
                config.healthyReadingMinUncertainImprovement
        ) return false
        val literal = original.string
        val proposed = verified.candidate.string
        if (literal.length != proposed.length + 1) return false
        val pos = literal.commonPrefixWith(proposed).length
        if (pos !in 1 until proposed.length || pos >= Long.SIZE_BITS ||
            literal[pos] !in '一'..'鿿' || literal[pos + 1] !in 'ぁ'..'ん' ||
            (literal[pos - 1] !in '一'..'鿿' && literal[pos - 1] !in 'ァ'..'ー') ||
            !literal.regionMatches(pos + 1, proposed, pos, proposed.length - pos)
        ) return false
        val pair = 3L shl (pos - 1)
        if (original.lexicalKanaDeletionMask and pair != pair) return false
        val at = input.commonPrefixWith(corrected).length
        if (at >= corrected.length ||
            !input.regionMatches(at + 1, corrected, at, corrected.length - at) ||
            isBounceOrSokuonDelete(input, corrected) || !lexicon.isReady
        ) return false

        // The mask also covers productive suffixes. Two adjacent marked
        // characters are not proof of a word. Require vocabulary evidence for
        // the compound, or for both a multi-character stem and a bound noun.
        var start = pos - 1
        while (start > 0 && original.lexicalKanaDeletionMask and (1L shl (start - 1)) != 0L &&
            (literal[start - 1] in '一'..'鿿' || literal[start - 1] in 'ァ'..'ー')
        ) start--
        return lexicon.lookupId(literal.substring(start, pos + 1)) >= 0 ||
            (pos - start >= 2 && lexicon.lookupId(literal.substring(start, pos)) >= 0 &&
                lexicon.lookupId(literal.substring(pos, pos + 1)) >= 0)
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
        if (edit.viaSpatialRescue || edit.viaSoftRescue) return false
        if (edit.touchesTrailingEdge && edit.isPrimary && !edit.viaBranch &&
            edit.editCount == 1 && original.correctionMask == 0 && yomi == input &&
            !original.tailIncompleteSignal && input.length > 6 &&
            wouldRewriteExistingEnding(input, original, verified, config)
        ) return true
        if (edit.hasSwapEdit) return false
        when (original.correctionMask) {
            0 -> if (yomi != input) return false
            ConversionCorrection.TAIL_PREDICTION -> if (!yomi.startsWith(input)) return false
            else -> return false
        }
        val extra = edit.reading.length - input.length
        if (extra == 1 && edit.editCount == 1) {
            return wouldRewriteInitialWord(input, original, verified, config)
        }
        // The remaining cases must replace or delete a typed kana.
        if (extra !in -1..1 || edit.editCount != 1 + maxOf(extra, 0)) return false
        val index = input.commonPrefixWith(edit.reading).length
        if (index >= minOf(input.length, edit.reading.length)) return false
        if (extra == 1 && (!edit.touchesTrailingEdge || index == input.lastIndex ||
                !input.regionMatches(index + 1, edit.reading, index + 1, input.lastIndex - index))) return false
        if (extra >= 0 && KanaFlickLayout.baseOf(input[index]) == KanaFlickLayout.baseOf(edit.reading[index])) return false
        val uncertain = !edit.viaTwoAxis && edit.confidence < config.highConfidenceThreshold
        val interior = extra == 1 || (!edit.touchesTrailingEdge && !original.tailIncompleteSignal)
        val plausible = original.score / yomi.length <= config.healthyReadingMaxPerCharCost
        // A shared punctuation token can carry a high end-of-sentence
        // cost on both paths. It gives no evidence against the typed stem.
        if (extra == 0 && original.tailIncompleteSignal &&
            TypedPredicateBoundary.hasFinalPunctuation(input) &&
            TypedPredicateBoundary.sameInflection(input, edit.reading, original.string, verified.candidate.string)
        ) return true
        if (extra >= 0 && !uncertain && (!interior || !plausible)) return false
        if (extra == 1 || original.standaloneUnigramMatched ||
            KanaTypoUserProtection.isProtectedCandidate(original)) return true

        // The decoder and dictionary have already admitted the edit. Look
        // for a competing word in the changed span, not a low average cost
        // across an entire sentence with a locally broken transition.
        val literal = original.string
        val proposed = verified.candidate.string
        val start = literal.commonPrefixWith(proposed).length
        val keep = edit.maxKeepProbAtEdits
        val strong = verified.costImprovement >= config.healthyReadingMinUncertainImprovement
        if (extra == -1) {
            // An uncertain deletion needs to earn more than the cost saved
            // by dropping a character, even when the first two taps match.
            val netGain = verified.costImprovement.toLong() - config.healthyReadingMaxPerCharCost
            val weakGain = netGain < config.healthyReadingMinUncertainImprovement
            // Protect a kanji inside a dictionary word or a bound affix.
            // A single isolated noun could itself have been introduced by
            // the typo. Do not infer a compound from adjacent scripts alone.
            val local = start < proposed.length && literal.length == proposed.length + 1 &&
                literal.regionMatches(start + 1, proposed, start, proposed.length - start)
            val lexical = start < Long.SIZE_BITS && original.lexicalKanaDeletionMask and (1L shl start) != 0L
            val repeat = isBounceOrSokuonDelete(input, edit.reading)
            // A broken parse can itself create a spurious kanji. Allow
            // one deletion's per-character margin around the healthy cost,
            // without granting such a parse a veto over verified edits.
            val nearHealthy = original.score / yomi.length - config.minPerCharDeleteImprovement <=
                config.healthyReadingMaxPerCharCost
            if (nearHealthy && !repeat && uncertain && keep > 0.12f && lexical &&
                replacesKanjiWithKana(literal, proposed)
            ) return true
            if (nearHealthy && local && literal[start] in '一'..'鿿') {
                val previous = literal.getOrNull(start - 1)
                val next = literal[start + 1]
                // A noun following a loanword can be independent in the
                // dictionary. Require positive evidence before removing it.
                if (!repeat && uncertain && keep > 0.12f && weakGain && previous != null &&
                    previous in 'ァ'..'ー' && next in 'ぁ'..'ん'
                ) return true
                if (lexical && previous != null) {
                    // A deleted verb stem leaves only its kana inflection.
                    // A repeated tap or a large independent gain can still
                    // justify automatic repair of a fragmented input.
                    if (!repeat && previous in 'ぁ'..'ん' && next in 'ぁ'..'ん' &&
                        TypedPredicateBoundary.kanaEndingLength(literal, start) > 0 &&
                        netGain < 2L * config.healthyReadingMinUncertainImprovement
                    ) return true
                    // Repeated readings in a compound can represent distinct
                    // kanji. Require supporting phrase context outside that
                    // compound before vetoing a repeated-tap correction.
                    if (repeat && uncertain && plausible && !edit.viaBranch &&
                        previous in '一'..'鿿' && next in '一'..'鿿' &&
                        literal[start] != previous && literal[start] != next &&
                        literal.any { it in 'ぁ'..'ん' }
                    ) return true
                }
            }
            if (local && lexical && literal[start] in '一'..'鿿' && (plausible || original.hasProperNounPerson)) {
                val prefix = literal[start + 1] in 'ァ'..'ー'
                val ambiguousDeletion = !repeat || prefix || original.hasProperNounPerson
                if (ambiguousDeletion && (weakGain || (uncertain && keep > 0.05f &&
                        netGain < 2L * config.healthyReadingMinUncertainImprovement))) return true
            }
            if (!uncertain) return false
            if (index == 1 && input[0] == input[1]) {
                if (edit.confidence < 2 * keep && literal.all { it in '一'..'鿿' }) return true
                if (weakGain && keep > 0.12f && literal.startsWith(input.substring(0, 2)) &&
                    !proposed.startsWith(input[0])) return true
            }

            if (!local || start == 0 || literal[start] != input[index] ||
                literal[start - 1] !in 'ぁ'..'ん') return false
            val next = literal[start + 1]
            if (repeat) return plausible && weakGain && keep > 0.05f
            return edit.viaBranch && keep > 0.12f && next in '一'..'鿿' &&
                literal.take(start).all { it in 'ぁ'..'ん' }
        }

        if (start == literal.length || literal.length != proposed.length ||
            !literal.regionMatches(start + 1, proposed, start + 1, literal.lastIndex - start)) return false
        val from = literal[start]
        val to = proposed[start]
        if (from in '一'..'鿿' && to in '一'..'鿿') return plausible && uncertain && keep > 0.05f
        if (from in 'ァ'..'ー' && to in 'ァ'..'ー') return edit.viaBranch && uncertain

        // Two predicates can share an ending yet express different things.
        // A two-axis edit has low KEEP by construction, so require evidence
        // from the dictionary before using it to override an inflection.
        val suffix = TypedPredicateBoundary.kanaEndingLength(literal, start)
        if (start == 0 || suffix == 0 || to !in 'ぁ'..'ん') return false
        if (edit.viaTwoAxis) {
            // A particle following a loanword isn't part of a verb stem.
            return original.hasProperNounPerson || (!strong && literal[start - 1] !in 'ァ'..'ー')
        }
        if (literal[start - 1] !in 'ぁ'..'ん') return false
        if (suffix == 1) return plausible && edit.isPrimary && !strong &&
            edit.confidence < 0.95f && from in 'ぁ'..'ん'
        if (from in '一'..'鿿') return plausible
        if (literal[start - 1] in "っん" || keep <= 0.05f) return false
        return plausible || original.hasProperNounPerson || !edit.isPrimary || edit.viaBranch ||
            keep > 0.12f || !strong ||
            verified.viterbiScore / edit.reading.length > config.healthyReadingMaxPerCharCost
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

    private const val POLITE_COMPLETION_CONFIDENCE = 0.97f
    private const val PENULTIMATE_CONFIDENCE = 0.95f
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
