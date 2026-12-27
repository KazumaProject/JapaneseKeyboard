#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace kana_typo {

struct ModelConfig {
    uint32_t vocab_size = 0;
    uint32_t num_tags = 0;
    uint32_t d_model = 0;
    uint32_t n_heads = 0;
    uint32_t num_layers = 0;
    uint32_t d_ff = 0;
    uint32_t max_len = 0;
    uint32_t pad_id = 0;
    uint32_t bos_id = 0;
};

struct QuantizedLinear {
    uint32_t in_features = 0;
    uint32_t out_features = 0;
    std::vector<float> scales;   // [out_features]
    std::vector<float> bias;     // [out_features]
    std::vector<int8_t> weights; // Row major, or [out/8][in/4][8][4] for lane SDOT.
    bool packed8 = false;
};

struct LayerNormParams {
    std::vector<float> weight; // [dim]
    std::vector<float> bias;   // [dim]
};

struct EncoderLayerParams {
    LayerNormParams norm1;
    QuantizedLinear q_proj;
    QuantizedLinear k_proj;
    QuantizedLinear v_proj;
    QuantizedLinear o_proj;
    LayerNormParams norm2;
    QuantizedLinear fc1;
    QuantizedLinear fc2;
};

class KanaTypoV4Engine {
public:
    KanaTypoV4Engine() = default;
    ~KanaTypoV4Engine() = default;

    KanaTypoV4Engine(const KanaTypoV4Engine&) = delete;
    KanaTypoV4Engine& operator=(const KanaTypoV4Engine&) = delete;

    /**
     * Load KTV4 INT8 weights from an in-memory buffer (e.g., Android Asset bytes or fread).
     */
    bool loadFromMemory(const uint8_t* data, size_t size);

    /**
     * Load KTV4 INT8 weights from a file path.
     */
    bool loadFromFile(const char* path);

    bool isLoaded() const { return loaded_; }
    const ModelConfig& config() const { return cfg_; }

    /**
     * Run single-sequence dynamic-length inference on `[input_ids[0..seq_len-1]]`.
     * Writes `[seq_len * num_tags]` logits in row-major order into `out_logits`.
     * If `cancel_revision != nullptr && expected_revision > 0` and `*cancel_revision != expected_revision`,
     * aborts early between Transformer layers and returns `false`.
     */
    bool infer(
        const int32_t* input_ids,
        uint32_t seq_len,
        std::vector<float>& out_logits,
        const std::atomic<int64_t>* cancel_revision = nullptr,
        int64_t expected_revision = 0
    ) const;

private:
    struct ScratchBuffers {
        std::vector<float> x;
        std::vector<float> h;
        std::vector<float> q;
        std::vector<float> k;
        std::vector<float> v;
        std::vector<float> ctx;
        std::vector<float> delta;
        std::vector<float> ffn;
        std::vector<float> attn_scores;
        std::vector<int8_t> x_q;
        std::vector<float> x_scales;

        void ensureCapacity(uint32_t seq_len, uint32_t d_model, uint32_t d_ff) {
            const size_t td = static_cast<size_t>(seq_len) * d_model;
            const size_t t_ff = static_cast<size_t>(seq_len) * d_ff;
            const size_t max_q = static_cast<size_t>(seq_len) * (d_model > d_ff ? d_model : d_ff);
            if (x.size() < td) x.resize(td);
            if (h.size() < td) h.resize(td);
            if (q.size() < td) q.resize(td);
            if (k.size() < td) k.resize(td);
            if (v.size() < td) v.resize(td);
            if (ctx.size() < td) ctx.resize(td);
            if (delta.size() < td) delta.resize(td);
            if (ffn.size() < t_ff) ffn.resize(t_ff);
            if (attn_scores.size() < seq_len) attn_scores.resize(seq_len);
            if (x_q.size() < max_q) x_q.resize(max_q);
            if (x_scales.size() < seq_len) x_scales.resize(seq_len);
        }
    };

    bool loaded_ = false;
    ModelConfig cfg_;
    std::vector<float> char_emb_; // [vocab_size * d_model]
    std::vector<float> pos_emb_;  // [max_len * d_model]
    std::vector<EncoderLayerParams> layers_;
    LayerNormParams final_norm_;
    QuantizedLinear classifier_;
    mutable ScratchBuffers scratch_;
};

} // namespace kana_typo
