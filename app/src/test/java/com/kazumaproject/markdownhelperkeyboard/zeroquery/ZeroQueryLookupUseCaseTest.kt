package com.kazumaproject.markdownhelperkeyboard.zeroquery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import com.kazumaproject.markdownhelperkeyboard.repository.CustomZeroQueryRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import com.kazumaproject.markdownhelperkeyboard.zeroquery.custom.CustomZeroQueryEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZeroQueryLookupUseCaseTest {

    @Test
    fun ordersCustomThenLearnedBigramThenBundledAndRespectsAllowFlag() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bundledHolder = LazyZeroQueryProvider {
            ZeroQueryProvider(AndroidZeroQueryAssetReader(context.assets))
        }
        val customRepo = mock(CustomZeroQueryRepository::class.java)
        `when`(customRepo.lookup("あけまして")).thenReturn(
            listOf(
                CustomZeroQueryEntry(
                    lookupKey = "あけまして",
                    displayKey = "あけまして",
                    candidate = "カスタム候補",
                    rank = 0,
                    enabled = true,
                    createdAt = 0L,
                    updatedAt = 0L,
                )
            )
        )

        val now = 100L * 86_400_000L
        val bigramRepo = LearnBigramRepository(
            SimpleBigramDao(
                listOf(
                    LearnBigramEntity(
                        id = 1,
                        prevOut = "あけまして",
                        nextInput = "ことしも",
                        nextOut = "今年もよろしく",
                        usageCount = 3,
                        lastUsedAt = now,
                    ),
                    // Duplicate with bundled entry; should be deduplicated cleanly.
                    LearnBigramEntity(
                        id = 2,
                        prevOut = "あけまして",
                        nextInput = "おめでとうございます",
                        nextOut = "おめでとうございます",
                        usageCount = 2,
                        lastUsedAt = now,
                    ),
                )
            )
        )

        val useCase = ZeroQueryLookupUseCase(
            customZeroQueryRepository = customRepo,
            bundledProviderHolder = bundledHolder,
            learnBigramRepository = bigramRepo,
        )

        val enabledResult = useCase.lookup("あけまして", allowLearnedBigram = true, nowMs = now)
        assertEquals(
            listOf("カスタム候補", "今年もよろしく", "おめでとうございます"),
            enabledResult.take(3).map { it.string },
        )
        assertEquals(enabledResult.map { it.string }.distinct(), enabledResult.map { it.string })
        assertTrue(CandidateDictionaryOrigin.LEARNED_DICTIONARY in enabledResult[1].dictionaryOrigins)

        val disabledResult = useCase.lookup("あけまして", allowLearnedBigram = false, nowMs = now)
        assertEquals(
            listOf("カスタム候補", "おめでとうございます"),
            disabledResult.take(2).map { it.string },
        )
        assertFalse(disabledResult.any { it.string == "今年もよろしく" })
    }

    @Test
    fun disablingParticlesAndPunctuationAlsoSuppressesLearnedSingleParticlesAndPunctuation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bundledHolder = LazyZeroQueryProvider {
            ZeroQueryProvider(AndroidZeroQueryAssetReader(context.assets))
        }
        val customRepo = mock(CustomZeroQueryRepository::class.java)
        `when`(customRepo.lookup("ご飯")).thenReturn(emptyList())

        val now = 100L * 86_400_000L
        val bigramRepo = LearnBigramRepository(
            SimpleBigramDao(
                listOf(
                    LearnBigramEntity(id = 1, prevOut = "ご飯", nextInput = "", nextOut = "を", usageCount = 5, lastUsedAt = now),
                    LearnBigramEntity(id = 2, prevOut = "ご飯", nextInput = "", nextOut = "。", usageCount = 5, lastUsedAt = now),
                    LearnBigramEntity(id = 3, prevOut = "ご飯", nextInput = "", nextOut = "から", usageCount = 5, lastUsedAt = now),
                    LearnBigramEntity(id = 4, prevOut = "ご飯", nextInput = "", nextOut = "炊いた", usageCount = 4, lastUsedAt = now),
                )
            )
        )
        val useCase = ZeroQueryLookupUseCase(
            customZeroQueryRepository = customRepo,
            bundledProviderHolder = bundledHolder,
            learnBigramRepository = bigramRepo,
        )

        val whenOff = useCase.lookup(
            key = "ご飯",
            allowLearnedBigram = true,
            includeParticlesAndPunctuation = false,
            nowMs = now,
        ).map { it.string }
        assertTrue(whenOff.contains("炊いた"))
        assertFalse("Learned 1-char particle must not bypass OFF toggle", whenOff.contains("を"))
        assertFalse("Learned 2-char particle must not bypass OFF toggle", whenOff.contains("から"))
        assertFalse("Learned punctuation must not bypass OFF toggle", whenOff.contains("。"))
    }

    private class SimpleBigramDao(
        private val rows: List<LearnBigramEntity>,
    ) : LearnBigramDao {
        override suspend fun insert(entry: LearnBigramEntity) = Unit
        override suspend fun update(entry: LearnBigramEntity) = Unit
        override suspend fun findExact(prevOut: String, nextInput: String, nextOut: String): LearnBigramEntity? = null
        override suspend fun findByPrevOut(prevOut: String, limit: Int): List<LearnBigramEntity> =
            rows.filter { it.prevOut == prevOut }.take(limit)
        override suspend fun findByPrevOutAndNextInput(prevOut: String, nextInput: String, limit: Int): List<LearnBigramEntity> =
            rows.filter { it.prevOut == prevOut && it.nextInput == nextInput }.take(limit)
        override suspend fun countAll(): Int = rows.size
        override suspend fun deleteByPrevAndNextOut(prevOut: String, nextOut: String): Int = 0
        override suspend fun deleteByNextInputAndNextOut(nextInput: String, nextOut: String): Int = 0
        override suspend fun deleteAll() = Unit
        override suspend fun deleteOldestLowUsage(limit: Int): Int = 0
    }
}
