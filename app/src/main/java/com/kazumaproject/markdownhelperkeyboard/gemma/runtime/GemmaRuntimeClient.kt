package com.kazumaproject.markdownhelperkeyboard.gemma.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Main-process client for the crash-isolated LiteRT-LM service. */
@Singleton
class GemmaRuntimeClient @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    data class ModelConfig(
        val modelPath: String,
        val backend: String,
        val projectorPath: String,
    )

    @Volatile
    var modalityFlags: Int = 0
        private set

    @Volatile
    var modelName: String = ""
        private set

    private val connectionMutex = Mutex()
    private val operationMutex = Mutex()
    private val nextRequestId = AtomicLong(1L)
    private val stateLock = Any()

    @Volatile
    private var runtime: IGemmaRuntime? = null

    @Volatile
    private var binding: CompletableDeferred<IGemmaRuntime>? = null

    @Volatile
    private var serviceBound = false

    @Volatile
    private var activeRequestId: Long = NO_REQUEST

    @Volatile
    private var previewRequestId: Long = NO_REQUEST

    @Volatile
    private var initializationConfig: ModelConfig? = null

    private var residentConfig: ModelConfig? = null
    private var residentBackend = ""
    @Volatile private var voiceRequest = false
    private val voiceRevision = AtomicLong()

    @Volatile
    private var initializedBinder: IBinder? = null

    @Volatile
    private var activeCompletion: CompletableDeferred<String>? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val connected = IGemmaRuntime.Stub.asInterface(service)
            val pendingToCancel: CompletableDeferred<IGemmaRuntime>?
            val pendingToComplete: CompletableDeferred<IGemmaRuntime>?
            synchronized(stateLock) {
                if (!serviceBound) {
                    // Stale callback arriving after disconnect/timeout already unbound.
                    pendingToCancel = binding
                    pendingToComplete = null
                    binding = null
                } else {
                    runtime = connected
                    pendingToComplete = binding
                    pendingToCancel = null
                    binding = null
                }
            }
            pendingToCancel?.cancel()
            pendingToComplete?.complete(connected)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val error = GemmaProcessException("AI process disconnected.")
            val pendingToFail: CompletableDeferred<IGemmaRuntime>?
            val completionToFail: CompletableDeferred<String>?
            synchronized(stateLock) {
                runtime = null
                initializedBinder = null
                pendingToFail = binding
                binding = null
                completionToFail = activeCompletion
            }
            pendingToFail?.completeExceptionally(error)
            completionToFail?.completeExceptionally(error)
        }

        override fun onBindingDied(name: ComponentName?) {
            onServiceDisconnected(name)
        }

        override fun onNullBinding(name: ComponentName?) {
            val error = GemmaProcessException("AI runtime is unavailable.")
            val pendingToFail: CompletableDeferred<IGemmaRuntime>?
            synchronized(stateLock) {
                runtime = null
                initializedBinder = null
                pendingToFail = binding
                binding = null
            }
            pendingToFail?.completeExceptionally(error)
        }
    }

    suspend fun initialize(
        modelPath: String,
        backend: String,
        modalityFlags: Int = 0,
        projectorPath: String = "",
    ): String = operationMutex.withLock {
        val config = ModelConfig(modelPath, backend, projectorPath)
        initializationConfig = config
        val service = connect()
        initializeLocked(service, config)
    }

    private suspend fun initializeLocked(
        service: IGemmaRuntime,
        config: ModelConfig,
    ): String {
        val completion = CompletableDeferred<String>()
        activeCompletion = completion
        val callback = object : IGemmaRuntimeCallback.Stub() {
            override fun onStateChanged(state: String, detail: String) {
                if (state == "MODEL_NAME") modelName = detail
                if (state == "CAPABILITIES") modalityFlags = detail.toIntOrNull() ?: 0
                if (state == STATE_READY && !completion.isCompleted) completion.complete(detail)
            }

            override fun onResult(requestId: Long, result: String) = Unit

            override fun onError(requestId: Long, message: String) {
                if (!completion.isCompleted) {
                    completion.completeExceptionally(GemmaProcessException(message))
                }
            }
        }
        return try {
            residentConfig = null
            initializedBinder = null
            modalityFlags = 0
            modelName = ""
            service.initializeModel(
                config.modelPath,
                config.backend,
                config.projectorPath,
                callback,
            )
            withTimeout(INITIALIZE_TIMEOUT_MS) { completion.await() }.also {
                initializedBinder = service.asBinder()
                residentConfig = config
                residentBackend = it
            }
        } finally {
            if (activeCompletion === completion) activeCompletion = null
        }
    }

    suspend fun inspect(modelPath: String, format: String): String = operationMutex.withLock {
        val service = connect()
        val requestId = nextRequestId.getAndIncrement()
        val completion = CompletableDeferred<String>()
        activeCompletion = completion
        val callback = object : IGemmaRuntimeCallback.Stub() {
            override fun onStateChanged(state: String, detail: String) = Unit
            override fun onResult(id: Long, result: String) {
                if (id == requestId) completion.complete(result)
            }
            override fun onError(id: Long, message: String) {
                if (id == requestId) completion.completeExceptionally(GemmaProcessException(message))
            }
        }
        try {
            service.inspect(requestId, modelPath, format, callback)
            withTimeout(INITIALIZE_TIMEOUT_MS) { completion.await() }
        } finally {
            if (activeCompletion === completion) activeCompletion = null
        }
    }

    suspend fun generate(
        prompt: String,
        mediaPath: String = "",
        mediaType: GemmaMediaType = GemmaMediaType.TEXT,
    ): String {
        cancelPreview()
        return operationMutex.withLock { generateLocked(prompt, mediaPath, mediaType, false) }
    }

    suspend fun generateText(text: String, instruction: String): String {
        cancelPreview()
        return operationMutex.withLock {
            generateLocked(text, "", GemmaMediaType.TEXT, false, instruction)
        }
    }

    suspend fun generateTranslation(text: String, instruction: String, targetLanguage: String): String {
        cancelPreview()
        return operationMutex.withLock {
            generateLocked(text, "", GemmaMediaType.TEXT, false, instruction, targetLanguage = targetLanguage)
        }
    }

    suspend fun generatePreview(prompt: String, instruction: String = ""): String? {
        if (!operationMutex.tryLock()) return null
        return try {
            generateLocked(prompt, "", GemmaMediaType.TEXT, true, instruction)
        } finally {
            operationMutex.unlock()
        }
    }

    fun cancelPreview() {
        val id = previewRequestId
        if (id != NO_REQUEST) runCatching { runtime?.cancel(id) }
    }

    private suspend fun generateLocked(
        prompt: String,
        mediaPath: String,
        mediaType: GemmaMediaType,
        preview: Boolean,
        instruction: String = "",
        config: ModelConfig = initializationConfig
            ?: throw GemmaProcessException("AI runtime has not been initialized."),
        targetLanguage: String = "",
    ): String {
        val service = connect()
        val binder = service.asBinder()
        if (initializedBinder !== binder || !binder.isBinderAlive || residentConfig != config) {
            initializeLocked(service, config)
        }
        val requestId = nextRequestId.getAndIncrement()
        activeRequestId = requestId
        if (preview) previewRequestId = requestId
        val completion = CompletableDeferred<String>()
        activeCompletion = completion
        val callback = object : IGemmaRuntimeCallback.Stub() {
            override fun onStateChanged(state: String, detail: String) = Unit

            override fun onResult(callbackRequestId: Long, result: String) {
                if (callbackRequestId == requestId && !completion.isCompleted) {
                    completion.complete(result)
                }
            }

            override fun onError(callbackRequestId: Long, message: String) {
                if (callbackRequestId == requestId && !completion.isCompleted) {
                    completion.completeExceptionally(GemmaProcessException(message))
                }
            }
        }
        return try {
            if (targetLanguage.isNotBlank()) service.generateTranslation(requestId, prompt, instruction, targetLanguage, callback)
            else if (preview) service.generatePreview(requestId, prompt, instruction, callback)
            else if (mediaType == GemmaMediaType.TEXT && instruction.isNotBlank()) service.generateText(requestId, prompt, instruction, callback)
            else service.generate(requestId, prompt, mediaPath, mediaType.runtimeValue, callback)
            withTimeout(GENERATE_TIMEOUT_MS) { completion.await() }
        } finally {
            if (!completion.isCompleted) runCatching { service.cancel(requestId) }
            if (previewRequestId == requestId) previewRequestId = NO_REQUEST
            if (activeRequestId == requestId) activeRequestId = NO_REQUEST
            if (activeCompletion === completion) activeCompletion = null
        }
    }

    fun cancelActive() {
        if (voiceRequest) return
        val requestId = activeRequestId
        if (requestId == NO_REQUEST) return
        runCatching { runtime?.cancel(requestId) }
    }

    /** Initialization, capability validation and inference form one serialized operation. */
    suspend fun runVoiceModel(config: ModelConfig, prompt: String? = null, audioPath: String = ""): String {
        val revision = voiceRevision.get()
        cancelPreview()
        return operationMutex.withLock {
            check(revision == voiceRevision.get()) { "Voice input was cancelled." }
            voiceRequest = true
            try {
                val service = connect()
                if (residentConfig != config || initializedBinder !== service.asBinder()) {
                    initializeLocked(service, config)
                }
                check(revision == voiceRevision.get()) { "Voice input was cancelled." }
                check(modalityFlags and 2 != 0) { "The selected model does not support audio input." }
                if (prompt == null) residentBackend
                else generateLocked(prompt, audioPath, GemmaMediaType.AUDIO, false, config = config)
                    .also { check(revision == voiceRevision.get()) { "Voice input was cancelled." } }
            } finally { voiceRequest = false }
        }
    }

    fun cancelVoice() {
        voiceRevision.incrementAndGet()
        if (voiceRequest) {
            val id = activeRequestId
            if (id != NO_REQUEST) runCatching { runtime?.cancel(id) }
        }
    }

    suspend fun close() {
        cancelActive()
        cancelPreview()
        operationMutex.withLock {
            modalityFlags = 0
            initializationConfig = null
            residentConfig = null
            initializedBinder = null
            runCatching { runtime?.closeEngine() }
            disconnect()
        }
    }

    /**
     * Unloads the remote `:gemma` model and unbinds the service when no operation is active,
     * preserving [initializationConfig], [modalityFlags], and [modelName] so UI capabilities stay
     * available and the next request transparently reconnects and reloads the model.
     */
    suspend fun releaseResidentIfIdle(): Boolean {
        if (voiceRequest || activeRequestId != NO_REQUEST) return false
        if (!operationMutex.tryLock()) return false
        return try {
            if (voiceRequest || activeRequestId != NO_REQUEST) return false
            val hasConnection = synchronized(stateLock) {
                serviceBound || runtime != null || binding != null
            }
            if (!hasConnection) return false
            residentConfig = null
            initializedBinder = null
            runCatching { runtime?.closeEngine() }
            disconnect()
            true
        } finally {
            operationMutex.unlock()
        }
    }

    /**
     * Non-blocking variant for synchronous teardown hooks such as `IMEService.onDestroy()`.
     * Skips teardown if another caller (e.g., Settings UI or active voice/inference) holds
     * [operationMutex] or has an active request in flight.
     */
    fun releaseResidentIfIdleNonBlocking(): Boolean {
        if (voiceRequest || activeRequestId != NO_REQUEST) return false
        if (!operationMutex.tryLock()) return false
        return try {
            if (voiceRequest || activeRequestId != NO_REQUEST) return false
            val (currentRuntime, shouldUnbind, pendingToCancel) = synchronized(stateLock) {
                val r = runtime
                val wasBound = serviceBound
                val b = binding
                if (!wasBound && r == null && b == null) {
                    return false
                }
                runtime = null
                binding = null
                serviceBound = false
                initializedBinder = null
                residentConfig = null
                Triple(r, wasBound, b)
            }
            pendingToCancel?.cancel()
            runCatching { currentRuntime?.closeEngine() }
            if (shouldUnbind) {
                runCatching { context.unbindService(serviceConnection) }
            }
            true
        } finally {
            operationMutex.unlock()
        }
    }

    private suspend fun connect(): IGemmaRuntime {
        runtime?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        if (!AppVariantConfig.hasGemma) {
            throw GemmaProcessException("AI is not included in this app edition.")
        }
        return connectionMutex.withLock {
            var initiatedNewBind = false
            var hadStaleBinding = false
            val pending = synchronized(stateLock) {
                runtime?.takeIf { it.asBinder().isBinderAlive }?.let { return@withLock it }
                runtime = null
                initializedBinder = null
                val existing = binding
                if (existing != null && !existing.isCompleted) {
                    existing
                } else {
                    initiatedNewBind = true
                    hadStaleBinding = serviceBound
                    if (hadStaleBinding) serviceBound = false
                    CompletableDeferred<IGemmaRuntime>().also { binding = it }
                }
            }
            try {
                if (initiatedNewBind) {
                    if (hadStaleBinding) {
                        withContext(NonCancellable + Dispatchers.Main.immediate) {
                            runCatching { context.unbindService(serviceConnection) }
                        }
                    }
                    val intent = Intent().apply {
                        component = ComponentName(
                            context.packageName,
                            GEMMA_SERVICE_CLASS_NAME,
                        )
                    }
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        val canBind = synchronized(stateLock) {
                            if (binding !== pending) {
                                false
                            } else {
                                // Mark bound before bindService() so synchronous or immediate
                                // onServiceConnected callbacks observe serviceBound == true.
                                serviceBound = true
                                true
                            }
                        }
                        if (!canBind) return@withContext
                        val didBind = try {
                            context.bindService(
                                intent,
                                serviceConnection,
                                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                            )
                        } catch (t: Throwable) {
                            synchronized(stateLock) {
                                serviceBound = false
                                if (binding === pending) binding = null
                            }
                            throw t
                        }
                        var unbindImmediately = false
                        var bindFailed = false
                        synchronized(stateLock) {
                            if (didBind) {
                                if (!serviceBound && runtime == null) {
                                    unbindImmediately = true
                                }
                            } else {
                                serviceBound = false
                                if (binding === pending) binding = null
                                bindFailed = true
                            }
                        }
                        if (bindFailed) {
                            pending.completeExceptionally(
                                GemmaProcessException("Could not bind to the AI runtime."),
                            )
                        }
                        if (unbindImmediately) {
                            runCatching { context.unbindService(serviceConnection) }
                        }
                    }
                }
                withTimeout(BIND_TIMEOUT_MS) { pending.await() }
            } catch (error: Throwable) {
                val shouldUnbind = synchronized(stateLock) {
                    if (binding === pending) binding = null
                    if (runtime == null && serviceBound) {
                        serviceBound = false
                        true
                    } else {
                        false
                    }
                }
                if (shouldUnbind) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        runCatching { context.unbindService(serviceConnection) }
                    }
                }
                throw error
            }
        }
    }

    private suspend fun disconnect() {
        val (shouldUnbind, pendingToCancel) = synchronized(stateLock) {
            val wasBound = serviceBound
            val b = binding
            if (!wasBound && runtime == null && b == null) return
            runtime = null
            binding = null
            serviceBound = false
            initializedBinder = null
            wasBound to b
        }
        pendingToCancel?.cancel()
        if (shouldUnbind) {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { context.unbindService(serviceConnection) }
            }
        }
    }

    companion object {
        private const val GEMMA_SERVICE_CLASS_NAME =
            "com.kazumaproject.markdownhelperkeyboard.gemma.runtime.GemmaRuntimeService"
        private const val STATE_READY = "READY"
        private const val NO_REQUEST = -1L
        private const val BIND_TIMEOUT_MS = 10_000L
        private const val INITIALIZE_TIMEOUT_MS = 120_000L
        private const val GENERATE_TIMEOUT_MS = 120_000L
    }
}

enum class GemmaMediaType(val runtimeValue: Int) {
    TEXT(0),
    IMAGE(1),
    AUDIO(2),
}

class GemmaProcessException(message: String) : IllegalStateException(message)
