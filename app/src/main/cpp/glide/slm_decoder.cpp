#include "sumire_glide.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <unordered_map>
#include <unordered_set>

namespace sumire::glide {

namespace {

constexpr uint8_t kBosId = 86;
constexpr uint8_t kEosId = 87;
constexpr float kLogProbMin = -12.0f;
constexpr float kLogProbMax = 0.0f;
constexpr float kNegInf = -1e30f;

inline float dequantize_u8(uint8_t q) {
    return kLogProbMin + (static_cast<float>(q) / 255.0f) * (kLogProbMax - kLogProbMin);
}

inline uint32_t pack_ngram_key(uint8_t c0, uint8_t c1, uint8_t c2, uint8_t c3) {
    return (static_cast<uint32_t>(c0) & 0x7Fu) |
           ((static_cast<uint32_t>(c1) & 0x7Fu) << 7) |
           ((static_cast<uint32_t>(c2) & 0x7Fu) << 14) |
           ((static_cast<uint32_t>(c3) & 0x7Fu) << 21);
}

inline float logsumexp2(float a, float b) {
    if (a <= kNegInf * 0.5f) return b;
    if (b <= kNegInf * 0.5f) return a;
    float m = a > b ? a : b;
    return m + std::log(std::exp(a - m) + std::exp(b - m));
}

// HIRA_CHARS order matching romaji_expander.py exactly:
// IDs 1..83 = U+3041 ('ぁ') .. U+3093 ('ん'), ID 84 = U+3094 ('ゔ'), ID 85 = U+30FC ('ー')
std::string hira_id_to_utf8(uint8_t id) {
    uint32_t cp = 0;
    if (id >= 1 && id <= 83) {
        cp = 0x3040u + static_cast<uint32_t>(id);
    } else if (id == 84) {
        cp = 0x3094u;
    } else if (id == 85) {
        cp = 0x30FCu;
    } else {
        return "";
    }
    // Encode 3-byte UTF-8 (all Hiragana + choonpu sit in U+3041..U+30FC)
    char buf[4];
    buf[0] = static_cast<char>(0xE0u | ((cp >> 12) & 0x0Fu));
    buf[1] = static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu));
    buf[2] = static_cast<char>(0x80u | (cp & 0x3Fu));
    buf[3] = '\0';
    return std::string(buf, 3);
}

uint8_t utf8_char_to_hira_id(const char* s, size_t& step) {
    uint8_t b0 = static_cast<uint8_t>(s[0]);
    if ((b0 & 0xF0u) == 0xE0u) {
        uint8_t b1 = static_cast<uint8_t>(s[1]);
        uint8_t b2 = static_cast<uint8_t>(s[2]);
        uint32_t cp = ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
        step = 3;
        if (cp >= 0x3041u && cp <= 0x3093u) return static_cast<uint8_t>(cp - 0x3040u);
        if (cp == 0x3094u) return 84;
        if (cp == 0x30FCu) return 85;
        return 0;
    }
    step = 1;
    return 0;
}

std::vector<uint8_t> utf8_to_hira_ids(const std::string& utf8) {
    std::vector<uint8_t> ids;
    size_t i = 0;
    while (i < utf8.size()) {
        size_t step = 1;
        uint8_t id = utf8_char_to_hira_id(utf8.c_str() + i, step);
        if (id > 0) ids.push_back(id);
        i += step;
    }
    return ids;
}

std::string hira_ids_to_utf8(const std::vector<uint8_t>& ids) {
    std::string out;
    out.reserve(ids.size() * 3);
    for (uint8_t id : ids) out += hira_id_to_utf8(id);
    return out;
}

constexpr uint8_t kIdSokuon = 0x3063u - 0x3040u;   // 'っ' = 35
constexpr uint8_t kIdHatsuon = 0x3093u - 0x3040u;  // 'ん' = 83

struct RomajiAutomaton {
    std::unordered_map<std::string, std::vector<uint8_t>> table;
    std::unordered_set<std::string> prefixes;

    RomajiAutomaton() {
        static const std::pair<const char*, const char*> kEntries[] = {
            {"a", "あ"}, {"i", "い"}, {"u", "う"}, {"e", "え"}, {"o", "お"}, {"-", "ー"},
            {"ka", "か"}, {"ki", "き"}, {"ku", "く"}, {"ke", "け"}, {"ko", "こ"},
            {"kya", "きゃ"}, {"kyi", "きぃ"}, {"kyu", "きゅ"}, {"kye", "きぇ"}, {"kyo", "きょ"},
            {"ca", "か"}, {"cu", "く"}, {"co", "こ"},
            {"sa", "さ"}, {"si", "し"}, {"shi", "し"}, {"ci", "し"}, {"su", "す"}, {"se", "せ"}, {"so", "そ"},
            {"sya", "しゃ"}, {"syi", "しぃ"}, {"syu", "しゅ"}, {"sye", "しぇ"}, {"syo", "しょ"},
            {"sha", "しゃ"}, {"shu", "しゅ"}, {"she", "しぇ"}, {"sho", "しょ"},
            {"ta", "た"}, {"ti", "ち"}, {"chi", "ち"}, {"tu", "つ"}, {"tsu", "つ"}, {"te", "て"}, {"to", "と"},
            {"tya", "ちゃ"}, {"tyi", "ちぃ"}, {"tyu", "ちゅ"}, {"tye", "ちぇ"}, {"tyo", "ちょ"},
            {"cha", "ちゃ"}, {"chu", "ちゅ"}, {"che", "ちぇ"}, {"cho", "ちょ"},
            {"cya", "ちゃ"}, {"cyu", "ちゅ"}, {"cye", "ちぇ"}, {"cyo", "ちょ"},
            {"thi", "てぃ"}, {"thu", "てゅ"}, {"twu", "とぅ"},
            {"na", "な"}, {"ni", "に"}, {"nu", "ぬ"}, {"ne", "ね"}, {"no", "の"},
            {"nya", "にゃ"}, {"nyi", "にぃ"}, {"nyu", "にゅ"}, {"nye", "にぇ"}, {"nyo", "にょ"},
            {"nn", "ん"}, {"xn", "ん"},
            {"ha", "は"}, {"hi", "ひ"}, {"hu", "ふ"}, {"fu", "ふ"}, {"he", "へ"}, {"ho", "ほ"},
            {"hya", "ひゃ"}, {"hyi", "ひぃ"}, {"hyu", "ひゅ"}, {"hye", "ひぇ"}, {"hyo", "ひょ"},
            {"fa", "ふぁ"}, {"fi", "ふぃ"}, {"fe", "ふぇ"}, {"fo", "ふぉ"},
            {"fya", "ふゃ"}, {"fyu", "ふゅ"}, {"fyo", "ふょ"},
            {"ma", "ま"}, {"mi", "み"}, {"mu", "む"}, {"me", "め"}, {"mo", "も"},
            {"mya", "みゃ"}, {"myi", "みぃ"}, {"myu", "みゅ"}, {"mye", "みぇ"}, {"myo", "みょ"},
            {"ya", "や"}, {"yu", "ゆ"}, {"yo", "よ"},
            {"ra", "ら"}, {"ri", "り"}, {"ru", "る"}, {"re", "れ"}, {"ro", "ろ"},
            {"rya", "りゃ"}, {"ryi", "りぃ"}, {"ryu", "りゅ"}, {"rye", "りぇ"}, {"ryo", "りょ"},
            {"wa", "わ"}, {"wi", "うぃ"}, {"we", "うぇ"}, {"wo", "を"},
            {"wha", "うぁ"}, {"whi", "うぃ"}, {"whe", "うぇ"}, {"who", "うぉ"},
            {"ga", "が"}, {"gi", "ぎ"}, {"gu", "ぐ"}, {"ge", "げ"}, {"go", "ご"},
            {"gya", "ぎゃ"}, {"gyi", "ぎぃ"}, {"gyu", "ぎゅ"}, {"gye", "ぎぇ"}, {"gyo", "ぎょ"},
            {"za", "ざ"}, {"zi", "じ"}, {"ji", "じ"}, {"zu", "ず"}, {"ze", "ぜ"}, {"zo", "ぞ"},
            {"zya", "じゃ"}, {"zyi", "じぃ"}, {"zyu", "じゅ"}, {"zye", "じぇ"}, {"zyo", "じょ"},
            {"ja", "じゃ"}, {"ju", "じゅ"}, {"je", "じぇ"}, {"jo", "じょ"},
            {"jya", "じゃ"}, {"jyi", "じぃ"}, {"jyu", "じゅ"}, {"jye", "じぇ"}, {"jyo", "じょ"},
            {"da", "だ"}, {"di", "ぢ"}, {"du", "づ"}, {"de", "で"}, {"do", "ど"},
            {"dya", "ぢゃ"}, {"dyu", "ぢゅ"}, {"dyo", "ぢょ"},
            {"dhi", "でぃ"}, {"dhu", "でゅ"}, {"dwu", "どぅ"},
            {"ba", "ば"}, {"bi", "び"}, {"bu", "ぶ"}, {"be", "べ"}, {"bo", "ぼ"},
            {"bya", "びゃ"}, {"byi", "びぃ"}, {"byu", "びゅ"}, {"bye", "びぇ"}, {"byo", "びょ"},
            {"pa", "ぱ"}, {"pi", "ぴ"}, {"pu", "ぷ"}, {"pe", "ぺ"}, {"po", "ぽ"},
            {"pya", "ぴゃ"}, {"pyi", "ぴぃ"}, {"pyu", "ぴゅ"}, {"pye", "ぴぇ"}, {"pyo", "ぴょ"},
            {"va", "ゔぁ"}, {"vi", "ゔぃ"}, {"vu", "ゔ"}, {"ve", "ゔぇ"}, {"vo", "ゔぉ"},
            {"qa", "くぁ"}, {"qi", "くぃ"}, {"qu", "く"}, {"qe", "くぇ"}, {"qo", "くぉ"},
            {"la", "ぁ"}, {"li", "ぃ"}, {"lu", "ぅ"}, {"le", "ぇ"}, {"lo", "ぉ"},
            {"xa", "ぁ"}, {"xi", "ぃ"}, {"xu", "ぅ"}, {"xe", "ぇ"}, {"xo", "ぉ"},
            {"lya", "ゃ"}, {"lyu", "ゅ"}, {"lyo", "ょ"}, {"xya", "ゃ"}, {"xyu", "ゅ"}, {"xyo", "ょ"},
            {"ltu", "っ"}, {"ltsu", "っ"}, {"xtu", "っ"}, {"xtsu", "っ"}, {"lwa", "ゎ"}, {"xwa", "ゎ"},
        };
        prefixes.insert("");
        for (const auto& [rom, kana] : kEntries) {
            std::string r(rom);
            table[r] = utf8_to_hira_ids(kana);
            for (size_t i = 1; i < r.size(); ++i) {
                prefixes.insert(r.substr(0, i));
            }
        }
    }

    static bool is_sokuon_consonant(char ch) {
        switch (ch) {
            case 'k': case 's': case 't': case 'h': case 'm': case 'y':
            case 'r': case 'w': case 'g': case 'z': case 'd': case 'b':
            case 'p': case 'f': case 'j': case 'c': case 'v': case 'q':
                return true;
            default:
                return false;
        }
    }

    static bool is_vowel_or_y(char ch) {
        return ch == 'a' || ch == 'i' || ch == 'u' || ch == 'e' || ch == 'o' || ch == 'y';
    }

    void step(
        const std::string& pending,
        char ch,
        std::vector<std::pair<std::vector<uint8_t>, std::string>>& out) const {
        out.clear();
        std::string buf = pending + ch;
        auto it = table.find(buf);
        if (it != table.end()) {
            out.emplace_back(it->second, "");
            return;
        }
        if (prefixes.count(buf)) {
            out.emplace_back(std::vector<uint8_t>{}, std::move(buf));
            return;
        }
        if (pending == "n" && !is_vowel_or_y(ch) && ch != 'n') {
            std::vector<std::pair<std::vector<uint8_t>, std::string>> sub;
            step("", ch, sub);
            for (auto& [em, nxt] : sub) {
                std::vector<uint8_t> merged;
                merged.reserve(1 + em.size());
                merged.push_back(kIdHatsuon);
                merged.insert(merged.end(), em.begin(), em.end());
                out.emplace_back(std::move(merged), std::move(nxt));
            }
            return;
        }
        if (pending.size() == 1 && pending[0] == ch && is_sokuon_consonant(ch)) {
            out.emplace_back(std::vector<uint8_t>{kIdSokuon}, std::string(1, ch));
            return;
        }
        if (pending == "t" && ch == 'c') {
            out.emplace_back(std::vector<uint8_t>{kIdSokuon}, "c");
            return;
        }
    }
};

const RomajiAutomaton& get_automaton() {
    static const RomajiAutomaton instance;
    return instance;
}

inline char vocab_id_to_char(int cid) {
    if (cid >= 1 && cid <= 26) return static_cast<char>('a' + (cid - 1));
    if (cid == 27) return '-';
    return '\0';
}

}  // namespace

struct SlmLanguageModel::Impl {
    bool loaded = false;
    std::vector<float> unigram_lp;
    std::vector<uint32_t> ngram_keys;
    std::vector<uint8_t> ngram_vals;
    std::vector<uint32_t> child_start;
    std::vector<uint8_t> child_count;
    std::vector<uint8_t> char_id;
    std::vector<uint8_t> is_end;

    bool parse(const uint8_t* data, size_t size) {
        if (size < 20 || std::memcmp(data, "SLM1", 4) != 0) return false;
        uint32_t version = 0, n_uni = 0, n_ngrams = 0, n_nodes = 0;
        std::memcpy(&version, data + 4, 4);
        std::memcpy(&n_uni, data + 8, 4);
        std::memcpy(&n_ngrams, data + 12, 4);
        std::memcpy(&n_nodes, data + 16, 4);
        if (version != 1) return false;

        size_t need = 20 + 4ull * n_uni + 5ull * n_ngrams + 7ull * n_nodes;
        if (size < need) return false;

        size_t pos = 20;
        unigram_lp.resize(n_uni);
        std::memcpy(unigram_lp.data(), data + pos, 4ull * n_uni);
        pos += 4ull * n_uni;

        ngram_keys.resize(n_ngrams);
        std::memcpy(ngram_keys.data(), data + pos, 4ull * n_ngrams);
        pos += 4ull * n_ngrams;

        ngram_vals.resize(n_ngrams);
        std::memcpy(ngram_vals.data(), data + pos, n_ngrams);
        pos += n_ngrams;

        child_start.resize(n_nodes);
        std::memcpy(child_start.data(), data + pos, 4ull * n_nodes);
        pos += 4ull * n_nodes;

        child_count.resize(n_nodes);
        std::memcpy(child_count.data(), data + pos, n_nodes);
        pos += n_nodes;

        char_id.resize(n_nodes);
        std::memcpy(char_id.data(), data + pos, n_nodes);
        pos += n_nodes;

        is_end.resize(n_nodes);
        std::memcpy(is_end.data(), data + pos, n_nodes);

        loaded = true;
        return true;
    }

    bool lookup_ngram(uint32_t key, float& out_lp) const {
        auto it = std::lower_bound(ngram_keys.begin(), ngram_keys.end(), key);
        if (it != ngram_keys.end() && *it == key) {
            size_t idx = static_cast<size_t>(it - ngram_keys.begin());
            out_lp = dequantize_u8(ngram_vals[idx]);
            return true;
        }
        return false;
    }
};

SlmLanguageModel::SlmLanguageModel() : impl_(std::make_unique<Impl>()) {}
SlmLanguageModel::~SlmLanguageModel() = default;

bool SlmLanguageModel::load_from_file(const std::string& path) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return false;
    auto sz = f.tellg();
    if (sz <= 0) return false;
    f.seekg(0, std::ios::beg);
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    if (!f.read(reinterpret_cast<char*>(buf.data()), sz)) return false;
    return load_from_memory(buf.data(), buf.size());
}

bool SlmLanguageModel::load_from_memory(const uint8_t* data, size_t size) {
    return impl_->parse(data, size);
}

bool SlmLanguageModel::is_loaded() const { return impl_->loaded; }

float SlmLanguageModel::score_char(const uint8_t* hist, int hist_len, uint8_t next_id) const {
    if (!impl_->loaded) return 0.0f;
    uint8_t h0 = kBosId, h1 = kBosId, h2 = kBosId;
    if (hist_len >= 3) {
        h0 = hist[hist_len - 3];
        h1 = hist[hist_len - 2];
        h2 = hist[hist_len - 1];
    } else if (hist_len == 2) {
        h1 = hist[0];
        h2 = hist[1];
    } else if (hist_len == 1) {
        h2 = hist[0];
    }

    float lp = 0.0f;
    if (impl_->lookup_ngram(pack_ngram_key(h0, h1, h2, next_id), lp)) return lp;
    if (impl_->lookup_ngram(pack_ngram_key(0, h1, h2, next_id), lp)) return lp - 0.35f;
    if (impl_->lookup_ngram(pack_ngram_key(0, 0, h2, next_id), lp)) return lp - 0.70f;
    if (next_id < impl_->unigram_lp.size()) return impl_->unigram_lp[next_id] - 1.05f;
    return kLogProbMin;
}

int SlmLanguageModel::trie_step(int node_id, uint8_t cid) const {
    if (!impl_->loaded || node_id < 0 || static_cast<size_t>(node_id) >= impl_->child_start.size()) {
        return -1;
    }
    int start = static_cast<int>(impl_->child_start[node_id]);
    int cnt = static_cast<int>(impl_->child_count[node_id]);
    if (cnt == 0) return -1;
    int lo = start;
    int hi = start + cnt - 1;
    while (lo <= hi) {
        int mid = (lo + hi) >> 1;
        uint8_t val = impl_->char_id[mid];
        if (val == cid) return mid;
        if (val < cid) lo = mid + 1;
        else hi = mid - 1;
    }
    return -1;
}

int SlmLanguageModel::trie_step_seq(int node_id, const uint8_t* ids, int len) const {
    int cur = node_id;
    for (int i = 0; i < len; ++i) {
        cur = trie_step(cur, ids[i]);
        if (cur < 0) return -1;
    }
    return cur;
}

bool SlmLanguageModel::trie_is_word_end(int node_id) const {
    if (!impl_->loaded || node_id < 0 || static_cast<size_t>(node_id) >= impl_->is_end.size()) {
        return false;
    }
    return impl_->is_end[node_id] != 0;
}

namespace {

struct BeamKey {
    std::vector<uint8_t> hira;
    std::string pend;
    int last_cid = 0;
    int tnode = 0;

    bool operator==(const BeamKey& o) const {
        return last_cid == o.last_cid && tnode == o.tnode && pend == o.pend && hira == o.hira;
    }
};

struct BeamKeyHash {
    size_t operator()(const BeamKey& k) const {
        size_t h = std::hash<int>{}(k.last_cid) ^ (std::hash<int>{}(k.tnode) << 1);
        for (uint8_t b : k.hira) h = h * 1315423911u ^ b;
        for (char c : k.pend) h = h * 31u ^ static_cast<uint8_t>(c);
        return h;
    }
};

struct BeamVal {
    float pb = kNegInf;
    float pnb = kNegInf;
    float lm = 0.0f;
};

void advance_trie_lm(
    const std::vector<uint8_t>& hira,
    const std::vector<uint8_t>& emitted,
    int tnode,
    const SlmLanguageModel* lm,
    const BeamConfig& cfg,
    std::vector<std::pair<int, float>>& out) {
    out.clear();
    if (emitted.empty()) {
        out.emplace_back(tnode, 0.0f);
        return;
    }

    float lm_delta = 0.0f;
    if (lm && lm->is_loaded()) {
        uint8_t hist[6];
        int hlen = 0;
        int start = std::max(0, static_cast<int>(hira.size()) - 3);
        for (int i = start; i < static_cast<int>(hira.size()); ++i) hist[hlen++] = hira[i];
        for (uint8_t cid : emitted) {
            lm_delta += lm->score_char(hist, hlen, cid);
            if (hlen < 6) {
                hist[hlen++] = cid;
            } else {
                hist[0] = hist[1]; hist[1] = hist[2]; hist[2] = cid; hlen = 3;
            }
        }
    }
    float base = cfg.lm_weight * lm_delta + cfg.length_bonus * static_cast<float>(emitted.size());

    if (!lm || !lm->is_loaded()) {
        out.emplace_back(0, base);
        return;
    }

    if (tnode >= 0) {
        int nxt = lm->trie_step_seq(tnode, emitted.data(), static_cast<int>(emitted.size()));
        if (nxt >= 0) {
            out.emplace_back(nxt, base + cfg.trie_in_dict_bonus * static_cast<float>(emitted.size()));
        } else {
            out.emplace_back(-1, base + cfg.trie_oov_penalty);
        }
    } else {
        out.emplace_back(-1, base + cfg.trie_oov_penalty * 0.5f);
    }

    if (tnode > 0 && lm->trie_is_word_end(tnode)) {
        int nxt_root = lm->trie_step_seq(0, emitted.data(), static_cast<int>(emitted.size()));
        if (nxt_root >= 0) {
            out.emplace_back(
                nxt_root,
                base + cfg.trie_in_dict_bonus * static_cast<float>(emitted.size()) + cfg.segment_restart_penalty);
        }
    }
}

}  // namespace

std::vector<KanaCandidate> decode_romaji_ctc_beam(
    const float* log_probs,
    int num_frames,
    const SlmLanguageModel* lm,
    const BeamConfig& cfg,
    int top_k) {
    const auto& aut = get_automaton();

    using BeamMap = std::unordered_map<BeamKey, BeamVal, BeamKeyHash>;
    BeamMap beams;
    beams.reserve(static_cast<size_t>(cfg.beam_width) * 4);
    beams[BeamKey{{}, "", 0, 0}] = BeamVal{0.0f, kNegInf, 0.0f};

    auto add_hyp = [](BeamMap& tbl, BeamKey&& key, float pb, float pnb, float lm_s) {
        auto it = tbl.find(key);
        if (it == tbl.end()) {
            tbl.emplace(std::move(key), BeamVal{pb, pnb, lm_s});
        } else {
            it->second.pb = logsumexp2(it->second.pb, pb);
            it->second.pnb = logsumexp2(it->second.pnb, pnb);
            if (lm_s > it->second.lm) it->second.lm = lm_s;
        }
    };

    std::vector<std::pair<std::vector<uint8_t>, std::string>> trans;
    std::vector<std::pair<int, float>> trie_branches;
    std::vector<std::pair<int, float>> top_chars;
    top_chars.reserve(kNumKeys);

    for (int t = 0; t < num_frames; ++t) {
        const float* frame = log_probs + t * kVocabSize;
        const float p_blank_t = frame[0];

        // Blank-skip fast path (>99.5% blank probability)
        if (p_blank_t > -0.005f) {
            BeamMap next_beams;
            next_beams.reserve(beams.size() + 4);
            for (const auto& [k, v] : beams) {
                BeamKey nk = k;
                add_hyp(next_beams, std::move(nk), logsumexp2(v.pb, v.pnb) + p_blank_t, kNegInf, v.lm);
            }
            beams.swap(next_beams);
            continue;
        }

        top_chars.clear();
        for (int cid = 1; cid < kVocabSize; ++cid) {
            if (frame[cid] > -10.0f) {
                top_chars.emplace_back(cid, frame[cid]);
            }
        }
        if (static_cast<int>(top_chars.size()) > cfg.top_chars_per_frame) {
            std::partial_sort(
                top_chars.begin(),
                top_chars.begin() + cfg.top_chars_per_frame,
                top_chars.end(),
                [](const auto& a, const auto& b) { return a.second > b.second; });
            top_chars.resize(cfg.top_chars_per_frame);
        }

        BeamMap next_beams;
        next_beams.reserve(static_cast<size_t>(cfg.beam_width) * 4);

        for (const auto& [k, v] : beams) {
            float p_tot = logsumexp2(v.pb, v.pnb);

            // 1. Blank transition
            add_hyp(next_beams, BeamKey(k), p_tot + p_blank_t, kNegInf, v.lm);

            // 2. Non-blank character transitions
            for (const auto& [cid, lp_c] : top_chars) {
                char ch = vocab_id_to_char(cid);

                // 2a. CTC repeat collapse
                if (cid == k.last_cid && v.pnb > kNegInf * 0.5f) {
                    add_hyp(next_beams, BeamKey(k), kNegInf, v.pnb + lp_c, v.lm);
                }

                // 2b. New character emission
                float src_p = (cid == k.last_cid) ? v.pb : p_tot;
                if (src_p <= kNegInf * 0.5f) continue;

                aut.step(k.pend, ch, trans);
                for (const auto& [emitted, new_pend] : trans) {
                    advance_trie_lm(k.hira, emitted, k.tnode, lm, cfg, trie_branches);
                    for (const auto& [new_tnode, d_lm] : trie_branches) {
                        BeamKey nk;
                        nk.hira = k.hira;
                        nk.hira.insert(nk.hira.end(), emitted.begin(), emitted.end());
                        nk.pend = new_pend;
                        nk.last_cid = cid;
                        nk.tnode = new_tnode;
                        add_hyp(next_beams, std::move(nk), kNegInf, src_p + lp_c, v.lm + d_lm);
                    }
                }

                // 2c. Sokuon straight-through rescue branch
                if (k.pend.empty() && RomajiAutomaton::is_sokuon_consonant(ch) &&
                    !k.hira.empty() && k.hira.back() != kIdSokuon) {
                    std::vector<uint8_t> sok = {kIdSokuon};
                    advance_trie_lm(k.hira, sok, k.tnode, lm, cfg, trie_branches);
                    for (const auto& [new_tnode, d_lm] : trie_branches) {
                        if (lm && lm->is_loaded() && new_tnode < 0) continue;
                        BeamKey nk;
                        nk.hira = k.hira;
                        nk.hira.push_back(kIdSokuon);
                        nk.pend.assign(1, ch);
                        nk.last_cid = cid;
                        nk.tnode = new_tnode;
                        add_hyp(
                            next_beams,
                            std::move(nk),
                            kNegInf,
                            src_p + lp_c + cfg.sokuon_rescue_penalty,
                            v.lm + d_lm);
                    }
                }
            }
        }

        // Prune to beam_width
        if (static_cast<int>(next_beams.size()) > cfg.beam_width) {
            std::vector<std::pair<float, BeamMap::iterator>> ranked;
            ranked.reserve(next_beams.size());
            for (auto it = next_beams.begin(); it != next_beams.end(); ++it) {
                float sc = logsumexp2(it->second.pb, it->second.pnb) + it->second.lm;
                ranked.emplace_back(sc, it);
            }
            std::nth_element(
                ranked.begin(),
                ranked.begin() + cfg.beam_width,
                ranked.end(),
                [](const auto& a, const auto& b) { return a.first > b.first; });
            beams.clear();
            for (int i = 0; i < cfg.beam_width; ++i) {
                beams.emplace(std::move(ranked[i].second->first), ranked[i].second->second);
            }
        } else {
            beams.swap(next_beams);
        }
    }

    // End-of-swipe flush & merge by final UTF-8 Hiragana string
    struct FinalAcc {
        float total = kNegInf;
        float ctc = kNegInf;
        float lm = 0.0f;
    };
    std::unordered_map<std::string, FinalAcc> merged;

    for (const auto& [k, v] : beams) {
        if (!k.pend.empty() && k.pend != "n") continue;
        float ctc_s = logsumexp2(v.pb, v.pnb);
        float eos_pen = (k.pend == "n") ? -0.15f : 0.0f;

        std::vector<uint8_t> final_ids = k.hira;
        int final_tnode = k.tnode;
        float extra_lm = 0.0f;

        if (k.pend == "n") {
            std::vector<uint8_t> hat = {kIdHatsuon};
            advance_trie_lm(k.hira, hat, k.tnode, lm, cfg, trie_branches);
            auto best = std::max_element(
                trie_branches.begin(), trie_branches.end(),
                [](const auto& a, const auto& b) { return a.second < b.second; });
            final_tnode = best->first;
            extra_lm = best->second;
            final_ids.push_back(kIdHatsuon);
        }
        if (final_ids.empty()) continue;

        if (lm && lm->is_loaded()) {
            int start = std::max(0, static_cast<int>(final_ids.size()) - 3);
            extra_lm += cfg.lm_weight * lm->score_char(
                final_ids.data() + start, static_cast<int>(final_ids.size()) - start, kEosId);
            if (final_tnode > 0 && lm->trie_is_word_end(final_tnode)) {
                extra_lm += cfg.trie_in_dict_bonus;
            }
        }

        float tot_lm = v.lm + extra_lm + eos_pen;
        std::string hira_str = hira_ids_to_utf8(final_ids);
        auto it = merged.find(hira_str);
        if (it == merged.end()) {
            merged.emplace(std::move(hira_str), FinalAcc{ctc_s + tot_lm, ctc_s, tot_lm});
        } else {
            it->second.ctc = logsumexp2(it->second.ctc, ctc_s);
            if (tot_lm > it->second.lm) it->second.lm = tot_lm;
            it->second.total = it->second.ctc + it->second.lm;
        }
    }

    std::vector<KanaCandidate> out;
    out.reserve(merged.size());
    for (const auto& [s, acc] : merged) {
        out.push_back(KanaCandidate{s, acc.total, acc.ctc, acc.lm});
    }
    std::sort(out.begin(), out.end(), [](const auto& a, const auto& b) {
        return a.total_score > b.total_score;
    });
    if (static_cast<int>(out.size()) > top_k) out.resize(top_k);
    return out;
}

std::string greedy_decode_romaji(const float* log_probs, int num_frames) {
    std::string out;
    int prev = 0;
    for (int t = 0; t < num_frames; ++t) {
        const float* row = log_probs + t * kVocabSize;
        int best_id = 0;
        float best_v = row[0];
        for (int c = 1; c < kVocabSize; ++c) {
            if (row[c] > best_v) {
                best_v = row[c];
                best_id = c;
            }
        }
        if (best_id != 0 && best_id != prev) {
            char ch = vocab_id_to_char(best_id);
            if (ch != '\0') out.push_back(ch);
        }
        prev = best_id;
    }
    return out;
}

GlideEngine::GlideEngine() = default;
GlideEngine::~GlideEngine() = default;

bool GlideEngine::load_models(const std::string& sgm_path, const std::string& slm_path) {
    if (!sgm_.load_from_file(sgm_path)) return false;
    if (!slm_path.empty() && !slm_.load_from_file(slm_path)) return false;
    if (layout_ready_) {
        compute_dct_basis(layout_, sgm_.dct_nx(), sgm_.dct_ny(), cached_dct_basis_);
    }
    return true;
}

bool GlideEngine::load_models_from_memory(
    const uint8_t* sgm_data, size_t sgm_size,
    const uint8_t* slm_data, size_t slm_size) {
    if (!sgm_.load_from_memory(sgm_data, sgm_size)) return false;
    if (slm_data && slm_size > 0 && !slm_.load_from_memory(slm_data, slm_size)) return false;
    if (layout_ready_) {
        compute_dct_basis(layout_, sgm_.dct_nx(), sgm_.dct_ny(), cached_dct_basis_);
    }
    return true;
}

void GlideEngine::set_layout(const LayoutGeometry& layout) {
    layout_ = layout;
    layout_ready_ = true;
    if (sgm_.is_loaded()) {
        compute_dct_basis(layout_, sgm_.dct_nx(), sgm_.dct_ny(), cached_dct_basis_);
    }
}

void GlideEngine::set_beam_config(const BeamConfig& cfg) {
    beam_cfg_ = cfg;
}

std::vector<KanaCandidate> GlideEngine::decode_swipe(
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
    return decode_romaji_ctc_beam(
        log_probs.data(), n_frames, slm_.is_loaded() ? &slm_ : nullptr, beam_cfg_, top_k);
}

}  // namespace sumire::glide
