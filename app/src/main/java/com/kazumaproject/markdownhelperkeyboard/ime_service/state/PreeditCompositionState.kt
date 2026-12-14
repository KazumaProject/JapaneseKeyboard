package com.kazumaproject.markdownhelperkeyboard.ime_service.state

import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicReference

/**
 * Immutable snapshot of the active preedit split into the focused conversion range
 * ([input]) and the unconverted trailing range ([tail]).
 */
data class PreeditSnapshot(
    val input: String,
    val tail: String,
) {
    val fullText: String get() = input + tail
    val isEmpty: Boolean get() = input.isEmpty() && tail.isEmpty()

    /**
     * Shrinks the conversion range by moving the last character (or UTF-16 surrogate pair)
     * of [input] to the front of [tail]. Preserves [fullText] identically.
     */
    fun shrinkLeft(): PreeditSnapshot {
        if (input.isEmpty()) return this
        val moveLen = if (
            input.length >= 2 &&
            Character.isLowSurrogate(input[input.lastIndex]) &&
            Character.isHighSurrogate(input[input.lastIndex - 1])
        ) 2 else 1
        return PreeditSnapshot(
            input = input.dropLast(moveLen),
            tail = input.takeLast(moveLen) + tail,
        )
    }

    /**
     * Extends the conversion range by moving the first character (or UTF-16 surrogate pair)
     * of [tail] to the end of [input]. Preserves [fullText] identically.
     */
    fun extendRight(): PreeditSnapshot {
        if (tail.isEmpty()) return this
        val moveLen = if (
            tail.length >= 2 &&
            Character.isHighSurrogate(tail[0]) &&
            Character.isLowSurrogate(tail[1])
        ) 2 else 1
        return PreeditSnapshot(
            input = input + tail.take(moveLen),
            tail = tail.drop(moveLen),
        )
    }

    /**
     * Splits [input] at [position] when [tail] is empty, placing the suffix into [tail].
     * Preserves [fullText] identically and never splits inside a UTF-16 surrogate pair.
     */
    fun splitAt(position: Int): PreeditSnapshot {
        if (tail.isNotEmpty() || position !in 1 until input.length) return this
        if (Character.isLowSurrogate(input[position]) && Character.isHighSurrogate(input[position - 1])) {
            return this
        }
        return PreeditSnapshot(
            input = input.substring(0, position),
            tail = input.substring(position),
        )
    }

    /**
     * Promotes [tail] to become the active [input] and clears [tail].
     */
    fun promoteTail(): PreeditSnapshot {
        if (tail.isEmpty()) return this
        return PreeditSnapshot(input = tail, tail = "")
    }

    companion object {
        val EMPTY = PreeditSnapshot(input = "", tail = "")
    }
}

/**
 * Coordinates atomic transitions of the backing [_inputString] flow and [stringInTail] state.
 *
 * Because `IMEService` collects `inputString` on `Dispatchers.Main.immediate`, publishing a new
 * value to [inputFlow] can synchronously invoke `processInputString` before the setter returns.
 * Every transition performed through this controller therefore:
 * 1. Applies caller-supplied companion state updates ([beforePublish], e.g. `isHenkan`),
 * 2. Updates the tail state to the target tail, and
 * 3. Publishes [inputFlow] last so synchronous observers never read a stale tail or flag.
 */
internal class PreeditCompositionState(
    private val inputFlow: MutableStateFlow<String>,
    private val getTail: () -> String,
    private val setTail: (String) -> Unit,
) {
    constructor(
        inputFlow: MutableStateFlow<String>,
        tailRef: AtomicReference<String>,
    ) : this(
        inputFlow = inputFlow,
        getTail = { tailRef.get() },
        setTail = { tailRef.set(it) },
    )

    fun snapshot(): PreeditSnapshot = PreeditSnapshot(
        input = inputFlow.value,
        tail = getTail(),
    )

    inline fun transition(
        nextInput: String,
        nextTail: String = getTail(),
        beforePublish: () -> Unit = {},
    ): PreeditSnapshot {
        beforePublish()
        setTail(nextTail)
        inputFlow.value = nextInput
        return PreeditSnapshot(input = nextInput, tail = nextTail)
    }

    inline fun apply(
        next: PreeditSnapshot,
        beforePublish: () -> Unit = {},
    ): PreeditSnapshot = transition(
        nextInput = next.input,
        nextTail = next.tail,
        beforePublish = beforePublish,
    )

    /**
     * Moves the last character of [input] into the front of the tail.
     * Returns the resulting snapshot, or `null` if [input] was already empty.
     */
    inline fun shrinkLeft(
        input: String = inputFlow.value,
        beforePublish: () -> Unit = {},
    ): PreeditSnapshot? {
        if (input.isEmpty()) return null
        val next = PreeditSnapshot(input = input, tail = getTail()).shrinkLeft()
        return apply(next, beforePublish)
    }

    /**
     * Moves the first character of the tail onto the end of [input].
     * Returns the resulting snapshot, or `null` if the tail was already empty.
     */
    inline fun extendRight(
        input: String = inputFlow.value,
        beforePublish: () -> Unit = {},
    ): PreeditSnapshot? {
        val currentTail = getTail()
        if (currentTail.isEmpty()) return null
        val next = PreeditSnapshot(input = input, tail = currentTail).extendRight()
        return apply(next, beforePublish)
    }

    /**
     * Splits [input] at [position] into `(head, tail)` when the tail is empty.
     * Returns the resulting snapshot, or `null` if the tail was non-empty or [position] is out of range.
     */
    inline fun splitAt(
        input: String,
        position: Int,
        beforePublish: () -> Unit = {},
    ): PreeditSnapshot? {
        val currentTail = getTail()
        if (currentTail.isNotEmpty() || position !in 1 until input.length) return null
        if (Character.isLowSurrogate(input[position]) && Character.isHighSurrogate(input[position - 1])) {
            return null
        }
        val next = PreeditSnapshot(input = input, tail = "").splitAt(position)
        return apply(next, beforePublish)
    }

    /**
     * Promotes the current tail into [input] and clears the tail.
     * Returns the resulting snapshot, or `null` if the tail was already empty.
     */
    inline fun promoteTail(beforePublish: () -> Unit = {}): PreeditSnapshot? {
        val currentTail = getTail()
        if (currentTail.isEmpty()) return null
        return transition(nextInput = currentTail, nextTail = "", beforePublish = beforePublish)
    }

    /**
     * Clears both tail and [input], publishing [input] last.
     */
    inline fun clear(beforePublish: () -> Unit = {}): PreeditSnapshot =
        transition(nextInput = "", nextTail = "", beforePublish = beforePublish)
}
