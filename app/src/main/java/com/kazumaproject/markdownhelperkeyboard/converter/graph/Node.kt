package com.kazumaproject.graph

import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
enum class MozcNodeType {
    NOR,
    BOS,
    EOS,
    CON,
    HIS,
}

enum class CandidateSource {
    SYSTEM,
    UNKNOWN,
    USER_DICTIONARY,
    LEARNED_DICTIONARY,
    WEAK_LEARNED_DICTIONARY,
}

object MozcNodeAttributes {
    const val NONE = 0
    const val STARTS_WITH_PARTICLE = 1
}

data class Node(
    val l: Short,
    val r: Short,
    var score: Int,
    var f: Int,
    var g: Int = 0,
    val tango: String,
    val len: Short,
    val yomiUsed: String,
    var sPos: Int,
    var prev: Node? = null,
    var next: Node? = null,
    var adjustedScore: Int = score,
    val mozcNodeType: MozcNodeType = MozcNodeType.NOR,
    val mozcAttributes: Int = MozcNodeAttributes.NONE,
    val candidateSource: CandidateSource = CandidateSource.SYSTEM,
    var dictionaryCategories: Set<DictionaryCategory> = emptySet(),
    val correctionMask: Int = 0,
) {
    /**
     * Phase 2 Markov-preserving lexical state propagated during `FindPath.forwardDp`:
     * holds this node's own lexical ID (if content word) or the carried-over content lexical ID
     * across functional bridge particles (`が`, `を`, `に`, `で`, `の`, ...). Kept outside the
     * data-class constructor so equality, `copy()`, and existing callers remain 100% unchanged.
     */
    @Transient
    var lastContentLexId: Int = -1

    override fun toString(): String {
        return this.tango
    }
}
