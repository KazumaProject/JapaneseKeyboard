"""Shared Romaji mora scanner, kana<->romaji converter, and Japanese ID table.

Matches `app/src/main/cpp/glide/slm_decoder.cpp` Hiragana IDs (1..85) and
`app/src/main/cpp/meltype_boundary_native.cpp` deterministic mora analysis bit-for-bit.
"""

from __future__ import annotations

import random
from typing import Dict, List, Tuple

import numpy as np

# Hiragana IDs matching slm_decoder.cpp:
#   1..83 = U+3041 ('ぁ') .. U+3093 ('ん')
#   84    = U+3094 ('ゔ')
#   85    = U+30FC ('ー')
#   86    = BOS
#   87    = EOS
HIRA_SOKUON_ID = 0x3063 - 0x3040  # 35 ('っ')
HIRA_HATSUON_ID = 0x3093 - 0x3040  # 83 ('ん')
HIRA_VU_ID = 84
HIRA_CHOON_ID = 85
HIRA_BOS_ID = 86
HIRA_EOS_ID = 87


def hira_char_to_id(ch: str) -> int:
    cp = ord(ch)
    if 0x3041 <= cp <= 0x3093:
        return cp - 0x3040
    if cp == 0x3094:
        return 84
    if cp == 0x30FC:
        return 85
    # Normalize katakana -> hiragana if encountered
    if 0x30A1 <= cp <= 0x30F3:
        return cp - 0x30A0
    if cp == 0x30F4:
        return 84
    return 0


def hira_id_to_char(hid: int) -> str:
    if 1 <= hid <= 83:
        return chr(0x3040 + hid)
    if hid == 84:
        return "\u3094"
    if hid == 85:
        return "\u30FC"
    return ""


def utf8_to_hira_ids(text: str) -> List[int]:
    out: List[int] = []
    for ch in text:
        hid = hira_char_to_id(ch)
        if hid > 0:
            out.append(hid)
    return out


def hira_ids_to_utf8(ids: List[int]) -> str:
    return "".join(hira_id_to_char(i) for i in ids)


# Standard Romaji table (exact match with C++ table in meltype_boundary_native.cpp)
# Tuple: (romaji_key, kana_string)
ROMAJI_ENTRIES: Tuple[Tuple[str, str], ...] = (
    # Vowels
    ("a", "あ"), ("i", "い"), ("u", "う"), ("e", "え"), ("o", "お"),
    # K
    ("ka", "か"), ("ki", "き"), ("ku", "く"), ("ke", "け"), ("ko", "こ"),
    ("kya", "きゃ"), ("kyi", "きぃ"), ("kyu", "きゅ"), ("kye", "きぇ"), ("kyo", "きょ"),
    ("ca", "か"), ("ci", "し"), ("cu", "く"), ("ce", "せ"), ("co", "こ"),
    # G
    ("ga", "が"), ("gi", "ぎ"), ("gu", "ぐ"), ("ge", "げ"), ("go", "ご"),
    ("gya", "ぎゃ"), ("gyi", "ぎぃ"), ("gyu", "ぎゅ"), ("gye", "ぎぇ"), ("gyo", "ぎょ"),
    # S
    ("sa", "さ"), ("si", "し"), ("su", "す"), ("se", "せ"), ("so", "そ"),
    ("shi", "し"), ("sha", "しゃ"), ("shu", "しゅ"), ("she", "しぇ"), ("sho", "しょ"),
    ("sya", "しゃ"), ("syi", "しぃ"), ("syu", "しゅ"), ("sye", "しぇ"), ("syo", "しょ"),
    # Z / J
    ("za", "ざ"), ("zi", "じ"), ("zu", "ず"), ("ze", "ぜ"), ("zo", "ぞ"),
    ("ji", "じ"), ("ja", "じゃ"), ("ju", "じゅ"), ("je", "じぇ"), ("jo", "じょ"),
    ("jya", "じゃ"), ("jyi", "じぃ"), ("jyu", "じゅ"), ("jye", "じぇ"), ("jyo", "じょ"),
    ("zya", "じゃ"), ("zyi", "じぃ"), ("zyu", "じゅ"), ("zye", "じぇ"), ("zyo", "じょ"),
    # T / C
    ("ta", "た"), ("ti", "ち"), ("tu", "つ"), ("te", "て"), ("to", "と"),
    ("chi", "ち"), ("cha", "ちゃ"), ("chu", "ちゅ"), ("che", "ちぇ"), ("cho", "ちょ"),
    ("tya", "ちゃ"), ("tyi", "ちぃ"), ("tyu", "ちゅ"), ("tye", "ちぇ"), ("tyo", "ちょ"),
    ("cya", "ちゃ"), ("cyi", "ちぃ"), ("cyu", "ちゅ"), ("cye", "ちぇ"), ("cyo", "ちょ"),
    ("tsu", "つ"), ("tsa", "つぁ"), ("tsi", "つぃ"), ("tse", "つぇ"), ("tso", "つぉ"),
    ("tha", "てゃ"), ("thi", "てぃ"), ("thu", "てゅ"), ("the", "てぇ"), ("tho", "てょ"),
    ("twu", "とぅ"),
    # D
    ("da", "だ"), ("di", "ぢ"), ("du", "づ"), ("de", "で"), ("do", "ど"),
    ("dya", "ぢゃ"), ("dyi", "ぢぃ"), ("dyu", "ぢゅ"), ("dye", "ぢぇ"), ("dyo", "ぢょ"),
    ("dha", "でゃ"), ("dhi", "でぃ"), ("dhu", "でゅ"), ("dhe", "でぇ"), ("dho", "でょ"),
    ("dwu", "どぅ"),
    # N
    ("na", "な"), ("ni", "に"), ("nu", "ぬ"), ("ne", "ね"), ("no", "の"),
    ("nya", "にゃ"), ("nyi", "にぃ"), ("nyu", "にゅ"), ("nye", "にぇ"), ("nyo", "にょ"),
    ("nn", "ん"), ("n'", "ん"), ("xn", "ん"),
    # H / F
    ("ha", "は"), ("hi", "ひ"), ("hu", "ふ"), ("he", "へ"), ("ho", "ほ"),
    ("fu", "ふ"), ("fa", "ふぁ"), ("fi", "ふぃ"), ("fe", "ふぇ"), ("fo", "ふぉ"),
    ("hya", "ひゃ"), ("hyi", "ひぃ"), ("hyu", "ひゅ"), ("hye", "ひぇ"), ("hyo", "ひょ"),
    ("fya", "ふゃ"), ("fyi", "ふぃ"), ("fyu", "ふゅ"), ("fye", "ふぇ"), ("fyo", "ふょ"),
    # B
    ("ba", "ば"), ("bi", "び"), ("bu", "ぶ"), ("be", "べ"), ("bo", "ぼ"),
    ("bya", "びゃ"), ("byi", "びぃ"), ("byu", "びゅ"), ("bye", "びぇ"), ("byo", "びょ"),
    # P
    ("pa", "ぱ"), ("pi", "ぴ"), ("pu", "ぷ"), ("pe", "ぺ"), ("po", "ぽ"),
    ("pya", "ぴゃ"), ("pyi", "ぴぃ"), ("pyu", "ぴゅ"), ("pye", "ぴぇ"), ("pyo", "ぴょ"),
    # M
    ("ma", "ま"), ("mi", "み"), ("mu", "む"), ("me", "め"), ("mo", "も"),
    ("mya", "みゃ"), ("myi", "みぃ"), ("myu", "みゅ"), ("mye", "みぇ"), ("myo", "みょ"),
    # Y
    ("ya", "や"), ("yi", "い"), ("yu", "ゆ"), ("ye", "いぇ"), ("yo", "よ"),
    # R
    ("ra", "ら"), ("ri", "り"), ("ru", "る"), ("re", "れ"), ("ro", "ろ"),
    ("rya", "りゃ"), ("ryi", "りぃ"), ("ryu", "りゅ"), ("rye", "りぇ"), ("ryo", "りょ"),
    # W
    ("wa", "わ"), ("wi", "うぃ"), ("wu", "う"), ("we", "うぇ"), ("wo", "を"),
    ("wha", "うぁ"), ("whi", "うぃ"), ("whe", "うぇ"), ("who", "うぉ"),
    # V / Q
    ("va", "ゔぁ"), ("vi", "ゔぃ"), ("vu", "ゔ"), ("ve", "ゔぇ"), ("vo", "ゔぉ"),
    ("qa", "くぁ"), ("qi", "くぃ"), ("qu", "く"), ("qe", "くぇ"), ("qo", "くぉ"),
    # Small kana
    ("la", "ぁ"), ("li", "ぃ"), ("lu", "ぅ"), ("le", "ぇ"), ("lo", "ぉ"),
    ("xa", "ぁ"), ("xi", "ぃ"), ("xu", "ぅ"), ("xe", "ぇ"), ("xo", "ぉ"),
    ("lya", "ゃ"), ("lyi", "ぃ"), ("lyu", "ゅ"), ("lye", "ぇ"), ("lyo", "ょ"),
    ("xya", "ゃ"), ("xyi", "ぃ"), ("xyu", "ゅ"), ("xye", "ぇ"), ("xyo", "ょ"),
    ("ltu", "っ"), ("ltsu", "っ"), ("xtu", "っ"), ("xtsu", "っ"),
    ("lwa", "ゎ"), ("xwa", "ゎ"), ("lka", "ヵ"), ("xka", "ヵ"), ("lke", "ヶ"), ("xke", "ヶ"),
    # Choonpu
    ("-", "ー"),
)

ROMAJI_TO_HIRA_IDS: Dict[str, Tuple[int, ...]] = {
    k: tuple(utf8_to_hira_ids(v)) for k, v in ROMAJI_ENTRIES
}
ROMAJI_KEYS_SET = set(ROMAJI_TO_HIRA_IDS.keys())
ROMAJI_MAX_LEN = max(len(k) for k in ROMAJI_TO_HIRA_IDS)

# Common Japanese particles / suffixes used as boundary hints (purely structural, shared with C++).
JA_PARTICLE_HINTS: Tuple[str, ...] = (
    "kara", "made", "desu", "masu", "suru", "shite", "site", "dake", "yori",
    "node", "noni", "kedo", "tara", "nara", "tte", "san", "kun", "chan",
    "wa", "ha", "ga", "wo", "ni", "de", "no", "to", "mo", "he", "ya", "ka", "ne", "yo",
)

# Consonants allowed for gemination (sokuon)
SOKUON_CONSONANTS = frozenset("ksthmrgzdbpfjcwyvq")
VOWELS = frozenset("aiueo")
NON_ROMAJI_LETTERS = frozenset("lvqx")  # Uncommon in natural Romaji (small/foreign kana only)

# Strictly-romaji subset (excludes l, v, x, q, c) for dual-valid checks
STRICT_ROMAJI_SINGLE_OK = frozenset("kstnhmyrwgzjdbpf")


def is_sokuon_pair(c1: str, c2: str) -> bool:
    return (c1 == c2 and c1 in SOKUON_CONSONANTS and c1 != "n") or (c1 == "t" and c2 == "c")


def is_mora_at(lower: str, i: int) -> Tuple[int, bool]:
    """Return (consumed_len, is_exact_mora) starting at lower[i] using exact deterministic rules.

    Note: Does NOT consume 'n' when followed by a vowel or 'y' (so 'na' is 2 chars, not 'n'+'a').
    Returns (0, False) if no valid Romaji mora starts at position i.
    """
    n = len(lower)
    c = lower[i]
    # 1. Check longest table entry (len 4 down to 1), skipping standalone '-' unless preceded by valid char
    for mlen in range(min(ROMAJI_MAX_LEN, n - i), 0, -1):
        sub = lower[i:i + mlen]
        if sub in ROMAJI_TO_HIRA_IDS:
            return mlen, True
    # 2. Sokuon double consonant (consumes 1 char and continues into next mora)
    if i + 1 < n and is_sokuon_pair(c, lower[i + 1]):
        return 1, True
    # 3. Single 'n' before non-vowel / non-y / end-of-string (hatsuon 'ん')
    if c == "n":
        if i + 1 == n:
            return 1, True
        nxt = lower[i + 1]
        if nxt not in VOWELS and nxt != "y":
            return 1, True
    return 0, False


def is_strictly_romaji_parseable(word: str) -> bool:
    """Exact port of strict Romaji parseability (excludes l/v/q/x/c to avoid loanword hijacking)."""
    lower = word.lower()
    n = len(lower)
    if n == 0:
        return False
    i = 0
    while i < n:
        c = lower[i]
        if c in VOWELS:
            i += 1
            continue
        if c == "n":
            if i + 1 == n:
                i += 1
                continue
            if lower[i + 1] == "n":
                i += 2
                continue
            if lower[i + 1] not in VOWELS and lower[i + 1] != "y":
                i += 1
                continue
        if i + 1 < n and lower[i + 1] == c and c in "ksthmyrgzdbpfjc":
            i += 1
            continue
        if i + 2 < n and lower[i + 2] in VOWELS:
            c2 = lower[i + 1]
            ok3 = (
                (c2 == "y" and c in "kstnhmrgzjdbpfc")
                or (c == "s" and c2 == "h")
                or (c == "c" and c2 == "h")
                or (c == "t" and c2 == "s" and lower[i + 2] == "u")
                or (c == "t" and c2 == "h" and lower[i + 2] in "iu")
                or (c == "d" and c2 == "h" and lower[i + 2] in "iu")
            )
            if ok3:
                i += 3
                continue
        if i + 1 < n and lower[i + 1] in VOWELS and c in STRICT_ROMAJI_SINGLE_OK:
            i += 2
            continue
        return False
    return True


def is_full_romaji_parseable(word: str) -> bool:
    """True if `word` parses cleanly end-to-end with the full Romaji table (incl. xtu/ltu/va/fa/qa)."""
    lower = word.lower()
    n = len(lower)
    if n == 0:
        return False
    i = 0
    while i < n:
        mlen, ok = is_mora_at(lower, i)
        if not ok or mlen <= 0:
            return False
        i += mlen
    return True


def analyze_romaji_ascii(
    raw_ascii: str,
) -> Tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Deterministic per-position Romaji structural analysis (exact C++ match).

    Returns 5 float32 arrays of shape [L]:
      - valid:               1.0 if position belongs to a valid mora starting at a valid boundary
      - mora_start:          1.0 if a valid mora starts at this position (in greedy left-to-right scan OR standalone)
      - mora_end:            1.0 if a valid mora ends right after this position
      - impossible_local:    1.0 if local char/cluster cannot occur in natural Japanese Romaji
      - particle_after_hint: 1.0 if position i ends a span immediately followed by a common JA particle
    """
    n = len(raw_ascii)
    lower = raw_ascii.lower()
    valid = np.zeros(n, dtype=np.float32)
    mora_start = np.zeros(n, dtype=np.float32)
    mora_end = np.zeros(n, dtype=np.float32)
    impossible = np.zeros(n, dtype=np.float32)
    particle_after = np.zeros(n, dtype=np.float32)

    # Dynamic programming reachability from every mora start (captures mid-string Romaji spans too!)
    for i in range(n):
        c = lower[i]
        # 1) Mark standalone mora validity at every position where a mora can start
        if "a" <= c <= "z" or c == "-" or c == "'":
            mlen, ok = is_mora_at(lower, i)
            if ok and mlen > 0:
                mora_start[i] = 1.0
                mora_end[i + mlen - 1] = 1.0
                # Discount rare foreign-only letters when checking clean validity
                is_rare = any(ch in NON_ROMAJI_LETTERS for ch in lower[i:i + mlen])
                if not is_rare:
                    for k in range(i, i + mlen):
                        valid[k] = 1.0

        # 2) Mark locally impossible Romaji clusters (e.g. 'gl', 'tr', 'pr', 'th' w/o i/u, trailing 'b'/'k'/'t'/'p'/'d'/'g'/'s'/'r'/'l'/'v'/'q'/'x')
        if "a" <= c <= "z":
            if c in NON_ROMAJI_LETTERS:
                impossible[i] = 1.0
            elif c == "c" and (i + 1 >= n or lower[i + 1] not in ("h", "a", "u", "o", "c")):
                impossible[i] = 1.0
            elif c not in VOWELS and c != "n" and c != "y":
                if i + 1 >= n:
                    # Single trailing consonant (other than 'n') is incomplete/impossible unless mid-typing
                    impossible[i] = 0.5
                else:
                    nxt = lower[i + 1]
                    if nxt in "bcdfghjklmnpqrstvwxz" and not is_sokuon_pair(c, nxt):
                        # Valid 2-char consonant onsets in Romaji: sh, ch, ts, th, dh, wh
                        is_onset = (
                            (c == "s" and nxt == "h")
                            or (c == "c" and nxt == "h")
                            or (c == "t" and nxt in ("s", "h"))
                            or (c == "d" and nxt == "h")
                            or (c == "w" and nxt == "h")
                        )
                        if not is_onset:
                            impossible[i] = 1.0
                        elif i + 2 >= n or lower[i + 2] not in VOWELS:
                            impossible[i] = 1.0
                    elif nxt == "y":
                        # Only valid with y-compatible consonants followed by vowel
                        if c not in "kstnhmrgzjdbpfc" or i + 2 >= n or lower[i + 2] not in VOWELS:
                            impossible[i] = 1.0
            elif c == "y":
                if i + 1 >= n or lower[i + 1] not in "auoei":
                    impossible[i] = 0.5
        elif c == "-":
            if i == 0 or (lower[i - 1] not in VOWELS and lower[i - 1] != "n"):
                impossible[i] = 0.5
        elif c == "'":
            if i == 0 or lower[i - 1] != "n":
                impossible[i] = 0.5

        # 3) Particle-after hint: if position i is immediately followed by a common JA particle
        #    that ends at string end or another mora start.
        nxt_pos = i + 1
        if nxt_pos < n:
            for p in JA_PARTICLE_HINTS:
                plen = len(p)
                if nxt_pos + plen <= n and lower[nxt_pos:nxt_pos + plen] == p:
                    end_p = nxt_pos + plen
                    if end_p == n or not ("a" <= lower[end_p] <= "z"):
                        particle_after[i] = 1.0
                        break
                    # Require stronger match (len >= 2) if followed by more letters
                    if plen >= 2:
                        _, ok_next = is_mora_at(lower, end_p)
                        if ok_next:
                            particle_after[i] = 1.0
                            break

    return valid, mora_start, mora_end, impossible, particle_after


def romaji_span_to_hira_ids(raw_ascii: str, flush_trailing_n: bool = True) -> List[int]:
    """Convert a raw Romaji ASCII span into Hiragana IDs (1..85) matching slm_decoder.cpp."""
    lower = raw_ascii.lower()
    n = len(lower)
    out: List[int] = []
    i = 0
    while i < n:
        c = lower[i]
        # Handle sokuon
        if i + 1 < n and is_sokuon_pair(c, lower[i + 1]):
            out.append(HIRA_SOKUON_ID)
            i += 1
            continue
        # Longest table match
        matched = False
        for mlen in range(min(ROMAJI_MAX_LEN, n - i), 0, -1):
            sub = lower[i:i + mlen]
            ids = ROMAJI_TO_HIRA_IDS.get(sub)
            if ids is not None:
                out.extend(ids)
                i += mlen
                matched = True
                break
        if matched:
            continue
        if c == "n":
            if i + 1 < n:
                nxt = lower[i + 1]
                if nxt not in VOWELS and nxt != "y":
                    out.append(HIRA_HATSUON_ID)
            elif flush_trailing_n:
                out.append(HIRA_HATSUON_ID)
            i += 1
            continue
        i += 1
    return out


# ---------------------------------------------------------------------------
# Kana -> multi-style Romaji converter (for training corpus generation only)
# ---------------------------------------------------------------------------
_HIRA_TO_ROMAJI_VARIANTS: Dict[str, Dict[str, Tuple[str, ...]]] = {
    "あ": {"h": ("a",), "k": ("a",)}, "い": {"h": ("i",), "k": ("i",)},
    "う": {"h": ("u",), "k": ("u",)}, "え": {"h": ("e",), "k": ("e",)},
    "お": {"h": ("o",), "k": ("o",)},
    "か": {"h": ("ka",), "k": ("ka",)}, "き": {"h": ("ki",), "k": ("ki",)},
    "く": {"h": ("ku",), "k": ("ku",)}, "け": {"h": ("ke",), "k": ("ke",)},
    "こ": {"h": ("ko",), "k": ("ko",)},
    "が": {"h": ("ga",), "k": ("ga",)}, "ぎ": {"h": ("gi",), "k": ("gi",)},
    "ぐ": {"h": ("gu",), "k": ("gu",)}, "げ": {"h": ("ge",), "k": ("ge",)},
    "ご": {"h": ("go",), "k": ("go",)},
    "さ": {"h": ("sa",), "k": ("sa",)}, "し": {"h": ("shi",), "k": ("si",)},
    "す": {"h": ("su",), "k": ("su",)}, "せ": {"h": ("se",), "k": ("se",)},
    "そ": {"h": ("so",), "k": ("so",)},
    "ざ": {"h": ("za",), "k": ("za",)}, "じ": {"h": ("ji",), "k": ("zi",)},
    "ず": {"h": ("zu",), "k": ("zu",)}, "ぜ": {"h": ("ze",), "k": ("ze",)},
    "ぞ": {"h": ("zo",), "k": ("zo",)},
    "た": {"h": ("ta",), "k": ("ta",)}, "ち": {"h": ("chi",), "k": ("ti",)},
    "つ": {"h": ("tsu",), "k": ("tu",)}, "て": {"h": ("te",), "k": ("te",)},
    "と": {"h": ("to",), "k": ("to",)},
    "だ": {"h": ("da",), "k": ("da",)}, "ぢ": {"h": ("di", "ji"), "k": ("di",)},
    "づ": {"h": ("du", "zu"), "k": ("du",)}, "で": {"h": ("de",), "k": ("de",)},
    "ど": {"h": ("do",), "k": ("do",)},
    "な": {"h": ("na",), "k": ("na",)}, "に": {"h": ("ni",), "k": ("ni",)},
    "ぬ": {"h": ("nu",), "k": ("nu",)}, "ね": {"h": ("ne",), "k": ("ne",)},
    "の": {"h": ("no",), "k": ("no",)},
    "は": {"h": ("ha",), "k": ("ha",)}, "ひ": {"h": ("hi",), "k": ("hi",)},
    "ふ": {"h": ("fu",), "k": ("hu",)}, "へ": {"h": ("he",), "k": ("he",)},
    "ほ": {"h": ("ho",), "k": ("ho",)},
    "ば": {"h": ("ba",), "k": ("ba",)}, "び": {"h": ("bi",), "k": ("bi",)},
    "ぶ": {"h": ("bu",), "k": ("bu",)}, "べ": {"h": ("be",), "k": ("be",)},
    "ぼ": {"h": ("bo",), "k": ("bo",)},
    "ぱ": {"h": ("pa",), "k": ("pa",)}, "ぴ": {"h": ("pi",), "k": ("pi",)},
    "ぷ": {"h": ("pu",), "k": ("pu",)}, "ぺ": {"h": ("pe",), "k": ("pe",)},
    "ぽ": {"h": ("po",), "k": ("po",)},
    "ま": {"h": ("ma",), "k": ("ma",)}, "み": {"h": ("mi",), "k": ("mi",)},
    "む": {"h": ("mu",), "k": ("mu",)}, "め": {"h": ("me",), "k": ("me",)},
    "も": {"h": ("mo",), "k": ("mo",)},
    "や": {"h": ("ya",), "k": ("ya",)}, "ゆ": {"h": ("yu",), "k": ("yu",)},
    "よ": {"h": ("yo",), "k": ("yo",)},
    "ら": {"h": ("ra",), "k": ("ra",)}, "り": {"h": ("ri",), "k": ("ri",)},
    "る": {"h": ("ru",), "k": ("ru",)}, "れ": {"h": ("re",), "k": ("re",)},
    "ろ": {"h": ("ro",), "k": ("ro",)},
    "わ": {"h": ("wa",), "k": ("wa",)}, "ゐ": {"h": ("wi",), "k": ("wi",)},
    "ゑ": {"h": ("we",), "k": ("we",)}, "を": {"h": ("wo",), "k": ("wo",)},
    "ゔ": {"h": ("vu",), "k": ("vu",)},
    "きゃ": {"h": ("kya",), "k": ("kya",)}, "きゅ": {"h": ("kyu",), "k": ("kyu",)}, "きょ": {"h": ("kyo",), "k": ("kyo",)},
    "ぎゃ": {"h": ("gya",), "k": ("gya",)}, "ぎゅ": {"h": ("gyu",), "k": ("gyu",)}, "ぎょ": {"h": ("gyo",), "k": ("gyo",)},
    "しゃ": {"h": ("sha",), "k": ("sya",)}, "しゅ": {"h": ("shu",), "k": ("syu",)}, "しょ": {"h": ("sho",), "k": ("syo",)},
    "しぇ": {"h": ("she",), "k": ("sye",)},
    "じゃ": {"h": ("ja",), "k": ("zya", "jya")}, "じゅ": {"h": ("ju",), "k": ("zyu", "jyu")}, "じょ": {"h": ("jo",), "k": ("zyo", "jyo")},
    "じぇ": {"h": ("je",), "k": ("zye", "jye")},
    "ちゃ": {"h": ("cha",), "k": ("tya", "cya")}, "ちゅ": {"h": ("chu",), "k": ("tyu", "cyu")}, "ちょ": {"h": ("cho",), "k": ("tyo", "cyo")},
    "ちぇ": {"h": ("che",), "k": ("tye", "cye")},
    "ぢゃ": {"h": ("dya",), "k": ("dya",)}, "ぢゅ": {"h": ("dyu",), "k": ("dyu",)}, "ぢょ": {"h": ("dyo",), "k": ("dyo",)},
    "にゃ": {"h": ("nya",), "k": ("nya",)}, "にゅ": {"h": ("nyu",), "k": ("nyu",)}, "にょ": {"h": ("nyo",), "k": ("nyo",)},
    "ひゃ": {"h": ("hya",), "k": ("hya",)}, "ひゅ": {"h": ("hyu",), "k": ("hyu",)}, "ひょ": {"h": ("hyo",), "k": ("hyo",)},
    "びゃ": {"h": ("bya",), "k": ("bya",)}, "びゅ": {"h": ("byu",), "k": ("byu",)}, "びょ": {"h": ("byo",), "k": ("byo",)},
    "ぴゃ": {"h": ("pya",), "k": ("pya",)}, "ぴゅ": {"h": ("pyu",), "k": ("pyu",)}, "ぴょ": {"h": ("pyo",), "k": ("pyo",)},
    "みゃ": {"h": ("mya",), "k": ("mya",)}, "みゅ": {"h": ("myu",), "k": ("myu",)}, "みょ": {"h": ("myo",), "k": ("myo",)},
    "りゃ": {"h": ("rya",), "k": ("rya",)}, "りゅ": {"h": ("ryu",), "k": ("ryu",)}, "りょ": {"h": ("ryo",), "k": ("ryo",)},
    "ふぁ": {"h": ("fa",), "k": ("fa",)}, "ふぃ": {"h": ("fi",), "k": ("fi",)}, "ふぇ": {"h": ("fe",), "k": ("fe",)}, "ふぉ": {"h": ("fo",), "k": ("fo",)},
    "てぃ": {"h": ("thi",), "k": ("thi",)}, "でぃ": {"h": ("dhi",), "k": ("dhi",)},
    "てゅ": {"h": ("thu",), "k": ("thu",)}, "でゅ": {"h": ("dhu",), "k": ("dhu",)},
    "うぃ": {"h": ("wi",), "k": ("wi",)}, "うぇ": {"h": ("we",), "k": ("we",)}, "うぉ": {"h": ("who",), "k": ("who",)},
    "つぁ": {"h": ("tsa",), "k": ("tsa",)}, "つぃ": {"h": ("tsi",), "k": ("tsi",)}, "つぇ": {"h": ("tse",), "k": ("tse",)}, "つぉ": {"h": ("tso",), "k": ("tso",)},
    "ゔぁ": {"h": ("va",), "k": ("va",)}, "ゔぃ": {"h": ("vi",), "k": ("vi",)}, "ゔぇ": {"h": ("ve",), "k": ("ve",)}, "ゔぉ": {"h": ("vo",), "k": ("vo",)},
    "ぁ": {"h": ("xa", "la"), "k": ("la", "xa")}, "ぃ": {"h": ("xi", "li"), "k": ("li", "xi")},
    "ぅ": {"h": ("xu", "lu"), "k": ("lu", "xu")}, "ぇ": {"h": ("xe", "le"), "k": ("le", "xe")},
    "ぉ": {"h": ("xo", "lo"), "k": ("lo", "xo")},
    "ゃ": {"h": ("xya", "lya"), "k": ("lya", "xya")}, "ゅ": {"h": ("xyu", "lyu"), "k": ("lyu", "xyu")},
    "ょ": {"h": ("xyo", "lyo"), "k": ("lyo", "xyo")},
    "ゎ": {"h": ("xwa", "lwa"), "k": ("lwa", "xwa")},
}


def kata_to_hira(text: str) -> str:
    out = []
    for ch in text:
        cp = ord(ch)
        if 0x30A1 <= cp <= 0x30F6:
            out.append(chr(cp - 0x60))
        else:
            out.append(ch)
    return "".join(out)


def kana_to_romaji_styled(
    kana: str,
    rng: random.Random,
    style: str = "hepburn",
    next_char_is_en_or_vowel: bool = False,
) -> str:
    """Convert hiragana/katakana to realistic Romaji with style variation."""
    h = kata_to_hira(kana)
    n = len(h)
    out: List[str] = []
    i = 0

    def pick_key() -> str:
        if style == "kunrei":
            return "k"
        if style == "mixed":
            return "k" if rng.random() < 0.35 else "h"
        return "h"

    while i < n:
        ch = h[i]
        if ch == "ー":
            out.append("-")
            i += 1
            continue
        if ch == "っ":
            if i + 1 < n and rng.random() > 0.08:
                nxt2 = h[i + 1:i + 3]
                entry = _HIRA_TO_ROMAJI_VARIANTS.get(nxt2) or _HIRA_TO_ROMAJI_VARIANTS.get(h[i + 1])
                if entry:
                    r = rng.choice(entry[pick_key()])
                    if r and r[0] in SOKUON_CONSONANTS:
                        out.append(r[0])
                        i += 1
                        continue
            out.append("xtu" if rng.random() < 0.5 else "ltu")
            i += 1
            continue
        if ch == "ん":
            nxt = h[i + 1] if i + 1 < n else ""
            if nxt in ("あ", "い", "う", "え", "お", "や", "ゆ", "よ", "な", "に", "ぬ", "ね", "の", "ん"):
                out.append("n'" if rng.random() < 0.12 else "nn")
            elif nxt == "" and next_char_is_en_or_vowel:
                out.append("nn" if rng.random() < 0.7 else "n")
            else:
                out.append("nn" if rng.random() < 0.25 else "n")
            i += 1
            continue
        if i + 1 < n and h[i:i + 2] in _HIRA_TO_ROMAJI_VARIANTS:
            entry = _HIRA_TO_ROMAJI_VARIANTS[h[i:i + 2]]
            out.append(rng.choice(entry[pick_key()]))
            i += 2
            continue
        if ch in _HIRA_TO_ROMAJI_VARIANTS:
            entry = _HIRA_TO_ROMAJI_VARIANTS[ch]
            out.append(rng.choice(entry[pick_key()]))
            i += 1
            continue
        # Pass through ASCII/digits/common punctuation if present
        if ord(ch) < 128:
            out.append(ch)
        i += 1
    return "".join(out)
