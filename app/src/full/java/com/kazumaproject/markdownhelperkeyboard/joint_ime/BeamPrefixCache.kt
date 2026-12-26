package com.kazumaproject.markdownhelperkeyboard.joint_ime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Per-model, confined to the inference dispatcher. Only non-final PROSE steps use this cache. */
internal class BeamPrefixCache {
    // Native PROSE ignores reading and these steps have no right context. The shared token
    // prefix depends on the entire batch, so a single surface is not a valid cache key.
    private data class Batch(val left: String, val style: String, val surfaces: List<String>)

    // Leave a single chunk (up to six alternatives) intact. A full 12-way expansion
    // can finish in three groups of four, plus one shared reference after the first.
    private companion object {
        const val SINGLE_CHUNK_LIMIT = 6
        const val GROUP_SIZE = 4
        const val MAX_ENTRIES = 32
    }

    private val entries = object : LinkedHashMap<Batch, FloatArray>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Batch, FloatArray>?): Boolean =
            size > MAX_ENTRIES
    }

    suspend fun score(
        left: String,
        reading: String,
        surfaces: List<String>,
        style: String,
        timeoutMs: Long,
        evaluate: suspend (List<String>, Long) -> ProseScoreResult?,
    ): ProseScoreResult? {
        val key = Batch(left, style, surfaces.toList())
        entries[key]?.let { return ProseScoreResult(it.copyOf(), 0.0, false) }
        val canSplit = surfaces.size > SINGLE_CHUNK_LIMIT &&
            CandidateReranker.canSafelyReusePrecomputedScores(
                left, "", reading, style, surfaces.toSet(), surfaces, isProseMode = true,
            )
        val result = if (canSplit) {
            scoreGroups(key, timeoutMs, evaluate)
        } else {
            evaluate(key.surfaces, timeoutMs)
        } ?: return null
        if (result.complete(surfaces.size)) entries[key] = result.scores.copyOf()
        return result
    }

    private fun ProseScoreResult.complete(size: Int) =
        !timedOut && scores.size == size && scores.all { it.isFinite() }

    // Keep completed work if a subsequent keystroke interrupts a wide expansion. Sort only
    // for prefix locality in the native trie. Restore the original branch order below.
    private suspend fun scoreGroups(
        key: Batch,
        timeoutMs: Long,
        evaluate: suspend (List<String>, Long) -> ProseScoreResult?,
    ): ProseScoreResult? {
        val start = System.nanoTime()
        fun timedOut() = ProseScoreResult(FloatArray(0), (System.nanoTime() - start) / 1e6, true)
        val surfaces = key.surfaces
        val groups = surfaces.indices.sortedBy { surfaces[it] }.chunked(GROUP_SIZE)
        val anchor = groups.first().first()
        val scores = FloatArray(surfaces.size)
        for ((i, group) in groups.withIndex()) {
            currentCoroutineContext().ensureActive()
            val indices = if (i == 0) group else listOf(anchor) + group
            val part = key.copy(surfaces = indices.map { surfaces[it] })
            val values = entries[part] ?: run {
                val remaining = if (timeoutMs > 0L) {
                    val budget = timeoutMs - (System.nanoTime() - start) / 1_000_000L
                    if (budget <= 0L) return timedOut()
                    budget
                } else 0L
                val result = evaluate(part.surfaces, remaining) ?: return null
                if (result.timedOut) return timedOut()
                if (!result.complete(indices.size)) return null
                result.scores.also { entries[part] = it.copyOf() }
            }
            // As in rerankWithPrecomputedScores, the native scorer factors a batch-specific
            // common prefix out of all log scores. The shared candidate fixes that offset.
            val shift = if (i == 0) 0f else scores[anchor] - values[0]
            for (j in indices.indices) {
                if (i > 0 && j == 0) continue
                scores[indices[j]] = values[j] + shift
            }
        }
        return ProseScoreResult(scores, (System.nanoTime() - start) / 1e6, false)
    }
}
