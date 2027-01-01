"""Clean-room OSS Micro-LM v2 (EN 4-gram + JA mora 2/3-gram), Canonical Table v2,
and optional Plan B aux LOUDS tries.

STRICT CLEAN-ROOM POLICY:
  NEVER reads `qwerty_glide_index.dat` or `sumire_kana_v1.slm`.
  All production statistics come strictly from permissive OSS sources:
    - HuggingFaceFW/fineweb (ODC-By 1.0)
    - HuggingFaceFW/fineweb-2 jpn_Jpan (ODC-By 1.0)
    - SudachiPy + SudachiDict-core (Apache-2.0, lazily imported ONLY in `--source hf`)
  Offline `--source local` uses only built-in CC0-1.0 seed words for unit/smoke tests.
"""

from __future__ import annotations

import argparse
from collections import Counter, deque
import json
import math
import os
import re
import struct
from typing import Dict, List, Optional, Sequence, Tuple

import numpy as np

from .eval_suite import G6_HOLDOUT_OOV_WORDS
from .romaji import (
    HIRA_BOS_ID,
    HIRA_EOS_ID,
    is_strictly_romaji_parseable,
    kata_to_hira,
    utf8_to_hira_ids,
)
from .spec import (
    EN_4GRAM_SIZE,
    EN_LM_ALPHA_V2,
    EN_META_DUAL_VALID,
    EN_META_FREQ_MASK,
    EN_META_JA_LOAN,
    EN_META_TECH,
    JA_2GRAM_SIZE,
    JA_3GRAM_MAX_ENTRIES,
    JA_LM_ALPHA_V2,
    LM_LOGP_MAX_V2,
    LM_LOGP_MIN_V2,
    en_lm_char_id_v2,
    pad8,
    sha256_file,
    write_manifest,
)

# ---------------------------------------------------------------------------
# Clean-room CC0-1.0 canonical casing display table (display only in Plan A!)
# ---------------------------------------------------------------------------
CANONICAL_DISPLAY_V2: Dict[str, str] = {
    "google": "Google", "github": "GitHub", "gitlab": "GitLab", "iphone": "iPhone",
    "ipad": "iPad", "imac": "iMac", "macbook": "MacBook", "macos": "macOS",
    "ios": "iOS", "ipados": "iPadOS", "watchos": "watchOS", "android": "Android",
    "apple": "Apple", "microsoft": "Microsoft", "windows": "Windows", "linux": "Linux",
    "ubuntu": "Ubuntu", "debian": "Debian", "amazon": "Amazon", "aws": "AWS",
    "azure": "Azure", "gcp": "GCP", "youtube": "YouTube", "twitter": "Twitter",
    "instagram": "Instagram", "facebook": "Facebook", "linkedin": "LinkedIn",
    "reddit": "Reddit", "slack": "Slack", "discord": "Discord", "zoom": "Zoom",
    "teams": "Teams", "notion": "Notion", "figma": "Figma", "jira": "Jira",
    "spotify": "Spotify", "netflix": "Netflix", "dropbox": "Dropbox",
    "openai": "OpenAI", "chatgpt": "ChatGPT", "claude": "Claude", "gemini": "Gemini",
    "anthropic": "Anthropic", "huggingface": "HuggingFace", "colab": "Colab",
    "kaggle": "Kaggle", "wi-fi": "Wi-Fi", "wifi": "Wi-Fi", "bluetooth": "Bluetooth",
    "gmail": "Gmail", "python": "Python", "typescript": "TypeScript",
    "javascript": "JavaScript", "kotlin": "Kotlin", "java": "Java", "rust": "Rust",
    "golang": "Golang", "swift": "Swift", "ruby": "Ruby", "php": "PHP",
    "pytorch": "PyTorch", "tensorflow": "TensorFlow", "numpy": "NumPy",
    "pandas": "Pandas", "scipy": "SciPy", "opencv": "OpenCV", "react": "React",
    "nextjs": "Next.js", "next.js": "Next.js", "vuejs": "Vue.js", "nodejs": "Node.js",
    "node.js": "Node.js", "svelte": "Svelte", "flutter": "Flutter", "gradle": "Gradle",
    "cmake": "CMake", "docker": "Docker", "kubernetes": "Kubernetes",
    "terraform": "Terraform", "redis": "Redis", "kafka": "Kafka", "sqlite": "SQLite",
    "mysql": "MySQL", "postgres": "Postgres", "postgresql": "PostgreSQL",
    "mongodb": "MongoDB", "graphql": "GraphQL", "vscode": "VSCode", "xcode": "Xcode",
    "neovim": "Neovim", "pytest": "pytest", "junit": "JUnit", "viewmodel": "ViewModel",
    "recyclerview": "RecyclerView", "stateflow": "StateFlow", "sharedflow": "SharedFlow",
    "useeffect": "useEffect", "usestate": "useState", "usememo": "useMemo",
    "usecallback": "useCallback", "utf-8": "UTF-8", "utf-16": "UTF-16",
    "utf8": "UTF-8", "utf16": "UTF-16", "onnx": "ONNX", "tflite": "TFLite",
    "gguf": "GGUF", "lora": "LoRA", "qlora": "QLoRA", "bf16": "BF16", "fp16": "FP16",
    "fp32": "FP32", "int8": "INT8", "int4": "INT4", "simd": "SIMD", "neon": "NEON",
    "cuda": "CUDA", "mps": "MPS", "rocm": "ROCm", "vulkan": "Vulkan", "metal": "Metal",
    "oauth": "OAuth", "oauth2": "OAuth2", "jwt": "JWT", "grpc": "gRPC", "rest": "REST",
    "websocket": "WebSocket", "dockerfile": "Dockerfile", "makefile": "Makefile",
    "readme": "README", "markdown": "Markdown", "latex": "LaTeX", "devops": "DevOps",
    "mlops": "MLOps", "cicd": "CI/CD", "saas": "SaaS", "sdk": "SDK", "cli": "CLI",
    "gui": "GUI", "api": "API", "url": "URL", "uri": "URI", "http": "HTTP",
    "https": "HTTPS", "ssh": "SSH", "tcp": "TCP", "udp": "UDP", "dns": "DNS",
    "tls": "TLS", "ssl": "SSL", "vpn": "VPN", "json": "JSON", "jsonl": "JSONL",
    "yaml": "YAML", "toml": "TOML", "xml": "XML", "csv": "CSV", "html": "HTML",
    "css": "CSS", "svg": "SVG", "png": "PNG", "jpg": "JPG", "webp": "WebP",
    "mp4": "MP4", "mp3": "MP3", "pdf": "PDF", "zip": "ZIP", "sql": "SQL",
    "cpu": "CPU", "gpu": "GPU", "tpu": "TPU", "npu": "NPU", "ram": "RAM",
    "vram": "VRAM", "ssd": "SSD", "usb": "USB", "llm": "LLM", "rag": "RAG",
    "nlp": "NLP", "ocr": "OCR", "asr": "ASR", "tts": "TTS", "ime": "IME",
    "jni": "JNI", "ndk": "NDK", "apk": "APK", "ide": "IDE", "pr": "PR",
    "ci": "CI", "cd": "CD", "qa": "QA", "ui": "UI", "ux": "UX", "ai": "AI",
    "ml": "ML", "dl": "DL", "db": "DB", "ip": "IP", "id": "ID", "uuid": "UUID",
    "todo": "TODO", "fixme": "FIXME", "wip": "WIP", "lgtm": "LGTM", "oom": "OOM",
    "gpt4": "GPT-4", "gpt4o": "GPT-4o", "bert": "BERT", "crf": "CRF", "tcn": "TCN",
    "ascii": "ASCII", "unicode": "Unicode", "wasm": "Wasm", "webgpu": "WebGPU",
    "vercel": "Vercel", "cloudflare": "Cloudflare", "supabase": "Supabase",
    "firebase": "Firebase", "stripe": "Stripe", "sentry": "Sentry", "grafana": "Grafana",
    "c++": "C++", "i'm": "I'm", "i've": "I've", "i'll": "I'll", "i'd": "I'd",
}

JA_LOANWORDS_V2 = frozenset({
    "ramen", "anime", "sushi", "karaoke", "manga", "tokyo", "osaka", "kyoto",
    "sensei", "senpai", "emoji", "kimono", "kawaii", "bento", "origami",
    "ninja", "samurai", "tsunami", "sakura", "tanaka", "suzuki", "sato",
    "wasabi", "matcha", "teriyaki", "tempura", "udon", "soba", "sake", "tofu",
    "miso", "kendo", "judo", "sumo", "shogi", "haiku", "kabuki", "bonsai",
    "otaku", "tatami", "futon", "kotatsu", "onsen", "ryokan", "izakaya",
    "shinkansen", "keigo", "romaji", "hiragana", "katakana", "kanji", "furigana",
    "mochi", "dango", "takoyaki", "yakitori", "tonkatsu", "gyoza", "edamame",
    "onigiri", "shogun", "geisha", "torii", "shinto", "shiba", "dojo",
})

DUAL_VALID_V2 = frozenset({
    "home", "take", "make", "made", "note", "code", "demo", "are", "you",
    "no", "to", "go", "me", "do", "he", "so", "be", "we", "in", "on", "at",
    "or", "an", "ai", "mi", "hi", "ha", "de", "ni", "ya", "ka", "ne", "yo",
    "mode", "name", "same", "game", "time", "line", "mine", "more", "some",
    "came", "move", "save", "date", "rate", "case", "base", "site", "size",
    "hope", "zone", "tone", "done", "gone", "none", "one", "ten", "men",
    "run", "fun", "sun", "man", "fan", "sen", "gen", "ken", "min", "bin",
    "pin", "win", "con", "son", "ton", "won", "bake", "cake", "lake", "wake",
    "mate", "hate", "sake", "kane", "tame", "sore", "kore", "dore",
})

# Small built-in CC0-1.0 seed lists strictly for offline `--source local` smoke/unit tests
_LOCAL_EN_SEED: Tuple[str, ...] = (
    "the", "and", "for", "that", "this", "with", "from", "have", "will", "what",
    "when", "where", "which", "about", "there", "their", "would", "could", "should",
    "people", "google", "github", "python", "kotlin", "android", "docker", "linux",
    "react", "typescript", "javascript", "rust", "swift", "java", "macos", "windows",
    "hello", "world", "tomorrow", "because", "today", "please", "check", "clean",
    "code", "home", "make", "take", "made", "note", "demo", "mode", "name", "time",
    "line", "site", "base", "game", "same", "more", "some", "dark", "open", "source",
    "pull", "request", "unit", "test", "build", "merge", "push", "commit", "branch",
    "deploy", "debug", "refactor", "config", "cache", "error", "warning", "readme",
    "server", "client", "network", "database", "query", "model", "token", "layer",
    "memory", "latency", "benchmark", "performance", "architecture", "implementation",
    "optimization", "documentation", "configuration", "synchronization",
    "coffee", "hotel", "camera", "ticket", "lunch", "dinner", "schedule", "budget",
    "password", "music", "movie", "office", "message", "report", "summary", "email",
    "slack", "discord", "notion", "figma", "zoom", "youtube", "apple", "iphone",
    "ipad", "macbook", "api", "url", "http", "https", "json", "yaml", "sql", "cpu",
    "gpu", "ram", "ssd", "llm", "sdk", "cli", "ime", "jni", "ndk", "apk", "ui", "ux",
)
_LOCAL_JA_SEED: Tuple[str, ...] = (
    "わたし", "あなた", "きょう", "あした", "きのう", "にほんご", "えいご", "へんかん",
    "かいぎ", "でんしゃ", "がっこう", "としょかん", "せんせい", "ともだち", "かぞく",
    "しごと", "かいしゃ", "りょこう", "りょうり", "ほん", "てがみ", "がめん", "せってい",
    "もでる", "あぷり", "さーばー", "でーた", "けんさく", "ほぞん", "へんしゅう", "つかう",
    "みる", "かく", "よむ", "おくる", "ひらく", "つくる", "うごかす", "かえる", "けす",
    "へらす", "まなぶ", "とまる", "さがす", "かう", "いく", "くる", "たべる", "のむ",
    "する", "した", "して", "です", "ます", "でした", "ました", "ある", "いる", "なる",
    "できる", "おもう", "いう", "きく", "はなす", "あそぶ", "はたらく", "おわる",
    "ほめられる", "ほめた", "たけのこ", "まけられない", "まけた", "えきまで", "でも",
    "なので", "あれは", "よういする", "なめらか", "さめ", "うみがめ", "そだてる",
    "のばせる", "してみる", "こどもでは", "もれる", "そめる", "おばけ", "ために",
    "はてなく", "さけ", "おかね", "それで", "これは", "それは", "ここ", "そこ",
    "おいしい", "あたらしい", "はやい", "おおきい", "ちいさい", "むずかしい", "かんたん",
)


# ---------------------------------------------------------------------------
# Reference Quantization Helpers (match C++)
# ---------------------------------------------------------------------------
def quantize_logp_u8(lp: float) -> int:
    t = (lp - LM_LOGP_MIN_V2) / (LM_LOGP_MAX_V2 - LM_LOGP_MIN_V2)
    return int(max(0, min(255, round(t * 255.0))))


def dequantize_logp_u8(v: int) -> float:
    return LM_LOGP_MIN_V2 + (float(v) / 255.0) * (LM_LOGP_MAX_V2 - LM_LOGP_MIN_V2)


# ---------------------------------------------------------------------------
# Succinct LOUDS trie (Plan B optional aux dictionary)
# ---------------------------------------------------------------------------
def _pack_bitvector(bits: Sequence[int]) -> Tuple[bytes, int, int, bytes]:
    bit_len = len(bits)
    word_count = (bit_len + 63) >> 6
    big_count = (bit_len + 255) >> 8 if bit_len > 0 else 0
    words = np.zeros(word_count, dtype="<u8")
    big_ranks = np.zeros(big_count, dtype="<i4")
    total_ones = 0
    for i, b in enumerate(bits):
        if (i & 255) == 0:
            big_ranks[i >> 8] = total_ones
        if b:
            words[i >> 6] |= np.uint64(1) << np.uint64(i & 63)
            total_ones += 1
    return words.tobytes(), bit_len, total_ones, big_ranks.tobytes()


def serialize_louds_lexicon(entries: Sequence[Tuple[Sequence[int], int]]) -> bytes:
    """Serialize compact LOUDS succinct trie compatible with C++ `BoundaryLoudsLexicon`."""
    children: List[Dict[int, int]] = [{}]
    node_is_word: List[bool] = [False]
    node_meta: List[int] = [0]

    for seq, meta in entries:
        cur = 0
        for sym in seq:
            s = int(sym)
            if not (0 < s <= 255):
                cur = -1
                break
            nxt = children[cur].get(s)
            if nxt is None:
                nxt = len(children)
                children[cur][s] = nxt
                children.append({})
                node_is_word.append(False)
                node_meta.append(0)
            cur = nxt
        if cur >= 0:
            node_is_word[cur] = True
            node_meta[cur] = int(meta) & 0xFF

    lbs_bits: List[int] = [1, 0]
    labels: List[int] = [0, 0]
    is_word_bits: List[int] = [0]
    word_meta: List[int] = []

    q: deque[int] = deque([0])
    while q:
        u = q.popleft()
        is_w = 1 if node_is_word[u] else 0
        is_word_bits.append(is_w)
        if is_w:
            word_meta.append(node_meta[u])
        items = sorted(children[u].items(), key=lambda kv: kv[0])
        for lbl, child in items:
            lbs_bits.append(1)
            labels.append(lbl)
            q.append(child)
        lbs_bits.append(0)

    num_nodes = len(labels)
    num_words = len(word_meta)
    lbs_words, lbs_len, lbs_ones, lbs_big = _pack_bitvector(lbs_bits)
    isw_words, isw_len, _, isw_big = _pack_bitvector(is_word_bits)
    lbs_word_cnt = len(lbs_words) // 8
    lbs_big_cnt = len(lbs_big) // 4
    isw_big_cnt = len(isw_big) // 4

    buf = bytearray()
    buf.extend(struct.pack(
        "<8I",
        num_nodes, num_words, lbs_len, lbs_ones,
        lbs_word_cnt, lbs_big_cnt, isw_len, isw_big_cnt,
    ))
    buf.extend(lbs_words)
    buf.extend(lbs_big)
    while len(buf) & 7:
        buf.append(0)
    buf.extend(isw_words)
    buf.extend(isw_big)
    while len(buf) & 7:
        buf.append(0)
    buf.extend(bytes(labels))
    while len(buf) & 7:
        buf.append(0)
    buf.extend(bytes(word_meta))
    while len(buf) & 7:
        buf.append(0)
    return bytes(buf)


class LoudsLexiconV2:
    """Python reference reader for `BoundaryLoudsLexicon` sections."""

    def __init__(self, data: bytes):
        if len(data) < 32:
            raise ValueError("LOUDS section too small")
        (
            self.num_nodes,
            self.num_words,
            self.lbs_len,
            self.lbs_ones,
            lbs_word_cnt,
            lbs_big_cnt,
            self.isw_len,
            isw_big_cnt,
        ) = struct.unpack_from("<8I", data, 0)
        pos = 32
        self._lbs_words = np.frombuffer(data, dtype="<u8", count=lbs_word_cnt, offset=pos).copy()
        pos += lbs_word_cnt * 8
        self._lbs_big = np.frombuffer(data, dtype="<i4", count=lbs_big_cnt, offset=pos).copy()
        pos += lbs_big_cnt * 4
        if pos & 7:
            pos += 8 - (pos & 7)
        isw_word_cnt = (self.isw_len + 63) >> 6
        self._isw_words = np.frombuffer(data, dtype="<u8", count=isw_word_cnt, offset=pos).copy()
        pos += isw_word_cnt * 8
        self._isw_big = np.frombuffer(data, dtype="<i4", count=isw_big_cnt, offset=pos).copy()
        pos += isw_big_cnt * 4
        if pos & 7:
            pos += 8 - (pos & 7)
        self._labels = np.frombuffer(data, dtype=np.uint8, count=self.num_nodes, offset=pos).copy()
        pos += self.num_nodes
        if pos & 7:
            pos += 8 - (pos & 7)
        self._word_meta = np.frombuffer(data, dtype=np.uint8, count=self.num_words, offset=pos).copy()
        # Build fast zero-positions cache for Python feature extraction
        lbs_bits = np.unpackbits(self._lbs_words.view(np.uint8), bitorder="little")[:self.lbs_len]
        self._lbs_bits = lbs_bits
        self._zero_positions = np.flatnonzero(lbs_bits == 0)
        self._isw_bits = np.unpackbits(self._isw_words.view(np.uint8), bitorder="little")[:self.isw_len]
        # Build prefix rank1 table on words for O(1) lookup in Python
        self._lbs_word_pop = np.zeros(len(self._lbs_words) + 1, dtype=np.int64)
        for i, w in enumerate(self._lbs_words):
            self._lbs_word_pop[i + 1] = self._lbs_word_pop[i] + int(w).bit_count()
        self._isw_word_pop = np.zeros(len(self._isw_words) + 1, dtype=np.int64)
        for i, w in enumerate(self._isw_words):
            self._isw_word_pop[i + 1] = self._isw_word_pop[i] + int(w).bit_count()

    def _rank1_lbs(self, idx_incl: int) -> int:
        if idx_incl < 0:
            return 0
        wi = idx_incl >> 6
        rem = idx_incl & 63
        cnt = int(self._lbs_word_pop[wi])
        mask = (1 << (rem + 1)) - 1
        cnt += (int(self._lbs_words[wi]) & mask).bit_count()
        return cnt

    def _rank1_isw(self, idx_incl: int) -> int:
        wi = idx_incl >> 6
        rem = idx_incl & 63
        cnt = int(self._isw_word_pop[wi])
        mask = (1 << (rem + 1)) - 1
        cnt += (int(self._isw_words[wi]) & mask).bit_count()
        return cnt

    def find_child(self, node_id: int, label: int) -> int:
        if node_id < 1 or node_id >= self.num_nodes:
            return -1
        if node_id - 1 >= len(self._zero_positions):
            return -1
        first_pos = int(self._zero_positions[node_id - 1]) + 1
        if first_pos >= self.lbs_len or self._lbs_bits[first_pos] == 0:
            return -1
        end_pos = int(self._zero_positions[node_id]) if node_id < len(self._zero_positions) else self.lbs_len
        first_child = self._rank1_lbs(first_pos)
        count = end_pos - first_pos
        lo, hi = 0, count - 1
        labels = self._labels
        while lo <= hi:
            mid = (lo + hi) >> 1
            cid = first_child + mid
            c = int(labels[cid])
            if c == label:
                return cid
            if c < label:
                lo = mid + 1
            else:
                hi = mid - 1
        return -1

    def lookup_meta(self, node_id: int) -> Optional[int]:
        if node_id < 1 or node_id >= self.isw_len or self._isw_bits[node_id] == 0:
            return None
        widx = self._rank1_isw(node_id) - 1
        if 0 <= widx < self.num_words:
            return int(self._word_meta[widx])
        return None

    def exact_lookup(self, seq: Sequence[int]) -> Tuple[int, Optional[int]]:
        nid = 1
        for sym in seq:
            nid = self.find_child(nid, int(sym))
            if nid < 0:
                return -1, None
        meta = self.lookup_meta(nid)
        if meta is None:
            return -1, None
        widx = self._rank1_isw(nid) - 1
        return widx, meta


# ---------------------------------------------------------------------------
# Standalone Canonical Table v2 (sorted key -> value string, zero LOUDS needed)
# ---------------------------------------------------------------------------
def serialize_canonical_v2(mapping: Dict[str, str]) -> bytes:
    """Pack sorted lowercase ASCII -> UTF-8 display strings."""
    items = sorted(
        ((k.lower().encode("ascii"), v.encode("utf-8")) for k, v in mapping.items() if k and v),
        key=lambda kv: kv[0],
    )
    cnt = len(items)
    key_offs = [0]
    key_blob = bytearray()
    val_offs = [0]
    val_blob = bytearray()
    for kb, vb in items:
        key_blob.extend(kb)
        key_offs.append(len(key_blob))
        val_blob.extend(vb)
        val_offs.append(len(val_blob))
    buf = bytearray()
    buf.extend(struct.pack("<I", cnt))
    buf.extend(struct.pack(f"<{cnt + 1}I", *key_offs))
    buf.extend(struct.pack(f"<{cnt + 1}I", *val_offs))
    buf.extend(key_blob)
    buf.extend(val_blob)
    return bytes(buf)


class CanonicalTableV2:
    def __init__(self, data: bytes):
        self._map: Dict[str, str] = {}
        if len(data) < 4:
            return
        cnt = struct.unpack_from("<I", data, 0)[0]
        pos = 4
        key_offs = struct.unpack_from(f"<{cnt + 1}I", data, pos)
        pos += (cnt + 1) * 4
        val_offs = struct.unpack_from(f"<{cnt + 1}I", data, pos)
        pos += (cnt + 1) * 4
        key_blob = data[pos:pos + key_offs[-1]]
        val_blob = data[pos + key_offs[-1]:pos + key_offs[-1] + val_offs[-1]]
        for i in range(cnt):
            k = key_blob[key_offs[i]:key_offs[i + 1]].decode("ascii", errors="ignore")
            v = val_blob[val_offs[i]:val_offs[i + 1]].decode("utf-8", errors="ignore")
            self._map[k] = v

    def lookup(self, lower_word: str) -> Optional[str]:
        return self._map.get(lower_word.lower())


# ---------------------------------------------------------------------------
# Micro-LM v2: EN 4-gram [27^4] u8 + JA mora 2-gram [88^2] u8 + sorted JA 3-gram
# ---------------------------------------------------------------------------
def pack_ja_trigram_key(h0: int, h1: int, h2: int) -> int:
    return ((h0 & 0x7F) << 14) | ((h1 & 0x7F) << 7) | (h2 & 0x7F)


def serialize_micro_lm_v2(
    en_4gram_u8: np.ndarray,
    ja_2gram_u8: np.ndarray,
    ja_3gram_keys: np.ndarray,
    ja_3gram_vals: np.ndarray,
) -> bytes:
    assert en_4gram_u8.shape == (EN_4GRAM_SIZE,) and en_4gram_u8.dtype == np.uint8
    assert ja_2gram_u8.shape == (JA_2GRAM_SIZE,) and ja_2gram_u8.dtype == np.uint8
    n3 = int(ja_3gram_keys.shape[0])
    assert n3 <= JA_3GRAM_MAX_ENTRIES
    assert ja_3gram_keys.dtype == np.uint32 and ja_3gram_vals.dtype == np.uint8
    buf = bytearray()
    buf.extend(struct.pack("<4I", EN_LM_ALPHA_V2, JA_LM_ALPHA_V2, n3, 0))
    buf.extend(en_4gram_u8.tobytes())
    buf.extend(ja_2gram_u8.tobytes())
    while len(buf) & 3:
        buf.append(0)
    buf.extend(ja_3gram_keys.astype("<u4").tobytes())
    buf.extend(ja_3gram_vals.astype(np.uint8).tobytes())
    return bytes(buf)


class MicroLmV2:
    """Exact collision-free EN char 4-gram + JA mora 2/3-gram reference view."""

    def __init__(self, data: bytes):
        if len(data) < 16 + EN_4GRAM_SIZE + JA_2GRAM_SIZE:
            raise ValueError("SEC_MICRO_LM_V2 too small")
        en_a, ja_a, n3, _ = struct.unpack_from("<4I", data, 0)
        if en_a != EN_LM_ALPHA_V2 or ja_a != JA_LM_ALPHA_V2:
            raise ValueError(f"Bad MicroLM v2 alphabets: {en_a}, {ja_a}")
        pos = 16
        self.en_4gram = np.frombuffer(data, dtype=np.uint8, count=EN_4GRAM_SIZE, offset=pos).copy()
        pos += EN_4GRAM_SIZE
        self.ja_2gram = np.frombuffer(data, dtype=np.uint8, count=JA_2GRAM_SIZE, offset=pos).copy()
        pos += JA_2GRAM_SIZE
        if pos & 3:
            pos += 4 - (pos & 3)
        self.ja_3gram_keys = np.frombuffer(data, dtype="<u4", count=n3, offset=pos).copy()
        pos += n3 * 4
        self.ja_3gram_vals = np.frombuffer(data, dtype=np.uint8, count=n3, offset=pos).copy()
        self._ja_3gram_map: Dict[int, int] = {
            int(k): int(v) for k, v in zip(self.ja_3gram_keys.tolist(), self.ja_3gram_vals.tolist())
        }

    def en_score(self, c0: int, c1: int, c2: int, c3: int) -> float:
        idx = (((c0 * EN_LM_ALPHA_V2) + c1) * EN_LM_ALPHA_V2 + c2) * EN_LM_ALPHA_V2 + c3
        return dequantize_logp_u8(int(self.en_4gram[idx]))

    def ja_score(self, h0: int, h1: int, h2: int) -> float:
        key = pack_ja_trigram_key(h0, h1, h2)
        v3 = self._ja_3gram_map.get(key)
        if v3 is not None:
            return dequantize_logp_u8(v3)
        return dequantize_logp_u8(int(self.ja_2gram[h1 * JA_LM_ALPHA_V2 + h2]))


def pack_aux_louds(en_sec: bytes, ja_sec: bytes) -> bytes:
    if not en_sec and not ja_sec:
        return b""
    buf = bytearray()
    en_p = pad8(en_sec)
    ja_p = pad8(ja_sec)
    buf.extend(struct.pack("<4I", len(en_sec), len(ja_sec), len(en_p), len(ja_p)))
    buf.extend(en_p)
    buf.extend(ja_p)
    return bytes(buf)


def unpack_aux_louds(data: bytes) -> Tuple[Optional[LoudsLexiconV2], Optional[LoudsLexiconV2]]:
    if not data or len(data) < 16:
        return None, None
    en_sz, ja_sz, en_psz, ja_psz = struct.unpack_from("<4I", data, 0)
    pos = 16
    if pos + en_psz + ja_psz > len(data):
        raise ValueError("SEC_AUX_LOUDS truncated")
    en_lex = LoudsLexiconV2(data[pos:pos + en_sz]) if en_sz > 0 else None
    pos += en_psz
    ja_lex = LoudsLexiconV2(data[pos:pos + ja_sz]) if ja_sz > 0 else None
    return en_lex, ja_lex


# ---------------------------------------------------------------------------
# Builders (local seed + HF streaming permissive OSS)
# ---------------------------------------------------------------------------
def _build_sections_from_counts(
    en_word_counts: Counter[str],
    ja_word_counts: Counter[str],
    en_4g_counts: np.ndarray,
    ja_2g_counts: np.ndarray,
    ja_3g_counts: Counter[int],
    en_max_words: int = 40000,
    ja_max_words: int = 20000,
) -> Tuple[bytes, bytes, bytes, dict]:
    # 1. Finalize EN 4-gram [27^4] u8 with add-k smoothing (Kneser-Ney-like simple backoff)
    en_mat = en_4g_counts.astype(np.float64).reshape((EN_LM_ALPHA_V2 ** 3, EN_LM_ALPHA_V2))
    en_smoothed = en_mat + 0.08
    # Unigram backoff floor from global totals
    uni = en_mat.sum(axis=0) + 1.0
    uni_p = uni / uni.sum()
    en_probs = (en_smoothed + 0.25 * uni_p[None, :]) / (en_smoothed.sum(axis=1, keepdims=True) + 0.25)
    en_lp = np.log(np.clip(en_probs, 1e-12, 1.0))
    en_4g_u8 = np.clip(
        np.rint(((en_lp - LM_LOGP_MIN_V2) / (LM_LOGP_MAX_V2 - LM_LOGP_MIN_V2)) * 255.0),
        0, 255,
    ).astype(np.uint8).reshape(-1)

    # 2. Finalize JA mora 2-gram [88^2] u8
    ja_mat = ja_2g_counts.astype(np.float64)
    ja_uni = ja_mat.sum(axis=0) + 0.5
    ja_uni_p = ja_uni / ja_uni.sum()
    ja_sm = ja_mat + 0.05 + 0.2 * ja_uni_p[None, :]
    ja_lp = np.log(np.clip(ja_sm / ja_sm.sum(axis=1, keepdims=True), 1e-12, 1.0))
    ja_2g_u8 = np.clip(
        np.rint(((ja_lp - LM_LOGP_MIN_V2) / (LM_LOGP_MAX_V2 - LM_LOGP_MIN_V2)) * 255.0),
        0, 255,
    ).astype(np.uint8).reshape(-1)

    # 3. Finalize top-32K JA mora 3-gram sorted table (conditional P(h2 | h0, h1))
    ctx_totals: Counter[int] = Counter()
    for k, cnt in ja_3g_counts.items():
        ctx_totals[k >> 7] += cnt
    ranked_3g = ja_3g_counts.most_common(JA_3GRAM_MAX_ENTRIES)
    pairs_3g: List[Tuple[int, int]] = []
    for k, cnt in ranked_3g:
        h2 = k & 0x7F
        ctx = k >> 7
        h1 = ctx & 0x7F
        bi_p = math.exp(float(ja_lp[h1, h2]))
        prob = (float(cnt) + 0.4 * bi_p) / (float(ctx_totals[ctx]) + 0.4)
        lp = math.log(max(1e-12, prob))
        pairs_3g.append((int(k), quantize_logp_u8(lp)))
    pairs_3g.sort(key=lambda kv: kv[0])
    ja_3g_keys = np.asarray([k for k, _ in pairs_3g], dtype=np.uint32)
    ja_3g_vals = np.asarray([v for _, v in pairs_3g], dtype=np.uint8)

    lm_sec = serialize_micro_lm_v2(en_4g_u8, ja_2g_u8, ja_3g_keys, ja_3g_vals)
    canon_sec = serialize_canonical_v2(CANONICAL_DISPLAY_V2)

    # 4. Build optional Plan B Aux LOUDS tries from same clean-room counts
    en_ranked = en_word_counts.most_common(en_max_words)
    max_ec = max((c for _, c in en_ranked), default=1)
    log_ec = math.log1p(max_ec)
    en_entries: List[Tuple[Sequence[int], int]] = []
    holdout_oov = {hw.lower() for hw in G6_HOLDOUT_OOV_WORDS}
    for w, cnt in en_ranked:
        if not w or len(w) > 24 or w.lower() in holdout_oov:
            continue
        if not all(("a" <= ch <= "z" or ch in "-'") for ch in w):
            continue
        freq = max(1, min(15, int(round(15.0 * (math.log1p(cnt) / max(1e-6, log_ec))))))
        meta = freq & EN_META_FREQ_MASK
        if w in DUAL_VALID_V2 or is_strictly_romaji_parseable(w):
            meta |= EN_META_DUAL_VALID
        if w in JA_LOANWORDS_V2:
            meta |= EN_META_JA_LOAN
        if w in CANONICAL_DISPLAY_V2:
            meta |= EN_META_TECH
        en_entries.append(([ord(c) for c in w], meta))
    en_louds_bytes = serialize_louds_lexicon(en_entries) if en_entries else b""

    ja_ranked = ja_word_counts.most_common(ja_max_words)
    max_jc = max((c for _, c in ja_ranked), default=1)
    log_jc = math.log1p(max_jc)
    ja_entries: List[Tuple[Sequence[int], int]] = []
    for w, cnt in ja_ranked:
        ids = utf8_to_hira_ids(w)
        if not ids or len(ids) > 16:
            continue
        freq = max(1, min(15, int(round(15.0 * (math.log1p(cnt) / max(1e-6, log_jc))))))
        ja_entries.append((ids, freq))
    ja_louds_bytes = serialize_louds_lexicon(ja_entries) if ja_entries else b""
    aux_louds_sec = pack_aux_louds(en_louds_bytes, ja_louds_bytes)

    stats = {
        "en_4gram_bytes": EN_4GRAM_SIZE,
        "ja_2gram_bytes": JA_2GRAM_SIZE,
        "ja_3gram_entries": len(pairs_3g),
        "micro_lm_bytes": len(lm_sec),
        "canonical_entries": len(CANONICAL_DISPLAY_V2),
        "canonical_bytes": len(canon_sec),
        "en_aux_words": len(en_entries),
        "ja_aux_words": len(ja_entries),
        "aux_louds_bytes": len(aux_louds_sec),
        "licenses": {
            "source_policy": "clean-room permissive OSS only (no qwerty_glide_index.dat, no sumire_kana_v1.slm)",
        },
    }
    return lm_sec, canon_sec, aux_louds_sec, stats


def _feed_en_word(w: str, en_4g_counts: np.ndarray, en_word_counts: Counter[str], weight: int = 1) -> None:
    wl = w.lower()
    if not (1 <= len(wl) <= 28):
        return
    if not any("a" <= ch <= "z" for ch in wl):
        return
    if wl not in JA_LOANWORDS_V2:
        seq = [0, 0, 0] + [en_lm_char_id_v2(c) for c in wl] + [0]
        for i in range(len(seq) - 3):
            idx = (((seq[i] * EN_LM_ALPHA_V2) + seq[i + 1]) * EN_LM_ALPHA_V2 + seq[i + 2]) * EN_LM_ALPHA_V2 + seq[i + 3]
            en_4g_counts[idx] += weight
    en_word_counts[wl] += weight


def _feed_ja_mora_seq(hira_ids: Sequence[int], ja_2g: np.ndarray, ja_3g: Counter[int], weight: int = 1) -> None:
    if not hira_ids:
        return
    seq = [HIRA_BOS_ID, HIRA_BOS_ID] + list(hira_ids) + [HIRA_EOS_ID]
    for i in range(2, len(seq)):
        h0, h1, h2 = seq[i - 2], seq[i - 1], seq[i]
        ja_2g[h1, h2] += weight
        ja_3g[pack_ja_trigram_key(h0, h1, h2)] += weight


def build_local_micro_lm_artifacts(
    en_max_words: int = 40000,
    ja_max_words: int = 20000,
) -> Tuple[bytes, bytes, bytes, dict]:
    en_4g = np.zeros(EN_4GRAM_SIZE, dtype=np.uint32)
    ja_2g = np.zeros((JA_LM_ALPHA_V2, JA_LM_ALPHA_V2), dtype=np.uint32)
    ja_3g: Counter[int] = Counter()
    en_wc: Counter[str] = Counter()
    ja_wc: Counter[str] = Counter()
    for w in _LOCAL_EN_SEED:
        _feed_en_word(w, en_4g, en_wc, weight=4)
    for w in CANONICAL_DISPLAY_V2:
        _feed_en_word(w, en_4g, en_wc, weight=2)
    for w in _LOCAL_JA_SEED:
        ids = utf8_to_hira_ids(w)
        if ids:
            _feed_ja_mora_seq(ids, ja_2g, ja_3g, weight=4)
            ja_wc[w] += 4
    lm_sec, canon_sec, aux_sec, stats = _build_sections_from_counts(
        en_wc, ja_wc, en_4g, ja_2g, ja_3g, en_max_words, ja_max_words
    )
    stats["source"] = "local_cc0_seed"
    return lm_sec, canon_sec, aux_sec, stats


_RE_ALPHA_WORD = re.compile(r"[A-Za-z][A-Za-z'-]{0,23}")
_RE_HAS_JA = re.compile(r"[\u3040-\u30FF\u4E00-\u9FFF]")


def build_hf_micro_lm_artifacts(
    en_docs: int = 120000,
    ja_docs: int = 120000,
    en_max_words: int = 40000,
    ja_max_words: int = 20000,
) -> Tuple[bytes, bytes, bytes, dict]:
    # Lazy imports ONLY here so train/export/eval never depend on datasets or sudachipy.
    from datasets import load_dataset  # type: ignore
    from sudachipy import Dictionary, Tokenizer  # type: ignore

    en_4g = np.zeros(EN_4GRAM_SIZE, dtype=np.uint32)
    ja_2g = np.zeros((JA_LM_ALPHA_V2, JA_LM_ALPHA_V2), dtype=np.uint32)
    ja_3g: Counter[int] = Counter()
    en_wc: Counter[str] = Counter()
    ja_wc: Counter[str] = Counter()

    print(f"[micro_lm_v2] Streaming FineWeb EN docs={en_docs:,} (ODC-By 1.0)...", flush=True)
    ds_en = load_dataset("HuggingFaceFW/fineweb", name="sample-10BT", split="train", streaming=True)
    for idx, row in enumerate(ds_en):
        if idx >= en_docs:
            break
        txt = str(row.get("text") or "")
        for w in _RE_ALPHA_WORD.findall(txt):
            _feed_en_word(w, en_4g, en_wc, weight=1)
        if (idx + 1) % 20000 == 0:
            print(f"  [EN] {idx + 1:,}/{en_docs:,} unique={len(en_wc):,}", flush=True)
    for w in CANONICAL_DISPLAY_V2:
        _feed_en_word(w, en_4g, en_wc, weight=5)

    print(f"[micro_lm_v2] Streaming FineWeb-2 jpn_Jpan docs={ja_docs:,} (ODC-By 1.0) + SudachiPy (Apache-2.0)...", flush=True)
    tok = Dictionary().create()
    mode = Tokenizer.SplitMode.C
    ds_ja = load_dataset("HuggingFaceFW/fineweb-2", name="jpn_Jpan", split="train", streaming=True)
    for idx, row in enumerate(ds_ja):
        if idx >= ja_docs:
            break
        txt = str(row.get("text") or "")
        if not txt or not _RE_HAS_JA.search(txt):
            continue
        # Clip per doc to keep throughput fast & balanced
        for line in txt.splitlines()[:12]:
            s = line.strip()
            if not (4 <= len(s) <= 120) or not _RE_HAS_JA.search(s):
                continue
            morphs = tok.tokenize(s, mode)
            sent_ids: List[int] = []
            for m in morphs:
                surf = m.surface()
                if not surf or all(ord(ch) < 128 for ch in surf):
                    if sent_ids:
                        _feed_ja_mora_seq(sent_ids, ja_2g, ja_3g, weight=1)
                        sent_ids.clear()
                    continue
                pos0 = m.part_of_speech()[0]
                if pos0 in ("補助記号", "記号", "空白"):
                    if sent_ids:
                        _feed_ja_mora_seq(sent_ids, ja_2g, ja_3g, weight=1)
                        sent_ids.clear()
                    continue
                reading = m.reading_form()
                if not reading or reading in ("*", "キゴウ"):
                    continue
                hira = kata_to_hira(reading)
                ids = utf8_to_hira_ids(hira)
                if not ids:
                    continue
                sent_ids.extend(ids)
                if 2 <= len(hira) <= 12 and pos0 in ("名詞", "動詞", "形容詞", "副詞", "連体詞", "接続詞"):
                    ja_wc[hira] += 1
            if sent_ids:
                _feed_ja_mora_seq(sent_ids, ja_2g, ja_3g, weight=1)
        if (idx + 1) % 20000 == 0:
            print(f"  [JA] {idx + 1:,}/{ja_docs:,} unique_words={len(ja_wc):,} 3g={len(ja_3g):,}", flush=True)

    lm_sec, canon_sec, aux_sec, stats = _build_sections_from_counts(
        en_wc, ja_wc, en_4g, ja_2g, ja_3g, en_max_words, ja_max_words
    )
    stats["source"] = "hf_permissive_oss"
    stats["en_docs"] = en_docs
    stats["ja_docs"] = ja_docs
    stats["datasets"] = [
        {"name": "HuggingFaceFW/fineweb", "license": "ODC-By 1.0"},
        {"name": "HuggingFaceFW/fineweb-2 (jpn_Jpan)", "license": "ODC-By 1.0"},
        {"name": "SudachiPy / SudachiDict-core", "license": "Apache-2.0"},
    ]
    return lm_sec, canon_sec, aux_sec, stats


def save_lm_bundle(out_dir: str, lm_sec: bytes, canon_sec: bytes, aux_sec: bytes, stats: dict) -> None:
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "micro_lm_v2.bin"), "wb") as f:
        f.write(lm_sec)
    with open(os.path.join(out_dir, "canonical_v2.bin"), "wb") as f:
        f.write(canon_sec)
    with open(os.path.join(out_dir, "aux_louds_v2.bin"), "wb") as f:
        f.write(aux_sec)
    write_manifest(
        os.path.join(out_dir, "lm_manifest.json"),
        {
            **stats,
            "micro_lm_sha256": sha256_file(os.path.join(out_dir, "micro_lm_v2.bin")),
            "canonical_sha256": sha256_file(os.path.join(out_dir, "canonical_v2.bin")),
            "aux_louds_sha256": sha256_file(os.path.join(out_dir, "aux_louds_v2.bin")),
        },
    )
    print(f"[micro_lm_v2] Saved bundle to {out_dir} (lm={len(lm_sec):,}B canon={len(canon_sec):,}B aux={len(aux_sec):,}B)", flush=True)


def load_lm_bundle(bundle_dir: str) -> Tuple[MicroLmV2, CanonicalTableV2, bytes, Optional[LoudsLexiconV2], Optional[LoudsLexiconV2]]:
    with open(os.path.join(bundle_dir, "micro_lm_v2.bin"), "rb") as f:
        lm_bytes = f.read()
    with open(os.path.join(bundle_dir, "canonical_v2.bin"), "rb") as f:
        canon_bytes = f.read()
    aux_path = os.path.join(bundle_dir, "aux_louds_v2.bin")
    aux_bytes = b""
    if os.path.isfile(aux_path):
        with open(aux_path, "rb") as f:
            aux_bytes = f.read()
    en_lex, ja_lex = unpack_aux_louds(aux_bytes)
    return MicroLmV2(lm_bytes), CanonicalTableV2(canon_bytes), aux_bytes, en_lex, ja_lex


def main() -> None:
    ap = argparse.ArgumentParser(description="Build clean-room OSS Micro-LM v2 + Canonical + optional Aux LOUDS.")
    ap.add_argument("--source", choices=("local", "hf"), default="local")
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--en-docs", type=int, default=120000)
    ap.add_argument("--ja-docs", type=int, default=120000)
    ap.add_argument("--en-max-words", type=int, default=40000)
    ap.add_argument("--ja-max-words", type=int, default=20000)
    args = ap.parse_args()

    if args.source == "local":
        lm_sec, canon_sec, aux_sec, stats = build_local_micro_lm_artifacts(args.en_max_words, args.ja_max_words)
    else:
        lm_sec, canon_sec, aux_sec, stats = build_hf_micro_lm_artifacts(
            args.en_docs, args.ja_docs, args.en_max_words, args.ja_max_words
        )
    save_lm_bundle(args.out_dir, lm_sec, canon_sec, aux_sec, stats)
    # Round-trip self-check
    lm, canon, _, en_lex, ja_lex = load_lm_bundle(args.out_dir)
    assert canon.lookup("github") == "GitHub"
    assert lm.en_score(0, 0, 0, en_lm_char_id_v2("t")) <= 0.0
    if en_lex is not None:
        assert en_lex.exact_lookup([ord(c) for c in "google"])[0] >= 0
    if ja_lex is not None:
        assert ja_lex.num_words > 0
    print("[micro_lm_v2] Round-trip self-check PASS", flush=True)


if __name__ == "__main__":
    main()
