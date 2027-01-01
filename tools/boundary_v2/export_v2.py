"""SMBD v2 binary exporter, pure-NumPy INT8 reference forward, and parity vector writer.

Guarantees exact bit-for-bit algorithmic parity with C++17 `RomajiEnglishBoundaryEngine` v2.
Uses Python stdlib + numpy + torch (only when exporting from PyTorch model).
"""

from __future__ import annotations

import json
import math
import os
import struct
from typing import Dict, List, Optional, Sequence, Tuple

import numpy as np

from .features import extract_v2_inputs
from .micro_lm import LoudsLexiconV2, MicroLmV2
from .model import BoundaryV2Model, LN_EPS, ILLEGAL_GAP_PENALTY
from .spec import (
    D_EMB,
    FLAG_HAS_AUX_LEXICON,
    FLAG_HAS_CTX_HASH,
    FLAG_HAS_NGRAM_HASH,
    FLAG_QAT_INT8,
    FLAG_SEMIMARKOV,
    MAX_PRODUCTION_MODEL_BYTES,
    ModelPresetV2,
    NUM_CLASSES,
    NUM_FEATURES_V2,
    VOCAB_SIZE,
    pack_smbd_v2,
    pad4,
    pad8,
)


def _quantize_rows_int8(arr: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
    """Symmetric per-row INT8 quantization matching C++ `quantizeRowSymInt8`."""
    f = arr.astype(np.float32, copy=False)
    max_abs = np.max(np.abs(f), axis=-1)
    scales = np.where(max_abs > 1e-8, max_abs / np.float32(127.0), np.float32(0.0)).astype(np.float32)
    safe_inv = np.where(max_abs > 1e-8, np.float32(127.0) / np.where(max_abs > 1e-8, max_abs, np.float32(1.0)), np.float32(0.0))
    q = np.rint(f * safe_inv[:, None])
    q = np.clip(q, -127.0, 127.0).astype(np.int8)
    return q, scales


def _pack_quant_table(arr: np.ndarray) -> bytes:
    """Pack `[buckets, dim]` float weights as `[scales f32[buckets], weights i8[buckets*dim]]` padded to 8B."""
    q, scales = _quantize_rows_int8(arr)
    buf = bytearray()
    buf.extend(scales.astype("<f4").tobytes())
    buf.extend(q.tobytes())
    return pad8(bytes(buf))


def _pack_quant_linear(weight: np.ndarray, bias: np.ndarray) -> bytes:
    """Pack `[out, in]` weight + `[out]` bias padded to 4B."""
    out_f, in_f = weight.shape
    q, scales = _quantize_rows_int8(weight)
    buf = bytearray()
    buf.extend(struct.pack("<2I", in_f, out_f))
    buf.extend(scales.astype("<f4").tobytes())
    buf.extend(bias.astype("<f4").tobytes())
    buf.extend(q.tobytes())
    return pad4(bytes(buf))


def _pack_ln(weight: np.ndarray, bias: np.ndarray) -> bytes:
    return weight.astype("<f4").tobytes() + bias.astype("<f4").tobytes()


def export_smbd_v2(
    *,
    model: BoundaryV2Model,
    micro_lm_bytes: bytes,
    canonical_bytes: bytes,
    aux_louds_bytes: bytes,
    out_path: str,
    temperature: float = 1.0,
    hysteresis_margin: float = 0.6,
    smart_space_margin: float = 1.5,
    metadata: Optional[dict] = None,
    enforce_size_limit: bool = True,
) -> bytes:
    preset = model.preset
    sd = {k: v.detach().cpu().float().numpy() for k, v in model.state_dict().items()}

    # 0: SEC_NGRAM_HASH
    ng = bytearray()
    ng.extend(struct.pack(
        "<8I", 3,
        preset.ng_left_buckets, preset.ng_left_dim,
        preset.ng_center_buckets, preset.ng_center_dim,
        preset.ng_right_buckets, preset.ng_right_dim,
        0,
    ))
    ng.extend(_pack_quant_table(sd["ng_left.weight"]))
    ng.extend(_pack_quant_table(sd["ng_center.weight"]))
    ng.extend(_pack_quant_table(sd["ng_right.weight"]))

    # 1: SEC_CTX_HASH
    cx = bytearray()
    cx.extend(struct.pack(
        "<8I", 2,
        preset.ctx1_buckets, preset.ctx_dim,
        preset.ctx2_buckets, preset.ctx_dim,
        0, 0, 0,
    ))
    cx.extend(_pack_quant_table(sd["ctx1.weight"]))
    cx.extend(_pack_quant_table(sd["ctx2.weight"]))

    # 2: SEC_CONFORMER
    cf = bytearray()
    cf.extend(struct.pack(
        "<8I",
        VOCAB_SIZE, D_EMB, NUM_FEATURES_V2, preset.d_model,
        preset.num_layers, preset.kernel_size, preset.num_heads, preset.max_rel_pos,
    ))
    cf.extend(struct.pack(
        "<4I",
        preset.ng_left_dim, preset.ng_center_dim, preset.ng_right_dim, preset.ctx_dim,
    ))
    cf.extend(struct.pack(f"<{preset.num_layers}I", *preset.dilations))
    cf.extend(struct.pack("<I", preset.attn_layer_mask))
    cf.extend(sd["char_emb.weight"].astype("<f4").tobytes())
    cf.extend(_pack_quant_linear(sd["input_proj.weight"], sd["input_proj.bias"]))
    for l_idx in range(preset.num_layers):
        p = f"conv_layers.{l_idx}"
        cf.extend(_pack_ln(sd[f"{p}.norm1.weight"], sd[f"{p}.norm1.bias"]))
        # DWConv weight shape [D, 1, K] -> [D, K]
        dw_w = sd[f"{p}.dwconv.weight"].reshape(preset.d_model, preset.kernel_size)
        cf.extend(dw_w.astype("<f4").tobytes())
        cf.extend(sd[f"{p}.dwconv.bias"].astype("<f4").tobytes())
        cf.extend(_pack_ln(sd[f"{p}.norm2.weight"], sd[f"{p}.norm2.bias"]))
        cf.extend(_pack_quant_linear(sd[f"{p}.pw1.weight"], sd[f"{p}.pw1.bias"]))
        cf.extend(_pack_quant_linear(sd[f"{p}.pw2.weight"], sd[f"{p}.pw2.bias"]))
        if (preset.attn_layer_mask >> l_idx) & 1:
            ap = f"attn_layers.{l_idx}"
            cf.extend(_pack_ln(sd[f"{ap}.norm.weight"], sd[f"{ap}.norm.bias"]))
            cf.extend(_pack_quant_linear(sd[f"{ap}.qkv.weight"], sd[f"{ap}.qkv.bias"]))
            cf.extend(_pack_quant_linear(sd[f"{ap}.out_proj.weight"], sd[f"{ap}.out_proj.bias"]))
            cf.extend(sd[f"{ap}.rel_bias"].astype("<f4").tobytes())
    cf.extend(_pack_ln(sd["final_norm.weight"], sd["final_norm.bias"]))

    # 3: SEC_SEMIMARKOV
    sm = bytearray()
    sm.extend(struct.pack("<4I", preset.d_model, preset.d_span, NUM_CLASSES, preset.max_len_bucket))
    for name in (
        "crf.start_proj.weight", "crf.start_proj.bias",
        "crf.end_proj.weight", "crf.end_proj.bias",
        "crf.U", "crf.v_s", "crf.v_e",
        "crf.emit_proj.weight", "crf.emit_proj.bias",
        "crf.gap_left.weight", "crf.gap_left.bias",
        "crf.gap_right.weight", "crf.gap_right.bias",
        "crf.gap_mlp.weight", "crf.gap_mlp.bias",
        "crf.static_trans", "crf.start_bias", "crf.end_bias", "crf.phi_len",
    ):
        sm.extend(sd[name].astype("<f4").tobytes())

    use_aux = bool(preset.use_aux_lexicon and aux_louds_bytes)
    flags = FLAG_QAT_INT8 | FLAG_HAS_NGRAM_HASH | FLAG_HAS_CTX_HASH | FLAG_SEMIMARKOV
    if use_aux:
        flags |= FLAG_HAS_AUX_LEXICON

    meta_obj = {
        "preset": preset.name,
        "format": "SMBD_v2",
        "use_aux_lexicon": use_aux,
        **(metadata or {}),
    }
    meta_bytes = json.dumps(meta_obj, ensure_ascii=False, sort_keys=True).encode("utf-8")

    blob = pack_smbd_v2(
        flags=flags,
        preset=preset,
        temperature=temperature,
        hysteresis_margin=hysteresis_margin,
        smart_space_margin=smart_space_margin,
        sections=[
            bytes(ng),
            bytes(cx),
            bytes(cf),
            bytes(sm),
            micro_lm_bytes,
            canonical_bytes,
            aux_louds_bytes if use_aux else b"",
            meta_bytes,
        ],
    )
    if enforce_size_limit and preset.name in ("v2_pure_neural", "v2_hybrid"):
        assert len(blob) <= MAX_PRODUCTION_MODEL_BYTES, (
            f"SMBD v2 binary exceeds 5.0 MB ceiling: {len(blob):,} bytes"
        )
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(blob)
    print(
        f"[export-v2] {preset.name} -> {out_path} ({len(blob):,} B: "
        f"ng={len(ng):,} cx={len(cx):,} cf={len(cf):,} sm={len(sm):,} "
        f"lm={len(micro_lm_bytes):,} canon={len(canonical_bytes):,} aux={len(aux_louds_bytes) if use_aux else 0:,})",
        flush=True,
    )
    return blob


# ---------------------------------------------------------------------------
# Pure-NumPy quantized INT8 reference forward (exact match to C++17!)
# ---------------------------------------------------------------------------
def _seq_sum_f64(arr: np.ndarray) -> np.ndarray:
    """Sequential left-to-right float64 sum matching C++ `runLayerNormFp32`."""
    out = np.zeros((arr.shape[0], 1), dtype=np.float64)
    for i in range(arr.shape[1]):
        out[:, 0] += arr[:, i]
    return out


def _np_layernorm(x: np.ndarray, w: np.ndarray, b: np.ndarray) -> np.ndarray:
    xf = x.astype(np.float32)
    xd = xf.astype(np.float64)
    mean = _seq_sum_f64(xd) / float(xd.shape[1])
    var = _seq_sum_f64((xd - mean) ** 2) / float(xd.shape[1])
    mean_f = mean.astype(np.float32)
    inv_std_f = (1.0 / np.sqrt(var + float(LN_EPS))).astype(np.float32)
    return ((xf - mean_f) * inv_std_f * w.astype(np.float32) + b.astype(np.float32)).astype(np.float32)


def _np_quant_linear(x: np.ndarray, w: np.ndarray, b: np.ndarray) -> np.ndarray:
    xq, xs = _quantize_rows_int8(x)
    wq, ws = _quantize_rows_int8(w)
    acc = xq.astype(np.int32) @ wq.astype(np.int32).T
    return (acc.astype(np.float32) * (xs[:, None] * ws[None, :]) + b.astype(np.float32)).astype(np.float32)


def _add_hash_exact(w_raw: np.ndarray, ids: np.ndarray, inv_count: float) -> np.ndarray:
    """Match C++ `addHashRowWeighted` exact float32 mult & slot accumulation order."""
    q, sc = _quantize_rows_int8(w_raw)
    qf = q.astype(np.float32)
    mult = (sc * np.float32(inv_count)).astype(np.float32)
    if ids.ndim == 2:
        out = np.zeros((ids.shape[0], q.shape[1]), dtype=np.float32)
        for k in range(ids.shape[1]):
            rk = ids[:, k]
            out = (out + qf[rk] * mult[rk, None]).astype(np.float32)
        return out
    return (qf[ids] * mult[ids, None]).astype(np.float32)


def _dot4_exact(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    """Match C++ NEON/Scalar 4-lane `(a0+a1)+(a2+a3)` tree reduction order."""
    d = a.shape[-1]
    d4 = (d // 4) * 4
    if d4 > 0:
        p = (a[..., :d4] * b[..., :d4]).astype(np.float32)
        chunks = p.reshape(*p.shape[:-1], d4 // 4, 4)
        lanes = np.zeros((*p.shape[:-1], 4), dtype=np.float32)
        for c in range(chunks.shape[-2]):
            lanes = (lanes + chunks[..., c, :]).astype(np.float32)
        res = (
            (lanes[..., 0] + lanes[..., 1]).astype(np.float32)
            + (lanes[..., 2] + lanes[..., 3]).astype(np.float32)
        ).astype(np.float32)
    else:
        res = np.zeros(a.shape[:-1], dtype=np.float32)
    for q in range(d4, d):
        res = (res + (a[..., q] * b[..., q]).astype(np.float32)).astype(np.float32)
    return res


def _np_silu(x: np.ndarray) -> np.ndarray:
    xc = np.clip(x.astype(np.float32), -40.0, 40.0)
    return (x.astype(np.float32) / (np.float32(1.0) + np.exp(-xc))).astype(np.float32)


def _np_logsumexp(a: np.ndarray, axis: int = -1) -> np.ndarray:
    m = np.max(a, axis=axis, keepdims=True)
    res = m + np.log(np.sum(np.exp(a - m), axis=axis, keepdims=True))
    return np.squeeze(res, axis=axis)


def quantized_forward_v2(
    model: BoundaryV2Model,
    inp: dict,
) -> Tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Run exact INT8-quantized NumPy reference returning (s_span[L,L,3], t_gap[L-1,3,3], sb[3], eb[3])."""
    preset = model.preset
    sd = {k: v.detach().cpu().float().numpy() for k, v in model.state_dict().items()}
    s_len = int(inp["token_ids"].shape[0])
    cur_off = int(inp["cur_offset"])
    raw_len = int(inp["raw_len"])

    c_emb = sd["char_emb.weight"][inp["token_ids"]].astype(np.float32)  # [S, 24]
    nm = inp["ng_mask"][:, None].astype(np.float32)
    emb_l = _add_hash_exact(sd["ng_left.weight"], inp["ng_left_ids"], 0.25) * nm
    emb_c = _add_hash_exact(sd["ng_center.weight"], inp["ng_center_ids"], 0.25) * nm
    emb_r = _add_hash_exact(sd["ng_right.weight"], inp["ng_right_ids"], 0.25) * nm

    cm = inp["ctx_mask"][:, None].astype(np.float32)
    emb_ctx = (
        _add_hash_exact(sd["ctx1.weight"], inp["ctx1_ids"], 0.5)
        + _add_hash_exact(sd["ctx2.weight"], inp["ctx2_ids"], 0.5)
    ).astype(np.float32) * cm

    x = np.concatenate([c_emb, emb_l, emb_c, emb_r, emb_ctx, inp["features"]], axis=-1).astype(np.float32)
    h = _np_quant_linear(x, sd["input_proj.weight"], sd["input_proj.bias"])

    half_k = preset.kernel_size // 2
    for l_idx in range(preset.num_layers):
        p = f"conv_layers.{l_idx}"
        dil = preset.dilations[l_idx]
        ln1 = _np_layernorm(h, sd[f"{p}.norm1.weight"], sd[f"{p}.norm1.bias"])
        dw_w = sd[f"{p}.dwconv.weight"].reshape(preset.d_model, preset.kernel_size).astype(np.float32)
        dw_b = sd[f"{p}.dwconv.bias"].astype(np.float32)
        conv = np.zeros_like(ln1)
        for t in range(s_len):
            acc = dw_b.copy()
            for k in range(preset.kernel_size):
                st = t + (k - half_k) * dil
                if 0 <= st < s_len:
                    acc = (acc + (ln1[st] * dw_w[:, k]).astype(np.float32)).astype(np.float32)
            conv[t] = acc
        h = (h + conv).astype(np.float32)

        ln2 = _np_layernorm(h, sd[f"{p}.norm2.weight"], sd[f"{p}.norm2.bias"])
        pw1 = _np_quant_linear(ln2, sd[f"{p}.pw1.weight"], sd[f"{p}.pw1.bias"])
        val, gate = pw1[:, :preset.d_model], pw1[:, preset.d_model:]
        glu = (val * _np_silu(gate)).astype(np.float32)
        h = (h + _np_quant_linear(glu, sd[f"{p}.pw2.weight"], sd[f"{p}.pw2.bias"])).astype(np.float32)

        if (preset.attn_layer_mask >> l_idx) & 1:
            ap = f"attn_layers.{l_idx}"
            al = _np_layernorm(h, sd[f"{ap}.norm.weight"], sd[f"{ap}.norm.bias"])
            qkv = _np_quant_linear(al, sd[f"{ap}.qkv.weight"], sd[f"{ap}.qkv.bias"])
            hd = preset.d_model // preset.num_heads
            q = qkv[:, :preset.d_model].reshape(s_len, preset.num_heads, hd)
            k = qkv[:, preset.d_model:2 * preset.d_model].reshape(s_len, preset.num_heads, hd)
            v = qkv[:, 2 * preset.d_model:].reshape(s_len, preset.num_heads, hd)
            rel_bias = sd[f"{ap}.rel_bias"].astype(np.float32)
            scale = np.float32(1.0 / math.sqrt(float(hd)))
            ctx_out = np.zeros((s_len, preset.num_heads, hd), dtype=np.float32)
            for hh in range(preset.num_heads):
                qh = q[:, hh, :]
                kh = k[:, hh, :]
                vh = v[:, hh, :]
                sc = (_dot4_exact(qh[:, None, :], kh[None, :, :]) * scale).astype(np.float32)
                for i in range(s_len):
                    for j in range(s_len):
                        rd = max(-preset.max_rel_pos, min(preset.max_rel_pos, j - i)) + preset.max_rel_pos
                        sc[i, j] = np.float32(sc[i, j] + rel_bias[hh, rd])
                m = np.max(sc, axis=-1, keepdims=True)
                ex = np.exp((sc - m).astype(np.float32)).astype(np.float32)
                exp_sum = np.zeros((s_len, 1), dtype=np.float32)
                for j in range(s_len):
                    exp_sum[:, 0] = (exp_sum[:, 0] + ex[:, j]).astype(np.float32)
                inv_sum = (np.float32(1.0) / exp_sum).astype(np.float32)
                w_att = (ex * inv_sum).astype(np.float32)
                for i in range(s_len):
                    acc = np.zeros(hd, dtype=np.float32)
                    for j in range(s_len):
                        acc = (acc + (w_att[i, j] * vh[j]).astype(np.float32)).astype(np.float32)
                    ctx_out[i, hh, :] = acc
            ctx_flat = ctx_out.reshape(s_len, preset.d_model)
            h = (h + _np_quant_linear(ctx_flat, sd[f"{ap}.out_proj.weight"], sd[f"{ap}.out_proj.bias"])).astype(np.float32)

    h_final = _np_layernorm(h, sd["final_norm.weight"], sd["final_norm.bias"])
    hr = h_final[cur_off:cur_off + raw_len]  # [L, D]

    # Semi-Markov Span CRF potentials (FP32)
    hs = hr @ sd["crf.start_proj.weight"].T + sd["crf.start_proj.bias"]
    he = hr @ sd["crf.end_proj.weight"].T + sd["crf.end_proj.bias"]
    emit = hr @ sd["crf.emit_proj.weight"].T + sd["crf.emit_proj.bias"]
    pref = np.zeros((raw_len + 1, NUM_CLASSES), dtype=np.float32)
    np.cumsum(emit, axis=0, out=pref[1:])
    U = sd["crf.U"]
    vs = sd["crf.v_s"]
    ve = sd["crf.v_e"]
    phi_len = sd["crf.phi_len"]

    s_span = np.zeros((raw_len, raw_len, NUM_CLASSES), dtype=np.float32)
    for c in range(NUM_CLASSES):
        biaff = (hs @ U[c]) @ he.T  # [L, L]
        vs_t = (hs @ vs[c])[:, None]
        ve_t = (he @ ve[c])[None, :]
        interior = pref[1:, c][None, :] - pref[:-1, c][:, None]
        s_span[:, :, c] = biaff + vs_t + ve_t + interior
        for s in range(raw_len):
            for e in range(s, raw_len):
                lb = min(e - s + 1, preset.max_len_bucket)
                s_span[s, e, c] += phi_len[c, lb]

    if raw_len > 1:
        gl = hr[:-1] @ sd["crf.gap_left.weight"].T + sd["crf.gap_left.bias"]
        gr = hr[1:] @ sd["crf.gap_right.weight"].T + sd["crf.gap_right.bias"]
        gcat = np.concatenate([gl, gr, gl * gr], axis=-1)
        gdyn = (gcat @ sd["crf.gap_mlp.weight"].T + sd["crf.gap_mlp.bias"]).reshape(raw_len - 1, NUM_CLASSES, NUM_CLASSES)
        t_gap = sd["crf.static_trans"][None, :, :] + gdyn
        for c in range(NUM_CLASSES):
            t_gap[:, c, c] = np.float32(ILLEGAL_GAP_PENALTY)
    else:
        t_gap = np.zeros((0, NUM_CLASSES, NUM_CLASSES), dtype=np.float32)

    return s_span, t_gap, sd["crf.start_bias"].astype(np.float32), sd["crf.end_bias"].astype(np.float32)


def viterbi_np_v2(
    s_span: np.ndarray,
    t_gap: np.ndarray,
    sb: np.ndarray,
    eb: np.ndarray,
    forbid_overlap: Optional[Tuple[int, int, int]] = None,
) -> Tuple[List[Tuple[int, int, int]], float]:
    n = int(s_span.shape[0])
    if n == 0:
        return [], 0.0
    NEG = -1e30
    dp = np.full((n, NUM_CLASSES), NEG, dtype=np.float64)
    bs = np.full((n, NUM_CLASSES), -1, dtype=np.int32)
    bpc = np.full((n, NUM_CLASSES), -1, dtype=np.int32)
    for e in range(n):
        for s in range(e + 1):
            for c in range(NUM_CLASSES):
                pen = 0.0
                if forbid_overlap is not None:
                    fs, fe, fc = forbid_overlap
                    if c == fc and s < fe and (e + 1) > fs:
                        pen = -1000.0
                if s == 0:
                    cand = float(sb[c]) + float(s_span[0, e, c]) + pen
                    if cand > dp[e, c]:
                        dp[e, c] = cand
                        bs[e, c] = 0
                        bpc[e, c] = -1
                else:
                    best_p = NEG
                    best_pc = -1
                    for pc in range(NUM_CLASSES):
                        if pc == c:
                            continue
                        pv = dp[s - 1, pc]
                        if pv <= NEG * 0.5:
                            continue
                        cv = pv + float(t_gap[s - 1, pc, c])
                        if cv > best_p:
                            best_p = cv
                            best_pc = pc
                    if best_pc >= 0:
                        cand = best_p + float(s_span[s, e, c]) + pen
                        if cand > dp[e, c]:
                            dp[e, c] = cand
                            bs[e, c] = s
                            bpc[e, c] = best_pc
    best_f = NEG
    cur_c = 0
    for c in range(NUM_CLASSES):
        cand = dp[n - 1, c] + float(eb[c])
        if cand > best_f:
            best_f = cand
            cur_c = c
    spans: List[Tuple[int, int, int]] = []
    pos = n - 1
    while pos >= 0:
        s = int(bs[pos, cur_c])
        pc = int(bpc[pos, cur_c])
        if s < 0:
            break
        spans.append((s, pos + 1, cur_c))
        pos = s - 1
        cur_c = pc if pc >= 0 else 0
    spans.reverse()
    return spans, float(best_f)


def marginals_np_v2(
    s_span: np.ndarray,
    t_gap: np.ndarray,
    sb: np.ndarray,
    eb: np.ndarray,
) -> Tuple[np.ndarray, np.ndarray]:
    """Return (char_probs[L,3], boundary_probs[L-1]) in FP32."""
    n = int(s_span.shape[0])
    if n == 0:
        return np.zeros((0, NUM_CLASSES), dtype=np.float32), np.zeros((0,), dtype=np.float32)
    alpha = np.zeros((n, NUM_CLASSES), dtype=np.float64)
    prev_score = np.zeros((n, NUM_CLASSES), dtype=np.float64)
    prev_score[0] = sb.astype(np.float64)
    alpha[0] = prev_score[0] + s_span[0, 0].astype(np.float64)
    for e in range(1, n):
        prev_score[e] = _np_logsumexp(alpha[e - 1][:, None] + t_gap[e - 1].astype(np.float64), axis=0)
        cand = prev_score[:e + 1] + s_span[:e + 1, e].astype(np.float64)
        alpha[e] = _np_logsumexp(cand, axis=0)
    log_z = float(_np_logsumexp(alpha[n - 1] + eb.astype(np.float64), axis=0))

    beta = np.zeros((n, NUM_CLASSES), dtype=np.float64)
    end_val = np.zeros((n, NUM_CLASSES), dtype=np.float64)
    for s in range(n - 1, -1, -1):
        if s == n - 1:
            end_val[s] = eb.astype(np.float64)
        else:
            end_val[s] = _np_logsumexp(t_gap[s].astype(np.float64) + beta[s + 1][None, :], axis=1)
        cand = s_span[s, s:].astype(np.float64) + end_val[s:]
        beta[s] = _np_logsumexp(cand, axis=0)

    bnd_probs = np.zeros((max(0, n - 1),), dtype=np.float32)
    for t in range(n - 1):
        gl = alpha[t][:, None] + t_gap[t].astype(np.float64) + beta[t + 1][None, :] - log_z
        gp = np.exp(np.clip(gl, -80.0, 20.0))
        bnd_probs[t] = np.float32(np.sum(gp) - np.trace(gp))

    start_mass = np.zeros((n, NUM_CLASSES), dtype=np.float64)
    end_mass = np.zeros((n, NUM_CLASSES), dtype=np.float64)
    for s in range(n):
        for e in range(s, n):
            p = np.exp(np.clip(prev_score[s] + s_span[s, e].astype(np.float64) + end_val[e] - log_z, -80.0, 20.0))
            start_mass[s] += p
            end_mass[e] += p
    char_probs = np.zeros((n, NUM_CLASSES), dtype=np.float32)
    cur = np.zeros(NUM_CLASSES, dtype=np.float64)
    for t in range(n):
        cur = cur + start_mass[t]
        char_probs[t] = np.clip(cur, 0.0, 1.0).astype(np.float32)
        cur = cur - end_mass[t]
    return char_probs, bnd_probs


def write_parity_vectors_v2(
    *,
    model: BoundaryV2Model,
    micro_lm: MicroLmV2,
    samples: Sequence[Tuple[str, str]],
    out_path: str,
    en_lex: Optional[LoudsLexiconV2] = None,
    ja_lex: Optional[LoudsLexiconV2] = None,
) -> None:
    preset = model.preset
    buf = bytearray()
    buf.extend(struct.pack("<4I", 0x50563242, 2, len(samples), NUM_CLASSES))
    for ctx, raw in samples:
        inp = extract_v2_inputs(
            ctx, raw, preset, micro_lm,
            en_lex=en_lex if preset.use_aux_lexicon else None,
            ja_lex=ja_lex if preset.use_aux_lexicon else None,
            use_aux_lexicon=preset.use_aux_lexicon,
        )
        ss, tg, sb, eb = quantized_forward_v2(model, inp)
        top1, sc1 = viterbi_np_v2(ss, tg, sb, eb)
        top2: List[Tuple[int, int, int]] = []
        sc2 = 0.0
        for sp in reversed(top1):
            if sp[2] in (0, 1):
                top2, sc2 = viterbi_np_v2(ss, tg, sb, eb, forbid_overlap=sp)
                break
        cp, bp = marginals_np_v2(ss, tg, sb, eb)

        ctx_b = ctx.encode("utf-8")
        raw_b = raw.encode("ascii")
        buf.extend(struct.pack("<I", len(ctx_b)))
        buf.extend(ctx_b)
        buf.extend(struct.pack("<I", len(raw_b)))
        buf.extend(raw_b)
        buf.extend(struct.pack("<I", len(top1)))
        for s, e, c in top1:
            buf.extend(struct.pack("<3I", s, e, c))
        buf.extend(struct.pack("<I", len(top2)))
        for s, e, c in top2:
            buf.extend(struct.pack("<3I", s, e, c))
        buf.extend(struct.pack("<2f", float(sc1), float(sc2)))
        buf.extend(cp.astype("<f4").tobytes())
        buf.extend(bp.astype("<f4").tobytes())
        buf.extend(ss.astype("<f4").tobytes())
        buf.extend(tg.astype("<f4").tobytes())

    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(buf)
    print(f"[parity-v2] Wrote {len(samples)} parity vectors -> {out_path} ({len(buf):,} B)", flush=True)
