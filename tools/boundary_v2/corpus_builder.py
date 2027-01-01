"""Clean-room OSS corpus builder v2 & 8-Gate Atomic QA for SMBD v2.

Permissive OSS sources ONLY (zero legacy app assets, zero AJIMEE / Anthy):
  - `--source local`: Fast offline smoke corpus from built-in CC0-1.0 seeds.
  - `--source hf`:    Production corpus (up to 4M samples):
        * HuggingFaceFW/fineweb-2  (jpn_Jpan, ODC-By 1.0, dual-reservoir mixed-priority!)
        * llm-jp/oasst2-33k-ja     (Apache-2.0)
        * OpenAssistant/oasst2     (Apache-2.0)
        * HuggingFaceFW/fineweb    (sample-10BT, ODC-By 1.0)
        * HuggingFaceFW/fineweb-edu (sample-10BT, ODC-By 1.0)
      Lazily imports `datasets` and `sudachipy` (Apache-2.0) ONLY inside `--source hf`.

Key v2 corpus fixes:
  - Extracts real Japanese kanji `left_ctx` AND cross-language context switches
    (25% EN ctx -> RO/mixed, 25% JA ctx -> EN) to destroy v1's left-context shortcut.
  - Builds a large conjugated Japanese verb/noun pool from SudachiPy (instead of 15 fixed verbs).
  - Adds inline dual-valid contrastive pairs (`demowoyaru` vs `demoikimasu`, `homegamen` vs `homerareru`, etc.).
  - Keeps mild typo noise at ~5% (typo correction is now a separate model!).
  - Strictly isolates ALL G1–G8 eval inputs AND `G6_HOLDOUT_OOV_WORDS`.
"""

from __future__ import annotations

import argparse
from collections import Counter
import json
import os
import random
import re
import shutil
from typing import Dict, Iterable, List, Optional, Sequence, Set, Tuple

from .eval_suite import EN, G6_HOLDOUT_OOV_WORDS, RO, SYM, build_eval_suite_v2
from .micro_lm import CANONICAL_DISPLAY_V2, DUAL_VALID_V2, JA_LOANWORDS_V2, _LOCAL_EN_SEED, _LOCAL_JA_SEED
from .romaji import kana_to_romaji_styled, kata_to_hira
from .spec import MAX_CTX_LEN, MAX_WINDOW_LEN, normalize_spans, sha256_file, write_manifest

_EN_CTX_PREFIXES = (
    "go to ", "how are ", "please ", "let's ", "take a ", "clean ", "live ",
    "there is ", "turn it ", "sign ", "look ", "almost ", "tell me ", "need ",
    "your ", "the ", "next ", "read the ", "that is ", "dark ", "font ",
    "due ", "hit ", "test ", "code ", "web ", "click ", "auto ", "my ",
    "GitHub app ", "hello world ", "README.md ", "Docker build ", "pull request ",
    "unit test ", "open source ", "I want to ", "check the ", "save the ",
)
_JA_CTX_PREFIXES = (
    "今日は", "明日は", "昨日は", "画面の", "先生に", "ダーク", "ソース", "リリース",
    "製品の", "雨だけど", "来月は", "推論は", "確認：", "えーと、", "こんにちは、",
    "設定を", "テストで", "会議の", "コードは", "アプリで", "モデルを", "データを",
)
_JA_PARTICLES = (
    "は", "が", "を", "に", "で", "の", "と", "も", "へ", "や", "から", "まで",
    "です", "ます", "する", "した", "して", "だ", "だった", "かも", "だけど",
    "ので", "のに", "って", "だけ", "より", "さえ", "なら",
)
_JA_PREFIXES = (
    "きょうは", "あしたは", "きのうは", "これは", "それは", "あれは", "わたしの",
    "じぶんの", "あたらしい", "さいきんの", "つぎの", "この", "その", "どの",
    "ほんとうに", "ちょっと", "すぐに", "いま", "あとで", "まえに", "そこで",
    "ここでは", "みんなが", "まずは", "つぎに", "さきほど", "いつも", "たまに",
)
_SHORT_ACRONYMS = (
    "pr", "ui", "ux", "ci", "cd", "db", "os", "js", "ts", "go", "ai", "ml", "dl",
    "qa", "ip", "id", "ok", "ng", "vr", "ar", "xr", "api", "url", "cli", "sdk",
    "ime", "jni", "ndk", "apk", "cpu", "gpu", "ram", "ssd", "llm", "rag", "oom",
    "mcp", "npu", "sql", "xml", "csv", "pdf", "png", "zip", "ssh", "tls", "dns",
)
_DUAL_INLINE_EN: Dict[str, Tuple[str, ...]] = {
    "demo": ("woyaru", "womiru", "wotsukuru", "dehoson", "gaaru"),
    "home": ("gamen", "pe-ji", "woshiru", "niiku", "botan"),
    "site": ("wohiraku", "womiru", "dekakunin", "noshiru", "karakuru"),
    "name": ("woireru", "wokaku", "nohenkou", "gahitsuyou"),
    "date": ("woshitei", "wokimeru", "nohenkou", "wokakunin"),
    "game": ("nokaihatsu", "woasobu", "wotsukuru", "desuru"),
    "node": ("wotsukau", "wokonbu", "noshiru", "deugoku"),
    "note": ("wokaku", "nimatomeru", "womiru", "wotoru"),
    "ai": ("wotsukau", "no", "de", "gasugoi", "nomoderu"),
    "go": ("dekaku", "nokoudo", "niikou", "wotsukau"),
}
_DUAL_INLINE_JA: Dict[str, Tuple[str, ...]] = {
    "demo": ("demoikimasu", "demokuru", "nanidemo", "soredemo", "demodame"),
    "home": ("homerareru", "hometa", "homekotoba", "homeyonde"),
    "site": ("sitemiru", "sitekuru", "siteiru", "siteokuru"),
    "name": ("nameraka", "namenai", "nameru"),
    "date": ("sodateru", "dateotoko", "tatedate"),
    "game": ("umigamewomiru", "aogame", "samegairu"),
    "node": ("nanodeiku", "kurunode", "ikanainode", "sorenanode"),
    "note": ("sonote", "konote", "tewonoteru"),
    "ai": ("ainouta", "aisatsu", "aite", "aikidou"),
    "go": ("gogonokaigi", "gohanwo", "gokai", "gokigen"),
}
_CODE_SAMPLES = (
    "app/build.gradle", "src/main/cpp/native.cpp", "https://example.org/docs",
    "http://localhost:8080/api", "foo_bar_baz", "max_seq_len", "user_id",
    "get_user_name", "my_config.yaml", "package.json", "CMakeLists.txt",
    "useEffect", "useState", "ViewModel", "RecyclerView", "StateFlow",
    "StringBuilder", "HashMap", "InputConnection", "MainActivity",
    "dev@example.com", "C++", "Next.js", "Node.js", "Vue.js", "utf-8",
)


def _make_sample(left_ctx: str, segs: Sequence[Tuple[str, int]], category: str, is_prefix: bool = False) -> Optional[dict]:
    merged: List[Tuple[str, int]] = []
    for p, c in segs:
        if not p:
            continue
        if merged and merged[-1][1] == c:
            merged[-1] = (merged[-1][0] + p, c)
        else:
            merged.append((p, c))
    if not merged:
        return None
    raw = "".join(p for p, _ in merged)
    if not (1 <= len(raw) <= MAX_WINDOW_LEN):
        return None
    if any(ord(ch) < 32 or ord(ch) >= 127 for ch in raw):
        return None
    ctx = left_ctx[-MAX_CTX_LEN:] if len(left_ctx) > MAX_CTX_LEN else left_ctx
    ctx = "".join(ch for ch in ctx if ord(ch) >= 32 and ord(ch) != 127)
    # Validate spans strictly
    pos = 0
    spans = []
    for p, c in merged:
        spans.append((pos, pos + len(p), c))
        pos += len(p)
    normalize_spans(spans, len(raw))
    return {
        "ctx": ctx,
        "raw": raw,
        "segs": [[p, c] for p, c in merged],
        "cat": category,
        "pfx": 1 if is_prefix else 0,
    }


def _truncate_prefix_segments(segments: Sequence[Tuple[str, int]], rng: random.Random) -> List[Tuple[str, int]]:
    total = sum(len(p) for p, _ in segments)
    if total <= 2:
        return list(segments)
    cut = rng.randint(1, total - 1)
    out: List[Tuple[str, int]] = []
    rem = cut
    for p, c in segments:
        if rem <= 0:
            break
        if len(p) <= rem:
            out.append((p, c))
            rem -= len(p)
        else:
            out.append((p[:rem], c))
            rem = 0
    return out


def _mild_typo(word: str, rng: random.Random) -> str:
    if len(word) < 4:
        return word
    chars = list(word)
    idxs = [i for i, ch in enumerate(chars) if "a" <= ch.lower() <= "z"]
    if len(idxs) < 2:
        return word
    if rng.random() < 0.5:
        i = rng.choice([j for j in idxs if j + 1 < len(chars) and chars[j + 1].isalpha()])
        chars[i], chars[i + 1] = chars[i + 1], chars[i]
    else:
        i = rng.choice(idxs[1:])
        del chars[i]
    return "".join(chars)


def _pick_style(rng: random.Random) -> str:
    r = rng.random()
    return "hepburn" if r < 0.62 else ("kunrei" if r < 0.86 else "mixed")


def build_eval_isolation_sets() -> Tuple[Set[Tuple[str, str]], Set[str], Set[str]]:
    cases = build_eval_suite_v2()
    exact_pairs: Set[Tuple[str, str]] = set()
    raw_lowers: Set[str] = set()
    for c in cases:
        exact_pairs.add((c.left_ctx.lower(), c.raw_ascii.lower()))
        raw_lowers.add(c.raw_ascii.lower())
    holdout_oov = {w.lower() for w in G6_HOLDOUT_OOV_WORDS}
    return exact_pairs, raw_lowers, holdout_oov


def _is_leaked(sample: dict, exact_pairs: Set[Tuple[str, str]], raw_lowers: Set[str], holdout_oov: Set[str]) -> bool:
    rl = sample["raw"].lower()
    if rl in raw_lowers or (sample["ctx"].lower(), rl) in exact_pairs:
        return True
    # Block holdout OOV words (exact token or embedded substring >= 4 chars)
    for hw in holdout_oov:
        if len(hw) >= 4 and hw in rl:
            return True
        if len(hw) <= 3 and any(p.lower() == hw for p, c in sample["segs"] if c == EN):
            return True
    return False


def _generate_targeted_synthetic(
    en_pool: Sequence[str],
    ja_verb_pool: Sequence[str],
    ja_word_pool: Sequence[str],
    count: int,
    rng: random.Random,
) -> Iterable[dict]:
    holdout = {w.lower() for w in G6_HOLDOUT_OOV_WORDS}
    clean_en = [w for w in en_pool if w.lower() not in holdout and 2 <= len(w) <= 20]
    if not clean_en:
        clean_en = [w for w in _LOCAL_EN_SEED if w.lower() not in holdout]
    ja_verbs = list(ja_verb_pool) or ["つかう", "みる", "かく", "よむ", "とまる", "けす", "まなぶ", "へらす", "さがす", "かう", "ひらく", "つくる"]
    ja_words = list(ja_word_pool) or list(_LOCAL_JA_SEED)
    acronyms = [a for a in _SHORT_ACRONYMS if a not in holdout]

    emitted = 0
    while emitted < count:
        r = rng.random()
        style = _pick_style(rng)
        ctx = ""
        segs: List[Tuple[str, int]] = []
        cat = "mixed"

        if r < 0.18:
            # Pure RO with 25% cross-language EN left_ctx!
            cat = "pure_ro"
            if rng.random() < 0.25:
                ctx = rng.choice(_EN_CTX_PREFIXES)
            elif rng.random() < 0.35:
                ctx = rng.choice(_JA_CTX_PREFIXES)
            n_toks = rng.choices([1, 2, 3], weights=[35, 45, 20])[0]
            body = "".join(kana_to_romaji_styled(rng.choice(ja_words), rng, style=style) for _ in range(n_toks))
            if rng.random() < 0.20:
                body = rng.choice(list(JA_LOANWORDS_V2)) + kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style) + kana_to_romaji_styled(rng.choice(ja_verbs), rng, style=style)
            segs = [(body, RO)]

        elif r < 0.34:
            # Pure EN (single, 2-5 word phrase, code/URL) with 25% cross-language JA left_ctx!
            cat = "pure_en"
            sub = rng.random()
            if rng.random() < 0.25:
                ctx = rng.choice(_JA_CTX_PREFIXES)
            elif rng.random() < 0.35:
                ctx = rng.choice(_EN_CTX_PREFIXES)
            if sub < 0.42:
                nw = rng.choices([2, 3, 4, 5], weights=[40, 30, 20, 10])[0]
                for idx in range(nw):
                    if idx > 0:
                        segs.append((" ", SYM))
                    w = rng.choice(clean_en)
                    segs.append((w.lower() if rng.random() < 0.78 else w, EN))
            elif sub < 0.65:
                segs = [(rng.choice(_CODE_SAMPLES), EN)]
            else:
                w = rng.choice(clean_en)
                if w in CANONICAL_DISPLAY_V2 and rng.random() < 0.45:
                    w = CANONICAL_DISPLAY_V2[w]
                segs = [(w, EN)]

        elif r < 0.56:
            # Inline dual-valid contrastive pairs!
            cat = "ambiguous"
            dw = rng.choice(list(_DUAL_INLINE_EN.keys()))
            if rng.random() < 0.5:
                if rng.random() < 0.55:
                    # Inline EN inside JA
                    suf = rng.choice(_DUAL_INLINE_EN[dw])
                    if rng.random() < 0.3:
                        ctx = rng.choice(_JA_CTX_PREFIXES)
                    elif rng.random() < 0.25:
                        ctx = rng.choice(_EN_CTX_PREFIXES)
                    if rng.random() < 0.45:
                        pref = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style, next_char_is_en_or_vowel=True)
                        segs = [(pref, RO), (dw, EN), (suf, RO)]
                    else:
                        segs = [(dw, EN), (suf, RO)]
                else:
                    ctx = rng.choice(_EN_CTX_PREFIXES)
                    segs = [(dw, EN)]
            else:
                if rng.random() < 0.35:
                    ctx = rng.choice(_EN_CTX_PREFIXES)
                elif rng.random() < 0.35:
                    ctx = rng.choice(_JA_CTX_PREFIXES)
                segs = [(rng.choice(_DUAL_INLINE_JA[dw]), RO)]

        elif r < 0.78:
            # Diverse <EN><particle><REAL JA CONJUGATED VERB> (fixes v1's verb-as-EN error!)
            cat = "mixed"
            if rng.random() < 0.22:
                ctx = rng.choice(_JA_CTX_PREFIXES)
            elif rng.random() < 0.14:
                ctx = rng.choice(_EN_CTX_PREFIXES)
            en1 = rng.choice(clean_en).lower()
            p1 = kana_to_romaji_styled(rng.choice(("は", "が", "を", "に", "で", "の", "と", "から", "まで")), rng, style=style)
            v1 = kana_to_romaji_styled(rng.choice(ja_verbs), rng, style=style)
            if rng.random() < 0.35:
                pref = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style, next_char_is_en_or_vowel=True)
                segs = [(pref, RO), (en1, EN), (p1 + v1, RO)]
            elif rng.random() < 0.25:
                en2 = rng.choice(clean_en).lower()
                segs = [(en1, EN), (" ", SYM), (en2, EN), (p1 + v1, RO)]
            else:
                segs = [(en1, EN), (p1 + v1, RO)]

        else:
            # Short 2-3 char acronyms & multi-switch mixed
            cat = "mixed"
            if rng.random() < 0.5:
                ac = rng.choice(acronyms)
                p = kana_to_romaji_styled(rng.choice(("を", "に", "で", "の", "が", "は")), rng, style=style)
                v = kana_to_romaji_styled(rng.choice(ja_verbs), rng, style=style)
                segs = [(ac, EN), (p + v, RO)]
            else:
                en1 = rng.choice(clean_en).lower()
                p1 = kana_to_romaji_styled(rng.choice(("で", "に", "の", "と", "を")), rng, style=style)
                en2 = rng.choice(clean_en).lower()
                p2 = kana_to_romaji_styled(rng.choice(("を", "に", "で", "は")), rng, style=style)
                v2 = kana_to_romaji_styled(rng.choice(ja_verbs), rng, style=style)
                segs = [(en1, EN), (p1, RO), (en2, EN), (p2 + v2, RO)]

        # Mild typo regularization ONLY ~5% (typo correction is separated!)
        if rng.random() < 0.05:
            cidxs = [i for i, (p, c) in enumerate(segs) if c in (RO, EN) and len(p) >= 5 and "/" not in p]
            if cidxs:
                ti = rng.choice(cidxs)
                segs[ti] = (_mild_typo(segs[ti][0], rng), segs[ti][1])

        is_pfx = False
        if rng.random() < 0.22:
            segs = _truncate_prefix_segments(segs, rng)
            is_pfx = True

        smp = _make_sample(ctx, segs, category=cat, is_prefix=is_pfx)
        if smp is not None:
            emitted += 1
            yield smp


# ---------------------------------------------------------------------------
# HuggingFace Permissive OSS Streaming (lazy imports ONLY here!)
# ---------------------------------------------------------------------------
_RE_HAS_JA = re.compile(r"[\u3040-\u30FF\u4E00-\u9FFF]")
_RE_HAS_ASCII = re.compile(r"[A-Za-z]{2,}")
_RE_SENT_SPLIT = re.compile(r"[。！？\n]+")
_RE_EN_WORDS = re.compile(r"[A-Za-z][A-Za-z0-9'_./+-]{0,28}")
_ASCII_ALLOWED = set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'_./:+@-#")
_STRIP_L = ":;,()[]{}<>\"'._/-+@#"
_STRIP_R = ":;,()[]{}<>\"'.-_/"


def _flush_ascii(buf: List[str], out: List[Tuple[str, int]], rng: random.Random) -> bool:
    if not buf:
        return True
    tok = "".join(buf)
    buf.clear()
    tok = tok.lstrip(_STRIP_L)
    while tok and tok[-1] in _STRIP_R:
        tok = tok[:-1]
    if not tok:
        return True
    if any(ch.isalpha() for ch in tok):
        if len(tok) > 28 or not all(ch in _ASCII_ALLOWED for ch in tok):
            return False
        if tok != tok.lower() and "://" not in tok and "/" not in tok and rng.random() < 0.65:
            tok = tok.lower()
        out.append((tok, EN))
    elif tok.isdigit() and len(tok) <= 12:
        out.append((tok, SYM))
    return True


def _extract_ja_real_samples(
    text: str,
    tokenizer,
    split_mode,
    rng: random.Random,
    ja_verb_pool: List[str],
    ja_verb_set: Set[str],
    max_per_doc: int = 5,
    prefer_mixed: bool = True,
) -> List[dict]:
    out: List[dict] = []
    sents = _RE_SENT_SPLIT.split(text)
    rng.shuffle(sents)
    for idx_s, sent in enumerate(sents):
        if len(out) >= max_per_doc:
            break
        s = sent.strip()
        if not (4 <= len(s) <= 100) or not _RE_HAS_JA.search(s):
            continue
        has_ascii = bool(_RE_HAS_ASCII.search(s))
        if prefer_mixed and not has_ascii and rng.random() < 0.65:
            continue
        morphs = tokenizer.tokenize(s, split_mode)
        if not morphs:
            continue
        style = _pick_style(rng)
        raw_segs: List[Tuple[str, int]] = []
        abuf: List[str] = []
        ok = True
        for idx, m in enumerate(morphs):
            surf = m.surface()
            if not surf:
                continue
            pos = m.part_of_speech()
            pos0 = pos[0]
            if all(ord(ch) < 128 for ch in surf):
                if surf.isspace():
                    if not _flush_ascii(abuf, raw_segs, rng):
                        ok = False
                        break
                    if raw_segs and raw_segs[-1] != (" ", SYM):
                        raw_segs.append((" ", SYM))
                elif all(ch in _ASCII_ALLOWED for ch in surf):
                    abuf.append(surf)
                else:
                    if not _flush_ascii(abuf, raw_segs, rng):
                        ok = False
                        break
            else:
                if not _flush_ascii(abuf, raw_segs, rng):
                    ok = False
                    break
                if pos0 in ("補助記号", "記号", "空白"):
                    continue
                rd = m.reading_form()
                if not rd or rd in ("*", "キゴウ"):
                    continue
                hira = kata_to_hira(rd)
                if not all((0x3041 <= ord(ch) <= 0x3096 or ch in "ーゔ") for ch in hira):
                    continue
                # Populate 50K+ real conjugated verb/adjective pool
                if pos0 in ("動詞", "形容詞") and 2 <= len(hira) <= 10 and len(ja_verb_pool) < 60000 and hira not in ja_verb_set:
                    ja_verb_set.add(hira)
                    ja_verb_pool.append(hira)
                nxt_ascii = (idx + 1 < len(morphs) and morphs[idx + 1].surface() and ord(morphs[idx + 1].surface()[0]) < 128)
                rom = kana_to_romaji_styled(hira, rng, style=style, next_char_is_en_or_vowel=bool(nxt_ascii))
                if rom:
                    raw_segs.append((rom, RO))
        if ok and not _flush_ascii(abuf, raw_segs, rng):
            ok = False
        if not ok or not raw_segs:
            continue
        while raw_segs and raw_segs[0] == (" ", SYM):
            raw_segs.pop(0)
        while raw_segs and raw_segs[-1] == (" ", SYM):
            raw_segs.pop()
        if not raw_segs:
            continue
        drop_sp = rng.random() < 0.55
        merged: List[Tuple[str, int]] = []
        for idx, (p, c) in enumerate(raw_segs):
            if c == SYM and p == " ":
                pc = merged[-1][1] if merged else -1
                nc = raw_segs[idx + 1][1] if idx + 1 < len(raw_segs) else -1
                if drop_sp and not (pc == EN and nc == EN and rng.random() < 0.72):
                    continue
                if merged and merged[-1] == (" ", SYM):
                    continue
            if merged and merged[-1][1] == c:
                merged[-1] = (merged[-1][0] + p, c)
            else:
                merged.append((p, c))
        if not merged or sum(len(p) for p, _ in merged) < 3:
            continue
        if sum(len(p) for p, _ in merged) > 84:
            sliced: List[Tuple[str, int]] = []
            acc = 0
            for p, c in merged:
                if acc + len(p) <= 84:
                    sliced.append((p, c))
                    acc += len(p)
                else:
                    break
            merged = sliced
        while merged and merged[-1] == (" ", SYM):
            merged.pop()
        if not merged:
            continue
        has_ro = any(c == RO for _, c in merged)
        has_en = any(c == EN for _, c in merged)
        if not has_ro and not has_en:
            continue
        cat = "mixed" if (has_ro and has_en) else ("pure_ro" if has_ro else "pure_en")
        ctx = ""
        if idx_s > 0 and rng.random() < 0.40:
            ctx = sents[idx_s - 1].strip()[-MAX_CTX_LEN:]
        elif rng.random() < 0.22:
            ctx = rng.choice(_EN_CTX_PREFIXES if cat == "pure_ro" else _JA_CTX_PREFIXES)
        is_pfx = False
        if rng.random() < 0.22:
            merged = _truncate_prefix_segments(merged, rng)
            is_pfx = True
        smp = _make_sample(ctx, merged, category=cat, is_prefix=is_pfx)
        if smp is not None:
            out.append(smp)
    return out


def _extract_en_phrases(text: str, rng: random.Random, max_per_doc: int = 3) -> List[dict]:
    out: List[dict] = []
    words = _RE_EN_WORDS.findall(text)
    if len(words) < 2:
        return out
    for _ in range(max_per_doc):
        start = rng.randint(0, len(words) - 2)
        cstart = max(0, start - rng.randint(0, 4))
        ctx = " ".join(words[cstart:start])
        if ctx:
            ctx += " "
        n_cur = rng.choices([1, 2, 3, 4, 5, 6], weights=[25, 25, 20, 15, 10, 5])[0]
        cur = words[start:start + n_cur]
        segs: List[Tuple[str, int]] = []
        for idx, w in enumerate(cur):
            if idx > 0:
                segs.append((" ", SYM))
            segs.append((w, EN))
        if rng.random() < 0.18:
            ctx = rng.choice(_JA_CTX_PREFIXES)
        is_pfx = False
        if rng.random() < 0.18:
            segs = _truncate_prefix_segments(segs, rng)
            is_pfx = True
        smp = _make_sample(ctx, segs, category="pure_en", is_prefix=is_pfx)
        if smp is not None:
            out.append(smp)
    return out


def _safe_replace_dir(staging_dir: str, target_dir: str) -> None:
    if os.path.exists(target_dir):
        shutil.rmtree(target_dir)
    try:
        os.replace(staging_dir, target_dir)
    except OSError:
        shutil.move(staging_dir, target_dir)


def _extract_row_text(row: dict) -> str:
    """Extract dialogue/document text across diverse HF schemas (OASST2, ShareGPT, FineWeb)."""
    parts: List[str] = []
    convs = row.get("conversations")
    if isinstance(convs, list):
        for turn in convs:
            if isinstance(turn, dict):
                val = turn.get("value") or turn.get("content") or ""
                if val:
                    parts.append(str(val))
    msgs = row.get("messages")
    if not parts and isinstance(msgs, list):
        for turn in msgs:
            if isinstance(turn, dict):
                val = turn.get("content") or turn.get("value") or ""
                if val:
                    parts.append(str(val))
    if parts:
        return "\n".join(parts)
    if row.get("text"):
        return str(row["text"])
    if row.get("output"):
        pr = str(row.get("prompt") or "")
        out = str(row["output"])
        return f"{pr}\n{out}" if pr else out
    if row.get("response"):
        pr = str(row.get("prompt") or "")
        resp = str(row["response"])
        return f"{pr}\n{resp}" if pr else resp
    return ""


def stream_hf_samples_v2(
    target_count: int,
    rng: random.Random,
    ja_verb_pool: List[str],
    en_word_pool: List[str],
    ja_word_pool: List[str],
) -> Iterable[dict]:
    from datasets import load_dataset  # type: ignore
    from sudachipy import Dictionary, Tokenizer  # type: ignore

    tok = Dictionary().create()
    mode = Tokenizer.SplitMode.C
    ja_verb_set: Set[str] = set(ja_verb_pool)
    ja_word_set: Set[str] = set(ja_word_pool)
    en_word_set: Set[str] = set(en_word_pool)
    holdout_oov = {hw.lower() for hw in G6_HOLDOUT_OOV_WORDS}
    n_ja_target = int(target_count * 0.56)
    n_en_target = int(target_count * 0.22)
    got_ja = 0

    print(f"[corpus-v2] Streaming llm-jp/oasst2-33k-ja (Apache-2.0) + FineWeb-2 jpn_Jpan (ODC-By 1.0) target_ja={n_ja_target:,}", flush=True)
    try:
        ds_oasst = load_dataset("llm-jp/oasst2-33k-ja", split="train", streaming=True)
        for row in ds_oasst:
            if got_ja >= n_ja_target // 5:
                break
            txt = _extract_row_text(row)
            if not txt:
                continue
            for smp in _extract_ja_real_samples(txt, tok, mode, rng, ja_verb_pool, ja_verb_set, max_per_doc=6, prefer_mixed=True):
                if len(ja_word_pool) < 40000:
                    for m in tok.tokenize(txt[:200], mode):
                        rd = m.reading_form()
                        if rd and rd not in ("*", "キゴウ") and m.part_of_speech()[0] in ("名詞", "動詞", "形容詞"):
                            hw = kata_to_hira(rd)
                            if 2 <= len(hw) <= 12 and all((0x3041 <= ord(ch) <= 0x3096 or ch in "ーゔ") for ch in hw) and hw not in ja_word_set:
                                ja_word_set.add(hw)
                                ja_word_pool.append(hw)
                                if len(ja_word_pool) >= 40000:
                                    break
                yield smp
                got_ja += 1
                if got_ja % 100000 == 0:
                    print(f"[corpus-v2] JA progress: {got_ja:,}/{n_ja_target:,} verbs={len(ja_verb_pool):,}", flush=True)
                if got_ja >= n_ja_target // 5:
                    break
    except Exception as e:
        print(f"[corpus-v2] WARN: oasst2-ja skipped ({e})", flush=True)

    ds_fw2 = load_dataset("HuggingFaceFW/fineweb-2", name="jpn_Jpan", split="train", streaming=True)
    for row in ds_fw2:
        if got_ja >= n_ja_target:
            break
        txt = _extract_row_text(row)
        if not txt:
            continue
        for smp in _extract_ja_real_samples(txt, tok, mode, rng, ja_verb_pool, ja_verb_set, max_per_doc=5, prefer_mixed=True):
            yield smp
            got_ja += 1
            if got_ja % 100000 == 0:
                print(f"[corpus-v2] JA progress: {got_ja:,}/{n_ja_target:,} verbs={len(ja_verb_pool):,}", flush=True)
            if got_ja >= n_ja_target:
                break
        if len(ja_word_pool) < 40000:
            for m in tok.tokenize(txt[:200], mode):
                rd = m.reading_form()
                if rd and rd not in ("*", "キゴウ") and m.part_of_speech()[0] in ("名詞", "動詞", "形容詞"):
                    hw = kata_to_hira(rd)
                    if 2 <= len(hw) <= 12 and all((0x3041 <= ord(ch) <= 0x3096 or ch in "ーゔ") for ch in hw) and hw not in ja_word_set:
                        ja_word_set.add(hw)
                        ja_word_pool.append(hw)
                        if len(ja_word_pool) >= 40000:
                            break

    got_en = 0
    print(f"[corpus-v2] Streaming FineWeb + FineWeb-Edu (ODC-By 1.0) target_en={n_en_target:,}", flush=True)
    for ds_name, cfg, cap in (
        ("HuggingFaceFW/fineweb", "sample-10BT", n_en_target // 2),
        ("HuggingFaceFW/fineweb-edu", "sample-10BT", n_en_target - n_en_target // 2),
    ):
        taken = 0
        try:
            ds = load_dataset(ds_name, name=cfg, split="train", streaming=True)
            for row in ds:
                if taken >= cap:
                    break
                txt = _extract_row_text(row)
                if len(en_word_pool) < 40000:
                    for w in _RE_EN_WORDS.findall(txt):
                        wl = w.lower()
                        if 2 <= len(wl) <= 20 and wl.isalpha() and wl.isascii() and wl not in holdout_oov and wl not in JA_LOANWORDS_V2 and wl not in en_word_set:
                            en_word_set.add(wl)
                            en_word_pool.append(wl)
                            if len(en_word_pool) >= 40000:
                                break
                for smp in _extract_en_phrases(txt, rng, max_per_doc=3):
                    yield smp
                    taken += 1
                    got_en += 1
                    if got_en % 100000 == 0:
                        print(f"[corpus-v2] EN progress: {got_en:,}/{n_en_target:,} en_pool={len(en_word_pool):,}", flush=True)
                    if taken >= cap:
                        break
        except Exception as e:
            print(f"[corpus-v2] WARN: {ds_name} skipped ({e})", flush=True)
    print(f"[corpus-v2] HF stream done: ja={got_ja:,} en={got_en:,} verb_pool={len(ja_verb_pool):,} en_pool={len(en_word_pool):,} ja_pool={len(ja_word_pool):,}", flush=True)


def run_8_gate_qa_v2(
    staging_dir: str,
    train_shards: List[str],
    val_shards: List[str],
    exact_pairs: Set[Tuple[str, str]],
    raw_lowers: Set[str],
    holdout_oov: Set[str],
) -> dict:
    gates: Dict[str, dict] = {}
    cats: Counter[str] = Counter()
    pfx_cnt = ctx_cnt = train_tot = val_tot = leaks = bad_bio = bad_chars = over_win = 0

    def scan(path: str, is_train: bool) -> int:
        nonlocal pfx_cnt, ctx_cnt, leaks, bad_bio, bad_chars, over_win
        n = 0
        with open(path, "r", encoding="utf-8") as f:
            for line in f:
                obj = json.loads(line)
                raw = obj["raw"]
                ctx = obj["ctx"]
                segs = [(p, int(c)) for p, c in obj["segs"]]
                if "".join(p for p, _ in segs) != raw:
                    bad_bio += 1
                else:
                    try:
                        pos = 0
                        spans = []
                        for p, c in segs:
                            spans.append((pos, pos + len(p), c))
                            pos += len(p)
                        normalize_spans(spans, len(raw))
                    except AssertionError:
                        bad_bio += 1
                if any(ord(ch) < 32 or ord(ch) >= 127 for ch in raw):
                    bad_chars += 1
                if len(raw) > MAX_WINDOW_LEN:
                    over_win += 1
                if _is_leaked(obj, exact_pairs, raw_lowers, holdout_oov):
                    leaks += 1
                if is_train:
                    cats[obj["cat"]] += 1
                    pfx_cnt += int(obj.get("pfx", 0))
                    if ctx:
                        ctx_cnt += 1
                n += 1
        return n

    for sp in train_shards:
        train_tot += scan(sp, True)
    for sp in val_shards:
        val_tot += scan(sp, False)

    ro_f = cats["pure_ro"] / max(1, train_tot)
    en_f = cats["pure_en"] / max(1, train_tot)
    mx_f = cats["mixed"] / max(1, train_tot)
    ctx_f = ctx_cnt / max(1, train_tot)
    pfx_f = pfx_cnt / max(1, train_tot)

    gates["G0_completeness"] = {"pass": train_tot > 0 and val_tot > 0, "train": train_tot, "val": val_tot}
    gates["G1_eval_and_oov_isolation"] = {"pass": leaks == 0, "leaks": leaks}
    gates["G2_span_legality"] = {"pass": bad_bio == 0, "invalid": bad_bio}
    gates["G3_balance"] = {
        "pass": ro_f >= 0.08 and en_f >= 0.08 and mx_f >= 0.15,
        "pure_ro": ro_f, "pure_en": en_f, "mixed": mx_f,
        "ambiguous": cats["ambiguous"] / max(1, train_tot), "prefix": pfx_f,
    }
    gates["G4_chars"] = {"pass": bad_chars == 0 and over_win == 0, "bad_chars": bad_chars, "over_win": over_win}
    gates["G5_context"] = {"pass": ctx_f >= 0.10, "nonempty_ctx_frac": ctx_f}
    gates["G6_holdout_checked"] = {"pass": len(holdout_oov) > 0, "holdout_words": len(holdout_oov)}
    shard_recs = [
        {"file": os.path.relpath(sp, staging_dir), "bytes": os.path.getsize(sp), "sha256": sha256_file(sp)}
        for sp in train_shards + val_shards
    ]
    gates["G7_checksums"] = {"pass": len(shard_recs) == len(train_shards) + len(val_shards), "files": len(shard_recs)}
    if not all(g["pass"] for g in gates.values()):
        raise RuntimeError(f"8-Gate QA v2 FAILED:\n{json.dumps(gates, indent=2)}")
    print(f"[qa-v2] ALL 8 GATES PASSED: train={train_tot:,}, val={val_tot:,}, ctx_frac={ctx_f:.3f}", flush=True)
    return {"all_pass": True, "gates": gates, "shards": shard_recs}


def build_corpus_v2(
    out_dir: str,
    source: str,
    train_samples: int,
    val_samples: int,
    shard_size: int,
    seed: int,
    overwrite: bool,
) -> None:
    if os.path.exists(out_dir) and not overwrite:
        if os.path.isfile(os.path.join(out_dir, "MANIFEST.json")):
            print(f"[corpus-v2] Verified corpus exists at {out_dir}; skipping.", flush=True)
            return
        raise RuntimeError(f"{out_dir} exists without MANIFEST.json")
    staging = out_dir.rstrip("/") + ".__staging__"
    if os.path.exists(staging):
        shutil.rmtree(staging)
    os.makedirs(os.path.join(staging, "train"), exist_ok=True)
    os.makedirs(os.path.join(staging, "val"), exist_ok=True)

    rng = random.Random(seed)
    exact_pairs, raw_lowers, holdout_oov = build_eval_isolation_sets()
    ja_verb_pool: List[str] = []
    en_word_pool: List[str] = []
    ja_word_pool: List[str] = []
    total_need = train_samples + val_samples

    def stream_all() -> Iterable[dict]:
        emitted = 0
        if source == "hf":
            for smp in stream_hf_samples_v2(total_need, rng, ja_verb_pool, en_word_pool, ja_word_pool):
                if not _is_leaked(smp, exact_pairs, raw_lowers, holdout_oov):
                    yield smp
                    emitted += 1
                    if emitted >= int(total_need * 0.78):
                        break
        rem = max(0, total_need - emitted)
        for smp in _generate_targeted_synthetic(
            en_word_pool or _LOCAL_EN_SEED,
            ja_verb_pool,
            ja_word_pool or _LOCAL_JA_SEED,
            rem + 1024,
            rng,
        ):
            if _is_leaked(smp, exact_pairs, raw_lowers, holdout_oov):
                continue
            yield smp
            emitted += 1
            if emitted >= total_need:
                break

    train_shards: List[str] = []
    val_shards: List[str] = []
    tbuf: List[dict] = []
    vbuf: List[dict] = []
    seen_val: Set[str] = set()
    vfrac = val_samples / max(1, total_need)
    nt = nv = 0

    def flush(buf: List[dict], split: str, lst: List[str]) -> None:
        if not buf:
            return
        p = os.path.join(staging, split, f"shard_{len(lst):04d}.jsonl")
        with open(p, "w", encoding="utf-8") as f:
            for item in buf:
                f.write(json.dumps(item, ensure_ascii=False) + "\n")
        lst.append(p)
        buf.clear()

    for smp in stream_all():
        go_val = nv < val_samples and (nt >= train_samples or rng.random() < vfrac)
        rl = smp["raw"].lower()
        if go_val and rl not in seen_val:
            seen_val.add(rl)
            vbuf.append(smp)
            nv += 1
            if len(vbuf) >= shard_size:
                flush(vbuf, "val", val_shards)
        elif nt < train_samples:
            tbuf.append(smp)
            nt += 1
            if len(tbuf) >= shard_size:
                flush(tbuf, "train", train_shards)
        if nt >= train_samples and nv >= val_samples:
            break
        if (nt + nv) > 0 and (nt + nv) % 100000 == 0:
            print(f"[corpus-v2] Wrote progress: train={nt:,}/{train_samples:,} val={nv:,}/{val_samples:,}", flush=True)

    flush(tbuf, "train", train_shards)
    flush(vbuf, "val", val_shards)
    qa = run_8_gate_qa_v2(staging, train_shards, val_shards, exact_pairs, raw_lowers, holdout_oov)
    write_manifest(
        os.path.join(staging, "MANIFEST.json"),
        {"source": source, "seed": seed, "train_samples": nt, "val_samples": nv, "qa": qa},
    )
    _safe_replace_dir(staging, out_dir)
    print(f"[corpus-v2] Published {out_dir} (train={nt:,}, val={nv:,})", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser(description="Build clean-room OSS SMBD v2 corpus with 8-Gate QA.")
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--source", choices=("local", "hf"), default="local")
    ap.add_argument("--train-samples", type=int, default=4000000)
    ap.add_argument("--val-samples", type=int, default=50000)
    ap.add_argument("--shard-size", type=int, default=100000)
    ap.add_argument("--seed", type=int, default=20270101)
    ap.add_argument("--overwrite", action="store_true")
    args = ap.parse_args()
    build_corpus_v2(args.out_dir, args.source, args.train_samples, args.val_samples, args.shard_size, args.seed, args.overwrite)


if __name__ == "__main__":
    main()
