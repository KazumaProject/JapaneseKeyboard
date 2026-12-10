#include "session_native.h"

#include <algorithm>
#include <chrono>
#include <climits>
#include <cstring>
#include <fstream>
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

    bool containsDigit(int32_t path_id) const {
        return contains_digit_[static_cast<size_t>(path_id)] != 0;
    }

    void shrinkIfOversized() {
        if (characters_.capacity() > 16384u) {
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

    const int32_t keep_beam = beam_pos_offsets_[static_cast<size_t>(new_len + 1)];
    beam_pos_offsets_.resize(static_cast<size_t>(new_len + 2));
    beam_nodes_.resize(static_cast<size_t>(keep_beam));

    const int32_t keep_tango = tango_arena_checkpoints_[static_cast<size_t>(new_len)];
    tango_arena_.resize(static_cast<size_t>(keep_tango));
    tango_arena_checkpoints_.resize(static_cast<size_t>(new_len + 1));
    // Invalidate any surviving node whose surface was lazily decoded after checkpoint `new_len`
    for (int32_t i = 0; i < keep_nodes; ++i) {
        if (node_tango_off_[static_cast<size_t>(i)] >= keep_tango) {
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
    bool is_omission
) {
    const bool use_lex = (lex_ != nullptr && lex_->isReady() && vocab_ != nullptr && vocab_->isReady());

    // Compute dedup key: for non-omission exact system tokens, (token_nid, l, r, yomi_len)
    // uniquely determines (tango, l, r) when token_nid >= 0 (because tango LOUDS node_id is canonical!).
    // For -2/-1 or omission, hash actual tango chars.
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

    if (use_lex || is_omission) {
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
                    ce.word_class = static_cast<uint8_t>(cached_wc);
                    ce.len = static_cast<uint16_t>(tlen);
                    std::memcpy(ce.chars, tptr, static_cast<size_t>(tlen) * 2u);
                }
            }
            dedup_key = (static_cast<uint64_t>(token_nid) << 32) |
                        (static_cast<uint64_t>(static_cast<uint16_t>(l)) << 16) |
                        static_cast<uint64_t>(static_cast<uint16_t>(r));
        } else if (token_nid == -2 || token_nid == -3) {
            tptr = yptr;
            tlen = yomi_len;
            uint64_t th = NativeLexicalVocab::fnv1a64Utf16(tptr, tlen);
            dedup_key = th ^ (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
        } else {
            tango_tmp_.resize(static_cast<size_t>(yomi_len));
            for (int32_t k = 0; k < yomi_len; ++k) tango_tmp_[static_cast<size_t>(k)] = hiraToKataChar(yptr[k]);
            tptr = tango_tmp_.data();
            tlen = yomi_len;
            uint64_t th = NativeLexicalVocab::fnv1a64Utf16(tptr, tlen);
            dedup_key = th ^ (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
        }
    } else {
        // Lazy path: ZERO tangoGetLetter calls during graph build!
        if (token_nid >= 0) {
            dedup_key = (static_cast<uint64_t>(token_nid) << 32) |
                        (static_cast<uint64_t>(static_cast<uint16_t>(l)) << 16) |
                        static_cast<uint64_t>(static_cast<uint16_t>(r));
        } else {
            uint64_t yh = NativeLexicalVocab::fnv1a64Utf16(yptr, yomi_len);
            dedup_key = yh ^ (static_cast<uint64_t>(token_nid & 3) << 62) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(l)) * 0x9E3779B97F4A7C15ULL) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(r)) * 0xBF58476D1CE4E5B9ULL);
        }
    }

    // Check open-addressed dedup table for this position
    if (static_cast<size_t>(dedup_count_ + 1) * 10u >= dedup_stamps_.size() * 6u) {
        growDedupTable();
    }
    const uint32_t mask = static_cast<uint32_t>(dedup_stamps_.size() - 1u);
    uint32_t slot = static_cast<uint32_t>(dedup_key ^ (dedup_key >> 32)) & mask;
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
                    if (is_omission) node_corr_mask_[existing] |= 1;
                }
                return existing;
            }
        }
        slot = (slot + 1u) & mask;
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
    node_corr_mask_.push_back(is_omission ? 1 : 0);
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

    dedup_stamps_[slot] = dedup_gen_;
    dedup_entries_[slot] = {dedup_key, nid};
    ++dedup_count_;
    return nid;
}

void NativeConversionSession::appendChar(uint16_t ch, int64_t* out_search_ns, int64_t* out_fwd_ns) {
    const auto t0 = Clock::now();
    clearEphemeralTailIfPresent();
    clearSuffixPenaltyIfApplied();
    const int32_t cidx = static_cast<int32_t>(input_u16_.size());
    input_u16_.push_back(ch);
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

    // 1. Advance Exact LOUDS frontiers (O(1) active frontiers!)
    const int32_t ef_begin = exact_frontier_offsets_[static_cast<size_t>(pos - 1)];
    const int32_t ef_end = exact_frontier_offsets_[static_cast<size_t>(pos)];

    auto emitExactTerm = [&](int32_t s_pos, int32_t node_index) {
        if (!dict_->yomi_is_leaf.getBit(node_index)) return;
        if (s_pos == cidx) found_at_cidx = true;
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
                wc, tnid, s_pos, ylen, true, false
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

    // 2. Advance Omission LOUDS frontiers (if enabled)
    if (enable_omission_) {
        const int32_t of_begin = om_frontier_offsets_[static_cast<size_t>(pos - 1)];
        const int32_t of_end = om_frontier_offsets_[static_cast<size_t>(pos)];
        uint16_t vars[3];
        const int32_t vcount = omissionCharVariations(ch, vars);

        auto emitOmissionTerm = [&](const OmFrontier& of) {
            if (!of.omitted || !dict_->yomi_is_leaf.getBit(of.node_index)) return;
            if (of.s_pos == cidx) found_at_cidx = true;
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
                    wc, tnid, of.yomi_off, of.yomi_len, false, true
                );
            }
        };

        for (int32_t fi = of_begin; fi < of_end; ++fi) {
            const OmFrontier of = om_frontier_pool_[static_cast<size_t>(fi)];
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
        // New omission start at s_pos = cidx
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
        om_frontier_offsets_.push_back(static_cast<int32_t>(om_frontier_pool_.size()));
    } else {
        om_frontier_offsets_.push_back(static_cast<int32_t>(om_frontier_pool_.size()));
    }

    // 3. Unknown 1-char fallback if no 1-char dictionary entry matched at cidx
    if (!found_at_cidx) {
        addNodeAtPos(pos, cidx, 1, 0, 0, 10000, -3, cidx, 1, true, false);
    }

    pos_node_offsets_.push_back(static_cast<int32_t>(node_l_.size()));
    tango_arena_checkpoints_.push_back(static_cast<int32_t>(tango_arena_.size()));
    om_yomi_checkpoints_.push_back(static_cast<int32_t>(om_yomi_arena_.size()));

    const auto t1 = Clock::now();
    if (out_search_ns) *out_search_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count();

    // 4. Incremental Forward DP for position `pos` ONLY!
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
    int32_t common = 0;
    const int32_t cur_len = static_cast<int32_t>(input_u16_.size());
    const int32_t min_len = std::min(cur_len, len);
    while (common < min_len && input_u16_[static_cast<size_t>(common)] == utf16[common]) {
        ++common;
    }
    if (common < cur_len) {
        truncateTo(common);
    }
    int64_t s_sum = 0, f_sum = 0;
    for (int32_t i = common; i < len; ++i) {
        int64_t s_ns = 0, f_ns = 0;
        appendChar(utf16[i], &s_ns, &f_ns);
        s_sum += s_ns;
        f_sum += f_ns;
    }
    if (out_search_ns) *out_search_ns = s_sum;
    if (out_fwd_ns) *out_fwd_ns = f_sum;
}

void NativeConversionSession::runForwardDpAtPosition(int32_t pos) {
    const int32_t n_start = pos_node_offsets_[static_cast<size_t>(pos)];
    const int32_t n_end = pos_node_offsets_[static_cast<size_t>(pos + 1)];
    const int32_t n_count = n_end - n_start;
    const bool use_lex = (lex_ != nullptr && lex_->isReady());
    uint64_t* ccache = local_conn_cache_.data();
    uint64_t* lcache = local_lex_cache_.data();

    for (int32_t nid = n_start; nid < n_end; ++nid) {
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
        const int32_t reg_count = ephemeral_tail_node_start_ - n_start;
        beam_sort_tmp_.resize(static_cast<size_t>(reg_count));
        for (int32_t k = 0; k < reg_count; ++k) beam_sort_tmp_[static_cast<size_t>(k)] = n_start + k;
        const int32_t reg_keep = std::min(reg_count, beam_width_);
        if (reg_keep < reg_count) {
            std::nth_element(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + reg_keep, beam_sort_tmp_.end(), cmp);
        }
        std::sort(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + reg_keep, cmp);
        for (int32_t k = 0; k < reg_keep; ++k) beam_nodes_.push_back(beam_sort_tmp_[static_cast<size_t>(k)]);

        const int32_t tail_count = n_end - ephemeral_tail_node_start_;
        beam_sort_tmp_.resize(static_cast<size_t>(tail_count));
        for (int32_t k = 0; k < tail_count; ++k) beam_sort_tmp_[static_cast<size_t>(k)] = ephemeral_tail_node_start_ + k;
        const int32_t tail_keep = std::min(tail_count, std::min(beam_width_, 12));
        if (tail_keep < tail_count) {
            std::nth_element(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + tail_keep, beam_sort_tmp_.end(), cmp);
        }
        std::sort(beam_sort_tmp_.begin(), beam_sort_tmp_.begin() + tail_keep, cmp);
        for (int32_t k = 0; k < tail_keep; ++k) beam_nodes_.push_back(beam_sort_tmp_[static_cast<size_t>(k)]);
    } else if (n_count <= beam_width_) {
        const size_t base_idx = beam_nodes_.size();
        for (int32_t nid = n_start; nid < n_end; ++nid) {
            beam_nodes_.push_back(nid);
        }
        // Tiny insertion sort (n_count <= 20)
        for (int32_t i = 1; i < n_count; ++i) {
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
        beam_sort_tmp_.resize(static_cast<size_t>(n_count));
        for (int32_t k = 0; k < n_count; ++k) beam_sort_tmp_[static_cast<size_t>(k)] = n_start + k;
        auto cmp = [&](int32_t a, int32_t b) {
            const int32_t fa = node_f_[a];
            const int32_t fb = node_f_[b];
            return (fa != fb) ? (fa < fb) : (a < b);
        };
        std::partial_sort(
            beam_sort_tmp_.begin(),
            beam_sort_tmp_.begin() + beam_width_,
            beam_sort_tmp_.end(),
            cmp
        );
        for (int32_t k = 0; k < beam_width_; ++k) {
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

    // Fast incremental UTF-8 assembly: reuse frozen_prefix_utf8_ and only encode tail!
    backtrack_tmp_.clear();
    int32_t cur = best_prev;
    bool hit_frozen = false;
    bool tail_has_rule_node = false;
    while (cur > 0) {
        if (cur == frozen_prefix_nid_) { hit_frozen = true; break; }
        if (node_word_class_[cur] != 0) tail_has_rule_node = true;
        backtrack_tmp_.push_back(cur);
        cur = node_prev_[cur];
    }
    if (tail_has_rule_node && ngram_rules_ && !ngram_rules_->empty()) {
        // Rare (~0.5% of inputs): an N-gram rule trigger word appeared on the 1-best path;
        // run tiny windowed K=1 A* so 3/4/5-gram rules remain 100% exact!
        solveKBest(1, 12, out);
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

            int32_t output_path_id = elem.output_path_id;
            if (prev_id != stop_nid) {
                const uint16_t* ptr = nullptr;
                int32_t len = 0;
                getTangoSpan(prev_id, ptr, len);
                output_path_id = sc.char_arena.prepend(ptr, len, elem.output_path_id);
            }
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

    backtrack_tmp_.clear();
    int32_t cur = best_prev;
    bool hit_frozen = false;
    bool tail_has_rule_node = false;
    while (cur > 0) {
        if (cur == frozen_prefix_nid_) { hit_frozen = true; break; }
        if (node_word_class_[cur] != 0) tail_has_rule_node = true;
        backtrack_tmp_.push_back(cur);
        cur = node_prev_[cur];
    }
    if (tail_has_rule_node && ngram_rules_ && !ngram_rules_->empty()) {
        solveKBestUtf16(1, 12, out);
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

            int32_t output_path_id = elem.output_path_id;
            if (prev_id != stop_nid) {
                const uint16_t* ptr = nullptr;
                int32_t len = 0;
                getTangoSpan(prev_id, ptr, len);
                output_path_id = sc.char_arena.prepend(ptr, len, elem.output_path_id);
            }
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

    tango_arena_.resize(static_cast<size_t>(ephemeral_tail_tango_start_));
    om_yomi_arena_.resize(static_cast<size_t>(ephemeral_tail_yomi_start_));
    for (int32_t i = 0; i < keep_nodes; ++i) {
        if (node_tango_off_[static_cast<size_t>(i)] >= ephemeral_tail_tango_start_) {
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
    if (astar_->pool.capacity() > 8192u) {
        astar_->pool.clear();
        astar_->pool.shrink_to_fit();
        astar_->pool.reserve(2048u);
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

    const bool use_lex = (lex_ != nullptr && lex_->isReady() && vocab_ != nullptr && vocab_->isReady());
    const bool keep_all = ephemeral || (mozc_seg_ != nullptr && mozc_seg_->isReady());
    bool added_any = false;
    for (int32_t i = 0; i < count; ++i) {
        const uint16_t* tptr = tango_u16 + tango_offsets[i];
        const int32_t tlen = tango_lens[i];
        const uint16_t* yptr = yomi_u16 + yomi_offsets[i];
        const int32_t ylen = yomi_lens[i];

        uint64_t dedup_key = 0;
        uint32_t slot = 0;
        if (!keep_all) {
            uint64_t th = NativeLexicalVocab::fnv1a64Utf16(tptr, tlen);
            dedup_key = th ^ (static_cast<uint64_t>(static_cast<uint16_t>(l[i])) * 0x9E3779B97F4A7C15ULL) ^
                        (static_cast<uint64_t>(static_cast<uint16_t>(r[i])) * 0xBF58476D1CE4E5B9ULL);

            if (static_cast<size_t>(dedup_count_ + 1) * 10u >= dedup_stamps_.size() * 6u) {
                growDedupTable();
            }
            const uint32_t mask = static_cast<uint32_t>(dedup_stamps_.size() - 1u);
            slot = static_cast<uint32_t>(dedup_key ^ (dedup_key >> 32)) & mask;
            bool merged = false;
            while (dedup_stamps_[slot] == dedup_gen_) {
                if (dedup_entries_[slot].key == dedup_key) {
                    const int32_t ex = dedup_entries_[slot].node_id;
                    if (node_l_[ex] == l[i] && node_r_[ex] == r[i]) {
                        if (base_cost[i] < node_base_cost_[ex]) {
                            const int32_t nt = (flags[i] >> 16) & 7;
                            const int32_t pref = (nt == NativeMozcSegmenter::kNodeTypeNor && s_pos[i] == 0 && mozc_seg_ && mozc_seg_->isReady())
                                ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l[i]))
                                : 0;
                            node_base_cost_[ex] = base_cost[i];
                            node_cost_[ex] = base_cost[i] + pref;
                            node_f_[ex] = base_cost[i] + pref;
                            node_corr_mask_[ex] = correction_mask[i];
                            node_flags_[ex] = (node_flags_[ex] & ~0x003FFF00) | (flags[i] & 0x003FFF00);
                            added_any = true;
                        }
                        merged = true;
                        break;
                    }
                }
                slot = (slot + 1u) & mask;
            }
            if (merged) continue;
        }

        const int32_t toff = static_cast<int32_t>(tango_arena_.size());
        tango_arena_.insert(tango_arena_.end(), tptr, tptr + tlen);
        const int32_t yoff = static_cast<int32_t>(om_yomi_arena_.size());
        om_yomi_arena_.insert(om_yomi_arena_.end(), yptr, yptr + ylen);

        int32_t lex_id = -1;
        int32_t nflags = flags[i];
        if ((correction_mask[i] & 4) != 0) nflags |= kFlagTailPred;
        if (use_lex) {
            lex_id = vocab_->lookupId(tptr, tlen);
            if (lex_id < 0 && vocab_->isBridge(tptr, tlen)) nflags |= kFlagIsBridge;
        }
        int32_t wc = ngram_rules_ ? ngram_rules_->wordClass(tptr, tlen) : 0;

        const int32_t nt = (nflags >> 16) & 7;
        const int32_t pref = (nt == NativeMozcSegmenter::kNodeTypeNor && s_pos[i] == 0 && mozc_seg_ && mozc_seg_->isReady())
            ? mozc_seg_->prefixPenalty(static_cast<int32_t>(l[i]))
            : 0;
        const int32_t adj = base_cost[i] + pref;

        const int32_t nid = static_cast<int32_t>(node_l_.size());
        node_l_.push_back(l[i]);
        node_r_.push_back(r[i]);
        node_len_.push_back(len[i]);
        node_base_cost_.push_back(base_cost[i]);
        node_cost_.push_back(adj);
        node_corr_mask_.push_back(correction_mask[i]);
        node_f_.push_back(adj);
        node_prev_.push_back(-1);
        node_spos_.push_back(s_pos[i]);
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

        if (!keep_all) {
            dedup_stamps_[slot] = dedup_gen_;
            dedup_entries_[slot] = {dedup_key, nid};
            ++dedup_count_;
        }
        added_any = true;
    }

    if (added_any) {
        pos_node_offsets_[static_cast<size_t>(L + 1)] = static_cast<int32_t>(node_l_.size());
        tango_arena_checkpoints_[static_cast<size_t>(L)] = static_cast<int32_t>(tango_arena_.size());
        om_yomi_checkpoints_[static_cast<size_t>(L)] = static_cast<int32_t>(om_yomi_arena_.size());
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
    int32_t sys_ngram_return_limit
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
                if (eos_c >= 4500 ||
                    (node_len_[tn] == 1 && eos_c >= 3000) ||
                    (node_len_[tn] <= 2 && node_base_cost_[tn] >= 9000)) {
                    tail_inc = 1;
                }
            }
        }
        out.tail_incomplete.push_back(tail_inc);
        out.sys_ngram_matched.push_back(sys_hit);
    };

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
        bool has_rule_node = false;
        while (cur > 0) {
            if (node_word_class_[cur] != 0) has_rule_node = true;
            backtrack_tmp_.push_back(cur);
            cur = node_prev_[cur];
        }
        if (!has_rule_node || !ngram_rules_ || ngram_rules_->empty()) {
            std::reverse(backtrack_tmp_.begin(), backtrack_tmp_.end());
            emitPathNodes(backtrack_tmp_, eos_cost, 0);
            out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
            return;
        }
        // Rare (~0.5%): N-gram rule trigger word present -> fall through to exact K=1 A*
        n_best = 1;
        confluence_window_chars = 12;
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
    sc.char_arena.reset();
    sc.state_table.clear();
    sc.heap.clear();
    sc.pool.clear();
    sc.found_path_ids.clear();

    const bool use_lex = (lex_ != nullptr && lex_->isReady());
    uint64_t* ccache = local_conn_cache_.data();
    uint64_t* lcache = local_lex_cache_.data();
    constexpr int32_t kVirtualEosId = -100;
    constexpr int32_t kVirtualEosFlags = (1 << 1) | (NativeMozcSegmenter::kNodeTypeEos << 16);

    uint32_t ins_seq = 0;
    sc.pool.push_back(AStarElem{kVirtualEosId, 0, 0, -1, 0, ins_seq++, L + 1, 0});
    sc.heap.push(0, sc.pool);

    const bool tail_pred_active = (ephemeral_tail_len_ == L && tail_pred_requested_n > 0);
    const bool sys_ngram_active = (sys_ngram_ != nullptr && !sys_ngram_->empty() && sys_ngram_return_limit > 0);
    int32_t pending_count = 0;
    int32_t sys_hit_count = 0;
    if (sys_ngram_active) {
        const size_t need_buf = static_cast<size_t>(sys_ngram_->maxKeyBytes());
        if (sc.sys_query_buf.size() < need_buf) sc.sys_query_buf.resize(need_buf);
        if (sc.sys_record_buf.size() < need_buf) sc.sys_record_buf.resize(need_buf);
        sc.sys_pair_cache.clear();
        if (static_cast<int32_t>(sc.pending_paths.size()) < n_best) {
            sc.pending_paths.resize(static_cast<size_t>(n_best));
        }
    }

    auto matchPathSystemNgram = [&](const std::vector<int32_t>& path_nodes) -> bool {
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
            return true;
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

    const int32_t min_required_non_pred = tail_pred_active ? std::min(tail_pred_requested_n, 3) : 0;
    const int32_t max_tail_pred_kept = tail_pred_active ? std::max(tail_pred_requested_n, 6) : 0;
    const int32_t max_tail_pred_pops = tail_pred_active ? 24 : 0;
    int32_t non_pred_count = 0;
    int32_t tail_pred_count = 0;
    int32_t distinct_bos_paths = 0;

    uint32_t pop_counter = 0;
    while (!sc.heap.empty()) {
        // Lock-free cooperative cancellation every 64 pops (never corrupts resident lattice!)
        if ((++pop_counter & 63u) == 0u && expected_rev != 0ull) {
            if (cancel_revision_.load(std::memory_order_relaxed) != expected_rev) {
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
                    if (sys_ngram_active) {
                        if (pending_count >= static_cast<int32_t>(sc.pending_paths.size())) {
                            sc.pending_paths.resize(static_cast<size_t>(pending_count + 16));
                        }
                        auto& slot = sc.pending_paths[static_cast<size_t>(pending_count++)];
                        slot.nodes = sc.path_tmp;
                        slot.cost = elem.priority_cost;
                        slot.sys_hit = matchPathSystemNgram(slot.nodes) ? 1 : 0;
                        if (slot.sys_hit) ++sys_hit_count;
                    } else {
                        emitPathNodes(sc.path_tmp, elem.priority_cost, 0);
                    }
                    if (is_tail_pred) ++tail_pred_count;
                    else ++non_pred_count;
                }
                const int32_t kept_total = sys_ngram_active ? pending_count : static_cast<int32_t>(out.costs.size());
                const bool tail_quota_ok = !tail_pred_active ||
                    non_pred_count >= min_required_non_pred ||
                    distinct_bos_paths >= max_tail_pred_pops;
                const bool can_early_exit_sys_ngram =
                    !collect_splits &&
                    !tail_pred_active &&
                    sys_ngram_active &&
                    !use_lex &&
                    (!ngram_rules_ || ngram_rules_->empty()) &&
                    sys_hit_count >= sys_ngram_return_limit;
                if (can_early_exit_sys_ngram ||
                    (kept_total >= n_best && tail_quota_ok) ||
                    (tail_pred_active && distinct_bos_paths >= max_tail_pred_pops)) {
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

            int32_t output_path_id = elem.output_path_id;
            if (prev_id != stop_nid) {
                const uint16_t* ptr = nullptr;
                int32_t len = 0;
                getTangoSpan(prev_id, ptr, len);
                output_path_id = sc.char_arena.prepend(ptr, len, elem.output_path_id);
            }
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

    if (sys_ngram_active && !out.cancelled && pending_count > 0) {
        if (collect_splits) {
            // Preserve exact pre-sort cost-order collection of up to 4 unique bunsetsu split patterns.
            std::vector<int32_t> tmp_splits;
            int32_t unique_count = 0;
            for (int32_t i = 0; i < pending_count && unique_count < 4; ++i) {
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
        if (sys_hit_count > 0) {
            std::stable_sort(sc.pending_order.begin(), sc.pending_order.end(), [&](int32_t a, int32_t b) {
                const auto& pa = sc.pending_paths[static_cast<size_t>(a)];
                const auto& pb = sc.pending_paths[static_cast<size_t>(b)];
                if (pa.sys_hit != pb.sys_hit) return pa.sys_hit > pb.sys_hit;
                return pa.cost < pb.cost;
            });
        }
        const int32_t emit_n = std::min(pending_count, sys_ngram_return_limit);
        for (int32_t i = 0; i < emit_n; ++i) {
            const auto& p = sc.pending_paths[static_cast<size_t>(sc.pending_order[static_cast<size_t>(i)])];
            emitPathNodes(p.nodes, p.cost, p.sys_hit);
        }
    }

    shrinkAStarIfOversized();
    out.solve_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - t0).count();
}

size_t NativeConversionSession::residentMemoryBytes() const {
    size_t bytes = 0;
    bytes += input_u16_.capacity() * 2;
    bytes += node_l_.capacity() * (2 + 2 + 2 + 4 * 9 + 2 + 4 + 2 + 1);
    bytes += tango_arena_.capacity() * 2 + om_yomi_arena_.capacity() * 2;
    bytes += pos_node_offsets_.capacity() * 4 + beam_pos_offsets_.capacity() * 4 + beam_nodes_.capacity() * 4;
    bytes += exact_frontier_pool_.capacity() * sizeof(ExactFrontier) + exact_frontier_offsets_.capacity() * 4;
    bytes += om_frontier_pool_.capacity() * sizeof(OmFrontier) + om_frontier_offsets_.capacity() * 4;
    bytes += dedup_stamps_.capacity() * 4 + dedup_entries_.capacity() * sizeof(DedupEntry);
    bytes += local_conn_cache_.capacity() * 8 + local_lex_cache_.capacity() * 8;
    if (astar_) {
        bytes += astar_->char_arena.memoryBytes() + astar_->state_table.memoryBytes() +
                 astar_->heap.memoryBytes() + astar_->pool.capacity() * sizeof(AStarElem);
    }
    return bytes;
}

} // namespace converter_native
