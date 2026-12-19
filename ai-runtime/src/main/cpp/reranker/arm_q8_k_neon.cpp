// Bit-exact ARM64 NEON implementations of Q8_K activation quantization kernels
// (`quantize_row_q8_K`, `ggml_quantize_mat_q8_K_4x4`, `ggml_quantize_mat_q8_K_4x8`)
// tracked in the main repository without modifying the llama.cpp submodule.

#include "ggml-common.h"
#include "quants.h"
#include "repack.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstring>

#if defined(__aarch64__) && defined(__ARM_NEON)
#include <arm_neon.h>

namespace {

// Find (amax, signed max) over a 256-float super-block matching scalar:
//   if (amax < fabsf(x[j])) { amax = fabsf(x[j]); max = x[j]; }
// bit-for-bit, including exact +/- ties and NaN fallback.
inline void find_signed_abs_max_256(const float * GGML_RESTRICT row, float & out_amax, float & out_max) {
    float32x4_t vmax0 = vld1q_f32(row + 0);
    float32x4_t vmax1 = vld1q_f32(row + 4);
    float32x4_t vmax2 = vld1q_f32(row + 8);
    float32x4_t vmax3 = vld1q_f32(row + 12);
    float32x4_t vmin0 = vmax0;
    float32x4_t vmin1 = vmax1;
    float32x4_t vmin2 = vmax2;
    float32x4_t vmin3 = vmax3;

    for (int j = 16; j < QK_K; j += 16) {
        const float32x4_t v0 = vld1q_f32(row + j + 0);
        const float32x4_t v1 = vld1q_f32(row + j + 4);
        const float32x4_t v2 = vld1q_f32(row + j + 8);
        const float32x4_t v3 = vld1q_f32(row + j + 12);
        vmax0 = vmaxq_f32(vmax0, v0);
        vmax1 = vmaxq_f32(vmax1, v1);
        vmax2 = vmaxq_f32(vmax2, v2);
        vmax3 = vmaxq_f32(vmax3, v3);
        vmin0 = vminq_f32(vmin0, v0);
        vmin1 = vminq_f32(vmin1, v1);
        vmin2 = vminq_f32(vmin2, v2);
        vmin3 = vminq_f32(vmin3, v3);
    }

    const float pos_max = vmaxvq_f32(vmaxq_f32(vmaxq_f32(vmax0, vmax1), vmaxq_f32(vmax2, vmax3)));
    const float neg_min = vminvq_f32(vminq_f32(vminq_f32(vmin0, vmin1), vminq_f32(vmin2, vmin3)));
    const float neg_abs = -neg_min;

    // Fast path for normal finite vectors with unique dominant sign.
    if (pos_max > neg_abs) {
        if (pos_max > 0.0f) {
            out_amax = pos_max;
            out_max = pos_max;
        } else {
            out_amax = 0.0f;
            out_max = 0.0f;
        }
        return;
    }
    if (neg_abs > pos_max) {
        if (neg_abs > 0.0f) {
            out_amax = neg_abs;
            out_max = neg_min;
        } else {
            out_amax = 0.0f;
            out_max = 0.0f;
        }
        return;
    }
    if (pos_max == 0.0f && neg_abs == 0.0f) {
        out_amax = 0.0f;
        out_max = 0.0f;
        return;
    }

    // Ultra-rare exact +M/-M tie or NaN: scalar scan guarantees identical tie-break sign.
    float amax = 0.0f;
    float max_val = 0.0f;
    for (int j = 0; j < QK_K; ++j) {
        const float ax = std::fabs(row[j]);
        if (amax < ax) {
            amax = ax;
            max_val = row[j];
        }
    }
    out_amax = amax;
    out_max = max_val;
}

// Quantize 16 floats using round-to-nearest-even (`vcvtnq_s32_f32` == scalar `nearest_int`)
// clamped to <= 127, returning int8x16_t.
inline int8x16_t quantize_16_f32_to_s8(const float * GGML_RESTRICT src, float32x4_t viscale, int32x4_t vmax127) {
    const int32x4_t s0 = vminq_s32(vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + 0), viscale)), vmax127);
    const int32x4_t s1 = vminq_s32(vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + 4), viscale)), vmax127);
    const int32x4_t s2 = vminq_s32(vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + 8), viscale)), vmax127);
    const int32x4_t s3 = vminq_s32(vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + 12), viscale)), vmax127);

    const int16x8_t p01 = vcombine_s16(vqmovn_s32(s0), vqmovn_s32(s1));
    const int16x8_t p23 = vcombine_s16(vqmovn_s32(s2), vqmovn_s32(s3));
    return vcombine_s8(vqmovn_s16(p01), vqmovn_s16(p23));
}

}  // namespace

extern "C" {

void quantize_row_q8_K(const float * GGML_RESTRICT x, void * GGML_RESTRICT vy, int64_t k) {
    assert(QK_K == 256);
    assert(k % QK_K == 0);
    const int64_t nb = k / QK_K;
    block_q8_K * GGML_RESTRICT y = static_cast<block_q8_K *>(vy);
    const int32x4_t vmax127 = vdupq_n_s32(127);

    for (int64_t i = 0; i < nb; ++i) {
        const float * row = x + i * QK_K;
        float amax = 0.0f;
        float max_val = 0.0f;
        find_signed_abs_max_256(row, amax, max_val);

        if (amax == 0.0f) {
            y[i].d = 0.0f;
            std::memset(y[i].qs, 0, QK_K);
            std::memset(y[i].bsums, 0, sizeof(y[i].bsums));
            continue;
        }

        const float iscale = -127.0f / max_val;
        const float32x4_t viscale = vdupq_n_f32(iscale);
        y[i].d = 1.0f / iscale;

        for (int b = 0; b < QK_K / 16; ++b) {
            const int8x16_t q = quantize_16_f32_to_s8(row + b * 16, viscale, vmax127);
            vst1q_s8(y[i].qs + b * 16, q);
            y[i].bsums[b] = vaddlvq_s8(q);
        }
    }
}

void ggml_quantize_mat_q8_K_4x4(const float * GGML_RESTRICT x, void * GGML_RESTRICT vy, int64_t k) {
    assert(QK_K == 256);
    assert(k % QK_K == 0);
    const int64_t nb = k / QK_K;
    block_q8_Kx4 * GGML_RESTRICT y = static_cast<block_q8_Kx4 *>(vy);
    const int32x4_t vmax127 = vdupq_n_s32(127);

    for (int64_t i = 0; i < nb; ++i) {
        const float * r0 = x + 0 * k + i * QK_K;
        const float * r1 = x + 1 * k + i * QK_K;
        const float * r2 = x + 2 * k + i * QK_K;
        const float * r3 = x + 3 * k + i * QK_K;

        float iscale[4];
        const float * rows[4] = {r0, r1, r2, r3};
        for (int r = 0; r < 4; ++r) {
            float amax = 0.0f;
            float max_val = 0.0f;
            find_signed_abs_max_256(rows[r], amax, max_val);
            if (amax != 0.0f) {
                iscale[r] = -127.0f / max_val;
                y[i].d[r] = 1.0f / iscale[r];
            } else {
                iscale[r] = 0.0f;
                y[i].d[r] = 0.0f;
            }
        }

        const float32x4_t vs0 = vdupq_n_f32(iscale[0]);
        const float32x4_t vs1 = vdupq_n_f32(iscale[1]);
        const float32x4_t vs2 = vdupq_n_f32(iscale[2]);
        const float32x4_t vs3 = vdupq_n_f32(iscale[3]);

        // 4 super-groups of 64 elements x 4 sub-blocks of 16 elements = 256 elements per row.
        for (int s = 0; s < 4; ++s) {
            for (int b = 0; b < 4; ++b) {
                const int off = s * 64 + b * 16;
                const int8x16_t q0 = quantize_16_f32_to_s8(r0 + off, vs0, vmax127);
                const int8x16_t q1 = quantize_16_f32_to_s8(r1 + off, vs1, vmax127);
                const int8x16_t q2 = quantize_16_f32_to_s8(r2 + off, vs2, vmax127);
                const int8x16_t q3 = quantize_16_f32_to_s8(r3 + off, vs3, vmax127);

                // bsums[16*s + 4*r + b] matches ggml_quantize_mat_q8_K_4x4_generic bit-for-bit.
                y[i].bsums[s * 16 + 0 + b] = vaddlvq_s8(q0);
                y[i].bsums[s * 16 + 4 + b] = vaddlvq_s8(q1);
                y[i].bsums[s * 16 + 8 + b] = vaddlvq_s8(q2);
                y[i].bsums[s * 16 + 12 + b] = vaddlvq_s8(q3);

                // 4x4 transpose of 32-bit (4-byte) chunks -> interleaved 4-byte blocks across 4 rows.
                const int32x4_t w0 = vreinterpretq_s32_s8(q0);
                const int32x4_t w1 = vreinterpretq_s32_s8(q1);
                const int32x4_t w2 = vreinterpretq_s32_s8(q2);
                const int32x4_t w3 = vreinterpretq_s32_s8(q3);

                const int32x4_t t0 = vtrn1q_s32(w0, w1);
                const int32x4_t t1 = vtrn2q_s32(w0, w1);
                const int32x4_t t2 = vtrn1q_s32(w2, w3);
                const int32x4_t t3 = vtrn2q_s32(w2, w3);

                const int64x2_t o0 = vtrn1q_s64(vreinterpretq_s64_s32(t0), vreinterpretq_s64_s32(t2));
                const int64x2_t o1 = vtrn1q_s64(vreinterpretq_s64_s32(t1), vreinterpretq_s64_s32(t3));
                const int64x2_t o2 = vtrn2q_s64(vreinterpretq_s64_s32(t0), vreinterpretq_s64_s32(t2));
                const int64x2_t o3 = vtrn2q_s64(vreinterpretq_s64_s32(t1), vreinterpretq_s64_s32(t3));

                int8_t * dst = y[i].qs + s * 256 + b * 64;
                vst1q_s8(dst + 0,  vreinterpretq_s8_s64(o0));
                vst1q_s8(dst + 16, vreinterpretq_s8_s64(o1));
                vst1q_s8(dst + 32, vreinterpretq_s8_s64(o2));
                vst1q_s8(dst + 48, vreinterpretq_s8_s64(o3));
            }
        }
    }
}

void ggml_quantize_mat_q8_K_4x8(const float * GGML_RESTRICT x, void * GGML_RESTRICT vy, int64_t k) {
    assert(QK_K == 256);
    assert(k % QK_K == 0);
    const int64_t nb = k / QK_K;
    block_q8_Kx4 * GGML_RESTRICT y = static_cast<block_q8_Kx4 *>(vy);
    const int32x4_t vmax127 = vdupq_n_s32(127);

    for (int64_t i = 0; i < nb; ++i) {
        const float * r0 = x + 0 * k + i * QK_K;
        const float * r1 = x + 1 * k + i * QK_K;
        const float * r2 = x + 2 * k + i * QK_K;
        const float * r3 = x + 3 * k + i * QK_K;

        float iscale[4];
        const float * rows[4] = {r0, r1, r2, r3};
        for (int r = 0; r < 4; ++r) {
            float amax = 0.0f;
            float max_val = 0.0f;
            find_signed_abs_max_256(rows[r], amax, max_val);
            if (amax != 0.0f) {
                iscale[r] = -127.0f / max_val;
                y[i].d[r] = 1.0f / iscale[r];
            } else {
                iscale[r] = 0.0f;
                y[i].d[r] = 0.0f;
            }
        }

        const float32x4_t vs0 = vdupq_n_f32(iscale[0]);
        const float32x4_t vs1 = vdupq_n_f32(iscale[1]);
        const float32x4_t vs2 = vdupq_n_f32(iscale[2]);
        const float32x4_t vs3 = vdupq_n_f32(iscale[3]);

        for (int s = 0; s < 4; ++s) {
            for (int b = 0; b < 4; ++b) {
                const int off = s * 64 + b * 16;
                const int8x16_t q0 = quantize_16_f32_to_s8(r0 + off, vs0, vmax127);
                const int8x16_t q1 = quantize_16_f32_to_s8(r1 + off, vs1, vmax127);
                const int8x16_t q2 = quantize_16_f32_to_s8(r2 + off, vs2, vmax127);
                const int8x16_t q3 = quantize_16_f32_to_s8(r3 + off, vs3, vmax127);

                y[i].bsums[s * 16 + 0 + b] = vaddlvq_s8(q0);
                y[i].bsums[s * 16 + 4 + b] = vaddlvq_s8(q1);
                y[i].bsums[s * 16 + 8 + b] = vaddlvq_s8(q2);
                y[i].bsums[s * 16 + 12 + b] = vaddlvq_s8(q3);

                // Interleave 8-byte (64-bit) chunks across 4 rows.
                const int64x2_t d0 = vreinterpretq_s64_s8(q0);
                const int64x2_t d1 = vreinterpretq_s64_s8(q1);
                const int64x2_t d2 = vreinterpretq_s64_s8(q2);
                const int64x2_t d3 = vreinterpretq_s64_s8(q3);

                const int64x2_t o0 = vtrn1q_s64(d0, d1);
                const int64x2_t o1 = vtrn1q_s64(d2, d3);
                const int64x2_t o2 = vtrn2q_s64(d0, d1);
                const int64x2_t o3 = vtrn2q_s64(d2, d3);

                int8_t * dst = y[i].qs + s * 256 + b * 64;
                vst1q_s8(dst + 0,  vreinterpretq_s8_s64(o0));
                vst1q_s8(dst + 16, vreinterpretq_s8_s64(o1));
                vst1q_s8(dst + 32, vreinterpretq_s8_s64(o2));
                vst1q_s8(dst + 48, vreinterpretq_s8_s64(o3));
            }
        }
    }
}

}  // extern "C"

#endif  // defined(__aarch64__) && defined(__ARM_NEON)
