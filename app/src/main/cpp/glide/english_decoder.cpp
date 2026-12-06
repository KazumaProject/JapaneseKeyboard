#include "sumire_glide.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <unordered_map>
#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace sumire::glide {

namespace {

constexpr float kNegInf = -1e30f;
constexpr int16_t kPriorScale = 100;  // Fixed-point 0.01 precision
constexpr int16_t kNoWordPriorQ = -32000;

inline float logsumexp2(float a, float b) {
    if (a <= kNegInf * 0.5f) return b;
    if (b <= kNegInf * 0.5f) return a;
    float m = a > b ? a : b;
    return m + std::log(std::exp(a - m) + std::exp(b - m));
}

inline uint16_t read_u16_be(const uint8_t* p) {
    return static_cast<uint16_t>((static_cast<uint16_t>(p[0]) << 8) | p[1]);
}

inline uint32_t read_u32_be(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}

inline int32_t read_i32_be(const uint8_t* p) {
    return static_cast<int32_t>(read_u32_be(p));
}

// Compact 16-byte Trie node (supports up to 2,097,151 nodes -> ~7 MB RAM for 190K words)
struct EnTrieNode {
    uint32_t first_child = 0;
    uint32_t next_sibling = 0;
    // Bit layout: parent (21 bits) | ch (5 bits: 0..25) | has_word (1 bit) | depth (5 bits: 0..31)
    uint32_t meta = 0;
    int16_t word_prior_q = kNoWordPriorQ;
    int16_t max_subtree_prior_q = kNoWordPriorQ;

    inline uint32_t parent() const { return meta & 0x1FFFFFu; }
    inline uint8_t ch() const { return static_cast<uint8_t>((meta >> 21) & 0x1Fu); }
    inline bool has_word() const { return ((meta >> 26) & 0x1u) != 0; }
    inline uint8_t depth() const { return static_cast<uint8_t>((meta >> 27) & 0x1Fu); }

    inline void set_meta(uint32_t parent_id, uint8_t c, bool word, uint8_t d) {
        meta = (parent_id & 0x1FFFFFu) |
               ((static_cast<uint32_t>(c) & 0x1Fu) << 21) |
               ((word ? 1u : 0u) << 26) |
               ((static_cast<uint32_t>(d) & 0x1Fu) << 27);
    }

    inline void set_has_word(bool word) {
        if (word) {
            meta |= (1u << 26);
        } else {
            meta &= ~(1u << 26);
        }
    }
};

inline int16_t cost_to_prior_q(int32_t word_cost) {
    int32_t clamped = word_cost < 700 ? 700 : (word_cost > 12000 ? 12000 : word_cost);
    float norm = static_cast<float>(clamped - 700) / 1000.0f;  // 0.0 .. 11.3
    float prior = -0.50f * norm;                               // 0.0 .. -5.65 nats
    int32_t q = static_cast<int32_t>(std::lround(prior * static_cast<float>(kPriorScale)));
    if (q < -30000) q = -30000;
    if (q > 30000) q = 30000;
    return static_cast<int16_t>(q);
}

inline bool is_vowel_ascii(char c) {
    return c == 'a' || c == 'i' || c == 'u' || c == 'e' || c == 'o';
}

// Returns true if `w` can be cleanly parsed as standard Japanese Romaji (e.g. "tanuki", "tanaka",
// "anime", "ramen", "gogo", "konan", "sami", "no", "to"). Used in Romaji hybrid mode so Japanese
// words that also appear as loanwords in the English dictionary never hijack Hiragana output.
bool is_strictly_romaji_parseable(const std::string& w) {
    const size_t n = w.size();
    size_t i = 0;
    while (i < n) {
        char c = w[i];
        if (is_vowel_ascii(c)) {
            ++i;
            continue;
        }
        // 'n' before non-vowel/non-y or at word end, or "nn"
        if (c == 'n') {
            if (i + 1 == n) {
                ++i;
                continue;
            }
            if (w[i + 1] == 'n') {
                i += 2;
                continue;
            }
            if (!is_vowel_ascii(w[i + 1]) && w[i + 1] != 'y') {
                ++i;
                continue;
            }
        }
        // Sokuon doubled consonant (excluding l, v, x, q, y, w, n)
        if (i + 1 < n && w[i + 1] == c &&
            (c == 'k' || c == 's' || c == 't' || c == 'h' || c == 'm' || c == 'r' ||
             c == 'g' || c == 'z' || c == 'd' || c == 'b' || c == 'p' || c == 'f' ||
             c == 'j' || c == 'c')) {
            ++i;
            continue;
        }
        // 3-char syllables: sha/shi/shu/she/sho, chi/cha/chu/che/cho, tsu, dhi/dhu, etc.
        if (i + 2 < n && is_vowel_ascii(w[i + 2])) {
            char c2 = w[i + 1];
            bool ok3 =
                (c2 == 'y' && (c == 'k' || c == 's' || c == 't' || c == 'n' || c == 'h' ||
                               c == 'm' || c == 'r' || c == 'g' || c == 'z' || c == 'j' ||
                               c == 'd' || c == 'b' || c == 'p' || c == 'f' || c == 'c')) ||
                (c == 's' && c2 == 'h') ||
                (c == 'c' && c2 == 'h') ||
                (c == 't' && c2 == 's' && w[i + 2] == 'u') ||
                (c == 't' && c2 == 'h' && (w[i + 2] == 'i' || w[i + 2] == 'u')) ||
                (c == 'd' && c2 == 'h' && (w[i + 2] == 'i' || w[i + 2] == 'u'));
            if (ok3) {
                i += 3;
                continue;
            }
        }
        // 2-char CV syllable (exclude 'l' and 'v' which are almost always English rather than Romaji)
        if (i + 1 < n && is_vowel_ascii(w[i + 1]) &&
            (c == 'k' || c == 's' || c == 't' || c == 'n' || c == 'h' || c == 'm' ||
             c == 'y' || c == 'r' || c == 'w' || c == 'g' || c == 'z' || c == 'j' ||
             c == 'd' || c == 'b' || c == 'p' || c == 'f')) {
            i += 2;
            continue;
        }
        return false;
    }
    return n > 0;
}

struct BeamScores {
    float p_b = kNegInf;
    float p_nb = kNegInf;
};

}  // namespace

struct EnglishLexiconModel::Impl {
    std::vector<EnTrieNode> nodes;
    int word_count = 0;
    bool loaded = false;

    uint32_t find_child(uint32_t node_id, uint8_t c) const {
        uint32_t cur = nodes[node_id].first_child;
        while (cur != 0) {
            if (nodes[cur].ch() == c) return cur;
            cur = nodes[cur].next_sibling;
        }
        return 0;
    }

    uint32_t get_or_add_child(uint32_t node_id, uint8_t c, uint8_t depth) {
        uint32_t existing = find_child(node_id, c);
        if (existing != 0) return existing;
        if (nodes.size() >= 0x1FFFF0u) return 0;
        uint32_t new_id = static_cast<uint32_t>(nodes.size());
        EnTrieNode node;
        node.next_sibling = nodes[node_id].first_child;
        node.set_meta(node_id, c, false, depth);
        nodes.push_back(node);
        nodes[node_id].first_child = new_id;
        return new_id;
    }

    std::string reconstruct_word(uint32_t node_id) const {
        uint8_t depth = nodes[node_id].depth();
        std::string out(depth, 'a');
        uint32_t cur = node_id;
        for (int i = static_cast<int>(depth) - 1; i >= 0 && cur != 0; --i) {
            out[static_cast<size_t>(i)] = static_cast<char>('a' + nodes[cur].ch());
            cur = nodes[cur].parent();
        }
        return out;
    }
};

EnglishLexiconModel::EnglishLexiconModel() : impl_(std::make_unique<Impl>()) {}
EnglishLexiconModel::~EnglishLexiconModel() = default;

bool EnglishLexiconModel::is_loaded() const {
    return impl_->loaded;
}

int EnglishLexiconModel::word_count() const {
    return impl_->word_count;
}

bool EnglishLexiconModel::load_qgix_from_file(const std::string& path) {
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs) return false;
    std::streamsize sz = ifs.tellg();
    if (sz <= 0) return false;
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    if (!ifs.read(reinterpret_cast<char*>(buf.data()), sz)) return false;
    return load_qgix_from_memory(buf.data(), buf.size());
}

bool EnglishLexiconModel::load_qgix_from_memory(const uint8_t* data, size_t size) {
    if (!data || size < 16) return false;
    size_t pos = 0;

    uint16_t magic_len = read_u16_be(data + pos);
    pos += 2;
    if (magic_len != 4 || pos + 4 > size) return false;
    if (std::memcmp(data + pos, "QGIX", 4) != 0) return false;
    pos += 4;

    if (pos + 8 > size) return false;
    uint32_t version = read_u32_be(data + pos);
    pos += 4;
    if (version != 1 && version != 2) return false;

    uint32_t entry_count = read_u32_be(data + pos);
    pos += 4;
    if (entry_count == 0 || entry_count > 600000) return false;

    impl_->nodes.clear();
    impl_->nodes.reserve(static_cast<size_t>(entry_count) * 2 + 1024);
    EnTrieNode root;
    root.set_meta(0, 0, false, 0);
    impl_->nodes.push_back(root);

    int loaded_words = 0;
    for (uint32_t idx = 0; idx < entry_count; ++idx) {
        if (pos + 2 > size) return false;
        uint16_t wlen = read_u16_be(data + pos);
        pos += 2;
        if (pos + wlen + 4 > size) return false;
        const char* wptr = reinterpret_cast<const char*>(data + pos);
        pos += wlen;
        int32_t word_cost = read_i32_be(data + pos);
        pos += 4;
        if (version == 1) {
            if (pos + 20 > size) return false;
            pos += 20;
        }

        if (wlen < 2 || wlen > 24) continue;
        bool valid = true;
        for (uint16_t i = 0; i < wlen; ++i) {
            if (wptr[i] < 'a' || wptr[i] > 'z') {
                valid = false;
                break;
            }
        }
        if (!valid) continue;

        uint32_t cur = 0;
        for (uint16_t i = 0; i < wlen; ++i) {
            uint8_t c = static_cast<uint8_t>(wptr[i] - 'a');
            cur = impl_->get_or_add_child(cur, c, static_cast<uint8_t>(i + 1));
            if (cur == 0) break;
        }
        if (cur == 0) continue;

        int16_t pq = cost_to_prior_q(word_cost);
        if (!impl_->nodes[cur].has_word() || pq > impl_->nodes[cur].word_prior_q) {
            if (!impl_->nodes[cur].has_word()) {
                ++loaded_words;
            }
            impl_->nodes[cur].set_has_word(true);
            impl_->nodes[cur].word_prior_q = pq;
            if (pq > impl_->nodes[cur].max_subtree_prior_q) {
                impl_->nodes[cur].max_subtree_prior_q = pq;
            }
        }
    }

    // Bottom-up propagation of max_subtree_prior_q (parent index is always < child index)
    for (size_t i = impl_->nodes.size() - 1; i >= 1; --i) {
        int16_t child_max = impl_->nodes[i].max_subtree_prior_q;
        uint32_t p = impl_->nodes[i].parent();
        if (child_max > impl_->nodes[p].max_subtree_prior_q) {
            impl_->nodes[p].max_subtree_prior_q = child_max;
        }
    }

    impl_->word_count = loaded_words;
    impl_->loaded = (loaded_words > 0);
    return impl_->loaded;
}

std::vector<EnglishCandidate> EnglishLexiconModel::decode_ctc_beam(
    const float* log_probs,
    int num_frames,
    int top_k) const {
    if (!impl_->loaded || !log_probs || num_frames <= 0 || top_k <= 0) return {};

    constexpr int kBeamWidth = 64;
    constexpr int kTopChars = 8;
    constexpr float kDoubleLetterRescuePenalty = -0.55f;
    constexpr float kLookaheadWeight = 0.40f;
    constexpr float kLengthBonus = 0.12f;
    constexpr float kInvPriorScale = 1.0f / static_cast<float>(kPriorScale);

    std::unordered_map<uint32_t, BeamScores> beam;
    beam.reserve(kBeamWidth * 4);
    beam[0] = BeamScores{0.0f, kNegInf};

    std::unordered_map<uint32_t, BeamScores> next_beam;
    next_beam.reserve(kBeamWidth * 8);

    std::vector<std::pair<uint8_t, float>> top_chars;
    top_chars.reserve(26);

    for (int t = 0; t < num_frames; ++t) {
        const float* row = log_probs + t * kVocabSize;
        float lp_blank = row[0];
        // Skip near-certain blank frames (huge speedup with zero accuracy loss)
        if (lp_blank > -0.001f) {
            continue;
        }

        top_chars.clear();
        float max_char_lp = kNegInf;
        for (uint8_t c = 0; c < 26; ++c) {
            float lp = row[c + 1];
            if (lp > max_char_lp) max_char_lp = lp;
            top_chars.emplace_back(c, lp);
        }
        std::partial_sort(
            top_chars.begin(),
            top_chars.begin() + kTopChars,
            top_chars.end(),
            [](const auto& a, const auto& b) { return a.second > b.second; });
        top_chars.resize(kTopChars);

        next_beam.clear();

        auto add_b = [&](uint32_t node_id, float val) {
            auto it = next_beam.find(node_id);
            if (it == next_beam.end()) {
                next_beam.emplace(node_id, BeamScores{val, kNegInf});
            } else {
                it->second.p_b = logsumexp2(it->second.p_b, val);
            }
        };
        auto add_nb = [&](uint32_t node_id, float val) {
            auto it = next_beam.find(node_id);
            if (it == next_beam.end()) {
                next_beam.emplace(node_id, BeamScores{kNegInf, val});
            } else {
                it->second.p_nb = logsumexp2(it->second.p_nb, val);
            }
        };

        for (const auto& kv : beam) {
            uint32_t node_id = kv.first;
            float p_b = kv.second.p_b;
            float p_nb = kv.second.p_nb;
            float p_tot = logsumexp2(p_b, p_nb);

            // 1. Blank transition
            add_b(node_id, p_tot + lp_blank);

            bool has_last = (node_id != 0);
            uint8_t last_ch = has_last ? impl_->nodes[node_id].ch() : 255;

            // 2. Character transitions constrained to English Trie
            for (const auto& cp : top_chars) {
                uint8_t c = cp.first;
                float lp_c = cp.second;
                if (lp_c < max_char_lp - 7.5f) break;

                if (has_last && c == last_ch) {
                    // CTC repeated same-character collapse
                    if (p_nb > kNegInf * 0.5f) {
                        add_nb(node_id, p_nb + lp_c);
                    }
                    // True double letter (e.g. "hello", "good", "running")
                    uint32_t dbl_child = impl_->find_child(node_id, c);
                    if (dbl_child != 0) {
                        if (p_b > kNegInf * 0.5f) {
                            add_nb(dbl_child, p_b + lp_c);
                        }
                        if (p_nb > kNegInf * 0.5f) {
                            add_nb(dbl_child, p_nb + lp_c + kDoubleLetterRescuePenalty);
                        }
                    }
                } else {
                    uint32_t child = impl_->find_child(node_id, c);
                    if (child != 0) {
                        add_nb(child, p_tot + lp_c);
                        // Fast straight-through 1-frame double-letter rescue
                        uint32_t grand = impl_->find_child(child, c);
                        if (grand != 0) {
                            add_nb(grand, p_tot + lp_c + kDoubleLetterRescuePenalty);
                        }
                    }
                }
            }
        }

        // Prune beam using CTC score + admissible Trie subtree prior lookahead
        if (next_beam.size() > static_cast<size_t>(kBeamWidth)) {
            std::vector<std::pair<uint32_t, float>> ranked;
            ranked.reserve(next_beam.size());
            for (const auto& kv : next_beam) {
                float ctc = logsumexp2(kv.second.p_b, kv.second.p_nb);
                float lookahead = static_cast<float>(impl_->nodes[kv.first].max_subtree_prior_q) * kInvPriorScale;
                float score = ctc + kLookaheadWeight * lookahead;
                ranked.emplace_back(kv.first, score);
            }
            std::nth_element(
                ranked.begin(),
                ranked.begin() + kBeamWidth,
                ranked.end(),
                [](const auto& a, const auto& b) { return a.second > b.second; });
            ranked.resize(kBeamWidth);

            beam.clear();
            for (const auto& r : ranked) {
                beam.emplace(r.first, next_beam[r.first]);
            }
        } else {
            beam.swap(next_beam);
        }
    }

    std::vector<EnglishCandidate> results;
    results.reserve(beam.size() + 4);
    for (const auto& kv : beam) {
        const EnTrieNode& node = impl_->nodes[kv.first];
        if (!node.has_word() || node.depth() < 2) continue;
        float ctc = logsumexp2(kv.second.p_b, kv.second.p_nb);
        float prior = static_cast<float>(node.word_prior_q) * kInvPriorScale;
        float total = ctc + prior + kLengthBonus * static_cast<float>(node.depth());
        EnglishCandidate cand;
        cand.word = impl_->reconstruct_word(kv.first);
        cand.ctc_score = ctc;
        cand.prior_score = prior;
        cand.total_score = total;
        results.push_back(std::move(cand));
    }

    // 1-letter early-lift completion fallback if beam ended on incomplete prefixes (e.g., "androi" -> "android")
    if (results.empty()) {
        for (const auto& kv : beam) {
            uint32_t parent_id = kv.first;
            if (parent_id == 0 || impl_->nodes[parent_id].depth() < 2) continue;
            float base_ctc = logsumexp2(kv.second.p_b, kv.second.p_nb) - 2.5f;
            uint32_t child = impl_->nodes[parent_id].first_child;
            while (child != 0) {
                const EnTrieNode& cn = impl_->nodes[child];
                if (cn.has_word() && cn.depth() >= 3) {
                    float prior = static_cast<float>(cn.word_prior_q) * kInvPriorScale;
                    EnglishCandidate cand;
                    cand.word = impl_->reconstruct_word(child);
                    cand.ctc_score = base_ctc;
                    cand.prior_score = prior;
                    cand.total_score = base_ctc + prior + kLengthBonus * static_cast<float>(cn.depth());
                    results.push_back(std::move(cand));
                }
                child = cn.next_sibling;
            }
        }
    }

    std::sort(
        results.begin(),
        results.end(),
        [](const EnglishCandidate& a, const EnglishCandidate& b) {
            return a.total_score > b.total_score;
        });

    // OOV fallback: only surface raw greedy ASCII output when dictionary acoustic fit is weak
    if (results.empty() || results.front().ctc_score < -7.5f) {
        std::string greedy = greedy_decode_romaji(log_probs, num_frames);
        std::string clean_greedy;
        clean_greedy.reserve(greedy.size());
        for (char ch : greedy) {
            if (ch >= 'a' && ch <= 'z') clean_greedy.push_back(ch);
        }
        if (clean_greedy.size() >= 2) {
            bool exists = false;
            for (const auto& c : results) {
                if (c.word == clean_greedy) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                float fallback_score = results.empty() ? -5.0f : (results.front().total_score + 0.5f);
                EnglishCandidate oov;
                oov.word = clean_greedy;
                oov.ctc_score = fallback_score;
                oov.prior_score = -2.5f;
                oov.total_score = fallback_score;
                oov.is_oov = true;
                results.push_back(std::move(oov));
                std::sort(
                    results.begin(),
                    results.end(),
                    [](const EnglishCandidate& a, const EnglishCandidate& b) {
                        return a.total_score > b.total_score;
                    });
            }
        }
    }

    if (static_cast<int>(results.size()) > top_k) {
        results.resize(static_cast<size_t>(top_k));
    }
    return results;
}

bool GlideEngine::load_english_qgix_from_file(const std::string& qgix_path) {
    return english_lex_.load_qgix_from_file(qgix_path);
}

bool GlideEngine::load_english_qgix_from_memory(const uint8_t* qgix_data, size_t qgix_size) {
    return english_lex_.load_qgix_from_memory(qgix_data, qgix_size);
}

bool GlideEngine::is_english_loaded() const {
    return english_lex_.is_loaded();
}

std::vector<EnglishCandidate> GlideEngine::decode_english_swipe(
    const TouchPoint* points,
    int num_points,
    int top_k) const {
    if (!sgm_.is_loaded() || !english_lex_.is_loaded() || !layout_ready_ || num_points <= 0) {
        return {};
    }

    float feats[kMaxFrames * kFeatureDim];
    int n_frames = extract_features(points, num_points, feats, kDefaultResampleDtMs, kMaxFrames);

    std::vector<float> log_probs;
    if (!sgm_.forward_log_probs(feats, n_frames, cached_dct_basis_.data(), layout_.mask, log_probs)) {
        return {};
    }
    return english_lex_.decode_ctc_beam(log_probs.data(), n_frames, top_k);
}

std::vector<KanaCandidate> GlideEngine::decode_romaji_hybrid_swipe(
    const TouchPoint* points,
    int num_points,
    int top_k) const {
    if (!sgm_.is_loaded() || !layout_ready_ || num_points <= 0) return {};

    float feats[kMaxFrames * kFeatureDim];
    int n_frames = extract_features(points, num_points, feats, kDefaultResampleDtMs, kMaxFrames);

    std::vector<float> log_probs;
    if (!sgm_.forward_log_probs(feats, n_frames, cached_dct_basis_.data(), layout_.mask, log_probs)) {
        return {};
    }

    auto ja_cands = decode_romaji_ctc_beam(
        log_probs.data(), n_frames, slm_.is_loaded() ? &slm_ : nullptr, beam_cfg_, top_k);

    if (!english_lex_.is_loaded()) {
        return ja_cands;
    }

    auto en_cands = english_lex_.decode_ctc_beam(log_probs.data(), n_frames, 5);
    if (en_cands.empty()) {
        return ja_cands;
    }

    const EnglishCandidate& en_top = en_cands.front();
    const bool en_in_dict = !en_top.is_oov;
    const size_t en_len = en_top.word.size();
    const float en_min_ctc_floor = -4.5f * static_cast<float>(en_len) - 12.0f;
    const bool en_is_romaji_word = is_strictly_romaji_parseable(en_top.word);

    bool prefer_english = false;
    if (ja_cands.empty()) {
        // Japanese FST produced zero valid readings (e.g. non-Romaji consonant cluster / trailing consonant):
        // always surface the English decode rather than dropping the swipe to empty.
        prefer_english = (en_len >= 2);
    } else if (en_in_dict && !en_is_romaji_word && en_len >= 3 &&
               en_top.prior_score > -2.85f && en_top.ctc_score > en_min_ctc_floor) {
        const KanaCandidate& ja_top = ja_cands.front();
        float ctc_margin = en_top.ctc_score - ja_top.ctc_score;
        float total_margin = en_top.total_score - ja_top.total_score;
        bool ja_looks_natural_overlap =
            (ja_top.lm_score > -5.5f && ctc_margin < 1.2f) ||
            (ja_top.lm_score > -6.6f && ctc_margin < 0.4f);
        if (!ja_looks_natural_overlap) {
            if (en_len >= 4) {
                prefer_english =
                    (ctc_margin > 2.0f && total_margin > 1.5f) ||
                    (total_margin > 3.5f && ctc_margin > -1.5f);
            } else {
                // 3-letter English words ("the", "and", "app", "web", "mac"):
                prefer_english =
                    en_top.prior_score > -1.8f &&
                    ((ctc_margin > 2.5f && total_margin > 2.0f) ||
                     (total_margin > 4.2f && ctc_margin > -0.5f));
            }
        }
    }

#ifdef __ANDROID__
    if (!ja_cands.empty()) {
        const KanaCandidate& jt = ja_cands.front();
        __android_log_print(
            ANDROID_LOG_DEBUG,
            "SumireGlideHybrid",
            "frames=%d pick=%s | JA=%s (ctc=%.2f lm=%.2f tot=%.2f) | EN=%s (ctc=%.2f pr=%.2f tot=%.2f oov=%d)",
            n_frames,
            prefer_english ? "EN" : "JA",
            jt.hiragana.c_str(), jt.ctc_score, jt.lm_score, jt.total_score,
            en_top.word.c_str(), en_top.ctc_score, en_top.prior_score, en_top.total_score,
            en_top.is_oov ? 1 : 0);
    } else {
        __android_log_print(
            ANDROID_LOG_DEBUG,
            "SumireGlideHybrid",
            "frames=%d pick=%s | JA=<empty> | EN=%s (ctc=%.2f pr=%.2f tot=%.2f oov=%d)",
            n_frames,
            prefer_english ? "EN" : "JA",
            en_top.word.c_str(), en_top.ctc_score, en_top.prior_score, en_top.total_score,
            en_top.is_oov ? 1 : 0);
    }
#endif

    if (!prefer_english) {
        // Dual-hit English alternative (iOS 18 style):
        // When Japanese stays #1 (e.g. "make" -> "まけ", "home" -> "ほめ", "code" -> "こで",
        // "time" -> "ちめ", "name" -> "なめ"), still surface a high-frequency English match
        // at the end of the returned list so the IME can place it near the top of the candidate bar.
        if (!ja_cands.empty() && en_in_dict && en_top.ctc_score > en_min_ctc_floor) {
            const KanaCandidate& ja_top = ja_cands.front();
            float ctc_gap = en_top.ctc_score - ja_top.ctc_score;
            bool is_dual_hit_english =
                (en_len >= 4 && en_top.prior_score > -2.15f && ctc_gap >= -1.5f) ||
                (en_len == 3 && en_top.prior_score > -1.25f && ctc_gap >= -1.0f);
            if (is_dual_hit_english) {
                KanaCandidate en_alt;
                en_alt.hiragana = en_top.word;
                en_alt.total_score = en_top.total_score;
                en_alt.ctc_score = en_top.ctc_score;
                en_alt.lm_score = en_top.prior_score;
                ja_cands.push_back(std::move(en_alt));
            }
        }
        return ja_cands;
    }

    std::vector<KanaCandidate> merged;
    merged.reserve(static_cast<size_t>(top_k));
    for (const auto& ec : en_cands) {
        if (!ja_cands.empty() && ec.word.size() < 3) continue;
        KanaCandidate kc;
        kc.hiragana = ec.word;
        kc.total_score = ec.total_score;
        kc.ctc_score = ec.ctc_score;
        kc.lm_score = ec.prior_score;
        merged.push_back(std::move(kc));
        if (static_cast<int>(merged.size()) >= std::min(3, top_k)) break;
    }
    for (const auto& jc : ja_cands) {
        if (static_cast<int>(merged.size()) >= top_k) break;
        merged.push_back(jc);
    }
    return merged;
}

}  // namespace sumire::glide
