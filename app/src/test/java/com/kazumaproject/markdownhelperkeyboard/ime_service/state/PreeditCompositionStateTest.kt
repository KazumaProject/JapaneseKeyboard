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
}
