#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <utility>
#include <vector>

namespace converter_native {

/**
 * Exact C++17 port of SuccinctBitVector.DenseBitVector (256-bit big blocks, 8-bit small blocks).
 */
class NativeSuccinctBitVector {
public:
    bool load(
        const uint64_t* words,
        size_t word_count,
        int32_t bit_len,
        const int32_t* big_block_ranks,
        size_t big_count,
        const uint8_t* small_block_ranks,
        size_t small_count,
        int32_t total_ones
    );

    inline int32_t size() const { return bit_len_; }

    inline bool getBit(int32_t pos) const {
        if (pos < 0 || pos >= bit_len_) return false;
        const size_t w = static_cast<size_t>(pos >> 6);
        if (w >= words_.size()) return false;
        return ((words_[w] >> (pos & 63)) & 1ULL) != 0ULL;
    }

    inline int32_t rank1(int32_t index) const {
        if (index < 0) return 0;
        if (index >= bit_len_) return total_ones_;
        const int32_t big_idx = index >> 8;
        const int32_t off_in_big = index & 0xFF;
        const int32_t small_idx = off_in_big >> 3;
        const int32_t off_in_small = off_in_big & 7;
        const int32_t rank_base =
            big_block_ranks_[static_cast<size_t>(big_idx)] +
            static_cast<int32_t>(small_block_ranks_[static_cast<size_t>((big_idx << 5) + small_idx)]);
        const size_t word_idx = static_cast<size_t>(index >> 6);
        if (word_idx >= words_.size()) return rank_base;
        const int32_t byte_shift = index & 0x38;
        const uint32_t byte_val =
            static_cast<uint32_t>(words_[word_idx] >> byte_shift) & ((1u << (off_in_small + 1)) - 1u);
        return rank_base + __builtin_popcount(byte_val);
    }

    inline int32_t rank0(int32_t index) const {
        if (index < 0) return 0;
        if (index >= bit_len_) return bit_len_ - total_ones_;
        return (index + 1) - rank1(index);
    }

    inline int32_t nextZero(int32_t from_pos) const {
        if (from_pos < 0) from_pos = 0;
        if (from_pos >= bit_len_) return -1;
        size_t w = static_cast<size_t>(from_pos >> 6);
        const int32_t bit = from_pos & 63;
        const size_t wcount = words_.size();
        if (w < wcount) {
            const uint64_t inv = (~words_[w]) >> bit;
            if (inv != 0ULL) {
                const int32_t pos = from_pos + __builtin_ctzll(inv);
                return (pos < bit_len_) ? pos : -1;
            }
            ++w;
            while (w < wcount) {
                const uint64_t inv2 = ~words_[w];
                if (inv2 != 0ULL) {
                    const int32_t pos = static_cast<int32_t>(w << 6) + __builtin_ctzll(inv2);
                    return (pos < bit_len_) ? pos : -1;
                }
                ++w;
            }
        }
        const int32_t tail_start = std::max(from_pos, static_cast<int32_t>(wcount << 6));
        return (tail_start < bit_len_) ? tail_start : -1;
    }

    int32_t select1(int32_t node_id) const;
    int32_t select0(int32_t node_id) const;

private:
    void buildSelectSamples();

    std::vector<uint64_t> words_;
    std::vector<int32_t> big_block_ranks_;
    std::vector<uint8_t> small_block_ranks_;
    std::vector<int32_t> select1_samples_;
    std::vector<int32_t> select0_samples_;
    int32_t bit_len_ = 0;
    int32_t total_ones_ = 0;
};

/**
 * Exact C++17 port of PackedIntArray (bit-packed uint64_t words OR unpacked int32_t fallback).
 */
class NativePackedIntArray {
public:
    bool loadPacked(int32_t size, int32_t minimum, int32_t bit_width, const uint64_t* words, size_t word_count);
    bool loadRaw(const int32_t* values, size_t size);

    inline int32_t size() const { return size_; }

    inline int32_t get(int32_t index) const {
        if (is_raw_) return raw_[static_cast<size_t>(index)];
        if (bit_width_ == 0) return minimum_;
        const uint64_t bit_idx = static_cast<uint64_t>(index) * static_cast<uint64_t>(bit_width_);
        const size_t word_idx = static_cast<size_t>(bit_idx >> 6);
        const int32_t shift = static_cast<int32_t>(bit_idx & 63ULL);
        uint64_t encoded = words_[word_idx] >> shift;
        if (shift + bit_width_ > 64) {
            encoded |= (words_[word_idx + 1] << (64 - shift));
        }
        return static_cast<int32_t>(encoded & mask_) + minimum_;
    }

private:
    bool is_raw_ = false;
    int32_t size_ = 0;
    int32_t minimum_ = 0;
    int32_t bit_width_ = 0;
    uint64_t mask_ = 0;
    std::vector<uint64_t> words_;
    std::vector<int32_t> raw_;
};

/**
 * Exact C++17 port of PackedCharArray (alphabet + packed indices OR unpacked uint16_t fallback).
 */
class NativePackedCharArray {
public:
    bool loadPacked(
        const uint16_t* alphabet,
        size_t alphabet_size,
        int32_t size,
        int32_t minimum,
        int32_t bit_width,
        const uint64_t* words,
        size_t word_count
    );
    bool loadRaw(const uint16_t* values, size_t size);

    inline int32_t size() const { return is_raw_ ? static_cast<int32_t>(raw_.size()) : indices_.size(); }

    inline uint16_t get(int32_t index) const {
        if (is_raw_) return raw_[static_cast<size_t>(index)];
        return alphabet_[static_cast<size_t>(indices_.get(index))];
    }

private:
    bool is_raw_ = false;
    std::vector<uint16_t> alphabet_;
    NativePackedIntArray indices_;
    std::vector<uint16_t> raw_;
};

struct SystemGraphNodeRecord {
    int32_t kind;        // 0 = SYSTEM, 1 = SYSTEM_TYPO, 2 = SYSTEM_OMISSION
    int32_t s_pos;
    int32_t end_index;
    int16_t left_id;
    int16_t right_id;
    int32_t cost;
    int32_t tango_off;
    int32_t tango_len;
    int32_t yomi_off;
    int32_t yomi_len;
};

struct SystemGraphSearchInput {
    const uint16_t* input_utf16 = nullptr;
    int32_t input_len = 0;
    int32_t reusable_prefix_len = -1;
    bool enable_typo = false;
    bool enable_omission = false;
    bool allow_single_char_grammar = false;
    int32_t typo_offset_score = 3000;
    int32_t omission_offset_score = 1900;
    int32_t max_typo_results = 16;
    int32_t max_typo_len = 12;
    const uint8_t* omission_skip_flags = nullptr; // length input_len

    // Pre-resolved EffectiveTypoCandidates per input char position (0..input_len-1)
    const int32_t* typo_cand_offsets = nullptr; // length input_len + 1
    const uint16_t* typo_cand_ch = nullptr;
    const int32_t* typo_cand_packed = nullptr;  // (deltaOmission << 16) | (deltaSlip << 1) | (spatial ? 1 : 0)
};

struct SystemGraphSearchOutput {
    std::vector<uint8_t> found_at_start; // length input_len
    std::vector<SystemGraphNodeRecord> nodes;
    std::vector<uint16_t> utf16_buf;
};

/**
 * Pure C++17 system-dictionary LOUDS + TokenArray + TangoTrie engine.
 * Reuses the exact bit-packed CompactSystemDictionary arrays with zero dictionary format changes.
 */
class NativeSystemDictionary {
public:
    NativeSuccinctBitVector yomi_lbs;
    NativeSuccinctBitVector yomi_is_leaf;
    NativePackedCharArray yomi_labels;
    NativePackedIntArray yomi_term_ids;

    NativeSuccinctBitVector token_bv;
    std::vector<int16_t> token_pos_indices;
    std::vector<int16_t> token_word_costs;
    NativePackedIntArray token_node_ids;
    std::vector<int16_t> token_left_ids;
    std::vector<int16_t> token_right_ids;

    NativeSuccinctBitVector tango_lbs;
    NativePackedCharArray tango_labels;

    void finalizeIndex();

    int32_t yomiTraverseRoot(uint16_t ch) const;
    bool yomiChildrenRange(int32_t pos, int32_t& child_start, int32_t& child_end, int32_t& first_label) const;
    int32_t yomiTraverse(int32_t pos, uint16_t ch) const;
    int32_t yomiGetTermId(int32_t node_index) const;
    void tangoGetLetter(int32_t token_node_id, std::vector<uint16_t>& out) const;

    void searchSystemGraph(const SystemGraphSearchInput& in, SystemGraphSearchOutput& out) const;

private:
    static constexpr uint16_t kRootLutMin = 0x3040;
    static constexpr uint16_t kRootLutMax = 0x30FF;
    static constexpr size_t kRootLutSize = (kRootLutMax - kRootLutMin) + 1;
    bool root_index_ready_ = false;
    int32_t root_kana_lut_[kRootLutSize];
    std::vector<std::pair<uint16_t, int32_t>> root_other_children_;
};

} // namespace converter_native
