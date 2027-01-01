#pragma once

#include "louds_native.h"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

namespace converter_native::boundary {

// ---------------------------------------------------------------------------
// Shared SMBD v1 constants (must match v1 container)
// ---------------------------------------------------------------------------
constexpr uint32_t kSmbdMagicLe = 0x44424D53u;  // "SMBD"
constexpr uint32_t kSmbdVersion = 1u;
constexpr uint32_t kSmbdVersionV2 = 2u;
constexpr uint32_t kSmblMagicLe = 0x4C424D53u;  // "SMBL"
constexpr uint32_t kHeaderSize = 64u;
constexpr uint32_t kNumSections = 6u;
constexpr uint32_t kNumSectionsV2 = 8u;
constexpr uint32_t kSectionEntrySize = 16u;
constexpr uint32_t kDataStartOffset = kHeaderSize + kNumSections * kSectionEntrySize;
constexpr uint32_t kDataStartOffsetV2 = kHeaderSize + kNumSectionsV2 * kSectionEntrySize;  // 192

// v1 sections
constexpr uint32_t kSecTcnCrf = 0u;
constexpr uint32_t kSecEnLouds = 1u;
constexpr uint32_t kSecJaLouds = 2u;
constexpr uint32_t kSecMicroLm = 3u;
constexpr uint32_t kSecCanonical = 4u;
constexpr uint32_t kSecMetadataJson = 5u;

// v2 sections (must match tools/boundary_v2/spec.py)
constexpr uint32_t kSecV2NgramHash = 0u;
constexpr uint32_t kSecV2CtxHash = 1u;
constexpr uint32_t kSecV2Conformer = 2u;
constexpr uint32_t kSecV2SemiMarkov = 3u;
constexpr uint32_t kSecV2MicroLm = 4u;
constexpr uint32_t kSecV2Canonical = 5u;
constexpr uint32_t kSecV2AuxLouds = 6u;
constexpr uint32_t kSecV2MetadataJson = 7u;

constexpr uint32_t kVocabSize = 72u;
constexpr uint32_t kDEmb = 24u;
constexpr uint32_t kNumFeatures = 22u;
constexpr uint32_t kNumFeaturesV2 = 29u;
constexpr uint32_t kInputDim = kDEmb + kNumFeatures;  // 46
constexpr uint32_t kNumTags = 6u;
constexpr uint32_t kNumClassesV2 = 3u;

constexpr int32_t kMaxCtxLen = 16;
constexpr int32_t kMaxWindowLen = 64;
constexpr int32_t kMaxWindowLenV2 = 96;
constexpr int32_t kMaxSpanLenV2 = 96;
constexpr int32_t kSlidingStride = 48;
constexpr int32_t kSlidingMargin = 8;
constexpr int32_t kSlidingStrideV2 = 72;
constexpr int32_t kSlidingMarginV2 = 12;
constexpr int32_t kMaxRawLen = 256;

constexpr uint32_t kEnLmAlpha = 28u;
constexpr uint32_t kJaLmAlpha = 88u;
constexpr uint32_t kEnLmAlphaV2 = 27u;
constexpr uint32_t kEn4GramSizeV2 = 27u * 27u * 27u * 27u;  // 531,441
constexpr uint32_t kJa2GramSizeV2 = 88u * 88u;              // 7,744
constexpr uint32_t kJa3GramMaxEntriesV2 = 32768u;

constexpr uint8_t kEnMetaFreqMask = 0x0Fu;
constexpr uint8_t kEnMetaDualValid = 1u << 4;
constexpr uint8_t kEnMetaJaLoan = 1u << 5;
constexpr uint8_t kEnMetaTech = 1u << 6;
constexpr uint8_t kEnMetaHasCanon = 1u << 7;

constexpr uint32_t kModelFlagHasLexicon = 1u << 0;
constexpr uint32_t kModelFlagRuleOnly = 1u << 1;
constexpr uint32_t kModelFlagQatInt8 = 1u << 2;
constexpr uint32_t kModelFlagHasNgramHash = 1u << 3;
constexpr uint32_t kModelFlagHasCtxHash = 1u << 4;
constexpr uint32_t kModelFlagSemiMarkov = 1u << 5;

constexpr size_t kMaxDynamicRules = 4096u;
constexpr size_t kMaxDynamicKeyLen = 48u;
constexpr float kSoftBonusClamp = 6.0f;

// BIO tag constants (v1)
enum BioTag : uint8_t {
    kTagBRo = 0,
    kTagIRo = 1,
    kTagBEn = 2,
    kTagIEn = 3,
    kTagBSym = 4,
    kTagISym = 5,
};

enum class SpanLang : uint8_t {
    RO = 0,
    EN = 1,
    SYM = 2,
};

enum class RuleStrength : uint8_t {
    HARD = 1,
    SOFT = 2,
};

enum class RuleMatchScope : uint8_t {
    EXACT_ONLY = 1,
    SEGMENT_BOUNDARY = 2,
    ANY_SUBSTRING = 3,
};

struct DynamicRuleEntry {
    std::string key;                 // ASCII key (lowercased internally, len 1..48)
    SpanLang target_lang = SpanLang::EN;
    RuleStrength strength = RuleStrength::HARD;
    RuleMatchScope match_scope = RuleMatchScope::SEGMENT_BOUNDARY;
    float soft_delta = 0.0f;         // Used when strength == SOFT, clamped to [-6, +6]
    int64_t updated_at_ms = 0;       // Tie-breaker for overlapping HARD rules
    std::string canonical_display;   // Optional exact surface override
};

struct SpanResult {
    int32_t start = 0;
    int32_t end = 0;
    SpanLang lang = SpanLang::RO;
    bool locked_by_hard_rule = false;
    int32_t matched_rule_index = -1;
};

struct SegmentOptions {
    int32_t prev_tail_start = -1;
    SpanLang prev_tail_lang = SpanLang::RO;
    float sticky_bonus = 0.0f;
    const float* custom_romaji_valid = nullptr; // Optional length == raw.size()
    const std::atomic<int64_t>* cancel_revision = nullptr;
    int64_t expected_revision = 0;
    bool force_scalar_for_test = false;
    bool compute_top2 = true;
    bool compute_marginals = false; // v2: populate boundary_probs & char_lang_probs
};

struct SegmentResult {
    bool ok = false;
    bool cancelled = false;
    std::vector<uint8_t> top1_tags;
    std::vector<SpanResult> top1_spans;
    float top1_score = 0.0f;

    bool has_top2 = false;
    std::vector<uint8_t> top2_tags;
    std::vector<SpanResult> top2_spans;
    float top2_score = 0.0f;

    float calibrated_margin = 0.0f;  // (top1_score - top2_score) / temperature
    std::vector<float> emissions;    // v1: [raw_len * 6]

    // v2 interoperable outputs (for downstream/upstream separate typo correction model)
    std::vector<float> boundary_probs;  // [max(0, raw_len - 1)] switch probability at gap t|t+1
    std::vector<float> char_lang_probs; // [raw_len * 3] RO, EN, SYM marginal probs
};

// ---------------------------------------------------------------------------
// Zero-copy LOUDS Succinct Lexicon
// ---------------------------------------------------------------------------
class BoundaryLoudsLexicon {
public:
    bool attachSection(const uint8_t* data, size_t size);
    bool isLoaded() const { return loaded_; }
    uint32_t numNodes() const { return num_nodes_; }
    uint32_t numWords() const { return num_words_; }

    int32_t findChild(int32_t node_id, uint8_t label) const;
    int32_t stepSeq(const uint8_t* seq, size_t len) const;
    bool lookupMeta(int32_t node_id, uint8_t& out_meta) const;
    int32_t exactLookup(const uint8_t* seq, size_t len, uint8_t* out_meta = nullptr) const;
    bool hasPrefix(const uint8_t* seq, size_t len) const {
        return stepSeq(seq, len) >= 1;
    }

private:
    bool loaded_ = false;
    uint32_t num_nodes_ = 0;
    uint32_t num_words_ = 0;
    NativeSuccinctBitVector lbs_;
    NativeSuccinctBitVector is_word_;
    const uint8_t* labels_ = nullptr;
    const uint8_t* word_meta_ = nullptr;
};

// ---------------------------------------------------------------------------
// Canonical casing tables (v1 indexed by word_id; v2 standalone binary search)
// ---------------------------------------------------------------------------
class BoundaryCanonicalTable {
public:
    bool attachSection(const uint8_t* data, size_t size);
    std::string_view lookupByWordId(int32_t word_id) const;
    uint32_t count() const { return count_; }

private:
    uint32_t count_ = 0;
    const uint8_t* keys_bytes_ = nullptr;
    const uint8_t* offsets_bytes_ = nullptr;
    const uint8_t* blob_ = nullptr;
    size_t blob_size_ = 0;
};

class CanonicalTableV2 {
public:
    bool attachSection(const uint8_t* data, size_t size);
    std::string_view lookup(std::string_view lower_word) const;
    uint32_t count() const { return count_; }

private:
    uint32_t count_ = 0;
    const uint8_t* key_offs_bytes_ = nullptr;
    const uint8_t* val_offs_bytes_ = nullptr;
    const char* key_blob_ = nullptr;
    size_t key_blob_size_ = 0;
    const char* val_blob_ = nullptr;
    size_t val_blob_size_ = 0;
};

// ---------------------------------------------------------------------------
// Statistical Micro-LMs (v1: EN 3g + JA 2g; v2: EN 4g + JA 2g/3g)
// ---------------------------------------------------------------------------
class BoundaryMicroLm {
public:
    bool attachSection(const uint8_t* data, size_t size);
    bool isLoaded() const { return loaded_; }
    double enScoreD(uint8_t c0, uint8_t c1, uint8_t c2) const;
    double jaScoreD(uint8_t prev_h, uint8_t cur_h) const;
    float enScore(uint8_t c0, uint8_t c1, uint8_t c2) const;
    float jaScore(uint8_t prev_h, uint8_t cur_h) const;

private:
    bool loaded_ = false;
    const uint8_t* en_3gram_ = nullptr;
    const uint8_t* ja_2gram_ = nullptr;
};

class MicroLmV2View {
public:
    bool attachSection(const uint8_t* data, size_t size);
    bool isLoaded() const { return loaded_; }
    double enScoreD(uint8_t c0, uint8_t c1, uint8_t c2, uint8_t c3) const;
    double jaScoreD(uint8_t h0, uint8_t h1, uint8_t h2) const;

private:
    bool loaded_ = false;
    const uint8_t* en_4gram_ = nullptr;
    const uint8_t* ja_2gram_ = nullptr;
    uint32_t num_ja_3gram_ = 0;
    const uint8_t* ja_3gram_keys_bytes_ = nullptr;
    const uint8_t* ja_3gram_vals_ = nullptr;
};

// ---------------------------------------------------------------------------
// Row-wise INT8 quantized hash embedding view (v2)
// ---------------------------------------------------------------------------
struct RowQuantHashTableView {
    uint32_t buckets = 0;
    uint32_t dim = 0;
    const uint8_t* scales_bytes = nullptr;
    const int8_t* weights = nullptr;

    bool isLoaded() const { return buckets > 0 && dim > 0 && scales_bytes && weights; }
};

// ---------------------------------------------------------------------------
// Dynamic Rule Automaton (Immutable RCU snapshot, Aho-Corasick)
// ---------------------------------------------------------------------------
class DynamicRuleAutomaton {
public:
    struct Match {
        int32_t start = 0;
        int32_t end = 0;
        int32_t rule_index = -1;
    };

    static std::shared_ptr<const DynamicRuleAutomaton> build(
        const std::vector<DynamicRuleEntry>& entries
    );

    size_t ruleCount() const { return rules_.size(); }
    const DynamicRuleEntry& ruleAt(int32_t idx) const { return rules_[static_cast<size_t>(idx)]; }

    void findAcceptedMatches(
        std::string_view raw_ascii,
        const BoundaryLoudsLexicon* en_lex,
        std::vector<Match>& out_matches,
        std::vector<int32_t>& out_ac_scratch
    ) const;

private:
    struct AcNode {
        int32_t fail = 0;
        int32_t next_output = -1;
        int32_t first_output = -1;
        uint32_t child_start = 0;
        uint16_t child_count = 0;
    };

    int32_t stepChild(int32_t node, uint8_t sym) const;

    std::vector<DynamicRuleEntry> rules_;
    std::vector<AcNode> nodes_;
    std::vector<uint8_t> edge_syms_;
    std::vector<int32_t> edge_dsts_;
    std::vector<int32_t> output_rule_ids_;
    std::vector<int32_t> output_prev_;
};

// ---------------------------------------------------------------------------
// Caller-owned pre-allocated arena (0 heap allocs during segment())
// ---------------------------------------------------------------------------
struct ScratchArena {
    // Shared / v1 buffers
    std::vector<int32_t> token_ids;
    std::vector<float> features;
    std::vector<float> x;
    std::vector<float> h;
    std::vector<float> conv_out;
    std::vector<float> pw1_out;
    std::vector<float> glu_out;
    std::vector<float> pw2_out;
    std::vector<int8_t> x_q;
    std::vector<float> x_scales;
    std::vector<float> win_emissions;
    std::vector<float> full_emissions;
    std::vector<float> rom_valid;
    std::vector<float> rom_mora_start;
    std::vector<float> rom_mora_end;
    std::vector<float> rom_impossible;
    std::vector<float> rom_particle_after;
    std::vector<uint8_t> lm_ids;
    std::vector<DynamicRuleAutomaton::Match> rule_matches;
    std::vector<DynamicRuleAutomaton::Match> hard_cands;
    std::vector<DynamicRuleAutomaton::Match> hard_spans;
    std::vector<DynamicRuleAutomaton::Match> soft_spans;
    std::vector<SpanResult> locked_spans;
    std::vector<uint8_t> hard_covered;
    std::vector<int32_t> ac_scratch;
    std::vector<float> dp;
    std::vector<int32_t> back_state;
    std::vector<int32_t> back_start;
    std::vector<int32_t> back_rule;
    std::vector<std::vector<int32_t>> soft_by_end;
    std::vector<int32_t> hard_by_end;

    // v2 buffers (hash indices, Conformer attention, Semi-Markov Span CRF)
    std::vector<float> rom_pending_tail;
    std::vector<float> rom_continuity;
    std::vector<int32_t> ng_left_ids;
    std::vector<int32_t> ng_center_ids;
    std::vector<int32_t> ng_right_ids;
    std::vector<uint8_t> ng_mask;
    std::vector<int32_t> ctx1_ids;
    std::vector<int32_t> ctx2_ids;
    std::vector<uint8_t> ctx_mask;
    std::vector<float> qkv_out;
    std::vector<float> attn_scores;
    std::vector<float> attn_ctx;
    std::vector<float> sm_hs;
    std::vector<float> sm_he;
    std::vector<float> sm_hu;
    std::vector<float> sm_emit;
    std::vector<float> sm_pref;
    std::vector<float> sm_gl;
    std::vector<float> sm_gr;
    std::vector<float> sm_gcat;
    std::vector<float> sm_s_span;
    std::vector<float> sm_t_gap;
    std::vector<double> sm_dp;
    std::vector<int32_t> sm_back_s;
    std::vector<int32_t> sm_back_pc;
    std::vector<int32_t> sm_back_rule;
    std::vector<double> sm_alpha;
    std::vector<double> sm_prev_score;
    std::vector<double> sm_beta;
    std::vector<double> sm_end_val;
    std::vector<double> sm_start_mass;
    std::vector<double> sm_end_mass;
    std::vector<float> sm_win_s_span;
    std::vector<float> sm_win_t_gap;
    std::vector<float> full_char_probs;
    std::vector<float> full_bnd_probs;
    std::vector<float> win_char_probs;
    std::vector<float> win_bnd_probs;

    void reserveFor(int32_t max_raw_len, uint32_t d_model);
    void reserveForV2(int32_t max_raw_len, uint32_t d_model, uint32_t raw_in_dim,
                      uint32_t num_heads, uint32_t d_span);
};

// ---------------------------------------------------------------------------
// Main SMBD v1/v2 Engine (thread-safe reads via immutable RCU rule snapshot)
// ---------------------------------------------------------------------------
class RomajiEnglishBoundaryEngine {
public:
    RomajiEnglishBoundaryEngine() = default;
    ~RomajiEnglishBoundaryEngine();

    RomajiEnglishBoundaryEngine(const RomajiEnglishBoundaryEngine&) = delete;
    RomajiEnglishBoundaryEngine& operator=(const RomajiEnglishBoundaryEngine&) = delete;

    bool loadFromMemory(const uint8_t* data, size_t size);
    bool loadFromFile(const char* path);
    // Zero-copy POSIX mmap loaders (RAII munmap on reload/destruction)
    bool loadFromFileMapped(const char* path);
    bool loadFromFd(int fd, int64_t offset, int64_t length);

    bool isLoaded() const { return loaded_; }
    uint32_t modelVersion() const { return model_version_; }
    bool isRuleOnly() const { return rule_only_; }
    bool hasLexicon() const { return has_lexicon_; }

    uint32_t dModel() const { return d_model_; }
    uint32_t numLayers() const { return num_layers_; }
    float temperature() const { return temperature_; }
    float hysteresisMargin() const { return hysteresis_margin_; }
    float smartSpaceMargin() const { return smart_space_margin_; }

    const BoundaryLoudsLexicon& enLexicon() const { return en_lex_; }
    const BoundaryLoudsLexicon& jaLexicon() const { return ja_lex_; }
    const BoundaryCanonicalTable& canonicalTable() const { return canonical_; }
    const CanonicalTableV2& canonicalTableV2() const { return canonical_v2_; }
    const BoundaryMicroLm& microLm() const { return micro_lm_; }
    const MicroLmV2View& microLmV2() const { return micro_lm_v2_; }

    void setDynamicRules(const std::vector<DynamicRuleEntry>& entries);
    size_t dynamicRuleCount() const;
    std::string_view canonicalForEnWord(std::string_view lower_word) const;

    // Main zero-allocation inference + Semi-Markov dynamic-rule Viterbi.
    bool segment(
        std::string_view left_ctx_utf8,
        std::string_view raw_ascii,
        const SegmentOptions& opts,
        ScratchArena& arena,
        SegmentResult& out_result,
        bool export_emissions = false
    ) const;

    // Parity test helper for v1 emissions.
    bool computeRawEmissions(
        std::string_view left_ctx_utf8,
        std::string_view raw_ascii,
        const SegmentOptions& opts,
        ScratchArena& arena,
        std::vector<float>& out_emissions
    ) const;

    // Parity test helper for v2 raw Semi-Markov potentials [s_span, t_gap, sb, eb].
    bool computeRawPotentialsV2(
        std::string_view left_ctx_utf8,
        std::string_view raw_ascii,
        const SegmentOptions& opts,
        ScratchArena& arena,
        std::vector<float>& out_s_span,
        std::vector<float>& out_t_gap,
        float out_sb[kNumClassesV2],
        float out_eb[kNumClassesV2]
    ) const;

private:
    struct QuantLinearView {
        uint32_t in_features = 0;
        uint32_t out_features = 0;
        const uint8_t* scales_bytes = nullptr;
        const uint8_t* bias_bytes = nullptr;
        const int8_t* weights = nullptr;
    };

    struct LayerNormView {
        const uint8_t* weight_bytes = nullptr;
        const uint8_t* bias_bytes = nullptr;
    };

    struct LayerView {
        LayerNormView norm1;
        const uint8_t* dw_weight_bytes = nullptr;
        const uint8_t* dw_bias_bytes = nullptr;
        LayerNormView norm2;
        QuantLinearView pw1;
        QuantLinearView pw2;
        uint32_t dilation = 1;
        bool has_attn = false;
        LayerNormView attn_norm;
        QuantLinearView qkv;
        QuantLinearView out_proj;
        const uint8_t* rel_bias_bytes = nullptr;
    };

    struct SemiMarkovView {
        uint32_t d_model = 0;
        uint32_t d_span = 0;
        uint32_t num_classes = kNumClassesV2;
        uint32_t max_len_bucket = 32;
        const uint8_t* start_proj_w = nullptr;
        const uint8_t* start_proj_b = nullptr;
        const uint8_t* end_proj_w = nullptr;
        const uint8_t* end_proj_b = nullptr;
        const uint8_t* U = nullptr;
        const uint8_t* v_s = nullptr;
        const uint8_t* v_e = nullptr;
        const uint8_t* emit_proj_w = nullptr;
        const uint8_t* emit_proj_b = nullptr;
        const uint8_t* gap_left_w = nullptr;
        const uint8_t* gap_left_b = nullptr;
        const uint8_t* gap_right_w = nullptr;
        const uint8_t* gap_right_b = nullptr;
        const uint8_t* gap_mlp_w = nullptr;
        const uint8_t* gap_mlp_b = nullptr;
        const uint8_t* static_trans = nullptr;
        const uint8_t* start_bias = nullptr;
        const uint8_t* end_bias = nullptr;
        const uint8_t* phi_len = nullptr;
        float sb[kNumClassesV2] = {};
        float eb[kNumClassesV2] = {};
    };

    void releaseStorage();
    bool parseLoadedBlob(const uint8_t* base, size_t size);
    bool parseV1Blob(const uint8_t* base, size_t size, uint32_t flags);
    bool parseV2Blob(const uint8_t* base, size_t size, uint32_t flags);
    bool parseTcnSection(const uint8_t* data, size_t size);
    bool parseV2NgramHashSection(const uint8_t* data, size_t size);
    bool parseV2CtxHashSection(const uint8_t* data, size_t size);
    bool parseV2ConformerSection(const uint8_t* data, size_t size);
    bool parseV2SemiMarkovSection(const uint8_t* data, size_t size);
    bool parseV2AuxLoudsSection(const uint8_t* data, size_t size);

    void fillWindowFeatures(
        std::string_view w_ctx,
        std::string_view w_raw,
        int32_t raw_offset_in_full,
        const SegmentOptions& opts,
        ScratchArena& arena,
        int32_t& out_cur_offset,
        int32_t& out_seq_len
    ) const;
    bool runTcnWindow(
        int32_t seq_len,
        const SegmentOptions& opts,
        ScratchArena& arena,
        float* out_em
    ) const;
    void fillWindowFeaturesV2(
        std::string_view w_ctx,
        std::string_view w_raw,
        int32_t raw_offset_in_full,
        const SegmentOptions& opts,
        ScratchArena& arena,
        int32_t& out_cur_offset,
        int32_t& out_seq_len
    ) const;
    bool runConformerV2Window(
        int32_t cur_off,
        int32_t seq_len,
        int32_t raw_len,
        const SegmentOptions& opts,
        ScratchArena& arena,
        float* out_s_span,
        float* out_t_gap
    ) const;
    void computeMarginalsV2(
        int32_t n,
        const float* s_span,
        const float* t_gap,
        ScratchArena& arena,
        float* out_char_probs,
        float* out_bnd_probs
    ) const;
    void computeRuleOnlyEmissions(
        std::string_view raw_ascii,
        float* out_em
    ) const;
    void decodeSemiMarkovViterbi(
        std::string_view raw_ascii,
        const float* em,
        const DynamicRuleAutomaton* rules,
        const SegmentOptions& opts,
        int32_t forbid_start,
        int32_t forbid_end,
        SpanLang forbid_lang,
        bool apply_forbid,
        ScratchArena& arena,
        std::vector<uint8_t>& out_tags,
        std::vector<SpanResult>& out_spans,
        float& out_score
    ) const;
    void decodeSemiMarkovV2(
        std::string_view raw_ascii,
        const float* s_span,
        const float* t_gap,
        const DynamicRuleAutomaton* rules,
        const SegmentOptions& opts,
        int32_t forbid_start,
        int32_t forbid_end,
        SpanLang forbid_lang,
        bool apply_forbid,
        ScratchArena& arena,
        std::vector<uint8_t>& out_tags,
        std::vector<SpanResult>& out_spans,
        float& out_score
    ) const;
    bool segmentV2(
        std::string_view left_ctx_utf8,
        std::string_view raw_ascii,
        const DynamicRuleAutomaton* rules_snap,
        const SegmentOptions& opts,
        ScratchArena& arena,
        SegmentResult& out_result
    ) const;

    std::vector<uint8_t> owned_blob_;
    void* mapped_base_ = nullptr;
    size_t mapped_size_ = 0;

    bool loaded_ = false;
    uint32_t model_version_ = 0;
    bool rule_only_ = false;
    bool has_lexicon_ = false;

    uint32_t d_model_ = 0;
    uint32_t num_layers_ = 0;
    uint32_t kernel_size_ = 5;
    uint32_t num_heads_ = 0;
    uint32_t max_rel_pos_ = 96;
    uint32_t raw_in_dim_v2_ = 0;
    uint32_t max_window_len_ = kMaxWindowLen;
    float temperature_ = 1.0f;
    float hysteresis_margin_ = 0.6f;
    float smart_space_margin_ = 1.5f;

    const uint8_t* char_emb_bytes_ = nullptr;
    QuantLinearView input_proj_;
    std::vector<LayerView> layers_;
    LayerNormView final_norm_;
    const uint8_t* head_weight_bytes_ = nullptr;
    const uint8_t* head_bias_bytes_ = nullptr;
    float crf_start_[kNumTags] = {};
    float crf_end_[kNumTags] = {};
    float crf_trans_[kNumTags * kNumTags] = {};

    // v2 views
    RowQuantHashTableView ng_left_;
    RowQuantHashTableView ng_center_;
    RowQuantHashTableView ng_right_;
    RowQuantHashTableView ctx1_;
    RowQuantHashTableView ctx2_;
    SemiMarkovView sm_;
    MicroLmV2View micro_lm_v2_;
    CanonicalTableV2 canonical_v2_;

    BoundaryLoudsLexicon en_lex_;
    BoundaryLoudsLexicon ja_lex_;
    BoundaryMicroLm micro_lm_;
    BoundaryCanonicalTable canonical_;

    mutable std::mutex rules_mutex_;
    std::shared_ptr<const DynamicRuleAutomaton> rules_snapshot_;
};

uint32_t computeCrc32(const uint8_t* data, size_t size);

} // namespace converter_native::boundary
