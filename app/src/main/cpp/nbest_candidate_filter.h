#pragma once

#include "converter_native.h"
#include "pos_class_table.h"

#include <algorithm>
#include <cstdint>
#include <vector>

namespace converter_native {

/**
 * In-search grammatical & structural N-best candidate filter (Layer 1 + Layer 2).
 *
 * Bit-for-bit C++17 mirror of `NBestCandidateFilter.kt`.
 * Copies Top-1 tango UTF-16 slices into its own reusable buffer so callers may safely
 * reallocate `tango_arena_` during subsequent pops without dangling pointers.
 */
namespace nbest_filter {

enum class Verdict : uint8_t {
    kGood = 0,
    kBadCandidate = 1,
    kStopEnumeration = 2,
};

constexpr int32_t kMaxFirstPathRetries = 8;
constexpr int32_t kTop1RetryCostCap = 1500;
constexpr size_t kMaxRetainedCapacity = 128u;

// Normalized node source bits (decoupled from session_native / converter_native flag layouts).
constexpr uint8_t kSrcLearned = 1u;
constexpr uint8_t kSrcUser    = 2u;
constexpr uint8_t kSrcUnknown = 4u;

// Correction mask bits (mirroring Kotlin `ConversionCorrection`).
constexpr int32_t kCorrOmission = 1;
constexpr int32_t kCorrFlick    = 2;
constexpr int32_t kCorrTailPred = 4;

struct FilterNode {
    int32_t s_pos = 0;
    int32_t e_pos = 0;
    int32_t l = 0;
    int32_t r = 0;
    int32_t w = 0;
    int32_t corr_mask = 0;
    uint8_t src_mask = 0;
    const uint16_t* tango = nullptr;
    int32_t tango_len = 0;
};

namespace detail {

constexpr int32_t kHardStopBase = 5500;
constexpr int32_t kHardStopIdiomBase = 6700;
constexpr int32_t kHardStopPerBunsetsu = 350;
constexpr int32_t kMaxBunsetsuBonusSteps = 4;

constexpr int32_t kEdgeSpikeMinDc = 1000;
constexpr int32_t kEdgeSpikeMinEc = 4200;
constexpr int32_t kEdgeSpikeMinExcess = 3000;
constexpr int32_t kEdgeSpikeAgnosticMinEc = 5200;
constexpr int32_t kEdgeSpikeAgnosticDelta = 2200;

constexpr int32_t kKataFuncHijackMinDc = 1200;
constexpr int32_t kKataFuncTopMaxW = 200;
constexpr int32_t kFuncContentReplaceMinDc = 1800;
constexpr int32_t kFuncContentReplaceMinW = 2500;
constexpr int32_t kFuncContentTopMaxW = 150;

constexpr int32_t kEosDanglingMinDc = 1800;

constexpr int32_t kF2MinDc = 3000;
constexpr int32_t kF2MinDrawFull = 1200;
constexpr int32_t kF3ScMinDc = 2200;
constexpr int32_t kF3MinDc = 2600;
constexpr int32_t kF3MinDsynInt = 1000;

constexpr int32_t kTypoCleanFuncLossMinDc = 2000;
constexpr int32_t kTypoCleanMaxDc = 3200;
constexpr int32_t kTypoCleanMaxDsynInt = 800;
constexpr int32_t kTypoCleanHighSynMaxDc = 2200;

constexpr int32_t kSameStructMaxDsyn = 900;
constexpr int32_t kSameStructCapBase = 3800;
constexpr int32_t kSameStructCapPerBunsetsu = 350;
constexpr int32_t kSameStructPersonBonus = 1000;

constexpr int32_t kDiffMaxDsynIdiom = 3600;
constexpr int32_t kDiffMaxDsynNonShatter = 3200;
constexpr int32_t kDiffMaxDsynShatter = 2600;
constexpr int32_t kDiffJointCapBase = 4400;
constexpr int32_t kDiffJointCapIdiom = 5200;
constexpr int32_t kDiffJointCapPerBunsetsu = 250;
constexpr int32_t kDiffIdiomKanaBonus = 1200;

inline bool isPureHiragana(const uint16_t* s, int32_t len) noexcept {
    if (!s || len <= 0) return false;
    for (int32_t i = 0; i < len; ++i) {
        const uint16_t ch = s[i];
        if (!((ch >= 0x3041u && ch <= 0x3096u) || ch == 0x30FCu)) return false;
    }
    return true;
}

inline bool isPureKatakana(const uint16_t* s, int32_t len) noexcept {
    if (!s || len <= 0) return false;
    for (int32_t i = 0; i < len; ++i) {
        const uint16_t ch = s[i];
        if (!((ch >= 0x30A1u && ch <= 0x30F6u) || ch == 0x30FCu)) return false;
    }
    return true;
}

inline bool containsHiragana(const uint16_t* s, int32_t len) noexcept {
    if (!s) return false;
    for (int32_t i = 0; i < len; ++i) {
        if (s[i] >= 0x3041u && s[i] <= 0x3096u) return true;
    }
    return false;
}

inline bool isSmallKanaChar(uint16_t ch) noexcept {
    switch (ch) {
        case 0x3041u: case 0x3043u: case 0x3045u: case 0x3047u: case 0x3049u:
        case 0x3083u: case 0x3085u: case 0x3087u: case 0x3063u: case 0x308Eu:
        case 0x30A1u: case 0x30A3u: case 0x30A5u: case 0x30A7u: case 0x30A9u:
        case 0x30E3u: case 0x30E5u: case 0x30E7u: case 0x30C3u: case 0x30EEu:
            return true;
        default:
            return false;
    }
}

inline bool kataToHiraEquals(const uint16_t* kata, int32_t klen, const uint16_t* hira, int32_t hlen) noexcept {
    if (klen != hlen || !kata || !hira) return false;
    for (int32_t i = 0; i < klen; ++i) {
        const uint16_t kc = kata[i];
        const uint16_t mapped = (kc >= 0x30A1u && kc <= 0x30F6u) ? static_cast<uint16_t>(kc - 0x60u) : kc;
        if (mapped != hira[i]) return false;
    }
    return true;
}

inline bool isPureHiraganaSpan(const uint16_t* input, int32_t input_len, int32_t s_pos, int32_t e_pos) noexcept {
    if (!input || s_pos < 0 || e_pos > input_len || s_pos >= e_pos) return false;
    for (int32_t i = s_pos; i < e_pos; ++i) {
        const uint16_t ch = input[i];
        if (ch < 0x3041u || ch > 0x3096u) return false;
    }
    return true;
}

inline bool isNaiKanjiSwap(const uint16_t* top_t, int32_t top_len, const uint16_t* cand_t, int32_t cand_len) noexcept {
    return top_len == 2 && cand_len == 2 &&
        top_t[0] == 0x306Au && top_t[1] == 0x3044u &&   // ない
        cand_t[0] == 0x7121u && cand_t[1] == 0x3044u;   // 無い
}

inline bool isSafeBoundary(const NativeMozcSegmenter* seg, int32_t prev_r, int32_t curr_l) noexcept {
    if (!seg) return true;
    return seg->isBoundary(prev_r, curr_l);
}

inline int32_t safePrefixPenalty(const NativeMozcSegmenter* seg, int32_t lid) noexcept {
    return seg ? seg->prefixPenalty(lid) : 0;
}

inline int32_t safeSuffixPenalty(const NativeMozcSegmenter* seg, int32_t rid) noexcept {
    return seg ? seg->suffixPenalty(rid) : 0;
}

inline bool isAdjacentPairMorphotacticallyValid(uint64_t pfr, uint64_t fl) noexcept {
    using namespace pos_flags;
    if ((pfr & kConjTaConn) != 0ULL && (fl & kTaTeFollowable) == 0ULL) return false;
    if ((pfr & kConjUConn) != 0ULL && (fl & kAuxiliaryVerb) == 0ULL) return false;
    if ((pfr & kConjGaruConn) != 0ULL &&
        (fl & (kVerbSuffix | kAdjectiveSuffix | kNounSuffix | kNonIndependent)) == 0ULL) {
        return false;
    }
    if ((pfr & kKagyoTaVerb) != 0ULL && (fl & kVerbSuffix) != 0ULL && (fl & kTeSuffix) == 0ULL) return false;
    if ((pfr & kWagyoRenyoVerb) != 0ULL && (fl & kTeSuffix) != 0ULL) return false;
    if ((pfr & kAdjective) != 0ULL && (pfr & kConjBase) != 0ULL && (fl & kTaAux) != 0ULL) return false;
    if ((pfr & kConjImperative) != 0ULL &&
        (fl & (kNonIndependent | kVerbSuffix | kAuxiliaryVerb)) != 0ULL) {
        return false;
    }
    if ((pfr & kVerbIndependent) != 0ULL && (pfr & kConjRenyo) != 0ULL && (fl & kCopulaDesuDa) != 0ULL) return false;
    if ((pfr & kContentNoun) != 0ULL && (fl & kVerbSuffix) != 0ULL) return false;
    if ((pfr & kNounPrefix) != 0ULL &&
        (fl & (kFunc | kConjunction | kFiller | kVerbSuffix | kAdjectiveSuffix)) != 0ULL) {
        return false;
    }
    if ((pfr & kVerbPrefix) != 0ULL && (fl & kVerb) == 0ULL) return false;
    if ((pfr & kPrefix) != 0ULL && (fl & kPrefix) != 0ULL) return false;
    return true;
}

} // namespace detail

struct Top1Span {
    int32_t s_pos = 0;
    int32_t e_pos = 0;
    int32_t l = 0;
    int32_t r = 0;
    int32_t w = 0;
    uint64_t flags_l = 0ULL;
    bool is_func = false;
    bool is_alien_func = false;
    bool is_pure_hira = false;
    bool is_small_kana_single = false;
    int32_t tango_off = 0;
    int32_t tango_len = 0;
};

struct Top1Edge {
    int32_t s_pos = 0;
    int32_t prev_r = 0;
    int32_t curr_l = 0;
    int32_t edge_cost = 0;
};

struct FilterState {
    bool has_top1 = false;
    bool has_left_context = false;
    int32_t top_cost = 0;
    int32_t top_int_syn = 0;
    int32_t top_pref_pen = 0;
    int32_t top_suff_pen = 0;
    int32_t top_eos_cost = 0;
    int32_t top_syn_int = 0;
    int32_t top_syn_full = 0;
    int32_t top_raw_full = 0;
    int32_t top_node_count = 0;
    int32_t top_bunsetsu_count = 1;
    int32_t top_max_edge = 0;
    bool top_is_clean = true;
    bool top_is_pure_kata = false;
    bool top_is_tail_pred = false;
    bool top_has_unknown = false;
    bool top_has_idiom = false;
    int32_t top_bare_arabic_count = 0;
    uint64_t top_first_flags = 0ULL;
    uint64_t top_last_flags = 0ULL;
    bool top_has_suffix_or_conj = false;
    bool input_has_digit = false;
    int32_t filter_trials = 0;
    int32_t max_filter_trials = 64;

    std::vector<Top1Span> top_spans;
    std::vector<Top1Edge> top_edges;
    std::vector<uint16_t> top_tango_buf;
    std::vector<uint8_t> has_matched_func_span;
    std::vector<int32_t> top_span_inside_count;
    std::vector<uint8_t> top_span_has_gen_suffix;
    std::vector<FilterNode> node_buf;

    void begin(int32_t n_requested, const uint16_t* input_u16, int32_t input_len, bool has_left_ctx = false) {
        has_top1 = false;
        has_left_context = has_left_ctx;
        top_cost = 0;
        top_int_syn = 0;
        top_pref_pen = 0;
        top_suff_pen = 0;
        top_eos_cost = 0;
        top_syn_int = 0;
        top_syn_full = 0;
        top_raw_full = 0;
        top_node_count = 0;
        top_bunsetsu_count = 1;
        top_max_edge = 0;
        top_is_clean = true;
        top_is_pure_kata = false;
        top_is_tail_pred = false;
        top_has_unknown = false;
        top_has_idiom = false;
        top_bare_arabic_count = 0;
        top_first_flags = 0ULL;
        top_last_flags = 0ULL;
        top_has_suffix_or_conj = false;
        filter_trials = 0;
        max_filter_trials = std::min(192, std::max(64, n_requested * 4));
        top_spans.clear();
        top_edges.clear();
        top_tango_buf.clear();
        input_has_digit = false;
        if (input_u16 && input_len > 0) {
            for (int32_t i = 0; i < input_len; ++i) {
                if (isBmpUnicodeDigit(input_u16[i])) {
                    input_has_digit = true;
                    break;
                }
            }
        }
    }

    void reset() {
        has_top1 = false;
        has_left_context = false;
        top_int_syn = 0;
        top_pref_pen = 0;
        top_suff_pen = 0;
        top_eos_cost = 0;
        top_is_pure_kata = false;
        top_spans.clear();
        top_edges.clear();
        top_tango_buf.clear();
        has_matched_func_span.clear();
        top_span_inside_count.clear();
        top_span_has_gen_suffix.clear();
        node_buf.clear();
        filter_trials = 0;
    }

    void shrinkIfOversized() {
        reset();
        if (top_spans.capacity() > kMaxRetainedCapacity) {
            std::vector<Top1Span>().swap(top_spans);
            std::vector<Top1Edge>().swap(top_edges);
            std::vector<uint8_t>().swap(has_matched_func_span);
            std::vector<int32_t>().swap(top_span_inside_count);
            std::vector<uint8_t>().swap(top_span_has_gen_suffix);
            std::vector<FilterNode>().swap(node_buf);
        }
        if (top_tango_buf.capacity() > 512u) {
            std::vector<uint16_t>().swap(top_tango_buf);
        }
    }
};

inline int32_t hardStopDelta(bool top_has_idiom, int32_t top_bunsetsu_count) noexcept {
    const int32_t base = top_has_idiom ? detail::kHardStopIdiomBase : detail::kHardStopBase;
    const int32_t steps = std::clamp(top_bunsetsu_count - 1, 0, detail::kMaxBunsetsuBonusSteps);
    return base + detail::kHardStopPerBunsetsu * steps;
}

inline bool isArabicFollowable(uint64_t flags) noexcept {
    using namespace pos_flags;
    return (flags & kNumber) != 0ULL ||
        ((flags & kNounSuffix) != 0ULL && (flags & kPersonSuffix) == 0ULL);
}

inline bool passesTop1HardMorphotactics(
    const FilterNode* nodes,
    size_t m,
    const NativePosClassTable* pos_table,
    const uint16_t* input_u16,
    int32_t input_len,
    bool input_has_digit
) noexcept {
    using namespace pos_flags;
    if (m == 0) return true;
    for (size_t i = 0; i < m; ++i) {
        const FilterNode& nd = nodes[i];
        if ((nd.src_mask & (kSrcUser | kSrcLearned)) != 0u) continue;
        if (m >= 2 && nd.tango_len == 1 && nd.tango && detail::isSmallKanaChar(nd.tango[0])) {
            const bool lone_input_small = input_u16 && nd.s_pos >= 0 && nd.s_pos < input_len &&
                (nd.e_pos - nd.s_pos) == 1 && detail::isSmallKanaChar(input_u16[nd.s_pos]);
            if (!lone_input_small) return false;
        }
        if (!pos_table) continue;
        const uint64_t fl = pos_table->flagsFor(nd.l);
        const uint64_t fr = pos_table->flagsFor(nd.r);
        if (m >= 2 && (fl & kSymbolGeneralOrPunct) != 0ULL &&
            detail::isPureHiraganaSpan(input_u16, input_len, nd.s_pos, nd.e_pos)) {
            return false;
        }
        if (m >= 2 && (fl & kFiller) != 0ULL) return false;
        if (!input_has_digit && (fr & kNumberArabic) != 0ULL && i + 1 < m) {
            const uint64_t next_flags = pos_table->flagsFor(nodes[i + 1].l);
            if (!isArabicFollowable(next_flags)) return false;
        }
        if (i > 0) {
            const FilterNode& prev = nodes[i - 1];
            if ((prev.src_mask & (kSrcUser | kSrcLearned)) != 0u) continue;
            const uint64_t pfr = pos_table->flagsFor(prev.r);
            if (!detail::isAdjacentPairMorphotacticallyValid(pfr, fl)) return false;
        }
    }
    return true;
}

inline bool isChunkHardValid(
    const FilterNode* nodes,
    size_t m,
    const NativePosClassTable* pos_table,
    const uint16_t* input_u16,
    int32_t input_len
) noexcept {
    using namespace pos_flags;
    if (m == 0) return false;
    bool input_has_digit = false;
    if (input_u16 && input_len > 0) {
        for (int32_t i = 0; i < input_len; ++i) {
            if (isBmpUnicodeDigit(input_u16[i])) {
                input_has_digit = true;
                break;
            }
        }
    }
    for (size_t i = 0; i < m; ++i) {
        const FilterNode& nd = nodes[i];
        if ((nd.src_mask & (kSrcUser | kSrcLearned)) != 0u) continue;
        if (nd.src_mask == kSrcUnknown && m >= 2) return false;
        if (m >= 2 && nd.tango_len == 1 && nd.tango && detail::isSmallKanaChar(nd.tango[0])) {
            const bool lone_input_small = input_u16 && nd.s_pos >= 0 && nd.s_pos < input_len &&
                (nd.e_pos - nd.s_pos) == 1 && detail::isSmallKanaChar(input_u16[nd.s_pos]);
            if (!lone_input_small) return false;
        }
        if (!pos_table) continue;
        const uint64_t fl = pos_table->flagsFor(nd.l);
        const uint64_t fr = pos_table->flagsFor(nd.r);
        if (m >= 2 && (fl & kSymbolGeneralOrPunct) != 0ULL &&
            detail::isPureHiraganaSpan(input_u16, input_len, nd.s_pos, nd.e_pos)) {
            return false;
        }
        if (m >= 2 && (fl & kFiller) != 0ULL) return false;
        if ((fl & kAlienFunc) != 0ULL) return false;
        if (!input_has_digit && (fr & kNumberArabic) != 0ULL && i + 1 < m) {
            const uint64_t next_flags = pos_table->flagsFor(nodes[i + 1].l);
            if (!isArabicFollowable(next_flags)) return false;
        }
        if (i > 0) {
            const FilterNode& prev = nodes[i - 1];
            if ((prev.src_mask & (kSrcUser | kSrcLearned)) != 0u) continue;
            const uint64_t pfr = pos_table->flagsFor(prev.r);
            if (!detail::isAdjacentPairMorphotacticallyValid(pfr, fl)) return false;
        }
    }
    return true;
}

inline bool isCounterTerminatedArabicRun(
    const FilterNode* nodes,
    size_t m,
    size_t idx,
    const NativePosClassTable* pos_table
) noexcept {
    using namespace pos_flags;
    size_t j = idx + 1;
    while (j < m && (pos_table->flagsFor(nodes[j].l) & kNumber) != 0ULL) {
        ++j;
    }
    if (j >= m) return false;
    const uint64_t end_flags = pos_table->flagsFor(nodes[j].l);
    return (end_flags & kNounSuffix) != 0ULL && (end_flags & kPersonSuffix) == 0ULL;
}

inline void recordTop1(
    FilterState& st,
    const FilterNode* nodes,
    size_t m,
    int32_t total_cost,
    const NativeConnectionMatrix* conn,
    const NativeMozcSegmenter* seg,
    const NativePosClassTable* pos_table
) {
    using namespace pos_flags;
    st.has_top1 = true;
    st.top_cost = total_cost;
    st.top_node_count = static_cast<int32_t>(m);
    st.top_max_edge = 0;
    st.top_is_clean = true;
    st.top_is_pure_kata = (m == 1 && detail::isPureKatakana(nodes[0].tango, nodes[0].tango_len));
    st.top_is_tail_pred = false;
    st.top_has_unknown = false;
    st.top_has_idiom = (m == 1);
    st.top_bare_arabic_count = 0;
    st.top_has_suffix_or_conj = false;
    st.top_first_flags = 0ULL;
    st.top_last_flags = 0ULL;
    st.top_spans.clear();
    st.top_edges.clear();
    st.top_tango_buf.clear();

    if (m == 0) {
        st.top_int_syn = 0;
        st.top_pref_pen = 0;
        st.top_suff_pen = 0;
        st.top_eos_cost = 0;
        st.top_syn_int = 0;
        st.top_syn_full = 0;
        st.top_raw_full = 0;
        st.top_bunsetsu_count = 1;
        return;
    }

    st.top_spans.reserve(m);
    if (m > 1) st.top_edges.reserve(m - 1);
    st.has_matched_func_span.resize(m);
    st.top_span_inside_count.resize(m);
    st.top_span_has_gen_suffix.resize(m);

    int32_t bos_cost = 0;
    int32_t int_raw = 0;
    int32_t int_syn = 0;
    int32_t b_count = 1;
    int32_t pref_pen = 0;
    int32_t suff_pen = 0;

    for (size_t i = 0; i < m; ++i) {
        const FilterNode& nd = nodes[i];
        const uint64_t fl = pos_table ? pos_table->flagsFor(nd.l) : 0ULL;
        const uint64_t fr = pos_table ? pos_table->flagsFor(nd.r) : 0ULL;
        const int32_t base_l = pos_table ? pos_table->baselineInCostFor(nd.l) : 0;

        if (i == 0) {
            bos_cost = conn->cost(0, nd.l);
            pref_pen = detail::safePrefixPenalty(seg, nd.l);
            st.top_first_flags = fl;
        } else {
            const int32_t prev_r = nodes[i - 1].r;
            const int32_t ec = conn->cost(prev_r, nd.l);
            int_raw += ec;
            if (ec > base_l) int_syn += (ec - base_l);
            if (ec > st.top_max_edge) st.top_max_edge = ec;
            if (detail::isSafeBoundary(seg, prev_r, nd.l)) ++b_count;
            st.top_edges.push_back(Top1Edge{nd.s_pos, prev_r, nd.l, ec});
        }
        if (i == m - 1) {
            suff_pen = detail::safeSuffixPenalty(seg, nd.r);
            st.top_last_flags = fl;
        }

        if ((nd.corr_mask & (kCorrOmission | kCorrFlick)) != 0) st.top_is_clean = false;
        if ((nd.corr_mask & kCorrTailPred) != 0) st.top_is_tail_pred = true;
        if ((nd.src_mask & kSrcUnknown) != 0u) st.top_has_unknown = true;
        const bool pure_hira = detail::isPureHiragana(nd.tango, nd.tango_len);
        if (nd.tango_len >= 4 && !pure_hira && detail::containsHiragana(nd.tango, nd.tango_len)) {
            st.top_has_idiom = true;
        }
        if (pos_table && (fr & kNumberArabic) != 0ULL &&
            !isCounterTerminatedArabicRun(nodes, m, i, pos_table)) {
            ++st.top_bare_arabic_count;
        }
        if ((fl & (kNounSuffix | kConjunction)) != 0ULL) st.top_has_suffix_or_conj = true;

        const int32_t toff = static_cast<int32_t>(st.top_tango_buf.size());
        if (nd.tango && nd.tango_len > 0) {
            st.top_tango_buf.insert(st.top_tango_buf.end(), nd.tango, nd.tango + nd.tango_len);
        }

        Top1Span sp;
        sp.s_pos = nd.s_pos;
        sp.e_pos = nd.e_pos;
        sp.l = nd.l;
        sp.r = nd.r;
        sp.w = nd.w;
        sp.flags_l = fl;
        sp.is_func = (fl & kFunc) != 0ULL;
        sp.is_alien_func = (fl & kAlienFunc) != 0ULL;
        sp.is_pure_hira = pure_hira;
        sp.is_small_kana_single = (nd.tango_len == 1 && nd.tango && detail::isSmallKanaChar(nd.tango[0]));
        sp.tango_off = toff;
        sp.tango_len = nd.tango_len;
        st.top_spans.push_back(sp);
    }
    const int32_t eos_cost = conn->cost(nodes[m - 1].r, 0);
    const int32_t bos_base = pos_table ? pos_table->baselineInCostFor(nodes[0].l) : 0;
    const int32_t bos_syn = std::max(0, bos_cost - bos_base);
    st.top_bunsetsu_count = b_count;
    st.top_int_syn = int_syn;
    st.top_pref_pen = pref_pen;
    st.top_suff_pen = suff_pen;
    st.top_eos_cost = eos_cost;
    st.top_syn_int = int_syn + eos_cost + suff_pen;
    st.top_syn_full = bos_syn + pref_pen + st.top_syn_int;
    st.top_raw_full = bos_cost + int_raw + eos_cost + pref_pen + suff_pen;
}

inline Verdict evaluateCandidate(
    FilterState& st,
    const FilterNode* nodes,
    size_t m,
    int32_t total_cost,
    const NativeConnectionMatrix* conn,
    const NativeMozcSegmenter* seg,
    const NativePosClassTable* pos_table,
    const uint16_t* input_u16,
    int32_t input_len,
    bool is_standalone_unigram,
    bool count_trial_and_allow_stop = true,
    bool allow_stop_enumeration = true
) {
    using namespace pos_flags;
    if (m == 0) return Verdict::kBadCandidate;
    if (!st.has_top1) return Verdict::kGood;

    if (count_trial_and_allow_stop) {
        ++st.filter_trials;
        if (st.filter_trials > st.max_filter_trials) {
            return allow_stop_enumeration ? Verdict::kStopEnumeration : Verdict::kBadCandidate;
        }
    }

    const int32_t dc = total_cost - st.top_cost;

    bool has_any_ul = false;
    bool all_ul = true;
    int32_t cand_mask = 0;
    int32_t cand_bare_arabic_count = 0;
    bool all_nodes_are_number = (m > 0 && pos_table != nullptr);
    bool cand_has_person = false;
    bool cand_has_suffix_or_conj = false;
    bool cand_has_long_hira = false;
    bool cand_all_pure_kata = true;

    for (size_t i = 0; i < m; ++i) {
        const FilterNode& nd = nodes[i];
        const bool is_ul = (nd.src_mask & (kSrcUser | kSrcLearned)) != 0u;
        if (is_ul) has_any_ul = true;
        else all_ul = false;
        cand_mask |= nd.corr_mask;
        if (pos_table) {
            const uint64_t fl = pos_table->flagsFor(nd.l);
            const uint64_t fr = pos_table->flagsFor(nd.r);
            if ((fl & kNumber) == 0ULL) all_nodes_are_number = false;
            if ((fr & kNumberArabic) != 0ULL &&
                !isCounterTerminatedArabicRun(nodes, m, i, pos_table)) {
                ++cand_bare_arabic_count;
            }
            if ((fl & kProperNounPerson) != 0ULL) cand_has_person = true;
            if ((fl & (kNounSuffix | kConjunction)) != 0ULL) cand_has_suffix_or_conj = true;
        }
        if (nd.tango_len >= 2 && detail::isPureHiragana(nd.tango, nd.tango_len)) {
            cand_has_long_hira = true;
        }
        if (!detail::isPureKatakana(nd.tango, nd.tango_len)) {
            cand_all_pure_kata = false;
        }
    }

    if (is_standalone_unigram || all_ul) return Verdict::kGood;

    const int32_t boundary_hard_stop_slack = (st.has_left_context ? 3000 : 0) +
        ((pos_table && input_u16 && input_len >= 6 && (st.top_last_flags & kFunc) == 0ULL && st.top_node_count >= 2) ? 3000 : 0);
    if (count_trial_and_allow_stop && allow_stop_enumeration && !has_any_ul && st.top_node_count >= 2) {
        if (dc > hardStopDelta(st.top_has_idiom, st.top_bunsetsu_count) + boundary_hard_stop_slack) {
            return Verdict::kStopEnumeration;
        }
    }

    const size_t top_count = st.top_spans.size();
    std::fill_n(st.has_matched_func_span.begin(), top_count, 0u);
    std::fill_n(st.top_span_inside_count.begin(), top_count, 0);
    std::fill_n(st.top_span_has_gen_suffix.begin(), top_count, 0u);

    bool exact_same_spans = (m == top_count);
    int32_t bos_cost = 0;
    int32_t int_raw = 0;
    int32_t int_syn = 0;
    int32_t predicate_prefix_penalty = 0;
    int32_t pref_pen = 0;
    int32_t suff_pen = 0;

    for (size_t i = 0; i < m; ++i) {
        const FilterNode& nd = nodes[i];
        const bool is_ul = (nd.src_mask & (kSrcUser | kSrcLearned)) != 0u;
        const uint64_t fl = pos_table ? pos_table->flagsFor(nd.l) : 0ULL;
        const uint64_t fr = pos_table ? pos_table->flagsFor(nd.r) : 0ULL;
        const int32_t base_l = pos_table ? pos_table->baselineInCostFor(nd.l) : 0;

        if (i == 0) {
            bos_cost = conn->cost(0, nd.l);
            pref_pen = detail::safePrefixPenalty(seg, nd.l);
        } else {
            const int32_t prev_r = nodes[i - 1].r;
            const int32_t ec = conn->cost(prev_r, nd.l);
            int_raw += ec;
            if (ec > base_l) int_syn += (ec - base_l);
        }
        if (i == m - 1) {
            suff_pen = detail::safeSuffixPenalty(seg, nd.r);
        }

        int32_t matched_top_idx = -1;
        for (size_t t = 0; t < top_count; ++t) {
            const Top1Span& sp = st.top_spans[t];
            if (sp.s_pos == nd.s_pos && sp.e_pos == nd.e_pos) {
                matched_top_idx = static_cast<int32_t>(t);
                if (sp.is_func && (fl & kFunc) != 0ULL) {
                    st.has_matched_func_span[t] = 1u;
                } else if (sp.is_func && nd.tango &&
                           detail::isNaiKanjiSwap(
                               st.top_tango_buf.data() + sp.tango_off, sp.tango_len,
                               nd.tango, nd.tango_len)) {
                    st.has_matched_func_span[t] = 1u;
                }
            } else if (nd.s_pos >= sp.s_pos && nd.e_pos <= sp.e_pos) {
                ++st.top_span_inside_count[t];
                if ((fl & kNounSuffixGeneral) != 0ULL) {
                    st.top_span_has_gen_suffix[t] = 1u;
                }
            }
        }
        if (matched_top_idx < 0) exact_same_spans = false;
        const bool same_as_top_node = matched_top_idx >= 0 &&
            st.top_spans[static_cast<size_t>(matched_top_idx)].l == nd.l &&
            st.top_spans[static_cast<size_t>(matched_top_idx)].r == nd.r;

        // --- 1A. Hard Morphotactics ---
        if (!is_ul) {
            if ((nd.src_mask & kSrcUnknown) != 0u && !st.top_has_unknown) {
                return Verdict::kBadCandidate;
            }
            if (!same_as_top_node) {
                if (m >= 2 && nd.tango_len == 1 && nd.tango && detail::isSmallKanaChar(nd.tango[0])) {
                    const bool allowed_same_span = matched_top_idx >= 0 &&
                        st.top_spans[static_cast<size_t>(matched_top_idx)].is_small_kana_single;
                    if (!allowed_same_span) return Verdict::kBadCandidate;
                }
                if (pos_table) {
                    if (m >= 2 && (fl & kSymbolGeneralOrPunct) != 0ULL &&
                        detail::isPureHiraganaSpan(input_u16, input_len, nd.s_pos, nd.e_pos)) {
                        return Verdict::kBadCandidate;
                    }
                    if (m >= 2 && (fl & kFiller) != 0ULL) return Verdict::kBadCandidate;
                    if ((fl & kAlienFunc) != 0ULL) {
                        const bool same_alien = matched_top_idx >= 0 &&
                            st.top_spans[static_cast<size_t>(matched_top_idx)].is_alien_func;
                        if (!same_alien) return Verdict::kBadCandidate;
                    }
                    if (i == 0 && !has_any_ul) {
                        const uint64_t t0f = st.top_first_flags;
                        if (!st.has_left_context && m >= 2 && (fl & kParticle) != 0ULL && (t0f & kParticle) == 0ULL) {
                            // Mirror the competing case particle + verb check in NBestCandidateFilter.
                            const auto& verb = nodes[1];
                            const int32_t extra_prefix = std::max(0, pref_pen - st.top_pref_pen);
                            const bool same_predicate_boundary = top_count > 0 && cand_mask == 0 &&
                                dc - extra_prefix < detail::kEdgeSpikeMinDc && (fl & kCaseParticle) != 0ULL &&
                                (t0f & kVerbIndependent) != 0ULL && st.top_spans[0].is_pure_hira &&
                                verb.e_pos == st.top_spans[0].e_pos &&
                                verb.r == st.top_spans[0].r && (pos_table->flagsFor(verb.l) & kVerbIndependent) != 0ULL &&
                                verb.tango && verb.tango_len >= 2 &&
                                verb.tango[0] >= 0x4E00u && verb.tango[0] <= 0x9FFFu;
                            if (!same_predicate_boundary) return Verdict::kBadCandidate;
                            predicate_prefix_penalty = extra_prefix;
                        }
                        const uint64_t hard_suffix = kVerbSuffix | kAdjectiveSuffix | kCounterSuffix | kPersonSuffix | kRegionSuffix;
                        if ((fl & hard_suffix) != 0ULL && (t0f & hard_suffix) == 0ULL) {
                            return Verdict::kBadCandidate;
                        }
                        if ((fl & kNounSuffixGeneral) != 0ULL && (t0f & kNounSuffixGeneral) == 0ULL && m >= 2) {
                            const uint64_t next_flags = pos_table->flagsFor(nodes[1].l);
                            if ((next_flags & (kParticle | kCopulaDesuDa)) == 0ULL) {
                                return Verdict::kBadCandidate;
                            }
                        }
                    }
                    if (!st.input_has_digit && (fr & kNumberArabic) != 0ULL) {
                        if (i + 1 < m) {
                            const uint64_t next_flags = pos_table->flagsFor(nodes[i + 1].l);
                            if (!isArabicFollowable(next_flags)) {
                                return Verdict::kBadCandidate;
                            }
                        }
                        if (!all_nodes_are_number && cand_bare_arabic_count >= 2 && st.top_bare_arabic_count == 0) {
                            return Verdict::kBadCandidate;
                        }
                    }
                }
            }
        }

        if (i > 0) {
            const FilterNode& prev = nodes[i - 1];
            const bool prev_ul = (prev.src_mask & (kSrcUser | kSrcLearned)) != 0u;
            const int32_t prev_r = prev.r;
            const int32_t ec = conn->cost(prev_r, nd.l);
            const uint64_t pfr = pos_table ? pos_table->flagsFor(prev_r) : 0ULL;
            const bool is_bnd = detail::isSafeBoundary(seg, prev_r, nd.l);

            bool in_top_edges = false;
            for (const Top1Edge& e : st.top_edges) {
                if (e.s_pos == nd.s_pos && e.prev_r == prev_r && e.curr_l == nd.l) {
                    in_top_edges = true;
                    break;
                }
            }

            if (!is_ul && !prev_ul && pos_table) {
                if (!in_top_edges && !detail::isAdjacentPairMorphotacticallyValid(pfr, fl)) {
                    return Verdict::kBadCandidate;
                }
                if (i == m - 1 && dc >= detail::kEosDanglingMinDc &&
                    (st.top_last_flags & kContentNoun) == 0ULL &&
                    (fl & kContentNoun) != 0ULL) {
                    if ((pfr & kTeParticle) != 0ULL) return Verdict::kBadCandidate;
                    if ((pfr & kAdjective) != 0ULL && (pfr & kConjRenyoTe) != 0ULL) return Verdict::kBadCandidate;
                }
            }

            if (!is_ul && pos_table && is_bnd) {
                if (dc >= detail::kKataFuncHijackMinDc &&
                    (fl & (kContentNoun | kNounSuffix)) != 0ULL &&
                    detail::isPureKatakana(nd.tango, nd.tango_len)) {
                    for (size_t t = 0; t < top_count; ++t) {
                        const Top1Span& sp = st.top_spans[t];
                        if (sp.is_func && st.has_matched_func_span[t] == 0u &&
                            sp.w <= detail::kKataFuncTopMaxW && sp.is_pure_hira &&
                            nd.s_pos < sp.e_pos && nd.e_pos > sp.s_pos &&
                            detail::kataToHiraEquals(
                                nd.tango, nd.tango_len,
                                st.top_tango_buf.data() + sp.tango_off, sp.tango_len)) {
                            return Verdict::kBadCandidate;
                        }
                    }
                }
                if (dc >= detail::kFuncContentReplaceMinDc &&
                    nd.w >= detail::kFuncContentReplaceMinW &&
                    (fl & (kContentNoun | kVerbIndependent | kNounSuffix)) != 0ULL &&
                    !detail::isPureHiragana(nd.tango, nd.tango_len) &&
                    matched_top_idx >= 0) {
                    const Top1Span& sp = st.top_spans[static_cast<size_t>(matched_top_idx)];
                    if (sp.is_func && st.has_matched_func_span[static_cast<size_t>(matched_top_idx)] == 0u &&
                        sp.w <= detail::kFuncContentTopMaxW && sp.is_pure_hira) {
                        return Verdict::kBadCandidate;
                    }
                }
            }

            // --- 1B. Normalized Local Edge Spike Gate ---
            if (!is_ul && !prev_ul && !has_any_ul) {
                const bool is_ranuki = pos_table &&
                    (pfr & kIchidanRenyo) != 0ULL &&
                    (fl & kSuffixReru) != 0ULL;
                if (!is_ranuki && dc >= detail::kEdgeSpikeMinDc && !in_top_edges) {
                    if (pos_table) {
                        if (ec >= detail::kEdgeSpikeMinEc && (ec - base_l) >= detail::kEdgeSpikeMinExcess) {
                            return Verdict::kBadCandidate;
                        }
                    } else {
                        if (ec >= detail::kEdgeSpikeAgnosticMinEc &&
                            ec >= st.top_max_edge + detail::kEdgeSpikeAgnosticDelta) {
                            return Verdict::kBadCandidate;
                        }
                    }
                }
            }
        }
    }

    if (has_any_ul) return Verdict::kGood;
    if (st.top_is_tail_pred && (cand_mask & kCorrTailPred) == 0) return Verdict::kGood;

    int32_t missing_func_count = 0;
    for (size_t t = 0; t < top_count; ++t) {
        if (st.top_spans[t].is_func && st.has_matched_func_span[t] == 0u) ++missing_func_count;
    }
    bool has_shattered_top_node = false;
    for (size_t t = 0; t < top_count; ++t) {
        if (st.top_span_inside_count[t] >= 2) {
            has_shattered_top_node = true;
            break;
        }
    }

    const int32_t eos_cost = conn->cost(nodes[m - 1].r, 0);
    const int32_t bos_base = pos_table ? pos_table->baselineInCostFor(nodes[0].l) : 0;
    const int32_t bos_syn = std::max(0, bos_cost - bos_base);
    const uint64_t bos_flags = pos_table ? pos_table->flagsFor(nodes[0].l) : 0ULL;
    const bool bos_is_func_continuation = st.has_left_context && pos_table != nullptr &&
        (bos_flags & (kParticle | kAuxiliaryVerb)) != 0ULL;
    const int32_t bos_pref_discount = bos_is_func_continuation
        ? std::max(0, pref_pen - st.top_pref_pen) : predicate_prefix_penalty;
    const FilterNode& last_node = nodes[m - 1];
    const uint64_t last_flags_l = pos_table ? pos_table->flagsFor(last_node.l) : 0ULL;
    const uint64_t last_flags_r = pos_table ? pos_table->flagsFor(last_node.r) : 0ULL;
    const bool is_mid_typing_predicate_stem = pos_table != nullptr &&
        m >= 2 &&
        input_u16 != nullptr &&
        input_len >= 6 &&
        (st.top_last_flags & kFunc) == 0ULL &&
        last_node.tango_len >= 2 &&
        (last_flags_l & (kVerbIndependent | kAdjective)) != 0ULL &&
        (last_flags_r & (kConjTaConn | kConjUConn)) != 0ULL;
    const bool allow_mid_typing_eos_discount = is_mid_typing_predicate_stem &&
        missing_func_count == 0 &&
        (int_syn - st.top_int_syn) <= 1200;
    const int32_t eos_suff_discount = allow_mid_typing_eos_discount ? std::max(0, suff_pen - st.top_suff_pen) : 0;
    const int32_t eos_conn_discount = allow_mid_typing_eos_discount ? std::max(0, eos_cost - st.top_eos_cost) : 0;
    const int32_t syn_int = int_syn + eos_cost + suff_pen;
    const int32_t syn_full = bos_syn + pref_pen + syn_int;
    const int32_t raw_full = bos_cost + int_raw + eos_cost + pref_pen + suff_pen;
    const int32_t raw_dsyn_int = syn_int - st.top_syn_int;
    const int32_t dsyn_int = raw_dsyn_int - eos_suff_discount - eos_conn_discount;
    const int32_t dsyn_full = (syn_full - st.top_syn_full) - bos_pref_discount - eos_suff_discount - eos_conn_discount;
    const int32_t draw_full = raw_full - st.top_raw_full;
    const int32_t eff_dc = std::max(0, dc - bos_pref_discount - eos_suff_discount);

    // Clean-incumbent Omission / Flick-Typo guard (applies to both m == 1 and m >= 2).
    const bool is_noisy_edit = (cand_mask & (kCorrOmission | kCorrFlick)) != 0;
    if (st.top_is_clean && is_noisy_edit) {
        if (missing_func_count > 0 && dc >= detail::kTypoCleanFuncLossMinDc) {
            return Verdict::kBadCandidate;
        }
        if (dc > detail::kTypoCleanMaxDc || (pos_table && raw_dsyn_int > detail::kTypoCleanMaxDsynInt && dc > detail::kTypoCleanHighSynMaxDc)) {
            return Verdict::kBadCandidate;
        }
    }

    // Whole-input single-node dictionary entries and exact-reading pure-katakana orthographic
    // splits of a single-node pure-katakana Top-1 bypass multi-node F-rules and 2D envelope.
    if (m == 1 || (st.top_node_count == 1 && st.top_is_pure_kata && cand_mask == 0 && cand_all_pure_kata)) {
        return Verdict::kGood;
    }

    // Rule F1
    if (pos_table && m >= 2 &&
        nodes[m - 1].tango_len == 1 &&
        (pos_table->flagsFor(nodes[m - 1].l) & kContentNoun) != 0ULL &&
        (pos_table->flagsFor(nodes[m - 2].r) & kCaseParticle) != 0ULL &&
        (st.top_last_flags & kFunc) != 0ULL) {
        return Verdict::kBadCandidate;
    }

    // Rule F3
    if (pos_table && missing_func_count > 0 && !st.top_has_idiom) {
        if (cand_has_suffix_or_conj && !st.top_has_suffix_or_conj && dc >= detail::kF3ScMinDc) {
            return Verdict::kBadCandidate;
        }
        if (dc >= detail::kF3MinDc && (has_shattered_top_node || dsyn_int >= detail::kF3MinDsynInt || !exact_same_spans)) {
            return Verdict::kBadCandidate;
        }
    }

    // Rule F2: a single dictionary entry sets top_has_idiom even for ordinary kana
    // words. Check high-cost suffix splits of those words too, without penalizing names.
    const bool known_kana_word = st.top_node_count == 1 && st.top_is_clean &&
        !st.top_is_tail_pred && !st.top_has_unknown && !cand_has_person &&
        (st.top_is_pure_kata || st.top_spans[0].is_pure_hira);
    if (pos_table && has_shattered_top_node && (!st.top_has_idiom || known_kana_word) &&
        dc >= detail::kF2MinDc && draw_full >= detail::kF2MinDrawFull) {
        // Keep noun compounds inside the single-word cost budget. The ordinary
        // syntax and joint cost checks still apply below.
        const auto& stem = nodes[0];
        const auto all_kanji = [](const auto& node) noexcept {
            if (!node.tango || node.tango_len <= 0) return false;
            for (int32_t i = 0; i < node.tango_len; ++i) {
                if (node.tango[i] < 0x4E00u || node.tango[i] > 0x9FFFu) return false;
            }
            return true;
        };
        const bool noun_compound = known_kana_word && st.top_is_pure_kata && m == 2 && cand_mask == 0 &&
            dc <= detail::kSameStructCapBase && (bos_flags & kContentNoun) != 0ULL &&
            stem.l == st.top_spans[0].l && stem.tango_len >= 2 &&
            last_node.e_pos - last_node.s_pos >= 2 && all_kanji(stem) && all_kanji(last_node);
        // Mirror the noun + kanji content word check in NBestCandidateFilter.kt.
        const bool katakana_split = known_kana_word && st.top_is_pure_kata && m == 2 && cand_mask == 0 &&
            nodes[0].l != st.top_spans[0].l && last_node.r != st.top_spans[0].r &&
            (bos_flags & kContentNoun) != 0ULL &&
            (last_flags_l & (kContentNoun | kVerbIndependent)) != 0ULL &&
            (last_flags_l & kProperNounOther) == 0ULL &&
            last_node.tango && last_node.tango_len > 0 &&
            last_node.tango[0] >= 0x4E00u && last_node.tango[0] <= 0x9FFFu;
        for (size_t t = 0; t < top_count; ++t) {
            if (st.top_span_inside_count[t] >= 2 &&
                ((st.top_span_has_gen_suffix[t] != 0u && !noun_compound) || katakana_split) &&
                (st.top_spans[t].flags_l & kProperNounPerson) == 0ULL) {
                return Verdict::kBadCandidate;
            }
        }
    }

    // --- 1C. Normalized 2D (ΔC, ΔS_syn) Envelope ---
    const bool bos_is_standalone_affix = pos_table &&
        nodes[0].l == nodes[0].r &&
        (bos_flags & (kPrefix | kNounSuffix)) != 0ULL;
    const bool has_normalized_syn = (pos_table != nullptr);
    const int32_t eff_dsyn = (has_shattered_top_node || bos_is_standalone_affix) ? dsyn_full : dsyn_int;
    const bool same_struct = exact_same_spans && (!has_normalized_syn || eff_dsyn <= detail::kSameStructMaxDsyn) && missing_func_count == 0;
    const int32_t b_steps = std::clamp(st.top_bunsetsu_count - 1, 0, detail::kMaxBunsetsuBonusSteps);

    if (same_struct) {
        const int32_t cap = detail::kSameStructCapBase +
            detail::kSameStructCapPerBunsetsu * b_steps +
            (cand_has_person ? detail::kSameStructPersonBonus : 0);
        if (eff_dc > cap) return Verdict::kBadCandidate;
    } else {
        if (has_normalized_syn) {
            const int32_t max_dsyn = st.top_has_idiom
                ? detail::kDiffMaxDsynIdiom
                : (!has_shattered_top_node ? detail::kDiffMaxDsynNonShatter : detail::kDiffMaxDsynShatter);
            if (eff_dsyn > max_dsyn) return Verdict::kBadCandidate;
        }
        const int32_t idiom_bonus = (st.top_has_idiom && st.top_node_count >= 2 && cand_has_long_hira)
            ? detail::kDiffIdiomKanaBonus
            : 0;
        const int32_t joint_cap = (st.top_has_idiom ? detail::kDiffJointCapIdiom : detail::kDiffJointCapBase) +
            detail::kDiffJointCapPerBunsetsu * b_steps +
            idiom_bonus;
        const int32_t syn_pen = (has_normalized_syn && eff_dsyn > 0) ? (eff_dsyn / 2) : 0;
        if (eff_dc + syn_pen > joint_cap) return Verdict::kBadCandidate;
    }

    return Verdict::kGood;
}

} // namespace nbest_filter
} // namespace converter_native
