package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.ref.WeakReference

class RomajiEnglishBoundaryEngineTest {
    private fun loadRealModelBytes(): ByteArray {
        val candidates = listOf(
            File("src/main/assets/boundary/romaji_english_boundary_v1.smbd"),
            File("app/src/main/assets/boundary/romaji_english_boundary_v1.smbd"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Missing romaji_english_boundary_v1.smbd asset")
        return file.readBytes()
    }

    private fun formatSpans(raw: String, spans: List<BoundarySpan>): String =
        spans.joinToString("|") { "${raw.substring(it.start, it.end)}:${it.lang.name}" }

    @Test
    fun segmentsMixedPureAndCanonicalViaRealNativeEngine() {
        RomajiEnglishBoundaryEngine().use { engine ->
            assertTrue("Expected host converter_native + model to load", engine.loadFromBytes(loadRealModelBytes()))
            assertTrue(engine.isLoaded)

            val mixed = engine.segment("", "githubnipushsuru")
            assertNotNull(mixed)
            assertEquals("github:EN|ni:RO|push:EN|suru:RO", formatSpans("githubnipushsuru", mixed!!.top1Spans))
            assertEquals("GitHub", engine.canonicalForEnWord("github"))
            assertEquals("iPhone", engine.canonicalForEnWord("iphone"))
            assertEquals("TypeScript", engine.canonicalForEnWord("typescript"))

            val pureRo = engine.segment("", "watashihasumirewotsukatteimasu")
            assertNotNull(pureRo)
            assertEquals("watashihasumirewotsukatteimasu:RO", formatSpans("watashihasumirewotsukatteimasu", pureRo!!.top1Spans))

            val iphone = engine.segment("", "kyouhaiphonenoappswotsukuru")
            assertNotNull(iphone)
            assertEquals(
                "kyouha:RO|iphone:EN|no:RO|apps:EN|wotsukuru:RO",
                formatSpans("kyouhaiphonenoappswotsukuru", iphone!!.top1Spans),
            )
        }
    }

    @Test
    fun dynamicRulesAndGuard1SafetyWorkAtRuntime() {
        RomajiEnglishBoundaryEngine().use { engine ->
            assertTrue(engine.loadFromBytes(loadRealModelBytes()))

            val before = engine.segment("", "demowoyaru")!!
            assertEquals("demowoyaru:RO", formatSpans("demowoyaru", before.top1Spans))

            engine.setDynamicRules(
                listOf(
                    BoundaryDynamicRule(
                        key = "demo",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                    ),
                    BoundaryDynamicRule(
                        key = "git",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                    ),
                ),
            )

            val after = engine.segment("", "demowoyaru")!!
            assertEquals("demo:EN|woyaru:RO", formatSpans("demowoyaru", after.top1Spans))
            assertTrue(after.top1Spans.first().lockedByHardRule)

            // Guard 1: "git" HARD rule must not split valid English word "digital".
            val digital = engine.segment("", "digital")!!
            assertEquals("digital:EN", formatSpans("digital", digital.top1Spans))

            // Dynamic canonical display override takes effect immediately.
            engine.setDynamicRules(
                listOf(
                    BoundaryDynamicRule(
                        key = "myapp",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                        canonicalDisplay = "MyApp",
                    ),
                ),
            )
            assertEquals("MyApp", engine.canonicalForEnWord("myapp"))
        }
    }

    @Test
    fun repeatedLifecycleCloseIsSafeAndReleasable() {
        val bytes = loadRealModelBytes()
        val refs = ArrayList<WeakReference<RomajiEnglishBoundaryEngine>>()
        repeat(50) {
            val engine = RomajiEnglishBoundaryEngine()
            assertTrue(engine.loadFromBytes(bytes))
            val res = engine.segment("", "typescriptdeapiwokaku")
            assertNotNull(res)
            engine.setDynamicRules(
                listOf(
                    BoundaryDynamicRule(
                        key = "sumire",
                        targetLang = BoundarySpanLang.RO,
                        strength = BoundaryRuleStrength.HARD,
                    ),
                ),
            )
            refs.add(WeakReference(engine))
            engine.close()
            assertFalse(engine.isLoaded)
            assertNull(engine.segment("", "github"))
            assertNull(engine.canonicalForEnWord("github"))
            // Double close must be a safe no-op.
            engine.close()
        }
        System.gc()
        Thread.sleep(50)
        System.gc()
        // Just verify references are not pinned globally by any static cache.
        assertTrue(refs.all { it.get() == null } || refs.count { it.get() != null } < 50)
    }

    @Test
    fun pendingRulesApplyBeforeLoadAndCanonicalClearsOnClose() {
        val bytes = loadRealModelBytes()
        RomajiEnglishBoundaryEngine().use { engine ->
            engine.setDynamicRules(
                listOf(
                    BoundaryDynamicRule(
                        key = "demo",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                    ),
                    BoundaryDynamicRule(
                        key = "myapp",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                        canonicalDisplay = "MyApp",
                    ),
                ),
            )
            assertTrue(engine.loadFromBytes(bytes))
            val seg = engine.segment("", "demowoyaru")!!
            assertEquals("demo:EN|woyaru:RO", formatSpans("demowoyaru", seg.top1Spans))
            assertEquals("MyApp", engine.canonicalForEnWord("myapp"))

            engine.close()
            assertNull(engine.canonicalForEnWord("myapp"))
            assertNull(engine.segment("", "demowoyaru"))
            assertNull(engine.segmentWithProbs("", "demowoyaru"))
        }
    }

    @Test
    fun segmentWithProbsAndInvalidBytesBehaveSafely() {
        RomajiEnglishBoundaryEngine().use { engine ->
            assertFalse(engine.loadFromBytes(byteArrayOf(1, 2, 3, 4)))
            assertFalse(engine.isLoaded)
            assertTrue(engine.loadFromBytes(loadRealModelBytes()))
            val res = engine.segmentWithProbs("", "githubnipushsuru")
            assertNotNull(res)
            assertEquals("github:EN|ni:RO|push:EN|suru:RO", formatSpans("githubnipushsuru", res!!.top1Spans))
            assertTrue(res.calibratedMargin.isFinite())
            assertEquals(0, res.boundaryProbs.size)
            assertEquals(0, res.charLangProbs.size)

            // Verify value equality compares FloatArray contents properly.
            val copy = res.copy(
                boundaryProbs = floatArrayOf(0.25f, 0.75f),
                charLangProbs = floatArrayOf(0.1f, 0.8f, 0.1f),
            )
            val equalCopy = res.copy(
                boundaryProbs = floatArrayOf(0.25f, 0.75f),
                charLangProbs = floatArrayOf(0.1f, 0.8f, 0.1f),
            )
            val diffCopy = res.copy(
                boundaryProbs = floatArrayOf(0.30f, 0.70f),
                charLangProbs = floatArrayOf(0.1f, 0.8f, 0.1f),
            )
            assertEquals(copy, equalCopy)
            assertEquals(copy.hashCode(), equalCopy.hashCode())
            assertFalse(copy == diffCopy)
        }
    }
}
