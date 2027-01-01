"""Byte-level Teacher (`google/byt5-base` / `google/byt5-small`, Apache-2.0) + Semi-Markov Span CRF.

Natural concatenation WITHOUT synthetic separator tokens so pretrained multilingual knowledge
(urban names, brands, inflections, JP morphology) transfers cleanly.
Slices exact UTF-8 byte offsets of `raw_ascii` (every ASCII char = 1 exact byte token!).

Uses lazy `transformers` import ONLY when loading a HuggingFace ByT5 checkpoint.
Supports `--smoke-tiny-encoder` for offline clean-venv E2E verification.
"""

from __future__ import annotations

import argparse
import math
import os
import shutil
import time
from typing import List, Sequence, Tuple

import numpy as np
import torch
import torch.nn as nn

from .feature_cache import iter_jsonl_records_v2, load_jsonl_records_v2
from .model import NeuralSemiMarkovSpanCRF
from .spec import MAX_CTX_LEN, NUM_CLASSES, sha256_file, write_manifest


def _safe_replace_file(tmp_path: str, target_path: str) -> None:
    try:
        os.replace(tmp_path, target_path)
    except OSError:
        if os.path.exists(target_path):
            os.remove(target_path)
        shutil.move(tmp_path, target_path)


def _safe_replace_dir(staging_dir: str, target_dir: str) -> None:
    if os.path.exists(target_dir):
        shutil.rmtree(target_dir)
    try:
        os.replace(staging_dir, target_dir)
    except OSError:
        shutil.move(staging_dir, target_dir)


class _TinyByteEncoder(nn.Module):
    """Offline tiny byte-level Transformer encoder strictly for smoke/unit E2E tests."""

    def __init__(self, d_model: int = 64, num_layers: int = 2, nhead: int = 4):
        super().__init__()
        self.d_model = d_model
        self.emb = nn.Embedding(260, d_model, padding_idx=0)
        enc_layer = nn.TransformerEncoderLayer(
            d_model=d_model, nhead=nhead, dim_feedforward=d_model * 2,
            dropout=0.0, activation="gelu", batch_first=True,
        )
        self.enc = nn.TransformerEncoder(enc_layer, num_layers=num_layers, enable_nested_tensor=False)

    def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor) -> torch.Tensor:
        x = self.emb(input_ids)
        return self.enc(x, src_key_padding_mask=(attention_mask == 0))


def encode_byt5_pair(left_ctx: str, raw_ascii: str) -> Tuple[List[int], List[int], int]:
    """Encode natural `left_ctx_utf8 + raw_ascii` into ByT5 byte IDs (+3 offset).

    Returns:
      input_ids: byte_id = raw_utf8_byte + 3 (ByT5 convention: 0=pad, 1=eos, 2=unk)
      is_cur_buf: 0 for left_ctx bytes, 1 for raw_ascii bytes
      raw_start: byte offset where raw_ascii starts (len == len(raw_ascii) strictly!)
    """
    ctx_clip = left_ctx[-MAX_CTX_LEN:] if len(left_ctx) > MAX_CTX_LEN else left_ctx
    ctx_b = ctx_clip.encode("utf-8")
    raw_b = raw_ascii.encode("ascii")
    ids = [b + 3 for b in ctx_b] + [b + 3 for b in raw_b] + [1]  # append EOS
    is_cur = [0] * len(ctx_b) + [1] * len(raw_b) + [0]
    return ids, is_cur, len(ctx_b)


class ByT5BoundaryTeacher(nn.Module):
    def __init__(
        self,
        model_name: str = "google/byt5-base",
        d_span: int = 32,
        smoke_tiny: bool = False,
    ):
        super().__init__()
        self.model_name = model_name
        self.smoke_tiny = smoke_tiny
        if smoke_tiny:
            self.encoder = _TinyByteEncoder(d_model=64, num_layers=2, nhead=4)
            d_enc = 64
        else:
            from transformers import T5EncoderModel  # type: ignore  # lazy import
            self.encoder = T5EncoderModel.from_pretrained(model_name)
            if hasattr(self.encoder, "gradient_checkpointing_enable"):
                self.encoder.gradient_checkpointing_enable()
            d_enc = int(self.encoder.config.d_model)

        self.cur_buf_emb = nn.Embedding(2, d_enc)
        self.char_conv = nn.Sequential(
            nn.Conv1d(d_enc, d_enc, kernel_size=3, padding=1),
            nn.GELU(),
            nn.Conv1d(d_enc, d_enc, kernel_size=3, padding=1),
            nn.GELU(),
        )
        self.norm = nn.LayerNorm(d_enc, eps=1e-5)
        self.crf = NeuralSemiMarkovSpanCRF(d_model=d_enc, d_span=d_span, num_classes=NUM_CLASSES, max_len_bucket=32)

    def encode_cur_hidden(
        self,
        input_ids: torch.Tensor,      # [B, S]
        attention_mask: torch.Tensor, # [B, S]
        is_cur_buf: torch.Tensor,     # [B, S] 0/1
        raw_starts: torch.Tensor,     # [B]
        max_l: int,
    ) -> torch.Tensor:
        if self.smoke_tiny:
            h = self.encoder(input_ids, attention_mask)
        else:
            out = self.encoder(input_ids=input_ids, attention_mask=attention_mask)
            h = out.last_hidden_state
        h = h + self.cur_buf_emb(is_cur_buf)
        bsz, s_len, d = h.shape
        pos = raw_starts.unsqueeze(1) + torch.arange(max_l, device=h.device).unsqueeze(0)
        valid = pos < s_len
        idx = pos.clamp(max=s_len - 1).unsqueeze(-1).expand(bsz, max_l, d)
        h_raw = h.gather(1, idx) * valid.unsqueeze(-1).to(h.dtype)
        h_raw = h_raw + self.char_conv(h_raw.transpose(1, 2)).transpose(1, 2)
        return self.norm(h_raw)


def _collate_teacher(records: Sequence[Tuple[str, str, List[Tuple[int, int, int]]]]) -> dict:
    enc = [encode_byt5_pair(ctx, raw) for ctx, raw, _ in records]
    bsz = len(records)
    max_s = max(len(x[0]) for x in enc)
    max_l = max(len(raw) for _, raw, _ in records)
    max_m = max(len(sp) for _, _, sp in records)

    ids = np.zeros((bsz, max_s), dtype=np.int64)
    mask = np.zeros((bsz, max_s), dtype=np.int64)
    is_cur = np.zeros((bsz, max_s), dtype=np.int64)
    starts = np.zeros(bsz, dtype=np.int64)
    lengths = np.zeros(bsz, dtype=np.int64)
    gold_s = np.zeros((bsz, max_m), dtype=np.int64)
    gold_e = np.zeros((bsz, max_m), dtype=np.int64)
    gold_c = np.zeros((bsz, max_m), dtype=np.int64)
    gold_mask = np.zeros((bsz, max_m), dtype=np.bool_)

    for i, ((eids, ecur, rs), (_, raw, spans)) in enumerate(zip(enc, records)):
        s = len(eids)
        ids[i, :s] = eids
        mask[i, :s] = 1
        is_cur[i, :s] = ecur
        starts[i] = rs
        lengths[i] = len(raw)
        for m_i, (ss, ee, cc) in enumerate(spans):
            gold_s[i, m_i] = ss
            gold_e[i, m_i] = ee - 1
            gold_c[i, m_i] = cc
            gold_mask[i, m_i] = True

    return {
        "input_ids": torch.from_numpy(ids),
        "attention_mask": torch.from_numpy(mask),
        "is_cur_buf": torch.from_numpy(is_cur),
        "raw_starts": torch.from_numpy(starts),
        "lengths": torch.from_numpy(lengths),
        "gold_s": torch.from_numpy(gold_s),
        "gold_e": torch.from_numpy(gold_e),
        "gold_c": torch.from_numpy(gold_c),
        "gold_mask": torch.from_numpy(gold_mask),
    }


def _eval_teacher_val(
    model: ByT5BoundaryTeacher,
    val_recs: Sequence[Tuple[str, str, List[Tuple[int, int, int]]]],
    batch_size: int,
    dev: torch.device,
    amp_dt,
) -> float:
    if not val_recs:
        return float("nan")
    model.eval()
    tot = 0.0
    steps = 0
    with torch.no_grad():
        for off in range(0, len(val_recs), batch_size):
            b = _collate_teacher(val_recs[off:off + batch_size])
            max_l = int(b["lengths"].max().item())
            for k in list(b.keys()):
                b[k] = b[k].to(dev)
            if amp_dt is not None:
                with torch.amp.autocast(device_type=dev.type, dtype=amp_dt):
                    h = model.encode_cur_hidden(b["input_ids"], b["attention_mask"], b["is_cur_buf"], b["raw_starts"], max_l)
            else:
                h = model.encode_cur_hidden(b["input_ids"], b["attention_mask"], b["is_cur_buf"], b["raw_starts"], max_l)
            ss, tg, sb, eb = model.crf.score_tensors(h)
            log_z, _, _ = model.crf.forward_log_z(ss, tg, sb, eb, b["lengths"])
            gold = model.crf.gold_path_score(ss, tg, sb, eb, b["gold_s"], b["gold_e"], b["gold_c"], b["gold_mask"])
            tot += float(((log_z - gold) / b["lengths"].float().clamp(min=1.0)).mean().item())
            steps += 1
    return tot / max(1, steps)


def main() -> None:
    ap = argparse.ArgumentParser(description="Train ByT5 Semi-Markov Teacher & cache FP16 soft marginals.")
    ap.add_argument("--corpus-dir", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--model-name", default="google/byt5-base")
    ap.add_argument("--smoke-tiny-encoder", action="store_true")
    ap.add_argument("--epochs", type=int, default=3)
    ap.add_argument("--batch-size", type=int, default=64)
    ap.add_argument("--grad-accum", type=int, default=1)
    ap.add_argument("--cache-batch-size", type=int, default=128)
    ap.add_argument("--cache-local-tmp-dir", default="")
    ap.add_argument("--lr", type=float, default=5e-5, help="Learning rate for pretrained encoder")
    ap.add_argument("--lr-head", type=float, default=3e-4, help="Learning rate for CRF/conv head")
    ap.add_argument("--max-train-samples", type=int, default=1000000)
    ap.add_argument("--max-cache-samples", type=int, default=0, help="0 = cache all train samples")
    ap.add_argument("--device", default="auto")
    ap.add_argument("--amp", choices=("bf16", "fp16", "none"), default="bf16")
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--skip-cache", action="store_true")
    ap.add_argument("--seed", type=int, default=20270101)
    args = ap.parse_args()

    os.makedirs(args.out_dir, exist_ok=True)
    torch.manual_seed(args.seed)
    np.random.seed(args.seed)
    if args.device == "auto":
        if torch.cuda.is_available():
            dev = torch.device("cuda")
        elif hasattr(torch.backends, "mps") and torch.backends.mps.is_available():
            dev = torch.device("mps")
        else:
            dev = torch.device("cpu")
    else:
        dev = torch.device(args.device)
    amp_dt = torch.bfloat16 if (args.amp == "bf16" and dev.type in ("cuda", "mps")) else (
        torch.float16 if (args.amp == "fp16" and dev.type == "cuda") else None
    )
    grad_accum = max(1, int(args.grad_accum))

    model = ByT5BoundaryTeacher(args.model_name, smoke_tiny=args.smoke_tiny_encoder).to(dev)
    train_recs = load_jsonl_records_v2(args.corpus_dir, "train", args.max_train_samples)
    val_recs = load_jsonl_records_v2(args.corpus_dir, "val", 4096)

    enc_params = list(model.encoder.parameters())
    enc_ids = {id(p) for p in enc_params}
    head_params = [p for p in model.parameters() if id(p) not in enc_ids]
    opt = torch.optim.AdamW(
        [
            {"params": enc_params, "lr": args.lr, "weight_decay": 1e-2},
            {"params": head_params, "lr": args.lr_head, "weight_decay": 1e-2},
        ]
    )

    micro_per_ep = max(1, math.ceil(len(train_recs) / max(1, args.batch_size)))
    opt_per_ep = max(1, math.ceil(micro_per_ep / grad_accum))
    total_opt_steps = max(1, args.epochs * opt_per_ep)
    warmup_steps = max(1, int(round(total_opt_steps * 0.05)))

    def _lr_lambda(step: int) -> float:
        if step < warmup_steps:
            return float(step + 1) / float(warmup_steps)
        prog = float(step - warmup_steps) / float(max(1, total_opt_steps - warmup_steps))
        prog = min(1.0, max(0.0, prog))
        return 0.05 + 0.95 * 0.5 * (1.0 + math.cos(math.pi * prog))

    sched = torch.optim.lr_scheduler.LambdaLR(opt, lr_lambda=_lr_lambda)

    best_p = os.path.join(args.out_dir, "teacher_best.pt")
    latest_p = os.path.join(args.out_dir, "teacher_ckpt_latest.pt")
    start_epoch = 0
    best_val = float("inf")
    global_opt_step = 0

    if args.resume and os.path.isfile(latest_p):
        ck = torch.load(latest_p, map_location="cpu", weights_only=False)
        model.load_state_dict(ck["model"])
        opt.load_state_dict(ck["optimizer"])
        sched.load_state_dict(ck["scheduler"])
        start_epoch = int(ck["epoch"])
        best_val = float(ck.get("best_val", float("inf")))
        global_opt_step = int(ck.get("global_opt_step", start_epoch * opt_per_ep))
        print(
            f"[teacher] Resumed from epoch={start_epoch}/{args.epochs} opt_step={global_opt_step} best_val={best_val:.4f}",
            flush=True,
        )

    print(
        f"[teacher] model={args.model_name} smoke={args.smoke_tiny_encoder} dev={dev} amp={amp_dt} "
        f"train={len(train_recs):,} val={len(val_recs):,} bs={args.batch_size} accum={grad_accum} "
        f"lr_enc={args.lr:.2e} lr_head={args.lr_head:.2e} total_opt_steps={total_opt_steps}",
        flush=True,
    )

    for ep in range(start_epoch, args.epochs):
        model.train()
        perm = np.random.permutation(len(train_recs))
        tot_loss = 0.0
        micro_steps = 0
        t0 = time.perf_counter()
        opt.zero_grad(set_to_none=True)
        n_micro_total = max(1, math.ceil(len(perm) / args.batch_size))

        for m_idx in range(n_micro_total):
            off = m_idx * args.batch_size
            batch_recs = [train_recs[int(i)] for i in perm[off:off + args.batch_size]]
            b = _collate_teacher(batch_recs)
            max_l = int(b["lengths"].max().item())
            for k in list(b.keys()):
                b[k] = b[k].to(dev)

            win_start = (m_idx // grad_accum) * grad_accum
            win_end = min(n_micro_total, win_start + grad_accum)
            denom = float(max(1, win_end - win_start))

            if amp_dt is not None:
                with torch.amp.autocast(device_type=dev.type, dtype=amp_dt):
                    h = model.encode_cur_hidden(b["input_ids"], b["attention_mask"], b["is_cur_buf"], b["raw_starts"], max_l)
            else:
                h = model.encode_cur_hidden(b["input_ids"], b["attention_mask"], b["is_cur_buf"], b["raw_starts"], max_l)
            ss, tg, sb, eb = model.crf.score_tensors(h)
            log_z, _, _ = model.crf.forward_log_z(ss, tg, sb, eb, b["lengths"])
            gold = model.crf.gold_path_score(ss, tg, sb, eb, b["gold_s"], b["gold_e"], b["gold_c"], b["gold_mask"])
            raw_loss = ((log_z - gold) / b["lengths"].float().clamp(min=1.0)).mean()
            (raw_loss / denom).backward()

            tot_loss += float(raw_loss.item())
            micro_steps += 1

            is_step_boundary = (m_idx + 1 == win_end)
            if is_step_boundary:
                torch.nn.utils.clip_grad_norm_(model.parameters(), 2.0)
                opt.step()
                sched.step()
                opt.zero_grad(set_to_none=True)
                global_opt_step += 1
                if global_opt_step % 500 == 0:
                    elapsed = max(1e-6, time.perf_counter() - t0)
                    lrs = sched.get_last_lr()
                    print(
                        f"[teacher ep {ep + 1:02d}/{args.epochs} step {global_opt_step}/{total_opt_steps}] "
                        f"loss={tot_loss / max(1, micro_steps):.4f} lr_enc={lrs[0]:.2e} lr_head={lrs[1]:.2e} "
                        f"t={elapsed:.1f}s",
                        flush=True,
                    )

        val_nll = _eval_teacher_val(model, val_recs, max(1, args.cache_batch_size), dev, amp_dt)
        train_nll = tot_loss / max(1, micro_steps)
        score = val_nll if math.isfinite(val_nll) else train_nll
        lrs = sched.get_last_lr()
        print(
            f"[teacher] ep {ep + 1}/{args.epochs} train={train_nll:.4f} val={val_nll:.4f} "
            f"lr_enc={lrs[0]:.2e} lr_head={lrs[1]:.2e} t={time.perf_counter() - t0:.1f}s",
            flush=True,
        )
        if score < best_val:
            best_val = score
            torch.save(model.state_dict(), best_p + ".tmp")
            _safe_replace_file(best_p + ".tmp", best_p)
        torch.save(
            {
                "model": model.state_dict(),
                "optimizer": opt.state_dict(),
                "scheduler": sched.state_dict(),
                "epoch": ep + 1,
                "epochs": args.epochs,
                "best_val": best_val,
                "global_opt_step": global_opt_step,
            },
            latest_p + ".tmp",
        )
        _safe_replace_file(latest_p + ".tmp", latest_p)

    if os.path.isfile(best_p):
        model.load_state_dict(torch.load(best_p, map_location=dev, weights_only=True))
    if dev.type == "cuda":
        torch.cuda.empty_cache()

    if not args.skip_cache:
        soft_dir = os.path.join(args.out_dir, "train_soft_targets")
        if args.cache_local_tmp_dir:
            os.makedirs(args.cache_local_tmp_dir, exist_ok=True)
            staging = os.path.join(args.cache_local_tmp_dir, "train_soft_targets.__staging__")
        else:
            staging = soft_dir + ".__staging__"
        if os.path.exists(staging):
            shutil.rmtree(staging)
        os.makedirs(staging, exist_ok=True)
        model.eval()
        buf_bytes = 1 << 20
        f_cp = open(os.path.join(staging, "char_probs.f16"), "wb", buffering=buf_bytes)
        f_gp = open(os.path.join(staging, "gap_probs.f16"), "wb", buffering=buf_bytes)
        f_idx = open(os.path.join(staging, "index.i64"), "wb", buffering=buf_bytes)
        n_cached = 0
        char_off = 0
        gap_off = 0
        next_log = 50_000
        t_cache = time.perf_counter()

        def _flush_teacher_batch(batch_recs: List[Tuple[str, str, List[Tuple[int, int, int]]]]) -> None:
            nonlocal n_cached, char_off, gap_off, next_log
            b = _collate_teacher(batch_recs)
            max_l = int(b["lengths"].max().item())
            lens_cpu = b["lengths"].numpy().copy()
            for k in list(b.keys()):
                b[k] = b[k].to(dev)
            if amp_dt is not None:
                with torch.amp.autocast(device_type=dev.type, dtype=amp_dt):
                    h = model.encode_cur_hidden(b["input_ids"], b["attention_mask"], b["is_cur_buf"], b["raw_starts"], max_l)
            else:
                h = model.encode_cur_hidden(b["input_ids"], b["attention_mask"], b["is_cur_buf"], b["raw_starts"], max_l)
            ss, tg, sb, eb = model.crf.score_tensors(h)
            _, cp, gp = model.crf.forward_backward_marginals(ss, tg, sb, eb, b["lengths"])
            cp_np = cp.cpu().numpy()
            gp_np = gp.cpu().numpy()
            for i, l_i in enumerate(lens_cpu.tolist()):
                c_i = cp_np[i, :l_i].astype(np.float16)
                g_len = max(0, l_i - 1)
                if g_len > 0:
                    g_i = gp_np[i, :g_len].reshape(g_len, NUM_CLASSES * NUM_CLASSES).astype(np.float16)
                    f_gp.write(g_i.tobytes())
                f_cp.write(c_i.tobytes())
                f_idx.write(np.asarray([char_off, l_i, gap_off, g_len], dtype=np.int64).tobytes())
                char_off += l_i
                gap_off += g_len
                n_cached += 1
            if n_cached >= next_log:
                dt = max(1e-6, time.perf_counter() - t_cache)
                print(f"[teacher-cache] {n_cached:,} samples cached ({n_cached / dt:.0f} sps)", flush=True)
                next_log += 50_000

        cache_bs = max(1, int(args.cache_batch_size))
        try:
            with torch.no_grad():
                pending: List[Tuple[str, str, List[Tuple[int, int, int]]]] = []
                for rec in iter_jsonl_records_v2(args.corpus_dir, "train", args.max_cache_samples):
                    pending.append(rec)
                    if len(pending) >= cache_bs:
                        _flush_teacher_batch(pending)
                        pending.clear()
                if pending:
                    _flush_teacher_batch(pending)
                    pending.clear()
        finally:
            f_cp.close()
            f_gp.close()
            f_idx.close()

        _safe_replace_dir(staging, soft_dir)
        idx_p = os.path.join(soft_dir, "index.i64")
        write_manifest(
            os.path.join(args.out_dir, "TEACHER_MANIFEST.json"),
            {
                "format": "smst2",
                "model_name": args.model_name,
                "smoke_tiny": args.smoke_tiny_encoder,
                "count": n_cached,
                "total_chars": char_off,
                "total_gaps": gap_off,
                "best_val": best_val if math.isfinite(best_val) else None,
                "index_sha256": sha256_file(idx_p),
            },
        )
        print(f"[teacher] Cached {n_cached:,} FP16 soft targets (chars={char_off:,}, gaps={gap_off:,}) -> {soft_dir}", flush=True)


if __name__ == "__main__":
    main()
