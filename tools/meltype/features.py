"""Shared 22-dimensional feature extractor for SMBD v1.

Must match `MeltypeFeatureExtractor` in `app/src/main/cpp/meltype_boundary_native.cpp` bit-for-bit.
Uses Python stdlib + numpy ONLY.
"""

from __future__ import annotations

from typing import Optional, Sequence, Tuple

import numpy as np

from .lexicon_builder import SmbdLexicons
from .romaji import (
    HIRA_BOS_ID,
    HIRA_HATSUON_ID,
    HIRA_SOKUON_ID,
    ROMAJI_MAX_LEN,
    ROMAJI_TO_HIRA_IDS,
    VOWELS,
    analyze_romaji_ascii,
    is_sokuon_pair,
)
from .spec import (
    CTX_ID,
    EN_META_DUAL_VALID,
    EN_META_FREQ_MASK,
    EN_META_JA_LOAN,
    EN_META_TECH,
    MAX_CTX_LEN,
    NUM_FEATURES,
    SEP_ID,
    TAG_B_EN,
    TAG_B_RO,
    TAG_I_EN,
    TAG_I_RO,
    char_to_vocab_id,
    en_lm_char_id,
    is_ascii_alpha,
    is_ascii_digit,
    is_ascii_lower,
    is_ascii_upper,
    is_code_punct,
    is_separator,
)

# Feature index constants (shared with C++)
FEAT_IS_UPPER = 0
FEAT_IS_CAMEL_START = 1
FEAT_IS_ALL_CAPS_RUN = 2
FEAT_IS_DIGIT = 3
FEAT_IS_HYPHEN = 4
FEAT_IS_APOS = 5
FEAT_IS_CODE_PUNCT = 6
FEAT_ROMAJI_VALID = 7
FEAT_ROMAJI_MORA_START = 8
FEAT_ROMAJI_MORA_END = 9
FEAT_ROMAJI_IMPOSSIBLE = 10
FEAT_EN_START_FREQ = 11
FEAT_EN_END_FREQ = 12
FEAT_EN_COVER_FREQ = 13
FEAT_EN_DUAL_VALID = 14
FEAT_EN_JA_LOAN = 15
FEAT_EN_TECH = 16
FEAT_EN_TAIL_PREFIX = 17
FEAT_JA_COVER_FREQ = 18
FEAT_JA_PARTICLE_AFTER = 19
FEAT_EN_LM_SCORE = 20
FEAT_JA_LM_SCORE = 21

EN_LEX_FEATURE_SLICE = slice(11, 18)  # dropped at p_drop_en=0.35 during training
JA_LEX_FEATURE_IDX = 18               # dropped at p_drop_ja=0.25 during training


def _compute_en_lex_features(
    lower: str,
    lexicons: SmbdLexicons,
    feats_cur: np.ndarray,
) -> None:
    n = len(lower)
    en_trie = lexicons.en_trie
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
            nid = en_trie.find_child(nid, ord(ch))
            if nid < 0:
                break
            e = s + off + 1
            if e == n and off >= 1:
                # Valid live English prefix reaching end of buffer (even if incomplete word!)
                for k in range(s, n):
                    if feats_cur[k, FEAT_EN_TAIL_PREFIX] < 1.0:
                        feats_cur[k, FEAT_EN_TAIL_PREFIX] = 1.0
            meta = en_trie.lookup_meta(nid)
            if meta is not None and (e - s >= 2 or (e - s == 1 and lower[s] in ("a", "i"))):
                # Only treat 1-char EN words when isolated by non-alpha boundaries
                if e - s == 1:
                    left_ok = (s == 0 or not ("a" <= lower[s - 1] <= "z"))
                    right_ok = (e == n or not ("a" <= lower[e] <= "z"))
                    if not (left_ok and right_ok):
                        continue
                freq = float(meta & EN_META_FREQ_MASK) / 15.0
                # Require longer covers to boost signal; multiply slightly by word length factor
                # capped to [0, 1] so "google" > "go"+"og"
                len_w = min(1.0, 0.35 + 0.13 * (e - s))
                weighted = freq * len_w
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


def _compute_ja_lex_features(
    raw_ascii: str,
    lexicons: SmbdLexicons,
    feats_cur: np.ndarray,
) -> None:
    """Convert contiguous alphabetic runs via deterministic Romaji->Hira and match JA 15K LOUDS."""
    n = len(raw_ascii)
    lower = raw_ascii.lower()
    ja_trie = lexicons.ja_trie
    # Map each starting character i (where a mora starts) to Hiragana sequence + char offsets
    for s in range(n):
        c0 = lower[s]
        if not ("a" <= c0 <= "z"):
            continue
        # Only launch JA word scan from plausible mora starts (skip vowel-only mid-mora? No, allow all to catch boundaries)
        # Convert up to 24 chars from s lazily
        hira_ids: list[int] = []
        end_positions: list[int] = []
        sub = lower[s:min(n, s + 26)]
        # Walk greedily matching romaji mora to track exact character span [s, e)
        i = 0
        slen = len(sub)
        nid = 1
        while i < slen:
            # Determine next mora emitted from sub[i:]
            ch = sub[i]
            if not ("a" <= ch <= "z" or ch == "-" or ch == "'"):
                break
            emitted: Optional[Tuple[int, ...]] = None
            step = 0
            if i + 1 < slen and is_sokuon_pair(ch, sub[i + 1]):
                emitted = (HIRA_SOKUON_ID,)
                step = 1
            else:
                for mlen in range(min(ROMAJI_MAX_LEN, slen - i), 0, -1):
                    ids = ROMAJI_TO_HIRA_IDS.get(sub[i:i + mlen])
                    if ids is not None:
                        emitted = ids
                        step = mlen
                        break
                if emitted is None and ch == "n":
                    if i + 1 < slen and sub[i + 1] not in VOWELS and sub[i + 1] != "y":
                        emitted = (HIRA_HATSUON_ID,)
                        step = 1
            if emitted is None or step <= 0:
                break
            ok = True
            for hid in emitted:
                nid = ja_trie.find_child(nid, hid)
                if nid < 0:
                    ok = False
                    break
            if not ok:
                break
            i += step
            end_char = s + i
            meta = ja_trie.lookup_meta(nid)
            if meta is not None and (end_char - s >= 3):
                # Require word len >= 3 ASCII chars (e.g. 'kaku', 'hon', 'noka', 'takenoko', 'homerareru')
                freq = float(meta & 0x0F) / 15.0
                len_w = min(1.0, 0.30 + 0.10 * (end_char - s))
                weighted = freq * len_w
                for k in range(s, end_char):
                    if weighted > feats_cur[k, FEAT_JA_COVER_FREQ]:
                        feats_cur[k, FEAT_JA_COVER_FREQ] = weighted


def _compute_micro_lm_features(
    raw_ascii: str,
    lexicons: SmbdLexicons,
    feats_cur: np.ndarray,
) -> None:
    """Compute local EN char 3-gram and JA mora 2-gram normalized log-prob scores [0..1]."""
    n = len(raw_ascii)
    lm = lexicons.micro_lm
    lower = raw_ascii.lower()

    # EN 3-gram local score normalized: (lp - (-10)) / 10 -> [0, 1]
    lm_ids = [en_lm_char_id(c) for c in lower]
    for i in range(n):
        c0 = lm_ids[i - 2] if i >= 2 else 0
        c1 = lm_ids[i - 1] if i >= 1 else 0
        c2 = lm_ids[i]
        lp = lm.en_score(c0, c1, c2)
        feats_cur[i, FEAT_EN_LM_SCORE] = float((lp + 10.0) * 0.1)

    # JA mora 2-gram score computed per contiguous alphabetic/hyphen/apos run
    i = 0
    while i < n:
        if not ("a" <= lower[i] <= "z" or lower[i] in "-'"):
            i += 1
            continue
        j = i
        while j < n and ("a" <= lower[j] <= "z" or lower[j] in "-'"):
            j += 1
        # Map each character span inside [i, j) to a mora transition score
        sub = lower[i:j]
        prev_h = HIRA_BOS_ID
        p = 0
        slen = len(sub)
        while p < slen:
            ch = sub[p]
            emitted: Optional[Tuple[int, ...]] = None
            step = 0
            if p + 1 < slen and is_sokuon_pair(ch, sub[p + 1]):
                emitted = (HIRA_SOKUON_ID,)
                step = 1
            else:
                for mlen in range(min(ROMAJI_MAX_LEN, slen - p), 0, -1):
                    ids = ROMAJI_TO_HIRA_IDS.get(sub[p:p + mlen])
                    if ids is not None:
                        emitted = ids
                        step = mlen
                        break
                if emitted is None and ch == "n":
                    if p + 1 < slen and sub[p + 1] not in VOWELS and sub[p + 1] != "y":
                        emitted = (HIRA_HATSUON_ID,)
                        step = 1
                    elif p + 1 == slen:
                        emitted = (HIRA_HATSUON_ID,)
                        step = 1
            if emitted is None or step <= 0:
                feats_cur[i + p, FEAT_JA_LM_SCORE] = 0.0
                prev_h = HIRA_BOS_ID
                p += 1
                continue
            avg_lp = 0.0
            for hid in emitted:
                avg_lp += lm.ja_score(prev_h, hid)
                prev_h = hid
            avg_lp /= float(len(emitted))
            norm = max(0.0, min(1.0, (avg_lp + 10.0) * 0.1))
            for k in range(p, p + step):
                feats_cur[i + k, FEAT_JA_LM_SCORE] = norm
            p += step
        i = j


def extract_sequence_and_features(
    left_ctx: str,
    raw_ascii: str,
    lexicons: Optional[SmbdLexicons],
    use_lexicon_features: bool = True,
    custom_romaji_valid: Optional[Sequence[float]] = None,
) -> Tuple[np.ndarray, np.ndarray, int]:
    """Build exact model input tensors matching C++ `MeltypeFeatureExtractor`.

    Sequence layout:
      [CTX_ID, left_ctx[-MAX_CTX_LEN:]..., SEP_ID, raw_ascii...]

    Returns:
      token_ids: int32[S]
      features:  float32[S, NUM_FEATURES]
      cur_offset: int (index where raw_ascii[0] begins)
    """
    ctx_clip = left_ctx[-MAX_CTX_LEN:] if len(left_ctx) > MAX_CTX_LEN else left_ctx
    cur_offset = 1 + len(ctx_clip) + 1
    seq_len = cur_offset + len(raw_ascii)

    token_ids = np.zeros(seq_len, dtype=np.int32)
    features = np.zeros((seq_len, NUM_FEATURES), dtype=np.float32)

    token_ids[0] = CTX_ID
    for idx, ch in enumerate(ctx_clip):
        token_ids[1 + idx] = char_to_vocab_id(ch)
        if is_ascii_upper(ch):
            features[1 + idx, FEAT_IS_UPPER] = 1.0
        if is_ascii_digit(ch):
            features[1 + idx, FEAT_IS_DIGIT] = 1.0
    token_ids[cur_offset - 1] = SEP_ID

    n = len(raw_ascii)
    if n == 0:
        return token_ids, features, cur_offset

    lower = raw_ascii.lower()
    feats_cur = features[cur_offset:]

    # Token IDs & surface features [0..6]
    for i, ch in enumerate(raw_ascii):
        token_ids[cur_offset + i] = char_to_vocab_id(ch)
        if is_ascii_upper(ch):
            feats_cur[i, FEAT_IS_UPPER] = 1.0
            if i > 0 and is_ascii_lower(raw_ascii[i - 1]):
                feats_cur[i, FEAT_IS_CAMEL_START] = 1.0
            prev_u = i > 0 and is_ascii_upper(raw_ascii[i - 1])
            next_u = i + 1 < n and is_ascii_upper(raw_ascii[i + 1])
            if prev_u or next_u:
                feats_cur[i, FEAT_IS_ALL_CAPS_RUN] = 1.0
        if is_ascii_digit(ch):
            feats_cur[i, FEAT_IS_DIGIT] = 1.0
        elif ch == "-":
            feats_cur[i, FEAT_IS_HYPHEN] = 1.0
        elif ch == "'":
            feats_cur[i, FEAT_IS_APOS] = 1.0
        elif is_code_punct(ch):
            feats_cur[i, FEAT_IS_CODE_PUNCT] = 1.0

    # Romaji structural features [7..10] + [19]
    valid, mora_start, mora_end, impossible, particle_after = analyze_romaji_ascii(raw_ascii)
    if custom_romaji_valid is not None and len(custom_romaji_valid) == n:
        for i in range(n):
            feats_cur[i, FEAT_ROMAJI_VALID] = float(custom_romaji_valid[i])
    else:
        feats_cur[:, FEAT_ROMAJI_VALID] = valid
    feats_cur[:, FEAT_ROMAJI_MORA_START] = mora_start
    feats_cur[:, FEAT_ROMAJI_MORA_END] = mora_end
    feats_cur[:, FEAT_ROMAJI_IMPOSSIBLE] = impossible
    feats_cur[:, FEAT_JA_PARTICLE_AFTER] = particle_after

    # Lexicon & micro-LM features [11..18], [20..21]
    if use_lexicon_features and lexicons is not None:
        _compute_en_lex_features(lower, lexicons, feats_cur)
        _compute_ja_lex_features(raw_ascii, lexicons, feats_cur)
        _compute_micro_lm_features(raw_ascii, lexicons, feats_cur)

    return token_ids, features, cur_offset


def apply_span_lexicon_dropout(
    features: np.ndarray,
    cur_offset: int,
    tags: Sequence[int],
    rng: np.random.Generator,
    p_drop_en: float = 0.35,
    p_drop_ja: float = 0.25,
) -> None:
    """In-place span-level Lexicon Feature Dropout to prevent dictionary overfitting.

    Randomly masks EN LOUDS features on EN spans (35%) and JA LOUDS feature on RO spans (25%)
    so the TCN learns robust phonotactics, CamelCase, and typo-tolerant boundary cues.
    """
    n = len(tags)
    if n == 0:
        return
    i = 0
    while i < n:
        t = tags[i]
        cls = t // 2
        j = i + 1
        while j < n and tags[j] == cls * 2 + 1:
            j += 1
        if cls == 1:  # EN span
            if rng.random() < p_drop_en:
                features[cur_offset + i:cur_offset + j, EN_LEX_FEATURE_SLICE] = 0.0
        elif cls == 0:  # RO span
            if rng.random() < p_drop_ja:
                features[cur_offset + i:cur_offset + j, JA_LEX_FEATURE_IDX] = 0.0
        i = j
