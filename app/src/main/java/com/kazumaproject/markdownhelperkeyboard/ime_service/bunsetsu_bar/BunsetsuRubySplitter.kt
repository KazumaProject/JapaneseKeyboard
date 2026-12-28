package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

/**
 * A contiguous chunk of display text paired with its optional reading annotation.
 * When [ruby] is empty, no reading label should be rendered above [base].
 */
data class RubySegment(
    val base: String,
    val ruby: String,
)

/**
 * Splits a converted bunsetsu surface string into aligned [RubySegment] spans
 * so each kanji/non-kana run carries only its own reading.
 *
 * Uses bottom-up dynamic programming in O(runs * readingLength) time to avoid
 * backtracking blowups on adversarial input while preserving Unicode code points.
 */
object BunsetsuRubySplitter {

    private data class SurfaceRun(
        val text: String,
        val isKana: Boolean,
        val foldedCodePoints: IntArray,
    )

    fun split(surface: String, reading: String): List<RubySegment> {
        if (surface.isEmpty()) return emptyList()
        if (reading.isEmpty()) return listOf(RubySegment(base = surface, ruby = ""))

        val surfaceCps = surface.toCodePointArray()
        val readingCps = reading.toCodePointArray()
        val foldedReading = IntArray(readingCps.size) { foldKana(readingCps[it]) }

        val runs = buildRuns(surfaceCps)
        if (runs.all { it.isKana }) {
            return listOf(RubySegment(base = surface, ruby = ""))
        }

        val aligned = alignWithDp(runs, readingCps, foldedReading)
        if (aligned != null) return aligned

        return alignAffixFallback(surface, surfaceCps, readingCps, foldedReading)
    }

    private fun buildRuns(surfaceCps: IntArray): List<SurfaceRun> {
        val runs = ArrayList<SurfaceRun>()
        var i = 0
        while (i < surfaceCps.size) {
            val kana = isKana(surfaceCps[i])
            var j = i
            while (j < surfaceCps.size && isKana(surfaceCps[j]) == kana) {
                j++
            }
            val text = String(surfaceCps, i, j - i)
            val folded = if (kana) {
                IntArray(j - i) { offset -> foldKana(surfaceCps[i + offset]) }
            } else {
                IntArray(0)
            }
            runs.add(SurfaceRun(text = text, isKana = kana, foldedCodePoints = folded))
            i = j
        }
        return runs
    }

    private fun alignWithDp(
        runs: List<SurfaceRun>,
        readingCps: IntArray,
        foldedReading: IntArray,
    ): List<RubySegment>? {
        val runCount = runs.size
        val readLen = foldedReading.size
        // canMatch[r][c] == true iff runs[r..] can match foldedReading[c..].
        val canMatch = Array(runCount + 1) { BooleanArray(readLen + 1) }
        canMatch[runCount][readLen] = true

        // nextValid[c] tracks the smallest index k >= c where canMatch[r + 1][k] is true,
        // enabling O(1) transitions for non-kana runs (shortest match first).
        val nextValid = IntArray(readLen + 2) { if (it <= readLen) readLen else -1 }

        for (r in runCount - 1 downTo 0) {
            val run = runs[r]
            if (run.isKana) {
                val pat = run.foldedCodePoints
                val patLen = pat.size
                for (c in 0..readLen - patLen) {
                    if (canMatch[r + 1][c + patLen] && matchesSlice(foldedReading, c, pat)) {
                        canMatch[r][c] = true
                    }
                }
            } else {
                for (c in 0 until readLen) {
                    if (nextValid[c + 1] != -1) {
                        canMatch[r][c] = true
                    }
                }
            }

            if (r > 0) {
                nextValid[readLen + 1] = -1
                for (c in readLen downTo 0) {
                    nextValid[c] = if (canMatch[r][c]) c else nextValid[c + 1]
                }
            }
        }

        if (!canMatch[0][0]) return null

        val result = ArrayList<RubySegment>(runCount)
        var cursor = 0
        for (r in 0 until runCount) {
            val run = runs[r]
            if (run.isKana) {
                result.add(RubySegment(base = run.text, ruby = ""))
                cursor += run.foldedCodePoints.size
            } else {
                var end = cursor + 1
                while (end <= readLen && !canMatch[r + 1][end]) {
                    end++
                }
                if (end > readLen) return null
                val slice = String(readingCps, cursor, end - cursor)
                result.add(RubySegment(base = run.text, ruby = if (slice == run.text) "" else slice))
                cursor = end
            }
        }
        return result
    }

    private fun alignAffixFallback(
        surface: String,
        surfaceCps: IntArray,
        readingCps: IntArray,
        foldedReading: IntArray,
    ): List<RubySegment> {
        val minLen = minOf(surfaceCps.size, readingCps.size)
        var prefix = 0
        while (prefix < minLen && foldKana(surfaceCps[prefix]) == foldedReading[prefix]) {
            prefix++
        }
        var suffix = 0
        if (!(prefix == surfaceCps.size && prefix == readingCps.size)) {
            while (
                suffix < minLen - prefix &&
                foldKana(surfaceCps[surfaceCps.size - 1 - suffix]) == foldedReading[readingCps.size - 1 - suffix]
            ) {
                suffix++
            }
        }
        if (prefix + suffix >= surfaceCps.size) {
            return listOf(RubySegment(base = surface, ruby = ""))
        }

        val segments = ArrayList<RubySegment>(3)
        if (prefix > 0) {
            segments.add(RubySegment(base = String(surfaceCps, 0, prefix), ruby = ""))
        }
        val midBase = String(surfaceCps, prefix, surfaceCps.size - prefix - suffix)
        val midReadingLen = readingCps.size - prefix - suffix
        val midReading = if (midReadingLen > 0) {
            String(readingCps, prefix, midReadingLen)
        } else {
            ""
        }
        segments.add(RubySegment(base = midBase, ruby = if (midReading == midBase) "" else midReading))
        if (suffix > 0) {
            segments.add(RubySegment(base = String(surfaceCps, surfaceCps.size - suffix, suffix), ruby = ""))
        }
        return segments
    }

    private fun matchesSlice(haystack: IntArray, offset: Int, needle: IntArray): Boolean {
        for (i in needle.indices) {
            if (haystack[offset + i] != needle[i]) return false
        }
        return true
    }

    internal fun foldKana(codePoint: Int): Int =
        if (codePoint in 0x30A1..0x30F6) codePoint - 0x60 else codePoint

    internal fun isKana(codePoint: Int): Boolean {
        val folded = foldKana(codePoint)
        return folded in 0x3041..0x3096 || codePoint == 0x30FC
    }

    private fun String.toCodePointArray(): IntArray {
        val count = codePointCount(0, length)
        val out = IntArray(count)
        var offset = 0
        var index = 0
        while (offset < length) {
            val cp = codePointAt(offset)
            out[index++] = cp
            offset += Character.charCount(cp)
        }
        return out
    }
}
