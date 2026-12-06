#include "sumire_glide.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <unordered_map>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#define SUMIRE_USE_NEON 1
#else
#define SUMIRE_USE_NEON 0
#endif

namespace sumire::glide {

namespace {

constexpr uint8_t kDtypeFp32 = 0;
constexpr uint8_t kDtypeInt8PerCh = 1;

struct RawTensor {
    std::vector<uint32_t> shape;
    std::vector<float> data;  // Dequantized FP32 at load time (~1.6 MB RAM for 416K params!)
};

inline float sigmoidf_fast(float x) {
    return 1.0f / (1.0f + std::exp(-x));
}

inline float siluf_fast(float x) {
    return x * sigmoidf_fast(x);
}

inline float dot_f32(const float* a, const float* b, int n) {
#if SUMIRE_USE_NEON
    float32x4_t acc = vdupq_n_f32(0.0f);
    int i = 0;
    for (; i + 4 <= n; i += 4) {
        float32x4_t va = vld1q_f32(a + i);
        float32x4_t vb = vld1q_f32(b + i);
        acc = vmlaq_f32(acc, va, vb);
    }
#if defined(__aarch64__)
    float sum = vaddvq_f32(acc);
#else
    float32x2_t sum2 = vadd_f32(vget_low_f32(acc), vget_high_f32(acc));
    sum2 = vpadd_f32(sum2, sum2);
    float sum = vget_lane_f32(sum2, 0);
#endif
    for (; i < n; ++i) {
        sum += a[i] * b[i];
    }
    return sum;
#else
    float sum = 0.0f;
    for (int i = 0; i < n; ++i) {
        sum += a[i] * b[i];
    }
    return sum;
#endif
}

void layer_norm_inplace(
    float* x,  // [T, C]
    int t_len,
    int c,
    const float* gamma,
    const float* beta,
    float eps = 1e-5f) {
    for (int t = 0; t < t_len; ++t) {
        float* row = x + t * c;
        float mean = 0.0f;
        for (int i = 0; i < c; ++i) mean += row[i];
        mean /= static_cast<float>(c);

        float var = 0.0f;
        for (int i = 0; i < c; ++i) {
            float d = row[i] - mean;
            var += d * d;
        }
        float inv_std = 1.0f / std::sqrt(var / static_cast<float>(c) + eps);
        for (int i = 0; i < c; ++i) {
            row[i] = (row[i] - mean) * inv_std * gamma[i] + beta[i];
        }
    }
}

// Conv1d operating on [T, C_in] -> [T, C_out]
// Weight layout from PyTorch Conv1d: [C_out, C_in, K]
void conv1d_generic(
    const float* in,   // [T, C_in]
    float* out,        // [T, C_out]
    int t_len,
    int c_in,
    int c_out,
    int kernel_size,
    int padding,
    const float* weight,  // [C_out, C_in, K]
    const float* bias) {  // [C_out]
    for (int t = 0; t < t_len; ++t) {
        float* dst = out + t * c_out;
        for (int oc = 0; oc < c_out; ++oc) {
            float sum = bias ? bias[oc] : 0.0f;
            const float* w_oc = weight + static_cast<size_t>(oc) * c_in * kernel_size;
            for (int k = 0; k < kernel_size; ++k) {
                int src_t = t + k - padding;
                if (src_t < 0 || src_t >= t_len) continue;
                const float* x_t = in + src_t * c_in;
                for (int ic = 0; ic < c_in; ++ic) {
                    sum += x_t[ic] * w_oc[ic * kernel_size + k];
                }
            }
            dst[oc] = sum;
        }
    }
}

// Pointwise 1x1 Conv / Linear: [T, C_in] x [C_out, C_in]^T + bias -> [T, C_out]
void linear_frames(
    const float* in,
    float* out,
    int t_len,
    int c_in,
    int c_out,
    const float* weight,  // [C_out, C_in]
    const float* bias) {
    for (int t = 0; t < t_len; ++t) {
        const float* x_t = in + t * c_in;
        float* y_t = out + t * c_out;
        for (int oc = 0; oc < c_out; ++oc) {
            const float* w_row = weight + static_cast<size_t>(oc) * c_in;
            y_t[oc] = dot_f32(x_t, w_row, c_in) + (bias ? bias[oc] : 0.0f);
        }
    }
}

// Dilated Depthwise Conv1d on [T, C] -> [T, C], weight layout [C, 1, K] -> [C, K]
void depthwise_conv1d(
    const float* in,
    float* out,
    int t_len,
    int c,
    int kernel_size,
    int dilation,
    const float* weight,  // [C, K]
    const float* bias) {  // [C]
    const int pad = (kernel_size - 1) * dilation / 2;
    for (int t = 0; t < t_len; ++t) {
        float* dst = out + t * c;
        for (int ch = 0; ch < c; ++ch) {
            float sum = bias ? bias[ch] : 0.0f;
            const float* w_ch = weight + ch * kernel_size;
            for (int k = 0; k < kernel_size; ++k) {
                int src_t = t + k * dilation - pad;
                if (src_t >= 0 && src_t < t_len) {
                    sum += in[src_t * c + ch] * w_ch[k];
                }
            }
            dst[ch] = sum;
        }
    }
}

struct BlockWeights {
    std::vector<float> norm_w, norm_b;
    std::vector<float> dw_w, dw_b;
    std::vector<float> pw_in_w, pw_in_b;
    std::vector<float> pw_out_w, pw_out_b;
    int dilation = 1;
};

}  // namespace

struct SgmTcnModel::Impl {
    bool loaded = false;
    int input_dim = 12;
    int hidden_dim = 128;
    int num_layers = 8;
    int kernel_size = 5;
    int dct_nx = 8;
    int dct_ny = 6;

    std::vector<float> stem_w, stem_b;
    std::vector<float> stem_norm_w, stem_norm_b;
    std::vector<BlockWeights> blocks;
    std::vector<float> final_norm_w, final_norm_b;

    std::vector<float> head_proj_w, head_proj_b;
    float key_scale = 1.0f;
    float key_bias = 0.0f;
    float blank_bias = 0.5f;

    // Reusable scratch buffers (zero allocations during steady-state inference)
    mutable std::vector<float> buf_h;
    mutable std::vector<float> buf_tmp1;
    mutable std::vector<float> buf_tmp2;
    mutable std::vector<float> buf_glu;
    mutable std::vector<float> buf_head;

    bool parse(const uint8_t* data, size_t size) {
        if (size < 40) return false;
        if (std::memcmp(data, "SGM1", 4) != 0) return false;

        size_t pos = 4;
        auto read_u32 = [&](uint32_t& v) -> bool {
            if (pos + 4 > size) return false;
            std::memcpy(&v, data + pos, 4);
            pos += 4;
            return true;
        };

        uint32_t version = 0, in_d = 0, hid_d = 0, n_layers = 0, k_sz = 0, nx = 0, ny = 0, n_tensors = 0, res = 0;
        if (!read_u32(version) || !read_u32(in_d) || !read_u32(hid_d) || !read_u32(n_layers) ||
            !read_u32(k_sz) || !read_u32(nx) || !read_u32(ny) || !read_u32(n_tensors) || !read_u32(res)) {
            return false;
        }
        if (version != 1) return false;

        input_dim = static_cast<int>(in_d);
        hidden_dim = static_cast<int>(hid_d);
        num_layers = static_cast<int>(n_layers);
        kernel_size = static_cast<int>(k_sz);
        dct_nx = static_cast<int>(nx);
        dct_ny = static_cast<int>(ny);

        std::vector<uint32_t> dilations(n_layers);
        for (uint32_t i = 0; i < n_layers; ++i) {
            if (!read_u32(dilations[i])) return false;
        }

        std::unordered_map<std::string, RawTensor> tensors;
        for (uint32_t t = 0; t < n_tensors; ++t) {
            if (pos + 4 > size) return false;
            uint16_t name_len = 0;
            std::memcpy(&name_len, data + pos, 2);
            pos += 2;
            uint8_t dtype = data[pos++];
            uint8_t ndim = data[pos++];

            if (pos + name_len + 4 * ndim > size) return false;
            std::string name(reinterpret_cast<const char*>(data + pos), name_len);
            pos += name_len;

            RawTensor rt;
            rt.shape.resize(ndim);
            size_t numel = 1;
            for (uint8_t d = 0; d < ndim; ++d) {
                uint32_t s = 0;
                std::memcpy(&s, data + pos, 4);
                pos += 4;
                rt.shape[d] = s;
                numel *= s;
            }
            rt.data.resize(numel);

            if (dtype == kDtypeInt8PerCh) {
                uint32_t scale_len = 0;
                if (!read_u32(scale_len)) return false;
                if (pos + 4 * scale_len + numel > size) return false;
                std::vector<float> scales(scale_len);
                std::memcpy(scales.data(), data + pos, 4 * scale_len);
                pos += 4 * scale_len;

                const int8_t* q = reinterpret_cast<const int8_t*>(data + pos);
                pos += numel;

                size_t inner = (scale_len > 0) ? (numel / scale_len) : numel;
                for (uint32_t ch = 0; ch < scale_len; ++ch) {
                    float sc = scales[ch];
                    for (size_t j = 0; j < inner; ++j) {
                        rt.data[ch * inner + j] = static_cast<float>(q[ch * inner + j]) * sc;
                    }
                }
            } else if (dtype == kDtypeFp32) {
                if (pos + 4 * numel > size) return false;
                std::memcpy(rt.data.data(), data + pos, 4 * numel);
                pos += 4 * numel;
            } else {
                return false;
            }
            tensors.emplace(std::move(name), std::move(rt));
        }

        auto grab = [&](const std::string& key, std::vector<float>& dst) -> bool {
            auto it = tensors.find(key);
            if (it == tensors.end()) return false;
            dst = std::move(it->second.data);
            return true;
        };

        if (!grab("stem_conv.weight", stem_w) || !grab("stem_conv.bias", stem_b) ||
            !grab("stem_norm.weight", stem_norm_w) || !grab("stem_norm.bias", stem_norm_b) ||
            !grab("final_norm.weight", final_norm_w) || !grab("final_norm.bias", final_norm_b) ||
            !grab("spatial_head.proj.weight", head_proj_w) || !grab("spatial_head.proj.bias", head_proj_b)) {
            return false;
        }

        std::vector<float> sc_tmp;
        if (!grab("spatial_head.key_scale", sc_tmp) || sc_tmp.empty()) return false;
        key_scale = sc_tmp[0];
        if (!grab("spatial_head.key_bias", sc_tmp) || sc_tmp.empty()) return false;
        key_bias = sc_tmp[0];
        if (!grab("spatial_head.blank_bias", sc_tmp) || sc_tmp.empty()) return false;
        blank_bias = sc_tmp[0];

        blocks.resize(num_layers);
        for (int i = 0; i < num_layers; ++i) {
            std::string pfx = "blocks." + std::to_string(i) + ".";
            blocks[i].dilation = static_cast<int>(dilations[i]);
            if (!grab(pfx + "norm.weight", blocks[i].norm_w) ||
                !grab(pfx + "norm.bias", blocks[i].norm_b) ||
                !grab(pfx + "dw_conv.weight", blocks[i].dw_w) ||
                !grab(pfx + "dw_conv.bias", blocks[i].dw_b) ||
                !grab(pfx + "pw_in.weight", blocks[i].pw_in_w) ||
                !grab(pfx + "pw_in.bias", blocks[i].pw_in_b) ||
                !grab(pfx + "pw_out.weight", blocks[i].pw_out_w) ||
                !grab(pfx + "pw_out.bias", blocks[i].pw_out_b)) {
                return false;
            }
        }

        loaded = true;
        return true;
    }
};

SgmTcnModel::SgmTcnModel() : impl_(std::make_unique<Impl>()) {}
SgmTcnModel::~SgmTcnModel() = default;

bool SgmTcnModel::load_from_file(const std::string& path) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return false;
    auto sz = f.tellg();
    if (sz <= 0) return false;
    f.seekg(0, std::ios::beg);
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    if (!f.read(reinterpret_cast<char*>(buf.data()), sz)) return false;
    return load_from_memory(buf.data(), buf.size());
}

bool SgmTcnModel::load_from_memory(const uint8_t* data, size_t size) {
    return impl_->parse(data, size);
}

bool SgmTcnModel::is_loaded() const { return impl_->loaded; }
int SgmTcnModel::dct_nx() const { return impl_->dct_nx; }
int SgmTcnModel::dct_ny() const { return impl_->dct_ny; }
int SgmTcnModel::hidden_dim() const { return impl_->hidden_dim; }

bool SgmTcnModel::forward_log_probs(
    const float* feats,
    int num_frames,
    const float* dct_basis,
    const uint8_t* key_mask,
    std::vector<float>& out_log_probs) const {
    if (!impl_->loaded || num_frames <= 0) return false;

    const int c = impl_->hidden_dim;
    const int k_dim = impl_->dct_nx * impl_->dct_ny;
    const size_t tc = static_cast<size_t>(num_frames) * c;

    impl_->buf_h.resize(tc);
    impl_->buf_tmp1.resize(tc);
    impl_->buf_tmp2.resize(tc);
    impl_->buf_glu.resize(tc * 2);
    impl_->buf_head.resize(static_cast<size_t>(num_frames) * (1 + k_dim));

    // 1. Stem: Conv1d(12 -> C, k=3, pad=1) + LayerNorm + SiLU
    conv1d_generic(
        feats, impl_->buf_h.data(), num_frames, impl_->input_dim, c, 3, 1,
        impl_->stem_w.data(), impl_->stem_b.data());
    layer_norm_inplace(
        impl_->buf_h.data(), num_frames, c, impl_->stem_norm_w.data(), impl_->stem_norm_b.data());
    for (size_t i = 0; i < tc; ++i) {
        impl_->buf_h[i] = siluf_fast(impl_->buf_h[i]);
    }

    // 2. Dilated Depthwise-Separable GLU TCN Blocks
    for (const auto& blk : impl_->blocks) {
        std::memcpy(impl_->buf_tmp1.data(), impl_->buf_h.data(), sizeof(float) * tc);
        layer_norm_inplace(impl_->buf_tmp1.data(), num_frames, c, blk.norm_w.data(), blk.norm_b.data());

        depthwise_conv1d(
            impl_->buf_tmp1.data(), impl_->buf_tmp2.data(), num_frames, c,
            impl_->kernel_size, blk.dilation, blk.dw_w.data(), blk.dw_b.data());

        linear_frames(
            impl_->buf_tmp2.data(), impl_->buf_glu.data(), num_frames, c, c * 2,
            blk.pw_in_w.data(), blk.pw_in_b.data());

        // SwiGLU-like gating: silu(a) * sigmoid(b)
        for (int t = 0; t < num_frames; ++t) {
            const float* g = impl_->buf_glu.data() + t * (2 * c);
            float* dst = impl_->buf_tmp1.data() + t * c;
            for (int i = 0; i < c; ++i) {
                dst[i] = siluf_fast(g[i]) * sigmoidf_fast(g[c + i]);
            }
        }

        linear_frames(
            impl_->buf_tmp1.data(), impl_->buf_tmp2.data(), num_frames, c, c,
            blk.pw_out_w.data(), blk.pw_out_b.data());

        // Residual add
        for (size_t i = 0; i < tc; ++i) {
            impl_->buf_h[i] += impl_->buf_tmp2[i];
        }
    }

    // 3. Final LayerNorm
    layer_norm_inplace(
        impl_->buf_h.data(), num_frames, c, impl_->final_norm_w.data(), impl_->final_norm_b.data());

    // 4. 2D-DCT Spectral Spatial Head + Log-Softmax
    linear_frames(
        impl_->buf_h.data(), impl_->buf_head.data(), num_frames, c, 1 + k_dim,
        impl_->head_proj_w.data(), impl_->head_proj_b.data());

    out_log_probs.resize(static_cast<size_t>(num_frames) * kVocabSize);
    for (int t = 0; t < num_frames; ++t) {
        const float* hp = impl_->buf_head.data() + t * (1 + k_dim);
        const float lam = hp[0];
        const float gate = sigmoidf_fast(lam);
        const float* coeffs = hp + 1;

        float logits[kVocabSize];
        logits[0] = -lam + impl_->blank_bias;
        float max_l = logits[0];

        for (int v = 0; v < kNumKeys; ++v) {
            if (key_mask && key_mask[v] == 0) {
                logits[v + 1] = -1e4f;
            } else {
                const float* basis_v = dct_basis + v * k_dim;
                float sp = dot_f32(coeffs, basis_v, k_dim);
                logits[v + 1] = gate * (sp * impl_->key_scale) + impl_->key_bias;
            }
            if (logits[v + 1] > max_l) max_l = logits[v + 1];
        }

        float sum_exp = 0.0f;
        for (int v = 0; v < kVocabSize; ++v) {
            sum_exp += std::exp(logits[v] - max_l);
        }
        float log_z = max_l + std::log(sum_exp);
        float* dst = out_log_probs.data() + t * kVocabSize;
        for (int v = 0; v < kVocabSize; ++v) {
            dst[v] = logits[v] - log_z;
        }
    }

    return true;
}

}  // namespace sumire::glide
