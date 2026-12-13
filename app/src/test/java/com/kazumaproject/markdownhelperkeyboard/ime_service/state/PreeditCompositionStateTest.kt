package com.kazumaproject.markdownhelperkeyboard.ime_service.state

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class PreeditCompositionStateTest {

    @Test
    fun snapshotShrinkAndExtendConserveFullTextAcrossEveryBoundary() {
        val original = "あいうえお"
        var state = PreeditSnapshot(input = original, tail = "")

        // Shrink all the way to 0
        for (expectedInputLen in original.length - 1 downTo 0) {
            state = state.shrinkLeft()
            assertEquals(original, state.fullText)
            assertEquals(expectedInputLen, state.input.length)
            assertEquals(original.length - expectedInputLen, state.tail.length)
        }
        // Shrinking past 0 is a no-op
        assertEquals(state, state.shrinkLeft())

        // Extend all the way back to full
        for (expectedInputLen in 1..original.length) {
            state = state.extendRight()
            assertEquals(original, state.fullText)
            assertEquals(expectedInputLen, state.input.length)
            assertEquals(original.length - expectedInputLen, state.tail.length)
        }
        // Extending past end is a no-op
        assertEquals(state, state.extendRight())
    }

    @Test
    fun synchronousImmediateCollectorAlwaysSeesUpdatedTailAndCompanionFlags() = runTest {
        val inputFlow = MutableStateFlow("あいうえお")
        val tailRef = AtomicReference("")
        val isHenkan = AtomicBoolean(false)
        val state = PreeditCompositionState(inputFlow, tailRef)

        val observed = mutableListOf<Triple<String, String, Boolean>>()
        val collectorJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            inputFlow.collect { currentInput ->
                observed.add(Triple(currentInput, tailRef.get(), isHenkan.get()))
            }
        }

        // Initial emission
        assertEquals(Triple("あいうえお", "", false), observed.last())

        // Left x2 -> "あいう・えお"
        state.shrinkLeft()
        assertEquals(Triple("あいうえ", "お", false), observed.last())
        state.shrinkLeft()
        assertEquals(Triple("あいう", "えお", false), observed.last())

        // Right x2 -> "あいうえ・お" -> "あいうえお・" (zero duplication at emission time!)
        state.extendRight()
        assertEquals(Triple("あいうえ", "お", false), observed.last())
        assertEquals("あいうえお", observed.last().first + observed.last().second)

        state.extendRight()
        assertEquals(Triple("あいうえお", "", false), observed.last())
        assertEquals("あいうえお", observed.last().first + observed.last().second)

        // Right at end -> no-op
        assertNull(state.extendRight())

        // Split with beforePublish setting isHenkan = true
        state.splitAt("あいうえお", 2) { isHenkan.set(true) }
        assertEquals(Triple("あい", "うえお", true), observed.last())
        assertEquals("あいうえお", observed.last().first + observed.last().second)

        // Clear with beforePublish resetting isHenkan = false
        state.clear { isHenkan.set(false) }
        assertEquals(Triple("", "", false), observed.last())

        // Promote tail synchronously sees empty tail during emission
        tailRef.set("えお")
        state.promoteTail()
        assertEquals(Triple("えお", "", false), observed.last())

        // Re-verify fullText never duplicated on any range transition
        assertTrue(observed.all { (inp, tail, _) -> (inp + tail).length <= 5 })

        collectorJob.cancel()
    }

    @Test
    fun surrogatePairEmojiNeverSplitsAcrossShrinkAndExtend() {
        val original = "あ😀い🍣う"
        var state = PreeditSnapshot(input = original, tail = "")

        val expectedInputsShrinking = listOf("あ😀い🍣", "あ😀い", "あ😀", "あ", "")
        for (expected in expectedInputsShrinking) {
            state = state.shrinkLeft()
            assertEquals(expected, state.input)
            assertEquals(original, state.fullText)
            // No lone surrogates allowed in either half
            assertTrue(state.input.none { Character.isHighSurrogate(it) && state.input.indexOf(it) == state.input.lastIndex })
            assertTrue(state.tail.none { Character.isLowSurrogate(it) && state.tail.indexOf(it) == 0 })
        }

        val expectedInputsExtending = listOf("あ", "あ😀", "あ😀い", "あ😀い🍣", original)
        for (expected in expectedInputsExtending) {
            state = state.extendRight()
            assertEquals(expected, state.input)
            assertEquals(original, state.fullText)
        }

        // splitAt must reject mid-surrogate-pair offsets ("あ😀い" has surrogate pair at indices 1..2)
        val emojiSnap = PreeditSnapshot(input = "あ😀い", tail = "")
        assertEquals(emojiSnap, emojiSnap.splitAt(2))
        val flow = MutableStateFlow("あ😀い")
        val tail = AtomicReference("")
        val ctrl = PreeditCompositionState(flow, tail)
        assertNull(ctrl.splitAt("あ😀い", 2))
        assertEquals("あ😀い", flow.value)
        assertEquals("", tail.get())
    }

    @Test
    fun tailLambdaBindingsFollowReplacedBackingFieldReference() {
        val inputFlow = MutableStateFlow("あいう")
        var tailHolder = AtomicReference("えお")
        val state = PreeditCompositionState(
            inputFlow = inputFlow,
            getTail = { tailHolder.get() },
            setTail = { tailHolder.set(it) },
        )

        // Simulate reflection replacing the AtomicReference instance
        tailHolder = AtomicReference("かき")
        val next = state.extendRight()
        assertEquals(PreeditSnapshot(input = "あいうか", tail = "き"), next)
        assertEquals("き", tailHolder.get())
        assertEquals("あいうか", inputFlow.value)
    }

    @Test
    fun exhaustiveStateAndOperationMatrixPreservesInvariants() = runTest {
        val baseStates = listOf(
            PreeditSnapshot("", ""),
            PreeditSnapshot("あいう", ""),
            PreeditSnapshot("", "えお"),
            PreeditSnapshot("あいう", "えお"),
            PreeditSnapshot("あ😀", "🍣い"),
            PreeditSnapshot("", "😀🍣"),
            PreeditSnapshot("😀", ""),
        )

        fun assertValidUnicode(snapshot: PreeditSnapshot, label: String) {
            assertTrue(
                "$label: lone high surrogate at end of input",
                snapshot.input.isEmpty() || !Character.isHighSurrogate(snapshot.input.last()),
            )
            assertTrue(
                "$label: lone low surrogate at start of tail",
                snapshot.tail.isEmpty() || !Character.isLowSurrogate(snapshot.tail.first()),
            )
        }

        for (initial in baseStates) {
            val inputFlow = MutableStateFlow(initial.input)
            val tailRef = AtomicReference(initial.tail)
            val flag = AtomicBoolean(false)
            val controller = PreeditCompositionState(inputFlow, tailRef)
            val emissions = mutableListOf<Triple<String, String, Boolean>>()

            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                inputFlow.collect { current ->
                    val observedTail = tailRef.get()
                    emissions.add(Triple(current, observedTail, flag.get()))
                    assertValidUnicode(PreeditSnapshot(current, observedTail), "collect($initial)")
                }
            }

            // 1. shrinkLeft to 0 and extendRight back to fullText
            var expectedFull = initial.fullText
            while (controller.snapshot().input.isNotEmpty()) {
                val next = controller.shrinkLeft()!!
                assertEquals(expectedFull, next.fullText)
                assertEquals(next.input, emissions.last().first)
                assertEquals(next.tail, emissions.last().second)
                assertValidUnicode(next, "shrink($initial)")
            }
            assertNull(controller.shrinkLeft())

            while (controller.snapshot().tail.isNotEmpty()) {
                val next = controller.extendRight()!!
                assertEquals(expectedFull, next.fullText)
                assertEquals(next.input, emissions.last().first)
                assertEquals(next.tail, emissions.last().second)
                assertValidUnicode(next, "extend($initial)")
            }
            assertNull(controller.extendRight())

            // 2. splitAt every valid interior code-point boundary
            assertNull(controller.splitAt(expectedFull, 0))
            assertNull(controller.splitAt(expectedFull, expectedFull.length))
            var idx = if (expectedFull.isNotEmpty()) Character.charCount(expectedFull.codePointAt(0)) else 0
            while (idx in 1 until expectedFull.length) {
                controller.transition(nextInput = expectedFull, nextTail = "") { flag.set(false) }
                val next = controller.splitAt(expectedFull, idx) { flag.set(true) }!!
                assertEquals(expectedFull, next.fullText)
                assertEquals(next.input, inputFlow.value)
                assertEquals(next.tail, tailRef.get())
                assertTrue(flag.get())
                assertValidUnicode(next, "splitAt($initial,$idx)")
                idx += Character.charCount(expectedFull.codePointAt(idx))
            }

            // 3. promoteTail when tail non-empty
            if (initial.tail.isNotEmpty()) {
                controller.transition(nextInput = "", nextTail = initial.tail) { flag.set(false) }
                val promoted = controller.promoteTail()
                assertEquals(PreeditSnapshot(initial.tail, ""), promoted)
                assertEquals(initial.tail, emissions.last().first)
                assertEquals("", emissions.last().second)
            }

            // 4. clear always leaves empty input, empty tail, reset flag
            controller.clear { flag.set(false) }
            assertEquals(PreeditSnapshot("", ""), controller.snapshot())
            assertEquals("", emissions.last().first)
            assertEquals("", emissions.last().second)
            assertEquals(false, emissions.last().third)

            job.cancel()
        }
    }
}
