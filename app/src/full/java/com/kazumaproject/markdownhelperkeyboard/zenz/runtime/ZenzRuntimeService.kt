package com.kazumaproject.markdownhelperkeyboard.zenz.runtime

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.kazumaproject.zenz.ZenzEngine
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Owns every llama.cpp object in the private app process named `:zenz`.
 *
 * Model work is serialized on one actor. Binder cancellation deliberately bypasses the actor and
 * only updates ZenzEngine's atomic abort generation, so a stale decode can stop even while the
 * actor thread is inside native code.
 */
class ZenzRuntimeService : Service() {
    private val actorExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ZenzRuntimeActor")
    }
    private val actorDispatcher: CoroutineDispatcher = actorExecutor.asCoroutineDispatcher()
    private val actorScope = CoroutineScope(SupervisorJob() + actorDispatcher)
    private val latestRequestId = AtomicLong(NO_REQUEST)
    private val activeRequestId = AtomicLong(NO_REQUEST)
    private val instanceEpoch = serviceEpoch.incrementAndGet()

    @Volatile
    private var destroyed = false

    @Volatile
    private var initialized = false

    @Volatile
    private var initializedModelPath: String? = null

    internal interface EngineHooks {
        fun initModel(modelPath: String): Boolean
        fun setRuntimeConfig(nCtx: Int, nThreads: Int)
        fun closeModel()
        fun cancelCurrent()
        fun interruptCurrent()
    }

    internal var engineHooks: EngineHooks = DefaultEngineHooks

    private val binder = RuntimeBinder(this)

    // A remote process may retain the Binder long after Android destroys this service.
    // Only guard the short dispatch step. Native inference runs outside this lock.
    private class RuntimeBinder(private var service: ZenzRuntimeService?) : IZenzRuntime.Stub() {
        private val lock = Any()

        fun detach() {
            synchronized(lock) { service = null }
        }

        private inline fun withService(action: ZenzRuntimeService.() -> Unit) {
            synchronized(lock) {
                val current = service ?: return
                if (current.isCurrentInstance()) current.action()
            }
        }

        override fun initialize(
            requestId: Long,
            modelPath: String,
            nCtx: Int,
            nThreads: Int,
            callback: IZenzRuntimeCallback,
        ) = withService {
            submit(requestId, callback) {
                if (!isCurrentInstance()) return@submit
                if (!initialized || initializedModelPath != modelPath) {
                    initialized = false
                    initializedModelPath = null
                    val loaded = engineHooks.initModel(modelPath)
                    if (!isCurrentInstance()) {
                        if (loaded && serviceEpoch.get() == instanceEpoch) {
                            closeNativeRuntime()
                        }
                        return@submit
                    }
                    if (!loaded) {
                        callback.safeError(requestId, "Could not load the Zenz model.")
                        return@submit
                    }
                    initializedModelPath = modelPath
                }
                if (!isCurrentInstance()) return@submit
                engineHooks.setRuntimeConfig(nCtx, nThreads)
                initialized = true
                if (isLatest(requestId)) callback.safeReady(requestId, android.os.Process.myPid())
            }
        }

        override fun generate(
            requestId: Long,
            profile: String,
            topic: String,
            style: String,
            preference: String,
            leftContext: String,
            rightContext: String,
            input: String,
            maxTokens: Int,
            callback: IZenzRuntimeCallback,
        ) = withService {
            submitInitialized(requestId, callback) {
                val result = ZenzEngine.generateWithContextAndConditionsV32(
                    profile,
                    topic,
                    style,
                    preference,
                    leftContext,
                    rightContext,
                    input,
                    maxTokens,
                )
                if (isLatest(requestId)) callback.safeStringResult(requestId, result)
            }
        }

        override fun evaluate(
            requestId: Long,
            profile: String,
            topic: String,
            style: String,
            preference: String,
            leftContext: String,
            rightContext: String,
            input: String,
            candidate: String,
            draftReviewId: String,
            callback: IZenzRuntimeCallback,
        ) = withService {
            submitInitialized(requestId, callback) {
                val result = ZenzEngine.candidateEvaluateDraftV32(
                    profile,
                    topic,
                    style,
                    preference,
                    leftContext,
                    rightContext,
                    input,
                    candidate,
                    draftReviewId,
                )
                if (isLatest(requestId)) callback.safeStringResult(requestId, result)
            }
        }

        override fun score(
            requestId: Long,
            profile: String,
            topic: String,
            style: String,
            preference: String,
            leftContext: String,
            rightContext: String,
            input: String,
            candidates: Array<String>,
            callback: IZenzRuntimeCallback,
        ) = withService {
            submitInitialized(requestId, callback) {
                val scores = ZenzEngine.scoreCandidatesV32(
                    profile,
                    topic,
                    style,
                    preference,
                    leftContext,
                    rightContext,
                    input,
                    candidates,
                )
                if (isLatest(requestId)) callback.safeScoresResult(requestId, scores)
            }
        }

        override fun cancel(requestId: Long) = withService {
            val cancelledQueuedRequest = latestRequestId.compareAndSet(requestId, NO_REQUEST)
            if (cancelledQueuedRequest || activeRequestId.get() == requestId) {
                engineHooks.cancelCurrent()
            }
        }

        override fun finishDraftReview(draftReviewId: String) = withService {
            actorScope.launch {
                if (isCurrentInstance()) ZenzEngine.finishDraftReview(draftReviewId)
            }
        }

        override fun closeEngine() = withService {
            latestRequestId.set(NO_REQUEST)
            engineHooks.cancelCurrent()
            actorScope.launch {
                if (isCurrentInstance()) closeNativeRuntime()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        destroyed = true
        binder.detach()
        latestRequestId.set(NO_REQUEST)
        engineHooks.cancelCurrent()
        if (serviceEpoch.get() == instanceEpoch) {
            closeNativeRuntime()
        }
        actorScope.cancel()
        actorDispatcher.closeIfPossible()
        actorExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun submitInitialized(
        requestId: Long,
        callback: IZenzRuntimeCallback,
        operation: () -> Unit,
    ) {
        submit(requestId, callback) {
            if (!initialized) {
                callback.safeError(requestId, "Zenz model is not initialized.")
                return@submit
            }
            operation()
        }
    }

    private fun submit(
        requestId: Long,
        callback: IZenzRuntimeCallback,
        operation: () -> Unit,
    ) {
        latestRequestId.set(requestId)
        // The next review attempt has its own Binder ID but belongs to the same draft review.
        engineHooks.interruptCurrent()
        actorScope.launch {
            if (!isLatest(requestId)) return@launch
            activeRequestId.set(requestId)
            try {
                if (isLatest(requestId)) operation()
            } catch (error: Throwable) {
                Timber.e(error, "Zenz runtime request failed: %s", requestId)
                callback.safeError(
                    requestId,
                    error.message?.takeIf { it.isNotBlank() }
                        ?: error.javaClass.simpleName
                        ?: "Unknown Zenz runtime error.",
                )
            } finally {
                activeRequestId.compareAndSet(requestId, NO_REQUEST)
                latestRequestId.compareAndSet(requestId, NO_REQUEST)
            }
        }
    }

    private fun isCurrentInstance(): Boolean =
        !destroyed && serviceEpoch.get() == instanceEpoch

    private fun isLatest(requestId: Long): Boolean =
        isCurrentInstance() && latestRequestId.get() == requestId

    private fun closeNativeRuntime() {
        runCatching { engineHooks.closeModel() }
            .onFailure { Timber.w(it, "Failed to close Zenz native runtime") }
        initialized = false
        initializedModelPath = null
        activeRequestId.set(NO_REQUEST)
    }

    private fun IZenzRuntimeCallback.safeReady(requestId: Long, processId: Int) {
        runCatching { onReady(requestId, processId) }
    }

    private fun IZenzRuntimeCallback.safeStringResult(requestId: Long, result: String) {
        runCatching { onStringResult(requestId, result) }
    }

    private fun IZenzRuntimeCallback.safeScoresResult(requestId: Long, scores: FloatArray) {
        runCatching { onScoresResult(requestId, scores) }
    }

    private fun IZenzRuntimeCallback.safeError(requestId: Long, message: String) {
        if (isLatest(requestId)) {
            runCatching { onError(requestId, message) }
        }
    }

    private fun CoroutineDispatcher.closeIfPossible() {
        (this as? AutoCloseable)?.close()
    }

    companion object {
        private const val NO_REQUEST = -1L
        private val serviceEpoch = AtomicLong(0L)

        private val DefaultEngineHooks = object : EngineHooks {
            override fun initModel(modelPath: String): Boolean = ZenzEngine.initModel(modelPath)
            override fun setRuntimeConfig(nCtx: Int, nThreads: Int) =
                ZenzEngine.setRuntimeConfig(nCtx, nThreads)
            override fun closeModel() = ZenzEngine.closeModel()
            override fun cancelCurrent() = ZenzEngine.cancelCurrent()
            override fun interruptCurrent() = ZenzEngine.interruptCurrent()
        }
    }
}
