"""PyTorch SMBD v1 model: Bidirectional Dilated DW-Sep 1D-TCN + QAT INT8 + Linear-Chain CRF.

Matches C++ `MeltypeTcnModel` bit-for-bit in architecture, LayerNorm eps (1e-5),
SiLU-GLU activation, and symmetric per-row INT8 quantization.
"""

from __future__ import annotations

from typing import List, Optional, Tuple

import torch
import torch.nn as nn
import torch.nn.functional as F

from .spec import (
    D_EMB,
    INPUT_DIM,
    LEGAL_START,
    LEGAL_TRANS,
    ModelPreset,
    NUM_FEATURES,
    NUM_TAGS,
    TAG_B_EN,
    TAG_B_RO,
    VOCAB_SIZE,
)

LN_EPS = 1e-5
ILLEGAL_TRANS_PENALTY = -10000.0


def _fake_quant_sym_int8_rows(x: torch.Tensor) -> torch.Tensor:
    """Symmetric per-row INT8 fake quantization matching C++ `quantizeRowSymInt8`."""
    orig_dtype = x.dtype
    xf = x.float()
    max_abs = xf.abs().amax(dim=-1, keepdim=True)
    safe_max = torch.where(max_abs > 1e-8, max_abs, torch.ones_like(max_abs))
    scale = safe_max / 127.0
    q = torch.clamp(torch.round(xf / scale), -127.0, 127.0)
    dq = torch.where(max_abs > 1e-8, q * scale, torch.zeros_like(xf))
    # Straight-through estimator (STE)
    out = xf + (dq - xf).detach()
    return out.to(orig_dtype)


class FakeQuantLinear(nn.Linear):
    """Linear layer with optional symmetric per-row INT8 QAT (weights + dynamic activations)."""

    def __init__(self, in_features: int, out_features: int, bias: bool = True):
        super().__init__(in_features, out_features, bias=bias)
        self.qat_enabled: bool = False

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        if self.qat_enabled:
            xq = _fake_quant_sym_int8_rows(x)
            wq = _fake_quant_sym_int8_rows(self.weight)
            return F.linear(xq, wq, self.bias)
        return F.linear(x, self.weight, self.bias)


class TcnGluBlock(nn.Module):
    def __init__(self, d_model: int, kernel_size: int, dilation: int):
        super().__init__()
        self.d_model = d_model
        self.kernel_size = kernel_size
        self.dilation = dilation
        self.pad = (kernel_size // 2) * dilation
        self.norm1 = nn.LayerNorm(d_model, eps=LN_EPS)
        self.dwconv = nn.Conv1d(
            d_model,
            d_model,
            kernel_size=kernel_size,
            padding=self.pad,
            dilation=dilation,
            groups=d_model,
            bias=True,
        )
        self.norm2 = nn.LayerNorm(d_model, eps=LN_EPS)
        self.pw1 = FakeQuantLinear(d_model, 2 * d_model, bias=True)
        self.pw2 = FakeQuantLinear(d_model, d_model, bias=True)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        # x: [B, S, D]
        h = self.norm1(x)
        h_t = h.transpose(1, 2)  # [B, D, S]
        h_t = self.dwconv(h_t)
        x = x + h_t.transpose(1, 2)

        h2 = self.norm2(x)
        g = self.pw1(h2)
        val, gate = g.chunk(2, dim=-1)
        h2 = val * F.silu(gate)
        h2 = self.pw2(h2)
        return x + h2


class LinearChainCRF(nn.Module):
    """Exact FP32 linear-chain CRF with structural BIO legality mask."""

    def __init__(self, num_tags: int = NUM_TAGS):
        super().__init__()
        self.num_tags = num_tags
        self.start_trans = nn.Parameter(torch.zeros(num_tags))
        self.end_trans = nn.Parameter(torch.zeros(num_tags))
        self.trans = nn.Parameter(torch.zeros(num_tags, num_tags))

        legal_t = torch.tensor(LEGAL_TRANS, dtype=torch.bool)
        legal_s = torch.tensor(LEGAL_START, dtype=torch.bool)
        self.register_buffer("legal_trans_mask", legal_t)
        self.register_buffer("legal_start_mask", legal_s)

    def effective_params(self) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        s = torch.where(self.legal_start_mask, self.start_trans.float(), torch.full_like(self.start_trans.float(), ILLEGAL_TRANS_PENALTY))
        t = torch.where(self.legal_trans_mask, self.trans.float(), torch.full_like(self.trans.float(), ILLEGAL_TRANS_PENALTY))
        e = self.end_trans.float()
        return s, e, t

    def neg_log_likelihood(
        self,
        emissions: torch.Tensor,  # [B, L, K] (FP32)
        tags: torch.Tensor,       # [B, L] int64
        mask: torch.Tensor,       # [B, L] bool (True = valid position)
        boundary_aux_weight: float = 0.25,
    ) -> torch.Tensor:
        # Always compute CRF partition sum in FP32 with autocast disabled.
        device_type = emissions.device.type if emissions.device.type in ("cuda", "cpu", "mps") else "cpu"
        with torch.amp.autocast(device_type=device_type, enabled=False):
            em = emissions.float()
            bsz, seq_len, k = em.shape
            start_t, end_t, trans_t = self.effective_params()

            # Forward algorithm for log Z
            alpha = start_t.unsqueeze(0) + em[:, 0, :]  # [B, K]
            for i in range(1, seq_len):
                emit_i = em[:, i, :].unsqueeze(1)       # [B, 1, K]
                scores = alpha.unsqueeze(2) + trans_t.unsqueeze(0) + emit_i  # [B, K, K]
                next_alpha = torch.logsumexp(scores, dim=1)  # [B, K]
                m = mask[:, i].unsqueeze(1)
                alpha = torch.where(m, next_alpha, alpha)
            log_z = torch.logsumexp(alpha + end_t.unsqueeze(0), dim=1)  # [B]

            # Gold path score
            first_tags = tags[:, 0]
            gold = start_t[first_tags] + em[torch.arange(bsz, device=em.device), 0, first_tags]
            for i in range(1, seq_len):
                m_f = mask[:, i].float()
                prev_t = tags[:, i - 1]
                cur_t = tags[:, i]
                step = trans_t[prev_t, cur_t] + em[torch.arange(bsz, device=em.device), i, cur_t]
                gold = gold + step * m_f
            lengths = mask.long().sum(dim=1)
            last_tags = tags[torch.arange(bsz, device=em.device), lengths - 1]
            gold = gold + end_t[last_tags]

            nll = (log_z - gold) / lengths.float().clamp(min=1.0)
            loss = nll.mean()

            if boundary_aux_weight > 0.0:
                # 2× weight on B-RO / B-EN boundary tags to sharpen segment transitions
                ce = F.cross_entropy(em.reshape(-1, k), tags.reshape(-1), reduction="none").reshape(bsz, seq_len)
                w = mask.float()
                is_bnd = ((tags == TAG_B_RO) | (tags == TAG_B_EN)).float()
                w = w * (1.0 + is_bnd)
                aux = (ce * w).sum() / w.sum().clamp(min=1.0)
                loss = loss + boundary_aux_weight * aux
            return loss

    @torch.no_grad()
    def viterbi_decode(self, emissions: torch.Tensor) -> Tuple[List[int], float]:
        """Single-sequence Viterbi decode on emissions [L, K]."""
        em = emissions.float().cpu()
        seq_len, k = em.shape
        if seq_len == 0:
            return [], 0.0
        start_t, end_t, trans_t = self.effective_params()
        start_t = start_t.cpu()
        end_t = end_t.cpu()
        trans_t = trans_t.cpu()

        dp = start_t + em[0]
        back = torch.zeros((seq_len, k), dtype=torch.long)
        for t in range(1, seq_len):
            scores = dp.unsqueeze(1) + trans_t  # [prev, cur]
            best_vals, best_idx = scores.max(dim=0)
            dp = best_vals + em[t]
            back[t] = best_idx
        final_scores = dp + end_t
        best_last = int(final_scores.argmax().item())
        best_score = float(final_scores[best_last].item())
        path = [0] * seq_len
        path[seq_len - 1] = best_last
        for t in range(seq_len - 1, 0, -1):
            path[t - 1] = int(back[t, path[t]].item())
        return path, best_score


class SmbdModel(nn.Module):
    def __init__(self, preset: ModelPreset, use_lexicon: bool = True):
        super().__init__()
        self.preset = preset
        self.use_lexicon = use_lexicon
        self.d_model = preset.d_model
        self.num_layers = preset.num_layers
        self.kernel_size = preset.kernel_size
        self.dilations = preset.dilations

        self.char_emb = nn.Embedding(VOCAB_SIZE, D_EMB, padding_idx=0)
        self.input_proj = FakeQuantLinear(INPUT_DIM, preset.d_model, bias=True)
        self.layers = nn.ModuleList([
            TcnGluBlock(preset.d_model, preset.kernel_size, d) for d in preset.dilations
        ])
        self.final_norm = nn.LayerNorm(preset.d_model, eps=LN_EPS)
        self.head = nn.Linear(preset.d_model, NUM_TAGS, bias=True)
        self.crf = LinearChainCRF(NUM_TAGS)

        self._init_weights()

    def _init_weights(self) -> None:
        nn.init.normal_(self.char_emb.weight, mean=0.0, std=0.05)
        with torch.no_grad():
            self.char_emb.weight[0].zero_()
        for m in self.modules():
            if isinstance(m, nn.Linear):
                nn.init.xavier_uniform_(m.weight)
                if m.bias is not None:
                    nn.init.zeros_(m.bias)
            elif isinstance(m, nn.Conv1d):
                nn.init.kaiming_uniform_(m.weight, a=1.0)
                if m.bias is not None:
                    nn.init.zeros_(m.bias)

    def set_qat_enabled(self, enabled: bool) -> None:
        for m in self.modules():
            if isinstance(m, FakeQuantLinear):
                m.qat_enabled = enabled

    def forward_emissions(
        self,
        token_ids: torch.Tensor,  # [B, S] int64
        features: torch.Tensor,   # [B, S, 22] float32
    ) -> torch.Tensor:
        emb = self.char_emb(token_ids)
        x = torch.cat([emb, features.to(emb.dtype)], dim=-1)
        x = self.input_proj(x)
        for layer in self.layers:
            x = layer(x)
        x = self.final_norm(x)
        return self.head(x)

    def count_parameters(self) -> int:
        return sum(p.numel() for p in self.parameters())
