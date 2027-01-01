"""SMBD v1 trainer, ablation runner, temperature calibrator, and exporter.

Supports `--device auto|cuda|mps|cpu` and `--amp bf16|fp16|none`.
When `--amp bf16` on CUDA or MPS, runs forward under `torch.amp.autocast(device_type, dtype=torch.bfloat16)`
and explicitly runs CRF partition log-sum-exp in FP32 with autocast disabled.

Uses ONLY stdlib + numpy + torch (never imports datasets or sudachipy).
"""

from __future__ import annotations

import argparse
import glob
import json
import math
import os
import random
import time
from typing import Dict, List, Optional, Sequence, Tuple

import numpy as np
import torch
from torch.utils.data import DataLoader, Dataset

from .eval_gold import EN, RO, SYM, build_gold_eval_cases, evaluate_predictor
from .export_smbd import (
    _quantized_forward_from_model,
    _viterbi_np,
    build_rule_only_model_bytes,
    export_smbd,
    write_parity_vectors,
)
from .features import apply_span_lexicon_dropout, extract_sequence_and_features
from .lexicon_builder import SmbdLexicons
from .model import SmbdModel
from .romaji import analyze_romaji_ascii, is_strictly_romaji_parseable
from .spec import (
    EN_META_FREQ_MASK,
    EN_META_JA_LOAN,
    MAX_WINDOW_LEN,
    NUM_FEATURES,
    NUM_TAGS,
    PRESETS,
    TAG_B_EN,
    TAG_B_RO,
    TAG_B_SYM,
    TAG_I_EN,
    TAG_I_RO,
    TAG_I_SYM,
    spans_to_tags,
)


def resolve_device(requested: str) -> torch.device:
    if requested == "auto":
        if torch.cuda.is_available():
            return torch.device("cuda")
        if hasattr(torch.backends, "mps") and torch.backends.mps.is_available():
            return torch.device("mps")
        return torch.device("cpu")
    dev = torch.device(requested)
    if dev.type == "cuda" and not torch.cuda.is_available():
        raise RuntimeError("CUDA requested but not available")
    if dev.type == "mps" and not (hasattr(torch.backends, "mps") and torch.backends.mps.is_available()):
        raise RuntimeError("MPS requested but not available")
    return dev


def resolve_amp_dtype(amp: str, device: torch.device) -> Optional[torch.dtype]:
    if amp == "none":
        return None
    if amp == "bf16":
        if device.type in ("cuda", "mps"):
            return torch.bfloat16
        return None
    if amp == "fp16":
        if device.type == "cuda":
            return torch.float16
        return None
    raise ValueError(f"Unsupported --amp: {amp}")


# ---------------------------------------------------------------------------
# Ablation A: Rule + Lexicon-only baseline (zero NN)
# ---------------------------------------------------------------------------
def predict_rule_only(left_ctx: str, raw_ascii: str, lexicons: SmbdLexicons) -> List[int]:
    n = len(raw_ascii)
    if n == 0:
        return []
    lower = raw_ascii.lower()
    tags = [TAG_B_RO] * n
    lang = [RO] * n
    en_trie = lexicons.en_trie
    i = 0
    while i < n:
        ch = lower[i]
        if ch.isspace() or ch.isdigit() or ch in ",;:!?()[]{}<>\"":
            lang[i] = SYM
            i += 1
            continue
        # Greedy longest EN dictionary match excluding JA loanwords
        best_e = -1
        nid = 1
        for off in range(min(24, n - i)):
            c = lower[i + off]
            if not ("a" <= c <= "z" or c in "-'"):
                break
            nid = en_trie.find_child(nid, ord(c))
            if nid < 0:
                break
            meta = en_trie.lookup_meta(nid)
            if meta is not None and not (meta & EN_META_JA_LOAN):
                wlen = off + 1
                if wlen >= 3 or (wlen == 2 and not is_strictly_romaji_parseable(lower[i:i + 2])):
                    best_e = i + wlen
        if best_e > i:
            for k in range(i, best_e):
                lang[k] = EN
            i = best_e
            continue
        if ch in "lvqx":
            lang[i] = EN
        i += 1
    # Fix BIO tags
    out = []
    for pos in range(n):
        c = lang[pos]
        if pos == 0 or lang[pos - 1] != c:
            out.append(c * 2)
        else:
            out.append(c * 2 + 1)
    return out


# ---------------------------------------------------------------------------
# Dataset
# ---------------------------------------------------------------------------
def _load_jsonl_records(corpus_dir: str, split: str, max_samples: int = 0) -> List[Tuple[str, str, List[int]]]:
    shards = sorted(glob.glob(os.path.join(corpus_dir, split, "shard_*.jsonl")))
    if not shards:
        raise FileNotFoundError(f"No shards found under {os.path.join(corpus_dir, split)}")
    records: List[Tuple[str, str, List[int]]] = []
    for sp in shards:
        with open(sp, "r", encoding="utf-8") as f:
            for line in f:
                obj = json.loads(line)
                raw = obj["raw"]
                if not (1 <= len(raw) <= MAX_WINDOW_LEN):
                    continue
                ctx = obj["ctx"]
                segs = [(p, int(c)) for p, c in obj["segs"]]
                spans = []
                pos = 0
                for p, c in segs:
                    spans.append((pos, pos + len(p), c))
                    pos += len(p)
                if pos != len(raw):
                    continue
                tags = spans_to_tags(len(raw), spans)
                records.append((ctx, raw, tags))
                if max_samples > 0 and len(records) >= max_samples:
                    return records
    return records


class SmbdDataset(Dataset):
    def __init__(
        self,
        records: List[Tuple[str, str, List[int]]],
        lexicons: SmbdLexicons,
        use_lexicon: bool,
        is_train: bool,
        seed: int = 42,
        p_drop_en: float = 0.35,
        p_drop_ja: float = 0.25,
    ):
        self.records = records
        self.lexicons = lexicons
        self.use_lexicon = use_lexicon
        self.is_train = is_train
        self.base_seed = seed
        self.p_drop_en = p_drop_en
        self.p_drop_ja = p_drop_ja

    def __len__(self) -> int:
        return len(self.records)

    def __getitem__(self, idx: int) -> Tuple[np.ndarray, np.ndarray, int, np.ndarray]:
        ctx, raw, tags = self.records[idx]
        ids, feats, off = extract_sequence_and_features(
            ctx, raw, self.lexicons, use_lexicon_features=self.use_lexicon
        )
        if self.is_train and self.use_lexicon:
            rng = np.random.default_rng(self.base_seed + idx * 1000003 + random.randint(0, 999999))
            apply_span_lexicon_dropout(
                feats, off, tags, rng, p_drop_en=self.p_drop_en, p_drop_ja=self.p_drop_ja
            )
        return ids, feats, off, np.asarray(tags, dtype=np.int64)


def collate_batch(batch: List[Tuple[np.ndarray, np.ndarray, int, np.ndarray]]) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor, torch.Tensor, List[int]]:
    max_s = max(item[0].shape[0] for item in batch)
    max_l = max(item[3].shape[0] for item in batch)
    bsz = len(batch)
    ids_t = torch.zeros((bsz, max_s), dtype=torch.long)
    feats_t = torch.zeros((bsz, max_s, NUM_FEATURES), dtype=torch.float32)
    tags_t = torch.zeros((bsz, max_l), dtype=torch.long)
    mask_t = torch.zeros((bsz, max_l), dtype=torch.bool)
    offs: List[int] = []
    for i, (ids, feats, off, tags) in enumerate(batch):
        s = ids.shape[0]
        l = tags.shape[0]
        ids_t[i, :s] = torch.from_numpy(ids).long()
        feats_t[i, :s] = torch.from_numpy(feats)
        tags_t[i, :l] = torch.from_numpy(tags)
        mask_t[i, :l] = True
        offs.append(off)
    return ids_t, feats_t, tags_t, mask_t, offs


def slice_cur_emissions(em_full: torch.Tensor, offs: List[int], max_l: int) -> torch.Tensor:
    bsz, _, k = em_full.shape
    out = em_full.new_zeros((bsz, max_l, k))
    s_len = em_full.shape[1]
    for i, off in enumerate(offs):
        copy_l = min(max_l, s_len - off)
        if copy_l > 0:
            out[i, :copy_l] = em_full[i, off:off + copy_l]
    return out


# ---------------------------------------------------------------------------
# Prediction helper (handles sliding window L > MAX_WINDOW_LEN cleanly)
# ---------------------------------------------------------------------------
def predict_model_tags(
    model: SmbdModel,
    lexicons: SmbdLexicons,
    left_ctx: str,
    raw_ascii: str,
    device: torch.device,
    use_lexicon: bool,
    quantized_numpy: bool = False,
) -> List[int]:
    n = len(raw_ascii)
    if n == 0:
        return []
    if n <= MAX_WINDOW_LEN:
        ids, feats, off = extract_sequence_and_features(
            left_ctx, raw_ascii, lexicons, use_lexicon_features=use_lexicon
        )
        if quantized_numpy:
            em, _ = _quantized_forward_from_model(model, ids, feats)
            with torch.no_grad():
                s_t, e_t, tr_t = model.crf.effective_params()
            return _viterbi_np(
                em[off:off + n],
                s_t.detach().cpu().numpy(),
                e_t.detach().cpu().numpy(),
                tr_t.detach().cpu().numpy(),
            )
        with torch.no_grad():
            ids_t = torch.from_numpy(ids).long().unsqueeze(0).to(device)
            feats_t = torch.from_numpy(feats).unsqueeze(0).to(device)
            em = model.forward_emissions(ids_t, feats_t)[0, off:off + n]
            path, _ = model.crf.viterbi_decode(em)
            return path
    # Sliding window fallback (window=64, stride=48, discard 8-char edges except ends)
    stride = 48
    margin = 8
    em_accum = np.zeros((n, NUM_TAGS), dtype=np.float32)
    pos = 0
    while pos < n:
        end = min(n, pos + MAX_WINDOW_LEN)
        w_ctx = (left_ctx + raw_ascii[:pos])[-16:]
        w_raw = raw_ascii[pos:end]
        ids, feats, off = extract_sequence_and_features(w_ctx, w_raw, lexicons, use_lexicon_features=use_lexicon)
        if quantized_numpy:
            em_w, _ = _quantized_forward_from_model(model, ids, feats)
            em_w = em_w[off:off + len(w_raw)]
        else:
            with torch.no_grad():
                ids_t = torch.from_numpy(ids).long().unsqueeze(0).to(device)
                feats_t = torch.from_numpy(feats).unsqueeze(0).to(device)
                em_w = model.forward_emissions(ids_t, feats_t)[0, off:off + len(w_raw)].cpu().float().numpy()
        keep_s = 0 if pos == 0 else margin
        keep_e = len(w_raw) if end == n else len(w_raw) - margin
        em_accum[pos + keep_s:pos + keep_e] = em_w[keep_s:keep_e]
        if end == n:
            break
        pos += stride
    with torch.no_grad():
        s_t, e_t, tr_t = model.crf.effective_params()
    return _viterbi_np(
        em_accum,
        s_t.detach().cpu().numpy(),
        e_t.detach().cpu().numpy(),
        tr_t.detach().cpu().numpy(),
    )


@torch.no_grad()
def evaluate_val_loss_and_acc(
    model: SmbdModel,
    val_loader: DataLoader,
    device: torch.device,
    amp_dtype: Optional[torch.dtype],
) -> Tuple[float, float]:
    model.eval()
    total_loss = 0.0
    total_batches = 0
    correct = 0
    total = 0
    for ids_t, feats_t, tags_t, mask_t, offs in val_loader:
        ids_t = ids_t.to(device)
        feats_t = feats_t.to(device)
        tags_t = tags_t.to(device)
        mask_t = mask_t.to(device)
        if amp_dtype is not None:
            with torch.amp.autocast(device_type=device.type, dtype=amp_dtype):
                em_full = model.forward_emissions(ids_t, feats_t)
        else:
            em_full = model.forward_emissions(ids_t, feats_t)
        em_cur = slice_cur_emissions(em_full, offs, tags_t.shape[1])
        loss = model.crf.neg_log_likelihood(em_cur, tags_t, mask_t)
        total_loss += float(loss.item())
        total_batches += 1
        preds = em_cur.argmax(dim=-1)
        correct += int(((preds // 2) == (tags_t // 2)).logical_and(mask_t).sum().item())
        total += int(mask_t.sum().item())
    return total_loss / max(1, total_batches), correct / max(1, total)


def calibrate_temperature(
    model: SmbdModel,
    val_records: List[Tuple[str, str, List[int]]],
    lexicons: SmbdLexicons,
    device: torch.device,
    use_lexicon: bool,
) -> float:
    """Grid-search NLL temperature T strictly on internal val set ONLY."""
    sample = val_records[:min(len(val_records), 512)]
    if not sample:
        return 1.0
    model.eval()
    em_list = []
    tags_list = []
    with torch.no_grad():
        for ctx, raw, tags in sample:
            ids, feats, off = extract_sequence_and_features(ctx, raw, lexicons, use_lexicon_features=use_lexicon)
            ids_t = torch.from_numpy(ids).long().unsqueeze(0).to(device)
            feats_t = torch.from_numpy(feats).unsqueeze(0).to(device)
            em = model.forward_emissions(ids_t, feats_t)[0, off:off + len(raw)].float().cpu()
            em_list.append(em)
            tags_list.append(torch.tensor(tags, dtype=torch.long))
    best_t = 1.0
    best_nll = float("inf")
    for cand_t in (0.5, 0.7, 0.85, 1.0, 1.2, 1.5, 1.8, 2.2, 2.8, 3.5):
        tot = 0.0
        for em, tg in zip(em_list, tags_list):
            lp = torch.log_softmax(em / cand_t, dim=-1)
            tot -= float(lp[torch.arange(len(tg)), tg].mean().item())
        avg = tot / len(em_list)
        if avg < best_nll:
            best_nll = avg
            best_t = cand_t
    print(f"[calib] Fitted temperature T={best_t:.2f} (val char NLL={best_nll:.4f})", flush=True)
    return best_t


def _save_checkpoint(
    path: str,
    model: SmbdModel,
    opt: torch.optim.Optimizer,
    sched: torch.optim.lr_scheduler.LRScheduler,
    epoch: int,
    step: int,
    best_val: float,
    best_val_qat: float = float("inf"),
) -> None:
    tmp = path + ".tmp"
    torch.save({
        "model": model.state_dict(),
        "optimizer": opt.state_dict(),
        "scheduler": sched.state_dict(),
        "epoch": epoch,
        "step": step,
        "best_val": best_val,
        "best_val_qat": best_val_qat,
    }, tmp)
    os.replace(tmp, path)


def main() -> None:
    ap = argparse.ArgumentParser(description="Train / ablate / calibrate / export SMBD v1.")
    ap.add_argument("--corpus-dir", required=True)
    ap.add_argument("--lexicon-path", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--preset", choices=tuple(PRESETS.keys()), default="smbd_tiny")
    ap.add_argument("--ablation", choices=("full", "no_lexicon", "rule_only"), default="full")
    ap.add_argument("--epochs", type=int, default=12)
    ap.add_argument("--batch-size", type=int, default=256)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--device", default="auto")
    ap.add_argument("--amp", choices=("bf16", "fp16", "none"), default="bf16")
    ap.add_argument("--qat-start-frac", type=float, default=0.80)
    ap.add_argument("--save-every-steps", type=int, default=5000)
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--re-export-only", action="store_true", help="Skip training and re-export from best checkpoint.")
    ap.add_argument("--commit", default="", help="Optional git commit hash recorded in eval_report.json.")
    ap.add_argument("--max-train-samples", type=int, default=0)
    ap.add_argument("--max-val-samples", type=int, default=0)
    ap.add_argument("--num-workers", type=int, default=0)
    ap.add_argument("--export-parity-count", type=int, default=200)
    ap.add_argument("--seed", type=int, default=20261231)
    ap.add_argument("--check-grads", action="store_true", help="Assert non-zero finite grads on trainable params.")
    args = ap.parse_args()

    os.makedirs(args.out_dir, exist_ok=True)
    random.seed(args.seed)
    np.random.seed(args.seed)
    torch.manual_seed(args.seed)

    lexicons = SmbdLexicons.from_container(args.lexicon_path)

    # Ablation A: Rule + Lexicon-only (zero NN)
    if args.ablation == "rule_only":
        gold_cases = build_gold_eval_cases()
        metrics = evaluate_predictor(
            lambda ctx, raw: predict_rule_only(ctx, raw, lexicons),
            cases=gold_cases,
        )
        smbd_bytes = build_rule_only_model_bytes(lexicons, {"ablation": "rule_only"})
        out_smbd = os.path.join(args.out_dir, "meltype_boundary_v1.smbd")
        with open(out_smbd, "wb") as f:
            f.write(smbd_bytes)
        report = {
            "ablation": "rule_only",
            "preset": "rule_only",
            "commit": args.commit,
            "smbd_bytes": len(smbd_bytes),
            "gold_eval": metrics,
        }
        with open(os.path.join(args.out_dir, "eval_report.json"), "w", encoding="utf-8") as f:
            json.dump(report, f, indent=2, ensure_ascii=False)
        print(f"[rule_only] overall span_f1={metrics['overall']['span_f1']:.4f}, G1_false_en={metrics['G1_pure_ro']['false_en_rate']:.4f}, G3_f1={metrics['G3_mixed']['span_f1']:.4f}", flush=True)
        return

    device = resolve_device(args.device)
    amp_dtype = resolve_amp_dtype(args.amp, device)
    use_lexicon = (args.ablation == "full")
    preset = PRESETS[args.preset]
    print(f"[train] preset={preset.name} ablation={args.ablation} device={device} amp={args.amp} (active_dtype={amp_dtype}) use_lex={use_lexicon}", flush=True)

    ckpt_path = os.path.join(args.out_dir, "checkpoint_latest.pt")
    best_path = os.path.join(args.out_dir, "checkpoint_best.pt")
    best_qat_path = os.path.join(args.out_dir, "checkpoint_best_qat.pt")
    start_epoch = 0
    global_step = 0
    best_val = float("inf")
    best_val_qat = float("inf")

    need_train = not args.re_export_only
    preloaded_ck = None
    if need_train and args.resume and os.path.isfile(ckpt_path):
        preloaded_ck = torch.load(ckpt_path, map_location=device, weights_only=False)
        start_epoch = int(preloaded_ck["epoch"])
        global_step = int(preloaded_ck["step"])
        best_val = float(preloaded_ck["best_val"])
        best_val_qat = float(preloaded_ck.get("best_val_qat", float("inf")))
        if start_epoch >= args.epochs:
            print(f"[train] Already completed {start_epoch}/{args.epochs} epochs; proceeding directly to eval/export.", flush=True)
            need_train = False

    val_records = _load_jsonl_records(args.corpus_dir, "val", args.max_val_samples)
    model = SmbdModel(preset=preset, use_lexicon=use_lexicon).to(device)
    print(f"[train] Model params: {model.count_parameters():,}", flush=True)

    if need_train:
        train_records = _load_jsonl_records(args.corpus_dir, "train", args.max_train_samples)
        print(f"[train] Loaded train={len(train_records):,}, val={len(val_records):,}", flush=True)

        train_ds = SmbdDataset(train_records, lexicons, use_lexicon=use_lexicon, is_train=True, seed=args.seed)
        val_ds = SmbdDataset(val_records, lexicons, use_lexicon=use_lexicon, is_train=False, seed=args.seed)
        train_loader = DataLoader(
            train_ds, batch_size=args.batch_size, shuffle=True,
            collate_fn=collate_batch, num_workers=args.num_workers, drop_last=False,
        )
        val_loader = DataLoader(
            val_ds, batch_size=args.batch_size, shuffle=False,
            collate_fn=collate_batch, num_workers=args.num_workers, drop_last=False,
        )

        opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-2)
        total_steps = max(1, args.epochs * len(train_loader))
        sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=total_steps, eta_min=args.lr * 0.05)

        if preloaded_ck is not None:
            model.load_state_dict(preloaded_ck["model"])
            opt.load_state_dict(preloaded_ck["optimizer"])
            if "scheduler" in preloaded_ck:
                sched.load_state_dict(preloaded_ck["scheduler"])
            print(f"[train] Resumed from epoch={start_epoch} step={global_step} best_val={best_val:.4f} best_val_qat={best_val_qat:.4f}", flush=True)

        qat_start_epoch = max(0, int(math.floor(args.epochs * args.qat_start_frac)))
        grad_checked = False
        t0 = time.time()

        for epoch in range(start_epoch, args.epochs):
            qat_on = (epoch >= qat_start_epoch)
            model.set_qat_enabled(qat_on)
            model.train()
            ep_loss = 0.0
            ep_steps = 0
            for ids_t, feats_t, tags_t, mask_t, offs in train_loader:
                ids_t = ids_t.to(device)
                feats_t = feats_t.to(device)
                tags_t = tags_t.to(device)
                mask_t = mask_t.to(device)

                opt.zero_grad(set_to_none=True)
                if amp_dtype is not None:
                    with torch.amp.autocast(device_type=device.type, dtype=amp_dtype):
                        em_full = model.forward_emissions(ids_t, feats_t)
                else:
                    em_full = model.forward_emissions(ids_t, feats_t)
                em_cur = slice_cur_emissions(em_full, offs, tags_t.shape[1])
                loss = model.crf.neg_log_likelihood(em_cur, tags_t, mask_t)
                loss.backward()

                if args.check_grads and not grad_checked:
                    zero_grads = []
                    bad_grads = []
                    for name, p in model.named_parameters():
                        if not p.requires_grad:
                            continue
                        if p.grad is None:
                            zero_grads.append(name + ":None")
                        elif not torch.isfinite(p.grad).all():
                            bad_grads.append(name)
                        elif float(p.grad.abs().sum().item()) == 0.0:
                            zero_grads.append(name + ":0")
                    if bad_grads:
                        raise RuntimeError(f"Non-finite gradients detected: {bad_grads}")
                    if zero_grads:
                        raise RuntimeError(f"Zero/missing gradients detected: {zero_grads}")
                    print(f"[grad-check] PASS: all {sum(1 for p in model.parameters() if p.requires_grad)} trainable tensors have finite non-zero gradients (amp={amp_dtype}, qat={qat_on})", flush=True)
                    grad_checked = True

                torch.nn.utils.clip_grad_norm_(model.parameters(), 5.0)
                opt.step()
                sched.step()
                ep_loss += float(loss.item())
                ep_steps += 1
                global_step += 1

                if args.save_every_steps > 0 and global_step % args.save_every_steps == 0:
                    _save_checkpoint(ckpt_path, model, opt, sched, epoch, global_step, best_val, best_val_qat)

            val_loss, val_acc = evaluate_val_loss_and_acc(model, val_loader, device, amp_dtype)
            elapsed = time.time() - t0
            print(
                f"[epoch {epoch + 1:02d}/{args.epochs}] qat={int(qat_on)} "
                f"train_loss={ep_loss / max(1, ep_steps):.4f} val_loss={val_loss:.4f} "
                f"val_char_acc={val_acc:.4f} lr={sched.get_last_lr()[0]:.2e} t={elapsed:.1f}s",
                flush=True,
            )
            if not qat_on:
                if val_loss < best_val:
                    best_val = val_loss
                    torch.save(model.state_dict(), best_path)
            else:
                if val_loss < best_val_qat:
                    best_val_qat = val_loss
                    torch.save(model.state_dict(), best_qat_path)
            _save_checkpoint(ckpt_path, model, opt, sched, epoch + 1, global_step, best_val, best_val_qat)
    else:
        print(f"[train] Loaded val={len(val_records):,} (skipping train loop)", flush=True)

    # Restore best QAT checkpoint if present (so QAT fine-tuning is never discarded!), else FP32 best
    restore_path = best_qat_path if os.path.isfile(best_qat_path) else best_path
    if os.path.isfile(restore_path):
        print(f"[restore] Loading best weights from {os.path.basename(restore_path)}", flush=True)
        model.load_state_dict(torch.load(restore_path, map_location=device, weights_only=True))
    elif args.re_export_only:
        raise FileNotFoundError(f"Neither {best_qat_path} nor {best_path} exists for --re-export-only")
    model.set_qat_enabled(False)
    model.eval()

    temp = calibrate_temperature(model, val_records, lexicons, device, use_lexicon=use_lexicon)

    # Evaluate FP32 & quantized INT8 on sealed Gold Eval Suite
    gold_cases = build_gold_eval_cases()
    gold_fp32 = evaluate_predictor(
        lambda ctx, raw: predict_model_tags(model, lexicons, ctx, raw, device, use_lexicon, quantized_numpy=False),
        cases=gold_cases,
    )
    gold_int8 = evaluate_predictor(
        lambda ctx, raw: predict_model_tags(model, lexicons, ctx, raw, device, use_lexicon, quantized_numpy=True),
        cases=gold_cases,
    )

    out_smbd = os.path.join(args.out_dir, "meltype_boundary_v1.smbd")
    best_val_qat_out = best_val_qat if math.isfinite(best_val_qat) else None
    best_val_out = best_val if math.isfinite(best_val) else None
    smbd_bytes = export_smbd(
        model=model,
        lexicons=lexicons,
        out_path=out_smbd,
        temperature=temp,
        use_lexicon=use_lexicon,
        qat_int8=True,
        metadata={
            "ablation": args.ablation,
            "commit": args.commit,
            "best_val_loss": best_val_out,
            "best_val_qat_loss": best_val_qat_out,
            "restored_checkpoint": os.path.basename(restore_path) if os.path.isfile(restore_path) else "",
        },
    )

    # Export parity vectors (mix of gold cases + val records)
    parity_pairs: List[Tuple[str, str]] = [(c.left_ctx, c.raw_ascii) for c in gold_cases[:args.export_parity_count]]
    if len(parity_pairs) < args.export_parity_count:
        for ctx, raw, _ in val_records:
            if len(parity_pairs) >= args.export_parity_count:
                break
            parity_pairs.append((ctx, raw))
    write_parity_vectors(
        model=model,
        lexicons=lexicons,
        samples=parity_pairs,
        out_path=os.path.join(args.out_dir, "parity_vectors.bin"),
        use_lexicon=use_lexicon,
    )

    report = {
        "ablation": args.ablation,
        "preset": preset.name,
        "commit": args.commit,
        "params": model.count_parameters(),
        "smbd_bytes": len(smbd_bytes),
        "best_val_loss": best_val_out,
        "best_val_qat_loss": best_val_qat_out,
        "restored_checkpoint": os.path.basename(restore_path) if os.path.isfile(restore_path) else "",
        "temperature": temp,
        "gold_eval_fp32": gold_fp32,
        "gold_eval_int8": gold_int8,
    }
    with open(os.path.join(args.out_dir, "eval_report.json"), "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2, ensure_ascii=False)
    print(
        f"[done] {preset.name}/{args.ablation} smbd={len(smbd_bytes):,}B "
        f"INT8 overall_f1={gold_int8['overall']['span_f1']:.4f} "
        f"G1_false_en={gold_int8['G1_pure_ro']['false_en_rate']:.4f} "
        f"G2_exact={gold_int8['G2_pure_en']['exact_match']:.4f} "
        f"G3_f1={gold_int8['G3_mixed']['span_f1']:.4f} "
        f"G4_pair={gold_int8['G4_pairwise']['both_correct_rate']:.4f} "
        f"G5_f1={gold_int8['G5_typo_mixed']['span_f1']:.4f}",
        flush=True,
    )


if __name__ == "__main__":
    main()
