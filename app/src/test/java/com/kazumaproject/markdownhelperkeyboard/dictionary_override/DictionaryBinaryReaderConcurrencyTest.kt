package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.ReverseDictionaryIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.security.MessageDigest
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
    fun concurrentSystemTangoLoadWaitsForInFlightCompactSystemDictionaryLoad() {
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
        doAnswer {
            throw FileNotFoundException("system/tango.dat.zip is excluded from release builds")
        }.`when`(spiedResolver).openBundledForKey(DictionaryFileKey.SYSTEM_TANGO)

        val reader = DictionaryBinaryReader(spiedResolver, store)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val prewarmFuture = executor.submit<Any?> {
                reader.loadLoudsWithTermId(DictionaryFileKey.SYSTEM_YOMI)
            }
            assertTrue("Core load did not start", coreStarted.await(5, TimeUnit.SECONDS))

            val tangoFuture = executor.submit<Any?> {
                reader.loadLouds(DictionaryFileKey.SYSTEM_TANGO)
            }
            // Give the second caller time to reach compactBundledSystemDictionary() while load is in flight.
            Thread.sleep(50)
            allowCoreFinish.countDown()

            assertNotNull(prewarmFuture.get(10, TimeUnit.SECONDS))
            assertNotNull("Concurrent SYSTEM_TANGO load must wait for compact dictionary", tangoFuture.get(10, TimeUnit.SECONDS))
            verify(spiedResolver, never()).openBundledForKey(DictionaryFileKey.SYSTEM_TANGO)
        } finally {
            allowCoreFinish.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun concurrentMozcSegmenterAndAttributeLoadsWaitForInFlightLoad() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val realResolver = DictionarySourceResolver(context, store)
        val segmenterStarted = CountDownLatch(1)
        val allowSegmenterFinish = CountDownLatch(1)
        val spiedResolver = spy(realResolver)

        doAnswer { invocation ->
            segmenterStarted.countDown()
            check(allowSegmenterFinish.await(10, TimeUnit.SECONDS))
            invocation.callRealMethod()
        }.`when`(spiedResolver).openBundledAsset(eq("mozc/segmenter.dat"))

        val reader = DictionaryBinaryReader(spiedResolver, store)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val firstFuture = executor.submit<Any?> { reader.loadBundledMozcSegmenter() }
            assertTrue("Mozc segmenter load did not start", segmenterStarted.await(5, TimeUnit.SECONDS))

            val secondFuture = executor.submit<Any?> { reader.loadBundledMozcSegmenter() }
            Thread.sleep(50)
            allowSegmenterFinish.countDown()

            val first = firstFuture.get(10, TimeUnit.SECONDS)
            val second = secondFuture.get(10, TimeUnit.SECONDS)
            assertNotNull(first)
            assertNotNull("Concurrent Mozc segmenter load must not return null", second)
            assertSame(first, second)
        } finally {
            allowSegmenterFinish.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun loadBundledEnglishFallsBackToInMemoryIndexWhenCacheDirectoryIsUnwritable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)

        val assetPaths = listOf(
            "english/reading.compact",
            "english/word.compact",
            "english/token.compact",
            "english/english.lookup.index",
        )
        val compressedAssets = mutableMapOf<String, ByteArray>()
        val manifestAssets = JsonObject()
        for (path in assetPaths) {
            val rawBytes = context.assets.open(path).use { it.readBytes() }
            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(rawBytes)
                .joinToString("") { "%02x".format(it) }
            val xzBytes = ByteArrayOutputStream().use { out ->
                XZOutputStream(out, LZMA2Options(1)).use { xz -> xz.write(rawBytes) }
                out.toByteArray()
            }
            compressedAssets["$path.xz"] = xzBytes
            manifestAssets.add(
                path,
                JsonObject().apply {
                    addProperty("size", rawBytes.size.toLong())
                    addProperty("sha256", sha256)
                    addProperty("compression", "xz")
                },
            )
        }
        val manifestJson = JsonObject().apply {
            addProperty("version", 1)
            add("assets", manifestAssets)
        }.toString()

        // Use a regular file as the cache directory path so mkdirs()/fileFor() always throws IOException.
        val unwritableDirFile: File = Files.createTempFile("unwritable-cache-dir", ".tmp").toFile()
        try {
            val cache = MappedDictionaryAssetCache(unwritableDirFile, manifestJson) { compressedPath ->
                ByteArrayInputStream(compressedAssets.getValue(compressedPath))
            }
            Reflect.setField(resolver, "mappedDictionaryCache\$delegate", lazyOf(cache))

            val reader = DictionaryBinaryReader(resolver, store)
            val english = reader.loadBundledEnglishForEngine()

            assertNotNull("Indexed English dictionary must fall back to in-memory decoding", english)
            assertNotNull(english?.wordCompletionBounds)
            assertNotNull(english?.phraseCompletionBounds)
        } finally {
            unwritableDirFile.delete()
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

    @Test
    fun prepareBundledCoreCacheStillPrewarmsWhenOnlySystemCategoryIsOverridden() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val spiedResolver = spy(DictionarySourceResolver(context, store))

        doAnswer { invocation ->
            invocation.getArgument<DictionaryCategory>(0) == DictionaryCategory.SYSTEM
        }.`when`(spiedResolver).shouldUseOverrideCategory(any())
        doAnswer { Unit }.`when`(spiedResolver).prepareBundledAssetCache(any())

        val reader = DictionaryBinaryReader(spiedResolver, store)
        assertTrue(
            "system.compact.kdict must still be prewarmed for single kanji/emoji/symbol when only SYSTEM is overridden",
            reader.prepareBundledCoreCache(),
        )
        verify(spiedResolver).prepareBundledAssetCache(
            listOf("system/system.compact.kdict", ReverseDictionaryIndex.ASSET_PATH),
        )
    }

    @Test
    fun prepareBundledCoreCacheSkipsWhenAllCoreCompactCategoriesAreOverridden() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val spiedResolver = spy(DictionarySourceResolver(context, store))

        doAnswer { true }.`when`(spiedResolver).shouldUseOverrideCategory(any())
        doAnswer { Unit }.`when`(spiedResolver).prepareBundledAssetCache(any())

        val reader = DictionaryBinaryReader(spiedResolver, store)
        org.junit.Assert.assertFalse(reader.prepareBundledCoreCache())
        verify(spiedResolver, never()).prepareBundledAssetCache(any())
    }
}
