#pragma once

#include "pos_class_table.h"

#include <algorithm>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace converter_native {

/**
 * Exact C++17 port of Mozc's compressed Connector (`ConnectionMatrix.CompactCostTable`)
 * and dense `ShortArrayCostTable`. Zero quantization, bit-exact with Kotlin.
 */
class NativeConnectionMatrix {
public:
    NativeConnectionMatrix();
    uint64_t instanceId() const { return instance_id_; }

    bool loadCompact(
        const uint8_t* data,
        size_t data_size,
        int32_t matrix_size,
        int32_t chunk_bits_size,
        const int16_t* default_costs,
        const int32_t* chunk_bits_offsets,
        const int32_t* compact_bits_offsets,
        const int32_t* values_offsets,
        const int32_t* chunk_rank_starts,
        const int32_t* compact_rank_starts,
        const int32_t* rank_prefixes,
        size_t rank_prefixes_size
    );

    bool loadDense(const int16_t* costs, int32_t matrix_size);

    int32_t matrixSize() const { return matrix_size_; }
    bool isDense() const { return is_dense_; }

    int32_t cost(int32_t rid, int32_t lid) const;

    // Session-local non-atomic fast lookup (local_cache must have size local_mask + 1, power of 2).
    inline int32_t costFast(int32_t rid, int32_t lid, uint64_t* local_cache, uint32_t local_mask) const {
        if (static_cast<uint32_t>(rid) >= static_cast<uint32_t>(matrix_size_) ||
            static_cast<uint32_t>(lid) >= static_cast<uint32_t>(matrix_size_)) {
            return 0;
        }
        if (is_dense_) {
            return static_cast<int32_t>(dense_costs_[static_cast<size_t>(rid) * matrix_size_ + lid]);
        }
        const uint32_t tagged_key = static_cast<uint32_t>((rid << 16) | lid) + 1u;
        const uint32_t bucket = (static_cast<uint32_t>(rid) * 2053u + static_cast<uint32_t>(lid)) & local_mask;
        const uint64_t entry = local_cache[bucket];
        if (static_cast<uint32_t>(entry >> 32) == tagged_key) {
            return static_cast<int32_t>(static_cast<uint32_t>(entry));
        }
        const int32_t val = lookupCompact(rid, lid);
        local_cache[bucket] = (static_cast<uint64_t>(tagged_key) << 32) | static_cast<uint32_t>(val);
        return val;
    }

private:
    static constexpr uint32_t kCacheSize = 16384u;
    static constexpr uint32_t kCacheMask = kCacheSize - 1u;
    static constexpr int32_t kRankBlockBytes = 32;

    int32_t lookupCompact(int32_t rid, int32_t lid) const;
    int32_t rank1(int32_t data_offset, int32_t bit_position, int32_t rank_start) const;

    bool is_dense_ = false;
    int32_t matrix_size_ = 0;
    int32_t chunk_bits_size_ = 0;
    std::vector<int16_t> dense_costs_;
    std::vector<uint8_t> data_;
    std::vector<uint16_t> default_costs_;
    std::vector<int32_t> chunk_bits_offsets_;
    std::vector<int32_t> compact_bits_offsets_;
    std::vector<int32_t> values_offsets_;
    std::vector<int32_t> chunk_rank_starts_;
    std::vector<int32_t> compact_rank_starts_;
    std::vector<int32_t> rank_prefixes_;

    // Packed atomic cache entry: upper 32 bits = (rid << 16) | lid + 1 (0 = empty), lower 32 bits = cost
    mutable std::atomic<uint64_t> cache_entries_[kCacheSize];
    uint64_t instance_id_ = 0;
};

// Mirror FindPath.hasCompetingInitialWord. Earlier beam positions are
// complete before either forward DP or the reverse search visits this edge.
// A longer lexical entry crossing the particle boundary can make the
// command interpretation ambiguous even when the connection itself is cheap.
inline bool independentInitialWord(const NativePosClassTable& table, int32_t lid) {
    using namespace pos_flags;
    return (table.flagsFor(lid) & (kFunc | kNonIndependent | kPrefix | kNounSuffix)) == 0;
}

// Mirror of FindPath.kt pathEdgeCost. Keep both POS baselines and charge only
// the larger excess for BOS -> particle -> independent finite predicate.
// Never reduce a nonnegative edge below zero (resident DP lower bound).
inline int32_t initialParticleEdgeCost(
    const NativeConnectionMatrix& conn, const NativePosClassTable& table,
    int32_t rid, int32_t lid, int32_t edge
) {
    using namespace pos_flags;
    const auto particle = table.flagsFor(rid);
    if ((particle & (kCaseParticle | kBindingParticle)) == 0) return edge;
    const auto flags = table.flagsFor(lid);
    const bool adjective = (flags & kAdjective) && (flags & kConjBase);
    const bool command = (particle & kBindingParticle) && (flags & kVerbIndependent) && (flags & kConjImperative);
    if ((!adjective && !command) || (flags & (kNonIndependent | kAdjectiveSuffix))) return edge;
    if (edge >= conn.cost(0, lid)) return edge;
    const int32_t excess = edge - std::max(0, table.baselineInCostFor(lid));
    if (excess <= 0) return edge;
    const int32_t bos_excess = std::max(0, conn.cost(0, rid) - table.baselineInCostFor(rid));
    return edge - std::min(excess, bos_excess);
}

/**
 * Exact C++17 + ARM64 NEON dotprod port of `Int8BilinearLexicalEdgeScorer`.
 */
class NativeLexicalScorer {
public:
    NativeLexicalScorer();
    uint64_t instanceId() const { return instance_id_; }

    bool load(
        int32_t vocab_size,
        int32_t dim,
        const int32_t* exact_keys,
        const uint8_t* exact_vals,
        size_t exact_count,
        float max_ppmi,
        const int8_t* u_quant,
        const float* u_scale,
        const int8_t* v_quant,
        const float* v_scale,
        float neutral_bias,
        float cost_scale,
        int32_t max_bonus_cost,
        int32_t max_penalty_cost,
        float svd_fallback_weight,
        float svd_min_score
    );

    bool isReady() const { return vocab_size_ > 0 && dim_ > 0; }
    int32_t maxBonusCost() const { return max_bonus_cost_; }
    int32_t edgeCost(int32_t prev_lex_id, int32_t curr_lex_id) const;

    // Session-local non-atomic fast lookup (local_cache must have size local_mask + 1, power of 2).
    inline int32_t edgeCostFast(int32_t prev_lex_id, int32_t curr_lex_id, uint64_t* local_cache, uint32_t local_mask) const {
        if (static_cast<uint32_t>(prev_lex_id) >= static_cast<uint32_t>(vocab_size_) ||
            static_cast<uint32_t>(curr_lex_id) >= static_cast<uint32_t>(vocab_size_)) {
            return 0;
        }
        const uint32_t tagged_key = static_cast<uint32_t>((prev_lex_id << 15) | curr_lex_id) + 1u;
        const uint32_t bucket = (static_cast<uint32_t>(prev_lex_id) * 2053u + static_cast<uint32_t>(curr_lex_id)) & local_mask;
        const uint64_t entry = local_cache[bucket];
        if (static_cast<uint32_t>(entry >> 32) == tagged_key) {
            return static_cast<int32_t>(static_cast<uint32_t>(entry));
        }
        const int32_t val = computeEdgeCost(prev_lex_id, curr_lex_id);
        local_cache[bucket] = (static_cast<uint64_t>(tagged_key) << 32) | static_cast<uint32_t>(val);
        return val;
    }

private:
    static constexpr uint32_t kLexCacheSize = 4096u;
    static constexpr uint32_t kLexCacheMask = kLexCacheSize - 1u;

    int32_t computeEdgeCost(int32_t prev_lex_id, int32_t curr_lex_id) const;
    float rawDot(int32_t prev_lex_id, int32_t curr_lex_id) const;

    int32_t vocab_size_ = 0;
    int32_t dim_ = 0;
    float ppmi_unit_ = 0.0f;
    float neutral_bias_ = 0.0f;
    float cost_scale_ = 220.0f;
    int32_t max_bonus_cost_ = 1400;
    int32_t max_penalty_cost_ = 0;
    float svd_fallback_weight_ = 0.5f;
    float svd_min_score_ = 1.0f;

    std::vector<int32_t> exact_keys_;
    std::vector<uint8_t> exact_vals_;
    std::vector<int32_t> exact_row_offsets_; // size = vocab_size_ + 1
    std::vector<int8_t> u_quant_;
    std::vector<float> u_scale_;
    std::vector<int8_t> v_quant_;
    std::vector<float> v_scale_;
    mutable std::atomic<uint64_t> lex_cache_[kLexCacheSize];
    uint64_t instance_id_ = 0;
};

/**
 * Serialized NgramRuleScorer rule (exact equivalence classes matching Kotlin NgramRuleScorer).
 * A feature value of 0 (word_class) or -1 (left_id / right_id) acts as a wildcard.
 */
struct FlatNgramRule {
    int32_t order;
    int32_t adjustment;
    int32_t word_class[5];
    int32_t left_id[5];
    int32_t right_id[5];
};

/**
 * Exact C++17 port of MozcSegmenter + MozcBoundaryChecker (~40 KB immutable tables).
 * Node flag layout in bits 16..21:
 *   bits 16..18 = MozcNodeType (0=NOR, 1=BOS, 2=EOS, 3=CON, 4=HIS)
 *   bit 19      = STARTS_WITH_PARTICLE
 *   bit 20      = yomiFirstIsAsciiAlpha
 *   bit 21      = yomiLastIsAsciiAlpha
 */
class NativeMozcSegmenter {
public:
    NativeMozcSegmenter();
    uint64_t instanceId() const { return instance_id_; }

    static constexpr int32_t kNodeTypeNor = 0;
    static constexpr int32_t kNodeTypeBos = 1;
    static constexpr int32_t kNodeTypeEos = 2;
    static constexpr int32_t kNodeTypeCon = 3;
    static constexpr int32_t kNodeTypeHis = 4;

    static constexpr int32_t kModeNone = 0;
    static constexpr int32_t kModeStrict = 1;
    static constexpr int32_t kModeOnlyMid = 2;
    static constexpr int32_t kModeOnlyEdge = 3;

    bool load(
        int32_t l_num_elements,
        const int32_t* l_table,
        size_t l_len,
        const int32_t* r_table,
        size_t r_len,
        const uint8_t* bit_array,
        size_t bit_len,
        const int32_t* boundary_data,
        size_t boundary_len
    ) {
        if (l_num_elements <= 0 || !l_table || !r_table || !bit_array || !boundary_data) return false;
        l_num_elements_ = l_num_elements;
        l_table_.assign(l_table, l_table + l_len);
        r_table_.assign(r_table, r_table + r_len);
        bit_array_.assign(bit_array, bit_array + bit_len);
        boundary_data_.assign(boundary_data, boundary_data + boundary_len);
        return true;
    }

    bool isReady() const { return l_num_elements_ > 0 && !boundary_data_.empty(); }

    inline int32_t prefixPenalty(int32_t lid) const {
        const size_t idx = static_cast<size_t>(lid) * 2u;
        return (idx < boundary_data_.size()) ? boundary_data_[idx] : 0;
    }

    inline int32_t suffixPenalty(int32_t rid) const {
        const size_t idx = static_cast<size_t>(rid) * 2u + 1u;
        return (idx < boundary_data_.size()) ? boundary_data_[idx] : 0;
    }

    inline bool isBoundary(int32_t rid, int32_t lid) const {
        if (static_cast<size_t>(rid) >= l_table_.size() || static_cast<size_t>(lid) >= r_table_.size()) {
            return true;
        }
        const int32_t bit_idx = l_table_[static_cast<size_t>(rid)] + l_num_elements_ * r_table_[static_cast<size_t>(lid)];
        const size_t byte_idx = static_cast<size_t>(bit_idx >> 3);
        if (byte_idx >= bit_array_.size()) return true;
        return ((bit_array_[byte_idx] >> (bit_idx & 7)) & 1u) != 0u;
    }

    inline bool isEdgeAllowed(
        int32_t left_flags,
        int32_t left_r,
        int32_t right_flags,
        int32_t right_l,
        int32_t mode
    ) const {
        if (mode == kModeNone) return true;
        const int32_t lt = (left_flags >> 16) & 7;
        const int32_t rt = (right_flags >> 16) & 7;
        if (lt == kNodeTypeCon || rt == kNodeTypeCon) return true;

        const bool is_edge = (lt == kNodeTypeBos || rt == kNodeTypeEos);
        // isBetweenAlphabetKeys: neither is BOS/EOS and leftLast & rightFirst are ASCII alpha
        if (lt != kNodeTypeBos && lt != kNodeTypeEos && rt != kNodeTypeBos && rt != kNodeTypeEos) {
            if (((left_flags >> 21) & 1) != 0 && ((right_flags >> 20) & 1) != 0) {
                return false;
            }
        }

        const bool is_single_seg = (mode == kModeOnlyEdge);
        bool is_bnd = false;
        if (lt == kNodeTypeHis || lt == kNodeTypeBos || rt == kNodeTypeEos) {
            is_bnd = true;
        } else if (is_single_seg) {
            is_bnd = false;
        } else if (((left_flags >> 19) & 1) != 0) {
            is_bnd = false;
        } else {
            is_bnd = isBoundary(left_r, right_l);
        }

        if (mode == kModeOnlyMid) {
            return !(!is_edge && is_bnd);
        }
        // STRICT and ONLY_EDGE: valid iff is_edge == is_bnd
        return is_edge == is_bnd;
    }

private:
    int32_t l_num_elements_ = 0;
    std::vector<int32_t> l_table_;
    std::vector<int32_t> r_table_;
    std::vector<uint8_t> bit_array_;
    std::vector<int32_t> boundary_data_;
    uint64_t instance_id_ = 0;
};

/**
 * Inputs for a single native Forward DP + Backward K-best A* solve.
 */
struct LatticeInput {
    int32_t length = 0;
    int32_t start_position = 1; // 1 for full forwardDp, reusableForwardDp.inputLength for incremental
    int32_t beam_width = 20;
    int32_t n = 8;
    int32_t search_count = 8;
    int32_t min_required_non_pred = 0;
    int32_t max_tail_pred_kept = 6;
    int32_t max_tail_pred_pops = 24;
    int32_t max_tail_pred_beam = 12;
    bool tail_pred_active = false;
    bool standalone_may_match = false;
    int32_t required_suffix_node_count = 0;
    int32_t num_nodes = 0;

    const int32_t* pos_offsets = nullptr;   // size = length + 3 (positions 0..length+1)
    const int16_t* node_l = nullptr;
    const int16_t* node_r = nullptr;
    const int32_t* node_adj_score = nullptr;
    const int32_t* node_f_in = nullptr;
    const int32_t* node_prev_in = nullptr;
    const int32_t* node_spos = nullptr;
    const int16_t* node_len = nullptr;
    const int32_t* node_flags = nullptr;    // bit0=BOS, bit1=EOS, bit2=tailPred, bit3=isBridge, bit4=standaloneMatch, bits8..15=sourceMask
    const int32_t* node_lex_id = nullptr;
    const int32_t* node_last_lex_in = nullptr;
    const int32_t* node_word_class = nullptr;
    const int32_t* node_tie_rank = nullptr;
    const uint16_t* tango_utf16 = nullptr;
    const int32_t* tango_offsets = nullptr;
    const int32_t* tango_lens = nullptr;

    const FlatNgramRule* ngram_rules = nullptr;
    int32_t num_ngram_rules = 0;

    const NativeConnectionMatrix* conn = nullptr;
    const NativeLexicalScorer* lex = nullptr;
    const NativeMozcSegmenter* mozc_segmenter = nullptr;
    int32_t mozc_boundary_mode = 0;
    bool disable_early_standalone_break = false;
    bool has_left_context = false;
    const NativePosClassTable* pos_class_table = nullptr;
    const uint16_t* input_utf16 = nullptr;
    int32_t input_len = 0;
    const int32_t* node_raw_score = nullptr;
    const int32_t* node_corr_mask = nullptr;
};

struct LatticeOutput {
    // Updated DP results for all nodes 0..num_nodes-1
    std::vector<int32_t> node_f;
    std::vector<int32_t> node_prev;
    std::vector<int32_t> node_last_lex;
    // Surviving (post-beam-pruning) node IDs grouped by position 0..length+1
    std::vector<int32_t> surviving_pos_offsets;
    std::vector<int32_t> surviving_node_ids;

    // Winning K-best paths (each path is a sequence of real node IDs from BOS->next to EOS-prev,
    // stored in forward order left-to-right).
    std::vector<int32_t> path_node_ids;
    std::vector<int32_t> path_offsets; // size = num_paths + 1
    std::vector<int32_t> path_costs;   // size = num_paths
    std::vector<int32_t> path_flags;   // bit0 = isTailPred, bit1 = standaloneMatched, bits8..15 = sourceMask

    // Performance counters
    int64_t forward_dp_ns = 0;
    int64_t backward_astar_ns = 0;
    int32_t queue_elements = 0;
    int32_t state_rejections = 0;
};

bool solveViterbiAStar(const LatticeInput& in, LatticeOutput& out);

/**
 * Exact BMP Unicode `Nd` decimal-digit check matching `java.lang.Character.isDigit(char)` across
 * all 65,536 UTF-16 code units, with 1-branch fast paths for ASCII, Kana/CJK, and Fullwidth.
 */
inline bool isBmpUnicodeDigit(uint16_t ch) {
    if (ch <= 0x007Fu) return ch >= 0x0030u && ch <= 0x0039u;
    if (ch >= 0x3000u && ch <= 0xA61Fu) return false;
    if (ch >= 0xAC00u) return ch >= 0xFF10u && ch <= 0xFF19u;
    if (ch < 0x0660u) return false;
    static constexpr uint16_t kNdBases[35] = {
        0x0660u, 0x06F0u, 0x07C0u, 0x0966u, 0x09E6u, 0x0A66u, 0x0AE6u, 0x0B66u, 0x0BE6u,
        0x0C66u, 0x0CE6u, 0x0D66u, 0x0DE6u, 0x0E50u, 0x0ED0u, 0x0F20u, 0x1040u, 0x1090u,
        0x17E0u, 0x1810u, 0x1946u, 0x19D0u, 0x1A80u, 0x1A90u, 0x1B50u, 0x1BB0u, 0x1C40u,
        0x1C50u, 0xA620u, 0xA8D0u, 0xA900u, 0xA9D0u, 0xA9F0u, 0xAA50u, 0xABF0u,
    };
    int32_t lo = 0;
    int32_t hi = 34;
    while (lo <= hi) {
        const int32_t mid = (lo + hi) >> 1;
        const uint16_t base = kNdBases[mid];
        if (ch < base) {
            hi = mid - 1;
        } else if (ch > static_cast<uint16_t>(base + 9u)) {
            lo = mid + 1;
        } else {
            return true;
        }
    }
    return false;
}

} // namespace converter_native
