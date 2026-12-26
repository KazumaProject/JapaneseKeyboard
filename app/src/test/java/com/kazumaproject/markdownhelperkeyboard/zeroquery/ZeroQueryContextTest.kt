package com.kazumaproject.markdownhelperkeyboard.zeroquery

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateFormat
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZeroQueryContextTest {
    @Test
    fun separateCommitAndChainedTapRequireActualAdjacency() {
        val noun = ZeroQueryContext("電車")
        val particle = ZeroQueryContext("に")
        val joined = ZeroQueryContext("に", previous = "電車")
        assertEquals(joined, particle.withAdjacentNoun("電車に", null, false))
        assertEquals(joined, particle.withAdjacentNoun("電車に", noun, true))
        assertEquals(joined, particle.withAdjacentNoun(null, noun, true))
        assertNull(particle.withAdjacentNoun(null, noun, false))
        for (text in listOf("電車", "電車。に", "電車 に", "電車\nに", "電車」に", "に")) {
            assertNull(text, particle.withAdjacentNoun(text, noun, true))
        }
        val clipped = "あ".repeat(ZeroQueryContext.LEFT_WINDOW - 2) + "電車に"
        assertNull(particle.withAdjacentNoun(clipped, null, false))
        assertEquals(joined, particle.withAdjacentNoun(clipped, noun, false))
    }

    @Test
    fun metadataBelongsOnlyToTheVerifiedNoun() {
        val noun = ZeroQueryContext("渋谷", categoryHint = 201, rightId = 1924)
        val particle = ZeroQueryContext("には")
        assertEquals(
            ZeroQueryContext("には", previous = "渋谷", categoryHint = 201, rightId = 1924),
            particle.withAdjacentNoun("渋谷には", noun, false),
        )
        assertEquals(
            ZeroQueryContext("には", previous = "病院"),
            particle.withAdjacentNoun("病院には", noun, true),
        )
        val next = ZeroQueryContext("行く")
        assertEquals(next, next.withAdjacentNoun("渋谷に行く", noun, true))
    }

    @Test
    fun hintsRequireTheSelectedReadingSurfaceAndVerifiedPath() {
        val category = DictionaryCategory.CLASSIFIED_PLACE
        val candidate = Candidate(
            "渋谷", CANDIDATE_TYPE_CONVERSION, 3u, 0, yomi = "しぶや", rightId = 1924,
            dictionaryCategories = setOf(category),
        )
        val path = listOf(CandidateConversionSegment(0, 3, "渋谷"))
        fun resolve(
            text: String = "渋谷",
            reading: String = "しぶや",
            segments: List<CandidateConversionSegment> = path,
            verified: DictionaryCategory? = category,
            standardIds: Boolean = true,
        ) = ZeroQueryContext.fromCandidate(text, reading, candidate, segments, verified, standardIds)
        assertEquals(ZeroQueryContext("渋谷", categoryHint = 201, rightId = 1924), resolve())
        assertEquals(ZeroQueryContext("渋谷", rightId = 1924), resolve(verified = null))
        assertEquals(ZeroQueryContext("渋谷", categoryHint = 201), resolve(standardIds = false))
        assertEquals(ZeroQueryContext("渋谷"), resolve(segments = emptyList()))
        assertEquals(ZeroQueryContext("渋谷"), resolve(reading = "しぶたに"))
        assertEquals(ZeroQueryContext("渋谷駅"), resolve(text = "渋谷駅"))
        assertEquals(ZeroQueryContext("渋谷"), resolve(segments = listOf(path.single().copy(output = "渋谷駅"))))
    }

    @Test
    fun multiNodeOutputDropsPathLabelsAndKeepsTheFinalNounAndParticle() {
        val candidate = Candidate(
            "今日は電車に", CANDIDATE_TYPE_CONVERSION, 9u, 0, yomi = "きょうはでんしゃに", rightId = 372,
        )
        val path = listOf(
            CandidateConversionSegment(0, 3, "今日"),
            CandidateConversionSegment(3, 4, "は"),
            CandidateConversionSegment(4, 8, "電車"),
            CandidateConversionSegment(8, 9, "に"),
        )
        assertEquals(
            ZeroQueryContext("電車に"),
            ZeroQueryContext.fromCandidate(
                candidate.string, "きょうはでんしゃに", candidate, path, DictionaryCategory.CLASSIFIED_PLACE, true,
            ),
        )
        val topic = Candidate(
            "今日は電車には", CANDIDATE_TYPE_CONVERSION, 10u, 0, yomi = "きょうはでんしゃには",
        )
        assertEquals(
            ZeroQueryContext("電車には"),
            ZeroQueryContext.fromCandidate(
                topic.string, "きょうはでんしゃには", topic,
                path + CandidateConversionSegment(9, 10, "は"), null, true,
            ),
        )
        val date = Candidate("月曜日", 14, 3u, 0, dateFormat = DateCandidateFormat.WEEKDAY_LONG)
        assertEquals(
            ZeroQueryContext("月曜日", categoryHint = 701),
            ZeroQueryContext.fromCandidate("月曜日", "きょう", date, emptyList(), null, false),
        )
    }
}
