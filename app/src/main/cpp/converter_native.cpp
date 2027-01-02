#include "converter_native.h"
#include "louds_native.h"
#include "nbest_candidate_filter.h"

#include <algorithm>
#include <chrono>
#include <climits>
#include <cstring>
#include <limits>
#include <unordered_map>
#include <unordered_set>

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define CONV_USE_NEON 1
#if defined(__linux__)
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#endif
#else
#define CONV_USE_NEON 0
#endif

#if CONV_USE_NEON && (defined(__clang__) || defined(__GNUC__))
#define CONV_CAN_RUNTIME_DOTPROD 1
#else
#define CONV_CAN_RUNTIME_DOTPROD 0
#endif

namespace converter_native {
namespace {

using Clock = std::chrono::steady_clock;

constexpr int32_t kFlagBos = 1 << 0;
constexpr int32_t kFlagEos = 1 << 1;
constexpr int32_t kFlagTailPred = 1 << 2;
constexpr int32_t kFlagIsBridge = 1 << 3;
constexpr int32_t kFlagStandaloneMatch = 1 << 4;
constexpr int32_t kFlagUnknown = 1 << 22;
constexpr int32_t kFlagSystem = 1 << 23;

inline bool hasArmDotProd() {
#if !CONV_CAN_RUNTIME_DOTPROD
    return false;
#elif defined(__ARM_FEATURE_DOTPROD) || defined(__APPLE__)
    return true;
#elif defined(__linux__)
    static const bool supported = (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
    return supported;
#else
    return false;
#endif
}

inline uint32_t readU32LE(const uint8_t* ptr) {
    uint32_t v;
    std::memcpy(&v, ptr, sizeof(v));
    return v;
}

inline uint16_t readU16LE(const uint8_t* ptr) {
    uint16_t v;
    std::memcpy(&v, ptr, sizeof(v));
    return v;
}

#if CONV_CAN_RUNTIME_DOTPROD
__attribute__((target("dotprod")))
int32_t dotInt8DotProd(const int8_t* __restrict a, const int8_t* __restrict b, int32_t len) {
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    int32_t i = 0;
    for (; i + 32 <= len; i += 32) {
        acc0 = vdotq_s32(acc0, vld1q_s8(a + i), vld1q_s8(b + i));
        acc1 = vdotq_s32(acc1, vld1q_s8(a + i + 16), vld1q_s8(b + i + 16));
    }
    for (; i + 16 <= len; i += 16) {
        acc0 = vdotq_s32(acc0, vld1q_s8(a + i), vld1q_s8(b + i));
    }
    int32_t sum = vaddvq_s32(vaddq_s32(acc0, acc1));
    for (; i < len; ++i) {
        sum += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return sum;
}
#endif

inline int32_t dotInt8Fallback(const int8_t* __restrict a, const int8_t* __restrict b, int32_t len) {
#if CONV_USE_NEON
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    int32_t i = 0;
    for (; i + 16 <= len; i += 16) {
        int8x16_t va = vld1q_s8(a + i);
        int8x16_t vb = vld1q_s8(b + i);
        acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(va), vget_low_s8(vb)));
        acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(va), vget_high_s8(vb)));
    }
    int32_t sum = vaddvq_s32(vaddq_s32(acc0, acc1));
    for (; i < len; ++i) {
        sum += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return sum;
#else
    int32_t sum = 0;
    for (int32_t i = 0; i < len; ++i) {
        sum += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return sum;
#endif
}

// Persistent UTF-16 character path trie (exact C++ port of FindPath.CharPathArena)
class CharPathArena {
public:
    CharPathArena() {
        characters_.reserve(1024);
        next_ids_.reserve(1024);
        contains_digit_.reserve(1024);
        table_ids_.assign(2048, 0);
        reset();
    }

    void reset() {
        characters_.resize(1);
        next_ids_.resize(1);
        contains_digit_.resize(1);
        characters_[0] = 0;
        next_ids_[0] = 0;
        contains_digit_[0] = 0;
        std::fill(table_ids_.begin(), table_ids_.end(), 0);
        node_count_ = 1;
    }

    int32_t prepend(const uint16_t* chars, int32_t len, int32_t suffix_id) {
        int32_t result = suffix_id;
        for (int32_t i = len - 1; i >= 0; --i) {
            result = intern(chars[i], result);
        }
        return result;
    }

    bool containsDigit(int32_t path_id) const {
        return contains_digit_[static_cast<size_t>(path_id)] != 0;
    }

    void shrinkIfOversized() {
        if (characters_.capacity() > 16384u || table_ids_.capacity() > 16384u) {
            characters_.clear();
            characters_.shrink_to_fit();
            characters_.reserve(1024u);
            next_ids_.clear();
            next_ids_.shrink_to_fit();
            next_ids_.reserve(1024u);
            contains_digit_.clear();
            contains_digit_.shrink_to_fit();
            contains_digit_.reserve(1024u);
            table_ids_.assign(2048u, 0);
            table_ids_.shrink_to_fit();
            reset();
        }
    }

private:
    static inline uint32_t hashPair(uint16_t ch, int32_t next_id) {
        uint32_t r = 31u * static_cast<uint32_t>(ch) + static_cast<uint32_t>(next_id);
        r ^= (r >> 16);
        r *= 0x85ebca6bu;
        return r ^ (r >> 13);
    }

    static inline bool isJavaDigit(uint16_t ch) {
        return isBmpUnicodeDigit(ch);
    }

    int32_t intern(uint16_t ch, int32_t next_id) {
        if (static_cast<size_t>(node_count_) * 10u >= table_ids_.size() * 6u) {
            growTable();
        }
        const uint32_t mask = static_cast<uint32_t>(table_ids_.size() - 1u);
        uint32_t slot = hashPair(ch, next_id) & mask;
        while (true) {
            int32_t existing = table_ids_[slot];
            if (existing == 0) break;
            if (characters_[existing] == ch && next_ids_[existing] == next_id) {
                return existing;
            }
            slot = (slot + 1u) & mask;
        }
        int32_t new_id = node_count_++;
        characters_.push_back(ch);
        next_ids_.push_back(next_id);
        uint8_t dig = (isJavaDigit(ch) || contains_digit_[static_cast<size_t>(next_id)]) ? 1 : 0;
        contains_digit_.push_back(dig);
        table_ids_[slot] = new_id;
        return new_id;
    }

    void growTable() {
        size_t new_sz = table_ids_.size() * 2u;
        table_ids_.assign(new_sz, 0);
        const uint32_t mask = static_cast<uint32_t>(new_sz - 1u);
        for (int32_t id = 1; id < node_count_; ++id) {
            uint32_t slot = hashPair(characters_[id], next_ids_[id]) & mask;
            while (table_ids_[slot] != 0) slot = (slot + 1u) & mask;
            table_ids_[slot] = id;
        }
    }

    std::vector<uint16_t> characters_;
    std::vector<int32_t> next_ids_;
    std::vector<uint8_t> contains_digit_;
    std::vector<int32_t> table_ids_;
    int32_t node_count_ = 1;
};

// Open-addressed generation-stamped StateCostTable (exact port of FindPath.StateCostTable)
class StateCostTable {
public:
    StateCostTable() {
        resize(2048);
    }

    void clear() {
        entry_count_ = 0;
        ++generation_;
        if (generation_ == 0) {
            std::fill(stamps_.begin(), stamps_.end(), 0);
            generation_ = 1;
        }
    }

    bool putIfLower(
        int32_t node_id,
        int32_t next1,
        int32_t next2,
        int32_t next3,
        int32_t output_path_id,
        int32_t source_mask,
        int32_t cost
    ) {
        if (static_cast<size_t>(entry_count_ + 1) * 10u >= stamps_.size() * 6u) {
            rehash(stamps_.size() * 2u);
        }
        const uint32_t mask = static_cast<uint32_t>(stamps_.size() - 1u);
        uint32_t slot = hashKey(node_id, next1, next2, next3, output_path_id, source_mask) & mask;
        while (true) {
            if (stamps_[slot] != generation_) {
                stamps_[slot] = generation_;
                entries_[slot] = {node_id, next1, next2, next3, output_path_id, source_mask, cost};
                ++entry_count_;
                return true;
            }
            auto& e = entries_[slot];
            if (e.node_id == node_id &&
                e.next1 == next1 &&
                e.next2 == next2 &&
                e.next3 == next3 &&
                e.output_path_id == output_path_id &&
                e.source_mask == source_mask) {
                if (cost < e.cost) {
                    e.cost = cost;
                    return true;
                }
                return false;
            }
            slot = (slot + 1u) & mask;
        }
    }

    bool containsExactCost(
        int32_t node_id,
        int32_t next1,
        int32_t next2,
        int32_t next3,
        int32_t output_path_id,
        int32_t source_mask,
        int32_t cost
    ) const {
        const uint32_t mask = static_cast<uint32_t>(stamps_.size() - 1u);
        uint32_t slot = hashKey(node_id, next1, next2, next3, output_path_id, source_mask) & mask;
        while (true) {
            if (stamps_[slot] != generation_) return false;
            const auto& e = entries_[slot];
            if (e.node_id == node_id &&
                e.next1 == next1 &&
                e.next2 == next2 &&
                e.next3 == next3 &&
                e.output_path_id == output_path_id &&
                e.source_mask == source_mask) {
                return e.cost == cost;
            }
            slot = (slot + 1u) & mask;
        }
    }

    void shrinkIfOversized() {
        if (stamps_.capacity() > 16384u || entries_.capacity() > 16384u) {
            stamps_.assign(2048u, 0);
            stamps_.shrink_to_fit();
            entries_.resize(2048u);
            entries_.shrink_to_fit();
            generation_ = 1;
            entry_count_ = 0;
        }
    }

private:
    struct Entry {
        int32_t node_id;
        int32_t next1;
        int32_t next2;
        int32_t next3;
        int32_t output_path_id;
        int32_t source_mask;
        int32_t cost;
    };

    static inline uint32_t hashKey(
        int32_t node_id,
        int32_t next1,
        int32_t next2,
        int32_t next3,
        int32_t output_path_id,
        int32_t source_mask
    ) {
        uint32_t h = static_cast<uint32_t>(node_id);
        h = 31u * h + static_cast<uint32_t>(next1);
        h = 31u * h + static_cast<uint32_t>(next2);
        h = 31u * h + static_cast<uint32_t>(next3);
        h = 31u * h + static_cast<uint32_t>(output_path_id);
        h = 31u * h + static_cast<uint32_t>(source_mask);
        h ^= (h >> 16);
        h *= 0x85ebca6bu;
        return h ^ (h >> 13);
    }

    void resize(size_t cap) {
        stamps_.assign(cap, 0);
        entries_.resize(cap);
        generation_ = 1;
        entry_count_ = 0;
    }

    void rehash(size_t new_cap) {
        std::vector<uint32_t> old_stamps = std::move(stamps_);
        std::vector<Entry> old_entries = std::move(entries_);
        uint32_t old_gen = generation_;
        stamps_.assign(new_cap, 0);
        entries_.resize(new_cap);
        generation_ = 1;
        entry_count_ = 0;
        const uint32_t mask = static_cast<uint32_t>(new_cap - 1u);
        for (size_t i = 0; i < old_stamps.size(); ++i) {
            if (old_stamps[i] != old_gen) continue;
            const auto& e = old_entries[i];
            uint32_t slot = hashKey(e.node_id, e.next1, e.next2, e.next3, e.output_path_id, e.source_mask) & mask;
            while (stamps_[slot] == generation_) slot = (slot + 1u) & mask;
            stamps_[slot] = generation_;
            entries_[slot] = e;
            ++entry_count_;
        }
    }

    std::vector<uint32_t> stamps_;
    std::vector<Entry> entries_;
    uint32_t generation_ = 1;
    int32_t entry_count_ = 0;
};

struct QueueElement {
    int32_t node_id;
    int32_t priority_cost;
    int32_t backward_cost;
    int32_t next_elem_idx; // -1 if none
    int32_t output_path_id;
    int32_t source_mask;
    uint32_t insertion_order;
    int32_t spos;
    int16_t len;
    int32_t tie_rank;
};

inline bool queueLess(const QueueElement& a, const QueueElement& b) {
    if (a.priority_cost != b.priority_cost) return a.priority_cost < b.priority_cost;
    if (a.spos != b.spos) return a.spos < b.spos;
    if (a.len != b.len) return a.len < b.len;
    if (a.node_id != b.node_id && a.tie_rank != b.tie_rank) return a.tie_rank < b.tie_rank;
    return a.insertion_order < b.insertion_order;
}

class PathMinHeap {
public:
    void clear() { heap_.clear(); }
    bool empty() const { return heap_.empty(); }

    void push(int32_t elem_idx, const std::vector<QueueElement>& pool) {
        size_t idx = heap_.size();
        heap_.push_back(elem_idx);
        const QueueElement& elem = pool[static_cast<size_t>(elem_idx)];
        while (idx > 0) {
            size_t parent = (idx - 1u) >> 1u;
            int32_t parent_idx = heap_[parent];
            if (!queueLess(elem, pool[static_cast<size_t>(parent_idx)])) break;
            heap_[idx] = parent_idx;
            idx = parent;
        }
        heap_[idx] = elem_idx;
    }

    int32_t pop(const std::vector<QueueElement>& pool) {
        int32_t result = heap_[0];
        int32_t last_idx = heap_.back();
        heap_.pop_back();
        const size_t sz = heap_.size();
        if (sz > 0) {
            const QueueElement& last = pool[static_cast<size_t>(last_idx)];
            size_t idx = 0;
            size_t half = sz >> 1u;
            while (idx < half) {
                size_t child = (idx << 1u) + 1u;
                int32_t child_idx = heap_[child];
                size_t right = child + 1u;
                if (right < sz) {
                    int32_t right_idx = heap_[right];
                    if (queueLess(pool[static_cast<size_t>(right_idx)], pool[static_cast<size_t>(child_idx)])) {
                        child = right;
                        child_idx = right_idx;
                    }
                }
                if (!queueLess(pool[static_cast<size_t>(child_idx)], last)) break;
                heap_[idx] = child_idx;
                idx = child;
            }
            heap_[idx] = last_idx;
        }
        return result;
    }

    void shrinkIfOversized() {
        if (heap_.capacity() > 8192u) {
            heap_.clear();
            heap_.shrink_to_fit();
        }
    }

private:
    std::vector<int32_t> heap_;
};

inline bool ruleFeatureMatches(
    int32_t req_word_class,
    int32_t req_left_id,
    int32_t req_right_id,
    int32_t node_id,
    const LatticeInput& in
) {
    if (req_word_class != 0 && in.node_word_class[node_id] != req_word_class) return false;
    if (req_left_id >= 0 && static_cast<int32_t>(in.node_l[node_id]) != req_left_id) return false;
    if (req_right_id >= 0 && static_cast<int32_t>(in.node_r[node_id]) != req_right_id) return false;
    return true;
}

inline int32_t scoreNgramRules(
    const LatticeInput& in,
    bool has_wildcard_curr_rules,
    int32_t prev_id,
    int32_t curr_id,
    int32_t next1_id,
    int32_t next2_id,
    int32_t next3_id
) {
    if (in.num_ngram_rules == 0) return 0;
    if (!has_wildcard_curr_rules && in.node_word_class[curr_id] == 0) return 0;
    if ((in.node_flags[prev_id] & kFlagBos) != 0 || (in.node_flags[curr_id] & kFlagEos) != 0) {
        return 0;
    }
    const bool has_next1 = next1_id >= 0 && (in.node_flags[next1_id] & kFlagEos) == 0;
    const bool has_next2 = has_next1 && next2_id >= 0 && (in.node_flags[next2_id] & kFlagEos) == 0;
    const bool has_next3 = has_next2 && next3_id >= 0 && (in.node_flags[next3_id] & kFlagEos) == 0;

    int64_t total = 0;
    for (int32_t r = 0; r < in.num_ngram_rules; ++r) {
        const FlatNgramRule& rule = in.ngram_rules[r];
        if (rule.order >= 3 && !has_next1) continue;
        if (rule.order >= 4 && !has_next2) continue;
        if (rule.order >= 5 && !has_next3) continue;

        if (!ruleFeatureMatches(rule.word_class[1], rule.left_id[1], rule.right_id[1], curr_id, in)) continue;
        if (!ruleFeatureMatches(rule.word_class[0], rule.left_id[0], rule.right_id[0], prev_id, in)) continue;
        if (rule.order >= 3 && !ruleFeatureMatches(rule.word_class[2], rule.left_id[2], rule.right_id[2], next1_id, in)) continue;
        if (rule.order >= 4 && !ruleFeatureMatches(rule.word_class[3], rule.left_id[3], rule.right_id[3], next2_id, in)) continue;
        if (rule.order >= 5 && !ruleFeatureMatches(rule.word_class[4], rule.left_id[4], rule.right_id[4], next3_id, in)) continue;
        total += rule.adjustment;
    }
    if (total > INT32_MAX) return INT32_MAX;
    if (total < INT32_MIN) return INT32_MIN;
    return static_cast<int32_t>(total);
}

struct SolverScratch {
    CharPathArena char_arena;
    StateCostTable state_table;
    PathMinHeap heap;
    std::vector<QueueElement> pool;
    std::vector<int32_t> pos_lists;
    std::vector<int32_t> non_pred_tmp;
    std::vector<int32_t> tail_pred_tmp;
    std::unordered_map<int32_t, int32_t> found_path_ids;
    std::unordered_set<int32_t> rejected_path_ids;
    nbest_filter::FilterState filter_state;

    void shrinkIfOversized() {
        char_arena.shrinkIfOversized();
        state_table.shrinkIfOversized();
        heap.shrinkIfOversized();
        filter_state.shrinkIfOversized();
        if (pool.capacity() > 8192u) {
            pool.clear();
            pool.shrink_to_fit();
            pool.reserve(2048u);
        }
        if (pos_lists.capacity() > 1024u) {
            pos_lists.clear();
            pos_lists.shrink_to_fit();
        }
        if (non_pred_tmp.capacity() > 1024u) {
            non_pred_tmp.clear();
            non_pred_tmp.shrink_to_fit();
        }
        if (tail_pred_tmp.capacity() > 1024u) {
            tail_pred_tmp.clear();
            tail_pred_tmp.shrink_to_fit();
        }
        if (found_path_ids.bucket_count() > 1024u) {
            std::unordered_map<int32_t, int32_t>().swap(found_path_ids);
        } else {
            found_path_ids.clear();
        }
        if (rejected_path_ids.bucket_count() > 1024u) {
            std::unordered_set<int32_t>().swap(rejected_path_ids);
        } else {
            rejected_path_ids.clear();
        }
    }
};

} // namespace

// --- NativeConnectionMatrix ---

NativeConnectionMatrix::NativeConnectionMatrix()
    : instance_id_(nextNativeInstanceId()) {}

bool NativeConnectionMatrix::loadCompact(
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
) {
    if (!data || data_size == 0 || matrix_size <= 0) return false;
    is_dense_ = false;
    matrix_size_ = matrix_size;
    chunk_bits_size_ = chunk_bits_size;
    dense_costs_.clear();
    data_.assign(data, data + data_size);
    default_costs_.resize(static_cast<size_t>(matrix_size));
    for (int32_t i = 0; i < matrix_size; ++i) {
        default_costs_[static_cast<size_t>(i)] = static_cast<uint16_t>(default_costs[i]);
    }
    chunk_bits_offsets_.assign(chunk_bits_offsets, chunk_bits_offsets + matrix_size);
    compact_bits_offsets_.assign(compact_bits_offsets, compact_bits_offsets + matrix_size);
    values_offsets_.assign(values_offsets, values_offsets + matrix_size);
    chunk_rank_starts_.assign(chunk_rank_starts, chunk_rank_starts + matrix_size);
    compact_rank_starts_.assign(compact_rank_starts, compact_rank_starts + matrix_size);
    rank_prefixes_.assign(rank_prefixes, rank_prefixes + rank_prefixes_size);
    for (uint32_t i = 0; i < kCacheSize; ++i) {
        cache_entries_[i].store(0ULL, std::memory_order_relaxed);
    }
    return true;
}

bool NativeConnectionMatrix::loadDense(const int16_t* costs, int32_t matrix_size) {
    if (!costs || matrix_size <= 0) return false;
    is_dense_ = true;
    matrix_size_ = matrix_size;
    data_.clear();
    dense_costs_.assign(costs, costs + static_cast<size_t>(matrix_size) * matrix_size);
    return true;
}

int32_t NativeConnectionMatrix::rank1(
    int32_t data_offset,
    int32_t bit_position,
    int32_t rank_start
) const {
    const int32_t byte_position = bit_position >> 3;
    const int32_t rank_block = byte_position / kRankBlockBytes;
    int32_t result = rank_prefixes_[static_cast<size_t>(rank_start + rank_block)];
    const int32_t first_word = (rank_block * kRankBlockBytes) >> 2;
    const int32_t last_full_word = bit_position >> 5;
    const uint8_t* base = data_.data() + data_offset;
    for (int32_t w = first_word; w < last_full_word; ++w) {
        result += __builtin_popcount(readU32LE(base + (w << 2)));
    }
    const int32_t rem = bit_position & 31;
    if (rem > 0) {
        const uint32_t mask = (1u << rem) - 1u;
        result += __builtin_popcount(readU32LE(base + (last_full_word << 2)) & mask);
    }
    return result;
}

int32_t NativeConnectionMatrix::lookupCompact(int32_t rid, int32_t lid) const {
    const int32_t chunk_bit_pos = lid >> 3;
    const int32_t chunk_off = chunk_bits_offsets_[static_cast<size_t>(rid)];
    if (((data_[static_cast<size_t>(chunk_off + (chunk_bit_pos >> 3))] >> (chunk_bit_pos & 7)) & 1u) == 0u) {
        return static_cast<int32_t>(default_costs_[static_cast<size_t>(rid)]);
    }
    const int32_t compact_bit_pos =
        rank1(chunk_off, chunk_bit_pos, chunk_rank_starts_[static_cast<size_t>(rid)]) * 8 + (lid & 7);
    const int32_t compact_off = compact_bits_offsets_[static_cast<size_t>(rid)];
    if (((data_[static_cast<size_t>(compact_off + (compact_bit_pos >> 3))] >> (compact_bit_pos & 7)) & 1u) == 0u) {
        return static_cast<int32_t>(default_costs_[static_cast<size_t>(rid)]);
    }
    const int32_t value_pos =
        rank1(compact_off, compact_bit_pos, compact_rank_starts_[static_cast<size_t>(rid)]);
    return static_cast<int32_t>(readU16LE(data_.data() + values_offsets_[static_cast<size_t>(rid)] + value_pos * 2));
}

int32_t NativeConnectionMatrix::cost(int32_t rid, int32_t lid) const {
    if (rid < 0 || lid < 0 || rid >= matrix_size_ || lid >= matrix_size_) {
        return 0;
    }
    if (is_dense_) {
        return static_cast<int32_t>(dense_costs_[static_cast<size_t>(rid) * matrix_size_ + lid]);
    }
    const uint32_t tagged_key = static_cast<uint32_t>((rid << 16) | lid) + 1u;
    const uint32_t bucket = (static_cast<uint32_t>(rid) * 2053u + static_cast<uint32_t>(lid)) & kCacheMask;
    const uint64_t entry = cache_entries_[bucket].load(std::memory_order_relaxed);
    if (static_cast<uint32_t>(entry >> 32) == tagged_key) {
        return static_cast<int32_t>(static_cast<uint32_t>(entry));
    }
    const int32_t val = lookupCompact(rid, lid);
    const uint64_t packed = (static_cast<uint64_t>(tagged_key) << 32) | static_cast<uint32_t>(val);
    cache_entries_[bucket].store(packed, std::memory_order_relaxed);
    return val;
}

// --- NativeLexicalScorer ---

NativeLexicalScorer::NativeLexicalScorer()
    : instance_id_(nextNativeInstanceId()) {}

bool NativeLexicalScorer::load(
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
) {
    if (vocab_size <= 0 || dim <= 0 || !u_quant || !u_scale || !v_quant || !v_scale) return false;
    vocab_size_ = vocab_size;
    dim_ = dim;
    ppmi_unit_ = max_ppmi / 255.0f;
    neutral_bias_ = neutral_bias;
    cost_scale_ = cost_scale;
    max_bonus_cost_ = max_bonus_cost;
    max_penalty_cost_ = max_penalty_cost;
    svd_fallback_weight_ = svd_fallback_weight;
    svd_min_score_ = svd_min_score;

    if (exact_keys && exact_vals && exact_count > 0) {
        exact_keys_.assign(exact_keys, exact_keys + exact_count);
        exact_vals_.assign(exact_vals, exact_vals + exact_count);
    } else {
        exact_keys_.clear();
        exact_vals_.clear();
    }
    // Build CSR row offsets by prev_lex_id = key >> 15 for O(1) cache-line-local exact lookup.
    exact_row_offsets_.assign(static_cast<size_t>(vocab_size) + 1u, 0);
    if (!exact_keys_.empty()) {
        int32_t cur_idx = 0;
        const int32_t total = static_cast<int32_t>(exact_keys_.size());
        for (int32_t row = 0; row < vocab_size; ++row) {
            exact_row_offsets_[static_cast<size_t>(row)] = cur_idx;
            while (cur_idx < total && (exact_keys_[static_cast<size_t>(cur_idx)] >> 15) <= row) {
                ++cur_idx;
            }
        }
        exact_row_offsets_[static_cast<size_t>(vocab_size)] = total;
    }
    for (uint32_t i = 0; i < kLexCacheSize; ++i) {
        lex_cache_[i].store(0ULL, std::memory_order_relaxed);
    }
    const size_t mat_sz = static_cast<size_t>(vocab_size) * static_cast<size_t>(dim);
    u_quant_.assign(u_quant, u_quant + mat_sz);
    u_scale_.assign(u_scale, u_scale + vocab_size);
    v_quant_.assign(v_quant, v_quant + mat_sz);
    v_scale_.assign(v_scale, v_scale + vocab_size);
    return true;
}

float NativeLexicalScorer::rawDot(int32_t prev_lex_id, int32_t curr_lex_id) const {
    const int8_t* u = u_quant_.data() + static_cast<size_t>(prev_lex_id) * dim_;
    const int8_t* v = v_quant_.data() + static_cast<size_t>(curr_lex_id) * dim_;
    int32_t acc;
#if CONV_CAN_RUNTIME_DOTPROD
    if (hasArmDotProd()) {
        acc = dotInt8DotProd(u, v, dim_);
    } else {
        acc = dotInt8Fallback(u, v, dim_);
    }
#else
    acc = dotInt8Fallback(u, v, dim_);
#endif
    return static_cast<float>(acc) * (u_scale_[prev_lex_id] * v_scale_[curr_lex_id]);
}

int32_t NativeLexicalScorer::computeEdgeCost(int32_t prev_lex_id, int32_t curr_lex_id) const {
    float ppmi = 0.0f;
    bool matched_exact = false;
    if (!exact_keys_.empty()) {
        const int32_t row_start = exact_row_offsets_[static_cast<size_t>(prev_lex_id)];
        const int32_t row_end = exact_row_offsets_[static_cast<size_t>(prev_lex_id) + 1u];
        if (row_start < row_end) {
            const int32_t key = (prev_lex_id << 15) | curr_lex_id;
            const int32_t row_len = row_end - row_start;
            if (row_len <= 16) {
                const int32_t* p = exact_keys_.data() + row_start;
                for (int32_t i = 0; i < row_len; ++i) {
                    if (p[i] == key) {
                        ppmi = static_cast<float>(exact_vals_[static_cast<size_t>(row_start + i)]) * ppmi_unit_;
                        matched_exact = true;
                        break;
                    }
                    if (p[i] > key) break;
                }
            } else {
                const int32_t* beg = exact_keys_.data() + row_start;
                const int32_t* end = exact_keys_.data() + row_end;
                const int32_t* it = std::lower_bound(beg, end, key);
                if (it != end && *it == key) {
                    const size_t idx = static_cast<size_t>(it - exact_keys_.data());
                    ppmi = static_cast<float>(exact_vals_[idx]) * ppmi_unit_;
                    matched_exact = true;
                }
            }
        }
    }
    if (!matched_exact) {
        const float svd = rawDot(prev_lex_id, curr_lex_id) * svd_fallback_weight_;
        ppmi = (svd >= svd_min_score_) ? svd : 0.0f;
    }
    const float shifted = ppmi - neutral_bias_;
    if (shifted <= 0.0f && max_penalty_cost_ <= 0) return 0;
    const int32_t raw_cost = static_cast<int32_t>(-shifted * cost_scale_);
    if (raw_cost < -max_bonus_cost_) return -max_bonus_cost_;
    if (raw_cost > max_penalty_cost_) return max_penalty_cost_;
    return raw_cost;
}

int32_t NativeLexicalScorer::edgeCost(int32_t prev_lex_id, int32_t curr_lex_id) const {
    if (static_cast<uint32_t>(prev_lex_id) >= static_cast<uint32_t>(vocab_size_) ||
        static_cast<uint32_t>(curr_lex_id) >= static_cast<uint32_t>(vocab_size_)) {
        return 0;
    }
    const uint32_t tagged_key = static_cast<uint32_t>((prev_lex_id << 15) | curr_lex_id) + 1u;
    const uint32_t bucket = (static_cast<uint32_t>(prev_lex_id) * 2053u + static_cast<uint32_t>(curr_lex_id)) & kLexCacheMask;
    const uint64_t entry = lex_cache_[bucket].load(std::memory_order_relaxed);
    if (static_cast<uint32_t>(entry >> 32) == tagged_key) {
        return static_cast<int32_t>(static_cast<uint32_t>(entry));
    }
    const int32_t val = computeEdgeCost(prev_lex_id, curr_lex_id);
    const uint64_t packed = (static_cast<uint64_t>(tagged_key) << 32) | static_cast<uint32_t>(val);
    lex_cache_[bucket].store(packed, std::memory_order_relaxed);
    return val;
}

// --- NativeViterbiAStar ---

NativeMozcSegmenter::NativeMozcSegmenter()
    : instance_id_(nextNativeInstanceId()) {}

bool solveViterbiAStar(const LatticeInput& in, LatticeOutput& out) {
    if (!in.conn || in.num_nodes <= 0 || in.length < 0) return false;

    thread_local SolverScratch scratch;
    struct SolverScratchShrinkGuard {
        SolverScratch& s;
        ~SolverScratchShrinkGuard() { s.shrinkIfOversized(); }
    } shrink_guard{scratch};
    const int32_t num_positions = in.length + 2; // 0 .. length + 1
    const bool use_lex = (in.lex != nullptr && in.lex->isReady());

    // Working per-position active node lists (exact mirror of MutableMap<Int, MutableList<Node>>)
    std::vector<int32_t> cur_offsets(static_cast<size_t>(num_positions + 1));
    std::vector<int32_t> cur_counts(static_cast<size_t>(num_positions));
    std::vector<int32_t> active_nodes(static_cast<size_t>(in.num_nodes));

    const auto pathEdgeCost = [&](int32_t prev, int32_t curr) {
        const int32_t rid = in.node_r[prev], lid = in.node_l[curr];
        const int32_t edge = in.conn->cost(rid, lid);
        if (in.node_spos[prev] != 0 || rid == 0 || in.node_len[curr] < 2 ||
            in.node_l[prev] != rid || in.node_r[curr] != lid || !in.pos_class_table ||
            !in.node_corr_mask || in.node_corr_mask[prev] || in.node_corr_mask[curr] ||
            (in.node_flags[prev] & in.node_flags[curr] & kFlagSystem) == 0) {
            return edge;
        }
        const int32_t adjusted = initialParticleEdgeCost(*in.conn, *in.pos_class_table, rid, lid, edge);
        if (adjusted == edge || nbest_filter::detail::isPureHiragana(
                in.tango_utf16 + in.tango_offsets[curr], in.tango_lens[curr])) return edge;
        if (in.pos_class_table->flagsFor(lid) & pos_flags::kAdjective) {
            return in.node_spos[curr] + in.node_len[curr] == in.length ? adjusted : edge;
        }
        if (in.pos_class_table->flagsFor(lid) & pos_flags::kConjImperative) {
            const auto* costs = in.node_raw_score ? in.node_raw_score : in.node_adj_score;
            const int32_t start = in.node_spos[curr];
            for (int32_t end = start + 1; end < start + in.node_len[curr]; ++end) {
                for (int32_t j = 0; j < cur_counts[end]; ++j) {
                    const int32_t id = active_nodes[cur_offsets[end] + j];
                    if (in.node_spos[id] != 0 || costs[id] > costs[prev] ||
                        !(in.node_flags[id] & kFlagSystem) || in.node_corr_mask[id] ||
                        !independentInitialWord(*in.pos_class_table, in.node_l[id])) continue;
                    if (nbest_filter::detail::isPureHiragana(
                            in.tango_utf16 + in.tango_offsets[id], in.tango_lens[id])) return edge;
                }
            }
        }
        return adjusted;
    };

    // Initialize outputs
    out.node_f.assign(in.node_f_in, in.node_f_in + in.num_nodes);
    out.node_prev.assign(in.node_prev_in, in.node_prev_in + in.num_nodes);
    out.node_last_lex.assign(in.node_last_lex_in, in.node_last_lex_in + in.num_nodes);

    for (int32_t p = 0; p < num_positions; ++p) {
        cur_offsets[p] = in.pos_offsets[p];
        cur_counts[p] = in.pos_offsets[p + 1] - in.pos_offsets[p];
    }
    cur_offsets[num_positions] = in.pos_offsets[num_positions];
    for (int32_t i = 0; i < in.num_nodes; ++i) {
        active_nodes[i] = i;
    }

    // Find BOS node ID (at position 0)
    int32_t bos_id = -1;
    if (cur_counts[0] > 0) {
        bos_id = active_nodes[cur_offsets[0]];
        if (use_lex && in.start_position <= 1) {
            out.node_last_lex[bos_id] = -1;
        }
    }

    // --- Phase 1: Forward DP ---
    const auto t_fwd0 = Clock::now();
    const int32_t start_pos = std::max<int32_t>(1, in.start_position);
    for (int32_t i = start_pos; i <= in.length + 1; ++i) {
        const int32_t p_start = cur_offsets[i];
        const int32_t p_count = cur_counts[i];
        if (p_count <= 0) continue;

        for (int32_t k = 0; k < p_count; ++k) {
            const int32_t node_id = active_nodes[p_start + k];
            const bool is_eos = (in.node_flags[node_id] & kFlagEos) != 0;
            const int32_t node_score = in.node_adj_score[node_id];
            const int32_t node_l = static_cast<int32_t>(in.node_l[node_id]);
            const int32_t curr_lex_id = (use_lex && i <= in.length) ? in.node_lex_id[node_id] : -1;
            const bool is_bridge = (use_lex && i <= in.length && curr_lex_id < 0 &&
                (in.node_flags[node_id] & kFlagIsBridge) != 0);

            // getPrevNodes(graph, node, i)
            int32_t prev_pos = is_eos ? (i - 1) : (i - static_cast<int32_t>(in.node_len[node_id]));
            bool use_bos_only = ((i - static_cast<int32_t>(in.node_len[node_id])) == 0);

            int32_t best_score = INT32_MAX;
            int32_t best_prev = -1;

            if (use_bos_only) {
                if (bos_id >= 0) {
                    const int32_t edge_cost = in.conn->cost(static_cast<int32_t>(in.node_r[bos_id]), node_l);
                    const int32_t lex_cost = (curr_lex_id >= 0 && out.node_last_lex[bos_id] >= 0)
                        ? in.lex->edgeCost(out.node_last_lex[bos_id], curr_lex_id)
                        : 0;
                    const int32_t temp_cost = out.node_f[bos_id] + node_score + edge_cost + lex_cost;
                    if (temp_cost < best_score) {
                        best_score = temp_cost;
                        best_prev = bos_id;
                    }
                }
            } else if (prev_pos >= 0 && prev_pos < num_positions) {
                const int32_t prev_start = cur_offsets[prev_pos];
                const int32_t prev_count = cur_counts[prev_pos];
                for (int32_t p = 0; p < prev_count; ++p) {
                    const int32_t prev_id = active_nodes[prev_start + p];
                    const int32_t edge_cost = pathEdgeCost(prev_id, node_id);
                    const int32_t lex_cost = (curr_lex_id >= 0 && out.node_last_lex[prev_id] >= 0)
                        ? in.lex->edgeCost(out.node_last_lex[prev_id], curr_lex_id)
                        : 0;
                    const int32_t temp_cost = out.node_f[prev_id] + node_score + edge_cost + lex_cost;
                    if (temp_cost < best_score) {
                        best_score = temp_cost;
                        best_prev = prev_id;
                    }
                }
            }

            out.node_prev[node_id] = best_prev;
            out.node_f[node_id] = best_score;
            if (use_lex) {
                if (curr_lex_id >= 0) {
                    out.node_last_lex[node_id] = curr_lex_id;
                } else if (is_bridge) {
                    out.node_last_lex[node_id] = (best_prev >= 0) ? out.node_last_lex[best_prev] : -1;
                } else {
                    out.node_last_lex[node_id] = -1;
                }
            }
        }

        // Beam pruning (exact match of FindPath.forwardDp lines 1538-1564)
        if (i <= in.length && p_count > in.beam_width) {
            bool has_tail_pred = false;
            if (i == in.length) {
                for (int32_t k = 0; k < p_count; ++k) {
                    if ((in.node_flags[active_nodes[p_start + k]] & kFlagTailPred) != 0) {
                        has_tail_pred = true;
                        break;
                    }
                }
            }
            if (has_tail_pred) {
                scratch.non_pred_tmp.clear();
                scratch.tail_pred_tmp.clear();
                for (int32_t k = 0; k < p_count; ++k) {
                    int32_t nid = active_nodes[p_start + k];
                    if ((in.node_flags[nid] & kFlagTailPred) != 0) {
                        scratch.tail_pred_tmp.push_back(nid);
                    } else {
                        scratch.non_pred_tmp.push_back(nid);
                    }
                }
                auto cmpF = [&](int32_t a, int32_t b) { return out.node_f[a] < out.node_f[b]; };
                std::stable_sort(scratch.non_pred_tmp.begin(), scratch.non_pred_tmp.end(), cmpF);
                std::stable_sort(scratch.tail_pred_tmp.begin(), scratch.tail_pred_tmp.end(), cmpF);
                const int32_t non_pred_keep = std::min<int32_t>(static_cast<int32_t>(scratch.non_pred_tmp.size()), in.beam_width);
                const int32_t tail_beam = std::min<int32_t>(in.beam_width, in.max_tail_pred_beam);
                const int32_t tail_keep = std::min<int32_t>(static_cast<int32_t>(scratch.tail_pred_tmp.size()), tail_beam);
                int32_t dst = p_start;
                for (int32_t k = 0; k < non_pred_keep; ++k) active_nodes[dst++] = scratch.non_pred_tmp[k];
                for (int32_t k = 0; k < tail_keep; ++k) active_nodes[dst++] = scratch.tail_pred_tmp[k];
                cur_counts[i] = non_pred_keep + tail_keep;
            } else {
                auto cmpF = [&](int32_t a, int32_t b) { return out.node_f[a] < out.node_f[b]; };
                std::stable_sort(
                    active_nodes.begin() + p_start,
                    active_nodes.begin() + p_start + p_count,
                    cmpF
                );
                cur_counts[i] = in.beam_width;
            }
        }
    }
    const auto t_fwd1 = Clock::now();
    out.forward_dp_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(t_fwd1 - t_fwd0).count();

    // Export surviving (beam-pruned) positions back to Kotlin
    out.surviving_pos_offsets.resize(static_cast<size_t>(num_positions + 1));
    out.surviving_node_ids.clear();
    out.surviving_node_ids.reserve(static_cast<size_t>(in.num_nodes));
    for (int32_t p = 0; p < num_positions; ++p) {
        out.surviving_pos_offsets[p] = static_cast<int32_t>(out.surviving_node_ids.size());
        const int32_t p_start = cur_offsets[p];
        const int32_t p_count = cur_counts[p];
        for (int32_t k = 0; k < p_count; ++k) {
            out.surviving_node_ids.push_back(active_nodes[p_start + k]);
        }
    }
    out.surviving_pos_offsets[num_positions] = static_cast<int32_t>(out.surviving_node_ids.size());

    // --- Phase 2: Backward K-best A* ---
    const auto t_bwd0 = Clock::now();
    scratch.char_arena.reset();
    scratch.state_table.clear();
    scratch.heap.clear();
    scratch.pool.clear();
    scratch.found_path_ids.clear();
    scratch.rejected_path_ids.clear();
    scratch.filter_state.begin(in.search_count, in.input_utf16, in.input_len, in.has_left_context);

    out.path_node_ids.clear();
    out.path_offsets.clear();
    out.path_offsets.push_back(0);
    out.path_costs.clear();
    out.path_flags.clear();

    int32_t eos_pos = in.length + 1;
    if (cur_counts[eos_pos] <= 0) {
        out.backward_astar_ns = 0;
        out.queue_elements = 0;
        out.state_rejections = 0;
        return true;
    }

    uint32_t insertion_seq = 0;
    int32_t state_rejections = 0;
    const int32_t eos_id = active_nodes[cur_offsets[eos_pos]];
    scratch.pool.push_back(QueueElement{
        eos_id,
        0,
        0,
        -1,
        0,
        0,
        insertion_seq++,
        in.node_spos[eos_id],
        in.node_len[eos_id],
        in.node_tie_rank[eos_id],
    });
    scratch.heap.push(0, scratch.pool);

    int32_t non_pred_count = 0;
    int32_t tail_pred_count = 0;
    int32_t distinct_bos_paths = 0;
    bool matched_any_standalone = false;
    bool has_fallback = false;
    int32_t first_retries = 0;
    std::vector<int32_t> fallback_nodes;
    int32_t fallback_cost = 0;
    int32_t fallback_path_id = 0;
    int32_t fallback_source_mask = 0;
    bool fallback_is_tail_pred = false;
    bool fallback_standalone_hit = false;
    std::vector<int32_t> path_tmp;
    path_tmp.reserve(32);

    auto fillFilterNodes = [&](const std::vector<int32_t>& nids, std::vector<nbest_filter::FilterNode>& dst) {
        dst.clear();
        dst.reserve(nids.size());
        for (int32_t nid : nids) {
            const int32_t raw_flags = in.node_flags[nid];
            const int32_t raw_src = (raw_flags >> 8) & 0xFF;
            uint8_t norm_src = 0u;
            if ((raw_src & 1) != 0) norm_src |= nbest_filter::kSrcLearned;
            if ((raw_src & 2) != 0) norm_src |= nbest_filter::kSrcUser;
            if ((raw_flags & kFlagUnknown) != 0) norm_src |= nbest_filter::kSrcUnknown;
            dst.push_back(nbest_filter::FilterNode{
                in.node_spos[nid],
                in.node_spos[nid] + static_cast<int32_t>(in.node_len[nid]),
                static_cast<int32_t>(in.node_l[nid]),
                static_cast<int32_t>(in.node_r[nid]),
                in.node_raw_score ? in.node_raw_score[nid] : in.node_adj_score[nid],
                in.node_corr_mask ? in.node_corr_mask[nid] : 0,
                norm_src,
                in.tango_utf16 + in.tango_offsets[nid],
                in.tango_lens[nid],
            });
        }
    };
    auto isAllUserOrLearned = [](const std::vector<nbest_filter::FilterNode>& nodes) -> bool {
        if (nodes.empty()) return false;
        for (const auto& nd : nodes) {
            if ((nd.src_mask & (nbest_filter::kSrcUser | nbest_filter::kSrcLearned)) == 0u) return false;
        }
        return true;
    };
    auto emitPath = [&](
        const std::vector<int32_t>& nodes,
        int32_t cost,
        int32_t path_id,
        int32_t src_mask,
        bool is_tail_pred,
        bool s_hit
    ) {
        auto inserted = scratch.found_path_ids.emplace(path_id, -1);
        if (!inserted.second) {
            if (s_hit && inserted.first->second >= 0) {
                out.path_flags[static_cast<size_t>(inserted.first->second)] |= 2;
            }
            return;
        }
        ++distinct_bos_paths;
        const bool should_keep = !in.tail_pred_active || !is_tail_pred || (tail_pred_count < in.max_tail_pred_kept);
        if (should_keep) {
            const int32_t out_idx = static_cast<int32_t>(out.path_flags.size());
            inserted.first->second = out_idx;
            for (int32_t nid : nodes) {
                out.path_node_ids.push_back(nid);
            }
            out.path_offsets.push_back(static_cast<int32_t>(out.path_node_ids.size()));
            out.path_costs.push_back(cost);
            const int32_t pflags = (src_mask << 8) |
                (is_tail_pred ? 1 : 0) |
                (s_hit ? 2 : 0);
            out.path_flags.push_back(pflags);
            if (is_tail_pred) ++tail_pred_count;
            else ++non_pred_count;
        }
    };
    auto shouldStopAfterBosPop = [&]() -> bool {
        const int32_t kept_count = static_cast<int32_t>(out.path_costs.size());
        const bool tail_quota_ok = !in.tail_pred_active ||
            non_pred_count >= in.min_required_non_pred ||
            distinct_bos_paths >= in.max_tail_pred_pops;
        return (kept_count >= in.search_count && tail_quota_ok) ||
            (in.tail_pred_active && distinct_bos_paths >= in.max_tail_pred_pops) ||
            (!in.disable_early_standalone_break && !in.tail_pred_active && kept_count >= in.n && matched_any_standalone);
    };
    auto flushFallback = [&]() {
        if (!has_fallback || scratch.filter_state.has_top1) return;
        has_fallback = false;
        fillFilterNodes(fallback_nodes, scratch.filter_state.node_buf);
        nbest_filter::recordTop1(
            scratch.filter_state,
            scratch.filter_state.node_buf.data(),
            scratch.filter_state.node_buf.size(),
            fallback_cost,
            in.conn,
            in.mozc_segmenter,
            in.pos_class_table
        );
        emitPath(fallback_nodes, fallback_cost, fallback_path_id, fallback_source_mask, fallback_is_tail_pred, fallback_standalone_hit);
    };

    bool has_wildcard_curr_rules = false;
    for (int32_t r = 0; r < in.num_ngram_rules; ++r) {
        if (in.ngram_rules[r].word_class[1] == 0) {
            has_wildcard_curr_rules = true;
            break;
        }
    }

    while (!scratch.heap.empty()) {
        const int32_t elem_idx = scratch.heap.pop(scratch.pool);
        const QueueElement elem = scratch.pool[static_cast<size_t>(elem_idx)];
        const int32_t curr_id = elem.node_id;

        // isCurrentBestBackwardState
        if (elem.next_elem_idx >= 0) {
            const QueueElement& n1 = scratch.pool[static_cast<size_t>(elem.next_elem_idx)];
            const int32_t n2_id = (n1.next_elem_idx >= 0) ? scratch.pool[static_cast<size_t>(n1.next_elem_idx)].node_id : -1;
            const int32_t n3_id = (n1.next_elem_idx >= 0 && scratch.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx >= 0)
                ? scratch.pool[static_cast<size_t>(scratch.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx)].node_id
                : -1;
            if (!scratch.state_table.containsExactCost(
                    curr_id, n1.node_id, n2_id, n3_id,
                    elem.output_path_id, elem.source_mask, elem.backward_cost)) {
                continue;
            }
        }

        if ((in.node_flags[curr_id] & kFlagBos) != 0) {
            // Reached BOS! Check canonical outputPathId dedup (exact match with foundStrings.add(string))
            bool standalone_hit = false;
            if (elem.next_elem_idx >= 0) {
                const QueueElement& single = scratch.pool[static_cast<size_t>(elem.next_elem_idx)];
                if (single.next_elem_idx >= 0 &&
                    (in.node_flags[scratch.pool[static_cast<size_t>(single.next_elem_idx)].node_id] & kFlagEos) != 0 &&
                    (in.node_flags[single.node_id] & kFlagStandaloneMatch) != 0) {
                    standalone_hit = true;
                    matched_any_standalone = true;
                }
            }

            auto existing = scratch.found_path_ids.find(elem.output_path_id);
            if (existing != scratch.found_path_ids.end()) {
                if (standalone_hit && existing->second >= 0) {
                    out.path_flags[static_cast<size_t>(existing->second)] |= 2;
                }
                if (shouldStopAfterBosPop()) break;
                continue;
            }

            bool is_tail_pred = false;
            path_tmp.clear();
            int32_t walk = elem.next_elem_idx;
            while (walk >= 0) {
                const int32_t nid = scratch.pool[static_cast<size_t>(walk)].node_id;
                if ((in.node_flags[nid] & kFlagEos) != 0) break;
                if ((in.node_flags[nid] & kFlagTailPred) != 0) is_tail_pred = true;
                path_tmp.push_back(nid);
                walk = scratch.pool[static_cast<size_t>(walk)].next_elem_idx;
            }

            fillFilterNodes(path_tmp, scratch.filter_state.node_buf);
            if (scratch.filter_state.has_top1 &&
                path_tmp.size() >= 2 &&
                !standalone_hit &&
                // A personal segment can change the verdict for the same surface.
                (elem.source_mask & (nbest_filter::kSrcUser | nbest_filter::kSrcLearned)) == 0 &&
                scratch.rejected_path_ids.count(elem.output_path_id) != 0) {
                continue;
            }
            if (!scratch.filter_state.has_top1) {
                const bool within_retry_window = !has_fallback ||
                    ((elem.priority_cost - fallback_cost <= nbest_filter::kTop1RetryCostCap) &&
                     (first_retries < nbest_filter::kMaxFirstPathRetries));
                if (within_retry_window) {
                    const bool clean_top1 = standalone_hit || isAllUserOrLearned(scratch.filter_state.node_buf) ||
                        nbest_filter::passesTop1HardMorphotactics(
                            scratch.filter_state.node_buf.data(),
                            scratch.filter_state.node_buf.size(),
                            in.pos_class_table,
                            in.input_utf16,
                            in.input_len,
                            scratch.filter_state.input_has_digit
                        );
                    if (clean_top1) {
                        nbest_filter::recordTop1(
                            scratch.filter_state,
                            scratch.filter_state.node_buf.data(),
                            scratch.filter_state.node_buf.size(),
                            elem.priority_cost,
                            in.conn,
                            in.mozc_segmenter,
                            in.pos_class_table
                        );
                        has_fallback = false;
                        emitPath(path_tmp, elem.priority_cost, elem.output_path_id, elem.source_mask, is_tail_pred, standalone_hit);
                        if (shouldStopAfterBosPop()) break;
                        continue;
                    } else if (!has_fallback) {
                        has_fallback = true;
                        first_retries = 0;
                        fallback_nodes = path_tmp;
                        fallback_cost = elem.priority_cost;
                        fallback_path_id = elem.output_path_id;
                        fallback_source_mask = elem.source_mask;
                        fallback_is_tail_pred = is_tail_pred;
                        fallback_standalone_hit = standalone_hit;
                        continue;
                    } else {
                        ++first_retries;
                        if (first_retries < nbest_filter::kMaxFirstPathRetries) {
                            continue;
                        }
                        flushFallback();
                        if (shouldStopAfterBosPop()) break;
                        if (elem.output_path_id == fallback_path_id) {
                            if (standalone_hit) {
                                auto fb_it = scratch.found_path_ids.find(fallback_path_id);
                                if (fb_it != scratch.found_path_ids.end() && fb_it->second >= 0) {
                                    out.path_flags[static_cast<size_t>(fb_it->second)] |= 2;
                                }
                            }
                            continue;
                        }
                        fillFilterNodes(path_tmp, scratch.filter_state.node_buf);
                    }
                } else {
                    flushFallback();
                    if (shouldStopAfterBosPop()) break;
                    if (elem.output_path_id == fallback_path_id) {
                        if (standalone_hit) {
                            auto fb_it = scratch.found_path_ids.find(fallback_path_id);
                            if (fb_it != scratch.found_path_ids.end() && fb_it->second >= 0) {
                                out.path_flags[static_cast<size_t>(fb_it->second)] |= 2;
                            }
                        }
                        continue;
                    }
                    fillFilterNodes(path_tmp, scratch.filter_state.node_buf);
                }
            }

            const nbest_filter::Verdict verdict = nbest_filter::evaluateCandidate(
                scratch.filter_state,
                scratch.filter_state.node_buf.data(),
                scratch.filter_state.node_buf.size(),
                elem.priority_cost,
                in.conn,
                in.mozc_segmenter,
                in.pos_class_table,
                in.input_utf16,
                in.input_len,
                standalone_hit,
                /*count_trial_and_allow_stop=*/true,
                /*allow_stop_enumeration=*/true
            );
            if (verdict == nbest_filter::Verdict::kStopEnumeration) {
                break;
            }
            if (verdict == nbest_filter::Verdict::kBadCandidate) {
                if (path_tmp.size() >= 2) {
                    scratch.rejected_path_ids.insert(elem.output_path_id);
                }
                continue;
            }

            emitPath(path_tmp, elem.priority_cost, elem.output_path_id, elem.source_mask, is_tail_pred, standalone_hit);
            if (shouldStopAfterBosPop()) {
                break;
            }
            continue;
        }

        // Expand predecessors: getPrevNodes2(graph, curr, curr.sPos)
        const bool curr_is_eos = (in.node_flags[curr_id] & kFlagEos) != 0;
        const int32_t prev_pos = curr_is_eos ? (in.node_spos[curr_id] - 1) : in.node_spos[curr_id];
        if (prev_pos < 0 || prev_pos >= num_positions) continue;

        const int32_t prev_start = cur_offsets[prev_pos];
        const int32_t prev_count = cur_counts[prev_pos];
        if (prev_count <= 0) continue;

        const int32_t next1_id = (elem.next_elem_idx >= 0) ? scratch.pool[static_cast<size_t>(elem.next_elem_idx)].node_id : -1;
        const int32_t next2_idx = (elem.next_elem_idx >= 0) ? scratch.pool[static_cast<size_t>(elem.next_elem_idx)].next_elem_idx : -1;
        const int32_t next2_id = (next2_idx >= 0) ? scratch.pool[static_cast<size_t>(next2_idx)].node_id : -1;
        const int32_t next3_idx = (next2_idx >= 0) ? scratch.pool[static_cast<size_t>(next2_idx)].next_elem_idx : -1;
        const int32_t next3_id = (next3_idx >= 0) ? scratch.pool[static_cast<size_t>(next3_idx)].node_id : -1;

        const int32_t curr_l = static_cast<int32_t>(in.node_l[curr_id]);
        const int32_t curr_adj = in.node_adj_score[curr_id];
        const int32_t curr_lex_id = (use_lex && !curr_is_eos) ? in.node_lex_id[curr_id] : -1;

        for (int32_t p = 0; p < prev_count; ++p) {
            const int32_t prev_id = active_nodes[prev_start + p];
            if (in.mozc_segmenter != nullptr && in.mozc_boundary_mode != 0) {
                if (!in.mozc_segmenter->isEdgeAllowed(
                        in.node_flags[prev_id],
                        static_cast<int32_t>(in.node_r[prev_id]),
                        in.node_flags[curr_id],
                        curr_l,
                        in.mozc_boundary_mode)) {
                    continue;
                }
            }
            const int32_t edge_cost = pathEdgeCost(prev_id, curr_id);
            const int32_t lex_cost = (curr_lex_id >= 0 && out.node_last_lex[prev_id] >= 0)
                ? in.lex->edgeCost(out.node_last_lex[prev_id], curr_lex_id)
                : 0;
            const int32_t ngram_cost = scoreNgramRules(in, has_wildcard_curr_rules, prev_id, curr_id, next1_id, next2_id, next3_id);
            const int32_t local_cost = edge_cost + curr_adj + lex_cost + ngram_cost;
            const int32_t backward_cost = elem.backward_cost + local_cost;

            const bool prev_is_bos = (in.node_flags[prev_id] & kFlagBos) != 0;
            const int32_t output_path_id = prev_is_bos
                ? elem.output_path_id
                : scratch.char_arena.prepend(
                      in.tango_utf16 + in.tango_offsets[prev_id],
                      in.tango_lens[prev_id],
                      elem.output_path_id
                  );
            const int32_t prev_src_mask = (in.node_flags[prev_id] >> 8) & 0xFF;
            const int32_t source_mask = elem.source_mask | prev_src_mask;

            if (!scratch.state_table.putIfLower(
                    prev_id, curr_id, next1_id, next2_id,
                    output_path_id, source_mask, backward_cost)) {
                ++state_rejections;
                continue;
            }

            const int32_t digit_pen = scratch.char_arena.containsDigit(output_path_id) ? 2000 : 0;
            const int32_t priority_cost = backward_cost + out.node_f[prev_id] + digit_pen;
            const int32_t new_elem_idx = static_cast<int32_t>(scratch.pool.size());
            scratch.pool.push_back(QueueElement{
                prev_id,
                priority_cost,
                backward_cost,
                elem_idx,
                output_path_id,
                source_mask,
                insertion_seq++,
                in.node_spos[prev_id],
                in.node_len[prev_id],
                in.node_tie_rank[prev_id],
            });
            scratch.heap.push(new_elem_idx, scratch.pool);
        }
    }

    if (has_fallback && !scratch.filter_state.has_top1) {
        flushFallback();
    }

    const auto t_bwd1 = Clock::now();
    out.backward_astar_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(t_bwd1 - t_bwd0).count();
    out.queue_elements = static_cast<int32_t>(scratch.pool.size());
    out.state_rejections = state_rejections;
    return true;
}

} // namespace converter_native
