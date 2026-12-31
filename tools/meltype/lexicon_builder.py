"""Pure-Python LOUDS lexicon & micro-LM builder from in-repo Sumire assets.

Reads:
  - app/src/main/assets/english/qwerty_glide_index.dat (QGIX v1/v2)
  - app/src/main/assets/glide/sumire_kana_v1.slm       (SLM1 v1)

Builds & serializes:
  - EN 30K LOUDS succinct trie (matching NativeSuccinctBitVector::attachView)
  - JA 15K Hiragana reading LOUDS succinct trie
  - Exact collision-free EN char 3-gram (28^3 u8) + JA mora 2-gram (88^2 u8)
  - Canonical casing table for proper nouns / brands / tech acronyms

Uses Python stdlib + numpy ONLY.
"""

from __future__ import annotations

import argparse
from collections import deque
import json
import math
import os
import struct
from typing import Dict, List, Optional, Sequence, Tuple
import zlib

import numpy as np

from .romaji import (
    HIRA_BOS_ID,
    HIRA_EOS_ID,
    hira_ids_to_utf8,
    is_strictly_romaji_parseable,
    utf8_to_hira_ids,
)
from .spec import (
    EN_LM_ALPHA,
    EN_META_DUAL_VALID,
    EN_META_FREQ_MASK,
    EN_META_HAS_CANON,
    EN_META_JA_LOAN,
    EN_META_TECH,
    JA_LM_ALPHA,
    LM_LOGP_MAX,
    LM_LOGP_MIN,
    SEC_CANONICAL,
    SEC_EN_LOUDS,
    SEC_JA_LOUDS,
    SEC_MICRO_LM,
    SEC_METADATA_JSON,
    SMBL_MAGIC,
    SMBL_VERSION,
    dequantize_logp_u8,
    en_lm_char_id,
    pack_container,
    quantize_logp_u8,
    sha256_file,
    unpack_container_sections,
    write_manifest,
)

# ---------------------------------------------------------------------------
# Curated CC0-1.0 modern IT / tech / brand / contraction / loanword lists
# ---------------------------------------------------------------------------
JA_LOANWORDS = frozenset({
    "ramen", "anime", "sushi", "karaoke", "manga", "tokyo", "osaka", "kyoto",
    "sensei", "senpai", "emoji", "kimono", "kawaii", "bento", "origami",
    "ninja", "samurai", "tsunami", "sakura", "tanaka", "suzuki", "sato",
    "honda", "sony", "toyota", "nintendo", "sayonara", "arigato", "konnichiwa",
    "wasabi", "matcha", "teriyaki", "tempura", "udon", "soba", "sake", "tofu",
    "miso", "kendo", "judo", "sumo", "shogi", "haiku", "kabuki", "bonsai",
    "yakuza", "otaku", "cosplay", "gacha", "hikikomori", "karoshi", "ikigai",
    "wabi", "sabi", "kintsugi", "sencha", "mochi", "dango", "takoyaki",
    "okonomiyaki", "yakitori", "tonkatsu", "gyoza", "edamame", "shoyu",
    "dashi", "mirin", "ponzu", "onigiri", "omusubi", "katana", "shogun",
    "daimyo", "ronin", "geisha", "maiko", "torii", "shinto", "zen", "koan",
    "tatami", "futon", "kotatsu", "onsen", "ryokan", "izakaya", "shinkansen",
    "keigo", "romaji", "hiragana", "katakana", "kanji", "furigana", "kana",
    "hokage", "shiba", "inu", "neko", "kami", "dojo", "aikido", "karate",
    "yuzu", "nori", "wakame", "panko", "katsu", "unagi", "kaiseki", "bentou",
})

# High-value dual-valid words (strictly Romaji-parseable AND frequent English words)
EXPLICIT_DUAL_VALID = frozenset({
    "home", "take", "make", "made", "note", "code", "demo", "are", "you",
    "no", "to", "go", "me", "do", "he", "so", "be", "we", "in", "on", "at",
    "or", "an", "ai", "mi", "hi", "ha", "de", "ni", "ya", "ka", "ne", "yo",
    "mode", "name", "same", "game", "time", "line", "mine", "more", "some",
    "came", "move", "save", "date", "rate", "case", "base", "site", "size",
    "nike", "bake", "cake", "lake", "wake", "hope", "rope", "zone", "bone",
    "tone", "done", "gone", "none", "one", "ten", "men", "pen", "run", "fun",
    "sun", "kan", "man", "pan", "fan", "ban", "tan", "sen", "gen", "ken",
    "shin", "min", "kin", "bin", "pin", "sin", "tin", "win", "don", "non",
    "con", "son", "ton", "won", "mon", "han", "kake", "sake", "tame", "yume",
    "kane", "mine", "kobe", "nara", "shiba", "sumo", "koto", "moto", "dora",
    "sore", "kore", "dore", "nani", "kami", "mori", "kuro", "shiro", "aka",
    "ao", "ki", "te", "su", "ru", "ta", "da", "na", "ra", "sa", "za", "ga",
    "ba", "pa", "ma", "wa", "wo", "se", "ze", "ge", "pe", "re", "ke", "te",
    "ko", "ro", "so", "zo", "po", "bo", "go", "ho", "mo", "ku", "mu", "nu",
    "pu", "bu", "gu", "zu", "fu", "hu", "ju", "ri", "gi", "bi", "pi", "di",
    "ji", "si", "ti", "zi", "i", "u", "e", "o", "a",
})

# Modern IT/Tech/Brand terms & contractions + canonical casing (CC0-1.0)
TECH_TERMS_CANONICAL: Dict[str, str] = {
    # Big tech / platforms / services
    "google": "Google", "github": "GitHub", "gitlab": "GitLab", "iphone": "iPhone",
    "ipad": "iPad", "ipod": "iPod", "imac": "iMac", "macbook": "MacBook",
    "macos": "macOS", "ios": "iOS", "ipados": "iPadOS", "watchos": "watchOS",
    "android": "Android", "apple": "Apple", "microsoft": "Microsoft",
    "windows": "Windows", "linux": "Linux", "ubuntu": "Ubuntu", "debian": "Debian",
    "amazon": "Amazon", "aws": "AWS", "azure": "Azure", "gcp": "GCP",
    "youtube": "YouTube", "twitter": "Twitter", "instagram": "Instagram",
    "facebook": "Facebook", "linkedin": "LinkedIn", "reddit": "Reddit",
    "slack": "Slack", "discord": "Discord", "zoom": "Zoom", "teams": "Teams",
    "notion": "Notion", "figma": "Figma", "trello": "Trello", "jira": "Jira",
    "spotify": "Spotify", "netflix": "Netflix", "dropbox": "Dropbox",
    "openai": "OpenAI", "chatgpt": "ChatGPT", "claude": "Claude", "gemini": "Gemini",
    "anthropic": "Anthropic", "huggingface": "HuggingFace", "colab": "Colab",
    "kaggle": "Kaggle", "line": "LINE", "paypay": "PayPay", "merukari": "Merukari",
    "wi-fi": "Wi-Fi", "wifi": "Wi-Fi", "bluetooth": "Bluetooth",
    "e-mail": "e-mail", "email": "email", "gmail": "Gmail",
    # Languages / frameworks / tools
    "python": "Python", "typescript": "TypeScript", "javascript": "JavaScript",
    "kotlin": "Kotlin", "java": "Java", "rust": "Rust", "golang": "Golang",
    "swift": "Swift", "ruby": "Ruby", "php": "PHP", "perl": "Perl", "scala": "Scala",
    "csharp": "C#", "c++": "C++", "cpp": "C++", "objc": "ObjC",
    "pytorch": "PyTorch", "tensorflow": "TensorFlow", "keras": "Keras",
    "numpy": "NumPy", "pandas": "Pandas", "scipy": "SciPy", "opencv": "OpenCV",
    "react": "React", "reactjs": "React", "nextjs": "Next.js", "next.js": "Next.js",
    "vuejs": "Vue.js", "vue": "Vue", "angular": "Angular", "svelte": "Svelte",
    "nodejs": "Node.js", "node.js": "Node.js", "deno": "Deno", "bun": "Bun",
    "tailwind": "Tailwind", "tailwindcss": "TailwindCSS", "bootstrap": "Bootstrap",
    "flutter": "Flutter", "jetpack": "Jetpack", "compose": "Compose",
    "gradle": "Gradle", "maven": "Maven", "cmake": "CMake", "bazel": "Bazel",
    "docker": "Docker", "kubernetes": "Kubernetes", "terraform": "Terraform",
    "ansible": "Ansible", "nginx": "nginx", "redis": "Redis", "kafka": "Kafka",
    "sqlite": "SQLite", "mysql": "MySQL", "postgres": "Postgres",
    "postgresql": "PostgreSQL", "mongodb": "MongoDB", "graphql": "GraphQL",
    "vscode": "VSCode", "xcode": "Xcode", "vim": "Vim", "neovim": "Neovim",
    "emacs": "Emacs", "git": "git", "brew": "brew", "homebrew": "Homebrew",
    "npm": "npm", "pnpm": "pnpm", "yarn": "yarn", "pip": "pip", "uv": "uv",
    "pytest": "pytest", "junit": "JUnit", "espresso": "Espresso",
    "robolectric": "Robolectric", "coroutine": "Coroutine", "coroutines": "Coroutines",
    "viewmodel": "ViewModel", "recyclerview": "RecyclerView", "livedata": "LiveData",
    "stateflow": "StateFlow", "sharedflow": "SharedFlow", "room": "Room",
    "hilt": "Hilt", "dagger": "Dagger", "retrofit": "Retrofit", "okhttp": "OkHttp",
    "useeffect": "useEffect", "usestate": "useState", "usememo": "useMemo",
    "usecallback": "useCallback", "useref": "useRef", "usecontext": "useContext",
    "pull-request": "pull-request", "open-source": "open-source",
    "real-time": "real-time", "end-to-end": "end-to-end", "zero-copy": "zero-copy",
    "full-stack": "full-stack", "front-end": "front-end", "back-end": "back-end",
    "read-only": "read-only", "utf-8": "UTF-8", "utf-16": "UTF-16",
    "shadcn": "shadcn", "llama": "Llama", "llamacpp": "llama.cpp", "ollama": "Ollama",
    "vllm": "vLLM", "onnx": "ONNX", "tflite": "TFLite", "gguf": "GGUF",
    "lora": "LoRA", "qlora": "QLoRA", "bf16": "BF16", "fp16": "FP16",
    "fp32": "FP32", "int8": "INT8", "int4": "INT4", "simd": "SIMD",
    "neon": "NEON", "avx": "AVX", "avx2": "AVX2", "cuda": "CUDA",
    "mps": "MPS", "rocm": "ROCm", "vulkan": "Vulkan", "metal": "Metal",
    "k8s": "k8s", "i18n": "i18n", "l10n": "l10n", "a11y": "a11y",
    "oauth": "OAuth", "oauth2": "OAuth2", "jwt": "JWT", "saml": "SAML",
    "grpc": "gRPC", "rest": "REST", "websocket": "WebSocket", "webrtc": "WebRTC",
    "webhook": "webhook", "endpoint": "endpoint", "payload": "payload",
    "dockerfile": "Dockerfile", "makefile": "Makefile", "readme": "README",
    "markdown": "Markdown", "latex": "LaTeX", "regex": "regex", "regexp": "RegExp",
    "localhost": "localhost", "middleware": "middleware", "frontend": "frontend",
    "backend": "backend", "fullstack": "fullstack", "devops": "DevOps",
    "mlops": "MLOps", "cicd": "CI/CD", "saas": "SaaS", "paas": "PaaS", "iaas": "IaaS",
    "sdk": "SDK", "cli": "CLI", "gui": "GUI", "tui": "TUI", "api": "API",
    "url": "URL", "uri": "URI", "http": "HTTP", "https": "HTTPS", "ssh": "SSH",
    "ftp": "FTP", "tcp": "TCP", "udp": "UDP", "dns": "DNS", "tls": "TLS", "ssl": "SSL",
    "vpn": "VPN", "lan": "LAN", "wan": "WAN", "json": "JSON", "jsonl": "JSONL",
    "yaml": "YAML", "yml": "YAML", "toml": "TOML", "xml": "XML", "csv": "CSV",
    "tsv": "TSV", "html": "HTML", "css": "CSS", "scss": "SCSS", "svg": "SVG",
    "png": "PNG", "jpg": "JPG", "jpeg": "JPEG", "gif": "GIF", "webp": "WebP",
    "mp4": "MP4", "mp3": "MP3", "wav": "WAV", "pdf": "PDF", "zip": "ZIP",
    "sql": "SQL", "nosql": "NoSQL", "orm": "ORM", "ddl": "DDL", "dml": "DML",
    "cpu": "CPU", "gpu": "GPU", "tpu": "TPU", "npu": "NPU", "ram": "RAM",
    "vram": "VRAM", "rom": "ROM", "ssd": "SSD", "hdd": "HDD", "usb": "USB",
    "hdmi": "HDMI", "nfc": "NFC", "gps": "GPS", "lte": "LTE", "qr": "QR",
    "llm": "LLM", "rag": "RAG", "nlp": "NLP", "ocr": "OCR", "asr": "ASR",
    "tts": "TTS", "ime": "IME", "jni": "JNI", "ndk": "NDK", "apk": "APK",
    "aab": "AAB", "ide": "IDE", "vcs": "VCS", "pr": "PR", "ci": "CI", "cd": "CD",
    "qa": "QA", "ui": "UI", "ux": "UX", "dx": "DX", "pm": "PM", "ok": "OK",
    "ng": "NG", "pc": "PC", "os": "OS", "tv": "TV", "vr": "VR", "ar": "AR",
    "xr": "XR", "ai": "AI", "ml": "ML", "dl": "DL", "rl": "RL", "cv": "CV",
    "db": "DB", "ip": "IP", "id": "ID", "uuid": "UUID", "guid": "GUID",
    "faq": "FAQ", "todo": "TODO", "fixme": "FIXME", "wip": "WIP", "lgtm": "LGTM",
    "eol": "EOL", "eof": "EOF", "oom": "OOM", "cdn": "CDN", "waf": "WAF",
    "iam": "IAM", "rbac": "RBAC", "crud": "CRUD", "acid": "ACID", "tdd": "TDD",
    "bdd": "BDD", "ddd": "DDD", "mvc": "MVC", "mvvm": "MVVM", "mvi": "MVI",
    "gpt": "GPT", "gpt4": "GPT-4", "gpt4o": "GPT-4o", "bert": "BERT",
    "clip": "CLIP", "whisper": "Whisper", "vit": "ViT", "tcn": "TCN", "crf": "CRF",
    "louds": "LOUDS", "trie": "Trie", "tfidf": "TF-IDF", "bm25": "BM25",
    "wasm": "Wasm", "webgl": "WebGL", "webgpu": "WebGPU", "pwa": "PWA",
    "ssr": "SSR", "ssg": "SSG", "spa": "SPA", "csr": "CSR", "isr": "ISR",
    "async": "async", "await": "await", "const": "const", "struct": "struct",
    "enum": "enum", "mutex": "mutex", "atomic": "atomic", "vector": "vector",
    "hashmap": "HashMap", "arraylist": "ArrayList", "linkedlist": "LinkedList",
    "stringbuilder": "StringBuilder", "nullpointer": "NullPointer",
    "refactor": "refactor", "debug": "debug", "deploy": "deploy", "commit": "commit",
    "merge": "merge", "rebase": "rebase", "cherry-pick": "cherry-pick",
    "hotfix": "hotfix", "rollback": "rollback", "staging": "staging",
    "config": "config", "configs": "configs", "dotenv": "dotenv", "stdout": "stdout",
    "stderr": "stderr", "stdin": "stdin", "symlink": "symlink", "cron": "cron",
    "regexes": "regexes", "sudo": "sudo", "chmod": "chmod", "chown": "chown",
    "grep": "grep", "curl": "curl", "wget": "wget", "rsync": "rsync",
    "tmux": "tmux", "zsh": "zsh", "bash": "bash", "powershell": "PowerShell",
    "ascii": "ASCII", "unicode": "Unicode", "utf8": "UTF-8", "utf16": "UTF-16",
    "emoji": "emoji", "svg": "SVG", "figma": "Figma", "canva": "Canva",
    "vercel": "Vercel", "netlify": "Netlify", "cloudflare": "Cloudflare",
    "supabase": "Supabase", "firebase": "Firebase", "stripe": "Stripe",
    "twilio": "Twilio", "sendgrid": "SendGrid", "datadog": "Datadog",
    "sentry": "Sentry", "grafana": "Grafana", "prometheus": "Prometheus",
    "monday": "Monday", "tuesday": "Tuesday", "wednesday": "Wednesday",
    "thursday": "Thursday", "friday": "Friday", "saturday": "Saturday",
    "sunday": "Sunday", "january": "January", "february": "February",
    "march": "March", "april": "April", "june": "June", "july": "July",
    "august": "August", "september": "September", "october": "October",
    "november": "November", "december": "December",
    "english": "English", "japanese": "Japanese", "japan": "Japan",
    "america": "America", "europe": "Europe", "asia": "Asia",
    "i'm": "I'm", "i've": "I've", "i'll": "I'll", "i'd": "I'd",
    "don't": "don't", "can't": "can't", "won't": "won't", "it's": "it's",
    "that's": "that's", "there's": "there's", "here's": "here's",
    "what's": "what's", "who's": "who's", "let's": "let's",
    "you're": "you're", "we're": "we're", "they're": "they're",
    "isn't": "isn't", "aren't": "aren't", "wasn't": "wasn't", "weren't": "weren't",
    "didn't": "didn't", "doesn't": "doesn't", "haven't": "haven't", "hasn't": "hasn't",
    "hadn't": "hadn't", "wouldn't": "wouldn't", "couldn't": "couldn't", "shouldn't": "shouldn't",
    "you've": "you've", "we've": "we've", "they've": "they've",
    "you'll": "you'll", "we'll": "we'll", "they'll": "they'll",
    "he's": "he's", "she's": "she's", "he'll": "he'll", "she'll": "she'll",
}


# ---------------------------------------------------------------------------
# In-repo binary parsers
# ---------------------------------------------------------------------------
def load_qgix_words(path: str) -> List[Tuple[str, int]]:
    """Parse `app/src/main/assets/english/qwerty_glide_index.dat` (`QGIX` v1/v2)."""
    with open(path, "rb") as f:
        data = f.read()
    pos = 0
    if len(data) < 16:
        raise ValueError(f"QGIX file too small: {path}")
    mlen = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    magic = data[pos:pos + mlen]
    pos += mlen
    if magic != b"QGIX":
        raise ValueError(f"Invalid QGIX magic: {magic!r}")
    ver, count = struct.unpack_from(">II", data, pos)
    pos += 8
    if ver not in (1, 2):
        raise ValueError(f"Unsupported QGIX version: {ver}")
    out: List[Tuple[str, int]] = []
    for _ in range(count):
        wl = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        w = data[pos:pos + wl].decode("ascii", errors="ignore").lower()
        pos += wl
        cost = struct.unpack_from(">i", data, pos)[0]
        pos += 4
        if ver == 1:
            pos += 20
        if w and all(("a" <= c <= "z" or c in "-'") for c in w):
            out.append((w, cost))
    return out


def load_slm1(path: str) -> Tuple[np.ndarray, np.ndarray, np.ndarray, List[Tuple[List[int], float]]]:
    """Parse `app/src/main/assets/glide/sumire_kana_v1.slm` (`SLM1` v1).

    Returns:
      - unigram_lp: float32[n_uni]
      - ngram_keys: uint32[n_ngrams]
      - ngram_vals: uint8[n_ngrams]
      - words: list of (hira_ids, score_proxy) extracted from SLM trie
    """
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 20 or data[:4] != b"SLM1":
        raise ValueError(f"Invalid SLM1 file: {path}")
    ver, n_uni, n_ngrams, n_nodes = struct.unpack_from("<4I", data, 4)
    if ver != 1:
        raise ValueError(f"Unsupported SLM1 version: {ver}")
    need = 20 + 4 * n_uni + 5 * n_ngrams + 7 * n_nodes
    if len(data) < need:
        raise ValueError(f"SLM1 truncated: len={len(data)}, need={need}")
    pos = 20
    unigram_lp = np.frombuffer(data, dtype="<f4", count=n_uni, offset=pos).copy()
    pos += 4 * n_uni
    ngram_keys = np.frombuffer(data, dtype="<u4", count=n_ngrams, offset=pos).copy()
    pos += 4 * n_ngrams
    ngram_vals = np.frombuffer(data, dtype=np.uint8, count=n_ngrams, offset=pos).copy()
    pos += n_ngrams
    child_start = np.frombuffer(data, dtype="<u4", count=n_nodes, offset=pos)
    pos += 4 * n_nodes
    child_count = np.frombuffer(data, dtype=np.uint8, count=n_nodes, offset=pos)
    pos += n_nodes
    char_id = np.frombuffer(data, dtype=np.uint8, count=n_nodes, offset=pos)
    pos += n_nodes
    is_end = np.frombuffer(data, dtype=np.uint8, count=n_nodes, offset=pos)

    # Extract bigram lookup for scoring trie words (SLM stores packed 4-byte 7-bit keys)
    # Score each word using unigram_lp + bigram bonus from ngram table
    bi_map: Dict[Tuple[int, int], float] = {}
    for k, v in zip(ngram_keys.tolist(), ngram_vals.tolist()):
        c0 = k & 0x7F
        c1 = (k >> 7) & 0x7F
        c2 = (k >> 14) & 0x7F
        c3 = (k >> 21) & 0x7F
        if c2 == 0 and c3 == 0 and 0 < c0 < JA_LM_ALPHA and 0 < c1 < JA_LM_ALPHA:
            lp = -12.0 + (float(v) / 255.0) * 12.0
            if (c0, c1) not in bi_map or lp > bi_map[(c0, c1)]:
                bi_map[(c0, c1)] = lp

    words: List[Tuple[List[int], float]] = []
    # Iterative DFS to avoid recursion limit issues
    stack: List[Tuple[int, List[int]]] = [(0, [])]
    while stack:
        nid, path = stack.pop()
        if is_end[nid] and path:
            # Rank shorter everyday words + high-prob mora transitions higher
            prev = HIRA_BOS_ID
            s = 0.0
            for ch in path:
                blp = bi_map.get((prev, ch))
                if blp is not None:
                    s += blp
                elif ch < len(unigram_lp):
                    s += float(unigram_lp[ch])
                else:
                    s -= 8.0
                prev = ch
            # Mild length normalization favoring everyday stems
            score = s / max(1.0, len(path) ** 0.72)
            words.append((list(path), score))
        cs = int(child_start[nid])
        cc = int(child_count[nid])
        if cc > 0 and len(path) < 16:
            for j in range(cc):
                cn = cs + j
                if cn < n_nodes:
                    cid = int(char_id[cn])
                    if 1 <= cid <= 85:
                        stack.append((cn, path + [cid]))
    return unigram_lp, ngram_keys, ngram_vals, words


# ---------------------------------------------------------------------------
# LOUDS Succinct Trie Builder & Python Reference Lookup
# ---------------------------------------------------------------------------
def _pack_bitvector_with_big_ranks(bits: Sequence[int]) -> Tuple[bytes, int, int, bytes]:
    """Pack bits into uint64 words + 256-bit big_ranks matching `NativeSuccinctBitVector::attachView`."""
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


def serialize_louds_lexicon(
    entries: List[Tuple[Sequence[int], int]],
) -> bytes:
    """Build and serialize a compact LOUDS succinct trie with 1-byte metadata per node.

    Node ordering is BFS (root = node_id 1; super-root = 0).
    `lbs` bit layout (matching `louds_native.h` / Mozc standard LOUDS):
      - Super-root edge: [1, 0]  (node_id=1 is root)
      - For each node in BFS order: k '1' bits for its k sorted children, then '0'.
    `labels[node_id]` (size num_nodes + 1): byte label entering `node_id` (0 for node 0/1).
    `is_word` bitvector (size num_nodes + 1): 1 if `node_id` terminates a word.
    `word_meta[word_idx]` (size total_words): 1-byte metadata indexed by `is_word.rank1(node_id) - 1`.
    """
    # Build pointer trie in Python
    # node: [children_dict, is_word, meta_byte]
    children: List[Dict[int, int]] = [{}]
    node_is_word: List[bool] = [False]
    node_meta: List[int] = [0]

    for seq, meta in entries:
        cur = 0
        for sym in seq:
            s = int(sym)
            assert 0 < s <= 255, f"Label must be 1..255, got {s}"
            nxt = children[cur].get(s)
            if nxt is None:
                nxt = len(children)
                children[cur][s] = nxt
                children.append({})
                node_is_word.append(False)
                node_meta.append(0)
            cur = nxt
        node_is_word[cur] = True
        node_meta[cur] = int(meta) & 0xFF

    # BFS emission
    lbs_bits: List[int] = [1, 0]  # super-root -> root (node_id=1)
    labels: List[int] = [0, 0]    # index 0 unused, index 1 = root
    is_word_bits: List[int] = [0] # index 0 unused
    word_meta: List[int] = []

    q: deque[int] = deque([0])
    while q:
        u = q.popleft()
        is_w = 1 if node_is_word[u] else 0
        is_word_bits.append(is_w)
        if is_w:
            word_meta.append(node_meta[u])
        for sym in sorted(children[u].keys()):
            lbs_bits.append(1)
            labels.append(sym)
            q.append(children[u][sym])
        lbs_bits.append(0)

    num_nodes = len(labels)
    num_words = len(word_meta)
    lbs_words, lbs_len, lbs_ones, lbs_big = _pack_bitvector_with_big_ranks(lbs_bits)
    isw_words, isw_len, isw_ones, isw_big = _pack_bitvector_with_big_ranks(is_word_bits)
    assert isw_ones == num_words

    # Section layout (little-endian, 8-byte aligned internal arrays):
    #   Header (32 bytes):
    #     u32 num_nodes, u32 num_words, u32 lbs_bit_len, u32 lbs_total_ones,
    #     u32 lbs_word_count, u32 lbs_big_count, u32 isw_bit_len, u32 isw_big_count
    #   Arrays:
    #     u64 lbs_words[lbs_word_count]
    #     i32 lbs_big_ranks[lbs_big_count] (padded to 8B)
    #     u64 isw_words[isw_word_count]
    #     i32 isw_big_ranks[isw_big_count] (padded to 8B)
    #     u8  labels[num_nodes]            (padded to 8B)
    #     u8  word_meta[num_words]         (padded to 8B)
    lbs_word_cnt = (lbs_len + 63) >> 6
    lbs_big_cnt = (lbs_len + 255) >> 8 if lbs_len > 0 else 0
    isw_big_cnt = (isw_len + 255) >> 8 if isw_len > 0 else 0

    buf = bytearray()
    buf.extend(struct.pack(
        "<8I",
        num_nodes, num_words, lbs_len, lbs_ones,
        lbs_word_cnt, lbs_big_cnt, isw_len, isw_big_cnt,
    ))
    buf.extend(lbs_words)
    buf.extend(lbs_big)
    if len(buf) & 7:
        buf.extend(b"\x00" * (8 - (len(buf) & 7)))
    buf.extend(isw_words)
    buf.extend(isw_big)
    if len(buf) & 7:
        buf.extend(b"\x00" * (8 - (len(buf) & 7)))
    buf.extend(bytes(labels))
    if len(buf) & 7:
        buf.extend(b"\x00" * (8 - (len(buf) & 7)))
    buf.extend(bytes(word_meta))
    if len(buf) & 7:
        buf.extend(b"\x00" * (8 - (len(buf) & 7)))
    return bytes(buf)


class _BitVecView:
    def __init__(self, words: np.ndarray, big_ranks: np.ndarray, bit_len: int, total_ones: int):
        self.words = words
        self.big_ranks = big_ranks
        self.bit_len = bit_len
        self.total_ones = total_ones

    def get_bit(self, pos: int) -> int:
        if pos < 0 or pos >= self.bit_len:
            return 0
        return int((self.words[pos >> 6] >> np.uint64(pos & 63)) & np.uint64(1))

    def rank1(self, idx: int) -> int:
        if idx < 0:
            return 0
        if idx >= self.bit_len:
            return self.total_ones
        b = idx >> 8
        r = int(self.big_ranks[b])
        base_w = b << 2
        wi = idx >> 6
        for w in range(base_w, wi):
            r += int(self.words[w]).bit_count()
        mask = (1 << ((idx & 63) + 1)) - 1
        r += (int(self.words[wi]) & mask).bit_count()
        return r

    def select0(self, k: int) -> int:
        total_zeros = self.bit_len - self.total_ones
        if k < 1 or k > total_zeros:
            return -1
        lo, hi = 0, len(self.big_ranks) - 1
        while lo <= hi:
            mid = (lo + hi) >> 1
            zeros_before = (mid << 8) - int(self.big_ranks[mid])
            if zeros_before < k:
                lo = mid + 1
            else:
                hi = mid - 1
        b = hi
        rem = k - ((b << 8) - int(self.big_ranks[b]))
        base_w = b << 2
        for j in range(4):
            wi = base_w + j
            pos_base = wi << 6
            valid = min(64, self.bit_len - pos_base)
            if valid <= 0:
                return -1
            mask = (1 << valid) - 1
            zeros = (~int(self.words[wi])) & mask
            cnt = zeros.bit_count()
            if rem <= cnt:
                for bit in range(valid):
                    if (zeros >> bit) & 1:
                        rem -= 1
                        if rem == 0:
                            return pos_base + bit
            rem -= cnt
        return -1

    def next_zero(self, from_pos: int) -> int:
        p = max(0, from_pos)
        while p < self.bit_len:
            if not self.get_bit(p):
                return p
            p += 1
        return -1


class LoudsLexicon:
    """Exact Python mirror of C++ `MeltypeLoudsLexicon`."""

    def __init__(self, section_bytes: bytes):
        (
            self.num_nodes, self.num_words, lbs_len, lbs_ones,
            lbs_word_cnt, lbs_big_cnt, isw_len, isw_big_cnt,
        ) = struct.unpack_from("<8I", section_bytes, 0)
        pos = 32
        lbs_words = np.frombuffer(section_bytes, dtype="<u8", count=lbs_word_cnt, offset=pos)
        pos += 8 * lbs_word_cnt
        lbs_big = np.frombuffer(section_bytes, dtype="<i4", count=lbs_big_cnt, offset=pos)
        pos += 4 * lbs_big_cnt
        if pos & 7:
            pos += 8 - (pos & 7)
        isw_word_cnt = (isw_len + 63) >> 6
        isw_words = np.frombuffer(section_bytes, dtype="<u8", count=isw_word_cnt, offset=pos)
        pos += 8 * isw_word_cnt
        isw_big = np.frombuffer(section_bytes, dtype="<i4", count=isw_big_cnt, offset=pos)
        pos += 4 * isw_big_cnt
        if pos & 7:
            pos += 8 - (pos & 7)
        self.labels = np.frombuffer(section_bytes, dtype=np.uint8, count=self.num_nodes, offset=pos)
        pos += self.num_nodes
        if pos & 7:
            pos += 8 - (pos & 7)
        self.word_meta = np.frombuffer(section_bytes, dtype=np.uint8, count=self.num_words, offset=pos)

        self.lbs = _BitVecView(lbs_words, lbs_big, lbs_len, lbs_ones)
        self.is_word = _BitVecView(isw_words, isw_big, isw_len, self.num_words)

    def find_child(self, node_id: int, label: int) -> int:
        if node_id < 1 or node_id >= self.num_nodes:
            return -1
        first_pos = self.lbs.select0(node_id) + 1
        if first_pos <= 0 or first_pos >= self.lbs.bit_len:
            return -1
        if not self.lbs.get_bit(first_pos):
            return -1
        end_pos = self.lbs.next_zero(first_pos)
        if end_pos < 0:
            end_pos = self.lbs.bit_len
        first_child = self.lbs.rank1(first_pos)
        count = end_pos - first_pos
        lo, hi = 0, count - 1
        lbl = label & 0xFF
        while lo <= hi:
            mid = (lo + hi) >> 1
            cid = first_child + mid
            c = int(self.labels[cid])
            if c == lbl:
                return cid
            if c < lbl:
                lo = mid + 1
            else:
                hi = mid - 1
        return -1

    def step_seq(self, seq: Sequence[int]) -> int:
        nid = 1
        for sym in seq:
            nid = self.find_child(nid, sym)
            if nid < 0:
                return -1
        return nid

    def lookup_meta(self, node_id: int) -> Optional[int]:
        if node_id < 1 or node_id >= self.is_word.bit_len:
            return None
        if not self.is_word.get_bit(node_id):
            return None
        widx = self.is_word.rank1(node_id) - 1
        if 0 <= widx < self.num_words:
            return int(self.word_meta[widx])
        return None

    def exact_lookup(self, seq: Sequence[int]) -> Tuple[int, Optional[int]]:
        """Returns (word_id or -1, meta_byte or None)."""
        nid = self.step_seq(seq)
        if nid < 1 or nid >= self.is_word.bit_len or not self.is_word.get_bit(nid):
            return -1, None
        widx = self.is_word.rank1(nid) - 1
        return widx, int(self.word_meta[widx])


class CanonicalTable:
    def __init__(self, section_bytes: bytes):
        count = struct.unpack_from("<I", section_bytes, 0)[0]
        self.count = count
        if count == 0:
            self.keys = np.zeros(0, dtype="<u4")
            self.offsets = np.zeros(1, dtype="<u4")
            self.blob = b""
            return
        self.keys = np.frombuffer(section_bytes, dtype="<u4", count=count, offset=4)
        self.offsets = np.frombuffer(section_bytes, dtype="<u4", count=count + 1, offset=4 + 4 * count)
        self.blob = section_bytes[4 + 4 * count + 4 * (count + 1):]

    def lookup_by_word_id(self, word_id: int) -> Optional[str]:
        if self.count == 0 or word_id < 0:
            return None
        idx = int(np.searchsorted(self.keys, np.uint32(word_id)))
        if idx < self.count and int(self.keys[idx]) == word_id:
            s = int(self.offsets[idx])
            e = int(self.offsets[idx + 1])
            return self.blob[s:e].decode("utf-8")
        return None


def serialize_canonical_table(pairs: List[Tuple[int, str]]) -> bytes:
    pairs_sorted = sorted(pairs, key=lambda x: x[0])
    count = len(pairs_sorted)
    keys = np.array([k for k, _ in pairs_sorted], dtype="<u4")
    offsets = [0]
    blob = bytearray()
    for _, text in pairs_sorted:
        blob.extend(text.encode("utf-8"))
        offsets.append(len(blob))
    buf = bytearray()
    buf.extend(struct.pack("<I", count))
    buf.extend(keys.tobytes())
    buf.extend(np.array(offsets, dtype="<u4").tobytes())
    buf.extend(blob)
    return bytes(buf)


class MicroLM:
    def __init__(self, section_bytes: bytes):
        en_size = EN_LM_ALPHA * EN_LM_ALPHA * EN_LM_ALPHA
        ja_size = JA_LM_ALPHA * JA_LM_ALPHA
        need = 8 + en_size + ja_size
        if len(section_bytes) < need:
            raise ValueError(f"MICRO_LM section too small: {len(section_bytes)} < {need}")
        ea, ja = struct.unpack_from("<II", section_bytes, 0)
        assert ea == EN_LM_ALPHA and ja == JA_LM_ALPHA
        self.en_3gram = np.frombuffer(section_bytes, dtype=np.uint8, count=en_size, offset=8)
        self.ja_2gram = np.frombuffer(section_bytes, dtype=np.uint8, count=ja_size, offset=8 + en_size)

    def en_score(self, c0: int, c1: int, c2: int) -> float:
        idx = (c0 * EN_LM_ALPHA + c1) * EN_LM_ALPHA + c2
        return dequantize_logp_u8(int(self.en_3gram[idx]))

    def ja_score(self, prev_h: int, cur_h: int) -> float:
        return dequantize_logp_u8(int(self.ja_2gram[prev_h * JA_LM_ALPHA + cur_h]))


def serialize_micro_lm(en_3gram: np.ndarray, ja_2gram: np.ndarray) -> bytes:
    assert en_3gram.shape == (EN_LM_ALPHA, EN_LM_ALPHA, EN_LM_ALPHA) and en_3gram.dtype == np.uint8
    assert ja_2gram.shape == (JA_LM_ALPHA, JA_LM_ALPHA) and ja_2gram.dtype == np.uint8
    return struct.pack("<II", EN_LM_ALPHA, JA_LM_ALPHA) + en_3gram.tobytes() + ja_2gram.tobytes()


class SmbdLexicons:
    """Loaded runtime lexicon bundle used by features.py, corpus_builder.py, and eval_gold.py."""

    def __init__(self, en_sec: bytes, ja_sec: bytes, lm_sec: bytes, canon_sec: bytes):
        self.en_sec = en_sec
        self.ja_sec = ja_sec
        self.lm_sec = lm_sec
        self.canon_sec = canon_sec
        self.en_trie = LoudsLexicon(en_sec)
        self.ja_trie = LoudsLexicon(ja_sec)
        self.micro_lm = MicroLM(lm_sec)
        self.canonical = CanonicalTable(canon_sec)

    @classmethod
    def from_container(cls, path: str) -> "SmbdLexicons":
        with open(path, "rb") as f:
            data = f.read()
        magic = data[:4]
        _, sections = unpack_container_sections(data, magic)
        return cls(
            en_sec=sections[SEC_EN_LOUDS],
            ja_sec=sections[SEC_JA_LOUDS],
            lm_sec=sections[SEC_MICRO_LM],
            canon_sec=sections[SEC_CANONICAL],
        )


def _cost_to_freq4(cost: int) -> int:
    """Map QGIX cost (lower=more frequent, typical 700..11000) to 4-bit log-freq 1..15."""
    clamped = max(700, min(11000, cost))
    norm = (11000.0 - clamped) / (11000.0 - 700.0)
    return max(1, min(15, int(round(1.0 + norm * 14.0))))


def build_lexicon_sections(
    qgix_path: str,
    slm_path: str,
    en_max_words: int = 30000,
    ja_max_words: int = 15000,
) -> Tuple[SmbdLexicons, dict]:
    print(f"[lexicon] Loading QGIX: {qgix_path}", flush=True)
    qgix_words = load_qgix_words(qgix_path)
    print(f"[lexicon] Parsed {len(qgix_words):,} English words from QGIX", flush=True)

    print(f"[lexicon] Loading SLM1: {slm_path}", flush=True)
    unigram_lp, ngram_keys, ngram_vals, slm_words = load_slm1(slm_path)
    print(f"[lexicon] Parsed {len(slm_words):,} Japanese readings from SLM1", flush=True)

    # 1. Build JA 15K Reading LOUDS Trie
    core_particles = [
        "は", "が", "を", "に", "で", "の", "と", "も", "へ", "や", "か", "ね", "よ", "わ", "さ",
        "あ", "い", "う", "え", "お", "て", "ば", "し", "り", "く", "な", "た",
    ]
    ja_dict: Dict[Tuple[int, ...], float] = {}
    for p in core_particles:
        ja_dict[tuple(utf8_to_hira_ids(p))] = 5.0
    for ids, score in slm_words:
        if len(ids) < 2:
            continue
        t = tuple(ids)
        if t not in ja_dict or score > ja_dict[t]:
            ja_dict[t] = score
    ja_ranked = sorted(ja_dict.items(), key=lambda kv: (-kv[1], len(kv[0]), kv[0]))[:ja_max_words]
    ja_entries: List[Tuple[Sequence[int], int]] = []
    for rank, (ids, _sc) in enumerate(ja_ranked):
        freq4 = max(1, min(15, int(round(15.0 - 14.0 * (rank / max(1, len(ja_ranked) - 1))))))
        ja_entries.append((ids, freq4))
    ja_sec = serialize_louds_lexicon(ja_entries)
    ja_word_set = {hira_ids_to_utf8(list(ids)) for ids, _ in ja_ranked}

    # 2. Build EN 30K LOUDS Trie (curated tech/contractions + top QGIX)
    en_map: Dict[str, Tuple[int, int]] = {}  # word -> (best_cost, extra_flags)
    for w, cost in qgix_words:
        if len(w) < 2 and w not in ("a", "i"):
            continue
        prev = en_map.get(w)
        if prev is None or cost < prev[0]:
            en_map[w] = (cost, 0)

    # Inject curated tech/brand/contraction terms with high frequency priority
    for w, canon in TECH_TERMS_CANONICAL.items():
        if not all(32 < ord(c) < 128 for c in w):
            continue
        # Ensure tech terms survive top-30K cut
        prev_cost = en_map[w][0] if w in en_map else 2800
        eff_cost = min(prev_cost, 3200)
        flags = EN_META_TECH
        if canon != w:
            flags |= EN_META_HAS_CANON
        en_map[w] = (eff_cost, flags)

    # Also ensure 'a' and 'i' are included
    en_map["a"] = (min(en_map.get("a", (900, 0))[0], 900), 0)
    en_map["i"] = (min(en_map.get("i", (900, 0))[0], 900), 0)

    # Sort by (cost ASC, len ASC, word ASC) and select top en_max_words
    en_ranked = sorted(en_map.items(), key=lambda kv: (kv[1][0], len(kv[0]), kv[0]))[:en_max_words]
    en_entries: List[Tuple[Sequence[int], int]] = []
    # Keep track of word bytes -> canonical string to map LOUDS BFS word_id cleanly
    canon_by_word: Dict[str, str] = {}
    for w, (cost, flags) in en_ranked:
        freq4 = _cost_to_freq4(cost)
        meta = freq4 | (flags & ~EN_META_FREQ_MASK)
        if w in JA_LOANWORDS:
            meta |= EN_META_JA_LOAN
        if w in EXPLICIT_DUAL_VALID or (
            len(w) <= 6 and is_strictly_romaji_parseable(w) and w not in TECH_TERMS_CANONICAL
        ):
            meta |= EN_META_DUAL_VALID
        if w in TECH_TERMS_CANONICAL and TECH_TERMS_CANONICAL[w] != w:
            meta |= EN_META_HAS_CANON
            canon_by_word[w] = TECH_TERMS_CANONICAL[w]
        en_entries.append(([ord(c) for c in w], meta))

    en_sec = serialize_louds_lexicon(en_entries)
    en_trie_tmp = LoudsLexicon(en_sec)
    canon_pairs: List[Tuple[int, str]] = []
    for w, canon in canon_by_word.items():
        wid, _ = en_trie_tmp.exact_lookup([ord(c) for c in w])
        if wid >= 0:
            canon_pairs.append((wid, canon))
    canon_sec = serialize_canonical_table(canon_pairs)

    # 3. Build EN char 3-gram [28, 28, 28] (excluding JA loanwords!)
    en_counts = np.full((EN_LM_ALPHA, EN_LM_ALPHA, EN_LM_ALPHA), 0.25, dtype=np.float64)
    for w, cost in qgix_words:
        if w in JA_LOANWORDS:
            continue
        weight = math.exp(-max(0, cost - 700) / 1800.0)
        seq = [0, 0] + [en_lm_char_id(c) for c in w] + [0]
        for i in range(len(seq) - 2):
            en_counts[seq[i], seq[i + 1], seq[i + 2]] += weight
    for w in TECH_TERMS_CANONICAL:
        if w in JA_LOANWORDS:
            continue
        seq = [0, 0] + [en_lm_char_id(c) for c in w] + [0]
        for i in range(len(seq) - 2):
            en_counts[seq[i], seq[i + 1], seq[i + 2]] += 0.8
    en_totals = en_counts.sum(axis=2, keepdims=True)
    en_logp = np.log(en_counts / en_totals)
    en_3gram_u8 = np.clip(
        np.rint(((en_logp - LM_LOGP_MIN) / (LM_LOGP_MAX - LM_LOGP_MIN)) * 255.0),
        0, 255,
    ).astype(np.uint8)

    # 4. Build JA mora 2-gram [88, 88] directly from SLM1
    ja_lp = np.full((JA_LM_ALPHA, JA_LM_ALPHA), -9.5, dtype=np.float64)
    # Fill unigram backoff
    for ch in range(1, min(len(unigram_lp), JA_LM_ALPHA)):
        ja_lp[:, ch] = max(LM_LOGP_MIN, min(LM_LOGP_MAX, float(unigram_lp[ch]) - 1.5))
    # Overwrite with exact SLM1 bigrams (c2==0 && c3==0)
    for k, v in zip(ngram_keys.tolist(), ngram_vals.tolist()):
        c0 = k & 0x7F
        c1 = (k >> 7) & 0x7F
        c2 = (k >> 14) & 0x7F
        c3 = (k >> 21) & 0x7F
        if c2 == 0 and c3 == 0 and c0 < JA_LM_ALPHA and c1 < JA_LM_ALPHA:
            lp = -12.0 + (float(v) / 255.0) * 12.0
            ja_lp[c0, c1] = max(LM_LOGP_MIN, min(LM_LOGP_MAX, lp))
    ja_2gram_u8 = np.clip(
        np.rint(((ja_lp - LM_LOGP_MIN) / (LM_LOGP_MAX - LM_LOGP_MIN)) * 255.0),
        0, 255,
    ).astype(np.uint8)

    lm_sec = serialize_micro_lm(en_3gram_u8, ja_2gram_u8)
    lexicons = SmbdLexicons(en_sec=en_sec, ja_sec=ja_sec, lm_sec=lm_sec, canon_sec=canon_sec)

    stats = {
        "en_words": len(en_ranked),
        "ja_words": len(ja_ranked),
        "ja_unique_surface": len(ja_word_set),
        "canonical_entries": len(canon_pairs),
        "en_louds_bytes": len(en_sec),
        "ja_louds_bytes": len(ja_sec),
        "micro_lm_bytes": len(lm_sec),
        "canonical_bytes": len(canon_sec),
        "total_lexicon_bytes": len(en_sec) + len(ja_sec) + len(lm_sec) + len(canon_sec),
        "qgix_sha256": sha256_file(qgix_path),
        "slm_sha256": sha256_file(slm_path),
    }
    print(f"[lexicon] Stats: {json.dumps(stats, indent=2)}", flush=True)
    return lexicons, stats


def save_lexicons_container(out_path: str, lexicons: SmbdLexicons, stats: dict) -> None:
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    meta_bytes = json.dumps(stats, sort_keys=True, ensure_ascii=False).encode("utf-8")
    sections = [
        b"",  # slot 0 unused in standalone SMBL
        lexicons.en_sec,
        lexicons.ja_sec,
        lexicons.lm_sec,
        lexicons.canon_sec,
        meta_bytes,
    ]
    blob = pack_container(
        magic=SMBL_MAGIC,
        version=SMBL_VERSION,
        flags=1,
        params=(0, 0, 0, 0, 72, 22),
        temperature=1.0,
        hysteresis_margin=0.0,
        smart_space_margin=0.0,
        sections=sections,
    )
    with open(out_path, "wb") as f:
        f.write(blob)
    manifest_path = out_path + ".manifest.json"
    write_manifest(manifest_path, {
        "file": os.path.basename(out_path),
        "size_bytes": len(blob),
        "sha256": sha256_file(out_path),
        "stats": stats,
    })
    print(f"[lexicon] Saved {out_path} ({len(blob):,} bytes) + manifest", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser(description="Build SMBD v1 LOUDS lexicons & micro-LMs.")
    ap.add_argument("--qgix", required=True, help="Path to app/src/main/assets/english/qwerty_glide_index.dat")
    ap.add_argument("--slm", required=True, help="Path to app/src/main/assets/glide/sumire_kana_v1.slm")
    ap.add_argument("--out", required=True, help="Output path for lexicons_v1.smbl")
    ap.add_argument("--en-max-words", type=int, default=30000)
    ap.add_argument("--ja-max-words", type=int, default=15000)
    args = ap.parse_args()

    lexicons, stats = build_lexicon_sections(
        qgix_path=args.qgix,
        slm_path=args.slm,
        en_max_words=args.en_max_words,
        ja_max_words=args.ja_max_words,
    )
    save_lexicons_container(args.out, lexicons, stats)

    # Self-verify round-trip lookups
    loaded = SmbdLexicons.from_container(args.out)
    for w in ("google", "github", "useeffect", "wi-fi", "don't", "ramen", "home"):
        wid, meta = loaded.en_trie.exact_lookup([ord(c) for c in w])
        assert wid >= 0 and meta is not None, f"Self-verify failed for EN word {w!r}"
        canon = loaded.canonical.lookup_by_word_id(wid)
        print(f"  [check EN] {w:12s} wid={wid:5d} meta=0x{meta:02x} canon={canon}", flush=True)


if __name__ == "__main__":
    main()
