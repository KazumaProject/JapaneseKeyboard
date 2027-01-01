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
        composingInputLength: Int,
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

        val ubyteLen = composingInputLength.coerceIn(0, UByte.MAX_VALUE.toInt()).toUByte()
        fun fullInputCandidate(string: String, type: Byte, score: Int = 0): Candidate =
            Candidate(
                string = string,
                type = type,
                length = ubyteLen,
                score = score,
                fullLength = composingInputLength,
            )

        fun Candidate.withFullComposingLength(): Candidate =
            copy(length = ubyteLen, fullLength = composingInputLength)

        val jaCache = HashMap<String, List<Candidate>>()
        suspend fun convertJapaneseCached(kana: String): List<Candidate> =
            jaCache[kana] ?: convertJapanese(kana).also { jaCache[kana] = it }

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
        ): String {
            val surfaceSb = StringBuilder()
            for (i in targetSpans.indices) {
                val span = targetSpans[i]
                if (span.start < 0 || span.end > rawPrefix.length || span.end <= span.start) continue
                val piece = rawPrefix.substring(span.start, span.end)
                val isLast = (i == targetSpans.lastIndex)
                when (span.lang) {
                    BoundarySpanLang.RO -> {
                        val kana = romajiToKana(piece, true)
                        val jaBest = if (kana.isNotEmpty()) {
                            convertJapaneseCached(kana).firstOrNull()?.string ?: kana
                        } else {
                            ""
                        }
                        surfaceSb.append(jaBest)
                    }

                    BoundarySpanLang.EN -> {
                        val lower = piece.lowercase(Locale.ROOT)
                        val canon = if (applyCanonical && piece.none { it in 'A'..'Z' }) {
                            engine?.canonicalForEnWord(lower)
                        } else {
                            null
                        }
                        surfaceSb.append(canon ?: piece)
                    }

                    BoundarySpanLang.SYM -> {
                        val adjEn = (i > 0 && targetSpans[i - 1].lang == BoundarySpanLang.EN) ||
                            (!isLast && targetSpans[i + 1].lang == BoundarySpanLang.EN)
                        if (adjEn) {
                            surfaceSb.append(piece)
                        } else {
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
                        }
                    }
                }
            }
            return surfaceSb.toString()
        }

        when {
            !hasEn && hasRo -> {
                val fullKana = romajiToKana(rawPrefix, true)
                for (cand in convertJapaneseCached(fullKana)) {
                    addUnique(cand)
                }
                if (includeTop2 && segmentResult.hasTop2) {
                    val altSurface = buildJoinedSurface(segmentResult.top2Spans, canonicalCasingEnabled)
                    if (altSurface.isNotEmpty() && altSurface != fullKana && !isBlocked(altSurface) && seen.add(altSurface)) {
                        val top2Type = if (segmentResult.top2Spans.all { it.lang != BoundarySpanLang.RO }) {
                            CANDIDATE_TYPE_ENGLISH.toByte()
                        } else {
                            0
                        }
                        result.add(
                            1.coerceAtMost(result.size),
                            fullInputCandidate(altSurface, type = top2Type),
                        )
                    }
                }
            }

            hasEn && !hasRo -> {
                val lower = rawPrefix.lowercase(Locale.ROOT)
                if (canonicalCasingEnabled && rawPrefix.none { it in 'A'..'Z' }) {
                    engine?.canonicalForEnWord(lower)?.let { canon ->
                        addUnique(fullInputCandidate(canon, type = CANDIDATE_TYPE_ENGLISH.toByte()))
                    }
                }
                addUnique(fullInputCandidate(rawPrefix, type = CANDIDATE_TYPE_ENGLISH.toByte()))
                for (cand in lookupEnglish(rawPrefix)) {
                    addUnique(cand.withFullComposingLength())
                }
                if (includeTop2 && segmentResult.hasTop2) {
                    val altSurface = buildJoinedSurface(segmentResult.top2Spans, canonicalCasingEnabled)
                    addUnique(fullInputCandidate(altSurface, type = 0))
                }
                // Also offer Japanese conversion when ambiguous words can parse as kana.
                if (rawPrefix.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                    val kana = romajiToKana(rawPrefix, true)
                    if (kana.any { it in '\u3041'..'\u3096' } && kana.none { it in 'a'..'z' || it in 'A'..'Z' }) {
                        for (cand in convertJapaneseCached(kana).take(2)) {
                            addUnique(cand.withFullComposingLength())
                        }
                    }
                }
            }

            else -> {
                val primarySurface = buildJoinedSurface(spans, canonicalCasingEnabled)
                addUnique(fullInputCandidate(primarySurface, type = 0))
                if (canonicalCasingEnabled) {
                    val lowerSurface = buildJoinedSurface(spans, applyCanonical = false)
                    addUnique(fullInputCandidate(lowerSurface, type = 0))
                }
                if (includeTop2 && segmentResult.hasTop2) {
                    val altSurface = buildJoinedSurface(segmentResult.top2Spans, canonicalCasingEnabled)
                    addUnique(fullInputCandidate(altSurface, type = 0))
                }
                // Also offer plain Japanese reading conversion and raw ASCII as fallbacks.
                val fullKana = romajiToKana(rawPrefix, true)
                if (fullKana.isNotEmpty()) {
                    addUnique(fullInputCandidate(fullKana, type = 0))
                }
                addUnique(fullInputCandidate(rawPrefix, type = CANDIDATE_TYPE_ENGLISH.toByte()))
            }
        }

        return result
    }
}
