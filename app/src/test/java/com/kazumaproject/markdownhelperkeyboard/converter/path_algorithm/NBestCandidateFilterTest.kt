package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenterData
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NBestCandidateFilter.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NBestCandidateFilterTest {

    // Synthetic POS IDs
    private val ID_BOS = 0
    private val ID_NOUN = 1
    private val ID_PARTICLE = 2
    private val ID_CASE_PARTICLE = 3
    private val ID_TE_PARTICLE = 4
    private val ID_COPULA = 5
    private val ID_VERB_RENYO = 6
    private val ID_VERB_TA_CONN = 7
    private val ID_VERB_SUFFIX = 8
    private val ID_TA_AUX = 9
    private val ID_NOUN_SUFFIX_GEN = 10
    private val ID_PERSON = 11
    private val ID_ADJ_BASE = 12
    private val ID_ADJ_RENYO_TE = 13
    private val ID_ARABIC_NUM = 14
    private val ID_COUNTER = 15
    private val ID_FILLER = 16
    private val ID_SYMBOL = 17
    private val ID_ALIEN_FUNC = 18
    private val ID_HIGH_BASE_VERB = 19
    private val ID_ICHIDAN_RENYO = 20
    private val ID_SUFFIX_RERU = 21
    private val ID_CONJ = 22
    private val ID_NOUN_PREFIX = 23
    private val ID_KAGYO_TA = 24
    private val ID_WAGYO_RENYO = 25
    private val ID_TE_SUFFIX = 26
    private val ID_U_CONN = 27
    private val ID_AUX = 28
    private val ID_IMPERATIVE = 29
    private val ID_REGION_SUFFIX = 30
    private val ID_PERSON_SUFFIX = 31
    private val ID_MATRIX_SIZE = 32

    private fun buildTable(): PosClassTable {
        val flags = LongArray(ID_MATRIX_SIZE)
        val base = ShortArray(ID_MATRIX_SIZE) { 500 }

        flags[ID_NOUN] = PosClassFlags.CONTENT_NOUN
        flags[ID_PARTICLE] = PosClassFlags.PARTICLE or PosClassFlags.FUNC
        flags[ID_CASE_PARTICLE] = PosClassFlags.PARTICLE or PosClassFlags.CASE_PARTICLE or PosClassFlags.FUNC
        flags[ID_TE_PARTICLE] = PosClassFlags.PARTICLE or PosClassFlags.TE_PARTICLE or PosClassFlags.FUNC
        flags[ID_COPULA] = PosClassFlags.COPULA_DESU_DA or PosClassFlags.FUNC or PosClassFlags.TA_TE_FOLLOWABLE
        flags[ID_VERB_RENYO] = PosClassFlags.VERB or PosClassFlags.VERB_INDEPENDENT or PosClassFlags.CONJ_RENYO
        flags[ID_VERB_TA_CONN] = PosClassFlags.VERB or PosClassFlags.VERB_INDEPENDENT or PosClassFlags.CONJ_TA_CONN
        flags[ID_VERB_SUFFIX] = PosClassFlags.VERB or PosClassFlags.VERB_SUFFIX
        flags[ID_TA_AUX] = PosClassFlags.TA_AUX or PosClassFlags.AUXILIARY_VERB or PosClassFlags.TA_TE_FOLLOWABLE or PosClassFlags.FUNC
        flags[ID_NOUN_SUFFIX_GEN] = PosClassFlags.NOUN_SUFFIX or PosClassFlags.NOUN_SUFFIX_GENERAL
        flags[ID_PERSON] = PosClassFlags.PROPER_NOUN_PERSON
        flags[ID_ADJ_BASE] = PosClassFlags.ADJECTIVE or PosClassFlags.CONJ_BASE
        flags[ID_ADJ_RENYO_TE] = PosClassFlags.ADJECTIVE or PosClassFlags.CONJ_RENYO_TE
        flags[ID_ARABIC_NUM] = PosClassFlags.NUMBER or PosClassFlags.NUMBER_ARABIC
        flags[ID_COUNTER] = PosClassFlags.COUNTER_SUFFIX or PosClassFlags.NOUN_SUFFIX
        flags[ID_REGION_SUFFIX] = PosClassFlags.REGION_SUFFIX or PosClassFlags.NOUN_SUFFIX
        flags[ID_PERSON_SUFFIX] = PosClassFlags.PERSON_SUFFIX or PosClassFlags.NOUN_SUFFIX
        flags[ID_FILLER] = PosClassFlags.FILLER
        flags[ID_SYMBOL] = PosClassFlags.SYMBOL_GENERAL_OR_PUNCT
        flags[ID_ALIEN_FUNC] = PosClassFlags.ALIEN_FUNC
        flags[ID_HIGH_BASE_VERB] = PosClassFlags.VERB or PosClassFlags.VERB_INDEPENDENT
        base[ID_HIGH_BASE_VERB] = 3500 // simulates IPADIC shifted baseline like 着る/筈/訳
        flags[ID_ICHIDAN_RENYO] = PosClassFlags.VERB or PosClassFlags.ICHIDAN_RENYO or PosClassFlags.CONJ_RENYO
        flags[ID_SUFFIX_RERU] = PosClassFlags.VERB or PosClassFlags.VERB_SUFFIX or PosClassFlags.SUFFIX_RERU
        base[ID_SUFFIX_RERU] = 1700 // ec=4800 -> excess=3100 >= 3000 triggers 1B unless ra-nuki bypass fires
        flags[ID_CONJ] = PosClassFlags.CONJUNCTION
        flags[ID_NOUN_PREFIX] = PosClassFlags.PREFIX or PosClassFlags.NOUN_PREFIX
        flags[ID_KAGYO_TA] = PosClassFlags.VERB or PosClassFlags.KAGYO_TA_VERB
        flags[ID_WAGYO_RENYO] = PosClassFlags.VERB or PosClassFlags.WAGYO_RENYO_VERB
        flags[ID_TE_SUFFIX] = PosClassFlags.VERB_SUFFIX or PosClassFlags.TE_SUFFIX
        flags[ID_U_CONN] = PosClassFlags.VERB or PosClassFlags.CONJ_U_CONN
        flags[ID_AUX] = PosClassFlags.AUXILIARY_VERB or PosClassFlags.FUNC
        flags[ID_IMPERATIVE] = PosClassFlags.VERB or PosClassFlags.CONJ_IMPERATIVE
        return PosClassTable(flags, base)
    }

    private fun buildConn(overrides: Map<Pair<Int, Int>, Int> = emptyMap()): ConnectionMatrix.CostTable {
        val arr = ShortArray(ID_MATRIX_SIZE * ID_MATRIX_SIZE) { 500 }
        for ((k, v) in overrides) {
            arr[k.first * ID_MATRIX_SIZE + k.second] = v.toShort()
        }
        return ConnectionMatrix.fromShortArray(arr, ID_MATRIX_SIZE)
    }

    private fun node(
        tango: String,
        sPos: Int,
        len: Int,
        l: Int,
        r: Int = l,
        score: Int = 1000,
        source: CandidateSource = CandidateSource.SYSTEM,
        corrMask: Int = 0,
    ) = Node(
        l = l.toShort(),
        r = r.toShort(),
        score = score,
        f = 0,
        tango = tango,
        len = len.toShort(),
        yomiUsed = tango,
        sPos = sPos,
        candidateSource = source,
        correctionMask = corrMask,
    )

    private fun stateWithTop1(
        nodes: List<Node>,
        cost: Int,
        input: String,
        conn: ConnectionMatrix.CostTable,
        table: PosClassTable?,
        nRequested: Int = 20,
    ): NBestCandidateFilter.FilterState = NBestCandidateFilter.FilterState().also { st ->
        st.begin(nRequested = nRequested, originalInput = input)
        NBestCandidateFilter.recordTop1(st, nodes, cost, conn, mozcSegmenter = null, posClassTable = table)
    }

    @Test
    fun initialParticleSharesOnlyExcessConnectionCostWithAnExactIndependentPredicate() {
        val table = buildTable()
        fun matrix(direct: Int) = buildConn(mapOf(
            (ID_BOS to ID_ADJ_BASE) to direct,
            (ID_BOS to ID_NOUN) to direct,
            (ID_BOS to ID_ADJ_RENYO_TE) to direct,
            (ID_BOS to ID_PARTICLE) to 800,
            (ID_BOS to ID_CASE_PARTICLE) to 800,
            (ID_CASE_PARTICLE to ID_ADJ_BASE) to 1000,
            (ID_CASE_PARTICLE to ID_NOUN) to 1000,
            (ID_CASE_PARTICLE to ID_ADJ_RENYO_TE) to 1000,
            (ID_PARTICLE to ID_ADJ_BASE) to 1000,
        ))
        val particle = node("が", 0, 1, ID_CASE_PARTICLE)
        val predicate = node("痛い", 1, 3, ID_ADJ_BASE)
        // A direct start no costlier than the particle edge provides no boundary evidence.
        for (direct in listOf(500, 1000)) {
            assertEquals(1000, matrix(direct).pathEdgeCost(particle, predicate) { table })
        }
        val conn = matrix(1001)
        // Each baseline is 500. The smaller excess (300) is shared by the two edges.
        assertEquals(700, conn.pathEdgeCost(particle, predicate) { table })
        assertEquals(1000, conn.pathEdgeCost(particle, predicate) { null })
        assertEquals(1000, conn.pathEdgeCost(node("は", 0, 1, ID_PARTICLE), predicate) { table })
        assertEquals(1000, conn.pathEdgeCost(particle, predicate.copy(tango = "いたい")) { table })
        assertEquals(1000, conn.pathEdgeCost(particle.copy(sPos = 1), predicate.copy(sPos = 2)) { table })
        assertEquals(1000, conn.pathEdgeCost(particle, node("遺体", 1, 3, ID_NOUN)) { table })
        assertEquals(1000, conn.pathEdgeCost(particle, node("痛く", 1, 3, ID_ADJ_RENYO_TE)) { table })
        for (source in CandidateSource.entries.filter { it != CandidateSource.SYSTEM }) {
            assertEquals(1000, conn.pathEdgeCost(particle, predicate.copy(candidateSource = source)) { table })
        }
        for (mask in listOf(ConversionCorrection.OMISSION, ConversionCorrection.TAIL_PREDICTION)) {
            assertEquals(1000, conn.pathEdgeCost(particle, predicate.copy(correctionMask = mask)) { table })
        }
    }

    @Test
    fun hardMorphotactics_blocksInvalidPairsSymbolsFillersSmallKanaAndBareArabic() {
        val table = buildTable()
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("書", 0, 1, ID_VERB_TA_CONN), node("本", 1, 1, ID_NOUN)),
                table, "かくほん", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("行", 0, 1, ID_KAGYO_TA), node("す", 1, 1, ID_VERB_SUFFIX)),
                table, "いくす", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("言", 0, 1, ID_WAGYO_RENYO), node("て", 1, 1, ID_TE_SUFFIX)),
                table, "いって", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("高", 0, 1, ID_ADJ_BASE), node("た", 1, 1, ID_TA_AUX)),
                table, "たかた", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("見", 0, 1, ID_IMPERATIVE), node("る", 1, 1, ID_AUX)),
                table, "みろる", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("食", 0, 1, ID_VERB_RENYO), node("です", 1, 2, ID_COPULA)),
                table, "たべです", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("っ", 0, 1, ID_NOUN), node("た", 1, 1, ID_TA_AUX)),
                table, "つた", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("。", 0, 1, ID_SYMBOL), node("です", 1, 2, ID_COPULA)),
                table, "まるです", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("えー", 0, 2, ID_FILLER), node("です", 2, 2, ID_COPULA)),
                table, "えーです", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("3", 0, 1, ID_ARABIC_NUM), node("本", 1, 1, ID_NOUN)),
                table, "さんほん", inputHasDigit = false,
            )
        )
        // Compound Arabic number + counter suffix MUST pass
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("三日間", 0, 4, ID_ARABIC_NUM, ID_COUNTER), node("休み", 4, 3, ID_NOUN)),
                table, "みっかかんやすみ", inputHasDigit = false,
            )
        )
        // Digit in input disables bare-Arabic block
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("3", 0, 1, ID_ARABIC_NUM), node("本", 1, 1, ID_NOUN)),
                table, "3ほん", inputHasDigit = true,
            )
        )
    }

    @Test
    fun ruleP0_andBosGeneralSuffixRule_respectValidParticleFollowers() {
        val table = buildTable()
        val conn = buildConn()
        val top1 = listOf(node("花", 0, 2, ID_NOUN), node("が", 2, 1, ID_PARTICLE), node("咲く", 3, 2, ID_VERB_RENYO))
        val st = stateWithTop1(top1, 2000, "はながさく", conn, table)

        // Rule P0: starts with PARTICLE when Top-1 doesn't
        val badP0 = listOf(node("は", 0, 1, ID_PARTICLE), node("永作", 1, 4, ID_NOUN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(st, badP0, 2500, conn, null, table, "はながさく", false),
        )

        // BOS NOUN_SUFFIX_GENERAL followed by CONTENT_NOUN (e.g. 料域) -> blocked
        val badGenSuffix = listOf(node("料", 0, 2, ID_NOUN_SUFFIX_GEN), node("域", 2, 2, ID_NOUN), node("です", 4, 2, ID_COPULA))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(st, badGenSuffix, 2500, conn, null, table, "りょういきです", false),
        )

        // BOS NOUN_SUFFIX_GENERAL followed by PARTICLE (e.g. 期になります) -> allowed
        val validGenSuffix = listOf(node("期", 0, 1, ID_NOUN_SUFFIX_GEN), node("に", 1, 1, ID_PARTICLE), node("なる", 2, 3, ID_VERB_RENYO))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(st, validGenSuffix, 2500, conn, null, table, "きになります", false),
        )
    }

    @Test
    fun ruleK_andRuleF4_dropKatakanaAndHighCostKanjiFuncHijacks() {
        val table = buildTable()
        val conn = buildConn()
        val top1 = listOf(node("予定", 0, 3, ID_NOUN), node("です", 3, 2, ID_COPULA, score = 50))
        val st = stateWithTop1(top1, 2000, "よていです", conn, table)

        // Rule K: pure katakana noun hijacking low-cost pure-hira FUNC span
        val badKata = listOf(node("予定", 0, 3, ID_NOUN), node("デス", 3, 2, ID_NOUN, score = 2000))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(st, badKata, 3400, conn, null, table, "よていです", false),
        )

        // Rule F4: high-cost kanji content noun replacing low-cost pure-hira FUNC span
        val badKanji = listOf(node("予定", 0, 3, ID_NOUN), node("出素", 3, 2, ID_NOUN, score = 3000))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(st, badKanji, 4000, conn, null, table, "よていです", false),
        )

        // Valid functional replacement (ない -> 無い) MUST pass
        val top1Nai = listOf(node("行か", 0, 2, ID_VERB_RENYO), node("ない", 2, 2, ID_AUX, score = 50))
        val stNai = stateWithTop1(top1Nai, 2000, "いかない", conn, table)
        val okKanjiNai = listOf(node("行か", 0, 2, ID_VERB_RENYO), node("無い", 2, 2, ID_NOUN, score = 2000))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stNai, okKanjiNai, 3200, conn, null, table, "いかない", false),
        )
    }

    @Test
    fun ruleF1_F2_F3_andEosDangling_blockBrokenStructures() {
        val table = buildTable()
        val conn = buildConn()

        // Rule F1: case particle + 1-char content noun replacing FUNC tail
        val topF1 = listOf(node("領域", 0, 4, ID_NOUN), node("です", 4, 2, ID_COPULA))
        val stF1 = stateWithTop1(topF1, 2000, "りょういきです", conn, table)
        val badF1 = listOf(node("領域", 0, 4, ID_NOUN), node("で", 4, 1, ID_CASE_PARTICLE), node("巣", 5, 1, ID_NOUN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stF1, badF1, 2500, conn, null, table, "りょういきです", false),
        )

        // EOS dangling te + bare content noun
        val topTe = listOf(node("置い", 0, 2, ID_VERB_RENYO), node("て", 2, 1, ID_TE_PARTICLE), node("おく", 3, 2, ID_AUX))
        val stTe = stateWithTop1(topTe, 2000, "おいておく", conn, table)
        val badTe = listOf(node("置い", 0, 2, ID_VERB_RENYO), node("て", 2, 1, ID_TE_PARTICLE), node("奥", 3, 2, ID_NOUN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stTe, badTe, 4000, conn, null, table, "おいておく", false),
        )

        // Rule F2: shattering non-person noun into X + NOUN_SUFFIX_GENERAL
        val connF2 = buildConn(mapOf((ID_NOUN to ID_NOUN_SUFFIX_GEN) to 1800))
        val topF2 = listOf(node("領域", 0, 4, ID_NOUN), node("です", 4, 2, ID_COPULA))
        val stF2 = stateWithTop1(topF2, 2000, "りょういきです", connF2, table)
        val badF2 = listOf(node("領", 0, 2, ID_NOUN), node("域", 2, 2, ID_NOUN_SUFFIX_GEN), node("です", 4, 2, ID_COPULA))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stF2, badF2, 5200, connF2, null, table, "りょういきです", false),
        )

        // Rule F3: missing FUNC + new suffix/conjunction
        val badF3 = listOf(node("領", 0, 2, ID_NOUN), node("生き", 2, 2, ID_VERB_RENYO), node("で", 4, 1, ID_CONJ), node("す", 5, 1, ID_VERB_SUFFIX))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stF1, badF3, 4300, conn, null, table, "りょういきです", false),
        )
    }

    @Test
    fun aNounCompoundStillNeedsACompleteStemAndACompetitiveSingleWordCost() {
        val table = buildTable()
        val conn = buildConn(mapOf((ID_NOUN to ID_NOUN_SUFFIX_GEN) to 1800))
        fun verdict(kana: String, stem: String, suffix: String, tailLength: Int, cost: Int): Verdict {
            val input = kana.map { it - 0x60 }.joinToString("")
            val top = listOf(node(kana, 0, input.length, ID_NOUN))
            val state = stateWithTop1(top, 2000, input, conn, table)
            val cut = input.length - tailLength
            val parts = listOf(
                node(stem, 0, cut, ID_NOUN),
                node(suffix, cut, tailLength, ID_NOUN_SUFFIX_GEN),
            )
            return NBestCandidateFilter.evaluateCandidate(state, parts, cost, conn, null, table, input, false)
        }

        assertEquals(Verdict.GOOD, verdict("カンコウセン", "観光", "船", 2, 5200))
        assertEquals(Verdict.BAD_CANDIDATE, verdict("カンコウセン", "観光", "船", 2, 6000))
        assertEquals(Verdict.BAD_CANDIDATE, verdict("カンコウセン", "カンコウ", "船", 2, 5200))
        assertEquals(Verdict.BAD_CANDIDATE, verdict("カンコウセン", "観光", "セン", 2, 5200))
        assertEquals(Verdict.BAD_CANDIDATE, verdict("カンセン", "艦", "船", 2, 5200))
        assertEquals(Verdict.BAD_CANDIDATE, verdict("カンコウヒ", "観光", "費", 1, 5200))
    }

    @Test
    fun normalizedEdgeSpike_allowsHighBaselinePosAndDropsTrueSpike() {
        val table = buildTable()
        val conn = buildConn(
            mapOf(
                (ID_CASE_PARTICLE to ID_HIGH_BASE_VERB) to 4600, // excess = 4600 - 3500 = 1100 < 3000 -> OK
                (ID_CASE_PARTICLE to ID_NOUN) to 4600,           // excess = 4600 - 500 = 4100 >= 3000 -> DROP
            )
        )
        val top1 = listOf(node("髪", 0, 2, ID_NOUN), node("を", 2, 1, ID_CASE_PARTICLE), node("切る", 3, 2, ID_VERB_RENYO))
        val st = stateWithTop1(top1, 2000, "かみをきる", conn, table)

        val validHighBase = listOf(node("髪", 0, 2, ID_NOUN), node("を", 2, 1, ID_CASE_PARTICLE), node("着る", 3, 2, ID_HIGH_BASE_VERB))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(st, validHighBase, 3200, conn, null, table, "かみをきる", false),
        )

        val badSpike = listOf(node("髪", 0, 2, ID_NOUN), node("を", 2, 1, ID_CASE_PARTICLE), node("霧", 3, 2, ID_NOUN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(st, badSpike, 3200, conn, null, table, "かみをきる", false),
        )
    }

    @Test
    fun protections_userLearnedStandalonePersonNameAndRanukiArePreserved() {
        val table = buildTable()
        val conn = buildConn(mapOf((ID_ICHIDAN_RENYO to ID_SUFFIX_RERU) to 4800))
        val top1 = listOf(node("領域", 0, 4, ID_NOUN), node("です", 4, 2, ID_COPULA))
        val st = stateWithTop1(top1, 2000, "りょういきです", conn, table)

        // All USER/LEARNED bypasses hard stop & rules completely
        val userPath = listOf(node("りょー", 0, 4, ID_FILLER, source = CandidateSource.USER_DICTIONARY))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(st, userPath, 15000, conn, null, table, "りょういきです", false),
        )

        // Standalone unigram bypasses completely
        val standalone = listOf(node("りょういきです", 0, 6, ID_ALIEN_FUNC))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(st, standalone, 15000, conn, null, table, "りょういきです", isStandaloneUnigram = true),
        )

        // Person name gets +1000 same-structure bonus (3800 + 1000 = 4800 cap)
        val topPerson = listOf(node("山田", 0, 3, ID_PERSON), node("さん", 3, 2, ID_COUNTER))
        val stPerson = stateWithTop1(topPerson, 2000, "やまださん", conn, table)
        val altPerson = listOf(node("山だ", 0, 3, ID_PERSON), node("さん", 3, 2, ID_COUNTER))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stPerson, altPerson, 6500, conn, null, table, "やまださん", false),
        )

        // Ra-nuki verb (`ICHIDAN_RENYO + SUFFIX_RERU`) bypasses edge spike
        val topRanuki = listOf(node("食べ", 0, 2, ID_ICHIDAN_RENYO), node("てる", 2, 2, ID_AUX))
        val stRanuki = stateWithTop1(topRanuki, 2000, "たべれる", conn, table)
        val ranuki = listOf(node("食べ", 0, 2, ID_ICHIDAN_RENYO), node("れる", 2, 2, ID_SUFFIX_RERU))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stRanuki, ranuki, 3300, conn, null, table, "たべれる", false),
        )

        // Single-node whole-input word (m == 1) bypasses multi-node 2D envelope and hard-stop
        val topKata = listOf(node("サーバー", 0, 4, ID_NOUN))
        val stKata = stateWithTop1(topKata, 1000, "さーばー", conn, table)
        val altKata = listOf(node("サーヴァー", 0, 4, ID_NOUN))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stKata, altKata, 1000 + 7000, conn, null, table, "さーばー", false),
        )

        // Exact-reading pure-katakana orthographic split of single-node pure-katakana Top-1
        // (e.g. サーバー -> サーヴァ + ー where ー has SYMBOL_GENERAL_OR_PUNCT POS 2653) is allowed.
        val altKataSplit = listOf(node("サーヴァ", 0, 3, ID_NOUN), node("ー", 3, 1, ID_SYMBOL))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stKata, altKataSplit, 1000 + 8831, conn, null, table, "さーばー", false),
        )
        // Same split with noisy flick/omission edit must still be rejected.
        val altKataSplitNoisy = listOf(
            node("サーヴァ", 0, 3, ID_NOUN, corrMask = ConversionCorrection.JAPANESE_FLICK),
            node("ー", 3, 1, ID_SYMBOL),
        )
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stKata, altKataSplitNoisy, 1000 + 8831, conn, null, table, "さーばー", false),
        )
        // Non-katakana split of a single-node pure-katakana Top-1 still hits the 2D envelope.
        val altNonKataSplit = listOf(node("さあ", 0, 2, ID_NOUN), node("場ー", 2, 2, ID_NOUN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stKata, altNonKataSplit, 1000 + 8831, conn, null, table, "さーばー", false),
        )
        // Pure-hiragana span (`まる`) converted to punctuation (`。`) is still rejected by Rule S.
        val topMaru = listOf(node("丸", 0, 2, ID_NOUN))
        val stMaru = stateWithTop1(topMaru, 1000, "まる", conn, table)
        val punctFromHira = listOf(node("。", 0, 1, ID_SYMBOL), node("る", 1, 1, ID_NOUN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stMaru, punctFromHira, 2000, conn, null, table, "まる", false),
        )

        // Tail-prediction Top-1 must not reject exact-length non-prediction candidates
        val topTail = listOf(node("学校に行きます", 0, 5, ID_NOUN, corrMask = ConversionCorrection.TAIL_PREDICTION))
        val stTail = stateWithTop1(topTail, 1000, "がっこうに", conn, table)
        val exactNonPred = listOf(node("学校", 0, 4, ID_NOUN), node("に", 4, 1, ID_PARTICLE))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stTail, exactNonPred, 1000 + 8000, conn, null, table, "がっこうに", false),
        )
    }

    @Test
    fun stopEnumeration_trialCap_nullPosTable_andShrinkIfOversized() {
        val table = buildTable()
        val conn = buildConn()
        val top1 = listOf(node("今日", 0, 2, ID_NOUN), node("です", 2, 2, ID_COPULA))
        val st = stateWithTop1(top1, 1000, "きょうです", conn, table, nRequested = 10)
        assertEquals(64, st.maxFilterTrials)

        // Exceed hard stop -> STOP_ENUMERATION
        val far = listOf(node("強", 0, 2, ID_NOUN), node("です", 2, 2, ID_COPULA))
        assertEquals(
            Verdict.STOP_ENUMERATION,
            NBestCandidateFilter.evaluateCandidate(st, far, 1000 + 6000, conn, null, table, "きょうです", false),
        )

        // Trial cap exhaustion -> STOP_ENUMERATION when allowed, BAD_CANDIDATE when disabled
        val stTrials = stateWithTop1(top1, 1000, "きょうです", conn, table, nRequested = 10)
        repeat(64) {
            assertEquals(
                Verdict.GOOD,
                NBestCandidateFilter.evaluateCandidate(stTrials, far, 1100, conn, null, table, "きょうです", false),
            )
        }
        assertEquals(
            Verdict.STOP_ENUMERATION,
            NBestCandidateFilter.evaluateCandidate(stTrials, far, 1100, conn, null, table, "きょうです", false),
        )
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(
                stTrials, far, 1100, conn, null, table, "きょうです", false,
                countTrialAndAllowStop = true, allowStopEnumeration = false,
            ),
        )

        // Null PosClassTable gracefully degrades (still enforces unknown/small-kana/hard-stop)
        val stNull = stateWithTop1(top1, 1000, "きょうです", conn, null)
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stNull, far, 1200, conn, null, null, "きょうです", false),
        )
        val unk = listOf(node("きょう", 0, 2, ID_NOUN, source = CandidateSource.UNKNOWN), node("です", 2, 2, ID_COPULA))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stNull, unk, 1200, conn, null, null, "きょうです", false),
        )

        // Chunk hard validity rejects ALIEN_FUNC & UNKNOWN in multi-node spans
        assertFalse(NBestCandidateFilter.isChunkHardValid(listOf(node("あ", 0, 1, ID_ALIEN_FUNC)), table, "あ"))
        assertFalse(
            NBestCandidateFilter.isChunkHardValid(
                listOf(node("あ", 0, 1, ID_NOUN, source = CandidateSource.UNKNOWN), node("い", 1, 1, ID_NOUN)),
                table, "あい",
            )
        )

        // Clean-incumbent typo/omission guard drops noisy edits that lose FUNC or have high cost
        val badNoisy = listOf(node("橋", 0, 2, ID_NOUN, corrMask = ConversionCorrection.OMISSION), node("です", 2, 2, ID_COPULA))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(st, badNoisy, 4500, conn, null, table, "きょうです", false),
        )

        // Oversized state shrinks back safely
        st.ensureTopCapacity(200)
        assertTrue(st.topSpans.size >= 200)
        st.shrinkIfOversized()
        assertEquals(32, st.topSpans.size)
        assertFalse(st.hasTop1)
    }

    @Test
    fun numeralRegressions_nullPosTableAndCounterTerminatedArabicRuns() {
        val table = buildTable()

        // Bug A: With posClassTable == null, raw connection costs (no baseline subtraction)
        // must not reject 3+時 (bos=2508, ec=2279, dc=1189) against 1-node 惨事 (bos=1066).
        val connSanji = buildConn(
            mapOf(
                (ID_BOS to ID_NOUN) to 1066,
                (ID_NOUN to ID_BOS) to 0,
                (ID_BOS to ID_ARABIC_NUM) to 2508,
                (ID_ARABIC_NUM to ID_COUNTER) to 2279,
                (ID_COUNTER to ID_BOS) to 0,
            )
        )
        val topSanji = listOf(node("惨事", 0, 3, ID_NOUN))
        val stSanjiNull = stateWithTop1(topSanji, 6778, "さんじ", connSanji, table = null)
        val cand3Ji = listOf(node("3", 0, 2, ID_ARABIC_NUM), node("時", 2, 1, ID_COUNTER))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stSanjiNull, cand3Ji, 7967, connSanji, null, null, "さんじ", false),
        )

        // Bug B: With posClassTable != null, counter-terminated multi-Arabic (4時5分) must pass
        // against Kanji Top-1 (四時五分), pure-number (1+2) must pass against 十二, while mixed
        // bare Arabic (領+1+3) must still be rejected.
        val conn = buildConn()
        val top4ji5fun = listOf(
            node("四", 0, 1, ID_NOUN),
            node("時", 1, 1, ID_COUNTER),
            node("五", 2, 1, ID_NOUN),
            node("分", 3, 2, ID_COUNTER),
        )
        val st4ji5fun = stateWithTop1(top4ji5fun, 5000, "よじごふん", conn, table)
        val cand4ji5fun = listOf(
            node("4", 0, 1, ID_ARABIC_NUM),
            node("時", 1, 1, ID_COUNTER),
            node("5", 2, 1, ID_ARABIC_NUM),
            node("分", 3, 2, ID_COUNTER),
        )
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(st4ji5fun, cand4ji5fun, 6200, conn, null, table, "よじごふん", false),
        )

        val top12 = listOf(node("十二", 0, 4, ID_NOUN))
        val st12 = stateWithTop1(top12, 3000, "じゅうに", conn, table)
        val cand12 = listOf(node("1", 0, 2, ID_ARABIC_NUM), node("2", 2, 2, ID_ARABIC_NUM))
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(st12, cand12, 3500, conn, null, table, "じゅうに", false),
        )

        val topMixed = listOf(node("領域", 0, 4, ID_NOUN))
        val stMixed = stateWithTop1(topMixed, 3000, "りょういき", conn, table)
        val badMixedBareArabic = listOf(
            node("領", 0, 2, ID_NOUN),
            node("1", 2, 1, ID_ARABIC_NUM),
            node("3", 3, 1, ID_ARABIC_NUM),
        )
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stMixed, badMixedBareArabic, 3500, conn, null, table, "りょういき", false),
        )
    }

    @Test
    fun generalLinguisticRelaxations_suffixChainsPrefixVerbAdjAndTop1Preservation() {
        val table = buildTable()
        val conn = buildConn()

        // 1. NOUN_SUFFIX + NOUN_SUFFIX chains (e.g. 参加者数 = 参加+者+数, 部長賞 = 部+長+賞, 展示会等 = 展示+会+等)
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(
                    node("参加", 0, 3, ID_NOUN),
                    node("者", 3, 3, ID_NOUN_SUFFIX_GEN),
                    node("数", 6, 2, ID_NOUN_SUFFIX_GEN),
                ),
                table, "さんかしゃすう", inputHasDigit = false,
            )
        )
        // 2. NOUN_PREFIX + VERB / ADJECTIVE (e.g. お話し, お忙しい)
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("お", 0, 1, ID_NOUN_PREFIX), node("忙しい", 1, 5, ID_ADJ_BASE)),
                table, "おいそがしい", inputHasDigit = false,
            )
        )
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("お", 0, 1, ID_NOUN_PREFIX), node("話し", 1, 3, ID_VERB_RENYO)),
                table, "おはなし", inputHasDigit = false,
            )
        )
        // 3. Rank #2+ keeping Rank #1's own FILLER node (sameAsTopNode) is accepted,
        //    while introducing a NEW FILLER node is still rejected.
        val topWithFiller = listOf(
            node("えーと", 0, 3, ID_FILLER),
            node("機会", 3, 3, ID_NOUN),
            node("です", 6, 2, ID_COPULA),
        )
        val stFiller = stateWithTop1(topWithFiller, 3000, "えーときかいです", conn, table)
        val altSameFiller = listOf(
            node("えーと", 0, 3, ID_FILLER),
            node("機械", 3, 3, ID_NOUN),
            node("です", 6, 2, ID_COPULA),
        )
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stFiller, altSameFiller, 3500, conn, null, table, "えーときかいです", false),
        )
        val topNoFiller = listOf(node("領域", 0, 4, ID_NOUN), node("です", 4, 2, ID_COPULA))
        val stNoFiller = stateWithTop1(topNoFiller, 3000, "りょういきです", conn, table)
        val altNewFiller = listOf(node("えー", 0, 4, ID_FILLER), node("です", 4, 2, ID_COPULA))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stNoFiller, altNewFiller, 3500, conn, null, table, "りょういきです", false),
        )
        // 4. Rank #2+ preserving an unchanged Top-1 edge (inTopEdges) passes even if 1A would flag it,
        //    while introducing a NEW invalid adjacent edge is still rejected.
        val topWithSpecialEdge = listOf(
            node("書", 0, 1, ID_VERB_TA_CONN),
            node("本", 1, 1, ID_NOUN),
            node("機会", 2, 3, ID_NOUN),
        )
        val stEdge = stateWithTop1(topWithSpecialEdge, 3000, "かくほんきかい", conn, table)
        val altKeepEdge = listOf(
            node("書", 0, 1, ID_VERB_TA_CONN),
            node("本", 1, 1, ID_NOUN),
            node("機械", 2, 3, ID_NOUN),
        )
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stEdge, altKeepEdge, 3400, conn, null, table, "かくほんきかい", false),
        )
        val altNewBadEdge = listOf(
            node("書", 0, 1, ID_VERB_TA_CONN),
            node("本", 1, 1, ID_NOUN),
            node("高", 2, 1, ID_ADJ_BASE),
            node("た", 3, 2, ID_TA_AUX),
        )
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stEdge, altNewBadEdge, 3400, conn, null, table, "かくほんきかい", false),
        )
    }

    @Test
    fun generalizedContextMidTypingPrefixAndArabicSuffixGuards() {
        val table = buildTable()
        val conn = buildConn()
        val boundaryData = IntArray(ID_MATRIX_SIZE * 2)
        boundaryData[2 * ID_PARTICLE] = 3000
        boundaryData[2 * ID_TA_AUX] = 3000
        boundaryData[2 * ID_VERB_TA_CONN + 1] = 7000
        boundaryData[2 * ID_U_CONN + 1] = 7000
        val seg = MozcSegmenter(
            MozcSegmenterData(
                lNumElements = 1,
                rNumElements = 1,
                lTable = IntArray(ID_MATRIX_SIZE),
                rTable = IntArray(ID_MATRIX_SIZE),
                bitArrayData = byteArrayOf(1),
                boundaryData = boundaryData,
            )
        )

        // 0. isMidSentenceLeftContext punctuation boundary detection
        assertFalse(NBestCandidateFilter.isMidSentenceLeftContext(null))
        assertFalse(NBestCandidateFilter.isMidSentenceLeftContext(""))
        assertFalse(NBestCandidateFilter.isMidSentenceLeftContext("   "))
        assertFalse(NBestCandidateFilter.isMidSentenceLeftContext("今日は晴れ。"))
        assertFalse(NBestCandidateFilter.isMidSentenceLeftContext("しかし、"))
        assertFalse(NBestCandidateFilter.isMidSentenceLeftContext("「"))
        assertTrue(NBestCandidateFilter.isMidSentenceLeftContext("映画"))
        assertTrue(NBestCandidateFilter.isMidSentenceLeftContext("し"))
        assertTrue(NBestCandidateFilter.isMidSentenceLeftContext("「ほげ」"))

        // 1. hasLeftContext=true allows BOS particle/auxiliary continuation with prefPen=3000 discount,
        //    while hasLeftContext=false keeps BOS particle blocked.
        val topNoun = listOf(node("多憲法", 0, 4, ID_NOUN), node("改正", 4, 4, ID_NOUN))
        val candAuxCont = listOf(node("た", 0, 1, ID_TA_AUX), node("憲法", 1, 3, ID_NOUN), node("改正", 4, 4, ID_NOUN))
        val stMid = NBestCandidateFilter.FilterState().also {
            it.begin(20, "たけんぽうかいせい", hasLeftContext = true)
            NBestCandidateFilter.recordTop1(it, topNoun, 3000, conn, seg, table)
        }
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stMid, candAuxCont, 6500, conn, seg, table, "たけんぽうかいせい", false),
        )
        val candPartCont = listOf(node("を", 0, 1, ID_PARTICLE), node("見まし", 1, 3, ID_VERB_RENYO), node("た", 4, 1, ID_TA_AUX))
        val topNoPart = listOf(node("お", 0, 1, ID_NOUN), node("見まし", 1, 3, ID_VERB_RENYO), node("た", 4, 1, ID_TA_AUX))
        val stMidPart = NBestCandidateFilter.FilterState().also {
            it.begin(20, "をみました", hasLeftContext = true)
            NBestCandidateFilter.recordTop1(it, topNoPart, 2000, conn, seg, table)
        }
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stMidPart, candPartCont, 5200, conn, seg, table, "をみました", false),
        )
        val stBos = NBestCandidateFilter.FilterState().also {
            it.begin(20, "をみました", hasLeftContext = false)
            NBestCandidateFilter.recordTop1(it, topNoPart, 2000, conn, seg, table)
        }
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stBos, candPartCont, 5200, conn, seg, table, "をみました", false),
        )

        // 2. Mid-typing unfinished predicate stem (`len>=2`, `input>=6`, non-FUNC Top-1, clean intSyn)
        val longInput = "しんしゅつをもくろん"
        val topStem = listOf(node("進出", 0, 5, ID_NOUN), node("を", 5, 1, ID_PARTICLE), node("木論", 6, 4, ID_NOUN))
        val candStem = listOf(node("進出", 0, 5, ID_NOUN), node("を", 5, 1, ID_PARTICLE), node("目論ん", 6, 4, ID_VERB_TA_CONN))
        val stStem = NBestCandidateFilter.FilterState().also {
            it.begin(20, longInput, hasLeftContext = false)
            NBestCandidateFilter.recordTop1(it, topStem, 3000, conn, seg, table)
        }
        // Raw dc = 7400 (includes suffPen=7000); discounted effDc = 400 -> GOOD
        assertEquals(
            Verdict.GOOD,
            NBestCandidateFilter.evaluateCandidate(stStem, candStem, 10400, conn, seg, table, longInput, false),
        )
        // Guard A: short input (<6) must NOT receive discount
        val shortSt = NBestCandidateFilter.FilterState().also {
            it.begin(20, "かい", hasLeftContext = false)
            NBestCandidateFilter.recordTop1(it, listOf(node("貝", 0, 2, ID_NOUN)), 1000, conn, seg, table)
        }
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(shortSt, listOf(node("書", 0, 1, ID_NOUN), node("い", 1, 1, ID_VERB_TA_CONN)), 8400, conn, seg, table, "かい", false),
        )
        // Guard B: 1-char stem must NOT receive discount
        val candOneCharStem = listOf(node("進出", 0, 5, ID_NOUN), node("を", 5, 1, ID_PARTICLE), node("目", 6, 3, ID_NOUN), node("論", 9, 1, ID_VERB_TA_CONN))
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stStem, candOneCharStem, 10400, conn, seg, table, longInput, false),
        )
        // Guard C: FUNC-ending Top-1 must NOT receive discount
        val topFuncEnd = listOf(node("領域", 0, 5, ID_NOUN), node("です", 5, 2, ID_COPULA))
        val stFuncEnd = NBestCandidateFilter.FilterState().also {
            it.begin(20, "りょういきです", hasLeftContext = false)
            NBestCandidateFilter.recordTop1(it, topFuncEnd, 3000, conn, seg, table)
        }
        assertEquals(
            Verdict.STOP_ENUMERATION,
            NBestCandidateFilter.evaluateCandidate(
                stFuncEnd,
                listOf(node("領域", 0, 5, ID_NOUN), node("出選", 5, 2, ID_VERB_TA_CONN)),
                10400, conn, seg, table, "りょういきです", false,
            ),
        )
        // Guard D: noisy internal connection (>1200) must NOT receive discount
        val noisyConn = buildConn(mapOf((ID_PARTICLE to ID_VERB_TA_CONN) to 2500))
        val stNoisyStem = NBestCandidateFilter.FilterState().also {
            it.begin(20, longInput, hasLeftContext = false)
            NBestCandidateFilter.recordTop1(it, topStem, 3000, noisyConn, seg, table)
        }
        assertEquals(
            Verdict.BAD_CANDIDATE,
            NBestCandidateFilter.evaluateCandidate(stNoisyStem, candStem, 10400, noisyConn, seg, table, longInput, false),
        )

        // 3. NOUN_PREFIX + punctuation/bracket allowed; FUNC/CONJ/FILLER still rejected
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("新", 0, 2, ID_NOUN_PREFIX), node("・", 2, 1, ID_SYMBOL), node("日本史", 3, 4, ID_NOUN)),
                table, "しん・にほんし", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("お", 0, 1, ID_NOUN_PREFIX), node("です", 1, 2, ID_COPULA)),
                table, "おです", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("新", 0, 2, ID_NOUN_PREFIX), node("は", 2, 1, ID_PARTICLE)),
                table, "しんは", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("非", 0, 1, ID_NOUN_PREFIX), node("しかし", 1, 3, ID_CONJ)),
                table, "ひしかし", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("お", 0, 1, ID_NOUN_PREFIX), node("えー", 1, 2, ID_FILLER)),
                table, "おえー", inputHasDigit = false,
            )
        )

        // 4. NUMBER_ARABIC + NOUN_SUFFIX_GENERAL / REGION_SUFFIX allowed; PERSON_SUFFIX / PARTICLE / NOUN rejected
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("1", 0, 2, ID_ARABIC_NUM), node("駅", 2, 2, ID_REGION_SUFFIX)),
                table, "いちえき", inputHasDigit = false,
            )
        )
        assertTrue(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("3", 0, 2, ID_ARABIC_NUM), node("勝", 2, 3, ID_NOUN_SUFFIX_GEN)),
                table, "さんしょう", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("1", 0, 2, ID_ARABIC_NUM), node("さん", 2, 2, ID_PERSON_SUFFIX)),
                table, "いちさん", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("1", 0, 2, ID_ARABIC_NUM), node("て", 2, 1, ID_PARTICLE)),
                table, "いちて", inputHasDigit = false,
            )
        )
        assertFalse(
            NBestCandidateFilter.passesTop1HardMorphotactics(
                listOf(node("1", 0, 2, ID_ARABIC_NUM), node("猫", 2, 2, ID_NOUN)),
                table, "いちねこ", inputHasDigit = false,
            )
        )
    }

    @Test
    fun benchmarkPureFilterMicroLatencyAndZeroAllocation() {
        val table = buildTable()
        val conn = buildConn()
        val top1 = listOf(node("領域", 0, 5, ID_NOUN), node("です", 5, 2, ID_COPULA))
        val st = stateWithTop1(top1, 5500, "りょういきです", conn, table)
        val candNodes = listOf(
            node("領", 0, 3, ID_NOUN, score = 3200),
            node("域", 3, 2, ID_NOUN, score = 3400),
            node("です", 5, 2, ID_COPULA, score = 1000),
        )
        repeat(5000) {
            NBestCandidateFilter.evaluateCandidate(
                st, candNodes, 8200, conn, null, table, "りょういきです", false,
                countTrialAndAllowStop = false, allowStopEnumeration = false,
            )
        }
        val threadBean = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val iters = 50_000
        val a0 = threadBean?.currentThreadAllocatedBytes ?: -1L
        val t0 = System.nanoTime()
        repeat(iters) {
            NBestCandidateFilter.evaluateCandidate(
                st, candNodes, 8200, conn, null, table, "りょういきです", false,
                countTrialAndAllowStop = false, allowStopEnumeration = false,
            )
        }
        val nsPerCall = (System.nanoTime() - t0).toDouble() / iters
        val allocPerCall = if (a0 >= 0L && threadBean != null) {
            (threadBean.currentThreadAllocatedBytes - a0).toDouble() / iters
        } else -1.0
        println(
            String.format(
                java.util.Locale.US,
                "BENCH_PR2_FILTER_MICRO_JVM iters=%d nsPerCall=%.1f allocBytesPerCall=%.1f",
                iters,
                nsPerCall,
                allocPerCall,
            )
        )
    }
}
