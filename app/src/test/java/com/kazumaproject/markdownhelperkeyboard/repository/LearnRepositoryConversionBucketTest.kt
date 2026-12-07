package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class LearnRepositoryConversionBucketTest {

    @Test
    fun learningUnrelatedFirstCharDoesNotReloadBucketInFlight() {
        runBlocking {
            val backing = CopyOnWriteArrayList<LearnEntity>(
                listOf(LearnEntity(id = 1, input = "かいしゃ", out = "会社"))
            )
            val firstReadStarted = CompletableDeferred<Unit>()
            val allowFirstReadToFinish = CompletableDeferred<Unit>()
            val kaBucketReads = AtomicInteger(0)

            val dao = mock<LearnDao>()
            whenever(dao.findByInputPrefix(any(), any())).doAnswer { invocation ->
                val prefix = invocation.getArgument<String>(0)
                val upper = invocation.getArgument<String>(1)
                val snapshot = backing.filter { it.input >= prefix && it.input < upper }
                if (prefix == "か" && kaBucketReads.incrementAndGet() == 1) {
                    firstReadStarted.complete(Unit)
                    runBlocking { allowFirstReadToFinish.await() }
                }
                snapshot
            }
            whenever(
                dao.predictiveSearchByInputForStrength(any(), any(), any(), any(), any(), any())
            ).doAnswer { invocation ->
                val prefix = invocation.getArgument<String>(0)
                val upper = invocation.getArgument<String>(1)
                val limit = invocation.getArgument<Int>(5)
                backing.filter { it.input >= prefix && it.input < upper }.take(limit)
            }
            whenever(dao.insert(any())).doAnswer { invocation ->
                backing.add(invocation.getArgument(0))
                Unit
            }

            val repo = LearnRepository(dao)

            val lookup = async(Dispatchers.Default) {
                repo.predictiveSearchByInput("か", 10)
            }
            firstReadStarted.await()

            // Learn an entry under a different first character ('べ').
            repo.insertLearnedData(LearnEntity(id = 2, input = "べつ", out = "別"))
            allowFirstReadToFinish.complete(Unit)

            val results = lookup.await()
            assertEquals(listOf("会社"), results.map { it.out })
            assertEquals("Expected 'か' bucket to be read only once", 1, kaBucketReads.get())
        }
    }

    @Test
    fun learningSameFirstCharReloadsBucketAndExposesNewEntry() {
        runBlocking {
            val backing = CopyOnWriteArrayList<LearnEntity>()
            val firstReadStarted = CompletableDeferred<Unit>()
            val allowFirstReadToFinish = CompletableDeferred<Unit>()
            val kaBucketReads = AtomicInteger(0)

            val dao = mock<LearnDao>()
            whenever(dao.findByInputPrefix(any(), any())).doAnswer { invocation ->
                val prefix = invocation.getArgument<String>(0)
                val upper = invocation.getArgument<String>(1)
                val snapshot = backing.filter { it.input >= prefix && it.input < upper }
                if (prefix == "か" && kaBucketReads.incrementAndGet() == 1) {
                    firstReadStarted.complete(Unit)
                    runBlocking { allowFirstReadToFinish.await() }
                }
                snapshot
            }
            whenever(dao.insert(any())).doAnswer { invocation ->
                backing.add(invocation.getArgument(0))
                Unit
            }

            val repo = LearnRepository(dao)
            val newEntry = LearnEntity(id = 3, input = "かな", out = "仮名")

            val lookup = async(Dispatchers.Default) {
                repo.findExactMatchesForConversion("かな")
            }
            firstReadStarted.await()

            repo.insertLearnedData(newEntry)
            allowFirstReadToFinish.complete(Unit)

            assertEquals(listOf(newEntry), lookup.await())
            assertEquals(listOf(newEntry), repo.findExactMatchesForConversion("かな"))
            assertEquals("Expected 'か' bucket to be reloaded after same-bucket mutation", 2, kaBucketReads.get())
        }
    }
}
