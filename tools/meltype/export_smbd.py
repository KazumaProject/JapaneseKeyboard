"""SMBD v1 binary exporter, Python INT8 reference inference, and parity vector writer.

Guarantees exact 1:1 binary layout and integer dot-product math with
`app/src/main/cpp/meltype_boundary_native.{h,cpp}`.
"""

from __future__ import annotations

import json
import os
import struct
from typing import Dict, List, Optional, Sequence, Tuple

import numpy as np
import torch

from .features import extract_sequence_and_features
from .lexicon_builder import SmbdLexicons
from .model import SmbdModel
from .spec import (
    D_EMB,
    MAX_WINDOW_LEN,
    MODEL_FLAG_HAS_LEXICON,
    MODEL_FLAG_QAT_INT8,
    MODEL_FLAG_RULE_ONLY,
    NUM_FEATURES,
    NUM_TAGS,
    SMBD_MAGIC,
    SMBD_VERSION,
    VOCAB_SIZE,
    LEGAL_START,
    LEGAL_TRANS,
    quantize_rows_sym_int8,
    sha256_file,
    tags_to_spans,
    pack_container,
    unpack_container_sections,
)


def _pack_quant_linear(weight: np.ndarray, bias: np.ndarray) -> bytes:
    """Serialize symmetric per-row INT8 linear: u32 in, u32 out, f32 scales[out], f32 bias[out], i8 w[out*in]."""
    w = np.asarray(weight, dtype=np.float32)
    b = np.asarray(bias, dtype=np.float32)
    out_dim, in_dim = w.shape
    assert b.shape == (out_dim,)
    wq, scales = quantize_rows_sym_int8(w)
    return (
        struct.pack("<II", in_dim, out_dim)
        + scales.astype("<f4").tobytes()
        + b.astype("<f4").tobytes()
        + wq.astype(np.int8).tobytes()
    )


def _pack_layernorm(weight: np.ndarray, bias: np.ndarray) -> bytes:
    w = np.asarray(weight, dtype="<f4")
    b = np.asarray(bias, dtype="<f4")
    assert w.shape == b.shape
    return w.tobytes() + b.tobytes()


def serialize_tcn_crf_section(model: SmbdModel) -> bytes:
    """Serialize Section 0 (`TCN_CRF`) matching C++ `MeltypeTcnModel::loadSection`."""
    sd = {k: v.detach().cpu().float().numpy() for k, v in model.state_dict().items()}
    buf = bytearray()
    # Subheader:
    #   u32 vocab_size, u32 d_emb, u32 num_features, u32 d_model,
    #   u32 num_layers, u32 kernel_size, u32 num_tags, u32 reserved
    buf.extend(struct.pack(
        "<8I",
        VOCAB_SIZE, D_EMB, NUM_FEATURES, model.d_model,
        model.num_layers, model.kernel_size, NUM_TAGS, 0,
    ))
    # Dilations: u32[num_layers]
    for d in model.dilations:
        buf.extend(struct.pack("<I", int(d)))
    # char_emb: f32[VOCAB_SIZE * D_EMB]
    buf.extend(sd["char_emb.weight"].astype("<f4").tobytes())
    # input_proj (INT8)
    buf.extend(_pack_quant_linear(sd["input_proj.weight"], sd["input_proj.bias"]))
    # Layers
    for idx in range(model.num_layers):
        p = f"layers.{idx}."
        buf.extend(_pack_layernorm(sd[p + "norm1.weight"], sd[p + "norm1.bias"]))
        # dwconv weight in PyTorch: [d_model, 1, K] -> reshape [d_model, K]
        dw_w = sd[p + "dwconv.weight"].reshape(model.d_model, model.kernel_size).astype("<f4")
        dw_b = sd[p + "dwconv.bias"].astype("<f4")
        buf.extend(dw_w.tobytes())
        buf.extend(dw_b.tobytes())
        buf.extend(_pack_layernorm(sd[p + "norm2.weight"], sd[p + "norm2.bias"]))
        buf.extend(_pack_quant_linear(sd[p + "pw1.weight"], sd[p + "pw1.bias"]))
        buf.extend(_pack_quant_linear(sd[p + "pw2.weight"], sd[p + "pw2.bias"]))
    # final_norm + head (FP32)
    buf.extend(_pack_layernorm(sd["final_norm.weight"], sd["final_norm.bias"]))
    buf.extend(sd["head.weight"].astype("<f4").tobytes())
    buf.extend(sd["head.bias"].astype("<f4").tobytes())
    # CRF effective params (with BIO legality mask baked in!)
    with torch.no_grad():
        s_t, e_t, tr_t = model.crf.effective_params()
    buf.extend(s_t.detach().cpu().numpy().astype("<f4").tobytes())
    buf.extend(e_t.detach().cpu().numpy().astype("<f4").tobytes())
    buf.extend(tr_t.detach().cpu().numpy().astype("<f4").tobytes())
    return bytes(buf)


def build_rule_only_model_bytes(
    lexicons: SmbdLexicons,
    metadata: dict,
) -> bytes:
    """Export a zero-NN rule-only `.smbd` container for ablation A."""
    meta_bytes = json.dumps(metadata, sort_keys=True, ensure_ascii=False).encode("utf-8")
    sections = [
        b"",
        lexicons.en_sec,
        lexicons.ja_sec,
        lexicons.lm_sec,
        lexicons.canon_sec,
        meta_bytes,
    ]
    return pack_container(
        magic=SMBD_MAGIC,
        version=SMBD_VERSION,
        flags=MODEL_FLAG_HAS_LEXICON | MODEL_FLAG_RULE_ONLY,
        params=(0, 0, 0, MAX_WINDOW_LEN, VOCAB_SIZE, NUM_FEATURES),
        temperature=1.0,
        hysteresis_margin=0.6,
        smart_space_margin=1.5,
        sections=sections,
    )


def export_smbd(
    model: SmbdModel,
    lexicons: SmbdLexicons,
    out_path: str,
    temperature: float = 1.0,
    hysteresis_margin: float = 0.6,
    smart_space_margin: float = 1.5,
    use_lexicon: bool = True,
    qat_int8: bool = True,
    metadata: Optional[dict] = None,
) -> bytes:
    tcn_sec = serialize_tcn_crf_section(model)
    flags = 0
    if use_lexicon:
        flags |= MODEL_FLAG_HAS_LEXICON
    if qat_int8:
        flags |= MODEL_FLAG_QAT_INT8
    meta = dict(metadata or {})
    meta.update({
        "preset": model.preset.name,
        "d_model": model.d_model,
        "num_layers": model.num_layers,
        "kernel_size": model.kernel_size,
        "dilations": list(model.dilations),
        "params": model.count_parameters(),
        "use_lexicon": use_lexicon,
        "temperature": float(temperature),
        "hysteresis_margin": float(hysteresis_margin),
        "smart_space_margin": float(smart_space_margin),
    })
    meta_bytes = json.dumps(meta, sort_keys=True, ensure_ascii=False).encode("utf-8")
    sections = [
        tcn_sec,
        lexicons.en_sec if use_lexicon else b"",
        lexicons.ja_sec if use_lexicon else b"",
        lexicons.lm_sec if use_lexicon else b"",
        lexicons.canon_sec if use_lexicon else b"",
        meta_bytes,
    ]
    blob = pack_container(
        magic=SMBD_MAGIC,
        version=SMBD_VERSION,
        flags=flags,
        params=(model.d_model, model.num_layers, model.kernel_size, MAX_WINDOW_LEN, VOCAB_SIZE, NUM_FEATURES),
        temperature=temperature,
        hysteresis_margin=hysteresis_margin,
        smart_space_margin=smart_space_margin,
        sections=sections,
    )
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(blob)
    print(
        f"[export] Wrote {out_path}: {len(blob):,} bytes "
        f"(TCN={len(tcn_sec):,}, EN={len(sections[1]):,}, JA={len(sections[2]):,}, "
        f"LM={len(sections[3]):,}, CANON={len(sections[4]):,})",
        flush=True,
    )
    return blob


# ---------------------------------------------------------------------------
# Bit-accurate Python INT8 reference inference (mirrors C++ step-for-step!)
# ---------------------------------------------------------------------------
def _qlinear_int32(x_f32: np.ndarray, w_q: np.ndarray, w_scales: np.ndarray, bias: np.ndarray) -> np.ndarray:
    xq, xs = quantize_rows_sym_int8(x_f32)
    acc = xq.astype(np.int32) @ w_q.astype(np.int32).T  # exact INT32 dot product
    return acc.astype(np.float32) * (xs[:, None] * w_scales[None, :]) + bias[None, :]


def _layernorm_np(x: np.ndarray, gamma: np.ndarray, beta: np.ndarray, eps: float = 1e-5) -> np.ndarray:
    x64 = x.astype(np.float64)
    mean = x64.mean(axis=-1, keepdims=True)
    diff = x64 - mean
    var = (diff * diff).mean(axis=-1, keepdims=True)
    inv_std = 1.0 / np.sqrt(var + float(eps))
    out = diff * inv_std * gamma.astype(np.float64)[None, :] + beta.astype(np.float64)[None, :]
    return out.astype(np.float32)


def _silu_np(x: np.ndarray) -> np.ndarray:
    x64 = x.astype(np.float64)
    return (x64 / (1.0 + np.exp(-np.clip(x64, -40.0, 40.0)))).astype(np.float32)


def _quantized_forward_from_model(
    model: SmbdModel,
    token_ids: np.ndarray,
    features: np.ndarray,
) -> Tuple[np.ndarray, List[int]]:
    """Run exact quantized forward matching C++ `MeltypeTcnModel::inferWindow`."""
    sd = {k: v.detach().cpu().float().numpy() for k, v in model.state_dict().items()}
    s_len = len(token_ids)
    emb = sd["char_emb.weight"][token_ids]  # [S, 24]
    x_in = np.concatenate([emb, features.astype(np.float32)], axis=-1)  # [S, 46]

    def qlin(inp: np.ndarray, prefix: str) -> np.ndarray:
        wq, ws = quantize_rows_sym_int8(sd[prefix + ".weight"])
        return _qlinear_int32(inp, wq, ws, sd[prefix + ".bias"])

    x = qlin(x_in, "input_proj")
    for idx, dil in enumerate(model.dilations):
        p = f"layers.{idx}."
        h = _layernorm_np(x, sd[p + "norm1.weight"], sd[p + "norm1.bias"])
        dw_w = sd[p + "dwconv.weight"].reshape(model.d_model, model.kernel_size).astype(np.float64)
        dw_b = sd[p + "dwconv.bias"].astype(np.float64)
        h64 = h.astype(np.float64)
        half_k = model.kernel_size // 2
        conv_out = np.broadcast_to(dw_b[None, :], (s_len, model.d_model)).copy()
        for k in range(model.kernel_size):
            shift = (k - half_k) * dil
            src_s = max(0, -shift)
            src_e = min(s_len, s_len - shift)
            if src_s < src_e:
                conv_out[src_s:src_e] += h64[src_s + shift:src_e + shift] * dw_w[:, k][None, :]
        x = x + conv_out.astype(np.float32)

        h2 = _layernorm_np(x, sd[p + "norm2.weight"], sd[p + "norm2.bias"])
        g = qlin(h2, p + "pw1")
        val = g[:, :model.d_model]
        gate = g[:, model.d_model:]
        h2 = val * _silu_np(gate)
        h2 = qlin(h2, p + "pw2")
        x = x + h2

    x = _layernorm_np(x, sd["final_norm.weight"], sd["final_norm.bias"])
    em = (
        x.astype(np.float64) @ sd["head.weight"].astype(np.float64).T
        + sd["head.bias"].astype(np.float64)[None, :]
    ).astype(np.float32)

    with torch.no_grad():
        s_t, e_t, tr_t = model.crf.effective_params()
    return em.astype(np.float32), _viterbi_np(
        em, s_t.detach().cpu().numpy(), e_t.detach().cpu().numpy(), tr_t.detach().cpu().numpy()
    )


def _viterbi_np(em: np.ndarray, start_t: np.ndarray, end_t: np.ndarray, trans_t: np.ndarray) -> List[int]:
    seq_len, k = em.shape
    if seq_len == 0:
        return []
    dp = start_t + em[0]
    back = np.zeros((seq_len, k), dtype=np.int32)
    for t in range(1, seq_len):
        scores = dp[:, None] + trans_t
        best_idx = scores.argmax(axis=0)
        dp = scores[best_idx, np.arange(k)] + em[t]
        back[t] = best_idx
    last = int((dp + end_t).argmax())
    path = [0] * seq_len
    path[seq_len - 1] = last
    for t in range(seq_len - 1, 0, -1):
        path[t - 1] = int(back[t, path[t]])
    return path


def write_parity_vectors(
    model: SmbdModel,
    lexicons: SmbdLexicons,
    samples: Sequence[Tuple[str, str]],
    out_path: str,
    use_lexicon: bool = True,
) -> None:
    """Write binary parity file consumed by `tools/meltype/cpp_test/test_meltype_native.cpp`.

    Layout:
      Header: magic b"PAR1" (4B), u32 count, u32 num_tags (6)
      Per record:
        u16 ctx_len, utf8 ctx
        u16 raw_len, utf8 raw
        f32 expected_emissions[raw_len * 6]  (for raw slice; only when raw_len <= MAX_WINDOW_LEN)
        u8  expected_tags[raw_len]
    """
    with torch.no_grad():
        s_t, e_t, tr_t = model.crf.effective_params()
        s_np, e_np, tr_np = (
            s_t.detach().cpu().numpy(),
            e_t.detach().cpu().numpy(),
            tr_t.detach().cpu().numpy(),
        )

    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    buf = bytearray()
    valid_samples = [(c, r) for c, r in samples if 1 <= len(r) <= MAX_WINDOW_LEN]
    buf.extend(struct.pack("<4sII", b"PAR1", len(valid_samples), NUM_TAGS))

    for ctx, raw in valid_samples:
        ids, feats, off = extract_sequence_and_features(
            ctx, raw, lexicons, use_lexicon_features=use_lexicon
        )
        em_full, _ = _quantized_forward_from_model(model, ids, feats)
        em_cur = em_full[off:off + len(raw)]
        tags = _viterbi_np(em_cur, s_np, e_np, tr_np)
        ctx_b = ctx.encode("utf-8")
        raw_b = raw.encode("utf-8")
        buf.extend(struct.pack("<H", len(ctx_b)))
        buf.extend(ctx_b)
        buf.extend(struct.pack("<H", len(raw_b)))
        buf.extend(raw_b)
        buf.extend(em_cur.astype("<f4").tobytes())
        buf.extend(bytes(tags))

    with open(out_path, "wb") as f:
        f.write(buf)
    print(f"[parity] Wrote {len(valid_samples)} parity vectors to {out_path} ({len(buf):,} bytes)", flush=True)
