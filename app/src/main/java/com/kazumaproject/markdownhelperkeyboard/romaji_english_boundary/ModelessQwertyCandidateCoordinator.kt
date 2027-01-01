package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ENGLISH
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import java.util.Locale

/**
 * Combines boundary spans with existing Sumire Japanese (`KanaKanjiEngine`) and English
 * (`EnglishEngine`) candidate providers without modifying either engine.
 */
object ModelessQwertyCandidateCoordinator {
    suspend fun buildCandidates(
        rawPrefix: String,
        segmentResult: BoundarySegmentResult,
        engine: RomajiEnglishBoundaryEngine?,
        romajiToKana: (romaji: String, flushTrailingN: Boolean) -> String,
        canonicalCasingEnabled: Boolean,
        includeTop2: Boolean,
        halfWidthNumber: Boolean,
        halfWidthSymbol: Boolean,
        convertJapanese: suspend (kanaReading: String) -> List<Candidate>,
        lookupEnglish: suspend (word: String) -> List<Candidate>,
        isBlocked: (surface: String) -> Boolean,
    ): List<Candidate> {
        val spans = segmentResult.top1Spans
        if (rawPrefix.isEmpty() || spans.isEmpty()) return emptyList()

        val hasRo = spans.any { it.lang == BoundarySpanLang.RO }
        val hasEn = spans.any { it.lang == BoundarySpanLang.EN }

        val result = ArrayList<Candidate>()
        val seen = HashSet<String>()
        fun addUnique(candidate: Candidate) {
            if (candidate.string.isEmpty()) return
            if (isBlocked(candidate.string)) return
            if (seen.add(candidate.string)) {
                result.add(candidate)
            }
        }

        suspend fun buildJoinedSurface(
            targetSpans: List<BoundarySpan>,
            applyCanonical: Boolean,
        ): Pair<String, String> {
            val surfaceSb = StringBuilder()
            val yomiSb = StringBuilder()
            for (i in targetSpans.indices) {
                val span = targetSpans[i]
                if (span.start < 0 || span.end > rawPrefix.length || span.end <= span.start) continue
                val piece = rawPrefix.substring(span.start, span.end)
                val isLast = (i == targetSpans.lastIndex)
                when (span.lang) {
                    BoundarySpanLang.RO -> {
                        val nextFirst = if (!isLast) rawPrefix.getOrNull(targetSpans[i + 1].start)?.lowercaseChar() else null
                        val flushN = isLast || nextFirst == null || nextFirst !in "aiueoyn"
                        val kana = romajiToKana(piece, flushN)
                        yomiSb.append(kana)
                        val jaBest = if (kana.isNotEmpty()) {
                            convertJapanese(kana).firstOrNull()?.string ?: kana
                        } else {
                            ""
                        }
                        surfaceSb.append(jaBest)
                    }

                    BoundarySpanLang.EN -> {
                        val lower = piece.lowercase(Locale.ROOT)
                        val canon = if (applyCanonical && piece.all { it in 'a'..'z' || it in '0'..'9' }) {
                            engine?.canonicalForEnWord(lower)
                        } else {
                            null
                        }
                        val display = canon ?: piece
                        surfaceSb.append(display)
                        yomiSb.append(piece)
                    }

                    BoundarySpanLang.SYM -> {
                        val formatted = ModelessQwertyCompositionSession.renderSpans(
                            raw = piece,
                            spans = listOf(BoundarySpan(0, piece.length, BoundarySpanLang.SYM)),
                            engine = engine,
                            romajiToKana = romajiToKana,
                            canonicalCasingEnabled = false,
                            halfWidthNumber = halfWidthNumber,
                            halfWidthSymbol = halfWidthSymbol,
                            finalizeTrailingSpan = true,
                        )
                        surfaceSb.append(formatted)
                        yomiSb.append(formatted)
                    }
                }
            }
            return surfaceSb.toString() to yomiSb.toString()
        }

        when {
            !hasEn && hasRo -> {
                val fullKana = romajiToKana(rawPrefix, true)
                for (cand in convertJapanese(fullKana)) {
                    addUnique(cand)
                }
                if (includeTop2 && segmentResult.hasTop2) {
                    val (altSurface, altYomi) = buildJoinedSurface(segmentResult.top2Spans, canonicalCasingEnabled)
                    if (altSurface.isNotEmpty() && altSurface != fullKana && !isBlocked(altSurface) && seen.add(altSurface)) {
                        result.add(1.coerceAtMost(result.size), Candidate(string = altSurface, type = CANDIDATE_TYPE_ENGLISH.toByte(), length = altYomi.length.coerceAtMost(255).toUByte(), score = 0))
                    }
                }
            }

            hasEn && !hasRo -> {
                val lower = rawPrefix.lowercase(Locale.ROOT)
                if (canonicalCasingEnabled && rawPrefix.all { it in 'a'..'z' || it in '0'..'9' }) {
                    engine?.canonicalForEnWord(lower)?.let { canon ->
                        addUnique(Candidate(string = canon, type = CANDIDATE_TYPE_ENGLISH.toByte(), length = rawPrefix.length.toUByte(), score = 0))
                    }
                }
                addUnique(Candidate(string = rawPrefix, type = CANDIDATE_TYPE_ENGLISH.toByte(), length = rawPrefix.length.toUByte(), score = 0))
                for (cand in lookupEnglish(rawPrefix)) {
                    addUnique(cand)
                }
                if (includeTop2 && segmentResult.hasTop2) {
                    val (altSurface, altYomi) = buildJoinedSurface(segmentResult.top2Spans, canonicalCasingEnabled)
                    addUnique(Candidate(string = altSurface, type = 0, length = altYomi.length.coerceAtMost(255).toUByte(), score = 0))
                }
                // Also offer Japanese conversion when ambiguous words can parse as kana.
                if (rawPrefix.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                    val kana = romajiToKana(rawPrefix, true)
                    if (kana.any { it in '\u3041'..'\u3096' } && kana.none { it in 'a'..'z' || it in 'A'..'Z' }) {
                        for (cand in convertJapanese(kana).take(2)) {
                            addUnique(cand)
                        }
                    }
                }
            }

            else -> {
                val (primarySurface, primaryYomi) = buildJoinedSurface(spans, canonicalCasingEnabled)
                addUnique(
                    Candidate(
                        string = primarySurface,
                        type = 0,
                        length = primaryYomi.length.coerceAtMost(255).toUByte(),
                        score = 0,
                    ),
                )
                if (canonicalCasingEnabled) {
                    val (lowerSurface, lowerYomi) = buildJoinedSurface(spans, applyCanonical = false)
                    addUnique(
                        Candidate(
                            string = lowerSurface,
                            type = 0,
                            length = lowerYomi.length.coerceAtMost(255).toUByte(),
                            score = 0,
                        ),
                    )
                }
                if (includeTop2 && segmentResult.hasTop2) {
                    val (altSurface, altYomi) = buildJoinedSurface(segmentResult.top2Spans, canonicalCasingEnabled)
                    addUnique(
                        Candidate(
                            string = altSurface,
                            type = 0,
                            length = altYomi.length.coerceAtMost(255).toUByte(),
                            score = 0,
                        ),
                    )
                }
                // Also offer plain Japanese reading conversion and raw ASCII as fallbacks.
                val fullKana = romajiToKana(rawPrefix, true)
                if (fullKana.isNotEmpty()) {
                    addUnique(Candidate(string = fullKana, type = 0, length = fullKana.length.coerceAtMost(255).toUByte(), score = 0))
                }
                addUnique(Candidate(string = rawPrefix, type = CANDIDATE_TYPE_ENGLISH.toByte(), length = rawPrefix.length.coerceAtMost(255).toUByte(), score = 0))
            }
        }

        return result
    }
}
