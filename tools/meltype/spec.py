"""Shared binary format, vocabulary, preset, and quantization specification for SMBD v1.

Must match `app/src/main/cpp/meltype_boundary_native.{h,cpp}` bit-for-bit.
Uses Python stdlib + numpy only (no torch/datasets/sudachipy dependency).
"""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import struct
import zlib
from typing import Dict, List, Tuple

import numpy as np

# ---------------------------------------------------------------------------
# Binary format constants
# ---------------------------------------------------------------------------
SMBD_MAGIC = b"SMBD"
SMBD_VERSION = 1
SMBL_MAGIC = b"SMBL"
SMBL_VERSION = 1

HEADER_SIZE = 64
NUM_SECTIONS = 6
SECTION_ENTRY_SIZE = 16
DIR_OFFSET = HEADER_SIZE
DATA_START_OFFSET = HEADER_SIZE + NUM_SECTIONS * SECTION_ENTRY_SIZE  # 160

SEC_TCN_CRF = 0
SEC_EN_LOUDS = 1
SEC_JA_LOUDS = 2
SEC_MICRO_LM = 3
SEC_CANONICAL = 4
SEC_METADATA_JSON = 5

# ---------------------------------------------------------------------------
# Vocabulary & sequence dimensions
# ---------------------------------------------------------------------------
PAD_ID = 0
UNK_ID = 1
CTX_ID = 2
SEP_ID = 3
JA_KANJI_ID = 4
JA_HIRA_ID = 5
JA_KATA_ID = 6
JA_PUNCT_ID = 7
SPACE_ID = 8

PUNCT_CHARS = (
    "-", "'", "_", ".", "/", ":", "@", "+", "#", "?", "!", ",",
    "(", ")", ";", "=", "*", "%", "&", "$", "~", "[", "]", "{",
    "}", "\\", "|",
)
# 9..34 = 'a'..'z' (26), 35..44 = '0'..'9' (10), 45..71 = 27 punct chars -> total 72
assert 9 + 26 + 10 + len(PUNCT_CHARS) == 72

PUNCT_TO_ID: Dict[str, int] = {ch: 45 + i for i, ch in enumerate(PUNCT_CHARS)}
VOCAB_SIZE = 72
D_EMB = 24
NUM_FEATURES = 22
INPUT_DIM = D_EMB + NUM_FEATURES  # 46

# Tags (BIO scheme over 3 segment types)
TAG_B_RO = 0
TAG_I_RO = 1
TAG_B_EN = 2
TAG_I_EN = 3
TAG_B_SYM = 4
TAG_I_SYM = 5
NUM_TAGS = 6
TAG_NAMES = ("B-RO", "I-RO", "B-EN", "I-EN", "B-SYM", "I-SYM")

# Structural BIO legality matrix: LEGAL_TRANS[prev, next] == True iff valid.
# Prevents I-X from following anything other than B-X or I-X.
LEGAL_TRANS = np.ones((NUM_TAGS, NUM_TAGS), dtype=bool)
LEGAL_TRANS[:, TAG_I_RO] = False
LEGAL_TRANS[TAG_B_RO, TAG_I_RO] = True
LEGAL_TRANS[TAG_I_RO, TAG_I_RO] = True
LEGAL_TRANS[:, TAG_I_EN] = False
LEGAL_TRANS[TAG_B_EN, TAG_I_EN] = True
LEGAL_TRANS[TAG_I_EN, TAG_I_EN] = True
LEGAL_TRANS[:, TAG_I_SYM] = False
LEGAL_TRANS[TAG_B_SYM, TAG_I_SYM] = True
LEGAL_TRANS[TAG_I_SYM, TAG_I_SYM] = True

# Legal start tags (at position 0 of raw input)
LEGAL_START = np.array([True, False, True, False, True, False], dtype=bool)

MAX_CTX_LEN = 16
MAX_WINDOW_LEN = 64
SLIDING_STRIDE = 48
MAX_RAW_LEN = 256

# Micro-LM dimensions
EN_LM_ALPHA = 28  # 0=BOS/EOS/PAD, 1..26='a'..'z', 27=other('-', '\'')
JA_LM_ALPHA = 88  # 0=PAD, 1..83=U+3041..U+3093, 84='ゔ', 85='ー', 86=BOS, 87=EOS
LM_LOGP_MIN = -10.0
LM_LOGP_MAX = 0.0

# EN LOUDS 1-byte metadata bit flags
EN_META_FREQ_MASK = 0x0F
EN_META_DUAL_VALID = 1 << 4
EN_META_JA_LOAN = 1 << 5
EN_META_TECH = 1 << 6
EN_META_HAS_CANON = 1 << 7

# Dynamic rule limits & constants
MAX_DYNAMIC_RULES = 4096
MAX_DYNAMIC_KEY_LEN = 48
SOFT_BONUS_CLAMP = 6.0

# Model Flags in Header
MODEL_FLAG_HAS_LEXICON = 1 << 0
MODEL_FLAG_RULE_ONLY = 1 << 1
MODEL_FLAG_QAT_INT8 = 1 << 2


@dataclass(frozen=True)
class ModelPreset:
    name: str
    d_model: int
    num_layers: int
    kernel_size: int
    dilations: Tuple[int, ...]


PRESETS: Dict[str, ModelPreset] = {
    "smbd_tiny": ModelPreset(
        name="smbd_tiny",
        d_model=64,
        num_layers=4,
        kernel_size=5,
        dilations=(1, 2, 4, 1),
    ),
    "smbd_small": ModelPreset(
        name="smbd_small",
        d_model=96,
        num_layers=5,
        kernel_size=5,
        dilations=(1, 2, 4, 2, 1),
    ),
    "smbd_base": ModelPreset(
        name="smbd_base",
        d_model=128,
        num_layers=6,
        kernel_size=5,
        dilations=(1, 2, 4, 4, 2, 1),
    ),
}


def char_to_vocab_id(ch: str) -> int:
    """Exact mapping shared by Python and C++ `charToVocabId`."""
    cp = ord(ch)
    if 0x41 <= cp <= 0x5A:  # 'A'..'Z' -> lowercase id
        return 9 + (cp - 0x41)
    if 0x61 <= cp <= 0x7A:  # 'a'..'z'
        return 9 + (cp - 0x61)
    if 0x30 <= cp <= 0x39:  # '0'..'9'
        return 35 + (cp - 0x30)
    if ch in PUNCT_TO_ID:
        return PUNCT_TO_ID[ch]
    if ch in (" ", "\t", "\u3000"):
        return SPACE_ID
    if 0x3040 <= cp <= 0x309F:
        return JA_HIRA_ID
    if 0x30A0 <= cp <= 0x30FF or 0xFF65 <= cp <= 0xFF9F:
        return JA_KATA_ID
    if 0x4E00 <= cp <= 0x9FFF or 0x3400 <= cp <= 0x4DBF:
        return JA_KANJI_ID
    if ch in ("、", "。", "「", "」", "『", "』", "・", "！", "？", "（", "）", "：", "；", "，", "．"):
        return JA_PUNCT_ID
    return UNK_ID


def is_ascii_alpha(ch: str) -> bool:
    cp = ord(ch)
    return (0x41 <= cp <= 0x5A) or (0x61 <= cp <= 0x7A)


def is_ascii_upper(ch: str) -> bool:
    cp = ord(ch)
    return 0x41 <= cp <= 0x5A


def is_ascii_lower(ch: str) -> bool:
    cp = ord(ch)
    return 0x61 <= cp <= 0x7A


def is_ascii_digit(ch: str) -> bool:
    cp = ord(ch)
    return 0x30 <= cp <= 0x39


def is_code_punct(ch: str) -> bool:
    return ch in "_/.:@+#=*%&$~[]{}\\|"


def is_separator(ch: str) -> bool:
    return ch in " \t\n\r\u3000,;:!?()[]{}<>\"、。「」『』"


def is_word_boundary_punct(ch: str) -> bool:
    return ch in " \t\n\r\u3000,;:!?()[]{}<>\"'、。「」『』"


def en_lm_char_id(ch: str) -> int:
    """0=boundary/pad, 1..26='a'..'z', 27=other ('-', '\'')."""
    cp = ord(ch)
    if 0x41 <= cp <= 0x5A:
        return 1 + (cp - 0x41)
    if 0x61 <= cp <= 0x7A:
        return 1 + (cp - 0x61)
    if ch in ("-", "'"):
        return 27
    return 0


def quantize_logp_u8(lp: float) -> int:
    if lp < LM_LOGP_MIN:
        lp = LM_LOGP_MIN
    if lp > LM_LOGP_MAX:
        lp = LM_LOGP_MAX
    v = int(np.rint(((lp - LM_LOGP_MIN) / (LM_LOGP_MAX - LM_LOGP_MIN)) * 255.0))
    return max(0, min(255, v))


def dequantize_logp_u8(q: int) -> float:
    return LM_LOGP_MIN + (float(q) / 255.0) * (LM_LOGP_MAX - LM_LOGP_MIN)


def round_half_to_even_s8(x: np.ndarray) -> np.ndarray:
    """Matches C++ `std::lrintf` (round-to-nearest-even) clamped to [-127, 127]."""
    return np.clip(np.rint(x), -127.0, 127.0).astype(np.int8)


def quantize_rows_sym_int8(arr: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
    """Symmetric per-row INT8 quantization matching C++ `quantizeRowSymInt8`.

    Returns (q_int8[R, C], scales_fp32[R]).
    """
    arr = np.asarray(arr, dtype=np.float32)
    assert arr.ndim == 2
    max_abs = np.max(np.abs(arr), axis=1)
    scales = np.zeros(arr.shape[0], dtype=np.float32)
    q = np.zeros_like(arr, dtype=np.int8)
    nonzero = max_abs > 1e-8
    if np.any(nonzero):
        scales[nonzero] = max_abs[nonzero] / np.float32(127.0)
        inv = np.float32(127.0) / max_abs[nonzero]
        q[nonzero] = round_half_to_even_s8(arr[nonzero] * inv[:, None])
    return q, scales


def tags_to_spans(tags: List[int]) -> List[Tuple[int, int, int]]:
    """Convert BIO tags into list of (start, end, lang_class) where lang_class in {0=RO, 1=EN, 2=SYM}."""
    spans: List[Tuple[int, int, int]] = []
    n = len(tags)
    i = 0
    while i < n:
        cls = tags[i] // 2
        j = i + 1
        while j < n:
            if tags[j] == cls * 2 + 1:
                j += 1
            else:
                break
        spans.append((i, j, cls))
        i = j
    return spans


def spans_to_tags(length: int, spans: List[Tuple[int, int, int]]) -> List[int]:
    """Convert sorted disjoint (start, end, lang_class) spans covering [0, length) into BIO tags."""
    tags = [TAG_B_SYM] * length
    pos = 0
    for s, e, cls in spans:
        assert s == pos and s < e <= length and cls in (0, 1, 2), f"Invalid span {(s, e, cls)} for pos={pos}, len={length}"
        tags[s] = cls * 2
        for k in range(s + 1, e):
            tags[k] = cls * 2 + 1
        pos = e
    assert pos == length, f"Spans ended at {pos}, expected {length}"
    return tags


def is_valid_bio(tags: List[int]) -> bool:
    if not tags:
        return True
    if not (0 <= tags[0] < NUM_TAGS) or not LEGAL_START[tags[0]]:
        return False
    for i in range(1, len(tags)):
        if not (0 <= tags[i] < NUM_TAGS):
            return False
        if not LEGAL_TRANS[tags[i - 1], tags[i]]:
            return False
    return True


def align8(buf: bytearray) -> None:
    rem = len(buf) & 7
    if rem:
        buf.extend(b"\x00" * (8 - rem))


def pack_container(
    magic: bytes,
    version: int,
    flags: int,
    params: Tuple[int, int, int, int, int, int],
    temperature: float,
    hysteresis_margin: float,
    smart_space_margin: float,
    sections: List[bytes],
) -> bytes:
    """Pack a 64-byte header + 6×16-byte directory + 8-byte-aligned sections with CRC32."""
    assert len(magic) == 4
    assert len(sections) == NUM_SECTIONS
    body = bytearray()
    dir_entries: List[Tuple[int, int, int, int]] = []
    for sec in sections:
        align8(body)
        off = DATA_START_OFFSET + len(body)
        size = len(sec)
        body.extend(sec)
        sec_crc = zlib.crc32(sec) & 0xFFFFFFFF
        dir_entries.append((off, size, sec_crc, 0))

    d_model, num_layers, kernel_size, max_window_len, vocab_size, num_features = params
    # Header bytes [0..64):
    #   0..4   magic
    #   4..8   version (u32)
    #   8..12  flags (u32)
    #   12..16 crc32 of data[16:] (u32, patched below)
    #   16..20 total_size (u32)
    #   20..24 d_model (u32)
    #   24..28 num_layers (u32)
    #   28..32 kernel_size (u32)
    #   32..36 max_window_len (u32)
    #   36..40 vocab_size (u32)
    #   40..44 num_features (u32)
    #   44..48 temperature (f32)
    #   48..52 hysteresis_margin (f32)
    #   52..56 smart_space_margin (f32)
    #   56..64 reserved (8 bytes)
    total_size = DATA_START_OFFSET + len(body)
    hdr = struct.pack(
        "<4sIIIIIIIIIIfff8s",
        magic,
        version,
        flags,
        0,  # crc placeholder
        total_size,
        d_model,
        num_layers,
        kernel_size,
        max_window_len,
        vocab_size,
        num_features,
        float(temperature),
        float(hysteresis_margin),
        float(smart_space_margin),
        b"\x00" * 8,
    )
    assert len(hdr) == HEADER_SIZE
    directory = bytearray()
    for off, size, sec_crc, rsv in dir_entries:
        directory.extend(struct.pack("<IIII", off, size, sec_crc, rsv))
    assert len(directory) == NUM_SECTIONS * SECTION_ENTRY_SIZE

    out = bytearray(hdr)
    out.extend(directory)
    out.extend(body)
    crc = zlib.crc32(out[16:]) & 0xFFFFFFFF
    struct.pack_into("<I", out, 12, crc)
    return bytes(out)


def unpack_container_sections(data: bytes, expected_magic: bytes) -> Tuple[dict, List[bytes]]:
    if len(data) < DATA_START_OFFSET:
        raise ValueError(f"Buffer too small: {len(data)}")
    (
        magic, version, flags, stored_crc, total_size,
        d_model, num_layers, kernel_size, max_window_len, vocab_size, num_features,
        temperature, hysteresis_margin, smart_space_margin, _,
    ) = struct.unpack_from("<4sIIIIIIIIIIfff8s", data, 0)
    if magic != expected_magic:
        raise ValueError(f"Bad magic: {magic!r}, expected {expected_magic!r}")
    if total_size != len(data):
        raise ValueError(f"Size mismatch: header={total_size}, actual={len(data)}")
    calc_crc = zlib.crc32(data[16:]) & 0xFFFFFFFF
    if calc_crc != stored_crc:
        raise ValueError(f"CRC32 mismatch: stored={stored_crc:#x}, calc={calc_crc:#x}")
    sections: List[bytes] = []
    for i in range(NUM_SECTIONS):
        off, size, sec_crc, _ = struct.unpack_from("<IIII", data, DIR_OFFSET + i * SECTION_ENTRY_SIZE)
        if off + size > len(data):
            raise ValueError(f"Section {i} out of bounds")
        sec = data[off:off + size]
        if (zlib.crc32(sec) & 0xFFFFFFFF) != sec_crc:
            raise ValueError(f"Section {i} CRC32 mismatch")
        sections.append(sec)
    meta = {
        "version": version,
        "flags": flags,
        "d_model": d_model,
        "num_layers": num_layers,
        "kernel_size": kernel_size,
        "max_window_len": max_window_len,
        "vocab_size": vocab_size,
        "num_features": num_features,
        "temperature": temperature,
        "hysteresis_margin": hysteresis_margin,
        "smart_space_margin": smart_space_margin,
    }
    return meta, sections


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def write_manifest(path: str, entries: dict) -> None:
    with open(path, "w", encoding="utf-8") as f:
        json.dump(entries, f, indent=2, sort_keys=True, ensure_ascii=False)
