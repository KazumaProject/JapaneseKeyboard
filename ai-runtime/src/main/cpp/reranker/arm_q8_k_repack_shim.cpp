// Wrapper TU for ggml-cpu/repack.cpp on ARM64 Android so `ggml_quantize_mat_q8_K_4x4`
// and `ggml_quantize_mat_q8_K_4x8` dispatch to the bit-exact NEON kernels in
// `arm_q8_k_neon.cpp` while keeping the `llama.cpp` git submodule 100% unmodified.
// `arch-fallback.h` has `#pragma once`, so undefining these two fallback aliases before
// including `repack.cpp` preserves the `_generic` reference symbols and routes calls to NEON.

#include "arch-fallback.h"
#undef ggml_quantize_mat_q8_K_4x4_generic
#undef ggml_quantize_mat_q8_K_4x8_generic
#include "repack.cpp"
