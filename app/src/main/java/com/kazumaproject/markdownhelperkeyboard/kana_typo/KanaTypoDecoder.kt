package com.kazumaproject.markdownhelperkeyboard.kana_typo

import kotlin.math.exp

/**
 * Model-agnostic 2-axis & Top-K branching edit-tag decoder for Japanese reading typo models.
 *
 * Completely decoupled from ONNX Runtime so `kana_typo_v1` and future `kana_typo_v2` models
 * share the exact same decoding, branching, and digit-invariance logic.
 */
object KanaTypoDecoder {

    const val TAG_KEEP: String = "\$KEEP"
    const val TAG_DELETE: String = "\$DELETE"
    const val TAG_SWAP_NEXT: String = "\$SWAP_NEXT"
    const val PREFIX_APPEND: String = "\$APPEND_"
    const val PREFIX_REPLACE: String = "\$REPLACE_"

    data class PassDecodeOutput(
        val candidates: List<ReadingCandidate>,
        val guardrailReverted: Boolean,
    )

    private data class TagCandidate(
        val tagId: Int,
        val tag: String,
        val prob: Float,
    )

    private data class PositionAnalysis(
        val pos: Int,
        val keepProb: Float,
        val topEdits: List<TagCandidate>,
        val selectedTag: String,
        val selectedProb: Float,
        val selectedViaTwoAxis: Boolean,
        val isAsciiQwerty: Boolean,
        val fullProbs: FloatArray? = null,
    )

    /**
     * Decodes a single pass of `[seqLen, numTags]` logits into 0..[KanaTypoDecodeConfig.maxReadingCandidates]
     * distinct corrected [ReadingCandidate]s.
     *
     * When [allowBranching] is `true` (Pass 1), ambiguous typo positions (`P($KEEP) <= branchKeepMax`
     * with competing non-`$KEEP` tags) and physically ambiguous touch boundaries ([spatialPriors])
     * spawn up to `maxReadingCandidates` distinct reading branches for downstream Viterbi verification.
     */
    fun decodePass(
        chars: List<String>,
        inputText: String,
        mode: KanaTypoMode,
        logits: Array<FloatArray>,
        idToTag: Array<String>,
        config: KanaTypoDecodeConfig = KanaTypoDecodeConfig(),
        allowBranching: Boolean = true,
        isPass2: Boolean = false,
        allowSoftRescue: Boolean = allowBranching,
        spatialPriors: List<SpatialCharPrior?>? = null,
        isV4BosFormat: Boolean = false,
    ): PassDecodeOutput {
        val posCount = chars.size + 1
        val analyses = ArrayList<PositionAnalysis>(posCount)
        val effectiveBaseTau = if (isPass2) config.pass2BaseTau else config.baseTau
        val effectiveMaxKeep = if (isPass2) config.pass2MaxKeepProb else config.primaryMaxKeepProb

        // Softmax values are consumed within one row. Keep the scratch local to this pass.
        var exps = DoubleArray(logits[0].size)
        for (pos in 0..chars.size) {
            val rowIndex = if (isV4BosFormat) pos else if (pos == 0) 0 else pos + 1
            val row = logits[rowIndex]
            if (row.size > exps.size) exps = DoubleArray(row.size)
            val prior = if (pos > 0) spatialPriors?.getOrNull(pos - 1) else null
            val needFullProbs = prior != null && prior.alternatives.isNotEmpty() && !isPass2
            val (keepProb, topNonKeep, fullProbs) = softmaxKeepAndTopNonKeep(
                row = row,
                idToTag = idToTag,
                isClsPosition = pos == 0,
                isLastCharPosition = pos == chars.size,
                returnFullProbs = needFullProbs,
                exps = exps,
            )

            val isAsciiQwerty = mode == KanaTypoMode.QWERTY &&
                pos > 0 &&
                isAsciiLowerLetter(chars[pos - 1])
            val baseThreshold = if (isAsciiQwerty && !isPass2) config.qwertyAsciiTau else effectiveBaseTau

            val top1 = topNonKeep.firstOrNull()
            var selectedTag = TAG_KEEP
            var selectedProb = keepProb
            var viaTwoAxis = false

            if (top1 != null) {
                val hasPairedRecentAppend = pos == chars.size &&
                    top1.tag == TAG_DELETE &&
                    run {
                        val targetAppendTag = "$PREFIX_APPEND${chars[pos - 1]}"
                        val fromPos = (pos - 3).coerceAtLeast(0)
                        (fromPos until pos).any { prevPos ->
                            val prev = analyses.getOrNull(prevPos)
                            prev != null &&
                                prev.selectedTag == targetAppendTag &&
                                prev.selectedProb >= 0.70f
                        }
                    }
                val isForbidden = isForbiddenEditAtPosition(
                    chars = chars,
                    pos = pos,
                    tag = top1.tag,
                    config = config,
                    allowPairedTrailingDelete = hasPairedRecentAppend,
                )
                val isTrailingAppend = pos == chars.size && top1.tag.startsWith(PREFIX_APPEND)

                // Rule A (Clean Center-Tap Protection): if the user hit the exact center of the key,
                // raise the bar slightly for non-dakuten/non-small-kana replacements to protect unusual words.
                val centerTapBonus = if (
                    !isAsciiQwerty &&
                    pos > 0 &&
                    prior?.isCleanCenter == true &&
                    top1.tag.startsWith(PREFIX_REPLACE) &&
                    !isDakutenOrSmallKanaReplace(chars[pos - 1], top1.tag)
                ) {
                    config.spatialCleanCenterTauBonus
                } else {
                    0f
                }
                val effBase = when {
                    top1.tag == TAG_DELETE -> maxOf(baseThreshold, config.deleteMinProb)
                    isTrailingAppend -> maxOf(baseThreshold, config.trailingAppendMinProb)
                    else -> baseThreshold
                }
                val effKeepCap = if (isTrailingAppend) {
                    minOf(effectiveMaxKeep, config.trailingAppendMaxKeep)
                } else {
                    effectiveMaxKeep
                }
                val threshold = (effBase + centerTapBonus).coerceAtMost(0.95f)

                if (!isForbidden) {
                    if (top1.prob >= threshold && (isAsciiQwerty || keepProb <= effKeepCap)) {
                        selectedTag = top1.tag
                        selectedProb = top1.prob
                    } else if (
                        !isTrailingAppend &&
                        keepProb <= config.twoAxisKeepMax &&
                        top1.prob >= config.twoAxisMinTop1
                    ) {
                        selectedTag = top1.tag
                        selectedProb = top1.prob
                        viaTwoAxis = true
                    }
                }
            }

            analyses.add(
                PositionAnalysis(
                    pos = pos,
                    keepProb = keepProb,
                    topEdits = topNonKeep,
                    selectedTag = selectedTag,
                    selectedProb = selectedProb,
                    selectedViaTwoAxis = viaTwoAxis,
                    isAsciiQwerty = isAsciiQwerty,
                    fullProbs = fullProbs,
                )
            )
        }

        val inputDigits = KanaInputNormalizer.digitSpansSignature(inputText)
        val primaryTags = analyses.map { it.selectedTag }
        var guardrailReverted = false
        val results = ArrayList<ReadingCandidate>(config.maxReadingCandidates)
        val seenReadings = LinkedHashSet<String>()
        seenReadings.add(inputText)

        // 1. Primary decoded reading (if any edit was accepted)
        if (primaryTags.any { it != TAG_KEEP }) {
            val primaryReading = applyTags(chars, primaryTags)
            if (KanaInputNormalizer.digitSpansSignature(primaryReading) != inputDigits) {
                guardrailReverted = true
            } else if (seenReadings.add(primaryReading)) {
                var minProb = 1.0f
                var maxKeep = 0.0f
                var anyTwoAxis = false
                var edits = 0
                for (a in analyses) {
                    if (a.selectedTag != TAG_KEEP) {
                        edits++
                        if (a.selectedProb < minProb) minProb = a.selectedProb
                        if (a.keepProb > maxKeep) maxKeep = a.keepProb
                        if (a.selectedViaTwoAxis) anyTwoAxis = true
                    }
                }
                results.add(
                    buildReadingCandidate(
                        reading = primaryReading,
                        inputLength = inputText.length,
                        appliedTags = primaryTags,
                        confidence = minProb,
                        maxKeepProbAtEdits = maxKeep,
                        isPrimary = true,
                        viaTwoAxis = anyTwoAxis,
                        viaBranch = false,
                        editCount = edits,
                    )
                )
            }
        }

        // 2. Top-K reading branching at the most ambiguous high-typo-signal position
        if (allowBranching && results.size < config.maxReadingCandidates) {
            val branchPoint = selectBestBranchPosition(analyses, config)
            if (branchPoint != null) {
                val top1Prob = branchPoint.topEdits.firstOrNull()?.prob ?: 0f
                val branchTags = branchPoint.topEdits.filter { cand ->
                    cand.tag != branchPoint.selectedTag &&
                        cand.prob >= config.branchMinProb &&
                        (
                            cand.prob >= config.branchCompetitiveProb ||
                                (top1Prob - cand.prob) <= config.branchMaxGap ||
                                branchPoint.keepProb <= config.twoAxisKeepMax
                            )
                }

                for (alt in branchTags) {
                    if (results.size >= config.maxReadingCandidates) break
                    if (isForbiddenEditAtPosition(chars, branchPoint.pos, alt.tag, config)) continue
                    if (branchPoint.pos == chars.size && alt.tag.startsWith(PREFIX_APPEND) &&
                        (alt.prob < config.trailingAppendMinProb || branchPoint.keepProb > config.trailingAppendMaxKeep)
                    ) continue
                    val altTags = primaryTags.toMutableList()
                    altTags[branchPoint.pos] = alt.tag
                    val altReading = applyTags(chars, altTags)
                    if (KanaInputNormalizer.digitSpansSignature(altReading) != inputDigits) {
                        continue
                    }
                    if (!seenReadings.add(altReading)) continue

                    var minProb = alt.prob
                    var maxKeep = branchPoint.keepProb
                    var edits = 0
                    for (a in analyses) {
                        val tagAtPos = altTags[a.pos]
                        if (tagAtPos != TAG_KEEP) {
                            edits++
                            val p = if (a.pos == branchPoint.pos) alt.prob else a.selectedProb
                            if (p < minProb) minProb = p
                            if (a.keepProb > maxKeep) maxKeep = a.keepProb
                        }
                    }

                    results.add(
                        buildReadingCandidate(
                            reading = altReading,
                            inputLength = inputText.length,
                            appliedTags = altTags,
                            confidence = minProb,
                            maxKeepProbAtEdits = maxKeep,
                            isPrimary = false,
                            viaTwoAxis = branchPoint.keepProb <= config.twoAxisKeepMax,
                            viaBranch = true,
                            editCount = edits,
                        )
                    )
                }
            }
        }

        // 2.2. Multi-position single-edit Viterbi hypotheses (`v4` specialist mode):
        // When suspicious positions (`keep <= uncertainBranchKeepMax`) were too hesitant for primary
        // (`e.g. P(SWAP)=0.51, P(APPEND)=0.40`), emit top single-edit hypotheses across positions so
        // downstream Viterbi can verify & accept real fixes while cleanly rejecting false positives.
        if (allowBranching && !isPass2 && config.allowUncertainSingleEditBranches && results.size < config.maxReadingCandidates) {
            data class UncertainOpt(val ratio: Float, val prob: Float, val keepProb: Float, val pos: Int, val tag: String)
            val opts = ArrayList<UncertainOpt>()
            for (a in analyses) {
                for (cand in a.topEdits) {
                    val isSwapRescue = cand.tag == TAG_SWAP_NEXT &&
                        a.keepProb <= 0.48f &&
                        cand.prob >= 0.35f &&
                        cand.prob > a.keepProb
                    if (!isSwapRescue && a.keepProb > config.uncertainBranchKeepMax) continue
                    if (cand.prob < config.uncertainBranchMinProb) continue
                    if (cand.prob < a.keepProb) continue
                    if (isForbiddenEditAtPosition(chars, a.pos, cand.tag, config)) continue
                    // Guard trailing-position $APPEND on mid-typing composing prefixes
                    if (a.pos == chars.size && cand.tag.startsWith(PREFIX_APPEND) &&
                        (cand.prob < config.trailingAppendMinProb || a.keepProb > config.trailingAppendMaxKeep)
                    ) continue
                    // Guard <BOS> leading $APPEND from hallucinating on clean words/proper nouns
                    if (a.pos == 0 && cand.tag.startsWith(PREFIX_APPEND) &&
                        (cand.prob < config.bosAppendUncertainMinProb || a.keepProb > config.bosAppendUncertainMaxKeep)
                    ) continue
                    val ratio = cand.prob / a.keepProb.coerceAtLeast(0.05f)
                    opts.add(UncertainOpt(ratio, cand.prob, a.keepProb, a.pos, cand.tag))
                }
            }
            opts.sortByDescending { it.ratio * 0.7f + it.prob * 2.0f }
            for (opt in opts) {
                if (results.size >= config.maxReadingCandidates) break
                val singleTags = MutableList(posCount) { TAG_KEEP }
                singleTags[opt.pos] = opt.tag
                val candReading = applyTags(chars, singleTags)
                if (KanaInputNormalizer.digitSpansSignature(candReading) != inputDigits) continue
                if (!seenReadings.add(candReading)) continue
                results.add(
                    buildReadingCandidate(
                        reading = candReading,
                        inputLength = inputText.length,
                        appliedTags = singleTags,
                        confidence = opt.prob,
                        maxKeepProbAtEdits = opt.keepProb,
                        isPrimary = false,
                        viaTwoAxis = opt.keepProb <= config.twoAxisKeepMax,
                        viaBranch = true,
                        editCount = 1,
                    )
                )
            }
        }

        // 2.3. Pass-2 safe single-edit branch for multi-edit sentences:
        // Only runs when Pass 1 already confirmed a high-confidence edit (`allowBranching == true`
        // passed explicitly from Pass 2) and Pass 2's strict primary found no further edit.
        // Emits at most 1 Viterbi-verified branch candidate (`viaBranch = true`) so paired errors
        // (`だいじょううひ`, `しつれいいいたしす`, `たのしみみにしめています`) resolve cleanly.
        if (isPass2 && allowBranching && results.none { !it.viaSpatialRescue }) {
            var bestOpt: Triple<Int, TagCandidate, Float>? = null
            var bestScore = Float.NEGATIVE_INFINITY
            for (a in analyses) {
                if (a.keepProb > config.pass2BranchMaxKeepProb) continue
                for (cand in a.topEdits) {
                    if (cand.prob < config.pass2BranchMinProb) continue
                    if (cand.prob <= a.keepProb) continue
                    if (isForbiddenEditAtPosition(chars, a.pos, cand.tag, config)) continue
                    if (a.pos == chars.size && cand.tag.startsWith(PREFIX_APPEND) &&
                        (cand.prob < config.trailingAppendMinProb || a.keepProb > config.trailingAppendMaxKeep)
                    ) continue
                    if (a.pos == 0 && cand.tag.startsWith(PREFIX_APPEND) &&
                        (cand.prob < config.bosAppendUncertainMinProb || a.keepProb > config.bosAppendUncertainMaxKeep)
                    ) continue
                    val score = cand.prob - a.keepProb
                    if (score > bestScore) {
                        bestScore = score
                        bestOpt = Triple(a.pos, cand, a.keepProb)
                    }
                }
            }
            if (bestOpt != null) {
                val (pos, tagCand, keepP) = bestOpt
                val singleTags = MutableList(posCount) { TAG_KEEP }
                singleTags[pos] = tagCand.tag
                val candReading = applyTags(chars, singleTags)
                if (
                    KanaInputNormalizer.digitSpansSignature(candReading) == inputDigits &&
                    seenReadings.add(candReading)
                ) {
                    results.add(
                        buildReadingCandidate(
                            reading = candReading,
                            inputLength = inputText.length,
                            appliedTags = singleTags,
                            confidence = tagCand.prob,
                            maxKeepProbAtEdits = keepP,
                            isPrimary = false,
                            viaTwoAxis = false,
                            viaBranch = true,
                            editCount = 1,
                        )
                    )
                }
            }
        }

        // 2.5. Spatial Layer 1: physically ambiguous touch-boundary rescue (e.g. shallow flick `た->と`
        // in `ありがたう`, or QWERTY border `d/s` in `でぃぶや` / `i/u` in `ひってる`).
        // Also runs in Pass 2 when aligned untouched spatial priors are passed, rescuing multi-slip
        // physical touch errors (`あくら -> おくら -> おくる`, `し）うまつ...のんびる -> しゅうまつ...のんびり`).
        if (spatialPriors != null && (allowBranching || isPass2)) {
            data class SpatialRescueOption(
                val pos: Int,
                val tag: String,
                val neuralProb: Float,
                val spatialProb: Float,
                val keepProb: Float,
                val score: Float,
            )

            var tagToId: Map<String, Int>? = null
            val options = ArrayList<SpatialRescueOption>()

            for (a in analyses) {
                if (a.pos == 0) continue
                val prior = spatialPriors.getOrNull(a.pos - 1) ?: continue
                if (prior.alternatives.isEmpty()) continue
                val probs = a.fullProbs ?: continue
                val lookup = tagToId ?: buildMap(idToTag.size) {
                    for (i in idToTag.indices) put(idToTag[i], i)
                }.also { tagToId = it }
                val committedStr = chars[a.pos - 1]
                val committedChar = committedStr.firstOrNull()
                val isNonKanaSymbol = committedChar != null &&
                    committedChar !in 'ぁ'..'ん' &&
                    committedChar != 'ー'

                for ((altStr, altSpatialProb) in prior.alternatives) {
                    if (altSpatialProb < config.spatialMinAltProb) continue
                    val ratio = altSpatialProb / prior.committedProb.coerceAtLeast(1e-4f)
                    if (ratio < config.spatialMinLikelihoodRatio) continue

                    // Evaluate the direct spatial alternative AND (for strong border hits or non-kana
                    // angled-flick symbols such as `（`/`）` on KeyYA) its voiced/small variants.
                    val prevChar = if (a.pos >= 2) chars[a.pos - 2].firstOrNull() else null
                    val prevIsIColumn = prevChar != null && prevChar in I_COLUMN_KANA_CHARS
                    val expandVariants = isNonKanaSymbol || altSpatialProb >= config.spatialDirectViterbiMinProb
                    val candidateAlts = buildList {
                        add(altStr to altSpatialProb)
                        if (altStr.length == 1 && expandVariants) {
                            for (vCh in spatialVoicedOrSmallAlts(altStr[0])) {
                                val smallYoonBoost = prevIsIColumn && (vCh == 'ゃ' || vCh == 'ゅ' || vCh == 'ょ')
                                val mult = if (smallYoonBoost) 1.05f else 0.85f
                                add(vCh.toString() to (altSpatialProb * mult).coerceAtMost(0.95f))
                            }
                        }
                    }

                    for ((candAltStr, candSpatialProb) in candidateAlts) {
                        val replaceTag = "$PREFIX_REPLACE$candAltStr"
                        val tid = lookup[replaceTag]
                        val neuralProb = if (tid != null && tid in 1 until probs.size) probs[tid] else 0f

                        val candRatio = candSpatialProb / prior.committedProb.coerceAtLeast(1e-4f)
                        val altIsKana = candAltStr.firstOrNull()?.let { it in 'ぁ'..'ん' } == true
                        val strongSpatialDirect = if (isNonKanaSymbol && altIsKana) {
                            candSpatialProb >= 0.16f && candRatio >= 0.24f
                        } else {
                            candSpatialProb >= config.spatialDirectViterbiMinProb &&
                                candRatio >= config.spatialDirectViterbiMinRatio
                        }
                        val neuralSupports = neuralProb >= config.spatialMinNeuralProb ||
                            (a.keepProb <= 0.75f && neuralProb >= 0.02f) ||
                            strongSpatialDirect
                        if (!neuralSupports) continue

                        val altTagsCheck = primaryTags.toMutableList()
                        altTagsCheck[a.pos] = replaceTag
                        val existingReading = applyTags(chars, altTagsCheck)
                        val existingIdx = results.indexOfFirst { it.reading == existingReading }
                        if (existingIdx >= 0) {
                            val existing = results[existingIdx]
                            results[existingIdx] = existing.copy(
                                confidence = maxOf(existing.confidence, candSpatialProb * 0.85f),
                                viaSpatialRescue = true,
                            )
                            continue
                        }

                        options.add(
                            SpatialRescueOption(
                                pos = a.pos,
                                tag = replaceTag,
                                neuralProb = neuralProb,
                                spatialProb = candSpatialProb,
                                keepProb = a.keepProb,
                                score = candSpatialProb * (0.30f + neuralProb) + (1f - a.keepProb) * 0.25f,
                            )
                        )
                    }
                }
            }

            options.sortByDescending { it.score }
            val singleSpatialCap = if (isPass2) 2 else config.maxReadingCandidates
            val spatialPoolCap = if (isPass2) 3 else config.maxReadingCandidates + 2
            for (opt in options) {
                if (results.size >= singleSpatialCap) break
                val altTags = primaryTags.toMutableList()
                altTags[opt.pos] = opt.tag
                val altReading = applyTags(chars, altTags)
                if (KanaInputNormalizer.digitSpansSignature(altReading) != inputDigits) continue
                if (!seenReadings.add(altReading)) continue

                var minProb = maxOf(opt.neuralProb, opt.spatialProb * 0.85f)
                var maxKeep = opt.keepProb
                var edits = 0
                for (a in analyses) {
                    val tagAtPos = altTags[a.pos]
                    if (tagAtPos != TAG_KEEP) {
                        edits++
                        val p = if (a.pos == opt.pos) minProb else a.selectedProb
                        if (p < minProb) minProb = p
                        if (a.keepProb > maxKeep) maxKeep = a.keepProb
                    }
                }
                results.add(
                    buildReadingCandidate(
                        reading = altReading,
                        inputLength = inputText.length,
                        appliedTags = altTags,
                        confidence = minProb.coerceIn(0f, 1f),
                        maxKeepProbAtEdits = maxKeep,
                        isPrimary = false,
                        viaTwoAxis = false,
                        viaBranch = true,
                        editCount = edits,
                        viaSoftRescue = false,
                        viaSpatialRescue = true,
                    )
                )
            }

            // Multi-position joint spatial rescue: when >= 2 distinct characters had ambiguous
            // physical touches (e.g. 2 shallow/angled flicks in one sentence), emit joint
            // candidates applying top spatial alternatives at each ambiguous position together.
            val topPerPos = LinkedHashMap<Int, MutableList<SpatialRescueOption>>()
            for (opt in options) {
                if (opt.spatialProb < 0.18f) continue
                val bucket = topPerPos.getOrPut(opt.pos) { ArrayList(2) }
                if (bucket.size < 2 && bucket.none { it.tag == opt.tag }) {
                    bucket.add(opt)
                }
            }
            if (topPerPos.size >= 2) {
                val topMulti = topPerPos.values.map { it.first() }
                val jointCombos = ArrayList<List<SpatialRescueOption>>(4)
                jointCombos.add(topMulti.take(2))
                // If either of the top-2 positions has a competitive secondary variant (e.g. `KeyYA`
                // bracket expanding to both `ゆ` and `ゅ` in `し）うまつ...のんびる`), also emit that pair.
                val posBuckets = topPerPos.values.take(2)
                for (slot in 0..1) {
                    val altOpt = posBuckets[slot].getOrNull(1) ?: continue
                    if (altOpt.spatialProb >= 0.20f) {
                        val altPair = if (slot == 0) {
                            listOf(altOpt, posBuckets[1].first())
                        } else {
                            listOf(posBuckets[0].first(), altOpt)
                        }
                        jointCombos.add(altPair)
                    }
                }
                if (topMulti.size >= 3 && topMulti[2].spatialProb >= 0.24f) {
                    jointCombos.add(topMulti.take(3))
                }
                val jointCap = spatialPoolCap + 1
                for (chosen in jointCombos) {
                    if (results.size >= jointCap) break
                    val jointTags = primaryTags.toMutableList()
                    val chosenByPos = chosen.associateBy { it.pos }
                    for (opt in chosen) {
                        jointTags[opt.pos] = opt.tag
                    }
                    val jointReading = applyTags(chars, jointTags)
                    if (KanaInputNormalizer.digitSpansSignature(jointReading) != inputDigits) continue
                    if (!seenReadings.add(jointReading)) continue

                    var minProb = 1.0f
                    var maxKeep = 0.0f
                    var edits = 0
                    for (a in analyses) {
                        val tagAtPos = jointTags[a.pos]
                        if (tagAtPos != TAG_KEEP) {
                            edits++
                            val optAt = chosenByPos[a.pos]
                            val p = if (optAt != null) {
                                maxOf(optAt.neuralProb, optAt.spatialProb * 0.85f)
                            } else {
                                a.selectedProb
                            }
                            if (p < minProb) minProb = p
                            if (a.keepProb > maxKeep) maxKeep = a.keepProb
                        }
                    }
                    results.add(
                        buildReadingCandidate(
                            reading = jointReading,
                            inputLength = inputText.length,
                            appliedTags = jointTags,
                            confidence = minProb.coerceIn(0f, 1f),
                            maxKeepProbAtEdits = maxKeep,
                            isPrimary = false,
                            viaTwoAxis = false,
                            viaBranch = true,
                            editCount = edits,
                            viaSoftRescue = false,
                            viaSpatialRescue = true,
                        )
                    )
                }
            }
        }

        // 3. Soft dakuten/handakuten & high-confidence same-key Flick/small-kana Viterbi-only rescue
        // (e.g. `えひてたいをつる` -> `えびでたいをつる`, `ありかたう`/`ありがたう` -> `ありがとう`)
        if (allowSoftRescue && results.size < config.maxReadingCandidates) {
            val softPositions = ArrayList<Pair<PositionAnalysis, TagCandidate>>()
            for (a in analyses) {
                if (a.pos == 0 || a.selectedTag != TAG_KEEP) continue
                if (a.keepProb > config.dakutenRescueKeepMax) continue
                val ch = chars[a.pos - 1]
                val dakutenCounterparts = DAKUTEN_COUNTERPARTS[ch]
                val flickCounterparts = FLICK_SAME_KEY_COUNTERPARTS[ch]
                val smallCounterpart = SMALL_KANA_COUNTERPARTS[ch]
                val softTag = a.topEdits.firstOrNull { cand ->
                    if (!cand.tag.startsWith(PREFIX_REPLACE)) return@firstOrNull false
                    val rep = cand.tag.substring(PREFIX_REPLACE.length)
                    when {
                        dakutenCounterparts != null && rep in dakutenCounterparts ->
                            cand.prob >= config.dakutenRescueMinProb
                        flickCounterparts != null && rep in flickCounterparts ->
                            a.keepProb <= 0.35f && cand.prob >= 0.50f
                        rep == smallCounterpart && !(rep == "っ" && a.pos == chars.size) ->
                            a.keepProb <= 0.35f && cand.prob >= 0.50f
                        else -> false
                    }
                }
                if (softTag != null) {
                    softPositions.add(a to softTag)
                }
            }
            if (softPositions.isNotEmpty() && softPositions.size <= config.dakutenRescueMaxEdits + 1) {
                softPositions.sortBy { it.first.keepProb }
                val chosen = softPositions.take(config.dakutenRescueMaxEdits)
                val softTags = primaryTags.toMutableList()
                for ((a, tagCand) in chosen) {
                    softTags[a.pos] = tagCand.tag
                }
                val softReading = applyTags(chars, softTags)
                if (
                    KanaInputNormalizer.digitSpansSignature(softReading) == inputDigits &&
                    seenReadings.add(softReading)
                ) {
                    var minProb = 1.0f
                    var maxKeep = 0.0f
                    var edits = 0
                    val chosenMap = chosen.associate { it.first.pos to it.second.prob }
                    for (a in analyses) {
                        val tagAtPos = softTags[a.pos]
                        if (tagAtPos != TAG_KEEP) {
                            edits++
                            val p = chosenMap[a.pos] ?: a.selectedProb
                            if (p < minProb) minProb = p
                            if (a.keepProb > maxKeep) maxKeep = a.keepProb
                        }
                    }
                    results.add(
                        buildReadingCandidate(
                            reading = softReading,
                            inputLength = inputText.length,
                            appliedTags = softTags,
                            confidence = minProb,
                            maxKeepProbAtEdits = maxKeep,
                            isPrimary = false,
                            viaTwoAxis = false,
                            viaBranch = true,
                            editCount = edits,
                            viaSoftRescue = true,
                        )
                    )
                }
            }
        }

        return PassDecodeOutput(
            candidates = results,
            guardrailReverted = guardrailReverted,
        )
    }

    private fun selectBestBranchPosition(
        analyses: List<PositionAnalysis>,
        config: KanaTypoDecodeConfig,
    ): PositionAnalysis? {
        var best: PositionAnalysis? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (a in analyses) {
            if (a.keepProb > config.branchKeepMax) continue
            if (a.topEdits.isEmpty()) continue
            val top1 = a.topEdits[0]
            val top2 = a.topEdits.getOrNull(1)

            // Qualifying cases:
            // (a) Primary accepted top1, and top2 is competitive
            // (b) Primary abstained (e.g. prob split across 3 tags like 0.34 / 0.33 / 0.25 with P(KEEP) ~ 0)
            val hasCompetingAlternative = if (a.selectedTag == TAG_KEEP) {
                top1.prob >= config.branchMinProb
            } else {
                top2 != null &&
                    top2.prob >= config.branchMinProb &&
                    (
                        top2.prob >= config.branchCompetitiveProb ||
                            (top1.prob - top2.prob) <= config.branchMaxGap ||
                            a.keepProb <= config.twoAxisKeepMax
                        )
            }
            if (!hasCompetingAlternative) continue

            // Prefer ASCII QWERTY residue and lowest P($KEEP) with closest competition
            val asciiBonus = if (a.isAsciiQwerty) 1.0f else 0.0f
            val runnerUpProb = if (a.selectedTag == TAG_KEEP) top1.prob else (top2?.prob ?: 0f)
            val score = asciiBonus + (1.0f - a.keepProb) + runnerUpProb
            if (score > bestScore) {
                bestScore = score
                best = a
            }
        }
        return best
    }

    private fun softmaxKeepAndTopNonKeep(
        row: FloatArray,
        idToTag: Array<String>,
        isClsPosition: Boolean,
        isLastCharPosition: Boolean = false,
        returnFullProbs: Boolean = false,
        exps: DoubleArray,
    ): Triple<Float, List<TagCandidate>, FloatArray?> {
        var maxLogit = Float.NEGATIVE_INFINITY
        for (i in row.indices) {
            val v = row[i]
            if (v > maxLogit) maxLogit = v
        }

        var sumExp = 0.0
        for (i in row.indices) {
            val e = exp((row[i] - maxLogit).toDouble())
            exps[i] = e
            sumExp += e
        }

        val keepProb = (exps[0] / sumExp).toFloat()
        val fullProbs = if (returnFullProbs) FloatArray(row.size) else null
        if (fullProbs != null) {
            fullProbs[0] = keepProb
        }

        // Find top 3 valid non-$KEEP tags
        var id1 = -1; var p1 = -1f
        var id2 = -1; var p2 = -1f
        var id3 = -1; var p3 = -1f

        for (i in 1 until row.size) {
            if (i >= idToTag.size) break
            // A common positive denominator and strict ordering mean that a smaller
            // numerator can never displace the current third choice, even on a Float tie.
            if (fullProbs == null && id3 >= 0 && exps[i] <= exps[id3]) continue
            val prob = (exps[i] / sumExp).toFloat()
            if (fullProbs != null) {
                fullProbs[i] = prob
            }
            val tag = idToTag[i]
            if (isClsPosition && !tag.startsWith(PREFIX_APPEND)) continue
            if (isLastCharPosition && tag == TAG_SWAP_NEXT) continue
            when {
                prob > p1 -> {
                    id3 = id2; p3 = p2
                    id2 = id1; p2 = p1
                    id1 = i; p1 = prob
                }
                prob > p2 -> {
                    id3 = id2; p3 = p2
                    id2 = i; p2 = prob
                }
                prob > p3 -> {
                    id3 = i; p3 = prob
                }
            }
        }

        val top = ArrayList<TagCandidate>(3)
        if (id1 > 0) top.add(TagCandidate(id1, idToTag[id1], p1))
        if (id2 > 0) top.add(TagCandidate(id2, idToTag[id2], p2))
        if (id3 > 0) top.add(TagCandidate(id3, idToTag[id3], p3))
        return Triple(keepProb, top, fullProbs)
    }

    private fun buildReadingCandidate(
        reading: String,
        inputLength: Int,
        appliedTags: List<String>,
        confidence: Float,
        maxKeepProbAtEdits: Float,
        isPrimary: Boolean,
        viaTwoAxis: Boolean,
        viaBranch: Boolean,
        editCount: Int,
        viaSoftRescue: Boolean = false,
        viaSpatialRescue: Boolean = false,
    ): ReadingCandidate {
        val lastPos = appliedTags.lastIndex
        val trailingCharIsSmall = reading.lastOrNull() in SMALL_TRAILING_MORA_CHARS
        val touchesTrailing = (lastPos >= 1 && appliedTags[lastPos] != TAG_KEEP) ||
            (lastPos >= 2 && trailingCharIsSmall && appliedTags[lastPos - 1] != TAG_KEEP) ||
            (lastPos >= 2 && appliedTags[lastPos - 1] == TAG_SWAP_NEXT) ||
            (lastPos >= 2 && appliedTags[lastPos - 1] == TAG_DELETE) ||
            (lastPos >= 2 && appliedTags[lastPos - 1].startsWith(PREFIX_APPEND))
        return ReadingCandidate(
            reading = reading,
            confidence = confidence,
            maxKeepProbAtEdits = maxKeepProbAtEdits,
            isPrimary = isPrimary,
            viaTwoAxis = viaTwoAxis,
            viaBranch = viaBranch,
            editCount = editCount,
            viaSoftRescue = viaSoftRescue,
            viaSpatialRescue = viaSpatialRescue,
            lengthDelta = reading.length - inputLength,
            hasSwapEdit = appliedTags.any { it == TAG_SWAP_NEXT },
            hasDeleteEdit = appliedTags.any { it == TAG_DELETE },
            hasLeadingBosAppend = appliedTags.firstOrNull()?.startsWith(PREFIX_APPEND) == true,
            touchesTrailingEdge = touchesTrailing,
        )
    }

    fun applyTags(chars: List<String>, tags: List<String>): String {
        require(tags.size == chars.size + 1) {
            "Tag count (${tags.size}) must equal chars.size + 1 (${chars.size + 1})"
        }
        val sb = StringBuilder(chars.size + 8)
        val clsTag = tags[0]
        if (clsTag.startsWith(PREFIX_APPEND)) {
            sb.append(clsTag.substring(PREFIX_APPEND.length))
        }
        var i = 0
        while (i < chars.size) {
            val ch = chars[i]
            val tag = tags[i + 1]
            when {
                tag == TAG_SWAP_NEXT && i + 1 < chars.size -> {
                    sb.append(chars[i + 1])
                    sb.append(ch)
                    val nextTag = tags[i + 2]
                    if (nextTag.startsWith(PREFIX_APPEND)) {
                        sb.append(nextTag.substring(PREFIX_APPEND.length))
                    }
                    i += 2
                    continue
                }
                tag == TAG_KEEP -> sb.append(ch)
                tag == TAG_DELETE -> Unit
                tag.startsWith(PREFIX_APPEND) -> {
                    sb.append(ch)
                    sb.append(tag.substring(PREFIX_APPEND.length))
                }
                tag.startsWith(PREFIX_REPLACE) -> {
                    sb.append(tag.substring(PREFIX_REPLACE.length))
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    private fun isAsciiLowerLetter(ch: String): Boolean =
        ch.length == 1 && ch[0] in 'a'..'z'

    private fun isDigitChar(ch: String): Boolean =
        ch.length == 1 && ch[0] in '0'..'9'

    private fun isForbiddenEditAtPosition(
        chars: List<String>,
        pos: Int,
        tag: String,
        config: KanaTypoDecodeConfig,
        allowPairedTrailingDelete: Boolean = false,
    ): Boolean {
        if (tag == TAG_KEEP) return false
        // Never convert a trailing `つ` at the end of a reading into a dangling sokuon `っ`
        if (pos == chars.size && chars[pos - 1] == "つ" && tag == "${PREFIX_REPLACE}っ") {
            return true
        }
        // Composing-prefix protection: never delete the very last character unless it is a true bounce
        // (repeated char like `ありがとうう` -> `ありがとう`) or a paired 3-char block transposition
        // (`したま` -> `$APPEND_ま` + trailing `$DELETE(ま)` -> `ました`), so starting a new word
        // (`ごれんらくあ`) never gets truncated to `ご連絡`.
        if (config.guardTrailingNonBounceDelete && pos == chars.size && tag == TAG_DELETE) {
            val isBounce = chars.size >= 2 && chars[pos - 1] == chars[pos - 2]
            if (!isBounce && !allowPairedTrailingDelete) return true
        }
        // Strict digit-span preservation: never delete/replace/swap a digit, never swap kana with a
        // following digit (`45ふん` -> `4ふ5ん`), and never insert kana between two digits.
        if (pos > 0 && isDigitChar(chars[pos - 1])) {
            if (tag == TAG_DELETE || tag.startsWith(PREFIX_REPLACE) || tag == TAG_SWAP_NEXT) {
                return true
            }
            if (tag.startsWith(PREFIX_APPEND) && pos < chars.size && isDigitChar(chars[pos])) {
                return true
            }
        }
        if (tag == TAG_SWAP_NEXT && pos < chars.size && isDigitChar(chars[pos])) {
            return true
        }
        return false
    }

    private fun isDakutenOrSmallKanaReplace(ch: String, tag: String): Boolean {
        if (!tag.startsWith(PREFIX_REPLACE)) return false
        val rep = tag.substring(PREFIX_REPLACE.length)
        if (DAKUTEN_COUNTERPARTS[ch]?.contains(rep) == true) return true
        return SMALL_KANA_COUNTERPARTS[ch] == rep
    }

    private val SMALL_KANA_COUNTERPARTS: Map<String, String> = mapOf(
        "つ" to "っ", "っ" to "つ",
        "や" to "ゃ", "ゃ" to "や",
        "ゆ" to "ゅ", "ゅ" to "ゆ",
        "よ" to "ょ", "ょ" to "よ",
        "あ" to "ぁ", "ぁ" to "あ",
        "い" to "ぃ", "ぃ" to "い",
        "う" to "ぅ", "ぅ" to "う",
        "え" to "ぇ", "ぇ" to "え",
        "お" to "ぉ", "ぉ" to "お",
    )

    private val FLICK_SAME_KEY_COUNTERPARTS: Map<String, Set<String>> = buildMap {
        val groups = listOf(
            listOf("あ", "い", "う", "え", "お"),
            listOf("か", "き", "く", "け", "こ"),
            listOf("さ", "し", "す", "せ", "そ"),
            listOf("た", "ち", "つ", "て", "と"),
            listOf("な", "に", "ぬ", "ね", "の"),
            listOf("は", "ひ", "ふ", "へ", "ほ"),
            listOf("ま", "み", "む", "め", "も"),
            listOf("や", "ゆ", "よ"),
            listOf("ら", "り", "る", "れ", "ろ"),
            listOf("わ", "を", "ん", "ー"),
        )
        for (group in groups) {
            for (c in group) {
                put(c, group.filterTo(HashSet()) { it != c })
            }
        }
    }

    private val SMALL_TRAILING_MORA_CHARS: Set<Char> = setOf(
        'ゃ', 'ゅ', 'ょ', 'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ', 'っ', 'ゎ',
    )

    private val I_COLUMN_KANA_CHARS: Set<Char> = setOf(
        'き', 'し', 'ち', 'に', 'ひ', 'み', 'り', 'ぎ', 'じ', 'び', 'ぴ',
    )

    private val DAKUTEN_COUNTERPARTS: Map<String, Set<String>> = buildMap {
        val groups = listOf(
            listOf("か", "が"), listOf("き", "ぎ"), listOf("く", "ぐ"), listOf("け", "げ"), listOf("こ", "ご"),
            listOf("さ", "ざ"), listOf("し", "じ"), listOf("す", "ず"), listOf("せ", "ぜ"), listOf("そ", "ぞ"),
            listOf("た", "だ"), listOf("ち", "ぢ"), listOf("つ", "づ"), listOf("て", "で"), listOf("と", "ど"),
            listOf("は", "ば", "ぱ"), listOf("ひ", "び", "ぴ"), listOf("ふ", "ぶ", "ぷ"), listOf("へ", "べ", "ぺ"), listOf("ほ", "ぼ", "ぽ"),
            listOf("う", "ゔ"),
        )
        for (group in groups) {
            for (c in group) {
                put(c, group.filterTo(HashSet()) { it != c })
            }
        }
    }

    private fun spatialVoicedOrSmallAlts(base: Char): List<Char> = when (base) {
        'か' -> listOf('が')
        'き' -> listOf('ぎ')
        'く' -> listOf('ぐ')
        'け' -> listOf('げ')
        'こ' -> listOf('ご')
        'さ' -> listOf('ざ')
        'し' -> listOf('じ')
        'す' -> listOf('ず')
        'せ' -> listOf('ぜ')
        'そ' -> listOf('ぞ')
        'た' -> listOf('だ')
        'ち' -> listOf('ぢ')
        'つ' -> listOf('っ', 'づ')
        'て' -> listOf('で')
        'と' -> listOf('ど')
        'は' -> listOf('ば', 'ぱ')
        'ひ' -> listOf('び', 'ぴ')
        'ふ' -> listOf('ぶ', 'ぷ')
        'へ' -> listOf('べ', 'ぺ')
        'ほ' -> listOf('ぼ', 'ぽ')
        'や' -> listOf('ゃ')
        'ゆ' -> listOf('ゅ')
        'よ' -> listOf('ょ')
        else -> emptyList()
    }
}
