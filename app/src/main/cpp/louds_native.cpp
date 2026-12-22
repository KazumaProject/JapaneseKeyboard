#include "louds_native.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstring>
#include <unordered_map>
#include <unordered_set>

namespace converter_native {
namespace {

constexpr int32_t kDefaultMaxTypoPenalty = 180;
constexpr int32_t kDefaultMaxSlipPenalty = 180;
constexpr int32_t kDefaultMaxSlipPenaltySpatial = 200;
constexpr int32_t kMaxTypoStatesPerDepth = 64;
constexpr int32_t kOmissionRankWeight = 45;
constexpr int32_t kMaxLen2SlipPenalty = 100;
constexpr int32_t kMaxLen2OmissionSpatialSlip = 45;
constexpr int32_t kMaxLen3SlipPenalty = 140;
constexpr int32_t kMaxLen3Om2SlipPenalty = 100;
constexpr int32_t kMaxLen4Omissions = 3;
constexpr int32_t kMaxLongWordOmissions = 4;
constexpr int32_t kTapKeyInFlickPenalty = 100;
constexpr int32_t kPenaltyScale = 100;

constexpr int32_t kShortWordNonSpatialExtraPenalty = 1600;
constexpr int32_t kLen3NonSpatialExtraPenalty = 1200;
constexpr int32_t kCompoundLen3ExtraPenalty = 600;
constexpr int32_t kLen4NonSpatialExtraPenalty = 750;
constexpr int32_t kSingleCharGrammarExtraPenalty = 2200;

inline bool isSingleCharGrammarTarget(uint16_t ch) {
    switch (ch) {
        case 0x3066: // て
        case 0x3067: // で
        case 0x306B: // に
        case 0x3092: // を
        case 0x306F: // は
        case 0x304C: // が
        case 0x3082: // も
        case 0x306E: // の
        case 0x3068: // と
        case 0x308B: // る
        case 0x304F: // く
        case 0x3044: // い
        case 0x3046: // う
        case 0x305F: // た
            return true;
        default:
            return false;
    }
}

inline uint16_t hiraCharToKata(uint16_t ch) {
    if (ch == 0x3094) return 0x30F4; // ゔ -> ヴ
    if (ch == 0x3065) return 0x30C5; // づ -> ヅ
    if (ch == 0x3090) return 0x30F0; // ゐ -> ヰ
    if (ch == 0x3091) return 0x30F1; // ゑ -> ヱ
    if (ch >= 0x3041 && ch <= 0x3093) return static_cast<uint16_t>(ch + 0x60); // ぁ..ん
    return ch;
}

inline int32_t charVariations(uint16_t ch, uint16_t out[3]) {
    out[0] = ch;
    switch (ch) {
        case 0x304B: out[1] = 0x304C; return 2; // か -> が
        case 0x304D: out[1] = 0x304E; return 2; // き -> ぎ
        case 0x304F: out[1] = 0x3050; return 2; // く -> ぐ
        case 0x3051: out[1] = 0x3052; return 2; // け -> げ
        case 0x3053: out[1] = 0x3054; return 2; // こ -> ご
        case 0x3055: out[1] = 0x3056; return 2; // さ -> ざ
        case 0x3057: out[1] = 0x3058; return 2; // し -> じ
        case 0x3059: out[1] = 0x305A; return 2; // す -> ず
        case 0x305B: out[1] = 0x305C; return 2; // せ -> ぜ
        case 0x305D: out[1] = 0x305E; return 2; // そ -> ぞ
        case 0x305F: out[1] = 0x3060; return 2; // た -> だ
        case 0x3061: out[1] = 0x3062; return 2; // ち -> ぢ
        case 0x3064: out[1] = 0x3065; out[2] = 0x3063; return 3; // つ -> づ, っ
        case 0x3066: out[1] = 0x3067; return 2; // て -> で
        case 0x3068: out[1] = 0x3069; return 2; // と -> ど
        case 0x306F: out[1] = 0x3070; out[2] = 0x3071; return 3; // は -> ば, ぱ
        case 0x3072: out[1] = 0x3073; out[2] = 0x3074; return 3; // ひ -> び, ぴ
        case 0x3075: out[1] = 0x3076; out[2] = 0x3077; return 3; // ふ -> ぶ, ぷ
        case 0x3078: out[1] = 0x3079; out[2] = 0x307A; return 3; // へ -> べ, ぺ
        case 0x307B: out[1] = 0x307C; out[2] = 0x307D; return 3; // ほ -> ぼ, ぽ
        case 0x3084: out[1] = 0x3083; return 2; // や -> ゃ
        case 0x3086: out[1] = 0x3085; return 2; // ゆ -> ゅ
        case 0x3088: out[1] = 0x3087; return 2; // よ -> ょ
        case 0x3042: out[1] = 0x3041; return 2; // あ -> ぁ
        case 0x3044: out[1] = 0x3043; return 2; // い -> ぃ
        case 0x3046: out[1] = 0x3045; return 2; // う -> ぅ
        case 0x3048: out[1] = 0x3047; return 2; // え -> ぇ
        case 0x304A: out[1] = 0x3049; return 2; // お -> ぉ
        default: return 1;
    }
}

inline int32_t computeScaledTypoPenalty(
    int32_t typo_offset_score,
    int32_t omission_offset_score,
    int32_t omission_count,
    int32_t slip_penalty,
    int32_t yomi_len
) {
    if (omission_count <= 0) {
        const int32_t scaled = static_cast<int32_t>(
            (static_cast<int64_t>(typo_offset_score) * slip_penalty) / kPenaltyScale
        );
        int32_t short_extra = 0;
        if (slip_penalty >= kTapKeyInFlickPenalty) {
            if (yomi_len == 1) short_extra = kSingleCharGrammarExtraPenalty;
            else if (yomi_len == 2) short_extra = kShortWordNonSpatialExtraPenalty;
            else if (yomi_len == 3) short_extra = kLen3NonSpatialExtraPenalty;
            else if (yomi_len == 4) short_extra = kLen4NonSpatialExtraPenalty;
        }
        return scaled + short_extra;
    }

    const int32_t eff_om = (omission_offset_score > 0) ? omission_offset_score : 1900;
    int32_t omission_cost = 0;
    if (omission_count == 1) omission_cost = static_cast<int32_t>(eff_om * 0.75);
    else if (omission_count == 2) omission_cost = static_cast<int32_t>(eff_om * 1.15);
    else omission_cost = static_cast<int32_t>(eff_om * 1.45);

    if (slip_penalty <= 0) {
        return eff_om;
    }

    const int32_t raw_slip = static_cast<int32_t>(
        (static_cast<int64_t>(typo_offset_score) * slip_penalty) / kPenaltyScale
    );
    int32_t slip_cost = 0;
    if (yomi_len >= 5) slip_cost = static_cast<int32_t>(raw_slip * 0.75);
    else if (yomi_len == 4) slip_cost = static_cast<int32_t>(raw_slip * 0.80);
    else if (yomi_len == 3) slip_cost = raw_slip + kCompoundLen3ExtraPenalty;
    else if (yomi_len == 2) slip_cost = raw_slip + kShortWordNonSpatialExtraPenalty;
    else slip_cost = raw_slip + kSingleCharGrammarExtraPenalty;
    return omission_cost + slip_cost;
}

struct TypoState {
    int32_t node_index;
    int32_t omission_count;
    int32_t slip_penalty;
    int32_t depth;
    bool has_spatial_support;
    uint16_t yomi[12];

    inline int32_t rankKey() const {
        return slip_penalty + omission_count * kOmissionRankWeight;
    }
};

inline bool yomiLess(const uint16_t* a, int32_t alen, const uint16_t* b, int32_t blen) {
    const int32_t m = std::min(alen, blen);
    for (int32_t i = 0; i < m; ++i) {
        if (a[i] != b[i]) return a[i] < b[i];
    }
    return alen < blen;
}

inline bool isLeafAllowedByDualBudget(
    const TypoState& st,
    bool allow_single_char_grammar,
    int32_t max_slip_base,
    int32_t max_slip_spatial
) {
    const int32_t om = st.omission_count;
    const int32_t slip = st.slip_penalty;
    switch (st.depth) {
        case 1:
            return allow_single_char_grammar &&
                om == 0 &&
                slip >= 1 && slip <= kTapKeyInFlickPenalty &&
                isSingleCharGrammarTarget(st.yomi[0]);
        case 2:
            if (om == 0) return slip <= kMaxLen2SlipPenalty;
            if (om == 1) return slip == 0 || (st.has_spatial_support && slip <= kMaxLen2OmissionSpatialSlip);
            return false;
        case 3:
            if (om == 0 || om == 1) return slip <= kMaxLen3SlipPenalty;
            if (om == 2) return slip <= kMaxLen3Om2SlipPenalty;
            return false;
        case 4:
            return om <= kMaxLen4Omissions &&
                slip <= (st.has_spatial_support ? max_slip_spatial : max_slip_base);
        default:
            return om <= kMaxLongWordOmissions &&
                slip <= (st.has_spatial_support ? max_slip_spatial : max_slip_base);
    }
}

struct OmissionState {
    int32_t node_index;
    bool omission_occurred;
    int32_t yomi_off; // offset into omission yomi pool
    int32_t yomi_len;
};

struct TypoHit {
    int32_t node_index;
    int32_t penalty_used;
    int32_t omission_count;
    int32_t slip_penalty;
    int32_t yomi_len;
    uint16_t yomi[12];
};

struct FlatNodeIdxMap {
    std::vector<uint32_t> stamps;
    std::vector<int32_t> keys;
    std::vector<int32_t> vals;
    uint32_t gen = 1u;
    int32_t count = 0;

    void clear() {
        if (stamps.empty()) {
            stamps.assign(2048u, 0u);
            keys.resize(2048u);
            vals.resize(2048u);
        }
        count = 0;
        if (++gen == 0u) {
            std::fill(stamps.begin(), stamps.end(), 0u);
            gen = 1u;
        }
    }

    void grow() {
        const size_t old_cap = stamps.size();
        const size_t new_cap = (old_cap == 0u) ? 256u : (old_cap * 2u);
        std::vector<uint32_t> ns(new_cap, 0u);
        std::vector<int32_t> nk(new_cap);
        std::vector<int32_t> nv(new_cap);
        const size_t mask = new_cap - 1u;
        for (size_t i = 0; i < old_cap; ++i) {
            if (stamps[i] == gen) {
                const int32_t k = keys[i];
                size_t slot = (static_cast<uint32_t>(k) * 2654435761u) & mask;
                while (ns[slot] == 1u) slot = (slot + 1u) & mask;
                ns[slot] = 1u;
                nk[slot] = k;
                nv[slot] = vals[i];
            }
        }
        stamps.swap(ns);
        keys.swap(nk);
        vals.swap(nv);
        gen = 1u;
    }

    inline int32_t findOrInsert(int32_t key, int32_t new_val) {
        if (static_cast<size_t>(count + 1) * 2u >= stamps.size()) {
            grow();
        }
        const size_t mask = stamps.size() - 1u;
        size_t slot = (static_cast<uint32_t>(key) * 2654435761u) & mask;
        while (stamps[slot] == gen) {
            if (keys[slot] == key) return vals[slot];
            slot = (slot + 1u) & mask;
        }
        stamps[slot] = gen;
        keys[slot] = key;
        vals[slot] = new_val;
        ++count;
        return -1;
    }

    void shrinkIfOversized() {
        if (stamps.size() > 8192u) {
            stamps.assign(2048u, 0u);
            keys.assign(2048u, 0);
            vals.assign(2048u, 0);
            gen = 1u;
            count = 0;
        }
    }
};

struct SearchScratch {
    std::vector<TypoState> typo_cur;
    std::vector<TypoState> typo_next;
    std::vector<TypoState> typo_leaves;
    std::vector<TypoHit> typo_hits;
    FlatNodeIdxMap node_to_next_idx;

    std::vector<OmissionState> om_cur;
    std::vector<OmissionState> om_next;
    std::vector<uint16_t> om_yomi_pool;
    std::vector<OmissionState> om_hits;
    std::unordered_set<uint64_t> om_seen_keys;

    std::vector<uint16_t> tango_tmp;
    std::vector<uint16_t> child_chars_overflow;

    void shrinkIfOversized() {
        auto shrinkVec = [](auto& v, size_t max_cap) {
            if (v.capacity() > max_cap) {
                v.clear();
                v.shrink_to_fit();
            }
        };
        shrinkVec(typo_cur, 2048u);
        shrinkVec(typo_next, 2048u);
        shrinkVec(typo_leaves, 2048u);
        shrinkVec(typo_hits, 1024u);
        node_to_next_idx.shrinkIfOversized();
        shrinkVec(om_cur, 2048u);
        shrinkVec(om_next, 2048u);
        shrinkVec(om_yomi_pool, 16384u);
        shrinkVec(om_hits, 1024u);
        if (om_seen_keys.bucket_count() > 2048u) {
            std::unordered_set<uint64_t>().swap(om_seen_keys);
        } else {
            om_seen_keys.clear();
        }
        shrinkVec(tango_tmp, 256u);
        shrinkVec(child_chars_overflow, 256u);
    }
};

inline uint64_t hashU16SpanWithFlag(const uint16_t* data, int32_t len, bool flag) {
    uint64_t h = 14695981039346656037ULL;
    for (int32_t i = 0; i < len; ++i) {
        h ^= static_cast<uint64_t>(data[i]);
        h *= 1099511628211ULL;
    }
    h ^= static_cast<uint64_t>(flag ? 1 : 0);
    h *= 1099511628211ULL;
    return h;
}

} // namespace

uint64_t nextNativeInstanceId() {
    static std::atomic<uint64_t> g_next_id{1ULL};
    return g_next_id.fetch_add(1ULL, std::memory_order_relaxed);
}

// --- NativeSuccinctBitVector ---

bool NativeSuccinctBitVector::load(
    const uint64_t* words,
    size_t word_count,
    int32_t bit_len,
    const int32_t* big_block_ranks,
    size_t big_count,
    const uint8_t* /* small_block_ranks */,
    size_t /* small_count */,
    int32_t total_ones
) {
    if (bit_len < 0 || total_ones < 0 || total_ones > bit_len) return false;
    if (bit_len > 0) {
        const size_t min_big = static_cast<size_t>((bit_len + 255) >> 8);
        if (!big_block_ranks || big_count < min_big || big_block_ranks[0] != 0) return false;
    }
    bit_len_ = bit_len;
    total_ones_ = total_ones;
    if (words && word_count > 0) {
        words_owned_.assign(words, words + word_count);
        words_ptr_ = reinterpret_cast<const uint8_t*>(words_owned_.data());
        word_count_ = word_count;
    } else {
        words_owned_.clear();
        words_ptr_ = nullptr;
        word_count_ = 0;
    }
    if (big_block_ranks && big_count > 0) {
        big_ranks_owned_.assign(big_block_ranks, big_block_ranks + big_count);
        big_ranks_ptr_ = reinterpret_cast<const uint8_t*>(big_ranks_owned_.data());
        big_count_ = big_count;
    } else {
        big_ranks_owned_.clear();
        big_ranks_ptr_ = nullptr;
        big_count_ = 0;
    }
    buildSelectSamples();
    return true;
}

bool NativeSuccinctBitVector::attachView(
    const uint8_t* words_bytes,
    size_t word_count,
    int32_t bit_len,
    const uint8_t* big_ranks_bytes,
    size_t big_count,
    int32_t total_ones
) {
    if (bit_len < 0 || total_ones < 0 || total_ones > bit_len) return false;
    if (bit_len > 0) {
        const size_t min_big = static_cast<size_t>((bit_len + 255) >> 8);
        if (!big_ranks_bytes || big_count < min_big || detail::loadI32(big_ranks_bytes, 0) != 0) return false;
        if (word_count > 0 && !words_bytes) return false;
    }
    words_owned_.clear();
    big_ranks_owned_.clear();
    bit_len_ = bit_len;
    total_ones_ = total_ones;
    words_ptr_ = (word_count > 0) ? words_bytes : nullptr;
    word_count_ = word_count;
    big_ranks_ptr_ = (big_count > 0) ? big_ranks_bytes : nullptr;
    big_count_ = big_count;
    buildSelectSamples();
    return true;
}

void NativeSuccinctBitVector::buildSelectSamples() {
    constexpr int32_t kStride = 512;
    const int32_t num_big = static_cast<int32_t>(big_count_);
    select1_samples_.clear();
    select0_samples_.clear();
    if (num_big <= 0) return;

    if (total_ones_ > 0) {
        const size_t s1_count = static_cast<size_t>((total_ones_ - 1) / kStride) + 2;
        select1_samples_.assign(s1_count, num_big - 1);
        int32_t next_b = 0;
        for (int32_t big = 0; big < num_big; ++big) {
            const int32_t ones_before = detail::loadI32(big_ranks_ptr_, static_cast<size_t>(big));
            while (next_b < static_cast<int32_t>(s1_count) - 1 &&
                   static_cast<int64_t>(ones_before) >= static_cast<int64_t>(next_b) * kStride + 1) {
                select1_samples_[static_cast<size_t>(next_b)] = (big > 0) ? (big - 1) : 0;
                ++next_b;
            }
        }
        while (next_b < static_cast<int32_t>(s1_count)) {
            select1_samples_[static_cast<size_t>(next_b)] = num_big - 1;
            ++next_b;
        }
    }

    const int32_t total_zeros = bit_len_ - total_ones_;
    if (total_zeros > 0) {
        const size_t s0_count = static_cast<size_t>((total_zeros - 1) / kStride) + 2;
        select0_samples_.assign(s0_count, num_big - 1);
        int32_t next_b = 0;
        for (int32_t big = 0; big < num_big; ++big) {
            const int32_t zeros_before = (big << 8) - detail::loadI32(big_ranks_ptr_, static_cast<size_t>(big));
            while (next_b < static_cast<int32_t>(s0_count) - 1 &&
                   static_cast<int64_t>(zeros_before) >= static_cast<int64_t>(next_b) * kStride + 1) {
                select0_samples_[static_cast<size_t>(next_b)] = (big > 0) ? (big - 1) : 0;
                ++next_b;
            }
        }
        while (next_b < static_cast<int32_t>(s0_count)) {
            select0_samples_[static_cast<size_t>(next_b)] = num_big - 1;
            ++next_b;
        }
    }
}

int32_t NativeSuccinctBitVector::select1(int32_t node_id) const {
    if (node_id < 1 || node_id > total_ones_) return -1;
    const int32_t num_big = static_cast<int32_t>(big_count_);
    int32_t low = 0;
    int32_t high = num_big - 1;
    if (!select1_samples_.empty()) {
        const size_t bucket = static_cast<size_t>((node_id - 1) >> 9);
        if (bucket + 1 < select1_samples_.size()) {
            low = select1_samples_[bucket];
            high = select1_samples_[bucket + 1];
        }
    }
    while (low <= high) {
        const int32_t mid = (low + high) >> 1;
        if (detail::loadI32(big_ranks_ptr_, static_cast<size_t>(mid)) < node_id) {
            low = mid + 1;
        } else {
            high = mid - 1;
        }
    }
    if (high < 0) return -1;
    const int32_t big_idx = high;
    int32_t remaining = node_id - detail::loadI32(big_ranks_ptr_, static_cast<size_t>(big_idx));
    const size_t base_word = static_cast<size_t>(big_idx) << 2;
    for (size_t k = 0; k < 4; ++k) {
        const size_t wi = base_word + k;
        if (wi >= word_count_) return -1;
        uint64_t w = detail::loadU64(words_ptr_, wi);
        const int32_t pos_base = static_cast<int32_t>(wi << 6);
        const int32_t valid_bits = std::min<int32_t>(64, bit_len_ - pos_base);
        if (valid_bits <= 0) return -1;
        if (valid_bits < 64) {
            w &= (1ULL << valid_bits) - 1ULL;
        }
        const int32_t cnt = __builtin_popcountll(w);
        if (remaining <= cnt) {
            while (w != 0ULL) {
                const int32_t tz = __builtin_ctzll(w);
                if (--remaining == 0) return pos_base + tz;
                w &= (w - 1ULL);
            }
            return -1;
        }
        remaining -= cnt;
    }
    return -1;
}

int32_t NativeSuccinctBitVector::select0(int32_t node_id) const {
    const int32_t total_zeros = bit_len_ - total_ones_;
    if (node_id < 1 || node_id > total_zeros) return -1;
    const int32_t num_big = static_cast<int32_t>(big_count_);
    int32_t low = 0;
    int32_t high = num_big - 1;
    if (!select0_samples_.empty()) {
        const size_t bucket = static_cast<size_t>((node_id - 1) >> 9);
        if (bucket + 1 < select0_samples_.size()) {
            low = select0_samples_[bucket];
            high = select0_samples_[bucket + 1];
        }
    }
    while (low <= high) {
        const int32_t mid = (low + high) >> 1;
        const int32_t zeros_before_big = (mid << 8) - detail::loadI32(big_ranks_ptr_, static_cast<size_t>(mid));
        if (zeros_before_big < node_id) {
            low = mid + 1;
        } else {
            high = mid - 1;
        }
    }
    if (high < 0) return -1;
    const int32_t big_idx = high;
    const int32_t zeros_before_big = (big_idx << 8) - detail::loadI32(big_ranks_ptr_, static_cast<size_t>(big_idx));
    int32_t remaining = node_id - zeros_before_big;
    const size_t base_word = static_cast<size_t>(big_idx) << 2;
    for (size_t k = 0; k < 4; ++k) {
        const size_t wi = base_word + k;
        const int32_t pos_base = static_cast<int32_t>(wi << 6);
        const int32_t valid_bits = std::min<int32_t>(64, bit_len_ - pos_base);
        if (valid_bits <= 0) return -1;
        const uint64_t ones = (wi < word_count_) ? detail::loadU64(words_ptr_, wi) : 0ULL;
        const uint64_t mask = (valid_bits < 64) ? ((1ULL << valid_bits) - 1ULL) : ~0ULL;
        uint64_t zeros = (~ones) & mask;
        const int32_t cnt = __builtin_popcountll(zeros);
        if (remaining <= cnt) {
            while (zeros != 0ULL) {
                const int32_t tz = __builtin_ctzll(zeros);
                if (--remaining == 0) return pos_base + tz;
                zeros &= (zeros - 1ULL);
            }
            return -1;
        }
        remaining -= cnt;
    }
    return -1;
}

// --- NativePackedIntArray ---

bool NativePackedIntArray::loadPacked(
    int32_t size,
    int32_t minimum,
    int32_t bit_width,
    const uint64_t* words,
    size_t word_count
) {
    if (size < 0 || bit_width < 0 || bit_width > 32) return false;
    const uint64_t min_words = (bit_width == 0 || size == 0)
        ? 0ULL
        : ((static_cast<uint64_t>(size) * static_cast<uint64_t>(bit_width) + 63ULL) >> 6);
    if (min_words > 0 && (!words || static_cast<uint64_t>(word_count) < min_words)) return false;
    is_raw_ = false;
    size_ = size;
    minimum_ = minimum;
    bit_width_ = bit_width;
    mask_ = (bit_width == 64) ? ~0ULL : ((1ULL << bit_width) - 1ULL);
    raw_owned_.clear();
    if (words && word_count > 0) {
        words_owned_.assign(words, words + word_count);
        words_ptr_ = reinterpret_cast<const uint8_t*>(words_owned_.data());
        word_count_ = word_count;
    } else {
        words_owned_.clear();
        words_ptr_ = nullptr;
        word_count_ = 0;
    }
    return true;
}

bool NativePackedIntArray::attachPackedView(
    int32_t size,
    int32_t minimum,
    int32_t bit_width,
    const uint8_t* words_bytes,
    size_t word_count
) {
    if (size < 0 || bit_width < 0 || bit_width > 32) return false;
    const uint64_t min_words = (bit_width == 0 || size == 0)
        ? 0ULL
        : ((static_cast<uint64_t>(size) * static_cast<uint64_t>(bit_width) + 63ULL) >> 6);
    if (min_words > 0 && (!words_bytes || static_cast<uint64_t>(word_count) < min_words)) return false;
    is_raw_ = false;
    size_ = size;
    minimum_ = minimum;
    bit_width_ = bit_width;
    mask_ = (bit_width == 64) ? ~0ULL : ((1ULL << bit_width) - 1ULL);
    raw_owned_.clear();
    words_owned_.clear();
    words_ptr_ = (word_count > 0) ? words_bytes : nullptr;
    word_count_ = word_count;
    return true;
}

bool NativePackedIntArray::loadRaw(const int32_t* values, size_t size) {
    is_raw_ = true;
    size_ = static_cast<int32_t>(size);
    words_owned_.clear();
    words_ptr_ = nullptr;
    word_count_ = 0;
    if (values && size > 0) raw_owned_.assign(values, values + size);
    else raw_owned_.clear();
    return true;
}

// --- NativePackedCharArray ---

bool NativePackedCharArray::loadPacked(
    const uint16_t* alphabet,
    size_t alphabet_size,
    int32_t size,
    int32_t minimum,
    int32_t bit_width,
    const uint64_t* words,
    size_t word_count
) {
    is_raw_ = false;
    raw_owned_.clear();
    if (alphabet && alphabet_size > 0) {
        alphabet_owned_.assign(alphabet, alphabet + alphabet_size);
        alphabet_ptr_ = reinterpret_cast<const uint8_t*>(alphabet_owned_.data());
        alphabet_size_ = alphabet_size;
    } else {
        alphabet_owned_.clear();
        alphabet_ptr_ = nullptr;
        alphabet_size_ = 0;
    }
    return indices_.loadPacked(size, minimum, bit_width, words, word_count);
}

bool NativePackedCharArray::attachPackedView(
    const uint8_t* alphabet_bytes,
    size_t alphabet_size,
    int32_t size,
    int32_t minimum,
    int32_t bit_width,
    const uint8_t* words_bytes,
    size_t word_count
) {
    is_raw_ = false;
    raw_owned_.clear();
    alphabet_owned_.clear();
    alphabet_ptr_ = (alphabet_size > 0) ? alphabet_bytes : nullptr;
    alphabet_size_ = alphabet_size;
    return indices_.attachPackedView(size, minimum, bit_width, words_bytes, word_count);
}

bool NativePackedCharArray::loadRaw(const uint16_t* values, size_t size) {
    is_raw_ = true;
    alphabet_owned_.clear();
    alphabet_ptr_ = nullptr;
    alphabet_size_ = 0;
    if (values && size > 0) raw_owned_.assign(values, values + size);
    else raw_owned_.clear();
    return true;
}

// --- NativeSystemDictionary ---

NativeSystemDictionary::NativeSystemDictionary()
    : instance_id_(nextNativeInstanceId()) {}

NativeSystemDictionary::~NativeSystemDictionary() {
    releaseMmap();
}

uint16_t NativeSystemDictionary::hiraCharToKataU16(uint16_t ch) {
    return hiraCharToKata(ch);
}

bool NativeSystemDictionary::isTruncatedPos1924NoFragment(
    int16_t left_id,
    int16_t right_id,
    int32_t token_node_id,
    const uint16_t* yomi_ptr,
    int32_t yomi_len,
    std::vector<uint16_t>& scratch_buf
) const {
    if (left_id != 1924 || right_id != 1924 || token_node_id < 0 || yomi_len <= 0) {
        return false;
    }
    if (yomi_ptr[yomi_len - 1] != 0x306E) {
        return false;
    }
    tangoGetLetter(token_node_id, scratch_buf);
    return scratch_buf.size() == 2 && scratch_buf[1] == 0x306E;
}

void NativeSystemDictionary::releaseMmap() {
    if (mmap_addr_ != nullptr && mmap_len_ > 0) {
        munmap(mmap_addr_, mmap_len_);
    }
    mmap_addr_ = nullptr;
    mmap_len_ = 0;
}

bool NativeSystemDictionary::loadFromMappedPath(const char* path, int32_t target_kind) {
    if (!path || path[0] == '\0') return false;
    const int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st {};
    const bool stat_ok = (fstat(fd, &st) == 0 && st.st_size > 0);
    const bool ok = stat_ok && loadFromMappedFd(fd, 0, static_cast<int64_t>(st.st_size), target_kind);
    close(fd);
    return ok;
}

bool NativeSystemDictionary::loadFromMappedFd(int fd, int64_t offset, int64_t length, int32_t target_kind) {
    releaseMmap();
    if (fd < 0 || offset < 0 || length < 24) return false;
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size < 0) return false;
    const uint64_t file_sz = static_cast<uint64_t>(st.st_size);
    const uint64_t off_u64 = static_cast<uint64_t>(offset);
    const uint64_t len_u64 = static_cast<uint64_t>(length);
    if (off_u64 > file_sz || len_u64 > file_sz - off_u64) return false;

    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) page_size = 4096;
    const int64_t aligned_off = offset & ~(static_cast<int64_t>(page_size) - 1);
    if (static_cast<uint64_t>(aligned_off) > static_cast<uint64_t>(std::numeric_limits<off_t>::max())) return false;
    const uint64_t delta_u64 = static_cast<uint64_t>(offset - aligned_off);
    if (len_u64 > static_cast<uint64_t>(SIZE_MAX) - delta_u64) return false;
    const size_t delta = static_cast<size_t>(delta_u64);
    const size_t map_len = static_cast<size_t>(len_u64 + delta_u64);
    void* addr = mmap(nullptr, map_len, PROT_READ, MAP_SHARED, fd, static_cast<off_t>(aligned_off));
    if (addr == MAP_FAILED) return false;
    madvise(addr, map_len, MADV_RANDOM);
    mmap_addr_ = addr;
    mmap_len_ = map_len;

    const uint8_t* data = static_cast<const uint8_t*>(addr) + delta;
    if (!parseKds2Buffer(data, static_cast<size_t>(len_u64), target_kind)) {
        releaseMmap();
        return false;
    }
    finalizeIndex();
    return true;
}

bool NativeSystemDictionary::parseSectionBuffer(
    const uint8_t* sec,
    size_t sec_len,
    int32_t sec_flags,
    const uint8_t* pos_left_bytes,
    const uint8_t* pos_right_bytes,
    size_t pos_count,
    const int16_t* override_left_ids,
    const int16_t* override_right_ids,
    size_t override_pos_count
) {
    if (!sec || sec_len == 0) return false;
    if (override_left_ids && override_right_ids && override_pos_count > 0) {
        token_left_ids.copyFrom(override_left_ids, override_pos_count);
        token_right_ids.copyFrom(override_right_ids, override_pos_count);
    } else {
        if (!pos_left_bytes || !pos_right_bytes || pos_count == 0) return false;
        token_left_ids.attachView(pos_left_bytes, pos_count);
        token_right_ids.attachView(pos_right_bytes, pos_count);
    }

    size_t cur = 0;

    auto readI32 = [&](int32_t& out_val) -> bool {
        if (sec_len - cur < 4u) return false;
        out_val = detail::loadI32(sec + cur, 0);
        cur += 4u;
        return true;
    };
    auto align8 = [&]() -> bool {
        const size_t rem = cur & 7u;
        if (rem != 0) {
            const size_t pad = 8u - rem;
            if (sec_len - cur < pad) return false;
            cur += pad;
        }
        return true;
    };
    auto readSuccinct = [&](NativeSuccinctBitVector& dst) -> bool {
        int32_t wcount = 0, total_ones = 0, bcount = 0, pad4 = 0;
        if (!readI32(wcount) || !readI32(total_ones) || !readI32(bcount) || !readI32(pad4)) return false;
        if (wcount < 0 || bcount < 0 || wcount > (INT32_MAX / 64)) return false;
        const uint64_t wbytes64 = static_cast<uint64_t>(wcount) * 8ULL;
        const uint64_t bbytes64 = static_cast<uint64_t>(bcount) * 4ULL;
        if (wbytes64 + bbytes64 > static_cast<uint64_t>(sec_len - cur)) return false;
        const size_t wbytes = static_cast<size_t>(wbytes64);
        const size_t bbytes = static_cast<size_t>(bbytes64);
        const uint8_t* wptr = sec + cur;
        cur += wbytes;
        const uint8_t* bptr = sec + cur;
        cur += bbytes;
        if (!align8()) return false;
        const int32_t bit_len = wcount * 64;
        return dst.attachView(wptr, static_cast<size_t>(wcount), bit_len, bptr, static_cast<size_t>(bcount), total_ones);
    };
    auto readPackedInt = [&](NativePackedIntArray& dst) -> bool {
        int32_t sz = 0, min_v = 0, bw = 0, wcount = 0;
        if (!readI32(sz) || !readI32(min_v) || !readI32(bw) || !readI32(wcount)) return false;
        if (sz < 0 || wcount < 0) return false;
        const uint64_t wbytes64 = static_cast<uint64_t>(wcount) * 8ULL;
        if (wbytes64 > static_cast<uint64_t>(sec_len - cur)) return false;
        const size_t wbytes = static_cast<size_t>(wbytes64);
        const uint8_t* wptr = sec + cur;
        cur += wbytes;
        return dst.attachPackedView(sz, min_v, bw, wptr, static_cast<size_t>(wcount));
    };
    auto readPackedChar = [&](NativePackedCharArray& dst) -> bool {
        int32_t alen = 0, sz = 0, min_v = 0, bw = 0, wcount = 0, pad4 = 0;
        if (!readI32(alen) || !readI32(sz) || !readI32(min_v) || !readI32(bw) || !readI32(wcount) || !readI32(pad4)) return false;
        if (alen < 0 || sz < 0 || wcount < 0) return false;
        const uint64_t abytes64 = static_cast<uint64_t>(alen) * 2ULL;
        if (abytes64 > static_cast<uint64_t>(sec_len - cur)) return false;
        const uint8_t* aptr = sec + cur;
        cur += static_cast<size_t>(abytes64);
        if (!align8()) return false;
        const uint64_t wbytes64 = static_cast<uint64_t>(wcount) * 8ULL;
        if (wbytes64 > static_cast<uint64_t>(sec_len - cur)) return false;
        const uint8_t* wptr = sec + cur;
        cur += static_cast<size_t>(wbytes64);
        return dst.attachPackedView(aptr, static_cast<size_t>(alen), sz, min_v, bw, wptr, static_cast<size_t>(wcount));
    };
    auto readShortSpan = [&](NativeInt16Span& dst) -> bool {
        int32_t cnt = 0, pad4 = 0;
        if (!readI32(cnt) || !readI32(pad4)) return false;
        if (cnt < 0) return false;
        const uint64_t bytes64 = static_cast<uint64_t>(cnt) * 2ULL;
        if (bytes64 > static_cast<uint64_t>(sec_len - cur)) return false;
        const uint8_t* ptr = sec + cur;
        cur += static_cast<size_t>(bytes64);
        if (!align8()) return false;
        dst.attachView(ptr, static_cast<size_t>(cnt));
        return true;
    };

    if (!readSuccinct(tango_lbs)) return false;
    if (!readPackedChar(tango_labels)) return false;
    if (!readSuccinct(yomi_lbs)) return false;
    if (!readSuccinct(yomi_is_leaf)) return false;
    if (!readPackedChar(yomi_labels)) return false;

    identity_term_ids = (sec_flags & 1) != 0;
    sorted_yomi_siblings = (sec_flags & 2) != 0;
    if (identity_term_ids) {
        int32_t tcount = 0, pad4 = 0;
        if (!readI32(tcount) || !readI32(pad4) || tcount < 0) return false;
        identity_term_id_count = tcount;
    } else {
        identity_term_id_count = 0;
        if (!readPackedInt(yomi_term_ids)) return false;
    }

    if (!readSuccinct(token_bv)) return false;
    if (!readShortSpan(token_pos_indices)) return false;
    if (!readShortSpan(token_word_costs)) return false;
    if (!readPackedInt(token_node_ids)) return false;
    if (token_pos_indices.size() != token_word_costs.size() ||
        token_pos_indices.size() != static_cast<size_t>(token_node_ids.size())) {
        return false;
    }
    return cur == sec_len;
}

bool NativeSystemDictionary::parseKds2Buffer(const uint8_t* data, size_t total_len, int32_t target_kind) {
    if (!data || total_len < 24) return false;
    if (data[0] != 'K' || data[1] != 'D' || data[2] != 'S' || data[3] != '2') return false;

    const int32_t version = detail::loadI32(data, 1);
    const int32_t dict_count = detail::loadI32(data, 2);
    const int32_t pos_count = detail::loadI32(data, 3);
    const int32_t pos_left_off = detail::loadI32(data, 4);
    const int32_t pos_right_off = detail::loadI32(data, 5);
    if (version != 4 || dict_count <= 0 || pos_count <= 0) return false;

    const uint64_t pos_bytes64 = static_cast<uint64_t>(pos_count) * sizeof(int16_t);
    if (pos_left_off < 0 || static_cast<uint64_t>(pos_left_off) + pos_bytes64 > static_cast<uint64_t>(total_len)) return false;
    if (pos_right_off < 0 || static_cast<uint64_t>(pos_right_off) + pos_bytes64 > static_cast<uint64_t>(total_len)) return false;

    const uint64_t dir_end64 = 24ULL + static_cast<uint64_t>(dict_count) * 16ULL;
    if (dir_end64 > static_cast<uint64_t>(total_len)) return false;

    bool found = false;
    int32_t sec_flags = 0;
    size_t sec_off = 0;
    size_t sec_len = 0;
    for (int32_t i = 0; i < dict_count; ++i) {
        const uint8_t* entry = data + 24u + static_cast<size_t>(i) * 16u;
        const int32_t kind = detail::loadI32(entry, 0);
        if (kind == target_kind) {
            sec_flags = detail::loadI32(entry, 1);
            const int32_t off = detail::loadI32(entry, 2);
            const int32_t len = detail::loadI32(entry, 3);
            if (off < 0 || len <= 0 ||
                static_cast<uint64_t>(off) + static_cast<uint64_t>(len) > static_cast<uint64_t>(total_len)) {
                return false;
            }
            sec_off = static_cast<size_t>(off);
            sec_len = static_cast<size_t>(len);
            found = true;
            break;
        }
    }
    if (!found) return false;

    return parseSectionBuffer(
        data + sec_off,
        sec_len,
        sec_flags,
        data + static_cast<size_t>(pos_left_off),
        data + static_cast<size_t>(pos_right_off),
        static_cast<size_t>(pos_count)
    );
}

void NativeSystemDictionary::finalizeIndex() {
    std::fill_n(root_kana_lut_, kRootLutSize, -1);
    root_other_children_.clear();
    root_index_ready_ = false;
    int32_t cs = 0, ce = 0, fl = 0;
    if (!yomiChildrenRange(0, cs, ce, fl)) {
        root_index_ready_ = true;
        return;
    }
    for (int32_t child = cs, lidx = fl; child < ce; ++child, ++lidx) {
        const uint16_t ch = yomi_labels.get(lidx);
        if (ch >= kRootLutMin && ch <= kRootLutMax) {
            if (root_kana_lut_[ch - kRootLutMin] < 0) {
                root_kana_lut_[ch - kRootLutMin] = child;
            }
        } else {
            root_other_children_.emplace_back(ch, child);
        }
    }
    std::stable_sort(
        root_other_children_.begin(),
        root_other_children_.end(),
        [](const auto& a, const auto& b) { return a.first < b.first; }
    );
    root_index_ready_ = true;
}

int32_t NativeSystemDictionary::yomiTraverseRoot(uint16_t ch) const {
    if (ch >= kRootLutMin && ch <= kRootLutMax) {
        return root_kana_lut_[ch - kRootLutMin];
    }
    auto it = std::lower_bound(
        root_other_children_.begin(),
        root_other_children_.end(),
        ch,
        [](const auto& kv, uint16_t target) { return kv.first < target; }
    );
    if (it != root_other_children_.end() && it->first == ch) {
        return it->second;
    }
    return -1;
}

bool NativeSystemDictionary::yomiChildrenRange(
    int32_t pos,
    int32_t& child_start,
    int32_t& child_end,
    int32_t& first_label
) const {
    if (pos < 0) return false;
    const int32_t r = yomi_lbs.rank1(pos);
    const int32_t delim = yomi_lbs.select0(r);
    if (delim < 0) return false;
    const int32_t cs = delim + 1;
    if (cs <= pos || !yomi_lbs.getBit(cs)) return false;
    const int32_t fl = delim - r + 2;
    const int32_t max_label = yomi_labels.size();
    if (fl < 0 || fl >= max_label) return false;
    const int32_t end_delim = yomi_lbs.nextZero(cs + 1);
    int32_t ce = (end_delim >= 0) ? end_delim : yomi_lbs.size();
    const int32_t max_ce = cs + (max_label - fl);
    if (ce > max_ce) ce = max_ce;
    child_start = cs;
    child_end = ce;
    first_label = fl;
    return cs < ce;
}

int32_t NativeSystemDictionary::yomiTraverse(int32_t pos, uint16_t ch) const {
    if (pos == 0 && root_index_ready_) {
        return yomiTraverseRoot(ch);
    }
    int32_t cs = 0, ce = 0, fl = 0;
    if (!yomiChildrenRange(pos, cs, ce, fl)) return -1;
    const int32_t deg = ce - cs;
    if (sorted_yomi_siblings && deg > 12) {
        int32_t lo = 0;
        int32_t hi = deg - 1;
        while (lo <= hi) {
            const int32_t mid = (lo + hi) >> 1;
            const uint16_t mch = yomi_labels.get(fl + mid);
            if (mch == ch) return cs + mid;
            if (mch < ch) lo = mid + 1;
            else hi = mid - 1;
        }
        return -1;
    }
    for (int32_t child = cs, lidx = fl; child < ce; ++child, ++lidx) {
        if (yomi_labels.get(lidx) == ch) {
            return child;
        }
    }
    return -1;
}

int32_t NativeSystemDictionary::yomiGetTermId(int32_t node_index) const {
    if (node_index < 0 || node_index >= yomi_lbs.size() || !yomi_is_leaf.getBit(node_index)) {
        return -1;
    }
    const int32_t first_node_id = yomi_is_leaf.rank1(node_index) - 1;
    if (identity_term_ids) {
        return (first_node_id >= 0 && first_node_id < identity_term_id_count) ? (first_node_id + 1) : -1;
    }
    if (first_node_id < 0 || first_node_id >= yomi_term_ids.size()) return -1;
    return yomi_term_ids.get(first_node_id);
}

bool NativeSystemDictionary::getTokenRange(int32_t term_id, int32_t& start_rank, int32_t& end_rank) const {
    if (term_id < 1) return false;
    const int32_t total_tokens = static_cast<int32_t>(token_pos_indices.size());
    const int32_t start_sel0 = token_bv.select0(term_id);
    if (start_sel0 < 0) return false;
    start_rank = (start_sel0 + 1) - term_id;
    if (start_rank < 0 || start_rank >= total_tokens) return false;
    const int32_t end_sel0 = token_bv.nextZero(start_sel0 + 1);
    if (end_sel0 < 0) {
        end_rank = total_tokens;
    } else {
        end_rank = start_rank + (end_sel0 - start_sel0 - 1);
        if (end_rank > total_tokens) end_rank = total_tokens;
    }
    return start_rank < end_rank;
}

void NativeSystemDictionary::tangoGetLetter(int32_t token_node_id, std::vector<uint16_t>& out) const {
    out.clear();
    int32_t cur = token_node_id;
    const int32_t max_label = tango_labels.size();
    while (cur > 0) {
        const int32_t node_id = tango_lbs.rank1(cur);
        if (node_id < 0 || node_id >= max_label) break;
        if (node_id > 1) {
            out.push_back(tango_labels.get(node_id));
        }
        if (node_id == 0) break;
        const int32_t r0 = tango_lbs.rank0(cur);
        const int32_t next_cur = tango_lbs.select1(r0);
        if (next_cur <= 0 || next_cur >= cur) break;
        cur = next_cur;
    }
    std::reverse(out.begin(), out.end());
}

void NativeSystemDictionary::searchSystemGraph(
    const SystemGraphSearchInput& in,
    SystemGraphSearchOutput& out
) const {
    thread_local SearchScratch scratch;
    struct SearchScratchShrinkGuard {
        SearchScratch& s;
        ~SearchScratchShrinkGuard() { s.shrinkIfOversized(); }
    } shrink_guard{scratch};
    out.found_at_start.assign(static_cast<size_t>(in.input_len), 0);
    out.nodes.clear();
    out.utf16_buf.clear();
    if (in.out_end_typo_frontiers) {
        in.out_end_typo_frontiers->clear();
    }
    if (in.input_len <= 0 || !in.input_utf16) return;

    const int32_t total_tokens = static_cast<int32_t>(token_pos_indices.size());
    const size_t max_pos_table = std::min(token_left_ids.size(), token_right_ids.size());

    auto isTruncatedPos1924 = [&](
        int16_t left_id,
        int16_t right_id,
        int32_t token_node_id,
        const uint16_t* yomi_ptr,
        int32_t yomi_len
    ) -> bool {
        if (!in.filter_pos_1924) return false;
        return this->isTruncatedPos1924NoFragment(left_id, right_id, token_node_id, yomi_ptr, yomi_len, scratch.tango_tmp);
    };

    auto appendYomiAndTango = [&](
        int32_t kind,
        int32_t s_pos,
        int32_t end_index,
        int16_t pos_idx,
        int32_t cost,
        int32_t token_node_id,
        const uint16_t* yomi_ptr,
        int32_t yomi_len,
        int32_t yomi_off_cached
    ) {
        if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos_table) return;
        const int16_t left_id = token_left_ids[static_cast<size_t>(pos_idx)];
        const int16_t right_id = token_right_ids[static_cast<size_t>(pos_idx)];
        if (isTruncatedPos1924(left_id, right_id, token_node_id, yomi_ptr, yomi_len)) {
            return;
        }
        const int32_t yomi_off = (yomi_off_cached >= 0) ? yomi_off_cached : static_cast<int32_t>(out.utf16_buf.size());
        if (yomi_off_cached < 0) {
            out.utf16_buf.insert(out.utf16_buf.end(), yomi_ptr, yomi_ptr + yomi_len);
        }
        int32_t tango_off = 0;
        int32_t tango_len = 0;
        if (!in.typo_only) {
            if (token_node_id == -2) {
                tango_off = yomi_off;
                tango_len = yomi_len;
            } else if (token_node_id == -1) {
                tango_off = static_cast<int32_t>(out.utf16_buf.size());
                tango_len = yomi_len;
                out.utf16_buf.reserve(out.utf16_buf.size() + static_cast<size_t>(yomi_len));
                for (int32_t k = 0; k < yomi_len; ++k) {
                    out.utf16_buf.push_back(hiraCharToKata(yomi_ptr[k]));
                }
            } else {
                tangoGetLetter(token_node_id, scratch.tango_tmp);
                tango_off = static_cast<int32_t>(out.utf16_buf.size());
                tango_len = static_cast<int32_t>(scratch.tango_tmp.size());
                out.utf16_buf.insert(out.utf16_buf.end(), scratch.tango_tmp.begin(), scratch.tango_tmp.end());
            }
        }
        out.nodes.push_back(SystemGraphNodeRecord{
            kind,
            s_pos,
            end_index,
            left_id,
            right_id,
            cost,
            tango_off,
            tango_len,
            yomi_off,
            yomi_len,
            token_node_id,
        });
    };

    auto getTokenRange = [&](int32_t term_id, int32_t& start_rank, int32_t& end_rank) -> bool {
        if (term_id < 1) return false;
        const int32_t start_sel0 = token_bv.select0(term_id);
        if (start_sel0 < 0) return false;
        start_rank = (start_sel0 + 1) - term_id;
    if (start_rank < 0 || start_rank >= total_tokens) return false;
        const int32_t end_sel0 = token_bv.nextZero(start_sel0 + 1);
        if (end_sel0 < 0) {
            end_rank = total_tokens;
        } else {
            end_rank = start_rank + (end_sel0 - start_sel0 - 1);
            if (end_rank > total_tokens) end_rank = total_tokens;
        }
        return start_rank < end_rank;
    };

    int32_t top_scratch[12];
    auto emitLowestCostTokens = [&](
        int32_t term_id,
        int32_t max_k,
        int32_t kind,
        int32_t s_pos,
        int32_t end_index,
        int32_t cost_offset,
        const uint16_t* yomi_ptr,
        int32_t yomi_len
    ) {
        int32_t start_r = 0;
        int32_t end_r = 0;
        if (!getTokenRange(term_id, start_r, end_r)) return;
        int32_t selected = 0;
        for (int32_t ti = start_r; ti < end_r; ++ti) {
            const int16_t pos_idx = token_pos_indices[static_cast<size_t>(ti)];
            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos_table) continue;
            const int16_t left_id = token_left_ids[static_cast<size_t>(pos_idx)];
            const int16_t right_id = token_right_ids[static_cast<size_t>(pos_idx)];
            if (isTruncatedPos1924(left_id, right_id, token_node_ids.get(ti), yomi_ptr, yomi_len)) {
                continue;
            }
            const int16_t wc = token_word_costs[static_cast<size_t>(ti)];
            int32_t ins = selected;
            while (ins > 0 && wc < token_word_costs[static_cast<size_t>(top_scratch[ins - 1])]) {
                if (ins < max_k) top_scratch[ins] = top_scratch[ins - 1];
                --ins;
            }
            if (ins < max_k) {
                top_scratch[ins] = ti;
                if (selected < max_k) ++selected;
            }
        }
        const int32_t yomi_off = static_cast<int32_t>(out.utf16_buf.size());
        out.utf16_buf.insert(out.utf16_buf.end(), yomi_ptr, yomi_ptr + yomi_len);
        for (int32_t k = 0; k < selected; ++k) {
            const int32_t ti = top_scratch[k];
            const int16_t pos_idx = token_pos_indices[static_cast<size_t>(ti)];
            const int32_t wc = static_cast<int32_t>(token_word_costs[static_cast<size_t>(ti)]);
            const int32_t tnid = token_node_ids.get(ti);
            appendYomiAndTango(kind, s_pos, end_index, pos_idx, wc + cost_offset, tnid, yomi_ptr, yomi_len, yomi_off);
        }
    };

    const int32_t max_slip_base = std::max(kDefaultMaxTypoPenalty, kDefaultMaxSlipPenalty);
    const int32_t max_slip_spatial = std::max(max_slip_base, kDefaultMaxSlipPenaltySpatial);
    const int32_t max_omissions_cap = in.enable_omission ? kMaxLongWordOmissions : 0;

    for (int32_t i = 0; i < in.input_len; ++i) {
        // --- 1. Exact System Dictionary Search ---
        if (!in.typo_only) {
            int32_t cur_node = 0;
            for (int32_t idx = i; idx < in.input_len; ++idx) {
                cur_node = yomiTraverse(cur_node, in.input_utf16[idx]);
                if (cur_node < 0) break;
                if (yomi_is_leaf.getBit(cur_node)) {
                    const int32_t end_index = idx + 1;
                    if (end_index <= in.reusable_prefix_len) continue;
                    out.found_at_start[static_cast<size_t>(i)] = 1;
                    const int32_t term_id = yomiGetTermId(cur_node);
                    int32_t sr = 0, er = 0;
                    if (getTokenRange(term_id, sr, er)) {
                        const uint16_t* yomi_ptr = in.input_utf16 + i;
                        const int32_t yomi_len = end_index - i;
                        const int32_t yomi_off = static_cast<int32_t>(out.utf16_buf.size());
                        out.utf16_buf.insert(out.utf16_buf.end(), yomi_ptr, yomi_ptr + yomi_len);
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = token_pos_indices[static_cast<size_t>(ti)];
                            const int32_t wc = static_cast<int32_t>(token_word_costs[static_cast<size_t>(ti)]);
                            const int32_t tnid = token_node_ids.get(ti);
                            appendYomiAndTango(0, i, end_index, pos_idx, wc, tnid, yomi_ptr, yomi_len, yomi_off);
                        }
                    }
                }
            }
        }

        // --- 2. Flick Typo Correction Search ---
        const int32_t rem_len = in.input_len - i;
        if (in.enable_typo &&
            (in.reusable_prefix_len < 0 || i + in.max_typo_len > in.reusable_prefix_len) &&
            (rem_len >= 2 || (in.input_len >= 5 && rem_len == 1)) &&
            in.typo_cand_offsets && in.typo_cand_ch && in.typo_cand_packed) {
            scratch.typo_cur.clear();
            scratch.typo_hits.clear();
            TypoState root{};
            root.node_index = 0;
            root.omission_count = 0;
            root.slip_penalty = 0;
            root.depth = 0;
            root.has_spatial_support = false;
            scratch.typo_cur.push_back(root);

            const int32_t end_excl = std::min(in.input_len, i + in.max_typo_len);
            for (int32_t pos = i; pos < end_excl; ++pos) {
                if (scratch.typo_cur.empty()) break;
                const int32_t c_start = in.typo_cand_offsets[pos];
                const int32_t c_end = in.typo_cand_offsets[pos + 1];

                scratch.typo_next.clear();
                scratch.node_to_next_idx.clear();

                for (const TypoState& st : scratch.typo_cur) {
                    if (st.depth >= in.max_typo_len) continue;
                    const int32_t next_depth = st.depth + 1;
                    if (st.node_index == 0 && root_index_ready_) {
                        for (int32_t ci = c_start; ci < c_end; ++ci) {
                            const int32_t packed = in.typo_cand_packed[ci];
                            const int32_t d_om = (packed >> 16) & 0xFFFF;
                            const int32_t d_slip = (packed >> 1) & 0x7FFF;
                            const bool c_spatial = (packed & 1) != 0;

                            const int32_t next_om = st.omission_count + d_om;
                            if (next_om > max_omissions_cap) continue;
                            const int32_t next_slip = st.slip_penalty + d_slip;
                            const bool next_spatial = st.has_spatial_support || c_spatial;
                            const int32_t slip_cap = next_spatial ? max_slip_spatial : max_slip_base;
                            if (next_slip > slip_cap) continue;

                            const uint16_t cch = in.typo_cand_ch[ci];
                            const int32_t child = yomiTraverseRoot(cch);
                            if (child < 0) continue;

                            TypoState cand{};
                            cand.node_index = child;
                            cand.omission_count = next_om;
                            cand.slip_penalty = next_slip;
                            cand.depth = next_depth;
                            cand.has_spatial_support = next_spatial;
                            cand.yomi[0] = cch;

                            const int32_t new_idx = static_cast<int32_t>(scratch.typo_next.size());
                            const int32_t existing_idx = scratch.node_to_next_idx.findOrInsert(child, new_idx);
                            if (existing_idx < 0) {
                                scratch.typo_next.push_back(cand);
                            } else {
                                TypoState& existing = scratch.typo_next[static_cast<size_t>(existing_idx)];
                                const int32_t cr = cand.rankKey();
                                const int32_t er = existing.rankKey();
                                if (cr < er || (cr == er && cand.slip_penalty < existing.slip_penalty)) {
                                    existing = cand;
                                }
                            }
                        }
                        continue;
                    }

                    int32_t cs = 0, ce = 0, fl = 0;
                    if (!yomiChildrenRange(st.node_index, cs, ce, fl)) continue;
                    const int32_t deg = ce - cs;
                    uint16_t stack_chars[64];
                    uint16_t* child_chars = stack_chars;
                    if (deg > 64) {
                        scratch.child_chars_overflow.resize(static_cast<size_t>(deg));
                        child_chars = scratch.child_chars_overflow.data();
                    }
                    for (int32_t k = 0; k < deg; ++k) {
                        child_chars[k] = yomi_labels.get(fl + k);
                    }

                    for (int32_t ci = c_start; ci < c_end; ++ci) {
                        const int32_t packed = in.typo_cand_packed[ci];
                        const int32_t d_om = (packed >> 16) & 0xFFFF;
                        const int32_t d_slip = (packed >> 1) & 0x7FFF;
                        const bool c_spatial = (packed & 1) != 0;

                        const int32_t next_om = st.omission_count + d_om;
                        if (next_om > max_omissions_cap) continue;
                        const int32_t next_slip = st.slip_penalty + d_slip;
                        const bool next_spatial = st.has_spatial_support || c_spatial;
                        const int32_t slip_cap = next_spatial ? max_slip_spatial : max_slip_base;
                        if (next_slip > slip_cap) continue;

                        const uint16_t cch = in.typo_cand_ch[ci];
                        int32_t child = -1;
                        for (int32_t k = 0; k < deg; ++k) {
                            if (child_chars[k] == cch) {
                                child = cs + k;
                                break;
                            }
                        }
                        if (child < 0) continue;

                        TypoState cand{};
                        cand.node_index = child;
                        cand.omission_count = next_om;
                        cand.slip_penalty = next_slip;
                        cand.depth = next_depth;
                        cand.has_spatial_support = next_spatial;
                        if (st.depth > 0) {
                            std::memcpy(cand.yomi, st.yomi, static_cast<size_t>(st.depth) * sizeof(uint16_t));
                        }
                        cand.yomi[st.depth] = cch;

                        const int32_t new_idx = static_cast<int32_t>(scratch.typo_next.size());
                        const int32_t existing_idx = scratch.node_to_next_idx.findOrInsert(child, new_idx);
                        if (existing_idx < 0) {
                            scratch.typo_next.push_back(cand);
                        } else {
                            TypoState& existing = scratch.typo_next[static_cast<size_t>(existing_idx)];
                            const int32_t cr = cand.rankKey();
                            const int32_t er = existing.rankKey();
                            if (cr < er || (cr == er && cand.slip_penalty < existing.slip_penalty)) {
                                existing = cand;
                            }
                        }
                    }
                }

                if (scratch.typo_next.empty()) break;

                const int32_t end_index = pos + 1;
                if (end_index > in.reusable_prefix_len) {
                    scratch.typo_leaves.clear();
                    for (const TypoState& st : scratch.typo_next) {
                        if ((st.omission_count == 0 && st.slip_penalty == 0) || !yomi_is_leaf.getBit(st.node_index)) {
                            continue;
                        }
                        if (isLeafAllowedByDualBudget(st, in.allow_single_char_grammar, max_slip_base, max_slip_spatial)) {
                            scratch.typo_leaves.push_back(st);
                        }
                    }
                    if (!scratch.typo_leaves.empty()) {
                        std::sort(
                            scratch.typo_leaves.begin(),
                            scratch.typo_leaves.end(),
                            [](const TypoState& a, const TypoState& b) {
                                const int32_t ar = a.rankKey();
                                const int32_t br = b.rankKey();
                                if (ar != br) return ar < br;
                                if (a.slip_penalty != b.slip_penalty) return a.slip_penalty < b.slip_penalty;
                                return yomiLess(a.yomi, a.depth, b.yomi, b.depth);
                            }
                        );
                        const int32_t limit = std::min<int32_t>(static_cast<int32_t>(scratch.typo_leaves.size()), in.max_typo_results);
                        for (int32_t li = 0; li < limit; ++li) {
                            const TypoState& leaf = scratch.typo_leaves[static_cast<size_t>(li)];
                            TypoHit hit{};
                            hit.node_index = leaf.node_index;
                            hit.penalty_used = leaf.rankKey();
                            hit.omission_count = leaf.omission_count;
                            hit.slip_penalty = leaf.slip_penalty;
                            hit.yomi_len = leaf.depth;
                            std::memcpy(hit.yomi, leaf.yomi, static_cast<size_t>(leaf.depth) * sizeof(uint16_t));
                            scratch.typo_hits.push_back(hit);
                        }
                    }
                }

                if (static_cast<int32_t>(scratch.typo_next.size()) > kMaxTypoStatesPerDepth) {
                    std::sort(
                        scratch.typo_next.begin(),
                        scratch.typo_next.end(),
                        [](const TypoState& a, const TypoState& b) {
                            const int32_t ar = a.rankKey();
                            const int32_t br = b.rankKey();
                            if (ar != br) return ar < br;
                            if (a.slip_penalty != b.slip_penalty) return a.slip_penalty < b.slip_penalty;
                            return a.node_index < b.node_index;
                        }
                    );
                    scratch.typo_next.resize(static_cast<size_t>(kMaxTypoStatesPerDepth));
                }
                scratch.typo_cur.swap(scratch.typo_next);
                if (in.out_end_typo_frontiers &&
                    pos == in.input_len - 1 &&
                    (in.input_len - i) < in.max_typo_len &&
                    !scratch.typo_cur.empty()) {
                    for (const TypoState& st : scratch.typo_cur) {
                        TypoFrontierEntry fe{};
                        fe.s_pos = i;
                        fe.node_index = st.node_index;
                        fe.omission_count = static_cast<int16_t>(st.omission_count);
                        fe.slip_penalty = static_cast<int16_t>(st.slip_penalty);
                        fe.depth = static_cast<int16_t>(st.depth);
                        fe.has_spatial_support = st.has_spatial_support ? 1u : 0u;
                        fe.pad0 = 0u;
                        if (st.depth > 0) {
                            std::memcpy(fe.yomi, st.yomi, static_cast<size_t>(st.depth) * sizeof(uint16_t));
                        }
                        in.out_end_typo_frontiers->push_back(fe);
                    }
                }
            }

            if (!scratch.typo_hits.empty()) {
                out.found_at_start[static_cast<size_t>(i)] = 1;
                if (in.reusable_prefix_len < 0) {
                    std::sort(
                        scratch.typo_hits.begin(),
                        scratch.typo_hits.end(),
                        [](const TypoHit& a, const TypoHit& b) {
                            if (a.penalty_used != b.penalty_used) return a.penalty_used < b.penalty_used;
                            if (a.yomi_len != b.yomi_len) return a.yomi_len > b.yomi_len;
                            return yomiLess(a.yomi, a.yomi_len, b.yomi, b.yomi_len);
                        }
                    );
                }
                for (const TypoHit& hit : scratch.typo_hits) {
                    if (hit.penalty_used == 0) continue;
                    if (hit.slip_penalty == 0 && in.enable_omission) continue;
                    if (hit.node_index <= 0) continue;
                    const int32_t term_id = yomiGetTermId(hit.node_index);
                    const int32_t end_index = i + hit.yomi_len;
                    if (end_index <= in.reusable_prefix_len) continue;
                    const int32_t penalty = computeScaledTypoPenalty(
                        in.typo_offset_score,
                        in.omission_offset_score,
                        hit.omission_count,
                        hit.slip_penalty,
                        hit.yomi_len
                    );
                    emitLowestCostTokens(term_id, 8, 1, i, end_index, penalty, hit.yomi, hit.yomi_len);
                }
            }
        }

        // --- 3. Omission Search ---
        if (!in.typo_only && in.enable_omission && (!in.omission_skip_flags || in.omission_skip_flags[i] == 0)) {
            scratch.om_cur.clear();
            scratch.om_yomi_pool.clear();
            scratch.om_hits.clear();
            scratch.om_seen_keys.clear();

            scratch.om_cur.push_back(OmissionState{0, false, 0, 0});
            uint16_t vars[3];
            for (int32_t pos = i; pos < in.input_len; ++pos) {
                if (scratch.om_cur.empty()) break;
                const uint16_t ch = in.input_utf16[pos];
                const int32_t vcount = charVariations(ch, vars);
                scratch.om_next.clear();

                for (const OmissionState& st : scratch.om_cur) {
                    if (st.node_index == 0 && root_index_ready_) {
                        for (int32_t vi = 0; vi < vcount; ++vi) {
                            const uint16_t vch = vars[vi];
                            const int32_t child = yomiTraverseRoot(vch);
                            if (child < 0) continue;
                            const int32_t new_off = static_cast<int32_t>(scratch.om_yomi_pool.size());
                            scratch.om_yomi_pool.push_back(vch);
                            scratch.om_next.push_back(OmissionState{
                                child,
                                st.omission_occurred || (vch != ch),
                                new_off,
                                1,
                            });
                        }
                        continue;
                    }
                    int32_t cs = 0, ce = 0, fl = 0;
                    if (!yomiChildrenRange(st.node_index, cs, ce, fl)) continue;
                    const int32_t deg = ce - cs;
                    if (vcount == 1) {
                        const uint16_t vch = vars[0];
                        int32_t child = -1;
                        for (int32_t k = 0; k < deg; ++k) {
                            if (yomi_labels.get(fl + k) == vch) {
                                child = cs + k;
                                break;
                            }
                        }
                        if (child < 0) continue;
                        const int32_t new_off = static_cast<int32_t>(scratch.om_yomi_pool.size());
                        scratch.om_yomi_pool.resize(static_cast<size_t>(new_off + st.yomi_len + 1));
                        if (st.yomi_len > 0) {
                            std::memcpy(
                                scratch.om_yomi_pool.data() + new_off,
                                scratch.om_yomi_pool.data() + st.yomi_off,
                                static_cast<size_t>(st.yomi_len) * sizeof(uint16_t)
                            );
                        }
                        scratch.om_yomi_pool[static_cast<size_t>(new_off + st.yomi_len)] = vch;
                        scratch.om_next.push_back(OmissionState{
                            child,
                            st.omission_occurred,
                            new_off,
                            st.yomi_len + 1,
                        });
                        continue;
                    }
                    int32_t matched_child[3] = {-1, -1, -1};
                    int32_t found_cnt = 0;
                    for (int32_t k = 0; k < deg; ++k) {
                        const uint16_t lbl = yomi_labels.get(fl + k);
                        for (int32_t vi = 0; vi < vcount; ++vi) {
                            if (matched_child[vi] < 0 && lbl == vars[vi]) {
                                matched_child[vi] = cs + k;
                                ++found_cnt;
                            }
                        }
                        if (found_cnt == vcount) break;
                    }
                    for (int32_t vi = 0; vi < vcount; ++vi) {
                        const int32_t child = matched_child[vi];
                        if (child < 0) continue;
                        const uint16_t vch = vars[vi];
                        const int32_t new_off = static_cast<int32_t>(scratch.om_yomi_pool.size());
                        scratch.om_yomi_pool.resize(static_cast<size_t>(new_off + st.yomi_len + 1));
                        if (st.yomi_len > 0) {
                            std::memcpy(
                                scratch.om_yomi_pool.data() + new_off,
                                scratch.om_yomi_pool.data() + st.yomi_off,
                                static_cast<size_t>(st.yomi_len) * sizeof(uint16_t)
                            );
                        }
                        scratch.om_yomi_pool[static_cast<size_t>(new_off + st.yomi_len)] = vch;
                        scratch.om_next.push_back(OmissionState{
                            child,
                            st.omission_occurred || (vch != ch),
                            new_off,
                            st.yomi_len + 1,
                        });
                    }
                }
                if (scratch.om_next.empty()) break;
                const int32_t end_index = pos + 1;
                if (end_index > in.reusable_prefix_len) {
                    for (const OmissionState& st : scratch.om_next) {
                        if (!yomi_is_leaf.getBit(st.node_index)) continue;
                        out.found_at_start[static_cast<size_t>(i)] = 1;
                        if (!st.omission_occurred) continue;
                        const uint64_t key = hashU16SpanWithFlag(
                            scratch.om_yomi_pool.data() + st.yomi_off,
                            st.yomi_len,
                            true
                        );
                        if (scratch.om_seen_keys.insert(key).second) {
                            scratch.om_hits.push_back(st);
                        }
                    }
                }
                scratch.om_cur.swap(scratch.om_next);
            }

            for (const OmissionState& hit : scratch.om_hits) {
                if (hit.node_index <= 0) continue;
                const int32_t term_id = yomiGetTermId(hit.node_index);
                const int32_t end_index = i + hit.yomi_len;
                if (end_index <= in.reusable_prefix_len) continue;
                emitLowestCostTokens(
                    term_id,
                    12,
                    2,
                    i,
                    end_index,
                    in.omission_offset_score,
                    scratch.om_yomi_pool.data() + hit.yomi_off,
                    hit.yomi_len
                );
            }
        }
    }
}

void NativeSystemDictionary::advanceTypoFrontiersOneStep(
    int32_t cidx,
    const int32_t* typo_cand_offsets,
    const uint16_t* typo_cand_ch,
    const int32_t* typo_cand_packed,
    bool enable_omission,
    bool filter_pos_1924,
    int32_t typo_offset_score,
    int32_t omission_offset_score,
    int32_t max_typo_results,
    int32_t max_typo_len,
    std::vector<TypoFrontierEntry>& frontier_pool,
    int32_t prev_begin,
    int32_t prev_end,
    SystemGraphSearchOutput& out
) const {
    if (cidx < 0 || !typo_cand_offsets || !typo_cand_ch || !typo_cand_packed) return;
    thread_local SearchScratch scratch;
    struct SearchScratchShrinkGuard {
        SearchScratch& s;
        ~SearchScratchShrinkGuard() { s.shrinkIfOversized(); }
    } shrink_guard{scratch};

    const int32_t total_tokens = static_cast<int32_t>(token_pos_indices.size());
    const size_t max_pos_table = std::min(token_left_ids.size(), token_right_ids.size());
    const int32_t max_slip_base = std::max(kDefaultMaxTypoPenalty, kDefaultMaxSlipPenalty);
    const int32_t max_slip_spatial = std::max(max_slip_base, kDefaultMaxSlipPenaltySpatial);
    const int32_t max_omissions_cap = enable_omission ? kMaxLongWordOmissions : 0;
    const int32_t end_index = cidx + 1;
    const bool allow_single_char_grammar = (end_index >= 4);
    const int32_t c_start = typo_cand_offsets[cidx];
    const int32_t c_end = typo_cand_offsets[cidx + 1];
    if (c_start >= c_end) return;

    int32_t top_scratch[12];
    auto emitLowestCostTokens = [&](
        int32_t term_id,
        int32_t s_pos,
        int32_t cost_offset,
        const uint16_t* yomi_ptr,
        int32_t yomi_len
    ) {
        if (term_id < 1) return;
        const int32_t start_sel0 = token_bv.select0(term_id);
        if (start_sel0 < 0) return;
        const int32_t start_r = (start_sel0 + 1) - term_id;
        const int32_t end_sel0 = token_bv.nextZero(start_sel0 + 1);
        int32_t end_r = (end_sel0 < 0) ? total_tokens : (start_r + (end_sel0 - start_sel0 - 1));
        if (end_r > total_tokens) end_r = total_tokens;
        if (start_r >= end_r) return;

        int32_t selected = 0;
        for (int32_t ti = start_r; ti < end_r; ++ti) {
            const int16_t pos_idx = token_pos_indices[static_cast<size_t>(ti)];
            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos_table) continue;
            const int16_t left_id = token_left_ids[static_cast<size_t>(pos_idx)];
            const int16_t right_id = token_right_ids[static_cast<size_t>(pos_idx)];
            if (filter_pos_1924 &&
                this->isTruncatedPos1924NoFragment(left_id, right_id, token_node_ids.get(ti), yomi_ptr, yomi_len, scratch.tango_tmp)) {
                continue;
            }
            const int16_t wc = token_word_costs[static_cast<size_t>(ti)];
            int32_t ins = selected;
            while (ins > 0 && wc < token_word_costs[static_cast<size_t>(top_scratch[ins - 1])]) {
                if (ins < 8) top_scratch[ins] = top_scratch[ins - 1];
                --ins;
            }
            if (ins < 8) {
                top_scratch[ins] = ti;
                if (selected < 8) ++selected;
            }
        }
        if (selected <= 0) return;
        const int32_t yomi_off = static_cast<int32_t>(out.utf16_buf.size());
        out.utf16_buf.insert(out.utf16_buf.end(), yomi_ptr, yomi_ptr + yomi_len);
        for (int32_t k = 0; k < selected; ++k) {
            const int32_t ti = top_scratch[k];
            const int16_t pos_idx = token_pos_indices[static_cast<size_t>(ti)];
            const int16_t left_id = token_left_ids[static_cast<size_t>(pos_idx)];
            const int16_t right_id = token_right_ids[static_cast<size_t>(pos_idx)];
            const int32_t wc = static_cast<int32_t>(token_word_costs[static_cast<size_t>(ti)]);
            const int32_t tnid = token_node_ids.get(ti);
            out.nodes.push_back(SystemGraphNodeRecord{
                1,
                s_pos,
                end_index,
                left_id,
                right_id,
                wc + cost_offset,
                0,
                0,
                yomi_off,
                yomi_len,
                tnid,
            });
        }
    };

    auto processCurGroup = [&](int32_t s_pos) {
        scratch.typo_next.clear();
        scratch.node_to_next_idx.clear();

        for (const TypoState& st : scratch.typo_cur) {
            if (st.depth >= max_typo_len) continue;
            const int32_t next_depth = st.depth + 1;
            if (st.node_index == 0 && root_index_ready_) {
                for (int32_t ci = c_start; ci < c_end; ++ci) {
                    const int32_t packed = typo_cand_packed[ci];
                    const int32_t d_om = (packed >> 16) & 0xFFFF;
                    const int32_t d_slip = (packed >> 1) & 0x7FFF;
                    const bool c_spatial = (packed & 1) != 0;

                    const int32_t next_om = st.omission_count + d_om;
                    if (next_om > max_omissions_cap) continue;
                    const int32_t next_slip = st.slip_penalty + d_slip;
                    const bool next_spatial = st.has_spatial_support || c_spatial;
                    const int32_t slip_cap = next_spatial ? max_slip_spatial : max_slip_base;
                    if (next_slip > slip_cap) continue;

                    const uint16_t cch = typo_cand_ch[ci];
                    const int32_t child = yomiTraverseRoot(cch);
                    if (child < 0) continue;

                    TypoState cand{};
                    cand.node_index = child;
                    cand.omission_count = next_om;
                    cand.slip_penalty = next_slip;
                    cand.depth = next_depth;
                    cand.has_spatial_support = next_spatial;
                    cand.yomi[0] = cch;

                    const int32_t new_idx = static_cast<int32_t>(scratch.typo_next.size());
                    const int32_t existing_idx = scratch.node_to_next_idx.findOrInsert(child, new_idx);
                    if (existing_idx < 0) {
                        scratch.typo_next.push_back(cand);
                    } else {
                        TypoState& existing = scratch.typo_next[static_cast<size_t>(existing_idx)];
                        const int32_t cr = cand.rankKey();
                        const int32_t er = existing.rankKey();
                        if (cr < er || (cr == er && cand.slip_penalty < existing.slip_penalty)) {
                            existing = cand;
                        }
                    }
                }
                continue;
            }

            int32_t cs = 0, ce = 0, fl = 0;
            if (!yomiChildrenRange(st.node_index, cs, ce, fl)) continue;
            const int32_t deg = ce - cs;
            uint16_t stack_chars[64];
            uint16_t* child_chars = stack_chars;
            if (deg > 64) {
                scratch.child_chars_overflow.resize(static_cast<size_t>(deg));
                child_chars = scratch.child_chars_overflow.data();
            }
            for (int32_t k = 0; k < deg; ++k) {
                child_chars[k] = yomi_labels.get(fl + k);
            }

            for (int32_t ci = c_start; ci < c_end; ++ci) {
                const int32_t packed = typo_cand_packed[ci];
                const int32_t d_om = (packed >> 16) & 0xFFFF;
                const int32_t d_slip = (packed >> 1) & 0x7FFF;
                const bool c_spatial = (packed & 1) != 0;

                const int32_t next_om = st.omission_count + d_om;
                if (next_om > max_omissions_cap) continue;
                const int32_t next_slip = st.slip_penalty + d_slip;
                const bool next_spatial = st.has_spatial_support || c_spatial;
                const int32_t slip_cap = next_spatial ? max_slip_spatial : max_slip_base;
                if (next_slip > slip_cap) continue;

                const uint16_t cch = typo_cand_ch[ci];
                int32_t child = -1;
                for (int32_t k = 0; k < deg; ++k) {
                    if (child_chars[k] == cch) {
                        child = cs + k;
                        break;
                    }
                }
                if (child < 0) continue;

                TypoState cand{};
                cand.node_index = child;
                cand.omission_count = next_om;
                cand.slip_penalty = next_slip;
                cand.depth = next_depth;
                cand.has_spatial_support = next_spatial;
                if (st.depth > 0) {
                    std::memcpy(cand.yomi, st.yomi, static_cast<size_t>(st.depth) * sizeof(uint16_t));
                }
                cand.yomi[st.depth] = cch;

                const int32_t new_idx = static_cast<int32_t>(scratch.typo_next.size());
                const int32_t existing_idx = scratch.node_to_next_idx.findOrInsert(child, new_idx);
                if (existing_idx < 0) {
                    scratch.typo_next.push_back(cand);
                } else {
                    TypoState& existing = scratch.typo_next[static_cast<size_t>(existing_idx)];
                    const int32_t cr = cand.rankKey();
                    const int32_t er = existing.rankKey();
                    if (cr < er || (cr == er && cand.slip_penalty < existing.slip_penalty)) {
                        existing = cand;
                    }
                }
            }
        }

        if (scratch.typo_next.empty()) return;

        scratch.typo_leaves.clear();
        for (const TypoState& st : scratch.typo_next) {
            if ((st.omission_count == 0 && st.slip_penalty == 0) || !yomi_is_leaf.getBit(st.node_index)) {
                continue;
            }
            if (isLeafAllowedByDualBudget(st, allow_single_char_grammar, max_slip_base, max_slip_spatial)) {
                scratch.typo_leaves.push_back(st);
            }
        }
        if (!scratch.typo_leaves.empty()) {
            std::sort(
                scratch.typo_leaves.begin(),
                scratch.typo_leaves.end(),
                [](const TypoState& a, const TypoState& b) {
                    const int32_t ar = a.rankKey();
                    const int32_t br = b.rankKey();
                    if (ar != br) return ar < br;
                    if (a.slip_penalty != b.slip_penalty) return a.slip_penalty < b.slip_penalty;
                    return yomiLess(a.yomi, a.depth, b.yomi, b.depth);
                }
            );
            const int32_t limit = std::min<int32_t>(static_cast<int32_t>(scratch.typo_leaves.size()), max_typo_results);
            for (int32_t li = 0; li < limit; ++li) {
                const TypoState& leaf = scratch.typo_leaves[static_cast<size_t>(li)];
                const int32_t pen_used = leaf.rankKey();
                if (pen_used == 0) continue;
                if (leaf.slip_penalty == 0 && enable_omission) continue;
                if (leaf.node_index <= 0) continue;
                const int32_t term_id = yomiGetTermId(leaf.node_index);
                const int32_t penalty = computeScaledTypoPenalty(
                    typo_offset_score,
                    omission_offset_score,
                    leaf.omission_count,
                    leaf.slip_penalty,
                    leaf.depth
                );
                emitLowestCostTokens(term_id, s_pos, penalty, leaf.yomi, leaf.depth);
            }
        }

        if (static_cast<int32_t>(scratch.typo_next.size()) > kMaxTypoStatesPerDepth) {
            std::sort(
                scratch.typo_next.begin(),
                scratch.typo_next.end(),
                [](const TypoState& a, const TypoState& b) {
                    const int32_t ar = a.rankKey();
                    const int32_t br = b.rankKey();
                    if (ar != br) return ar < br;
                    if (a.slip_penalty != b.slip_penalty) return a.slip_penalty < b.slip_penalty;
                    return a.node_index < b.node_index;
                }
            );
            scratch.typo_next.resize(static_cast<size_t>(kMaxTypoStatesPerDepth));
        }

        const int32_t next_depth = end_index - s_pos;
        if (next_depth < max_typo_len) {
            for (const TypoState& st : scratch.typo_next) {
                TypoFrontierEntry fe{};
                fe.s_pos = s_pos;
                fe.node_index = st.node_index;
                fe.omission_count = static_cast<int16_t>(st.omission_count);
                fe.slip_penalty = static_cast<int16_t>(st.slip_penalty);
                fe.depth = static_cast<int16_t>(st.depth);
                fe.has_spatial_support = st.has_spatial_support ? 1u : 0u;
                fe.pad0 = 0u;
                if (st.depth > 0) {
                    std::memcpy(fe.yomi, st.yomi, static_cast<size_t>(st.depth) * sizeof(uint16_t));
                }
                frontier_pool.push_back(fe);
            }
        }
    };

    // 1. Advance existing s_pos groups from prev_begin..prev_end in strictly increasing s_pos order
    int32_t cur = prev_begin;
    while (cur < prev_end) {
        const int32_t s_pos = frontier_pool[static_cast<size_t>(cur)].s_pos;
        if (s_pos + max_typo_len <= cidx) {
            while (cur < prev_end && frontier_pool[static_cast<size_t>(cur)].s_pos == s_pos) ++cur;
            continue;
        }
        scratch.typo_cur.clear();
        while (cur < prev_end && frontier_pool[static_cast<size_t>(cur)].s_pos == s_pos) {
            const TypoFrontierEntry fe = frontier_pool[static_cast<size_t>(cur)];
            TypoState st{};
            st.node_index = fe.node_index;
            st.omission_count = fe.omission_count;
            st.slip_penalty = fe.slip_penalty;
            st.depth = fe.depth;
            st.has_spatial_support = (fe.has_spatial_support != 0u);
            if (fe.depth > 0) {
                std::memcpy(st.yomi, fe.yomi, static_cast<size_t>(fe.depth) * sizeof(uint16_t));
            }
            scratch.typo_cur.push_back(st);
            ++cur;
        }
        if (!scratch.typo_cur.empty()) {
            processCurGroup(s_pos);
        }
    }

    // 2. Start new root frontier at s_pos = cidx (rem_len == 1, end_index >= 5)
    if (end_index >= 5) {
        scratch.typo_cur.clear();
        TypoState root{};
        root.node_index = 0;
        root.omission_count = 0;
        root.slip_penalty = 0;
        root.depth = 0;
        root.has_spatial_support = false;
        scratch.typo_cur.push_back(root);
        processCurGroup(cidx);
    }
}

} // namespace converter_native
