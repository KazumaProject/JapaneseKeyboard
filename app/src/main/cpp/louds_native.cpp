#include "louds_native.h"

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

struct SearchScratch {
    std::vector<TypoState> typo_cur;
    std::vector<TypoState> typo_next;
    std::vector<TypoState> typo_leaves;
    std::vector<TypoHit> typo_hits;
    std::unordered_map<int32_t, int32_t> node_to_next_idx;

    std::vector<OmissionState> om_cur;
    std::vector<OmissionState> om_next;
    std::vector<uint16_t> om_yomi_pool;
    std::vector<OmissionState> om_hits;
    std::unordered_set<uint64_t> om_seen_keys;

    std::vector<uint16_t> tango_tmp;
    std::vector<uint16_t> child_chars_overflow;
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

// --- NativeSuccinctBitVector ---

bool NativeSuccinctBitVector::load(
    const uint64_t* words,
    size_t word_count,
    int32_t bit_len,
    const int32_t* big_block_ranks,
    size_t big_count,
    const uint8_t* small_block_ranks,
    size_t small_count,
    int32_t total_ones
) {
    if (bit_len < 0) return false;
    bit_len_ = bit_len;
    total_ones_ = total_ones;
    if (words && word_count > 0) words_.assign(words, words + word_count);
    else words_.clear();
    if (big_block_ranks && big_count > 0) big_block_ranks_.assign(big_block_ranks, big_block_ranks + big_count);
    else big_block_ranks_.clear();
    if (small_block_ranks && small_count > 0) small_block_ranks_.assign(small_block_ranks, small_block_ranks + small_count);
    else small_block_ranks_.clear();
    buildSelectSamples();
    return true;
}

void NativeSuccinctBitVector::buildSelectSamples() {
    constexpr int32_t kStride = 512;
    const int32_t num_big = static_cast<int32_t>(big_block_ranks_.size());
    select1_samples_.clear();
    select0_samples_.clear();
    if (num_big <= 0) return;

    if (total_ones_ > 0) {
        const size_t s1_count = static_cast<size_t>((total_ones_ - 1) / kStride) + 2;
        select1_samples_.assign(s1_count, num_big - 1);
        int32_t next_b = 0;
        for (int32_t big = 0; big < num_big; ++big) {
            const int32_t ones_before = big_block_ranks_[static_cast<size_t>(big)];
            while (next_b < static_cast<int32_t>(s1_count) - 1 &&
                   ones_before >= next_b * kStride + 1) {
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
            const int32_t zeros_before = (big << 8) - big_block_ranks_[static_cast<size_t>(big)];
            while (next_b < static_cast<int32_t>(s0_count) - 1 &&
                   zeros_before >= next_b * kStride + 1) {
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
    const int32_t num_big = static_cast<int32_t>(big_block_ranks_.size());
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
        if (big_block_ranks_[static_cast<size_t>(mid)] < node_id) {
            low = mid + 1;
        } else {
            high = mid - 1;
        }
    }
    const int32_t big_idx = high;
    int32_t remaining = node_id - big_block_ranks_[static_cast<size_t>(big_idx)];
    const size_t base_word = static_cast<size_t>(big_idx) << 2;
    const size_t wcount = words_.size();
    for (size_t k = 0; k < 4; ++k) {
        const size_t wi = base_word + k;
        if (wi >= wcount) return -1;
        uint64_t w = words_[wi];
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
    const int32_t num_big = static_cast<int32_t>(big_block_ranks_.size());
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
        const int32_t zeros_before_big = (mid << 8) - big_block_ranks_[static_cast<size_t>(mid)];
        if (zeros_before_big < node_id) {
            low = mid + 1;
        } else {
            high = mid - 1;
        }
    }
    const int32_t big_idx = high;
    const int32_t zeros_before_big = (big_idx << 8) - big_block_ranks_[static_cast<size_t>(big_idx)];
    int32_t remaining = node_id - zeros_before_big;
    const size_t base_word = static_cast<size_t>(big_idx) << 2;
    const size_t wcount = words_.size();
    for (size_t k = 0; k < 4; ++k) {
        const size_t wi = base_word + k;
        const int32_t pos_base = static_cast<int32_t>(wi << 6);
        const int32_t valid_bits = std::min<int32_t>(64, bit_len_ - pos_base);
        if (valid_bits <= 0) return -1;
        const uint64_t ones = (wi < wcount) ? words_[wi] : 0ULL;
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
    is_raw_ = false;
    size_ = size;
    minimum_ = minimum;
    bit_width_ = bit_width;
    mask_ = (bit_width == 64) ? ~0ULL : ((1ULL << bit_width) - 1ULL);
    raw_.clear();
    if (words && word_count > 0) words_.assign(words, words + word_count);
    else words_.clear();
    return true;
}

bool NativePackedIntArray::loadRaw(const int32_t* values, size_t size) {
    is_raw_ = true;
    size_ = static_cast<int32_t>(size);
    words_.clear();
    if (values && size > 0) raw_.assign(values, values + size);
    else raw_.clear();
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
    raw_.clear();
    if (alphabet && alphabet_size > 0) alphabet_.assign(alphabet, alphabet + alphabet_size);
    else alphabet_.clear();
    return indices_.loadPacked(size, minimum, bit_width, words, word_count);
}

bool NativePackedCharArray::loadRaw(const uint16_t* values, size_t size) {
    is_raw_ = true;
    alphabet_.clear();
    if (values && size > 0) raw_.assign(values, values + size);
    else raw_.clear();
    return true;
}

// --- NativeSystemDictionary ---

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
    if (first_node_id < 0 || first_node_id >= yomi_term_ids.size()) return -1;
    return yomi_term_ids.get(first_node_id);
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
        cur = tango_lbs.select1(r0);
    }
    std::reverse(out.begin(), out.end());
}

void NativeSystemDictionary::searchSystemGraph(
    const SystemGraphSearchInput& in,
    SystemGraphSearchOutput& out
) const {
    thread_local SearchScratch scratch;
    out.found_at_start.assign(static_cast<size_t>(in.input_len), 0);
    out.nodes.clear();
    out.utf16_buf.clear();
    if (in.input_len <= 0 || !in.input_utf16) return;

    const int32_t total_tokens = static_cast<int32_t>(token_pos_indices.size());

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
        const int32_t yomi_off = (yomi_off_cached >= 0) ? yomi_off_cached : static_cast<int32_t>(out.utf16_buf.size());
        if (yomi_off_cached < 0) {
            out.utf16_buf.insert(out.utf16_buf.end(), yomi_ptr, yomi_ptr + yomi_len);
        }
        int32_t tango_off = 0;
        int32_t tango_len = 0;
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
        out.nodes.push_back(SystemGraphNodeRecord{
            kind,
            s_pos,
            end_index,
            token_left_ids[static_cast<size_t>(pos_idx)],
            token_right_ids[static_cast<size_t>(pos_idx)],
            cost,
            tango_off,
            tango_len,
            yomi_off,
            yomi_len,
        });
    };

    auto getTokenRange = [&](int32_t term_id, int32_t& start_rank, int32_t& end_rank) -> bool {
        if (term_id < 1) return false;
        const int32_t start_sel0 = token_bv.select0(term_id);
        if (start_sel0 < 0) return false;
        start_rank = (start_sel0 + 1) - term_id;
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
        {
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

                            auto it = scratch.node_to_next_idx.find(child);
                            if (it == scratch.node_to_next_idx.end()) {
                                const int32_t new_idx = static_cast<int32_t>(scratch.typo_next.size());
                                scratch.node_to_next_idx.emplace(child, new_idx);
                                scratch.typo_next.push_back(cand);
                            } else {
                                TypoState& existing = scratch.typo_next[static_cast<size_t>(it->second)];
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

                        auto it = scratch.node_to_next_idx.find(child);
                        if (it == scratch.node_to_next_idx.end()) {
                            const int32_t new_idx = static_cast<int32_t>(scratch.typo_next.size());
                            scratch.node_to_next_idx.emplace(child, new_idx);
                            scratch.typo_next.push_back(cand);
                        } else {
                            TypoState& existing = scratch.typo_next[static_cast<size_t>(it->second)];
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
        if (in.enable_omission && (!in.omission_skip_flags || in.omission_skip_flags[i] == 0)) {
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

} // namespace converter_native
