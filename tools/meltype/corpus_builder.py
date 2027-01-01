"""Permissive-license corpus builder & 8-Gate Atomic QA for SMBD v1.

Supports:
  - `--source local`: Fast offline corpus from in-repo QGIX + SLM1 + templates (for smoke/unit tests).
  - `--source hf`:    Production Colab corpus from strictly permissive HF datasets:
        * HuggingFaceFW/fineweb-2  (jpn_Jpan, ODC-By 1.0, streaming)
        * llm-jp/oasst2-33k-ja     (Apache-2.0)
        * OpenAssistant/oasst2     (Apache-2.0)
        * HuggingFaceFW/fineweb    (EN sample-10BT, ODC-By 1.0, streaming)
      Uses `sudachipy` + `sudachidict_core` (Apache-2.0), lazily imported ONLY in `--source hf`.

Zero AJIMEE / Anthy usage anywhere. Strict input-level leak isolation against ALL eval_gold cases.
Writes JSONL shards into staging dir, runs all 8 QA gates, then atomically renames + emits MANIFEST.json.
"""

from __future__ import annotations

import argparse
from collections import Counter
import json
import os
import random
import re
import shutil
import sys
from typing import Dict, Iterable, List, Optional, Sequence, Set, Tuple

from .eval_gold import EN, RO, SYM, build_gold_eval_cases
from .lexicon_builder import (
    EXPLICIT_DUAL_VALID,
    JA_LOANWORDS,
    TECH_TERMS_CANONICAL,
    SmbdLexicons,
    load_qgix_words,
    load_slm1,
)
from .romaji import hira_ids_to_utf8, kana_to_romaji_styled, kata_to_hira
from .spec import (
    MAX_CTX_LEN,
    MAX_RAW_LEN,
    MAX_WINDOW_LEN,
    is_valid_bio,
    sha256_file,
    spans_to_tags,
    write_manifest,
)

# ---------------------------------------------------------------------------
# Empirical QWERTY 2D proximity keyboard neighbor map (CC0-1.0)
# ---------------------------------------------------------------------------
_QWERTY_ROWS = ("qwertyuiop", "asdfghjkl", "zxcvbnm")
_QWERTY_POS: Dict[str, Tuple[float, float]] = {}
for _r, _row in enumerate(_QWERTY_ROWS):
    _xoff = 0.0 if _r == 0 else (0.25 if _r == 1 else 0.75)
    for _c, _ch in enumerate(_row):
        _QWERTY_POS[_ch] = (float(_c) + _xoff, float(_r))

_QWERTY_NEIGHBORS: Dict[str, List[str]] = {}
for _ch, (_x, _y) in _QWERTY_POS.items():
    nbrs = [
        _o for _o, (_ox, _oy) in _QWERTY_POS.items()
        if _o != _ch and ((_x - _ox) ** 2 + (_y - _oy) ** 2) <= 2.3
    ]
    _QWERTY_NEIGHBORS[_ch] = nbrs


def inject_qwerty_typo(word: str, rng: random.Random) -> str:
    """Apply a realistic single-edit QWERTY typing error preserving alphabetic form."""
    if len(word) < 3:
        return word
    chars = list(word)
    alpha_idxs = [i for i, c in enumerate(chars) if "a" <= c.lower() <= "z"]
    if len(alpha_idxs) < 2:
        return word
    op = rng.random()
    # 40% neighbor substitution, 25% adjacent swap, 20% omission, 15% insertion
    if op < 0.40:
        idx = rng.choice(alpha_idxs)
        lc = chars[idx].lower()
        nbrs = _QWERTY_NEIGHBORS.get(lc)
        if nbrs:
            rep = rng.choice(nbrs)
            chars[idx] = rep.upper() if chars[idx].isupper() else rep
    elif op < 0.65:
        pair_idxs = [i for i in alpha_idxs if i + 1 < len(chars) and chars[i].lower() != chars[i + 1].lower()]
        if pair_idxs:
            idx = rng.choice(pair_idxs)
            chars[idx], chars[idx + 1] = chars[idx + 1], chars[idx]
    elif op < 0.85 and len(chars) >= 4:
        # Avoid deleting position 0 too aggressively (keep boundary cues)
        cand = [i for i in alpha_idxs if i > 0]
        if cand:
            del chars[rng.choice(cand)]
    else:
        idx = rng.choice(alpha_idxs)
        lc = chars[idx].lower()
        nbrs = _QWERTY_NEIGHBORS.get(lc, [lc])
        ins = rng.choice(nbrs)
        pos = idx + (1 if rng.random() < 0.5 else 0)
        chars.insert(pos, ins)
    out = "".join(chars)
    return out if out else word


# ---------------------------------------------------------------------------
# Case-variation helpers for realistic developer/everyday English
# ---------------------------------------------------------------------------
def _apply_case_variation(word: str, rng: random.Random) -> str:
    canon = TECH_TERMS_CANONICAL.get(word.lower())
    r = rng.random()
    if canon and r < 0.45:
        return canon
    if r < 0.85:
        return word.lower()
    if r < 0.94:
        return word[:1].upper() + word[1:].lower()
    if len(word) <= 6:
        return word.upper()
    return word.lower()


_JA_PARTICLES = (
    "は", "が", "を", "に", "で", "の", "と", "も", "へ", "や", "から", "まで",
    "です", "ます", "する", "した", "して", "だ", "だった", "かも", "だけど",
    "ので", "のに", "って", "という", "について", "による", "だけ", "より",
)
_JA_VERBS_END = (
    "つかう", "みる", "かく", "よむ", "おくる", "ひらいた", "つくった", "うごかす",
    "かいはつ", "ほぞん", "へんこう", "さくじょ", "かくにん", "けんさく", "しらべる",
    "じっこう", "しゅうせい", "こうしん", "まとめ", "たいおう", "かいぜん", "きえた",
    "たべた", "いく", "くる", "おわった", "はじめた", "なっていた", "おしえて",
    "たすけて", "ください", "おねがい", "ありがとう", "すみません", "できる", "できない",
    "ほしい", "すき", "きらい", "はやい", "おそい", "すごい", "べんり", "むずかしい",
)
_JA_PREFIXES = (
    "きょうは", "あしたは", "きのう", "いま", "さっき", "つぎの", "まえの", "わたしの",
    "じぶんの", "あたらしい", "ふるい", "この", "その", "あの", "どの", "とても",
    "ちょっと", "ぜんぶ", "すでに", "まだ", "もう", "きっと", "たぶん", "やっぱり",
    "にほんの", "とうきょうで", "かいしゃで", "いえで", "でんしゃで", "ほんとうに",
)
_EN_CONTEXT_PREFIXES = (
    "how ", "how are ", "going ", "go to ", "it was ", "please ", "let's ", "take a ",
    "clean ", "live ", "there is ", "ready to ", "turn it ", "sign ", "look ", "for ",
    "almost ", "tell me ", "need ", "your ", "the ", "next ", "read the ", "that is ",
    "i ", "dark ", "font ", "due ", "hit ", "test ", "code ", "web ", "click ", "auto ",
    "in the ", "on my ", "with ", "from ", "use ", "run ", "build ", "check ", "fix ",
    "update ", "open ", "close ", "save ", "delete ", "create ", "add ", "remove ",
    "you can ", "we should ", "they will ", "is a ", "was not ", "do you ", "did it ",
)
_EXTRA_ALNUM_EN_TOKENS = (
    "gpt4", "gpt4o", "k8s", "i18n", "a11y", "utf8", "utf16", "mp3", "mp4",
    "v1", "v2", "v3", "3d", "2d", "bf16", "fp16", "fp32", "int8", "int4",
    "ktv4", "oauth2", "http2", "http3", "tls13", "s3", "ec2",
)
_EXTRA_OOV_EN_PATTERNS = (
    "shadcn", "llamacpp", "vllm", "ollama", "htmx", "biomejs", "turborepo", "drizzle",
    "vitest", "playwright", "supabase", "cloudflare", "vercel", "trpc", "zod", "bunjs",
    "denojs", "oxlint", "ruff", "uvx", "pixi", "mise", "zed", "helix", "wezterm", "alacritty",
    "kitty", "ghostty", "ripgrep", "fd", "fzf", "bat", "eza", "zoxide", "starship", "jq",
    "yq", "k9s", "argocd", "cilium", "istio", "envoy", "opentelemetry", "duckdb", "polars",
    "pyarrow", "xgboost", "lightgbm", "catboost", "jax", "flax", "triton", "flashattn",
    "rocm", "vulkan", "webgpu", "wasm", "tauri", "electron", "astro", "nuxt", "remix",
    "solidjs", "qwik", "pnpm", "yarn", "eslint", "prettier", "webpack", "esbuild", "rollup",
    "vite", "swc", "postcss", "k8s", "i18n", "l10n", "a11y", "g11n", "m17n", "bf16", "fp16",
    "fp32", "int8", "int4", "fp8", "nvfp4", "mxfp4", "qlora", "dpo", "grpo", "ppo", "sft",
    "mcp", "acp", "sse", "grpc", "quic", "http3", "tls13", "oauth2", "oidc", "saml", "rbac",
    "abac", "cidr", "vpc", "alb", "nlb", "ecs", "eks", "gke", "aks", "s3", "sqs", "sns",
) + _EXTRA_ALNUM_EN_TOKENS
_CODE_PUNCT_SAMPLES = (
    "app/build.gradle", "src/main/cpp/native.cpp", "https://example.org/docs",
    "http://localhost:8080/api", "foo_bar_baz", "max_seq_len", "user_id",
    "get_user_name", "my_config.yaml", "package.json", "CMakeLists.txt",
    "useEffect", "useState", "ViewModel", "RecyclerView", "StateFlow",
    "StringBuilder", "HashMap", "InputConnection", "MainActivity",
    "parseToken", "fetchData", "handleClick", "onCreateView", "buildEngine",
    "dev@example.com", "admin@company.co.jp", "C++", "Next.js", "Node.js",
    "Vue.js", "Nuxt.js", "Three.js", "Express.js", "React.ts", "index.tsx",
)


def _make_sample(
    left_ctx: str,
    segments: List[Tuple[str, int]],
    category: str,
    has_typo: bool = False,
    is_prefix: bool = False,
) -> Optional[dict]:
    segs: List[Tuple[str, int]] = []
    for p, c in segments:
        if not p:
            continue
        if segs and segs[-1][1] == c:
            segs[-1] = (segs[-1][0] + p, c)
        else:
            segs.append((p, c))
    if not segs:
        return None
    raw = "".join(p for p, _ in segs)
    if not raw or len(raw) > MAX_WINDOW_LEN:
        return None
    # Reject control characters
    if any(ord(ch) < 32 or ord(ch) == 127 for ch in raw):
        return None
    ctx = left_ctx[-MAX_CTX_LEN:] if len(left_ctx) > MAX_CTX_LEN else left_ctx
    ctx = "".join(ch for ch in ctx if ord(ch) >= 32 and ord(ch) != 127)
    spans = []
    pos = 0
    for p, c in segs:
        spans.append((pos, pos + len(p), c))
        pos += len(p)
    tags = spans_to_tags(len(raw), spans)
    return {
        "ctx": ctx,
        "raw": raw,
        "segs": [[p, c] for p, c in segs],
        "tags_len": len(tags),
        "cat": category,
        "typo": 1 if has_typo else 0,
        "pfx": 1 if is_prefix else 0,
    }


def _truncate_prefix_segments(
    segments: List[Tuple[str, int]], rng: random.Random
) -> List[Tuple[str, int]]:
    raw_len = sum(len(p) for p, _ in segments)
    if raw_len <= 2:
        return segments
    cut = rng.randint(1, raw_len - 1)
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


def _pick_style(rng: random.Random) -> str:
    r = rng.random()
    if r < 0.60:
        return "hepburn"
    if r < 0.85:
        return "kunrei"
    return "mixed"


# ---------------------------------------------------------------------------
# Strict Eval Isolation Set
# ---------------------------------------------------------------------------
def build_eval_isolation_sets() -> Tuple[Set[Tuple[str, str]], Set[str]]:
    gold = build_gold_eval_cases()
    exact_pairs: Set[Tuple[str, str]] = set()
    raw_lowers: Set[str] = set()
    for c in gold:
        exact_pairs.add((c.left_ctx.lower(), c.raw_ascii.lower()))
        raw_lowers.add(c.raw_ascii.lower())
    return exact_pairs, raw_lowers


def _is_leaked(sample: dict, exact_pairs: Set[Tuple[str, str]], raw_lowers: Set[str]) -> bool:
    rl = sample["raw"].lower()
    if rl in raw_lowers:
        return True
    if (sample["ctx"].lower(), rl) in exact_pairs:
        return True
    return False


# ---------------------------------------------------------------------------
# Synthetic / template generator (used in local mode + as augmentation in hf mode)
# ---------------------------------------------------------------------------
_REAL_DUAL_WORDS = (
    "home", "take", "make", "made", "note", "demo", "node", "are", "you",
    "name", "same", "game", "date", "rate", "base", "site", "mode", "mine",
    "more", "some", "bake", "tame", "mate", "hate", "sake", "kane", "sore",
    "no", "to", "go", "me", "do", "so", "be", "on", "in", "at", "ai",
)
_REAL_JA_AMBIG_TEMPLATES: Dict[str, Tuple[str, ...]] = {
    "home": ("homerareru", "hometa", "homekotoba"),
    "take": ("takenoko", "takebayashi", "taketori"),
    "make": ("makerarenai", "maketa", "makenai"),
    "made": ("ekimadeikimasu", "ashitamade", "kokomade"),
    "note": ("sonote", "konote", "tewonoteru"),
    "demo": ("demoikimasu", "demokuru", "nanidemo"),
    "node": ("nanodeiku", "kurunode", "ikanainode"),
    "are": ("arehadoko", "arewomiru", "arekara"),
    "you": ("youisuru", "youninaru", "youken"),
    "name": ("nameraka", "namenai", "nameru"),
    "same": ("samegairu", "samenai", "samehada"),
    "game": ("umigame", "aogame", "gamegairu"),
    "date": ("sodateru", "dateotoko", "tatedate"),
    "rate": ("arateno", "korareru", "kirarete"),
    "base": ("nobaseru", "tobasete", "kibaseru"),
    "site": ("sitemiru", "sitekuru", "siteiru"),
    "mode": ("kodomodeha", "imamode", "kokomode"),
    "mine": ("minewokoeru", "yamano mine".replace(" ", ""), "minegishi"),
    "more": ("moreru", "morenai", "kigamore"),
    "some": ("someru", "somenai", "somemono"),
    "bake": ("obakegaderu", "bakemono", "bakeru"),
    "tame": ("tameninaru", "tamesuru", "tameshi"),
    "mate": ("matenrou", "mattete", "matteiru"),
    "hate": ("hatenaku", "hatemade", "hatenai"),
    "sake": ("sakewonomu", "sakegaumai", "sakenomi"),
    "kane": ("okanegaaru", "kanewokau", "kanemochi"),
    "sore": ("sorede", "soreha", "sorekara"),
    "no": ("honno", "konohako", "watashino"),
    "to": ("anatato", "tomodachi", "tokidoki"),
    "go": ("gogonokaigi", "gohannwo", "gokai"),
    "me": ("amegafuru", "kamenoko", "megane"),
    "do": ("dorega", "dokode", "doushite"),
    "so": ("soreha", "sokohe", "soshite"),
    "be": ("tabemono", "subete", "kabe"),
    "on": ("ongaku", "onaji", "onsen"),
    "in": ("inuhakawaii", "inaka", "inochi"),
    "at": ("atama", "atarashii", "ato"),
    "ai": ("ainouta", "aisatsu", "aite"),
}


def generate_synthetic_samples(
    qgix_words: Sequence[Tuple[str, int]],
    ja_words_hira: Sequence[str],
    count: int,
    rng: random.Random,
) -> Iterable[dict]:
    en_freq_words = [w for w, cost in qgix_words if cost <= 6200 and 2 <= len(w) <= 18]
    en_all_words = [w for w, _ in qgix_words if 2 <= len(w) <= 20]
    tech_words = list(TECH_TERMS_CANONICAL.keys())
    loan_words = [w for w in JA_LOANWORDS]
    dual_words = list(_REAL_DUAL_WORDS)
    ja_pool = [w for w in ja_words_hira if 2 <= len(w) <= 9]
    if not en_freq_words:
        en_freq_words = tech_words
    if not ja_pool:
        ja_pool = ["きょうは", "にほんご", "へんかん", "かいぎ", "がっこう", "でんしゃ"]

    def pick_en(prefer_tech: bool = False, prefer_lower: bool = False) -> str:
        r = rng.random()
        if prefer_tech and r < 0.45:
            tok = rng.choice(_EXTRA_ALNUM_EN_TOKENS) if rng.random() < 0.28 else rng.choice(tech_words)
        elif r < 0.14:
            tok = rng.choice(tech_words)
        elif r < 0.22:
            tok = rng.choice(_EXTRA_OOV_EN_PATTERNS)
        elif r < 0.28:
            tok = rng.choice(_CODE_PUNCT_SAMPLES)
        elif r < 0.80:
            tok = rng.choice(en_freq_words)
        else:
            tok = rng.choice(en_all_words)
        if prefer_lower and "://" not in tok and "/" not in tok and rng.random() < 0.80:
            return tok.lower()
        return _apply_case_variation(tok, rng)

    def pick_ja_romaji(style: str, next_is_en: bool = False) -> str:
        n_toks = rng.choices([1, 2, 3], weights=[45, 38, 17])[0]
        parts = []
        for idx in range(n_toks):
            k = rng.choice(ja_pool)
            parts.append(kana_to_romaji_styled(k, rng, style=style, next_char_is_en_or_vowel=(next_is_en and idx == n_toks - 1)))
        return "".join(parts)

    generated = 0
    while generated < count:
        r = rng.random()
        style = _pick_style(rng)
        segs: List[Tuple[str, int]] = []
        ctx = ""
        cat = "mixed"
        has_typo = False

        if r < 0.26:
            # Pure JA Romaji (incl. loanwords inside JA sentences)
            cat = "pure_ro"
            if rng.random() < 0.25:
                ctx = rng.choice(["こんにちは、", "今日は", "えーと、", "確認：", ""])
            if rng.random() < 0.22 and loan_words:
                lw = rng.choice(loan_words)
                p = kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style)
                v = kana_to_romaji_styled(rng.choice(_JA_VERBS_END), rng, style=style)
                segs = [(lw + p + (v if rng.random() < 0.6 else ""), RO)]
            else:
                pref = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style) if rng.random() < 0.4 else ""
                body = pick_ja_romaji(style=style)
                suf = kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style) if rng.random() < 0.5 else ""
                segs = [(pref + body + suf, RO)]
            if rng.random() < 0.16:
                segs = [(inject_qwerty_typo(segs[0][0], rng), RO)]
                has_typo = True

        elif r < 0.46:
            # Pure EN & Tech (including multi-word left_ctx!)
            cat = "pure_en"
            sub = rng.random()
            if sub < 0.20:
                ctx = rng.choice(_EN_CONTEXT_PREFIXES)
                w = rng.choice(dual_words) if rng.random() < 0.55 else pick_en()
                segs = [(w, EN)]
            elif sub < 0.34:
                # 2-word EN phrase
                w1 = pick_en()
                w2 = pick_en()
                segs = [(w1, EN), (" ", SYM), (w2, EN)]
            elif sub < 0.56:
                # Code / URL / CamelCase / alnum / OOV
                roll = rng.random()
                if roll < 0.45:
                    w = rng.choice(_CODE_PUNCT_SAMPLES)
                elif roll < 0.72:
                    w = rng.choice(_EXTRA_ALNUM_EN_TOKENS)
                else:
                    w = rng.choice(_EXTRA_OOV_EN_PATTERNS)
                segs = [(w, EN)]
            else:
                w = pick_en(prefer_tech=True)
                segs = [(w, EN)]
            if rng.random() < 0.18:
                idx_en = [i for i, (_, c) in enumerate(segs) if c == EN]
                ti = rng.choice(idx_en)
                if len(segs[ti][0]) >= 4 and "/" not in segs[ti][0] and "@" not in segs[ti][0]:
                    segs[ti] = (inject_qwerty_typo(segs[ti][0], rng), EN)
                    has_typo = True

        elif r < 0.88:
            # Mixed code-switching (concatenated + spaced + digits + 'n' boundary + multi-switch + tech/code)
            cat = "mixed"
            pattern = rng.randint(0, 7)
            spaced = rng.random() < 0.20
            if pattern == 0:
                # <RO><EN><RO>
                ro1 = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style, next_char_is_en_or_vowel=True)
                en1 = pick_en(prefer_tech=True, prefer_lower=True)
                p = kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style)
                v = kana_to_romaji_styled(rng.choice(_JA_VERBS_END), rng, style=style) if rng.random() < 0.7 else ""
                if spaced:
                    segs = [(ro1, RO), (" ", SYM), (en1, EN), (" ", SYM), (p + v, RO)]
                else:
                    segs = [(ro1, RO), (en1, EN), (p + v, RO)]
            elif pattern == 1:
                # <EN><particle><verb>
                en1 = pick_en(prefer_tech=True, prefer_lower=True)
                p = kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style)
                v = kana_to_romaji_styled(rng.choice(_JA_VERBS_END), rng, style=style) if rng.random() < 0.8 else ""
                segs = [(en1, EN), (p + v, RO)]
            elif pattern == 2:
                # <RO><EN> (including 'n' ending into EN!)
                ro1 = pick_ja_romaji(style=style, next_is_en=True)
                if rng.random() < 0.25 and not ro1.endswith("n"):
                    ro1 += "n"
                en1 = pick_en(prefer_tech=True, prefer_lower=True)
                segs = [(ro1, RO), (en1, EN)]
            elif pattern == 3:
                # <en1><p1><en2><p2+verb> (lowercase-heavy multi-switch!)
                en1 = pick_en(prefer_tech=True, prefer_lower=True)
                p1 = kana_to_romaji_styled(rng.choice(("で", "に", "の", "と", "を", "が", "は", "から", "して")), rng, style=style)
                en2 = pick_en(prefer_tech=True, prefer_lower=True)
                p2 = kana_to_romaji_styled(rng.choice(("で", "に", "の", "と", "を", "が", "は", "する", "した", "して")), rng, style=style)
                v = kana_to_romaji_styled(rng.choice(_JA_VERBS_END), rng, style=style) if p2 not in ("する", "した", "して") and rng.random() < 0.75 else ""
                segs = [(en1, EN), (p1, RO), (en2, EN), (p2 + v, RO)]
            elif pattern == 4:
                # Digits + RO + EN
                num = str(rng.choice([2024, 2025, 2026, 100, 50, 3, 4, 8, 16, 32, 64, 128]))
                ro_u = kana_to_romaji_styled(rng.choice(["ねん", "がつ", "にち", "えん", "じ", "かい", "こ", "ばい"]), rng, style=style)
                en1 = pick_en(prefer_tech=True, prefer_lower=True)
                segs = [(num, SYM), (ro_u, RO), (en1, EN)] if rng.random() < 0.5 else [(en1, EN), (ro_u, RO)]
            elif pattern == 5:
                # Multi-word EN inside JA sentence
                ro1 = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style)
                en1 = pick_en(prefer_tech=True, prefer_lower=True)
                en2 = pick_en(prefer_tech=True, prefer_lower=True)
                p = kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style)
                segs = [(ro1, RO), (en1, EN), (" ", SYM), (en2, EN), (p, RO)]
            elif pattern == 6:
                if rng.random() < 0.5:
                    # <en1><particle><en2> (no trailing verb, e.g. tailwinddestyling)
                    en1 = pick_en(prefer_tech=True, prefer_lower=True)
                    p1 = kana_to_romaji_styled(rng.choice(("で", "に", "の", "と", "を")), rng, style=style)
                    en2 = pick_en(prefer_tech=True, prefer_lower=True)
                    segs = [(en1, EN), (p1, RO), (en2, EN)]
                else:
                    # <en1><en2><particle><en3><verb> (e.g. linuxservernisshsuru)
                    en1 = pick_en(prefer_tech=True, prefer_lower=True)
                    en2 = pick_en(prefer_tech=True, prefer_lower=True)
                    p1 = kana_to_romaji_styled(rng.choice(("で", "に", "の", "を")), rng, style=style)
                    en3 = pick_en(prefer_tech=True, prefer_lower=True)
                    v = kana_to_romaji_styled(rng.choice(("する", "した", "して", "をみる", "をよむ", "をかく", "をつかう")), rng, style=style)
                    segs = [(en1 + en2, EN), (p1, RO), (en3, EN), (v, RO)]
            else:
                # Code / URL / snake_case / alnum mixed with Japanese (consistently EN!)
                tech_tok = rng.choice(_CODE_PUNCT_SAMPLES + _EXTRA_ALNUM_EN_TOKENS + ("wi-fi", "utf-8", "c++", "next.js", "node.js"))
                p = kana_to_romaji_styled(rng.choice(("を", "で", "に", "の", "が", "は")), rng, style=style)
                v = kana_to_romaji_styled(rng.choice(_JA_VERBS_END), rng, style=style) if rng.random() < 0.8 else ""
                if rng.random() < 0.35:
                    pref = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style)
                    segs = [(pref, RO), (tech_tok, EN), (p + v, RO)]
                else:
                    segs = [(tech_tok, EN), (p + v, RO)]

            if rng.random() < 0.22:
                # Inject QWERTY typo on one span (preserving boundaries)
                cand_idxs = [i for i, (t, c) in enumerate(segs) if c in (RO, EN) and len(t) >= 4 and "/" not in t]
                if cand_idxs:
                    ti = rng.choice(cand_idxs)
                    segs[ti] = (inject_qwerty_typo(segs[ti][0], rng), segs[ti][1])
                    has_typo = True

        else:
            # Ambiguous dual-valid contrastive mining (using real Japanese only!)
            cat = "ambiguous"
            dw = rng.choice(dual_words)
            if rng.random() < 0.5:
                # EN context
                if rng.random() < 0.55:
                    ctx = rng.choice(_EN_CONTEXT_PREFIXES)
                    segs = [(dw, EN)]
                else:
                    en2 = pick_en(prefer_tech=True, prefer_lower=True)
                    segs = [(dw, EN), (en2, EN)] if rng.random() < 0.4 else [(dw, EN), (" ", SYM), (en2, EN)]
            else:
                # Genuine JA context containing dw
                ja_tems = _REAL_JA_AMBIG_TEMPLATES.get(dw)
                if ja_tems:
                    segs = [(rng.choice(ja_tems), RO)]
                else:
                    p = kana_to_romaji_styled(rng.choice(_JA_PARTICLES), rng, style=style)
                    pref = kana_to_romaji_styled(rng.choice(_JA_PREFIXES), rng, style=style)
                    segs = [(pref + dw + p, RO)]

        is_prefix = False
        if rng.random() < 0.24:
            segs = _truncate_prefix_segments(segs, rng)
            is_prefix = True

        sample = _make_sample(ctx, segs, category=cat, has_typo=has_typo, is_prefix=is_prefix)
        if sample is not None:
            generated += 1
            yield sample


# ---------------------------------------------------------------------------
# HuggingFace Permissive Real-Corpus Streaming (lazy imports!)
# ---------------------------------------------------------------------------
_RE_HAS_JA = re.compile(r"[\u3040-\u30FF\u4E00-\u9FFF]")
_RE_ASCII_RUN = re.compile(r"[A-Za-z][A-Za-z0-9'_./+-]{0,28}")
_RE_SENT_SPLIT = re.compile(r"[。！？\n]+")


_ASCII_TOKEN_ALLOWED = set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'_./:+@-#")
_ASCII_STRIP_LEADING = ":;,()[]{}<>\"'._/-+@#"
_ASCII_STRIP_TRAILING = ":;,()[]{}<>\"'.-_/"


def _flush_ascii_run(buf: List[str], raw_segs: List[Tuple[str, int]], rng: random.Random) -> bool:
    """Coalesce buffered pure-ASCII morphemes into a single EN or SYM token. Returns False if token invalid."""
    if not buf:
        return True
    tok = "".join(buf)
    buf.clear()
    # Preserve c++ / c# endings while stripping stray boundary punctuation
    tok = tok.lstrip(_ASCII_STRIP_LEADING)
    while tok and tok[-1] in _ASCII_STRIP_TRAILING:
        tok = tok[:-1]
    if not tok:
        return True
    if any(ch.isalpha() for ch in tok):
        if len(tok) > 28:
            return False
        if not all(ch in _ASCII_TOKEN_ALLOWED for ch in tok):
            return False
        if tok != tok.lower() and "://" not in tok and "/" not in tok and rng.random() < 0.65:
            tok = tok.lower()
        raw_segs.append((tok, EN))
    elif tok.isdigit() and len(tok) <= 12:
        raw_segs.append((tok, SYM))
    return True


def _truncate_ro_cleanly(text: str, max_len: int) -> str:
    if len(text) <= max_len:
        return text
    for i in range(max_len - 1, max(7, max_len - 16), -1):
        if text[i] in "aiueon":
            return text[:i + 1]
    return text[:max_len]


def _extract_ja_mixed_from_text(
    text: str,
    tokenizer,
    split_mode,
    rng: random.Random,
    max_per_doc: int = 4,
) -> List[dict]:
    """Tokenize authentic Japanese/mixed text with SudachiPy (Apache-2.0) into SMBD samples."""
    out: List[dict] = []
    sents = _RE_SENT_SPLIT.split(text)
    rng.shuffle(sents)
    for sent in sents:
        if len(out) >= max_per_doc:
            break
        s = sent.strip()
        if not (4 <= len(s) <= 80):
            continue
        if not _RE_HAS_JA.search(s):
            continue
        morphemes = tokenizer.tokenize(s, split_mode)
        if not morphemes:
            continue
        style = _pick_style(rng)
        # Convert morphemes into contiguous (piece, lang) segments, coalescing ASCII runs
        raw_segs: List[Tuple[str, int]] = []
        ascii_buf: List[str] = []
        ok_sent = True
        for idx, m in enumerate(morphemes):
            surf = m.surface()
            if not surf:
                continue
            pos0 = m.part_of_speech()[0]
            if all(ord(ch) < 128 for ch in surf):
                if surf.isspace():
                    if not _flush_ascii_run(ascii_buf, raw_segs, rng):
                        ok_sent = False
                        break
                    if raw_segs and raw_segs[-1] != (" ", SYM):
                        raw_segs.append((" ", SYM))
                elif all(ch in _ASCII_TOKEN_ALLOWED for ch in surf):
                    ascii_buf.append(surf)
                else:
                    if not _flush_ascii_run(ascii_buf, raw_segs, rng):
                        ok_sent = False
                        break
                    # Split mixed delimiter ASCII fragments safely (e.g. `,` or `)` inside token)
                    cur_part: List[str] = []
                    for ch in surf:
                        if ch in _ASCII_TOKEN_ALLOWED:
                            cur_part.append(ch)
                        else:
                            if not _flush_ascii_run(cur_part, raw_segs, rng):
                                ok_sent = False
                                break
                            if ch.isspace() and raw_segs and raw_segs[-1] != (" ", SYM):
                                raw_segs.append((" ", SYM))
                    if not ok_sent:
                        break
                    if cur_part and not _flush_ascii_run(cur_part, raw_segs, rng):
                        ok_sent = False
                        break
            else:
                if not _flush_ascii_run(ascii_buf, raw_segs, rng):
                    ok_sent = False
                    break
                if pos0 in ("補助記号", "記号", "空白"):
                    continue
                reading = m.reading_form()
                if not reading or reading in ("*", "キゴウ"):
                    continue
                hira = kata_to_hira(reading)
                if not all((0x3041 <= ord(ch) <= 0x3096 or ch in "ーゔ") for ch in hira):
                    continue
                next_is_ascii = (
                    idx + 1 < len(morphemes)
                    and morphemes[idx + 1].surface()
                    and ord(morphemes[idx + 1].surface()[0]) < 128
                )
                rom = kana_to_romaji_styled(hira, rng, style=style, next_char_is_en_or_vowel=bool(next_is_ascii))
                if rom:
                    raw_segs.append((rom, RO))
        if ok_sent and not _flush_ascii_run(ascii_buf, raw_segs, rng):
            ok_sent = False
        if not ok_sent or not raw_segs:
            continue

        # Trim leading/trailing spaces
        while raw_segs and raw_segs[0] == (" ", SYM):
            raw_segs.pop(0)
        while raw_segs and raw_segs[-1] == (" ", SYM):
            raw_segs.pop()
        if not raw_segs:
            continue

        # Merge adjacent same-lang segments (keep single space between two EN words ~70% of the time)
        drop_spaces = rng.random() < 0.55
        merged: List[Tuple[str, int]] = []
        for idx, (p, c) in enumerate(raw_segs):
            if c == SYM and p == " ":
                prev_cls = merged[-1][1] if merged else -1
                next_cls = raw_segs[idx + 1][1] if idx + 1 < len(raw_segs) else -1
                keep_en_space = (prev_cls == EN and next_cls == EN and rng.random() < 0.70)
                if drop_spaces and not keep_en_space:
                    continue
                if merged and merged[-1] == (" ", SYM):
                    continue
            if merged and merged[-1][1] == c:
                merged[-1] = (merged[-1][0] + p, c)
            else:
                merged.append((p, c))

        if not merged:
            continue

        # Clean window slicing <= 56 chars (never drop silently > MAX_WINDOW_LEN!)
        total_len = sum(len(p) for p, _ in merged)
        if total_len < 3:
            continue
        if total_len > 56:
            has_both = any(c == RO for _, c in merged) and any(c == EN for _, c in merged)
            start_idx = 0
            if has_both:
                trans_idxs = [i for i in range(1, len(merged)) if merged[i][1] != merged[i - 1][1] and merged[i][1] in (RO, EN)]
                if trans_idxs:
                    pick = rng.choice(trans_idxs)
                    start_idx = max(0, pick - 1)
            sliced: List[Tuple[str, int]] = []
            acc = 0
            for p, c in merged[start_idx:]:
                if acc + len(p) <= 56:
                    sliced.append((p, c))
                    acc += len(p)
                elif c == RO and acc < 40:
                    rem_cap = 56 - acc
                    trunc = _truncate_ro_cleanly(p, min(rem_cap, rng.randint(18, 52)))
                    if trunc:
                        sliced.append((trunc, RO))
                        acc += len(trunc)
                    break
                else:
                    if acc >= 4:
                        break
                    if c == RO:
                        trunc = _truncate_ro_cleanly(p, rng.randint(18, 52))
                        if trunc:
                            sliced.append((trunc, RO))
                            acc += len(trunc)
                    break
            merged = sliced

        # Strip leading/trailing spaces after slicing and ensure <= MAX_WINDOW_LEN
        while merged and merged[0] == (" ", SYM):
            merged.pop(0)
        while merged and merged[-1] == (" ", SYM):
            merged.pop()
        if not merged:
            continue
        total_len = sum(len(p) for p, _ in merged)
        if not (3 <= total_len <= MAX_WINDOW_LEN):
            continue

        has_ro = any(c == RO for _, c in merged)
        has_en = any(c == EN for _, c in merged)
        if not has_ro and not has_en:
            continue
        cat = "mixed" if (has_ro and has_en) else ("pure_ro" if has_ro else "pure_en")
        has_typo = False
        if rng.random() < 0.17:
            cidxs = [i for i, (p, c) in enumerate(merged) if c in (RO, EN) and len(p) >= 4]
            if cidxs:
                ti = rng.choice(cidxs)
                merged[ti] = (inject_qwerty_typo(merged[ti][0], rng), merged[ti][1])
                has_typo = True
        is_prefix = False
        if rng.random() < 0.22:
            merged = _truncate_prefix_segments(merged, rng)
            is_prefix = True

        sample = _make_sample("", merged, category=cat, has_typo=has_typo, is_prefix=is_prefix)
        if sample is not None:
            out.append(sample)
    return out


def _extract_en_from_text(text: str, rng: random.Random, max_per_doc: int = 3) -> List[dict]:
    out: List[dict] = []
    words = _RE_ASCII_RUN.findall(text)
    if len(words) < 2:
        return out
    for _ in range(max_per_doc):
        if len(words) < 2:
            break
        start = rng.randint(0, len(words) - 2)
        ctx_start = max(0, start - rng.randint(0, 3))
        ctx = " ".join(words[ctx_start:start])
        if ctx:
            ctx += " "
        n_cur = rng.choices([1, 2, 3], weights=[55, 30, 15])[0]
        cur_words = words[start:start + n_cur]
        segs: List[Tuple[str, int]] = []
        for idx, w in enumerate(cur_words):
            if idx > 0:
                segs.append((" ", SYM))
            segs.append((w, EN))
        has_typo = False
        if rng.random() < 0.16:
            cidxs = [i for i, (p, c) in enumerate(segs) if c == EN and len(p) >= 4 and "/" not in p]
            if cidxs:
                ti = rng.choice(cidxs)
                segs[ti] = (inject_qwerty_typo(segs[ti][0], rng), EN)
                has_typo = True
        is_prefix = False
        if rng.random() < 0.18:
            segs = _truncate_prefix_segments(segs, rng)
            is_prefix = True
        sample = _make_sample(ctx, segs, category="pure_en", has_typo=has_typo, is_prefix=is_prefix)
        if sample is not None:
            out.append(sample)
    return out


def stream_hf_samples(target_count: int, rng: random.Random) -> Iterable[dict]:
    # Lazy imports ONLY here so train/export/eval never depend on datasets/sudachipy!
    from datasets import load_dataset  # type: ignore
    from sudachipy import Dictionary, Tokenizer  # type: ignore

    tok = Dictionary().create()
    mode = Tokenizer.SplitMode.C

    # Budgets: ~40% oasst2-ja + fineweb-2 JA/mixed, ~20% fineweb EN, ~40% controlled mixed/ambiguous synthetic
    n_real_ja = int(target_count * 0.42)
    n_real_en = int(target_count * 0.18)

    got_ja = 0
    print(f"[corpus-hf] Streaming llm-jp/oasst2-33k-ja (Apache-2.0) + FineWeb-2 jpn_Jpan (ODC-By 1.0), target={n_real_ja:,}", flush=True)
    try:
        ds_oasst = load_dataset("llm-jp/oasst2-33k-ja", split="train", streaming=True)
        for row in ds_oasst:
            if got_ja >= n_real_ja // 4:
                break
            text = str(row.get("text") or row.get("output") or "")
            if not text:
                continue
            for smp in _extract_ja_mixed_from_text(text, tok, mode, rng, max_per_doc=5):
                yield smp
                got_ja += 1
                if got_ja >= n_real_ja // 4:
                    break
    except Exception as e:
        print(f"[corpus-hf] WARN: oasst2-ja stream unavailable ({e}), continuing with FineWeb-2", flush=True)

    ds_fw2 = load_dataset("HuggingFaceFW/fineweb-2", name="jpn_Jpan", split="train", streaming=True)
    for row in ds_fw2:
        if got_ja >= n_real_ja:
            break
        text = str(row.get("text") or "")
        if not text:
            continue
        for smp in _extract_ja_mixed_from_text(text, tok, mode, rng, max_per_doc=4):
            yield smp
            got_ja += 1
            if got_ja >= n_real_ja:
                break

    got_en = 0
    print(f"[corpus-hf] Streaming HuggingFaceFW/fineweb sample-10BT (ODC-By 1.0), target={n_real_en:,}", flush=True)
    ds_en = load_dataset("HuggingFaceFW/fineweb", name="sample-10BT", split="train", streaming=True)
    for row in ds_en:
        if got_en >= n_real_en:
            break
        text = str(row.get("text") or "")
        if not text:
            continue
        for smp in _extract_en_from_text(text, rng, max_per_doc=3):
            yield smp
            got_en += 1
            if got_en >= n_real_en:
                break

    print(f"[corpus-hf] Real streams complete: ja_mixed={got_ja:,}, en={got_en:,}", flush=True)


# ---------------------------------------------------------------------------
# 8-Gate Atomic QA-Before-Publish
# ---------------------------------------------------------------------------
def run_8_gate_qa(
    staging_dir: str,
    lexicon_path: str,
    train_shards: List[str],
    val_shards: List[str],
    exact_eval_pairs: Set[Tuple[str, str]],
    eval_raw_lowers: Set[str],
) -> dict:
    gates: Dict[str, dict] = {}
    cat_counts: Counter[str] = Counter()
    typo_count = 0
    pfx_count = 0
    nonempty_ctx = 0
    train_total = 0
    val_total = 0
    leaks = 0
    invalid_bio = 0
    bad_chars = 0
    over_window = 0
    kigou_count = 0

    def audit_shard(path: str, is_train: bool) -> int:
        nonlocal typo_count, pfx_count, nonempty_ctx, leaks, invalid_bio, bad_chars, over_window, kigou_count
        cnt = 0
        with open(path, "r", encoding="utf-8") as f:
            for line in f:
                obj = json.loads(line)
                raw = obj["raw"]
                ctx = obj["ctx"]
                segs = [(p, int(c)) for p, c in obj["segs"]]
                # Reconstruct & validate BIO
                if "".join(p for p, _ in segs) != raw:
                    invalid_bio += 1
                else:
                    spans = []
                    pos = 0
                    for p, c in segs:
                        spans.append((pos, pos + len(p), c))
                        pos += len(p)
                    tags = spans_to_tags(len(raw), spans)
                    if not is_valid_bio(tags):
                        invalid_bio += 1
                if any(ord(ch) < 32 or ord(ch) == 127 for ch in raw):
                    bad_chars += 1
                if len(raw) > MAX_WINDOW_LEN:
                    over_window += 1
                if "kigou" in raw.lower():
                    kigou_count += 1
                if is_train:
                    if (ctx.lower(), raw.lower()) in exact_eval_pairs or raw.lower() in eval_raw_lowers:
                        leaks += 1
                    cat_counts[obj["cat"]] += 1
                    typo_count += int(obj.get("typo", 0))
                    pfx_count += int(obj.get("pfx", 0))
                    if ctx:
                        nonempty_ctx += 1
                cnt += 1
        return cnt

    # Gate 0: completeness
    for sp in train_shards:
        train_total += audit_shard(sp, is_train=True)
    for sp in val_shards:
        val_total += audit_shard(sp, is_train=False)
    gates["G0_completeness"] = {
        "pass": train_total > 0 and val_total > 0,
        "train_samples": train_total,
        "val_samples": val_total,
    }

    # Gate 1: strict eval isolation
    gates["G1_eval_isolation"] = {"pass": leaks == 0, "leaks": leaks}

    # Gate 2: BIO legality
    gates["G2_bio_legality"] = {"pass": invalid_bio == 0, "invalid": invalid_bio}

    # Gate 3: category balance (warn/check non-empty across core categories)
    ro_frac = cat_counts["pure_ro"] / max(1, train_total)
    en_frac = cat_counts["pure_en"] / max(1, train_total)
    mx_frac = cat_counts["mixed"] / max(1, train_total)
    gates["G3_balance"] = {
        "pass": (ro_frac >= 0.08 and en_frac >= 0.08 and mx_frac >= 0.15),
        "pure_ro_frac": ro_frac,
        "pure_en_frac": en_frac,
        "mixed_frac": mx_frac,
        "ambiguous_frac": cat_counts["ambiguous"] / max(1, train_total),
        "typo_frac": typo_count / max(1, train_total),
        "prefix_frac": pfx_count / max(1, train_total),
    }

    # Gate 4: char cleanliness + window cap + kigou leak guard
    kigou_frac = kigou_count / max(1, train_total + val_total)
    gates["G4_chars"] = {
        "pass": (bad_chars == 0 and over_window == 0 and kigou_frac < 0.005),
        "bad_chars": bad_chars,
        "over_window": over_window,
        "kigou_count": kigou_count,
        "kigou_frac": kigou_frac,
    }

    # Gate 5: lexicon CRC32 & sanity
    lex = SmbdLexicons.from_container(lexicon_path)
    en_ok = lex.en_trie.exact_lookup([ord(c) for c in "google"])[0] >= 0
    ja_ok = lex.ja_trie.num_words > 100
    gates["G5_lexicon"] = {
        "pass": en_ok and ja_ok,
        "en_words": lex.en_trie.num_words,
        "ja_words": lex.ja_trie.num_words,
    }

    # Gate 6: left_ctx presence
    ctx_frac = nonempty_ctx / max(1, train_total)
    gates["G6_context"] = {"pass": ctx_frac >= 0.02, "nonempty_ctx_frac": ctx_frac}

    # Gate 7: shard checksums
    shard_records = []
    for sp in train_shards + val_shards:
        shard_records.append({
            "file": os.path.relpath(sp, staging_dir),
            "bytes": os.path.getsize(sp),
            "sha256": sha256_file(sp),
        })
    gates["G7_checksums"] = {"pass": len(shard_records) == len(train_shards) + len(val_shards), "files": len(shard_records)}

    all_pass = all(g["pass"] for g in gates.values())
    report = {"all_pass": all_pass, "gates": gates, "shards": shard_records}
    if not all_pass:
        raise RuntimeError(f"8-Gate QA FAILED:\n{json.dumps(report, indent=2)}")
    print(f"[qa] ALL 8 GATES PASSED: train={train_total:,}, val={val_total:,}", flush=True)
    return report


def build_corpus(
    qgix_path: str,
    slm_path: str,
    lexicon_path: str,
    out_dir: str,
    source: str,
    train_samples: int,
    val_samples: int,
    shard_size: int,
    seed: int,
    overwrite: bool,
) -> None:
    if os.path.exists(out_dir):
        if not overwrite:
            manifest = os.path.join(out_dir, "MANIFEST.json")
            if os.path.isfile(manifest):
                print(f"[corpus] Existing verified corpus found at {out_dir}; skipping (use --overwrite to rebuild).", flush=True)
                return
            raise RuntimeError(f"{out_dir} exists without MANIFEST.json; pass --overwrite to replace.")
    staging_dir = out_dir.rstrip("/") + ".__staging__"
    if os.path.exists(staging_dir):
        shutil.rmtree(staging_dir)
    os.makedirs(os.path.join(staging_dir, "train"), exist_ok=True)
    os.makedirs(os.path.join(staging_dir, "val"), exist_ok=True)

    rng = random.Random(seed)
    exact_eval_pairs, eval_raw_lowers = build_eval_isolation_sets()

    qgix_words = load_qgix_words(qgix_path)
    _, _, _, slm_words = load_slm1(slm_path)
    ja_words_hira = [hira_ids_to_utf8(ids) for ids, _ in slm_words if 2 <= len(ids) <= 9]
    rng.shuffle(ja_words_hira)

    total_need = train_samples + val_samples
    seen_val_raw: Set[str] = set()

    def sample_stream() -> Iterable[dict]:
        emitted = 0
        if source == "hf":
            for smp in stream_hf_samples(total_need, rng):
                if not _is_leaked(smp, exact_eval_pairs, eval_raw_lowers):
                    yield smp
                    emitted += 1
                    if emitted >= int(total_need * 0.65):
                        break
        rem = max(0, total_need - emitted)
        for smp in generate_synthetic_samples(qgix_words, ja_words_hira, rem + int(rem * 0.15) + 512, rng):
            if _is_leaked(smp, exact_eval_pairs, eval_raw_lowers):
                continue
            yield smp
            emitted += 1
            if emitted >= total_need:
                break

    train_shards: List[str] = []
    val_shards: List[str] = []
    train_buf: List[dict] = []
    val_buf: List[dict] = []
    val_target_frac = val_samples / max(1, total_need)

    def flush_buf(buf: List[dict], split: str, shard_list: List[str]) -> None:
        if not buf:
            return
        idx = len(shard_list)
        path = os.path.join(staging_dir, split, f"shard_{idx:04d}.jsonl")
        with open(path, "w", encoding="utf-8") as f:
            for item in buf:
                f.write(json.dumps(item, ensure_ascii=False) + "\n")
        shard_list.append(path)
        buf.clear()

    n_train = 0
    n_val = 0
    for smp in sample_stream():
        go_val = (n_val < val_samples) and (
            n_train >= train_samples or (rng.random() < val_target_frac)
        )
        if go_val and smp["raw"].lower() not in seen_val_raw:
            seen_val_raw.add(smp["raw"].lower())
            val_buf.append(smp)
            n_val += 1
            if len(val_buf) >= shard_size:
                flush_buf(val_buf, "val", val_shards)
        elif n_train < train_samples:
            train_buf.append(smp)
            n_train += 1
            if len(train_buf) >= shard_size:
                flush_buf(train_buf, "train", train_shards)
        if n_train >= train_samples and n_val >= val_samples:
            break

    flush_buf(train_buf, "train", train_shards)
    flush_buf(val_buf, "val", val_shards)

    qa_report = run_8_gate_qa(
        staging_dir=staging_dir,
        lexicon_path=lexicon_path,
        train_shards=train_shards,
        val_shards=val_shards,
        exact_eval_pairs=exact_eval_pairs,
        eval_raw_lowers=eval_raw_lowers,
    )
    write_manifest(
        os.path.join(staging_dir, "MANIFEST.json"),
        {
            "source": source,
            "seed": seed,
            "train_samples": n_train,
            "val_samples": n_val,
            "qa": qa_report,
        },
    )

    if os.path.exists(out_dir):
        shutil.rmtree(out_dir)
    os.replace(staging_dir, out_dir)
    print(f"[corpus] Atomically published {out_dir} (train={n_train:,}, val={n_val:,})", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser(description="Build SMBD v1 corpus with 8-Gate Atomic QA.")
    ap.add_argument("--qgix", required=True)
    ap.add_argument("--slm", required=True)
    ap.add_argument("--lexicon", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--source", choices=("local", "hf"), default="local")
    ap.add_argument("--train-samples", type=int, default=20000)
    ap.add_argument("--val-samples", type=int, default=2000)
    ap.add_argument("--shard-size", type=int, default=50000)
    ap.add_argument("--seed", type=int, default=20261231)
    ap.add_argument("--overwrite", action="store_true")
    args = ap.parse_args()

    build_corpus(
        qgix_path=args.qgix,
        slm_path=args.slm,
        lexicon_path=args.lexicon,
        out_dir=args.out_dir,
        source=args.source,
        train_samples=args.train_samples,
        val_samples=args.val_samples,
        shard_size=args.shard_size,
        seed=args.seed,
        overwrite=args.overwrite,
    )


if __name__ == "__main__":
    main()
