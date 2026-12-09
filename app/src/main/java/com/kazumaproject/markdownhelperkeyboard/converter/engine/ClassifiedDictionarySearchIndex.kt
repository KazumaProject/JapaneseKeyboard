package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory

/**
 * Compact first-char inverted index + 2-char Bloom filter over active classified dictionaries.
 *
 * Eliminates scanning non-matching LOUDS tries on every character position and every exact-match
 * check when many or all 141 classified categories are enabled, while preserving exact bit-for-bit
 * search results (0% false negatives) and tiny memory overhead (~60–80 KB for all 141 categories).
 */
internal class ClassifiedDictionarySearchIndex private constructor(
    private val sourceMap: Map<DictionaryCategory, TripleDictionaryData>,
    val entries: Array<Entry>,
    val signature: Int,
    private val hiraganaBuckets: Array<IntArray?>,
    private val katakanaBuckets: Array<IntArray?>,
    private val asciiBuckets: Array<IntArray?>,
    private val otherBuckets: Map<Char, IntArray>,
) {
    internal class Entry(
        val category: DictionaryCategory,
        val data: TripleDictionaryData,
        val categoryLabels: Set<DictionaryCategory>,
        private val bloom2: LongArray,
    ) {
        fun markPrefix2(c0: Char, c1: Char) {
            val key = (c0.code shl 16) or c1.code
            val h1 = (key * -1640531527) ushr BLOOM_SHIFT
            val h2 = ((key xor (key ushr 13)) * -2048144789) ushr BLOOM_SHIFT
            bloom2[h1 ushr 6] = bloom2[h1 ushr 6] or (1L shl (h1 and 63))
            bloom2[h2 ushr 6] = bloom2[h2 ushr 6] or (1L shl (h2 and 63))
        }

        fun mayHavePrefix2(word1: Int, mask1: Long, word2: Int, mask2: Long): Boolean =
            ((bloom2[word1] and mask1) != 0L) && ((bloom2[word2] and mask2) != 0L)
    }

    /**
     * Returns an interleaved IntArray of `[entryIdx, depth1NodePos, depth1IsLeaf(0|1), ...]`
     * for all active dictionaries containing [firstChar] at depth 1, or null if none match.
     */
    fun bucketFor(firstChar: Char): IntArray? {
        val code = firstChar.code
        return when {
            code in HIRA_MIN..HIRA_MAX -> hiraganaBuckets[code - HIRA_MIN]
            code in KATA_MIN..KATA_MAX -> katakanaBuckets[code - KATA_MIN]
            code in ASCII_MIN..ASCII_MAX -> asciiBuckets[code - ASCII_MIN]
            else -> otherBuckets[firstChar]
        }
    }

    companion object {
        private const val HIRA_MIN = 0x3040
        private const val HIRA_MAX = 0x309F
        private const val HIRA_SIZE = HIRA_MAX - HIRA_MIN + 1

        private const val KATA_MIN = 0x30A0
        private const val KATA_MAX = 0x30FF
        private const val KATA_SIZE = KATA_MAX - KATA_MIN + 1

        private const val ASCII_MIN = 0x0020
        private const val ASCII_MAX = 0x007F
        private const val ASCII_SIZE = ASCII_MAX - ASCII_MIN + 1

        // 2048 bits (32 Longs = 256 bytes) per dictionary -> ~36 KB for all 141 categories.
        private const val BLOOM_LONGS = 32
        private const val BLOOM_SHIFT = 32 - 11 // 11 bits -> 0..2047

        const val BUCKET_STRIDE = 3

        fun bloomHash1(c0: Char, c1: Char): Int {
            val key = (c0.code shl 16) or c1.code
            return (key * -1640531527) ushr BLOOM_SHIFT
        }

        fun bloomHash2(c0: Char, c1: Char): Int {
            val key = (c0.code shl 16) or c1.code
            return ((key xor (key ushr 13)) * -2048144789) ushr BLOOM_SHIFT
        }

        private val cacheLock = Any()
        private var cacheGeneration: Long = 0L
        private var cached: ClassifiedDictionarySearchIndex? = null

        fun clearCache() {
            publish(null)
        }

        fun publish(index: ClassifiedDictionarySearchIndex?) {
            synchronized(cacheLock) {
                cacheGeneration += 1L
                cached = index
            }
        }

        internal fun cachedForTesting(): ClassifiedDictionarySearchIndex? =
            synchronized(cacheLock) { cached }

        fun getOrBuild(
            dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
        ): ClassifiedDictionarySearchIndex = getOrBuildInternal(dictionaries, beforePublishHook = null)

        internal fun getOrBuildInternal(
            dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
            beforePublishHook: (() -> Unit)?,
        ): ClassifiedDictionarySearchIndex {
            val generationBeforeBuild = synchronized(cacheLock) {
                cached?.takeIf { it.sourceMap === dictionaries }?.let { return it }
                cacheGeneration
            }
            val built = build(dictionaries)
            beforePublishHook?.invoke()
            synchronized(cacheLock) {
                if (cacheGeneration == generationBeforeBuild) {
                    cached = built
                }
            }
            return built
        }

        fun build(
            dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
        ): ClassifiedDictionarySearchIndex {
            val entryList = ArrayList<Entry>(dictionaries.size)
            val tempBuckets = HashMap<Char, IntList>(128)
            var sig = 0

            for ((category, data) in dictionaries) {
                sig = 31 * sig + category.hashCode()
                sig = 31 * sig + System.identityHashCode(data.yomiTrie)
                sig = 31 * sig + System.identityHashCode(data.tangoTrie)
                sig = 31 * sig + System.identityHashCode(data.tokenArray)

                val entryIdx = entryList.size
                val entry = Entry(
                    category = category,
                    data = data,
                    categoryLabels = setOf(category),
                    bloom2 = LongArray(BLOOM_LONGS),
                )
                entryList.add(entry)

                val yomi = data.yomiTrie
                val lbs = data.succinctBitVectorLBSYomi
                yomi.forEachDirectChild(0, lbs) { c0, d1Pos, d1Leaf ->
                    val list = tempBuckets.getOrPut(c0) { IntList(12) }
                    list.addTriple(entryIdx, d1Pos, if (d1Leaf) 1 else 0)
                    yomi.forEachDirectChild(d1Pos, lbs) { c1, _, _ ->
                        entry.markPrefix2(c0, c1)
                    }
                }
            }

            val hira = arrayOfNulls<IntArray>(HIRA_SIZE)
            val kata = arrayOfNulls<IntArray>(KATA_SIZE)
            val ascii = arrayOfNulls<IntArray>(ASCII_SIZE)
            val other = HashMap<Char, IntArray>()
            for ((ch, ints) in tempBuckets) {
                val arr = ints.toIntArray()
                val code = ch.code
                when {
                    code in HIRA_MIN..HIRA_MAX -> hira[code - HIRA_MIN] = arr
                    code in KATA_MIN..KATA_MAX -> kata[code - KATA_MIN] = arr
                    code in ASCII_MIN..ASCII_MAX -> ascii[code - ASCII_MIN] = arr
                    else -> other[ch] = arr
                }
            }

            return ClassifiedDictionarySearchIndex(
                sourceMap = dictionaries,
                entries = entryList.toTypedArray(),
                signature = sig,
                hiraganaBuckets = hira,
                katakanaBuckets = kata,
                asciiBuckets = ascii,
                otherBuckets = other,
            )
        }

        private class IntList(initialCapacity: Int) {
            private var data = IntArray(initialCapacity)
            private var size = 0

            fun addTriple(a: Int, b: Int, c: Int) {
                val needed = size + 3
                if (needed > data.size) {
                    data = data.copyOf(maxOf(needed, data.size * 2))
                }
                data[size] = a
                data[size + 1] = b
                data[size + 2] = c
                size = needed
            }

            fun toIntArray(): IntArray = data.copyOf(size)
        }
    }
}
