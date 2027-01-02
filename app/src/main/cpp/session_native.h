#pragma once

#include "bundle_native.h"
#include "converter_native.h"
#include "louds_native.h"
#include "system_ngram_native.h"

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace converter_native {

/**
 * Self-contained C++ vocabulary + bridge lookup matching Kotlin `Int8BilinearLexicalEdgeScorer`.
 */
class NativeLexicalVocab {
public:
    bool loadFromSlxbFile(const char* path, NativeLexicalScorer& out_scorer);
    bool loadFromTables(const uint64_t* hashes, const int16_t* ids, size_t table_size);

    void initBridges();

    bool isReady() const { return !hash_table_.empty(); }

    static inline uint64_t fnv1a64Utf16(const uint16_t* s, int32_t len) {
        uint64_t h = 0xCBF29CE484222325ULL;
        for (int32_t i = 0; i < len; ++i) {
            h ^= static_cast<uint64_t>(s[i]);
            h *= 0x100000001B3ULL;
        }
        return (h == 0ULL) ? 1ULL : h;
    }

    inline int32_t lookupId(const uint16_t* s, int32_t len) const {
        if (len <= 0 || len > 8 || hash_table_.empty()) return -1;
        const uint64_t h = fnv1a64Utf16(s, len);
        uint64_t slot = h & mask_;
        while (true) {
            const uint64_t stored = hash_table_[slot];
            if (stored == h) return static_cast<int32_t>(id_table_[slot]);
            if (stored == 0ULL) return -1;
            slot = (slot + 1ULL) & mask_;
        }
    }

    inline bool isBridge(const uint16_t* s, int32_t len) const {
        if (len <= 0 || len > 4) return false;
        return bridge_hashes_.find(fnv1a64Utf16(s, len)) != bridge_hashes_.end();
    }

private:
    std::vector<uint64_t> hash_table_;
    std::vector<int16_t> id_table_;
    uint64_t mask_ = 0;
    std::unordered_set<uint64_t> bridge_hashes_;
};

/**
 * Compact N-gram rule matcher with O(1) word-class fast skip.
 */
class NativeNgramRuleSet {
public:
    void setRules(const FlatNgramRule* rules, int32_t count);
    void setRulesWithWords(
        const int32_t* flat_rules,
        int32_t rule_count,
        const uint64_t* word_hashes,
        const int32_t* word_classes,
        int32_t word_count
    );
    void initDefaultSumireRules();

    inline bool empty() const { return rules_.empty(); }
    inline bool hasWildcardCurrRules() const { return has_wildcard_curr_; }
    inline bool isCustom() const { return is_custom_; }

    inline int32_t wordClass(const uint16_t* s, int32_t len) const {
        if (len <= 0 || word_class_by_hash_.empty()) return 0;
        const uint64_t h = NativeLexicalVocab::fnv1a64Utf16(s, len);
        auto it = word_class_by_hash_.find(h);
        return (it != word_class_by_hash_.end()) ? it->second : 0;
    }

    inline int32_t score(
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
        if (rules_.empty()) return 0;
        const int32_t curr_wc = node_word_class[curr_id];
        if (!has_wildcard_curr_ && curr_wc == 0) return 0;
        if ((node_flags[prev_id] & 1) != 0 || (node_flags[curr_id] & 2) != 0) return 0;
        return scoreSlow(node_word_class, node_l, node_r, node_flags, prev_id, curr_id, next1_id, next2_id, next3_id);
    }

private:
    int32_t scoreSlow(
        const int32_t* node_word_class,
        const int16_t* node_l,
        const int16_t* node_r,
        const int32_t* node_flags,
        int32_t prev_id,
        int32_t curr_id,
        int32_t next1_id,
        int32_t next2_id,
        int32_t next3_id
    ) const;

    std::vector<FlatNgramRule> rules_;
    std::unordered_map<uint64_t, int32_t> word_class_by_hash_;
    bool has_wildcard_curr_ = false;
    bool is_custom_ = false;
};

struct SessionChunkLatticeResult {
    bool valid = false;
    bool tail_pred_active = false;
    // Per-chunk candidate slice offsets (size = chunk_count + 1)
    std::vector<int32_t> chunk_cand_offsets;
    // Per-chunk-candidate packed data (size = total_cands)
    std::vector<uint16_t> surface_u16;
    std::vector<int32_t> surface_offsets; // size = total_cands + 1
    std::vector<uint16_t> yomi_u16;
    std::vector<int32_t> yomi_offsets;    // size = total_cands + 1
    // 5 ints per chunk candidate: [internalCost, (leftId << 16) | (rightId & 0xFFFF), corrMask, sourceMask, flags(bit0=tailInc, bit1=isTailPred)]
    std::vector<int32_t> cand_meta;
    // Flat dictionary category ordinals per chunk candidate (size = total_cands + 1 if non-empty)
    std::vector<int32_t> cand_cat_offsets;
    std::vector<int32_t> cand_cat_ids;
    // Packed connection costs: bosCosts[c0] + eosCosts[cLast] + boundaryCosts[t][c_t * c_{t+1}]
    std::vector<int32_t> conn_costs;

    void clear() {
        valid = false;
        tail_pred_active = false;
        chunk_cand_offsets.clear();
        surface_u16.clear();
        surface_offsets.clear();
        yomi_u16.clear();
        yomi_offsets.clear();
        cand_meta.clear();
        cand_cat_offsets.clear();
        cand_cat_ids.clear();
        conn_costs.clear();
    }
};

struct SessionSolveRichResult {
    bool cancelled = false;
    bool tail_pred_active = false;
    bool best1_strict_unique = false;
    // Per-candidate packed arrays (size = num_candidates)
    std::vector<uint16_t> surface_u16;
    std::vector<int32_t> surface_offsets; // size = count + 1
    std::vector<uint16_t> yomi_u16;
    std::vector<int32_t> yomi_offsets;    // size = count + 1
    std::vector<int32_t> costs;
    std::vector<int16_t> left_ids;
    std::vector<int16_t> right_ids;
    std::vector<int32_t> source_masks;
    std::vector<int32_t> correction_masks;
    std::vector<uint8_t> tail_incomplete;
    std::vector<uint8_t> has_proper_noun_person;
    std::vector<uint16_t> initial_particle_discounts;
    std::vector<uint64_t> lexical_kana_deletion_masks; // one bit per surface UTF-16 offset (0..63)
    std::vector<uint8_t> sys_ngram_matched;
    // Per-candidate dictionary category ordinals (flat; empty when no classified dict active)
    std::vector<int32_t> cand_cat_offsets; // size = count + 1 (or empty if no categories)
    std::vector<int32_t> cand_cat_ids;
    // Per-candidate bunsetsu split positions (flat)
    std::vector<int32_t> split_positions;
    std::vector<int32_t> split_offsets;   // size = count + 1
    // Pre-sort unique bunsetsu split patterns (up to 4) when sys_ngram truncates candidates
    std::vector<int32_t> unique_split_positions;
    std::vector<int32_t> unique_split_offsets; // size = unique_count + 1 (or 1 if empty)
    // Per-candidate conversion segments (flat)
    std::vector<int32_t> seg_spos;
    std::vector<int32_t> seg_epos;
    std::vector<int32_t> seg_lr; // (l << 16) | (r & 0xFFFF)
    std::vector<uint16_t> seg_tango_u16;
    std::vector<int32_t> seg_tango_offsets; // size = total_segs + 1
    std::vector<int32_t> cand_seg_offsets;  // size = count + 1
    // Optional extracted ChunkLattice for Nazuna deep beam decoding
    SessionChunkLatticeResult chunk_lattice;

    int64_t search_ns = 0;
    int64_t fwd_dp_ns = 0;
    int64_t solve_ns = 0;
    int32_t confluence_pos = 0;

    void clear() {
        cancelled = false;
        tail_pred_active = false;
        best1_strict_unique = false;
        surface_u16.clear();
        surface_offsets.clear();
        yomi_u16.clear();
        yomi_offsets.clear();
        costs.clear();
        left_ids.clear();
        right_ids.clear();
        source_masks.clear();
        correction_masks.clear();
        tail_incomplete.clear();
        has_proper_noun_person.clear();
        initial_particle_discounts.clear();
        lexical_kana_deletion_masks.clear();
        sys_ngram_matched.clear();
        cand_cat_offsets.clear();
        cand_cat_ids.clear();
        split_positions.clear();
        split_offsets.clear();
        unique_split_positions.clear();
        unique_split_offsets.clear();
        seg_spos.clear();
        seg_epos.clear();
        seg_lr.clear();
        seg_tango_u16.clear();
        seg_tango_offsets.clear();
        cand_seg_offsets.clear();
        chunk_lattice.clear();
        search_ns = 0;
        fwd_dp_ns = 0;
        solve_ns = 0;
        confluence_pos = 0;
    }

    void shrinkIfOversized() {
        auto shrinkVec = [](auto& v, size_t max_cap) {
            if (v.capacity() > max_cap) {
                std::decay_t<decltype(v)>().swap(v);
            }
        };
        shrinkVec(surface_u16, 16384u);
        shrinkVec(yomi_u16, 16384u);
        shrinkVec(split_positions, 4096u);
        shrinkVec(unique_split_positions, 1024u);
        shrinkVec(lexical_kana_deletion_masks, 1024u);
        shrinkVec(seg_spos, 4096u);
        shrinkVec(seg_epos, 4096u);
        shrinkVec(seg_lr, 4096u);
        shrinkVec(seg_tango_offsets, 4096u);
        shrinkVec(seg_tango_u16, 16384u);
        shrinkVec(cand_cat_ids, 2048u);
        shrinkVec(chunk_lattice.surface_u16, 8192u);
        shrinkVec(chunk_lattice.yomi_u16, 8192u);
        shrinkVec(chunk_lattice.cand_meta, 4096u);
        shrinkVec(chunk_lattice.cand_cat_ids, 1024u);
        shrinkVec(chunk_lattice.conn_costs, 2048u);
    }
};

struct SessionSolveUtf16Result {
    std::vector<uint16_t> utf16_buf;
    std::vector<int32_t> offsets; // size = count + 1
    std::vector<int32_t> costs;
    int64_t search_ns = 0;
    int64_t fwd_dp_ns = 0;
    int64_t solve_ns = 0;
    int32_t confluence_pos = 0;
};

struct SessionSolveResult {
    std::vector<std::string> surfaces_utf8;
    std::vector<int32_t> costs;
    int64_t search_ns = 0;
    int64_t fwd_dp_ns = 0;
    int64_t solve_ns = 0;
    int32_t confluence_pos = 0;
    int32_t queue_elements = 0;
    int32_t decoded_surfaces = 0;
};

/**
 * Resident C++17 incremental conversion session (Stage 1 + Stage 2).
 *
 * Keeps the SoA lattice, LOUDS trie frontiers (exact & omission), Forward DP state,
 * non-atomic local caches, and Viterbi confluence frontier resident across keystrokes.
 * Supports O(1) appendChar(), O(1) truncateTo() (backspace/dakuten replacement),
 * exact K-best A*, Confluence-windowed O(1) K-best A*, and O(1) 1-best A* bypass.
 */
class NativeConversionSession {
public:
    NativeConversionSession(
        const NativeSystemDictionary* dict,
        const NativeConnectionMatrix* conn,
        const NativeLexicalScorer* lex = nullptr,
        const NativeLexicalVocab* vocab = nullptr,
        const NativeNgramRuleSet* ngram_rules = nullptr
    );

    void setBeamWidth(int32_t beam_width) {
        const int32_t next = (beam_width > 0) ? beam_width : 20;
        if (beam_width_ != next) {
            beam_width_ = next;
            if (!input_u16_.empty()) reset();
        }
    }
    void setEnableOmission(bool enable) {
        if (enable_omission_ != enable) {
            enable_omission_ = enable;
            if (!input_u16_.empty()) reset();
        }
    }
    void setOmissionOffsetScore(int32_t score) {
        if (omission_offset_score_ != score) {
            omission_offset_score_ = score;
            if (!input_u16_.empty()) reset();
        }
    }
    void setKeepAllNodes(bool keep_all) {
        if (keep_all_nodes_ != keep_all) {
            keep_all_nodes_ = keep_all;
            if (!input_u16_.empty()) reset();
        }
    }
    void setMozcSegmenter(const NativeMozcSegmenter* seg, int32_t boundary_mode) {
        if (mozc_seg_ != seg || mozc_boundary_mode_ != boundary_mode) {
            mozc_seg_ = seg;
            mozc_boundary_mode_ = boundary_mode;
            if (!input_u16_.empty()) reset();
        }
    }
    void setPosClassTable(const NativePosClassTable* table) {
        pos_class_table_ = table;
    }
    void setSystemNgram(const NativeSystemNgramDictionary* sys_ngram) {
        if (sys_ngram_ != sys_ngram) {
            sys_ngram_ = sys_ngram;
            std::fill(node_sysngram_single_.begin(), node_sysngram_single_.end(), static_cast<uint8_t>(0));
        }
    }
    void setAuxiliaryDictionaries(
        const NativeKds2Bundle* kds2,
        const NativeSystemDictionary* sys_user,
        const NativeKdc1ClassifiedBundle* kdc1,
        bool english_reading_enabled,
        uint64_t kdc1_mask0,
        uint64_t kdc1_mask1,
        uint64_t kdc1_mask2
    );
    void setCancelRevision(uint64_t rev) {
        if (rev == 0ull) return;
        uint64_t prev = cancel_revision_.load(std::memory_order_relaxed);
        while (prev < rev && !cancel_revision_.compare_exchange_weak(prev, rev, std::memory_order_relaxed)) {
        }
    }

    /** Injects external (User / Learn / Classified / TailPred) nodes ending at `end_pos` (must equal inputLength()). */
    void injectExternalNodes(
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
        bool ephemeral = false
    );

    void clearEphemeralTail() { clearEphemeralTailIfPresent(); }

    /** Bit k (0..max_tail_len-1) is 1 iff position (L - (k + 1)) has a non-UNKNOWN predecessor node. */
    int32_t nonUnknownTailMask(int32_t max_tail_len) const;

    /**
     * Production solve returning rich candidate metadata (surfaces, yomis, costs, POS IDs,
     * bunsetsu splits, conversion segments) with cooperative revision cancellation & memory cap.
     * mode: 0 = BEST1_PREVIEW, 1 = EXACT_KBEST, 2 = WINDOWED_KBEST.
     */
    void solveRich(
        uint64_t expected_rev,
        int32_t mode,
        int32_t n_best,
        int32_t confluence_window_chars,
        bool collect_splits,
        bool collect_segments,
        SessionSolveRichResult& out,
        int32_t tail_pred_requested_n = 0,
        int32_t sys_ngram_return_limit = 0,
        int32_t homophone_requested_n = 0,
        bool collect_chunk_lattice = false,
        bool run_native_tail_pred = false,
        int32_t tail_pred_lookahead = 3,
        bool has_left_context = false
    );

    void reset();

    /** O(1) rollback to a shorter prefix (e.g., backspace or dakuten tail replacement). */
    void truncateTo(int32_t new_len);

    /**
     * Appends one UTF-16 character, advances persistent LOUDS frontiers, adds new lattice nodes
     * ending at the new tail, and runs incremental Forward DP for the new position only.
     */
    void appendChar(uint16_t ch, int64_t* out_search_ns = nullptr, int64_t* out_fwd_ns = nullptr);

    /** Batch of pre-collected external (User / Learn) nodes for multiple end positions in one JNI call. */
    struct ExternalNodeBatch {
        int32_t count = 0;
        const int32_t* end_pos = nullptr;
        const int32_t* s_pos = nullptr;
        const int16_t* len = nullptr;
        const int16_t* l = nullptr;
        const int16_t* r = nullptr;
        const int32_t* base_cost = nullptr;
        const int32_t* flags = nullptr;
        const int32_t* correction_mask = nullptr;
        const uint16_t* tango_u16 = nullptr;
        const int32_t* tango_offsets = nullptr;
        const int32_t* tango_lens = nullptr;
        const uint16_t* yomi_u16 = nullptr;
        const int32_t* yomi_offsets = nullptr;
        const int32_t* yomi_lens = nullptr;
        const int16_t* cat_ids = nullptr; // optional: -1 if none, else DictionaryCategory.ordinal
    };

    /** Convenience for cold or multi-char input: reuses common prefix automatically. */
    void setInput(const uint16_t* utf16, int32_t len, int64_t* out_search_ns = nullptr, int64_t* out_fwd_ns = nullptr);

    /**
     * Full incremental sync with optional Japanese flick typo correction (with or without spatial priors)
     * and optional pre-collected external (User / Learn) nodes across positions (reused+1..len).
     * Returns the actual reused prefix length (>= 0) so Kotlin can verify personal dict coverage.
     */
    int32_t setInputWithFlickTypo(
        const uint16_t* utf16,
        int32_t len,
        bool enable_typo,
        int32_t typo_offset_score,
        const int32_t* typo_cand_offsets,
        const uint16_t* typo_cand_ch,
        const int32_t* typo_cand_packed,
        const ExternalNodeBatch* ext_nodes = nullptr,
        int64_t* out_search_ns = nullptr,
        int64_t* out_fwd_ns = nullptr
    );

    /**
     * Full incremental sync computing Japanese flick typo tables natively in C++17
     * (static LUT when `spatial_priors == nullptr`, IEEE-754 float resolver when present),
     * advancing SYSTEM + ENGLISH_READING + SYS_USER + Bloom-gated KDC1 frontiers in one pass.
     */
    int32_t setInputWithNativeFlickTypo(
        const uint16_t* utf16,
        int32_t len,
        bool enable_typo,
        int32_t typo_offset_score,
        const NativeSpatialPriorSlice* spatial_priors = nullptr,
        const ExternalNodeBatch* ext_nodes = nullptr,
        int64_t* out_search_ns = nullptr,
        int64_t* out_fwd_ns = nullptr
    );

    int32_t inputLength() const { return static_cast<int32_t>(input_u16_.size()); }

    /**
     * Stage 2 Ultra-Fast Path: returns the Viterbi 1-best candidate via direct `node_prev`
     * backtrack (with optional confluence prefix reuse). Zero heap / A* overhead.
     */
    void solveBest1(SessionSolveResult& out);
    void solveBest1Utf16(SessionSolveUtf16Result& out);

    /**
     * Stage 1 Exact / Stage 2 Windowed Backward K-best A*.
     * - `confluence_window_chars == 0`: exact full-length A* back to BOS (100% bit-exact).
     * - `confluence_window_chars > 0`: stops A* at the rightmost Viterbi confluence node
     *   whose end_pos <= L - confluence_window_chars, prepending its frozen prefix (O(1) in L).
     */
    void solveKBest(int32_t n_best, int32_t confluence_window_chars, SessionSolveResult& out);
    void solveKBestUtf16(int32_t n_best, int32_t confluence_window_chars, SessionSolveUtf16Result& out);

    /** Returns approximate heap bytes held by this resident session. */
    size_t residentMemoryBytes() const;

private:
    static constexpr uint32_t kConnCacheSize = 4096u;
    static constexpr uint32_t kConnCacheMask = kConnCacheSize - 1u;
    static constexpr uint32_t kLexCacheSize = 1024u;
    static constexpr uint32_t kLexCacheMask = kLexCacheSize - 1u;

    static constexpr int32_t kFlagBos = 1 << 0;
    static constexpr int32_t kFlagEos = 1 << 1;
    static constexpr int32_t kFlagTailPred = 1 << 2;
    static constexpr int32_t kFlagIsBridge = 1 << 3;
    static constexpr int32_t kFlagTimeInject = 1 << 4;
    static constexpr int32_t kFlagRemoved = 1 << 5;

    struct ExactFrontier {
        int32_t s_pos;
        int32_t node_index;
    };

    struct OmFrontier {
        int32_t s_pos;
        int32_t node_index;
        int32_t yomi_off;
        int16_t yomi_len;
        uint8_t omitted;
    };

    struct Kdc1Frontier {
        uint16_t slot_idx;
        uint16_t pad;
        int32_t s_pos;
        int32_t node_index;
    };

    struct CompiledEndingChain {
        std::vector<uint16_t> reading_u16;
        int16_t left_id = 0;
        int16_t right_id = 0;
        int32_t base_cost = 0;
    };

    // Per-position open-addressed dedup table for EXISTING_BY_TANGO_L_R
    struct DedupEntry {
        uint64_t key;
        int32_t node_id;
    };

    void ensureTangoDecoded(int32_t nid);
    void getTangoSpan(int32_t nid, const uint16_t*& ptr, int32_t& len);
    int32_t addNodeAtPos(
        int32_t end_pos,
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
        bool force_keep = false
    );
    bool addExternalNodeAtPos(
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
        int16_t cat_id = -1,
        bool yomi_is_exact_input = false
    );
    void attachCategoryToNode(int32_t nid, int16_t cat_id);
    void appendCharInternal(
        uint16_t ch,
        const int32_t* typo_rec_indices,
        int32_t typo_rec_count,
        const int32_t* su_typo_rec_indices,
        int32_t su_typo_rec_count,
        const int32_t* ext_indices,
        int32_t ext_count,
        const ExternalNodeBatch* ext_batch,
        int32_t ascii_run_start,
        bool is_ascii_run_end,
        int64_t* out_search_ns,
        int64_t* out_fwd_ns
    );
    void ensureEndingChainsCompiled();
    bool injectNativeTailPredictions(int32_t lookahead_count);
    int32_t computeMinAliveSpos() const;
    void extractChunkLattice(
        const std::vector<int32_t>& top_path_nodes,
        bool tail_pred_active,
        SessionChunkLatticeResult& out
    );
    int32_t pathEdgeCost(int32_t prev, int32_t curr);
    void runForwardDpAtPosition(int32_t pos);
    void recomputeForwardDpAtTail(int32_t pos);
    void clearEphemeralTailIfPresent();
    void clearSuffixPenaltyIfApplied();
    void ensureSuffixPenaltyApplied();
    void shrinkAStarIfOversized();
    int32_t findBestEosPrev(int32_t& out_eos_cost, bool* out_unique_min = nullptr);
    int32_t findConfluenceNode(int32_t max_end_pos) const;
    void reconstructPrefixToNode(int32_t target_nid, std::vector<uint16_t>& out_utf16);

    const NativeSystemDictionary* dict_ = nullptr;
    const NativeConnectionMatrix* conn_ = nullptr;
    const NativeLexicalScorer* lex_ = nullptr;
    const NativeLexicalVocab* vocab_ = nullptr;
    const NativeNgramRuleSet* ngram_rules_ = nullptr;
    const NativeMozcSegmenter* mozc_seg_ = nullptr;
    const NativePosClassTable* pos_class_table_ = nullptr;
    const NativeSystemNgramDictionary* sys_ngram_ = nullptr;
    const NativeKds2Bundle* kds2_ = nullptr;
    uint64_t kds2_instance_id_ = 0;
    uint64_t eng_dict_instance_id_ = 0;
    const NativeSystemDictionary* sys_user_ = nullptr;
    uint64_t sys_user_instance_id_ = 0;
    const NativeKdc1ClassifiedBundle* kdc1_ = nullptr;
    uint64_t kdc1_instance_id_ = 0;
    bool english_reading_enabled_ = false;
    uint64_t enabled_kdc1_mask_[3] = {0ULL, 0ULL, 0ULL};
    std::shared_ptr<const std::array<std::vector<CompiledEndingChain>, 32>> compiled_ending_chains_;
    int32_t mozc_boundary_mode_ = 0;
    int32_t suffix_applied_len_ = -1;
    // Upper bound on positions whose initial adjective edge can depend on EOS.
    int32_t initial_adjective_limit_ = 0;
    int32_t ephemeral_tail_len_ = -1;
    int32_t ephemeral_tail_node_start_ = 0;
    int32_t ephemeral_tail_tango_start_ = 0;
    int32_t ephemeral_tail_yomi_start_ = 0;
    std::atomic<uint64_t> cancel_revision_{0};

    int32_t beam_width_ = 20;
    bool enable_omission_ = false;
    int32_t omission_offset_score_ = 1900;
    bool keep_all_nodes_ = false;
    int32_t last_omission_skip_until_ = -1;

    // Flick typo incremental state & reusable scratch
    bool last_typo_enabled_ = false;
    int32_t last_typo_offset_score_ = 3000;
    std::vector<int32_t> last_typo_offsets_;
    std::vector<uint16_t> last_typo_ch_;
    std::vector<int32_t> last_typo_packed_;
    SystemGraphSearchOutput typo_search_out_;
    std::vector<int32_t> typo_bucket_offsets_;
    std::vector<int32_t> typo_bucket_indices_;
    SystemGraphSearchOutput sys_user_typo_search_out_;
    std::vector<int32_t> sys_user_typo_bucket_offsets_;
    std::vector<int32_t> sys_user_typo_bucket_indices_;
    std::vector<int32_t> ext_bucket_offsets_;
    std::vector<int32_t> ext_bucket_indices_;
    std::vector<int32_t> packed_typo_offsets_tmp_;
    std::vector<uint16_t> packed_typo_ch_tmp_;
    std::vector<int32_t> packed_typo_packed_tmp_;
    // Persisted spatial priors per input char (empty when spatialPriors == null) for native TailLatticePredictor
    std::vector<uint8_t> last_spatial_present_;
    std::vector<uint8_t> last_spatial_clean_center_;
    std::vector<float> last_spatial_committed_prob_;
    std::vector<int32_t> last_spatial_alt_offsets_;
    std::vector<uint16_t> last_spatial_alt_chars_;
    std::vector<float> last_spatial_alt_probs_;

    std::vector<uint16_t> input_u16_;
    // Tracks 1-char non-ASCII UNKNOWN node per start index s (-1 if none/removed)
    // and the 1-based end_pos that removed it (for exact rollback on backspace).
    std::vector<int32_t> fallback_unknown_nid_;
    std::vector<int32_t> fallback_unknown_removed_at_pos_;

    // SoA Lattice nodes (node 0 is always BOS)
    std::vector<int16_t> node_l_;
    std::vector<int16_t> node_r_;
    std::vector<int16_t> node_len_;
    std::vector<int32_t> node_base_cost_;
    std::vector<int32_t> node_cost_;
    std::vector<int32_t> node_corr_mask_;
    std::vector<int32_t> node_f_;
    std::vector<int32_t> node_prev_;
    std::vector<int32_t> node_spos_;
    std::vector<int32_t> node_flags_;
    std::vector<int32_t> node_lex_id_;
    std::vector<int32_t> node_last_lex_;
    std::vector<int32_t> node_word_class_;
    std::vector<int32_t> node_token_nid_; // -2=hira(yomi), -1=kata(yomi), >=0=tango LOUDS nodeId, -3=unknown
    std::vector<int32_t> node_tango_off_; // -1 if not yet materialized in tango_arena_
    std::vector<int16_t> node_tango_len_;
    std::vector<int32_t> node_yomi_off_;
    std::vector<int16_t> node_yomi_len_;
    std::vector<uint8_t> node_yomi_in_input_;
    std::vector<uint8_t> node_sysngram_single_; // 0=unchecked, 1=no, 2=single_hit
    // Lazy per-node DictionaryCategory ordinal linked list (empty when no classified dict active)
    struct CatLink {
        int16_t cat_id;
        int32_t next;
    };
    std::vector<int32_t> node_cat_head_; // -1 if none (resized lazily when cat_links_ non-empty)
    std::vector<CatLink> cat_links_;
    std::vector<int32_t> cat_links_checkpoints_;

    std::vector<uint16_t> tango_arena_;
    std::vector<uint16_t> om_yomi_arena_;

    // Position index: pos_node_offsets_[p] .. pos_node_offsets_[p+1] for p in 0..L
    std::vector<int32_t> pos_node_offsets_;
    std::vector<int32_t> beam_pos_offsets_;
    std::vector<int32_t> beam_nodes_;

    // Snapshot of arenas & frontiers per position p (size = L + 1) for O(1) truncateTo
    std::vector<int32_t> tango_arena_checkpoints_;
    std::vector<int32_t> om_yomi_checkpoints_;

    // Persistent Exact LOUDS frontiers (history indexed by pos 0..L)
    std::vector<ExactFrontier> exact_frontier_pool_;
    std::vector<int32_t> exact_frontier_offsets_;

    // Persistent Omission LOUDS frontiers (history indexed by pos 0..L)
    std::vector<OmFrontier> om_frontier_pool_;
    std::vector<int32_t> om_frontier_offsets_;

    // Persistent Auxiliary Dictionary frontiers (ENGLISH_READING, SYS_USER, Bloom-gated KDC1)
    std::vector<ExactFrontier> eng_frontier_pool_;
    std::vector<int32_t> eng_frontier_offsets_;
    std::vector<ExactFrontier> sys_user_exact_frontier_pool_;
    std::vector<int32_t> sys_user_exact_frontier_offsets_;
    std::vector<OmFrontier> sys_user_om_frontier_pool_;
    std::vector<int32_t> sys_user_om_frontier_offsets_;
    std::vector<Kdc1Frontier> kdc1_frontier_pool_;
    std::vector<int32_t> kdc1_frontier_offsets_;

    // Persistent Incremental Flick-Typo frontiers (history indexed by pos 0..L)
    std::vector<TypoFrontierEntry> typo_frontier_pool_;
    std::vector<int32_t> typo_frontier_offsets_;
    std::vector<uint8_t> typo_frontier_ready_;
    std::vector<TypoFrontierEntry> sys_user_typo_frontier_pool_;
    std::vector<int32_t> sys_user_typo_frontier_offsets_;
    std::vector<uint8_t> sys_user_typo_frontier_ready_;
    std::vector<TypoFrontierEntry> end_typo_frontiers_tmp_;

    // Per-position dedup scratch (generation-stamped)
    std::vector<uint32_t> dedup_stamps_;
    std::vector<DedupEntry> dedup_entries_;
    uint32_t dedup_gen_ = 1;
    int32_t dedup_count_ = 0;
    void growDedupTable();

    // Per-position O(1) external-node (tango, l, r) dedup & personal-node range
    std::vector<uint32_t> ext_dedup_stamps_;
    std::vector<DedupEntry> ext_dedup_entries_;
    std::vector<uint32_t> ext_lr_indexed_;
    uint32_t ext_dedup_gen_ = 1;
    int32_t ext_dedup_count_ = 0;
    int32_t ext_dedup_pos_start_ = -1;
    int32_t ext_dedup_sys_end_ = 0;
    int32_t pos_personal_start_ = -1;
    int32_t pos_personal_end_ = -1;
    void growExtDedupTable();

    // Temporary scratch buffers reused across calls (zero malloc in steady state)
    std::vector<uint16_t> tango_tmp_;
    std::vector<uint16_t> aux_surface_tmp_;
    std::vector<uint16_t> aux_yomi_tmp_;
    std::vector<int32_t> beam_sort_tmp_;
    std::vector<int32_t> backtrack_tmp_;
    std::vector<uint16_t> out_utf16_tmp_;
    struct TangoCacheEntry {
        int32_t token_nid = -1;
        int32_t lex_id = -1;
        int32_t word_class = 0;
        uint8_t is_bridge = 0;
        uint16_t len = 0;
        uint16_t chars[12] = {};
    };
    static constexpr uint32_t kTangoCacheSize = 1024u;
    static constexpr uint32_t kTangoCacheMask = kTangoCacheSize - 1u;
    std::vector<TangoCacheEntry> tango_cache_;

    std::vector<uint16_t> frozen_prefix_utf16_;
    std::string frozen_prefix_utf8_;
    int32_t frozen_prefix_nid_ = -1;
    int32_t last_decoded_count_ = 0;

    // Session-local non-atomic caches (128 KB conn + 32 KB lex)
    std::vector<uint64_t> local_conn_cache_;
    std::vector<uint64_t> local_lex_cache_;

    // Backward A* reusable scratch
    struct AStarScratch;
    AStarScratch* astar_ = nullptr;

public:
    ~NativeConversionSession();
    NativeConversionSession(const NativeConversionSession&) = delete;
    NativeConversionSession& operator=(const NativeConversionSession&) = delete;
};

} // namespace converter_native
