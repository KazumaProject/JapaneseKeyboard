#include "bundle_native.h"

#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <climits>
#include <cmath>
#include <cstring>
#include <limits>
#include <mutex>
#include <unordered_map>

namespace converter_native {

// ============================================================================
// NativeKds2Bundle
// ============================================================================

NativeKds2Bundle::NativeKds2Bundle()
    : instance_id_(nextNativeInstanceId()) {}

NativeKds2Bundle::~NativeKds2Bundle() {
    releaseMmap();
}

void NativeKds2Bundle::releaseMmap() {
    if (mmap_addr_ != nullptr && mmap_len_ > 0) {
        munmap(mmap_addr_, mmap_len_);
    }
    mmap_addr_ = nullptr;
    mmap_len_ = 0;
    shared_left_bytes_ = nullptr;
    shared_right_bytes_ = nullptr;
    shared_pos_count_ = 0;
    for (int32_t k = 0; k < kNumCompactDictKinds; ++k) {
        has_mapped_[k] = false;
    }
}

bool NativeKds2Bundle::loadFromMappedFd(
    int fd,
    int64_t offset,
    int64_t length,
    const int16_t* override_left_ids,
    const int16_t* override_right_ids,
    size_t override_pos_count
) {
    releaseMmap();
    if (fd < 0 || offset < 0 || length < 24) return false;
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size < 0) return false;
    const uint64_t file_sz = static_cast<uint64_t>(st.st_size);
    const uint64_t off_u64 = static_cast<uint64_t>(offset);
    const uint64_t len_u64 = static_cast<uint64_t>(length);
    if (off_u64 > file_sz || len_u64 > file_sz - off_u64) return false;

    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) page_size = 4096;
    const int64_t aligned_off = offset & ~(static_cast<int64_t>(page_size) - 1);
    if (static_cast<uint64_t>(aligned_off) > static_cast<uint64_t>(std::numeric_limits<off_t>::max())) return false;
    const uint64_t delta_u64 = static_cast<uint64_t>(offset - aligned_off);
    if (len_u64 > static_cast<uint64_t>(SIZE_MAX) - delta_u64) return false;
    const size_t delta = static_cast<size_t>(delta_u64);
    const size_t map_len = static_cast<size_t>(len_u64 + delta_u64);

    void* addr = mmap(nullptr, map_len, PROT_READ, MAP_SHARED, fd, static_cast<off_t>(aligned_off));
    if (addr == MAP_FAILED) return false;
    madvise(addr, map_len, MADV_RANDOM);
    mmap_addr_ = addr;
    mmap_len_ = map_len;

    const uint8_t* data = static_cast<const uint8_t*>(addr) + delta;
    const size_t total_len = static_cast<size_t>(len_u64);
    if (data[0] != 'K' || data[1] != 'D' || data[2] != 'S' || data[3] != '2') {
        releaseMmap();
        return false;
    }
    const int32_t version = detail::loadI32(data, 1);
    const int32_t dict_count = detail::loadI32(data, 2);
    const int32_t pos_count = detail::loadI32(data, 3);
    const int32_t pos_left_off = detail::loadI32(data, 4);
    const int32_t pos_right_off = detail::loadI32(data, 5);
    if (version != 4 || dict_count <= 0 || pos_count <= 0) {
        releaseMmap();
        return false;
    }
    const uint64_t pos_bytes64 = static_cast<uint64_t>(pos_count) * sizeof(int16_t);
    if (pos_left_off < 0 || static_cast<uint64_t>(pos_left_off) + pos_bytes64 > static_cast<uint64_t>(total_len) ||
        pos_right_off < 0 || static_cast<uint64_t>(pos_right_off) + pos_bytes64 > static_cast<uint64_t>(total_len)) {
        releaseMmap();
        return false;
    }
    const uint64_t dir_end64 = 24ULL + static_cast<uint64_t>(dict_count) * 16ULL;
    if (dir_end64 > static_cast<uint64_t>(total_len)) {
        releaseMmap();
        return false;
    }

    shared_left_bytes_ = data + static_cast<size_t>(pos_left_off);
    shared_right_bytes_ = data + static_cast<size_t>(pos_right_off);
    shared_pos_count_ = static_cast<size_t>(pos_count);

    for (int32_t i = 0; i < dict_count; ++i) {
        const uint8_t* entry = data + 24u + static_cast<size_t>(i) * 16u;
        const int32_t kind = detail::loadI32(entry, 0);
        const int32_t sec_flags = detail::loadI32(entry, 1);
        const int32_t off = detail::loadI32(entry, 2);
        const int32_t len = detail::loadI32(entry, 3);
        if (kind < 0 || kind >= kNumCompactDictKinds) continue;
        if (off < 0 || len <= 0 ||
            static_cast<uint64_t>(off) + static_cast<uint64_t>(len) > static_cast<uint64_t>(total_len)) {
            releaseMmap();
            return false;
        }
        if (!mapped_sections_[kind].parseSectionBuffer(
                data + static_cast<size_t>(off),
                static_cast<size_t>(len),
                sec_flags,
                shared_left_bytes_,
                shared_right_bytes_,
                shared_pos_count_,
                override_left_ids,
                override_right_ids,
                override_pos_count)) {
            releaseMmap();
            return false;
        }
        mapped_sections_[kind].finalizeIndex();
        has_mapped_[kind] = true;
    }

    if (!has_mapped_[kKindSystem]) {
        releaseMmap();
        return false;
    }
    return true;
}

// ============================================================================
// NativeKdc1ClassifiedBundle
// ============================================================================

NativeKdc1ClassifiedBundle::NativeKdc1ClassifiedBundle()
    : instance_id_(nextNativeInstanceId()) {}

NativeKdc1ClassifiedBundle::~NativeKdc1ClassifiedBundle() {
    releaseMmap();
}

void NativeKdc1ClassifiedBundle::releaseMmap() {
    if (mmap_addr_ != nullptr && mmap_len_ > 0) {
        munmap(mmap_addr_, mmap_len_);
    }
    mmap_addr_ = nullptr;
    mmap_len_ = 0;
    std::memset(has_mapped_, 0, sizeof(has_mapped_));
}

bool NativeKdc1ClassifiedBundle::load(
    int fd,
    int64_t offset,
    int64_t length,
    const std::vector<std::string>& slot_ids_utf8,
    const int16_t* slot_cat_ordinals,
    const uint8_t* shared_left_bytes,
    const uint8_t* shared_right_bytes,
    size_t shared_pos_count,
    const int16_t* override_left_ids,
    const int16_t* override_right_ids,
    size_t override_pos_count,
    const NativeSystemDictionary* const* slot_overrides,
    const uint8_t* slot_disabled_flags,
    const std::vector<LiteralSurfaceOverride>& literal_overrides
) {
    releaseMmap();
    const int32_t nslots = static_cast<int32_t>(slot_ids_utf8.size());
    if (nslots <= 0 || nslots > kMaxSlots || !slot_cat_ordinals) return false;
    num_slots_ = nslots;

    for (int32_t s = 0; s < kMaxSlots; ++s) {
        category_ordinal_[s] = (s < nslots) ? slot_cat_ordinals[s] : static_cast<int16_t>(-1);
        has_mapped_[s] = false;
        override_sections_[s] = (s < nslots && slot_overrides) ? slot_overrides[s] : nullptr;
        slot_disabled_[s] = (s < nslots && slot_disabled_flags) ? (slot_disabled_flags[s] != 0) : false;
        slot_literals_[s].clear();
    }

    for (const auto& lit : literal_overrides) {
        if (lit.slot_idx >= 0 && lit.slot_idx < nslots) {
            slot_literals_[lit.slot_idx].push_back(SlotLiteral{lit.node_id, lit.reading, lit.surface});
        }
    }

    if (fd >= 0) {
        if (offset < 0 || length < 16) return false;
        struct stat st {};
        if (fstat(fd, &st) != 0 || st.st_size < 0) return false;
        const uint64_t file_sz = static_cast<uint64_t>(st.st_size);
        const uint64_t off_u64 = static_cast<uint64_t>(offset);
        const uint64_t len_u64 = static_cast<uint64_t>(length);
        if (off_u64 > file_sz || len_u64 > file_sz - off_u64) return false;

        const bool has_pos = (override_left_ids && override_right_ids && override_pos_count > 0) ||
            (shared_left_bytes && shared_right_bytes && shared_pos_count > 0);
        if (!has_pos) return false;

        long page_size = sysconf(_SC_PAGESIZE);
        if (page_size <= 0) page_size = 4096;
        const int64_t aligned_off = offset & ~(static_cast<int64_t>(page_size) - 1);
        if (static_cast<uint64_t>(aligned_off) > static_cast<uint64_t>(std::numeric_limits<off_t>::max())) return false;
        const uint64_t delta_u64 = static_cast<uint64_t>(offset - aligned_off);
        if (len_u64 > static_cast<uint64_t>(SIZE_MAX) - delta_u64) return false;
        const size_t delta = static_cast<size_t>(delta_u64);
        const size_t map_len = static_cast<size_t>(len_u64 + delta_u64);

        void* addr = mmap(nullptr, map_len, PROT_READ, MAP_SHARED, fd, static_cast<off_t>(aligned_off));
        if (addr == MAP_FAILED) return false;
        madvise(addr, map_len, MADV_RANDOM);
        mmap_addr_ = addr;
        mmap_len_ = map_len;

        const uint8_t* data = static_cast<const uint8_t*>(addr) + delta;
        const size_t total_len = static_cast<size_t>(len_u64);
        if (data[0] != 'K' || data[1] != 'D' || data[2] != 'C' || data[3] != '1') {
            releaseMmap();
            return false;
        }
        const int32_t version = detail::loadI32(data, 1);
        const int32_t entry_count = detail::loadI32(data, 2);
        const int32_t str_table_off = detail::loadI32(data, 3);
        if (version != 1 || entry_count <= 0 || str_table_off < 0) {
            releaseMmap();
            return false;
        }
        const uint64_t dir_end64 = 16ULL + static_cast<uint64_t>(entry_count) * 20ULL;
        if (dir_end64 > static_cast<uint64_t>(str_table_off) ||
            static_cast<uint64_t>(str_table_off) > static_cast<uint64_t>(total_len)) {
            releaseMmap();
            return false;
        }

        struct DirRec {
            int32_t flags;
            size_t offset;
            size_t length;
        };
        std::unordered_map<std::string, DirRec> dir_by_id;
        dir_by_id.reserve(static_cast<size_t>(entry_count) * 2u);

        for (int32_t i = 0; i < entry_count; ++i) {
            const uint8_t* rec = data + 16u + static_cast<size_t>(i) * 20u;
            const int32_t id_off = detail::loadI32(rec, 0);
            const int32_t id_len = detail::loadI32(rec, 1);
            const int32_t flags = detail::loadI32(rec, 2);
            const int32_t sec_off = detail::loadI32(rec, 3);
            const int32_t sec_len = detail::loadI32(rec, 4);
            if (id_off < 0 || id_len <= 0 || sec_off < 0 || sec_len <= 0) {
                releaseMmap();
                return false;
            }
            const uint64_t abs_id_start = static_cast<uint64_t>(str_table_off) + static_cast<uint64_t>(id_off);
            if (abs_id_start + static_cast<uint64_t>(id_len) > static_cast<uint64_t>(total_len) ||
                static_cast<uint64_t>(sec_off) + static_cast<uint64_t>(sec_len) > static_cast<uint64_t>(total_len)) {
                releaseMmap();
                return false;
            }
            std::string id(reinterpret_cast<const char*>(data + static_cast<size_t>(abs_id_start)),
                           static_cast<size_t>(id_len));
            dir_by_id.emplace(std::move(id), DirRec{flags, static_cast<size_t>(sec_off), static_cast<size_t>(sec_len)});
        }

        for (int32_t s = 0; s < nslots; ++s) {
            if (slot_disabled_[s] || override_sections_[s] != nullptr) continue;
            auto it = dir_by_id.find(slot_ids_utf8[static_cast<size_t>(s)]);
            if (it == dir_by_id.end()) continue;
            const DirRec& rec = it->second;
            if (!mapped_sections_[s].parseSectionBuffer(
                    data + rec.offset,
                    rec.length,
                    rec.flags,
                    shared_left_bytes,
                    shared_right_bytes,
                    shared_pos_count,
                    override_left_ids,
                    override_right_ids,
                    override_pos_count)) {
                releaseMmap();
                return false;
            }
            mapped_sections_[s].finalizeIndex();
            has_mapped_[s] = true;
        }
    }

    buildImmutableSearchIndex();
    return true;
}

void NativeKdc1ClassifiedBundle::buildImmutableSearchIndex() {
    std::memset(bloom2_, 0, sizeof(bloom2_));
    std::fill_n(kana_bucket_begin_, kKanaCount, 0);
    std::fill_n(kana_bucket_end_, kKanaCount, 0);
    std::fill_n(ascii_bucket_begin_, kAsciiCount, 0);
    std::fill_n(ascii_bucket_end_, kAsciiCount, 0);
    other_buckets_.clear();
    bucket_entries_.clear();

    struct RawEntry {
        uint16_t ch;
        uint16_t slot_idx;
        uint8_t is_leaf;
        int32_t d1_node;
    };
    std::vector<RawEntry> raw;
    raw.reserve(static_cast<size_t>(num_slots_) * 48u);

    // Iterate strictly in ClassifiedDictionaries.all order (slot 0 .. num_slots_ - 1)
    for (int32_t s = 0; s < num_slots_; ++s) {
        const NativeSystemDictionary* dict = activeDict(s);
        if (!dict) continue;
        uint64_t* bloom = bloom2_[s];

        int32_t cs = 0, ce = 0, fl = 0;
        if (!dict->yomiChildrenRange(0, cs, ce, fl)) continue;
        for (int32_t d1 = cs, lidx = fl; d1 < ce; ++d1, ++lidx) {
            const uint16_t c0 = dict->yomi_labels.get(lidx);
            const uint8_t leaf = dict->yomi_is_leaf.getBit(d1) ? 1u : 0u;
            raw.push_back(RawEntry{c0, static_cast<uint16_t>(s), leaf, d1});

            int32_t cs2 = 0, ce2 = 0, fl2 = 0;
            if (dict->yomiChildrenRange(d1, cs2, ce2, fl2)) {
                for (int32_t d2 = cs2, lidx2 = fl2; d2 < ce2; ++d2, ++lidx2) {
                    const uint16_t c1 = dict->yomi_labels.get(lidx2);
                    uint32_t w1 = 0, w2 = 0;
                    uint64_t m1 = 0, m2 = 0;
                    computeBloomProbe(c0, c1, w1, m1, w2, m2);
                    bloom[w1] |= m1;
                    bloom[w2] |= m2;
                }
            }
        }
    }

    // Stable sort by `ch` preserves ascending `slot_idx` within each character bucket!
    std::stable_sort(
        raw.begin(),
        raw.end(),
        [](const RawEntry& a, const RawEntry& b) { return a.ch < b.ch; }
    );

    bucket_entries_.resize(raw.size());
    for (size_t i = 0; i < raw.size(); ++i) {
        bucket_entries_[i] = Depth1Entry{raw[i].slot_idx, raw[i].is_leaf, 0u, raw[i].d1_node};
    }

    size_t idx = 0;
    while (idx < raw.size()) {
        const uint16_t ch = raw[idx].ch;
        const int32_t b = static_cast<int32_t>(idx);
        while (idx < raw.size() && raw[idx].ch == ch) ++idx;
        const int32_t e = static_cast<int32_t>(idx);
        if (ch >= kKanaMin && ch <= kKanaMax) {
            kana_bucket_begin_[ch - kKanaMin] = b;
            kana_bucket_end_[ch - kKanaMin] = e;
        } else if (ch >= kAsciiMin && ch <= kAsciiMax) {
            ascii_bucket_begin_[ch - kAsciiMin] = b;
            ascii_bucket_end_[ch - kAsciiMin] = e;
        } else {
            other_buckets_.push_back(OtherCharRange{ch, b, e});
        }
    }
}

bool NativeKdc1ClassifiedBundle::bucketFor(
    uint16_t ch,
    const Depth1Entry*& out_begin,
    const Depth1Entry*& out_end
) const {
    int32_t b = 0, e = 0;
    if (ch >= kKanaMin && ch <= kKanaMax) {
        b = kana_bucket_begin_[ch - kKanaMin];
        e = kana_bucket_end_[ch - kKanaMin];
    } else if (ch >= kAsciiMin && ch <= kAsciiMax) {
        b = ascii_bucket_begin_[ch - kAsciiMin];
        e = ascii_bucket_end_[ch - kAsciiMin];
    } else {
        auto it = std::lower_bound(
            other_buckets_.begin(),
            other_buckets_.end(),
            ch,
            [](const OtherCharRange& r, uint16_t target) { return r.ch < target; }
        );
        if (it != other_buckets_.end() && it->ch == ch) {
            b = it->begin_idx;
            e = it->end_idx;
        }
    }
    if (b >= e) return false;
    out_begin = bucket_entries_.data() + b;
    out_end = bucket_entries_.data() + e;
    return true;
}

void NativeKdc1ClassifiedBundle::decodeSurface(
    int32_t slot_idx,
    int32_t token_node_id,
    const uint16_t* reading,
    int32_t reading_len,
    std::vector<uint16_t>& out
) const {
    out.clear();
    if (slot_idx < 0 || slot_idx >= num_slots_) return;
    if (token_node_id < 0 && !slot_literals_[slot_idx].empty()) {
        for (const auto& lit : slot_literals_[slot_idx]) {
            if (lit.node_id == token_node_id &&
                static_cast<int32_t>(lit.reading.size()) == reading_len &&
                (reading_len == 0 || std::memcmp(lit.reading.data(), reading, static_cast<size_t>(reading_len) * sizeof(uint16_t)) == 0)) {
                out = lit.surface;
                return;
            }
        }
    }
    if (token_node_id == -2) {
        out.assign(reading, reading + reading_len);
    } else if (token_node_id == -1) {
        out.resize(static_cast<size_t>(reading_len));
        for (int32_t i = 0; i < reading_len; ++i) {
            out[static_cast<size_t>(i)] = NativeSystemDictionary::hiraCharToKataU16(reading[i]);
        }
    } else {
        const NativeSystemDictionary* dict = activeDict(slot_idx);
        if (dict) dict->tangoGetLetter(token_node_id, out);
    }
}

// ============================================================================
// KanaFlickTypoResolver (Exact C++17 port of KanaFlickLayout + LOUDSWithTermId)
// ============================================================================

namespace {

enum class FlickCategory : uint8_t {
    Exact = 0,
    Omission = 1,
    TapKeyInFlick = 2,
    DistanceNear = 3,
    TapKeyInFlickWithOmission = 4,
};

inline int32_t categoryBasePenalty(FlickCategory cat) {
    switch (cat) {
        case FlickCategory::Exact: return 0;
        case FlickCategory::Omission: return 40; // TypoCategory.Omission.penalty in Kotlin
        case FlickCategory::TapKeyInFlick: return 100;
        case FlickCategory::DistanceNear: return 140;
        case FlickCategory::TapKeyInFlickWithOmission: return 160;
    }
    return 0;
}

struct BaseTypoCand {
    uint16_t ch;
    FlickCategory category;
    int32_t penalty;
};

constexpr uint16_t kFlickTable[10][5] = {
    {0x3042, 0x3044, 0x3046, 0x3048, 0x304A}, // A:  あ い う え お
    {0x304B, 0x304D, 0x304F, 0x3051, 0x3053}, // KA: か き く け こ
    {0x3055, 0x3057, 0x3059, 0x305B, 0x305D}, // SA: さ し す せ そ
    {0x305F, 0x3061, 0x3064, 0x3066, 0x3068}, // TA: た ち つ て と
    {0x306A, 0x306B, 0x306C, 0x306D, 0x306E}, // NA: な に ぬ ね の
    {0x306F, 0x3072, 0x3075, 0x3078, 0x307B}, // HA: は ひ ふ へ ほ
    {0x307E, 0x307F, 0x3080, 0x3081, 0x3082}, // MA: ま み む め も
    {0x3084, 0xFF08, 0x3086, 0xFF09, 0x3088}, // YA: や （ ゆ ） よ
    {0x3089, 0x308A, 0x308B, 0x308C, 0x308D}, // RA: ら り る れ ろ
    {0x308F, 0x3092, 0x3093, 0x30FC, 0x301C}, // WA: わ を ん ー 〜
};

constexpr int32_t kGroupPosX[10] = {0, 1, 2, 0, 1, 2, 0, 1, 2, 1};
constexpr int32_t kGroupPosY[10] = {0, 0, 0, 1, 1, 1, 2, 2, 2, 3};

inline bool isNonKanaFlickSymbol(uint16_t ch) {
    return ch == 0xFF08 || ch == 0xFF09 || ch == 0x301C; // （, ）, 〜
}

inline uint16_t flickBaseOf(uint16_t ch) {
    switch (ch) {
        case 0x304C: return 0x304B; case 0x304E: return 0x304D; case 0x3050: return 0x304F;
        case 0x3052: return 0x3051; case 0x3054: return 0x3053;
        case 0x3056: return 0x3055; case 0x3058: return 0x3057; case 0x305A: return 0x3059;
        case 0x305C: return 0x305B; case 0x305E: return 0x305D;
        case 0x3060: return 0x305F; case 0x3062: return 0x3061; case 0x3065: return 0x3064;
        case 0x3067: return 0x3066; case 0x3069: return 0x3068;
        case 0x3070: case 0x3071: return 0x306F;
        case 0x3073: case 0x3074: return 0x3072;
        case 0x3076: case 0x3077: return 0x3075;
        case 0x3079: case 0x307A: return 0x3078;
        case 0x307C: case 0x307D: return 0x307B;
        case 0x3094: return 0x3046; // ゔ -> う
        case 0x3041: return 0x3042; case 0x3043: return 0x3044; case 0x3045: return 0x3046;
        case 0x3047: return 0x3048; case 0x3049: return 0x304A;
        case 0x3063: return 0x3064;
        case 0x3083: return 0x3084; case 0x3085: return 0x3086; case 0x3087: return 0x3088;
        case 0x308E: return 0x308F; // ゎ -> わ
        default: return ch;
    }
}

inline uint16_t flickVoicedOf(uint16_t base) {
    switch (base) {
        case 0x304B: return 0x304C; case 0x304D: return 0x304E; case 0x304F: return 0x3050;
        case 0x3051: return 0x3052; case 0x3053: return 0x3054;
        case 0x3055: return 0x3056; case 0x3057: return 0x3058; case 0x3059: return 0x305A;
        case 0x305B: return 0x305C; case 0x305D: return 0x305E;
        case 0x305F: return 0x3060; case 0x3061: return 0x3062; case 0x3064: return 0x3065;
        case 0x3066: return 0x3067; case 0x3068: return 0x3069;
        case 0x306F: return 0x3070; case 0x3072: return 0x3073; case 0x3075: return 0x3076;
        case 0x3078: return 0x3079; case 0x307B: return 0x307C;
        default: return 0;
    }
}

inline bool flickIsVoiced(uint16_t ch) {
    // Note: 'ゔ' (0x3094) is intentionally NOT in voicedMap in KanaFlickLayout.kt!
    switch (ch) {
        case 0x304C: case 0x304E: case 0x3050: case 0x3052: case 0x3054:
        case 0x3056: case 0x3058: case 0x305A: case 0x305C: case 0x305E:
        case 0x3060: case 0x3062: case 0x3065: case 0x3067: case 0x3069:
        case 0x3070: case 0x3073: case 0x3076: case 0x3079: case 0x307C:
            return true;
        default:
            return false;
    }
}

inline uint16_t flickHandakutenOf(uint16_t base) {
    switch (base) {
        case 0x306F: return 0x3071; case 0x3072: return 0x3074; case 0x3075: return 0x3077;
        case 0x3078: return 0x307A; case 0x307B: return 0x307D;
        default: return 0;
    }
}

inline bool flickIsHandakuten(uint16_t ch) {
    return ch == 0x3071 || ch == 0x3074 || ch == 0x3077 || ch == 0x307A || ch == 0x307D;
}

inline uint16_t flickSmallKanaOf(uint16_t base) {
    switch (base) {
        case 0x3042: return 0x3041; case 0x3044: return 0x3043; case 0x3046: return 0x3045;
        case 0x3048: return 0x3047; case 0x304A: return 0x3049;
        case 0x3064: return 0x3063;
        case 0x3084: return 0x3083; case 0x3086: return 0x3085; case 0x3088: return 0x3087;
        default: return 0;
    }
}

inline bool flickIsSmallKana(uint16_t ch) {
    // Note: 'ゎ' (0x308E) is intentionally NOT in smallKanaMap in KanaFlickLayout.kt!
    switch (ch) {
        case 0x3041: case 0x3043: case 0x3045: case 0x3047: case 0x3049:
        case 0x3063: case 0x3083: case 0x3085: case 0x3087:
            return true;
        default:
            return false;
    }
}

inline int32_t flickOmissionVariants(uint16_t ch, uint16_t out[2]) {
    switch (ch) {
        case 0x304B: out[0] = 0x304C; return 1;
        case 0x304D: out[0] = 0x304E; return 1;
        case 0x304F: out[0] = 0x3050; return 1;
        case 0x3051: out[0] = 0x3052; return 1;
        case 0x3053: out[0] = 0x3054; return 1;
        case 0x3055: out[0] = 0x3056; return 1;
        case 0x3057: out[0] = 0x3058; return 1;
        case 0x3059: out[0] = 0x305A; return 1;
        case 0x305B: out[0] = 0x305C; return 1;
        case 0x305D: out[0] = 0x305E; return 1;
        case 0x305F: out[0] = 0x3060; return 1;
        case 0x3061: out[0] = 0x3062; return 1;
        case 0x3064: out[0] = 0x3065; out[1] = 0x3063; return 2; // つ -> づ, っ
        case 0x3066: out[0] = 0x3067; return 1;
        case 0x3068: out[0] = 0x3069; return 1;
        case 0x306F: out[0] = 0x3070; out[1] = 0x3071; return 2;
        case 0x3072: out[0] = 0x3073; out[1] = 0x3074; return 2;
        case 0x3075: out[0] = 0x3076; out[1] = 0x3077; return 2;
        case 0x3078: out[0] = 0x3079; out[1] = 0x307A; return 2;
        case 0x307B: out[0] = 0x307C; out[1] = 0x307D; return 2;
        case 0x3084: out[0] = 0x3083; return 1;
        case 0x3086: out[0] = 0x3085; return 1;
        case 0x3088: out[0] = 0x3087; return 1;
        case 0x3042: out[0] = 0x3041; return 1;
        case 0x3044: out[0] = 0x3043; return 1;
        case 0x3046: out[0] = 0x3045; return 1;
        case 0x3048: out[0] = 0x3047; return 1;
        case 0x304A: out[0] = 0x3049; return 1;
        default: return 0;
    }
}

inline int32_t spatialVoicedOrSmallVariants(uint16_t base, uint16_t out[2]) {
    switch (base) {
        case 0x3064: out[0] = 0x3063; out[1] = 0x3065; return 2; // つ -> っ, づ
        case 0x3046: out[0] = 0x3045; out[1] = 0x3094; return 2; // う -> ぅ, ゔ
        default: return flickOmissionVariants(base, out);
    }
}

inline bool flickKeyOf(uint16_t ch, int32_t& out_group, int32_t& out_dir) {
    for (int32_t g = 0; g < 10; ++g) {
        for (int32_t d = 0; d < 5; ++d) {
            if (kFlickTable[g][d] == ch) {
                out_group = g;
                out_dir = d;
                return true;
            }
        }
    }
    return false;
}

void buildBaseTypoCandidates(uint16_t ch, bool allow_omission, std::vector<BaseTypoCand>& out) {
    out.clear();
    const uint16_t base_ch = flickBaseOf(ch);
    int32_t key_group = -1, key_dir = -1;
    if (!flickKeyOf(base_ch, key_group, key_dir)) {
        out.push_back(BaseTypoCand{ch, FlickCategory::Exact, 0});
        return;
    }

    auto push = [&](uint16_t c, FlickCategory cat) {
        out.push_back(BaseTypoCand{c, cat, categoryBasePenalty(cat)});
    };

    push(ch, FlickCategory::Exact);
    uint16_t oms[2];
    if (ch == base_ch) {
        if (allow_omission) {
            const int32_t n_om = flickOmissionVariants(ch, oms);
            for (int32_t i = 0; i < n_om; ++i) push(oms[i], FlickCategory::Omission);
        }
        const FlickCategory same_key_cat = (ch == 0x3092) // 'を'
            ? FlickCategory::DistanceNear
            : FlickCategory::TapKeyInFlick;
        for (int32_t d = 0; d < 5; ++d) {
            if (d == key_dir) continue;
            const uint16_t v = kFlickTable[key_group][d];
            if (isNonKanaFlickSymbol(v)) continue;
            push(v, same_key_cat);
            if (allow_omission) {
                const int32_t n_om = flickOmissionVariants(v, oms);
                for (int32_t i = 0; i < n_om; ++i) push(oms[i], FlickCategory::TapKeyInFlickWithOmission);
            }
        }
        for (int32_t g = 0; g < 10; ++g) {
            if (g == key_group) continue;
            const int32_t dist = std::abs(kGroupPosX[key_group] - kGroupPosX[g]) +
                std::abs(kGroupPosY[key_group] - kGroupPosY[g]);
            if (dist != 1) continue;
            const uint16_t v = kFlickTable[g][key_dir];
            if (isNonKanaFlickSymbol(v)) continue;
            push(v, FlickCategory::DistanceNear);
        }
    } else if (flickIsVoiced(ch)) {
        push(base_ch, FlickCategory::TapKeyInFlickWithOmission);
        if (uint16_t h = flickHandakutenOf(base_ch)) push(h, FlickCategory::DistanceNear);
        for (int32_t d = 0; d < 5; ++d) {
            if (d == key_dir) continue;
            const uint16_t v = kFlickTable[key_group][d];
            if (isNonKanaFlickSymbol(v)) continue;
            if (uint16_t vv = flickVoicedOf(v)) push(vv, FlickCategory::TapKeyInFlick);
            if (allow_omission) push(v, FlickCategory::TapKeyInFlickWithOmission);
        }
    } else if (flickIsHandakuten(ch)) {
        push(base_ch, FlickCategory::TapKeyInFlickWithOmission);
        if (uint16_t vv = flickVoicedOf(base_ch)) push(vv, FlickCategory::DistanceNear);
        for (int32_t d = 0; d < 5; ++d) {
            if (d == key_dir) continue;
            const uint16_t v = kFlickTable[key_group][d];
            if (isNonKanaFlickSymbol(v)) continue;
            if (uint16_t hv = flickHandakutenOf(v)) push(hv, FlickCategory::TapKeyInFlick);
        }
    } else if (flickIsSmallKana(ch)) {
        push(base_ch, FlickCategory::DistanceNear);
        for (int32_t d = 0; d < 5; ++d) {
            if (d == key_dir) continue;
            const uint16_t v = kFlickTable[key_group][d];
            if (isNonKanaFlickSymbol(v)) continue;
            if (uint16_t sv = flickSmallKanaOf(v)) push(sv, FlickCategory::TapKeyInFlick);
        }
    }

    std::stable_sort(
        out.begin(),
        out.end(),
        [](const BaseTypoCand& a, const BaseTypoCand& b) {
            if (a.penalty != b.penalty) return a.penalty < b.penalty;
            return a.ch < b.ch;
        }
    );
    std::vector<BaseTypoCand> dedup;
    dedup.reserve(out.size());
    for (const auto& item : out) {
        bool seen = false;
        for (const auto& ex : dedup) {
            if (ex.ch == item.ch) {
                seen = true;
                break;
            }
        }
        if (!seen) dedup.push_back(item);
    }
    out.swap(dedup);
}

inline int32_t packEffCand(int32_t d_om, int32_t d_slip, bool spatial) {
    return (d_om << 16) | (d_slip << 1) | (spatial ? 1 : 0);
}

void buildNonSpatialEffective(
    uint16_t ch,
    bool allow_omission,
    int32_t max_slip,
    std::vector<NativeEffectiveTypoCand>& out
) {
    std::vector<BaseTypoCand> base;
    buildBaseTypoCandidates(ch, allow_omission, base);
    const bool unvoiced = (ch == flickBaseOf(ch));
    out.clear();
    out.reserve(base.size());
    for (const auto& c : base) {
        int32_t d_om = 0, d_slip = 0;
        switch (c.category) {
            case FlickCategory::Exact: d_om = 0; d_slip = 0; break;
            case FlickCategory::Omission: d_om = 1; d_slip = 0; break;
            case FlickCategory::TapKeyInFlick: d_om = 0; d_slip = 100; break;
            case FlickCategory::DistanceNear: d_om = 0; d_slip = 140; break;
            case FlickCategory::TapKeyInFlickWithOmission:
                if (unvoiced) { d_om = 1; d_slip = 100; }
                else { d_om = 0; d_slip = 160; }
                break;
        }
        if (d_slip <= max_slip) {
            out.push_back(NativeEffectiveTypoCand{c.ch, packEffCand(d_om, d_slip, false)});
        }
    }
    std::stable_sort(
        out.begin(),
        out.end(),
        [](const NativeEffectiveTypoCand& a, const NativeEffectiveTypoCand& b) {
            const int32_t ra = a.rankKey();
            const int32_t rb = b.rankKey();
            if (ra != rb) return ra < rb;
            return a.ch < b.ch;
        }
    );
}

struct StaticFlickLut {
    // Covered range: 0x3000..0x30FF (256 chars) + 0xFF00..0xFF0F (16 chars for fullwidth parens)
    static constexpr uint16_t kBlock0Min = 0x3000;
    static constexpr uint16_t kBlock0Max = 0x30FF;
    static constexpr size_t kBlock0Count = 256;

    // 2 omission modes (0, 1) x 2 maxSlip regimes (0 => 200, 1 => 100)
    std::vector<NativeEffectiveTypoCand> entries[2][2][kBlock0Count];
    std::vector<BaseTypoCand> base_entries[2][kBlock0Count];

    void init() {
        for (int om = 0; om < 2; ++om) {
            for (size_t i = 0; i < kBlock0Count; ++i) {
                const uint16_t ch = static_cast<uint16_t>(kBlock0Min + i);
                buildBaseTypoCandidates(ch, om != 0, base_entries[om][i]);
                buildNonSpatialEffective(ch, om != 0, 200, entries[om][0][i]);
                buildNonSpatialEffective(ch, om != 0, 100, entries[om][1][i]);
            }
        }
    }
};

const StaticFlickLut& getStaticFlickLut() {
    static StaticFlickLut g_lut;
    static std::once_flag g_once;
    std::call_once(g_once, []() { g_lut.init(); });
    return g_lut;
}

inline int32_t computeSpatialDiscountIeee754(float alt_prob, float committed_prob) {
    float ratio = alt_prob / committed_prob;
    if (std::isnan(ratio) || ratio < 0.0f) ratio = 0.0f;
    else if (ratio > 1.5f) ratio = 1.5f;
    int32_t disc = static_cast<int32_t>(ratio * 55.0f);
    if (disc < 20) disc = 20;
    else if (disc > 65) disc = 65;
    return disc;
}

} // namespace

void KanaFlickTypoResolver::resolveForChar(
    uint16_t ch,
    bool allow_omission_combo,
    int32_t max_slip_penalty,
    const NativeSpatialPriorSlice* spatial_prior,
    std::vector<NativeEffectiveTypoCand>& out
) {
    const StaticFlickLut& lut = getStaticFlickLut();
    const int om_idx = allow_omission_combo ? 1 : 0;

    if (!spatial_prior || !spatial_prior->present) {
        if (ch >= StaticFlickLut::kBlock0Min && ch <= StaticFlickLut::kBlock0Max) {
            const size_t cidx = static_cast<size_t>(ch - StaticFlickLut::kBlock0Min);
            if (max_slip_penalty == 200) {
                out = lut.entries[om_idx][0][cidx];
                return;
            }
            if (max_slip_penalty == 100) {
                out = lut.entries[om_idx][1][cidx];
                return;
            }
            const auto& full = lut.entries[om_idx][0][cidx];
            out.clear();
            for (const auto& c : full) {
                if (c.deltaSlip() <= max_slip_penalty) out.push_back(c);
            }
            return;
        }
        buildNonSpatialEffective(ch, allow_omission_combo, max_slip_penalty, out);
        return;
    }

    // Spatial prior active: exact IEEE-754 port of LOUDSWithTermId.kt:1689-1785
    constexpr float kSpatialMinAltProb = 0.08f;
    constexpr float kSpatialExtraMinProb = 0.12f;
    constexpr int32_t kCleanCenterExtra = 25;

    std::vector<BaseTypoCand> fallback_base;
    const std::vector<BaseTypoCand>* base_ptr = nullptr;
    if (ch >= StaticFlickLut::kBlock0Min && ch <= StaticFlickLut::kBlock0Max) {
        base_ptr = &lut.base_entries[om_idx][ch - StaticFlickLut::kBlock0Min];
    } else {
        buildBaseTypoCandidates(ch, allow_omission_combo, fallback_base);
        base_ptr = &fallback_base;
    }

    float committed_prob = spatial_prior->committed_prob;
    if (committed_prob < 0.05f) committed_prob = 0.05f;
    const bool is_unvoiced = (ch == flickBaseOf(ch));

    auto findAltProb = [&](uint16_t target, float& out_prob) -> bool {
        for (int32_t i = 0; i < spatial_prior->alt_count; ++i) {
            if (spatial_prior->alt_chars[i] == target) {
                const float p = spatial_prior->alt_probs[i];
                if (std::isnan(p)) return false;
                out_prob = p;
                return true;
            }
        }
        return false;
    };

    out.clear();
    out.reserve(base_ptr->size() + static_cast<size_t>(spatial_prior->alt_count) + 4u);
    auto offer = [&](uint16_t cch, int32_t d_om, int32_t d_slip, bool supported) {
        if (d_slip > max_slip_penalty) return;
        const NativeEffectiveTypoCand cand{cch, packEffCand(d_om, d_slip, supported)};
        for (auto& ex : out) {
            if (ex.ch == cch) {
                if (cand.rankKey() < ex.rankKey()) ex = cand;
                return;
            }
        }
        out.push_back(cand);
    };

    for (const auto& c : *base_ptr) {
        float alt_p = 0.0f;
        switch (c.category) {
            case FlickCategory::Exact:
                offer(c.ch, 0, 0, false);
                break;
            case FlickCategory::Omission: {
                const bool has_p = findAltProb(c.ch, alt_p);
                offer(c.ch, 1, 0, has_p && alt_p >= kSpatialMinAltProb);
                break;
            }
            case FlickCategory::TapKeyInFlick: {
                if (findAltProb(c.ch, alt_p) && alt_p >= kSpatialMinAltProb) {
                    const int32_t eff = std::max(35, 100 - computeSpatialDiscountIeee754(alt_p, committed_prob));
                    offer(c.ch, 0, eff, true);
                } else if (spatial_prior->is_clean_center) {
                    offer(c.ch, 0, 100 + kCleanCenterExtra, false);
                } else {
                    offer(c.ch, 0, 100, false);
                }
                break;
            }
            case FlickCategory::DistanceNear: {
                if (findAltProb(c.ch, alt_p) && alt_p >= kSpatialMinAltProb) {
                    const int32_t eff = std::max(45, 100 - computeSpatialDiscountIeee754(alt_p, committed_prob));
                    offer(c.ch, 0, eff, true);
                } else if (spatial_prior->is_clean_center) {
                    offer(c.ch, 0, 140 + kCleanCenterExtra, false);
                } else {
                    offer(c.ch, 0, 140, false);
                }
                break;
            }
            case FlickCategory::TapKeyInFlickWithOmission: {
                float p_direct = 0.0f, p_base = 0.0f;
                const float d_val = findAltProb(c.ch, p_direct) ? p_direct : 0.0f;
                const float b_val = findAltProb(flickBaseOf(c.ch), p_base) ? p_base : 0.0f;
                const float best_p = std::max(d_val, b_val);
                if (is_unvoiced) {
                    if (best_p >= kSpatialMinAltProb) {
                        const int32_t eff = std::max(45, 100 - computeSpatialDiscountIeee754(best_p, committed_prob));
                        offer(c.ch, 1, eff, true);
                    } else if (spatial_prior->is_clean_center) {
                        offer(c.ch, 1, 100 + kCleanCenterExtra, false);
                    } else {
                        offer(c.ch, 1, 100, false);
                    }
                } else {
                    if (best_p >= kSpatialMinAltProb) {
                        const int32_t eff = std::max(95, 160 - computeSpatialDiscountIeee754(best_p, committed_prob));
                        offer(c.ch, 0, eff, true);
                    } else if (spatial_prior->is_clean_center) {
                        offer(c.ch, 0, 160 + kCleanCenterExtra, false);
                    } else {
                        offer(c.ch, 0, 160, false);
                    }
                }
                break;
            }
        }
    }

    for (int32_t i = 0; i < spatial_prior->alt_count; ++i) {
        const float alt_p = spatial_prior->alt_probs[i];
        if (std::isnan(alt_p) || alt_p < kSpatialExtraMinProb) continue;
        const uint16_t alt_ch = spatial_prior->alt_chars[i];
        if (isNonKanaFlickSymbol(alt_ch)) continue;
        const int32_t disc = computeSpatialDiscountIeee754(alt_p, committed_prob);
        const int32_t eff = std::clamp(105 - disc, 45, 95);
        offer(alt_ch, 0, eff, true);
        if (allow_omission_combo) {
            uint16_t vars[2];
            const int32_t nv = spatialVoicedOrSmallVariants(alt_ch, vars);
            for (int32_t k = 0; k < nv; ++k) {
                if (vars[k] == ch) continue;
                offer(vars[k], 1, eff, true);
            }
        }
    }

    // Total strict order since `ch` is unique in `out`
    std::sort(
        out.begin(),
        out.end(),
        [](const NativeEffectiveTypoCand& a, const NativeEffectiveTypoCand& b) {
            const int32_t ra = a.rankKey();
            const int32_t rb = b.rankKey();
            if (ra != rb) return ra < rb;
            return a.ch < b.ch;
        }
    );
}

void KanaFlickTypoResolver::packForInput(
    const uint16_t* input_u16,
    int32_t len,
    bool allow_omission_combo,
    int32_t max_slip_penalty,
    const NativeSpatialPriorSlice* spatial_priors,
    std::vector<int32_t>& out_offsets,
    std::vector<uint16_t>& out_ch,
    std::vector<int32_t>& out_packed
) {
    out_offsets.resize(static_cast<size_t>(len + 1));
    out_ch.clear();
    out_packed.clear();
    out_ch.reserve(static_cast<size_t>(len) * 8u);
    out_packed.reserve(static_cast<size_t>(len) * 8u);

    const StaticFlickLut& lut = getStaticFlickLut();
    const int om_idx = allow_omission_combo ? 1 : 0;
    std::vector<NativeEffectiveTypoCand> tmp;

    for (int32_t i = 0; i < len; ++i) {
        out_offsets[static_cast<size_t>(i)] = static_cast<int32_t>(out_ch.size());
        const uint16_t ch = input_u16[i];
        const NativeSpatialPriorSlice* sp = (spatial_priors && spatial_priors[i].present) ? &spatial_priors[i] : nullptr;
        if (!sp && max_slip_penalty == 200 && ch >= StaticFlickLut::kBlock0Min && ch <= StaticFlickLut::kBlock0Max) {
            const auto& vec = lut.entries[om_idx][0][ch - StaticFlickLut::kBlock0Min];
            for (const auto& c : vec) {
                out_ch.push_back(c.ch);
                out_packed.push_back(c.packed);
            }
        } else {
            resolveForChar(ch, allow_omission_combo, max_slip_penalty, sp, tmp);
            for (const auto& c : tmp) {
                out_ch.push_back(c.ch);
                out_packed.push_back(c.packed);
            }
        }
    }
    out_offsets[static_cast<size_t>(len)] = static_cast<int32_t>(out_ch.size());
}

// ============================================================================
// NativePostLatticeEngine (Groups A..I)
// ============================================================================

namespace {

inline int32_t completionPenaltyNative(
    int32_t input_len,
    int32_t reading_len,
    int32_t penalty_per_char,
    bool has_long_input_flat,
    int32_t long_input_flat,
    int32_t aggressiveness
) {
    const int32_t extra = reading_len - input_len;
    if (extra <= 0) return 0;
    const int32_t std_pen = (input_len <= 5 || !has_long_input_flat)
        ? (penalty_per_char * extra)
        : long_input_flat;
    if (aggressiveness == 0) return (std_pen * 3) / 2; // CONSERVATIVE
    if (aggressiveness == 2) return std_pen / 2;       // AGGRESSIVE
    return std_pen;                                    // STANDARD
}

inline bool isHalfWidthNumSymU16(uint16_t ch) {
    if (ch >= 0x0030 && ch <= 0x0039) return true;
    return (ch >= 0x0020 && ch <= 0x002F) ||
        (ch >= 0x003A && ch <= 0x0040) ||
        (ch >= 0x005B && ch <= 0x0060) ||
        (ch >= 0x007B && ch <= 0x007E);
}

inline bool isFullWidthNumSymU16(uint16_t ch) {
    if (ch >= 0xFF10 && ch <= 0xFF19) return true;
    return ch == 0x3000 ||
        (ch >= 0xFF01 && ch <= 0xFF0F) ||
        (ch >= 0xFF1A && ch <= 0xFF20) ||
        (ch >= 0xFF3B && ch <= 0xFF40) ||
        (ch >= 0xFF5B && ch <= 0xFF5E);
}

// Exact port of Candidate.withSymbolWidthType() (CandidateTypes.kt:63-82)
inline int32_t classifySymbolWidthType(int32_t base_type, const uint16_t* s, int32_t len) {
    if ((base_type != 13 && base_type != 21) || len <= 0) return base_type;
    bool all_fw = true;
    bool all_hw = true;
    for (int32_t i = 0; i < len; ++i) {
        if (all_fw && !isFullWidthNumSymU16(s[i])) all_fw = false;
        if (all_hw && !isHalfWidthNumSymU16(s[i])) all_hw = false;
        if (!all_fw && !all_hw) return base_type;
    }
    if (base_type == 13) {
        if (all_fw) return 57; // CANDIDATE_TYPE_FULL_WIDTH_SYMBOL
        if (all_hw) return 58; // CANDIDATE_TYPE_HALF_WIDTH_SYMBOL
        return 13;
    }
    if (all_fw) return 59; // CANDIDATE_TYPE_FULL_WIDTH_NUMBER_SYMBOL
    if (all_hw) return 60; // CANDIDATE_TYPE_HALF_WIDTH_NUMBER_SYMBOL
    return 21;
}

inline int32_t traversePathExact(
    const NativeSystemDictionary& dict,
    int32_t start_node,
    const uint16_t* chars,
    int32_t len
) {
    int32_t n = start_node;
    for (int32_t i = 0; i < len; ++i) {
        n = dict.yomiTraverse(n, chars[i]);
        if (n < 0) return -1;
        const int32_t lidx = dict.yomi_lbs.rank1(n);
        if (lidx >= dict.yomi_labels.size()) return -1;
    }
    return n;
}

template <typename Fn>
void dfsPredictiveLeaves(
    const NativeSystemDictionary& dict,
    int32_t node,
    std::vector<uint16_t>& reading_buf,
    int32_t max_reading_len,
    Fn&& on_leaf
) {
    if (dict.yomi_is_leaf.getBit(node)) {
        const int32_t term_id = dict.yomiGetTermId(node);
        if (term_id >= 1) {
            on_leaf(reading_buf.data(), static_cast<int32_t>(reading_buf.size()), term_id);
        }
    }
    if (static_cast<int32_t>(reading_buf.size()) >= max_reading_len) return;
    int32_t cs = 0, ce = 0, fl = 0;
    if (!dict.yomiChildrenRange(node, cs, ce, fl)) return;
    for (int32_t child = cs, lidx = fl; child < ce; ++child, ++lidx) {
        reading_buf.push_back(dict.yomi_labels.get(lidx));
        dfsPredictiveLeaves(dict, child, reading_buf, max_reading_len, on_leaf);
        reading_buf.pop_back();
    }
}

inline void decodeDictSurface(
    const NativeSystemDictionary& dict,
    int32_t token_node_id,
    const uint16_t* yomi,
    int32_t yomi_len,
    std::vector<uint16_t>& out
) {
    if (token_node_id == -2) {
        out.assign(yomi, yomi + yomi_len);
    } else if (token_node_id == -1) {
        out.resize(static_cast<size_t>(yomi_len));
        for (int32_t i = 0; i < yomi_len; ++i) {
            out[static_cast<size_t>(i)] = NativeSystemDictionary::hiraCharToKataU16(yomi[i]);
        }
    } else {
        dict.tangoGetLetter(token_node_id, out);
    }
}

inline void emitCandidateRecord(
    PostLatticeOutput& out,
    int32_t group_tag,
    int32_t cand_type,
    int32_t cand_len_ubyte,
    int32_t full_length,
    int32_t score,
    int16_t left_id,
    int16_t right_id,
    const uint16_t* surf,
    int32_t surf_len,
    const uint16_t* yomi, // nullptr if Candidate.yomi == null
    int32_t yomi_len,
    int32_t flags = 0,
    int32_t cat_slice_idx = -1
) {
    if (surf_len > 0) {
        out.surface_u16.insert(out.surface_u16.end(), surf, surf + surf_len);
    }
    out.surface_offsets.push_back(static_cast<int32_t>(out.surface_u16.size()));

    if (yomi != nullptr && yomi_len > 0) {
        out.yomi_u16.insert(out.yomi_u16.end(), yomi, yomi + yomi_len);
    }
    out.yomi_offsets.push_back(static_cast<int32_t>(out.yomi_u16.size()));

    const int32_t packed_type_len_flags =
        (cand_type & 0xFF) |
        ((cand_len_ubyte & 0xFF) << 8) |
        ((flags & 0xFFFF) << 16);
    const int32_t packed_lr =
        (static_cast<int32_t>(left_id) << 16) |
        (static_cast<int32_t>(right_id) & 0xFFFF);

    out.cand_meta.push_back(group_tag);
    out.cand_meta.push_back(packed_type_len_flags);
    out.cand_meta.push_back(full_length);
    out.cand_meta.push_back(score);
    out.cand_meta.push_back(packed_lr);
    out.cand_meta.push_back(cat_slice_idx);
}

inline int32_t appendCategorySlice(PostLatticeOutput& out, const int16_t* cats, size_t count) {
    if (count == 0) return -1;
    const int32_t slice_idx = static_cast<int32_t>(out.cat_offsets.size() - 1);
    for (size_t i = 0; i < count; ++i) {
        out.cat_ordinals.push_back(static_cast<int32_t>(cats[i]));
    }
    out.cat_offsets.push_back(static_cast<int32_t>(out.cat_ordinals.size()));
    return slice_idx;
}

inline bool shouldZeroWholeInputPrefixPenalty(
    const uint16_t* input,
    int32_t input_len,
    const uint16_t* surface,
    int32_t surface_len
) {
    // ExactInputPenaltyPolicy.kt: "にて" (0x306B, 0x3066) or "しか" (0x3057, 0x304B) when yomi == tango
    if (input_len != 2 || surface_len != 2) return false;
    if (input[0] != surface[0] || input[1] != surface[1]) return false;
    return (input[0] == 0x306B && input[1] == 0x3066) ||
        (input[0] == 0x3057 && input[1] == 0x304B);
}

} // namespace

void collectPostLatticeCandidates(const PostLatticeQuery& q, PostLatticeOutput& out) {
    out.clear();
    if (!q.input_utf16 || q.input_len < 0) return;

    const NativeSystemDictionary* sys_dict = q.kds2 ? q.kds2->activeSection(kKindSystem) : q.fallback_sys_dict;
    std::vector<uint16_t> reading_buf;
    reading_buf.reserve(32);
    std::vector<uint16_t> surf_tmp;
    surf_tmp.reserve(32);
    std::vector<uint16_t> pos1924_scratch;
    pos1924_scratch.reserve(8);

    const bool can_jp_predict =
        q.japanese_prediction_enabled &&
        q.input_len >= q.min_input_len &&
        q.input_len <= 16;
    const int32_t safe_lookahead = std::clamp<int32_t>(q.lookahead_count, 0, 8);
    const int32_t max_jp_pred_len = can_jp_predict ? (q.input_len + safe_lookahead) : -1;

    if (!q.classified_pred_only && !q.classified_exact_only) {
        // --- Group A: SYSTEM (+ SYS_USER) Predictive (type = 9, yomi = null, fullLength = -1) ---
        if (!q.omit_sys_pred && can_jp_predict && q.system_candidate_limit > 0) {
            struct SysPredWin {
                const NativeSystemDictionary* dict;
                int32_t reading_len;
                int16_t pos_idx;
                int32_t node_id;
                int32_t score;
                uint16_t reading[24];
            };
            const int32_t limit = q.system_candidate_limit;
            std::vector<SysPredWin> selected;
            selected.reserve(static_cast<size_t>(limit + 1));

            auto collectSysPred = [&](const NativeSystemDictionary* d, bool filter_1924) {
                if (!d) return;
                const int32_t pnode = traversePathExact(*d, 0, q.input_utf16, q.input_len);
                if (pnode < 0) return;
                const size_t max_pos = std::min(d->token_left_ids.size(), d->token_right_ids.size());
                reading_buf.assign(q.input_utf16, q.input_utf16 + q.input_len);
                dfsPredictiveLeaves(*d, pnode, reading_buf, max_jp_pred_len,
                    [&](const uint16_t* rptr, int32_t rlen, int32_t term_id) {
                        if (rlen == q.input_len || rlen > 24) return;
                        const bool ends_no = filter_1924 && rlen > 0 && rptr[rlen - 1] == 0x306E;
                        const int32_t pen = completionPenaltyNative(
                            q.input_len, rlen, 8000, /*has_flat=*/true, 6000, q.aggressiveness);
                        int32_t sr = 0, er = 0;
                        if (!d->getTokenRange(term_id, sr, er)) return;
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = d->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            const int32_t tnid = d->token_node_ids.get(ti);
                            if (ends_no && tnid >= 0) {
                                const int16_t lid = d->token_left_ids[static_cast<size_t>(pos_idx)];
                                const int16_t rid = d->token_right_ids[static_cast<size_t>(pos_idx)];
                                if (d->isTruncatedPos1924NoFragment(lid, rid, tnid, rptr, rlen, pos1924_scratch)) {
                                    continue;
                                }
                            }
                            const int32_t sc = static_cast<int32_t>(d->token_word_costs[static_cast<size_t>(ti)]) + pen;
                            if (static_cast<int32_t>(selected.size()) == limit && sc >= selected.back().score) {
                                continue;
                            }
                            size_t ins = selected.size();
                            while (ins > 0 && sc < selected[ins - 1].score) --ins;
                            if (static_cast<int32_t>(selected.size()) == limit) selected.pop_back();
                            SysPredWin win{};
                            win.dict = d;
                            win.reading_len = rlen;
                            win.pos_idx = pos_idx;
                            win.node_id = tnid;
                            win.score = sc;
                            std::memcpy(win.reading, rptr, static_cast<size_t>(rlen) * sizeof(uint16_t));
                            selected.insert(selected.begin() + static_cast<std::ptrdiff_t>(ins), win);
                        }
                    });
            };

            if (q.system_dict_enabled) collectSysPred(sys_dict, true);
            if (q.sys_user_dict_enabled && q.sys_user_dict) collectSysPred(q.sys_user_dict, false);

            for (const auto& win : selected) {
                decodeDictSurface(*win.dict, win.node_id, win.reading, win.reading_len, surf_tmp);
                const int16_t lid = win.dict->token_left_ids[static_cast<size_t>(win.pos_idx)];
                const int16_t rid = win.dict->token_right_ids[static_cast<size_t>(win.pos_idx)];
                emitCandidateRecord(
                    out, kGroupSysPred, /*type=*/9,
                    win.reading_len & 0xFF,
                    /*fullLength=*/-1, win.score, lid, rid,
                    surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                    nullptr, 0
                );
            }
        }

        // --- Group B: SYSTEM Partial Yomi (2 <= L <= 16, reversed order, type = 2 exact / 5 partial) ---
        if (sys_dict && q.input_len >= 2 && q.input_len <= 16) {
            struct PrefixNodeHit { int32_t len; int32_t node; };
            PrefixNodeHit hits[16];
            int32_t hit_cnt = 0;
            int32_t cur = 0;
            for (int32_t i = 0; i < q.input_len; ++i) {
                cur = sys_dict->yomiTraverse(cur, q.input_utf16[i]);
                if (cur < 0) break;
                if (sys_dict->yomi_lbs.rank1(cur) >= sys_dict->yomi_labels.size()) break;
                if (sys_dict->yomi_is_leaf.getBit(cur)) {
                    hits[hit_cnt++] = PrefixNodeHit{i + 1, cur};
                }
            }
            const size_t max_pos = std::min(sys_dict->token_left_ids.size(), sys_dict->token_right_ids.size());
            for (int32_t hi = hit_cnt - 1; hi >= 0; --hi) {
                const int32_t ylen = hits[hi].len;
                if (ylen < q.input_len && ylen >= 1 && ylen <= 15) {
                    out.matched_yomi_prefix_mask |= (1u << ylen);
                    if ((q.cached_yomi_prefix_mask & (1u << ylen)) != 0u) {
                        continue;
                    }
                }
                const int32_t term_id = sys_dict->yomiGetTermId(hits[hi].node);
                int32_t sr = 0, er = 0;
                if (!sys_dict->getTokenRange(term_id, sr, er)) continue;
                for (int32_t ti = sr; ti < er; ++ti) {
                    const int16_t pos_idx = sys_dict->token_pos_indices[static_cast<size_t>(ti)];
                    if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                    const int16_t lid = sys_dict->token_left_ids[static_cast<size_t>(pos_idx)];
                    const int16_t rid = sys_dict->token_right_ids[static_cast<size_t>(pos_idx)];
                    const int32_t tnid = sys_dict->token_node_ids.get(ti);
                    decodeDictSurface(*sys_dict, tnid, q.input_utf16, ylen, surf_tmp);
                    if (lid == 1924 && rid == 1924 && ylen > 0 && q.input_utf16[ylen - 1] == 0x306E &&
                        surf_tmp.size() == 2 && surf_tmp[1] == 0x306E) {
                        continue;
                    }
                    const int32_t wc = static_cast<int32_t>(sys_dict->token_word_costs[static_cast<size_t>(ti)]);
                    emitCandidateRecord(
                        out, kGroupYomiPart, (ylen == q.input_len) ? 2 : 5,
                        ylen & 0xFF, /*fullLength=*/-1, wc, lid, rid,
                        surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                        nullptr, 0
                    );
                }
            }
        }

        // --- Group C: SINGLE_KANJI(1) Exact (type = 7, no L <= 16 cap) ---
        if (q.kds2 && q.input_len > 0) {
            if (const NativeSystemDictionary* sk = q.kds2->activeSection(kKindSingleKanji)) {
                const int32_t node = traversePathExact(*sk, 0, q.input_utf16, q.input_len);
                if (node > 0 && sk->yomi_is_leaf.getBit(node)) {
                    const int32_t term_id = sk->yomiGetTermId(node);
                    int32_t sr = 0, er = 0;
                    if (sk->getTokenRange(term_id, sr, er)) {
                        const size_t max_pos = std::min(sk->token_left_ids.size(), sk->token_right_ids.size());
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = sk->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            decodeDictSurface(*sk, sk->token_node_ids.get(ti), q.input_utf16, q.input_len, surf_tmp);
                            emitCandidateRecord(
                                out, kGroupSingleKanji, /*type=*/7,
                                q.input_len & 0xFF, /*fullLength=*/-1,
                                static_cast<int32_t>(sk->token_word_costs[static_cast<size_t>(ti)]),
                                sk->token_left_ids[static_cast<size_t>(pos_idx)],
                                sk->token_right_ids[static_cast<size_t>(pos_idx)],
                                surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                                nullptr, 0
                            );
                        }
                    }
                }
            }
        }

        // --- Group D: EMOJI(2) (11), EMOTICON(3) (12), SYMBOL(4) (13 -> {57, 58, 13}) ---
        if (q.kds2 && q.input_len > 0 && q.input_len <= 16) {
            const int32_t max_sym_len = (q.symbol_emoji_enabled && max_jp_pred_len > 0)
                ? max_jp_pred_len
                : q.input_len;
            auto collectSymKind = [&](int32_t kind, bool enabled, int32_t group_tag, int32_t base_type) {
                if (!enabled) return;
                const NativeSystemDictionary* d = q.kds2->activeSection(kind);
                if (!d) return;
                const int32_t pnode = traversePathExact(*d, 0, q.input_utf16, q.input_len);
                if (pnode < 0) return;
                const size_t max_pos = std::min(d->token_left_ids.size(), d->token_right_ids.size());
                reading_buf.assign(q.input_utf16, q.input_utf16 + q.input_len);
                dfsPredictiveLeaves(*d, pnode, reading_buf, max_sym_len,
                    [&](const uint16_t* rptr, int32_t rlen, int32_t term_id) {
                        if (q.input_len > rlen) return;
                        int32_t sr = 0, er = 0;
                        if (!d->getTokenRange(term_id, sr, er)) return;
                        const int32_t pen = completionPenaltyNative(
                            q.input_len, rlen, 1000, /*has_flat=*/false, 0, q.aggressiveness);
                        const bool has_yomi = (rlen > q.input_len);
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = d->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            decodeDictSurface(*d, d->token_node_ids.get(ti), rptr, rlen, surf_tmp);
                            const int32_t ctype = classifySymbolWidthType(
                                base_type, surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()));
                            emitCandidateRecord(
                                out, group_tag, ctype,
                                rlen & 0xFF, /*fullLength=*/-1,
                                static_cast<int32_t>(d->token_word_costs[static_cast<size_t>(ti)]) + pen,
                                d->token_left_ids[static_cast<size_t>(pos_idx)],
                                d->token_right_ids[static_cast<size_t>(pos_idx)],
                                surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                                has_yomi ? rptr : nullptr, has_yomi ? rlen : 0
                            );
                        }
                    });
            };
            collectSymKind(kKindEmoji, q.show_emoji_candidates, kGroupEmoji, 11);
            collectSymKind(kKindEmoticon, q.show_emoticon_candidates, kGroupEmoticon, 12);
            collectSymKind(kKindSymbol, q.show_symbol_candidates, kGroupSymbol, 13);
        }

        // --- Group E: Half-Width Symbol (SYMBOL(4) on NFKC hw_symbol_utf16, type 21 -> {59, 60, 21}) ---
        if (q.kds2 && q.has_hw_symbol_query && q.show_symbol_candidates && q.hw_symbol_utf16 && q.hw_symbol_len > 0) {
            if (const NativeSystemDictionary* sym = q.kds2->activeSection(kKindSymbol)) {
                const int32_t node = traversePathExact(*sym, 0, q.hw_symbol_utf16, q.hw_symbol_len);
                if (node > 0 && sym->yomi_is_leaf.getBit(node)) {
                    const int32_t term_id = sym->yomiGetTermId(node);
                    int32_t sr = 0, er = 0;
                    if (sym->getTokenRange(term_id, sr, er)) {
                        const size_t max_pos = std::min(sym->token_left_ids.size(), sym->token_right_ids.size());
                        const int32_t clamped_orig_len = std::min<int32_t>(q.input_len, 255);
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = sym->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            decodeDictSurface(*sym, sym->token_node_ids.get(ti), q.hw_symbol_utf16, q.hw_symbol_len, surf_tmp);
                            const int32_t ctype = classifySymbolWidthType(
                                21, surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()));
                            emitCandidateRecord(
                                out, kGroupHalfWidthSymbol, ctype,
                                clamped_orig_len, /*fullLength=*/q.input_len,
                                static_cast<int32_t>(sym->token_word_costs[static_cast<size_t>(ti)]),
                                sym->token_left_ids[static_cast<size_t>(pos_idx)],
                                sym->token_right_ids[static_cast<size_t>(pos_idx)],
                                surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                                nullptr, 0
                            );
                        }
                    }
                }
            }
        }

        // --- Group F: READING_CORRECTION(5) (15) & KOTOWAZA(6) (16) (strictly rlen > input_len, L >= 2) ---
        if (q.kds2 && q.input_len >= 2 && can_jp_predict) {
            auto collectStrictPred = [&](int32_t kind, bool toggle_enabled, int32_t group_tag, int32_t ctype) {
                if (!toggle_enabled) return;
                const NativeSystemDictionary* d = q.kds2->activeSection(kind);
                if (!d) return;
                const int32_t pnode = traversePathExact(*d, 0, q.input_utf16, q.input_len);
                if (pnode < 0) return;
                const size_t max_pos = std::min(d->token_left_ids.size(), d->token_right_ids.size());
                reading_buf.assign(q.input_utf16, q.input_utf16 + q.input_len);
                dfsPredictiveLeaves(*d, pnode, reading_buf, max_jp_pred_len,
                    [&](const uint16_t* rptr, int32_t rlen, int32_t term_id) {
                        if (rlen <= q.input_len) return; // deferredPrediction filters it.length > input.length
                        int32_t sr = 0, er = 0;
                        if (!d->getTokenRange(term_id, sr, er)) return;
                        const int32_t pen = completionPenaltyNative(
                            q.input_len, rlen, 8000, /*has_flat=*/false, 0, q.aggressiveness);
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = d->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            decodeDictSurface(*d, d->token_node_ids.get(ti), rptr, rlen, surf_tmp);
                            emitCandidateRecord(
                                out, group_tag, ctype,
                                rlen & 0xFF, /*fullLength=*/-1,
                                static_cast<int32_t>(d->token_word_costs[static_cast<size_t>(ti)]) + pen,
                                d->token_left_ids[static_cast<size_t>(pos_idx)],
                                d->token_right_ids[static_cast<size_t>(pos_idx)],
                                surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                                nullptr, 0
                            );
                        }
                    });
            };
            collectStrictPred(kKindReadingCorrection, q.reading_correction_enabled, kGroupReadingCorrection, 15);
            collectStrictPred(kKindKotowaza, q.proverb_enabled, kGroupKotowaza, 16);
        }

        // --- Group G: Raw ENGLISH_READING(7) Exact Tokens (type = 2) ---
        if (q.kds2 && q.english_reading_enabled && q.input_len > 0) {
            if (const NativeSystemDictionary* er_dict = q.kds2->activeSection(kKindEnglishReading)) {
                const int32_t node = traversePathExact(*er_dict, 0, q.input_utf16, q.input_len);
                if (node > 0 && er_dict->yomi_is_leaf.getBit(node)) {
                    const int32_t term_id = er_dict->yomiGetTermId(node);
                    int32_t sr = 0, er = 0;
                    if (er_dict->getTokenRange(term_id, sr, er)) {
                        const size_t max_pos = std::min(er_dict->token_left_ids.size(), er_dict->token_right_ids.size());
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int16_t pos_idx = er_dict->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            decodeDictSurface(*er_dict, er_dict->token_node_ids.get(ti), q.input_utf16, q.input_len, surf_tmp);
                            emitCandidateRecord(
                                out, kGroupEnglishReading, /*type=*/2,
                                q.input_len & 0xFF, /*fullLength=*/-1,
                                static_cast<int32_t>(er_dict->token_word_costs[static_cast<size_t>(ti)]),
                                er_dict->token_left_ids[static_cast<size_t>(pos_idx)],
                                er_dict->token_right_ids[static_cast<size_t>(pos_idx)],
                                surf_tmp.data(), static_cast<int32_t>(surf_tmp.size()),
                                nullptr, 0
                            );
                        }
                    }
                }
            }
        }
    }

    const bool any_kdc1_enabled =
        q.kdc1 != nullptr &&
        (q.enabled_kdc1_mask[0] | q.enabled_kdc1_mask[1] | q.enabled_kdc1_mask[2]) != 0ULL;

    // --- Group H: KDC1 Classified Predictive (type = 9, yomi = reading, top-4/slot, grouped by candidate fields) ---
    if (!q.classified_exact_only && any_kdc1_enabled && q.input_len >= 1 && can_jp_predict && q.external_mozc_enabled) {
        const NativeKdc1ClassifiedBundle::Depth1Entry* b = nullptr;
        const NativeKdc1ClassifiedBundle::Depth1Entry* e = nullptr;
        if (q.kdc1->bucketFor(q.input_utf16[0], b, e)) {
            const bool has_two = q.input_len >= 2;
            uint32_t w1 = 0, w2 = 0;
            uint64_t m1 = 0, m2 = 0;
            if (has_two) {
                NativeKdc1ClassifiedBundle::computeBloomProbe(q.input_utf16[0], q.input_utf16[1], w1, m1, w2, m2);
            }

            struct RawSlotWin {
                int32_t score;
                int16_t pos_idx;
                int32_t node_id;
                int32_t reading_len;
                uint16_t reading[24];
            };
            struct ClsPredItem {
                std::vector<uint16_t> surface;
                std::vector<uint16_t> yomi;
                int32_t score;
                int16_t left_id;
                int16_t right_id;
                std::vector<int16_t> cat_ordinals;
            };
            std::vector<ClsPredItem> grouped;

            for (const auto* entry = b; entry < e; ++entry) {
                const int32_t slot = entry->slot_idx;
                if (!NativeKdc1ClassifiedBundle::isSlotEnabled(slot, q.enabled_kdc1_mask)) continue;
                if (has_two && !q.kdc1->mayHavePrefix2(slot, w1, m1, w2, m2)) continue;
                const NativeSystemDictionary* d = q.kdc1->activeDict(slot);
                if (!d) continue;
                const int32_t pnode = (q.input_len == 1)
                    ? entry->d1_node
                    : traversePathExact(*d, entry->d1_node, q.input_utf16 + 1, q.input_len - 1);
                if (pnode < 0) continue;

                RawSlotWin slot_top[4];
                int32_t slot_top_cnt = 0;
                const int16_t cat_ord = q.kdc1->categoryOrdinal(slot);
                const size_t max_pos = std::min(d->token_left_ids.size(), d->token_right_ids.size());
                reading_buf.assign(q.input_utf16, q.input_utf16 + q.input_len);
                dfsPredictiveLeaves(*d, pnode, reading_buf, max_jp_pred_len,
                    [&](const uint16_t* rptr, int32_t rlen, int32_t term_id) {
                        if (rlen <= q.input_len || rlen > 24) return;
                        int32_t sr = 0, er = 0;
                        if (!d->getTokenRange(term_id, sr, er)) return;
                        const int32_t pen = completionPenaltyNative(
                            q.input_len, rlen, 1500, /*has_flat=*/false, 0, q.aggressiveness);
                        for (int32_t ti = sr; ti < er; ++ti) {
                            const int32_t sc = static_cast<int32_t>(d->token_word_costs[static_cast<size_t>(ti)]) + pen;
                            if (slot_top_cnt == 4 && sc >= slot_top[3].score) continue;
                            const int16_t pos_idx = d->token_pos_indices[static_cast<size_t>(ti)];
                            if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                            int32_t ins = slot_top_cnt;
                            while (ins > 0 && sc < slot_top[ins - 1].score) --ins;
                            if (ins < 4) {
                                const int32_t move_end = std::min<int32_t>(slot_top_cnt, 3);
                                for (int32_t mv = move_end; mv > ins; --mv) {
                                    slot_top[mv] = slot_top[mv - 1];
                                }
                                slot_top[ins].score = sc;
                                slot_top[ins].pos_idx = pos_idx;
                                slot_top[ins].node_id = d->token_node_ids.get(ti);
                                slot_top[ins].reading_len = rlen;
                                std::memcpy(slot_top[ins].reading, rptr, static_cast<size_t>(rlen) * sizeof(uint16_t));
                                if (slot_top_cnt < 4) ++slot_top_cnt;
                            }
                        }
                    });

                for (int32_t wi = 0; wi < slot_top_cnt; ++wi) {
                    const RawSlotWin& win = slot_top[wi];
                    q.kdc1->decodeSurface(slot, win.node_id, win.reading, win.reading_len, surf_tmp);
                    const int16_t lid = d->token_left_ids[static_cast<size_t>(win.pos_idx)];
                    const int16_t rid = d->token_right_ids[static_cast<size_t>(win.pos_idx)];
                    bool merged = false;
                    for (auto& g : grouped) {
                        if (g.score == win.score &&
                            g.left_id == lid &&
                            g.right_id == rid &&
                            g.surface == surf_tmp &&
                            static_cast<int32_t>(g.yomi.size()) == win.reading_len &&
                            std::memcmp(g.yomi.data(), win.reading, static_cast<size_t>(win.reading_len) * sizeof(uint16_t)) == 0) {
                            if (std::find(g.cat_ordinals.begin(), g.cat_ordinals.end(), cat_ord) == g.cat_ordinals.end()) {
                                g.cat_ordinals.push_back(cat_ord);
                            }
                            merged = true;
                            break;
                        }
                    }
                    if (!merged) {
                        ClsPredItem item;
                        item.surface = surf_tmp;
                        item.yomi.assign(win.reading, win.reading + win.reading_len);
                        item.score = win.score;
                        item.left_id = lid;
                        item.right_id = rid;
                        item.cat_ordinals.push_back(cat_ord);
                        grouped.push_back(std::move(item));
                    }
                }
            }

            for (const auto& g : grouped) {
                const int32_t cat_slice = appendCategorySlice(out, g.cat_ordinals.data(), g.cat_ordinals.size());
                emitCandidateRecord(
                    out, kGroupClassifiedPred, /*type=*/9,
                    static_cast<int32_t>(g.yomi.size()) & 0xFF,
                    /*fullLength=*/-1, g.score, g.left_id, g.right_id,
                    g.surface.data(), static_cast<int32_t>(g.surface.size()),
                    g.yomi.data(), static_cast<int32_t>(g.yomi.size()),
                    /*flags=*/0, cat_slice
                );
            }
        }
    }

    // --- Group I: KDC1 Classified Whole-Input Exact (ClassifiedExactCandidates + FindPath.scoreWholeInputCandidate) ---
    if (!q.classified_pred_only && any_kdc1_enabled && q.input_len >= 1 && q.conn != nullptr) {
        const NativeKdc1ClassifiedBundle::Depth1Entry* b = nullptr;
        const NativeKdc1ClassifiedBundle::Depth1Entry* e = nullptr;
        if (q.kdc1->bucketFor(q.input_utf16[0], b, e)) {
            const bool is_single = (q.input_len == 1);
            uint32_t w1 = 0, w2 = 0;
            uint64_t m1 = 0, m2 = 0;
            if (!is_single) {
                NativeKdc1ClassifiedBundle::computeBloomProbe(q.input_utf16[0], q.input_utf16[1], w1, m1, w2, m2);
            }

            struct WholeExactEntry {
                std::vector<uint16_t> surface;
                int32_t score;
                int16_t left_id;
                int16_t right_id;
                bool standalone;
                bool selected_sys_ngram;
                std::vector<int16_t> cat_ordinals;
            };
            std::vector<WholeExactEntry> exact_matches;

            const bool has_ngram = (q.sys_ngram != nullptr && !q.sys_ngram->empty());
            std::vector<uint8_t> ngram_qbuf;
            std::vector<uint8_t> ngram_rbuf;

            for (const auto* entry = b; entry < e; ++entry) {
                const int32_t slot = entry->slot_idx;
                if (!NativeKdc1ClassifiedBundle::isSlotEnabled(slot, q.enabled_kdc1_mask)) continue;
                const NativeSystemDictionary* d = q.kdc1->activeDict(slot);
                if (!d) continue;
                int32_t node = -1;
                if (is_single) {
                    node = entry->is_leaf ? entry->d1_node : -1;
                } else {
                    if (!q.kdc1->mayHavePrefix2(slot, w1, m1, w2, m2)) continue;
                    node = traversePathExact(*d, entry->d1_node, q.input_utf16 + 1, q.input_len - 1);
                }
                if (node <= 0 || !d->yomi_is_leaf.getBit(node)) continue;
                const int32_t term_id = d->yomiGetTermId(node);
                int32_t sr = 0, er = 0;
                if (!d->getTokenRange(term_id, sr, er)) continue;

                const int16_t cat_ord = q.kdc1->categoryOrdinal(slot);
                const size_t max_pos = std::min(d->token_left_ids.size(), d->token_right_ids.size());

                for (int32_t ti = sr; ti < er; ++ti) {
                    const int16_t pos_idx = d->token_pos_indices[static_cast<size_t>(ti)];
                    if (pos_idx < 0 || static_cast<size_t>(pos_idx) >= max_pos) continue;
                    const int16_t lid = d->token_left_ids[static_cast<size_t>(pos_idx)];
                    const int16_t rid = d->token_right_ids[static_cast<size_t>(pos_idx)];
                    const int32_t word_cost = static_cast<int32_t>(d->token_word_costs[static_cast<size_t>(ti)]);
                    q.kdc1->decodeSurface(slot, d->token_node_ids.get(ti), q.input_utf16, q.input_len, surf_tmp);
                    const int32_t slen = static_cast<int32_t>(surf_tmp.size());

                    int32_t adj_score = word_cost;
                    if (q.bunsetsu && q.mozc_seg != nullptr && q.mozc_seg->isReady()) {
                        const int32_t pre_pen = shouldZeroWholeInputPrefixPenalty(
                            q.input_utf16, q.input_len, surf_tmp.data(), slen
                        ) ? 0 : q.mozc_seg->prefixPenalty(lid);
                        adj_score += pre_pen + q.mozc_seg->suffixPenalty(rid);
                    }
                    const int32_t scored_cost =
                        q.conn->cost(0, lid) + adj_score + q.conn->cost(rid, 0);

                    bool standalone = false;
                    bool sys_matched = false;
                    if (has_ngram) {
                        if (ngram_qbuf.empty()) {
                            const size_t cap = static_cast<size_t>(std::max(64, q.sys_ngram->maxKeyBytes() + 32));
                            ngram_qbuf.resize(cap);
                            ngram_rbuf.resize(cap * 16u);
                        }
                        const SysNgramNodeView nv{0, q.input_len, lid, surf_tmp.data(), slen};
                        standalone = q.sys_ngram->matchesStandaloneNode(
                            nv, q.input_utf16, q.input_len, ngram_qbuf.data(), ngram_rbuf.data());
                        sys_matched = standalone ||
                            (q.bunsetsu && q.sys_ngram->matchesSingleNode(nv, ngram_qbuf.data(), ngram_rbuf.data()));
                    }

                    // Exact ClassifiedExactCandidates.kt:113-124 state machine
                    WholeExactEntry* prev = nullptr;
                    for (auto& ex : exact_matches) {
                        if (ex.surface == surf_tmp) {
                            prev = &ex;
                            break;
                        }
                    }
                    if (!prev) {
                        WholeExactEntry created;
                        created.surface = surf_tmp;
                        created.score = scored_cost;
                        created.left_id = lid;
                        created.right_id = rid;
                        created.standalone = standalone;
                        created.selected_sys_ngram = standalone || sys_matched;
                        created.cat_ordinals.push_back(cat_ord);
                        exact_matches.push_back(std::move(created));
                    } else {
                        if (std::find(prev->cat_ordinals.begin(), prev->cat_ordinals.end(), cat_ord) == prev->cat_ordinals.end()) {
                            prev->cat_ordinals.push_back(cat_ord);
                        }
                        if (scored_cost < prev->score) {
                            prev->score = scored_cost;
                            prev->left_id = lid;
                            prev->right_id = rid;
                            prev->selected_sys_ngram = sys_matched;
                        }
                        prev->standalone = prev->standalone || standalone;
                        if (prev->standalone) {
                            prev->selected_sys_ngram = true;
                        }
                    }
                }
            }

            for (const auto& ex : exact_matches) {
                const int32_t cat_slice = appendCategorySlice(out, ex.cat_ordinals.data(), ex.cat_ordinals.size());
                const int32_t flags = (ex.standalone ? 1 : 0) | (ex.selected_sys_ngram ? 2 : 0);
                emitCandidateRecord(
                    out, kGroupClassifiedExact, /*type=*/1,
                    q.input_len & 0xFF, /*fullLength=*/-1,
                    ex.score, ex.left_id, ex.right_id,
                    ex.surface.data(), static_cast<int32_t>(ex.surface.size()),
                    q.input_utf16, q.input_len,
                    flags, cat_slice
                );
            }
        }
    }
}

} // namespace converter_native
