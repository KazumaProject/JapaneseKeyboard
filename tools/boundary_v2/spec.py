"""Shared SMBD v2 binary format specification, hashing, and presets (stdlib only).

Must match `app/src/main/cpp/romaji_english_boundary_native.h` / `.cpp` bit-for-bit.
"""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import os
import struct
from typing import Dict, List, Sequence, Tuple
import zlib

# ---------------------------------------------------------------------------
# Binary container constants (SMBD v2)
# ---------------------------------------------------------------------------
SMBD_MAGIC = b"SMBD"
SMBD_MAGIC_LE = 0x44424D53
SMBD_VERSION_V2 = 2
HEADER_SIZE_V2 = 64
NUM_SECTIONS_V2 = 8
SECTION_ENTRY_SIZE = 16
DATA_START_OFFSET_V2 = HEADER_SIZE_V2 + NUM_SECTIONS_V2 * SECTION_ENTRY_SIZE  # 192

SEC_NGRAM_HASH = 0
SEC_CTX_HASH = 1
SEC_CONFORMER = 2
SEC_SEMIMARKOV = 3
SEC_MICRO_LM_V2 = 4
SEC_CANONICAL_V2 = 5
SEC_AUX_LOUDS = 6
SEC_METADATA_JSON = 7

FLAG_HAS_AUX_LEXICON = 1 << 0
FLAG_RULE_ONLY = 1 << 1
FLAG_QAT_INT8 = 1 << 2
FLAG_HAS_NGRAM_HASH = 1 << 3
FLAG_HAS_CTX_HASH = 1 << 4
FLAG_SEMIMARKOV = 1 << 5

# ---------------------------------------------------------------------------
# Model & feature constants
# ---------------------------------------------------------------------------
LANG_RO = 0
LANG_EN = 1
LANG_SYM = 2
NUM_CLASSES = 3

VOCAB_SIZE = 72
PAD_ID = 0
UNK_ID = 1
CTX_ID = 2
SEP_ID = 3
JA_KANJI_ID = 4
JA_HIRA_ID = 5
JA_KATA_ID = 6
JA_PUNCT_ID = 7
SPACE_ID = 8

D_EMB = 24
NUM_BASE_FEATURES = 20
NUM_AUX_LEX_FEATURES = 9
NUM_FEATURES_V2 = NUM_BASE_FEATURES + NUM_AUX_LEX_FEATURES  # 29

MAX_CTX_LEN = 16
MAX_WINDOW_LEN = 96
MAX_SPAN_LEN = 96
MAX_RAW_LEN = 256
SLIDING_STRIDE_V2 = 72
SLIDING_MARGIN_V2 = 12

BOS_BYTE = 0x02
EOS_BYTE = 0x03

# EN 4-gram alphabet: 0=BOS/EOS/non-alpha, 1..26='a'..'z'
EN_LM_ALPHA_V2 = 27
EN_4GRAM_SIZE = EN_LM_ALPHA_V2 ** 4  # 531,441 bytes
JA_LM_ALPHA_V2 = 88
JA_2GRAM_SIZE = JA_LM_ALPHA_V2 ** 2  # 7,744 bytes
JA_3GRAM_MAX_ENTRIES = 32768
LM_LOGP_MIN_V2 = -12.0
LM_LOGP_MAX_V2 = 0.0

# Aux LOUDS 1-byte metadata layout (Plan B only)
EN_META_FREQ_MASK = 0x0F
EN_META_DUAL_VALID = 1 << 4
EN_META_JA_LOAN = 1 << 5
EN_META_TECH = 1 << 6

# Hash slots per raw position
NUM_LEFT_SLOTS = 4    # lengths 2, 3, 4, 5 ending at t
NUM_CENTER_SLOTS = 4  # [t-1..t+1], [t-2..t+1], [t-2..t+2], [t-3..t+2]
NUM_RIGHT_SLOTS = 4   # lengths 2, 3, 4, 5 starting at t

# FNV-1a 32-bit constants (exact match with C++)
FNV1A_OFFSET = 2166136261
FNV1A_PRIME = 16777619

# Hard binary size ceiling (strictly < 5.0 MB for production presets)
MAX_PRODUCTION_MODEL_BYTES = 5_000_000


@dataclass(frozen=True)
class ModelPresetV2:
    name: str
    d_model: int
    num_layers: int
    kernel_size: int
    dilations: Tuple[int, ...]
    attn_layer_mask: int
    num_heads: int
    max_rel_pos: int
    d_span: int
    max_len_bucket: int
    ng_left_buckets: int
    ng_left_dim: int
    ng_center_buckets: int
    ng_center_dim: int
    ng_right_buckets: int
    ng_right_dim: int
    ctx1_buckets: int
    ctx2_buckets: int
    ctx_dim: int
    use_aux_lexicon: bool

    @property
    def raw_in_dim(self) -> int:
        return (
            D_EMB
            + self.ng_left_dim
            + self.ng_center_dim
            + self.ng_right_dim
            + self.ctx_dim
            + NUM_FEATURES_V2
        )


PRESETS_V2: Dict[str, ModelPresetV2] = {
    # Plan A: completely dictionary-free (~4.82 MB)
    "v2_pure_neural": ModelPresetV2(
        name="v2_pure_neural",
        d_model=192,
        num_layers=6,
        kernel_size=7,
        dilations=(1, 2, 4, 2, 4, 1),
        attn_layer_mask=(1 << 2) | (1 << 5),  # L3 & L6 (0-indexed: 2, 5)
        num_heads=6,
        max_rel_pos=96,
        d_span=24,
        max_len_bucket=32,
        ng_left_buckets=16384,
        ng_left_dim=32,
        ng_center_buckets=32768,
        ng_center_dim=40,
        ng_right_buckets=16384,
        ng_right_dim=32,
        ctx1_buckets=8192,
        ctx2_buckets=4096,
        ctx_dim=24,
        use_aux_lexicon=False,
    ),
    # Plan B: neural-first + optional clean-room aux LOUDS (~4.79 MB)
    "v2_hybrid": ModelPresetV2(
        name="v2_hybrid",
        d_model=192,
        num_layers=6,
        kernel_size=7,
        dilations=(1, 2, 4, 2, 4, 1),
        attn_layer_mask=(1 << 2) | (1 << 5),
        num_heads=6,
        max_rel_pos=96,
        d_span=24,
        max_len_bucket=32,
        ng_left_buckets=16384,
        ng_left_dim=32,
        ng_center_buckets=32768,
        ng_center_dim=32,
        ng_right_buckets=16384,
        ng_right_dim=32,
        ctx1_buckets=8192,
        ctx2_buckets=4096,
        ctx_dim=24,
        use_aux_lexicon=True,
    ),
    # Fast smoke preset for local unit / MPS E2E tests
    "v2_smoke": ModelPresetV2(
        name="v2_smoke",
        d_model=48,
        num_layers=2,
        kernel_size=5,
        dilations=(1, 2),
        attn_layer_mask=(1 << 1),
        num_heads=4,
        max_rel_pos=96,
        d_span=12,
        max_len_bucket=32,
        ng_left_buckets=256,
        ng_left_dim=16,
        ng_center_buckets=512,
        ng_center_dim=16,
        ng_right_buckets=256,
        ng_right_dim=16,
        ctx1_buckets=256,
        ctx2_buckets=128,
        ctx_dim=16,
        use_aux_lexicon=False,
    ),
    "v2_smoke_hybrid": ModelPresetV2(
        name="v2_smoke_hybrid",
        d_model=48,
        num_layers=2,
        kernel_size=5,
        dilations=(1, 2),
        attn_layer_mask=(1 << 1),
        num_heads=4,
        max_rel_pos=96,
        d_span=12,
        max_len_bucket=32,
        ng_left_buckets=256,
        ng_left_dim=16,
        ng_center_buckets=512,
        ng_center_dim=16,
        ng_right_buckets=256,
        ng_right_dim=16,
        ctx1_buckets=256,
        ctx2_buckets=128,
        ctx_dim=16,
        use_aux_lexicon=True,
    ),
}


# ---------------------------------------------------------------------------
# Hashing (exact match with C++ fnv1aHash)
# ---------------------------------------------------------------------------
def fnv1a_32(payload: bytes, num_buckets: int) -> int:
    """FNV-1a 32-bit over `[len_byte] + payload`, masked to power-of-two `num_buckets`."""
    assert num_buckets > 0 and (num_buckets & (num_buckets - 1)) == 0
    h = FNV1A_OFFSET
    h = ((h ^ (len(payload) & 0xFF)) * FNV1A_PRIME) & 0xFFFFFFFF
    for b in payload:
        h = ((h ^ b) * FNV1A_PRIME) & 0xFFFFFFFF
    return h & (num_buckets - 1)


def hash_ctx1_cp(cp: int, num_buckets: int) -> int:
    if 0x41 <= cp <= 0x5A:
        cp += 32
    return fnv1a_32(struct.pack("<I", cp & 0xFFFFFFFF), num_buckets)


def hash_ctx2_cp(prev_cp: int, cur_cp: int, num_buckets: int) -> int:
    if 0x41 <= prev_cp <= 0x5A:
        prev_cp += 32
    if 0x41 <= cur_cp <= 0x5A:
        cur_cp += 32
    return fnv1a_32(struct.pack("<II", prev_cp & 0xFFFFFFFF, cur_cp & 0xFFFFFFFF), num_buckets)


# ---------------------------------------------------------------------------
# Character classification (exact match with C++)
# ---------------------------------------------------------------------------
def is_ascii_alpha(ch: str) -> bool:
    o = ord(ch)
    return (0x41 <= o <= 0x5A) or (0x61 <= o <= 0x7A)


def is_ascii_upper(ch: str) -> bool:
    o = ord(ch)
    return 0x41 <= o <= 0x5A


def is_ascii_lower(ch: str) -> bool:
    o = ord(ch)
    return 0x61 <= o <= 0x7A


def is_ascii_digit(ch: str) -> bool:
    o = ord(ch)
    return 0x30 <= o <= 0x39


_CODE_PUNCT = frozenset("_/.:@+#=*&%$~[]{}\\|")
_SEPARATORS = frozenset(" \t\n\r,;:!?()[]{}<>\"")

_PUNCT_VOCAB_MAP = {
    "-": 45, "'": 46, "_": 47, ".": 48, "/": 49, ":": 50, "@": 51, "+": 52,
    "#": 53, "?": 54, "!": 55, ",": 56, "(": 57, ")": 58, ";": 59, "=": 60,
    "*": 61, "%": 62, "&": 63, "$": 64, "~": 65, "[": 66, "]": 67, "{": 68,
    "}": 69, "\\": 70, "|": 71, " ": SPACE_ID, "\t": SPACE_ID,
}
_JA_PUNCT_CPS = frozenset((
    0x3001, 0x3002, 0x300C, 0x300D, 0x300E, 0x300F, 0x30FB,
    0xFF01, 0xFF1F, 0xFF08, 0xFF09, 0xFF1A, 0xFF1B, 0xFF0C, 0xFF0E,
))


def is_code_punct(ch: str) -> bool:
    return ch in _CODE_PUNCT


def is_separator(ch: str) -> bool:
    return ch in _SEPARATORS


def en_lm_char_id_v2(ch: str) -> int:
    o = ord(ch)
    if 0x41 <= o <= 0x5A:
        return 1 + (o - 0x41)
    if 0x61 <= o <= 0x7A:
        return 1 + (o - 0x61)
    return 0


def codepoint_to_vocab_id(cp: int) -> int:
    if 0x41 <= cp <= 0x5A:
        return 9 + (cp - 0x41)
    if 0x61 <= cp <= 0x7A:
        return 9 + (cp - 0x61)
    if 0x30 <= cp <= 0x39:
        return 35 + (cp - 0x30)
    if cp < 128:
        return _PUNCT_VOCAB_MAP.get(chr(cp), UNK_ID)
    if cp == 0x3000:
        return SPACE_ID
    if 0x3040 <= cp <= 0x309F:
        return JA_HIRA_ID
    if (0x30A0 <= cp <= 0x30FF) or (0xFF65 <= cp <= 0xFF9F):
        return JA_KATA_ID
    if (0x4E00 <= cp <= 0x9FFF) or (0x3400 <= cp <= 0x4DBF):
        return JA_KANJI_ID
    if cp in _JA_PUNCT_CPS:
        return JA_PUNCT_ID
    return UNK_ID


def char_to_vocab_id(ch: str) -> int:
    return codepoint_to_vocab_id(ord(ch))


# ---------------------------------------------------------------------------
# Span utilities
# ---------------------------------------------------------------------------
def normalize_spans(spans: Sequence[Tuple[int, int, int]], seq_len: int) -> List[Tuple[int, int, int]]:
    """Merge adjacent same-class spans and validate strict coverage of `[0, seq_len)`."""
    merged: List[Tuple[int, int, int]] = []
    for s, e, c in spans:
        if e <= s:
            continue
        if merged and merged[-1][2] == c and merged[-1][1] == s:
            merged[-1] = (merged[-1][0], e, c)
        else:
            merged.append((int(s), int(e), int(c)))
    if seq_len == 0:
        return []
    assert merged and merged[0][0] == 0 and merged[-1][1] == seq_len, (
        f"Spans must cover [0, {seq_len}), got {merged}"
    )
    for i in range(1, len(merged)):
        assert merged[i - 1][1] == merged[i][0], f"Gap/overlap in spans: {merged}"
        assert merged[i - 1][2] != merged[i][2], f"Unmerged same-class spans: {merged}"
    return merged


def spans_to_char_classes(seq_len: int, spans: Sequence[Tuple[int, int, int]]) -> List[int]:
    out = [LANG_RO] * seq_len
    for s, e, c in spans:
        for p in range(max(0, s), min(seq_len, e)):
            out[p] = int(c)
    return out


# ---------------------------------------------------------------------------
# CRC32, binary packing, and manifest helpers
# ---------------------------------------------------------------------------
def crc32_ieee(data: bytes) -> int:
    return zlib.crc32(data) & 0xFFFFFFFF


def pad8(data: bytes) -> bytes:
    rem = len(data) & 7
    return data if rem == 0 else data + (b"\x00" * (8 - rem))


def pad4(data: bytes) -> bytes:
    rem = len(data) & 3
    return data if rem == 0 else data + (b"\x00" * (4 - rem))


def pack_smbd_v2(
    *,
    flags: int,
    preset: ModelPresetV2,
    temperature: float,
    hysteresis_margin: float,
    smart_space_margin: float,
    sections: Sequence[bytes],
) -> bytes:
    """Pack 8 sections into an 8-byte-aligned SMBD v2 container with double CRC32."""
    assert len(sections) == NUM_SECTIONS_V2, f"Expected {NUM_SECTIONS_V2} sections, got {len(sections)}"
    entries = bytearray()
    payload = bytearray()
    cur_off = DATA_START_OFFSET_V2
    for sec in sections:
        aligned_sec = bytes(sec)
        sec_crc = crc32_ieee(aligned_sec)
        entries.extend(struct.pack("<4I", cur_off, len(aligned_sec), sec_crc, 0))
        payload.extend(aligned_sec)
        rem = len(aligned_sec) & 7
        if rem:
            pad_len = 8 - rem
            payload.extend(b"\x00" * pad_len)
            cur_off += len(aligned_sec) + pad_len
        else:
            cur_off += len(aligned_sec)

    total_size = DATA_START_OFFSET_V2 + len(payload)
    # Placeholders for CRC32 (bytes 12..16) computed after assembling [16..end)
    hdr_prefix = struct.pack(
        "<11I3f2I",
        SMBD_MAGIC_LE,
        SMBD_VERSION_V2,
        flags,
        0,  # total crc32 placeholder
        total_size,
        NUM_SECTIONS_V2,
        preset.d_model,
        preset.num_layers,
        MAX_WINDOW_LEN,
        NUM_FEATURES_V2,
        VOCAB_SIZE,
        float(temperature),
        float(hysteresis_margin),
        float(smart_space_margin),
        preset.d_span,
        MAX_SPAN_LEN,
    )
    assert len(hdr_prefix) == HEADER_SIZE_V2
    buf = bytearray(hdr_prefix)
    buf.extend(entries)
    buf.extend(payload)
    total_crc = crc32_ieee(bytes(buf[16:]))
    struct.pack_into("<I", buf, 12, total_crc)
    return bytes(buf)


def unpack_smbd_v2(blob: bytes) -> Tuple[dict, List[bytes]]:
    if len(blob) < DATA_START_OFFSET_V2:
        raise ValueError("SMBD v2 blob too small")
    vals = struct.unpack_from("<11I3f2I", blob, 0)
    magic, ver, flags, stored_crc, total_size, num_sec = vals[:6]
    if magic != SMBD_MAGIC_LE or ver != SMBD_VERSION_V2:
        raise ValueError(f"Invalid SMBD v2 header magic={magic:#x} ver={ver}")
    if total_size != len(blob):
        raise ValueError(f"Size mismatch: header={total_size} actual={len(blob)}")
    if num_sec != NUM_SECTIONS_V2:
        raise ValueError(f"Unexpected section count: {num_sec}")
    calc_crc = crc32_ieee(blob[16:])
    if calc_crc != stored_crc:
        raise ValueError(f"Total CRC32 mismatch: stored={stored_crc:#x} calc={calc_crc:#x}")
    sections: List[bytes] = []
    for i in range(NUM_SECTIONS_V2):
        off, sz, sec_crc, _ = struct.unpack_from("<4I", blob, HEADER_SIZE_V2 + i * SECTION_ENTRY_SIZE)
        if off + sz > len(blob):
            raise ValueError(f"Section {i} out of bounds")
        sec = blob[off:off + sz]
        if crc32_ieee(sec) != sec_crc:
            raise ValueError(f"Section {i} CRC32 mismatch")
        sections.append(sec)
    header = {
        "version": ver,
        "flags": flags,
        "d_model": vals[6],
        "num_layers": vals[7],
        "max_window_len": vals[8],
        "num_features": vals[9],
        "vocab_size": vals[10],
        "temperature": vals[11],
        "hysteresis_margin": vals[12],
        "smart_space_margin": vals[13],
        "d_span": vals[14],
        "max_span_len": vals[15],
    }
    return header, sections


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def write_manifest(path: str, payload: dict) -> None:
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(payload, f, indent=2, ensure_ascii=False, sort_keys=True)
    os.replace(tmp, path)
