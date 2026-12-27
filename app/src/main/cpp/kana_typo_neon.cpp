#include "kana_typo_neon.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define KTV4_USE_NEON 1
#if defined(__linux__)
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#endif
#else
#define KTV4_USE_NEON 0
#endif

#if KTV4_USE_NEON && (defined(__clang__) || defined(__GNUC__))
#define KTV4_CAN_RUNTIME_DOTPROD 1
#else
#define KTV4_CAN_RUNTIME_DOTPROD 0
#endif

namespace kana_typo {
namespace {

constexpr uint32_t KTV4_MAGIC_LE = 0x3456544Bu; // "KTV4" in little-endian
constexpr uint32_t KTV4_VERSION = 1u;
constexpr float kLayerNormEps = 1e-5f;
constexpr float kInvSqrt2 = 0.7071067811865475244f;

inline bool hasArmDotProd() {
#if !KTV4_CAN_RUNTIME_DOTPROD
    return false;
#elif defined(__ARM_FEATURE_DOTPROD) || defined(__APPLE__)
    return true;
#elif defined(__linux__)
    static const bool supported = (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
    return supported;
#else
    return false;
#endif
}

#if KTV4_CAN_RUNTIME_DOTPROD
// Each lane holds four consecutive input weights for one output. Two
// adjacent vectors cover eight outputs. Keep only one copy after loading.
void packLinearWeights(QuantizedLinear& lin) {
    const uint32_t in = lin.in_features;
    const uint32_t out = lin.out_features;
    if (!hasArmDotProd() || !in || !out || in % 16 != 0 || out % 8 != 0) return;
    std::vector<int8_t> packed(lin.weights.size());
    int8_t* dst = packed.data();
    for (uint32_t o = 0; o < out; o += 8) {
        const int8_t* rows = lin.weights.data() + static_cast<size_t>(o) * in;
        for (uint32_t i = 0; i < in; i += 4) {
            for (uint32_t r = 0; r < 8; ++r) {
                std::memcpy(dst, rows + static_cast<size_t>(r) * in + i, 4);
                dst += 4;
            }
        }
    }
    lin.weights.swap(packed);
    lin.packed8 = true;
}
#endif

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
        if (!readVec(lin.scales, out_dim) ||
            !readVec(lin.bias, out_dim) ||
            !readVec(lin.weights, static_cast<size_t>(out_dim) * in_dim)) return false;
        lin.packed8 = false;
#if KTV4_CAN_RUNTIME_DOTPROD
        packLinearWeights(lin);
#endif
        return true;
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
    float32x4_t vmax0 = vdupq_n_f32(0.0f);
    float32x4_t vmax1 = vdupq_n_f32(0.0f);
    uint32_t i = 0;
    for (; i + 8 <= dim; i += 8) {
        vmax0 = vmaxq_f32(vmax0, vabsq_f32(vld1q_f32(src + i)));
        vmax1 = vmaxq_f32(vmax1, vabsq_f32(vld1q_f32(src + i + 4)));
    }
    vmax0 = vmaxq_f32(vmax0, vmax1);
    for (; i + 4 <= dim; i += 4) {
        vmax0 = vmaxq_f32(vmax0, vabsq_f32(vld1q_f32(src + i)));
    }
    max_abs = vmaxvq_f32(vmax0);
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

inline void quantizeMatrixSymInt8(
    const float* __restrict x,
    uint32_t seq_len,
    uint32_t dim,
    int8_t* __restrict x_q,
    float* __restrict x_scales
) {
    for (uint32_t t = 0; t < seq_len; ++t) {
        quantizeRowSymInt8(
            x + static_cast<size_t>(t) * dim,
            dim,
            x_q + static_cast<size_t>(t) * dim,
            x_scales[t]
        );
    }
}

#if KTV4_CAN_RUNTIME_DOTPROD
template<int Lane, int Tokens>
__attribute__((target("dotprod"), always_inline))
inline void dotPackedLane(const int8_t* w, const int8x16_t (&x)[Tokens],
                          int32x4_t (&lo)[Tokens], int32x4_t (&hi)[Tokens]) {
    const int8x16_t w0 = vld1q_s8(w + Lane * 32);
    const int8x16_t w1 = vld1q_s8(w + Lane * 32 + 16);
#pragma unroll
    for (int t = 0; t < Tokens; ++t) {
        lo[t] = vdotq_laneq_s32(lo[t], w0, x[t], Lane);
        hi[t] = vdotq_laneq_s32(hi[t], w1, x[t], Lane);
    }
}

// The eight-token tile holds 16 accumulators and loads each input vector
// once per eight outputs. Handle the tail using only the remaining tokens.
template<int Tokens>
__attribute__((target("dotprod"), always_inline))
inline void linearPackedTile(const QuantizedLinear& lin, const int8_t* x,
                             const float* x_scales, uint32_t o, float* y) {
    const uint32_t in = lin.in_features;
    const int8_t* w = lin.weights.data() + static_cast<size_t>(o) * in;
    int32x4_t lo[Tokens] = {}, hi[Tokens] = {};
    for (uint32_t i = 0; i < in; i += 16, w += 128) {
        int8x16_t vx[Tokens];
#pragma unroll
        for (int t = 0; t < Tokens; ++t) {
            vx[t] = vld1q_s8(x + static_cast<size_t>(t) * in + i);
        }
        dotPackedLane<0>(w, vx, lo, hi);
        dotPackedLane<1>(w, vx, lo, hi);
        dotPackedLane<2>(w, vx, lo, hi);
        dotPackedLane<3>(w, vx, lo, hi);
    }
    const float32x4_t ws0 = vld1q_f32(lin.scales.data() + o);
    const float32x4_t ws1 = vld1q_f32(lin.scales.data() + o + 4);
    const float32x4_t b0 = vld1q_f32(lin.bias.data() + o);
    const float32x4_t b1 = vld1q_f32(lin.bias.data() + o + 4);
#pragma unroll
    for (int t = 0; t < Tokens; ++t) {
        float* out = y + static_cast<size_t>(t) * lin.out_features + o;
        vst1q_f32(out, vfmaq_f32(b0, vcvtq_f32_s32(lo[t]), vmulq_n_f32(ws0, x_scales[t])));
        vst1q_f32(out + 4, vfmaq_f32(b1, vcvtq_f32_s32(hi[t]), vmulq_n_f32(ws1, x_scales[t])));
    }
}

__attribute__((target("dotprod")))
void quantizedLinearPacked(const QuantizedLinear& lin, const int8_t* __restrict x,
                           const float* __restrict x_scales, uint32_t seq_len,
                           float* __restrict y) {
    const size_t in = lin.in_features;
    const size_t out = lin.out_features;
    for (uint32_t o = 0; o < out; o += 8) {
        uint32_t t = 0;
        for (; t + 8 <= seq_len; t += 8) {
            linearPackedTile<8>(lin, x + t * in, x_scales + t, o, y + t * out);
        }
        switch (seq_len - t) {
            case 1: linearPackedTile<1>(lin, x + t * in, x_scales + t, o, y + t * out); break;
            case 2: linearPackedTile<2>(lin, x + t * in, x_scales + t, o, y + t * out); break;
            case 3: linearPackedTile<3>(lin, x + t * in, x_scales + t, o, y + t * out); break;
            case 4: linearPackedTile<4>(lin, x + t * in, x_scales + t, o, y + t * out); break;
            case 5: linearPackedTile<5>(lin, x + t * in, x_scales + t, o, y + t * out); break;
            case 6: linearPackedTile<6>(lin, x + t * in, x_scales + t, o, y + t * out); break;
            case 7: linearPackedTile<7>(lin, x + t * in, x_scales + t, o, y + t * out); break;
        }
    }
}

__attribute__((target("dotprod")))
void quantizedLinearMatMulDotProd(
    const QuantizedLinear& lin,
    const int8_t* __restrict x_q,
    const float* __restrict x_scales,
    uint32_t seq_len,
    float* __restrict y
) {
    const uint32_t in_dim = lin.in_features;
    const uint32_t out_dim = lin.out_features;
    const int8_t* __restrict w_base = lin.weights.data();
    const float* __restrict scales = lin.scales.data();
    const float* __restrict bias = lin.bias.data();

    uint32_t o = 0;
    // Weight-stationary 4-output-rows x 4-tokens SDOT microkernel:
    // Streams each 4-row weight tile (<= 4 KB, L1-resident) ONCE across all seq_len tokens,
    // executing 16 SDOT instructions per 8 vector loads (zero register spills on 32 NEON regs).
    for (; o + 4 <= out_dim; o += 4) {
        const int8_t* __restrict w0 = w_base + static_cast<size_t>(o) * in_dim;
        const int8_t* __restrict w1 = w0 + in_dim;
        const int8_t* __restrict w2 = w1 + in_dim;
        const int8_t* __restrict w3 = w2 + in_dim;
        const float32x4_t vws = vld1q_f32(scales + o);
        const float32x4_t vb = vld1q_f32(bias + o);

        uint32_t t = 0;
        for (; t + 4 <= seq_len; t += 4) {
            const int8_t* __restrict x0 = x_q + static_cast<size_t>(t) * in_dim;
            const int8_t* __restrict x1 = x0 + in_dim;
            const int8_t* __restrict x2 = x1 + in_dim;
            const int8_t* __restrict x3 = x2 + in_dim;

            int32x4_t a00 = vdupq_n_s32(0), a01 = vdupq_n_s32(0), a02 = vdupq_n_s32(0), a03 = vdupq_n_s32(0);
            int32x4_t a10 = vdupq_n_s32(0), a11 = vdupq_n_s32(0), a12 = vdupq_n_s32(0), a13 = vdupq_n_s32(0);
            int32x4_t a20 = vdupq_n_s32(0), a21 = vdupq_n_s32(0), a22 = vdupq_n_s32(0), a23 = vdupq_n_s32(0);
            int32x4_t a30 = vdupq_n_s32(0), a31 = vdupq_n_s32(0), a32 = vdupq_n_s32(0), a33 = vdupq_n_s32(0);

            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                int8x16_t vw0 = vld1q_s8(w0 + i);
                int8x16_t vw1 = vld1q_s8(w1 + i);
                int8x16_t vw2 = vld1q_s8(w2 + i);
                int8x16_t vw3 = vld1q_s8(w3 + i);

                int8x16_t vx0 = vld1q_s8(x0 + i);
                a00 = vdotq_s32(a00, vx0, vw0);
                a01 = vdotq_s32(a01, vx0, vw1);
                a02 = vdotq_s32(a02, vx0, vw2);
                a03 = vdotq_s32(a03, vx0, vw3);

                int8x16_t vx1 = vld1q_s8(x1 + i);
                a10 = vdotq_s32(a10, vx1, vw0);
                a11 = vdotq_s32(a11, vx1, vw1);
                a12 = vdotq_s32(a12, vx1, vw2);
                a13 = vdotq_s32(a13, vx1, vw3);

                int8x16_t vx2 = vld1q_s8(x2 + i);
                a20 = vdotq_s32(a20, vx2, vw0);
                a21 = vdotq_s32(a21, vx2, vw1);
                a22 = vdotq_s32(a22, vx2, vw2);
                a23 = vdotq_s32(a23, vx2, vw3);

                int8x16_t vx3 = vld1q_s8(x3 + i);
                a30 = vdotq_s32(a30, vx3, vw0);
                a31 = vdotq_s32(a31, vx3, vw1);
                a32 = vdotq_s32(a32, vx3, vw2);
                a33 = vdotq_s32(a33, vx3, vw3);
            }

            int32x4_t s0 = vpaddq_s32(vpaddq_s32(a00, a01), vpaddq_s32(a02, a03));
            int32x4_t s1 = vpaddq_s32(vpaddq_s32(a10, a11), vpaddq_s32(a12, a13));
            int32x4_t s2 = vpaddq_s32(vpaddq_s32(a20, a21), vpaddq_s32(a22, a23));
            int32x4_t s3 = vpaddq_s32(vpaddq_s32(a30, a31), vpaddq_s32(a32, a33));

            if (i < in_dim) {
                int32_t r0[4] = {0, 0, 0, 0};
                int32_t r1[4] = {0, 0, 0, 0};
                int32_t r2[4] = {0, 0, 0, 0};
                int32_t r3[4] = {0, 0, 0, 0};
                for (; i < in_dim; ++i) {
                    int32_t ww0 = w0[i], ww1 = w1[i], ww2 = w2[i], ww3 = w3[i];
                    int32_t xv0 = x0[i], xv1 = x1[i], xv2 = x2[i], xv3 = x3[i];
                    r0[0] += xv0 * ww0; r0[1] += xv0 * ww1; r0[2] += xv0 * ww2; r0[3] += xv0 * ww3;
                    r1[0] += xv1 * ww0; r1[1] += xv1 * ww1; r1[2] += xv1 * ww2; r1[3] += xv1 * ww3;
                    r2[0] += xv2 * ww0; r2[1] += xv2 * ww1; r2[2] += xv2 * ww2; r2[3] += xv2 * ww3;
                    r3[0] += xv3 * ww0; r3[1] += xv3 * ww1; r3[2] += xv3 * ww2; r3[3] += xv3 * ww3;
                }
                s0 = vaddq_s32(s0, vld1q_s32(r0));
                s1 = vaddq_s32(s1, vld1q_s32(r1));
                s2 = vaddq_s32(s2, vld1q_s32(r2));
                s3 = vaddq_s32(s3, vld1q_s32(r3));
            }

            float* y0 = y + static_cast<size_t>(t) * out_dim + o;
            float* y1 = y0 + out_dim;
            float* y2 = y1 + out_dim;
            float* y3 = y2 + out_dim;
            vst1q_f32(y0, vfmaq_f32(vb, vcvtq_f32_s32(s0), vmulq_n_f32(vws, x_scales[t])));
            vst1q_f32(y1, vfmaq_f32(vb, vcvtq_f32_s32(s1), vmulq_n_f32(vws, x_scales[t + 1])));
            vst1q_f32(y2, vfmaq_f32(vb, vcvtq_f32_s32(s2), vmulq_n_f32(vws, x_scales[t + 2])));
            vst1q_f32(y3, vfmaq_f32(vb, vcvtq_f32_s32(s3), vmulq_n_f32(vws, x_scales[t + 3])));
        }

        for (; t < seq_len; ++t) {
            const int8_t* __restrict xt = x_q + static_cast<size_t>(t) * in_dim;
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                int8x16_t vx = vld1q_s8(xt + i);
                a0 = vdotq_s32(a0, vx, vld1q_s8(w0 + i));
                a1 = vdotq_s32(a1, vx, vld1q_s8(w1 + i));
                a2 = vdotq_s32(a2, vx, vld1q_s8(w2 + i));
                a3 = vdotq_s32(a3, vx, vld1q_s8(w3 + i));
            }
            int32x4_t st = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
            if (i < in_dim) {
                int32_t rt[4] = {0, 0, 0, 0};
                for (; i < in_dim; ++i) {
                    int32_t xv = xt[i];
                    rt[0] += xv * w0[i]; rt[1] += xv * w1[i]; rt[2] += xv * w2[i]; rt[3] += xv * w3[i];
                }
                st = vaddq_s32(st, vld1q_s32(rt));
            }
            float* yt = y + static_cast<size_t>(t) * out_dim + o;
            vst1q_f32(yt, vfmaq_f32(vb, vcvtq_f32_s32(st), vmulq_n_f32(vws, x_scales[t])));
        }
    }

    // Remainder output rows (e.g. classifier out_dim=173 -> 1 tail row)
    for (; o < out_dim; ++o) {
        const int8_t* __restrict wo = w_base + static_cast<size_t>(o) * in_dim;
        const float ws = scales[o];
        const float bo = bias[o];
        for (uint32_t t = 0; t < seq_len; ++t) {
            const int8_t* __restrict xt = x_q + static_cast<size_t>(t) * in_dim;
            int32x4_t acc0 = vdupq_n_s32(0);
            int32x4_t acc1 = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 32 <= in_dim; i += 32) {
                acc0 = vdotq_s32(acc0, vld1q_s8(xt + i), vld1q_s8(wo + i));
                acc1 = vdotq_s32(acc1, vld1q_s8(xt + i + 16), vld1q_s8(wo + i + 16));
            }
            for (; i + 16 <= in_dim; i += 16) {
                acc0 = vdotq_s32(acc0, vld1q_s8(xt + i), vld1q_s8(wo + i));
            }
            int32_t sum = vaddvq_s32(vaddq_s32(acc0, acc1));
            for (; i < in_dim; ++i) {
                sum += static_cast<int32_t>(xt[i]) * static_cast<int32_t>(wo[i]);
            }
            y[static_cast<size_t>(t) * out_dim + o] = static_cast<float>(sum) * ws * x_scales[t] + bo;
        }
    }
}
#endif

inline int32_t dotInt8Fallback(
    const int8_t* __restrict a,
    const int8_t* __restrict b,
    uint32_t len
) {
#if KTV4_USE_NEON
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    uint32_t i = 0;
    for (; i + 16 <= len; i += 16) {
        int8x16_t va = vld1q_s8(a + i);
        int8x16_t vb = vld1q_s8(b + i);
        acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(va), vget_low_s8(vb)));
        acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(va), vget_high_s8(vb)));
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

void quantizedLinearMatMulFallback(
    const QuantizedLinear& lin,
    const int8_t* __restrict x_q,
    const float* __restrict x_scales,
    uint32_t seq_len,
    float* __restrict y
) {
    const uint32_t in_dim = lin.in_features;
    const uint32_t out_dim = lin.out_features;
    const int8_t* __restrict w_base = lin.weights.data();
    const float* __restrict scales = lin.scales.data();
    const float* __restrict bias = lin.bias.data();

    uint32_t o = 0;
#if KTV4_USE_NEON
    // Weight-stationary ARMv8.0-A fallback (2 output rows x 2 tokens)
    for (; o + 2 <= out_dim; o += 2) {
        const int8_t* __restrict w0 = w_base + static_cast<size_t>(o) * in_dim;
        const int8_t* __restrict w1 = w0 + in_dim;
        const float ws0 = scales[o], ws1 = scales[o + 1];
        const float b0 = bias[o], b1 = bias[o + 1];

        uint32_t t = 0;
        for (; t + 2 <= seq_len; t += 2) {
            const int8_t* __restrict x0 = x_q + static_cast<size_t>(t) * in_dim;
            const int8_t* __restrict x1 = x0 + in_dim;
            int32x4_t a00 = vdupq_n_s32(0), a01 = vdupq_n_s32(0);
            int32x4_t a10 = vdupq_n_s32(0), a11 = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                int8x16_t vw0 = vld1q_s8(w0 + i);
                int8x16_t vw1 = vld1q_s8(w1 + i);
                int8x16_t vx0 = vld1q_s8(x0 + i);
                int8x16_t vx1 = vld1q_s8(x1 + i);

                int8x8_t vw0_lo = vget_low_s8(vw0), vw0_hi = vget_high_s8(vw0);
                int8x8_t vw1_lo = vget_low_s8(vw1), vw1_hi = vget_high_s8(vw1);
                int8x8_t vx0_lo = vget_low_s8(vx0), vx0_hi = vget_high_s8(vx0);
                int8x8_t vx1_lo = vget_low_s8(vx1), vx1_hi = vget_high_s8(vx1);

                a00 = vpadalq_s16(a00, vmull_s8(vx0_lo, vw0_lo));
                a00 = vpadalq_s16(a00, vmull_s8(vx0_hi, vw0_hi));
                a01 = vpadalq_s16(a01, vmull_s8(vx0_lo, vw1_lo));
                a01 = vpadalq_s16(a01, vmull_s8(vx0_hi, vw1_hi));
                a10 = vpadalq_s16(a10, vmull_s8(vx1_lo, vw0_lo));
                a10 = vpadalq_s16(a10, vmull_s8(vx1_hi, vw0_hi));
                a11 = vpadalq_s16(a11, vmull_s8(vx1_lo, vw1_lo));
                a11 = vpadalq_s16(a11, vmull_s8(vx1_hi, vw1_hi));
            }
            int32_t s00 = vaddvq_s32(a00), s01 = vaddvq_s32(a01);
            int32_t s10 = vaddvq_s32(a10), s11 = vaddvq_s32(a11);
            for (; i < in_dim; ++i) {
                int32_t ww0 = w0[i], ww1 = w1[i];
                s00 += x0[i] * ww0; s01 += x0[i] * ww1;
                s10 += x1[i] * ww0; s11 += x1[i] * ww1;
            }
            float* y0 = y + static_cast<size_t>(t) * out_dim + o;
            float* y1 = y0 + out_dim;
            y0[0] = static_cast<float>(s00) * ws0 * x_scales[t] + b0;
            y0[1] = static_cast<float>(s01) * ws1 * x_scales[t] + b1;
            y1[0] = static_cast<float>(s10) * ws0 * x_scales[t + 1] + b0;
            y1[1] = static_cast<float>(s11) * ws1 * x_scales[t + 1] + b1;
        }
        for (; t < seq_len; ++t) {
            const int8_t* __restrict xt = x_q + static_cast<size_t>(t) * in_dim;
            int32_t s0 = dotInt8Fallback(xt, w0, in_dim);
            int32_t s1 = dotInt8Fallback(xt, w1, in_dim);
            float* yt = y + static_cast<size_t>(t) * out_dim + o;
            yt[0] = static_cast<float>(s0) * ws0 * x_scales[t] + b0;
            yt[1] = static_cast<float>(s1) * ws1 * x_scales[t] + b1;
        }
    }
#endif
    for (; o < out_dim; ++o) {
        const int8_t* __restrict wo = w_base + static_cast<size_t>(o) * in_dim;
        const float ws = scales[o];
        const float bo = bias[o];
        for (uint32_t t = 0; t < seq_len; ++t) {
            const int8_t* __restrict xt = x_q + static_cast<size_t>(t) * in_dim;
            int32_t acc = dotInt8Fallback(xt, wo, in_dim);
            y[static_cast<size_t>(t) * out_dim + o] = static_cast<float>(acc) * ws * x_scales[t] + bo;
        }
    }
}

inline void quantizedLinearFromPreQuantized(
    const QuantizedLinear& lin,
    const int8_t* __restrict x_q,
    const float* __restrict x_scales,
    uint32_t seq_len,
    float* __restrict y
) {
#if KTV4_CAN_RUNTIME_DOTPROD
    if (lin.packed8) {
        quantizedLinearPacked(lin, x_q, x_scales, seq_len, y);
        return;
    }
    if (hasArmDotProd()) {
        quantizedLinearMatMulDotProd(lin, x_q, x_scales, seq_len, y);
        return;
    }
#endif
    quantizedLinearMatMulFallback(lin, x_q, x_scales, seq_len, y);
}

inline void quantizedLinearForward(
    const QuantizedLinear& lin,
    const float* __restrict x,
    uint32_t seq_len,
    int8_t* __restrict x_q_buf,
    float* __restrict x_scales_buf,
    float* __restrict y
) {
    quantizeMatrixSymInt8(x, seq_len, lin.in_features, x_q_buf, x_scales_buf);
    quantizedLinearFromPreQuantized(lin, x_q_buf, x_scales_buf, seq_len, y);
}

void layerNormForward(
    const LayerNormParams& ln,
    const float* __restrict x,
    uint32_t seq_len,
    uint32_t dim,
    float* __restrict y
) {
    const float* __restrict gamma = ln.weight.data();
    const float* __restrict beta = ln.bias.data();
    const float inv_dim = 1.0f / static_cast<float>(dim);
    for (uint32_t t = 0; t < seq_len; ++t) {
        const float* __restrict xr = x + static_cast<size_t>(t) * dim;
        float* __restrict yr = y + static_cast<size_t>(t) * dim;

#if KTV4_USE_NEON
        float32x4_t vsum0 = vdupq_n_f32(0.0f);
        float32x4_t vsum1 = vdupq_n_f32(0.0f);
        uint32_t i = 0;
        for (; i + 8 <= dim; i += 8) {
            vsum0 = vaddq_f32(vsum0, vld1q_f32(xr + i));
            vsum1 = vaddq_f32(vsum1, vld1q_f32(xr + i + 4));
        }
        vsum0 = vaddq_f32(vsum0, vsum1);
        for (; i + 4 <= dim; i += 4) {
            vsum0 = vaddq_f32(vsum0, vld1q_f32(xr + i));
        }
        float sum = vaddvq_f32(vsum0);
        for (; i < dim; ++i) sum += xr[i];
        const float mean = sum * inv_dim;

        const float32x4_t vmean = vdupq_n_f32(mean);
        float32x4_t vsq0 = vdupq_n_f32(0.0f);
        float32x4_t vsq1 = vdupq_n_f32(0.0f);
        i = 0;
        for (; i + 8 <= dim; i += 8) {
            float32x4_t d0 = vsubq_f32(vld1q_f32(xr + i), vmean);
            float32x4_t d1 = vsubq_f32(vld1q_f32(xr + i + 4), vmean);
            vsq0 = vfmaq_f32(vsq0, d0, d0);
            vsq1 = vfmaq_f32(vsq1, d1, d1);
        }
        vsq0 = vaddq_f32(vsq0, vsq1);
        for (; i + 4 <= dim; i += 4) {
            float32x4_t d0 = vsubq_f32(vld1q_f32(xr + i), vmean);
            vsq0 = vfmaq_f32(vsq0, d0, d0);
        }
        float sq_sum = vaddvq_f32(vsq0);
        for (; i < dim; ++i) {
            float d = xr[i] - mean;
            sq_sum += d * d;
        }
        const float inv_std = 1.0f / std::sqrt(sq_sum * inv_dim + kLayerNormEps);

        const float32x4_t vinv = vdupq_n_f32(inv_std);
        i = 0;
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
        double sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) sum += xr[i];
        const float mean = static_cast<float>(sum / dim);

        double sq_sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) {
            float d = xr[i] - mean;
            sq_sum += static_cast<double>(d) * d;
        }
        const float inv_std = 1.0f / std::sqrt(static_cast<float>(sq_sum / dim) + kLayerNormEps);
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
    uint32_t i = 0;
#if KTV4_USE_NEON
    // Vectorized Abramowitz & Stegun 7.1.26 erf(z) (max error < 2e-7 vs std::erff).
    const float32x4_t v_inv_sqrt2 = vdupq_n_f32(kInvSqrt2);
    const float32x4_t v_neg16 = vdupq_n_f32(-16.0f);
    const float32x4_t v_log2e = vdupq_n_f32(1.4426950408889634f);
    const float32x4_t v_ln2 = vdupq_n_f32(0.6931471805599453f);
    const float32x4_t v_one = vdupq_n_f32(1.0f);
    const float32x4_t v_half = vdupq_n_f32(0.5f);
    const float32x4_t v_p = vdupq_n_f32(0.3275911f);
    const float32x4_t v_a1 = vdupq_n_f32(0.254829592f);
    const float32x4_t v_a2 = vdupq_n_f32(-0.284496736f);
    const float32x4_t v_a3 = vdupq_n_f32(1.421413741f);
    const float32x4_t v_a4 = vdupq_n_f32(-1.453152027f);
    const float32x4_t v_a5 = vdupq_n_f32(1.061405429f);
    const float32x4_t v_c2 = vdupq_n_f32(0.5f);
    const float32x4_t v_c3 = vdupq_n_f32(0.16666667f);
    const float32x4_t v_c4 = vdupq_n_f32(0.041666668f);
    const float32x4_t v_c5 = vdupq_n_f32(0.008333334f);
    const float32x4_t v_c6 = vdupq_n_f32(0.001388889f);
    const int32x4_t v_bias127 = vdupq_n_s32(127);
    const uint32x4_t v_sign_mask = vdupq_n_u32(0x80000000u);

    for (; i + 4 <= total; i += 4) {
        float32x4_t v = vld1q_f32(x + i);
        float32x4_t z = vmulq_f32(vabsq_f32(v), v_inv_sqrt2);
        // u = max(-z^2, -16.0f) so 2^n never underflows float32 exponent
        float32x4_t u = vmaxq_f32(vnegq_f32(vmulq_f32(z, z)), v_neg16);
        int32x4_t n = vcvtnq_s32_f32(vmulq_f32(u, v_log2e));
        float32x4_t r = vfmsq_f32(u, vcvtq_f32_s32(n), v_ln2);
        float32x4_t ep = vfmaq_f32(v_c5, r, v_c6);
        ep = vfmaq_f32(v_c4, r, ep);
        ep = vfmaq_f32(v_c3, r, ep);
        ep = vfmaq_f32(v_c2, r, ep);
        ep = vfmaq_f32(v_one, r, ep);
        ep = vfmaq_f32(v_one, r, ep);
        float32x4_t pow2n = vreinterpretq_f32_s32(vshlq_n_s32(vaddq_s32(n, v_bias127), 23));
        float32x4_t exp_neg_z2 = vmulq_f32(ep, pow2n);

        float32x4_t t = vdivq_f32(v_one, vfmaq_f32(v_one, v_p, z));
        float32x4_t poly = vfmaq_f32(v_a4, t, v_a5);
        poly = vfmaq_f32(v_a3, t, poly);
        poly = vfmaq_f32(v_a2, t, poly);
        poly = vfmaq_f32(v_a1, t, poly);
        poly = vmulq_f32(t, poly);

        float32x4_t erf_abs = vfmsq_f32(v_one, poly, exp_neg_z2);
        float32x4_t erf_v = vbslq_f32(v_sign_mask, v, erf_abs);
        float32x4_t res = vmulq_f32(vmulq_f32(v_half, v), vaddq_f32(v_one, erf_v));
        vst1q_f32(x + i, res);
    }
#endif
    for (; i < total; ++i) {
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
    // Pre-allocate scratch for typical composing lengths so infer() does zero heap allocations.
    scratch_.ensureCapacity(std::min<uint32_t>(cfg_.max_len, 32u), cfg_.d_model, cfg_.d_ff);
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
    std::vector<float>& out_logits,
    const std::atomic<int64_t>* cancel_revision,
    int64_t expected_revision
) const {
    if (!loaded_ || !input_ids || seq_len == 0 || seq_len > cfg_.max_len) {
        return false;
    }
    const auto is_cancelled = [&]() -> bool {
        if (cancel_revision == nullptr || expected_revision <= 0) {
            return false;
        }
        const int64_t cur = cancel_revision->load(std::memory_order_relaxed);
        return cur > 0 && cur != expected_revision;
    };
    if (is_cancelled()) {
        return false;
    }

    const uint32_t d = cfg_.d_model;
    const uint32_t nh = cfg_.n_heads;
    const uint32_t hd = d / nh;
    const uint32_t d_ff = cfg_.d_ff;
    const uint32_t td = seq_len * d;
    const float attn_scale = 1.0f / std::sqrt(static_cast<float>(hd));

    scratch_.ensureCapacity(seq_len, d, d_ff);
    float* x = scratch_.x.data();
    float* h = scratch_.h.data();
    float* q = scratch_.q.data();
    float* k = scratch_.k.data();
    float* v = scratch_.v.data();
    float* ctx = scratch_.ctx.data();
    float* delta = scratch_.delta.data();
    float* ffn = scratch_.ffn.data();
    float* attn_scores = scratch_.attn_scores.data();
    int8_t* x_q = scratch_.x_q.data();
    float* x_scales = scratch_.x_scales.data();

    // Embedding: char_emb[id] + pos_emb[pos]
    for (uint32_t t = 0; t < seq_len; ++t) {
        int32_t cid = input_ids[t];
        if (cid < 0 || static_cast<uint32_t>(cid) >= cfg_.vocab_size) {
            cid = 1; // <UNK>
        }
        const float* ce = char_emb_.data() + static_cast<size_t>(cid) * d;
        const float* pe = pos_emb_.data() + static_cast<size_t>(t) * d;
        float* xr = x + static_cast<size_t>(t) * d;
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
        if (is_cancelled()) {
            return false;
        }
        const EncoderLayerParams& lp = layers_[l];

        // 1. Pre-LN + shared quantization across Q/K/V projections
        layerNormForward(lp.norm1, x, seq_len, d, h);
        quantizeMatrixSymInt8(h, seq_len, d, x_q, x_scales);
        quantizedLinearFromPreQuantized(lp.q_proj, x_q, x_scales, seq_len, q);
        quantizedLinearFromPreQuantized(lp.k_proj, x_q, x_scales, seq_len, k);
        quantizedLinearFromPreQuantized(lp.v_proj, x_q, x_scales, seq_len, v);

        // 2. Multi-head Self-Attention (no padding tokens in single dynamic sequence)
#if KTV4_USE_NEON
        if (hd != 32)
#endif
        {
            std::memset(ctx, 0, static_cast<size_t>(td) * sizeof(float));
        }
        for (uint32_t head = 0; head < nh; ++head) {
            const uint32_t h_off = head * hd;
            for (uint32_t tq = 0; tq < seq_len; ++tq) {
                const float* q_ptr = q + static_cast<size_t>(tq) * d + h_off;
                float max_score = -1e30f;
                uint32_t key = 0;
#if KTV4_USE_NEON
                if (hd == 32) {
                    // Evaluate four independent keys using the same query, in the original
                    // per-key FMA order. Pairwise adds match vaddvq_f32 for each row.
                    for (; key + 4 <= seq_len; key += 4) {
                        float32x4_t dots[4] = {};
                        const float* keys = k + static_cast<size_t>(key) * d + h_off;
#pragma unroll
                        for (int i = 0; i < 32; i += 4) {
                            const float32x4_t query = vld1q_f32(q_ptr + i);
#pragma unroll
                            for (int j = 0; j < 4; ++j) {
                                dots[j] = vfmaq_f32(dots[j], query, vld1q_f32(keys + j * d + i));
                            }
                        }
                        const float32x4_t scores = vmulq_n_f32(
                            vpaddq_f32(vpaddq_f32(dots[0], dots[1]), vpaddq_f32(dots[2], dots[3])),
                            attn_scale);
                        vst1q_f32(attn_scores + key, scores);
                        max_score = std::max(max_score, vmaxvq_f32(scores));
                    }
                }
#endif
                for (uint32_t tk = key; tk < seq_len; ++tk) {
                    const float* k_ptr = k + static_cast<size_t>(tk) * d + h_off;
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

                float* ctx_ptr = ctx + static_cast<size_t>(tq) * d + h_off;
#if KTV4_USE_NEON
                if (hd == 32) {
                    // Preserve the key order in each independent group of four.
                    float32x4_t acc[8] = {};
#if defined(__clang__)
#pragma clang loop vectorize(disable) interleave(disable) unroll(disable)
#endif
                    for (uint32_t tk = 0; tk < seq_len; ++tk) {
                        const float32x4_t vw = vdupq_n_f32(attn_scores[tk] * inv_sum);
                        const float* vp = v + static_cast<size_t>(tk) * d + h_off;
#pragma unroll
                        for (int j = 0; j < 8; ++j) {
                            acc[j] = vfmaq_f32(acc[j], vw, vld1q_f32(vp + 4 * j));
                        }
                    }
#pragma unroll
                    for (int j = 0; j < 8; ++j) vst1q_f32(ctx_ptr + 4 * j, acc[j]);
                    continue;
                }
#endif
                for (uint32_t tk = 0; tk < seq_len; ++tk) {
                    const float w = attn_scores[tk] * inv_sum;
                    const float* v_ptr = v + static_cast<size_t>(tk) * d + h_off;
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
        quantizedLinearForward(lp.o_proj, ctx, seq_len, x_q, x_scales, delta);
        addResidual(x, delta, td);

        // 4. Pre-LN + FFN (Linear -> GELU -> Linear) + residual
        layerNormForward(lp.norm2, x, seq_len, d, h);
        quantizedLinearForward(lp.fc1, h, seq_len, x_q, x_scales, ffn);
        applyGeluExact(ffn, seq_len * d_ff);
        quantizedLinearForward(lp.fc2, ffn, seq_len, x_q, x_scales, delta);
        addResidual(x, delta, td);
    }

    if (is_cancelled()) {
        return false;
    }
    // Final LayerNorm + Classifier -> out_logits [seq_len * num_tags]
    layerNormForward(final_norm_, x, seq_len, d, h);
    out_logits.resize(static_cast<size_t>(seq_len) * cfg_.num_tags);
    quantizedLinearForward(classifier_, h, seq_len, x_q, x_scales, out_logits.data());
    return true;
}

} // namespace kana_typo
