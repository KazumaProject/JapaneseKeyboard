#include "system_ngram_native.h"

#include <cstring>

namespace converter_native {

void SysNgramU64Set::add(uint64_t value) {
    if (value == 0ull) {
        if (!contains_zero_) {
            contains_zero_ = true;
            ++entry_count_;
        }
        return;
    }
    if ((entry_count_ + 1) * 10 >= values_.size() * 6) {
        grow();
    }
    const size_t mask = values_.size() - 1;
    size_t slot = static_cast<size_t>(mix(value)) & mask;
    while (values_[slot] != 0ull) {
        if (values_[slot] == value) return;
        slot = (slot + 1) & mask;
    }
    values_[slot] = value;
    ++entry_count_;
}

bool SysNgramU64Set::contains(uint64_t value) const {
    if (value == 0ull) return contains_zero_;
    const size_t mask = values_.size() - 1;
    size_t slot = static_cast<size_t>(mix(value)) & mask;
    while (true) {
        const uint64_t cur = values_[slot];
        if (cur == 0ull) return false;
        if (cur == value) return true;
        slot = (slot + 1) & mask;
    }
}

void SysNgramU64Set::grow() {
    std::vector<uint64_t> next(values_.size() * 2, 0ull);
    const size_t mask = next.size() - 1;
    for (uint64_t v : values_) {
        if (v != 0ull) {
            size_t slot = static_cast<size_t>(mix(v)) & mask;
            while (next[slot] != 0ull) {
                slot = (slot + 1) & mask;
            }
            next[slot] = v;
        }
    }
    values_.swap(next);
}

int32_t PackedSystemNgramTable::getIntLE(int32_t offset) const {
    const uint8_t* p = bytes_.data() + offset;
    const uint32_t v =
        static_cast<uint32_t>(p[0]) |
        (static_cast<uint32_t>(p[1]) << 8) |
        (static_cast<uint32_t>(p[2]) << 16) |
        (static_cast<uint32_t>(p[3]) << 24);
    return static_cast<int32_t>(v);
}

uint64_t PackedSystemNgramTable::readUInt48(int32_t offset) const {
    const uint8_t* p = bytes_.data() + offset;
    return static_cast<uint64_t>(p[0]) |
        (static_cast<uint64_t>(p[1]) << 8) |
        (static_cast<uint64_t>(p[2]) << 16) |
        (static_cast<uint64_t>(p[3]) << 24) |
        (static_cast<uint64_t>(p[4]) << 32) |
        (static_cast<uint64_t>(p[5]) << 40);
}

bool PackedSystemNgramTable::readUVarint(
    const uint8_t* src,
    int32_t limit,
    int32_t& pos,
    int32_t& out_val
) const {
    int32_t shift = 0;
    uint32_t val = 0;
    while (true) {
        if (pos >= limit || shift > 28) return false;
        const uint8_t b = src[pos++];
        val |= static_cast<uint32_t>(b & 0x7fu) << shift;
        if ((b & 0x80u) == 0u) {
            out_val = static_cast<int32_t>(val);
            return true;
        }
        shift += 7;
    }
}

int32_t PackedSystemNgramTable::utf16JavaHash(const uint16_t* s, int32_t len) {
    uint32_t h = 0;
    for (int32_t i = 0; i < len; ++i) {
        h = h * 31u + static_cast<uint32_t>(s[i]);
    }
    return static_cast<int32_t>(h);
}

int32_t PackedSystemNgramTable::utf8StringHash(const uint8_t* src, int32_t start, int32_t len) {
    uint32_t h = 0;
    int32_t pos = start;
    const int32_t end = start + len;
    while (pos < end) {
        const uint32_t first = src[pos++];
        uint32_t cp = 0;
        if (first < 0x80u) {
            cp = first;
        } else if (first < 0xe0u) {
            if (pos >= end) return 0;
            const uint32_t b1 = src[pos];
            pos += 1;
            cp = ((first & 0x1fu) << 6) | (b1 & 0x3fu);
        } else if (first < 0xf0u) {
            if (pos + 1 >= end) return 0;
            const uint32_t b1 = src[pos];
            const uint32_t b2 = src[pos + 1];
            pos += 2;
            cp = ((first & 0x0fu) << 12) |
                ((b1 & 0x3fu) << 6) |
                (b2 & 0x3fu);
        } else {
            if (pos + 2 >= end) return 0;
            const uint32_t b1 = src[pos];
            const uint32_t b2 = src[pos + 1];
            const uint32_t b3 = src[pos + 2];
            pos += 3;
            cp = ((first & 0x07u) << 18) |
                ((b1 & 0x3fu) << 12) |
                ((b2 & 0x3fu) << 6) |
                (b3 & 0x3fu);
        }
        if (cp < 0x10000u) {
            h = h * 31u + cp;
        } else {
            const uint32_t adj = cp - 0x10000u;
            h = h * 31u + (0xd800u | (adj >> 10));
            h = h * 31u + (0xdc00u | (adj & 0x3ffu));
        }
    }
    return static_cast<int32_t>(h);
}

int32_t PackedSystemNgramTable::utf8Length(const uint16_t* s, int32_t len) {
    int32_t out = 0;
    for (int32_t i = 0; i < len; ++i) {
        const uint16_t c = s[i];
        if (c < 0x80u) {
            out += 1;
        } else if (c < 0x800u) {
            out += 2;
        } else if (c >= 0xd800u && c <= 0xdbffu && i + 1 < len && s[i + 1] >= 0xdc00u && s[i + 1] <= 0xdfffu) {
            out += 4;
            ++i;
        } else {
            out += 3;
        }
    }
    return out;
}

int32_t PackedSystemNgramTable::writeUtf8(const uint16_t* s, int32_t len, uint8_t* dst, int32_t pos) {
    for (int32_t i = 0; i < len; ++i) {
        uint32_t cp = s[i];
        if (cp >= 0xd800u && cp <= 0xdbffu && i + 1 < len && s[i + 1] >= 0xdc00u && s[i + 1] <= 0xdfffu) {
            cp = 0x10000u + (((cp - 0xd800u) << 10) | (static_cast<uint32_t>(s[++i]) - 0xdc00u));
        }
        if (cp < 0x80u) {
            dst[pos++] = static_cast<uint8_t>(cp);
        } else if (cp < 0x800u) {
            dst[pos++] = static_cast<uint8_t>(0xc0u | (cp >> 6));
            dst[pos++] = static_cast<uint8_t>(0x80u | (cp & 0x3fu));
        } else if (cp < 0x10000u) {
            dst[pos++] = static_cast<uint8_t>(0xe0u | (cp >> 12));
            dst[pos++] = static_cast<uint8_t>(0x80u | ((cp >> 6) & 0x3fu));
            dst[pos++] = static_cast<uint8_t>(0x80u | (cp & 0x3fu));
        } else {
            dst[pos++] = static_cast<uint8_t>(0xf0u | (cp >> 18));
            dst[pos++] = static_cast<uint8_t>(0x80u | ((cp >> 12) & 0x3fu));
            dst[pos++] = static_cast<uint8_t>(0x80u | ((cp >> 6) & 0x3fu));
            dst[pos++] = static_cast<uint8_t>(0x80u | (cp & 0x3fu));
        }
    }
    return pos;
}

int32_t PackedSystemNgramTable::writeUVarint(uint8_t* dst, int32_t cap, int32_t pos, int32_t value) {
    uint32_t rem = static_cast<uint32_t>(value);
    while (rem >= 0x80u) {
        if (pos >= cap) return -1;
        dst[pos++] = static_cast<uint8_t>((rem & 0x7fu) | 0x80u);
        rem >>= 7;
    }
    if (pos >= cap) return -1;
    dst[pos++] = static_cast<uint8_t>(rem);
    return pos;
}

uint64_t PackedSystemNgramTable::hash64(const uint8_t* data, int32_t len) {
    uint64_t h = kFnvOffset;
    for (int32_t i = 0; i < len; ++i) {
        h = (h ^ static_cast<uint64_t>(data[i])) * kFnvPrime;
    }
    h = (h ^ (h >> 33)) * kMix1;
    h = (h ^ (h >> 33)) * kMix2;
    return h ^ (h >> 33);
}

uint64_t PackedSystemNgramTable::pairKey(int32_t first, int32_t second) {
    return (static_cast<uint64_t>(static_cast<uint32_t>(first)) << 32) ^
        static_cast<uint64_t>(static_cast<uint32_t>(second));
}

bool PackedSystemNgramTable::isBosOrEos(const uint16_t* s, int32_t len) {
    if (len != 3 || !s) return false;
    return (s[0] == 'B' && s[1] == 'O' && s[2] == 'S') ||
        (s[0] == 'E' && s[1] == 'O' && s[2] == 'S');
}

int32_t PackedSystemNgramTable::coarsePos(int16_t left_id) const {
    const int32_t cid = static_cast<int32_t>(left_id);
    if (cid < 0 || cid >= context_count_) return -1;
    return static_cast<int32_t>(bytes_[static_cast<size_t>(contexts_offset_ + cid)]);
}

int32_t PackedSystemNgramTable::decodeRecord(int32_t record_id, uint8_t* target) const {
    if (record_id < 0 || record_id >= rule_count_) return -1;
    const int32_t block = record_id / block_size_;
    const int32_t within = record_id % block_size_;
    const int32_t rel_block_off = getIntLE(block_offsets_offset_ + block * 4);
    const int32_t total_size = static_cast<int32_t>(bytes_.size());
    if (rel_block_off < 0 || rel_block_off > total_size - records_offset_) return -1;
    int32_t pos = records_offset_ + rel_block_off;
    int32_t len = 0;
    if (!readUVarint(bytes_.data(), total_size, pos, len)) return -1;
    if (len < 0 || len > max_key_bytes_ || pos + len > total_size) return -1;
    std::memcpy(target, bytes_.data() + pos, static_cast<size_t>(len));
    pos += len;
    for (int32_t i = 1; i <= within; ++i) {
        int32_t prefix = 0;
        int32_t suffix = 0;
        if (!readUVarint(bytes_.data(), total_size, pos, prefix)) return -1;
        if (!readUVarint(bytes_.data(), total_size, pos, suffix)) return -1;
        if (prefix < 0 || suffix < 0 || prefix + suffix > max_key_bytes_ || pos + suffix > total_size) {
            return -1;
        }
        std::memcpy(target + prefix, bytes_.data() + pos, static_cast<size_t>(suffix));
        pos += suffix;
        len = prefix + suffix;
    }
    return len;
}

bool PackedSystemNgramTable::load(const uint8_t* data, size_t size, bool standalone) {
    if (!data || size < static_cast<size_t>(kHeaderSize)) return false;
    bytes_.assign(data, data + size);
    standalone_ = standalone;

    const uint32_t magic = static_cast<uint32_t>(getIntLE(0));
    if (magic != kMagic) return false;
    format_version_ = getIntLE(4);
    if (standalone_) {
        if (format_version_ != kStandaloneVersion) return false;
    } else {
        if (format_version_ != kVersion && format_version_ != kUnigramVersion) return false;
    }
    rule_count_ = getIntLE(8);
    context_count_ = getIntLE(12);
    const int32_t pos_count = getIntLE(16);
    signature_count_ = getIntLE(20);
    max_key_bytes_ = getIntLE(24);
    block_size_ = getIntLE(28);
    signatures_offset_ = getIntLE(32);
    contexts_offset_ = getIntLE(36);
    bucket_offsets_offset_ = getIntLE(40);
    hash_entries_offset_ = getIntLE(44);
    block_offsets_offset_ = getIntLE(48);
    records_offset_ = getIntLE(52);
    const int32_t declared_size = getIntLE(56);
    bucket_count_ = getIntLE(64);
    const int32_t block_count = getIntLE(68);

    if (declared_size != static_cast<int32_t>(size)) return false;
    if (rule_count_ <= 0 || context_count_ <= 0 || pos_count < 1 || pos_count > 255) return false;
    if (signature_count_ < 1 || signature_count_ > rule_count_) return false;
    if (block_size_ != kBlockSize || max_key_bytes_ <= 0) return false;
    if (bucket_count_ < 256 || bucket_count_ > kMaxBucketCount || (bucket_count_ & (bucket_count_ - 1)) != 0) {
        return false;
    }
    if (block_count != (rule_count_ + block_size_ - 1) / block_size_) return false;

    const int64_t expected_contexts = static_cast<int64_t>(signatures_offset_) + static_cast<int64_t>(signature_count_) * 4LL;
    const int64_t expected_bucket_offsets = (expected_contexts + context_count_ + 3LL) & ~3LL;
    const int64_t expected_hash_entries = expected_bucket_offsets + static_cast<int64_t>(bucket_count_ + 1) * 4LL;
    const int64_t expected_block_offsets = expected_hash_entries + static_cast<int64_t>(rule_count_) * kHashEntrySize;
    const int64_t expected_records = expected_block_offsets + static_cast<int64_t>(block_count + 1) * 4LL;
    if (signatures_offset_ != kHeaderSize ||
        contexts_offset_ != expected_contexts ||
        bucket_offsets_offset_ != expected_bucket_offsets ||
        hash_entries_offset_ != expected_hash_entries ||
        block_offsets_offset_ != expected_block_offsets ||
        records_offset_ != expected_records ||
        records_offset_ > declared_size) {
        return false;
    }

    bucket_bits_ = __builtin_ctz(static_cast<unsigned int>(bucket_count_));

    // Build prefilter sets (matching Kotlin PackedSystemNgramDictionary init)
    std::vector<uint8_t> rec(static_cast<size_t>(max_key_bytes_));
    auto readPrefixFeature = [&](int32_t start, int32_t rec_len, int32_t kind, int32_t& out_val, int32_t& next_pos) -> bool {
        if (kind == kKindWord) {
            int32_t pos = start;
            int32_t byte_len = 0;
            if (!readUVarint(rec.data(), rec_len, pos, byte_len)) return false;
            if (byte_len < 0 || pos + byte_len > rec_len) return false;
            out_val = utf8StringHash(rec.data(), pos, byte_len);
            next_pos = pos + byte_len;
            return true;
        } else if (kind == kKindPos) {
            if (start >= rec_len) return false;
            out_val = static_cast<int32_t>(rec[static_cast<size_t>(start)]);
            next_pos = start + 1;
            return true;
        } else if (kind == kKindAny) {
            out_val = 0;
            next_pos = start;
            return true;
        }
        return false;
    };

    for (int32_t rid = 0; rid < rule_count_; ++rid) {
        const int32_t rec_len = decodeRecord(rid, rec.data());
        if (rec_len < 2) return false;
        const int32_t sig = static_cast<int32_t>(rec[0]) | (static_cast<int32_t>(rec[1]) << 8);
        const int32_t first_kind = (sig >> 3) & 0x3;
        int32_t first_val = 0;
        int32_t pos = 2;
        if (!readPrefixFeature(pos, rec_len, first_kind, first_val, pos)) return false;
        // Match Kotlin: first.value.toLong() (sign-extended int32 -> uint64!)
        const uint64_t first_u64 = static_cast<uint64_t>(static_cast<int64_t>(first_val));
        first_node_values_[first_kind].add(first_u64);
        has_first_node_kind_[first_kind] = true;

        if (format_version_ == kVersion) {
            const int32_t second_kind = (sig >> 5) & 0x3;
            int32_t second_val = 0;
            int32_t next_pos = pos;
            if (!readPrefixFeature(pos, rec_len, second_kind, second_val, next_pos)) return false;
            const int32_t kind_key = (first_kind << 2) | second_kind;
            first_pair_hashes_[kind_key].add(pairKey(first_val, second_val));
            has_first_pair_kind_[kind_key] = true;
        }
    }

    first_node_kind_keys_.clear();
    for (int32_t k = 0; k < 4; ++k) {
        if (has_first_node_kind_[k]) first_node_kind_keys_.push_back(k);
    }
    first_pair_kind_keys_.clear();
    for (int32_t k = 0; k < 16; ++k) {
        if (has_first_pair_kind_[k]) first_pair_kind_keys_.push_back(k);
    }
    return true;
}

size_t PackedSystemNgramTable::memoryBytes() const {
    size_t total = bytes_.capacity();
    for (int i = 0; i < 4; ++i) total += first_node_values_[i].memoryBytes();
    for (int i = 0; i < 16; ++i) total += first_pair_hashes_[i].memoryBytes();
    return total;
}

bool PackedSystemNgramTable::contains(const uint8_t* query, int32_t query_len, uint8_t* record_buf) const {
    const uint64_t hash = hash64(query, query_len);
    const int32_t bucket = static_cast<int32_t>((hash >> (64 - bucket_bits_)) & static_cast<uint64_t>(bucket_count_ - 1));
    const uint64_t wanted = hash & kLow48Mask;
    int32_t low = getIntLE(bucket_offsets_offset_ + bucket * 4);
    const int32_t bucket_end = getIntLE(bucket_offsets_offset_ + (bucket + 1) * 4);
    if (low < 0 || bucket_end < low || bucket_end > rule_count_) return false;
    int32_t high = bucket_end - 1;
    int32_t first = -1;
    while (low <= high) {
        const int32_t mid = low + ((high - low) >> 1);
        const uint64_t val = readUInt48(hash_entries_offset_ + mid * kHashEntrySize);
        if (val < wanted) {
            low = mid + 1;
        } else if (val > wanted) {
            high = mid - 1;
        } else {
            first = mid;
            high = mid - 1;
        }
    }
    if (first < 0) return false;
    for (int32_t entry = first; entry < bucket_end; ++entry) {
        const int32_t offset = hash_entries_offset_ + entry * kHashEntrySize;
        if (readUInt48(offset) != wanted) break;
        const int32_t record_id = getIntLE(offset + 6);
        const int32_t rec_len = decodeRecord(record_id, record_buf);
        if (rec_len == query_len && std::memcmp(query, record_buf, static_cast<size_t>(query_len)) == 0) {
            return true;
        }
    }
    return false;
}

int32_t PackedSystemNgramTable::encodeQuery(
    uint8_t* target,
    int32_t target_cap,
    int32_t signature,
    const SysNgramNodeView& node0,
    const SysNgramNodeView& node1,
    const SysNgramNodeView* node2,
    const SysNgramNodeView* node3,
    const SysNgramNodeView* node4
) const {
    if (target_cap < 2) return -1;
    int32_t pos = 0;
    target[pos++] = static_cast<uint8_t>(signature & 0xff);
    target[pos++] = static_cast<uint8_t>((signature >> 8) & 0xff);
    const int32_t order = signature & 0x7;
    for (int32_t feature = 0; feature < order; ++feature) {
        const SysNgramNodeView* node = nullptr;
        switch (feature) {
            case 0: node = &node0; break;
            case 1: node = &node1; break;
            case 2: node = node2; break;
            case 3: node = node3; break;
            default: node = node4; break;
        }
        if (!node) return -1;
        const int32_t kind = (signature >> (3 + feature * 2)) & 0x3;
        if (kind == kKindWord) {
            const int32_t u8_len = utf8Length(node->tango, node->tango_len);
            pos = writeUVarint(target, target_cap, pos, u8_len);
            if (pos < 0 || pos + u8_len > target_cap) return -1;
            pos = writeUtf8(node->tango, node->tango_len, target, pos);
        } else if (kind == kKindPos) {
            const int32_t cp = coarsePos(node->l);
            if (cp < 0 || pos >= target_cap) return -1;
            target[pos++] = static_cast<uint8_t>(cp);
        } else if (kind == kKindAny) {
            // no payload
        } else {
            return -1;
        }
    }
    return pos;
}

bool PackedSystemNgramTable::matchesUnigramNode(
    const SysNgramNodeView& node,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    if ((format_version_ != kUnigramVersion && format_version_ != kStandaloneVersion) ||
        isBosOrEos(node.tango, node.tango_len)) {
        return false;
    }
    for (int32_t si = 0; si < signature_count_; ++si) {
        const int32_t sig = getIntLE(signatures_offset_ + si * 4);
        const int32_t qlen = encodeQuery(
            query_buf, max_key_bytes_, sig, node, node, nullptr, nullptr, nullptr
        );
        if (qlen >= 0 && contains(query_buf, qlen, record_buf)) return true;
    }
    return false;
}

bool PackedSystemNgramTable::matchesStandaloneNode(
    const SysNgramNodeView& node,
    const uint16_t* input_u16,
    int32_t input_len,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    if (!standalone_ || input_len <= 0 || !input_u16) return false;
    if (node.spos != 0 || node.len != input_len || node.tango_len != input_len) return false;
    if (std::memcmp(node.tango, input_u16, static_cast<size_t>(input_len) * sizeof(uint16_t)) != 0) {
        return false;
    }
    return matchesUnigramNode(node, query_buf, record_buf);
}

bool PackedSystemNgramTable::matchesSingleNode(
    const SysNgramNodeView& node,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    return !standalone_ && matchesUnigramNode(node, query_buf, record_buf);
}

bool PackedSystemNgramTable::matches(
    const SysNgramNodeView& node0,
    const SysNgramNodeView& node1,
    const SysNgramNodeView* node2,
    const SysNgramNodeView* node3,
    const SysNgramNodeView* node4,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    if (format_version_ != kVersion) return false;
    if (isBosOrEos(node0.tango, node0.tango_len) || isBosOrEos(node1.tango, node1.tango_len)) {
        return false;
    }
    for (int32_t si = 0; si < signature_count_; ++si) {
        const int32_t sig = getIntLE(signatures_offset_ + si * 4);
        const int32_t order = sig & 0x7;
        if (order >= 3 && (!node2 || isBosOrEos(node2->tango, node2->tango_len))) continue;
        if (order >= 4 && (!node3 || isBosOrEos(node3->tango, node3->tango_len))) continue;
        if (order >= 5 && (!node4 || isBosOrEos(node4->tango, node4->tango_len))) continue;
        const int32_t qlen = encodeQuery(
            query_buf, max_key_bytes_, sig, node0, node1, node2, node3, node4
        );
        if (qlen >= 0 && contains(query_buf, qlen, record_buf)) return true;
    }
    return false;
}

bool PackedSystemNgramTable::mayMatchFirstPair(
    const SysNgramNodeView& node0,
    const SysNgramNodeView& node1
) const {
    if (format_version_ != kVersion) return false;
    if (isBosOrEos(node0.tango, node0.tango_len) || isBosOrEos(node1.tango, node1.tango_len)) {
        return false;
    }
    int32_t h0 = 0;
    int32_t h1 = 0;
    bool h0_ready = false;
    bool h1_ready = false;
    for (int32_t kind_key : first_pair_kind_keys_) {
        const int32_t first_kind = kind_key >> 2;
        const int32_t second_kind = kind_key & 0x3;
        int32_t v0 = 0;
        if (first_kind == kKindWord) {
            if (!h0_ready) {
                h0 = utf16JavaHash(node0.tango, node0.tango_len);
                h0_ready = true;
            }
            v0 = h0;
        } else if (first_kind == kKindPos) {
            v0 = coarsePos(node0.l);
            if (v0 < 0) continue;
        } else if (first_kind == kKindAny) {
            v0 = 0;
        } else {
            continue;
        }

        int32_t v1 = 0;
        if (second_kind == kKindWord) {
            if (!h1_ready) {
                h1 = utf16JavaHash(node1.tango, node1.tango_len);
                h1_ready = true;
            }
            v1 = h1;
        } else if (second_kind == kKindPos) {
            v1 = coarsePos(node1.l);
            if (v1 < 0) continue;
        } else if (second_kind == kKindAny) {
            v1 = 0;
        } else {
            continue;
        }

        if (first_pair_hashes_[kind_key].contains(pairKey(v0, v1))) {
            return true;
        }
    }
    return false;
}

bool PackedSystemNgramTable::mayMatchFirstNode(const SysNgramNodeView& node) const {
    if (standalone_ || isBosOrEos(node.tango, node.tango_len)) return false;
    int32_t wh = 0;
    bool wh_ready = false;
    for (int32_t kind : first_node_kind_keys_) {
        int32_t v = 0;
        if (kind == kKindWord) {
            if (!wh_ready) {
                wh = utf16JavaHash(node.tango, node.tango_len);
                wh_ready = true;
            }
            v = wh;
        } else if (kind == kKindPos) {
            v = coarsePos(node.l);
            if (v < 0) continue;
        } else if (kind == kKindAny) {
            v = 0;
        } else {
            continue;
        }
        if (first_node_values_[kind].contains(static_cast<uint64_t>(static_cast<int64_t>(v)))) {
            return true;
        }
    }
    return false;
}

bool NativeSystemNgramDictionary::addTable(const uint8_t* data, size_t size, bool standalone) {
    PackedSystemNgramTable table;
    if (!table.load(data, size, standalone)) return false;
    total_rule_count_ += table.ruleCount();
    if (table.maxKeyBytes() > max_key_bytes_) {
        max_key_bytes_ = table.maxKeyBytes();
    }
    tables_.push_back(std::move(table));
    return true;
}

size_t NativeSystemNgramDictionary::memoryBytes() const {
    size_t total = 0;
    for (const auto& t : tables_) total += t.memoryBytes();
    return total;
}

bool NativeSystemNgramDictionary::matchesStandaloneNode(
    const SysNgramNodeView& node,
    const uint16_t* input_u16,
    int32_t input_len,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    for (const auto& t : tables_) {
        if (t.matchesStandaloneNode(node, input_u16, input_len, query_buf, record_buf)) return true;
    }
    return false;
}

bool NativeSystemNgramDictionary::matchesSingleNode(
    const SysNgramNodeView& node,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    for (const auto& t : tables_) {
        if (t.matchesSingleNode(node, query_buf, record_buf)) return true;
    }
    return false;
}

bool NativeSystemNgramDictionary::matches(
    const SysNgramNodeView& node0,
    const SysNgramNodeView& node1,
    const SysNgramNodeView* node2,
    const SysNgramNodeView* node3,
    const SysNgramNodeView* node4,
    uint8_t* query_buf,
    uint8_t* record_buf
) const {
    for (const auto& t : tables_) {
        if (t.matches(node0, node1, node2, node3, node4, query_buf, record_buf)) return true;
    }
    return false;
}

bool NativeSystemNgramDictionary::mayMatchFirstPair(
    const SysNgramNodeView& node0,
    const SysNgramNodeView& node1
) const {
    for (const auto& t : tables_) {
        if (t.mayMatchFirstPair(node0, node1)) return true;
    }
    return false;
}

bool NativeSystemNgramDictionary::mayMatchFirstNode(const SysNgramNodeView& node) const {
    for (const auto& t : tables_) {
        if (t.mayMatchFirstNode(node)) return true;
    }
    return false;
}

} // namespace converter_native
