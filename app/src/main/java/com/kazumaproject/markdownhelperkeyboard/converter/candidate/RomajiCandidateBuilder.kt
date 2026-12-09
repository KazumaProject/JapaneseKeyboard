package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.core.domain.extensions.toHankakuAlphabet
import com.kazumaproject.core.domain.extensions.toZenkakuAlphabet

internal fun buildRomajiCandidates(
    readingLength: Int,
    romaji: String
): List<Candidate> {
    val halfWidth = romaji.toHankakuAlphabet()
    val fullWidth = halfWidth.toZenkakuAlphabet()
    val halfWidthCapitalized = halfWidth.replaceFirstChar { it.uppercaseChar() }
    val fullWidthCapitalized = halfWidthCapitalized.toZenkakuAlphabet()
    val halfWidthUppercase = halfWidth.uppercase()
    val fullWidthUppercase = halfWidthUppercase.toZenkakuAlphabet()

    return listOf(
        Candidate(
            string = fullWidth,
            type = 30,
            length = readingLength.toUByte(),
            score = 29000,
            fullLength = readingLength,
        ),
        Candidate(
            string = halfWidth,
            type = 31,
            length = readingLength.toUByte(),
            score = 29001,
            fullLength = readingLength,
        ),
        Candidate(
            string = fullWidthCapitalized,
            type = 30,
            length = readingLength.toUByte(),
            score = 29002,
            fullLength = readingLength,
        ),
        Candidate(
            string = halfWidthCapitalized,
            type = 31,
            length = readingLength.toUByte(),
            score = 29003,
            fullLength = readingLength,
        ),
        Candidate(
            string = fullWidthUppercase,
            type = 30,
            length = readingLength.toUByte(),
            score = 29004,
            fullLength = readingLength,
        ),
        Candidate(
            string = halfWidthUppercase,
            type = 31,
            length = readingLength.toUByte(),
            score = 29005,
            fullLength = readingLength,
        )
    )
}
