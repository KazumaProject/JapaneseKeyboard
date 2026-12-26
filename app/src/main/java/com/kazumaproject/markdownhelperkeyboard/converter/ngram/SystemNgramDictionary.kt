package com.kazumaproject.markdownhelperkeyboard.converter.ngram

import com.kazumaproject.graph.Node

interface SystemNgramDictionary {
    val ruleCount: Int
    val storageBytes: Int

    /** Literal surface lookup for display ordering, independent of the conversion path. */
    fun matchesStandaloneWord(word: String): Boolean = false

    /** Whole-input literal node only; corrected readings differing from the original input cannot match. */
    fun matchesStandaloneNode(node: Node, input: String?): Boolean = false

    /** Returns true when a single conversion node matches a per-node unigram rule. */
    fun matchesSingleNode(node: Node): Boolean = false

    fun matches(
        node0: Node,
        node1: Node,
        node2: Node?,
        node3: Node?,
        node4: Node?,
    ): Boolean

    /**
     * Returns false only when no rule can start with this adjacent node pair.
     *
     * Implementations which do not have a prefix index deliberately return true.  This method is
     * used only to prove that scoreless system n-gram reranking cannot affect the current lattice;
     * a false positive merely keeps the existing bounded N-best search, while a false negative
     * would change candidates and is therefore forbidden.
     */
    fun mayMatchFirstPair(node0: Node, node1: Node): Boolean = true

    /** Returns false only when no rule can use [node] as its first node. */
    fun mayMatchFirstNode(node: Node): Boolean = true

    /**
     * Raw packed binary blobs `(bytes, standalone)` backing this dictionary for native C++ evaluation.
     * Returns empty when backed by a custom or non-packed implementation so callers fall back to Kotlin.
     */
    fun rawPackedTables(): List<Pair<ByteArray, Boolean>> = emptyList()
}

object EmptySystemNgramDictionary : SystemNgramDictionary {
    override val ruleCount: Int = 0
    override val storageBytes: Int = 0

    override fun matches(
        node0: Node,
        node1: Node,
        node2: Node?,
        node3: Node?,
        node4: Node?,
    ): Boolean = false

    override fun mayMatchFirstPair(node0: Node, node1: Node): Boolean = false

    override fun mayMatchFirstNode(node: Node): Boolean = false
}
