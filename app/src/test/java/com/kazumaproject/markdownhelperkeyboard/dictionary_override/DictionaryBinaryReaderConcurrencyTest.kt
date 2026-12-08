package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictionaryBinaryReaderConcurrencyTest {

    @Test
    fun englishDictionaryLoadDoesNotBlockOnInFlightCoreSystemDictionaryLoad() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val realResolver = DictionarySourceResolver(context, store)
        val coreStarted = CountDownLatch(1)
        val allowCoreFinish = CountDownLatch(1)
        val spiedResolver = spy(realResolver)

        doAnswer { invocation ->
            coreStarted.countDown()
            check(allowCoreFinish.await(10, TimeUnit.SECONDS))
            invocation.callRealMethod()
        }.`when`(spiedResolver).readBundledAssetBuffer<Any?>(eq("system/system.compact.kdict"), any())

        val reader = DictionaryBinaryReader(spiedResolver, store)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val coreFuture = executor.submit<Any?> {
                reader.loadLoudsWithTermId(DictionaryFileKey.SYSTEM_YOMI)
            }
            assertTrue("Core load did not start", coreStarted.await(5, TimeUnit.SECONDS))

            val englishFuture = executor.submit<Any?> {
                reader.loadBundledEnglishForEngine()
            }
            val englishDict = englishFuture.get(10, TimeUnit.SECONDS)
            assertNotNull("English dictionary must load independently while core is blocked", englishDict)

            allowCoreFinish.countDown()
            assertNotNull(coreFuture.get(10, TimeUnit.SECONDS))
        } finally {
            allowCoreFinish.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun prewarmJapaneseCoreInputsPopulatesCoreConnectionMatrixAndMozcCaches() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = DictionaryBinaryReader(resolver, store)

        reader.prewarmJapaneseCoreInputs(context, systemNgramEnabled = true)

        assertNotNull(reader.loadBundledSystemTokenArray())
        assertNotNull(reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID))
        assertNotNull(reader.loadBundledMozcSegmenter())
        assertNotNull(reader.loadBundledMozcNodeAttributeTable())
    }
}
