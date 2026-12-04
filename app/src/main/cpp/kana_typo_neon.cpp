#include "kana_typo_neon.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define KTV4_USE_NEON 1
#else
#define KTV4_USE_NEON 0
#endif

namespace kana_typo {
namespace {

constexpr uint32_t KTV4_MAGIC_LE = 0x3456544Bu; // "KTV4" in little-endian
constexpr uint32_t KTV4_VERSION = 1u;
constexpr float kLayerNormEps = 1e-5f;
constexpr float kInvSqrt2 = 0.7071067811865475244f;

class BinaryReader {
public:
    BinaryReader(const uint8_t* data, size_t size)
        : ptr_(data), end_(data + size) {}

    bool readBytes(void* dst, size_t bytes) {
        if (static_cast<size_t>(end_ - ptr_) < bytes) return false;
        std::memcpy(dst, ptr_, bytes);
        ptr_ += bytes;
        return true;
    }

    template <typename T>
    bool readVec(std::vector<T>& vec, size_t count) {
        vec.resize(count);
        if (count == 0) return true;
        return readBytes(vec.data(), count * sizeof(T));
    }

    bool readLayerNorm(LayerNormParams& ln, uint32_t dim) {
        return readVec(ln.weight, dim) && readVec(ln.bias, dim);
    }

    bool readQuantizedLinear(QuantizedLinear& lin, uint32_t in_dim, uint32_t out_dim) {
        lin.in_features = in_dim;
        lin.out_features = out_dim;
        return readVec(lin.scales, out_dim) &&
               readVec(lin.bias, out_dim) &&
               readVec(lin.weights, static_cast<size_t>(out_dim) * in_dim);
    }

private:
    const uint8_t* ptr_;
    const uint8_t* end_;
};

inline void quantizeRowSymInt8(
    const float* __restrict src,
    uint32_t dim,
    int8_t* __restrict dst,
    float& out_scale
) {
    float max_abs = 0.0f;
#if KTV4_USE_NEON
    float32x4_t vmax = vdupq_n_f32(0.0f);
    uint32_t i = 0;
    for (; i + 4 <= dim; i += 4) {
        float32x4_t v = vabsq_f32(vld1q_f32(src + i));
        vmax = vmaxq_f32(vmax, v);
    }
    max_abs = vmaxvq_f32(vmax);
    for (; i < dim; ++i) {
        float a = std::fabs(src[i]);
        if (a > max_abs) max_abs = a;
    }
#else
    for (uint32_t i = 0; i < dim; ++i) {
        float a = std::fabs(src[i]);
        if (a > max_abs) max_abs = a;
    }
#endif
    if (max_abs <= 1e-8f) {
        out_scale = 0.0f;
        std::memset(dst, 0, dim);
        return;
    }
    out_scale = max_abs / 127.0f;
    const float inv_scale = 127.0f / max_abs;
#if KTV4_USE_NEON
    const float32x4_t vinv = vdupq_n_f32(inv_scale);
    uint32_t j = 0;
    for (; j + 8 <= dim; j += 8) {
        int32x4_t q0 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + j), vinv));
        int32x4_t q1 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + j + 4), vinv));
        int16x8_t q16 = vcombine_s16(vqmovn_s32(q0), vqmovn_s32(q1));
        int8x8_t q8 = vqmovn_s16(q16);
        vst1_s8(dst + j, q8);
    }
    for (; j < dim; ++j) {
        int v = static_cast<int>(std::lrintf(src[j] * inv_scale));
        dst[j] = static_cast<int8_t>(std::max(-127, std::min(127, v)));
    }
#else
    for (uint32_t j = 0; j < dim; ++j) {
        int v = static_cast<int>(std::lrintf(src[j] * inv_scale));
        dst[j] = static_cast<int8_t>(std::max(-127, std::min(127, v)));
    }
#endif
}

inline int32_t dotInt8(
    const int8_t* __restrict a,
    const int8_t* __restrict b,
    uint32_t len
) {
#if KTV4_USE_NEON && defined(__ARM_FEATURE_DOTPROD)
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    uint32_t i = 0;
    for (; i + 32 <= len; i += 32) {
        acc0 = vdotq_s32(acc0, vld1q_s8(a + i), vld1q_s8(b + i));
        acc1 = vdotq_s32(acc1, vld1q_s8(a + i + 16), vld1q_s8(b + i + 16));
    }
    for (; i + 16 <= len; i += 16) {
        acc0 = vdotq_s32(acc0, vld1q_s8(a + i), vld1q_s8(b + i));
    }
    int32_t sum = vaddvq_s32(vaddq_s32(acc0, acc1));
    for (; i < len; ++i) {
        sum += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return sum;
#elif KTV4_USE_NEON
    // Universal ARMv8.0-A NEON int8 dot-product (no +dotprod feature required).
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    uint32_t i = 0;
    for (; i + 16 <= len; i += 16) {
        int8x16_t va = vld1q_s8(a + i);
        int8x16_t vb = vld1q_s8(b + i);
        int16x8_t p_lo = vmull_s8(vget_low_s8(va), vget_low_s8(vb));
        int16x8_t p_hi = vmull_s8(vget_high_s8(va), vget_high_s8(vb));
        acc0 = vpadalq_s16(acc0, p_lo);
        acc1 = vpadalq_s16(acc1, p_hi);
    }
    int32_t sum = vaddvq_s32(vaddq_s32(acc0, acc1));
    for (; i < len; ++i) {
        sum += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return sum;
#else
    int32_t sum = 0;
    for (uint32_t i = 0; i < len; ++i) {
        sum += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return sum;
#endif
}

void quantizedLinearForward(
    const QuantizedLinear& lin,
    const float* __restrict x,
    uint32_t seq_len,
    int8_t* __restrict x_q_buf,
    float* __restrict y
) {
    const uint32_t in_dim = lin.in_features;
    const uint32_t out_dim = lin.out_features;
    const int8_t* w_base = lin.weights.data();
    const float* scales = lin.scales.data();
    const float* bias = lin.bias.data();

    for (uint32_t t = 0; t < seq_len; ++t) {
        const float* x_row = x + static_cast<size_t>(t) * in_dim;
        float* y_row = y + static_cast<size_t>(t) * out_dim;
        float x_scale = 0.0f;
        quantizeRowSymInt8(x_row, in_dim, x_q_buf, x_scale);

        if (x_scale == 0.0f) {
            std::memcpy(y_row, bias, out_dim * sizeof(float));
            continue;
        }

        uint32_t o = 0;
#if KTV4_USE_NEON && defined(__ARM_FEATURE_DOTPROD)
        // Compute 4 output rows per pass to share x_q_buf in registers.
        for (; o + 4 <= out_dim; o += 4) {
            const int8_t* w0 = w_base + static_cast<size_t>(o) * in_dim;
            const int8_t* w1 = w0 + in_dim;
            const int8_t* w2 = w1 + in_dim;
            const int8_t* w3 = w2 + in_dim;
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                int8x16_t vx = vld1q_s8(x_q_buf + i);
                a0 = vdotq_s32(a0, vx, vld1q_s8(w0 + i));
                a1 = vdotq_s32(a1, vx, vld1q_s8(w1 + i));
                a2 = vdotq_s32(a2, vx, vld1q_s8(w2 + i));
                a3 = vdotq_s32(a3, vx, vld1q_s8(w3 + i));
            }
            int32_t s0 = vaddvq_s32(a0), s1 = vaddvq_s32(a1), s2 = vaddvq_s32(a2), s3 = vaddvq_s32(a3);
            for (; i < in_dim; ++i) {
                int32_t xv = x_q_buf[i];
                s0 += xv * w0[i]; s1 += xv * w1[i]; s2 += xv * w2[i]; s3 += xv * w3[i];
            }
            y_row[o]     = static_cast<float>(s0) * scales[o]     * x_scale + bias[o];
            y_row[o + 1] = static_cast<float>(s1) * scales[o + 1] * x_scale + bias[o + 1];
            y_row[o + 2] = static_cast<float>(s2) * scales[o + 2] * x_scale + bias[o + 2];
            y_row[o + 3] = static_cast<float>(s3) * scales[o + 3] * x_scale + bias[o + 3];
        }
#elif KTV4_USE_NEON
        for (; o + 2 <= out_dim; o += 2) {
            const int8_t* w0 = w_base + static_cast<size_t>(o) * in_dim;
            const int8_t* w1 = w0 + in_dim;
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                int8x16_t vx = vld1q_s8(x_q_buf + i);
                int8x16_t vw0 = vld1q_s8(w0 + i);
                int8x16_t vw1 = vld1q_s8(w1 + i);
                a0 = vpadalq_s16(a0, vmull_s8(vget_low_s8(vx), vget_low_s8(vw0)));
                a0 = vpadalq_s16(a0, vmull_s8(vget_high_s8(vx), vget_high_s8(vw0)));
                a1 = vpadalq_s16(a1, vmull_s8(vget_low_s8(vx), vget_low_s8(vw1)));
                a1 = vpadalq_s16(a1, vmull_s8(vget_high_s8(vx), vget_high_s8(vw1)));
            }
            int32_t s0 = vaddvq_s32(a0), s1 = vaddvq_s32(a1);
            for (; i < in_dim; ++i) {
                int32_t xv = x_q_buf[i];
                s0 += xv * w0[i]; s1 += xv * w1[i];
            }
            y_row[o]     = static_cast<float>(s0) * scales[o]     * x_scale + bias[o];
            y_row[o + 1] = static_cast<float>(s1) * scales[o + 1] * x_scale + bias[o + 1];
        }
#endif
        for (; o < out_dim; ++o) {
            int32_t acc = dotInt8(x_q_buf, w_base + static_cast<size_t>(o) * in_dim, in_dim);
            y_row[o] = static_cast<float>(acc) * scales[o] * x_scale + bias[o];
        }
    }
}

void layerNormForward(
    const LayerNormParams& ln,
    const float* __restrict x,
    uint32_t seq_len,
    uint32_t dim,
    float* __restrict y
) {
    const float* gamma = ln.weight.data();
    const float* beta = ln.bias.data();
    for (uint32_t t = 0; t < seq_len; ++t) {
        const float* xr = x + static_cast<size_t>(t) * dim;
        float* yr = y + static_cast<size_t>(t) * dim;

        double sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) {
            sum += xr[i];
        }
        const float mean = static_cast<float>(sum / dim);

        double sq_sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) {
            float d = xr[i] - mean;
            sq_sum += static_cast<double>(d) * d;
        }
        const float inv_std = 1.0f / std::sqrt(static_cast<float>(sq_sum / dim) + kLayerNormEps);

#if KTV4_USE_NEON
        const float32x4_t vmean = vdupq_n_f32(mean);
        const float32x4_t vinv = vdupq_n_f32(inv_std);
        uint32_t i = 0;
        for (; i + 4 <= dim; i += 4) {
            float32x4_t vx = vld1q_f32(xr + i);
            float32x4_t vg = vld1q_f32(gamma + i);
            float32x4_t vb = vld1q_f32(beta + i);
            float32x4_t vnorm = vmulq_f32(vsubq_f32(vx, vmean), vinv);
            vst1q_f32(yr + i, vfmaq_f32(vb, vnorm, vg));
        }
        for (; i < dim; ++i) {
            yr[i] = ((xr[i] - mean) * inv_std) * gamma[i] + beta[i];
        }
#else
        for (uint32_t i = 0; i < dim; ++i) {
            yr[i] = ((xr[i] - mean) * inv_std) * gamma[i] + beta[i];
        }
#endif
    }
}

inline void addResidual(float* __restrict x, const float* __restrict delta, uint32_t total) {
    uint32_t i = 0;
#if KTV4_USE_NEON
    for (; i + 4 <= total; i += 4) {
        vst1q_f32(x + i, vaddq_f32(vld1q_f32(x + i), vld1q_f32(delta + i)));
    }
#endif
    for (; i < total; ++i) {
        x[i] += delta[i];
    }
}

inline void applyGeluExact(float* __restrict x, uint32_t total) {
    for (uint32_t i = 0; i < total; ++i) {
        float v = x[i];
        x[i] = 0.5f * v * (1.0f + std::erff(v * kInvSqrt2));
    }
}

} // namespace

bool KanaTypoV4Engine::loadFromMemory(const uint8_t* data, size_t size) {
    loaded_ = false;
    if (!data || size < 64) return false;

    BinaryReader reader(data, size);
    uint32_t header[16] = {};
    if (!reader.readBytes(header, sizeof(header))) return false;
    if (header[0] != KTV4_MAGIC_LE || header[1] != KTV4_VERSION) return false;

    ModelConfig cfg;
    cfg.vocab_size = header[2];
    cfg.num_tags = header[3];
    cfg.d_model = header[4];
    cfg.n_heads = header[5];
    cfg.num_layers = header[6];
    cfg.d_ff = header[7];
    cfg.max_len = header[8];
    cfg.pad_id = header[9];
    cfg.bos_id = header[10];

    if (cfg.d_model == 0 || cfg.n_heads == 0 || (cfg.d_model % cfg.n_heads) != 0 ||
        cfg.num_layers == 0 || cfg.max_len == 0 || cfg.vocab_size == 0 || cfg.num_tags == 0) {
        return false;
    }

    std::vector<float> char_emb, pos_emb;
    if (!reader.readVec(char_emb, static_cast<size_t>(cfg.vocab_size) * cfg.d_model)) return false;
    if (!reader.readVec(pos_emb, static_cast<size_t>(cfg.max_len) * cfg.d_model)) return false;

    std::vector<EncoderLayerParams> layers(cfg.num_layers);
    for (uint32_t l = 0; l < cfg.num_layers; ++l) {
        EncoderLayerParams& lp = layers[l];
        if (!reader.readLayerNorm(lp.norm1, cfg.d_model)) return false;
        if (!reader.readQuantizedLinear(lp.q_proj, cfg.d_model, cfg.d_model)) return false;
        if (!reader.readQuantizedLinear(lp.k_proj, cfg.d_model, cfg.d_model)) return false;
        if (!reader.readQuantizedLinear(lp.v_proj, cfg.d_model, cfg.d_model)) return false;
        if (!reader.readQuantizedLinear(lp.o_proj, cfg.d_model, cfg.d_model)) return false;
        if (!reader.readLayerNorm(lp.norm2, cfg.d_model)) return false;
        if (!reader.readQuantizedLinear(lp.fc1, cfg.d_model, cfg.d_ff)) return false;
        if (!reader.readQuantizedLinear(lp.fc2, cfg.d_ff, cfg.d_model)) return false;
    }

    LayerNormParams final_norm;
    QuantizedLinear classifier;
    if (!reader.readLayerNorm(final_norm, cfg.d_model)) return false;
    if (!reader.readQuantizedLinear(classifier, cfg.d_model, cfg.num_tags)) return false;

    cfg_ = cfg;
    char_emb_ = std::move(char_emb);
    pos_emb_ = std::move(pos_emb);
    layers_ = std::move(layers);
    final_norm_ = std::move(final_norm);
    classifier_ = std::move(classifier);
    loaded_ = true;
    return true;
}

bool KanaTypoV4Engine::loadFromFile(const char* path) {
    if (!path) return false;
    std::FILE* fp = std::fopen(path, "rb");
    if (!fp) return false;
    std::fseek(fp, 0, SEEK_END);
    long sz = std::ftell(fp);
    std::fseek(fp, 0, SEEK_SET);
    if (sz <= 0) {
        std::fclose(fp);
        return false;
    }
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    size_t nread = std::fread(buf.data(), 1, buf.size(), fp);
    std::fclose(fp);
    if (nread != buf.size()) return false;
    return loadFromMemory(buf.data(), buf.size());
}

bool KanaTypoV4Engine::infer(
    const int32_t* input_ids,
    uint32_t seq_len,
    std::vector<float>& out_logits
) const {
    if (!loaded_ || !input_ids || seq_len == 0 || seq_len > cfg_.max_len) {
        return false;
    }

    const uint32_t d = cfg_.d_model;
    const uint32_t nh = cfg_.n_heads;
    const uint32_t hd = d / nh;
    const uint32_t d_ff = cfg_.d_ff;
    const uint32_t td = seq_len * d;
    const float attn_scale = 1.0f / std::sqrt(static_cast<float>(hd));

    std::vector<float> x(td);
    std::vector<float> h(td);
    std::vector<float> q(td);
    std::vector<float> k(td);
    std::vector<float> v(td);
    std::vector<float> ctx(td);
    std::vector<float> delta(td);
    std::vector<float> ffn(static_cast<size_t>(seq_len) * d_ff);
    std::vector<float> attn_scores(seq_len);
    std::vector<int8_t> x_q_buf(std::max(d, d_ff));

    // Embedding: char_emb[id] + pos_emb[pos]
    for (uint32_t t = 0; t < seq_len; ++t) {
        int32_t cid = input_ids[t];
        if (cid < 0 || static_cast<uint32_t>(cid) >= cfg_.vocab_size) {
            cid = 1; // <UNK>
        }
        const float* ce = char_emb_.data() + static_cast<size_t>(cid) * d;
        const float* pe = pos_emb_.data() + static_cast<size_t>(t) * d;
        float* xr = x.data() + static_cast<size_t>(t) * d;
        uint32_t i = 0;
#if KTV4_USE_NEON
        for (; i + 4 <= d; i += 4) {
            vst1q_f32(xr + i, vaddq_f32(vld1q_f32(ce + i), vld1q_f32(pe + i)));
        }
#endif
        for (; i < d; ++i) {
            xr[i] = ce[i] + pe[i];
        }
    }

    // Pre-LN Transformer Encoder stack
    for (uint32_t l = 0; l < cfg_.num_layers; ++l) {
        const EncoderLayerParams& lp = layers_[l];

        // 1. Pre-LN + Q/K/V projections
        layerNormForward(lp.norm1, x.data(), seq_len, d, h.data());
        quantizedLinearForward(lp.q_proj, h.data(), seq_len, x_q_buf.data(), q.data());
        quantizedLinearForward(lp.k_proj, h.data(), seq_len, x_q_buf.data(), k.data());
        quantizedLinearForward(lp.v_proj, h.data(), seq_len, x_q_buf.data(), v.data());

        // 2. Multi-head Self-Attention (no padding tokens in single dynamic sequence)
        std::fill(ctx.begin(), ctx.end(), 0.0f);
        for (uint32_t head = 0; head < nh; ++head) {
            const uint32_t h_off = head * hd;
            for (uint32_t tq = 0; tq < seq_len; ++tq) {
                const float* q_ptr = q.data() + static_cast<size_t>(tq) * d + h_off;
                float max_score = -1e30f;
                for (uint32_t tk = 0; tk < seq_len; ++tk) {
                    const float* k_ptr = k.data() + static_cast<size_t>(tk) * d + h_off;
                    float dot = 0.0f;
#if KTV4_USE_NEON
                    float32x4_t vdot = vdupq_n_f32(0.0f);
                    uint32_t idx = 0;
                    for (; idx + 4 <= hd; idx += 4) {
                        vdot = vfmaq_f32(vdot, vld1q_f32(q_ptr + idx), vld1q_f32(k_ptr + idx));
                    }
                    dot = vaddvq_f32(vdot);
                    for (; idx < hd; ++idx) {
                        dot += q_ptr[idx] * k_ptr[idx];
                    }
#else
                    for (uint32_t idx = 0; idx < hd; ++idx) {
                        dot += q_ptr[idx] * k_ptr[idx];
                    }
#endif
                    float sc = dot * attn_scale;
                    attn_scores[tk] = sc;
                    if (sc > max_score) max_score = sc;
                }

                // Softmax over keys
                float exp_sum = 0.0f;
                for (uint32_t tk = 0; tk < seq_len; ++tk) {
                    float e = std::exp(attn_scores[tk] - max_score);
                    attn_scores[tk] = e;
                    exp_sum += e;
                }
                const float inv_sum = 1.0f / exp_sum;

                float* ctx_ptr = ctx.data() + static_cast<size_t>(tq) * d + h_off;
                for (uint32_t tk = 0; tk < seq_len; ++tk) {
                    const float w = attn_scores[tk] * inv_sum;
                    const float* v_ptr = v.data() + static_cast<size_t>(tk) * d + h_off;
#if KTV4_USE_NEON
                    const float32x4_t vw = vdupq_n_f32(w);
                    uint32_t idx = 0;
                    for (; idx + 4 <= hd; idx += 4) {
                        vst1q_f32(ctx_ptr + idx, vfmaq_f32(vld1q_f32(ctx_ptr + idx), vw, vld1q_f32(v_ptr + idx)));
                    }
                    for (; idx < hd; ++idx) {
                        ctx_ptr[idx] += w * v_ptr[idx];
                    }
#else
                    for (uint32_t idx = 0; idx < hd; ++idx) {
                        ctx_ptr[idx] += w * v_ptr[idx];
                    }
#endif
                }
            }
        }

        // 3. O-proj + residual
        quantizedLinearForward(lp.o_proj, ctx.data(), seq_len, x_q_buf.data(), delta.data());
        addResidual(x.data(), delta.data(), td);

        // 4. Pre-LN + FFN (Linear -> GELU -> Linear) + residual
        layerNormForward(lp.norm2, x.data(), seq_len, d, h.data());
        quantizedLinearForward(lp.fc1, h.data(), seq_len, x_q_buf.data(), ffn.data());
        applyGeluExact(ffn.data(), seq_len * d_ff);
        quantizedLinearForward(lp.fc2, ffn.data(), seq_len, x_q_buf.data(), delta.data());
        addResidual(x.data(), delta.data(), td);
    }

    // Final LayerNorm + Classifier -> out_logits [seq_len * num_tags]
    layerNormForward(final_norm_, x.data(), seq_len, d, h.data());
    out_logits.resize(static_cast<size_t>(seq_len) * cfg_.num_tags);
    quantizedLinearForward(classifier_, h.data(), seq_len, x_q_buf.data(), out_logits.data());
    return true;
}

} // namespace kana_typo
