"""v2 feature & directional hash-index extractor (stdlib + numpy only).

Must match `extractWindowFeaturesV2` in `app/src/main/cpp/romaji_english_boundary_native.cpp`
bit-for-bit.
"""

from __future__ import annotations

from typing import Optional, Sequence, Tuple

import numpy as np

from .micro_lm import LoudsLexiconV2, MicroLmV2
from .romaji import analyze_romaji_v2, romaji_to_hira_ids_prefix, HIRA_BOS_ID
from .spec import (
    BOS_BYTE,
    CTX_ID,
    EN_META_DUAL_VALID,
    EN_META_FREQ_MASK,
    EN_META_JA_LOAN,
    EN_META_TECH,
    EOS_BYTE,
    LANG_EN,
    LANG_RO,
    MAX_CTX_LEN,
    ModelPresetV2,
    NUM_CENTER_SLOTS,
    NUM_FEATURES_V2,
    NUM_LEFT_SLOTS,
    NUM_RIGHT_SLOTS,
    SEP_ID,
    char_to_vocab_id,
    en_lm_char_id_v2,
    fnv1a_32,
    hash_ctx1_cp,
    hash_ctx2_cp,
    is_ascii_digit,
    is_ascii_lower,
    is_ascii_upper,
    is_code_punct,
)

# Feature index constants (exact match with C++)
FEAT_IS_UPPER = 0
FEAT_IS_CAMEL = 1
FEAT_IS_ALL_CAPS = 2
FEAT_IS_DIGIT = 3
FEAT_IS_HYPHEN = 4
FEAT_IS_APOS = 5
FEAT_IS_CODE_PUNCT = 6

FEAT_ROMAJI_VALID = 7
FEAT_ROMAJI_MORA_START = 8
FEAT_ROMAJI_MORA_END = 9
FEAT_ROMAJI_IMPOSSIBLE_STRICT = 10
FEAT_ROMAJI_PENDING_TAIL = 11
FEAT_ROMAJI_CONTINUITY = 12
FEAT_JA_PARTICLE_AFTER = 13

FEAT_EN_4G = 14
FEAT_JA_3G = 15
FEAT_LLR = 16
FEAT_EN_4G_WIN5 = 17
FEAT_JA_3G_WIN5 = 18
FEAT_LLR_WIN5 = 19

# Plan B optional Aux LOUDS features [20..28]
FEAT_EN_START_FREQ = 20
FEAT_EN_END_FREQ = 21
FEAT_EN_COVER_FREQ = 22
FEAT_EN_DUAL_VALID = 23
FEAT_EN_JA_LOAN = 24
FEAT_EN_TECH = 25
FEAT_EN_TAIL_PREFIX = 26
FEAT_JA_COVER_FREQ = 27
FEAT_JA_TAIL_PREFIX = 28

EN_AUX_SLICE = slice(20, 27)
JA_AUX_SLICE = slice(27, 29)


def _virtual_ascii_byte(lower_bytes: bytes, idx: int) -> int:
    if idx < 0:
        return BOS_BYTE
    if idx >= len(lower_bytes):
        return EOS_BYTE
    return lower_bytes[idx]


def _compute_ngram_hashes(
    raw_ascii: str,
    preset: ModelPresetV2,
) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Return int32 arrays: left[L,4], center[L,4], right[L,4]."""
    n = len(raw_ascii)
    left = np.zeros((n, NUM_LEFT_SLOTS), dtype=np.int32)
    center = np.zeros((n, NUM_CENTER_SLOTS), dtype=np.int32)
    right = np.zeros((n, NUM_RIGHT_SLOTS), dtype=np.int32)
    lb = raw_ascii.lower().encode("ascii", errors="replace")

    lbuck = preset.ng_left_buckets
    cbuck = preset.ng_center_buckets
    rbuck = preset.ng_right_buckets

    def slice_bytes(start: int, end_incl: int) -> bytes:
        return bytes(_virtual_ascii_byte(lb, k) for k in range(start, end_incl + 1))

    for t in range(n):
        # Left ending at t: lengths 2, 3, 4, 5
        left[t, 0] = fnv1a_32(slice_bytes(t - 1, t), lbuck)
        left[t, 1] = fnv1a_32(slice_bytes(t - 2, t), lbuck)
        left[t, 2] = fnv1a_32(slice_bytes(t - 3, t), lbuck)
        left[t, 3] = fnv1a_32(slice_bytes(t - 4, t), lbuck)
        # Center spanning t: 3g [t-1..t+1], 4g [t-2..t+1], 5g [t-2..t+2], 6g [t-3..t+2]
        center[t, 0] = fnv1a_32(slice_bytes(t - 1, t + 1), cbuck)
        center[t, 1] = fnv1a_32(slice_bytes(t - 2, t + 1), cbuck)
        center[t, 2] = fnv1a_32(slice_bytes(t - 2, t + 2), cbuck)
        center[t, 3] = fnv1a_32(slice_bytes(t - 3, t + 2), cbuck)
        # Right starting at t: lengths 2, 3, 4, 5
        right[t, 0] = fnv1a_32(slice_bytes(t, t + 1), rbuck)
        right[t, 1] = fnv1a_32(slice_bytes(t, t + 2), rbuck)
        right[t, 2] = fnv1a_32(slice_bytes(t, t + 3), rbuck)
        right[t, 3] = fnv1a_32(slice_bytes(t, t + 4), rbuck)
    return left, center, right


def _compute_micro_lm_v2_features(
    raw_ascii: str,
    micro_lm: MicroLmV2,
    feats_cur: np.ndarray,
) -> None:
    n = len(raw_ascii)
    lower = raw_ascii.lower()
    lm_ids = [en_lm_char_id_v2(c) for c in lower]

    for i in range(n):
        c0 = lm_ids[i - 3] if i >= 3 else 0
        c1 = lm_ids[i - 2] if i >= 2 else 0
        c2 = lm_ids[i - 1] if i >= 1 else 0
        c3 = lm_ids[i]
        lp = micro_lm.en_score(c0, c1, c2, c3)
        feats_cur[i, FEAT_EN_4G] = float(max(0.0, min(1.0, (lp + 12.0) / 12.0)))

    # JA mora 3-gram score computed per contiguous alphabetic/hyphen/apos run
    i = 0
    while i < n:
        if not ("a" <= lower[i] <= "z" or lower[i] in "-'"):
            i += 1
            continue
        j = i
        while j < n and ("a" <= lower[j] <= "z" or lower[j] in "-'"):
            j += 1
        sub = lower[i:j]
        h0 = HIRA_BOS_ID
        h1 = HIRA_BOS_ID
        p = 0
        slen = len(sub)
        mora_spans = romaji_to_hira_ids_prefix(sub, 0, max_chars=slen + 1)
        prev_end = 0
        for end_p, emitted in mora_spans:
            if end_p <= prev_end:
                break
            avg_lp = 0.0
            for hid in emitted:
                avg_lp += micro_lm.ja_score(h0, h1, hid)
                h0, h1 = h1, hid
            avg_lp /= float(len(emitted))
            norm = float(max(0.0, min(1.0, (avg_lp + 12.0) / 12.0)))
            feats_cur[i + prev_end:i + end_p, FEAT_JA_3G] = norm
            prev_end = end_p
        # Any unparsed tail stays 0.0
        i = j

    for i in range(n):
        feats_cur[i, FEAT_LLR] = feats_cur[i, FEAT_EN_4G] - feats_cur[i, FEAT_JA_3G]

    # 5-char moving average for smooth local evidence
    for i in range(n):
        lo = max(0, i - 2)
        hi = min(n, i + 3)
        inv = 1.0 / float(hi - lo)
        se = 0.0
        sj = 0.0
        for k in range(lo, hi):
            se += float(feats_cur[k, FEAT_EN_4G])
            sj += float(feats_cur[k, FEAT_JA_3G])
        me = se * inv
        mj = sj * inv
        feats_cur[i, FEAT_EN_4G_WIN5] = float(me)
        feats_cur[i, FEAT_JA_3G_WIN5] = float(mj)
        feats_cur[i, FEAT_LLR_WIN5] = float(me - mj)


def _compute_aux_louds_features(
    raw_ascii: str,
    en_lex: Optional[LoudsLexiconV2],
    ja_lex: Optional[LoudsLexiconV2],
    feats_cur: np.ndarray,
) -> None:
    n = len(raw_ascii)
    lower = raw_ascii.lower()

    if en_lex is not None:
        for s in range(n):
            c0 = lower[s]
            if not ("a" <= c0 <= "z" or c0 in "-'"):
                continue
            nid = 1
            max_len = min(24, n - s)
            for off in range(max_len):
                ch = lower[s + off]
                if not ("a" <= ch <= "z" or ch in "-'"):
                    break
                nid = en_lex.find_child(nid, ord(ch))
                if nid < 0:
                    break
                e = s + off + 1
                if e == n and off >= 1:
                    # Symmetric length-weighted tail prefix (replaces v1's flat 1.0)
                    pw = float(min(1.0, 0.25 + 0.15 * float(e - s)))
                    for k in range(s, n):
                        if pw > feats_cur[k, FEAT_EN_TAIL_PREFIX]:
                            feats_cur[k, FEAT_EN_TAIL_PREFIX] = pw
                meta = en_lex.lookup_meta(nid)
                if meta is not None and (e - s >= 2 or (e - s == 1 and lower[s] in ("a", "i"))):
                    if e - s == 1:
                        lok = (s == 0 or not ("a" <= lower[s - 1] <= "z"))
                        rok = (e == n or not ("a" <= lower[e] <= "z"))
                        if not (lok and rok):
                            continue
                    freq = float(meta & EN_META_FREQ_MASK) / 15.0
                    len_w = min(1.0, 0.35 + 0.13 * (e - s))
                    weighted = float(freq * len_w)
                    if weighted > feats_cur[s, FEAT_EN_START_FREQ]:
                        feats_cur[s, FEAT_EN_START_FREQ] = weighted
                    if weighted > feats_cur[e - 1, FEAT_EN_END_FREQ]:
                        feats_cur[e - 1, FEAT_EN_END_FREQ] = weighted
                    dual = 1.0 if (meta & EN_META_DUAL_VALID) else 0.0
                    loan = 1.0 if (meta & EN_META_JA_LOAN) else 0.0
                    tech = 1.0 if (meta & EN_META_TECH) else 0.0
                    for k in range(s, e):
                        if weighted > feats_cur[k, FEAT_EN_COVER_FREQ]:
                            feats_cur[k, FEAT_EN_COVER_FREQ] = weighted
                        if dual > feats_cur[k, FEAT_EN_DUAL_VALID]:
                            feats_cur[k, FEAT_EN_DUAL_VALID] = dual
                        if loan > feats_cur[k, FEAT_EN_JA_LOAN]:
                            feats_cur[k, FEAT_EN_JA_LOAN] = loan
                        if tech > feats_cur[k, FEAT_EN_TECH]:
                            feats_cur[k, FEAT_EN_TECH] = tech

    if ja_lex is not None:
        for s in range(n):
            if not ("a" <= lower[s] <= "z"):
                continue
            mora_steps = romaji_to_hira_ids_prefix(lower, s, max_chars=26)
            nid = 1
            for end_char, emitted in mora_steps:
                ok = True
                for hid in emitted:
                    nid = ja_lex.find_child(nid, hid)
                    if nid < 0:
                        ok = False
                        break
                if not ok:
                    break
                if end_char == n and (end_char - s) >= 2:
                    pw = float(min(1.0, 0.25 + 0.15 * float(end_char - s)))
                    for k in range(s, n):
                        if pw > feats_cur[k, FEAT_JA_TAIL_PREFIX]:
                            feats_cur[k, FEAT_JA_TAIL_PREFIX] = pw
                meta = ja_lex.lookup_meta(nid)
                if meta is not None and (end_char - s >= 3):
                    freq = float(meta & 0x0F) / 15.0
                    len_w = min(1.0, 0.30 + 0.10 * (end_char - s))
                    weighted = float(freq * len_w)
                    for k in range(s, end_char):
                        if weighted > feats_cur[k, FEAT_JA_COVER_FREQ]:
                            feats_cur[k, FEAT_JA_COVER_FREQ] = weighted


def extract_v2_inputs(
    left_ctx: str,
    raw_ascii: str,
    preset: ModelPresetV2,
    micro_lm: MicroLmV2,
    en_lex: Optional[LoudsLexiconV2] = None,
    ja_lex: Optional[LoudsLexiconV2] = None,
    use_aux_lexicon: bool = False,
) -> dict:
    """Build exact SMBD v2 model input tensors matching C++ `fillWindowFeaturesV2`.

    Sequence layout:
      [CTX_ID, left_ctx[-MAX_CTX_LEN:]..., SEP_ID, raw_ascii...]
    """
    ctx_clip = left_ctx[-MAX_CTX_LEN:] if len(left_ctx) > MAX_CTX_LEN else left_ctx
    ctx_len = len(ctx_clip)
    cur_offset = 1 + ctx_len + 1
    n = len(raw_ascii)
    seq_len = cur_offset + n

    token_ids = np.zeros(seq_len, dtype=np.int32)
    features = np.zeros((seq_len, NUM_FEATURES_V2), dtype=np.float32)

    ng_left_ids = np.zeros((seq_len, NUM_LEFT_SLOTS), dtype=np.int32)
    ng_center_ids = np.zeros((seq_len, NUM_CENTER_SLOTS), dtype=np.int32)
    ng_right_ids = np.zeros((seq_len, NUM_RIGHT_SLOTS), dtype=np.int32)
    ng_mask = np.zeros(seq_len, dtype=np.float32)

    ctx1_ids = np.zeros(seq_len, dtype=np.int32)
    ctx2_ids = np.zeros(seq_len, dtype=np.int32)
    ctx_mask = np.zeros(seq_len, dtype=np.float32)

    token_ids[0] = CTX_ID
    prev_cp = BOS_BYTE
    for i, ch in enumerate(ctx_clip):
        cp = ord(ch)
        pos = 1 + i
        token_ids[pos] = char_to_vocab_id(ch)
        if is_ascii_upper(ch):
            features[pos, FEAT_IS_UPPER] = 1.0
        if is_ascii_digit(ch):
            features[pos, FEAT_IS_DIGIT] = 1.0
        ctx1_ids[pos] = hash_ctx1_cp(cp, preset.ctx1_buckets)
        ctx2_ids[pos] = hash_ctx2_cp(prev_cp, cp, preset.ctx2_buckets)
        ctx_mask[pos] = 1.0
        prev_cp = cp
    token_ids[cur_offset - 1] = SEP_ID

    if n > 0:
        feats_cur = features[cur_offset:]
        for i, ch in enumerate(raw_ascii):
            token_ids[cur_offset + i] = char_to_vocab_id(ch)
            if is_ascii_upper(ch):
                feats_cur[i, FEAT_IS_UPPER] = 1.0
                if i > 0 and is_ascii_lower(raw_ascii[i - 1]):
                    feats_cur[i, FEAT_IS_CAMEL] = 1.0
                prev_u = i > 0 and is_ascii_upper(raw_ascii[i - 1])
                next_u = i + 1 < n and is_ascii_upper(raw_ascii[i + 1])
                if prev_u or next_u:
                    feats_cur[i, FEAT_IS_ALL_CAPS] = 1.0
            if is_ascii_digit(ch):
                feats_cur[i, FEAT_IS_DIGIT] = 1.0
            elif ch == "-":
                feats_cur[i, FEAT_IS_HYPHEN] = 1.0
            elif ch == "'":
                feats_cur[i, FEAT_IS_APOS] = 1.0
            elif is_code_punct(ch):
                feats_cur[i, FEAT_IS_CODE_PUNCT] = 1.0

        valid, ms, me, imp_s, pend, cont, pa = analyze_romaji_v2(raw_ascii)
        feats_cur[:, FEAT_ROMAJI_VALID] = valid
        feats_cur[:, FEAT_ROMAJI_MORA_START] = ms
        feats_cur[:, FEAT_ROMAJI_MORA_END] = me
        feats_cur[:, FEAT_ROMAJI_IMPOSSIBLE_STRICT] = imp_s
        feats_cur[:, FEAT_ROMAJI_PENDING_TAIL] = pend
        feats_cur[:, FEAT_ROMAJI_CONTINUITY] = cont
        feats_cur[:, FEAT_JA_PARTICLE_AFTER] = pa

        _compute_micro_lm_v2_features(raw_ascii, micro_lm, feats_cur)
        if use_aux_lexicon and (en_lex is not None or ja_lex is not None):
            _compute_aux_louds_features(raw_ascii, en_lex, ja_lex, feats_cur)

        l_ids, c_ids, r_ids = _compute_ngram_hashes(raw_ascii, preset)
        ng_left_ids[cur_offset:] = l_ids
        ng_center_ids[cur_offset:] = c_ids
        ng_right_ids[cur_offset:] = r_ids
        ng_mask[cur_offset:] = 1.0

    return {
        "token_ids": token_ids,
        "features": features,
        "ng_left_ids": ng_left_ids,
        "ng_center_ids": ng_center_ids,
        "ng_right_ids": ng_right_ids,
        "ng_mask": ng_mask,
        "ctx1_ids": ctx1_ids,
        "ctx2_ids": ctx2_ids,
        "ctx_mask": ctx_mask,
        "cur_offset": cur_offset,
        "raw_len": n,
    }


def apply_span_lexicon_dropout_v2(
    features: np.ndarray,
    cur_offset: int,
    spans: Sequence[Tuple[int, int, int]],
    rng: np.random.Generator,
    p_drop_en: float = 0.50,
    p_drop_ja: float = 0.40,
) -> None:
    """In-place span-level aux dictionary dropout (Plan B) to force neural OOV independence."""
    for s, e, cls in spans:
        if cls == LANG_EN and rng.random() < p_drop_en:
            features[cur_offset + s:cur_offset + e, EN_AUX_SLICE] = 0.0
        elif cls == LANG_RO and rng.random() < p_drop_ja:
            features[cur_offset + s:cur_offset + e, JA_AUX_SLICE] = 0.0


def apply_left_ctx_dropout_v2(
    sample: dict,
    rng: np.random.Generator,
    p_drop_ctx: float = 0.35,
) -> dict:
    """Zero out left-context tokens/hashes/features on 35% of training examples."""
    cur_off = int(sample["cur_offset"])
    if cur_off <= 2 or rng.random() >= p_drop_ctx:
        return sample
    # Replace ctx region [1..cur_off-1) with PAD/0 mask so model never over-relies on left_ctx
    sample["token_ids"][1:cur_off - 1] = 0
    sample["features"][1:cur_off - 1, :] = 0.0
    sample["ctx1_ids"][1:cur_off - 1] = 0
    sample["ctx2_ids"][1:cur_off - 1] = 0
    sample["ctx_mask"][1:cur_off - 1] = 0.0
    return sample
