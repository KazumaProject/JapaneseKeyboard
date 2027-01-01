"""Clean-room Romaji <-> Hiragana tables & v2 structural analyzer (stdlib + numpy only).

Fixes v1's flaws:
  - Splits `impossible_strict` (mid-word impossible letters/clusters only, NO 0.5 tail penalty)
    from `pending_tail` (incomplete valid Romaji consonant prefix at end of buffer).
  - Adds smooth `syllable_continuity` (5-char local window valid-mora fraction [0..1]).
Matches C++ `analyzeRomajiV2` bit-for-bit.
"""

from __future__ import annotations

from typing import Dict, List, Optional, Tuple
import random

import numpy as np

# Exact Hiragana IDs (1..85, BOS=86, EOS=87; matches JA mora LM alphabet=88)
HIRA_CHARS: Tuple[str, ...] = (
    "",
    "ぁ", "あ", "ぃ", "い", "ぅ", "う", "ぇ", "え", "ぉ", "お",
    "か", "が", "き", "ぎ", "く", "ぐ", "け", "げ", "こ", "ご",
    "さ", "ざ", "し", "じ", "す", "ず", "せ", "ぜ", "そ", "ぞ",
    "た", "だ", "ち", "ぢ", "っ", "つ", "づ", "て", "で", "と", "ど",
    "な", "に", "ぬ", "ね", "の",
    "は", "ば", "ぱ", "ひ", "び", "ぴ", "ふ", "ぶ", "ぷ", "へ", "べ", "ぺ", "ほ", "ぼ", "ぽ",
    "ま", "み", "む", "め", "も",
    "ゃ", "や", "ゅ", "ゆ", "ょ", "よ",
    "ら", "り", "る", "れ", "ろ", "ゎ", "わ", "ゐ", "ゑ", "を", "ん", "ゔ", "ー",
)
assert len(HIRA_CHARS) == 86
CHAR_TO_HIRA_ID: Dict[str, int] = {ch: idx for idx, ch in enumerate(HIRA_CHARS) if idx >= 1}
HIRA_SOKUON_ID = 35  # っ
HIRA_HATSUON_ID = 83 # ん
HIRA_BOS_ID = 86
HIRA_EOS_ID = 87

VOWELS = frozenset("aiueo")
NON_ROMAJI_RARE = frozenset("lvqx")
SOKUON_CONSONANTS = frozenset("ksthmdrgzbpfjcwvyq")
Y_COMPAT_CONSONANTS = frozenset("kstnhmrgzjdbpfc")
STRICT_CONSONANTS = frozenset("bcdfghjklmnpqrstvwxz")

# Ordered longest-first inside lookup; exact match with C++ kRomajiEntries
ROMAJI_TO_HIRA_IDS: Dict[str, Tuple[int, ...]] = {
    # 4-char
    "ltsu": (35,), "xtsu": (35,),
    # 3-char
    "kya": (13, 67), "kyi": (13, 3), "kyu": (13, 69), "kye": (13, 7), "kyo": (13, 71),
    "gya": (14, 67), "gyi": (14, 3), "gyu": (14, 69), "gye": (14, 7), "gyo": (14, 71),
    "shi": (23,), "sha": (23, 67), "shu": (23, 69), "she": (23, 7), "sho": (23, 71),
    "sya": (23, 67), "syi": (23, 3), "syu": (23, 69), "sye": (23, 7), "syo": (23, 71),
    "jya": (24, 67), "jyi": (24, 3), "jyu": (24, 69), "jye": (24, 7), "jyo": (24, 71),
    "zya": (24, 67), "zyi": (24, 3), "zyu": (24, 69), "zye": (24, 7), "zyo": (24, 71),
    "chi": (33,), "cha": (33, 67), "chu": (33, 69), "che": (33, 7), "cho": (33, 71),
    "tya": (33, 67), "tyi": (33, 3), "tyu": (33, 69), "tye": (33, 7), "tyo": (33, 71),
    "cya": (33, 67), "cyi": (33, 3), "cyu": (33, 69), "cye": (33, 7), "cyo": (33, 71),
    "tsu": (36,), "tsa": (36, 1), "tsi": (36, 3), "tse": (36, 7), "tso": (36, 9),
    "tha": (38, 67), "thi": (38, 3), "thu": (38, 69), "the": (38, 7), "tho": (38, 71),
    "twu": (40, 5),
    "dya": (34, 67), "dyi": (34, 3), "dyu": (34, 69), "dye": (34, 7), "dyo": (34, 71),
    "dha": (39, 67), "dhi": (39, 3), "dhu": (39, 69), "dhe": (39, 7), "dho": (39, 71),
    "dwu": (41, 5),
    "nya": (43, 67), "nyi": (43, 3), "nyu": (43, 69), "nye": (43, 7), "nyo": (43, 71),
    "hya": (50, 67), "hyi": (50, 3), "hyu": (50, 69), "hye": (50, 7), "hyo": (50, 71),
    "fya": (53, 67), "fyi": (53, 3), "fyu": (53, 69), "fye": (53, 7), "fyo": (53, 71),
    "bya": (51, 67), "byi": (51, 3), "byu": (51, 69), "bye": (51, 7), "byo": (51, 71),
    "pya": (52, 67), "pyi": (52, 3), "pyu": (52, 69), "pye": (52, 7), "pyo": (52, 71),
    "mya": (63, 67), "myi": (63, 3), "myu": (63, 69), "mye": (63, 7), "myo": (63, 71),
    "rya": (74, 67), "ryi": (74, 3), "ryu": (74, 69), "rye": (74, 7), "ryo": (74, 71),
    "wha": (6, 1), "whi": (6, 3), "whe": (6, 7), "who": (6, 9),
    "lya": (67,), "lyi": (3,), "lyu": (69,), "lye": (7,), "lyo": (71,),
    "xya": (67,), "xyi": (3,), "xyu": (69,), "xye": (7,), "xyo": (71,),
    "ltu": (35,), "xtu": (35,), "lwa": (78,), "xwa": (78,),
    # 2-char
    "ka": (11,), "ki": (13,), "ku": (15,), "ke": (17,), "ko": (19,),
    "ca": (11,), "ci": (23,), "cu": (15,), "ce": (27,), "co": (19,),
    "ga": (12,), "gi": (14,), "gu": (16,), "ge": (18,), "go": (20,),
    "sa": (21,), "si": (23,), "su": (25,), "se": (27,), "so": (29,),
    "za": (22,), "zi": (24,), "zu": (26,), "ze": (28,), "zo": (30,),
    "ji": (24,), "ja": (24, 67), "ju": (24, 69), "je": (24, 7), "jo": (24, 71),
    "ta": (31,), "ti": (33,), "tu": (36,), "te": (38,), "to": (40,),
    "da": (32,), "di": (34,), "du": (37,), "de": (39,), "do": (41,),
    "na": (42,), "ni": (43,), "nu": (44,), "ne": (45,), "no": (46,),
    "nn": (83,), "n'": (83,), "xn": (83,),
    "ha": (47,), "hi": (50,), "hu": (53,), "he": (56,), "ho": (59,),
    "fu": (53,), "fa": (53, 1), "fi": (53, 3), "fe": (53, 7), "fo": (53, 9),
    "ba": (48,), "bi": (51,), "bu": (54,), "be": (57,), "bo": (60,),
    "pa": (49,), "pi": (52,), "pu": (55,), "pe": (58,), "po": (61,),
    "ma": (62,), "mi": (63,), "mu": (64,), "me": (65,), "mo": (66,),
    "ya": (68,), "yi": (4,), "yu": (70,), "ye": (4, 7), "yo": (72,),
    "ra": (73,), "ri": (74,), "ru": (75,), "re": (76,), "ro": (77,),
    "wa": (79,), "wi": (6, 3), "wu": (6,), "we": (6, 7), "wo": (82,),
    "va": (84, 1), "vi": (84, 3), "vu": (84,), "ve": (84, 7), "vo": (84, 9),
    "qa": (15, 1), "qi": (15, 3), "qu": (15,), "qe": (15, 7), "qo": (15, 9),
    "la": (1,), "li": (3,), "lu": (5,), "le": (7,), "lo": (9,),
    "xa": (1,), "xi": (3,), "xu": (5,), "xe": (7,), "xo": (9,),
    # 1-char
    "a": (2,), "i": (4,), "u": (6,), "e": (8,), "o": (10,), "-": (85,),
}
ROMAJI_MAX_LEN = 4

JA_PARTICLE_HINTS: Tuple[str, ...] = (
    "kara", "made", "desu", "masu", "suru", "shite", "site", "dake", "yori",
    "node", "noni", "kedo", "tara", "nara", "tte", "san", "kun", "chan",
    "wa", "ha", "ga", "wo", "ni", "de", "no", "to", "mo", "he", "ya", "ka", "ne", "yo",
)

# Valid incomplete consonant prefixes at buffer end (for PENDING_TAIL)
VALID_ROMAJI_PREFIXES = frozenset({
    "k", "s", "t", "n", "h", "m", "y", "r", "w", "g", "z", "j", "d", "b", "p", "f", "c",
    "sh", "ch", "ts", "th", "dh", "wh", "sy", "ty", "cy", "zy", "jy", "ky", "gy",
    "ny", "hy", "fy", "by", "py", "my", "ry", "dy",
})

# Kana -> Romaji tables for corpus generation (Hepburn / Kunrei / mixed)
_HIRA_TO_HEPBURN: Dict[str, str] = {
    "あ": "a", "い": "i", "う": "u", "え": "e", "お": "o",
    "か": "ka", "き": "ki", "く": "ku", "け": "ke", "こ": "ko",
    "が": "ga", "ぎ": "gi", "ぐ": "gu", "げ": "ge", "ご": "go",
    "さ": "sa", "し": "shi", "す": "su", "せ": "se", "そ": "so",
    "ざ": "za", "じ": "ji", "ず": "zu", "ぜ": "ze", "ぞ": "zo",
    "た": "ta", "ち": "chi", "つ": "tsu", "て": "te", "と": "to",
    "だ": "da", "ぢ": "ji", "づ": "zu", "で": "de", "ど": "do",
    "な": "na", "に": "ni", "ぬ": "nu", "ね": "ne", "の": "no",
    "は": "ha", "ひ": "hi", "ふ": "fu", "へ": "he", "ほ": "ho",
    "ば": "ba", "び": "bi", "ぶ": "bu", "べ": "be", "ぼ": "bo",
    "ぱ": "pa", "ぴ": "pi", "ぷ": "pu", "ぺ": "pe", "ぽ": "po",
    "ま": "ma", "み": "mi", "む": "mu", "め": "me", "も": "mo",
    "や": "ya", "ゆ": "yu", "よ": "yo",
    "ら": "ra", "り": "ri", "る": "ru", "れ": "re", "ろ": "ro",
    "わ": "wa", "を": "wo", "ん": "n", "ー": "-", "ゔ": "vu",
    "ぁ": "la", "ぃ": "li", "ぅ": "lu", "ぇ": "le", "ぉ": "lo",
    "ゃ": "lya", "ゅ": "lyu", "ょ": "lyo", "ゎ": "lwa",
}
_HIRA_TO_KUNREI: Dict[str, str] = {
    **_HIRA_TO_HEPBURN,
    "し": "si", "ち": "ti", "つ": "tu", "ふ": "hu", "じ": "zi", "ぢ": "di", "づ": "du",
}
_YOON_HEPBURN: Dict[str, str] = {
    "きゃ": "kya", "きゅ": "kyu", "きょ": "kyo", "ぎゃ": "gya", "ぎゅ": "gyu", "ぎょ": "gyo",
    "しゃ": "sha", "しゅ": "shu", "しぇ": "she", "しょ": "sho",
    "じゃ": "ja", "じゅ": "ju", "じぇ": "je", "じょ": "jo",
    "ちゃ": "cha", "ちゅ": "chu", "ちぇ": "che", "ちょ": "cho",
    "にゃ": "nya", "にゅ": "nyu", "にょ": "nyo",
    "ひゃ": "hya", "ひゅ": "hyu", "ひょ": "hyo",
    "びゃ": "bya", "びゅ": "byu", "びょ": "byo",
    "ぴゃ": "pya", "ぴゅ": "pyu", "ぴょ": "pyo",
    "みゃ": "mya", "みゅ": "myu", "みょ": "myo",
    "りゃ": "rya", "りゅ": "ryu", "りょ": "ryo",
    "ふぁ": "fa", "ふぃ": "fi", "ふぇ": "fe", "ふぉ": "fo",
    "てぃ": "thi", "でぃ": "dhi", "うぃ": "wi", "うぇ": "we", "うぉ": "who",
    "ヴぁ": "va", "ゔぁ": "va", "ゔぃ": "vi", "ゔぇ": "ve", "ゔぉ": "vo",
}
_YOON_KUNREI: Dict[str, str] = {
    **_YOON_HEPBURN,
    "しゃ": "sya", "しゅ": "syu", "しぇ": "sye", "しょ": "syo",
    "じゃ": "zya", "じゅ": "zyu", "じぇ": "zye", "じょ": "zyo",
    "ちゃ": "tya", "ちゅ": "tyu", "ちぇ": "tye", "ちょ": "tyo",
}


def kata_to_hira(text: str) -> str:
    out = []
    for ch in text:
        o = ord(ch)
        if 0x30A1 <= o <= 0x30F6:
            out.append(chr(o - 0x60))
        elif ch == "ヴ":
            out.append("ゔ")
        else:
            out.append(ch)
    return "".join(out)


def utf8_to_hira_ids(text: str) -> Optional[List[int]]:
    hira = kata_to_hira(text)
    ids: List[int] = []
    for ch in hira:
        hid = CHAR_TO_HIRA_ID.get(ch)
        if hid is None:
            return None
        ids.append(hid)
    return ids


def kana_to_romaji_styled(
    hira: str,
    rng: random.Random,
    style: str = "hepburn",
    next_char_is_en_or_vowel: bool = False,
) -> str:
    if style == "mixed":
        use_kunrei = rng.random() < 0.35
    else:
        use_kunrei = (style == "kunrei")
    single_tbl = _HIRA_TO_KUNREI if use_kunrei else _HIRA_TO_HEPBURN
    yoon_tbl = _YOON_KUNREI if use_kunrei else _YOON_HEPBURN
    out: List[str] = []
    i = 0
    n = len(hira)
    while i < n:
        ch = hira[i]
        if ch == "っ":
            if i + 1 < n:
                nxt = yoon_tbl.get(hira[i + 1:i + 3]) or single_tbl.get(hira[i + 1], "")
                if nxt and nxt[0] not in VOWELS and nxt[0] != "n" and rng.random() < 0.92:
                    out.append(nxt[0])
                else:
                    out.append("xtu" if rng.random() < 0.5 else "ltu")
            else:
                out.append("xtu")
            i += 1
            continue
        if ch == "ん":
            nxt_ch = hira[i + 1] if i + 1 < n else ""
            nxt_rom = single_tbl.get(nxt_ch, "") if nxt_ch else ""
            need_sep = (
                (nxt_rom and (nxt_rom[0] in VOWELS or nxt_rom[0] == "y" or nxt_rom[0] == "n"))
                or (i + 1 == n and next_char_is_en_or_vowel)
            )
            if need_sep:
                out.append("nn" if rng.random() < 0.72 else "n'")
            else:
                out.append("nn" if rng.random() < 0.18 else "n")
            i += 1
            continue
        if i + 1 < n and hira[i:i + 2] in yoon_tbl:
            out.append(yoon_tbl[hira[i:i + 2]])
            i += 2
            continue
        out.append(single_tbl.get(ch, ""))
        i += 1
    return "".join(out)


def is_sokuon_pair(c1: str, c2: str) -> bool:
    return (c1 == c2 and c1 in SOKUON_CONSONANTS) or (c1 == "t" and c2 == "c")


def is_romaji_onset2(c: str, nxt: str) -> bool:
    return (
        (c == "s" and nxt == "h")
        or (c == "c" and nxt == "h")
        or (c == "t" and (nxt == "s" or nxt == "h"))
        or (c == "d" and nxt == "h")
        or (c == "w" and nxt == "h")
    )


def is_mora_at(lower: str, i: int) -> int:
    """Return consumed ASCII length if a valid Romaji mora starts at `i`, else 0."""
    n = len(lower)
    for mlen in range(min(ROMAJI_MAX_LEN, n - i), 0, -1):
        if lower[i:i + mlen] in ROMAJI_TO_HIRA_IDS:
            return mlen
    ch = lower[i]
    if i + 1 < n and is_sokuon_pair(ch, lower[i + 1]):
        return 1
    if ch == "n":
        if i + 1 == n or (lower[i + 1] not in VOWELS and lower[i + 1] != "y"):
            return 1
    return 0


def is_particle_start_at(lower: str, pos: int) -> bool:
    n = len(lower)
    for p in JA_PARTICLE_HINTS:
        plen = len(p)
        if pos + plen <= n and lower[pos:pos + plen] == p:
            end_p = pos + plen
            if end_p == n or not ("a" <= lower[end_p] <= "z"):
                return True
            if plen >= 2 and is_mora_at(lower, end_p) > 0:
                return True
    return False


def is_strictly_romaji_parseable(s: str) -> bool:
    lower = s.lower()
    n = len(lower)
    if n == 0:
        return False
    i = 0
    while i < n:
        ch = lower[i]
        if ch in NON_ROMAJI_RARE:
            return False
        step = is_mora_at(lower, i)
        if step <= 0:
            return False
        i += step
    return True


def romaji_to_hira_ids_prefix(lower: str, start: int, max_chars: int = 26) -> List[Tuple[int, Tuple[int, ...]]]:
    """Greedy deterministic conversion returning list of (end_char_exclusive, hira_ids)."""
    n = len(lower)
    limit = min(n, start + max_chars)
    out: List[Tuple[int, Tuple[int, ...]]] = []
    i = start
    while i < limit:
        ch = lower[i]
        if not ("a" <= ch <= "z" or ch in "-'"):
            break
        emitted: Optional[Tuple[int, ...]] = None
        step = 0
        if i + 1 < limit and is_sokuon_pair(ch, lower[i + 1]):
            emitted = (HIRA_SOKUON_ID,)
            step = 1
        else:
            for mlen in range(min(ROMAJI_MAX_LEN, limit - i), 0, -1):
                ids = ROMAJI_TO_HIRA_IDS.get(lower[i:i + mlen])
                if ids is not None:
                    emitted = ids
                    step = mlen
                    break
            if emitted is None and ch == "n":
                if i + 1 < limit and lower[i + 1] not in VOWELS and lower[i + 1] != "y":
                    emitted = (HIRA_HATSUON_ID,)
                    step = 1
                elif i + 1 == limit:
                    emitted = (HIRA_HATSUON_ID,)
                    step = 1
        if not emitted or step <= 0:
            break
        i += step
        out.append((i, emitted))
    return out


def analyze_romaji_v2(
    raw_ascii: str,
) -> Tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Analyze Romaji structural features (exact match with C++ `analyzeRomajiV2`).

    Returns 7 float32 arrays of length `len(raw_ascii)`:
      valid, mora_start, mora_end, impossible_strict, pending_tail, syllable_continuity, particle_after
    """
    n = len(raw_ascii)
    lower = raw_ascii.lower()
    valid = np.zeros(n, dtype=np.float32)
    mora_start = np.zeros(n, dtype=np.float32)
    mora_end = np.zeros(n, dtype=np.float32)
    impossible_strict = np.zeros(n, dtype=np.float32)
    pending_tail = np.zeros(n, dtype=np.float32)
    continuity = np.zeros(n, dtype=np.float32)
    particle_after = np.zeros(n, dtype=np.float32)

    for i in range(n):
        c = lower[i]
        if ("a" <= c <= "z") or c in "-'":
            mlen = is_mora_at(lower, i)
            if mlen > 0:
                mora_start[i] = 1.0
                mora_end[i + mlen - 1] = 1.0
                if not any(lower[k] in NON_ROMAJI_RARE for k in range(i, i + mlen)):
                    valid[i:i + mlen] = 1.0

        # impossible_strict: ONLY clear mid-word non-Romaji patterns (NO trailing consonant penalty!)
        if "a" <= c <= "z":
            if c in NON_ROMAJI_RARE:
                impossible_strict[i] = 1.0
            elif c == "c":
                if i + 1 < n and lower[i + 1] not in ("h", "a", "u", "o", "c"):
                    impossible_strict[i] = 1.0
            elif c not in VOWELS and c != "n" and c != "y":
                if i + 1 < n:
                    nxt = lower[i + 1]
                    if nxt in STRICT_CONSONANTS and not is_sokuon_pair(c, nxt):
                        if not is_romaji_onset2(c, nxt):
                            impossible_strict[i] = 1.0
                        elif i + 2 < n and lower[i + 2] not in VOWELS:
                            impossible_strict[i] = 1.0
                    elif nxt == "y":
                        if c not in Y_COMPAT_CONSONANTS or (i + 2 < n and lower[i + 2] not in VOWELS):
                            impossible_strict[i] = 1.0
            elif c == "y":
                if i + 1 < n and lower[i + 1] not in VOWELS:
                    impossible_strict[i] = 0.5
        elif c == "-":
            if i == 0 or (lower[i - 1] not in VOWELS and lower[i - 1] != "n"):
                impossible_strict[i] = 0.5
        elif c == "'":
            if i == 0 or lower[i - 1] != "n":
                impossible_strict[i] = 0.5

        if i + 1 < n and is_particle_start_at(lower, i + 1):
            particle_after[i] = 1.0

    # Dedicated PENDING_TAIL flag: incomplete valid Romaji consonant prefix right at buffer end
    if n > 0:
        for plen in (2, 1):
            if n >= plen:
                suf = lower[n - plen:n]
                if suf in VALID_ROMAJI_PREFIXES:
                    # Only mark if not already covered by a vowel/standalone mora ending at n-1
                    if suf == "n":
                        break
                    # Check previous char is vowel/n/start/sep/matching sokuon/valid mora end
                    prev_ok = (n - plen == 0) or (lower[n - plen - 1] in VOWELS) or (lower[n - plen - 1] == "n") or (not ("a" <= lower[n - plen - 1] <= "z")) or (mora_end[n - plen - 1] > 0.5)
                    if prev_ok:
                        pending_tail[n - plen:n] = 1.0
                        break

    # Smooth 5-char window syllable continuity: fraction of valid[j] in [i-2..i+2]
    for i in range(n):
        lo = max(0, i - 2)
        hi = min(n, i + 3)
        cnt = hi - lo
        s = 0.0
        for j in range(lo, hi):
            s += float(valid[j])
        continuity[i] = float(s / float(cnt)) if cnt > 0 else 0.0

    return valid, mora_start, mora_end, impossible_strict, pending_tail, continuity, particle_after
