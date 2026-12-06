#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace sumire::glide {

constexpr int kFeatureDim = 12;
constexpr int kNumKeys = 27;     // 'a'..'z' (0..25), '-' (26)
constexpr int kVocabSize = 28;   // 0 = CTC blank, 1..27 = keys
constexpr int kMaxFrames = 160;
constexpr float kDefaultResampleDtMs = 12.0f;

struct TouchPoint {
    float x = 0.0f;      // Normalized [0, 1] relative to QWERTY letter bounds
    float y = 0.0f;      // Normalized [0, 1] relative to QWERTY letter bounds
    float dt_ms = 0.0f;  // Inter-frame time delta in ms (dt_ms[0] = 0)
};

struct LayoutGeometry {
    float coords[kNumKeys * 2] = {0.0f};  // [27, 2] (x, y)
    uint8_t mask[kNumKeys] = {0};         // 1 if key exists on active layout
};

struct BeamConfig {
    int beam_width = 32;
    int top_chars_per_frame = 6;
    float lm_weight = 0.45f;
    float trie_in_dict_bonus = 0.35f;
    float trie_oov_penalty = -0.90f;
    float segment_restart_penalty = -0.45f;
    float sokuon_rescue_penalty = -1.35f;
    float length_bonus = 0.15f;
};

struct KanaCandidate {
    std::string hiragana;  // UTF-8 Hiragana reading
    float total_score = 0.0f;
    float ctc_score = 0.0f;
    float lm_score = 0.0f;
};

struct EnglishCandidate {
    std::string word;      // Lowercase ASCII English word
    float total_score = 0.0f;
    float ctc_score = 0.0f;
    float prior_score = 0.0f;
    bool is_oov = false;
};

// Feature extraction (bit-for-bit compatible with sumire_glide/model/features.py)
int extract_features(
    const TouchPoint* points,
    int num_points,
    float* out_feats,  // [max_frames * 12]
    float resample_dt_ms = kDefaultResampleDtMs,
    int max_frames = kMaxFrames);

// 2D-DCT spatial basis computation for active layout (called only on layout change)
void compute_dct_basis(
    const LayoutGeometry& layout,
    int nx,
    int ny,
    std::vector<float>& out_basis);  // [27 * nx * ny]

class SgmTcnModel {
public:
    SgmTcnModel();
    ~SgmTcnModel();

    bool load_from_file(const std::string& path);
    bool load_from_memory(const uint8_t* data, size_t size);
    bool is_loaded() const;

    int dct_nx() const;
    int dct_ny() const;
    int hidden_dim() const;

    // Runs 1D-TCN + 2D-DCT Spectral Head + log_softmax.
    // feats: [num_frames, 12], dct_basis: [27, nx*ny], out_log_probs: [num_frames, 28].
    bool forward_log_probs(
        const float* feats,
        int num_frames,
        const float* dct_basis,
        const uint8_t* key_mask,
        std::vector<float>& out_log_probs) const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

class SlmLanguageModel {
public:
    SlmLanguageModel();
    ~SlmLanguageModel();

    bool load_from_file(const std::string& path);
    bool load_from_memory(const uint8_t* data, size_t size);
    bool is_loaded() const;

    float score_char(const uint8_t* hist, int hist_len, uint8_t next_id) const;
    int trie_step(int node_id, uint8_t char_id) const;
    int trie_step_seq(int node_id, const uint8_t* ids, int len) const;
    bool trie_is_word_end(int node_id) const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

class EnglishLexiconModel {
public:
    EnglishLexiconModel();
    ~EnglishLexiconModel();

    bool load_qgix_from_file(const std::string& path);
    bool load_qgix_from_memory(const uint8_t* data, size_t size);
    bool is_loaded() const;
    int word_count() const;

    std::vector<EnglishCandidate> decode_ctc_beam(
        const float* log_probs,  // [num_frames * 28]
        int num_frames,
        int top_k = 12) const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

// Full Romaji-to-Kana synchronized CTC prefix beam search (matches sync_beam_search.py)
std::vector<KanaCandidate> decode_romaji_ctc_beam(
    const float* log_probs,  // [num_frames * 28]
    int num_frames,
    const SlmLanguageModel* lm,
    const BeamConfig& cfg = BeamConfig{},
    int top_k = 8);

std::string greedy_decode_romaji(const float* log_probs, int num_frames);

// High-level stateful engine for single-JNI-call Sumire Lite execution
class GlideEngine {
public:
    GlideEngine();
    ~GlideEngine();

    bool load_models(const std::string& sgm_path, const std::string& slm_path);
    bool load_models_from_memory(
        const uint8_t* sgm_data, size_t sgm_size,
        const uint8_t* slm_data, size_t slm_size);
    bool load_english_qgix_from_file(const std::string& qgix_path);
    bool load_english_qgix_from_memory(const uint8_t* qgix_data, size_t qgix_size);
    bool is_english_loaded() const;

    void set_layout(const LayoutGeometry& layout);
    void set_beam_config(const BeamConfig& cfg);

    std::vector<KanaCandidate> decode_swipe(
        const TouchPoint* points,
        int num_points,
        int top_k = 8) const;

    // Hybrid Romaji + English decode for Japanese Romaji mode:
    // Evaluates both Japanese FST and English Trie from a single TCN forward pass,
    // returning English candidates when a non-Romaji English word decisively wins acoustically.
    std::vector<KanaCandidate> decode_romaji_hybrid_swipe(
        const TouchPoint* points,
        int num_points,
        int top_k = 8) const;

    std::vector<EnglishCandidate> decode_english_swipe(
        const TouchPoint* points,
        int num_points,
        int top_k = 12) const;

private:
    SgmTcnModel sgm_;
    SlmLanguageModel slm_;
    EnglishLexiconModel english_lex_;
    LayoutGeometry layout_;
    std::vector<float> cached_dct_basis_;
    BeamConfig beam_cfg_;
    bool layout_ready_ = false;
};

}  // namespace sumire::glide
