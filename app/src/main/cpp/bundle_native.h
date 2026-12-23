#pragma once

#include "converter_native.h"
#include "louds_native.h"
#include "system_ngram_native.h"

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace converter_native {

// CompactDictionaryKind ordinals matching CompactSystemDictionary.kt
enum CompactDictKind : int32_t {
    kKindSystem = 0,
    kKindSingleKanji = 1,
    kKindEmoji = 2,
    kKindEmoticon = 3,
    kKindSymbol = 4,
    kKindReadingCorrection = 5,
    kKindKotowaza = 6,
    kKindEnglishReading = 7,
    kNumCompactDictKinds = 8,
};

/**
 * Immutable multi-dictionary KDS2 bundle owning a single page-aligned mmap over
 * `system.compact.kdict` (or per-kind uploaded override sections for unit tests /
 * DictionaryOverrideStore). Zero-copy, 100% const during concurrent read queries.
 */
class NativeKds2Bundle {
public:
    NativeKds2Bundle();
    ~NativeKds2Bundle();

    NativeKds2Bundle(const NativeKds2Bundle&) = delete;
    NativeKds2Bundle& operator=(const NativeKds2Bundle&) = delete;

    uint64_t instanceId() const { return instance_id_; }

    bool loadFromMappedFd(
        int fd,
        int64_t offset,
        int64_t length,
        const int16_t* override_left_ids = nullptr,
        const int16_t* override_right_ids = nullptr,
        size_t override_pos_count = 0
    );

    void setKindOverride(int32_t kind, const NativeSystemDictionary* dict_override) {
        if (kind >= 0 && kind < kNumCompactDictKinds) {
            override_sections_[kind] = dict_override;
        }
    }

    void setKindDisabled(int32_t kind, bool disabled) {
        if (kind >= 0 && kind < kNumCompactDictKinds) {
            kind_disabled_[kind] = disabled;
        }
    }

    const NativeSystemDictionary* activeSection(int32_t kind) const {
        if (kind < 0 || kind >= kNumCompactDictKinds || kind_disabled_[kind]) return nullptr;
        if (override_sections_[kind] != nullptr) return override_sections_[kind];
        return has_mapped_[kind] ? &mapped_sections_[kind] : nullptr;
    }

    const uint8_t* sharedLeftBytes() const { return shared_left_bytes_; }
    const uint8_t* sharedRightBytes() const { return shared_right_bytes_; }
    size_t sharedPosCount() const { return shared_pos_count_; }

private:
    void releaseMmap();

    uint64_t instance_id_ = 0;
    void* mmap_addr_ = nullptr;
    size_t mmap_len_ = 0;

    const uint8_t* shared_left_bytes_ = nullptr;
    const uint8_t* shared_right_bytes_ = nullptr;
    size_t shared_pos_count_ = 0;

    NativeSystemDictionary mapped_sections_[kNumCompactDictKinds];
    bool has_mapped_[kNumCompactDictKinds] = {};
    const NativeSystemDictionary* override_sections_[kNumCompactDictKinds] = {};
    bool kind_disabled_[kNumCompactDictKinds] = {};
};

/**
 * Immutable KDC1 Classified Dictionary Bundle (up to 160 taxonomic slots ordered strictly
 * by Kotlin `ClassifiedDictionaries.all`) with eagerly constructed depth-1 inverted LUT
 * and 2048-bit 2-char Bloom filters (`~86 KiB` total, 100% const under concurrent reads).
 */
class NativeKdc1ClassifiedBundle {
public:
    static constexpr int32_t kMaxSlots = 160;
    static constexpr int32_t kBloomWords = 32; // 32 x 64 = 2048 bits

    struct Depth1Entry {
        uint16_t slot_idx;
        uint8_t is_leaf;
        uint8_t pad;
        int32_t d1_node;
    };

    struct LiteralSurfaceOverride {
        int32_t slot_idx;
        int32_t node_id; // -1 or -2
        std::vector<uint16_t> reading;
        std::vector<uint16_t> surface;
    };

    NativeKdc1ClassifiedBundle();
    ~NativeKdc1ClassifiedBundle();

    NativeKdc1ClassifiedBundle(const NativeKdc1ClassifiedBundle&) = delete;
    NativeKdc1ClassifiedBundle& operator=(const NativeKdc1ClassifiedBundle&) = delete;

    uint64_t instanceId() const { return instance_id_; }
    int32_t numSlots() const { return num_slots_; }

    int16_t categoryOrdinal(int32_t slot_idx) const {
        return (slot_idx >= 0 && slot_idx < num_slots_) ? category_ordinal_[slot_idx] : static_cast<int16_t>(-1);
    }

    const NativeSystemDictionary* activeDict(int32_t slot_idx) const {
        if (slot_idx < 0 || slot_idx >= num_slots_ || slot_disabled_[slot_idx]) return nullptr;
        if (override_sections_[slot_idx] != nullptr) return override_sections_[slot_idx];
        return has_mapped_[slot_idx] ? &mapped_sections_[slot_idx] : nullptr;
    }

    bool load(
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
    );

    bool bucketFor(uint16_t ch, const Depth1Entry*& out_begin, const Depth1Entry*& out_end) const;

    bool hasAnyEnabledDepth1(uint16_t ch, const uint64_t enabled_mask[3]) const {
        const Depth1Entry* b = nullptr;
        const Depth1Entry* e = nullptr;
        if (!bucketFor(ch, b, e)) return false;
        for (const Depth1Entry* p = b; p < e; ++p) {
            if (isSlotEnabled(p->slot_idx, enabled_mask)) return true;
        }
        return false;
    }

    static inline bool isSlotEnabled(int32_t slot_idx, const uint64_t mask[3]) {
        if (static_cast<uint32_t>(slot_idx) >= static_cast<uint32_t>(kMaxSlots)) return false;
        return ((mask[slot_idx >> 6] >> (slot_idx & 63)) & 1ULL) != 0ULL;
    }

    static inline uint32_t bloomHash1(uint16_t c0, uint16_t c1) {
        const uint32_t key = (static_cast<uint32_t>(c0) << 16) | static_cast<uint32_t>(c1);
        return (key * 0x9E3779B9u) >> 21;
    }

    static inline uint32_t bloomHash2(uint16_t c0, uint16_t c1) {
        const uint32_t key = (static_cast<uint32_t>(c0) << 16) | static_cast<uint32_t>(c1);
        return ((key ^ (key >> 13)) * 0x85EBCA77u) >> 21;
    }

    static inline void computeBloomProbe(
        uint16_t c0,
        uint16_t c1,
        uint32_t& w1,
        uint64_t& m1,
        uint32_t& w2,
        uint64_t& m2
    ) {
        const uint32_t h1 = bloomHash1(c0, c1);
        const uint32_t h2 = bloomHash2(c0, c1);
        w1 = h1 >> 6;
        m1 = 1ULL << (h1 & 63u);
        w2 = h2 >> 6;
        m2 = 1ULL << (h2 & 63u);
    }

    inline bool mayHavePrefix2(
        int32_t slot_idx,
        uint32_t w1,
        uint64_t m1,
        uint32_t w2,
        uint64_t m2
    ) const {
        const uint64_t* b = bloom2_[slot_idx];
        return ((b[w1] & m1) != 0ULL) && ((b[w2] & m2) != 0ULL);
    }

    void decodeSurface(
        int32_t slot_idx,
        int32_t token_node_id,
        const uint16_t* reading,
        int32_t reading_len,
        std::vector<uint16_t>& out
    ) const;

private:
    struct OtherCharRange {
        uint16_t ch;
        int32_t begin_idx;
        int32_t end_idx;
    };

    struct SlotLiteral {
        int32_t node_id;
        std::vector<uint16_t> reading;
        std::vector<uint16_t> surface;
    };

    void releaseMmap();
    void buildImmutableSearchIndex();

    static constexpr uint16_t kKanaMin = 0x3040;
    static constexpr uint16_t kKanaMax = 0x30FF;
    static constexpr size_t kKanaCount = (kKanaMax - kKanaMin) + 1;
    static constexpr uint16_t kAsciiMin = 0x0020;
    static constexpr uint16_t kAsciiMax = 0x007F;
    static constexpr size_t kAsciiCount = (kAsciiMax - kAsciiMin) + 1;

    uint64_t instance_id_ = 0;
    void* mmap_addr_ = nullptr;
    size_t mmap_len_ = 0;
    int32_t num_slots_ = 0;

    int16_t category_ordinal_[kMaxSlots] = {};
    NativeSystemDictionary mapped_sections_[kMaxSlots];
    bool has_mapped_[kMaxSlots] = {};
    const NativeSystemDictionary* override_sections_[kMaxSlots] = {};
    bool slot_disabled_[kMaxSlots] = {};
    std::vector<SlotLiteral> slot_literals_[kMaxSlots];

    uint64_t bloom2_[kMaxSlots][kBloomWords] = {};
    int32_t kana_bucket_begin_[kKanaCount] = {};
    int32_t kana_bucket_end_[kKanaCount] = {};
    int32_t ascii_bucket_begin_[kAsciiCount] = {};
    int32_t ascii_bucket_end_[kAsciiCount] = {};
    std::vector<OtherCharRange> other_buckets_;
    std::vector<Depth1Entry> bucket_entries_;
};

/**
 * Exact C++17 port of `KanaFlickLayout` + `LOUDSWithTermId.resolveEffectiveTypoCandidates`.
 * Precomputes thread-safe immutable LUTs for non-spatial queries (0 ns, 0 alloc) and runs
 * strict IEEE-754 `-fno-fast-math` float resolution when `SpatialCharPrior` is provided.
 */
struct NativeEffectiveTypoCand {
    uint16_t ch;
    int32_t packed; // (deltaOmission << 16) | (deltaSlip << 1) | (spatiallySupported ? 1 : 0)

    inline int32_t deltaOmission() const { return (packed >> 16) & 0xFFFF; }
    inline int32_t deltaSlip() const { return (packed >> 1) & 0x7FFF; }
    inline bool spatiallySupported() const { return (packed & 1) != 0; }
    inline int32_t rankKey() const { return deltaSlip() + deltaOmission() * 45; }
};

struct NativeSpatialPriorSlice {
    bool present = false;
    bool is_clean_center = false;
    float committed_prob = 1.0f;
    const uint16_t* alt_chars = nullptr;
    const float* alt_probs = nullptr;
    int32_t alt_count = 0;
};

class KanaFlickTypoResolver {
public:
    static void resolveForChar(
        uint16_t ch,
        bool allow_omission_combo,
        int32_t max_slip_penalty,
        const NativeSpatialPriorSlice* spatial_prior,
        std::vector<NativeEffectiveTypoCand>& out
    );

    static void packForInput(
        const uint16_t* input_u16,
        int32_t len,
        bool allow_omission_combo,
        int32_t max_slip_penalty,
        const NativeSpatialPriorSlice* spatial_priors, // nullable; if non-null, array of size len
        std::vector<int32_t>& out_offsets,
        std::vector<uint16_t>& out_ch,
        std::vector<int32_t>& out_packed
    );
};

/**
 * Single-call C++ post-lattice candidate collector replacing 10+ pure-Kotlin LOUDS
 * dictionary traversals in `KanaKanjiEngine.kt` with zero `jstring` allocations.
 */
enum PostLatticeGroupTag : int32_t {
    kGroupSysPred = 0,
    kGroupYomiPart = 1,
    kGroupSingleKanji = 2,
    kGroupEmoji = 3,
    kGroupEmoticon = 4,
    kGroupSymbol = 5,
    kGroupHalfWidthSymbol = 6,
    kGroupReadingCorrection = 7,
    kGroupKotowaza = 8,
    kGroupEnglishReading = 9,
    kGroupClassifiedPred = 10,
    kGroupClassifiedExact = 11,
};

struct PostLatticeQuery {
    const NativeKds2Bundle* kds2 = nullptr;
    const NativeSystemDictionary* fallback_sys_dict = nullptr;
    const NativeSystemDictionary* sys_user_dict = nullptr;
    const NativeKdc1ClassifiedBundle* kdc1 = nullptr;
    const NativeConnectionMatrix* conn = nullptr;
    const NativeMozcSegmenter* mozc_seg = nullptr;
    const NativeSystemNgramDictionary* sys_ngram = nullptr;

    const uint16_t* input_utf16 = nullptr;
    int32_t input_len = 0;

    const uint16_t* hw_symbol_utf16 = nullptr;
    int32_t hw_symbol_len = 0;
    bool has_hw_symbol_query = false;

    uint64_t enabled_kdc1_mask[3] = {0ULL, 0ULL, 0ULL};

    // Flags & PredictionConfig parameters
    bool bunsetsu = false;
    bool omit_sys_pred = false; // True for WithoutPrediction entrypoints
    bool classified_pred_only = false; // True for standalone getClassifiedCandidates()
    bool classified_exact_only = false; // True for standalone mergeClassifiedExactCandidates()
    bool japanese_prediction_enabled = true;
    bool system_dict_enabled = true;
    bool sys_user_dict_enabled = true;
    bool reading_correction_enabled = true;
    bool proverb_enabled = true;
    bool external_mozc_enabled = true;
    bool symbol_emoji_enabled = true;
    bool show_symbol_candidates = true;
    bool show_emoji_candidates = true;
    bool show_emoticon_candidates = true;
    bool english_reading_enabled = false;
    int32_t min_input_len = 3;
    int32_t system_candidate_limit = 4;
    int32_t lookahead_count = 3;
    int32_t aggressiveness = 1; // 0 = CONSERVATIVE, 1 = STANDARD, 2 = AGGRESSIVE
    uint32_t cached_yomi_prefix_mask = 0; // Bit k in 1..15: strict prefix length k cached in Kotlin
};

struct PostLatticeOutput {
    std::vector<uint16_t> surface_u16;
    std::vector<int32_t> surface_offsets; // size = count + 1
    std::vector<uint16_t> yomi_u16;
    std::vector<int32_t> yomi_offsets;    // size = count + 1 (empty slice => yomi == null)
    // 6 ints per candidate:
    //   [0] = groupTag (PostLatticeGroupTag)
    //   [1] = (type & 0xFF) | ((length & 0xFF) << 8) | ((flags & 0xFFFF) << 16)
    //         where flags bit0 = standaloneUnigramMatched, bit1 = selectedSetSysNgramMatched
    //   [2] = fullLength (-1 or input_len)
    //   [3] = score
    //   [4] = (leftId << 16) | (rightId & 0xFFFF)
    //   [5] = catSliceIdx (-1 if no dictionaryCategories, else index into cat_offsets)
    std::vector<int32_t> cand_meta;
    std::vector<int32_t> cat_offsets;  // size = num_cat_slices + 1
    std::vector<int32_t> cat_ordinals; // DictionaryCategory.ordinal values
    uint32_t matched_yomi_prefix_mask = 0; // Bit k in 1..15: strict prefix length k is a SYSTEM leaf

    void clear() {
        surface_u16.clear();
        surface_offsets.clear();
        surface_offsets.push_back(0);
        yomi_u16.clear();
        yomi_offsets.clear();
        yomi_offsets.push_back(0);
        cand_meta.clear();
        cat_offsets.clear();
        cat_offsets.push_back(0);
        cat_ordinals.clear();
        matched_yomi_prefix_mask = 0;
    }
};

void collectPostLatticeCandidates(const PostLatticeQuery& q, PostLatticeOutput& out);

} // namespace converter_native
