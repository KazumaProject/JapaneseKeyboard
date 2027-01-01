package com.kazumaproject.markdownhelperkeyboard.converter.mozc

import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge

/**
 * Immutable POS/conjugation bitmask + incoming connection-cost baseline table indexed by POS ID.
 *
 * Mirrors [MozcSegmenter] native handle ownership so native memory is tracked and released cleanly
 * without leaks across reloads or GC.
 */
class PosClassTable(
    private val flagsById: LongArray,
    private val baselineInCostById: ShortArray,
) {
    init {
        require(flagsById.size == baselineInCostById.size) {
            "PosClassTable size mismatch: flags=${flagsById.size}, baseline=${baselineInCostById.size}"
        }
    }

    val size: Int
        get() = flagsById.size

    @Volatile
    private var nativeHandleInitialized: Boolean = false

    @Volatile
    private var cachedNativeHandle: Long = 0L

    @Volatile
    private var nativeHandleRef: ConverterNativeBridge.OwnedNativeHandleRef? = null

    val nativeHandle: Long
        get() {
            if (!ConverterNativeBridge.isAvailable) return 0L
            if (nativeHandleInitialized) return cachedNativeHandle
            synchronized(this) {
                if (nativeHandleInitialized) return cachedNativeHandle
                val handle = runCatching {
                    ConverterNativeBridge.nativeCreatePosClassTable(
                        flags = flagsById,
                        baselineInCost = baselineInCostById,
                    )
                }.getOrDefault(0L)
                cachedNativeHandle = handle
                nativeHandleRef = ConverterNativeBridge.trackOwnedNativeHandle(
                    owner = this,
                    handle = handle,
                    releaser = ConverterNativeBridge::nativeReleasePosClassTable,
                )
                nativeHandleInitialized = true
                return cachedNativeHandle
            }
        }

    fun releaseNativeHandle() {
        val ref = synchronized(this) {
            val current = nativeHandleRef
            nativeHandleRef = null
            cachedNativeHandle = 0L
            nativeHandleInitialized = true
            current
        }
        ConverterNativeBridge.releaseTrackedNativeHandle(ref)
    }

    fun flagsFor(id: Int): Long {
        if (id !in flagsById.indices) return PosClassFlags.NONE
        return flagsById[id]
    }

    fun baselineInCostFor(id: Int): Int {
        if (id !in baselineInCostById.indices) return 0
        return baselineInCostById[id].toInt()
    }
}
