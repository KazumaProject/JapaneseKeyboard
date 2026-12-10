#pragma once

#include <cstdint>
#include <cstddef>
#include <vector>

namespace converter_native {

struct SysNgramNodeView {
    int32_t spos;
    int32_t len;
    int16_t l;
    const uint16_t* tango;
    int32_t tango_len;
};

/**
 * Open-addressed 64-bit hash set mirroring Kotlin `PackedSystemNgramDictionary.LongHashSet`.
 */
class SysNgramU64Set {
public:
    SysNgramU64Set() : values_(16, 0ull) {}

    void add(uint64_t value);
    bool contains(uint64_t value) const;
    size_t memoryBytes() const { return values_.capacity() * sizeof(uint64_t); }

private:
    static inline uint32_t mix(uint64_t value) {
        value = (value ^ (value >> 33)) * 0xff51afd7ed558ccdULL;
        value = (value ^ (value >> 33)) * 0xc4ceb9fe1a85ec53ULL;
        return static_cast<uint32_t>(value ^ (value >> 33));
    }

    void grow();

    std::vector<uint64_t> values_;
    bool contains_zero_ = false;
    size_t entry_count_ = 0;
};

/**
 * Native C++17 reader for one packed system n-gram binary blob (v3 n-gram, v4 unigram, v5 standalone).
 * 100% bit-exact port of Kotlin `PackedSystemNgramDictionary`.
 */
class PackedSystemNgramTable {
public:
    bool load(const uint8_t* data, size_t size, bool standalone);

    int32_t ruleCount() const { return rule_count_; }
    int32_t maxKeyBytes() const { return max_key_bytes_; }
    size_t memoryBytes() const;

    bool matchesStandaloneNode(
        const SysNgramNodeView& node,
        const uint16_t* input_u16,
        int32_t input_len,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;

    bool matchesSingleNode(
        const SysNgramNodeView& node,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;

    bool matches(
        const SysNgramNodeView& node0,
        const SysNgramNodeView& node1,
        const SysNgramNodeView* node2,
        const SysNgramNodeView* node3,
        const SysNgramNodeView* node4,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;

    bool mayMatchFirstPair(const SysNgramNodeView& node0, const SysNgramNodeView& node1) const;
    bool mayMatchFirstNode(const SysNgramNodeView& node) const;

    static int32_t utf16JavaHash(const uint16_t* s, int32_t len);

private:
    static constexpr uint32_t kMagic = 0x4A4B4E47u;
    static constexpr int32_t kVersion = 3;
    static constexpr int32_t kUnigramVersion = 4;
    static constexpr int32_t kStandaloneVersion = 5;
    static constexpr int32_t kHeaderSize = 80;
    static constexpr int32_t kBlockSize = 16;
    static constexpr int32_t kMaxBucketCount = 65536;
    static constexpr int32_t kHashEntrySize = 10;
    static constexpr int32_t kKindWord = 1;
    static constexpr int32_t kKindPos = 2;
    static constexpr int32_t kKindAny = 3;
    static constexpr uint64_t kLow48Mask = 0x0000ffffffffffffULL;
    static constexpr uint64_t kFnvOffset = 0xcbf29ce484222325ULL;
    static constexpr uint64_t kFnvPrime = 0x00000100000001b3ULL;
    static constexpr uint64_t kMix1 = 0xff51afd7ed558ccdULL;
    static constexpr uint64_t kMix2 = 0xc4ceb9fe1a85ec53ULL;

    int32_t getIntLE(int32_t offset) const;
    uint64_t readUInt48(int32_t offset) const;
    bool readUVarint(const uint8_t* src, int32_t limit, int32_t& pos, int32_t& out_val) const;
    int32_t decodeRecord(int32_t record_id, uint8_t* target) const;
    bool contains(const uint8_t* query, int32_t query_len, uint8_t* record_buf) const;
    int32_t encodeQuery(
        uint8_t* target,
        int32_t target_cap,
        int32_t signature,
        const SysNgramNodeView& node0,
        const SysNgramNodeView& node1,
        const SysNgramNodeView* node2,
        const SysNgramNodeView* node3,
        const SysNgramNodeView* node4
    ) const;
    bool matchesUnigramNode(
        const SysNgramNodeView& node,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;
    int32_t coarsePos(int16_t left_id) const;
    static uint64_t hash64(const uint8_t* data, int32_t len);
    static uint64_t pairKey(int32_t first, int32_t second);
    static int32_t utf8StringHash(const uint8_t* src, int32_t start, int32_t len);
    static int32_t utf8Length(const uint16_t* s, int32_t len);
    static int32_t writeUtf8(const uint16_t* s, int32_t len, uint8_t* dst, int32_t pos);
    static int32_t writeUVarint(uint8_t* dst, int32_t cap, int32_t pos, int32_t value);
    static bool isBosOrEos(const uint16_t* s, int32_t len);

    std::vector<uint8_t> bytes_;
    bool standalone_ = false;
    int32_t format_version_ = 0;
    int32_t rule_count_ = 0;
    int32_t context_count_ = 0;
    int32_t signature_count_ = 0;
    int32_t max_key_bytes_ = 0;
    int32_t block_size_ = 0;
    int32_t signatures_offset_ = 0;
    int32_t contexts_offset_ = 0;
    int32_t bucket_offsets_offset_ = 0;
    int32_t hash_entries_offset_ = 0;
    int32_t block_offsets_offset_ = 0;
    int32_t records_offset_ = 0;
    int32_t bucket_count_ = 0;
    int32_t bucket_bits_ = 0;

    SysNgramU64Set first_node_values_[4];
    bool has_first_node_kind_[4] = {false, false, false, false};
    std::vector<int32_t> first_node_kind_keys_;

    SysNgramU64Set first_pair_hashes_[16];
    bool has_first_pair_kind_[16] = {};
    std::vector<int32_t> first_pair_kind_keys_;
};

/**
 * Composite native system n-gram dictionary (v3 n-gram + v4 unigram + v5 standalone).
 * Mirrors `CompositeSystemNgramDictionary` and `KanaKanjiEngine.matchResidentSystemNgram`.
 */
class NativeSystemNgramDictionary {
public:
    bool addTable(const uint8_t* data, size_t size, bool standalone);

    bool empty() const { return total_rule_count_ == 0 || tables_.empty(); }
    int32_t ruleCount() const { return total_rule_count_; }
    int32_t maxKeyBytes() const { return max_key_bytes_; }
    size_t memoryBytes() const;

    bool matchesStandaloneNode(
        const SysNgramNodeView& node,
        const uint16_t* input_u16,
        int32_t input_len,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;

    bool matchesSingleNode(
        const SysNgramNodeView& node,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;

    bool matches(
        const SysNgramNodeView& node0,
        const SysNgramNodeView& node1,
        const SysNgramNodeView* node2,
        const SysNgramNodeView* node3,
        const SysNgramNodeView* node4,
        uint8_t* query_buf,
        uint8_t* record_buf
    ) const;

    bool mayMatchFirstPair(const SysNgramNodeView& node0, const SysNgramNodeView& node1) const;
    bool mayMatchFirstNode(const SysNgramNodeView& node) const;

private:
    std::vector<PackedSystemNgramTable> tables_;
    int32_t total_rule_count_ = 0;
    int32_t max_key_bytes_ = 1;
};

} // namespace converter_native
