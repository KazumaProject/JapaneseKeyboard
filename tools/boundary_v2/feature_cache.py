"""Content-addressed flat binary memmap cache (`.smfc2`) for SMBD v2 features,
hashes, spans, and optional aligned FP16 Teacher soft marginals (`.smst2`).

Designed to stream 4,000,000+ samples from Colab SSD with < 2 GB RAM and
share ONE single cache across Plan A (`v2_pure_neural`) and Plan B (`v2_hybrid`).
Uses Python stdlib + numpy + torch (never imports datasets/sudachipy/transformers).
"""

from __future__ import annotations

import glob
import hashlib
import json
import os
import shutil
from typing import Dict, Iterator, List, Optional, Tuple

import numpy as np
import torch
from torch.utils.data import Dataset

from .features import (
    apply_left_ctx_dropout_v2,
    apply_span_lexicon_dropout_v2,
    extract_v2_inputs,
)
from .micro_lm import load_lm_bundle
from .spec import (
    MAX_WINDOW_LEN,
    ModelPresetV2,
    NUM_AUX_LEX_FEATURES,
    NUM_BASE_FEATURES,
    NUM_CLASSES,
    NUM_FEATURES_V2,
    normalize_spans,
    sha256_file,
    write_manifest,
)

_AUX_START = NUM_BASE_FEATURES
_AUX_END = NUM_BASE_FEATURES + NUM_AUX_LEX_FEATURES
_FORMAT_VERSION = 3


def _safe_replace_dir(staging_dir: str, target_dir: str) -> None:
    if os.path.exists(target_dir):
        shutil.rmtree(target_dir)
    try:
        os.replace(staging_dir, target_dir)
    except OSError:
        shutil.move(staging_dir, target_dir)


def _cache_key(corpus_dir: str, lm_dir: str, preset: ModelPresetV2, has_aux: bool) -> str:
    h = hashlib.sha256()
    for p in (
        os.path.join(corpus_dir, "MANIFEST.json"),
        os.path.join(lm_dir, "lm_manifest.json"),
    ):
        if os.path.isfile(p):
            h.update(sha256_file(p).encode("ascii"))
    cfg = {
        "ng_l": preset.ng_left_buckets,
        "ng_c": preset.ng_center_buckets,
        "ng_r": preset.ng_right_buckets,
        "c1": preset.ctx1_buckets,
        "c2": preset.ctx2_buckets,
        "has_aux": bool(has_aux),
        "v": _FORMAT_VERSION,
    }
    h.update(json.dumps(cfg, sort_keys=True).encode("utf-8"))
    return h.hexdigest()[:16]


def iter_jsonl_records_v2(
    corpus_dir: str,
    split: str,
    max_samples: int = 0,
) -> Iterator[Tuple[str, str, List[Tuple[int, int, int]]]]:
    """Stream `(ctx, raw, spans)` shard-by-shard with O(1) RAM overhead."""
    shards = sorted(glob.glob(os.path.join(corpus_dir, split, "shard_*.jsonl")))
    if not shards:
        raise FileNotFoundError(f"No shards in {os.path.join(corpus_dir, split)}")
    yielded = 0
    for sp in shards:
        with open(sp, "r", encoding="utf-8") as f:
            for line in f:
                obj = json.loads(line)
                raw = obj["raw"]
                if not (1 <= len(raw) <= MAX_WINDOW_LEN):
                    continue
                ctx = obj["ctx"]
                segs = [(p, int(c)) for p, c in obj["segs"]]
                spans: List[Tuple[int, int, int]] = []
                pos = 0
                for p, c in segs:
                    spans.append((pos, pos + len(p), c))
                    pos += len(p)
                if pos != len(raw):
                    continue
                yield (ctx, raw, normalize_spans(spans, len(raw)))
                yielded += 1
                if max_samples > 0 and yielded >= max_samples:
                    return


def load_jsonl_records_v2(
    corpus_dir: str,
    split: str,
    max_samples: int = 0,
) -> List[Tuple[str, str, List[Tuple[int, int, int]]]]:
    return list(iter_jsonl_records_v2(corpus_dir, split, max_samples))


def ensure_feature_cache_v2(
    corpus_dir: str,
    lm_dir: str,
    cache_root: str,
    preset: ModelPresetV2,
    max_train_samples: int = 0,
    max_val_samples: int = 0,
) -> str:
    """Build or reuse a flat binary memmap `.smfc2` cache shared by Plan A & Plan B."""
    aux_path = os.path.join(lm_dir, "aux_louds_v2.bin")
    has_aux = os.path.isfile(aux_path) and os.path.getsize(aux_path) > 0
    key = _cache_key(corpus_dir, lm_dir, preset, has_aux)
    if max_train_samples or max_val_samples:
        key += f"_t{max_train_samples}_v{max_val_samples}"
    out_dir = os.path.join(cache_root, f"smfc2_{key}")
    manifest_p = os.path.join(out_dir, "CACHE_MANIFEST.json")
    if os.path.isfile(manifest_p):
        with open(manifest_p, "r", encoding="utf-8") as mf:
            meta = json.load(mf)
        if meta.get("format_version") == _FORMAT_VERSION:
            print(f"[cache-v2] Reusing verified memmap cache {out_dir}", flush=True)
            return out_dir

    staging = out_dir + ".__staging__"
    if os.path.exists(staging):
        shutil.rmtree(staging)
    os.makedirs(staging, exist_ok=True)

    max_buckets = max(
        preset.ng_left_buckets,
        preset.ng_center_buckets,
        preset.ng_right_buckets,
        preset.ctx1_buckets,
        preset.ctx2_buckets,
    )
    hash_dtype_str = "u16" if max_buckets <= 65536 else "u32"
    hash_np_dtype = np.uint16 if hash_dtype_str == "u16" else np.uint32

    micro_lm, _, _, en_lex, ja_lex = load_lm_bundle(lm_dir)
    split_meta: Dict[str, dict] = {}
    counts: Dict[str, int] = {}

    for split, cap in (("train", max_train_samples), ("val", max_val_samples)):
        sp_dir = os.path.join(staging, split)
        os.makedirs(sp_dir, exist_ok=True)
        # Buffered flat binary writers keep RAM flat even for 4,000,000+ samples
        buf_bytes = 1 << 20
        f_tok = open(os.path.join(sp_dir, "token_ids.u8"), "wb", buffering=buf_bytes)
        f_feat = open(os.path.join(sp_dir, "features.f32"), "wb", buffering=buf_bytes)
        f_ngl = open(os.path.join(sp_dir, f"ng_left.{hash_dtype_str}"), "wb", buffering=buf_bytes)
        f_ngc = open(os.path.join(sp_dir, f"ng_center.{hash_dtype_str}"), "wb", buffering=buf_bytes)
        f_ngr = open(os.path.join(sp_dir, f"ng_right.{hash_dtype_str}"), "wb", buffering=buf_bytes)
        f_ngm = open(os.path.join(sp_dir, "ng_mask.u8"), "wb", buffering=buf_bytes)
        f_c1 = open(os.path.join(sp_dir, f"ctx1.{hash_dtype_str}"), "wb", buffering=buf_bytes)
        f_c2 = open(os.path.join(sp_dir, f"ctx2.{hash_dtype_str}"), "wb", buffering=buf_bytes)
        f_cm = open(os.path.join(sp_dir, "ctx_mask.u8"), "wb", buffering=buf_bytes)
        f_sp = open(os.path.join(sp_dir, "spans.i16"), "wb", buffering=buf_bytes)
        f_idx = open(os.path.join(sp_dir, "index.i64"), "wb", buffering=buf_bytes)

        seq_off = 0
        span_off = 0
        n_items = 0
        try:
            for ctx, raw, spans in iter_jsonl_records_v2(corpus_dir, split, cap):
                # Always extract aux features when available so Plan A & Plan B share ONE cache.
                inp = extract_v2_inputs(
                    ctx, raw, preset, micro_lm,
                    en_lex=en_lex if has_aux else None,
                    ja_lex=ja_lex if has_aux else None,
                    use_aux_lexicon=has_aux,
                )
                s_len = int(inp["token_ids"].shape[0])
                n_sp = len(spans)
                f_tok.write(inp["token_ids"].astype(np.uint8, copy=False).tobytes())
                f_feat.write(inp["features"].astype(np.float32, copy=False).tobytes())
                f_ngl.write(inp["ng_left_ids"].astype(hash_np_dtype, copy=False).tobytes())
                f_ngc.write(inp["ng_center_ids"].astype(hash_np_dtype, copy=False).tobytes())
                f_ngr.write(inp["ng_right_ids"].astype(hash_np_dtype, copy=False).tobytes())
                f_ngm.write((inp["ng_mask"] > 0.5).astype(np.uint8, copy=False).tobytes())
                f_c1.write(inp["ctx1_ids"].astype(hash_np_dtype, copy=False).tobytes())
                f_c2.write(inp["ctx2_ids"].astype(hash_np_dtype, copy=False).tobytes())
                f_cm.write((inp["ctx_mask"] > 0.5).astype(np.uint8, copy=False).tobytes())
                f_sp.write(np.asarray(spans, dtype=np.int16).tobytes())
                f_idx.write(
                    np.asarray(
                        [seq_off, s_len, int(inp["cur_offset"]), int(inp["raw_len"]), span_off, n_sp],
                        dtype=np.int64,
                    ).tobytes()
                )
                seq_off += s_len
                span_off += n_sp
                n_items += 1
                if n_items % 250000 == 0:
                    print(f"[cache-v2] {split} progress: {n_items:,} items (total_S={seq_off:,})", flush=True)
        finally:
            for fh in (f_tok, f_feat, f_ngl, f_ngc, f_ngr, f_ngm, f_c1, f_c2, f_cm, f_sp, f_idx):
                fh.close()

        split_meta[split] = {
            "count": n_items,
            "total_S": seq_off,
            "total_spans": span_off,
            "index_sha256": sha256_file(os.path.join(sp_dir, "index.i64")),
        }
        counts[split] = n_items

    write_manifest(
        os.path.join(staging, "CACHE_MANIFEST.json"),
        {
            "format_version": _FORMAT_VERSION,
            "key": key,
            "hash_dtype": hash_dtype_str,
            "has_aux": has_aux,
            "num_features": NUM_FEATURES_V2,
            "counts": counts,
            "splits": split_meta,
        },
    )
    _safe_replace_dir(staging, out_dir)
    print(f"[cache-v2] Built shared memmap cache {out_dir}: {counts} hash={hash_dtype_str} has_aux={has_aux}", flush=True)
    return out_dir


class SmbdV2CachedDataset(Dataset):
    """Zero-copy read-only memmap dataset safe for `DataLoader(num_workers > 0)` (fork & spawn)."""

    def __init__(
        self,
        cache_dir: str,
        split: str,
        is_train: bool,
        use_aux_lexicon: bool,
        teacher_dir: str = "",
        seed: int = 20270101,
        p_drop_en: float = 0.50,
        p_drop_ja: float = 0.40,
        p_drop_ctx: float = 0.35,
    ):
        self.cache_dir = cache_dir
        self.split = split
        self.split_dir = os.path.join(cache_dir, split)
        with open(os.path.join(cache_dir, "CACHE_MANIFEST.json"), "r", encoding="utf-8") as mf:
            manifest = json.load(mf)
        if manifest.get("format_version") != _FORMAT_VERSION:
            raise RuntimeError(f"Incompatible cache format version in {cache_dir}: {manifest.get('format_version')}")
        sp = manifest["splits"][split]
        self.count = int(sp["count"])
        self.total_S = int(sp["total_S"])
        self.total_spans = int(sp["total_spans"])
        self.hash_dtype_str = str(manifest["hash_dtype"])
        self.hash_np_dtype = np.uint16 if self.hash_dtype_str == "u16" else np.uint32
        self.has_aux = bool(manifest.get("has_aux", False))

        self.is_train = is_train
        self.use_aux_lexicon = use_aux_lexicon
        self.base_seed = seed
        self.p_drop_en = p_drop_en
        self.p_drop_ja = p_drop_ja
        self.p_drop_ctx = p_drop_ctx
        self._epoch_shared = torch.zeros(1, dtype=torch.int64).share_memory_()

        # Optional flat binary memmap teacher soft targets (.smst2)
        self.teacher_soft_dir = ""
        self.t_count = 0
        self.t_total_chars = 0
        self.t_total_gaps = 0
        if teacher_dir and split == "train":
            soft_dir = os.path.join(teacher_dir, "train_soft_targets")
            t_man_p = os.path.join(teacher_dir, "TEACHER_MANIFEST.json")
            if os.path.isdir(soft_dir) and os.path.isfile(os.path.join(soft_dir, "index.i64")) and os.path.isfile(t_man_p):
                with open(t_man_p, "r", encoding="utf-8") as tf:
                    t_man = json.load(tf)
                if t_man.get("format") != "smst2":
                    raise RuntimeError(f"Unsupported teacher soft target format: {t_man.get('format')}")
                self.t_count = int(t_man["count"])
                self.t_total_chars = int(t_man["total_chars"])
                self.t_total_gaps = int(t_man["total_gaps"])
                if self.t_count < self.count:
                    raise RuntimeError(
                        f"Teacher soft targets ({self.t_count}) fewer than train cache ({self.count})"
                    )
                self.teacher_soft_dir = soft_dir

        # Lazy memmap handles (opened inside each worker process after fork/spawn)
        self._opened = False
        self._tok = None
        self._feat = None
        self._ngl = None
        self._ngc = None
        self._ngr = None
        self._ngm = None
        self._c1 = None
        self._c2 = None
        self._cm = None
        self._sp = None
        self._idx = None
        self._t_cp = None
        self._t_gp = None
        self._t_idx = None

    def _ensure_open(self) -> None:
        if self._opened:
            return
        d = self.split_dir
        hs = self.hash_dtype_str
        hdt = self.hash_np_dtype
        s_tot = max(1, self.total_S)
        sp_tot = max(1, self.total_spans)
        n_tot = max(1, self.count)

        self._tok = np.memmap(os.path.join(d, "token_ids.u8"), dtype=np.uint8, mode="r", shape=(s_tot,))
        self._feat = np.memmap(os.path.join(d, "features.f32"), dtype=np.float32, mode="r", shape=(s_tot, NUM_FEATURES_V2))
        self._ngl = np.memmap(os.path.join(d, f"ng_left.{hs}"), dtype=hdt, mode="r", shape=(s_tot, 4))
        self._ngc = np.memmap(os.path.join(d, f"ng_center.{hs}"), dtype=hdt, mode="r", shape=(s_tot, 4))
        self._ngr = np.memmap(os.path.join(d, f"ng_right.{hs}"), dtype=hdt, mode="r", shape=(s_tot, 4))
        self._ngm = np.memmap(os.path.join(d, "ng_mask.u8"), dtype=np.uint8, mode="r", shape=(s_tot,))
        self._c1 = np.memmap(os.path.join(d, f"ctx1.{hs}"), dtype=hdt, mode="r", shape=(s_tot,))
        self._c2 = np.memmap(os.path.join(d, f"ctx2.{hs}"), dtype=hdt, mode="r", shape=(s_tot,))
        self._cm = np.memmap(os.path.join(d, "ctx_mask.u8"), dtype=np.uint8, mode="r", shape=(s_tot,))
        self._sp = np.memmap(os.path.join(d, "spans.i16"), dtype=np.int16, mode="r", shape=(sp_tot, 3))
        self._idx = np.memmap(os.path.join(d, "index.i64"), dtype=np.int64, mode="r", shape=(n_tot, 6))

        if self.teacher_soft_dir:
            td = self.teacher_soft_dir
            tc_tot = max(1, self.t_total_chars)
            tg_tot = max(1, self.t_total_gaps)
            self._t_cp = np.memmap(os.path.join(td, "char_probs.f16"), dtype=np.float16, mode="r", shape=(tc_tot, NUM_CLASSES))
            if self.t_total_gaps > 0:
                self._t_gp = np.memmap(os.path.join(td, "gap_probs.f16"), dtype=np.float16, mode="r", shape=(tg_tot, NUM_CLASSES * NUM_CLASSES))
            else:
                self._t_gp = None
            self._t_idx = np.memmap(os.path.join(td, "index.i64"), dtype=np.int64, mode="r", shape=(max(1, self.t_count), 4))
        self._opened = True

    def close(self) -> None:
        self._tok = None
        self._feat = None
        self._ngl = None
        self._ngc = None
        self._ngr = None
        self._ngm = None
        self._c1 = None
        self._c2 = None
        self._cm = None
        self._sp = None
        self._idx = None
        self._t_cp = None
        self._t_gp = None
        self._t_idx = None
        self._opened = False

    def __getstate__(self) -> dict:
        state = self.__dict__.copy()
        state["_opened"] = False
        for k in (
            "_tok", "_feat", "_ngl", "_ngc", "_ngr", "_ngm",
            "_c1", "_c2", "_cm", "_sp", "_idx",
            "_t_cp", "_t_gp", "_t_idx",
        ):
            state[k] = None
        return state

    def set_epoch(self, epoch: int) -> None:
        self._epoch_shared[0] = int(epoch)

    def __len__(self) -> int:
        return self.count

    def __getitem__(self, idx: int) -> dict:
        self._ensure_open()
        assert self._idx is not None
        row = self._idx[idx]
        seq_off = int(row[0])
        s_len = int(row[1])
        cur_off = int(row[2])
        raw_len = int(row[3])
        span_off = int(row[4])
        span_cnt = int(row[5])
        seq_end = seq_off + s_len

        token_ids = np.array(self._tok[seq_off:seq_end], dtype=np.int32, copy=True)
        features = np.array(self._feat[seq_off:seq_end], dtype=np.float32, copy=True)
        if not self.use_aux_lexicon:
            features[:, _AUX_START:_AUX_END] = 0.0
        ng_left = np.array(self._ngl[seq_off:seq_end], dtype=np.int32, copy=True)
        ng_center = np.array(self._ngc[seq_off:seq_end], dtype=np.int32, copy=True)
        ng_right = np.array(self._ngr[seq_off:seq_end], dtype=np.int32, copy=True)
        ng_mask = np.array(self._ngm[seq_off:seq_end], dtype=np.float32, copy=True)
        ctx1 = np.array(self._c1[seq_off:seq_end], dtype=np.int32, copy=True)
        ctx2 = np.array(self._c2[seq_off:seq_end], dtype=np.int32, copy=True)
        ctx_mask = np.array(self._cm[seq_off:seq_end], dtype=np.float32, copy=True)
        spans_arr = self._sp[span_off:span_off + span_cnt]
        spans = [(int(r[0]), int(r[1]), int(r[2])) for r in spans_arr]

        d = {
            "token_ids": token_ids,
            "features": features,
            "ng_left_ids": ng_left,
            "ng_center_ids": ng_center,
            "ng_right_ids": ng_right,
            "ng_mask": ng_mask,
            "ctx1_ids": ctx1,
            "ctx2_ids": ctx2,
            "ctx_mask": ctx_mask,
            "cur_offset": cur_off,
            "raw_len": raw_len,
            "spans": spans,
        }
        if self.is_train:
            epoch = int(self._epoch_shared[0].item())
            dseed = (self.base_seed + epoch * 1000000007 + idx * 1000003) & 0xFFFFFFFFFFFFFFFF
            rng = np.random.default_rng(dseed)
            if self.use_aux_lexicon:
                apply_span_lexicon_dropout_v2(
                    d["features"], cur_off, spans, rng,
                    p_drop_en=self.p_drop_en, p_drop_ja=self.p_drop_ja,
                )
            apply_left_ctx_dropout_v2(d, rng, p_drop_ctx=self.p_drop_ctx)

        if self._t_idx is not None and self._t_cp is not None:
            tr = self._t_idx[idx]
            c_off = int(tr[0])
            t_raw_len = int(tr[1])
            g_off = int(tr[2])
            g_len = int(tr[3])
            if t_raw_len != raw_len:
                raise RuntimeError(
                    f"Teacher/cache length mismatch at idx={idx}: teacher={t_raw_len} cache={raw_len}"
                )
            d["t_char_probs"] = np.array(self._t_cp[c_off:c_off + t_raw_len], dtype=np.float16, copy=True)
            if g_len > 0 and self._t_gp is not None:
                d["t_gap_probs"] = np.array(self._t_gp[g_off:g_off + g_len], dtype=np.float16, copy=True)
            else:
                d["t_gap_probs"] = np.zeros((0, NUM_CLASSES * NUM_CLASSES), dtype=np.float16)
        return d


def collate_v2_batch(batch: List[dict]) -> dict:
    bsz = len(batch)
    max_s = max(int(item["token_ids"].shape[0]) for item in batch)
    max_l = max(int(item["raw_len"]) for item in batch)
    max_m = max(len(item["spans"]) for item in batch)
    fdim = int(batch[0]["features"].shape[1])
    has_teacher = all("t_char_probs" in item for item in batch)

    token_ids = np.zeros((bsz, max_s), dtype=np.int64)
    features = np.zeros((bsz, max_s, fdim), dtype=np.float32)
    ng_left = np.zeros((bsz, max_s, 4), dtype=np.int64)
    ng_center = np.zeros((bsz, max_s, 4), dtype=np.int64)
    ng_right = np.zeros((bsz, max_s, 4), dtype=np.int64)
    ng_mask = np.zeros((bsz, max_s), dtype=np.float32)
    ctx1 = np.zeros((bsz, max_s), dtype=np.int64)
    ctx2 = np.zeros((bsz, max_s), dtype=np.int64)
    ctx_mask = np.zeros((bsz, max_s), dtype=np.float32)
    seq_valid = np.zeros((bsz, max_s), dtype=np.bool_)
    cur_off = np.zeros(bsz, dtype=np.int64)
    lengths = np.zeros(bsz, dtype=np.int64)

    gold_s = np.zeros((bsz, max_m), dtype=np.int64)
    gold_e = np.zeros((bsz, max_m), dtype=np.int64)
    gold_c = np.zeros((bsz, max_m), dtype=np.int64)
    gold_mask = np.zeros((bsz, max_m), dtype=np.bool_)

    t_char = np.zeros((bsz, max_l, NUM_CLASSES), dtype=np.float32) if has_teacher else None
    t_gap = np.zeros((bsz, max(0, max_l - 1), NUM_CLASSES * NUM_CLASSES), dtype=np.float32) if has_teacher else None

    for i, item in enumerate(batch):
        s = int(item["token_ids"].shape[0])
        l = int(item["raw_len"])
        token_ids[i, :s] = item["token_ids"]
        features[i, :s] = item["features"]
        ng_left[i, :s] = item["ng_left_ids"]
        ng_center[i, :s] = item["ng_center_ids"]
        ng_right[i, :s] = item["ng_right_ids"]
        ng_mask[i, :s] = item["ng_mask"]
        ctx1[i, :s] = item["ctx1_ids"]
        ctx2[i, :s] = item["ctx2_ids"]
        ctx_mask[i, :s] = item["ctx_mask"]
        seq_valid[i, :s] = True
        cur_off[i] = int(item["cur_offset"])
        lengths[i] = l
        for m_i, (ss, ee, cc) in enumerate(item["spans"]):
            gold_s[i, m_i] = ss
            gold_e[i, m_i] = ee - 1  # inclusive
            gold_c[i, m_i] = cc
            gold_mask[i, m_i] = True
        if has_teacher and t_char is not None and t_gap is not None:
            t_char[i, :l] = item["t_char_probs"].astype(np.float32)
            if l > 1:
                t_gap[i, :l - 1] = item["t_gap_probs"].astype(np.float32).reshape(l - 1, -1)

    out = {
        "token_ids": torch.from_numpy(token_ids),
        "features": torch.from_numpy(features),
        "ng_left_ids": torch.from_numpy(ng_left),
        "ng_center_ids": torch.from_numpy(ng_center),
        "ng_right_ids": torch.from_numpy(ng_right),
        "ng_mask": torch.from_numpy(ng_mask),
        "ctx1_ids": torch.from_numpy(ctx1),
        "ctx2_ids": torch.from_numpy(ctx2),
        "ctx_mask": torch.from_numpy(ctx_mask),
        "seq_valid_mask": torch.from_numpy(seq_valid),
        "cur_offset": torch.from_numpy(cur_off),
        "lengths": torch.from_numpy(lengths),
        "gold_s": torch.from_numpy(gold_s),
        "gold_e": torch.from_numpy(gold_e),
        "gold_c": torch.from_numpy(gold_c),
        "gold_mask": torch.from_numpy(gold_mask),
    }
    if has_teacher and t_char is not None and t_gap is not None:
        out["t_char_probs"] = torch.from_numpy(t_char)
        out["t_gap_probs"] = torch.from_numpy(t_gap)
    return out
