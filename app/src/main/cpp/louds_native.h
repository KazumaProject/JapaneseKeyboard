#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <utility>
#include <vector>

namespace converter_native {

uint64_t nextNativeInstanceId();

namespace detail {

inline uint64_t loadU64(const uint8_t* base, size_t index) {
    uint64_t v = 0;
    std::memcpy(&v, base + index * sizeof(uint64_t), sizeof(uint64_t));
    return v;
}

inline int32_t loadI32(const uint8_t* base, size_t index) {
    int32_t v = 0;
    std::memcpy(&v, base + index * sizeof(int32_t), sizeof(int32_t));
    return v;
}

inline int16_t loadI16(const uint8_t* base, size_t index) {
    int16_t v = 0;
    std::memcpy(&v, base + index * sizeof(int16_t), sizeof(int16_t));
    return v;
}

inline uint16_t loadU16(const uint8_t* base, size_t index) {
    uint16_t v = 0;
    std::memcpy(&v, base + index * sizeof(uint16_t), sizeof(uint16_t));
    return v;
}

} // namespace detail

/**
 * Alignment-safe view over int16_t array (either zero-copy mmap bytes or owned vector).
 */
class NativeInt16Span {
public:
    void copyFrom(const int16_t* values, size_t count) {
        if (values && count > 0) {
            owned_.assign(values, values + count);
            data_ = reinterpret_cast<const uint8_t*>(owned_.data());
            size_ = count;
        } else {
            owned_.clear();
            data_ = nullptr;
            size_ = 0;
        }
    }

    void attachView(const uint8_t* bytes, size_t count) {
        owned_.clear();
        data_ = (count > 0) ? bytes : nullptr;
        size_ = count;
    }

    inline size_t size() const { return size_; }

    inline int16_t operator[](size_t index) const {
        return detail::loadI16(data_, index);
    }

private:
    const uint8_t* data_ = nullptr;
    size_t size_ = 0;
    std::vector<int16_t> owned_;
};

/**
 * Exact C++17 port of SuccinctBitVector.DenseBitVector (256-bit big blocks = 4 x 64-bit words,
 * zero smallBlockRanks overhead, supports zero-copy mmap views).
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

    bool attachView(
        const uint8_t* words_bytes,
        size_t word_count,
        int32_t bit_len,
        const uint8_t* big_ranks_bytes,
        size_t big_count,
        int32_t total_ones
    );

    inline int32_t size() const { return bit_len_; }

    inline bool getBit(int32_t pos) const {
        if (pos < 0 || pos >= bit_len_) return false;
        const size_t w = static_cast<size_t>(pos >> 6);
        if (w >= word_count_) return false;
        return ((detail::loadU64(words_ptr_, w) >> (pos & 63)) & 1ULL) != 0ULL;
    }

    inline int32_t rank1(int32_t index) const {
        if (index < 0) return 0;
        if (index >= bit_len_) return total_ones_;
        const int32_t big_idx = index >> 8;
        int32_t rank = detail::loadI32(big_ranks_ptr_, static_cast<size_t>(big_idx));
        const size_t base_word = static_cast<size_t>(big_idx) << 2;
        const size_t word_idx = static_cast<size_t>(index >> 6);
        for (size_t w = base_word; w < word_idx; ++w) {
            if (w >= word_count_) return rank;
            rank += __builtin_popcountll(detail::loadU64(words_ptr_, w));
        }
        if (word_idx >= word_count_) return rank;
        const uint64_t mask = ~0ULL >> (63 - (index & 63));
        return rank + __builtin_popcountll(detail::loadU64(words_ptr_, word_idx) & mask);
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
        if (w < word_count_) {
            const uint64_t inv = (~detail::loadU64(words_ptr_, w)) >> bit;
            if (inv != 0ULL) {
                const int32_t pos = from_pos + __builtin_ctzll(inv);
                return (pos < bit_len_) ? pos : -1;
            }
            ++w;
            while (w < word_count_) {
                const uint64_t inv2 = ~detail::loadU64(words_ptr_, w);
                if (inv2 != 0ULL) {
                    const int32_t pos = static_cast<int32_t>(w << 6) + __builtin_ctzll(inv2);
                    return (pos < bit_len_) ? pos : -1;
                }
                ++w;
            }
        }
        const int32_t tail_start = std::max(from_pos, static_cast<int32_t>(word_count_ << 6));
        return (tail_start < bit_len_) ? tail_start : -1;
    }

    int32_t select1(int32_t node_id) const;
    int32_t select0(int32_t node_id) const;

private:
    void buildSelectSamples();

    const uint8_t* words_ptr_ = nullptr;
    size_t word_count_ = 0;
    const uint8_t* big_ranks_ptr_ = nullptr;
    size_t big_count_ = 0;

    std::vector<uint64_t> words_owned_;
    std::vector<int32_t> big_ranks_owned_;
    std::vector<int32_t> select1_samples_;
    std::vector<int32_t> select0_samples_;
    int32_t bit_len_ = 0;
    int32_t total_ones_ = 0;
};

/**
 * Exact C++17 port of PackedIntArray (bit-packed uint64_t words OR unpacked int32_t fallback,
 * supports zero-copy mmap views).
 */
class NativePackedIntArray {
public:
    bool loadPacked(int32_t size, int32_t minimum, int32_t bit_width, const uint64_t* words, size_t word_count);
    bool attachPackedView(int32_t size, int32_t minimum, int32_t bit_width, const uint8_t* words_bytes, size_t word_count);
    bool loadRaw(const int32_t* values, size_t size);

    inline int32_t size() const { return size_; }

    inline int32_t get(int32_t index) const {
        if (index < 0 || index >= size_) return 0;
        if (is_raw_) return raw_owned_[static_cast<size_t>(index)];
        if (bit_width_ == 0) return minimum_;
        const uint64_t bit_idx = static_cast<uint64_t>(index) * static_cast<uint64_t>(bit_width_);
        const size_t word_idx = static_cast<size_t>(bit_idx >> 6);
        const int32_t shift = static_cast<int32_t>(bit_idx & 63ULL);
        uint64_t encoded = detail::loadU64(words_ptr_, word_idx) >> shift;
        if (shift + bit_width_ > 64) {
            encoded |= (detail::loadU64(words_ptr_, word_idx + 1) << (64 - shift));
        }
        const uint32_t val_u32 = static_cast<uint32_t>(encoded & mask_) + static_cast<uint32_t>(minimum_);
        return static_cast<int32_t>(val_u32);
    }

private:
    bool is_raw_ = false;
    int32_t size_ = 0;
    int32_t minimum_ = 0;
    int32_t bit_width_ = 0;
    uint64_t mask_ = 0;
    const uint8_t* words_ptr_ = nullptr;
    size_t word_count_ = 0;
    std::vector<uint64_t> words_owned_;
    std::vector<int32_t> raw_owned_;
};

/**
 * Exact C++17 port of PackedCharArray (alphabet + packed indices OR unpacked uint16_t fallback,
 * supports zero-copy mmap views).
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
    bool attachPackedView(
        const uint8_t* alphabet_bytes,
        size_t alphabet_size,
        int32_t size,
        int32_t minimum,
        int32_t bit_width,
        const uint8_t* words_bytes,
        size_t word_count
    );
    bool loadRaw(const uint16_t* values, size_t size);

    inline int32_t size() const { return is_raw_ ? static_cast<int32_t>(raw_owned_.size()) : indices_.size(); }

    inline uint16_t get(int32_t index) const {
        if (is_raw_) return (index >= 0 && static_cast<size_t>(index) < raw_owned_.size()) ? raw_owned_[static_cast<size_t>(index)] : 0u;
        if (index < 0 || index >= indices_.size()) return 0u;
        const int32_t raw_idx = indices_.get(index);
        if (raw_idx < 0 || static_cast<size_t>(raw_idx) >= alphabet_size_) return 0u;
        return detail::loadU16(alphabet_ptr_, static_cast<size_t>(raw_idx));
    }

private:
    bool is_raw_ = false;
    const uint8_t* alphabet_ptr_ = nullptr;
    size_t alphabet_size_ = 0;
    std::vector<uint16_t> alphabet_owned_;
    NativePackedIntArray indices_;
    std::vector<uint16_t> raw_owned_;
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
    int32_t token_nid;
};

struct TypoFrontierEntry {
    int32_t s_pos;
    int32_t node_index;
    int16_t omission_count;
    int16_t slip_penalty;
    int16_t depth;
    uint8_t has_spatial_support;
    uint8_t pad0;
    uint16_t yomi[12];
};

struct SystemGraphSearchInput {
    const uint16_t* input_utf16 = nullptr;
    int32_t input_len = 0;
    int32_t reusable_prefix_len = -1;
    bool enable_typo = false;
    bool enable_omission = false;
    bool typo_only = false; // If true, skip exact and omission searches (used by NativeConversionSession)
    bool allow_single_char_grammar = false;
    bool filter_pos_1924 = true; // True for SYSTEM(0), false for SYS_USER
    int32_t typo_offset_score = 3000;
    int32_t omission_offset_score = 1900;
    int32_t max_typo_results = 16;
    int32_t max_typo_len = 12;
    const uint8_t* omission_skip_flags = nullptr; // length input_len

    // Pre-resolved EffectiveTypoCandidates per input char position (0..input_len-1)
    const int32_t* typo_cand_offsets = nullptr; // length input_len + 1
    const uint16_t* typo_cand_ch = nullptr;
    const int32_t* typo_cand_packed = nullptr;  // (deltaOmission << 16) | (deltaSlip << 1) | (spatial ? 1 : 0)

    // Optional output capturing surviving depth < max_typo_len states at end_index == input_len
    std::vector<TypoFrontierEntry>* out_end_typo_frontiers = nullptr;
};

struct SystemGraphSearchOutput {
    std::vector<uint8_t> found_at_start; // length input_len
    std::vector<SystemGraphNodeRecord> nodes;
    std::vector<uint16_t> utf16_buf;
};

/**
 * Pure C++17 system-dictionary LOUDS + TokenArray + TangoTrie engine.
 * Supports both zero-copy mmap of KDS2 bundled assets (0 MiB Private Dirty, <1 ms open)
 * and owned-vector fallback for external override dictionaries and unit tests.
 */
class NativeSystemDictionary {
public:
    NativeSystemDictionary();
    ~NativeSystemDictionary();

    uint64_t instanceId() const { return instance_id_; }

    NativeSystemDictionary(const NativeSystemDictionary&) = delete;
    NativeSystemDictionary& operator=(const NativeSystemDictionary&) = delete;

    NativeSuccinctBitVector yomi_lbs;
    NativeSuccinctBitVector yomi_is_leaf;
    NativePackedCharArray yomi_labels;
    NativePackedIntArray yomi_term_ids;

    NativeSuccinctBitVector token_bv;
    NativeInt16Span token_pos_indices;
    NativeInt16Span token_word_costs;
    NativePackedIntArray token_node_ids;
    NativeInt16Span token_left_ids;
    NativeInt16Span token_right_ids;

    NativeSuccinctBitVector tango_lbs;
    NativePackedCharArray tango_labels;

    bool identity_term_ids = false;
    int32_t identity_term_id_count = 0;
    bool sorted_yomi_siblings = false;

    bool loadFromMappedFd(int fd, int64_t offset, int64_t length, int32_t target_kind = 0);
    bool loadFromMappedPath(const char* path, int32_t target_kind = 0);
    bool parseSectionBuffer(
        const uint8_t* sec,
        size_t sec_len,
        int32_t sec_flags,
        const uint8_t* pos_left_bytes,
        const uint8_t* pos_right_bytes,
        size_t pos_count,
        const int16_t* override_left_ids = nullptr,
        const int16_t* override_right_ids = nullptr,
        size_t override_pos_count = 0
    );

    void finalizeIndex();

    int32_t yomiTraverseRoot(uint16_t ch) const;
    bool yomiChildrenRange(int32_t pos, int32_t& child_start, int32_t& child_end, int32_t& first_label) const;
    int32_t yomiTraverse(int32_t pos, uint16_t ch) const;
    int32_t yomiGetTermId(int32_t node_index) const;
    bool getTokenRange(int32_t term_id, int32_t& start_rank, int32_t& end_rank) const;
    void tangoGetLetter(int32_t token_node_id, std::vector<uint16_t>& out) const;
    bool isTruncatedPos1924NoFragment(
        int16_t left_id,
        int16_t right_id,
        int32_t token_node_id,
        const uint16_t* yomi_ptr,
        int32_t yomi_len,
        std::vector<uint16_t>& scratch_buf
    ) const;

    static uint16_t hiraCharToKataU16(uint16_t ch);

    void searchSystemGraph(const SystemGraphSearchInput& in, SystemGraphSearchOutput& out) const;

    void advanceTypoFrontiersOneStep(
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
    ) const;

private:
    void releaseMmap();
    bool parseKds2Buffer(const uint8_t* data, size_t total_len, int32_t target_kind);

    static constexpr uint16_t kRootLutMin = 0x3040;
    static constexpr uint16_t kRootLutMax = 0x30FF;
    static constexpr size_t kRootLutSize = (kRootLutMax - kRootLutMin) + 1;
    bool root_index_ready_ = false;
    int32_t root_kana_lut_[kRootLutSize];
    std::vector<std::pair<uint16_t, int32_t>> root_other_children_;

    void* mmap_addr_ = nullptr;
    size_t mmap_len_ = 0;
    uint64_t instance_id_ = 0;
};

} // namespace converter_native
