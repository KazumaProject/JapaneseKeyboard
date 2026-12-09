package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import org.junit.Assert.assertEquals
import org.junit.Test

class BigramContextRerankerTest {

    @Test
    fun rerankSwitchesHomophoneOrderByLeftContextWithoutMovingNonHomophones() {
        val candidates = listOf(
            Candidate("意外", CANDIDATE_TYPE_CONVERSION, 3u, score = 3000, yomi = "いがい"),
            Candidate("以外", CANDIDATE_TYPE_CONVERSION, 3u, score = 3300, yomi = "いがい"),
            Candidate("意外と", CANDIDATE_TYPE_LEARNED_DICTIONARY, 4u, score = 2000, yomi = "いがいと"),
            Candidate("胃がい", CANDIDATE_TYPE_CONVERSION, 3u, score = 4000, yomi = "いがい"),
        )

        val afterSore = BigramContextReranker.rerank(
            input = "いがい",
            candidates = candidates,
            contextBonuses = mapOf("以外" to 600),
        )
        assertEquals(
            listOf("以外", "意外", "意外と", "胃がい"),
            afterSore.map { it.string },
        )

        val afterTotemo = BigramContextReranker.rerank(
            input = "いがい",
            candidates = candidates,
            contextBonuses = mapOf("意外" to 600),
        )
        assertEquals(
            listOf("意外", "以外", "意外と", "胃がい"),
            afterTotemo.map { it.string },
        )
    }

    @Test
    fun rerankNeverReordersTextMacrosOrTemplates() {
        val candidates = listOf(
            Candidate("定型", CANDIDATE_TYPE_USER_TEMPLATE, 3u, score = 5000, yomi = "いがい"),
            Candidate("意外", CANDIDATE_TYPE_CONVERSION, 3u, score = 3000, yomi = "いがい"),
            Candidate("以外", CANDIDATE_TYPE_CONVERSION, 3u, score = 3200, yomi = "いがい"),
        )

        val reranked = BigramContextReranker.rerank(
            input = "いがい",
            candidates = candidates,
            contextBonuses = mapOf("以外" to 700),
        )
        assertEquals(listOf("定型", "以外", "意外"), reranked.map { it.string })
    }

    @Test
    fun preserveBoostedOrderAfterRerankRestoresBigramWinnerWithoutUndoingUnboostedRerankOrder() {
        // Suppose Nazuna reranked unboosted candidates into [肺, はい, ハイ, 這い].
        val postNazuna = listOf(
            Candidate("肺", CANDIDATE_TYPE_CONVERSION, 2u, score = 6142, yomi = "はい"),
            Candidate("はい", CANDIDATE_TYPE_KANA_LITERAL, 2u, score = 5281, yomi = "はい"),
            Candidate("ハイ", CANDIDATE_TYPE_KATAKANA, 2u, score = 5511, yomi = "はい"),
            Candidate("這い", CANDIDATE_TYPE_CONVERSION, 2u, score = 7500, yomi = "はい"),
        )

        // With a strong bigram bonus (5000 -> effective 2500), "這い" returns to #1 while the
        // unboosted candidates retain Nazuna's [肺, はい, ハイ] order.
        val preserved = BigramContextReranker.preserveBoostedOrderAfterRerank(
            input = "はい",
            candidates = postNazuna,
            contextBonuses = mapOf("這い" to 5000),
        )
        assertEquals(listOf("這い", "肺", "はい", "ハイ"), preserved.map { it.string })

        // A small bonus that does not beat the unboosted scores must not promote "這い".
        val weakBonus = BigramContextReranker.preserveBoostedOrderAfterRerank(
            input = "はい",
            candidates = postNazuna,
            contextBonuses = mapOf("這い" to 100),
        )
        assertEquals(listOf("肺", "はい", "ハイ", "這い"), weakBonus.map { it.string })
    }
}
