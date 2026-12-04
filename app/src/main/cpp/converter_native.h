#pragma once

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

    int32_t cost(int32_t rid, int32_t lid) const;

private:
    static constexpr uint32_t kCacheSize = 4096u;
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
};

/**
 * Exact C++17 + ARM64 NEON dotprod port of `Int8BilinearLexicalEdgeScorer`.
 */
class NativeLexicalScorer {
public:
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
    int32_t edgeCost(int32_t prev_lex_id, int32_t curr_lex_id) const;

private:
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
    std::vector<int8_t> u_quant_;
    std::vector<float> u_scale_;
    std::vector<int8_t> v_quant_;
    std::vector<float> v_scale_;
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

} // namespace converter_native
