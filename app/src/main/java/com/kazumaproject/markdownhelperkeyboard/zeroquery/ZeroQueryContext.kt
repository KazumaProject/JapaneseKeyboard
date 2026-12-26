package com.kazumaproject.markdownhelperkeyboard.zeroquery

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EXACT_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PREDICTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory

/** A transient semantic lookup only. The editor, ordinary dictionaries and learning use the original key. */
data class ZeroQueryContext(
    val key: String,
    val previous: String? = null,
    val categoryHint: Int = 0,
    val rightId: Int = -1,
) {
    internal val isParticle: Boolean get() = key in PARTICLES

    /**
     * Only a standalone particle needs left context. Use the untrimmed cursor read: a failed
     * read may fall back to a confirmed tap, but a mismatching read or a separator never may.
     */
    internal fun withAdjacentNoun(
        before: String?,
        recent: ZeroQueryContext?,
        chained: Boolean,
    ): ZeroQueryContext? {
        if (!isParticle) return this
        val prior = recent?.takeIf { it.previous == null && it.key !in PARTICLES }
        if (before == null) return if (chained) prior?.followedBy(key) else null
        if (!before.endsWith(key)) return null
        val prefix = before.dropLast(key.length)
        if (prefix.isEmpty() || boundary(prefix.last())) return null
        if (prior != null && prefix.endsWith(prior.key)) return prior.followedBy(key)
        val start = prefix.indexOfLast(::boundary) + 1
        // A full window may start inside a word. The caller requests key.length + LEFT_WINDOW.
        if (start == 0 && (prefix.length >= LEFT_WINDOW || prefix.first().isLowSurrogate())) return null
        val noun = prefix.substring(start)
        return if (noun in PARTICLES) null else ZeroQueryContext(key, previous = noun)
    }

    private fun followedBy(particle: String) =
        ZeroQueryContext(particle, previous = key, categoryHint = categoryHint, rightId = rightId)

    internal companion object {
        const val LEFT_WINDOW = 14
        private val PARTICLES = setOf("は", "が", "を", "に", "で", "と", "の", "へ", "も", "から", "まで", "には", "では")

        private fun boundary(ch: Char): Boolean =
            ch.isWhitespace() || ch in "。、！？!?「」『』（）()【】[]〈〉《》〔〕.,;:，．；："

        /** The segments must cover exactly this reading and the text actually sent to the editor. */
        fun fromCandidate(
            output: String,
            reading: String,
            candidate: Candidate,
            segments: List<CandidateConversionSegment>,
            verifiedCategory: DictionaryCategory?,
            standardIds: Boolean,
        ): ZeroQueryContext {
            val plain = ZeroQueryContext(output)
            if (output != candidate.commitText || output != candidate.string ||
                candidate.presentation != null || candidate.sourceId != null || output in PARTICLES
            ) return plain
            if (candidate.dateFormat != null) return ZeroQueryContext(output, categoryHint = 701)
            if (candidate.type != CANDIDATE_TYPE_CONVERSION &&
                candidate.type != CANDIDATE_TYPE_EXACT_DICTIONARY &&
                candidate.type != CANDIDATE_TYPE_PREDICTION
            ) return plain
            if (candidate.correctionMask != 0 || candidate.yomi != reading ||
                candidate.effectiveLength != reading.length || segments.isEmpty()
            ) return plain
            var end = 0
            for (segment in segments) {
                if (segment.inputStart != end || segment.inputEnd <= end || segment.output.isEmpty()) return plain
                end = segment.inputEnd
            }
            if (end != reading.length || segments.joinToString("") { it.output } != output) return plain
            if (segments.size > 1) {
                // Do not attach the entire path's labels or the final particle's ID to a noun.
                // Keep contiguous parts of a compound together, including a possible final particle.
                var nounEnd = segments.lastIndex
                if (segments[nounEnd].output in PARTICLES) {
                    // The converter can emit には / では as two consecutive nodes.
                    if (segments[nounEnd].output == "は" &&
                        (segments[nounEnd - 1].output == "に" || segments[nounEnd - 1].output == "で")
                    ) nounEnd--
                    nounEnd--
                    if (nounEnd < 0 || segments[nounEnd].output in PARTICLES) return plain
                }
                var start = nounEnd
                while (start > 0 && segments[start - 1].output !in PARTICLES) start--
                if (start == 0) return plain
                return ZeroQueryContext(segments.subList(start, segments.size).joinToString("") { it.output })
            }
            val id = candidate.rightId?.toInt()
            return ZeroQueryContext(
                key = output,
                categoryHint = verifiedCategory?.let(::categoryId) ?: 0,
                rightId = id?.takeIf { standardIds && (it in 1921..1929 || it == 2027) } ?: -1,
            )
        }

        private fun categoryId(category: DictionaryCategory): Int {
            val id = ClassifiedDictionaries.find(category)?.id ?: return 0
            if (id.startsWith("person/")) return 101
            return when (id) {
                "place" -> 201
                "station", "facility/transport/airport", "facility/transport/harbor" -> 202
                "facility/education/school", "facility/education/university",
                "facility/education/preschool" -> 203
                "facility/healthcare/hospital", "facility/healthcare/clinic" -> 204
                "facility/commercial/restaurant", "facility/commercial/shopping",
                "facility/commercial/market" -> 205
                "organization" -> 301
                "work_film", "work_anime" -> 601
                "work_book", "work_manga" -> 602
                "work_music" -> 603
                "work_game" -> 604
                else -> 0
            }
        }
    }
}
