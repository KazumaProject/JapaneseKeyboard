package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import com.kazumaproject.markdownhelperkeyboard.ime_service.ConversionCursorRangePolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.ConversionCursorResizeDirection

internal enum class ConversionCursorRangePreviewAction {
    INITIAL,
    SHRUNK,
    EXTENDED,
    CLAMPED_MIN,
    CLAMPED_MAX,
    PREV_CANDIDATE,
    NEXT_CANDIDATE,
    CONVERT_CYCLED,
    CANDIDATE_TAPPED,
    CONFIRMED_SEGMENT,
    CONFIRMED_ALL,
}

/**
 * Pure, framework-free state machine powering the interactive conversion cursor preview in both
 * Settings and Onboarding.
 *
 * Uses the exact same [ConversionCursorRangePolicy.resolveResizeStep] boundary logic as
 * [com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService] so the preview always matches
 * live keyboard behavior.
 */
internal data class ConversionCursorRangePreviewState(
    val cursorResizeRangeEnabled: Boolean = false,
    val keepComposingTextOnConversion: Boolean = false,
    val bunsetsuCursorMoveTakesPriority: Boolean = false,
    val committed: String = "",
    val input: String = SAMPLE_READING,
    val tail: String = "",
    val selectedCandidateIndex: Int = 0,
    val isHenkan: Boolean = true,
    val lastAction: ConversionCursorRangePreviewAction = ConversionCursorRangePreviewAction.INITIAL,
) {
    val candidates: List<String>
        get() = if (input.isEmpty()) emptyList() else candidatesFor(input)

    val activeCandidate: String
        get() {
            val list = candidates
            if (list.isEmpty()) return input
            return list[selectedCandidateIndex.coerceIn(0, list.lastIndex)]
        }

    val activeDisplaySegment: String
        get() = when {
            !isHenkan -> ""
            keepComposingTextOnConversion -> input
            else -> activeCandidate
        }

    val totalComposingReadingLength: Int
        get() = input.length + tail.length

    val canShrinkLeft: Boolean
        get() = isHenkan && input.length > 1

    val canExtendRight: Boolean
        get() = isHenkan && tail.isNotEmpty()

    fun withOptions(
        cursorResizeRangeEnabled: Boolean = this.cursorResizeRangeEnabled,
        keepComposingTextOnConversion: Boolean = this.keepComposingTextOnConversion,
        bunsetsuCursorMoveTakesPriority: Boolean = this.bunsetsuCursorMoveTakesPriority,
    ): ConversionCursorRangePreviewState {
        if (this.cursorResizeRangeEnabled != cursorResizeRangeEnabled) {
            return initial(
                cursorResizeRangeEnabled = cursorResizeRangeEnabled,
                keepComposingTextOnConversion = keepComposingTextOnConversion,
                bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
            )
        }
        return copy(
            keepComposingTextOnConversion = keepComposingTextOnConversion,
            bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
        )
    }

    fun reset(): ConversionCursorRangePreviewState = initial(
        cursorResizeRangeEnabled = cursorResizeRangeEnabled,
        keepComposingTextOnConversion = keepComposingTextOnConversion,
        bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
    )

    fun pressLeft(): ConversionCursorRangePreviewState {
        if (!isHenkan || input.isEmpty()) {
            return reset().pressLeft()
        }
        if (cursorResizeRangeEnabled) {
            val next = ConversionCursorRangePolicy.resolveResizeStep(
                input = input,
                tail = tail,
                direction = ConversionCursorResizeDirection.SHRINK_LEFT,
            )
            return if (next == null) {
                copy(lastAction = ConversionCursorRangePreviewAction.CLAMPED_MIN)
            } else {
                copy(
                    input = next.input,
                    tail = next.tail,
                    selectedCandidateIndex = 0,
                    isHenkan = true,
                    lastAction = ConversionCursorRangePreviewAction.SHRUNK,
                )
            }
        }
        val prevIndex = (selectedCandidateIndex - 1).coerceAtLeast(0)
        return copy(
            selectedCandidateIndex = prevIndex,
            lastAction = ConversionCursorRangePreviewAction.PREV_CANDIDATE,
        )
    }

    fun pressRight(): ConversionCursorRangePreviewState {
        if (!isHenkan || input.isEmpty()) {
            return reset().pressRight()
        }
        if (cursorResizeRangeEnabled) {
            val next = ConversionCursorRangePolicy.resolveResizeStep(
                input = input,
                tail = tail,
                direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
            )
            return if (next == null) {
                copy(lastAction = ConversionCursorRangePreviewAction.CLAMPED_MAX)
            } else {
                copy(
                    input = next.input,
                    tail = next.tail,
                    selectedCandidateIndex = 0,
                    isHenkan = true,
                    lastAction = ConversionCursorRangePreviewAction.EXTENDED,
                )
            }
        }
        val list = candidates
        if (list.isEmpty()) return this
        val nextIndex = (selectedCandidateIndex + 1) % list.size
        return copy(
            selectedCandidateIndex = nextIndex,
            lastAction = ConversionCursorRangePreviewAction.NEXT_CANDIDATE,
        )
    }

    fun pressConvert(): ConversionCursorRangePreviewState {
        if (!isHenkan || input.isEmpty()) {
            return reset()
        }
        val list = candidates
        if (list.isEmpty()) return this
        val nextIndex = (selectedCandidateIndex + 1) % list.size
        return copy(
            selectedCandidateIndex = nextIndex,
            lastAction = ConversionCursorRangePreviewAction.CONVERT_CYCLED,
        )
    }

    fun selectCandidate(index: Int): ConversionCursorRangePreviewState {
        if (!isHenkan || input.isEmpty()) return reset()
        val list = candidates
        if (list.isEmpty()) return this
        return copy(
            selectedCandidateIndex = index.coerceIn(0, list.lastIndex),
            lastAction = ConversionCursorRangePreviewAction.CANDIDATE_TAPPED,
        )
    }

    fun pressConfirm(): ConversionCursorRangePreviewState {
        if (!isHenkan || input.isEmpty()) {
            return reset()
        }
        val nextCommitted = committed + activeCandidate
        return if (tail.isNotEmpty()) {
            copy(
                committed = nextCommitted,
                input = tail,
                tail = "",
                selectedCandidateIndex = 0,
                isHenkan = true,
                lastAction = ConversionCursorRangePreviewAction.CONFIRMED_SEGMENT,
            )
        } else {
            copy(
                committed = nextCommitted,
                input = "",
                tail = "",
                selectedCandidateIndex = 0,
                isHenkan = false,
                lastAction = ConversionCursorRangePreviewAction.CONFIRMED_ALL,
            )
        }
    }

    companion object {
        const val SAMPLE_READING = "きょうは"

        private val sampleCandidates: Map<String, List<String>> = mapOf(
            "きょうは" to listOf("今日は", "きょうは", "キョウハ", "京は", "教派"),
            "きょう" to listOf("今日", "京", "強", "教", "きょう"),
            "きょ" to listOf("居", "巨", "虚", "許", "きょ"),
            "き" to listOf("木", "気", "来", "黄", "き"),
            "は" to listOf("は", "葉", "歯", "刃", "派"),
            "うは" to listOf("うは", "右派", "ウハ"),
            "ょうは" to listOf("ょうは", "ョウハ"),
            "う" to listOf("う", "鵜", "宇", "ウ"),
        )

        fun candidatesFor(reading: String): List<String> =
            sampleCandidates[reading] ?: listOf(reading)

        fun initial(
            cursorResizeRangeEnabled: Boolean = false,
            keepComposingTextOnConversion: Boolean = false,
            bunsetsuCursorMoveTakesPriority: Boolean = false,
        ): ConversionCursorRangePreviewState = ConversionCursorRangePreviewState(
            cursorResizeRangeEnabled = cursorResizeRangeEnabled,
            keepComposingTextOnConversion = keepComposingTextOnConversion,
            bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
            committed = "",
            input = SAMPLE_READING,
            tail = "",
            selectedCandidateIndex = 0,
            isHenkan = true,
            lastAction = ConversionCursorRangePreviewAction.INITIAL,
        )
    }
}
