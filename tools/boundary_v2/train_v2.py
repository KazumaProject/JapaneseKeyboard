"""SMBD v2 Student trainer: Conformer-Lite + Neural Semi-Markov Span CRF
  - Structured Teacher KD (node marginals + boundary-gap marginals)
  - Multi-Prefix Consistency KL regularization (anti-flicker)
  - Symmetric per-row INT8 QAT (Linear + Hash tables)
  - Exact epoch-boundary checkpoints & resume safety
  - Sealed G1–G8 evaluation (FP32 & INT8) + `.smbd v2` + parity export

Uses ONLY stdlib + numpy + torch (never imports datasets/sudachipy/transformers).
"""

from __future__ import annotations

import argparse
import json
import math
import os
import random
import shutil
import time
from typing import Dict, List, Optional, Tuple

import numpy as np
import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader

from .eval_suite import build_eval_suite_v2, evaluate_v2_predictor
from .export_v2 import export_smbd_v2, quantized_forward_v2, viterbi_np_v2, write_parity_vectors_v2
from .feature_cache import SmbdV2CachedDataset, collate_v2_batch, ensure_feature_cache_v2, load_jsonl_records_v2
from .features import extract_v2_inputs
from .micro_lm import load_lm_bundle
from .model import BoundaryV2Model
from .spec import MAX_WINDOW_LEN, NUM_CLASSES, PRESETS_V2, SLIDING_MARGIN_V2, SLIDING_STRIDE_V2


def resolve_device(req: str) -> torch.device:
    if req == "auto":
        if torch.cuda.is_available():
            return torch.device("cuda")
        if hasattr(torch.backends, "mps") and torch.backends.mps.is_available():
            return torch.device("mps")
        return torch.device("cpu")
    dev = torch.device(req)
    if dev.type == "cuda" and not torch.cuda.is_available():
        raise RuntimeError("CUDA requested but unavailable")
    if dev.type == "mps" and not (hasattr(torch.backends, "mps") and torch.backends.mps.is_available()):
        raise RuntimeError("MPS requested but unavailable")
    return dev


def resolve_amp(amp: str, dev: torch.device) -> Optional[torch.dtype]:
    if amp == "bf16" and dev.type in ("cuda", "mps"):
        return torch.bfloat16
    if amp == "fp16" and dev.type == "cuda":
        return torch.float16
    return None


def _move_batch(batch: dict, dev: torch.device, non_block: bool) -> dict:
    return {k: v.to(dev, non_blocking=non_block) if isinstance(v, torch.Tensor) else v for k, v in batch.items()}


def _build_prefix_batch(batch: dict, dev: torch.device) -> Optional[Tuple[dict, torch.Tensor]]:
    """Construct truncated prefix views (length >= 3, k <= L-2) for Multi-Prefix KL."""
    lengths = batch["lengths"]
    valid_idxs = torch.nonzero(lengths >= 5, as_tuple=False).squeeze(-1)
    if valid_idxs.numel() == 0:
        return None
    # Subsample up to half the batch for fast overhead
    if valid_idxs.numel() > max(1, lengths.shape[0] // 2):
        valid_idxs = valid_idxs[:max(1, lengths.shape[0] // 2)]
    p_lens = lengths[valid_idxs]
    cuts = torch.floor(p_lens.float() * (0.45 + 0.35 * torch.rand_like(p_lens.float()))).long()
    cuts = torch.minimum(torch.maximum(cuts, torch.full_like(cuts, 3)), p_lens - 2)
    max_cut = int(cuts.max().item())

    pb: dict = {}
    offs = batch["cur_offset"][valid_idxs]
    max_s = min(int(batch["token_ids"].shape[1]), int((offs + cuts).max().item()))
    for key in ("token_ids", "features", "ng_left_ids", "ng_center_ids", "ng_right_ids", "ng_mask", "ctx1_ids", "ctx2_ids", "ctx_mask", "seq_valid_mask"):
        t = batch[key][valid_idxs][:, :max_s].clone()
        if key == "seq_valid_mask":
            pos = torch.arange(max_s, device=dev).unsqueeze(0)
            t = pos < (offs + cuts).unsqueeze(1)
        elif key == "ng_mask":
            pos = torch.arange(max_s, device=dev).unsqueeze(0)
            t = t * (pos < (offs + cuts).unsqueeze(1)).to(t.dtype)
        pb[key] = t
    pb["cur_offset"] = offs
    pb["lengths"] = cuts
    return pb, valid_idxs


def _compute_loss(
    model: BoundaryV2Model,
    batch: dict,
    dev: torch.device,
    amp_dt: Optional[torch.dtype],
    kd_alpha: float,
    kd_gap_beta: float,
    prefix_lambda: float,
) -> torch.Tensor:
    max_l = int(batch["lengths"].max().item())
    if amp_dt is not None:
        with torch.amp.autocast(device_type=dev.type, dtype=amp_dt):
            h = model.forward_cur_hidden(batch, max_l)
    else:
        h = model.forward_cur_hidden(batch, max_l)
    ss, tg, sb, eb = model.crf.score_tensors(h)
    has_kd = ("t_char_probs" in batch) and (kd_alpha > 0.0 or kd_gap_beta > 0.0)
    need_marg = has_kd or (prefix_lambda > 0.0)

    if need_marg:
        log_z, char_probs, gap_probs = model.crf.forward_backward_marginals(ss, tg, sb, eb, batch["lengths"])
    else:
        log_z, _, _ = model.crf.forward_log_z(ss, tg, sb, eb, batch["lengths"])
        char_probs = gap_probs = None

    gold = model.crf.gold_path_score(ss, tg, sb, eb, batch["gold_s"], batch["gold_e"], batch["gold_c"], batch["gold_mask"])
    nll = ((log_z - gold) / batch["lengths"].float().clamp(min=1.0)).mean()
    loss = (1.0 - (kd_alpha if has_kd else 0.0)) * nll

    if has_kd and char_probs is not None and gap_probs is not None:
        eps = 1e-6
        idx = torch.arange(max_l, device=dev).unsqueeze(0)
        cmask = (idx < batch["lengths"].unsqueeze(1)).float()
        tc = batch["t_char_probs"].clamp(min=eps)
        tc = tc / tc.sum(dim=-1, keepdim=True)
        sc = char_probs.clamp(min=eps)
        kl_node = (tc * (torch.log(tc) - torch.log(sc))).sum(dim=-1) * cmask
        loss = loss + kd_alpha * (kl_node.sum() / cmask.sum().clamp(min=1.0))

        if max_l > 1 and kd_gap_beta > 0.0:
            gmask = (torch.arange(1, max_l, device=dev).unsqueeze(0) < batch["lengths"].unsqueeze(1)).float()
            tg_t = batch["t_gap_probs"].reshape(gap_probs.shape).clamp(min=0.0)
            t_sw = tg_t.sum(dim=(-1, -2)) - tg_t.diagonal(dim1=-2, dim2=-1).sum(dim=-1)
            s_sw = gap_probs.sum(dim=(-1, -2)) - gap_probs.diagonal(dim1=-2, dim2=-1).sum(dim=-1)
            t_sw = t_sw.clamp(min=eps, max=1.0 - eps)
            s_sw = s_sw.clamp(min=eps, max=1.0 - eps)
            bce = -(t_sw * torch.log(s_sw) + (1.0 - t_sw) * torch.log(1.0 - s_sw)) * gmask
            loss = loss + kd_gap_beta * (bce.sum() / gmask.sum().clamp(min=1.0))

    if prefix_lambda > 0.0 and char_probs is not None:
        p_info = _build_prefix_batch(batch, dev)
        if p_info is not None:
            pb, vidx = p_info
            p_max_l = int(pb["lengths"].max().item())
            if amp_dt is not None:
                with torch.amp.autocast(device_type=dev.type, dtype=amp_dt):
                    hp = model.forward_cur_hidden(pb, p_max_l)
            else:
                hp = model.forward_cur_hidden(pb, p_max_l)
            ssp, tgp, sbp, ebp = model.crf.score_tensors(hp)
            _, p_char_probs, _ = model.crf.forward_backward_marginals(ssp, tgp, sbp, ebp, pb["lengths"])
            # Lock settled prefix [0..k-3] (exclude last 2 chars!)
            settled = (pb["lengths"] - 2).clamp(min=1)
            p_idx = torch.arange(p_max_l, device=dev).unsqueeze(0)
            pmask = (p_idx < settled.unsqueeze(1)).float()
            eps = 1e-6
            full_p = char_probs[vidx, :p_max_l].detach().clamp(min=eps)
            full_p = full_p / full_p.sum(dim=-1, keepdim=True)
            pfx_p = p_char_probs.clamp(min=eps)
            kl_pfx = (full_p * (torch.log(full_p) - torch.log(pfx_p))).sum(dim=-1) * pmask
            loss = loss + prefix_lambda * (kl_pfx.sum() / pmask.sum().clamp(min=1.0))

    return loss


def predict_spans_v2(
    model: BoundaryV2Model,
    micro_lm,
    left_ctx: str,
    raw_ascii: str,
    dev: torch.device,
    en_lex=None,
    ja_lex=None,
    quantized_numpy: bool = False,
) -> List[Tuple[int, int, int]]:
    n = len(raw_ascii)
    if n == 0:
        return []
    preset = model.preset
    if n <= MAX_WINDOW_LEN:
        inp = extract_v2_inputs(
            left_ctx, raw_ascii, preset, micro_lm,
            en_lex=en_lex if preset.use_aux_lexicon else None,
            ja_lex=ja_lex if preset.use_aux_lexicon else None,
            use_aux_lexicon=preset.use_aux_lexicon,
        )
        if quantized_numpy:
            ss, tg, sb, eb = quantized_forward_v2(model, inp)
            spans, _ = viterbi_np_v2(ss, tg, sb, eb)
            return spans
        with torch.no_grad():
            b = collate_v2_batch([{**inp, "spans": [(0, n, 0)]}])
            b = _move_batch(b, dev, False)
            h = model.forward_cur_hidden(b, n)
            ss, tg, sb, eb = model.crf.score_tensors(h)
            spans, _ = model.crf.viterbi_decode(ss[0], tg[0], sb, eb)
            return spans
    # Simple sliding window fallback for L > MAX_WINDOW_LEN
    spans_all: List[Tuple[int, int, int]] = []
    pos = 0
    while pos < n:
        end = min(n, pos + MAX_WINDOW_LEN)
        w_ctx = left_ctx if pos == 0 else raw_ascii[max(0, pos - 16):pos]
        w_raw = raw_ascii[pos:end]
        w_sp = predict_spans_v2(model, micro_lm, w_ctx, w_raw, dev, en_lex, ja_lex, quantized_numpy)
        keep_s = 0 if pos == 0 else SLIDING_MARGIN_V2
        keep_e = len(w_raw) if end == n else len(w_raw) - SLIDING_MARGIN_V2
        for s, e, c in w_sp:
            cs, ce = max(s, keep_s), min(e, keep_e)
            if ce > cs:
                spans_all.append((pos + cs, pos + ce, c))
        if end == n:
            break
        pos += SLIDING_STRIDE_V2
    return spans_all


def _safe_replace_file(tmp_path: str, target_path: str) -> None:
    try:
        os.replace(tmp_path, target_path)
    except OSError:
        if os.path.exists(target_path):
            os.remove(target_path)
        shutil.move(tmp_path, target_path)


def _select_stratified_parity_cases(cases, count: int):
    """Select parity samples round-robin across all G1–G8 buckets."""
    by_bucket: Dict[str, list] = {}
    for c in cases:
        by_bucket.setdefault(c.bucket, []).append(c)
    bucket_names = sorted(by_bucket.keys())
    selected = []
    round_idx = 0
    while len(selected) < count:
        added = False
        for bn in bucket_names:
            lst = by_bucket[bn]
            if round_idx < len(lst):
                selected.append(lst[round_idx])
                added = True
                if len(selected) >= count:
                    break
        if not added:
            break
        round_idx += 1
    return selected


def calibrate_temperature_v2(
    model: BoundaryV2Model,
    val_loader: DataLoader,
    dev: torch.device,
    amp_dt: Optional[torch.dtype],
) -> float:
    """Fit optimal Semi-Markov temperature `T` strictly on internal `val_loader`."""
    candidates = (0.5, 0.6, 0.7, 0.8, 0.9, 1.0, 1.1, 1.25, 1.4, 1.6, 1.8, 2.0, 2.5)
    non_block = (dev.type == "cuda")
    totals = {t: 0.0 for t in candidates}
    n_batches = 0
    model.eval()
    with torch.no_grad():
        for vb_cpu in val_loader:
            vb = _move_batch(vb_cpu, dev, non_block)
            max_l = int(vb["lengths"].max().item())
            if amp_dt is not None:
                with torch.amp.autocast(device_type=dev.type, dtype=amp_dt):
                    h = model.forward_cur_hidden(vb, max_l)
            else:
                h = model.forward_cur_hidden(vb, max_l)
            ss, tg, sb, eb = model.crf.score_tensors(h)
            denom = vb["lengths"].float().clamp(min=1.0)
            for t in candidates:
                inv_t = 1.0 / t
                log_z, _, _ = model.crf.forward_log_z(ss * inv_t, tg * inv_t, sb * inv_t, eb * inv_t, vb["lengths"])
                gold = model.crf.gold_path_score(ss * inv_t, tg * inv_t, sb * inv_t, eb * inv_t, vb["gold_s"], vb["gold_e"], vb["gold_c"], vb["gold_mask"])
                totals[t] += float(((log_z - gold) / denom).mean().item())
            n_batches += 1
    if n_batches == 0:
        return 1.0
    best_t = min(candidates, key=lambda t: totals[t])
    best_t = max(0.5, min(2.5, float(best_t)))
    print(f"[calib-v2] optimal_T={best_t:.2f} (val_nll={totals[best_t] / n_batches:.4f} vs T=1.0 val_nll={totals[1.0] / n_batches:.4f})", flush=True)
    return best_t


def main() -> None:
    ap = argparse.ArgumentParser(description="Train / calibrate / export SMBD v2 student model.")
    ap.add_argument("--corpus-dir", required=True)
    ap.add_argument("--lm-dir", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--preset", choices=tuple(PRESETS_V2.keys()), default="v2_pure_neural")
    ap.add_argument("--teacher-dir", default="")
    ap.add_argument("--feature-cache-dir", default="")
    ap.add_argument("--epochs", type=int, default=14)
    ap.add_argument("--batch-size", type=int, default=128)
    ap.add_argument("--lr", type=float, default=1.5e-3)
    ap.add_argument("--kd-alpha", type=float, default=0.4)
    ap.add_argument("--kd-gap-beta", type=float, default=0.3)
    ap.add_argument("--prefix-lambda", type=float, default=0.2)
    ap.add_argument("--qat-start-frac", type=float, default=0.78)
    ap.add_argument("--device", default="auto")
    ap.add_argument("--amp", choices=("bf16", "fp16", "none"), default="bf16")
    ap.add_argument("--max-train-samples", type=int, default=0)
    ap.add_argument("--max-val-samples", type=int, default=0)
    ap.add_argument("--num-workers", type=int, default=0)
    ap.add_argument("--export-parity-count", type=int, default=64)
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--require-epoch-boundary", action="store_true")
    ap.add_argument("--check-grads", action="store_true")
    ap.add_argument("--enforce-size-limit", action="store_true", default=True)
    ap.add_argument("--commit", default="")
    ap.add_argument("--seed", type=int, default=20270101)
    args = ap.parse_args()

    os.makedirs(args.out_dir, exist_ok=True)
    random.seed(args.seed)
    np.random.seed(args.seed)
    torch.manual_seed(args.seed)

    preset = PRESETS_V2[args.preset]
    dev = resolve_device(args.device)
    amp_dt = resolve_amp(args.amp, dev)
    print(f"[train-v2] preset={preset.name} dev={dev} amp={args.amp} (active={amp_dt}) aux={preset.use_aux_lexicon}", flush=True)

    micro_lm, _, aux_bytes, en_lex, ja_lex = load_lm_bundle(args.lm_dir)
    with open(os.path.join(args.lm_dir, "micro_lm_v2.bin"), "rb") as f:
        lm_bytes = f.read()
    with open(os.path.join(args.lm_dir, "canonical_v2.bin"), "rb") as f:
        canon_bytes = f.read()

    cache_root = args.feature_cache_dir or os.path.join(args.out_dir, "_cache")
    cache_dir = ensure_feature_cache_v2(
        corpus_dir=args.corpus_dir,
        lm_dir=args.lm_dir,
        cache_root=cache_root,
        preset=preset,
        max_train_samples=args.max_train_samples,
        max_val_samples=args.max_val_samples,
    )
    train_ds = SmbdV2CachedDataset(
        cache_dir, "train", is_train=True, use_aux_lexicon=preset.use_aux_lexicon,
        teacher_dir=args.teacher_dir, seed=args.seed,
    )
    val_ds = SmbdV2CachedDataset(
        cache_dir, "val", is_train=False, use_aux_lexicon=preset.use_aux_lexicon,
        seed=args.seed,
    )
    train_loader = DataLoader(train_ds, batch_size=args.batch_size, shuffle=True, collate_fn=collate_v2_batch, num_workers=args.num_workers, pin_memory=(dev.type == "cuda"))
    val_loader = DataLoader(val_ds, batch_size=args.batch_size, shuffle=False, collate_fn=collate_v2_batch, num_workers=args.num_workers, pin_memory=(dev.type == "cuda"))
    steps_per_ep = max(1, len(train_loader))

    model = BoundaryV2Model(preset).to(dev)
    print(f"[train-v2] params={model.count_parameters():,}", flush=True)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-2)
    total_steps = max(1, args.epochs * steps_per_ep)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=total_steps, eta_min=args.lr * 0.05)

    ckpt_path = os.path.join(args.out_dir, "checkpoint_latest.pt")
    best_path = os.path.join(args.out_dir, "checkpoint_best.pt")
    best_qat_path = os.path.join(args.out_dir, "checkpoint_best_qat.pt")
    start_epoch = 0
    global_step = 0
    best_val = float("inf")
    best_val_qat = float("inf")

    if args.resume and os.path.isfile(ckpt_path):
        ck = torch.load(ckpt_path, map_location="cpu", weights_only=False)
        ep_s = int(ck["epoch"])
        st_s = int(ck["step"])
        saved_epochs = ck.get("epochs")
        if args.require_epoch_boundary and (st_s != ep_s * steps_per_ep or ck.get("boundary") != "epoch_end"):
            raise RuntimeError(f"Checkpoint not on exact epoch boundary: ep={ep_s} step={st_s} expected={ep_s * steps_per_ep}")
        if saved_epochs is not None and int(saved_epochs) != args.epochs:
            if args.require_epoch_boundary:
                raise RuntimeError(
                    f"Resume epochs mismatch: checkpoint saved with epochs={saved_epochs}, requested epochs={args.epochs}"
                )
            print(
                f"[train-v2] WARN: checkpoint saved with epochs={saved_epochs}, requested epochs={args.epochs}; rebuilding CosineAnnealingLR for T_max={total_steps}",
                flush=True,
            )
            model.load_state_dict(ck["model"])
            opt.load_state_dict(ck["optimizer"])
            for pg in opt.param_groups:
                pg["initial_lr"] = args.lr
            sched = torch.optim.lr_scheduler.CosineAnnealingLR(
                opt, T_max=total_steps, eta_min=args.lr * 0.05, last_epoch=st_s,
            )
        else:
            model.load_state_dict(ck["model"])
            opt.load_state_dict(ck["optimizer"])
            sched.load_state_dict(ck["scheduler"])
        start_epoch = ep_s
        global_step = st_s
        best_val = float(ck.get("best_val", float("inf")))
        best_val_qat = float(ck.get("best_val_qat", float("inf")))
        print(f"[train-v2] Resumed from exact epoch={start_epoch} step={global_step}", flush=True)

    qat_start = max(0, int(math.floor(args.epochs * args.qat_start_frac)))
    grad_checked = False
    non_block = (dev.type == "cuda")

    for ep in range(start_epoch, args.epochs):
        train_ds.set_epoch(ep)
        qat_on = (ep >= qat_start)
        model.set_qat_enabled(qat_on)
        model.train()
        ep_loss = 0.0
        ep_steps = 0
        t0 = time.perf_counter()

        for batch_cpu in train_loader:
            batch = _move_batch(batch_cpu, dev, non_block)
            opt.zero_grad(set_to_none=True)
            loss = _compute_loss(model, batch, dev, amp_dt, args.kd_alpha, args.kd_gap_beta, args.prefix_lambda)
            loss.backward()
            if args.check_grads and not grad_checked:
                bad = [n for n, p in model.named_parameters() if p.requires_grad and p.grad is not None and not torch.isfinite(p.grad).all()]
                none_g = [n for n, p in model.named_parameters() if p.requires_grad and p.grad is None]
                zero_g = [n for n, p in model.named_parameters() if p.requires_grad and p.grad is not None and float(p.grad.abs().sum().item()) == 0.0]
                if bad:
                    raise RuntimeError(f"Non-finite grads: {bad}")
                if none_g:
                    raise RuntimeError(f"Missing grads: {none_g}")
                # Note: rel_bias / unused hash rows can be sparse, check total hash tables non-zero
                strict_zero = [n for n in zero_g if "char_emb" not in n and "ctx" not in n]
                if strict_zero:
                    raise RuntimeError(f"Unexpected zero grads: {strict_zero}")
                print(f"[grad-check-v2] PASS (finite non-zero grads, amp={amp_dt}, qat={qat_on}, sparse_zero={zero_g})", flush=True)
                grad_checked = True
            torch.nn.utils.clip_grad_norm_(model.parameters(), 5.0)
            opt.step()
            if getattr(sched, "last_epoch", 0) < total_steps:
                sched.step()
            ep_loss += float(loss.item())
            ep_steps += 1
            global_step += 1
            if ep_steps % 1000 == 0:
                dt = max(1e-6, time.perf_counter() - t0)
                sps = (ep_steps * args.batch_size) / dt
                print(
                    f"[ep {ep + 1:02d}/{args.epochs} step {ep_steps}/{steps_per_ep}] "
                    f"loss={ep_loss / ep_steps:.4f} lr={sched.get_last_lr()[0]:.2e} sps={sps:.0f}",
                    flush=True,
                )

        # Val NLL
        model.eval()
        v_tot = 0.0
        v_n = 0
        with torch.no_grad():
            for vb_cpu in val_loader:
                vb = _move_batch(vb_cpu, dev, non_block)
                vl = _compute_loss(model, vb, dev, amp_dt, 0.0, 0.0, 0.0)
                v_tot += float(vl.item())
                v_n += 1
        val_loss = v_tot / max(1, v_n)
        print(f"[ep {ep + 1:02d}/{args.epochs}] qat={int(qat_on)} train={ep_loss / max(1, ep_steps):.4f} val={val_loss:.4f} lr={sched.get_last_lr()[0]:.2e} t={time.perf_counter() - t0:.1f}s", flush=True)
        if not qat_on and val_loss < best_val:
            best_val = val_loss
            torch.save(model.state_dict(), best_path + ".tmp")
            _safe_replace_file(best_path + ".tmp", best_path)
        elif qat_on and val_loss < best_val_qat:
            best_val_qat = val_loss
            torch.save(model.state_dict(), best_qat_path + ".tmp")
            _safe_replace_file(best_qat_path + ".tmp", best_qat_path)
        torch.save({
            "model": model.state_dict(),
            "optimizer": opt.state_dict(),
            "scheduler": sched.state_dict(),
            "epoch": ep + 1,
            "epochs": args.epochs,
            "step": global_step,
            "best_val": best_val,
            "best_val_qat": best_val_qat,
            "boundary": "epoch_end",
            "steps_per_epoch": steps_per_ep,
        }, ckpt_path + ".tmp")
        _safe_replace_file(ckpt_path + ".tmp", ckpt_path)
        if dev.type == "cuda":
            torch.cuda.empty_cache()

    restore = best_qat_path if os.path.isfile(best_qat_path) else best_path
    if os.path.isfile(restore):
        model.load_state_dict(torch.load(restore, map_location=dev, weights_only=True))
    if dev.type == "cuda":
        torch.cuda.empty_cache()
    model.set_qat_enabled(False)
    model.eval()

    opt_temp = calibrate_temperature_v2(model, val_loader, dev, amp_dt)
    cases = build_eval_suite_v2()
    fp32_metrics = evaluate_v2_predictor(
        lambda ctx, raw: predict_spans_v2(model, micro_lm, ctx, raw, dev, en_lex, ja_lex, quantized_numpy=False),
        cases=cases,
    )
    int8_metrics = evaluate_v2_predictor(
        lambda ctx, raw: predict_spans_v2(model, micro_lm, ctx, raw, dev, en_lex, ja_lex, quantized_numpy=True),
        cases=cases,
    )

    out_smbd = os.path.join(args.out_dir, f"romaji_english_boundary_{preset.name}.smbd")
    smbd_bytes = export_smbd_v2(
        model=model,
        micro_lm_bytes=lm_bytes,
        canonical_bytes=canon_bytes,
        aux_louds_bytes=aux_bytes if preset.use_aux_lexicon else b"",
        out_path=out_smbd,
        temperature=opt_temp,
        enforce_size_limit=args.enforce_size_limit,
        metadata={"commit": args.commit, "temperature": opt_temp, "best_val": best_val if math.isfinite(best_val) else None, "best_val_qat": best_val_qat if math.isfinite(best_val_qat) else None},
    )

    parity_cases = _select_stratified_parity_cases(cases, args.export_parity_count)
    parity_pairs = [(c.left_ctx, c.raw_ascii) for c in parity_cases]
    write_parity_vectors_v2(
        model=model,
        micro_lm=micro_lm,
        samples=parity_pairs,
        out_path=os.path.join(args.out_dir, "parity_vectors_v2.bin"),
        en_lex=en_lex,
        ja_lex=ja_lex,
    )

    report = {
        "preset": preset.name,
        "commit": args.commit,
        "params": model.count_parameters(),
        "smbd_bytes": len(smbd_bytes),
        "temperature": opt_temp,
        "eval_fp32": fp32_metrics,
        "eval_int8": int8_metrics,
    }
    with open(os.path.join(args.out_dir, "eval_report_v2.json"), "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2, ensure_ascii=False)
    print(f"[done-v2] {preset.name} smbd={len(smbd_bytes):,}B INT8 core_F1={int8_metrics['overall_core']['span_f1']:.4f} flicker={int8_metrics['G5b_flicker']['flips_per_keystroke']:.3f}", flush=True)


if __name__ == "__main__":
    main()
