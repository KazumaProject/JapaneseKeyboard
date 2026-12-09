package com.kazumaproject.markdownhelperkeyboard.kana_typo

/**
 * Model-agnostic decoding thresholds for 2-axis edit decoding and Top-K reading branching.
 * Reusable across `kana_typo_v1` and future `kana_typo_v2` ONNX models without code changes.
 */
data class KanaTypoDecodeConfig(
    /** Primary acceptance threshold for normal character positions. */
    val baseTau: Float = DEFAULT_BASE_TAU,
    /** Max allowed `P($KEEP)` for non-ASCII primary edits (blocks ambiguous proper-noun edits like なかの->ながの). */
    val primaryMaxKeepProb: Float = DEFAULT_PRIMARY_MAX_KEEP_PROB,
    /** Stricter threshold for Pass 2 refinement edits so clean Pass 1 outputs are never corrupted. */
    val pass2BaseTau: Float = DEFAULT_PASS2_BASE_TAU,
    /** Stricter max allowed `P($KEEP)` on Pass 2 refinement edits. */
    val pass2MaxKeepProb: Float = DEFAULT_PASS2_MAX_KEEP_PROB,
    /** Min prob for a Pass 2 single-edit branch after a high-confidence Pass 1 edit. */
    val pass2BranchMinProb: Float = DEFAULT_PASS2_BRANCH_MIN_PROB,
    /** Max allowed `P($KEEP)` for a Pass 2 single-edit branch. */
    val pass2BranchMaxKeepProb: Float = DEFAULT_PASS2_BRANCH_MAX_KEEP_PROB,
    /** Relaxed threshold for stray ASCII lowercase (`a-z`) positions in [KanaTypoMode.QWERTY]. */
    val qwertyAsciiTau: Float = DEFAULT_QWERTY_ASCII_TAU,
    /** 2-axis rescue: max allowed `P($KEEP)` to trigger rescue below [baseTau]. */
    val twoAxisKeepMax: Float = DEFAULT_TWO_AXIS_KEEP_MAX,
    /** 2-axis rescue: min required Top-1 edit probability when `P($KEEP) <= twoAxisKeepMax`. */
    val twoAxisMinTop1: Float = DEFAULT_TWO_AXIS_MIN_TOP1,
    /** Top-K branching: max allowed `P($KEEP)` at a position to consider branching alternatives. */
    val branchKeepMax: Float = DEFAULT_BRANCH_KEEP_MAX,
    /** Top-K branching: min probability for a competing non-`$KEEP` tag to spawn a branch. */
    val branchMinProb: Float = DEFAULT_BRANCH_MIN_PROB,
    /** Top-K branching: threshold above which a runner-up tag always qualifies as competitive. */
    val branchCompetitiveProb: Float = DEFAULT_BRANCH_COMPETITIVE_PROB,
    /** Top-K branching: max gap (`top1 - alt`) to treat an alternative as competitive. */
    val branchMaxGap: Float = DEFAULT_BRANCH_MAX_GAP,
    /** Optional global single-edit branch generation (even when `primary` abstained) for downstream Viterbi. */
    val allowUncertainSingleEditBranches: Boolean = false,
    /** Max `P($KEEP)` to allow generating a Viterbi-verified single-edit branch when primary abstained. */
    val uncertainBranchKeepMax: Float = DEFAULT_UNCERTAIN_BRANCH_KEEP_MAX,
    /** Min `top1` probability for an uncertain single-edit branch. */
    val uncertainBranchMinProb: Float = DEFAULT_UNCERTAIN_BRANCH_MIN_PROB,
    /** Stricter threshold for `$DELETE` edits in primary decoding. */
    val deleteMinProb: Float = DEFAULT_DELETE_MIN_PROB,
    /** Stricter threshold for trailing-position (`pos == chars.size`) `$APPEND_*` to prevent mid-typing prefix hijacks. */
    val trailingAppendMinProb: Float = DEFAULT_TRAILING_APPEND_MIN_PROB,
    /** Max allowed `P($KEEP)` for trailing-position `$APPEND_*`. */
    val trailingAppendMaxKeep: Float = DEFAULT_TRAILING_APPEND_MAX_KEEP,
    /** Minimum probability for `<BOS>` leading `$APPEND_*` in uncertain single-edit branching. */
    val bosAppendUncertainMinProb: Float = DEFAULT_BOS_APPEND_UNCERTAIN_MIN_PROB,
    /** Max allowed `P($KEEP)` for `<BOS>` leading `$APPEND_*` in uncertain single-edit branching. */
    val bosAppendUncertainMaxKeep: Float = DEFAULT_BOS_APPEND_UNCERTAIN_MAX_KEEP,
    /** Block non-bounce `$DELETE` at the final composing character (`chars[last] != chars[last - 1]`). */
    val guardTrailingNonBounceDelete: Boolean = false,
    /** Soft dakuten/handakuten Viterbi-only rescue: max `P($KEEP)` to consider a suspicious dakuten swap. */
    val dakutenRescueKeepMax: Float = DEFAULT_DAKUTEN_RESCUE_KEEP_MAX,
    /** Soft dakuten/handakuten Viterbi-only rescue: min probability of the dakuten/handakuten `$REPLACE_*` tag. */
    val dakutenRescueMinProb: Float = DEFAULT_DAKUTEN_RESCUE_MIN_PROB,
    /** Maximum simultaneous dakuten/handakuten positions combined into a single soft-rescue candidate. */
    val dakutenRescueMaxEdits: Int = DEFAULT_DAKUTEN_RESCUE_MAX_EDITS,
    /** Spatial Layer 1: min physical touch probability on an alternative char to trigger boundary rescue. */
    val spatialMinAltProb: Float = DEFAULT_SPATIAL_MIN_ALT_PROB,
    /** Spatial Layer 1: min likelihood ratio (`altProb / committedProb`) to treat a touch as boundary-ambiguous. */
    val spatialMinLikelihoodRatio: Float = DEFAULT_SPATIAL_MIN_LIKELIHOOD_RATIO,
    /** Spatial Layer 1: min neural probability for `$REPLACE_<alt>` to pair with an ambiguous touch. */
    val spatialMinNeuralProb: Float = DEFAULT_SPATIAL_MIN_NEURAL_PROB,
    /** Spatial Layer 1: min spatial probability to allow direct Viterbi rescue even when neural prob is tiny (e.g. border symbol->kana). */
    val spatialDirectViterbiMinProb: Float = DEFAULT_SPATIAL_DIRECT_VITERBI_MIN_PROB,
    /** Spatial Layer 1: min likelihood ratio for direct Viterbi spatial rescue. */
    val spatialDirectViterbiMinRatio: Float = DEFAULT_SPATIAL_DIRECT_VITERBI_MIN_RATIO,
    /** Spatial Layer 1: extra neural threshold margin when a key was tapped dead-center (`isCleanCenter`). */
    val spatialCleanCenterTauBonus: Float = DEFAULT_SPATIAL_CLEAN_CENTER_TAU_BONUS,
    /** Maximum number of distinct reading candidates returned for Viterbi verification. */
    val maxReadingCandidates: Int = DEFAULT_MAX_READING_CANDIDATES,
) {
    companion object {
        const val DEFAULT_BASE_TAU: Float = 0.80f
        const val DEFAULT_PRIMARY_MAX_KEEP_PROB: Float = 0.10f
        const val DEFAULT_PASS2_BASE_TAU: Float = 0.80f
        const val DEFAULT_PASS2_MAX_KEEP_PROB: Float = 0.10f
        const val DEFAULT_PASS2_BRANCH_MIN_PROB: Float = 0.50f
        const val DEFAULT_PASS2_BRANCH_MAX_KEEP_PROB: Float = 0.32f
        const val DEFAULT_QWERTY_ASCII_TAU: Float = 0.60f
        const val DEFAULT_TWO_AXIS_KEEP_MAX: Float = 0.02f
        const val DEFAULT_TWO_AXIS_MIN_TOP1: Float = 0.45f
        const val DEFAULT_BRANCH_KEEP_MAX: Float = 0.05f
        const val DEFAULT_BRANCH_MIN_PROB: Float = 0.12f
        const val DEFAULT_BRANCH_COMPETITIVE_PROB: Float = 0.20f
        const val DEFAULT_BRANCH_MAX_GAP: Float = 0.35f
        const val DEFAULT_UNCERTAIN_BRANCH_KEEP_MAX: Float = 0.55f
        const val DEFAULT_UNCERTAIN_BRANCH_MIN_PROB: Float = 0.14f
        const val DEFAULT_DELETE_MIN_PROB: Float = 0.80f
        const val DEFAULT_TRAILING_APPEND_MIN_PROB: Float = 0.80f
        const val DEFAULT_TRAILING_APPEND_MAX_KEEP: Float = 0.14f
        const val DEFAULT_BOS_APPEND_UNCERTAIN_MIN_PROB: Float = 0.55f
        const val DEFAULT_BOS_APPEND_UNCERTAIN_MAX_KEEP: Float = 0.20f
        const val DEFAULT_DAKUTEN_RESCUE_KEEP_MAX: Float = 0.45f
        const val DEFAULT_DAKUTEN_RESCUE_MIN_PROB: Float = 0.15f
        const val DEFAULT_DAKUTEN_RESCUE_MAX_EDITS: Int = 2
        const val DEFAULT_SPATIAL_MIN_ALT_PROB: Float = 0.14f
        const val DEFAULT_SPATIAL_MIN_LIKELIHOOD_RATIO: Float = 0.24f
        const val DEFAULT_SPATIAL_MIN_NEURAL_PROB: Float = 0.04f
        const val DEFAULT_SPATIAL_DIRECT_VITERBI_MIN_PROB: Float = 0.24f
        const val DEFAULT_SPATIAL_DIRECT_VITERBI_MIN_RATIO: Float = 0.35f
        const val DEFAULT_SPATIAL_CLEAN_CENTER_TAU_BONUS: Float = 0.05f
        const val DEFAULT_MAX_READING_CANDIDATES: Int = 3

        /** Preset tuned for 12-key specialist `kana_typo_flick_v4` (`<BOS>` + `$SWAP_NEXT` + Viterbi pool). */
        fun v4FlickPreset(): KanaTypoDecodeConfig = KanaTypoDecodeConfig(
            baseTau = 0.80f,
            primaryMaxKeepProb = 0.14f,
            pass2BaseTau = 0.80f,
            pass2MaxKeepProb = 0.14f,
            twoAxisKeepMax = 0.04f,
            twoAxisMinTop1 = 0.42f,
            branchKeepMax = 0.32f,
            branchMinProb = 0.20f,
            branchCompetitiveProb = 0.22f,
            branchMaxGap = 0.35f,
            allowUncertainSingleEditBranches = true,
            uncertainBranchKeepMax = 0.36f,
            uncertainBranchMinProb = 0.28f,
            deleteMinProb = 0.84f,
            trailingAppendMinProb = 0.80f,
            trailingAppendMaxKeep = 0.14f,
            bosAppendUncertainMinProb = 0.45f,
            bosAppendUncertainMaxKeep = 0.22f,
            guardTrailingNonBounceDelete = true,
            dakutenRescueKeepMax = 0.35f,
            dakutenRescueMinProb = 0.30f,
            maxReadingCandidates = 5,
        )
    }
}

/**
 * A candidate corrected reading produced by [KanaTypoDecoder], with neural confidence metadata
 * used by [ViterbiCorrectionVerifier] to rank and guard against false positives.
 */
data class ReadingCandidate(
    val reading: String,
    /** Geometric-mean / minimum edit probability across applied edits (0f..1f). */
    val confidence: Float,
    /** Maximum `P($KEEP)` observed among edited positions (lower = stronger typo signal). */
    val maxKeepProbAtEdits: Float,
    val isPrimary: Boolean,
    val viaTwoAxis: Boolean,
    val viaBranch: Boolean,
    val editCount: Int,
    /** True when emitted as a low-confidence dakuten/handakuten candidate that MUST pass strict Viterbi verification. */
    val viaSoftRescue: Boolean = false,
    /** True when emitted via physical touch-boundary spatial fusion (Layer 1). */
    val viaSpatialRescue: Boolean = false,
    /** Net character count change (`corrected.length - original.length`): >0 = omission recovery, <0 = extra-char delete. */
    val lengthDelta: Int = 0,
    /** True if any applied edit is `$SWAP_NEXT` transposition. */
    val hasSwapEdit: Boolean = false,
    /** True if any applied edit is `$DELETE` extra-char removal. */
    val hasDeleteEdit: Boolean = false,
    /** True if `<BOS>` leading `$APPEND_*` (position 0) was applied. */
    val hasLeadingBosAppend: Boolean = false,
    /** True if any edit touched the trailing edge (`pos >= chars.size - 1`, sensitive to mid-typing prefixes). */
    val touchesTrailingEdge: Boolean = false,
)
