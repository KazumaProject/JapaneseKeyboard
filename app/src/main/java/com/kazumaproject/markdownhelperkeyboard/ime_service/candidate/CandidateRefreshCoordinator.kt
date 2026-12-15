package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the latest candidate refresh request for one IME process.
 *
 * A refresh is state, rather than a rendezvous event: producers must never wait for candidate UI
 * work because they run on the text-input path. The monotonically increasing revision makes two
 * consecutive requests with the same flag distinct while StateFlow keeps memory usage bounded.
 */
internal class CandidateRefreshCoordinator {
    private var sessionId: Long = 0L
    private var revision: Long = 0L
    private var cancelSequence: Long = 0L

    private val _requests = MutableStateFlow(
        CandidateRefreshRequest(
            sessionId = sessionId,
            revision = revision,
            input = "",
            flag = CandidateShowFlag.Idle,
            cancelRevision = 0L,
        )
    )
    val requests: StateFlow<CandidateRefreshRequest> = _requests.asStateFlow()

    fun restart(onBeforePublish: ((CandidateRefreshRequest) -> Unit)? = null): CandidateRefreshRequest {
        val next = synchronized(this) {
            sessionId += 1L
            revision = 0L
            nextRequestLocked(input = "", flag = CandidateShowFlag.Idle)
        }
        onBeforePublish?.invoke(next)
        publishMonotonic(next)
        return next
    }

    fun invalidate(onBeforePublish: ((CandidateRefreshRequest) -> Unit)? = null): CandidateRefreshRequest {
        val next = synchronized(this) {
            sessionId += 1L
            revision = 0L
            nextRequestLocked(input = "", flag = CandidateShowFlag.Idle)
        }
        onBeforePublish?.invoke(next)
        publishMonotonic(next)
        return next
    }

    /**
     * Advances the native cancellation revision without emitting [CandidateShowFlag.Idle].
     * Used when transitioning directly into an active UI state (such as a bunsetsu conversion
     * session) so in-flight background conversion work cancels promptly without tearing down
     * the candidate strip.
     */
    fun advanceCancelRevision(): Long = synchronized(this) {
        cancelSequence += 1L
        cancelSequence
    }

    /** Returns the latest monotonic cancellation revision, including [advanceCancelRevision] bumps. */
    fun currentCancelRevision(): Long = synchronized(this) {
        cancelSequence
    }

    fun request(
        input: String,
        flag: CandidateShowFlag,
        onBeforePublish: ((CandidateRefreshRequest) -> Unit)? = null,
    ): CandidateRefreshRequest {
        val next = synchronized(this) {
            nextRequestLocked(input = input, flag = flag)
        }
        onBeforePublish?.invoke(next)
        publishMonotonic(next)
        return next
    }

    fun isCurrent(request: CandidateRefreshRequest): Boolean = _requests.value == request

    private fun nextRequestLocked(
        input: String,
        flag: CandidateShowFlag,
    ): CandidateRefreshRequest {
        revision += 1L
        cancelSequence += 1L
        return CandidateRefreshRequest(
            sessionId = sessionId,
            revision = revision,
            input = input,
            flag = flag,
            cancelRevision = cancelSequence,
        )
    }

    private fun publishMonotonic(next: CandidateRefreshRequest) {
        while (true) {
            val current = _requests.value
            if (
                current.sessionId > next.sessionId ||
                (current.sessionId == next.sessionId && current.revision >= next.revision)
            ) {
                return
            }
            if (_requests.compareAndSet(current, next)) return
        }
    }
}

internal data class CandidateRefreshRequest(
    val sessionId: Long,
    val revision: Long,
    val input: String,
    val flag: CandidateShowFlag,
    val publishedAtNanos: Long = System.nanoTime(),
    val cancelRevision: Long = revision,
)
