"""PyTorch SMBD v2 model:
  - Directional char 2-6-gram INT8 hash embeddings (Left / Center / Right)
  - Unicode left_ctx 1/2-gram INT8 hash embeddings
  - Conformer-Lite backbone (ConvNeXt-GLU + RelPos Multi-Head Self-Attention)
  - Neural Semi-Markov Span CRF (Biaffine + Prefix-Sum + Dynamic Gap MLP + Length Prior)

All linear & hash tables support exact symmetric per-row INT8 QAT matching C++17.
Semi-Markov CRF always runs in FP32 with autocast disabled and finite masking (-1e4).
"""

from __future__ import annotations

import math
from typing import List, Optional, Tuple

import torch
import torch.nn as nn
import torch.nn.functional as F

from .spec import (
    D_EMB,
    LANG_EN,
    LANG_RO,
    LANG_SYM,
    ModelPresetV2,
    NUM_CLASSES,
    VOCAB_SIZE,
)

LN_EPS = 1e-5
ILLEGAL_GAP_PENALTY = -1e4


def _fake_quant_sym_int8_rows(x: torch.Tensor) -> torch.Tensor:
    """Symmetric per-row INT8 fake quantization matching C++ `quantizeRowSymInt8`."""
    orig_dtype = x.dtype
    xf = x.float()
    max_abs = xf.abs().amax(dim=-1, keepdim=True)
    safe_max = torch.where(max_abs > 1e-8, max_abs, torch.ones_like(max_abs))
    scale = safe_max / 127.0
    q = torch.clamp(torch.round(xf / scale), -127.0, 127.0)
    dq = torch.where(max_abs > 1e-8, q * scale, torch.zeros_like(xf))
    out = xf + (dq - xf).detach()
    return out.to(orig_dtype)


class FakeQuantLinear(nn.Linear):
    """Linear layer with symmetric per-row INT8 QAT (weights + dynamic activations)."""

    def __init__(self, in_features: int, out_features: int, bias: bool = True):
        super().__init__(in_features, out_features, bias=bias)
        self.qat_enabled: bool = False

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        if self.qat_enabled:
            xq = _fake_quant_sym_int8_rows(x)
            wq = _fake_quant_sym_int8_rows(self.weight)
            return F.linear(xq, wq, self.bias)
        return F.linear(x, self.weight, self.bias)


class RowQuantHashEmbedding(nn.Module):
    """Hash embedding table with row-wise symmetric INT8 QAT & training bucket dropout."""

    def __init__(self, num_buckets: int, emb_dim: int, dropout_p: float = 0.15):
        super().__init__()
        self.num_buckets = num_buckets
        self.emb_dim = emb_dim
        self.dropout_p = dropout_p
        self.weight = nn.Parameter(torch.empty(num_buckets, emb_dim))
        nn.init.normal_(self.weight, mean=0.0, std=0.03)
        self.qat_enabled: bool = False

    def forward(self, ids: torch.Tensor) -> torch.Tensor:
        # ids: [B, S, K] int64 -> returns [B, S, D]
        w = _fake_quant_sym_int8_rows(self.weight) if self.qat_enabled else self.weight
        gathered = F.embedding(ids, w)  # [B, S, K, D]
        if self.training and self.dropout_p > 0.0:
            # Per-slot dropout scaled to preserve expectation
            keep = (torch.rand(ids.shape, device=ids.device) >= self.dropout_p).to(gathered.dtype)
            # Ensure at least non-zero expectation
            gathered = gathered * (keep.unsqueeze(-1) / (1.0 - self.dropout_p))
        return gathered.mean(dim=2)


class ConvNeXtGluBlock(nn.Module):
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
        h = self.norm1(x)
        h = self.dwconv(h.transpose(1, 2)).transpose(1, 2)
        x = x + h

        h2 = self.norm2(x)
        g = self.pw1(h2)
        val, gate = g.chunk(2, dim=-1)
        h2 = val * F.silu(gate)
        h2 = self.pw2(h2)
        return x + h2


class RelPosSelfAttentionBlock(nn.Module):
    """Multi-head self-attention with learned relative position bias [-max_rel..+max_rel]."""

    def __init__(self, d_model: int, num_heads: int, max_rel_pos: int):
        super().__init__()
        assert d_model % num_heads == 0
        self.d_model = d_model
        self.num_heads = num_heads
        self.head_dim = d_model // num_heads
        self.max_rel_pos = max_rel_pos
        self.norm = nn.LayerNorm(d_model, eps=LN_EPS)
        self.qkv = FakeQuantLinear(d_model, 3 * d_model, bias=True)
        self.out_proj = FakeQuantLinear(d_model, d_model, bias=True)
        self.rel_bias = nn.Parameter(torch.zeros(num_heads, 2 * max_rel_pos + 1))

    def forward(self, x: torch.Tensor, seq_valid_mask: Optional[torch.Tensor] = None) -> torch.Tensor:
        # x: [B, S, D], seq_valid_mask: [B, S] bool (True = valid token)
        bsz, seq_len, d = x.shape
        h = self.norm(x)
        qkv = self.qkv(h)  # [B, S, 3D]
        q, k, v = qkv.chunk(3, dim=-1)
        q = q.view(bsz, seq_len, self.num_heads, self.head_dim).transpose(1, 2)  # [B, H, S, Dh]
        k = k.view(bsz, seq_len, self.num_heads, self.head_dim).transpose(1, 2)
        v = v.view(bsz, seq_len, self.num_heads, self.head_dim).transpose(1, 2)

        dev_type = x.device.type if x.device.type in ("cuda", "cpu", "mps") else "cpu"
        with torch.amp.autocast(device_type=dev_type, enabled=False):
            scale = 1.0 / math.sqrt(float(self.head_dim))
            scores = torch.matmul(q.float(), k.float().transpose(-2, -1)) * scale  # [B, H, S, S]
            pos = torch.arange(seq_len, device=x.device)
            rel = (pos.unsqueeze(0) - pos.unsqueeze(1)).clamp(-self.max_rel_pos, self.max_rel_pos) + self.max_rel_pos
            bias = self.rel_bias.float()[:, rel]  # [H, S, S]
            scores = scores + bias.unsqueeze(0)
            if seq_valid_mask is not None:
                key_invalid = (~seq_valid_mask).unsqueeze(1).unsqueeze(2)  # [B, 1, 1, S]
                scores = scores.masked_fill(key_invalid, -1e4)
            attn = torch.softmax(scores, dim=-1)
            ctx = torch.matmul(attn, v.float())  # [B, H, S, Dh]
        ctx = ctx.transpose(1, 2).contiguous().view(bsz, seq_len, d).to(x.dtype)
        return x + self.out_proj(ctx)


class NeuralSemiMarkovSpanCRF(nn.Module):
    """Exact Neural Semi-Markov Span CRF with:
      - Biaffine start/end span scoring
      - Prefix-sum interior emission accumulation
      - Dynamic boundary-gap transition MLP (same-class masked to -1e4)
      - Learned span length prior phi_len[3, max_len_bucket + 1]
    """

    def __init__(self, d_model: int, d_span: int = 24, num_classes: int = NUM_CLASSES, max_len_bucket: int = 32):
        super().__init__()
        self.d_model = d_model
        self.d_span = d_span
        self.num_classes = num_classes
        self.max_len_bucket = max_len_bucket

        self.start_proj = nn.Linear(d_model, d_span, bias=True)
        self.end_proj = nn.Linear(d_model, d_span, bias=True)
        self.U = nn.Parameter(torch.zeros(num_classes, d_span, d_span))
        self.v_s = nn.Parameter(torch.zeros(num_classes, d_span))
        self.v_e = nn.Parameter(torch.zeros(num_classes, d_span))
        self.emit_proj = nn.Linear(d_model, num_classes, bias=True)

        self.gap_left = nn.Linear(d_model, d_span, bias=True)
        self.gap_right = nn.Linear(d_model, d_span, bias=True)
        self.gap_mlp = nn.Linear(3 * d_span, num_classes * num_classes, bias=True)
        self.static_trans = nn.Parameter(torch.zeros(num_classes, num_classes))
        self.start_bias = nn.Parameter(torch.zeros(num_classes))
        self.end_bias = nn.Parameter(torch.zeros(num_classes))
        self.phi_len = nn.Parameter(torch.zeros(num_classes, max_len_bucket + 1))

        # Diagonal mask (c_prev == c_cur forbidden for neural spans)
        diag = torch.eye(num_classes, dtype=torch.bool)
        self.register_buffer("same_class_mask", diag)
        self._init_weights()

    def _init_weights(self) -> None:
        nn.init.normal_(self.U, mean=0.0, std=0.02)
        nn.init.normal_(self.v_s, mean=0.0, std=0.02)
        nn.init.normal_(self.v_e, mean=0.0, std=0.02)
        for lin in (self.start_proj, self.end_proj, self.emit_proj, self.gap_left, self.gap_right, self.gap_mlp):
            nn.init.xavier_uniform_(lin.weight)
            nn.init.zeros_(lin.bias)

    def score_tensors(self, h: torch.Tensor) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor, torch.Tensor]:
        """Compute exact FP32 Semi-Markov potentials from hidden states `h [B, L, D]`.

        Returns:
          S_span:     [B, L, L, C] (valid for s <= e)
          T_gap:      [B, L-1, C, C] (same-class masked to -1e4)
          start_bias: [C]
          end_bias:   [C]
        """
        dev_type = h.device.type if h.device.type in ("cuda", "cpu", "mps") else "cpu"
        with torch.amp.autocast(device_type=dev_type, enabled=False):
            hf = h.float()
            bsz, seq_len, _ = hf.shape
            c_num = self.num_classes

            hs = self.start_proj(hf)  # [B, L, Ds]
            he = self.end_proj(hf)    # [B, L, Ds]
            # Biaffine: [B, L, L, C] = hs_s^T U_c he_e
            biaff = torch.einsum("bsi,cij,bej->bsec", hs, self.U.float(), he)
            vs_term = torch.einsum("bsi,ci->bsc", hs, self.v_s.float()).unsqueeze(2)  # [B, L, 1, C]
            ve_term = torch.einsum("bei,ci->bec", he, self.v_e.float()).unsqueeze(1)  # [B, 1, L, C]

            # Prefix-sum interior emissions: [B, L+1, C]
            emit = self.emit_proj(hf)
            zeros = torch.zeros((bsz, 1, c_num), dtype=torch.float32, device=hf.device)
            pref = torch.cat([zeros, torch.cumsum(emit, dim=1)], dim=1)
            # span [s, e] inclusive -> pref[:, e+1] - pref[:, s]
            interior = pref[:, 1:, :].unsqueeze(1) - pref[:, :-1, :].unsqueeze(2)  # [B, L, L, C]

            # Length prior phi_len[c, min(e - s + 1, max_len_bucket)]
            idx = torch.arange(seq_len, device=hf.device)
            span_lens = (idx.unsqueeze(0) - idx.unsqueeze(1) + 1).clamp(min=0, max=self.max_len_bucket)  # [L, L]
            len_term = self.phi_len.float()[:, span_lens].permute(1, 2, 0).unsqueeze(0)  # [1, L, L, C]

            s_span = biaff + vs_term + ve_term + interior + len_term

            # Dynamic gap transition scores [B, L-1, C, C]
            if seq_len > 1:
                gl = self.gap_left(hf[:, :-1, :])   # [B, L-1, Ds]
                gr = self.gap_right(hf[:, 1:, :])   # [B, L-1, Ds]
                gcat = torch.cat([gl, gr, gl * gr], dim=-1)  # [B, L-1, 3*Ds]
                gdyn = self.gap_mlp(gcat).view(bsz, seq_len - 1, c_num, c_num)
                t_gap = self.static_trans.float().view(1, 1, c_num, c_num) + gdyn
                t_gap = t_gap.masked_fill(self.same_class_mask.view(1, 1, c_num, c_num), ILLEGAL_GAP_PENALTY)
            else:
                t_gap = torch.zeros((bsz, 0, c_num, c_num), dtype=torch.float32, device=hf.device)

            return s_span, t_gap, self.start_bias.float(), self.end_bias.float()

    def forward_log_z(
        self,
        s_span: torch.Tensor,     # [B, L, L, C]
        t_gap: torch.Tensor,      # [B, L-1, C, C]
        start_bias: torch.Tensor, # [C]
        end_bias: torch.Tensor,   # [C]
        lengths: torch.Tensor,    # [B] int64 (>= 1)
    ) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        """Exact forward DP in FP32 returning (log_z[B], alpha[B,L,C], prev_score[B,L,C])."""
        bsz, seq_len, _, c_num = s_span.shape
        device = s_span.device
        alpha_list: List[torch.Tensor] = []
        prev_list: List[torch.Tensor] = []

        sb = start_bias.unsqueeze(0).expand(bsz, c_num)  # [B, C]
        prev_list.append(sb)
        a0 = sb + s_span[:, 0, 0, :]  # [B, C]
        alpha_list.append(a0)

        for e in range(1, seq_len):
            # prev_score for split at s = e comes from alpha[e-1] + T_gap[e-1]
            alpha_prev = alpha_list[e - 1]  # [B, C]
            trans_e = t_gap[:, e - 1, :, :]  # [B, C_prev, C_cur]
            ps_e = torch.logsumexp(alpha_prev.unsqueeze(2) + trans_e, dim=1)  # [B, C]
            prev_list.append(ps_e)
            prev_stack = torch.stack(prev_list, dim=1)  # [B, e+1, C]
            # Span scores ending at e for all s in 0..e
            span_e = s_span[:, :e + 1, e, :]  # [B, e+1, C]
            a_e = torch.logsumexp(prev_stack + span_e, dim=1)  # [B, C]
            alpha_list.append(a_e)

        alpha = torch.stack(alpha_list, dim=1)      # [B, L, C]
        prev_score = torch.stack(prev_list, dim=1)  # [B, L, C]
        last_idx = (lengths - 1).clamp(min=0, max=seq_len - 1)
        alpha_last = alpha.gather(1, last_idx.view(bsz, 1, 1).expand(bsz, 1, c_num)).squeeze(1)
        log_z = torch.logsumexp(alpha_last + end_bias.unsqueeze(0), dim=1)
        return log_z, alpha, prev_score

    def forward_backward_marginals(
        self,
        s_span: torch.Tensor,
        t_gap: torch.Tensor,
        start_bias: torch.Tensor,
        end_bias: torch.Tensor,
        lengths: torch.Tensor,
    ) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        """Exact differentiable Forward-Backward marginals (finite masking, zero NaNs).

        Returns:
          log_z:      [B]
          char_probs: [B, L, C]   (masked 0 for t >= length)
          gap_probs:  [B, L-1, C, C] (joint P(gap at t with c_prev->c_cur | x); sum over c_prev,c_cur = switch prob)
        """
        dev_type = s_span.device.type if s_span.device.type in ("cuda", "cpu", "mps") else "cpu"
        with torch.amp.autocast(device_type=dev_type, enabled=False):
            s_span = s_span.float()
            t_gap = t_gap.float()
            start_bias = start_bias.float()
            end_bias = end_bias.float()
            bsz, seq_len, _, c_num = s_span.shape
            device = s_span.device

            log_z, alpha, prev_score = self.forward_log_z(s_span, t_gap, start_bias, end_bias, lengths)

            # Backward DP: beta[s, c] over variable lengths [b]
            beta_buf: List[Optional[torch.Tensor]] = [None] * seq_len
            end_val_buf: List[Optional[torch.Tensor]] = [None] * seq_len

            eb = end_bias.unsqueeze(0).expand(bsz, c_num)
            for s in range(seq_len - 1, -1, -1):
                if s == seq_len - 1:
                    ev_s = eb
                else:
                    is_end_e = (lengths == (s + 1)).unsqueeze(1)  # [B, 1]
                    b_next = beta_buf[s + 1]
                    assert b_next is not None
                    after_t = torch.logsumexp(t_gap[:, s, :, :] + b_next.unsqueeze(1), dim=2)  # [B, C]
                    ev_s = torch.where(is_end_e, eb, after_t)
                end_val_buf[s] = ev_s
                ev_stack = torch.stack([end_val_buf[e] for e in range(s, seq_len)], dim=1)  # [B, L-s, C]
                # Mask out e >= lengths[b] with finite penalty -1e4
                e_coords = torch.arange(s, seq_len, device=device).unsqueeze(0)  # [1, L-s]
                valid_e = (e_coords < lengths.unsqueeze(1)).unsqueeze(-1)  # [B, L-s, 1]
                cand = s_span[:, s, s:, :] + ev_stack
                cand = torch.where(valid_e, cand, torch.full_like(cand, ILLEGAL_GAP_PENALTY))
                b_s = torch.logsumexp(cand, dim=1)  # [B, C]
                # For padded starts s >= length, hold 0.0 (never read)
                valid_s = (s < lengths).unsqueeze(1)
                beta_buf[s] = torch.where(valid_s, b_s, torch.zeros_like(b_s))

            beta = torch.stack(beta_buf, dim=1)       # [B, L, C]
            end_val = torch.stack(end_val_buf, dim=1) # [B, L, C]

            # Exact gap joint probabilities P(prev at s-1, cur at s | x)
            if seq_len > 1:
                g_log = (
                    alpha[:, :-1, :].unsqueeze(3)
                    + t_gap
                    + beta[:, 1:, :].unsqueeze(2)
                    - log_z.view(bsz, 1, 1, 1)
                )
                g_pos = torch.arange(1, seq_len, device=device).unsqueeze(0)
                g_valid = (g_pos < lengths.unsqueeze(1)).view(bsz, seq_len - 1, 1, 1)
                gap_probs = torch.where(g_valid, torch.exp(g_log.clamp(max=20.0)), torch.zeros_like(g_log))
            else:
                gap_probs = torch.zeros((bsz, 0, c_num, c_num), dtype=torch.float32, device=device)

            # Exact span marginals -> exact char_probs via upper-triangular start/end cumulative sums
            idx = torch.arange(seq_len, device=device)
            tri_ok = (idx.unsqueeze(1) <= idx.unsqueeze(0))  # [L, L]: s <= e
            valid_len_s = idx.unsqueeze(0) < lengths.unsqueeze(1)  # [B, L]
            valid_span = (
                tri_ok.unsqueeze(0)
                & valid_len_s.unsqueeze(2)
                & valid_len_s.unsqueeze(1)
            ).unsqueeze(-1)  # [B, L, L, 1]

            log_sm = (
                prev_score.unsqueeze(2)
                + s_span
                + end_val.unsqueeze(1)
                - log_z.view(bsz, 1, 1, 1)
            )
            span_marg = torch.where(valid_span, torch.exp(log_sm.clamp(max=20.0)), torch.zeros_like(log_sm))
            # start_mass[b, t, c] = sum_{e>=t} P(span[t,e]=c)
            # end_mass[b, t, c]   = sum_{s<=t} P(span[s,t]=c)
            start_mass = span_marg.sum(dim=2)  # [B, L, C]
            end_mass = span_marg.sum(dim=1)    # [B, L, C]
            cum_start = torch.cumsum(start_mass, dim=1)
            zeros = torch.zeros((bsz, 1, c_num), dtype=torch.float32, device=device)
            cum_end_prev = torch.cat([zeros, torch.cumsum(end_mass[:, :-1, :], dim=1)], dim=1)
            char_probs = (cum_start - cum_end_prev).clamp(min=0.0, max=1.0)
            char_probs = torch.where(valid_len_s.unsqueeze(-1), char_probs, torch.zeros_like(char_probs))

            return log_z, char_probs, gap_probs

    def gold_path_score(
        self,
        s_span: torch.Tensor,
        t_gap: torch.Tensor,
        start_bias: torch.Tensor,
        end_bias: torch.Tensor,
        gold_s: torch.Tensor,    # [B, M] int64
        gold_e: torch.Tensor,    # [B, M] int64 (inclusive)
        gold_c: torch.Tensor,    # [B, M] int64
        gold_mask: torch.Tensor, # [B, M] bool
    ) -> torch.Tensor:
        """Vectorized exact gold segmentation score [B] (FP32)."""
        bsz, max_m = gold_s.shape
        seq_len = s_span.shape[1]
        c_num = self.num_classes

        b_idx = torch.arange(bsz, device=s_span.device).unsqueeze(1).expand(bsz, max_m)
        gs = gold_s.clamp(min=0, max=seq_len - 1)
        ge = gold_e.clamp(min=0, max=seq_len - 1)
        gc = gold_c.clamp(min=0, max=c_num - 1)

        span_sc = s_span[b_idx, gs, ge, gc] * gold_mask.float()
        score = span_sc.sum(dim=1)
        score = score + start_bias[gc[:, 0]]
        n_spans = gold_mask.long().sum(dim=1)
        last_m = (n_spans - 1).clamp(min=0)
        last_c = gc.gather(1, last_m.unsqueeze(1)).squeeze(1)
        score = score + end_bias[last_c]

        if max_m > 1 and seq_len > 1:
            pair_mask = (gold_mask[:, :-1] & gold_mask[:, 1:]).float()
            gap_idx = (gold_s[:, 1:] - 1).clamp(min=0, max=seq_len - 2)
            t_sc = t_gap[b_idx[:, :-1], gap_idx, gc[:, :-1], gc[:, 1:]]
            score = score + (t_sc * pair_mask).sum(dim=1)
        return score

    @torch.no_grad()
    def viterbi_decode(
        self,
        s_span_1: torch.Tensor,     # [L, L, C]
        t_gap_1: torch.Tensor,      # [L-1, C, C]
        start_bias: torch.Tensor,   # [C]
        end_bias: torch.Tensor,     # [C]
        forbid_overlap: Optional[Tuple[int, int, int]] = None,  # (fs, fe_excl, flang)
    ) -> Tuple[List[Tuple[int, int, int]], float]:
        """Exact single-sequence Semi-Markov Viterbi returning ([(s, e_excl, c)...], score)."""
        seq_len = int(s_span_1.shape[0])
        if seq_len == 0:
            return [], 0.0
        ss = s_span_1.float().cpu().numpy()
        tg = t_gap_1.float().cpu().numpy()
        sb = start_bias.float().cpu().numpy()
        eb = end_bias.float().cpu().numpy()
        c_num = int(ss.shape[2])

        NEG = -1e30
        dp = [[NEG] * c_num for _ in range(seq_len)]
        back_s = [[-1] * c_num for _ in range(seq_len)]
        back_pc = [[-1] * c_num for _ in range(seq_len)]

        for e in range(seq_len):
            for s in range(e + 1):
                for c in range(c_num):
                    pen = 0.0
                    if forbid_overlap is not None:
                        fs, fe, fc = forbid_overlap
                        if c == fc and s < fe and (e + 1) > fs:
                            pen = -1000.0
                    if s == 0:
                        cand = float(sb[c]) + float(ss[0, e, c]) + pen
                        if cand > dp[e][c]:
                            dp[e][c] = cand
                            back_s[e][c] = 0
                            back_pc[e][c] = -1
                    else:
                        best_p = NEG
                        best_pc = -1
                        for pc in range(c_num):
                            if pc == c:
                                continue
                            pv = dp[s - 1][pc]
                            if pv <= NEG * 0.5:
                                continue
                            cv = pv + float(tg[s - 1, pc, c])
                            if cv > best_p:
                                best_p = cv
                                best_pc = pc
                        if best_pc >= 0:
                            cand = best_p + float(ss[s, e, c]) + pen
                            if cand > dp[e][c]:
                                dp[e][c] = cand
                                back_s[e][c] = s
                                back_pc[e][c] = best_pc

        best_final = NEG
        cur_c = 0
        for c in range(c_num):
            cand = dp[seq_len - 1][c] + float(eb[c])
            if cand > best_final:
                best_final = cand
                cur_c = c

        spans: List[Tuple[int, int, int]] = []
        pos = seq_len - 1
        while pos >= 0:
            s = back_s[pos][cur_c]
            pc = back_pc[pos][cur_c]
            if s < 0:
                break
            spans.append((s, pos + 1, cur_c))
            pos = s - 1
            cur_c = pc if pc >= 0 else 0
        spans.reverse()
        return spans, float(best_final)


class BoundaryV2Model(nn.Module):
    """Full SMBD v2 model: Directional Hash + Unicode Ctx Hash + Conformer-Lite + Semi-Markov Span CRF."""

    def __init__(self, preset: ModelPresetV2):
        super().__init__()
        self.preset = preset
        self.char_emb = nn.Embedding(VOCAB_SIZE, D_EMB, padding_idx=0)

        self.ng_left = RowQuantHashEmbedding(preset.ng_left_buckets, preset.ng_left_dim, dropout_p=0.15)
        self.ng_center = RowQuantHashEmbedding(preset.ng_center_buckets, preset.ng_center_dim, dropout_p=0.15)
        self.ng_right = RowQuantHashEmbedding(preset.ng_right_buckets, preset.ng_right_dim, dropout_p=0.15)
        self.ctx1 = RowQuantHashEmbedding(preset.ctx1_buckets, preset.ctx_dim, dropout_p=0.15)
        self.ctx2 = RowQuantHashEmbedding(preset.ctx2_buckets, preset.ctx_dim, dropout_p=0.15)

        self.input_proj = FakeQuantLinear(preset.raw_in_dim, preset.d_model, bias=True)
        self.conv_layers = nn.ModuleList([
            ConvNeXtGluBlock(preset.d_model, preset.kernel_size, d) for d in preset.dilations
        ])
        self.attn_layers = nn.ModuleDict()
        for l_idx in range(preset.num_layers):
            if (preset.attn_layer_mask >> l_idx) & 1:
                self.attn_layers[str(l_idx)] = RelPosSelfAttentionBlock(
                    preset.d_model, preset.num_heads, preset.max_rel_pos
                )
        self.final_norm = nn.LayerNorm(preset.d_model, eps=LN_EPS)
        self.crf = NeuralSemiMarkovSpanCRF(
            d_model=preset.d_model,
            d_span=preset.d_span,
            num_classes=NUM_CLASSES,
            max_len_bucket=preset.max_len_bucket,
        )
        self._init_weights()

    def _init_weights(self) -> None:
        nn.init.normal_(self.char_emb.weight, mean=0.0, std=0.05)
        with torch.no_grad():
            self.char_emb.weight[0].zero_()
        for m in self.modules():
            if isinstance(m, nn.Linear):
                # Do not overwrite CRF custom small-std init
                if m in (
                    self.crf.start_proj, self.crf.end_proj, self.crf.emit_proj,
                    self.crf.gap_left, self.crf.gap_right, self.crf.gap_mlp,
                ):
                    continue
                nn.init.xavier_uniform_(m.weight)
                if m.bias is not None:
                    nn.init.zeros_(m.bias)
            elif isinstance(m, nn.Conv1d):
                nn.init.kaiming_uniform_(m.weight, a=1.0)
                if m.bias is not None:
                    nn.init.zeros_(m.bias)

    def set_qat_enabled(self, enabled: bool) -> None:
        for m in self.modules():
            if isinstance(m, (FakeQuantLinear, RowQuantHashEmbedding)):
                m.qat_enabled = enabled

    def encode_sequence(
        self,
        token_ids: torch.Tensor,      # [B, S] int64
        features: torch.Tensor,       # [B, S, 29] float32
        ng_left_ids: torch.Tensor,    # [B, S, 4] int64
        ng_center_ids: torch.Tensor,  # [B, S, 4] int64
        ng_right_ids: torch.Tensor,   # [B, S, 4] int64
        ng_mask: torch.Tensor,        # [B, S] float32
        ctx1_ids: torch.Tensor,       # [B, S] int64
        ctx2_ids: torch.Tensor,       # [B, S] int64
        ctx_mask: torch.Tensor,       # [B, S] float32
        seq_valid_mask: Optional[torch.Tensor] = None,  # [B, S] bool
    ) -> torch.Tensor:
        c_emb = self.char_emb(token_ids)
        dt = c_emb.dtype

        nm = ng_mask.to(dt).unsqueeze(-1)
        emb_l = self.ng_left(ng_left_ids).to(dt) * nm
        emb_c = self.ng_center(ng_center_ids).to(dt) * nm
        emb_r = self.ng_right(ng_right_ids).to(dt) * nm

        cm = ctx_mask.to(dt).unsqueeze(-1)
        c1 = self.ctx1(ctx1_ids.unsqueeze(-1)).to(dt)
        c2 = self.ctx2(ctx2_ids.unsqueeze(-1)).to(dt)
        emb_ctx = 0.5 * (c1 + c2) * cm

        x = torch.cat([c_emb, emb_l, emb_c, emb_r, emb_ctx, features.to(dt)], dim=-1)
        x = self.input_proj(x)
        for l_idx, conv in enumerate(self.conv_layers):
            x = conv(x)
            key = str(l_idx)
            if key in self.attn_layers:
                x = self.attn_layers[key](x, seq_valid_mask=seq_valid_mask)
        return self.final_norm(x)

    def forward_cur_hidden(
        self,
        batch: dict,
        max_l: int,
    ) -> torch.Tensor:
        h_full = self.encode_sequence(
            token_ids=batch["token_ids"],
            features=batch["features"],
            ng_left_ids=batch["ng_left_ids"],
            ng_center_ids=batch["ng_center_ids"],
            ng_right_ids=batch["ng_right_ids"],
            ng_mask=batch["ng_mask"],
            ctx1_ids=batch["ctx1_ids"],
            ctx2_ids=batch["ctx2_ids"],
            ctx_mask=batch["ctx_mask"],
            seq_valid_mask=batch.get("seq_valid_mask"),
        )
        bsz, s_len, d = h_full.shape
        offs = batch["cur_offset"]  # [B]
        pos = offs.unsqueeze(1) + torch.arange(max_l, device=h_full.device).unsqueeze(0)
        valid = pos < s_len
        idx = pos.clamp(max=s_len - 1).unsqueeze(-1).expand(bsz, max_l, d)
        return h_full.gather(1, idx) * valid.unsqueeze(-1).to(h_full.dtype)

    def count_parameters(self) -> int:
        return sum(p.numel() for p in self.parameters())
