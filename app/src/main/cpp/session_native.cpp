#include "session_native.h"

#include <algorithm>
#include <chrono>
#include <climits>
#include <cstring>
#include <fstream>
#include <queue>
#include <unordered_map>

namespace converter_native {
namespace {

using Clock = std::chrono::steady_clock;

inline uint16_t hiraToKataChar(uint16_t ch) {
    if (ch == 0x3094) return 0x30F4;
    if (ch == 0x3065) return 0x30C5;
    if (ch == 0x3090) return 0x30F0;
    if (ch == 0x3091) return 0x30F1;
    if (ch >= 0x3041 && ch <= 0x3093) return static_cast<uint16_t>(ch + 0x60);
    return ch;
}

inline bool isAsciiAlphaU16(uint16_t ch) {
    return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
}

// Exact match of String.hasNConsecutiveChars(4) which uses Regex("(.)\\1{4,}") -> 5+ identical chars.
inline int32_t lastConsecutiveRun5Start(const uint16_t* s, int32_t len) {
    int32_t last = -1;
    int32_t run = 1;
    for (int32_t i = 1; i < len; ++i) {
        if (s[i] == s[i - 1]) {
            ++run;
            if (run >= 5) last = i - 4;
        } else {
            run = 1;
        }
    }
    return last;
}

inline int32_t omissionCharVariations(uint16_t ch, uint16_t out[3]) {
    out[0] = ch;
    switch (ch) {
        case 0x304B: out[1] = 0x304C; return 2;
        case 0x304D: out[1] = 0x304E; return 2;
        case 0x304F: out[1] = 0x3050; return 2;
        case 0x3051: out[1] = 0x3052; return 2;
        case 0x3053: out[1] = 0x3054; return 2;
        case 0x3055: out[1] = 0x3056; return 2;
        case 0x3057: out[1] = 0x3058; return 2;
        case 0x3059: out[1] = 0x305A; return 2;
        case 0x305B: out[1] = 0x305C; return 2;
        case 0x305D: out[1] = 0x305E; return 2;
        case 0x305F: out[1] = 0x3060; return 2;
        case 0x3061: out[1] = 0x3062; return 2;
        case 0x3064: out[1] = 0x3065; out[2] = 0x3063; return 3;
        case 0x3066: out[1] = 0x3067; return 2;
        case 0x3068: out[1] = 0x3069; return 2;
        case 0x306F: out[1] = 0x3070; out[2] = 0x3071; return 3;
        case 0x3072: out[1] = 0x3073; out[2] = 0x3074; return 3;
        case 0x3075: out[1] = 0x3076; out[2] = 0x3077; return 3;
        case 0x3078: out[1] = 0x3079; out[2] = 0x307A; return 3;
        case 0x307B: out[1] = 0x307C; out[2] = 0x307D; return 3;
        case 0x3084: out[1] = 0x3083; return 2;
        case 0x3086: out[1] = 0x3085; return 2;
        case 0x3088: out[1] = 0x3087; return 2;
        case 0x3042: out[1] = 0x3041; return 2;
        case 0x3044: out[1] = 0x3043; return 2;
        case 0x3046: out[1] = 0x3045; return 2;
        case 0x3048: out[1] = 0x3047; return 2;
        case 0x304A: out[1] = 0x3049; return 2;
        default: return 1;
    }
}

std::vector<uint16_t> utf8ToUtf16Local(const char* s) {
    std::vector<uint16_t> out;
    size_t i = 0;
    const size_t n = std::strlen(s);
    while (i < n) {
        uint8_t c = static_cast<uint8_t>(s[i]);
        uint32_t cp = 0;
        if (c < 0x80) { cp = c; i += 1; }
        else if ((c & 0xE0) == 0xC0 && i + 1 < n) {
            cp = ((c & 0x1F) << 6) | (static_cast<uint8_t>(s[i + 1]) & 0x3F); i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < n) {
            cp = ((c & 0x0F) << 12) | ((static_cast<uint8_t>(s[i + 1]) & 0x3F) << 6) |
                 (static_cast<uint8_t>(s[i + 2]) & 0x3F); i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < n) {
            cp = ((c & 0x07) << 18) | ((static_cast<uint8_t>(s[i + 1]) & 0x3F) << 12) |
                 ((static_cast<uint8_t>(s[i + 2]) & 0x3F) << 6) | (static_cast<uint8_t>(s[i + 3]) & 0x3F); i += 4;
        } else { ++i; continue; }
        if (cp <= 0xFFFF) out.push_back(static_cast<uint16_t>(cp));
        else {
            cp -= 0x10000;
            out.push_back(static_cast<uint16_t>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<uint16_t>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return out;
}

std::string utf16ToUtf8Local(const uint16_t* data, size_t len) {
    std::string out;
    out.reserve(len * 3);
    for (size_t i = 0; i < len; ++i) {
        uint32_t cp = data[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len) {
            uint32_t lo = data[i + 1];
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000 + (((cp - 0xD800) << 10) | (lo - 0xDC00));
                ++i;
            }
        }
        if (cp < 0x80) out.push_back(static_cast<char>(cp));
        else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    return out;
}

// Reusable CharPathArena / StateCostTable / MinHeap for session Backward A*
class SessionCharArena {
public:
    SessionCharArena() {
        characters_.reserve(1024);
        next_ids_.reserve(1024);
        contains_digit_.reserve(1024);
        table_stamps_.assign(2048, 0);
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
        node_count_ = 1;
        ++gen_;
        if (gen_ == 0) {
            std::fill(table_stamps_.begin(), table_stamps_.end(), 0);
            gen_ = 1;
        }
    }

    int32_t prepend(const uint16_t* chars, int32_t len, int32_t suffix_id) {
        int32_t result = suffix_id;
        for (int32_t i = len - 1; i >= 0; --i) {
            result = intern(chars[i], result);
        }
        return result;
    }

    int32_t prependOne(uint16_t val, int32_t suffix_id) {
        return intern(val, suffix_id);
    }

    void extractPath(int32_t path_id, std::vector<int32_t>& out) const {
        out.clear();
        int32_t cur = path_id;
        while (cur > 0) {
            out.push_back(static_cast<int32_t>(characters_[static_cast<size_t>(cur)]));
            cur = next_ids_[static_cast<size_t>(cur)];
        }
    }

    bool containsDigit(int32_t path_id) const {
        return contains_digit_[static_cast<size_t>(path_id)] != 0;
    }

    void shrinkIfOversized() {
        if (characters_.capacity() > 16384u || table_ids_.capacity() > 16384u) {
            characters_.clear(); characters_.shrink_to_fit(); characters_.reserve(2048);
            next_ids_.clear(); next_ids_.shrink_to_fit(); next_ids_.reserve(2048);
            contains_digit_.clear(); contains_digit_.shrink_to_fit(); contains_digit_.reserve(2048);
            table_stamps_.assign(4096u, 0); table_stamps_.shrink_to_fit();
            table_ids_.assign(4096u, 0); table_ids_.shrink_to_fit();
            gen_ = 1;
            reset();
        }
    }

    size_t memoryBytes() const {
        return characters_.capacity() * 2 + next_ids_.capacity() * 4 +
               contains_digit_.capacity() + table_stamps_.capacity() * 4 + table_ids_.capacity() * 4;
    }

private:
    static inline uint32_t hashPair(uint16_t ch, int32_t next_id) {
        uint32_t r = 31u * static_cast<uint32_t>(ch) + static_cast<uint32_t>(next_id);
        r ^= (r >> 16);
        r *= 0x85ebca6bu;
        return r ^ (r >> 13);
    }

    static inline bool isDigit(uint16_t ch) {
        return (ch >= 0x0030u && ch <= 0x0039u) || (ch >= 0xFF10u && ch <= 0xFF19u);
    }

    int32_t intern(uint16_t ch, int32_t next_id) {
        if (static_cast<size_t>(node_count_) * 10u >= table_ids_.size() * 6u) {
            growTable();
        }
        const uint32_t mask = static_cast<uint32_t>(table_ids_.size() - 1u);
        uint32_t slot = hashPair(ch, next_id) & mask;
        while (true) {
            if (table_stamps_[slot] != gen_) break;
            int32_t existing = table_ids_[slot];
            if (characters_[existing] == ch && next_ids_[existing] == next_id) {
                return existing;
            }
            slot = (slot + 1u) & mask;
        }
        int32_t new_id = node_count_++;
        characters_.push_back(ch);
        next_ids_.push_back(next_id);
        contains_digit_.push_back((isDigit(ch) || contains_digit_[static_cast<size_t>(next_id)]) ? 1 : 0);
        table_stamps_[slot] = gen_;
        table_ids_[slot] = new_id;
        return new_id;
    }

    void growTable() {
        size_t new_sz = table_ids_.size() * 2u;
        table_stamps_.assign(new_sz, 0);
        table_ids_.assign(new_sz, 0);
        gen_ = 1;
        const uint32_t mask = static_cast<uint32_t>(new_sz - 1u);
        for (int32_t id = 1; id < node_count_; ++id) {
            uint32_t slot = hashPair(characters_[id], next_ids_[id]) & mask;
            while (table_stamps_[slot] == gen_) slot = (slot + 1u) & mask;
            table_stamps_[slot] = gen_;
            table_ids_[slot] = id;
        }
    }

    std::vector<uint16_t> characters_;
    std::vector<int32_t> next_ids_;
    std::vector<uint8_t> contains_digit_;
    std::vector<uint32_t> table_stamps_;
    std::vector<int32_t> table_ids_;
    uint32_t gen_ = 1;
    int32_t node_count_ = 1;
};

class SessionStateTable {
public:
    SessionStateTable() { resize(2048); }

    void clear() {
        entry_count_ = 0;
        ++gen_;
        if (gen_ == 0) {
            std::fill(stamps_.begin(), stamps_.end(), 0);
            gen_ = 1;
        }
    }

    bool putIfLower(int32_t nid, int32_t n1, int32_t n2, int32_t n3, int32_t path_id, int32_t cost) {
        if (static_cast<size_t>(entry_count_ + 1) * 10u >= stamps_.size() * 6u) {
            rehash(stamps_.size() * 2u);
        }
        const uint32_t mask = static_cast<uint32_t>(stamps_.size() - 1u);
        uint32_t slot = hashKey(nid, n1, n2, n3, path_id) & mask;
        while (true) {
            if (stamps_[slot] != gen_) {
                stamps_[slot] = gen_;
                entries_[slot] = {nid, n1, n2, n3, path_id, cost};
                ++entry_count_;
                return true;
            }
            auto& e = entries_[slot];
            if (e.nid == nid && e.n1 == n1 && e.n2 == n2 && e.n3 == n3 && e.path_id == path_id) {
                if (cost < e.cost) { e.cost = cost; return true; }
                return false;
            }
            slot = (slot + 1u) & mask;
        }
    }

    bool containsExactCost(int32_t nid, int32_t n1, int32_t n2, int32_t n3, int32_t path_id, int32_t cost) const {
        const uint32_t mask = static_cast<uint32_t>(stamps_.size() - 1u);
        uint32_t slot = hashKey(nid, n1, n2, n3, path_id) & mask;
        while (true) {
            if (stamps_[slot] != gen_) return false;
            const auto& e = entries_[slot];
            if (e.nid == nid && e.n1 == n1 && e.n2 == n2 && e.n3 == n3 && e.path_id == path_id) {
                return e.cost == cost;
            }
            slot = (slot + 1u) & mask;
        }
    }

    void shrinkIfOversized() {
        if (stamps_.size() > 16384u) {
            stamps_.assign(4096u, 0);
            stamps_.shrink_to_fit();
            entries_.resize(4096u);
            entries_.shrink_to_fit();
            gen_ = 1;
            entry_count_ = 0;
        }
    }

    size_t memoryBytes() const {
        return stamps_.capacity() * 4 + entries_.capacity() * sizeof(Entry);
    }

private:
    struct Entry { int32_t nid, n1, n2, n3, path_id, cost; };

    static inline uint32_t hashKey(int32_t nid, int32_t n1, int32_t n2, int32_t n3, int32_t path_id) {
        uint32_t h = static_cast<uint32_t>(nid);
        h = 31u * h + static_cast<uint32_t>(n1);
        h = 31u * h + static_cast<uint32_t>(n2);
        h = 31u * h + static_cast<uint32_t>(n3);
        h = 31u * h + static_cast<uint32_t>(path_id);
        h ^= (h >> 16);
        h *= 0x85ebca6bu;
        return h ^ (h >> 13);
    }

    void resize(size_t cap) {
        stamps_.assign(cap, 0);
        entries_.resize(cap);
        gen_ = 1;
        entry_count_ = 0;
    }

    void rehash(size_t new_cap) {
        auto old_stamps = std::move(stamps_);
        auto old_entries = std::move(entries_);
        uint32_t old_gen = gen_;
        stamps_.assign(new_cap, 0);
        entries_.resize(new_cap);
        gen_ = 1;
        entry_count_ = 0;
        const uint32_t mask = static_cast<uint32_t>(new_cap - 1u);
        for (size_t i = 0; i < old_stamps.size(); ++i) {
            if (old_stamps[i] != old_gen) continue;
            const auto& e = old_entries[i];
            uint32_t slot = hashKey(e.nid, e.n1, e.n2, e.n3, e.path_id) & mask;
            while (stamps_[slot] == gen_) slot = (slot + 1u) & mask;
            stamps_[slot] = gen_;
            entries_[slot] = e;
            ++entry_count_;
        }
    }

    std::vector<uint32_t> stamps_;
    std::vector<Entry> entries_;
    uint32_t gen_ = 1;
    int32_t entry_count_ = 0;
};

struct AStarElem {
    int32_t node_id;
    int32_t priority_cost;
    int32_t backward_cost;
    int32_t next_elem_idx;
    int32_t output_path_id;
    uint32_t insertion_order;
    int32_t spos;
    int16_t len;
};

inline bool elemLess(const AStarElem& a, const AStarElem& b) {
    if (a.priority_cost != b.priority_cost) return a.priority_cost < b.priority_cost;
    if (a.spos != b.spos) return a.spos < b.spos;
    if (a.len != b.len) return a.len < b.len;
    if (a.node_id != b.node_id) return a.node_id < b.node_id;
    return a.insertion_order < b.insertion_order;
}

class SessionMinHeap {
public:
    void clear() { heap_.clear(); }
    bool empty() const { return heap_.empty(); }
    void shrinkIfOversized() {
        if (heap_.capacity() > 8192u) {
            std::vector<int32_t>().swap(heap_);
        }
    }

    void push(int32_t elem_idx, const std::vector<AStarElem>& pool) {
        size_t idx = heap_.size();
        heap_.push_back(elem_idx);
        const AStarElem& elem = pool[static_cast<size_t>(elem_idx)];
        while (idx > 0) {
            size_t parent = (idx - 1u) >> 1u;
            int32_t pidx = heap_[parent];
            if (!elemLess(elem, pool[static_cast<size_t>(pidx)])) break;
            heap_[idx] = pidx;
            idx = parent;
        }
        heap_[idx] = elem_idx;
    }

    int32_t pop(const std::vector<AStarElem>& pool) {
        int32_t result = heap_[0];
        int32_t last_idx = heap_.back();
        heap_.pop_back();
        const size_t sz = heap_.size();
        if (sz > 0) {
            const AStarElem& last = pool[static_cast<size_t>(last_idx)];
            size_t idx = 0;
            size_t half = sz >> 1u;
            while (idx < half) {
                size_t child = (idx << 1u) + 1u;
                int32_t cidx = heap_[child];
                size_t right = child + 1u;
                if (right < sz) {
                    int32_t ridx = heap_[right];
                    if (elemLess(pool[static_cast<size_t>(ridx)], pool[static_cast<size_t>(cidx)])) {
                        child = right;
                        cidx = ridx;
                    }
                }
                if (!elemLess(pool[static_cast<size_t>(cidx)], last)) break;
                heap_[idx] = cidx;
                idx = child;
            }
            heap_[idx] = last_idx;
        }
        return result;
    }

    size_t memoryBytes() const { return heap_.capacity() * 4; }

private:
    std::vector<int32_t> heap_;
};

} // namespace

// --- NativeLexicalVocab ---

void NativeLexicalVocab::initBridges() {
    static const char* kBridges[] = {
        "は", "が", "を", "に", "で", "の", "と", "て", "も", "へ", "や", "な", "か",
        "まで", "から", "より", "ので", "のに", "には", "では", "へと", "にて", "って",
        "よく", "早く", "速く", "すぐ", "ちょうど", "とても", "かなり", "少し", "もっと",
        "また", "もう", "まだ", "ちゃんと", "しっかり", "ずっと", "いつも",
    };
    bridge_hashes_.clear();
    for (const char* b : kBridges) {
        auto u16 = utf8ToUtf16Local(b);
        bridge_hashes_.insert(fnv1a64Utf16(u16.data(), static_cast<int32_t>(u16.size())));
    }
}

bool NativeLexicalVocab::loadFromTables(const uint64_t* hashes, const int16_t* ids, size_t table_size) {
    if (!hashes || !ids || table_size == 0 || (table_size & (table_size - 1u)) != 0u) return false;
    hash_table_.assign(hashes, hashes + table_size);
    id_table_.assign(ids, ids + table_size);
    mask_ = static_cast<uint64_t>(table_size - 1u);
    initBridges();
    return true;
}

bool NativeLexicalVocab::loadFromSlxbFile(const char* path, NativeLexicalScorer& out_scorer) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return false;
    auto sz = f.tellg();
    if (sz < 32) return false;
    std::vector<uint8_t> data(static_cast<size_t>(sz));
    f.seekg(0);
    if (!f.read(reinterpret_cast<char*>(data.data()), sz)) return false;

    size_t cur = 0;
    auto readI32 = [&]() -> int32_t {
        int32_t v; std::memcpy(&v, data.data() + cur, 4); cur += 4; return v;
    };
    auto readF32 = [&]() -> float {
        float v; std::memcpy(&v, data.data() + cur, 4); cur += 4; return v;
    };
    int32_t magic = readI32();
    int32_t version = readI32();
    int32_t vocab_size = readI32();
    int32_t dim = readI32();
    int32_t table_size = readI32();
    int32_t exact_count = readI32();
    float max_ppmi = readF32();
    (void)readI32();
    if (magic != 0x42584C53 || version != 2) return false;

    hash_table_.resize(static_cast<size_t>(table_size));
    std::memcpy(hash_table_.data(), data.data() + cur, static_cast<size_t>(table_size) * 8u);
    cur += static_cast<size_t>(table_size) * 8u;
    id_table_.resize(static_cast<size_t>(table_size));
    std::memcpy(id_table_.data(), data.data() + cur, static_cast<size_t>(table_size) * 2u);
    cur += static_cast<size_t>(table_size) * 2u;
    mask_ = static_cast<uint64_t>(table_size - 1);
    initBridges();

    const int32_t* exact_keys = reinterpret_cast<const int32_t*>(data.data() + cur);
    cur += static_cast<size_t>(exact_count) * 4u;
    const uint8_t* exact_vals = data.data() + cur;
    cur += static_cast<size_t>(exact_count);

    const int8_t* u_quant = reinterpret_cast<const int8_t*>(data.data() + cur);
    cur += static_cast<size_t>(vocab_size) * static_cast<size_t>(dim);
    const float* u_scale = reinterpret_cast<const float*>(data.data() + cur);
    cur += static_cast<size_t>(vocab_size) * 4u;

    const int8_t* v_quant = reinterpret_cast<const int8_t*>(data.data() + cur);
    cur += static_cast<size_t>(vocab_size) * static_cast<size_t>(dim);
    const float* v_scale = reinterpret_cast<const float*>(data.data() + cur);

    return out_scorer.load(
        vocab_size, dim,
        exact_keys, exact_vals, static_cast<size_t>(exact_count),
        max_ppmi, u_quant, u_scale, v_quant, v_scale,
        0.0f, 220.0f, 1400, 0, 0.5f, 1.0f
    );
}

// --- NativeNgramRuleSet ---

void NativeNgramRuleSet::setRules(const FlatNgramRule* rules, int32_t count) {
    rules_.assign(rules, rules + count);
    has_wildcard_curr_ = false;
    for (const auto& r : rules_) {
        if (r.word_class[1] == 0) {
            has_wildcard_curr_ = true;
            break;
        }
    }
}

void NativeNgramRuleSet::setRulesWithWords(
    const int32_t* flat_rules,
    int32_t rule_count,
    const uint64_t* word_hashes,
    const int32_t* word_classes,
    int32_t word_count
) {
    rules_.clear();
    word_class_by_hash_.clear();
    has_wildcard_curr_ = false;
    is_custom_ = true;
    if (word_hashes && word_classes && word_count > 0) {
        word_class_by_hash_.reserve(static_cast<size_t>(word_count) * 2u);
        for (int32_t i = 0; i < word_count; ++i) {
            word_class_by_hash_[word_hashes[i]] = word_classes[i];
        }
    }
    if (flat_rules && rule_count > 0) {
        rules_.reserve(static_cast<size_t>(rule_count));
        for (int32_t r = 0; r < rule_count; ++r) {
            const int32_t base = r * 17;
            FlatNgramRule fr{};
            fr.order = flat_rules[base + 0];
            fr.adjustment = flat_rules[base + 1];
            for (int k = 0; k < 5; ++k) {
                fr.word_class[k] = flat_rules[base + 2 + k * 3];
                fr.left_id[k] = flat_rules[base + 3 + k * 3];
                fr.right_id[k] = flat_rules[base + 4 + k * 3];
            }
            if (fr.word_class[1] == 0) has_wildcard_curr_ = true;
            rules_.push_back(fr);
        }
    }
}

void NativeNgramRuleSet::initDefaultSumireRules() {
    rules_.clear();
    word_class_by_hash_.clear();
    auto reg = [&](const char* w) -> int32_t {
        auto u16 = utf8ToUtf16Local(w);
        uint64_t h = NativeLexicalVocab::fnv1a64Utf16(u16.data(), static_cast<int32_t>(u16.size()));
        auto it = word_class_by_hash_.find(h);
        if (it != word_class_by_hash_.end()) return it->second;
        int32_t id = static_cast<int32_t>(word_class_by_hash_.size()) + 1;
        word_class_by_hash_[h] = id;
        return id;
    };
    auto makeRule = [&](int32_t order, int32_t adj) {
        FlatNgramRule r{};
        r.order = order;
        r.adjustment = adj;
        for (int i = 0; i < 5; ++i) { r.word_class[i] = 0; r.left_id[i] = -1; r.right_id[i] = -1; }
        return r;
    };
    { auto r = makeRule(2, -12000); r.word_class[0] = reg("粋で"); r.word_class[1] = reg("いなせ"); rules_.push_back(r); }
    { auto r = makeRule(3, -2000); r.left_id[0] = 1851; r.right_id[0] = 1851; r.word_class[1] = reg("で"); r.word_class[2] = reg("拭く"); rules_.push_back(r); }
    { auto r = makeRule(3, -2000); r.left_id[0] = 1851; r.right_id[0] = 1851; r.word_class[1] = reg("を"); r.word_class[2] = reg("吹く"); rules_.push_back(r); }
    { auto r = makeRule(3, -2000); r.word_class[0] = reg("精度"); r.word_class[1] = reg("が"); r.word_class[2] = reg("高い"); rules_.push_back(r); }
    { auto r = makeRule(3, -2000); r.word_class[0] = reg("精度"); r.word_class[1] = reg("の"); r.word_class[2] = reg("高い"); rules_.push_back(r); }
    { auto r = makeRule(3, -2000); r.word_class[0] = reg("衛星"); r.word_class[1] = reg("は"); r.word_class[2] = reg("分離"); rules_.push_back(r); }
    { auto r = makeRule(3, -2000); r.word_class[0] = reg("衛星"); r.word_class[1] = reg("が"); r.word_class[2] = reg("分離"); rules_.push_back(r); }
    has_wildcard_curr_ = false;
    is_custom_ = false;
}

int32_t NativeNgramRuleSet::scoreSlow(
    const int32_t* node_word_class,
    const int16_t* node_l,
    const int16_t* node_r,
    const int32_t* node_flags,
    int32_t prev_id,
    int32_t curr_id,
    int32_t next1_id,
    int32_t next2_id,
    int32_t next3_id
) const {
    auto match = [&](int32_t wc, int32_t lid, int32_t rid, int32_t nid) -> bool {
        if (wc != 0 && node_word_class[nid] != wc) return false;
        if (lid >= 0 && static_cast<int32_t>(node_l[nid]) != lid) return false;
        if (rid >= 0 && static_cast<int32_t>(node_r[nid]) != rid) return false;
        return true;
    };
    const bool has_n1 = next1_id >= 0 && (node_flags[next1_id] & 2) == 0;
    const bool has_n2 = has_n1 && next2_id >= 0 && (node_flags[next2_id] & 2) == 0;
    const bool has_n3 = has_n2 && next3_id >= 0 && (node_flags[next3_id] & 2) == 0;
    int64_t total = 0;
    for (const auto& rule : rules_) {
        if (rule.order >= 3 && !has_n1) continue;
        if (rule.order >= 4 && !has_n2) continue;
        if (rule.order >= 5 && !has_n3) continue;
        if (!match(rule.word_class[1], rule.left_id[1], rule.right_id[1], curr_id)) continue;
        if (!match(rule.word_class[0], rule.left_id[0], rule.right_id[0], prev_id)) continue;
        if (rule.order >= 3 && !match(rule.word_class[2], rule.left_id[2], rule.right_id[2], next1_id)) continue;
        if (rule.order >= 4 && !match(rule.word_class[3], rule.left_id[3], rule.right_id[3], next2_id)) continue;
        if (rule.order >= 5 && !match(rule.word_class[4], rule.left_id[4], rule.right_id[4], next3_id)) continue;
        total += rule.adjustment;
    }
    if (total > INT32_MAX) return INT32_MAX;
    if (total < INT32_MIN) return INT32_MIN;
    return static_cast<int32_t>(total);
}

// --- NativeConversionSession ---

struct NativeConversionSession::AStarScratch {
    struct PendingPath {
        std::vector<int32_t> nodes;
        int32_t cost = 0;
        uint8_t sys_hit = 0;
        uint8_t is_tail_pred = 0;
    };
    SessionCharArena char_arena;
    SessionStateTable state_table;
    SessionMinHeap heap;
    std::vector<AStarElem> pool;
    std::unordered_set<int32_t> found_path_ids;
    std::vector<int32_t> path_tmp;
    std::vector<PendingPath> pending_paths;
    std::vector<int32_t> pending_order;
    std::vector<SysNgramNodeView> sys_ngram_views;
    std::vector<uint8_t> sys_query_buf;
    std::vector<uint8_t> sys_record_buf;
    std::unordered_map<uint64_t, uint8_t> sys_pair_cache;
};

NativeConversionSession::NativeConversionSession(
    const NativeSystemDictionary* dict,
    const NativeConnectionMatrix* conn,
    const NativeLexicalScorer* lex,
    const NativeLexicalVocab* vocab,
    const NativeNgramRuleSet* ngram_rules
)
    : dict_(dict),
      conn_(conn),
      lex_(lex),
      vocab_(vocab),
      ngram_rules_(ngram_rules),
      local_conn_cache_(kConnCacheSize, 0ULL),
      local_lex_cache_(kLexCacheSize, 0ULL),
      astar_(new AStarScratch()) {
    dedup_stamps_.assign(2048, 0);
    dedup_entries_.resize(2048);
    dedup_count_ = 0;
    tango_cache_.resize(kTangoCacheSize);
    tango_tmp_.reserve(32);
    beam_sort_tmp_.reserve(256);
    backtrack_tmp_.reserve(160);
    out_utf16_tmp_.reserve(256);
    frozen_prefix_utf16_.reserve(256);
    frozen_prefix_utf8_.reserve(512);
    astar_->pool.reserve(2048);
    astar_->path_tmp.reserve(160);
    reset();
}

NativeConversionSession::~NativeConversionSession() {
    delete astar_;
}

void NativeConversionSession::reset() {
    input_u16_.clear();
    fallback_unknown_nid_.clear();
    fallback_unknown_removed_at_pos_.clear();
    // Shrink oversized lattice SoA / arena capacities after extreme-length (e.g., 4095-char) spikes.
    if (node_l_.capacity() > 8192u) {
        auto dropVec = [](auto& v) { std::decay_t<decltype(v)>().swap(v); };
        dropVec(node_l_); dropVec(node_r_); dropVec(node_len_); dropVec(node_base_cost_);
        dropVec(node_cost_); dropVec(node_corr_mask_); dropVec(node_f_); dropVec(node_prev_);
        dropVec(node_spos_); dropVec(node_flags_); dropVec(node_lex_id_); dropVec(node_last_lex_);
        dropVec(node_word_class_); dropVec(node_token_nid_); dropVec(node_tango_off_);
        dropVec(node_tango_len_); dropVec(node_yomi_off_); dropVec(node_yomi_len_);
        dropVec(node_yomi_in_input_); dropVec(node_sysngram_single_);
        dropVec(node_cat_head_); dropVec(cat_links_); dropVec(cat_links_checkpoints_);
        dropVec(beam_nodes_); dropVec(exact_frontier_pool_); dropVec(om_frontier_pool_);
    }
    if (tango_arena_.capacity() > 65536u) std::vector<uint16_t>().swap(tango_arena_);
    if (om_yomi_arena_.capacity() > 32768u) std::vector<uint16_t>().swap(om_yomi_arena_);
    if (input_u16_.capacity() > 512u) {
        std::vector<uint16_t>().swap(input_u16_);
        std::vector<int32_t>().swap(fallback_unknown_nid_);
        std::vector<int32_t>().swap(fallback_unknown_removed_at_pos_);
        std::vector<int32_t>().swap(pos_node_offsets_);
        std::vector<int32_t>().swap(beam_pos_offsets_);
        std::vector<int32_t>().swap(tango_arena_checkpoints_);
        std::vector<int32_t>().swap(om_yomi_checkpoints_);
        std::vector<int32_t>().swap(exact_frontier_offsets_);
        std::vector<int32_t>().swap(om_frontier_offsets_);
        std::vector<uint8_t>().swap(typo_search_out_.found_at_start);
    }
    if (dedup_stamps_.capacity() > 4096u) {
        dedup_stamps_.assign(1024u, 0u);
        dedup_stamps_.shrink_to_fit();
        dedup_entries_.assign(1024u, DedupEntry{});
        dedup_entries_.shrink_to_fit();
        dedup_gen_ = 1u;
        dedup_count_ = 0;
    }
    if (frozen_prefix_utf16_.capacity() > 1024u) std::vector<uint16_t>().swap(frozen_prefix_utf16_);
    if (frozen_prefix_utf8_.capacity() > 2048u) std::string().swap(frozen_prefix_utf8_);
    if (out_utf16_tmp_.capacity() > 1024u) std::vector<uint16_t>().swap(out_utf16_tmp_);
    if (backtrack_tmp_.capacity() > 1024u) std::vector<int32_t>().swap(backtrack_tmp_);
    if (beam_sort_tmp_.capacity() > 1024u) std::vector<int32_t>().swap(beam_sort_tmp_);
    if (tango_tmp_.capacity() > 1024u) std::vector<uint16_t>().swap(tango_tmp_);
    node_l_.clear();
    node_r_.clear();
    node_len_.clear();
    node_base_cost_.clear();
    node_cost_.clear();
    node_corr_mask_.clear();
    node_f_.clear();
    node_prev_.clear();
    node_spos_.clear();
    node_flags_.clear();
    node_lex_id_.clear();
    node_last_lex_.clear();
    node_word_class_.clear();
    node_token_nid_.clear();
    node_tango_off_.clear();
    node_tango_len_.clear();
    node_yomi_off_.clear();
    node_yomi_len_.clear();
    node_yomi_in_input_.clear();
    node_sysngram_single_.clear();

    tango_arena_.clear();
    om_yomi_arena_.clear();

    // Node 0 = BOS
    node_l_.push_back(0);
    node_r_.push_back(0);
    node_len_.push_back(0);
    node_base_cost_.push_back(0);
    node_cost_.push_back(0);
    node_corr_mask_.push_back(0);
    node_f_.push_back(0);
    node_prev_.push_back(-1);
    node_spos_.push_back(0);
    node_flags_.push_back(kFlagBos | (NativeMozcSegmenter::kNodeTypeBos << 16));
    node_lex_id_.push_back(-1);
    node_last_lex_.push_back(-1);
    node_word_class_.push_back(0);
    node_token_nid_.push_back(-3);
    node_tango_off_.push_back(0);
    node_tango_len_.push_back(0);
    node_yomi_off_.push_back(0);
    node_yomi_len_.push_back(0);
    node_yomi_in_input_.push_back(1);
    node_sysngram_single_.push_back(1);
    node_cat_head_.clear();
    cat_links_.clear();
    cat_links_checkpoints_.clear();
    cat_links_checkpoints_.push_back(0);

    pos_node_offsets_.clear();
    pos_node_offsets_.push_back(0);
    pos_node_offsets_.push_back(1); // pos 0 has [0..1) = BOS

    beam_pos_offsets_.clear();
    beam_pos_offsets_.push_back(0);
    beam_pos_offsets_.push_back(1);
    beam_nodes_.clear();
    beam_nodes_.push_back(0);

    tango_arena_checkpoints_.clear();
    tango_arena_checkpoints_.push_back(0);
    om_yomi_checkpoints_.clear();
    om_yomi_checkpoints_.push_back(0);

    exact_frontier_pool_.clear();
    exact_frontier_offsets_.clear();
    exact_frontier_offsets_.push_back(0);
    exact_frontier_offsets_.push_back(0); // pos 0 has [0..0)

    om_frontier_pool_.clear();
    om_frontier_offsets_.clear();
    om_frontier_offsets_.push_back(0);
    om_frontier_offsets_.push_back(0); // pos 0 has [0..0)

    frozen_prefix_nid_ = -1;
    frozen_prefix_utf16_.clear();
    frozen_prefix_utf8_.clear();
    last_decoded_count_ = 0;
    suffix_applied_len_ = -1;
    ephemeral_tail_len_ = -1;
    ephemeral_tail_node_start_ = 0;
    ephemeral_tail_tango_start_ = 0;
    ephemeral_tail_yomi_start_ = 0;
    last_typo_enabled_ = false;
    last_typo_offset_score_ = 3000;
    last_omission_skip_until_ = -1;
    last_typo_offsets_.clear();
    last_typo_ch_.clear();
    last_typo_packed_.clear();
    if (last_typo_offsets_.capacity() > 512u) std::vector<int32_t>().swap(last_typo_offsets_);
    if (last_typo_ch_.capacity() > 2048u) std::vector<uint16_t>().swap(last_typo_ch_);
    if (last_typo_packed_.capacity() > 2048u) std::vector<int32_t>().swap(last_typo_packed_);
    typo_search_out_.found_at_start.clear();
    typo_search_out_.nodes.clear();
    typo_search_out_.utf16_buf.clear();
    if (typo_search_out_.nodes.capacity() > 4096u) {
        typo_search_out_.nodes.shrink_to_fit();
    }
    if (typo_search_out_.utf16_buf.capacity() > 32768u) {
        typo_search_out_.utf16_buf.shrink_to_fit();
    }
    typo_bucket_offsets_.clear();
    typo_bucket_indices_.clear();
    if (typo_bucket_offsets_.capacity() > 1024u) {
        typo_bucket_offsets_.shrink_to_fit();
    }
    if (typo_bucket_indices_.capacity() > 4096u) {
        typo_bucket_indices_.shrink_to_fit();
    }
    ext_bucket_offsets_.clear();
    ext_bucket_indices_.clear();
    if (ext_bucket_offsets_.capacity() > 1024u) {
        ext_bucket_offsets_.shrink_to_fit();
    }
    if (ext_bucket_indices_.capacity() > 4096u) {
        ext_bucket_indices_.shrink_to_fit();
    }
    shrinkAStarIfOversized();
}

void NativeConversionSession::truncateTo(int32_t new_len) {
    if (new_len <= 0) {
        reset();
        return;
    }
    clearEphemeralTailIfPresent();
    const int32_t cur_len = static_cast<int32_t>(input_u16_.size());
    if (new_len >= cur_len) return;

    input_u16_.resize(static_cast<size_t>(new_len));
    if (fallback_unknown_nid_.size() > static_cast<size_t>(new_len)) {
        fallback_unknown_nid_.resize(static_cast<size_t>(new_len));
    }
    if (fallback_unknown_removed_at_pos_.size() > static_cast<size_t>(new_len)) {
        fallback_unknown_removed_at_pos_.resize(static_cast<size_t>(new_len));
    }
    const int32_t keep_nodes = pos_node_offsets_[static_cast<size_t>(new_len + 1)];
    pos_node_offsets_.resize(static_cast<size_t>(new_len + 2));

    node_l_.resize(static_cast<size_t>(keep_nodes));
    node_r_.resize(static_cast<size_t>(keep_nodes));
    node_len_.resize(static_cast<size_t>(keep_nodes));
    node_base_cost_.resize(static_cast<size_t>(keep_nodes));
    node_cost_.resize(static_cast<size_t>(keep_nodes));
    node_corr_mask_.resize(static_cast<size_t>(keep_nodes));
    node_f_.resize(static_cast<size_t>(keep_nodes));
    node_prev_.resize(static_cast<size_t>(keep_nodes));
    node_spos_.resize(static_cast<size_t>(keep_nodes));
    node_flags_.resize(static_cast<size_t>(keep_nodes));
    node_lex_id_.resize(static_cast<size_t>(keep_nodes));
    node_last_lex_.resize(static_cast<size_t>(keep_nodes));
    node_word_class_.resize(static_cast<size_t>(keep_nodes));
    node_token_nid_.resize(static_cast<size_t>(keep_nodes));
    node_tango_off_.resize(static_cast<size_t>(keep_nodes));
    node_tango_len_.resize(static_cast<size_t>(keep_nodes));
    node_yomi_off_.resize(static_cast<size_t>(keep_nodes));
    node_yomi_len_.resize(static_cast<size_t>(keep_nodes));
    node_yomi_in_input_.resize(static_cast<size_t>(keep_nodes));
    node_sysngram_single_.resize(static_cast<size_t>(keep_nodes));
    if (!node_cat_head_.empty() && node_cat_head_.size() > static_cast<size_t>(keep_nodes)) {
        node_cat_head_.resize(static_cast<size_t>(keep_nodes));
    }
    if (cat_links_checkpoints_.size() > static_cast<size_t>(new_len)) {
        const int32_t keep_cats = cat_links_checkpoints_[static_cast<size_t>(new_len)];
        cat_links_.resize(static_cast<size_t>(keep_cats));
        cat_links_checkpoints_.resize(static_cast<size_t>(new_len + 1));
    }

    const int32_t keep_beam = beam_pos_offsets_[static_cast<size_t>(new_len + 1)];
    beam_pos_offsets_.resize(static_cast<size_t>(new_len + 2));
    beam_nodes_.resize(static_cast<size_t>(keep_beam));

    const int32_t keep_tango = tango_arena_checkpoints_[static_cast<size_t>(new_len)];
    tango_arena_.resize(static_cast<size_t>(keep_tango));
    tango_arena_checkpoints_.resize(static_cast<size_t>(new_len + 1));
    // Invalidate any surviving non-external node whose surface was lazily decoded after checkpoint `new_len`
    for (int32_t i = 1; i < keep_nodes; ++i) {
        if (node_token_nid_[static_cast<size_t>(i)] >= -3 &&
            node_tango_off_[static_cast<size_t>(i)] >= keep_tango) {
            node_tango_off_[static_cast<size_t>(i)] = -1;
            node_tango_len_[static_cast<size_t>(i)] = 0;
        }
    }

    const int32_t keep_om_yomi = om_yomi_checkpoints_[static_cast<size_t>(new_len)];
    om_yomi_arena_.resize(static_cast<size_t>(keep_om_yomi));
    om_yomi_checkpoints_.resize(static_cast<size_t>(new_len + 1));

    const int32_t keep_ef = exact_frontier_offsets_[static_cast<size_t>(new_len + 1)];
    exact_frontier_pool_.resize(static_cast<size_t>(keep_ef));
    exact_frontier_offsets_.resize(static_cast<size_t>(new_len + 2));

    const int32_t keep_of = om_frontier_offsets_[static_cast<size_t>(new_len + 1)];
    om_frontier_pool_.resize(static_cast<size_t>(keep_of));
    om_frontier_offsets_.resize(static_cast<size_t>(new_len + 2));

    if (frozen_prefix_nid_ >= keep_nodes) {
        frozen_prefix_nid_ = -1;
        frozen_prefix_utf16_.clear();
        frozen_prefix_utf8_.clear();
    }
    if (suffix_applied_len_ > new_len) {
        suffix_applied_len_ = -1;
    }
    if (last_typo_offsets_.size() > static_cast<size_t>(new_len + 1)) {
        const int32_t keep_cands = last_typo_offsets_[static_cast<size_t>(new_len)];
        last_typo_offsets_.resize(static_cast<size_t>(new_len + 1));
        last_typo_ch_.resize(static_cast<size_t>(keep_cands));
        last_typo_packed_.resize(static_cast<size_t>(keep_cands));
    }
    // Invalidate per-position dedup table so no stale node_id >= keep_nodes can ever be probed.
    dedup_count_ = 0;
    ++dedup_gen_;
    if (dedup_gen_ == 0) {
        std::fill(dedup_stamps_.begin(), dedup_stamps_.end(), 0);
        dedup_gen_ = 1;
    }
    // If truncation removed a multi-char match that previously suppressed a 1-char UNKNOWN
    // fallback at s < new_len, restore that UNKNOWN node and refresh Forward DP from s+1..new_len.
    int32_t earliest_unk_restored = new_len + 1;
    const int32_t check_limit = std::min(new_len, static_cast<int32_t>(fallback_unknown_removed_at_pos_.size()));
    for (int32_t s = 0; s < check_limit; ++s) {
        if (fallback_unknown_removed_at_pos_[static_cast<size_t>(s)] > new_len) {
            fallback_unknown_removed_at_pos_[static_cast<size_t>(s)] = 0;
            const int32_t u_pos = s + 1;
            const int32_t n0 = pos_node_offsets_[static_cast<size_t>(u_pos)];
            const int32_t n1 = pos_node_offsets_[static_cast<size_t>(u_pos + 1)];
            for (int32_t nid = n0; nid < n1; ++nid) {
                if ((node_flags_[static_cast<size_t>(nid)] & kFlagRemoved) != 0 &&
                    node_token_nid_[static_cast<size_t>(nid)] == -3 &&
                    node_spos_[static_cast<size_t>(nid)] == s &&
                    node_len_[static_cast<size_t>(nid)] == 1) {
                    node_flags_[static_cast<size_t>(nid)] &= ~kFlagRemoved;
                    fallback_unknown_nid_[static_cast<size_t>(s)] = nid;
                    if (u_pos < earliest_unk_restored) earliest_unk_restored = u_pos;
                    break;
                }
            }
        }
    }
    if (earliest_unk_restored <= new_len) {
        const int32_t keep_b = beam_pos_offsets_[static_cast<size_t>(earliest_unk_restored)];
        beam_nodes_.resize(static_cast<size_t>(keep_b));
        beam_pos_offsets_.resize(static_cast<size_t>(earliest_unk_restored + 1));
        for (int32_t rp = earliest_unk_restored; rp <= new_len; ++rp) {
            runForwardDpAtPosition(rp);
        }
        frozen_prefix_nid_ = -1;
        frozen_prefix_utf16_.clear();
        frozen_prefix_utf8_.clear();
    }
}

void NativeConversionSession::ensureTangoDecoded(int32_t nid) {
    if (node_tango_off_[static_cast<size_t>(nid)] >= 0) return;
    const int32_t tnid = node_token_nid_[static_cast<size_t>(nid)];
    const uint16_t* yptr = node_yomi_in_input_[static_cast<size_t>(nid)]
        ? (input_u16_.data() + node_yomi_off_[static_cast<size_t>(nid)])
        : (om_yomi_arena_.data() + node_yomi_off_[static_cast<size_t>(nid)]);
    const int32_t ylen = node_yomi_len_[static_cast<size_t>(nid)];

    const int32_t off = static_cast<int32_t>(tango_arena_.size());
    if (tnid == -2 || tnid == -3) {
        tango_arena_.insert(tango_arena_.end(), yptr, yptr + ylen);
        node_tango_off_[static_cast<size_t>(nid)] = off;
        node_tango_len_[static_cast<size_t>(nid)] = static_cast<int16_t>(ylen);
    } else if (tnid == -1) {
        tango_arena_.reserve(tango_arena_.size() + static_cast<size_t>(ylen));
        for (int32_t k = 0; k < ylen; ++k) {
            tango_arena_.push_back(hiraToKataChar(yptr[k]));
        }
        node_tango_off_[static_cast<size_t>(nid)] = off;
        node_tango_len_[static_cast<size_t>(nid)] = static_cast<int16_t>(ylen);
    } else {
        dict_->tangoGetLetter(tnid, tango_tmp_);
        tango_arena_.insert(tango_arena_.end(), tango_tmp_.begin(), tango_tmp_.end());
        node_tango_off_[static_cast<size_t>(nid)] = off;
        node_tango_len_[static_cast<size_t>(nid)] = static_cast<int16_t>(tango_tmp_.size());
        ++last_decoded_count_;
    }
    if (ngram_rules_ && !ngram_rules_->empty() && node_word_class_[static_cast<size_t>(nid)] == 0) {
        node_word_class_[static_cast<size_t>(nid)] = ngram_rules_->wordClass(
            tango_arena_.data() + off,
            static_cast<int32_t>(node_tango_len_[static_cast<size_t>(nid)])
        );
    }
}

void NativeConversionSession::getTangoSpan(int32_t nid, const uint16_t*& ptr, int32_t& len) {
    if (node_tango_off_[static_cast<size_t>(nid)] < 0) {
        // Fast zero-copy path for hiragana/unknown tokens
        const int32_t tnid = node_token_nid_[static_cast<size_t>(nid)];
        if (tnid == -2 || tnid == -3) {
            ptr = node_yomi_in_input_[static_cast<size_t>(nid)]
                ? (input_u16_.data() + node_yomi_off_[static_cast<size_t>(nid)])
                : (om_yomi_arena_.data() + node_yomi_off_[static_cast<size_t>(nid)]);
            len = node_yomi_len_[static_cast<size_t>(nid)];
            return;
        }
        ensureTangoDecoded(nid);
    }
    ptr = tango_arena_.data() + node_tango_off_[static_cast<size_t>(nid)];
    len = node_tango_len_[static_cast<size_t>(nid)];
}

void NativeConversionSession::growDedupTable() {
    const size_t new_sz = dedup_stamps_.size() * 2u;
    auto old_stamps = std::move(dedup_stamps_);
    auto old_entries = std::move(dedup_entries_);
    const uint32_t old_gen = dedup_gen_;
    dedup_stamps_.assign(new_sz, 0);
    dedup_entries_.resize(new_sz);
    dedup_gen_ = 1;
    const uint32_t mask = static_cast<uint32_t>(new_sz - 1u);
    for (size_t i = 0; i < old_stamps.size(); ++i) {
        if (old_stamps[i] != old_gen) continue;
        uint32_t slot = static_cast<uint32_t>(old_entries[i].key ^ (old_entries[i].key >> 32)) & mask;
        while (dedup_stamps_[slot] == dedup_gen_) slot = (slot + 1u) & mask;
        dedup_stamps_[slot] = dedup_gen_;
        dedup_entries_[slot] = old_entries[i];
    }
}

int32_t NativeConversionSession::addNodeAtPos(
    int32_t /*end_pos*/,
    int32_t s_pos,
    int16_t len,
    int16_t l,
    int16_t r,
    int32_t cost,
    int32_t token_nid,
    int32_t yomi_off,
    int16_t yomi_len,
    bool yomi_in_input,
    int32_t corr_mask,
    bool force_keep
) {
    const bool use_lex = (lex_ != nullptr && lex_->isReady() && vocab_ != nullptr && vocab_->isReady());
    const bool keep_all = force_keep || keep_all_nodes_ || (mozc_seg_ != nullptr && mozc_seg_->isReady());

    // Compute dedup key: for non-omission exact system tokens, (token_nid, l, r, yomi_len)
    // uniquely determines (tango, l, r) when token_nid >= 0 (because tango LOUDS node_id is canonical!).
    // For -2/-1 or omission/typo, hash actual tango chars.
    const uint16_t* yptr = yomi_in_input
        ? (input_u16_.data() + yomi_off)
        : (om_yomi_arena_.data() + yomi_off);

    // Filter truncated POS 1924 (名詞,固有名詞,地域,一般) two-char "Xの" fragments bundled in
    // upstream system dictionaries (e.g., 仲の, 上の, 桜の) so re-importing upstream assets keeps
    // normal surname/place conversions (中野, 上野, 桜野) intact without binary asset patches.
    if (l == 1924 && r == 1924 && token_nid >= 0 && yomi_len > 0 && yptr[yomi_len - 1] == 0x306E) {
        dict_->tangoGetLetter(token_nid, tango_tmp_);
        if (tango_tmp_.size() == 2 && tango_tmp_[1] == 0x306E) {
            return -1;
        }
    }

    int32_t materialized_off = -1;
    int16_t materialized_len = 0;
    const uint16_t* tptr = nullptr;
    int32_t tlen = 0;
    uint64_t dedup_key = 0;
    bool cached_meta_ready = false;
    int32_t cached_lex_id = -1;
    bool cached_is_bridge = false;
    int32_t cached_wc = 0;

    if (use_lex || corr_mask != 0) {
        // Fast 64KB LRU cache for token_nid >= 0 eliminates 80%+ of tangoGetLetter + FNV-1a lookups!
        if (token_nid >= 0) {
            const uint32_t tc_slot = (static_cast<uint32_t>(token_nid) * 2654435761u) & kTangoCacheMask;
            TangoCacheEntry& ce = tango_cache_[tc_slot];
            if (ce.token_nid == token_nid) {
                tptr = ce.chars;
                tlen = ce.len;
                cached_lex_id = ce.lex_id;
                cached_is_bridge = (ce.is_bridge != 0);
                cached_wc = ce.word_class;
                cached_meta_ready = true;
            } else {
                dict_->tangoGetLetter(token_nid, tango_tmp_);
                tptr = tango_tmp_.data();
                tlen = static_cast<int32_t>(tango_tmp_.size());
                ++last_decoded_count_;
                cached_lex_id = use_lex ? vocab_->lookupId(tptr, tlen) : -1;
                cached_is_bridge = (use_lex && cached_lex_id < 0 && vocab_->isBridge(tptr, tlen));
                cached_wc = ngram_rules_ ? ngram_rules_->wordClass(tptr, tlen) : 0;
                cached_meta_ready = true;
                if (tlen <= 12) {
                    ce.token_nid = token_nid;
                    ce.lex_id = cached_lex_id;
                    ce.is_bridge = cached_is_bridge ? 1 : 0;
                    ce.word_class = cached_wc;
                    ce.len = static_cast<uint16_t>(tlen);
                    std::memcpy(ce.chars, tptr, static_cast<size_t>(tlen) * 2u);
                }
            }
            if (!keep_all) {
                dedup_key = (static_cast<uint64_t>(token_nid) << 32) |
                            (static_cast<uint64_t>(static_cast<uint16_t>(l)) << 16) |
                            static_cast<uint64_t>(static_cast<uint16_t>(r));
            }
        } else if (token_nid == -2 || token_nid == -3) {
            tptr = yptr;
            tlen = yomi_len;
            if (!keep_all) {
                uint64_t th = NativeLexicalVocab::fnv1a64Utf16(tptr, tlen);
                dedup_key = th ^ (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                            (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
            }
        } else {
            tango_tmp_.resize(static_cast<size_t>(yomi_len));
            for (int32_t k = 0; k < yomi_len; ++k) tango_tmp_[static_cast<size_t>(k)] = hiraToKataChar(yptr[k]);
            tptr = tango_tmp_.data();
            tlen = yomi_len;
            if (!keep_all) {
                uint64_t th = NativeLexicalVocab::fnv1a64Utf16(tptr, tlen);
                dedup_key = th ^ (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                            (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
            }
        }
    } else if (!keep_all) {
        // Lazy path: ZERO tangoGetLetter calls during graph build!
        if (token_nid >= 0) {
            dedup_key = (static_cast<uint64_t>(token_nid) << 32) |
                        (static_cast<uint64_t>(static_cast<uint16_t>(l)) << 16) |
                        static_cast<uint64_t>(static_cast<uint16_t>(r));
        } else if (token_nid == -2 || token_nid == -3) {
            uint64_t th = NativeLexicalVocab::fnv1a64Utf16(yptr, yomi_len);
            dedup_key = th ^ (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
        } else {
            uint64_t h = 0xCBF29CE484222325ULL;
            for (int32_t k = 0; k < yomi_len; ++k) {
                h ^= static_cast<uint64_t>(hiraToKataChar(yptr[k]));
                h *= 0x100000001B3ULL;
            }
            if (h == 0ULL) h = 1ULL;
            dedup_key = h ^ (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
        }
    }

    uint32_t slot = 0;
    if (!keep_all) {
        // Check open-addressed dedup table for this position
        if (static_cast<size_t>(dedup_count_ + 1) * 10u >= dedup_stamps_.size() * 6u) {
            growDedupTable();
        }
        const uint32_t mask = static_cast<uint32_t>(dedup_stamps_.size() - 1u);
        slot = static_cast<uint32_t>(dedup_key ^ (dedup_key >> 32)) & mask;
        while (dedup_stamps_[slot] == dedup_gen_) {
            if (dedup_entries_[slot].key == dedup_key) {
                const int32_t existing = dedup_entries_[slot].node_id;
                if (node_l_[existing] == l && node_r_[existing] == r) {
                    if (cost < node_base_cost_[existing]) {
                        const int32_t pref = (s_pos == 0 && mozc_seg_ && mozc_seg_->isReady())
                            ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l))
                            : 0;
                        node_base_cost_[existing] = cost;
                        node_cost_[existing] = cost + pref;
                        node_f_[existing] = cost + pref;
                        node_spos_[existing] = s_pos;
                        node_len_[existing] = len;
                        node_corr_mask_[existing] = corr_mask;
                        node_yomi_off_[existing] = yomi_off;
                        node_yomi_len_[existing] = yomi_len;
                        node_yomi_in_input_[existing] = yomi_in_input ? 1 : 0;
                    }
                    return existing;
                }
            }
            slot = (slot + 1u) & mask;
        }
    }

    // Store materialized tango if decoded
    int32_t lex_id = -1;
    const int32_t src_mask = (token_nid == -3) ? 2 : 1; // SYSTEM=1, UNKNOWN=2
    int32_t flags = (src_mask << 8) | (NativeMozcSegmenter::kNodeTypeNor << 16);
    if (yomi_len > 0) {
        const uint16_t c0 = yptr[0];
        const uint16_t c1 = yptr[yomi_len - 1];
        if ((c0 >= 'a' && c0 <= 'z') || (c0 >= 'A' && c0 <= 'Z')) flags |= (1 << 20);
        if ((c1 >= 'a' && c1 <= 'z') || (c1 >= 'A' && c1 <= 'Z')) flags |= (1 << 21);
    }
    int32_t wc = 0;
    if (cached_meta_ready) {
        if (token_nid != -2 && token_nid != -3) {
            materialized_off = static_cast<int32_t>(tango_arena_.size());
            materialized_len = static_cast<int16_t>(tlen);
            tango_arena_.insert(tango_arena_.end(), tptr, tptr + tlen);
        }
        lex_id = cached_lex_id;
        if (cached_is_bridge) flags |= kFlagIsBridge;
        wc = cached_wc;
    } else if (tptr != nullptr) {
        if (token_nid != -2 && token_nid != -3) {
            materialized_off = static_cast<int32_t>(tango_arena_.size());
            materialized_len = static_cast<int16_t>(tlen);
            tango_arena_.insert(tango_arena_.end(), tptr, tptr + tlen);
        }
        if (use_lex) {
            lex_id = vocab_->lookupId(tptr, tlen);
            if (lex_id < 0 && vocab_->isBridge(tptr, tlen)) flags |= kFlagIsBridge;
        }
        if (ngram_rules_) {
            wc = ngram_rules_->wordClass(tptr, tlen);
        }
    } else if (ngram_rules_ && !ngram_rules_->empty() && (token_nid == -2 || token_nid == -3)) {
        wc = ngram_rules_->wordClass(yptr, yomi_len);
    }

    const int32_t pref = (s_pos == 0 && mozc_seg_ && mozc_seg_->isReady())
        ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l))
        : 0;
    const int32_t adj_cost = cost + pref;
    const int32_t nid = static_cast<int32_t>(node_l_.size());
    node_l_.push_back(l);
    node_r_.push_back(r);
    node_len_.push_back(len);
    node_base_cost_.push_back(cost);
    node_cost_.push_back(adj_cost);
    node_corr_mask_.push_back(corr_mask);
    node_f_.push_back(adj_cost);
    node_prev_.push_back(-1);
    node_spos_.push_back(s_pos);
    node_flags_.push_back(flags);
    node_lex_id_.push_back(lex_id);
    node_last_lex_.push_back(-1);
    node_word_class_.push_back(wc);
    node_token_nid_.push_back(token_nid);
    node_tango_off_.push_back(materialized_off);
    node_tango_len_.push_back(materialized_len);
    node_yomi_off_.push_back(yomi_off);
    node_yomi_len_.push_back(yomi_len);
    node_yomi_in_input_.push_back(yomi_in_input ? 1 : 0);
    node_sysngram_single_.push_back(0);

    if (!keep_all) {
        dedup_stamps_[slot] = dedup_gen_;
        dedup_entries_[slot] = {dedup_key, nid};
        ++dedup_count_;
    }
    return nid;
}

void NativeConversionSession::attachCategoryToNode(int32_t nid, int16_t cat_id) {
    if (cat_id < 0 || nid < 0) return;
    if (node_cat_head_.size() < node_l_.size()) {
        node_cat_head_.resize(node_l_.size(), -1);
    }
    for (int32_t cur = node_cat_head_[static_cast<size_t>(nid)]; cur >= 0; cur = cat_links_[static_cast<size_t>(cur)].next) {
        if (cat_links_[static_cast<size_t>(cur)].cat_id == cat_id) return;
    }
    const int32_t link_idx = static_cast<int32_t>(cat_links_.size());
    cat_links_.push_back(CatLink{cat_id, node_cat_head_[static_cast<size_t>(nid)]});
    node_cat_head_[static_cast<size_t>(nid)] = link_idx;
}

bool NativeConversionSession::addExternalNodeAtPos(
    int32_t pos_node_start,
    int32_t s_pos,
    int16_t len,
    int16_t l,
    int16_t r,
    int32_t base_cost,
    int32_t flags,
    int32_t correction_mask,
    const uint16_t* tptr,
    int32_t tlen,
    const uint16_t* yptr,
    int32_t ylen,
    bool keep_all,
    int16_t cat_id
) {
    const bool use_lex = (lex_ != nullptr && lex_->isReady() && vocab_ != nullptr && vocab_->isReady());
    if (cat_id >= 0) {
        // Exact match of GraphBuilder.kt:317-326, 1552: attach classified category labels onto
        // matching USER/LEARN personal nodes at this position without altering cost/POS/source.
        const int32_t cur_nodes = static_cast<int32_t>(node_l_.size());
        for (int32_t ex = pos_node_start; ex < cur_nodes; ++ex) {
            const int32_t ex_src = (node_flags_[ex] >> 8) & 0xFF;
            if ((ex_src & (4 | 8 | 16)) == 0) continue;
            if (node_spos_[ex] != s_pos || node_len_[ex] != len || node_yomi_len_[ex] != ylen) continue;
            const uint16_t* ex_yptr = node_yomi_in_input_[ex]
                ? (input_u16_.data() + node_yomi_off_[ex])
                : (om_yomi_arena_.data() + node_yomi_off_[ex]);
            if (ylen > 0 && std::memcmp(ex_yptr, yptr, static_cast<size_t>(ylen) * 2u) != 0) continue;
            const uint16_t* ex_tptr = nullptr;
            int32_t ex_tlen = 0;
            getTangoSpan(ex, ex_tptr, ex_tlen);
            if (ex_tlen == tlen && (tlen == 0 || std::memcmp(ex_tptr, tptr, static_cast<size_t>(tlen) * 2u) == 0)) {
                attachCategoryToNode(ex, cat_id);
            }
        }
    }
    if ((flags & kFlagTimeInject) != 0) {
        // Exact match of JapaneseTimeNodeInjector.addIfAbsent: dedup by (sPos, tango) even in MOZC_KEEP_ALL.
        const int32_t cur_nodes = static_cast<int32_t>(node_l_.size());
        for (int32_t ex = pos_node_start; ex < cur_nodes; ++ex) {
            if (node_spos_[ex] != s_pos) continue;
            const uint16_t* ex_tptr = nullptr;
            int32_t ex_tlen = 0;
            getTangoSpan(ex, ex_tptr, ex_tlen);
            if (ex_tlen == tlen && (tlen == 0 || std::memcmp(ex_tptr, tptr, static_cast<size_t>(tlen) * 2u) == 0)) {
                if (node_base_cost_[ex] <= base_cost) return false;
                const int32_t nt = (flags >> 16) & 7;
                const int32_t pref = (nt == NativeMozcSegmenter::kNodeTypeNor && s_pos == 0 && mozc_seg_ && mozc_seg_->isReady())
                    ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l))
                    : 0;
                node_l_[ex] = l;
                node_r_[ex] = r;
                node_base_cost_[ex] = base_cost;
                node_cost_[ex] = base_cost + pref;
                node_f_[ex] = base_cost + pref;
                return true;
            }
        }
        keep_all = true;
    } else if (cat_id >= 0 || !cat_links_.empty()) {
        // Exact match of GraphBuilder.kt:273-290: merge categories onto an identical existing node
        // (tango, yomi, l, r, score, sPos, len, candidateSource) in BOTH MOZC_KEEP_ALL and EXISTING_BY_TANGO_L_R.
        const int32_t cur_nodes = static_cast<int32_t>(node_l_.size());
        const int32_t new_src = (flags >> 8) & 0xFF;
        for (int32_t ex = pos_node_start; ex < cur_nodes; ++ex) {
            if ((node_flags_[ex] & kFlagRemoved) != 0) continue;
            const bool ex_has_cat = (static_cast<size_t>(ex) < node_cat_head_.size() && node_cat_head_[static_cast<size_t>(ex)] >= 0);
            if (cat_id < 0 && !ex_has_cat) continue;
            if (node_spos_[ex] != s_pos || node_len_[ex] != len ||
                node_l_[ex] != l || node_r_[ex] != r ||
                node_base_cost_[ex] != base_cost ||
                ((node_flags_[ex] >> 8) & 0xFF) != new_src ||
                node_yomi_len_[ex] != ylen) {
                continue;
            }
            const uint16_t* ex_yptr = node_yomi_in_input_[ex]
                ? (input_u16_.data() + node_yomi_off_[ex])
                : (om_yomi_arena_.data() + node_yomi_off_[ex]);
            if (ylen > 0 && std::memcmp(ex_yptr, yptr, static_cast<size_t>(ylen) * 2u) != 0) continue;
            const uint16_t* ex_tptr = nullptr;
            int32_t ex_tlen = 0;
            getTangoSpan(ex, ex_tptr, ex_tlen);
            if (ex_tlen == tlen && (tlen == 0 || std::memcmp(ex_tptr, tptr, static_cast<size_t>(tlen) * 2u) == 0)) {
                if (cat_id >= 0) attachCategoryToNode(ex, cat_id);
                return false;
            }
        }
    }
    if (!keep_all) {
        // Exact (tango, l, r) dedup across BOTH System and External nodes at this end_pos
        // (matching GraphBuilder.kt:EXISTING_BY_TANGO_L_R where User/Learn precede System on ties).
        const int32_t cur_nodes = static_cast<int32_t>(node_l_.size());
        const bool incoming_is_personal = (((flags >> 8) & (4 | 8 | 16)) != 0);
        for (int32_t ex = pos_node_start; ex < cur_nodes; ++ex) {
            if ((node_flags_[ex] & kFlagRemoved) != 0) continue;
            if (node_l_[ex] != l || node_r_[ex] != r) continue;
            const uint16_t* ex_tptr = nullptr;
            int32_t ex_tlen = 0;
            getTangoSpan(ex, ex_tptr, ex_tlen);
            if (ex_tlen == tlen && (tlen == 0 || std::memcmp(ex_tptr, tptr, static_cast<size_t>(tlen) * 2u) == 0)) {
                const bool ex_is_system = (((node_flags_[ex] >> 8) & 1) != 0);
                if (base_cost < node_base_cost_[ex] ||
                    (base_cost == node_base_cost_[ex] && incoming_is_personal && ex_is_system)) {
                    const int32_t nt = (flags >> 16) & 7;
                    const int32_t pref = (nt == NativeMozcSegmenter::kNodeTypeNor && s_pos == 0 && mozc_seg_ && mozc_seg_->isReady())
                        ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l))
                        : 0;
                    const int32_t new_toff = static_cast<int32_t>(tango_arena_.size());
                    tango_arena_.insert(tango_arena_.end(), tptr, tptr + tlen);
                    const int32_t new_yoff = static_cast<int32_t>(om_yomi_arena_.size());
                    om_yomi_arena_.insert(om_yomi_arena_.end(), yptr, yptr + ylen);
                    node_spos_[ex] = s_pos;
                    node_len_[ex] = len;
                    node_base_cost_[ex] = base_cost;
                    node_cost_[ex] = base_cost + pref;
                    node_f_[ex] = base_cost + pref;
                    node_corr_mask_[ex] = correction_mask;
                    node_token_nid_[ex] = -4;
                    node_tango_off_[ex] = new_toff;
                    node_tango_len_[ex] = static_cast<int16_t>(tlen);
                    node_yomi_off_[ex] = new_yoff;
                    node_yomi_len_[ex] = static_cast<int16_t>(ylen);
                    node_yomi_in_input_[ex] = 0;
                    node_sysngram_single_[ex] = 0;
                    int32_t new_flags = (node_flags_[ex] & ~(0x003FFF00 | kFlagTailPred)) | ((flags & ~kFlagTimeInject) & 0x003FFF00);
                    if ((correction_mask & 4) != 0) new_flags |= kFlagTailPred;
                    node_flags_[ex] = new_flags;
                    if (static_cast<size_t>(ex) < node_cat_head_.size()) {
                        node_cat_head_[static_cast<size_t>(ex)] = -1;
                    }
                    if (cat_id >= 0) attachCategoryToNode(ex, cat_id);
                    return true;
                }
                return false;
            }
        }
    }

    const int32_t toff = static_cast<int32_t>(tango_arena_.size());
    tango_arena_.insert(tango_arena_.end(), tptr, tptr + tlen);
    const int32_t yoff = static_cast<int32_t>(om_yomi_arena_.size());
    om_yomi_arena_.insert(om_yomi_arena_.end(), yptr, yptr + ylen);

    int32_t lex_id = -1;
    int32_t nflags = flags & ~kFlagTimeInject;
    if ((correction_mask & 4) != 0) nflags |= kFlagTailPred;
    if (use_lex) {
        lex_id = vocab_->lookupId(tptr, tlen);
        if (lex_id < 0 && vocab_->isBridge(tptr, tlen)) nflags |= kFlagIsBridge;
    }
    int32_t wc = ngram_rules_ ? ngram_rules_->wordClass(tptr, tlen) : 0;

    const int32_t nt = (nflags >> 16) & 7;
    const int32_t pref = (nt == NativeMozcSegmenter::kNodeTypeNor && s_pos == 0 && mozc_seg_ && mozc_seg_->isReady())
        ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l))
        : 0;
    const int32_t adj = base_cost + pref;

    node_l_.push_back(l);
    node_r_.push_back(r);
    node_len_.push_back(len);
    node_base_cost_.push_back(base_cost);
    node_cost_.push_back(adj);
    node_corr_mask_.push_back(correction_mask);
    node_f_.push_back(adj);
    node_prev_.push_back(-1);
    node_spos_.push_back(s_pos);
    node_flags_.push_back(nflags);
    node_lex_id_.push_back(lex_id);
    node_last_lex_.push_back(-1);
    node_word_class_.push_back(wc);
    node_token_nid_.push_back(-4); // external node
    node_tango_off_.push_back(toff);
    node_tango_len_.push_back(static_cast<int16_t>(tlen));
    node_yomi_off_.push_back(yoff);
    node_yomi_len_.push_back(static_cast<int16_t>(ylen));
    node_yomi_in_input_.push_back(0);
    node_sysngram_single_.push_back(0);
    if (cat_id >= 0) {
        attachCategoryToNode(static_cast<int32_t>(node_l_.size()) - 1, cat_id);
    }
    return true;
}

void NativeConversionSession::appendChar(uint16_t ch, int64_t* out_search_ns, int64_t* out_fwd_ns) {
    // If appending an ASCII letter extends an existing ASCII run, roll back to run start so
    // maximal-run UNKNOWN nodes match setInput() / GraphBuilder.kt:1601-1642.
    if (isAsciiAlphaU16(ch) && !input_u16_.empty() && isAsciiAlphaU16(input_u16_.back())) {
        std::vector<uint16_t> next = input_u16_;
        next.push_back(ch);
        setInput(next.data(), static_cast<int32_t>(next.size()), out_search_ns, out_fwd_ns);
        return;
    }
    const int32_t cidx = static_cast<int32_t>(input_u16_.size());
    appendCharInternal(ch, nullptr, 0, nullptr, 0, nullptr, cidx, isAsciiAlphaU16(ch), out_search_ns, out_fwd_ns);
}

void NativeConversionSession::appendCharInternal(
    uint16_t ch,
    const int32_t* typo_rec_indices,
    int32_t typo_rec_count,
    const int32_t* ext_indices,
    int32_t ext_count,
    const ExternalNodeBatch* ext_batch,
    int32_t ascii_run_start,
    bool is_ascii_run_end,
    int64_t* out_search_ns,
    int64_t* out_fwd_ns
) {
    const auto t0 = Clock::now();
    clearEphemeralTailIfPresent();
    clearSuffixPenaltyIfApplied();
    const int32_t cidx = static_cast<int32_t>(input_u16_.size());
    input_u16_.push_back(ch);
    fallback_unknown_nid_.push_back(-1);
    fallback_unknown_removed_at_pos_.push_back(0);
    const int32_t pos = cidx + 1; // 1-based end_pos

    // Advance dedup generation (O(1) clear)
    dedup_count_ = 0;
    ++dedup_gen_;
    if (dedup_gen_ == 0) {
        std::fill(dedup_stamps_.begin(), dedup_stamps_.end(), 0);
        dedup_gen_ = 1;
    }

    last_decoded_count_ = 0;
    bool found_at_cidx = false;
    int32_t earliest_unk_invalidated = pos;
    auto noteDictMatchAtStart = [&](int32_t s_pos) {
        if (s_pos == cidx) {
            found_at_cidx = true;
        } else if (s_pos >= 0 && s_pos < cidx) {
            const int32_t unk_nid = fallback_unknown_nid_[static_cast<size_t>(s_pos)];
            if (unk_nid >= 0) {
                node_flags_[static_cast<size_t>(unk_nid)] |= kFlagRemoved;
                fallback_unknown_nid_[static_cast<size_t>(s_pos)] = -1;
                fallback_unknown_removed_at_pos_[static_cast<size_t>(s_pos)] = pos;
                if (s_pos + 1 < earliest_unk_invalidated) {
                    earliest_unk_invalidated = s_pos + 1;
                }
            }
        }
    };

    // 1. Advance Exact LOUDS frontiers (O(1) active frontiers!)
    const int32_t ef_begin = exact_frontier_offsets_[static_cast<size_t>(pos - 1)];
    const int32_t ef_end = exact_frontier_offsets_[static_cast<size_t>(pos)];

    auto emitExactTerm = [&](int32_t s_pos, int32_t node_index) {
        if (!dict_->yomi_is_leaf.getBit(node_index)) return;
        noteDictMatchAtStart(s_pos);
        const int32_t term_id = dict_->yomiGetTermId(node_index);
        int32_t sr = 0, er = 0;
        if (!dict_->getTokenRange(term_id, sr, er)) return;
        const int16_t ylen = static_cast<int16_t>(pos - s_pos);
        for (int32_t ti = sr; ti < er; ++ti) {
            const int16_t pos_idx = dict_->token_pos_indices[static_cast<size_t>(ti)];
            const int32_t wc = static_cast<int32_t>(dict_->token_word_costs[static_cast<size_t>(ti)]);
            const int32_t tnid = dict_->token_node_ids.get(ti);
            addNodeAtPos(
                pos, s_pos, ylen,
                dict_->token_left_ids[static_cast<size_t>(pos_idx)],
                dict_->token_right_ids[static_cast<size_t>(pos_idx)],
                wc, tnid, s_pos, ylen, true, 0
            );
        }
    };

    for (int32_t fi = ef_begin; fi < ef_end; ++fi) {
        const ExactFrontier ef = exact_frontier_pool_[static_cast<size_t>(fi)];
        const int32_t child = dict_->yomiTraverse(ef.node_index, ch);
        if (child >= 0) {
            exact_frontier_pool_.push_back(ExactFrontier{ef.s_pos, child});
            emitExactTerm(ef.s_pos, child);
        }
    }
    // New root start at s_pos = cidx
    {
        const int32_t child = dict_->yomiTraverseRoot(ch);
        if (child >= 0) {
            exact_frontier_pool_.push_back(ExactFrontier{cidx, child});
            emitExactTerm(cidx, child);
        }
    }
    exact_frontier_offsets_.push_back(static_cast<int32_t>(exact_frontier_pool_.size()));

    // 1.5. Flick Typo Correction nodes ending at `pos` (if enabled)
    if (typo_rec_indices && typo_rec_count > 0) {
        const auto& recs = typo_search_out_.nodes;
        const uint16_t* u16 = typo_search_out_.utf16_buf.data();
        int32_t prev_src_yoff = -1;
        int32_t prev_src_ylen = -1;
        int32_t cached_arena_yoff = -1;
        for (int32_t ti = 0; ti < typo_rec_count; ++ti) {
            const SystemGraphNodeRecord& rec = recs[static_cast<size_t>(typo_rec_indices[ti])];
            noteDictMatchAtStart(rec.s_pos);
            int32_t arena_yoff;
            if (rec.yomi_off == prev_src_yoff && rec.yomi_len == prev_src_ylen && cached_arena_yoff >= 0) {
                arena_yoff = cached_arena_yoff;
            } else {
                arena_yoff = static_cast<int32_t>(om_yomi_arena_.size());
                om_yomi_arena_.insert(om_yomi_arena_.end(), u16 + rec.yomi_off, u16 + rec.yomi_off + rec.yomi_len);
                prev_src_yoff = rec.yomi_off;
                prev_src_ylen = rec.yomi_len;
                cached_arena_yoff = arena_yoff;
            }
            addNodeAtPos(
                pos,
                rec.s_pos,
                static_cast<int16_t>(rec.yomi_len),
                rec.left_id,
                rec.right_id,
                rec.cost,
                rec.token_nid,
                arena_yoff,
                static_cast<int16_t>(rec.yomi_len),
                false,
                2 // ConversionCorrection.JAPANESE_FLICK
            );
        }
    }

    // 2. Advance Omission LOUDS frontiers (if enabled)
    if (enable_omission_) {
        const int32_t of_begin = om_frontier_offsets_[static_cast<size_t>(pos - 1)];
        const int32_t of_end = om_frontier_offsets_[static_cast<size_t>(pos)];
        uint16_t vars[3];
        const int32_t vcount = omissionCharVariations(ch, vars);

        auto emitOmissionTerm = [&](const OmFrontier& of) {
            if (!of.omitted || !dict_->yomi_is_leaf.getBit(of.node_index)) return;
            noteDictMatchAtStart(of.s_pos);
            const int32_t term_id = dict_->yomiGetTermId(of.node_index);
            int32_t sr = 0, er = 0;
            if (!dict_->getTokenRange(term_id, sr, er)) return;
            // Top-12 lowest wordCost (exact match of louds_native.cpp)
            int32_t top[12];
            int32_t sel = 0;
            for (int32_t ti = sr; ti < er; ++ti) {
                const int16_t wc = dict_->token_word_costs[static_cast<size_t>(ti)];
                int32_t ins = sel;
                while (ins > 0 && wc < dict_->token_word_costs[static_cast<size_t>(top[ins - 1])]) {
                    if (ins < 12) top[ins] = top[ins - 1];
                    --ins;
                }
                if (ins < 12) {
                    top[ins] = ti;
                    if (sel < 12) ++sel;
                }
            }
            for (int32_t k = 0; k < sel; ++k) {
                const int32_t ti = top[k];
                const int16_t pos_idx = dict_->token_pos_indices[static_cast<size_t>(ti)];
                const int32_t wc = static_cast<int32_t>(dict_->token_word_costs[static_cast<size_t>(ti)]) + omission_offset_score_;
                const int32_t tnid = dict_->token_node_ids.get(ti);
                addNodeAtPos(
                    pos, of.s_pos, of.yomi_len,
                    dict_->token_left_ids[static_cast<size_t>(pos_idx)],
                    dict_->token_right_ids[static_cast<size_t>(pos_idx)],
                    wc, tnid, of.yomi_off, of.yomi_len, false, 1
                );
            }
        };

        for (int32_t fi = of_begin; fi < of_end; ++fi) {
            const OmFrontier of = om_frontier_pool_[static_cast<size_t>(fi)];
            if (of.s_pos <= last_omission_skip_until_) continue;
            int32_t cs = 0, ce = 0, fl = 0;
            if (!dict_->yomiChildrenRange(of.node_index, cs, ce, fl)) continue;
            const int32_t deg = ce - cs;
            int32_t matched[3] = {-1, -1, -1};
            int32_t found = 0;
            for (int32_t k = 0; k < deg; ++k) {
                const uint16_t lbl = dict_->yomi_labels.get(fl + k);
                for (int32_t vi = 0; vi < vcount; ++vi) {
                    if (matched[vi] < 0 && lbl == vars[vi]) {
                        matched[vi] = cs + k;
                        ++found;
                    }
                }
                if (found == vcount) break;
            }
            for (int32_t vi = 0; vi < vcount; ++vi) {
                if (matched[vi] < 0) continue;
                const int32_t new_off = static_cast<int32_t>(om_yomi_arena_.size());
                om_yomi_arena_.resize(static_cast<size_t>(new_off + of.yomi_len + 1));
                std::memcpy(om_yomi_arena_.data() + new_off, om_yomi_arena_.data() + of.yomi_off,
                            static_cast<size_t>(of.yomi_len) * 2u);
                om_yomi_arena_[static_cast<size_t>(new_off + of.yomi_len)] = vars[vi];
                OmFrontier next_of{
                    of.s_pos, matched[vi], new_off,
                    static_cast<int16_t>(of.yomi_len + 1),
                    static_cast<uint8_t>(of.omitted || (vars[vi] != ch))
                };
                om_frontier_pool_.push_back(next_of);
                emitOmissionTerm(next_of);
            }
        }
        // New omission start at s_pos = cidx (skip when suffix has 4+ consecutive identical chars)
        if (cidx > last_omission_skip_until_) {
            for (int32_t vi = 0; vi < vcount; ++vi) {
                const int32_t child = dict_->yomiTraverseRoot(vars[vi]);
                if (child < 0) continue;
                const int32_t new_off = static_cast<int32_t>(om_yomi_arena_.size());
                om_yomi_arena_.push_back(vars[vi]);
                OmFrontier next_of{
                    cidx, child, new_off, 1,
                    static_cast<uint8_t>(vars[vi] != ch)
                };
                om_frontier_pool_.push_back(next_of);
                emitOmissionTerm(next_of);
            }
        }
        om_frontier_offsets_.push_back(static_cast<int32_t>(om_frontier_pool_.size()));
    } else {
        om_frontier_offsets_.push_back(static_cast<int32_t>(om_frontier_pool_.size()));
    }

    // 2.5. External (User / Learn / Time) nodes ending at `pos` (single-JNI batch injection)
    if (ext_batch && ext_indices && ext_count > 0) {
        const bool keep_all = keep_all_nodes_ || (mozc_seg_ != nullptr && mozc_seg_->isReady());
        const int32_t pos_node_start = pos_node_offsets_[static_cast<size_t>(pos)];
        for (int32_t ei = 0; ei < ext_count; ++ei) {
            const int32_t idx = ext_indices[ei];
            if ((ext_batch->flags[idx] & kFlagTimeInject) == 0 &&
                (((ext_batch->flags[idx] >> 8) & 2) == 0)) {
                noteDictMatchAtStart(ext_batch->s_pos[idx]);
            }
            addExternalNodeAtPos(
                pos_node_start,
                ext_batch->s_pos[idx],
                ext_batch->len[idx],
                ext_batch->l[idx],
                ext_batch->r[idx],
                ext_batch->base_cost[idx],
                ext_batch->flags[idx],
                ext_batch->correction_mask[idx],
                ext_batch->tango_u16 + ext_batch->tango_offsets[idx],
                ext_batch->tango_lens[idx],
                ext_batch->yomi_u16 + ext_batch->yomi_offsets[idx],
                ext_batch->yomi_lens[idx],
                keep_all,
                ext_batch->cat_ids ? ext_batch->cat_ids[idx] : static_cast<int16_t>(-1)
            );
        }
    }

    // 3. Mozc-style ASCII alphabet maximal-run UNKNOWN nodes / 1-char UNKNOWN fallback
    if (isAsciiAlphaU16(ch)) {
        // Exact match of GraphBuilder.kt:1601-1642: emit maximal-run UNKNOWN nodes [s, pos)
        // for every s in [ascii_run_start, pos) at the end of a contiguous ASCII alphabet run.
        if (is_ascii_run_end) {
            for (int32_t s = ascii_run_start; s < pos; ++s) {
                const int16_t rlen = static_cast<int16_t>(pos - s);
                const int32_t rcost = (rlen > 1) ? (32767 / 2) : 32767;
                addNodeAtPos(pos, s, rlen, 1841, 1841, rcost, -3, s, rlen, true, 0, /*force_keep=*/true);
            }
        }
    } else if (!found_at_cidx) {
        const int32_t unk_nid = addNodeAtPos(pos, cidx, 1, 0, 0, 10000, -3, cidx, 1, true, 0, /*force_keep=*/true);
        if (unk_nid >= 0) {
            fallback_unknown_nid_[static_cast<size_t>(cidx)] = unk_nid;
        }
    }

    pos_node_offsets_.push_back(static_cast<int32_t>(node_l_.size()));
    tango_arena_checkpoints_.push_back(static_cast<int32_t>(tango_arena_.size()));
    om_yomi_checkpoints_.push_back(static_cast<int32_t>(om_yomi_arena_.size()));
    cat_links_checkpoints_.push_back(static_cast<int32_t>(cat_links_.size()));

    const auto t1 = Clock::now();
    if (out_search_ns) *out_search_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count();

    // 4. Incremental Forward DP: if a multi-char dictionary match invalidated an earlier 1-char
    // UNKNOWN node (matching GraphBuilder.kt:1580-1599), refresh Forward DP from that position.
    if (earliest_unk_invalidated < pos) {
        const int32_t keep_beam = beam_pos_offsets_[static_cast<size_t>(earliest_unk_invalidated)];
        beam_nodes_.resize(static_cast<size_t>(keep_beam));
        beam_pos_offsets_.resize(static_cast<size_t>(earliest_unk_invalidated + 1));
        for (int32_t rp = earliest_unk_invalidated; rp < pos; ++rp) {
            runForwardDpAtPosition(rp);
        }
        frozen_prefix_nid_ = -1;
        frozen_prefix_utf16_.clear();
        frozen_prefix_utf8_.clear();
    }
    runForwardDpAtPosition(pos);

    const auto t2 = Clock::now();
    if (out_fwd_ns) *out_fwd_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(t2 - t1).count();
}

void NativeConversionSession::setInput(
    const uint16_t* utf16,
    int32_t len,
    int64_t* out_search_ns,
    int64_t* out_fwd_ns
) {
    setInputWithFlickTypo(
        utf16, len,
        false, 3000,
        nullptr, nullptr, nullptr,
        nullptr,
        out_search_ns, out_fwd_ns
    );
}

int32_t NativeConversionSession::setInputWithFlickTypo(
    const uint16_t* utf16,
    int32_t len,
    bool enable_typo,
    int32_t typo_offset_score,
    const int32_t* typo_cand_offsets,
    const uint16_t* typo_cand_ch,
    const int32_t* typo_cand_packed,
    const ExternalNodeBatch* ext_nodes,
    int64_t* out_search_ns,
    int64_t* out_fwd_ns
) {
    const int32_t cur_len = static_cast<int32_t>(input_u16_.size());
    int32_t common = 0;
    const int32_t min_len = std::min(cur_len, len);
    while (common < min_len && input_u16_[static_cast<size_t>(common)] == utf16[common]) {
        ++common;
    }

    const bool has_new_cands = enable_typo && len >= 2 && typo_cand_offsets && typo_cand_ch && typo_cand_packed;
    const bool has_prev_cands = last_typo_enabled_ && cur_len >= 2 &&
        static_cast<int32_t>(last_typo_offsets_.size()) >= cur_len + 1;

    if (last_typo_enabled_ != enable_typo) {
        common = 0;
    } else if (enable_typo) {
        if (last_typo_offset_score_ != typo_offset_score) {
            common = 0;
        } else {
            // Verify packed typo candidates (which include spatialPriors) match for 0..common-1.
            if (has_new_cands && has_prev_cands) {
                int32_t cand_common = 0;
                for (int32_t p = 0; p < common; ++p) {
                    const int32_t a0 = last_typo_offsets_[static_cast<size_t>(p)];
                    const int32_t a1 = last_typo_offsets_[static_cast<size_t>(p + 1)];
                    const int32_t b0 = typo_cand_offsets[p];
                    const int32_t b1 = typo_cand_offsets[p + 1];
                    const int32_t cnt = a1 - a0;
                    if (cnt != (b1 - b0)) break;
                    if (cnt > 0 && (
                        std::memcmp(last_typo_ch_.data() + a0, typo_cand_ch + b0, static_cast<size_t>(cnt) * sizeof(uint16_t)) != 0 ||
                        std::memcmp(last_typo_packed_.data() + a0, typo_cand_packed + b0, static_cast<size_t>(cnt) * sizeof(int32_t)) != 0
                    )) {
                        break;
                    }
                    ++cand_common;
                }
                common = cand_common;
            } else if (has_new_cands != has_prev_cands) {
                common = 0;
            }
            // Enforce exact flick-typo length-regime boundaries (matching GraphBuilder.kt:416-448):
            // - len >= 5 enables `allow_single_char_grammar` AND `rem_len == 1` everywhere -> O(1) incremental reuse!
            // - len == 4 enables `allow_single_char_grammar` with `rem_len >= 2`
            // - len 2..3 disables `allow_single_char_grammar` with `rem_len >= 2`
            // - len <= 1 skips typo search
            const bool exact_cache_hit = (cur_len == len && common == len);
            const bool same_ge5 = (cur_len >= 5 && len >= 5);
            const bool truncate_2_3 = (cur_len >= 2 && cur_len <= 3 && len >= 2 && len <= 3 && common == len);
            if (!exact_cache_hit && !same_ge5 && !truncate_2_3) {
                common = 0;
            }
        }
    }

    const int32_t new_om_skip = enable_omission_ ? lastConsecutiveRun5Start(utf16, len) : -1;
    if (enable_omission_ && new_om_skip != last_omission_skip_until_) {
        common = 0;
    }
    // Never split a maximal ASCII alphabet run across an append or truncate boundary
    // (exact match of GraphBuilder.kt:428-430, 454).
    if (common > 0) {
        const bool append_splits_alpha = (common < len && isAsciiAlphaU16(utf16[common - 1]) && isAsciiAlphaU16(utf16[common]));
        const bool truncate_splits_alpha = (common < cur_len && isAsciiAlphaU16(input_u16_[static_cast<size_t>(common - 1)]) && isAsciiAlphaU16(input_u16_[static_cast<size_t>(common)]));
        if (append_splits_alpha || truncate_splits_alpha) {
            while (common > 0 && isAsciiAlphaU16(utf16[common - 1])) {
                --common;
            }
        }
    }
    // If truncation removes a multi-char dictionary word that previously suppressed an earlier
    // 1-char UNKNOWN fallback at index s, roll back to s so the fallback is cleanly re-emitted.
    if (common > 0 && common < cur_len) {
        const int32_t check_limit = std::min(common, static_cast<int32_t>(fallback_unknown_removed_at_pos_.size()));
        for (int32_t s = 0; s < check_limit; ++s) {
            if (fallback_unknown_removed_at_pos_[static_cast<size_t>(s)] > common) {
                common = s;
                break;
            }
        }
    }

    if (common == cur_len && cur_len == len) {
        if (out_search_ns) *out_search_ns = 0;
        if (out_fwd_ns) *out_fwd_ns = 0;
        return common;
    }

    if (common < cur_len) {
        truncateTo(common);
    }

    // Persist flick-typo settings & candidate tables for next incremental step
    last_typo_enabled_ = enable_typo;
    last_typo_offset_score_ = typo_offset_score;
    last_omission_skip_until_ = new_om_skip;
    if (has_new_cands) {
        const int32_t total_cands = typo_cand_offsets[len];
        last_typo_offsets_.assign(typo_cand_offsets, typo_cand_offsets + len + 1);
        last_typo_ch_.assign(typo_cand_ch, typo_cand_ch + total_cands);
        last_typo_packed_.assign(typo_cand_packed, typo_cand_packed + total_cands);
    } else {
        last_typo_offsets_.clear();
        last_typo_ch_.clear();
        last_typo_packed_.clear();
    }

    int64_t s_sum = 0;
    int64_t f_sum = 0;

    // Run flick-typo-only native search once for the suffix (common+1..len) and bucket by end_index
    bool has_typo_buckets = false;
    if (has_new_cands && common < len) {
        const auto ts0 = Clock::now();
        SystemGraphSearchInput tin{};
        tin.input_utf16 = utf16;
        tin.input_len = len;
        tin.reusable_prefix_len = (common > 0) ? common : -1;
        tin.enable_typo = true;
        tin.enable_omission = enable_omission_;
        tin.typo_only = true;
        tin.allow_single_char_grammar = (len >= 4);
        tin.typo_offset_score = typo_offset_score;
        tin.omission_offset_score = omission_offset_score_;
        tin.max_typo_results = 16;
        tin.max_typo_len = 12;
        tin.typo_cand_offsets = typo_cand_offsets;
        tin.typo_cand_ch = typo_cand_ch;
        tin.typo_cand_packed = typo_cand_packed;

        dict_->searchSystemGraph(tin, typo_search_out_);

        const int32_t span = len - common;
        typo_bucket_offsets_.assign(static_cast<size_t>(span + 2), 0);
        const int32_t nrecs = static_cast<int32_t>(typo_search_out_.nodes.size());
        for (int32_t ri = 0; ri < nrecs; ++ri) {
            const int32_t ep = typo_search_out_.nodes[static_cast<size_t>(ri)].end_index;
            if (ep > common && ep <= len) {
                ++typo_bucket_offsets_[static_cast<size_t>(ep - common + 1)];
            }
        }
        for (int32_t k = 1; k <= span + 1; ++k) {
            typo_bucket_offsets_[static_cast<size_t>(k)] += typo_bucket_offsets_[static_cast<size_t>(k - 1)];
        }
        typo_bucket_indices_.resize(static_cast<size_t>(typo_bucket_offsets_[static_cast<size_t>(span + 1)]));
        // Stable counting sort preserving exact increasing (s_pos, token_rank) order
        std::vector<int32_t> write_pos(typo_bucket_offsets_.begin(), typo_bucket_offsets_.end());
        for (int32_t ri = 0; ri < nrecs; ++ri) {
            const int32_t ep = typo_search_out_.nodes[static_cast<size_t>(ri)].end_index;
            if (ep > common && ep <= len) {
                const int32_t slot = write_pos[static_cast<size_t>(ep - common)]++;
                typo_bucket_indices_[static_cast<size_t>(slot)] = ri;
            }
        }
        has_typo_buckets = true;
        s_sum += std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - ts0).count();
    }

    // Bucket optional external (User / Learn) nodes by end_pos in (common+1..len)
    bool has_ext_buckets = false;
    if (ext_nodes && ext_nodes->count > 0 && common < len) {
        const int32_t span = len - common;
        ext_bucket_offsets_.assign(static_cast<size_t>(span + 2), 0);
        for (int32_t ei = 0; ei < ext_nodes->count; ++ei) {
            const int32_t ep = ext_nodes->end_pos[ei];
            if (ep > common && ep <= len) {
                ++ext_bucket_offsets_[static_cast<size_t>(ep - common + 1)];
            }
        }
        for (int32_t k = 1; k <= span + 1; ++k) {
            ext_bucket_offsets_[static_cast<size_t>(k)] += ext_bucket_offsets_[static_cast<size_t>(k - 1)];
        }
        ext_bucket_indices_.resize(static_cast<size_t>(ext_bucket_offsets_[static_cast<size_t>(span + 1)]));
        std::vector<int32_t> write_pos(ext_bucket_offsets_.begin(), ext_bucket_offsets_.end());
        for (int32_t ei = 0; ei < ext_nodes->count; ++ei) {
            const int32_t ep = ext_nodes->end_pos[ei];
            if (ep > common && ep <= len) {
                const int32_t slot = write_pos[static_cast<size_t>(ep - common)]++;
                ext_bucket_indices_[static_cast<size_t>(slot)] = ei;
            }
        }
        has_ext_buckets = true;
    }

    for (int32_t i = common; i < len; ++i) {
        const int32_t pos = i + 1;
        const int32_t* typo_ptr = nullptr;
        int32_t typo_cnt = 0;
        if (has_typo_buckets) {
            const int32_t b0 = typo_bucket_offsets_[static_cast<size_t>(pos - common)];
            const int32_t b1 = typo_bucket_offsets_[static_cast<size_t>(pos - common + 1)];
            if (b1 > b0) {
                typo_ptr = typo_bucket_indices_.data() + b0;
                typo_cnt = b1 - b0;
            }
        }

        const int32_t* ext_ptr = nullptr;
        int32_t ext_cnt = 0;
        if (has_ext_buckets) {
            const int32_t e0 = ext_bucket_offsets_[static_cast<size_t>(pos - common)];
            const int32_t e1 = ext_bucket_offsets_[static_cast<size_t>(pos - common + 1)];
            if (e1 > e0) {
                ext_ptr = ext_bucket_indices_.data() + e0;
                ext_cnt = e1 - e0;
            }
        }

        int32_t ascii_run_start = i;
        bool is_ascii_run_end = false;
        if (isAsciiAlphaU16(utf16[i])) {
            while (ascii_run_start > 0 && isAsciiAlphaU16(utf16[ascii_run_start - 1])) {
                --ascii_run_start;
            }
            is_ascii_run_end = (i + 1 == len || !isAsciiAlphaU16(utf16[i + 1]));
        }

        int64_t s_ns = 0, f_ns = 0;
        appendCharInternal(
            utf16[i],
            typo_ptr, typo_cnt,
            ext_ptr, ext_cnt, ext_nodes,
            ascii_run_start, is_ascii_run_end,
            &s_ns, &f_ns
        );
        s_sum += s_ns;
        f_sum += f_ns;
    }
    if (has_typo_buckets) {
        typo_search_out_.found_at_start.clear();
        typo_search_out_.nodes.clear();
        typo_search_out_.utf16_buf.clear();
        if (typo_search_out_.nodes.capacity() > 4096u) {
            typo_search_out_.nodes.shrink_to_fit();
        }
        if (typo_search_out_.utf16_buf.capacity() > 32768u) {
            typo_search_out_.utf16_buf.shrink_to_fit();
        }
    }
    if (out_search_ns) *out_search_ns = s_sum;
    if (out_fwd_ns) *out_fwd_ns = f_sum;
    return common;
}

void NativeConversionSession::runForwardDpAtPosition(int32_t pos) {
    const int32_t n_start = pos_node_offsets_[static_cast<size_t>(pos)];
    const int32_t n_end = pos_node_offsets_[static_cast<size_t>(pos + 1)];
    const int32_t n_count = n_end - n_start;
    const bool use_lex = (lex_ != nullptr && lex_->isReady());
    uint64_t* ccache = local_conn_cache_.data();
    uint64_t* lcache = local_lex_cache_.data();

    for (int32_t nid = n_start; nid < n_end; ++nid) {
        if ((node_flags_[nid] & kFlagRemoved) != 0) {
            node_prev_[nid] = -1;
            node_f_[nid] = INT32_MAX;
            continue;
        }
        const int32_t node_score = node_cost_[nid];
        const int32_t node_l = static_cast<int32_t>(node_l_[nid]);
        const int32_t curr_lex = use_lex ? node_lex_id_[nid] : -1;
        const bool is_bridge = (use_lex && curr_lex < 0 && (node_flags_[nid] & kFlagIsBridge) != 0);
        const int32_t prev_pos = pos - static_cast<int32_t>(node_len_[nid]);

        int32_t best_score = INT32_MAX;
        int32_t best_prev = -1;

        if (prev_pos == 0) {
            const int32_t edge_cost = conn_->costFast(0, node_l, ccache, kConnCacheMask);
            best_score = node_score + edge_cost;
            best_prev = 0;
        } else if (prev_pos > 0 && prev_pos < pos) {
            const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(prev_pos)];
            const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(prev_pos + 1)];
            if (curr_lex >= 0) {
                // Exact branch-and-bound: beam_nodes_ is sorted ascending by node_f_,
                // compact conn cost >= 0, and lex bonus >= -max_bonus_cost.
                const bool can_bnb = !conn_->isDense();
                const int32_t lb_base = node_score - lex_->maxBonusCost();
                for (int32_t bi = pb0; bi < pb1; ++bi) {
                    const int32_t prev_id = beam_nodes_[static_cast<size_t>(bi)];
                    const int32_t pf = node_f_[prev_id];
                    if (pf == INT32_MAX) continue;
                    if (can_bnb && best_score != INT32_MAX && pf + lb_base >= best_score) break;
                    const int32_t edge_cost = conn_->costFast(static_cast<int32_t>(node_r_[prev_id]), node_l, ccache, kConnCacheMask);
                    const int32_t prev_lex = node_last_lex_[prev_id];
                    const int32_t lex_cost = (prev_lex >= 0)
                        ? lex_->edgeCostFast(prev_lex, curr_lex, lcache, kLexCacheMask)
                        : 0;
                    const int32_t temp = pf + node_score + edge_cost + lex_cost;
                    if (temp < best_score) {
                        best_score = temp;
                        best_prev = prev_id;
                    }
                }
            } else {
                // Exact branch-and-bound: beam_nodes_ is sorted ascending by node_f_ and compact conn cost >= 0.
                const bool can_bnb = !conn_->isDense();
                for (int32_t bi = pb0; bi < pb1; ++bi) {
                    const int32_t prev_id = beam_nodes_[static_cast<size_t>(bi)];
                    const int32_t pf = node_f_[prev_id];
                    if (pf == INT32_MAX) continue;
                    if (can_bnb && best_score != INT32_MAX && pf + node_score >= best_score) break;
                    const int32_t edge_cost = conn_->costFast(static_cast<int32_t>(node_r_[prev_id]), node_l, ccache, kConnCacheMask);
                    const int32_t temp = pf + node_score + edge_cost;
                    if (temp < best_score) {
                        best_score = temp;
                        best_prev = prev_id;
                    }
                }
            }
        }

        node_prev_[nid] = best_prev;
        node_f_[nid] = best_score;
        if (use_lex) {
            if (curr_lex >= 0) node_last_lex_[nid] = curr_lex;
            else if (is_bridge && best_prev >= 0) node_last_lex_[nid] = node_last_lex_[best_prev];
            else node_last_lex_[nid] = -1;
        }
    }

    // Beam pruning at position `pos` (ALWAYS sorted ascending by node_f_ for exact branch-and-bound!)
    if (ephemeral_tail_len_ == pos && ephemeral_tail_node_start_ > n_start && ephemeral_tail_node_start_ < n_end) {
        auto cmp = [&](int32_t a, int32_t b) {
            const int32_t fa = node_f_[a];
            const int32_t fb = node_f_[b];
            return (fa != fb) ? (fa < fb) : (a < b);
        };
        beam_sort_tmp_.clear();
        for (int32_t nid = n_start; nid < ephemeral_tail_node_start_; ++nid) {
            if ((node_flags_[nid] & kFlagRemoved) == 0) beam_sort_tmp_.push_back(nid);
        }
        const int32_t reg_count = static_cast<int32_t>(beam_sort_tmp_.size());
        const int32_t reg_keep = std::min(reg_count, beam_width_);
        if (reg_keep < reg_count) {
            std::nth_element(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + reg_keep, beam_sort_tmp_.end(), cmp);
        }
        std::sort(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + reg_keep, cmp);
        for (int32_t k = 0; k < reg_keep; ++k) beam_nodes_.push_back(beam_sort_tmp_[static_cast<size_t>(k)]);

        beam_sort_tmp_.clear();
        for (int32_t nid = ephemeral_tail_node_start_; nid < n_end; ++nid) {
            if ((node_flags_[nid] & kFlagRemoved) == 0) beam_sort_tmp_.push_back(nid);
        }
        const int32_t tail_count = static_cast<int32_t>(beam_sort_tmp_.size());
        const int32_t tail_keep = std::min(tail_count, std::min(beam_width_, 12));
        if (tail_keep < tail_count) {
            std::nth_element(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + tail_keep, beam_sort_tmp_.end(), cmp);
        }
        std::sort(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + tail_keep, cmp);
        for (int32_t k = 0; k < tail_keep; ++k) beam_nodes_.push_back(beam_sort_tmp_[static_cast<size_t>(k)]);
    } else if (n_count <= beam_width_) {
        const size_t base_idx = beam_nodes_.size();
        int32_t kept = 0;
        for (int32_t nid = n_start; nid < n_end; ++nid) {
            if ((node_flags_[nid] & kFlagRemoved) == 0) {
                beam_nodes_.push_back(nid);
                ++kept;
            }
        }
        // Tiny insertion sort (kept <= 20)
        for (int32_t i = 1; i < kept; ++i) {
            const int32_t key = beam_nodes_[base_idx + static_cast<size_t>(i)];
            const int32_t kf = node_f_[key];
            int32_t j = i - 1;
            while (j >= 0) {
                const int32_t cur = beam_nodes_[base_idx + static_cast<size_t>(j)];
                const int32_t cf = node_f_[cur];
                if (cf < kf || (cf == kf && cur < key)) break;
                beam_nodes_[base_idx + static_cast<size_t>(j + 1)] = cur;
                --j;
            }
            beam_nodes_[base_idx + static_cast<size_t>(j + 1)] = key;
        }
    } else {
        beam_sort_tmp_.clear();
        beam_sort_tmp_.reserve(static_cast<size_t>(n_count));
        for (int32_t nid = n_start; nid < n_end; ++nid) {
            if ((node_flags_[nid] & kFlagRemoved) == 0) beam_sort_tmp_.push_back(nid);
        }
        const int32_t alive = static_cast<int32_t>(beam_sort_tmp_.size());
        const int32_t keep = std::min(alive, beam_width_);
        auto cmp = [&](int32_t a, int32_t b) {
            const int32_t fa = node_f_[a];
            const int32_t fb = node_f_[b];
            return (fa != fb) ? (fa < fb) : (a < b);
        };
        if (keep < alive) {
            std::partial_sort(
                beam_sort_tmp_.begin(),
                beam_sort_tmp_.begin() + keep,
                beam_sort_tmp_.end(),
                cmp
            );
        } else {
            std::sort(beam_sort_tmp_.begin(), beam_sort_tmp_.end(), cmp);
        }
        for (int32_t k = 0; k < keep; ++k) {
            beam_nodes_.push_back(beam_sort_tmp_[static_cast<size_t>(k)]);
        }
    }
    beam_pos_offsets_.push_back(static_cast<int32_t>(beam_nodes_.size()));
}

int32_t NativeConversionSession::findBestEosPrev(int32_t& out_eos_cost) {
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L <= 0) {
        out_eos_cost = 0;
        return -1;
    }
    const int32_t b0 = beam_pos_offsets_[static_cast<size_t>(L)];
    const int32_t b1 = beam_pos_offsets_[static_cast<size_t>(L + 1)];
    uint64_t* ccache = local_conn_cache_.data();
    int32_t best_cost = INT32_MAX;
    int32_t best_prev = -1;
    for (int32_t bi = b0; bi < b1; ++bi) {
        const int32_t prev_id = beam_nodes_[static_cast<size_t>(bi)];
        if (node_f_[prev_id] == INT32_MAX) continue;
        const int32_t c = node_f_[prev_id] + conn_->costFast(static_cast<int32_t>(node_r_[prev_id]), 0, ccache, kConnCacheMask);
        if (c < best_cost) {
            best_cost = c;
            best_prev = prev_id;
        }
    }
    out_eos_cost = best_cost;
    return best_prev;
}

int32_t NativeConversionSession::findConfluenceNode(int32_t max_end_pos) const {
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L <= 0 || max_end_pos <= 0) return 0;

    // Collect surviving beam nodes at position L (at most beam_width_, usually <= 32)
    const int32_t b0 = beam_pos_offsets_[static_cast<size_t>(L)];
    const int32_t b1 = beam_pos_offsets_[static_cast<size_t>(L + 1)];
    int32_t active[64];
    int32_t cnt = 0;
    for (int32_t bi = b0; bi < b1 && cnt < 64; ++bi) {
        const int32_t nid = beam_nodes_[static_cast<size_t>(bi)];
        if (node_prev_[nid] >= 0) active[cnt++] = nid;
    }
    if (cnt == 0) return 0;

    // Repeatedly step back the largest node ID until all beam paths converge to a single node
    while (cnt > 1) {
        int32_t max_nid = active[0];
        for (int32_t i = 1; i < cnt; ++i) {
            if (active[i] > max_nid) max_nid = active[i];
        }
        if (max_nid <= 0) return 0;
        int32_t parent = node_prev_[max_nid];
        if (parent < 0) parent = 0;
        int32_t write = 0;
        bool parent_present = false;
        for (int32_t i = 0; i < cnt; ++i) {
            if (active[i] == max_nid) continue;
            if (active[i] == parent) parent_present = true;
            active[write++] = active[i];
        }
        if (!parent_present) active[write++] = parent;
        cnt = write;
    }

    int32_t c = active[0];
    while (c > 0 && (node_spos_[c] + node_len_[c]) > max_end_pos) {
        c = node_prev_[c];
        if (c < 0) return 0;
    }
    return c;
}

void NativeConversionSession::reconstructPrefixToNode(int32_t target_nid, std::vector<uint16_t>& out_utf16) {
    if (target_nid <= 0) {
        out_utf16.clear();
        return;
    }
    if (target_nid == frozen_prefix_nid_) {
        out_utf16 = frozen_prefix_utf16_;
        return;
    }
    // Check if frozen_prefix_nid_ is an ancestor of target_nid to avoid re-walking from BOS!
    backtrack_tmp_.clear();
    int32_t cur = target_nid;
    bool hit_frozen = false;
    while (cur > 0) {
        if (cur == frozen_prefix_nid_) {
            hit_frozen = true;
            break;
        }
        backtrack_tmp_.push_back(cur);
        cur = node_prev_[cur];
    }
    if (hit_frozen) {
        out_utf16 = frozen_prefix_utf16_;
    } else {
        out_utf16.clear();
    }
    for (int32_t i = static_cast<int32_t>(backtrack_tmp_.size()) - 1; i >= 0; --i) {
        const uint16_t* ptr = nullptr;
        int32_t len = 0;
        getTangoSpan(backtrack_tmp_[static_cast<size_t>(i)], ptr, len);
        out_utf16.insert(out_utf16.end(), ptr, ptr + len);
    }
}

void NativeConversionSession::solveBest1(SessionSolveResult& out) {
    const auto t0 = Clock::now();
    out.surfaces_utf8.clear();
    out.costs.clear();
    out.queue_elements = 0;

    int32_t eos_cost = 0;
    const int32_t best_prev = findBestEosPrev(eos_cost);
    if (best_prev < 0) {
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    // Update provably invariant confluence prefix cache (100% exact for 1-best!)
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    int32_t min_alive_spos = L;
    const int32_t ef0 = exact_frontier_offsets_[static_cast<size_t>(L)];
    const int32_t ef1 = exact_frontier_offsets_[static_cast<size_t>(L + 1)];
    for (int32_t fi = ef0; fi < ef1; ++fi) {
        if (exact_frontier_pool_[static_cast<size_t>(fi)].s_pos < min_alive_spos) {
            min_alive_spos = exact_frontier_pool_[static_cast<size_t>(fi)].s_pos;
        }
    }
    if (enable_omission_) {
        const int32_t of0 = om_frontier_offsets_[static_cast<size_t>(L)];
        const int32_t of1 = om_frontier_offsets_[static_cast<size_t>(L + 1)];
        for (int32_t fi = of0; fi < of1; ++fi) {
            if (om_frontier_pool_[static_cast<size_t>(fi)].s_pos < min_alive_spos) {
                min_alive_spos = om_frontier_pool_[static_cast<size_t>(fi)].s_pos;
            }
        }
    }
    const int32_t conf_nid = findConfluenceNode(min_alive_spos);
    if (conf_nid > 0 && conf_nid != frozen_prefix_nid_) {
        reconstructPrefixToNode(conf_nid, out_utf16_tmp_);
        frozen_prefix_utf16_.swap(out_utf16_tmp_);
        frozen_prefix_utf8_ = utf16ToUtf8Local(frozen_prefix_utf16_.data(), frozen_prefix_utf16_.size());
        frozen_prefix_nid_ = conf_nid;
    }
    out.confluence_pos = (frozen_prefix_nid_ > 0) ? (node_spos_[frozen_prefix_nid_] + node_len_[frozen_prefix_nid_]) : 0;

    // Any active N-gram rule set can contain negative bonuses off the Viterbi 1-best path or
    // wildcard rules, so delegate to exact K=1 A* (window=0) whenever ngram_rules_ is non-empty.
    if (ngram_rules_ && !ngram_rules_->empty()) {
        solveKBest(1, 0, out);
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    // Fast incremental UTF-8 assembly: reuse frozen_prefix_utf8_ and only encode tail!
    backtrack_tmp_.clear();
    int32_t cur = best_prev;
    bool hit_frozen = false;
    bool has_digit = false;
    while (cur > 0) {
        if (cur == frozen_prefix_nid_) { hit_frozen = true; break; }
        const uint16_t* tptr = nullptr;
        int32_t tlen = 0;
        getTangoSpan(cur, tptr, tlen);
        for (int32_t ti = 0; ti < tlen; ++ti) {
            const uint16_t ch = tptr[ti];
            if ((ch >= 0x0030u && ch <= 0x0039u) || (ch >= 0xFF10u && ch <= 0xFF19u)) {
                has_digit = true;
                break;
            }
        }
        backtrack_tmp_.push_back(cur);
        cur = node_prev_[cur];
    }
    if (!has_digit && hit_frozen) {
        for (uint16_t ch : frozen_prefix_utf16_) {
            if ((ch >= 0x0030u && ch <= 0x0039u) || (ch >= 0xFF10u && ch <= 0xFF19u)) {
                has_digit = true;
                break;
            }
        }
    }
    if (has_digit) {
        solveKBest(1, 0, out);
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }
    out_utf16_tmp_.clear();
    for (int32_t i = static_cast<int32_t>(backtrack_tmp_.size()) - 1; i >= 0; --i) {
        const uint16_t* ptr = nullptr; int32_t len = 0;
        getTangoSpan(backtrack_tmp_[static_cast<size_t>(i)], ptr, len);
        out_utf16_tmp_.insert(out_utf16_tmp_.end(), ptr, ptr + len);
    }
    std::string tail_utf8 = utf16ToUtf8Local(out_utf16_tmp_.data(), out_utf16_tmp_.size());
    if (hit_frozen) {
        if (frozen_prefix_utf8_.empty() && !frozen_prefix_utf16_.empty()) {
            frozen_prefix_utf8_ = utf16ToUtf8Local(frozen_prefix_utf16_.data(), frozen_prefix_utf16_.size());
        }
        std::string full_utf8;
        full_utf8.reserve(frozen_prefix_utf8_.size() + tail_utf8.size());
        full_utf8 = frozen_prefix_utf8_;
        full_utf8 += tail_utf8;
        out.surfaces_utf8.push_back(std::move(full_utf8));
    } else {
        out.surfaces_utf8.push_back(std::move(tail_utf8));
    }
    out.costs.push_back(eos_cost);
    out.decoded_surfaces = last_decoded_count_;
    out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
}


void NativeConversionSession::solveKBest(int32_t n_best, int32_t confluence_window_chars, SessionSolveResult& out) {
    const auto t0 = Clock::now();
    out.surfaces_utf8.clear();
    out.costs.clear();

    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L <= 0 || n_best <= 0) {
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    // Determine virtual stop node (0 = BOS for exact full A*, or confluence node for O(1) windowed A*)
    int32_t stop_nid = 0;
    int32_t stop_end_pos = 0;
    if (confluence_window_chars > 0 && L > confluence_window_chars) {
        stop_nid = findConfluenceNode(L - confluence_window_chars);
        if (stop_nid > 0) {
            stop_end_pos = node_spos_[stop_nid] + node_len_[stop_nid];
            reconstructPrefixToNode(stop_nid, out_utf16_tmp_);
            frozen_prefix_utf16_.swap(out_utf16_tmp_);
            frozen_prefix_utf8_.clear();
            frozen_prefix_nid_ = stop_nid;
        }
    }
    out.confluence_pos = stop_end_pos;

    auto& sc = *astar_;
    struct SessionAStarShrinkGuard {
        NativeConversionSession* self;
        ~SessionAStarShrinkGuard() { self->shrinkAStarIfOversized(); }
    } shrink_guard{this};
    sc.char_arena.reset();
    sc.state_table.clear();
    sc.heap.clear();
    sc.pool.clear();
    sc.found_path_ids.clear();

    const bool use_lex = (lex_ != nullptr && lex_->isReady());
    uint64_t* ccache = local_conn_cache_.data();
    uint64_t* lcache = local_lex_cache_.data();

    // Virtual EOS node ID = -100
    constexpr int32_t kVirtualEosId = -100;
    uint32_t ins_seq = 0;
    sc.pool.push_back(AStarElem{kVirtualEosId, 0, 0, -1, 0, ins_seq++, L + 1, 0});
    sc.heap.push(0, sc.pool);

    while (!sc.heap.empty()) {
        const int32_t elem_idx = sc.heap.pop(sc.pool);
        const AStarElem elem = sc.pool[static_cast<size_t>(elem_idx)];
        const int32_t curr_id = elem.node_id;

        if (elem.next_elem_idx >= 0) {
            const AStarElem& n1 = sc.pool[static_cast<size_t>(elem.next_elem_idx)];
            const int32_t n2_id = (n1.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(n1.next_elem_idx)].node_id : -1;
            const int32_t n3_id = (n1.next_elem_idx >= 0 && sc.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx >= 0)
                ? sc.pool[static_cast<size_t>(sc.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx)].node_id
                : -1;
            if (!sc.state_table.containsExactCost(curr_id, n1.node_id, n2_id, n3_id, elem.output_path_id, elem.backward_cost)) {
                continue;
            }
        }

        // Reached virtual stop node (BOS or Confluence node!)
        if (curr_id == stop_nid) {
            if (sc.found_path_ids.insert(elem.output_path_id).second) {
                out_utf16_tmp_.clear();
                if (stop_nid > 0) {
                    out_utf16_tmp_ = frozen_prefix_utf16_;
                }
                int32_t walk = elem.next_elem_idx;
                while (walk >= 0) {
                    const int32_t nid = sc.pool[static_cast<size_t>(walk)].node_id;
                    if (nid == kVirtualEosId) break;
                    const uint16_t* ptr = nullptr;
                    int32_t len = 0;
                    getTangoSpan(nid, ptr, len);
                    out_utf16_tmp_.insert(out_utf16_tmp_.end(), ptr, ptr + len);
                    walk = sc.pool[static_cast<size_t>(walk)].next_elem_idx;
                }
                out.surfaces_utf8.push_back(utf16ToUtf8Local(out_utf16_tmp_.data(), out_utf16_tmp_.size()));
                out.costs.push_back(elem.priority_cost);
                if (static_cast<int32_t>(out.costs.size()) >= n_best) break;
            }
            continue;
        }

        const bool curr_is_eos = (curr_id == kVirtualEosId);
        const int32_t prev_pos = curr_is_eos ? L : node_spos_[curr_id];
        if (prev_pos < stop_end_pos || prev_pos > L) continue;

        const int32_t next1_id = (elem.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(elem.next_elem_idx)].node_id : -1;
        const int32_t next2_idx = (elem.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(elem.next_elem_idx)].next_elem_idx : -1;
        const int32_t next2_id = (next2_idx >= 0) ? sc.pool[static_cast<size_t>(next2_idx)].node_id : -1;
        const int32_t next3_idx = (next2_idx >= 0) ? sc.pool[static_cast<size_t>(next2_idx)].next_elem_idx : -1;
        const int32_t next3_id = (next3_idx >= 0) ? sc.pool[static_cast<size_t>(next3_idx)].node_id : -1;

        const int32_t curr_l = curr_is_eos ? 0 : static_cast<int32_t>(node_l_[curr_id]);
        const int32_t curr_cost = curr_is_eos ? 0 : node_cost_[curr_id];
        const int32_t curr_lex = (use_lex && !curr_is_eos) ? node_lex_id_[curr_id] : -1;

        // If prev_pos == stop_end_pos and stop_nid > 0, only transition into stop_nid!
        auto expandPrev = [&](int32_t prev_id) {
            if (node_f_[prev_id] == INT32_MAX) return;
            const int32_t edge_cost = conn_->costFast(static_cast<int32_t>(node_r_[prev_id]), curr_l, ccache, kConnCacheMask);
            const int32_t lex_cost = (curr_lex >= 0 && node_last_lex_[prev_id] >= 0)
                ? lex_->edgeCostFast(node_last_lex_[prev_id], curr_lex, lcache, kLexCacheMask)
                : 0;

            int32_t output_path_id = elem.output_path_id;
            if (prev_id != stop_nid) {
                const uint16_t* ptr = nullptr;
                int32_t len = 0;
                getTangoSpan(prev_id, ptr, len);
                output_path_id = sc.char_arena.prepend(ptr, len, elem.output_path_id);
            } else if (prev_id > 0 && ngram_rules_ && !ngram_rules_->empty() && node_tango_off_[prev_id] < 0) {
                ensureTangoDecoded(prev_id);
            }

            int32_t ngram_cost = 0;
            if (ngram_rules_ && !curr_is_eos && prev_id > 0) {
                const int32_t r_n1 = (next1_id == kVirtualEosId) ? -1 : next1_id;
                const int32_t r_n2 = (next2_id == kVirtualEosId) ? -1 : next2_id;
                const int32_t r_n3 = (next3_id == kVirtualEosId) ? -1 : next3_id;
                ngram_cost = ngram_rules_->score(
                    node_word_class_.data(), node_l_.data(), node_r_.data(), node_flags_.data(),
                    prev_id, curr_id, r_n1, r_n2, r_n3
                );
            }
            const int32_t backward_cost = elem.backward_cost + edge_cost + curr_cost + lex_cost + ngram_cost;
            if (!sc.state_table.putIfLower(prev_id, curr_id, next1_id, next2_id, output_path_id, backward_cost)) {
                return;
            }
            const int32_t digit_pen = sc.char_arena.containsDigit(output_path_id) ? 2000 : 0;
            const int32_t priority_cost = backward_cost + node_f_[prev_id] + digit_pen;
            const int32_t new_idx = static_cast<int32_t>(sc.pool.size());
            sc.pool.push_back(AStarElem{
                prev_id, priority_cost, backward_cost, elem_idx, output_path_id,
                ins_seq++, node_spos_[prev_id], node_len_[prev_id]
            });
            sc.heap.push(new_idx, sc.pool);
        };

        if (prev_pos == stop_end_pos && stop_nid > 0) {
            expandPrev(stop_nid);
        } else {
            const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(prev_pos)];
            const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(prev_pos + 1)];
            for (int32_t bi = pb0; bi < pb1; ++bi) {
                expandPrev(beam_nodes_[static_cast<size_t>(bi)]);
            }
        }
    }

    out.queue_elements = static_cast<int32_t>(sc.pool.size());
    out.decoded_surfaces = last_decoded_count_;
    out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
}


void NativeConversionSession::solveBest1Utf16(SessionSolveUtf16Result& out) {
    const auto t0 = Clock::now();
    out.utf16_buf.clear();
    out.offsets.clear();
    out.offsets.push_back(0);
    out.costs.clear();

    int32_t eos_cost = 0;
    const int32_t best_prev = findBestEosPrev(eos_cost);
    if (best_prev < 0) {
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    const int32_t L = static_cast<int32_t>(input_u16_.size());
    int32_t min_alive_spos = L;
    const int32_t ef0 = exact_frontier_offsets_[static_cast<size_t>(L)];
    const int32_t ef1 = exact_frontier_offsets_[static_cast<size_t>(L + 1)];
    for (int32_t fi = ef0; fi < ef1; ++fi) {
        if (exact_frontier_pool_[static_cast<size_t>(fi)].s_pos < min_alive_spos) {
            min_alive_spos = exact_frontier_pool_[static_cast<size_t>(fi)].s_pos;
        }
    }
    if (enable_omission_) {
        const int32_t of0 = om_frontier_offsets_[static_cast<size_t>(L)];
        const int32_t of1 = om_frontier_offsets_[static_cast<size_t>(L + 1)];
        for (int32_t fi = of0; fi < of1; ++fi) {
            if (om_frontier_pool_[static_cast<size_t>(fi)].s_pos < min_alive_spos) {
                min_alive_spos = om_frontier_pool_[static_cast<size_t>(fi)].s_pos;
            }
        }
    }
    const int32_t conf_nid = findConfluenceNode(min_alive_spos);
    if (conf_nid > 0 && conf_nid != frozen_prefix_nid_) {
        reconstructPrefixToNode(conf_nid, out_utf16_tmp_);
        frozen_prefix_utf16_.swap(out_utf16_tmp_);
        frozen_prefix_utf8_.clear();
        frozen_prefix_nid_ = conf_nid;
    }
    out.confluence_pos = (frozen_prefix_nid_ > 0) ? (node_spos_[frozen_prefix_nid_] + node_len_[frozen_prefix_nid_]) : 0;

    if (ngram_rules_ && !ngram_rules_->empty()) {
        solveKBestUtf16(1, 0, out);
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    backtrack_tmp_.clear();
    int32_t cur = best_prev;
    bool hit_frozen = false;
    bool has_digit = false;
    while (cur > 0) {
        if (cur == frozen_prefix_nid_) { hit_frozen = true; break; }
        const uint16_t* tptr = nullptr;
        int32_t tlen = 0;
        getTangoSpan(cur, tptr, tlen);
        for (int32_t ti = 0; ti < tlen; ++ti) {
            const uint16_t ch = tptr[ti];
            if ((ch >= 0x0030u && ch <= 0x0039u) || (ch >= 0xFF10u && ch <= 0xFF19u)) {
                has_digit = true;
                break;
            }
        }
        backtrack_tmp_.push_back(cur);
        cur = node_prev_[cur];
    }
    if (!has_digit && hit_frozen) {
        for (uint16_t ch : frozen_prefix_utf16_) {
            if ((ch >= 0x0030u && ch <= 0x0039u) || (ch >= 0xFF10u && ch <= 0xFF19u)) {
                has_digit = true;
                break;
            }
        }
    }
    if (has_digit) {
        solveKBestUtf16(1, 0, out);
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }
    if (hit_frozen) {
        out.utf16_buf.insert(out.utf16_buf.end(), frozen_prefix_utf16_.begin(), frozen_prefix_utf16_.end());
    }
    for (int32_t i = static_cast<int32_t>(backtrack_tmp_.size()) - 1; i >= 0; --i) {
        const uint16_t* ptr = nullptr; int32_t len = 0;
        getTangoSpan(backtrack_tmp_[static_cast<size_t>(i)], ptr, len);
        out.utf16_buf.insert(out.utf16_buf.end(), ptr, ptr + len);
    }
    out.offsets.push_back(static_cast<int32_t>(out.utf16_buf.size()));
    out.costs.push_back(eos_cost);
    out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
}


void NativeConversionSession::solveKBestUtf16(int32_t n_best, int32_t confluence_window_chars, SessionSolveUtf16Result& out) {
    const auto t0 = Clock::now();
    out.utf16_buf.clear();
    out.offsets.clear();
    out.offsets.push_back(0);
    out.costs.clear();

    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L <= 0 || n_best <= 0) {
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    int32_t stop_nid = 0;
    int32_t stop_end_pos = 0;
    if (confluence_window_chars > 0 && L > confluence_window_chars) {
        stop_nid = findConfluenceNode(L - confluence_window_chars);
        if (stop_nid > 0) {
            stop_end_pos = node_spos_[stop_nid] + node_len_[stop_nid];
            reconstructPrefixToNode(stop_nid, out_utf16_tmp_);
            frozen_prefix_utf16_.swap(out_utf16_tmp_);
            frozen_prefix_utf8_.clear();
            frozen_prefix_nid_ = stop_nid;
        }
    }
    out.confluence_pos = stop_end_pos;

    auto& sc = *astar_;
    struct SessionAStarShrinkGuard {
        NativeConversionSession* self;
        ~SessionAStarShrinkGuard() { self->shrinkAStarIfOversized(); }
    } shrink_guard{this};
    sc.char_arena.reset();
    sc.state_table.clear();
    sc.heap.clear();
    sc.pool.clear();
    sc.found_path_ids.clear();

    const bool use_lex = (lex_ != nullptr && lex_->isReady());
    uint64_t* ccache = local_conn_cache_.data();
    uint64_t* lcache = local_lex_cache_.data();

    constexpr int32_t kVirtualEosId = -100;
    uint32_t ins_seq = 0;
    sc.pool.push_back(AStarElem{kVirtualEosId, 0, 0, -1, 0, ins_seq++, L + 1, 0});
    sc.heap.push(0, sc.pool);

    while (!sc.heap.empty()) {
        const int32_t elem_idx = sc.heap.pop(sc.pool);
        const AStarElem elem = sc.pool[static_cast<size_t>(elem_idx)];
        const int32_t curr_id = elem.node_id;

        if (elem.next_elem_idx >= 0) {
            const AStarElem& n1 = sc.pool[static_cast<size_t>(elem.next_elem_idx)];
            const int32_t n2_id = (n1.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(n1.next_elem_idx)].node_id : -1;
            const int32_t n3_id = (n1.next_elem_idx >= 0 && sc.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx >= 0)
                ? sc.pool[static_cast<size_t>(sc.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx)].node_id
                : -1;
            if (!sc.state_table.containsExactCost(curr_id, n1.node_id, n2_id, n3_id, elem.output_path_id, elem.backward_cost)) {
                continue;
            }
        }

        if (curr_id == stop_nid) {
            if (sc.found_path_ids.insert(elem.output_path_id).second) {
                if (stop_nid > 0) {
                    out.utf16_buf.insert(out.utf16_buf.end(), frozen_prefix_utf16_.begin(), frozen_prefix_utf16_.end());
                }
                int32_t walk = elem.next_elem_idx;
                while (walk >= 0) {
                    const int32_t nid = sc.pool[static_cast<size_t>(walk)].node_id;
                    if (nid == kVirtualEosId) break;
                    const uint16_t* ptr = nullptr;
                    int32_t len = 0;
                    getTangoSpan(nid, ptr, len);
                    out.utf16_buf.insert(out.utf16_buf.end(), ptr, ptr + len);
                    walk = sc.pool[static_cast<size_t>(walk)].next_elem_idx;
                }
                out.offsets.push_back(static_cast<int32_t>(out.utf16_buf.size()));
                out.costs.push_back(elem.priority_cost);
                if (static_cast<int32_t>(out.costs.size()) >= n_best) break;
            }
            continue;
        }

        const bool curr_is_eos = (curr_id == kVirtualEosId);
        const int32_t prev_pos = curr_is_eos ? L : node_spos_[curr_id];
        if (prev_pos < stop_end_pos || prev_pos > L) continue;

        const int32_t next1_id = (elem.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(elem.next_elem_idx)].node_id : -1;
        const int32_t next2_idx = (elem.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(elem.next_elem_idx)].next_elem_idx : -1;
        const int32_t next2_id = (next2_idx >= 0) ? sc.pool[static_cast<size_t>(next2_idx)].node_id : -1;
        const int32_t next3_idx = (next2_idx >= 0) ? sc.pool[static_cast<size_t>(next2_idx)].next_elem_idx : -1;
        const int32_t next3_id = (next3_idx >= 0) ? sc.pool[static_cast<size_t>(next3_idx)].node_id : -1;

        const int32_t curr_l = curr_is_eos ? 0 : static_cast<int32_t>(node_l_[curr_id]);
        const int32_t curr_cost = curr_is_eos ? 0 : node_cost_[curr_id];
        const int32_t curr_lex = (use_lex && !curr_is_eos) ? node_lex_id_[curr_id] : -1;

        auto expandPrev = [&](int32_t prev_id) {
            if (node_f_[prev_id] == INT32_MAX) return;
            const int32_t edge_cost = conn_->costFast(static_cast<int32_t>(node_r_[prev_id]), curr_l, ccache, kConnCacheMask);
            const int32_t lex_cost = (curr_lex >= 0 && node_last_lex_[prev_id] >= 0)
                ? lex_->edgeCostFast(node_last_lex_[prev_id], curr_lex, lcache, kLexCacheMask)
                : 0;

            int32_t output_path_id = elem.output_path_id;
            if (prev_id != stop_nid) {
                const uint16_t* ptr = nullptr;
                int32_t len = 0;
                getTangoSpan(prev_id, ptr, len);
                output_path_id = sc.char_arena.prepend(ptr, len, elem.output_path_id);
            } else if (prev_id > 0 && ngram_rules_ && !ngram_rules_->empty() && node_tango_off_[prev_id] < 0) {
                ensureTangoDecoded(prev_id);
            }

            int32_t ngram_cost = 0;
            if (ngram_rules_ && !curr_is_eos && prev_id > 0) {
                const int32_t r_n1 = (next1_id == kVirtualEosId) ? -1 : next1_id;
                const int32_t r_n2 = (next2_id == kVirtualEosId) ? -1 : next2_id;
                const int32_t r_n3 = (next3_id == kVirtualEosId) ? -1 : next3_id;
                ngram_cost = ngram_rules_->score(
                    node_word_class_.data(), node_l_.data(), node_r_.data(), node_flags_.data(),
                    prev_id, curr_id, r_n1, r_n2, r_n3
                );
            }
            const int32_t backward_cost = elem.backward_cost + edge_cost + curr_cost + lex_cost + ngram_cost;
            if (!sc.state_table.putIfLower(prev_id, curr_id, next1_id, next2_id, output_path_id, backward_cost)) {
                return;
            }
            const int32_t digit_pen = sc.char_arena.containsDigit(output_path_id) ? 2000 : 0;
            const int32_t priority_cost = backward_cost + node_f_[prev_id] + digit_pen;
            const int32_t new_idx = static_cast<int32_t>(sc.pool.size());
            sc.pool.push_back(AStarElem{
                prev_id, priority_cost, backward_cost, elem_idx, output_path_id,
                ins_seq++, node_spos_[prev_id], node_len_[prev_id]
            });
            sc.heap.push(new_idx, sc.pool);
        };

        if (prev_pos == stop_end_pos && stop_nid > 0) {
            expandPrev(stop_nid);
        } else {
            const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(prev_pos)];
            const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(prev_pos + 1)];
            for (int32_t bi = pb0; bi < pb1; ++bi) {
                expandPrev(beam_nodes_[static_cast<size_t>(bi)]);
            }
        }
    }

    out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
}

namespace {

inline bool isIndependentWordNative(int16_t id) {
    const int32_t id_int = static_cast<int32_t>(id);
    if ((id_int >= 12 && id_int <= 28) || (id_int >= 2590 && id_int <= 2670)) return true;
    if (id_int >= 577 && id_int <= 856) return true;
    if (id_int >= 2390 && id_int <= 2471) return true;
    if (id_int >= 1842 && id_int <= 2195) return !(id_int >= 1937 && id_int <= 2040);
    return false;
}

inline bool isZeroPrefixPolicyWord(const uint16_t* s, int32_t len) {
    // Exact match of ExactInputPenaltyPolicy: "にて" (0x306B, 0x3066) or "しか" (0x3057, 0x304B)
    if (len != 2) return false;
    return (s[0] == 0x306Bu && s[1] == 0x3066u) || (s[0] == 0x3057u && s[1] == 0x304Bu);
}

} // namespace

void NativeConversionSession::recomputeForwardDpAtTail(int32_t pos) {
    if (pos <= 0 || pos != static_cast<int32_t>(input_u16_.size())) return;
    // Remove previous beam entries for `pos` and recompute in-place
    const int32_t prev_beam_end = beam_pos_offsets_[static_cast<size_t>(pos)];
    beam_nodes_.resize(static_cast<size_t>(prev_beam_end));
    beam_pos_offsets_.resize(static_cast<size_t>(pos + 1));
    runForwardDpAtPosition(pos);
}

void NativeConversionSession::clearEphemeralTailIfPresent() {
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (ephemeral_tail_len_ <= 0) return;
    if (ephemeral_tail_len_ != L) {
        ephemeral_tail_len_ = -1;
        return;
    }
    const int32_t keep_nodes = ephemeral_tail_node_start_;
    node_l_.resize(static_cast<size_t>(keep_nodes));
    node_r_.resize(static_cast<size_t>(keep_nodes));
    node_len_.resize(static_cast<size_t>(keep_nodes));
    node_base_cost_.resize(static_cast<size_t>(keep_nodes));
    node_cost_.resize(static_cast<size_t>(keep_nodes));
    node_corr_mask_.resize(static_cast<size_t>(keep_nodes));
    node_f_.resize(static_cast<size_t>(keep_nodes));
    node_prev_.resize(static_cast<size_t>(keep_nodes));
    node_spos_.resize(static_cast<size_t>(keep_nodes));
    node_flags_.resize(static_cast<size_t>(keep_nodes));
    node_lex_id_.resize(static_cast<size_t>(keep_nodes));
    node_last_lex_.resize(static_cast<size_t>(keep_nodes));
    node_word_class_.resize(static_cast<size_t>(keep_nodes));
    node_token_nid_.resize(static_cast<size_t>(keep_nodes));
    node_tango_off_.resize(static_cast<size_t>(keep_nodes));
    node_tango_len_.resize(static_cast<size_t>(keep_nodes));
    node_yomi_off_.resize(static_cast<size_t>(keep_nodes));
    node_yomi_len_.resize(static_cast<size_t>(keep_nodes));
    node_yomi_in_input_.resize(static_cast<size_t>(keep_nodes));
    node_sysngram_single_.resize(static_cast<size_t>(keep_nodes));
    if (!node_cat_head_.empty() && node_cat_head_.size() > static_cast<size_t>(keep_nodes)) {
        node_cat_head_.resize(static_cast<size_t>(keep_nodes));
    }

    tango_arena_.resize(static_cast<size_t>(ephemeral_tail_tango_start_));
    om_yomi_arena_.resize(static_cast<size_t>(ephemeral_tail_yomi_start_));
    for (int32_t i = 1; i < keep_nodes; ++i) {
        if (node_token_nid_[static_cast<size_t>(i)] >= -3 &&
            node_tango_off_[static_cast<size_t>(i)] >= ephemeral_tail_tango_start_) {
            node_tango_off_[static_cast<size_t>(i)] = -1;
            node_tango_len_[static_cast<size_t>(i)] = 0;
        }
    }
    pos_node_offsets_[static_cast<size_t>(L + 1)] = keep_nodes;
    tango_arena_checkpoints_[static_cast<size_t>(L)] = ephemeral_tail_tango_start_;
    om_yomi_checkpoints_[static_cast<size_t>(L)] = ephemeral_tail_yomi_start_;
    ephemeral_tail_len_ = -1;
    ephemeral_tail_node_start_ = 0;
    ephemeral_tail_tango_start_ = 0;
    ephemeral_tail_yomi_start_ = 0;
    // Clear suffix penalty on remaining base nodes if previously applied at L
    clearSuffixPenaltyIfApplied();
    recomputeForwardDpAtTail(L);
}

int32_t NativeConversionSession::nonUnknownTailMask(int32_t max_tail_len) const {
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    int32_t mask = 0;
    const int32_t limit = std::min(max_tail_len, 16);
    for (int32_t k = 0; k < limit; ++k) {
        const int32_t pos = L - (k + 1);
        if (pos < 0) break;
        if (pos == 0) {
            mask |= (1 << k);
            continue;
        }
        const int32_t n0 = pos_node_offsets_[static_cast<size_t>(pos)];
        const int32_t n1 = pos_node_offsets_[static_cast<size_t>(pos + 1)];
        for (int32_t nid = n0; nid < n1; ++nid) {
            if ((node_flags_[static_cast<size_t>(nid)] & kFlagRemoved) != 0) continue;
            if (((node_flags_[static_cast<size_t>(nid)] >> 8) & 2) == 0) {
                mask |= (1 << k);
                break;
            }
        }
    }
    return mask;
}

void NativeConversionSession::clearSuffixPenaltyIfApplied() {
    if (!mozc_seg_ || !mozc_seg_->isReady()) return;
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (suffix_applied_len_ <= 0 || suffix_applied_len_ != L) return;

    const int32_t n0 = pos_node_offsets_[static_cast<size_t>(L)];
    const int32_t n1 = pos_node_offsets_[static_cast<size_t>(L + 1)];
    for (int32_t nid = n0; nid < n1; ++nid) {
        const int32_t nt = (node_flags_[nid] >> 16) & 7;
        if (nt != NativeMozcSegmenter::kNodeTypeNor) continue;
        const int32_t pref = (node_spos_[nid] == 0) ? mozc_seg_->prefixPenalty(static_cast<int32_t>(node_l_[nid])) : 0;
        node_cost_[nid] = node_base_cost_[nid] + pref;
    }
    suffix_applied_len_ = -1;
    recomputeForwardDpAtTail(L);
}

void NativeConversionSession::ensureSuffixPenaltyApplied() {
    if (!mozc_seg_ || !mozc_seg_->isReady()) return;
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L <= 0 || suffix_applied_len_ == L) return;

    const int32_t n0 = pos_node_offsets_[static_cast<size_t>(L)];
    const int32_t n1 = pos_node_offsets_[static_cast<size_t>(L + 1)];
    for (int32_t nid = n0; nid < n1; ++nid) {
        const int32_t nt = (node_flags_[nid] >> 16) & 7;
        if (nt != NativeMozcSegmenter::kNodeTypeNor) continue;
        int32_t pref = 0;
        if (node_spos_[nid] == 0) {
            bool zero_pref = false;
            if (node_len_[nid] == 2 && L == 2) {
                const uint16_t* tptr = nullptr;
                int32_t tlen = 0;
                getTangoSpan(nid, tptr, tlen);
                const uint16_t* yptr = node_yomi_in_input_[nid]
                    ? (input_u16_.data() + node_yomi_off_[nid])
                    : (om_yomi_arena_.data() + node_yomi_off_[nid]);
                if (tlen == 2 && node_yomi_len_[nid] == 2 &&
                    tptr[0] == yptr[0] && tptr[1] == yptr[1] &&
                    isZeroPrefixPolicyWord(yptr, 2)) {
                    zero_pref = true;
                }
            }
            if (!zero_pref) {
                pref = mozc_seg_->prefixPenalty(static_cast<int32_t>(node_l_[nid]));
            }
        }
        const int32_t suff = mozc_seg_->suffixPenalty(static_cast<int32_t>(node_r_[nid]));
        node_cost_[nid] = node_base_cost_[nid] + pref + suff;
    }
    suffix_applied_len_ = L;
    recomputeForwardDpAtTail(L);
}

void NativeConversionSession::shrinkAStarIfOversized() {
    if (!astar_) return;
    astar_->char_arena.shrinkIfOversized();
    astar_->state_table.shrinkIfOversized();
    astar_->heap.shrinkIfOversized();
    if (astar_->pool.capacity() > 8192u) {
        astar_->pool.clear();
        astar_->pool.shrink_to_fit();
        astar_->pool.reserve(2048u);
    }
    if (astar_->found_path_ids.bucket_count() > 1024u) {
        std::unordered_set<int32_t>().swap(astar_->found_path_ids);
    } else {
        astar_->found_path_ids.clear();
    }
    if (astar_->path_tmp.capacity() > 1024u) {
        astar_->path_tmp.clear();
        astar_->path_tmp.shrink_to_fit();
        astar_->path_tmp.reserve(160u);
    }
    if (astar_->pending_paths.capacity() > 128u) {
        std::vector<AStarScratch::PendingPath>().swap(astar_->pending_paths);
    } else {
        for (auto& pp : astar_->pending_paths) {
            if (pp.nodes.capacity() > 64u) {
                std::vector<int32_t>().swap(pp.nodes);
            }
        }
    }
    if (astar_->pending_order.capacity() > 256u) {
        astar_->pending_order.clear();
        astar_->pending_order.shrink_to_fit();
    }
    if (astar_->sys_ngram_views.capacity() > 256u) {
        astar_->sys_ngram_views.clear();
        astar_->sys_ngram_views.shrink_to_fit();
    }
    if (astar_->sys_query_buf.capacity() > 4096u) {
        astar_->sys_query_buf.clear();
        astar_->sys_query_buf.shrink_to_fit();
    }
    if (astar_->sys_record_buf.capacity() > 4096u) {
        astar_->sys_record_buf.clear();
        astar_->sys_record_buf.shrink_to_fit();
    }
    if (astar_->sys_pair_cache.bucket_count() > 1024u) {
        std::unordered_map<uint64_t, uint8_t>().swap(astar_->sys_pair_cache);
    } else {
        astar_->sys_pair_cache.clear();
    }
    if (typo_bucket_indices_.capacity() > 4096u) {
        std::vector<int32_t>().swap(typo_bucket_indices_);
    }
    if (ext_bucket_indices_.capacity() > 2048u) {
        std::vector<int32_t>().swap(ext_bucket_indices_);
    }
}

void NativeConversionSession::injectExternalNodes(
    int32_t end_pos,
    int32_t count,
    const int32_t* s_pos,
    const int16_t* len,
    const int16_t* l,
    const int16_t* r,
    const int32_t* base_cost,
    const int32_t* flags,
    const int32_t* correction_mask,
    const uint16_t* tango_u16,
    const int32_t* tango_offsets,
    const int32_t* tango_lens,
    const uint16_t* yomi_u16,
    const int32_t* yomi_offsets,
    const int32_t* yomi_lens,
    bool ephemeral
) {
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    clearEphemeralTailIfPresent();
    if (count <= 0 || end_pos != L || L <= 0) return;
    clearSuffixPenaltyIfApplied();

    if (ephemeral) {
        ephemeral_tail_len_ = L;
        ephemeral_tail_node_start_ = static_cast<int32_t>(node_l_.size());
        ephemeral_tail_tango_start_ = static_cast<int32_t>(tango_arena_.size());
        ephemeral_tail_yomi_start_ = static_cast<int32_t>(om_yomi_arena_.size());
    }

    const bool keep_all = ephemeral || keep_all_nodes_ || (mozc_seg_ != nullptr && mozc_seg_->isReady());
    const int32_t pos_node_start = pos_node_offsets_[static_cast<size_t>(L)];
    bool added_any = false;
    for (int32_t i = 0; i < count; ++i) {
        if (addExternalNodeAtPos(
            pos_node_start,
            s_pos[i],
            len[i],
            l[i],
            r[i],
            base_cost[i],
            flags[i],
            correction_mask[i],
            tango_u16 + tango_offsets[i],
            tango_lens[i],
            yomi_u16 + yomi_offsets[i],
            yomi_lens[i],
            keep_all
        )) {
            added_any = true;
        }
    }

    if (added_any) {
        pos_node_offsets_[static_cast<size_t>(L + 1)] = static_cast<int32_t>(node_l_.size());
        tango_arena_checkpoints_[static_cast<size_t>(L)] = static_cast<int32_t>(tango_arena_.size());
        om_yomi_checkpoints_[static_cast<size_t>(L)] = static_cast<int32_t>(om_yomi_arena_.size());
        cat_links_checkpoints_[static_cast<size_t>(L)] = static_cast<int32_t>(cat_links_.size());
        recomputeForwardDpAtTail(L);
    } else if (ephemeral) {
        ephemeral_tail_len_ = -1;
    }
}

void NativeConversionSession::solveRich(
    uint64_t expected_rev,
    int32_t mode,
    int32_t n_best,
    int32_t confluence_window_chars,
    bool collect_splits,
    bool collect_segments,
    SessionSolveRichResult& out,
    int32_t tail_pred_requested_n,
    int32_t sys_ngram_return_limit,
    int32_t homophone_requested_n,
    bool collect_chunk_lattice
) {
    const auto t0 = Clock::now();
    out.cancelled = false;
    out.surface_u16.clear();
    out.surface_offsets.clear();
    out.surface_offsets.push_back(0);
    out.yomi_u16.clear();
    out.yomi_offsets.clear();
    out.yomi_offsets.push_back(0);
    out.costs.clear();
    out.left_ids.clear();
    out.right_ids.clear();
    out.source_masks.clear();
    out.correction_masks.clear();
    out.tail_incomplete.clear();
    out.sys_ngram_matched.clear();
    out.cand_cat_offsets.clear();
    out.cand_cat_ids.clear();
    const bool track_cats = !cat_links_.empty();
    if (track_cats) {
        out.cand_cat_offsets.push_back(0);
    }
    out.split_positions.clear();
    out.split_offsets.clear();
    out.split_offsets.push_back(0);
    out.unique_split_positions.clear();
    out.unique_split_offsets.clear();
    out.unique_split_offsets.push_back(0);
    out.seg_spos.clear();
    out.seg_epos.clear();
    out.seg_lr.clear();
    out.seg_tango_u16.clear();
    out.seg_tango_offsets.clear();
    out.seg_tango_offsets.push_back(0);
    out.cand_seg_offsets.clear();
    out.cand_seg_offsets.push_back(0);
    out.chunk_lattice.valid = false;
    out.chunk_lattice.tail_pred_active = false;
    out.chunk_lattice.chunk_cand_offsets.clear();
    out.chunk_lattice.surface_u16.clear();
    out.chunk_lattice.surface_offsets.clear();
    out.chunk_lattice.yomi_u16.clear();
    out.chunk_lattice.yomi_offsets.clear();
    out.chunk_lattice.cand_meta.clear();
    out.chunk_lattice.cand_cat_offsets.clear();
    out.chunk_lattice.cand_cat_ids.clear();
    out.confluence_pos = 0;

    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L <= 0 || n_best <= 0) {
        out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
        return;
    }

    ensureSuffixPenaltyApplied();

    auto emitPathNodes = [&](const std::vector<int32_t>& path_nodes, int32_t total_cost, uint8_t sys_hit) {
        int32_t src_mask = 0;
        int32_t corr_mask = 0;
        int32_t cur_pos = 0;
        for (size_t idx = 0; idx < path_nodes.size(); ++idx) {
            const int32_t nid = path_nodes[idx];
            const uint16_t* tptr = nullptr;
            int32_t tlen = 0;
            getTangoSpan(nid, tptr, tlen);
            out.surface_u16.insert(out.surface_u16.end(), tptr, tptr + tlen);

            const uint16_t* yptr = node_yomi_in_input_[nid]
                ? (input_u16_.data() + node_yomi_off_[nid])
                : (om_yomi_arena_.data() + node_yomi_off_[nid]);
            const int32_t ylen = node_yomi_len_[nid];
            out.yomi_u16.insert(out.yomi_u16.end(), yptr, yptr + ylen);

            src_mask |= ((node_flags_[nid] >> 8) & 0xFF);
            corr_mask |= node_corr_mask_[nid];

            if (collect_splits && cur_pos > 0 && isIndependentWordNative(node_l_[nid])) {
                out.split_positions.push_back(cur_pos);
            }
            const int32_t next_pos = cur_pos + static_cast<int32_t>(node_len_[nid]);
            if (collect_segments) {
                out.seg_spos.push_back(cur_pos);
                out.seg_epos.push_back(next_pos);
                out.seg_lr.push_back((static_cast<int32_t>(node_l_[nid]) << 16) | (static_cast<int32_t>(node_r_[nid]) & 0xFFFF));
                out.seg_tango_u16.insert(out.seg_tango_u16.end(), tptr, tptr + tlen);
                out.seg_tango_offsets.push_back(static_cast<int32_t>(out.seg_tango_u16.size()));
            }
            cur_pos = next_pos;
        }
        out.surface_offsets.push_back(static_cast<int32_t>(out.surface_u16.size()));
        out.yomi_offsets.push_back(static_cast<int32_t>(out.yomi_u16.size()));
        out.costs.push_back(total_cost);
        out.left_ids.push_back(path_nodes.empty() ? 0 : node_l_[path_nodes.front()]);
        out.right_ids.push_back(path_nodes.empty() ? 0 : node_r_[path_nodes.back()]);
        out.source_masks.push_back(src_mask);
        out.correction_masks.push_back(corr_mask);
        out.split_offsets.push_back(static_cast<int32_t>(out.split_positions.size()));
        out.cand_seg_offsets.push_back(static_cast<int32_t>(out.seg_spos.size()));

        uint8_t tail_inc = 0;
        if (!path_nodes.empty()) {
            const int32_t tn = path_nodes.back();
            const int32_t tn_corr = node_corr_mask_[tn];
            const int32_t tn_src = (node_flags_[tn] >> 8) & 0xFF;
            if ((tn_corr & 4) != 0) { // TAIL_PREDICTION
                tail_inc = 0;
            } else if ((tn_src & 2) != 0 || (tn_corr & (1 | 2)) != 0) { // UNKNOWN or OMISSION/FLICK
                tail_inc = 1;
            } else {
                const int32_t eos_c = conn_->costFast(static_cast<int32_t>(node_r_[tn]), 0, local_conn_cache_.data(), kConnCacheMask);
                if (eos_c >= 1200 ||
                    (node_len_[tn] == 1 && eos_c >= 350) ||
                    (node_len_[tn] <= 2 && node_base_cost_[tn] >= 6500)) {
                    tail_inc = 1;
                }
            }
        }
        out.tail_incomplete.push_back(tail_inc);
        out.sys_ngram_matched.push_back(sys_hit);
        if (track_cats) {
            const size_t cat_start = out.cand_cat_ids.size();
            for (int32_t nid : path_nodes) {
                if (nid < 0 || static_cast<size_t>(nid) >= node_cat_head_.size()) continue;
                for (int32_t cur = node_cat_head_[static_cast<size_t>(nid)]; cur >= 0; cur = cat_links_[static_cast<size_t>(cur)].next) {
                    const int32_t cid = static_cast<int32_t>(cat_links_[static_cast<size_t>(cur)].cat_id);
                    bool dup = false;
                    for (size_t k = cat_start; k < out.cand_cat_ids.size(); ++k) {
                        if (out.cand_cat_ids[k] == cid) { dup = true; break; }
                    }
                    if (!dup) out.cand_cat_ids.push_back(cid);
                }
            }
            out.cand_cat_offsets.push_back(static_cast<int32_t>(out.cand_cat_ids.size()));
        }
    };

    constexpr int32_t kVirtualEosId = -100;
    constexpr int32_t kVirtualEosFlags = (1 << 1) | (NativeMozcSegmenter::kNodeTypeEos << 16);

    // Mode 0: Ultra-fast Best-1 (A* bypass, ~1-2 us, 100% Top-1 exact!)
    if (mode == 0) {
        int32_t eos_cost = 0;
        const int32_t best_prev = findBestEosPrev(eos_cost);
        if (best_prev < 0) {
            out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
            return;
        }
        backtrack_tmp_.clear();
        int32_t cur = best_prev;
        bool need_exact_astar = (ngram_rules_ && !ngram_rules_->empty());
        int32_t next_id_for_mozc = kVirtualEosId;
        while (cur > 0 && !need_exact_astar) {
            if (mozc_seg_ != nullptr && mozc_boundary_mode_ != 0) {
                const int32_t rf = (next_id_for_mozc == kVirtualEosId) ? kVirtualEosFlags : node_flags_[next_id_for_mozc];
                const int32_t rl = (next_id_for_mozc == kVirtualEosId) ? 0 : static_cast<int32_t>(node_l_[next_id_for_mozc]);
                if (!mozc_seg_->isEdgeAllowed(node_flags_[cur], static_cast<int32_t>(node_r_[cur]), rf, rl, mozc_boundary_mode_)) {
                    need_exact_astar = true;
                    break;
                }
            }
            if (node_tango_off_[cur] < 0) ensureTangoDecoded(cur);
            const uint16_t* tptr = nullptr;
            int32_t tlen = 0;
            getTangoSpan(cur, tptr, tlen);
            for (int32_t ti = 0; ti < tlen; ++ti) {
                const uint16_t ch = tptr[ti];
                if ((ch >= 0x0030u && ch <= 0x0039u) || (ch >= 0xFF10u && ch <= 0xFF19u)) {
                    need_exact_astar = true;
                    break;
                }
            }
            backtrack_tmp_.push_back(cur);
            next_id_for_mozc = cur;
            cur = node_prev_[cur];
        }
        if (!need_exact_astar && !backtrack_tmp_.empty() && mozc_seg_ != nullptr && mozc_boundary_mode_ != 0) {
            const int32_t first_nid = backtrack_tmp_.back();
            if (!mozc_seg_->isEdgeAllowed(
                    node_flags_[0], static_cast<int32_t>(node_r_[0]),
                    node_flags_[first_nid], static_cast<int32_t>(node_l_[first_nid]),
                    mozc_boundary_mode_)) {
                need_exact_astar = true;
            }
        }
        if (!need_exact_astar) {
            std::reverse(backtrack_tmp_.begin(), backtrack_tmp_.end());
            emitPathNodes(backtrack_tmp_, eos_cost, 0);
            out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
            return;
        }
        // Exact K=1 A* with window=0 (never freezes early-sentence rules, applies +2000 digit
        // penalty and Mozc boundary rules identically to Mode 1!).
        n_best = 1;
        confluence_window_chars = 0;
    }

    // Mode 1 (Exact K-Best: window=0) or Mode 2 (Windowed K-Best: window>0)
    int32_t stop_nid = 0;
    int32_t stop_end_pos = 0;
    std::vector<int32_t> frozen_prefix_nodes;
    if (confluence_window_chars > 0 && L > confluence_window_chars) {
        stop_nid = findConfluenceNode(L - confluence_window_chars);
        if (stop_nid > 0) {
            stop_end_pos = node_spos_[stop_nid] + node_len_[stop_nid];
            int32_t cur = stop_nid;
            while (cur > 0) {
                frozen_prefix_nodes.push_back(cur);
                cur = node_prev_[cur];
            }
            std::reverse(frozen_prefix_nodes.begin(), frozen_prefix_nodes.end());
        }
    }
    out.confluence_pos = stop_end_pos;

    auto& sc = *astar_;
    struct SessionAStarShrinkGuard {
        NativeConversionSession* self;
        ~SessionAStarShrinkGuard() { self->shrinkAStarIfOversized(); }
    } shrink_guard{this};
    sc.char_arena.reset();
    sc.state_table.clear();
    sc.heap.clear();
    sc.pool.clear();
    sc.found_path_ids.clear();

    const bool use_lex = (lex_ != nullptr && lex_->isReady());
    uint64_t* ccache = local_conn_cache_.data();
    uint64_t* lcache = local_lex_cache_.data();

    uint32_t ins_seq = 0;
    sc.pool.push_back(AStarElem{kVirtualEosId, 0, 0, -1, 0, ins_seq++, L + 1, 0});
    sc.heap.push(0, sc.pool);

    const bool tail_pred_active = (ephemeral_tail_len_ == L && tail_pred_requested_n > 0);
    const bool sys_ngram_had_rules = (sys_ngram_ != nullptr && !sys_ngram_->empty() && sys_ngram_return_limit > 0);
    bool sys_ngram_active = sys_ngram_had_rules;
    bool sys_ngram_standalone_only = false;
    bool standalone_may_match = false;
    if (sys_ngram_active) {
        const size_t need_buf = static_cast<size_t>(sys_ngram_->maxKeyBytes());
        if (sc.sys_query_buf.size() < need_buf) sc.sys_query_buf.resize(need_buf);
        if (sc.sys_record_buf.size() < need_buf) sc.sys_record_buf.resize(need_buf);
        sc.sys_pair_cache.clear();
        bool sys_ngram_may_affect = false;
        // 1. Check standalone 1-node matches at pos == L (both bunsetsu=false and bunsetsu=true).
        {
            const int32_t b0 = beam_pos_offsets_[static_cast<size_t>(L)];
            const int32_t b1 = beam_pos_offsets_[static_cast<size_t>(L + 1)];
            for (int32_t bi = b0; bi < b1; ++bi) {
                const int32_t nid = beam_nodes_[static_cast<size_t>(bi)];
                if (nid <= 0 || node_spos_[nid] != 0 || static_cast<int32_t>(node_len_[nid]) != L) continue;
                ensureTangoDecoded(nid);
                const uint16_t* tptr = nullptr;
                int32_t tlen = 0;
                getTangoSpan(nid, tptr, tlen);
                SysNgramNodeView v{0, L, node_l_[nid], tptr, tlen};
                if (sys_ngram_->matchesStandaloneNode(v, input_u16_.data(), L, sc.sys_query_buf.data(), sc.sys_record_buf.data())) {
                    standalone_may_match = true;
                    sys_ngram_may_affect = true;
                    break;
                }
            }
        }
        if (!collect_splits) {
            // Exact match of FindPath.kt:1306-1314 (backwardAStar without bunsetsu only checks standalone 1-node rules).
            sys_ngram_standalone_only = true;
        } else if (!sys_ngram_may_affect) {
            // Exact match of FindPath.kt:3911-3933 (latticeMayContainSystemNgram).
            for (int32_t left_end = 1; left_end < L && !sys_ngram_may_affect; ++left_end) {
                const int32_t lb0 = beam_pos_offsets_[static_cast<size_t>(left_end)];
                const int32_t lb1 = beam_pos_offsets_[static_cast<size_t>(left_end + 1)];
                for (int32_t lbi = lb0; lbi < lb1 && !sys_ngram_may_affect; ++lbi) {
                    const int32_t lnid = beam_nodes_[static_cast<size_t>(lbi)];
                    if (lnid <= 0 || node_spos_[lnid] + static_cast<int32_t>(node_len_[lnid]) != left_end) continue;
                    ensureTangoDecoded(lnid);
                    const uint16_t* ltptr = nullptr;
                    int32_t ltlen = 0;
                    getTangoSpan(lnid, ltptr, ltlen);
                    SysNgramNodeView lv{node_spos_[lnid], static_cast<int32_t>(node_len_[lnid]), node_l_[lnid], ltptr, ltlen};
                    if (sys_ngram_->mayMatchFirstNode(lv)) {
                        sys_ngram_may_affect = true;
                        break;
                    }
                    for (int32_t right_end = left_end + 1; right_end <= L && !sys_ngram_may_affect; ++right_end) {
                        const int32_t rb0 = beam_pos_offsets_[static_cast<size_t>(right_end)];
                        const int32_t rb1 = beam_pos_offsets_[static_cast<size_t>(right_end + 1)];
                        for (int32_t rbi = rb0; rbi < rb1; ++rbi) {
                            const int32_t rnid = beam_nodes_[static_cast<size_t>(rbi)];
                            if (rnid <= 0 || node_spos_[rnid] != left_end) continue;
                            ensureTangoDecoded(rnid);
                            // Re-fetch ltptr in case ensureTangoDecoded(rnid) reallocated tango_arena_.
                            getTangoSpan(lnid, ltptr, ltlen);
                            const SysNgramNodeView lv_fresh{node_spos_[lnid], static_cast<int32_t>(node_len_[lnid]), node_l_[lnid], ltptr, ltlen};
                            const uint16_t* rtptr = nullptr;
                            int32_t rtlen = 0;
                            getTangoSpan(rnid, rtptr, rtlen);
                            const SysNgramNodeView rv{left_end, static_cast<int32_t>(node_len_[rnid]), node_l_[rnid], rtptr, rtlen};
                            if (sys_ngram_->mayMatchFirstPair(lv_fresh, rv)) {
                                sys_ngram_may_affect = true;
                                break;
                            }
                        }
                    }
                }
            }
        }
        if (!sys_ngram_may_affect) {
            sys_ngram_active = false;
            n_best = std::min(n_best, sys_ngram_return_limit);
        }
    }
    const bool homophone_active = (mode == 1 && homophone_requested_n >= 8 && L >= 4);
    const bool buffer_paths = sys_ngram_active || homophone_active;
    int32_t pending_count = 0;
    int32_t sys_hit_count = 0;
    bool standalone_matched = false;
    if (buffer_paths && static_cast<int32_t>(sc.pending_paths.size()) < n_best) {
        sc.pending_paths.resize(static_cast<size_t>(n_best));
    }

    auto matchPathSystemNgram = [&](const std::vector<int32_t>& path_nodes, bool* out_standalone = nullptr) -> bool {
        if (out_standalone) *out_standalone = false;
        const size_t sz = path_nodes.size();
        if (sz == 0 || !sys_ngram_) return false;
        // Decode all tangos BEFORE taking raw pointers into tango_arena_ so reallocation cannot dangle.
        for (size_t i = 0; i < sz; ++i) {
            ensureTangoDecoded(path_nodes[i]);
        }
        sc.sys_ngram_views.resize(sz);
        int32_t cur_pos = 0;
        for (size_t i = 0; i < sz; ++i) {
            const int32_t nid = path_nodes[i];
            const int32_t nlen = static_cast<int32_t>(node_len_[nid]);
            const uint16_t* tptr = nullptr;
            int32_t tlen = 0;
            getTangoSpan(nid, tptr, tlen);
            sc.sys_ngram_views[i] = SysNgramNodeView{cur_pos, nlen, node_l_[nid], tptr, tlen};
            cur_pos += nlen;
        }
        uint8_t* qbuf = sc.sys_query_buf.data();
        uint8_t* rbuf = sc.sys_record_buf.data();
        if (sz == 1 && sys_ngram_->matchesStandaloneNode(sc.sys_ngram_views[0], input_u16_.data(), L, qbuf, rbuf)) {
            if (out_standalone) *out_standalone = true;
            return true;
        }
        if (sys_ngram_standalone_only) {
            return false;
        }
        for (size_t i = 0; i < sz; ++i) {
            const int32_t id0 = path_nodes[i];
            const SysNgramNodeView& v0 = sc.sys_ngram_views[i];
            uint8_t st = node_sysngram_single_[static_cast<size_t>(id0)];
            if (st == 0) {
                const bool hit = sys_ngram_->mayMatchFirstNode(v0) && sys_ngram_->matchesSingleNode(v0, qbuf, rbuf);
                st = hit ? 2 : 1;
                node_sysngram_single_[static_cast<size_t>(id0)] = st;
            }
            if (st == 2) return true;
            if (i + 1 >= sz) return false;
            const int32_t id1 = path_nodes[i + 1];
            const SysNgramNodeView& v1 = sc.sys_ngram_views[i + 1];
            const uint64_t pkey = (static_cast<uint64_t>(static_cast<uint32_t>(id0)) << 32) |
                static_cast<uint64_t>(static_cast<uint32_t>(id1));
            bool pair_may = false;
            auto pit = sc.sys_pair_cache.find(pkey);
            if (pit != sc.sys_pair_cache.end()) {
                pair_may = (pit->second != 0);
            } else {
                pair_may = sys_ngram_->mayMatchFirstPair(v0, v1);
                sc.sys_pair_cache.emplace(pkey, pair_may ? static_cast<uint8_t>(1) : static_cast<uint8_t>(0));
            }
            if (pair_may && sys_ngram_->matches(
                    v0,
                    v1,
                    (i + 2 < sz) ? &sc.sys_ngram_views[i + 2] : nullptr,
                    (i + 3 < sz) ? &sc.sys_ngram_views[i + 3] : nullptr,
                    (i + 4 < sz) ? &sc.sys_ngram_views[i + 4] : nullptr,
                    qbuf,
                    rbuf)) {
                return true;
            }
        }
        return false;
    };

    const int32_t min_required_non_pred = tail_pred_active
        ? std::min(tail_pred_requested_n, tail_pred_requested_n >= 8 ? 5 : 3)
        : 0;
    const int32_t max_tail_pred_kept = tail_pred_active ? std::max(tail_pred_requested_n, 6) : 0;
    const int32_t max_tail_pred_pops = tail_pred_active ? 24 : 0;
    int32_t non_pred_count = 0;
    int32_t tail_pred_count = 0;
    int32_t distinct_bos_paths = 0;

    constexpr int32_t kMaxHomophoneSeedPaths = 8;
    constexpr int32_t kMaxHomophoneSwapDelta = 5500;
    constexpr int32_t kMaxInjectedHomophoneCandidates = 8;
    std::vector<int32_t> homophone_seed_indices;
    int32_t seed_tail_count = 0;
    int32_t seed_non_tail_count = 0;
    if (homophone_active) {
        homophone_seed_indices.reserve(kMaxHomophoneSeedPaths);
    }

    uint32_t pop_counter = 0;
    bool exited_early_for_splits = false;
    std::vector<int32_t> chunk_top_path;
    while (!sc.heap.empty()) {
        // Lock-free cooperative cancellation every 64 pops (never corrupts resident lattice!)
        if ((++pop_counter & 63u) == 0u && expected_rev != 0ull) {
            const uint64_t cur_rev = cancel_revision_.load(std::memory_order_relaxed);
            if (cur_rev > expected_rev) {
                out.cancelled = true;
                break;
            }
        }

        const int32_t elem_idx = sc.heap.pop(sc.pool);
        const AStarElem elem = sc.pool[static_cast<size_t>(elem_idx)];
        const int32_t curr_id = elem.node_id;

        if (elem.next_elem_idx >= 0) {
            const AStarElem& n1 = sc.pool[static_cast<size_t>(elem.next_elem_idx)];
            const int32_t n2_id = (n1.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(n1.next_elem_idx)].node_id : -1;
            const int32_t n3_id = (n1.next_elem_idx >= 0 && sc.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx >= 0)
                ? sc.pool[static_cast<size_t>(sc.pool[static_cast<size_t>(n1.next_elem_idx)].next_elem_idx)].node_id
                : -1;
            if (!sc.state_table.containsExactCost(curr_id, n1.node_id, n2_id, n3_id, elem.output_path_id, elem.backward_cost)) {
                continue;
            }
        }

        if (curr_id == stop_nid) {
            if (sc.found_path_ids.insert(elem.output_path_id).second) {
                ++distinct_bos_paths;
                sc.path_tmp.clear();
                if (!frozen_prefix_nodes.empty()) {
                    sc.path_tmp.insert(sc.path_tmp.end(), frozen_prefix_nodes.begin(), frozen_prefix_nodes.end());
                }
                int32_t walk = elem.next_elem_idx;
                bool is_tail_pred = false;
                while (walk >= 0) {
                    const int32_t nid = sc.pool[static_cast<size_t>(walk)].node_id;
                    if (nid == kVirtualEosId) break;
                    if ((node_flags_[nid] & kFlagTailPred) != 0) is_tail_pred = true;
                    sc.path_tmp.push_back(nid);
                    walk = sc.pool[static_cast<size_t>(walk)].next_elem_idx;
                }
                const bool should_keep = !tail_pred_active || !is_tail_pred || (tail_pred_count < max_tail_pred_kept);
                if (should_keep) {
                    if (collect_chunk_lattice && chunk_top_path.empty() && sc.path_tmp.size() >= 2) {
                        chunk_top_path = sc.path_tmp;
                    }
                    if (buffer_paths) {
                        if (pending_count >= static_cast<int32_t>(sc.pending_paths.size())) {
                            sc.pending_paths.resize(static_cast<size_t>(pending_count + 16));
                        }
                        const int32_t slot_idx = pending_count++;
                        auto& slot = sc.pending_paths[static_cast<size_t>(slot_idx)];
                        slot.nodes = sc.path_tmp;
                        slot.cost = elem.priority_cost;
                        slot.is_tail_pred = is_tail_pred ? 1 : 0;
                        bool path_standalone = false;
                        const bool path_sys = sys_ngram_active && matchPathSystemNgram(slot.nodes, &path_standalone);
                        slot.sys_hit = static_cast<uint8_t>(
                            (path_sys ? 1u : 0u) | ((sys_ngram_standalone_only && path_standalone) ? 2u : 0u)
                        );
                        if (path_sys) ++sys_hit_count;
                        if (path_standalone) standalone_matched = true;
                        if (homophone_active &&
                            static_cast<int32_t>(homophone_seed_indices.size()) < kMaxHomophoneSeedPaths &&
                            slot.nodes.size() >= 2) {
                            const int32_t half_cap = kMaxHomophoneSeedPaths / 2;
                            const bool need_kind = !tail_pred_active ||
                                (is_tail_pred ? (seed_tail_count < half_cap) : (seed_non_tail_count < half_cap));
                            if (need_kind) {
                                homophone_seed_indices.push_back(slot_idx);
                                if (is_tail_pred) ++seed_tail_count;
                                else ++seed_non_tail_count;
                            }
                        }
                    } else {
                        emitPathNodes(sc.path_tmp, elem.priority_cost, 0);
                    }
                    if (is_tail_pred) ++tail_pred_count;
                    else ++non_pred_count;
                }
                const int32_t kept_total = buffer_paths ? pending_count : static_cast<int32_t>(out.costs.size());
                const bool tail_quota_ok = !tail_pred_active ||
                    non_pred_count >= min_required_non_pred ||
                    distinct_bos_paths >= max_tail_pred_pops;
                const bool can_early_exit_sys_ngram =
                    !collect_splits &&
                    !tail_pred_active &&
                    !homophone_active &&
                    sys_ngram_active &&
                    !use_lex &&
                    (!ngram_rules_ || ngram_rules_->empty()) &&
                    sys_hit_count >= sys_ngram_return_limit;
                const bool can_early_exit_bunsetsu_sys_ngram =
                    collect_splits &&
                    !tail_pred_active &&
                    sys_ngram_active &&
                    kept_total >= sys_ngram_return_limit &&
                    sys_hit_count > 0 &&
                    (!standalone_may_match || standalone_matched);
                if (can_early_exit_sys_ngram ||
                    can_early_exit_bunsetsu_sys_ngram ||
                    (kept_total >= n_best && tail_quota_ok) ||
                    (tail_pred_active && distinct_bos_paths >= max_tail_pred_pops)) {
                    exited_early_for_splits = true;
                    break;
                }
            }
            continue;
        }

        const bool curr_is_eos = (curr_id == kVirtualEosId);
        const int32_t prev_pos = curr_is_eos ? L : node_spos_[curr_id];
        if (prev_pos < stop_end_pos || prev_pos > L) continue;

        const int32_t next1_id = (elem.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(elem.next_elem_idx)].node_id : -1;
        const int32_t next2_idx = (elem.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(elem.next_elem_idx)].next_elem_idx : -1;
        const int32_t next2_id = (next2_idx >= 0) ? sc.pool[static_cast<size_t>(next2_idx)].node_id : -1;
        const int32_t next3_idx = (next2_idx >= 0) ? sc.pool[static_cast<size_t>(next2_idx)].next_elem_idx : -1;
        const int32_t next3_id = (next3_idx >= 0) ? sc.pool[static_cast<size_t>(next3_idx)].node_id : -1;

        const int32_t curr_l = curr_is_eos ? 0 : static_cast<int32_t>(node_l_[curr_id]);
        const int32_t curr_cost = curr_is_eos ? 0 : node_cost_[curr_id];
        const int32_t curr_lex = (use_lex && !curr_is_eos) ? node_lex_id_[curr_id] : -1;
        const int32_t curr_flags = curr_is_eos ? kVirtualEosFlags : node_flags_[curr_id];

        auto expandPrev = [&](int32_t prev_id) {
            if (node_f_[prev_id] == INT32_MAX) return;
            if (mozc_seg_ != nullptr && mozc_boundary_mode_ != 0) {
                if (!mozc_seg_->isEdgeAllowed(
                        node_flags_[prev_id],
                        static_cast<int32_t>(node_r_[prev_id]),
                        curr_flags,
                        curr_l,
                        mozc_boundary_mode_)) {
                    return;
                }
            }
            const int32_t edge_cost = conn_->costFast(static_cast<int32_t>(node_r_[prev_id]), curr_l, ccache, kConnCacheMask);
            const int32_t lex_cost = (curr_lex >= 0 && node_last_lex_[prev_id] >= 0)
                ? lex_->edgeCostFast(node_last_lex_[prev_id], curr_lex, lcache, kLexCacheMask)
                : 0;

            int32_t output_path_id = elem.output_path_id;
            if (prev_id != stop_nid) {
                const uint16_t* ptr = nullptr;
                int32_t len = 0;
                getTangoSpan(prev_id, ptr, len);
                output_path_id = sc.char_arena.prepend(ptr, len, elem.output_path_id);
            } else if (prev_id > 0 && ngram_rules_ && !ngram_rules_->empty() && node_tango_off_[prev_id] < 0) {
                ensureTangoDecoded(prev_id);
            }

            int32_t ngram_cost = 0;
            if (ngram_rules_ && !curr_is_eos && prev_id > 0) {
                const int32_t r_n1 = (next1_id == kVirtualEosId) ? -1 : next1_id;
                const int32_t r_n2 = (next2_id == kVirtualEosId) ? -1 : next2_id;
                const int32_t r_n3 = (next3_id == kVirtualEosId) ? -1 : next3_id;
                ngram_cost = ngram_rules_->score(
                    node_word_class_.data(), node_l_.data(), node_r_.data(), node_flags_.data(),
                    prev_id, curr_id, r_n1, r_n2, r_n3
                );
            }
            const int32_t backward_cost = elem.backward_cost + edge_cost + curr_cost + lex_cost + ngram_cost;
            if (!sc.state_table.putIfLower(prev_id, curr_id, next1_id, next2_id, output_path_id, backward_cost)) {
                return;
            }
            const int32_t digit_pen = sc.char_arena.containsDigit(output_path_id) ? 2000 : 0;
            const int32_t priority_cost = backward_cost + node_f_[prev_id] + digit_pen;
            const int32_t new_idx = static_cast<int32_t>(sc.pool.size());
            sc.pool.push_back(AStarElem{
                prev_id, priority_cost, backward_cost, elem_idx, output_path_id,
                ins_seq++, node_spos_[prev_id], node_len_[prev_id]
            });
            sc.heap.push(new_idx, sc.pool);
        };

        if (prev_pos == stop_end_pos && stop_nid > 0) {
            expandPrev(stop_nid);
        } else {
            const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(prev_pos)];
            const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(prev_pos + 1)];
            for (int32_t bi = pb0; bi < pb1; ++bi) {
                expandPrev(beam_nodes_[static_cast<size_t>(bi)]);
            }
        }
    }

    // Guarantee at least one exact-length non-prediction candidate when tail predictions
    // saturate A* pops (exact match of FindPath.kt:reconstructBestNonPredictionCandidate).
    bool non_pred_fallback_added = false;
    if (!out.cancelled && tail_pred_active && non_pred_count == 0) {
        const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(L)];
        const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(L + 1)];
        int32_t best_node = -1;
        int32_t best_total = INT32_MAX;
        for (int32_t bi = pb0; bi < pb1; ++bi) {
            const int32_t nid = beam_nodes_[static_cast<size_t>(bi)];
            if (nid <= 0) continue;
            if ((node_corr_mask_[nid] & 4) != 0) continue;
            if (node_f_[nid] >= INT32_MAX / 2) continue;
            const int32_t total = node_f_[nid] + conn_->costFast(static_cast<int32_t>(node_r_[nid]), 0, ccache, kConnCacheMask);
            if (total < best_total) {
                best_total = total;
                best_node = nid;
            }
        }
        if (best_node > 0) {
            sc.path_tmp.clear();
            int32_t cur = best_node;
            while (cur > 0) {
                sc.path_tmp.push_back(cur);
                cur = node_prev_[cur];
            }
            if (!sc.path_tmp.empty()) {
                std::reverse(sc.path_tmp.begin(), sc.path_tmp.end());
                uint8_t fb_sys_flags = 0;
                if (sys_ngram_had_rules && sys_ngram_ && sc.path_tmp.size() == 1) {
                    const int32_t fnid = sc.path_tmp[0];
                    ensureTangoDecoded(fnid);
                    const uint16_t* ftptr = nullptr;
                    int32_t ftlen = 0;
                    getTangoSpan(fnid, ftptr, ftlen);
                    SysNgramNodeView fv{0, static_cast<int32_t>(node_len_[fnid]), node_l_[fnid], ftptr, ftlen};
                    if (sys_ngram_->matchesStandaloneNode(fv, input_u16_.data(), L, sc.sys_query_buf.data(), sc.sys_record_buf.data())) {
                        fb_sys_flags = static_cast<uint8_t>(2u | (sys_ngram_standalone_only ? 1u : 0u));
                    }
                }
                if (buffer_paths) {
                    if (pending_count >= static_cast<int32_t>(sc.pending_paths.size())) {
                        sc.pending_paths.resize(static_cast<size_t>(pending_count + 16));
                    }
                    const int32_t slot_idx = pending_count++;
                    auto& slot = sc.pending_paths[static_cast<size_t>(slot_idx)];
                    slot.nodes = sc.path_tmp;
                    slot.cost = best_total;
                    slot.is_tail_pred = 0;
                    slot.sys_hit = fb_sys_flags;
                    if ((fb_sys_flags & 1u) != 0) ++sys_hit_count;
                } else {
                    emitPathNodes(sc.path_tmp, best_total, fb_sys_flags);
                }
                non_pred_fallback_added = true;
                ++non_pred_count;
            }
        }
    }

    if (buffer_paths && !out.cancelled && pending_count > 0) {
        if (collect_splits) {
            // Preserve exact pre-sort cost-order collection of up to 4 unique bunsetsu split patterns
            // (excluding post-A* non-prediction fallback, matching FindPath.kt:2870-2877).
            std::vector<int32_t> tmp_splits;
            int32_t unique_count = 0;
            const int32_t split_scan_limit = pending_count - (non_pred_fallback_added ? 1 : 0);
            for (int32_t i = 0; i < split_scan_limit && unique_count < 4; ++i) {
                tmp_splits.clear();
                int32_t cur_pos = 0;
                for (int32_t nid : sc.pending_paths[static_cast<size_t>(i)].nodes) {
                    if (cur_pos > 0 && isIndependentWordNative(node_l_[nid])) {
                        tmp_splits.push_back(cur_pos);
                    }
                    cur_pos += static_cast<int32_t>(node_len_[nid]);
                }
                bool dup = false;
                for (int32_t u = 0; u < unique_count; ++u) {
                    const int32_t u0 = out.unique_split_offsets[static_cast<size_t>(u)];
                    const int32_t u1 = out.unique_split_offsets[static_cast<size_t>(u + 1)];
                    if ((u1 - u0) == static_cast<int32_t>(tmp_splits.size()) &&
                        (tmp_splits.empty() || std::memcmp(
                            out.unique_split_positions.data() + u0,
                            tmp_splits.data(),
                            tmp_splits.size() * sizeof(int32_t)) == 0)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    out.unique_split_positions.insert(
                        out.unique_split_positions.end(),
                        tmp_splits.begin(),
                        tmp_splits.end()
                    );
                    out.unique_split_offsets.push_back(static_cast<int32_t>(out.unique_split_positions.size()));
                    ++unique_count;
                }
            }
        }
        sc.pending_order.resize(static_cast<size_t>(pending_count));
        for (int32_t i = 0; i < pending_count; ++i) sc.pending_order[static_cast<size_t>(i)] = i;
        if (collect_splits || sys_ngram_active) {
            std::stable_sort(sc.pending_order.begin(), sc.pending_order.end(), [&](int32_t a, int32_t b) {
                const auto& pa = sc.pending_paths[static_cast<size_t>(a)];
                const auto& pb = sc.pending_paths[static_cast<size_t>(b)];
                const uint8_t ha = sys_ngram_active ? (pa.sys_hit & 1u) : 0u;
                const uint8_t hb = sys_ngram_active ? (pb.sys_hit & 1u) : 0u;
                if (ha != hb) return ha > hb;
                return pa.cost < pb.cost;
            });
        }
        // Exact match of FindPath.kt:2796,3633: when collect_splits && tail_pred_active,
        // returnLimit == internalCountPost == n_best (32..64 when sys_ngram_active, max(n+8, 16) otherwise).
        const int32_t ordered_limit = (collect_splits && tail_pred_active)
            ? std::min(pending_count, n_best)
            : ((sys_ngram_active && !tail_pred_active)
                ? std::min(pending_count, sys_ngram_return_limit)
                : pending_count);
        (void)non_pred_fallback_added;

        // Exact C++ port of FindPath.generateBunsetsuHomophoneAlternatives (1-span homophone +
        // 2-node merge swaps over beam-pruned lattice buckets, cooperative cancellation aware).
        struct HomophoneCandidate {
            std::vector<int32_t> nodes;
            std::u16string surface;
            int32_t cost = 0;
            bool deprioritize_kana_echo = false;
            bool is_tail_pred = false;
            uint8_t sys_hit = 0;
        };
        std::vector<HomophoneCandidate> injected;
        if (homophone_active && !homophone_seed_indices.empty()) {
            auto isPureKanaUtf16 = [](const uint16_t* s, int32_t len) -> bool {
                if (len <= 0) return false;
                for (int32_t k = 0; k < len; ++k) {
                    const uint16_t ch = s[k];
                    const bool is_hira = (ch >= 0x3041 && ch <= 0x3096) || ch == 0x30FC;
                    const bool is_kata = (ch >= 0x30A1 && ch <= 0x30FA);
                    if (!is_hira && !is_kata) return false;
                }
                return true;
            };
            auto spanEquals = [](const uint16_t* a, int32_t alen, const uint16_t* b, int32_t blen) -> bool {
                return alen == blen && (alen == 0 || std::memcmp(a, b, static_cast<size_t>(alen) * 2u) == 0);
            };
            auto nodeYomiSpan = [&](int32_t nid, const uint16_t*& ptr, int32_t& len) {
                ptr = node_yomi_in_input_[nid]
                    ? (input_u16_.data() + node_yomi_off_[nid])
                    : (om_yomi_arena_.data() + node_yomi_off_[nid]);
                len = node_yomi_len_[nid];
            };
            auto buildSurface = [&](const std::vector<int32_t>& nodes) -> std::u16string {
                std::u16string s;
                for (int32_t nid : nodes) {
                    const uint16_t* tptr = nullptr;
                    int32_t tlen = 0;
                    getTangoSpan(nid, tptr, tlen);
                    s.append(reinterpret_cast<const char16_t*>(tptr), static_cast<size_t>(tlen));
                }
                return s;
            };

            std::unordered_set<std::u16string> found_surfaces;
            found_surfaces.reserve(static_cast<size_t>(pending_count) * 2u + 32u);
            for (int32_t oi = 0; oi < pending_count; ++oi) {
                found_surfaces.insert(buildSurface(sc.pending_paths[static_cast<size_t>(oi)].nodes));
            }
            std::unordered_set<std::u16string> local_seen = found_surfaces;
            std::vector<HomophoneCandidate> produced;
            produced.reserve(static_cast<size_t>(kMaxInjectedHomophoneCandidates) * 2u);

            auto evaluateAndAdd = [&](std::vector<int32_t>&& replaced_nodes, bool deprioritize_kana_echo) {
                if (replaced_nodes.empty()) return;
                std::u16string surf = buildSurface(replaced_nodes);
                if (!local_seen.insert(surf).second) return;

                int32_t total_cost = 0;
                const size_t m = replaced_nodes.size();
                for (size_t k = 0; k <= m; ++k) {
                    const int32_t prev_id = (k == 0) ? 0 : replaced_nodes[k - 1];
                    const bool curr_is_eos = (k == m);
                    const int32_t curr_id = curr_is_eos ? kVirtualEosId : replaced_nodes[k];
                    const int32_t prev_r = static_cast<int32_t>(node_r_[prev_id]);
                    const int32_t curr_l = curr_is_eos ? 0 : static_cast<int32_t>(node_l_[curr_id]);
                    const int32_t curr_cost = curr_is_eos ? 0 : node_cost_[curr_id];
                    int32_t ngram_cost = 0;
                    if (ngram_rules_ && !ngram_rules_->empty() && !curr_is_eos && prev_id > 0) {
                        const int32_t n1 = (k + 1 < m) ? replaced_nodes[k + 1] : -1;
                        const int32_t n2 = (k + 2 < m) ? replaced_nodes[k + 2] : -1;
                        const int32_t n3 = (k + 3 < m) ? replaced_nodes[k + 3] : -1;
                        ngram_cost = ngram_rules_->score(
                            node_word_class_.data(), node_l_.data(), node_r_.data(), node_flags_.data(),
                            prev_id, curr_id, n1, n2, n3
                        );
                    }
                    total_cost += conn_->costFast(prev_r, curr_l, ccache, kConnCacheMask) + curr_cost + ngram_cost;
                }

                bool is_tail = false;
                for (int32_t nid : replaced_nodes) {
                    if ((node_corr_mask_[nid] & 4) != 0) {
                        is_tail = true;
                        break;
                    }
                }
                uint8_t standalone_hit = 0;
                if (m == 1 && sys_ngram_had_rules && sys_ngram_) {
                    const int32_t nid = replaced_nodes[0];
                    ensureTangoDecoded(nid);
                    const uint16_t* tptr = nullptr;
                    int32_t tlen = 0;
                    getTangoSpan(nid, tptr, tlen);
                    SysNgramNodeView v{0, static_cast<int32_t>(node_len_[nid]), node_l_[nid], tptr, tlen};
                    if (sys_ngram_->matchesStandaloneNode(v, input_u16_.data(), L, sc.sys_query_buf.data(), sc.sys_record_buf.data())) {
                        // Bit 1 sets Candidate.standaloneUnigramMatched without adding to systemNgramMatchedCandidates.
                        standalone_hit = 2u;
                    }
                }

                HomophoneCandidate hc;
                hc.nodes = std::move(replaced_nodes);
                hc.surface = std::move(surf);
                hc.cost = total_cost;
                hc.deprioritize_kana_echo = deprioritize_kana_echo;
                hc.is_tail_pred = is_tail;
                hc.sys_hit = standalone_hit;
                produced.push_back(std::move(hc));
            };

            auto checkMozcPair = [&](int32_t left_id, int32_t right_id) -> bool {
                if (mozc_seg_ == nullptr || mozc_boundary_mode_ == 0) return true;
                const int32_t lf = (left_id == 0) ? node_flags_[0] : node_flags_[left_id];
                const int32_t lr = static_cast<int32_t>(node_r_[left_id]);
                const bool right_eos = (right_id == kVirtualEosId);
                const int32_t rf = right_eos ? kVirtualEosFlags : node_flags_[right_id];
                const int32_t rl = right_eos ? 0 : static_cast<int32_t>(node_l_[right_id]);
                return mozc_seg_->isEdgeAllowed(lf, lr, rf, rl, mozc_boundary_mode_);
            };

            for (int32_t seed_slot : homophone_seed_indices) {
                if (expected_rev != 0ull) {
                    const uint64_t cur_rev = cancel_revision_.load(std::memory_order_relaxed);
                    if (cur_rev > expected_rev) {
                        out.cancelled = true;
                        break;
                    }
                }
                const auto& nodes = sc.pending_paths[static_cast<size_t>(seed_slot)].nodes;
                const size_t m = nodes.size();
                if (m < 2) continue;

                for (size_t idx = 0; idx < m; ++idx) {
                    const int32_t v = nodes[idx];
                    const int32_t prev_id = (idx == 0) ? 0 : nodes[idx - 1];
                    const int32_t next_id = (idx + 1 == m) ? kVirtualEosId : nodes[idx + 1];
                    const int32_t prev_r = static_cast<int32_t>(node_r_[prev_id]);
                    const int32_t next_l = (next_id == kVirtualEosId) ? 0 : static_cast<int32_t>(node_l_[next_id]);
                    const int32_t v_spos = node_spos_[v];
                    const int32_t end_pos = v_spos + static_cast<int32_t>(node_len_[v]);

                    if (end_pos >= 1 && end_pos <= L) {
                        const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(end_pos)];
                        const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(end_pos + 1)];
                        const int32_t old_local =
                            conn_->costFast(prev_r, static_cast<int32_t>(node_l_[v]), ccache, kConnCacheMask) +
                            node_cost_[v] +
                            conn_->costFast(static_cast<int32_t>(node_r_[v]), next_l, ccache, kConnCacheMask);

                        ensureTangoDecoded(v);
                        const uint16_t* v_tptr = nullptr;
                        int32_t v_tlen = 0;
                        getTangoSpan(v, v_tptr, v_tlen);
                        // Copy v's tango into a small local buffer so decoding alts cannot invalidate pointer.
                        std::u16string v_tango(reinterpret_cast<const char16_t*>(v_tptr), static_cast<size_t>(v_tlen));
                        const uint16_t* v_yptr = nullptr;
                        int32_t v_ylen = 0;
                        nodeYomiSpan(v, v_yptr, v_ylen);
                        const bool orig_is_kanji = !isPureKanaUtf16(reinterpret_cast<const uint16_t*>(v_tango.data()), v_tlen);

                        int32_t best_alt1 = -1;
                        int64_t best_key1 = INT64_MAX;
                        std::u16string best_alt1_tango;
                        int32_t best_alt2 = -1;
                        int64_t best_key2 = INT64_MAX;
                        int32_t best_distinct_yomi_alt = -1;
                        int32_t best_distinct_yomi_delta = INT32_MAX;

                        for (int32_t bi = pb0; bi < pb1; ++bi) {
                            const int32_t alt = beam_nodes_[static_cast<size_t>(bi)];
                            if (alt <= 0 || node_spos_[alt] != v_spos) continue;
                            if (((node_flags_[alt] >> 8) & 2) != 0) continue; // UNKNOWN
                            const bool alt_is_tail = (node_corr_mask_[alt] & 4) != 0;
                            if (alt_is_tail && !tail_pred_active) continue;
                            ensureTangoDecoded(alt);
                            const uint16_t* alt_tptr = nullptr;
                            int32_t alt_tlen = 0;
                            getTangoSpan(alt, alt_tptr, alt_tlen);
                            if (spanEquals(alt_tptr, alt_tlen, reinterpret_cast<const uint16_t*>(v_tango.data()), v_tlen)) continue;
                            if (!checkMozcPair(prev_id, alt) || !checkMozcPair(alt, next_id)) continue;

                            const int32_t new_local =
                                conn_->costFast(prev_r, static_cast<int32_t>(node_l_[alt]), ccache, kConnCacheMask) +
                                node_cost_[alt] +
                                conn_->costFast(static_cast<int32_t>(node_r_[alt]), next_l, ccache, kConnCacheMask);
                            const int32_t delta = new_local - old_local;
                            if (delta > kMaxHomophoneSwapDelta) continue;

                            const uint16_t* alt_yptr = nullptr;
                            int32_t alt_ylen = 0;
                            nodeYomiSpan(alt, alt_yptr, alt_ylen);
                            const bool same_yomi = spanEquals(alt_yptr, alt_ylen, v_yptr, v_ylen);
                            const bool is_kana_echo = orig_is_kanji && isPureKanaUtf16(alt_tptr, alt_tlen) && same_yomi;
                            const int64_t clamped_delta = std::max<int64_t>(0LL, static_cast<int64_t>(delta) + 1000000LL);
                            const int64_t rank_key = ((is_kana_echo ? 1LL : 0LL) << 32) | clamped_delta;

                            if (rank_key < best_key1) {
                                if (best_alt1 < 0 || !spanEquals(
                                        alt_tptr, alt_tlen,
                                        reinterpret_cast<const uint16_t*>(best_alt1_tango.data()),
                                        static_cast<int32_t>(best_alt1_tango.size()))) {
                                    best_alt2 = best_alt1;
                                    best_key2 = best_key1;
                                }
                                best_alt1 = alt;
                                best_key1 = rank_key;
                                best_alt1_tango.assign(reinterpret_cast<const char16_t*>(alt_tptr), static_cast<size_t>(alt_tlen));
                            } else if (rank_key < best_key2 &&
                                       (best_alt1 < 0 || !spanEquals(
                                           alt_tptr, alt_tlen,
                                           reinterpret_cast<const uint16_t*>(best_alt1_tango.data()),
                                           static_cast<int32_t>(best_alt1_tango.size())))) {
                                best_alt2 = alt;
                                best_key2 = rank_key;
                            }
                            if (!same_yomi && delta < best_distinct_yomi_delta) {
                                best_distinct_yomi_delta = delta;
                                best_distinct_yomi_alt = alt;
                            }
                        }

                        const int32_t alts[3] = {best_alt1, best_alt2, best_distinct_yomi_alt};
                        std::u16string emitted1;
                        std::u16string emitted2;
                        bool has_emitted1 = false;
                        bool has_emitted2 = false;
                        for (int32_t ai = 0; ai < 3; ++ai) {
                            const int32_t alt = alts[ai];
                            if (alt < 0) continue;
                            ensureTangoDecoded(alt);
                            const uint16_t* atptr = nullptr;
                            int32_t atlen = 0;
                            getTangoSpan(alt, atptr, atlen);
                            std::u16string alt_tango(reinterpret_cast<const char16_t*>(atptr), static_cast<size_t>(atlen));
                            if ((has_emitted1 && alt_tango == emitted1) || (has_emitted2 && alt_tango == emitted2)) {
                                continue;
                            }
                            if (!has_emitted1) {
                                emitted1 = alt_tango;
                                has_emitted1 = true;
                            } else if (!has_emitted2) {
                                emitted2 = alt_tango;
                                has_emitted2 = true;
                            }
                            std::vector<int32_t> replaced = nodes;
                            replaced[idx] = alt;
                            const uint16_t* alt_yptr = nullptr;
                            int32_t alt_ylen = 0;
                            nodeYomiSpan(alt, alt_yptr, alt_ylen);
                            const bool is_kana_echo = orig_is_kanji &&
                                isPureKanaUtf16(reinterpret_cast<const uint16_t*>(alt_tango.data()), atlen) &&
                                spanEquals(alt_yptr, alt_ylen, v_yptr, v_ylen);
                            evaluateAndAdd(std::move(replaced), is_kana_echo);
                        }
                    }

                    // 2-node merge replacement
                    if (idx + 1 < m) {
                        const int32_t v2 = nodes[idx + 1];
                        const int32_t next_after = (idx + 2 == m) ? kVirtualEosId : nodes[idx + 2];
                        const int32_t next_after_l = (next_after == kVirtualEosId) ? 0 : static_cast<int32_t>(node_l_[next_after]);
                        const int32_t pair_end_pos = node_spos_[v2] + static_cast<int32_t>(node_len_[v2]);
                        if (pair_end_pos >= 1 && pair_end_pos <= L) {
                            const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(pair_end_pos)];
                            const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(pair_end_pos + 1)];
                            const int32_t old_pair_local =
                                conn_->costFast(prev_r, static_cast<int32_t>(node_l_[v]), ccache, kConnCacheMask) +
                                node_cost_[v] +
                                conn_->costFast(static_cast<int32_t>(node_r_[v]), static_cast<int32_t>(node_l_[v2]), ccache, kConnCacheMask) +
                                node_cost_[v2] +
                                conn_->costFast(static_cast<int32_t>(node_r_[v2]), next_after_l, ccache, kConnCacheMask);
                            int32_t best_merge = -1;
                            int32_t best_merge_delta = INT32_MAX;
                            for (int32_t bi = pb0; bi < pb1; ++bi) {
                                const int32_t alt = beam_nodes_[static_cast<size_t>(bi)];
                                if (alt <= 0 || node_spos_[alt] != v_spos) continue;
                                if (((node_flags_[alt] >> 8) & 2) != 0) continue; // UNKNOWN
                                const bool alt_is_tail = (node_corr_mask_[alt] & 4) != 0;
                                if (alt_is_tail && !tail_pred_active) continue;
                                if (!checkMozcPair(prev_id, alt) || !checkMozcPair(alt, next_after)) continue;

                                const int32_t new_local =
                                    conn_->costFast(prev_r, static_cast<int32_t>(node_l_[alt]), ccache, kConnCacheMask) +
                                    node_cost_[alt] +
                                    conn_->costFast(static_cast<int32_t>(node_r_[alt]), next_after_l, ccache, kConnCacheMask);
                                const int32_t delta = new_local - old_pair_local;
                                if (delta <= kMaxHomophoneSwapDelta && delta < best_merge_delta) {
                                    best_merge_delta = delta;
                                    best_merge = alt;
                                }
                            }
                            if (best_merge >= 0) {
                                std::vector<int32_t> replaced;
                                replaced.reserve(m - 1);
                                for (size_t k = 0; k < m; ++k) {
                                    if (k == idx) replaced.push_back(best_merge);
                                    else if (k != idx + 1) replaced.push_back(nodes[k]);
                                }
                                evaluateAndAdd(std::move(replaced), false);
                            }
                        }
                    }
                }
            }

            if (!out.cancelled && !produced.empty()) {
                std::sort(produced.begin(), produced.end(), [](const HomophoneCandidate& a, const HomophoneCandidate& b) {
                    if (a.deprioritize_kana_echo != b.deprioritize_kana_echo) {
                        return !a.deprioritize_kana_echo && b.deprioritize_kana_echo;
                    }
                    if (a.cost != b.cost) return a.cost < b.cost;
                    return a.surface < b.surface;
                });
                injected.reserve(std::min<size_t>(static_cast<size_t>(kMaxInjectedHomophoneCandidates), produced.size()));
                if (tail_pred_active) {
                    const int32_t max_per_kind = kMaxInjectedHomophoneCandidates / 2;
                    int32_t tail_added = 0;
                    int32_t non_tail_added = 0;
                    for (auto& item : produced) {
                        if (static_cast<int32_t>(injected.size()) >= kMaxInjectedHomophoneCandidates) break;
                        if (item.is_tail_pred && tail_added >= max_per_kind) continue;
                        if (!item.is_tail_pred && non_tail_added >= max_per_kind) continue;
                        if (found_surfaces.insert(item.surface).second) {
                            if (item.is_tail_pred) ++tail_added;
                            else ++non_tail_added;
                            injected.push_back(std::move(item));
                        }
                    }
                    if (static_cast<int32_t>(injected.size()) < kMaxInjectedHomophoneCandidates) {
                        for (auto& item : produced) {
                            if (static_cast<int32_t>(injected.size()) >= kMaxInjectedHomophoneCandidates) break;
                            if (!item.nodes.empty() && found_surfaces.insert(item.surface).second) {
                                injected.push_back(std::move(item));
                            }
                        }
                    }
                } else {
                    for (auto& item : produced) {
                        if (static_cast<int32_t>(injected.size()) >= kMaxInjectedHomophoneCandidates) break;
                        if (found_surfaces.insert(item.surface).second) {
                            injected.push_back(std::move(item));
                        }
                    }
                }
            }
        }

        if (!out.cancelled) {
            if (!homophone_active || injected.empty()) {
                for (int32_t i = 0; i < ordered_limit; ++i) {
                    const auto& p = sc.pending_paths[static_cast<size_t>(sc.pending_order[static_cast<size_t>(i)])];
                    emitPathNodes(p.nodes, p.cost, p.sys_hit);
                }
            } else if (tail_pred_active) {
                for (int32_t i = 0; i < ordered_limit; ++i) {
                    const auto& p = sc.pending_paths[static_cast<size_t>(sc.pending_order[static_cast<size_t>(i)])];
                    emitPathNodes(p.nodes, p.cost, p.sys_hit);
                }
                for (const auto& hc : injected) {
                    emitPathNodes(hc.nodes, hc.cost, hc.sys_hit);
                }
            } else {
                const int32_t req_n = homophone_requested_n;
                const int32_t inj_n = static_cast<int32_t>(injected.size());
                const int32_t reserve = std::min({4, inj_n, req_n / 4});
                const int32_t base_limit = (ordered_limit + inj_n > req_n)
                    ? std::max(1, req_n - reserve)
                    : ordered_limit;
                const int32_t base_kept = std::min(ordered_limit, base_limit);
                const int32_t remaining_slots = std::max(0, req_n - base_kept);
                for (int32_t i = 0; i < base_kept; ++i) {
                    const auto& p = sc.pending_paths[static_cast<size_t>(sc.pending_order[static_cast<size_t>(i)])];
                    emitPathNodes(p.nodes, p.cost, p.sys_hit);
                }
                const int32_t inj_emit = std::min(inj_n, remaining_slots);
                for (int32_t i = 0; i < inj_emit; ++i) {
                    emitPathNodes(injected[static_cast<size_t>(i)].nodes, injected[static_cast<size_t>(i)].cost, injected[static_cast<size_t>(i)].sys_hit);
                }
            }
        }
    }

    // When !buffer_paths and a post-A* non-prediction fallback was appended, explicitly populate
    // unique_split_positions excluding the fallback path so Kotlin does not include it in splitPatterns.
    if (collect_splits && !buffer_paths && non_pred_fallback_added && !out.cancelled && out.split_offsets.size() > 1) {
        const size_t ccnt = out.split_offsets.size() - 2;
        std::vector<std::vector<int32_t>> uniq;
        uniq.reserve(4);
        for (size_t ci = 0; ci < ccnt && uniq.size() < 4; ++ci) {
            const int32_t s0 = out.split_offsets[ci];
            const int32_t s1 = out.split_offsets[ci + 1];
            std::vector<int32_t> pat(out.split_positions.begin() + s0, out.split_positions.begin() + s1);
            if (std::find(uniq.begin(), uniq.end(), pat) == uniq.end()) {
                out.unique_split_positions.insert(out.unique_split_positions.end(), pat.begin(), pat.end());
                out.unique_split_offsets.push_back(static_cast<int32_t>(out.unique_split_positions.size()));
                uniq.push_back(std::move(pat));
            }
        }
    }

    // Exact C++ port of FindPath.collectBunsetsuSplitPatterns when system n-gram pre-check pruned
    // searchK from 32-64 down to returnLimit and A* exited early: preserves up to 4 observable split patterns.
    if (collect_splits && sys_ngram_had_rules && !sys_ngram_active && exited_early_for_splits && !out.cancelled && mode == 1) {
        std::vector<std::vector<int32_t>> split_res;
        split_res.reserve(4);
        if (out.unique_split_offsets.size() > 1) {
            const size_t ucnt = out.unique_split_offsets.size() - 1;
            for (size_t u = 0; u < ucnt && split_res.size() < 4; ++u) {
                const int32_t u0 = out.unique_split_offsets[u];
                const int32_t u1 = out.unique_split_offsets[u + 1];
                split_res.emplace_back(
                    out.unique_split_positions.begin() + u0,
                    out.unique_split_positions.begin() + u1
                );
            }
        } else if (out.split_offsets.size() > 1) {
            const size_t ccnt = out.split_offsets.size() - 1 - (non_pred_fallback_added ? 1u : 0u);
            for (size_t ci = 0; ci < ccnt && split_res.size() < 4; ++ci) {
                const int32_t s0 = out.split_offsets[ci];
                const int32_t s1 = out.split_offsets[ci + 1];
                std::vector<int32_t> pat(
                    out.split_positions.begin() + s0,
                    out.split_positions.begin() + s1
                );
                if (std::find(split_res.begin(), split_res.end(), pat) == split_res.end()) {
                    split_res.push_back(std::move(pat));
                }
            }
        }

        auto containsAll = [](const std::vector<int32_t>& sup, const std::vector<int32_t>& sub) -> bool {
            for (int32_t v : sub) {
                if (std::find(sup.begin(), sup.end(), v) == sup.end()) return false;
            }
            return true;
        };
        auto hasEmpty = [](const std::vector<std::vector<int32_t>>& list) -> bool {
            for (const auto& p : list) if (p.empty()) return true;
            return false;
        };
        auto tryCombineFirstTwo = [&]() -> bool {
            if (split_res.size() < 2) return false;
            const auto& first = split_res[0];
            const auto& second = split_res[1];
            if (!containsAll(first, second) && !containsAll(second, first)) {
                std::vector<int32_t> combined = first;
                combined.insert(combined.end(), second.begin(), second.end());
                std::sort(combined.begin(), combined.end());
                combined.erase(std::unique(combined.begin(), combined.end()), combined.end());
                if (std::find(split_res.begin(), split_res.end(), combined) == split_res.end()) {
                    split_res.push_back(std::move(combined));
                }
                return true;
            }
            return false;
        };
        auto shiftRefined = [&](const std::vector<int32_t>& positions, std::vector<int32_t>& out_shifted) -> bool {
            if (std::find(split_res.begin(), split_res.end(), positions) != split_res.end()) return false;
            if (hasEmpty(split_res)) {
                out_shifted = positions;
                return true;
            }
            const std::vector<int32_t>* refined_from = nullptr;
            for (const auto& earlier : split_res) {
                if (positions.size() > earlier.size() && containsAll(positions, earlier)) {
                    refined_from = &earlier;
                    break;
                }
            }
            if (!refined_from) return false;
            int32_t added = -1;
            for (int32_t p : positions) {
                if (std::find(refined_from->begin(), refined_from->end(), p) == refined_from->end()) {
                    added = p;
                    break;
                }
            }
            if (added < 0) return false;
            int32_t preceding = -1;
            for (int32_t p : *refined_from) {
                if (p < added) preceding = p;
            }
            if (preceding < 0) return false;
            out_shifted.clear();
            for (int32_t p : positions) {
                if (p != preceding) out_shifted.push_back(p);
            }
            return true;
        };

        if (split_res.size() < 4 && !tryCombineFirstTwo()) {
            sc.char_arena.reset();
            sc.state_table.clear();
            sc.heap.clear();
            sc.pool.clear();
            uint32_t s_ins_seq = 0;
            sc.pool.push_back(AStarElem{kVirtualEosId, 0, 0, -1, 0, s_ins_seq++, L + 1, 0});
            sc.heap.push(0, sc.pool);

            std::vector<std::vector<int32_t>> examined;
            examined.reserve(4);
            std::vector<int32_t> raw_pos;
            std::vector<int32_t> shifted_pos;
            uint32_t s_pop = 0;

            while (!sc.heap.empty() &&
                   split_res.size() < 4 &&
                   examined.size() < 4 &&
                   !(split_res.size() >= 3 && hasEmpty(split_res))) {
                if ((++s_pop & 63u) == 0u && expected_rev != 0ull) {
                    const uint64_t cur_rev = cancel_revision_.load(std::memory_order_relaxed);
                    if (cur_rev > expected_rev) {
                        out.cancelled = true;
                        break;
                    }
                }
                const int32_t e_idx = sc.heap.pop(sc.pool);
                const AStarElem el = sc.pool[static_cast<size_t>(e_idx)];
                const int32_t cid = el.node_id;
                if (el.next_elem_idx >= 0) {
                    const AStarElem& sn1 = sc.pool[static_cast<size_t>(el.next_elem_idx)];
                    const int32_t sn2_id = (sn1.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(sn1.next_elem_idx)].node_id : -1;
                    const int32_t sn3_id = (sn1.next_elem_idx >= 0 && sc.pool[static_cast<size_t>(sn1.next_elem_idx)].next_elem_idx >= 0)
                        ? sc.pool[static_cast<size_t>(sc.pool[static_cast<size_t>(sn1.next_elem_idx)].next_elem_idx)].node_id
                        : -1;
                    if (!sc.state_table.containsExactCost(cid, sn1.node_id, sn2_id, sn3_id, el.output_path_id, el.backward_cost)) {
                        continue;
                    }
                }
                if (cid == 0) {
                    sc.char_arena.extractPath(el.output_path_id, raw_pos);
                    if (std::find(examined.begin(), examined.end(), raw_pos) == examined.end()) {
                        examined.push_back(raw_pos);
                        if (split_res.size() < 2 &&
                            std::find(split_res.begin(), split_res.end(), raw_pos) == split_res.end()) {
                            split_res.push_back(raw_pos);
                        } else if (shiftRefined(raw_pos, shifted_pos)) {
                            if (std::find(split_res.begin(), split_res.end(), shifted_pos) == split_res.end()) {
                                split_res.push_back(shifted_pos);
                            }
                        }
                        if (tryCombineFirstTwo()) break;
                    }
                    continue;
                }
                const bool c_eos = (cid == kVirtualEosId);
                const int32_t p_pos = c_eos ? L : node_spos_[cid];
                if (p_pos < 0 || p_pos > L) continue;

                const int32_t sn1_id = (el.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(el.next_elem_idx)].node_id : -1;
                const int32_t sn2_idx = (el.next_elem_idx >= 0) ? sc.pool[static_cast<size_t>(el.next_elem_idx)].next_elem_idx : -1;
                const int32_t sn2_id = (sn2_idx >= 0) ? sc.pool[static_cast<size_t>(sn2_idx)].node_id : -1;
                const int32_t sn3_idx = (sn2_idx >= 0) ? sc.pool[static_cast<size_t>(sn2_idx)].next_elem_idx : -1;
                const int32_t sn3_id = (sn3_idx >= 0) ? sc.pool[static_cast<size_t>(sn3_idx)].node_id : -1;
                const int32_t c_l = c_eos ? 0 : static_cast<int32_t>(node_l_[cid]);
                const int32_t c_cost = c_eos ? 0 : node_cost_[cid];
                const int32_t c_lex = (use_lex && !c_eos) ? node_lex_id_[cid] : -1;
                const int32_t c_flags = c_eos ? kVirtualEosFlags : node_flags_[cid];
                const int32_t split_pid = (!c_eos && node_spos_[cid] > 0 && isIndependentWordNative(node_l_[cid]))
                    ? sc.char_arena.prependOne(static_cast<uint16_t>(node_spos_[cid]), el.output_path_id)
                    : el.output_path_id;

                const int32_t pb0 = beam_pos_offsets_[static_cast<size_t>(p_pos)];
                const int32_t pb1 = beam_pos_offsets_[static_cast<size_t>(p_pos + 1)];
                for (int32_t bi = pb0; bi < pb1; ++bi) {
                    const int32_t pid = beam_nodes_[static_cast<size_t>(bi)];
                    if (node_f_[pid] == INT32_MAX) continue;
                    if (mozc_seg_ != nullptr && mozc_boundary_mode_ != 0) {
                        if (!mozc_seg_->isEdgeAllowed(
                                node_flags_[pid],
                                static_cast<int32_t>(node_r_[pid]),
                                c_flags,
                                c_l,
                                mozc_boundary_mode_)) {
                            continue;
                        }
                    }
                    const int32_t e_cost = conn_->costFast(static_cast<int32_t>(node_r_[pid]), c_l, ccache, kConnCacheMask);
                    const int32_t l_cost = (c_lex >= 0 && node_last_lex_[pid] >= 0)
                        ? lex_->edgeCostFast(node_last_lex_[pid], c_lex, lcache, kLexCacheMask)
                        : 0;
                    if (ngram_rules_ && !ngram_rules_->empty() && pid > 0 && node_tango_off_[pid] < 0) {
                        ensureTangoDecoded(pid);
                    }
                    int32_t ng_cost = 0;
                    if (ngram_rules_ && !ngram_rules_->empty() && !c_eos && pid > 0) {
                        const int32_t rn1 = (sn1_id == kVirtualEosId) ? -1 : sn1_id;
                        const int32_t rn2 = (sn2_id == kVirtualEosId) ? -1 : sn2_id;
                        const int32_t rn3 = (sn3_id == kVirtualEosId) ? -1 : sn3_id;
                        ng_cost = ngram_rules_->score(
                            node_word_class_.data(), node_l_.data(), node_r_.data(), node_flags_.data(),
                            pid, cid, rn1, rn2, rn3
                        );
                    }
                    const int32_t bw_cost = el.backward_cost + e_cost + c_cost + l_cost + ng_cost;
                    if (!sc.state_table.putIfLower(pid, cid, sn1_id, sn2_id, split_pid, bw_cost)) {
                        continue;
                    }
                    const int32_t pr_cost = bw_cost + node_f_[pid];
                    const int32_t nidx = static_cast<int32_t>(sc.pool.size());
                    sc.pool.push_back(AStarElem{
                        pid, pr_cost, bw_cost, e_idx, split_pid,
                        s_ins_seq++, node_spos_[pid], node_len_[pid]
                    });
                    sc.heap.push(nidx, sc.pool);
                }
            }
        }

        if (!out.cancelled) {
            out.unique_split_positions.clear();
            out.unique_split_offsets.clear();
            out.unique_split_offsets.push_back(0);
            for (const auto& pat : split_res) {
                out.unique_split_positions.insert(out.unique_split_positions.end(), pat.begin(), pat.end());
                out.unique_split_offsets.push_back(static_cast<int32_t>(out.unique_split_positions.size()));
            }
        }
    }

    if (collect_chunk_lattice && !out.cancelled && L >= 8 && chunk_top_path.size() >= 2) {
        extractChunkLattice(chunk_top_path, tail_pred_active, out.chunk_lattice);
    }

    out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
}

void NativeConversionSession::extractChunkLattice(
    const std::vector<int32_t>& top_path_nodes,
    bool tail_pred_active,
    SessionChunkLatticeResult& out
) {
    out.valid = false;
    out.tail_pred_active = tail_pred_active;
    const int32_t L = static_cast<int32_t>(input_u16_.size());
    if (L < 8 || top_path_nodes.size() < 2) return;

    auto isBoundaryParticle = [](const uint16_t* s, int32_t len) -> bool {
        if (len == 1) {
            switch (s[0]) {
                case 0x306F: case 0x304C: case 0x3092: case 0x306B: // は が を に
                case 0x3067: case 0x306E: case 0x3068: case 0x3066: // で の と て
                case 0x3078: case 0x3082: case 0x304B: case 0x3084: // へ も か や
                    return true;
                default: return false;
            }
        }
        if (len == 2) {
            const uint32_t k = (static_cast<uint32_t>(s[0]) << 16) | static_cast<uint32_t>(s[1]);
            switch (k) {
                case 0x307E3067u: // まで
                case 0x304B3089u: // から
                case 0x306E3067u: // ので
                case 0x306E306Bu: // のに
                case 0x306B306Fu: // には
                case 0x3067306Fu: // では
                case 0x30783068u: // へと
                case 0x3088308Au: // より
                    return true;
                default: return false;
            }
        }
        if (len == 3) {
            return s[0] == 0x306A && s[1] == 0x304C && s[2] == 0x3089; // ながら
        }
        return false;
    };

    // 1. computeChunkBoundaries (exact match of ChunkLattice.kt:206-267)
    const int32_t max_chunk_len = std::max(4, (L + 2) / 3);
    std::vector<int32_t> cuts;
    cuts.reserve(6);
    cuts.push_back(0);
    int32_t current_start = 0;
    for (int32_t nid : top_path_nodes) {
        const int32_t end_pos = std::min(L, node_spos_[nid] + static_cast<int32_t>(node_len_[nid]));
        if (end_pos <= current_start) continue;
        const int32_t span_len = end_pos - current_start;
        const int32_t remaining = L - end_pos;
        const uint16_t* tptr = nullptr;
        int32_t tlen = 0;
        getTangoSpan(nid, tptr, tlen);
        const bool is_part = (node_len_[nid] == 1 && isBoundaryParticle(tptr, tlen)) ||
            (tlen >= 2 && isBoundaryParticle(tptr, tlen));
        const bool should_split = (remaining >= 2) && ((is_part && span_len >= 3) || span_len >= max_chunk_len);
        if (should_split) {
            cuts.push_back(end_pos);
            current_start = end_pos;
        }
    }
    if (cuts.back() != L) cuts.push_back(L);
    while (static_cast<int32_t>(cuts.size()) - 1 > 3) {
        size_t best_idx = 1;
        int32_t best_comb = INT32_MAX;
        for (size_t i = 1; i + 1 < cuts.size(); ++i) {
            const int32_t comb = cuts[i + 1] - cuts[i - 1];
            if (comb < best_comb) {
                best_comb = comb;
                best_idx = i;
            }
        }
        cuts.erase(cuts.begin() + static_cast<std::ptrdiff_t>(best_idx));
    }
    if (cuts.size() < 3 && top_path_nodes.size() >= 2) {
        const int32_t target_mid = L / 2;
        int32_t best_pos = -1;
        int32_t best_dist = INT32_MAX;
        for (int32_t nid : top_path_nodes) {
            const int32_t end_pos = node_spos_[nid] + static_cast<int32_t>(node_len_[nid]);
            if (end_pos >= 2 && end_pos <= L - 2) {
                const int32_t dist = std::abs(end_pos - target_mid);
                if (dist < best_dist) {
                    best_dist = dist;
                    best_pos = end_pos;
                }
            }
        }
        if (best_pos > 0) {
            cuts = {0, best_pos, L};
        }
    }
    if (cuts.size() < 3) return;

    struct ChunkCandTmp {
        std::u16string surface;
        std::u16string yomi;
        int32_t internal_cost = 0;
        int16_t left_id = 0;
        int16_t right_id = 0;
        int32_t corr_mask = 0;
        int32_t src_mask = 0;
        bool tail_incomplete = false;
        bool is_tail_pred = false;
        std::vector<int32_t> cats;
    };

    struct LocalState {
        int32_t nid = 0;
        int32_t f = 0;
        int32_t g = 0;
        int32_t next_idx = -1;
        uint32_t seq = 0;
    };
    struct LocalHeapItem {
        int32_t total = 0;
        uint32_t seq = 0;
        int32_t pool_idx = 0;
        bool operator>(const LocalHeapItem& o) const {
            return (total != o.total) ? (total > o.total) : (seq > o.seq);
        }
    };

    uint64_t* ccache = local_conn_cache_.data();
    const bool has_cats = !cat_links_.empty();
    const size_t chunk_count = cuts.size() - 1;
    std::vector<std::vector<ChunkCandTmp>> chunks(chunk_count);

    auto selectDiverse = [](const std::vector<ChunkCandTmp>& list, size_t cap) -> std::vector<ChunkCandTmp> {
        if (list.size() <= cap) return list;
        std::vector<ChunkCandTmp> res;
        res.reserve(cap);
        std::unordered_set<std::u16string> seen_yomi;
        std::vector<size_t> overflow;
        const size_t direct_keep = std::min<size_t>(2, cap);
        for (size_t i = 0; i < list.size(); ++i) {
            if (res.size() < direct_keep) {
                res.push_back(list[i]);
                seen_yomi.insert(list[i].yomi);
            } else if (res.size() < cap && seen_yomi.insert(list[i].yomi).second) {
                res.push_back(list[i]);
            } else {
                overflow.push_back(i);
            }
        }
        for (size_t idx : overflow) {
            if (res.size() >= cap) break;
            res.push_back(list[idx]);
        }
        return res;
    };

    for (size_t t = 0; t < chunk_count; ++t) {
        const int32_t span_start = cuts[t];
        const int32_t span_end = cuts[t + 1];
        const int32_t span_len = span_end - span_start;
        if (span_len <= 0) return;
        const bool is_final = (t + 1 == chunk_count);
        const bool allow_tail = is_final && tail_pred_active;

        std::vector<std::vector<int32_t>> local_nodes(static_cast<size_t>(span_len + 1));
        std::unordered_map<int32_t, int32_t> local_f;
        local_f.reserve(64);

        for (int32_t rel_end = 1; rel_end <= span_len; ++rel_end) {
            const int32_t abs_end = span_start + rel_end;
            const int32_t b0 = beam_pos_offsets_[static_cast<size_t>(abs_end)];
            const int32_t b1 = beam_pos_offsets_[static_cast<size_t>(abs_end + 1)];
            auto& valid_list = local_nodes[static_cast<size_t>(rel_end)];
            valid_list.reserve(static_cast<size_t>(b1 - b0));
            for (int32_t bi = b0; bi < b1; ++bi) {
                const int32_t nid = beam_nodes_[static_cast<size_t>(bi)];
                if (nid <= 0 || node_spos_[nid] < span_start) continue;
                const bool is_tail = (node_corr_mask_[nid] & 4) != 0;
                if (is_tail && !allow_tail) continue;
                const int32_t rel_start = node_spos_[nid] - span_start;
                int32_t f_cost = INT32_MAX;
                if (rel_start == 0) {
                    const int32_t bos_add = (span_start == 0)
                        ? conn_->costFast(0, static_cast<int32_t>(node_l_[nid]), ccache, kConnCacheMask)
                        : 0;
                    f_cost = bos_add + node_cost_[nid];
                } else {
                    const auto& prevs = local_nodes[static_cast<size_t>(rel_start)];
                    if (prevs.empty()) continue;
                    int32_t best = INT32_MAX;
                    for (int32_t pid : prevs) {
                        auto it = local_f.find(pid);
                        if (it == local_f.end()) continue;
                        const int32_t c = it->second +
                            conn_->costFast(static_cast<int32_t>(node_r_[pid]), static_cast<int32_t>(node_l_[nid]), ccache, kConnCacheMask) +
                            node_cost_[nid];
                        if (c < best) best = c;
                    }
                    if (best == INT32_MAX) continue;
                    f_cost = best;
                }
                local_f[nid] = f_cost;
                valid_list.push_back(nid);
            }
        }

        const auto& end_nodes = local_nodes[static_cast<size_t>(span_len)];
        if (end_nodes.empty()) return;
        const bool is_final_span = (span_end == L);

        std::vector<LocalState> pool;
        pool.reserve(256);
        std::priority_queue<LocalHeapItem, std::vector<LocalHeapItem>, std::greater<LocalHeapItem>> pq;
        uint32_t seq = 0;
        for (int32_t enid : end_nodes) {
            auto it = local_f.find(enid);
            if (it == local_f.end()) continue;
            const int32_t eos_add = is_final_span
                ? conn_->costFast(static_cast<int32_t>(node_r_[enid]), 0, ccache, kConnCacheMask)
                : 0;
            const int32_t idx = static_cast<int32_t>(pool.size());
            pool.push_back(LocalState{enid, it->second, eos_add, -1, seq});
            pq.push(LocalHeapItem{it->second + eos_add, seq++, idx});
        }

        const size_t target_limit = allow_tail ? 8u : 6u;
        std::vector<ChunkCandTmp> raw_non_pred;
        std::vector<ChunkCandTmp> raw_tail_pred;
        std::unordered_set<std::u16string> seen_surfaces;
        int32_t pops = 0;

        while (!pq.empty() && pops < 72) {
            const LocalHeapItem top = pq.top();
            pq.pop();
            ++pops;
            const LocalState cur = pool[static_cast<size_t>(top.pool_idx)];
            const int32_t nid = cur.nid;
            if (node_spos_[nid] == span_start) {
                ChunkCandTmp cand;
                int32_t prev_nid = -1;
                int32_t last_nid = nid;
                int32_t walk = top.pool_idx;
                while (walk >= 0) {
                    const int32_t wn = pool[static_cast<size_t>(walk)].nid;
                    if (prev_nid >= 0) {
                        cand.internal_cost += conn_->costFast(
                            static_cast<int32_t>(node_r_[prev_nid]),
                            static_cast<int32_t>(node_l_[wn]),
                            ccache, kConnCacheMask
                        );
                    }
                    cand.internal_cost += node_cost_[wn];
                    const uint16_t* tptr = nullptr;
                    int32_t tlen = 0;
                    getTangoSpan(wn, tptr, tlen);
                    cand.surface.append(reinterpret_cast<const char16_t*>(tptr), static_cast<size_t>(tlen));
                    const uint16_t* yptr = node_yomi_in_input_[wn]
                        ? (input_u16_.data() + node_yomi_off_[wn])
                        : (om_yomi_arena_.data() + node_yomi_off_[wn]);
                    cand.yomi.append(reinterpret_cast<const char16_t*>(yptr), static_cast<size_t>(node_yomi_len_[wn]));
                    cand.corr_mask |= node_corr_mask_[wn];
                    const int32_t nsrc = (node_flags_[wn] >> 8) & 0xFF;
                    if ((nsrc & 8) != 0) cand.src_mask |= 1; // LEARNED
                    if ((nsrc & 4) != 0) cand.src_mask |= 2; // USER
                    if (has_cats && static_cast<size_t>(wn) < node_cat_head_.size()) {
                        for (int32_t cl = node_cat_head_[static_cast<size_t>(wn)]; cl >= 0; cl = cat_links_[static_cast<size_t>(cl)].next) {
                            const int32_t cid = static_cast<int32_t>(cat_links_[static_cast<size_t>(cl)].cat_id);
                            if (std::find(cand.cats.begin(), cand.cats.end(), cid) == cand.cats.end()) {
                                cand.cats.push_back(cid);
                            }
                        }
                    }
                    prev_nid = wn;
                    last_nid = wn;
                    walk = pool[static_cast<size_t>(walk)].next_idx;
                }
                cand.left_id = node_l_[nid];
                cand.right_id = node_r_[last_nid];
                cand.is_tail_pred = (cand.corr_mask & 4) != 0;
                const int32_t last_src = (node_flags_[last_nid] >> 8) & 0xFF;
                const int32_t eos_c = conn_->costFast(static_cast<int32_t>(node_r_[last_nid]), 0, ccache, kConnCacheMask);
                cand.tail_incomplete = !cand.is_tail_pred && (
                    (last_src & 2) != 0 ||
                    (node_corr_mask_[last_nid] & (1 | 2)) != 0 ||
                    eos_c >= 1200 ||
                    (node_len_[last_nid] == 1 && eos_c >= 350) ||
                    (node_len_[last_nid] <= 2 && node_base_cost_[last_nid] >= 6500)
                );
                if (seen_surfaces.insert(cand.surface).second) {
                    if (cand.is_tail_pred) raw_tail_pred.push_back(std::move(cand));
                    else raw_non_pred.push_back(std::move(cand));
                }
                bool has_distinct_yomi = false;
                if (raw_non_pred.size() >= 2) {
                    for (size_t k = 1; k < raw_non_pred.size(); ++k) {
                        if (raw_non_pred[k].yomi != raw_non_pred[0].yomi) {
                            has_distinct_yomi = true;
                            break;
                        }
                    }
                }
                const bool done = allow_tail
                    ? (raw_non_pred.size() >= 4u && raw_tail_pred.size() >= 6u)
                    : (raw_non_pred.size() >= target_limit && (has_distinct_yomi || raw_non_pred.size() >= target_limit + 6u));
                if (done) break;
            } else {
                const int32_t rel_start = node_spos_[nid] - span_start;
                const auto& prevs = local_nodes[static_cast<size_t>(rel_start)];
                for (int32_t pid : prevs) {
                    auto it = local_f.find(pid);
                    if (it == local_f.end()) continue;
                    const int32_t step = conn_->costFast(
                        static_cast<int32_t>(node_r_[pid]),
                        static_cast<int32_t>(node_l_[nid]),
                        ccache, kConnCacheMask
                    ) + node_cost_[nid];
                    const int32_t new_g = cur.g + step;
                    const int32_t nidx = static_cast<int32_t>(pool.size());
                    pool.push_back(LocalState{pid, it->second, new_g, top.pool_idx, seq});
                    pq.push(LocalHeapItem{it->second + new_g, seq++, nidx});
                }
            }
        }

        if (!allow_tail) {
            chunks[t] = selectDiverse(raw_non_pred, target_limit);
        } else {
            const size_t tail_cap = std::min<size_t>(5u, target_limit - 2u);
            const size_t non_pred_cap = !raw_tail_pred.empty()
                ? std::min<size_t>(3u, target_limit - std::min(tail_cap, raw_tail_pred.size()))
                : target_limit;
            auto merged = selectDiverse(raw_non_pred, non_pred_cap);
            auto tails = selectDiverse(raw_tail_pred, target_limit - merged.size());
            merged.insert(merged.end(), std::make_move_iterator(tails.begin()), std::make_move_iterator(tails.end()));
            if (merged.size() < target_limit) {
                std::unordered_set<std::u16string> existing;
                for (const auto& c : merged) existing.insert(c.surface);
                for (const auto& c : raw_non_pred) {
                    if (merged.size() >= target_limit) break;
                    if (existing.insert(c.surface).second) merged.push_back(c);
                }
            }
            chunks[t] = std::move(merged);
        }
        if (chunks[t].empty()) return;
    }

    int32_t ambiguous_chunks = 0;
    for (const auto& ch : chunks) {
        if (ch.size() > 1) ++ambiguous_chunks;
    }
    if (ambiguous_chunks < 2) return;

    out.valid = true;
    out.chunk_cand_offsets.push_back(0);
    out.surface_offsets.push_back(0);
    out.yomi_offsets.push_back(0);
    if (has_cats) out.cand_cat_offsets.push_back(0);
    int32_t total_cands = 0;
    for (const auto& ch : chunks) {
        for (const auto& c : ch) {
            out.surface_u16.insert(
                out.surface_u16.end(),
                reinterpret_cast<const uint16_t*>(c.surface.data()),
                reinterpret_cast<const uint16_t*>(c.surface.data()) + c.surface.size()
            );
            out.surface_offsets.push_back(static_cast<int32_t>(out.surface_u16.size()));
            out.yomi_u16.insert(
                out.yomi_u16.end(),
                reinterpret_cast<const uint16_t*>(c.yomi.data()),
                reinterpret_cast<const uint16_t*>(c.yomi.data()) + c.yomi.size()
            );
            out.yomi_offsets.push_back(static_cast<int32_t>(out.yomi_u16.size()));
            out.cand_meta.push_back(c.internal_cost);
            out.cand_meta.push_back((static_cast<int32_t>(c.left_id) << 16) | (static_cast<int32_t>(c.right_id) & 0xFFFF));
            out.cand_meta.push_back(c.corr_mask);
            out.cand_meta.push_back(c.src_mask);
            out.cand_meta.push_back((c.tail_incomplete ? 1 : 0) | (c.is_tail_pred ? 2 : 0));
            if (has_cats) {
                out.cand_cat_ids.insert(out.cand_cat_ids.end(), c.cats.begin(), c.cats.end());
                out.cand_cat_offsets.push_back(static_cast<int32_t>(out.cand_cat_ids.size()));
            }
            ++total_cands;
        }
        out.chunk_cand_offsets.push_back(total_cands);
    }
}

size_t NativeConversionSession::residentMemoryBytes() const {
    size_t bytes = 0;
    bytes += input_u16_.capacity() * 2;
    bytes += node_l_.capacity() * (2 + 2 + 2 + 4 * 9 + 2 + 4 + 2 + 1);
    bytes += node_cat_head_.capacity() * 4 + cat_links_.capacity() * sizeof(CatLink) + cat_links_checkpoints_.capacity() * 4;
    bytes += tango_arena_.capacity() * 2 + om_yomi_arena_.capacity() * 2;
    bytes += pos_node_offsets_.capacity() * 4 + beam_pos_offsets_.capacity() * 4 + beam_nodes_.capacity() * 4;
    bytes += exact_frontier_pool_.capacity() * sizeof(ExactFrontier) + exact_frontier_offsets_.capacity() * 4;
    bytes += om_frontier_pool_.capacity() * sizeof(OmFrontier) + om_frontier_offsets_.capacity() * 4;
    bytes += dedup_stamps_.capacity() * 4 + dedup_entries_.capacity() * sizeof(DedupEntry);
    bytes += local_conn_cache_.capacity() * 8 + local_lex_cache_.capacity() * 8;
    bytes += last_typo_offsets_.capacity() * 4 + last_typo_ch_.capacity() * 2 + last_typo_packed_.capacity() * 4;
    bytes += typo_search_out_.found_at_start.capacity() +
             typo_search_out_.nodes.capacity() * sizeof(SystemGraphNodeRecord) +
             typo_search_out_.utf16_buf.capacity() * 2;
    bytes += typo_bucket_offsets_.capacity() * 4 + typo_bucket_indices_.capacity() * 4;
    bytes += ext_bucket_offsets_.capacity() * 4 + ext_bucket_indices_.capacity() * 4;
    if (astar_) {
        bytes += astar_->char_arena.memoryBytes() + astar_->state_table.memoryBytes() +
                 astar_->heap.memoryBytes() + astar_->pool.capacity() * sizeof(AStarElem);
    }
    return bytes;
}

} // namespace converter_native
