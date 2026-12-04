#pragma once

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
    std::vector<int8_t> weights; // [out_features * in_features]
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
     */
    bool infer(const int32_t* input_ids, uint32_t seq_len, std::vector<float>& out_logits) const;

private:
    bool loaded_ = false;
    ModelConfig cfg_;
    std::vector<float> char_emb_; // [vocab_size * d_model]
    std::vector<float> pos_emb_;  // [max_len * d_model]
    std::vector<EncoderLayerParams> layers_;
    LayerNormParams final_norm_;
    QuantizedLinear classifier_;
};

} // namespace kana_typo
