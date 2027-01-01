package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import android.content.Context
import java.io.Closeable
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class BoundarySpanLang(val nativeValue: Int) {
    RO(0),
    EN(1),
    SYM(2);

    companion object {
        fun fromNative(value: Int): BoundarySpanLang = when (value) {
            1 -> EN
            2 -> SYM
            else -> RO
        }
    }
}

enum class BoundaryRuleStrength(val nativeValue: Int) {
    HARD(1),
    SOFT(2);

    companion object {
        fun fromNameOrDefault(name: String?): BoundaryRuleStrength =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: HARD
    }
}

enum class BoundaryRuleScope(val nativeValue: Int) {
    EXACT_ONLY(1),
    SEGMENT_BOUNDARY(2),
    ANY_SUBSTRING(3);

    companion object {
        fun fromNameOrDefault(name: String?): BoundaryRuleScope =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SEGMENT_BOUNDARY
    }
}

data class BoundaryDynamicRule(
    val key: String,
    val targetLang: BoundarySpanLang,
    val strength: BoundaryRuleStrength = BoundaryRuleStrength.HARD,
    val scope: BoundaryRuleScope = BoundaryRuleScope.SEGMENT_BOUNDARY,
    val softDelta: Float = 0f,
    val updatedAtMs: Long = 0L,
    val canonicalDisplay: String = "",
)

data class BoundarySpan(
    val start: Int,
    val end: Int,
    val lang: BoundarySpanLang,
    val lockedByHardRule: Boolean = false,
    val matchedRuleIndex: Int = -1,
)

data class BoundarySegmentResult(
    val top1Spans: List<BoundarySpan>,
    val top2Spans: List<BoundarySpan>,
    val calibratedMargin: Float,
    val top1Score: Float,
    val top2Score: Float,
) {
    val hasTop2: Boolean
        get() = top2Spans.isNotEmpty()
}

data class BoundaryThresholds(
    val temperature: Float = 1.0f,
    val hysteresisMargin: Float = 0.6f,
    val smartSpaceMargin: Float = 1.5f,
)

/**
 * Thread-safe lifecycle wrapper around the native C++17 Romaji/English boundary engine.
 *
 * Uses a read-write lock so concurrent callers can safely call [segment], [canonicalForEnWord],
 * and [setDynamicRules] while [loadFromBytes] and [close] exclusively swap/destroy the native
 * handle without use-after-free or leaks.
 */
class RomajiEnglishBoundaryEngine : Closeable {
    private val handleLock = ReentrantReadWriteLock()
    // Lock ordering: rulesUpdateLock -> handleLock (write or read). segment() only takes handleLock.read.
    private val rulesUpdateLock = Any()
    private var nativeHandle: Long = 0L

    @Volatile
    private var cachedThresholds: BoundaryThresholds = BoundaryThresholds()

    @Volatile
    private var pendingRules: List<BoundaryDynamicRule> = emptyList()

    @Volatile
    private var dynamicCanonicalMap: Map<String, String> = emptyMap()

    val isLoaded: Boolean
        get() = handleLock.read { nativeHandle != 0L }

    val thresholds: BoundaryThresholds
        get() = cachedThresholds

    fun loadFromAssets(
        context: Context,
        assetPath: String = DEFAULT_ASSET_PATH,
    ): Boolean {
        val bytes = runCatching {
            context.assets.open(assetPath).use { it.readBytes() }
        }.getOrNull() ?: return false
        return loadFromBytes(bytes)
    }

    fun loadFromBytes(modelBytes: ByteArray): Boolean {
        if (modelBytes.isEmpty() || !RomajiEnglishBoundaryNative.isAvailable) return false
        val newHandle = runCatching {
            RomajiEnglishBoundaryNative.nativeCreateFromBytes(modelBytes)
        }.getOrDefault(0L)
        if (newHandle == 0L) return false

        val thresholdsArray = runCatching {
            RomajiEnglishBoundaryNative.nativeGetThresholds(newHandle)
        }.getOrNull()
        val parsedThresholds = if (thresholdsArray != null && thresholdsArray.size >= 3) {
            BoundaryThresholds(
                temperature = thresholdsArray[0],
                hysteresisMargin = thresholdsArray[1],
                smartSpaceMargin = thresholdsArray[2],
            )
        } else {
            BoundaryThresholds()
        }

        val oldHandle: Long
        synchronized(rulesUpdateLock) {
            val rulesToApply = pendingRules
            if (rulesToApply.isNotEmpty()) {
                applyDynamicRulesToHandle(newHandle, rulesToApply)
            }
            handleLock.write {
                oldHandle = nativeHandle
                nativeHandle = newHandle
                cachedThresholds = parsedThresholds
            }
        }
        if (oldHandle != 0L) {
            runCatching { RomajiEnglishBoundaryNative.nativeDestroy(oldHandle) }
        }
        return true
    }

    fun setDynamicRules(rules: List<BoundaryDynamicRule>) {
        val snapshot = rules.toList()
        val canonicalSnapshot = buildMap {
            for (rule in snapshot) {
                if (rule.canonicalDisplay.isNotBlank()) {
                    put(rule.key.lowercase(java.util.Locale.ROOT), rule.canonicalDisplay)
                }
            }
        }
        synchronized(rulesUpdateLock) {
            pendingRules = snapshot
            dynamicCanonicalMap = canonicalSnapshot
            handleLock.read {
                val h = nativeHandle
                if (h != 0L) {
                    applyDynamicRulesToHandle(h, snapshot)
                }
            }
        }
    }

    private fun applyDynamicRulesToHandle(handle: Long, rules: List<BoundaryDynamicRule>) {
        val count = rules.size
        val keys = Array(count) { rules[it].key }
        val langs = IntArray(count) { rules[it].targetLang.nativeValue }
        val strengths = IntArray(count) { rules[it].strength.nativeValue }
        val scopes = IntArray(count) { rules[it].scope.nativeValue }
        val deltas = FloatArray(count) { rules[it].softDelta }
        val updated = LongArray(count) { rules[it].updatedAtMs }
        val canons = Array(count) { rules[it].canonicalDisplay }
        RomajiEnglishBoundaryNative.nativeSetDynamicRules(
            handle,
            keys,
            langs,
            strengths,
            scopes,
            deltas,
            updated,
            canons,
        )
    }

    fun segment(
        leftCtx: String,
        rawAscii: String,
        prevTailStart: Int = -1,
        prevTailLang: BoundarySpanLang = BoundarySpanLang.RO,
        stickyBonus: Float = 0f,
        computeTop2: Boolean = true,
    ): BoundarySegmentResult? {
        if (rawAscii.isEmpty()) return null
        val packed = handleLock.read {
            val h = nativeHandle
            if (h == 0L) return null
            RomajiEnglishBoundaryNative.nativeSegment(
                h,
                leftCtx,
                rawAscii,
                prevTailStart,
                prevTailLang.nativeValue,
                stickyBonus,
                computeTop2,
            )
        } ?: return null
        if (packed.size < 6 || packed[0] == 0) return null

        val n1 = packed[1].coerceAtLeast(0)
        val n2 = packed[2].coerceAtLeast(0)
        val expectedSize = 6 + (n1 + n2) * 5
        if (packed.size < expectedSize) return null

        val margin = Float.fromBits(packed[3])
        val score1 = Float.fromBits(packed[4])
        val score2 = Float.fromBits(packed[5])
        val rawLen = rawAscii.length

        var offset = 6
        val top1 = ArrayList<BoundarySpan>(n1)
        repeat(n1) {
            val start = packed[offset].coerceIn(0, rawLen)
            val end = packed[offset + 1].coerceIn(start, rawLen)
            val lang = BoundarySpanLang.fromNative(packed[offset + 2])
            val locked = packed[offset + 3] != 0
            val ruleIdx = packed[offset + 4]
            offset += 5
            if (end > start) {
                top1.add(BoundarySpan(start, end, lang, locked, ruleIdx))
            }
        }
        val top2 = ArrayList<BoundarySpan>(n2)
        repeat(n2) {
            val start = packed[offset].coerceIn(0, rawLen)
            val end = packed[offset + 1].coerceIn(start, rawLen)
            val lang = BoundarySpanLang.fromNative(packed[offset + 2])
            val locked = packed[offset + 3] != 0
            val ruleIdx = packed[offset + 4]
            offset += 5
            if (end > start) {
                top2.add(BoundarySpan(start, end, lang, locked, ruleIdx))
            }
        }
        return BoundarySegmentResult(
            top1Spans = top1,
            top2Spans = top2,
            calibratedMargin = margin,
            top1Score = score1,
            top2Score = score2,
        )
    }

    fun canonicalForEnWord(lowerWord: String): String? {
        if (lowerWord.isEmpty()) return null
        val normalized = lowerWord.lowercase(java.util.Locale.ROOT)
        return handleLock.read {
            val h = nativeHandle
            if (h == 0L) return null
            dynamicCanonicalMap[normalized]?.let { return it }
            RomajiEnglishBoundaryNative.nativeCanonicalForEnWord(h, normalized)
        }
    }

    override fun close() {
        val handleToDestroy: Long
        synchronized(rulesUpdateLock) {
            handleLock.write {
                handleToDestroy = nativeHandle
                nativeHandle = 0L
                pendingRules = emptyList()
                dynamicCanonicalMap = emptyMap()
            }
        }
        if (handleToDestroy != 0L) {
            runCatching { RomajiEnglishBoundaryNative.nativeDestroy(handleToDestroy) }
        }
    }

    companion object {
        const val DEFAULT_ASSET_PATH = "boundary/romaji_english_boundary_v1.smbd"
    }
}
