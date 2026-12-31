#include "meltype_boundary_native.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <limits>
#include <queue>

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define SMBD_USE_NEON 1
#if defined(__linux__)
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#endif
#else
#define SMBD_USE_NEON 0
#endif

#if SMBD_USE_NEON && (defined(__clang__) || defined(__GNUC__))
#define SMBD_CAN_RUNTIME_DOTPROD 1
#else
#define SMBD_CAN_RUNTIME_DOTPROD 0
#endif

namespace converter_native::meltype {

namespace {

constexpr float kNegInf = -1e30f;
constexpr float kLayerNormEps = 1e-5f;
constexpr float kLmLogpMin = -10.0f;
constexpr float kLmLogpMax = 0.0f;
constexpr uint8_t kHiraSokuonId = 35u;  // 'っ'
constexpr uint8_t kHiraHatsuonId = 83u; // 'ん'
constexpr uint8_t kHiraBosId = 86u;

inline float loadF32(const uint8_t* base, size_t idx) {
    float v = 0.0f;
    std::memcpy(&v, base + idx * sizeof(float), sizeof(float));
    return v;
}

inline uint32_t loadU32(const uint8_t* base, size_t idx) {
    uint32_t v = 0;
    std::memcpy(&v, base + idx * sizeof(uint32_t), sizeof(uint32_t));
    return v;
}

inline bool hasArmDotProd() {
#if !SMBD_CAN_RUNTIME_DOTPROD
    return false;
#elif defined(__ARM_FEATURE_DOTPROD) || defined(__APPLE__)
    return true;
#elif defined(__linux__)
    static const bool supported = (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
    return supported;
#else
    return false;
#endif
}

// IEEE 802.3 CRC32 (matches Python zlib.crc32)
uint32_t crc32Update(uint32_t crc, const uint8_t* data, size_t len) {
    static const auto table = []() {
        uint32_t t[256];
        for (uint32_t i = 0; i < 256; ++i) {
            uint32_t c = i;
            for (int j = 0; j < 8; ++j) {
                c = (c & 1u) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
            }
            t[i] = c;
        }
        return std::vector<uint32_t>(t, t + 256);
    }();
    for (size_t i = 0; i < len; ++i) {
        crc = table[(crc ^ data[i]) & 0xFFu] ^ (crc >> 8);
    }
    return crc;
}

// ---------------------------------------------------------------------------
// Character classification & UTF-8 decoding (exact match with spec.py)
// ---------------------------------------------------------------------------
inline bool isAsciiAlpha(char ch) {
    return (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z');
}
inline bool isAsciiUpper(char ch) { return ch >= 'A' && ch <= 'Z'; }
inline bool isAsciiLower(char ch) { return ch >= 'a' && ch <= 'z'; }
inline bool isAsciiDigit(char ch) { return ch >= '0' && ch <= '9'; }
inline char toLowerAscii(char ch) {
    return (ch >= 'A' && ch <= 'Z') ? static_cast<char>(ch + 32) : ch;
}
inline bool isVowelAscii(char c) {
    return c == 'a' || c == 'i' || c == 'u' || c == 'e' || c == 'o';
}

inline bool isCodePunct(char ch) {
    switch (ch) {
        case '_': case '/': case '.': case ':': case '@': case '+': case '#':
        case '=': case '*': case '%': case '&': case '$': case '~': case '[':
        case ']': case '{': case '}': case '\\': case '|':
            return true;
        default:
            return false;
    }
}

inline bool isSeparatorChar(char ch) {
    switch (ch) {
        case ' ': case '\t': case '\n': case '\r': case ',': case ';':
        case ':': case '!': case '?': case '(': case ')': case '[':
        case ']': case '{': case '}': case '<': case '>': case '"':
            return true;
        default:
            return false;
    }
}

inline uint8_t enLmCharId(char ch) {
    if (ch >= 'A' && ch <= 'Z') return static_cast<uint8_t>(1 + (ch - 'A'));
    if (ch >= 'a' && ch <= 'z') return static_cast<uint8_t>(1 + (ch - 'a'));
    if (ch == '-' || ch == '\'') return 27u;
    return 0u;
}

inline int32_t codePointToVocabId(uint32_t cp) {
    if (cp >= 0x41u && cp <= 0x5Au) return static_cast<int32_t>(9 + (cp - 0x41u));
    if (cp >= 0x61u && cp <= 0x7Au) return static_cast<int32_t>(9 + (cp - 0x61u));
    if (cp >= 0x30u && cp <= 0x39u) return static_cast<int32_t>(35 + (cp - 0x30u));
    if (cp < 128u) {
        switch (static_cast<char>(cp)) {
            case '-': return 45; case '\'': return 46; case '_': return 47; case '.': return 48;
            case '/': return 49; case ':': return 50; case '@': return 51; case '+': return 52;
            case '#': return 53; case '?': return 54; case '!': return 55; case ',': return 56;
            case '(': return 57; case ')': return 58; case ';': return 59; case '=': return 60;
            case '*': return 61; case '%': return 62; case '&': return 63; case '$': return 64;
            case '~': return 65; case '[': return 66; case ']': return 67; case '{': return 68;
            case '}': return 69; case '\\': return 70; case '|': return 71;
            case ' ': case '\t': return 8;
            default: return 1;
        }
    }
    if (cp == 0x3000u) return 8; // full-width space
    if (cp >= 0x3040u && cp <= 0x309Fu) return 5; // JA_HIRA
    if ((cp >= 0x30A0u && cp <= 0x30FFu) || (cp >= 0xFF65u && cp <= 0xFF9Fu)) return 6; // JA_KATA
    if ((cp >= 0x4E00u && cp <= 0x9FFFu) || (cp >= 0x3400u && cp <= 0x4DBFu)) return 4; // JA_KANJI
    switch (cp) {
        case 0x3001u: case 0x3002u: case 0x300Cu: case 0x300Du: case 0x300Eu:
        case 0x300Fu: case 0x30FBu: case 0xFF01u: case 0xFF1Fu: case 0xFF08u:
        case 0xFF09u: case 0xFF1Au: case 0xFF1Bu: case 0xFF0Cu: case 0xFF0Eu:
            return 7; // JA_PUNCT
        default:
            return 1; // UNK
    }
}

// ---------------------------------------------------------------------------
// Exact stack-free UTF-8 tail decoder for zero-alloc segment()
// ---------------------------------------------------------------------------
void decodeUtf8TailNoAlloc(std::string_view utf8, int32_t max_chars, uint32_t* out_cps, int32_t& out_len) {
    uint32_t ring[64];
    int32_t write = 0;
    int32_t count = 0;
    size_t i = 0;
    const size_t n = utf8.size();
    while (i < n) {
        uint8_t b0 = static_cast<uint8_t>(utf8[i]);
        uint32_t cp = 0xFFFDu;
        size_t adv = 1;
        if (b0 < 0x80u) {
            cp = b0;
            adv = 1;
        } else if ((b0 & 0xE0u) == 0xC0u && i + 1 < n) {
            cp = ((b0 & 0x1Fu) << 6) | (static_cast<uint8_t>(utf8[i + 1]) & 0x3Fu);
            adv = 2;
        } else if ((b0 & 0xF0u) == 0xE0u && i + 2 < n) {
            cp = ((b0 & 0x0Fu) << 12) |
                 ((static_cast<uint8_t>(utf8[i + 1]) & 0x3Fu) << 6) |
                 (static_cast<uint8_t>(utf8[i + 2]) & 0x3Fu);
            adv = 3;
        } else if ((b0 & 0xF8u) == 0xF0u && i + 3 < n) {
            cp = ((b0 & 0x07u) << 18) |
                 ((static_cast<uint8_t>(utf8[i + 1]) & 0x3Fu) << 12) |
                 ((static_cast<uint8_t>(utf8[i + 2]) & 0x3Fu) << 6) |
                 (static_cast<uint8_t>(utf8[i + 3]) & 0x3Fu);
            adv = 4;
        }
        ring[write] = cp;
        write = (write + 1) & 63;
        if (count < 64) ++count;
        i += adv;
    }
    const int32_t take = std::min(count, max_chars);
    for (int32_t k = 0; k < take; ++k) {
        const int32_t idx = (write - take + k + 64) & 63;
        out_cps[k] = ring[idx];
    }
    out_len = take;
}

// ---------------------------------------------------------------------------
// Standard Romaji table & deterministic mora analyzer (exact match with romaji.py)
// ---------------------------------------------------------------------------
struct RomajiEntry {
    const char* key;
    uint8_t len;
    uint8_t out_len;
    uint8_t ids[2];
};

// Exact Hiragana ID mapping matching tools/meltype/romaji.py & slm_decoder.cpp
constexpr RomajiEntry kRomajiEntries[] = {
    // 4-char
    {"ltsu", 4, 1, {35, 0}}, {"xtsu", 4, 1, {35, 0}},
    // 3-char
    {"kya", 3, 2, {13, 67}}, {"kyi", 3, 2, {13, 3}},  {"kyu", 3, 2, {13, 69}}, {"kye", 3, 2, {13, 7}},  {"kyo", 3, 2, {13, 71}},
    {"gya", 3, 2, {14, 67}}, {"gyi", 3, 2, {14, 3}},  {"gyu", 3, 2, {14, 69}}, {"gye", 3, 2, {14, 7}},  {"gyo", 3, 2, {14, 71}},
    {"shi", 3, 1, {23, 0}},  {"sha", 3, 2, {23, 67}}, {"shu", 3, 2, {23, 69}}, {"she", 3, 2, {23, 7}},  {"sho", 3, 2, {23, 71}},
    {"sya", 3, 2, {23, 67}}, {"syi", 3, 2, {23, 3}},  {"syu", 3, 2, {23, 69}}, {"sye", 3, 2, {23, 7}},  {"syo", 3, 2, {23, 71}},
    {"jya", 3, 2, {24, 67}}, {"jyi", 3, 2, {24, 3}},  {"jyu", 3, 2, {24, 69}}, {"jye", 3, 2, {24, 7}},  {"jyo", 3, 2, {24, 71}},
    {"zya", 3, 2, {24, 67}}, {"zyi", 3, 2, {24, 3}},  {"zyu", 3, 2, {24, 69}}, {"zye", 3, 2, {24, 7}},  {"zyo", 3, 2, {24, 71}},
    {"chi", 3, 1, {33, 0}},  {"cha", 3, 2, {33, 67}}, {"chu", 3, 2, {33, 69}}, {"che", 3, 2, {33, 7}},  {"cho", 3, 2, {33, 71}},
    {"tya", 3, 2, {33, 67}}, {"tyi", 3, 2, {33, 3}},  {"tyu", 3, 2, {33, 69}}, {"tye", 3, 2, {33, 7}},  {"tyo", 3, 2, {33, 71}},
    {"cya", 3, 2, {33, 67}}, {"cyi", 3, 2, {33, 3}},  {"cyu", 3, 2, {33, 69}}, {"cye", 3, 2, {33, 7}},  {"cyo", 3, 2, {33, 71}},
    {"tsu", 3, 1, {36, 0}},  {"tsa", 3, 2, {36, 1}},  {"tsi", 3, 2, {36, 3}},  {"tse", 3, 2, {36, 7}},  {"tso", 3, 2, {36, 9}},
    {"tha", 3, 2, {38, 67}}, {"thi", 3, 2, {38, 3}},  {"thu", 3, 2, {38, 69}}, {"the", 3, 2, {38, 7}},  {"tho", 3, 2, {38, 71}},
    {"twu", 3, 2, {40, 5}},
    {"dya", 3, 2, {34, 67}}, {"dyi", 3, 2, {34, 3}},  {"dyu", 3, 2, {34, 69}}, {"dye", 3, 2, {34, 7}},  {"dyo", 3, 2, {34, 71}},
    {"dha", 3, 2, {39, 67}}, {"dhi", 3, 2, {39, 3}},  {"dhu", 3, 2, {39, 69}}, {"dhe", 3, 2, {39, 7}},  {"dho", 3, 2, {39, 71}},
    {"dwu", 3, 2, {41, 5}},
    {"nya", 3, 2, {43, 67}}, {"nyi", 3, 2, {43, 3}},  {"nyu", 3, 2, {43, 69}}, {"nye", 3, 2, {43, 7}},  {"nyo", 3, 2, {43, 71}},
    {"hya", 3, 2, {50, 67}}, {"hyi", 3, 2, {50, 3}},  {"hyu", 3, 2, {50, 69}}, {"hye", 3, 2, {50, 7}},  {"hyo", 3, 2, {50, 71}},
    {"fya", 3, 2, {53, 67}}, {"fyi", 3, 2, {53, 3}},  {"fyu", 3, 2, {53, 69}}, {"fye", 3, 2, {53, 7}},  {"fyo", 3, 2, {53, 71}},
    {"bya", 3, 2, {51, 67}}, {"byi", 3, 2, {51, 3}},  {"byu", 3, 2, {51, 69}}, {"bye", 3, 2, {51, 7}},  {"byo", 3, 2, {51, 71}},
    {"pya", 3, 2, {52, 67}}, {"pyi", 3, 2, {52, 3}},  {"pyu", 3, 2, {52, 69}}, {"pye", 3, 2, {52, 7}},  {"pyo", 3, 2, {52, 71}},
    {"mya", 3, 2, {63, 67}}, {"myi", 3, 2, {63, 3}},  {"myu", 3, 2, {63, 69}}, {"mye", 3, 2, {63, 7}},  {"myo", 3, 2, {63, 71}},
    {"rya", 3, 2, {74, 67}}, {"ryi", 3, 2, {74, 3}},  {"ryu", 3, 2, {74, 69}}, {"rye", 3, 2, {74, 7}},  {"ryo", 3, 2, {74, 71}},
    {"wha", 3, 2, {6, 1}},   {"whi", 3, 2, {6, 3}},   {"whe", 3, 2, {6, 7}},   {"who", 3, 2, {6, 9}},
    {"lya", 3, 1, {67, 0}},  {"lyi", 3, 1, {3, 0}},   {"lyu", 3, 1, {69, 0}},  {"lye", 3, 1, {7, 0}},   {"lyo", 3, 1, {71, 0}},
    {"xya", 3, 1, {67, 0}},  {"xyi", 3, 1, {3, 0}},   {"xyu", 3, 1, {69, 0}},  {"xye", 3, 1, {7, 0}},   {"xyo", 3, 1, {71, 0}},
    {"ltu", 3, 1, {35, 0}},  {"xtu", 3, 1, {35, 0}},  {"lwa", 3, 1, {78, 0}},  {"xwa", 3, 1, {78, 0}},
    {"lka", 3, 0, {0, 0}},  {"xka", 3, 0, {0, 0}},  {"lke", 3, 0, {0, 0}},  {"xke", 3, 0, {0, 0}},
    // 2-char
    {"ka", 2, 1, {11, 0}}, {"ki", 2, 1, {13, 0}}, {"ku", 2, 1, {15, 0}}, {"ke", 2, 1, {17, 0}}, {"ko", 2, 1, {19, 0}},
    {"ca", 2, 1, {11, 0}}, {"ci", 2, 1, {23, 0}}, {"cu", 2, 1, {15, 0}}, {"ce", 2, 1, {27, 0}}, {"co", 2, 1, {19, 0}},
    {"ga", 2, 1, {12, 0}}, {"gi", 2, 1, {14, 0}}, {"gu", 2, 1, {16, 0}}, {"ge", 2, 1, {18, 0}}, {"go", 2, 1, {20, 0}},
    {"sa", 2, 1, {21, 0}}, {"si", 2, 1, {23, 0}}, {"su", 2, 1, {25, 0}}, {"se", 2, 1, {27, 0}}, {"so", 2, 1, {29, 0}},
    {"za", 2, 1, {22, 0}}, {"zi", 2, 1, {24, 0}}, {"zu", 2, 1, {26, 0}}, {"ze", 2, 1, {28, 0}}, {"zo", 2, 1, {30, 0}},
    {"ji", 2, 1, {24, 0}}, {"ja", 2, 2, {24, 67}}, {"ju", 2, 2, {24, 69}}, {"je", 2, 2, {24, 7}}, {"jo", 2, 2, {24, 71}},
    {"ta", 2, 1, {31, 0}}, {"ti", 2, 1, {33, 0}}, {"tu", 2, 1, {36, 0}}, {"te", 2, 1, {38, 0}}, {"to", 2, 1, {40, 0}},
    {"da", 2, 1, {32, 0}}, {"di", 2, 1, {34, 0}}, {"du", 2, 1, {37, 0}}, {"de", 2, 1, {39, 0}}, {"do", 2, 1, {41, 0}},
    {"na", 2, 1, {42, 0}}, {"ni", 2, 1, {43, 0}}, {"nu", 2, 1, {44, 0}}, {"ne", 2, 1, {45, 0}}, {"no", 2, 1, {46, 0}},
    {"nn", 2, 1, {83, 0}}, {"n'", 2, 1, {83, 0}}, {"xn", 2, 1, {83, 0}},
    {"ha", 2, 1, {47, 0}}, {"hi", 2, 1, {50, 0}}, {"hu", 2, 1, {53, 0}}, {"he", 2, 1, {56, 0}}, {"ho", 2, 1, {59, 0}},
    {"fu", 2, 1, {53, 0}}, {"fa", 2, 2, {53, 1}}, {"fi", 2, 2, {53, 3}}, {"fe", 2, 2, {53, 7}}, {"fo", 2, 2, {53, 9}},
    {"ba", 2, 1, {48, 0}}, {"bi", 2, 1, {51, 0}}, {"bu", 2, 1, {54, 0}}, {"be", 2, 1, {57, 0}}, {"bo", 2, 1, {60, 0}},
    {"pa", 2, 1, {49, 0}}, {"pi", 2, 1, {52, 0}}, {"pu", 2, 1, {55, 0}}, {"pe", 2, 1, {58, 0}}, {"po", 2, 1, {61, 0}},
    {"ma", 2, 1, {62, 0}}, {"mi", 2, 1, {63, 0}}, {"mu", 2, 1, {64, 0}}, {"me", 2, 1, {65, 0}}, {"mo", 2, 1, {66, 0}},
    {"ya", 2, 1, {68, 0}}, {"yi", 2, 1, {4, 0}},  {"yu", 2, 1, {70, 0}}, {"ye", 2, 2, {4, 7}},  {"yo", 2, 1, {72, 0}},
    {"ra", 2, 1, {73, 0}}, {"ri", 2, 1, {74, 0}}, {"ru", 2, 1, {75, 0}}, {"re", 2, 1, {76, 0}}, {"ro", 2, 1, {77, 0}},
    {"wa", 2, 1, {79, 0}}, {"wi", 2, 2, {6, 3}},  {"wu", 2, 1, {6, 0}},  {"we", 2, 2, {6, 7}},  {"wo", 2, 1, {82, 0}},
    {"va", 2, 2, {84, 1}}, {"vi", 2, 2, {84, 3}}, {"vu", 2, 1, {84, 0}}, {"ve", 2, 2, {84, 7}}, {"vo", 2, 2, {84, 9}},
    {"qa", 2, 2, {15, 1}}, {"qi", 2, 2, {15, 3}}, {"qu", 2, 1, {15, 0}}, {"qe", 2, 2, {15, 7}}, {"qo", 2, 2, {15, 9}},
    {"la", 2, 1, {1, 0}},  {"li", 2, 1, {3, 0}},  {"lu", 2, 1, {5, 0}},  {"le", 2, 1, {7, 0}},  {"lo", 2, 1, {9, 0}},
    {"xa", 2, 1, {1, 0}},  {"xi", 2, 1, {3, 0}},  {"xu", 2, 1, {5, 0}},  {"xe", 2, 1, {7, 0}},  {"xo", 2, 1, {9, 0}},
    // 1-char
    {"a", 1, 1, {2, 0}}, {"i", 1, 1, {4, 0}}, {"u", 1, 1, {6, 0}}, {"e", 1, 1, {8, 0}}, {"o", 1, 1, {10, 0}},
    {"-", 1, 1, {85, 0}},
};

// Note: Exact Hiragana IDs verified from Unicode:
// ぁ=1 あ=2 ぃ=3 い=4 ぅ=5 う=6 ぇ=7 え=8 ぉ=9 お=10
// か=11 が=12 き=13 ぎ=14 く=15 ぐ=16 け=17 げ=18 こ=19 ご=20
// さ=21 ざ=22 し=23 じ=24 す=25 ず=26 せ=27 ぜ=28 そ=29 ぞ=30
// た=31 だ=32 ち=33 ぢ=34 っ=35 つ=36 づ=37 て=38 で=39 と=40 ど=41
// な=42 に=43 ぬ=44 ね=45 の=46
// は=47 ば=48 ぱ=49 ひ=50 び=51 ぴ=52 ふ=53 ぶ=54 ぷ=55 へ=56 べ=57 ぺ=58 ほ=59 ぼ=60 ぽ=61
// ま=62 み=63 む=64 め=65 も=66
// ゃ=67 や=68 ゅ=69 ゆ=70 ょ=71 よ=72
// ら=73 り=74 る=75 れ=76 ろ=77 ゎ=78 わ=79 ゐ=80 ゑ=81 を=82 ん=83 ゔ=84 ー=85
// Wait: fix "lka"/"xka" (ヵ=U+30F5 -> 0 in slm_decoder, so out_len=0) if needed; matches romaji.py!

constexpr const char* kJaParticleHints[] = {
    "kara", "made", "desu", "masu", "suru", "shite", "site", "dake", "yori",
    "node", "noni", "kedo", "tara", "nara", "tte", "san", "kun", "chan",
    "wa", "ha", "ga", "wo", "ni", "de", "no", "to", "mo", "he", "ya", "ka", "ne", "yo",
};

inline bool isSokuonConsonant(char c) {
    switch (c) {
        case 'k': case 's': case 't': case 'h': case 'm': case 'r': case 'g': case 'z':
        case 'd': case 'b': case 'p': case 'f': case 'j': case 'c': case 'w': case 'y':
        case 'v': case 'q':
            return true;
        default:
            return false;
    }
}

inline bool isSokuonPair(char c1, char c2) {
    return (c1 == c2 && isSokuonConsonant(c1)) || (c1 == 't' && c2 == 'c');
}

inline bool isNonRomajiRareLetter(char c) {
    return c == 'l' || c == 'v' || c == 'q' || c == 'x';
}

inline bool isYCompatConsonant(char c) {
    switch (c) {
        case 'k': case 's': case 't': case 'n': case 'h': case 'm': case 'r':
        case 'g': case 'z': case 'j': case 'd': case 'b': case 'p': case 'f': case 'c':
            return true;
        default:
            return false;
    }
}

inline const RomajiEntry* lookupRomajiTable(const char* s, size_t n) {
    // Match longest first (table is ordered 4->3->2->1)
    for (const auto& e : kRomajiEntries) {
        if (e.len <= n && std::memcmp(s, e.key, e.len) == 0) {
            return &e;
        }
    }
    return nullptr;
}

inline bool isMoraAt(const char* lower, size_t n, size_t i, int32_t& out_consumed) {
    const RomajiEntry* e = lookupRomajiTable(lower + i, n - i);
    if (e) {
        out_consumed = static_cast<int32_t>(e->len);
        return true;
    }
    const char c = lower[i];
    if (i + 1 < n && isSokuonPair(c, lower[i + 1])) {
        out_consumed = 1;
        return true;
    }
    if (c == 'n') {
        if (i + 1 == n || (!isVowelAscii(lower[i + 1]) && lower[i + 1] != 'y')) {
            out_consumed = 1;
            return true;
        }
    }
    out_consumed = 0;
    return false;
}

inline bool isRomajiOnset2(char c, char nxt) {
    return (c == 's' && nxt == 'h') ||
           (c == 'c' && nxt == 'h') ||
           (c == 't' && (nxt == 's' || nxt == 'h')) ||
           (c == 'd' && nxt == 'h') ||
           (c == 'w' && nxt == 'h');
}

inline bool isStrictConsonantChar(char c) {
    switch (c) {
        case 'b': case 'c': case 'd': case 'f': case 'g': case 'h': case 'j':
        case 'k': case 'l': case 'm': case 'n': case 'p': case 'q': case 'r':
        case 's': case 't': case 'v': case 'w': case 'x': case 'z':
            return true;
        default:
            return false;
    }
}

void analyzeRomajiAscii(
    const char* lower,
    int32_t n,
    float* valid,
    float* mora_start,
    float* mora_end,
    float* impossible,
    float* particle_after
) {
    std::memset(valid, 0, static_cast<size_t>(n) * sizeof(float));
    std::memset(mora_start, 0, static_cast<size_t>(n) * sizeof(float));
    std::memset(mora_end, 0, static_cast<size_t>(n) * sizeof(float));
    std::memset(impossible, 0, static_cast<size_t>(n) * sizeof(float));
    std::memset(particle_after, 0, static_cast<size_t>(n) * sizeof(float));

    const size_t sn = static_cast<size_t>(n);
    for (int32_t i = 0; i < n; ++i) {
        const char c = lower[i];
        if ((c >= 'a' && c <= 'z') || c == '-' || c == '\'') {
            int32_t mlen = 0;
            if (isMoraAt(lower, sn, static_cast<size_t>(i), mlen) && mlen > 0) {
                mora_start[i] = 1.0f;
                mora_end[i + mlen - 1] = 1.0f;
                bool is_rare = false;
                for (int32_t k = i; k < i + mlen; ++k) {
                    if (isNonRomajiRareLetter(lower[k])) {
                        is_rare = true;
                        break;
                    }
                }
                if (!is_rare) {
                    for (int32_t k = i; k < i + mlen; ++k) {
                        valid[k] = 1.0f;
                    }
                }
            }
        }

        if (c >= 'a' && c <= 'z') {
            if (isNonRomajiRareLetter(c)) {
                impossible[i] = 1.0f;
            } else if (c == 'c' && (i + 1 >= n || (lower[i + 1] != 'h' && lower[i + 1] != 'a' &&
                                                   lower[i + 1] != 'u' && lower[i + 1] != 'o' &&
                                                   lower[i + 1] != 'c'))) {
                impossible[i] = 1.0f;
            } else if (!isVowelAscii(c) && c != 'n' && c != 'y') {
                if (i + 1 >= n) {
                    impossible[i] = 0.5f;
                } else {
                    const char nxt = lower[i + 1];
                    if (isStrictConsonantChar(nxt) && !isSokuonPair(c, nxt)) {
                        if (!isRomajiOnset2(c, nxt)) {
                            impossible[i] = 1.0f;
                        } else if (i + 2 >= n || !isVowelAscii(lower[i + 2])) {
                            impossible[i] = 1.0f;
                        }
                    } else if (nxt == 'y') {
                        if (!isYCompatConsonant(c) || i + 2 >= n || !isVowelAscii(lower[i + 2])) {
                            impossible[i] = 1.0f;
                        }
                    }
                }
            } else if (c == 'y') {
                if (i + 1 >= n || (lower[i + 1] != 'a' && lower[i + 1] != 'u' &&
                                   lower[i + 1] != 'o' && lower[i + 1] != 'e' &&
                                   lower[i + 1] != 'i')) {
                    impossible[i] = 0.5f;
                }
            }
        } else if (c == '-') {
            if (i == 0 || (!isVowelAscii(lower[i - 1]) && lower[i - 1] != 'n')) {
                impossible[i] = 0.5f;
            }
        } else if (c == '\'') {
            if (i == 0 || lower[i - 1] != 'n') {
                impossible[i] = 0.5f;
            }
        }

        const int32_t nxt_pos = i + 1;
        if (nxt_pos < n) {
            for (const char* p : kJaParticleHints) {
                const int32_t plen = static_cast<int32_t>(std::strlen(p));
                if (nxt_pos + plen <= n && std::memcmp(lower + nxt_pos, p, static_cast<size_t>(plen)) == 0) {
                    const int32_t end_p = nxt_pos + plen;
                    if (end_p == n || !(lower[end_p] >= 'a' && lower[end_p] <= 'z')) {
                        particle_after[i] = 1.0f;
                        break;
                    }
                    if (plen >= 2) {
                        int32_t dummy = 0;
                        if (isMoraAt(lower, sn, static_cast<size_t>(end_p), dummy)) {
                            particle_after[i] = 1.0f;
                            break;
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Quantized INT8 Linear (deterministic INT8 x INT8 -> INT32 dot products)
// ---------------------------------------------------------------------------
inline void quantizeRowSymInt8(
    const float* __restrict src,
    uint32_t dim,
    int8_t* __restrict dst,
    float& out_scale
) {
    float max_abs = 0.0f;
    for (uint32_t i = 0; i < dim; ++i) {
        float a = std::fabs(src[i]);
        if (a > max_abs) max_abs = a;
    }
    if (max_abs <= 1e-8f) {
        out_scale = 0.0f;
        std::memset(dst, 0, dim);
        return;
    }
    out_scale = max_abs / 127.0f;
    const float inv_scale = 127.0f / max_abs;
    for (uint32_t j = 0; j < dim; ++j) {
        const int v = static_cast<int>(std::lrintf(src[j] * inv_scale));
        dst[j] = static_cast<int8_t>(std::max(-127, std::min(127, v)));
    }
}

#if SMBD_CAN_RUNTIME_DOTPROD
__attribute__((target("dotprod")))
void matMulInt8DotProd(
    uint32_t seq_len,
    uint32_t in_dim,
    uint32_t out_dim,
    const int8_t* __restrict x_q,
    const float* __restrict x_scales,
    const int8_t* __restrict w_q,
    const uint8_t* __restrict w_scales_bytes,
    const uint8_t* __restrict bias_bytes,
    float* __restrict y
) {
    for (uint32_t t = 0; t < seq_len; ++t) {
        const int8_t* xr = x_q + static_cast<size_t>(t) * in_dim;
        const float xs = x_scales[t];
        float* yr = y + static_cast<size_t>(t) * out_dim;
        for (uint32_t o = 0; o < out_dim; ++o) {
            const int8_t* wr = w_q + static_cast<size_t>(o) * in_dim;
            int32x4_t acc = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                acc = vdotq_s32(acc, vld1q_s8(xr + i), vld1q_s8(wr + i));
            }
            int32_t sum = vaddvq_s32(acc);
            for (; i < in_dim; ++i) {
                sum += static_cast<int32_t>(xr[i]) * static_cast<int32_t>(wr[i]);
            }
            const float ws = loadF32(w_scales_bytes, o);
            const float b = loadF32(bias_bytes, o);
            yr[o] = static_cast<float>(sum) * (xs * ws) + b;
        }
    }
}
#endif

void matMulInt8Scalar(
    uint32_t seq_len,
    uint32_t in_dim,
    uint32_t out_dim,
    const int8_t* __restrict x_q,
    const float* __restrict x_scales,
    const int8_t* __restrict w_q,
    const uint8_t* __restrict w_scales_bytes,
    const uint8_t* __restrict bias_bytes,
    float* __restrict y
) {
    for (uint32_t t = 0; t < seq_len; ++t) {
        const int8_t* xr = x_q + static_cast<size_t>(t) * in_dim;
        const float xs = x_scales[t];
        float* yr = y + static_cast<size_t>(t) * out_dim;
        for (uint32_t o = 0; o < out_dim; ++o) {
            const int8_t* wr = w_q + static_cast<size_t>(o) * in_dim;
            int32_t sum = 0;
            for (uint32_t i = 0; i < in_dim; ++i) {
                sum += static_cast<int32_t>(xr[i]) * static_cast<int32_t>(wr[i]);
            }
            const float ws = loadF32(w_scales_bytes, o);
            const float b = loadF32(bias_bytes, o);
            yr[o] = static_cast<float>(sum) * (xs * ws) + b;
        }
    }
}

void runLayerNorm(
    const float* __restrict x,
    float* __restrict out,
    uint32_t seq_len,
    uint32_t dim,
    const uint8_t* weight_bytes,
    const uint8_t* bias_bytes
) {
    for (uint32_t t = 0; t < seq_len; ++t) {
        const float* src = x + static_cast<size_t>(t) * dim;
        float* dst = out + static_cast<size_t>(t) * dim;
        float sum = 0.0f;
        for (uint32_t i = 0; i < dim; ++i) sum += src[i];
        const float mean = sum / static_cast<float>(dim);
        float var_sum = 0.0f;
        for (uint32_t i = 0; i < dim; ++i) {
            const float d = src[i] - mean;
            var_sum += d * d;
        }
        const float inv_std = 1.0f / std::sqrt(var_sum / static_cast<float>(dim) + kLayerNormEps);
        for (uint32_t i = 0; i < dim; ++i) {
            dst[i] = (src[i] - mean) * inv_std * loadF32(weight_bytes, i) + loadF32(bias_bytes, i);
        }
    }
}

inline float siluFast(float x) {
    const float xc = std::max(-40.0f, std::min(40.0f, x));
    return x / (1.0f + std::exp(-xc));
}

inline bool isParticleStartAt(const char* lower, int32_t n, int32_t pos) {
    for (const char* p : kJaParticleHints) {
        const int32_t plen = static_cast<int32_t>(std::strlen(p));
        if (pos + plen <= n && std::memcmp(lower + pos, p, static_cast<size_t>(plen)) == 0) {
            const int32_t e = pos + plen;
            if (e == n || !isAsciiAlpha(lower[e])) return true;
            if (plen >= 2) {
                int32_t mlen = 0;
                if (isMoraAt(lower, static_cast<size_t>(n), static_cast<size_t>(e), mlen)) {
                    return true;
                }
            }
        }
    }
    return false;
}

inline bool isConsonantForStealGuard(char c) {
    return c >= 'a' && c <= 'z' && !isVowelAscii(c) && c != 'n';
}

inline bool isHardAllowedSymbol(char c) {
    const char lc = toLowerAscii(c);
    return (lc >= 'a' && lc <= 'z') || (lc >= '0' && lc <= '9') ||
           lc == '\'' || lc == '_' || lc == '.' || lc == '/' || lc == '+' || lc == '-';
}

} // namespace

uint32_t computeCrc32(const uint8_t* data, size_t size) {
    return crc32Update(0xFFFFFFFFu, data, size) ^ 0xFFFFFFFFu;
}

// ---------------------------------------------------------------------------
// MeltypeLoudsLexicon
// ---------------------------------------------------------------------------
bool MeltypeLoudsLexicon::attachSection(const uint8_t* data, size_t size) {
    loaded_ = false;
    if (!data || size < 32) return false;
    num_nodes_ = loadU32(data, 0);
    num_words_ = loadU32(data, 1);
    const uint32_t lbs_len = loadU32(data, 2);
    const uint32_t lbs_ones = loadU32(data, 3);
    const uint32_t lbs_word_cnt = loadU32(data, 4);
    const uint32_t lbs_big_cnt = loadU32(data, 5);
    const uint32_t isw_len = loadU32(data, 6);
    const uint32_t isw_big_cnt = loadU32(data, 7);

    size_t pos = 32;
    if (pos + static_cast<size_t>(lbs_word_cnt) * 8 > size) return false;
    const uint8_t* lbs_words_b = data + pos;
    pos += static_cast<size_t>(lbs_word_cnt) * 8;
    if (pos + static_cast<size_t>(lbs_big_cnt) * 4 > size) return false;
    const uint8_t* lbs_big_b = data + pos;
    pos += static_cast<size_t>(lbs_big_cnt) * 4;
    if (pos & 7u) pos += 8u - (pos & 7u);

    const uint32_t isw_word_cnt = (isw_len + 63u) >> 6;
    if (pos + static_cast<size_t>(isw_word_cnt) * 8 > size) return false;
    const uint8_t* isw_words_b = data + pos;
    pos += static_cast<size_t>(isw_word_cnt) * 8;
    if (pos + static_cast<size_t>(isw_big_cnt) * 4 > size) return false;
    const uint8_t* isw_big_b = data + pos;
    pos += static_cast<size_t>(isw_big_cnt) * 4;
    if (pos & 7u) pos += 8u - (pos & 7u);

    if (pos + num_nodes_ > size) return false;
    labels_ = data + pos;
    pos += num_nodes_;
    if (pos & 7u) pos += 8u - (pos & 7u);

    if (pos + num_words_ > size) return false;
    word_meta_ = data + pos;

    if (!lbs_.attachView(lbs_words_b, lbs_word_cnt, static_cast<int32_t>(lbs_len),
                         lbs_big_b, lbs_big_cnt, static_cast<int32_t>(lbs_ones))) {
        return false;
    }
    if (!is_word_.attachView(isw_words_b, isw_word_cnt, static_cast<int32_t>(isw_len),
                             isw_big_b, isw_big_cnt, static_cast<int32_t>(num_words_))) {
        return false;
    }
    loaded_ = true;
    return true;
}

int32_t MeltypeLoudsLexicon::findChild(int32_t node_id, uint8_t label) const {
    if (!loaded_ || node_id < 1 || node_id >= static_cast<int32_t>(num_nodes_)) return -1;
    const int32_t first_pos = lbs_.select0(node_id) + 1;
    if (first_pos <= 0 || first_pos >= lbs_.size()) return -1;
    if (!lbs_.getBit(first_pos)) return -1;
    int32_t end_pos = lbs_.nextZero(first_pos);
    if (end_pos < 0) end_pos = lbs_.size();
    const int32_t first_child = lbs_.rank1(first_pos);
    const int32_t count = end_pos - first_pos;
    int32_t lo = 0;
    int32_t hi = count - 1;
    while (lo <= hi) {
        const int32_t mid = (lo + hi) >> 1;
        const int32_t cid = first_child + mid;
        const uint8_t c = labels_[cid];
        if (c == label) return cid;
        if (c < label) lo = mid + 1;
        else hi = mid - 1;
    }
    return -1;
}

int32_t MeltypeLoudsLexicon::stepSeq(const uint8_t* seq, size_t len) const {
    if (!loaded_) return -1;
    int32_t nid = 1;
    for (size_t i = 0; i < len; ++i) {
        nid = findChild(nid, seq[i]);
        if (nid < 0) return -1;
    }
    return nid;
}

bool MeltypeLoudsLexicon::lookupMeta(int32_t node_id, uint8_t& out_meta) const {
    if (!loaded_ || node_id < 1 || node_id >= is_word_.size()) return false;
    if (!is_word_.getBit(node_id)) return false;
    const int32_t widx = is_word_.rank1(node_id) - 1;
    if (widx < 0 || widx >= static_cast<int32_t>(num_words_)) return false;
    out_meta = word_meta_[widx];
    return true;
}

int32_t MeltypeLoudsLexicon::exactLookup(const uint8_t* seq, size_t len, uint8_t* out_meta) const {
    const int32_t nid = stepSeq(seq, len);
    if (nid < 1 || nid >= is_word_.size() || !is_word_.getBit(nid)) return -1;
    const int32_t widx = is_word_.rank1(nid) - 1;
    if (widx < 0 || widx >= static_cast<int32_t>(num_words_)) return -1;
    if (out_meta) *out_meta = word_meta_[widx];
    return widx;
}

// ---------------------------------------------------------------------------
// MeltypeCanonicalTable & MeltypeMicroLm
// ---------------------------------------------------------------------------
bool MeltypeCanonicalTable::attachSection(const uint8_t* data, size_t size) {
    count_ = 0;
    if (!data || size < 4) return false;
    const uint32_t cnt = loadU32(data, 0);
    const size_t need_hdr = 4 + static_cast<size_t>(cnt) * 4 + static_cast<size_t>(cnt + 1) * 4;
    if (need_hdr > size) return false;
    count_ = cnt;
    keys_bytes_ = data + 4;
    offsets_bytes_ = data + 4 + static_cast<size_t>(cnt) * 4;
    blob_ = data + need_hdr;
    blob_size_ = size - need_hdr;
    return true;
}

std::string_view MeltypeCanonicalTable::lookupByWordId(int32_t word_id) const {
    if (count_ == 0 || word_id < 0) return {};
    const uint32_t target = static_cast<uint32_t>(word_id);
    int32_t lo = 0;
    int32_t hi = static_cast<int32_t>(count_) - 1;
    while (lo <= hi) {
        const int32_t mid = (lo + hi) >> 1;
        const uint32_t k = loadU32(keys_bytes_, static_cast<size_t>(mid));
        if (k == target) {
            const uint32_t s = loadU32(offsets_bytes_, static_cast<size_t>(mid));
            const uint32_t e = loadU32(offsets_bytes_, static_cast<size_t>(mid + 1));
            if (e >= s && e <= blob_size_) {
                return std::string_view(reinterpret_cast<const char*>(blob_ + s), e - s);
            }
            return {};
        }
        if (k < target) lo = mid + 1;
        else hi = mid - 1;
    }
    return {};
}

bool MeltypeMicroLm::attachSection(const uint8_t* data, size_t size) {
    loaded_ = false;
    constexpr size_t en_sz = static_cast<size_t>(kEnLmAlpha) * kEnLmAlpha * kEnLmAlpha;
    constexpr size_t ja_sz = static_cast<size_t>(kJaLmAlpha) * kJaLmAlpha;
    if (!data || size < 8 + en_sz + ja_sz) return false;
    if (loadU32(data, 0) != kEnLmAlpha || loadU32(data, 1) != kJaLmAlpha) return false;
    en_3gram_ = data + 8;
    ja_2gram_ = data + 8 + en_sz;
    loaded_ = true;
    return true;
}

float MeltypeMicroLm::enScore(uint8_t c0, uint8_t c1, uint8_t c2) const {
    if (!loaded_) return kLmLogpMin;
    const size_t idx = (static_cast<size_t>(c0) * kEnLmAlpha + c1) * kEnLmAlpha + c2;
    return kLmLogpMin + (static_cast<float>(en_3gram_[idx]) / 255.0f) * (kLmLogpMax - kLmLogpMin);
}

float MeltypeMicroLm::jaScore(uint8_t prev_h, uint8_t cur_h) const {
    if (!loaded_) return kLmLogpMin;
    const size_t idx = static_cast<size_t>(prev_h) * kJaLmAlpha + cur_h;
    return kLmLogpMin + (static_cast<float>(ja_2gram_[idx]) / 255.0f) * (kLmLogpMax - kLmLogpMin);
}

// ---------------------------------------------------------------------------
// DynamicRuleAutomaton (Aho-Corasick + 2-Guard SEGMENT_BOUNDARY)
// ---------------------------------------------------------------------------
int32_t DynamicRuleAutomaton::stepChild(int32_t node, uint8_t sym) const {
    const AcNode& nd = nodes_[static_cast<size_t>(node)];
    if (nd.child_count == 0) return -1;
    int32_t lo = 0;
    int32_t hi = static_cast<int32_t>(nd.child_count) - 1;
    while (lo <= hi) {
        const int32_t mid = (lo + hi) >> 1;
        const size_t eidx = static_cast<size_t>(nd.child_start) + static_cast<size_t>(mid);
        const uint8_t c = edge_syms_[eidx];
        if (c == sym) return edge_dsts_[eidx];
        if (c < sym) lo = mid + 1;
        else hi = mid - 1;
    }
    return -1;
}

std::shared_ptr<const DynamicRuleAutomaton> DynamicRuleAutomaton::build(
    const std::vector<DynamicRuleEntry>& entries
) {
    auto aut = std::make_shared<DynamicRuleAutomaton>();
    // Normalize & deduplicate (keep highest priority / newest on duplicate normalized key)
    std::vector<DynamicRuleEntry> valid;
    valid.reserve(std::min(entries.size(), kMaxDynamicRules));
    for (const auto& e : entries) {
        if (e.key.empty() || e.key.size() > kMaxDynamicKeyLen) continue;
        bool ok = true;
        std::string norm;
        norm.reserve(e.key.size());
        for (char c : e.key) {
            if (!isHardAllowedSymbol(c)) {
                ok = false;
                break;
            }
            norm.push_back(toLowerAscii(c));
        }
        if (!ok || norm.empty()) continue;
        DynamicRuleEntry copy = e;
        copy.key = std::move(norm);
        if (copy.strength == RuleStrength::SOFT) {
            copy.soft_delta = std::max(-kSoftBonusClamp, std::min(kSoftBonusClamp, copy.soft_delta));
        }
        valid.push_back(std::move(copy));
    }
    // Deduplicate: sort by key ASC, strength ASC (HARD=1 before SOFT=2), updated_at DESC
    std::sort(valid.begin(), valid.end(), [](const DynamicRuleEntry& a, const DynamicRuleEntry& b) {
        if (a.key != b.key) return a.key < b.key;
        if (a.strength != b.strength) return static_cast<uint8_t>(a.strength) < static_cast<uint8_t>(b.strength);
        return a.updated_at_ms > b.updated_at_ms;
    });
    std::vector<DynamicRuleEntry> dedup;
    dedup.reserve(std::min(valid.size(), kMaxDynamicRules));
    for (auto& e : valid) {
        if (!dedup.empty() && dedup.back().key == e.key) continue;
        dedup.push_back(std::move(e));
    }
    // Cap at kMaxDynamicRules (prefer HARD, then newest)
    if (dedup.size() > kMaxDynamicRules) {
        std::sort(dedup.begin(), dedup.end(), [](const DynamicRuleEntry& a, const DynamicRuleEntry& b) {
            if (a.strength != b.strength) return static_cast<uint8_t>(a.strength) < static_cast<uint8_t>(b.strength);
            return a.updated_at_ms > b.updated_at_ms;
        });
        dedup.resize(kMaxDynamicRules);
    }
    aut->rules_ = std::move(dedup);

    // Temporary pointer trie for BFS flattening into compact arrays
    struct TempNode {
        std::vector<std::pair<uint8_t, int32_t>> children;
        std::vector<int32_t> outputs;
        int32_t fail = 0;
    };
    std::vector<TempNode> tnodes(1);
    for (int32_t ridx = 0; ridx < static_cast<int32_t>(aut->rules_.size()); ++ridx) {
        const std::string& k = aut->rules_[static_cast<size_t>(ridx)].key;
        int32_t cur = 0;
        for (char c : k) {
            const uint8_t sym = static_cast<uint8_t>(c);
            int32_t nxt = -1;
            for (const auto& [sc, dst] : tnodes[static_cast<size_t>(cur)].children) {
                if (sc == sym) {
                    nxt = dst;
                    break;
                }
            }
            if (nxt < 0) {
                nxt = static_cast<int32_t>(tnodes.size());
                tnodes[static_cast<size_t>(cur)].children.emplace_back(sym, nxt);
                tnodes.emplace_back();
            }
            cur = nxt;
        }
        tnodes[static_cast<size_t>(cur)].outputs.push_back(ridx);
    }
    for (auto& tn : tnodes) {
        std::sort(tn.children.begin(), tn.children.end(),
                  [](const auto& a, const auto& b) { return a.first < b.first; });
    }
    // Build Aho-Corasick failure links via BFS
    std::queue<int32_t> q;
    for (const auto& [sym, dst] : tnodes[0].children) {
        (void)sym;
        tnodes[static_cast<size_t>(dst)].fail = 0;
        q.push(dst);
    }
    auto findTemp = [&](int32_t node, uint8_t sym) -> int32_t {
        const auto& ch = tnodes[static_cast<size_t>(node)].children;
        int32_t lo = 0;
        int32_t hi = static_cast<int32_t>(ch.size()) - 1;
        while (lo <= hi) {
            const int32_t mid = (lo + hi) >> 1;
            if (ch[static_cast<size_t>(mid)].first == sym) return ch[static_cast<size_t>(mid)].second;
            if (ch[static_cast<size_t>(mid)].first < sym) lo = mid + 1;
            else hi = mid - 1;
        }
        return -1;
    };
    while (!q.empty()) {
        const int32_t u = q.front();
        q.pop();
        for (const auto& [sym, v] : tnodes[static_cast<size_t>(u)].children) {
            int32_t f = tnodes[static_cast<size_t>(u)].fail;
            while (f > 0 && findTemp(f, sym) < 0) {
                f = tnodes[static_cast<size_t>(f)].fail;
            }
            const int32_t fn = findTemp(f, sym);
            tnodes[static_cast<size_t>(v)].fail = (fn >= 0 && fn != v) ? fn : 0;
            q.push(v);
        }
    }
    // Flatten into contiguous cache-friendly arrays
    aut->nodes_.resize(tnodes.size());
    for (size_t i = 0; i < tnodes.size(); ++i) {
        auto& dst = aut->nodes_[i];
        dst.fail = tnodes[i].fail;
        dst.child_start = static_cast<uint32_t>(aut->edge_syms_.size());
        dst.child_count = static_cast<uint16_t>(tnodes[i].children.size());
        for (const auto& [sym, child_id] : tnodes[i].children) {
            aut->edge_syms_.push_back(sym);
            aut->edge_dsts_.push_back(child_id);
        }
        dst.first_output = -1;
        for (int32_t ridx : tnodes[i].outputs) {
            const int32_t oidx = static_cast<int32_t>(aut->output_rule_ids_.size());
            aut->output_rule_ids_.push_back(ridx);
            aut->output_prev_.push_back(dst.first_output);
            dst.first_output = oidx;
        }
    }
    return aut;
}

void DynamicRuleAutomaton::findAcceptedMatches(
    std::string_view raw_ascii,
    const MeltypeLoudsLexicon* en_lex,
    std::vector<Match>& out_matches,
    std::vector<int32_t>& out_ac_scratch
) const {
    out_matches.clear();
    if (rules_.empty() || raw_ascii.empty()) return;
    const int32_t n = static_cast<int32_t>(raw_ascii.size());
    // Stack buffer for lowercase ASCII (up to kMaxRawLen=256)
    char lower_buf[kMaxRawLen + 4];
    const int32_t eff_n = std::min(n, kMaxRawLen);
    for (int32_t i = 0; i < eff_n; ++i) {
        lower_buf[i] = toLowerAscii(raw_ascii[static_cast<size_t>(i)]);
    }

    int32_t state = 0;
    for (int32_t i = 0; i < eff_n; ++i) {
        const uint8_t sym = static_cast<uint8_t>(lower_buf[i]);
        while (state > 0 && stepChild(state, sym) < 0) {
            state = nodes_[static_cast<size_t>(state)].fail;
        }
        const int32_t nxt = stepChild(state, sym);
        state = (nxt >= 0) ? nxt : 0;

        // Walk output + fail chain without allocating
        int32_t walk = state;
        while (walk > 0) {
            int32_t oidx = nodes_[static_cast<size_t>(walk)].first_output;
            while (oidx >= 0) {
                const int32_t ridx = output_rule_ids_[static_cast<size_t>(oidx)];
                const DynamicRuleEntry& r = rules_[static_cast<size_t>(ridx)];
                const int32_t rlen = static_cast<int32_t>(r.key.size());
                const int32_t e = i + 1;
                const int32_t s = e - rlen;
                oidx = output_prev_[static_cast<size_t>(oidx)];
                if (s < 0 || e > eff_n) continue;

                // Apply match scope safety guards
                bool accept = false;
                if (r.match_scope == RuleMatchScope::ANY_SUBSTRING) {
                    accept = true;
                } else if (r.match_scope == RuleMatchScope::EXACT_ONLY) {
                    const bool left_ok = (s == 0 || isSeparatorChar(lower_buf[s - 1]));
                    const bool right_ok = (e == eff_n || isSeparatorChar(lower_buf[e]));
                    accept = left_ok && right_ok;
                } else {
                    // SEGMENT_BOUNDARY with 2-Guard protection:
                    // Left boundary check: start, separator, CamelCase, or valid preceding Romaji mora end
                    bool left_ok = (s == 0 || isSeparatorChar(lower_buf[s - 1]) ||
                                    (isAsciiUpper(raw_ascii[static_cast<size_t>(s)]) &&
                                     isAsciiLower(raw_ascii[static_cast<size_t>(s - 1)])));
                    if (!left_ok && s > 0) {
                        const char prev = lower_buf[s - 1];
                        if (isVowelAscii(prev) || prev == 'n' || prev == '-' || prev == '\'') {
                            left_ok = true;
                        }
                    }
                    // Right boundary check: end, separator, CamelCase, or plausible Romaji mora / particle start
                    bool right_ok = (e == eff_n || isSeparatorChar(lower_buf[e]) ||
                                     (isAsciiUpper(raw_ascii[static_cast<size_t>(e)]) &&
                                      isAsciiLower(raw_ascii[static_cast<size_t>(e - 1)])));
                    if (!right_ok && e < eff_n) {
                        // Guard 2: Consonant-vowel steal guard (blocks `git` inside `nagita`)
                        const char last_ch = lower_buf[e - 1];
                        const char next_ch = lower_buf[e];
                        if (isConsonantForStealGuard(last_ch) && isVowelAscii(next_ch)) {
                            // Only allow if right side starts a clear standalone particle or EN word start
                            right_ok = isParticleStartAt(lower_buf, eff_n, e);
                        } else {
                            int32_t mlen = 0;
                            right_ok = isParticleStartAt(lower_buf, eff_n, e) ||
                                       isMoraAt(lower_buf, static_cast<size_t>(eff_n), static_cast<size_t>(e), mlen);
                        }
                    }
                    accept = left_ok && right_ok;

                    // Guard 1: Containing EN dictionary word protection (blocks `git` inside `digital`/`github`)
                    if (accept && en_lex && en_lex->isLoaded()) {
                        const int32_t scan_l = std::max(0, s - 12);
                        const int32_t scan_r = std::min(eff_n, e + 12);
                        for (int32_t ws = scan_l; ws <= s && accept; ++ws) {
                            if (!isAsciiAlpha(lower_buf[ws]) && lower_buf[ws] != '-' && lower_buf[ws] != '\'') {
                                continue;
                            }
                            int32_t nid = 1;
                            for (int32_t p = ws; p < scan_r; ++p) {
                                const char ch = lower_buf[p];
                                if (!isAsciiAlpha(ch) && ch != '-' && ch != '\'') break;
                                nid = en_lex->findChild(nid, static_cast<uint8_t>(ch));
                                if (nid < 0) break;
                                const int32_t we = p + 1;
                                if (we >= e && (ws < s || we > e)) {
                                    uint8_t meta = 0;
                                    if (en_lex->lookupMeta(nid, meta) && (meta & kEnMetaJaLoan) == 0) {
                                        // Strictly larger known EN word contains [s, e) -> reject partial match!
                                        accept = false;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
                if (accept) {
                    out_matches.push_back(Match{s, e, ridx});
                }
            }
            walk = nodes_[static_cast<size_t>(walk)].fail;
        }
    }
    (void)out_ac_scratch;
}

// ---------------------------------------------------------------------------
// ScratchArena
// ---------------------------------------------------------------------------
void ScratchArena::reserveFor(int32_t max_raw_len, uint32_t d_model) {
    const int32_t max_seq = 1 + kMaxCtxLen + 1 + std::min(max_raw_len, kMaxWindowLen);
    const size_t s_d = static_cast<size_t>(max_seq) * d_model;
    const size_t s_2d = s_d * 2;
    const size_t s_in = static_cast<size_t>(max_seq) * kInputDim;
    const size_t max_q = std::max(s_in, s_2d);
    const size_t r_sz = static_cast<size_t>(std::max(1, max_raw_len));

    if (token_ids.size() < static_cast<size_t>(max_seq)) token_ids.resize(static_cast<size_t>(max_seq));
    if (features.size() < static_cast<size_t>(max_seq) * kNumFeatures) features.resize(static_cast<size_t>(max_seq) * kNumFeatures);
    if (x.size() < max_q) x.resize(max_q);
    if (h.size() < s_d) h.resize(s_d);
    if (conv_out.size() < s_d) conv_out.resize(s_d);
    if (pw1_out.size() < s_2d) pw1_out.resize(s_2d);
    if (glu_out.size() < s_d) glu_out.resize(s_d);
    if (pw2_out.size() < s_d) pw2_out.resize(s_d);
    if (x_q.size() < max_q) x_q.resize(max_q);
    if (x_scales.size() < static_cast<size_t>(max_seq)) x_scales.resize(static_cast<size_t>(max_seq));
    if (win_emissions.size() < static_cast<size_t>(max_seq) * kNumTags) win_emissions.resize(static_cast<size_t>(max_seq) * kNumTags);
    if (full_emissions.size() < r_sz * kNumTags) full_emissions.resize(r_sz * kNumTags);

    if (rom_valid.size() < static_cast<size_t>(max_seq)) rom_valid.resize(static_cast<size_t>(max_seq));
    if (rom_mora_start.size() < static_cast<size_t>(max_seq)) rom_mora_start.resize(static_cast<size_t>(max_seq));
    if (rom_mora_end.size() < static_cast<size_t>(max_seq)) rom_mora_end.resize(static_cast<size_t>(max_seq));
    if (rom_impossible.size() < static_cast<size_t>(max_seq)) rom_impossible.resize(static_cast<size_t>(max_seq));
    if (rom_particle_after.size() < static_cast<size_t>(max_seq)) rom_particle_after.resize(static_cast<size_t>(max_seq));
    if (lm_ids.size() < static_cast<size_t>(max_seq)) lm_ids.resize(static_cast<size_t>(max_seq));

    rule_matches.reserve(64);
    hard_cands.reserve(64);
    hard_spans.reserve(32);
    soft_spans.reserve(64);
    locked_spans.reserve(32);
    if (hard_covered.size() < r_sz) hard_covered.resize(r_sz);
    if (dp.size() < r_sz * kNumTags) dp.resize(r_sz * kNumTags);
    if (back_state.size() < r_sz * kNumTags) back_state.resize(r_sz * kNumTags);
    if (back_start.size() < r_sz * kNumTags) back_start.resize(r_sz * kNumTags);
    if (back_rule.size() < r_sz * kNumTags) back_rule.resize(r_sz * kNumTags);
    if (soft_by_end.size() < r_sz) soft_by_end.resize(r_sz);
    if (hard_by_end.size() < r_sz) hard_by_end.resize(r_sz);
}

// ---------------------------------------------------------------------------
// MeltypeBoundaryEngine
// ---------------------------------------------------------------------------
bool MeltypeBoundaryEngine::parseTcnSection(const uint8_t* data, size_t size) {
    if (!data || size < 32) return false;
    const uint32_t vocab_size = loadU32(data, 0);
    const uint32_t d_emb = loadU32(data, 1);
    const uint32_t num_feats = loadU32(data, 2);
    const uint32_t d_model = loadU32(data, 3);
    const uint32_t num_layers = loadU32(data, 4);
    const uint32_t kernel_size = loadU32(data, 5);
    const uint32_t num_tags = loadU32(data, 6);
    if (vocab_size != kVocabSize || d_emb != kDEmb || num_feats != kNumFeatures || num_tags != kNumTags) {
        return false;
    }
    if (d_model == 0 || num_layers == 0 || (kernel_size & 1u) == 0u) return false;
    size_t pos = 32;
    if (pos + static_cast<size_t>(num_layers) * 4 > size) return false;
    layers_.clear();
    layers_.resize(num_layers);
    for (uint32_t l = 0; l < num_layers; ++l) {
        layers_[l].dilation = loadU32(data + pos, l);
    }
    pos += static_cast<size_t>(num_layers) * 4;

    auto readBytes = [&](size_t bytes) -> const uint8_t* {
        if (pos + bytes > size) return nullptr;
        const uint8_t* p = data + pos;
        pos += bytes;
        return p;
    };
    auto readLn = [&](LayerNormView& ln, uint32_t dim) -> bool {
        ln.weight_bytes = readBytes(static_cast<size_t>(dim) * 4);
        ln.bias_bytes = readBytes(static_cast<size_t>(dim) * 4);
        return ln.weight_bytes && ln.bias_bytes;
    };
    auto readQlin = [&](QuantLinearView& ql, uint32_t exp_in, uint32_t exp_out) -> bool {
        const uint8_t* hdr = readBytes(8);
        if (!hdr) return false;
        ql.in_features = loadU32(hdr, 0);
        ql.out_features = loadU32(hdr, 1);
        if (ql.in_features != exp_in || ql.out_features != exp_out) return false;
        ql.scales_bytes = readBytes(static_cast<size_t>(exp_out) * 4);
        ql.bias_bytes = readBytes(static_cast<size_t>(exp_out) * 4);
        ql.weights = reinterpret_cast<const int8_t*>(readBytes(static_cast<size_t>(exp_out) * exp_in));
        return ql.scales_bytes && ql.bias_bytes && ql.weights;
    };

    char_emb_bytes_ = readBytes(static_cast<size_t>(vocab_size) * d_emb * 4);
    if (!char_emb_bytes_) return false;
    if (!readQlin(input_proj_, kInputDim, d_model)) return false;

    for (uint32_t l = 0; l < num_layers; ++l) {
        auto& lv = layers_[l];
        if (!readLn(lv.norm1, d_model)) return false;
        lv.dw_weight_bytes = readBytes(static_cast<size_t>(d_model) * kernel_size * 4);
        lv.dw_bias_bytes = readBytes(static_cast<size_t>(d_model) * 4);
        if (!lv.dw_weight_bytes || !lv.dw_bias_bytes) return false;
        if (!readLn(lv.norm2, d_model)) return false;
        if (!readQlin(lv.pw1, d_model, 2u * d_model)) return false;
        if (!readQlin(lv.pw2, d_model, d_model)) return false;
    }
    if (!readLn(final_norm_, d_model)) return false;
    head_weight_bytes_ = readBytes(static_cast<size_t>(num_tags) * d_model * 4);
    head_bias_bytes_ = readBytes(static_cast<size_t>(num_tags) * 4);
    if (!head_weight_bytes_ || !head_bias_bytes_) return false;

    const uint8_t* crf_s = readBytes(static_cast<size_t>(num_tags) * 4);
    const uint8_t* crf_e = readBytes(static_cast<size_t>(num_tags) * 4);
    const uint8_t* crf_t = readBytes(static_cast<size_t>(num_tags) * num_tags * 4);
    if (!crf_s || !crf_e || !crf_t) return false;
    std::memcpy(crf_start_, crf_s, sizeof(crf_start_));
    std::memcpy(crf_end_, crf_e, sizeof(crf_end_));
    std::memcpy(crf_trans_, crf_t, sizeof(crf_trans_));

    d_model_ = d_model;
    num_layers_ = num_layers;
    kernel_size_ = kernel_size;
    return true;
}

bool MeltypeBoundaryEngine::loadFromFile(const char* path) {
    if (!path) return false;
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs) return false;
    const std::streamsize sz = ifs.tellg();
    if (sz <= 0) return false;
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    if (!ifs.read(reinterpret_cast<char*>(buf.data()), sz)) return false;
    return loadFromMemory(buf.data(), buf.size());
}

bool MeltypeBoundaryEngine::loadFromMemory(const uint8_t* data, size_t size) {
    loaded_ = false;
    if (!data || size < kDataStartOffset) return false;
    if (loadU32(data, 0) != kSmbdMagicLe) return false;
    const uint32_t ver = loadU32(data, 1);
    if (ver != kSmbdVersion) return false;
    const uint32_t flags = loadU32(data, 2);
    const uint32_t stored_crc = loadU32(data, 3);
    const uint32_t total_size = loadU32(data, 4);
    if (total_size != size) return false;
    const uint32_t calc_crc = computeCrc32(data + 16, size - 16);
    if (calc_crc != stored_crc) return false;

    // Copy into owned buffer for guaranteed lifetime & alignment safety
    owned_blob_.assign(data, data + size);
    const uint8_t* base = owned_blob_.data();

    struct SecSpan { const uint8_t* ptr; size_t sz; };
    SecSpan secs[kNumSections];
    for (uint32_t i = 0; i < kNumSections; ++i) {
        const uint8_t* entry = base + kHeaderSize + static_cast<size_t>(i) * kSectionEntrySize;
        const uint32_t off = loadU32(entry, 0);
        const uint32_t sz = loadU32(entry, 1);
        const uint32_t sec_crc = loadU32(entry, 2);
        if (static_cast<size_t>(off) + sz > size) return false;
        if (computeCrc32(base + off, sz) != sec_crc) return false;
        secs[i] = {base + off, sz};
    }

    max_window_len_ = loadU32(base, 8);
    if (max_window_len_ == 0 || max_window_len_ > kMaxWindowLen) max_window_len_ = kMaxWindowLen;
    temperature_ = loadF32(base, 11);
    if (!(temperature_ > 0.05f && std::isfinite(temperature_))) temperature_ = 1.0f;
    hysteresis_margin_ = loadF32(base, 12);
    smart_space_margin_ = loadF32(base, 13);

    rule_only_ = (flags & kModelFlagRuleOnly) != 0;
    has_lexicon_ = (flags & kModelFlagHasLexicon) != 0;

    if (has_lexicon_) {
        if (!en_lex_.attachSection(secs[kSecEnLouds].ptr, secs[kSecEnLouds].sz)) return false;
        if (!ja_lex_.attachSection(secs[kSecJaLouds].ptr, secs[kSecJaLouds].sz)) return false;
        if (!micro_lm_.attachSection(secs[kSecMicroLm].ptr, secs[kSecMicroLm].sz)) return false;
        if (secs[kSecCanonical].sz > 0) {
            if (!canonical_.attachSection(secs[kSecCanonical].ptr, secs[kSecCanonical].sz)) return false;
        }
    }

    if (rule_only_) {
        d_model_ = 0;
        num_layers_ = 0;
        // Neutral BIO-legal CRF transitions
        for (uint32_t i = 0; i < kNumTags; ++i) {
            crf_start_[i] = (i % 2 == 0) ? 0.0f : -10000.0f;
            crf_end_[i] = 0.0f;
        }
        for (uint32_t p = 0; p < kNumTags; ++p) {
            for (uint32_t c = 0; c < kNumTags; ++c) {
                const bool legal = (c % 2 == 0) || (p / 2 == c / 2);
                crf_trans_[p * kNumTags + c] = legal ? ((p == c) ? 0.3f : 0.0f) : -10000.0f;
            }
        }
    } else {
        if (!parseTcnSection(secs[kSecTcnCrf].ptr, secs[kSecTcnCrf].sz)) return false;
    }

    loaded_ = true;
    return true;
}

void MeltypeBoundaryEngine::setDynamicRules(const std::vector<DynamicRuleEntry>& entries) {
    auto next = DynamicRuleAutomaton::build(entries);
    std::lock_guard<std::mutex> lk(rules_mutex_);
    rules_snapshot_ = std::move(next);
}

size_t MeltypeBoundaryEngine::dynamicRuleCount() const {
    std::lock_guard<std::mutex> lk(rules_mutex_);
    return rules_snapshot_ ? rules_snapshot_->ruleCount() : 0u;
}

std::string_view MeltypeBoundaryEngine::canonicalForEnWord(std::string_view lower_word) const {
    if (!has_lexicon_ || !en_lex_.isLoaded() || lower_word.empty() || lower_word.size() > 32) {
        return {};
    }
    uint8_t buf[32];
    for (size_t i = 0; i < lower_word.size(); ++i) {
        buf[i] = static_cast<uint8_t>(toLowerAscii(lower_word[i]));
    }
    const int32_t wid = en_lex_.exactLookup(buf, lower_word.size(), nullptr);
    if (wid < 0) return {};
    return canonical_.lookupByWordId(wid);
}

void MeltypeBoundaryEngine::computeRuleOnlyEmissions(
    std::string_view raw_ascii,
    float* out_em
) const {
    const int32_t n = static_cast<int32_t>(raw_ascii.size());
    char lower[kMaxRawLen + 4];
    for (int32_t i = 0; i < n; ++i) lower[i] = toLowerAscii(raw_ascii[static_cast<size_t>(i)]);
    std::memset(out_em, 0, static_cast<size_t>(n) * kNumTags * sizeof(float));

    int32_t i = 0;
    while (i < n) {
        const char ch = lower[i];
        if (isSeparatorChar(ch) || isAsciiDigit(ch)) {
            out_em[static_cast<size_t>(i) * kNumTags + kTagBSym] = 3.0f;
            out_em[static_cast<size_t>(i) * kNumTags + kTagISym] = 3.0f;
            ++i;
            continue;
        }
        int32_t best_e = -1;
        if (has_lexicon_ && en_lex_.isLoaded()) {
            int32_t nid = 1;
            const int32_t max_l = std::min(24, n - i);
            for (int32_t off = 0; off < max_l; ++off) {
                const char c = lower[i + off];
                if (!isAsciiAlpha(c) && c != '-' && c != '\'') break;
                nid = en_lex_.findChild(nid, static_cast<uint8_t>(c));
                if (nid < 0) break;
                uint8_t meta = 0;
                if (en_lex_.lookupMeta(nid, meta) && (meta & kEnMetaJaLoan) == 0 && (off + 1 >= 3)) {
                    best_e = i + off + 1;
                }
            }
        }
        if (best_e > i) {
            for (int32_t k = i; k < best_e; ++k) {
                out_em[static_cast<size_t>(k) * kNumTags + ((k == i) ? kTagBEn : kTagIEn)] = 4.0f;
                out_em[static_cast<size_t>(k) * kNumTags + ((k == i) ? kTagIEn : kTagBEn)] = 2.0f;
            }
            i = best_e;
            continue;
        }
        if (isNonRomajiRareLetter(ch)) {
            out_em[static_cast<size_t>(i) * kNumTags + kTagBEn] = 2.5f;
            out_em[static_cast<size_t>(i) * kNumTags + kTagIEn] = 2.5f;
        } else {
            out_em[static_cast<size_t>(i) * kNumTags + kTagBRo] = 2.0f;
            out_em[static_cast<size_t>(i) * kNumTags + kTagIRo] = 2.0f;
        }
        ++i;
    }
}

bool MeltypeBoundaryEngine::runTcnWindow(
    int32_t seq_len,
    const SegmentOptions& opts,
    ScratchArena& arena,
    float* out_em
) const {
    const uint32_t s = static_cast<uint32_t>(seq_len);
    const uint32_t d = d_model_;
    const bool use_dot = !opts.force_scalar_for_test && hasArmDotProd();

    auto runQlin = [&](const QuantLinearView& ql, const float* inp, float* dst) {
        for (uint32_t t = 0; t < s; ++t) {
            quantizeRowSymInt8(
                inp + static_cast<size_t>(t) * ql.in_features,
                ql.in_features,
                arena.x_q.data() + static_cast<size_t>(t) * ql.in_features,
                arena.x_scales[t]
            );
        }
#if SMBD_CAN_RUNTIME_DOTPROD
        if (use_dot) {
            matMulInt8DotProd(s, ql.in_features, ql.out_features, arena.x_q.data(),
                              arena.x_scales.data(), ql.weights, ql.scales_bytes, ql.bias_bytes, dst);
            return;
        }
#endif
        matMulInt8Scalar(s, ql.in_features, ql.out_features, arena.x_q.data(),
                         arena.x_scales.data(), ql.weights, ql.scales_bytes, ql.bias_bytes, dst);
    };

    // Build [seq_len, kInputDim=46] = concat(char_emb[token_id], features)
    for (uint32_t t = 0; t < s; ++t) {
        const int32_t tid = std::max(0, std::min(static_cast<int32_t>(kVocabSize) - 1, arena.token_ids[t]));
        float* row = arena.x.data() + static_cast<size_t>(t) * kInputDim;
        for (uint32_t j = 0; j < kDEmb; ++j) {
            row[j] = loadF32(char_emb_bytes_, static_cast<size_t>(tid) * kDEmb + j);
        }
        std::memcpy(row + kDEmb, arena.features.data() + static_cast<size_t>(t) * kNumFeatures,
                    kNumFeatures * sizeof(float));
    }

    // Input projection -> arena.h [s, d]
    runQlin(input_proj_, arena.x.data(), arena.h.data());

    // TCN-GLU blocks
    const int32_t half_k = static_cast<int32_t>(kernel_size_ / 2u);
    for (uint32_t l = 0; l < num_layers_; ++l) {
        if (opts.cancel_revision != nullptr && opts.expected_revision > 0 &&
            opts.cancel_revision->load(std::memory_order_relaxed) != opts.expected_revision) {
            return false;
        }
        const LayerView& lv = layers_[l];
        // Residual 1: LayerNorm -> DWConv1D -> + h
        runLayerNorm(arena.h.data(), arena.x.data(), s, d, lv.norm1.weight_bytes, lv.norm1.bias_bytes);
        const int32_t dil = static_cast<int32_t>(lv.dilation);
        for (int32_t t = 0; t < seq_len; ++t) {
            float* dst = arena.conv_out.data() + static_cast<size_t>(t) * d;
            for (uint32_t c = 0; c < d; ++c) {
                float acc = loadF32(lv.dw_bias_bytes, c);
                const size_t wbase = static_cast<size_t>(c) * kernel_size_;
                for (uint32_t k = 0; k < kernel_size_; ++k) {
                    const int32_t src_t = t + (static_cast<int32_t>(k) - half_k) * dil;
                    if (src_t >= 0 && src_t < seq_len) {
                        acc += arena.x[static_cast<size_t>(src_t) * d + c] * loadF32(lv.dw_weight_bytes, wbase + k);
                    }
                }
                dst[c] = acc;
            }
        }
        for (size_t i = 0; i < static_cast<size_t>(s) * d; ++i) {
            arena.h[i] += arena.conv_out[i];
        }

        // Residual 2: LayerNorm -> pw1 (d -> 2d) -> SiLU-GLU -> pw2 (d -> d) -> + h
        runLayerNorm(arena.h.data(), arena.x.data(), s, d, lv.norm2.weight_bytes, lv.norm2.bias_bytes);
        runQlin(lv.pw1, arena.x.data(), arena.pw1_out.data());
        for (uint32_t t = 0; t < s; ++t) {
            const float* gr = arena.pw1_out.data() + static_cast<size_t>(t) * (2u * d);
            float* dst = arena.glu_out.data() + static_cast<size_t>(t) * d;
            for (uint32_t c = 0; c < d; ++c) {
                dst[c] = gr[c] * siluFast(gr[d + c]);
            }
        }
        runQlin(lv.pw2, arena.glu_out.data(), arena.pw2_out.data());
        for (size_t i = 0; i < static_cast<size_t>(s) * d; ++i) {
            arena.h[i] += arena.pw2_out[i];
        }
    }

    // Final LayerNorm -> Linear Head (FP32)
    runLayerNorm(arena.h.data(), arena.x.data(), s, d, final_norm_.weight_bytes, final_norm_.bias_bytes);
    for (uint32_t t = 0; t < s; ++t) {
        const float* xr = arena.x.data() + static_cast<size_t>(t) * d;
        float* er = out_em + static_cast<size_t>(t) * kNumTags;
        for (uint32_t k = 0; k < kNumTags; ++k) {
            float acc = loadF32(head_bias_bytes_, k);
            const size_t wbase = static_cast<size_t>(k) * d;
            for (uint32_t c = 0; c < d; ++c) {
                acc += xr[c] * loadF32(head_weight_bytes_, wbase + c);
            }
            er[k] = acc;
        }
    }
    return true;
}

bool MeltypeBoundaryEngine::computeRawEmissions(
    std::string_view left_ctx_utf8,
    std::string_view raw_ascii,
    const SegmentOptions& opts,
    ScratchArena& arena,
    std::vector<float>& out_emissions
) const {
    if (!loaded_) return false;
    const int32_t raw_len = static_cast<int32_t>(raw_ascii.size());
    if (raw_len == 0) {
        out_emissions.clear();
        return true;
    }
    arena.reserveFor(raw_len, d_model_);
    out_emissions.resize(static_cast<size_t>(raw_len) * kNumTags);
    if (rule_only_) {
        computeRuleOnlyEmissions(raw_ascii, out_emissions.data());
        return true;
    }

    auto fillWindowFeatures = [&](std::string_view w_ctx, std::string_view w_raw, int32_t raw_offset_in_full,
                                  int32_t& out_cur_offset, int32_t& out_seq_len) -> void {
        uint32_t ctx_cps[kMaxCtxLen];
        int32_t ctx_len = 0;
        decodeUtf8TailNoAlloc(w_ctx, kMaxCtxLen, ctx_cps, ctx_len);
        const int32_t cur_off = 1 + ctx_len + 1;
        const int32_t wn = static_cast<int32_t>(w_raw.size());
        const int32_t seq_len = cur_off + wn;
        out_cur_offset = cur_off;
        out_seq_len = seq_len;

        std::memset(arena.features.data(), 0, static_cast<size_t>(seq_len) * kNumFeatures * sizeof(float));
        arena.token_ids[0] = 2; // CTX_ID
        for (int32_t i = 0; i < ctx_len; ++i) {
            const uint32_t cp = ctx_cps[i];
            arena.token_ids[1 + i] = codePointToVocabId(cp);
            if (cp >= 'A' && cp <= 'Z') arena.features[static_cast<size_t>(1 + i) * kNumFeatures + 0] = 1.0f;
            if (cp >= '0' && cp <= '9') arena.features[static_cast<size_t>(1 + i) * kNumFeatures + 3] = 1.0f;
        }
        arena.token_ids[cur_off - 1] = 3; // SEP_ID

        char lower[kMaxWindowLen + 4];
        for (int32_t i = 0; i < wn; ++i) {
            const char ch = w_raw[static_cast<size_t>(i)];
            lower[i] = toLowerAscii(ch);
            arena.token_ids[cur_off + i] = codePointToVocabId(static_cast<uint8_t>(ch));
            float* fc = arena.features.data() + static_cast<size_t>(cur_off + i) * kNumFeatures;
            if (isAsciiUpper(ch)) {
                fc[0] = 1.0f;
                if (i > 0 && isAsciiLower(w_raw[static_cast<size_t>(i - 1)])) fc[1] = 1.0f;
                const bool pu = i > 0 && isAsciiUpper(w_raw[static_cast<size_t>(i - 1)]);
                const bool nu = i + 1 < wn && isAsciiUpper(w_raw[static_cast<size_t>(i + 1)]);
                if (pu || nu) fc[2] = 1.0f;
            }
            if (isAsciiDigit(ch)) fc[3] = 1.0f;
            else if (ch == '-') fc[4] = 1.0f;
            else if (ch == '\'') fc[5] = 1.0f;
            else if (isCodePunct(ch)) fc[6] = 1.0f;
        }

        analyzeRomajiAscii(lower, wn, arena.rom_valid.data(), arena.rom_mora_start.data(),
                           arena.rom_mora_end.data(), arena.rom_impossible.data(),
                           arena.rom_particle_after.data());
        for (int32_t i = 0; i < wn; ++i) {
            float* fc = arena.features.data() + static_cast<size_t>(cur_off + i) * kNumFeatures;
            fc[7] = (opts.custom_romaji_valid != nullptr)
                        ? opts.custom_romaji_valid[raw_offset_in_full + i]
                        : arena.rom_valid[i];
            fc[8] = arena.rom_mora_start[i];
            fc[9] = arena.rom_mora_end[i];
            fc[10] = arena.rom_impossible[i];
            fc[19] = arena.rom_particle_after[i];
        }

        if (has_lexicon_ && en_lex_.isLoaded()) {
            // EN LOUDS features [11..17]
            for (int32_t s = 0; s < wn; ++s) {
                const char c0 = lower[s];
                if (!isAsciiLower(c0) && c0 != '-' && c0 != '\'') continue;
                int32_t nid = 1;
                const int32_t max_l = std::min(24, wn - s);
                for (int32_t off = 0; off < max_l; ++off) {
                    const char ch = lower[s + off];
                    if (!isAsciiLower(ch) && ch != '-' && ch != '\'') break;
                    nid = en_lex_.findChild(nid, static_cast<uint8_t>(ch));
                    if (nid < 0) break;
                    const int32_t e = s + off + 1;
                    if (e == wn && off >= 1) {
                        for (int32_t k = s; k < wn; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                            if (fc[17] < 1.0f) fc[17] = 1.0f;
                        }
                    }
                    uint8_t meta = 0;
                    if (en_lex_.lookupMeta(nid, meta)) {
                        if (e - s == 1) {
                            const bool lok = (s == 0 || !isAsciiLower(lower[s - 1]));
                            const bool rok = (e == wn || !isAsciiLower(lower[e]));
                            if (!lok || !rok || (lower[s] != 'a' && lower[s] != 'i')) continue;
                        }
                        const float freq = static_cast<float>(meta & kEnMetaFreqMask) / 15.0f;
                        const float len_w = std::min(1.0f, 0.35f + 0.13f * static_cast<float>(e - s));
                        const float weighted = freq * len_w;
                        float* fs = arena.features.data() + static_cast<size_t>(cur_off + s) * kNumFeatures;
                        float* fe = arena.features.data() + static_cast<size_t>(cur_off + e - 1) * kNumFeatures;
                        if (weighted > fs[11]) fs[11] = weighted;
                        if (weighted > fe[12]) fe[12] = weighted;
                        const float dual = (meta & kEnMetaDualValid) ? 1.0f : 0.0f;
                        const float loan = (meta & kEnMetaJaLoan) ? 1.0f : 0.0f;
                        const float tech = (meta & kEnMetaTech) ? 1.0f : 0.0f;
                        for (int32_t k = s; k < e; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                            if (weighted > fc[13]) fc[13] = weighted;
                            if (dual > fc[14]) fc[14] = dual;
                            if (loan > fc[15]) fc[15] = loan;
                            if (tech > fc[16]) fc[16] = tech;
                        }
                    }
                }
            }

            // JA LOUDS cover feature [18]
            if (ja_lex_.isLoaded()) {
                for (int32_t s = 0; s < wn; ++s) {
                    if (!isAsciiLower(lower[s])) continue;
                    int32_t i = s;
                    const int32_t limit = std::min(wn, s + 26);
                    int32_t nid = 1;
                    while (i < limit) {
                        const char ch = lower[i];
                        if (!isAsciiLower(ch) && ch != '-' && ch != '\'') break;
                        uint8_t em_ids[2] = {0, 0};
                        int32_t em_len = 0;
                        int32_t step = 0;
                        if (i + 1 < limit && isSokuonPair(ch, lower[i + 1])) {
                            em_ids[0] = kHiraSokuonId;
                            em_len = 1;
                            step = 1;
                        } else if (const RomajiEntry* e = lookupRomajiTable(lower + i, static_cast<size_t>(limit - i))) {
                            em_len = e->out_len;
                            em_ids[0] = e->ids[0];
                            em_ids[1] = e->ids[1];
                            step = e->len;
                        } else if (ch == 'n' && i + 1 < limit && !isVowelAscii(lower[i + 1]) && lower[i + 1] != 'y') {
                            em_ids[0] = kHiraHatsuonId;
                            em_len = 1;
                            step = 1;
                        }
                        if (step <= 0 || em_len <= 0) break;
                        bool ok = true;
                        for (int32_t m = 0; m < em_len; ++m) {
                            nid = ja_lex_.findChild(nid, em_ids[m]);
                            if (nid < 0) {
                                ok = false;
                                break;
                            }
                        }
                        if (!ok) break;
                        i += step;
                        uint8_t meta = 0;
                        if (i - s >= 3 && ja_lex_.lookupMeta(nid, meta)) {
                            const float freq = static_cast<float>(meta & 0x0Fu) / 15.0f;
                            const float len_w = std::min(1.0f, 0.30f + 0.10f * static_cast<float>(i - s));
                            const float weighted = freq * len_w;
                            for (int32_t k = s; k < i; ++k) {
                                float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                                if (weighted > fc[18]) fc[18] = weighted;
                            }
                        }
                    }
                }
            }

            // Micro-LM features [20, 21]
            if (micro_lm_.isLoaded()) {
                for (int32_t i = 0; i < wn; ++i) {
                    arena.lm_ids[i] = enLmCharId(lower[i]);
                }
                for (int32_t i = 0; i < wn; ++i) {
                    const uint8_t c0 = (i >= 2) ? arena.lm_ids[i - 2] : 0u;
                    const uint8_t c1 = (i >= 1) ? arena.lm_ids[i - 1] : 0u;
                    const uint8_t c2 = arena.lm_ids[i];
                    const float lp = micro_lm_.enScore(c0, c1, c2);
                    arena.features[static_cast<size_t>(cur_off + i) * kNumFeatures + 20] = (lp + 10.0f) * 0.1f;
                }
                int32_t i = 0;
                while (i < wn) {
                    if (!isAsciiLower(lower[i]) && lower[i] != '-' && lower[i] != '\'') {
                        ++i;
                        continue;
                    }
                    int32_t j = i;
                    while (j < wn && (isAsciiLower(lower[j]) || lower[j] == '-' || lower[j] == '\'')) ++j;
                    uint8_t prev_h = kHiraBosId;
                    int32_t p = i;
                    while (p < j) {
                        const char ch = lower[p];
                        uint8_t em_ids[2] = {0, 0};
                        int32_t em_len = 0;
                        int32_t step = 0;
                        if (p + 1 < j && isSokuonPair(ch, lower[p + 1])) {
                            em_ids[0] = kHiraSokuonId;
                            em_len = 1;
                            step = 1;
                        } else if (const RomajiEntry* e = lookupRomajiTable(lower + p, static_cast<size_t>(j - p))) {
                            em_len = e->out_len;
                            em_ids[0] = e->ids[0];
                            em_ids[1] = e->ids[1];
                            step = e->len;
                        } else if (ch == 'n') {
                            if (p + 1 == j || (!isVowelAscii(lower[p + 1]) && lower[p + 1] != 'y')) {
                                em_ids[0] = kHiraHatsuonId;
                                em_len = 1;
                                step = 1;
                            }
                        }
                        if (step <= 0 || em_len <= 0) {
                            arena.features[static_cast<size_t>(cur_off + p) * kNumFeatures + 21] = 0.0f;
                            prev_h = kHiraBosId;
                            ++p;
                            continue;
                        }
                        float avg_lp = 0.0f;
                        for (int32_t m = 0; m < em_len; ++m) {
                            avg_lp += micro_lm_.jaScore(prev_h, em_ids[m]);
                            prev_h = em_ids[m];
                        }
                        avg_lp /= static_cast<float>(em_len);
                        const float norm = std::max(0.0f, std::min(1.0f, (avg_lp + 10.0f) * 0.1f));
                        for (int32_t k = p; k < p + step; ++k) {
                            arena.features[static_cast<size_t>(cur_off + k) * kNumFeatures + 21] = norm;
                        }
                        p += step;
                    }
                    i = j;
                }
            }
        }
    };

    const int32_t max_w = static_cast<int32_t>(max_window_len_);
    if (raw_len <= max_w) {
        int32_t cur_off = 0;
        int32_t seq_len = 0;
        fillWindowFeatures(left_ctx_utf8, raw_ascii, 0, cur_off, seq_len);
        if (!runTcnWindow(seq_len, opts, arena, arena.win_emissions.data())) {
            return false;
        }
        std::memcpy(out_emissions.data(),
                    arena.win_emissions.data() + static_cast<size_t>(cur_off) * kNumTags,
                    static_cast<size_t>(raw_len) * kNumTags * sizeof(float));
        return true;
    }

    // Sliding window for long inputs (L > 64, up to MAX_RAW_LEN=256)
    int32_t pos = 0;
    while (pos < raw_len) {
        const int32_t end = std::min(raw_len, pos + max_w);
        const int32_t wlen = end - pos;
        std::string_view w_ctx = (pos == 0)
                                     ? left_ctx_utf8
                                     : raw_ascii.substr(static_cast<size_t>(std::max(0, pos - kMaxCtxLen)),
                                                        static_cast<size_t>(std::min(pos, kMaxCtxLen)));
        std::string_view w_raw = raw_ascii.substr(static_cast<size_t>(pos), static_cast<size_t>(wlen));
        int32_t cur_off = 0;
        int32_t seq_len = 0;
        fillWindowFeatures(w_ctx, w_raw, pos, cur_off, seq_len);
        if (!runTcnWindow(seq_len, opts, arena, arena.win_emissions.data())) {
            return false;
        }
        const int32_t keep_s = (pos == 0) ? 0 : kSlidingMargin;
        const int32_t keep_e = (end == raw_len) ? wlen : (wlen - kSlidingMargin);
        if (keep_e > keep_s) {
            std::memcpy(out_emissions.data() + static_cast<size_t>(pos + keep_s) * kNumTags,
                        arena.win_emissions.data() + static_cast<size_t>(cur_off + keep_s) * kNumTags,
                        static_cast<size_t>(keep_e - keep_s) * kNumTags * sizeof(float));
        }
        if (end == raw_len) break;
        pos += kSlidingStride;
    }
    return true;
}

void MeltypeBoundaryEngine::decodeSemiMarkovViterbi(
    std::string_view raw_ascii,
    const float* em,
    const DynamicRuleAutomaton* rules,
    const SegmentOptions& opts,
    int32_t forbid_start,
    int32_t forbid_end,
    SpanLang forbid_lang,
    bool apply_forbid,
    ScratchArena& arena,
    std::vector<uint8_t>& out_tags,
    std::vector<SpanResult>& out_spans,
    float& out_score
) const {
    const int32_t n = static_cast<int32_t>(raw_ascii.size());
    out_tags.assign(static_cast<size_t>(n), kTagBRo);
    out_spans.clear();
    out_score = 0.0f;
    if (n <= 0) return;

    // 1. Collect & deterministically resolve dynamic rules
    arena.hard_spans.clear();
    arena.soft_spans.clear();
    std::memset(arena.hard_covered.data(), 0, static_cast<size_t>(n));
    for (int32_t t = 0; t < n; ++t) {
        arena.hard_by_end[static_cast<size_t>(t)] = -1;
        arena.soft_by_end[static_cast<size_t>(t)].clear();
    }

    if (rules && rules->ruleCount() > 0) {
        rules->findAcceptedMatches(raw_ascii, has_lexicon_ ? &en_lex_ : nullptr,
                                   arena.rule_matches, arena.ac_scratch);
        // Split HARD and SOFT using arena scratch (zero heap alloc)
        arena.hard_cands.clear();
        for (const auto& m : arena.rule_matches) {
            if (rules->ruleAt(m.rule_index).strength == RuleStrength::HARD) {
                arena.hard_cands.push_back(m);
            }
        }
        // HARD conflict resolution: length DESC -> updated_at DESC -> start ASC
        std::sort(arena.hard_cands.begin(), arena.hard_cands.end(), [&](const auto& a, const auto& b) {
            const int32_t la = a.end - a.start;
            const int32_t lb = b.end - b.start;
            if (la != lb) return la > lb;
            const int64_t ta = rules->ruleAt(a.rule_index).updated_at_ms;
            const int64_t tb = rules->ruleAt(b.rule_index).updated_at_ms;
            if (ta != tb) return ta > tb;
            return a.start < b.start;
        });
        for (const auto& m : arena.hard_cands) {
            bool overlap = false;
            for (int32_t p = m.start; p < m.end; ++p) {
                if (arena.hard_covered[static_cast<size_t>(p)]) {
                    overlap = true;
                    break;
                }
            }
            if (!overlap) {
                const int32_t hidx = static_cast<int32_t>(arena.hard_spans.size());
                arena.hard_spans.push_back(m);
                arena.hard_by_end[static_cast<size_t>(m.end - 1)] = hidx;
                for (int32_t p = m.start; p < m.end; ++p) {
                    arena.hard_covered[static_cast<size_t>(p)] = 1u;
                }
            }
        }
        // Keep SOFT matches that do NOT overlap any accepted HARD span
        for (const auto& m : arena.rule_matches) {
            if (rules->ruleAt(m.rule_index).strength != RuleStrength::SOFT) continue;
            bool overlap = false;
            for (int32_t p = m.start; p < m.end; ++p) {
                if (arena.hard_covered[static_cast<size_t>(p)]) {
                    overlap = true;
                    break;
                }
            }
            if (!overlap) {
                const int32_t sidx = static_cast<int32_t>(arena.soft_spans.size());
                arena.soft_spans.push_back(m);
                arena.soft_by_end[static_cast<size_t>(m.end - 1)].push_back(sidx);
            }
        }
    }

    auto stickyAt = [&](int32_t t, uint32_t k) -> float {
        if (opts.prev_tail_start < 0 || t < opts.prev_tail_start || opts.sticky_bonus <= 0.0f) return 0.0f;
        const uint32_t cls = k / 2u;
        return (cls == static_cast<uint32_t>(opts.prev_tail_lang)) ? opts.sticky_bonus : 0.0f;
    };

    auto forbidPenalty = [&](int32_t t, uint32_t k) -> float {
        if (!apply_forbid || t < forbid_start || t >= forbid_end) return 0.0f;
        return (k / 2u == static_cast<uint32_t>(forbid_lang)) ? -1000.0f : 0.0f;
    };

    auto evalJumpEdge = [&](int32_t s, int32_t e, SpanLang lang, float bonus,
                            uint32_t& out_b, uint32_t& out_end, float& out_internal) {
        const uint32_t b_st = static_cast<uint32_t>(lang) * 2u;
        const uint32_t i_st = b_st + 1u;
        out_b = b_st;
        out_end = (e - s == 1) ? b_st : i_st;
        float sc = em[static_cast<size_t>(s) * kNumTags + b_st] + stickyAt(s, b_st) + bonus;
        uint32_t prev_st = b_st;
        for (int32_t u = s + 1; u < e; ++u) {
            sc += crf_trans_[prev_st * kNumTags + i_st] +
                  em[static_cast<size_t>(u) * kNumTags + i_st] +
                  stickyAt(u, i_st);
            prev_st = i_st;
        }
        out_internal = sc;
    };

    // 2. Initialize DP arrays
    const size_t total_cells = static_cast<size_t>(n) * kNumTags;
    for (size_t i = 0; i < total_cells; ++i) {
        arena.dp[i] = kNegInf;
        arena.back_state[i] = -1;
        arena.back_start[i] = -1;
        arena.back_rule[i] = -1;
    }

    // 3. Forward DP: deadlock-free Semi-Markov Span-Jump CRF Viterbi
    for (int32_t t = 0; t < n; ++t) {
        // 3a) Standard 1-char transitions only on positions NOT covered by any HARD span
        if (!arena.hard_covered[static_cast<size_t>(t)]) {
            if (t == 0) {
                for (uint32_t k = 0; k < kNumTags; ++k) {
                    const float sc = crf_start_[k] + em[k] + stickyAt(0, k) + forbidPenalty(0, k);
                    arena.dp[k] = sc;
                    arena.back_state[k] = -1;
                    arena.back_start[k] = 0;
                    arena.back_rule[k] = -1;
                }
            } else {
                for (uint32_t k = 0; k < kNumTags; ++k) {
                    float best = kNegInf;
                    int32_t best_p = -1;
                    const float emit_k = em[static_cast<size_t>(t) * kNumTags + k] +
                                         stickyAt(t, k) + forbidPenalty(t, k);
                    for (uint32_t p = 0; p < kNumTags; ++p) {
                        const float pv = arena.dp[static_cast<size_t>(t - 1) * kNumTags + p];
                        if (pv <= kNegInf * 0.5f) continue;
                        const float cand = pv + crf_trans_[p * kNumTags + k] + emit_k;
                        if (cand > best) {
                            best = cand;
                            best_p = static_cast<int32_t>(p);
                        }
                    }
                    arena.dp[static_cast<size_t>(t) * kNumTags + k] = best;
                    arena.back_state[static_cast<size_t>(t) * kNumTags + k] = best_p;
                    arena.back_start[static_cast<size_t>(t) * kNumTags + k] = t;
                    arena.back_rule[static_cast<size_t>(t) * kNumTags + k] = -1;
                }
            }
        }

        // 3b) Atomic HARD span jump edge ending at t
        const int32_t hidx = arena.hard_by_end[static_cast<size_t>(t)];
        if (hidx >= 0) {
            const auto& m = arena.hard_spans[static_cast<size_t>(hidx)];
            const auto& r = rules->ruleAt(m.rule_index);
            uint32_t b_st = 0, end_st = 0;
            float internal = 0.0f;
            // HARD bypasses forbidPenalty and uses 0 bonus (forced by blocking 1-char edges!)
            evalJumpEdge(m.start, m.end, r.target_lang, 0.0f, b_st, end_st, internal);
            float best = kNegInf;
            int32_t best_p = -1;
            if (m.start == 0) {
                best = crf_start_[b_st] + internal;
                best_p = -1;
            } else {
                for (uint32_t p = 0; p < kNumTags; ++p) {
                    const float pv = arena.dp[static_cast<size_t>(m.start - 1) * kNumTags + p];
                    if (pv <= kNegInf * 0.5f) continue;
                    const float cand = pv + crf_trans_[p * kNumTags + b_st] + internal;
                    if (cand > best) {
                        best = cand;
                        best_p = static_cast<int32_t>(p);
                    }
                }
            }
            const size_t cell = static_cast<size_t>(t) * kNumTags + end_st;
            if (best > arena.dp[cell]) {
                arena.dp[cell] = best;
                arena.back_state[cell] = best_p;
                arena.back_start[cell] = m.start;
                arena.back_rule[cell] = m.rule_index;
            }
        }

        // 3c) Atomic SOFT span jump edges ending at t (no partial leakage!)
        for (int32_t sidx : arena.soft_by_end[static_cast<size_t>(t)]) {
            const auto& m = arena.soft_spans[static_cast<size_t>(sidx)];
            const auto& r = rules->ruleAt(m.rule_index);
            const float delta = std::max(-kSoftBonusClamp, std::min(kSoftBonusClamp, r.soft_delta));
            uint32_t b_st = 0, end_st = 0;
            float internal = 0.0f;
            evalJumpEdge(m.start, m.end, r.target_lang, delta, b_st, end_st, internal);
            if (apply_forbid) {
                for (int32_t u = m.start; u < m.end; ++u) {
                    internal += forbidPenalty(u, (u == m.start) ? b_st : (b_st + 1u));
                }
            }
            float best = kNegInf;
            int32_t best_p = -1;
            if (m.start == 0) {
                best = crf_start_[b_st] + internal;
                best_p = -1;
            } else {
                for (uint32_t p = 0; p < kNumTags; ++p) {
                    const float pv = arena.dp[static_cast<size_t>(m.start - 1) * kNumTags + p];
                    if (pv <= kNegInf * 0.5f) continue;
                    const float cand = pv + crf_trans_[p * kNumTags + b_st] + internal;
                    if (cand > best) {
                        best = cand;
                        best_p = static_cast<int32_t>(p);
                    }
                }
            }
            const size_t cell = static_cast<size_t>(t) * kNumTags + end_st;
            if (best > arena.dp[cell]) {
                arena.dp[cell] = best;
                arena.back_state[cell] = best_p;
                arena.back_start[cell] = m.start;
                arena.back_rule[cell] = m.rule_index;
            }
        }
    }

    // 4. Select best final state & backtrack
    float best_final = kNegInf;
    uint32_t cur_k = 0;
    for (uint32_t k = 0; k < kNumTags; ++k) {
        const float cand = arena.dp[static_cast<size_t>(n - 1) * kNumTags + k] + crf_end_[k];
        if (cand > best_final) {
            best_final = cand;
            cur_k = k;
        }
    }
    out_score = best_final;

    // Backtrack jump-by-jump
    int32_t end_pos = n - 1;
    while (end_pos >= 0) {
        const size_t cell = static_cast<size_t>(end_pos) * kNumTags + cur_k;
        const int32_t s = arena.back_start[cell];
        const int32_t prev_k = arena.back_state[cell];
        const int32_t ridx = arena.back_rule[cell];
        if (s < 0 || s > end_pos) break;
        const SpanLang lang = static_cast<SpanLang>(cur_k / 2u);
        if (ridx >= 0) {
            const uint8_t b = static_cast<uint8_t>(static_cast<uint8_t>(lang) * 2u);
            for (int32_t p = s; p <= end_pos; ++p) {
                out_tags[static_cast<size_t>(p)] = (p == s) ? b : static_cast<uint8_t>(b + 1u);
            }
            const bool is_hard = rules && rules->ruleAt(ridx).strength == RuleStrength::HARD;
            out_spans.push_back(SpanResult{s, end_pos + 1, lang, is_hard, ridx});
        } else {
            out_tags[static_cast<size_t>(end_pos)] = static_cast<uint8_t>(cur_k);
        }
        end_pos = s - 1;
        cur_k = (prev_k >= 0) ? static_cast<uint32_t>(prev_k) : 0u;
    }

    // Reconstruct clean merged spans (preserving HARD rule boundaries so adjacent HARD rules NEVER merge!)
    arena.locked_spans.assign(out_spans.begin(), out_spans.end());
    std::reverse(arena.locked_spans.begin(), arena.locked_spans.end());
    out_spans.clear();
    size_t lptr = 0;
    int32_t pos = 0;
    while (pos < n) {
        if (lptr < arena.locked_spans.size() && arena.locked_spans[lptr].start == pos) {
            out_spans.push_back(arena.locked_spans[lptr]);
            pos = arena.locked_spans[lptr].end;
            ++lptr;
            continue;
        }
        const SpanLang lang = static_cast<SpanLang>(out_tags[static_cast<size_t>(pos)] / 2u);
        int32_t j = pos + 1;
        while (j < n) {
            if (lptr < arena.locked_spans.size() && arena.locked_spans[lptr].start == j) break;
            if (out_tags[static_cast<size_t>(j)] == static_cast<uint8_t>(static_cast<uint8_t>(lang) * 2u + 1u)) {
                ++j;
            } else {
                break;
            }
        }
        out_spans.push_back(SpanResult{pos, j, lang, false, -1});
        pos = j;
    }
}

bool MeltypeBoundaryEngine::segment(
    std::string_view left_ctx_utf8,
    std::string_view raw_ascii,
    const SegmentOptions& opts,
    ScratchArena& arena,
    SegmentResult& out_result,
    bool export_emissions
) const {
    out_result.ok = false;
    out_result.cancelled = false;
    out_result.has_top2 = false;
    out_result.top1_tags.clear();
    out_result.top1_spans.clear();
    out_result.top2_tags.clear();
    out_result.top2_spans.clear();
    out_result.calibrated_margin = 0.0f;

    if (!loaded_) return false;
    const int32_t raw_len = static_cast<int32_t>(raw_ascii.size());
    if (raw_len == 0) {
        out_result.ok = true;
        return true;
    }
    if (raw_len > kMaxRawLen) {
        raw_ascii = raw_ascii.substr(0, kMaxRawLen);
    }
    const int32_t n = static_cast<int32_t>(raw_ascii.size());
    arena.reserveFor(n, d_model_);

    // Take lock-free immutable snapshot of dynamic rules (~10 ns mutex copy of shared_ptr)
    std::shared_ptr<const DynamicRuleAutomaton> rules_snap;
    {
        std::lock_guard<std::mutex> lk(rules_mutex_);
        rules_snap = rules_snapshot_;
    }

    // 1. Compute emissions into arena.full_emissions (reuses pre-allocated buffer)
    if (rule_only_) {
        computeRuleOnlyEmissions(raw_ascii, arena.full_emissions.data());
    } else {
        auto fillAndRun = [&](std::string_view w_ctx, std::string_view w_raw, int32_t raw_off,
                              int32_t& out_off, int32_t& out_seq) -> bool {
            uint32_t ctx_cps[kMaxCtxLen];
            int32_t ctx_len = 0;
            decodeUtf8TailNoAlloc(w_ctx, kMaxCtxLen, ctx_cps, ctx_len);
            const int32_t cur_off = 1 + ctx_len + 1;
            const int32_t wn = static_cast<int32_t>(w_raw.size());
            const int32_t seq_len = cur_off + wn;
            out_off = cur_off;
            out_seq = seq_len;

            std::memset(arena.features.data(), 0, static_cast<size_t>(seq_len) * kNumFeatures * sizeof(float));
            arena.token_ids[0] = 2;
            for (int32_t i = 0; i < ctx_len; ++i) {
                const uint32_t cp = ctx_cps[i];
                arena.token_ids[1 + i] = codePointToVocabId(cp);
                if (cp >= 'A' && cp <= 'Z') arena.features[static_cast<size_t>(1 + i) * kNumFeatures + 0] = 1.0f;
                if (cp >= '0' && cp <= '9') arena.features[static_cast<size_t>(1 + i) * kNumFeatures + 3] = 1.0f;
            }
            arena.token_ids[cur_off - 1] = 3;

            char lower[kMaxWindowLen + 4];
            for (int32_t i = 0; i < wn; ++i) {
                const char ch = w_raw[static_cast<size_t>(i)];
                lower[i] = toLowerAscii(ch);
                arena.token_ids[cur_off + i] = codePointToVocabId(static_cast<uint8_t>(ch));
                float* fc = arena.features.data() + static_cast<size_t>(cur_off + i) * kNumFeatures;
                if (isAsciiUpper(ch)) {
                    fc[0] = 1.0f;
                    if (i > 0 && isAsciiLower(w_raw[static_cast<size_t>(i - 1)])) fc[1] = 1.0f;
                    const bool pu = i > 0 && isAsciiUpper(w_raw[static_cast<size_t>(i - 1)]);
                    const bool nu = i + 1 < wn && isAsciiUpper(w_raw[static_cast<size_t>(i + 1)]);
                    if (pu || nu) fc[2] = 1.0f;
                }
                if (isAsciiDigit(ch)) fc[3] = 1.0f;
                else if (ch == '-') fc[4] = 1.0f;
                else if (ch == '\'') fc[5] = 1.0f;
                else if (isCodePunct(ch)) fc[6] = 1.0f;
            }
            analyzeRomajiAscii(lower, wn, arena.rom_valid.data(), arena.rom_mora_start.data(),
                               arena.rom_mora_end.data(), arena.rom_impossible.data(),
                               arena.rom_particle_after.data());
            for (int32_t i = 0; i < wn; ++i) {
                float* fc = arena.features.data() + static_cast<size_t>(cur_off + i) * kNumFeatures;
                fc[7] = (opts.custom_romaji_valid != nullptr)
                            ? opts.custom_romaji_valid[raw_off + i]
                            : arena.rom_valid[i];
                fc[8] = arena.rom_mora_start[i];
                fc[9] = arena.rom_mora_end[i];
                fc[10] = arena.rom_impossible[i];
                fc[19] = arena.rom_particle_after[i];
            }
            if (has_lexicon_ && en_lex_.isLoaded()) {
                for (int32_t s = 0; s < wn; ++s) {
                    const char c0 = lower[s];
                    if (!isAsciiLower(c0) && c0 != '-' && c0 != '\'') continue;
                    int32_t nid = 1;
                    const int32_t max_l = std::min(24, wn - s);
                    for (int32_t off = 0; off < max_l; ++off) {
                        const char ch = lower[s + off];
                        if (!isAsciiLower(ch) && ch != '-' && ch != '\'') break;
                        nid = en_lex_.findChild(nid, static_cast<uint8_t>(ch));
                        if (nid < 0) break;
                        const int32_t e = s + off + 1;
                        if (e == wn && off >= 1) {
                            for (int32_t k = s; k < wn; ++k) {
                                float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                                if (fc[17] < 1.0f) fc[17] = 1.0f;
                            }
                        }
                        uint8_t meta = 0;
                        if (en_lex_.lookupMeta(nid, meta)) {
                            if (e - s == 1) {
                                const bool lok = (s == 0 || !isAsciiLower(lower[s - 1]));
                                const bool rok = (e == wn || !isAsciiLower(lower[e]));
                                if (!lok || !rok || (lower[s] != 'a' && lower[s] != 'i')) continue;
                            }
                            const float freq = static_cast<float>(meta & kEnMetaFreqMask) / 15.0f;
                            const float len_w = std::min(1.0f, 0.35f + 0.13f * static_cast<float>(e - s));
                            const float weighted = freq * len_w;
                            float* fs = arena.features.data() + static_cast<size_t>(cur_off + s) * kNumFeatures;
                            float* fe = arena.features.data() + static_cast<size_t>(cur_off + e - 1) * kNumFeatures;
                            if (weighted > fs[11]) fs[11] = weighted;
                            if (weighted > fe[12]) fe[12] = weighted;
                            const float dual = (meta & kEnMetaDualValid) ? 1.0f : 0.0f;
                            const float loan = (meta & kEnMetaJaLoan) ? 1.0f : 0.0f;
                            const float tech = (meta & kEnMetaTech) ? 1.0f : 0.0f;
                            for (int32_t k = s; k < e; ++k) {
                                float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                                if (weighted > fc[13]) fc[13] = weighted;
                                if (dual > fc[14]) fc[14] = dual;
                                if (loan > fc[15]) fc[15] = loan;
                                if (tech > fc[16]) fc[16] = tech;
                            }
                        }
                    }
                }
                if (ja_lex_.isLoaded()) {
                    for (int32_t s = 0; s < wn; ++s) {
                        if (!isAsciiLower(lower[s])) continue;
                        int32_t i = s;
                        const int32_t limit = std::min(wn, s + 26);
                        int32_t nid = 1;
                        while (i < limit) {
                            const char ch = lower[i];
                            if (!isAsciiLower(ch) && ch != '-' && ch != '\'') break;
                            uint8_t em_ids[2] = {0, 0};
                            int32_t em_len = 0;
                            int32_t step = 0;
                            if (i + 1 < limit && isSokuonPair(ch, lower[i + 1])) {
                                em_ids[0] = kHiraSokuonId;
                                em_len = 1;
                                step = 1;
                            } else if (const RomajiEntry* e = lookupRomajiTable(lower + i, static_cast<size_t>(limit - i))) {
                                em_len = e->out_len;
                                em_ids[0] = e->ids[0];
                                em_ids[1] = e->ids[1];
                                step = e->len;
                            } else if (ch == 'n' && i + 1 < limit && !isVowelAscii(lower[i + 1]) && lower[i + 1] != 'y') {
                                em_ids[0] = kHiraHatsuonId;
                                em_len = 1;
                                step = 1;
                            }
                            if (step <= 0 || em_len <= 0) break;
                            bool ok = true;
                            for (int32_t m = 0; m < em_len; ++m) {
                                nid = ja_lex_.findChild(nid, em_ids[m]);
                                if (nid < 0) { ok = false; break; }
                            }
                            if (!ok) break;
                            i += step;
                            uint8_t meta = 0;
                            if (i - s >= 3 && ja_lex_.lookupMeta(nid, meta)) {
                                const float freq = static_cast<float>(meta & 0x0Fu) / 15.0f;
                                const float len_w = std::min(1.0f, 0.30f + 0.10f * static_cast<float>(i - s));
                                const float weighted = freq * len_w;
                                for (int32_t k = s; k < i; ++k) {
                                    float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                                    if (weighted > fc[18]) fc[18] = weighted;
                                }
                            }
                        }
                    }
                }
                if (micro_lm_.isLoaded()) {
                    for (int32_t i = 0; i < wn; ++i) arena.lm_ids[i] = enLmCharId(lower[i]);
                    for (int32_t i = 0; i < wn; ++i) {
                        const uint8_t c0 = (i >= 2) ? arena.lm_ids[i - 2] : 0u;
                        const uint8_t c1 = (i >= 1) ? arena.lm_ids[i - 1] : 0u;
                        const uint8_t c2 = arena.lm_ids[i];
                        arena.features[static_cast<size_t>(cur_off + i) * kNumFeatures + 20] =
                            (micro_lm_.enScore(c0, c1, c2) + 10.0f) * 0.1f;
                    }
                    int32_t i = 0;
                    while (i < wn) {
                        if (!isAsciiLower(lower[i]) && lower[i] != '-' && lower[i] != '\'') { ++i; continue; }
                        int32_t j = i;
                        while (j < wn && (isAsciiLower(lower[j]) || lower[j] == '-' || lower[j] == '\'')) ++j;
                        uint8_t prev_h = kHiraBosId;
                        int32_t p = i;
                        while (p < j) {
                            const char ch = lower[p];
                            uint8_t em_ids[2] = {0, 0};
                            int32_t em_len = 0;
                            int32_t step = 0;
                            if (p + 1 < j && isSokuonPair(ch, lower[p + 1])) {
                                em_ids[0] = kHiraSokuonId; em_len = 1; step = 1;
                            } else if (const RomajiEntry* e = lookupRomajiTable(lower + p, static_cast<size_t>(j - p))) {
                                em_len = e->out_len; em_ids[0] = e->ids[0]; em_ids[1] = e->ids[1]; step = e->len;
                            } else if (ch == 'n' && (p + 1 == j || (!isVowelAscii(lower[p + 1]) && lower[p + 1] != 'y'))) {
                                em_ids[0] = kHiraHatsuonId; em_len = 1; step = 1;
                            }
                            if (step <= 0 || em_len <= 0) {
                                arena.features[static_cast<size_t>(cur_off + p) * kNumFeatures + 21] = 0.0f;
                                prev_h = kHiraBosId;
                                ++p;
                                continue;
                            }
                            float avg_lp = 0.0f;
                            for (int32_t m = 0; m < em_len; ++m) {
                                avg_lp += micro_lm_.jaScore(prev_h, em_ids[m]);
                                prev_h = em_ids[m];
                            }
                            avg_lp /= static_cast<float>(em_len);
                            const float norm = std::max(0.0f, std::min(1.0f, (avg_lp + 10.0f) * 0.1f));
                            for (int32_t k = p; k < p + step; ++k) {
                                arena.features[static_cast<size_t>(cur_off + k) * kNumFeatures + 21] = norm;
                            }
                            p += step;
                        }
                        i = j;
                    }
                }
            }
            return runTcnWindow(seq_len, opts, arena, arena.win_emissions.data());
        };

        const int32_t max_w = static_cast<int32_t>(max_window_len_);
        if (n <= max_w) {
            int32_t cur_off = 0, seq_len = 0;
            if (!fillAndRun(left_ctx_utf8, raw_ascii, 0, cur_off, seq_len)) {
                out_result.cancelled = true;
                return false;
            }
            std::memcpy(arena.full_emissions.data(),
                        arena.win_emissions.data() + static_cast<size_t>(cur_off) * kNumTags,
                        static_cast<size_t>(n) * kNumTags * sizeof(float));
        } else {
            int32_t pos = 0;
            while (pos < n) {
                const int32_t end = std::min(n, pos + max_w);
                const int32_t wlen = end - pos;
                std::string_view w_ctx = (pos == 0)
                                             ? left_ctx_utf8
                                             : raw_ascii.substr(static_cast<size_t>(std::max(0, pos - kMaxCtxLen)),
                                                                static_cast<size_t>(std::min(pos, kMaxCtxLen)));
                std::string_view w_raw = raw_ascii.substr(static_cast<size_t>(pos), static_cast<size_t>(wlen));
                int32_t cur_off = 0, seq_len = 0;
                if (!fillAndRun(w_ctx, w_raw, pos, cur_off, seq_len)) {
                    out_result.cancelled = true;
                    return false;
                }
                const int32_t keep_s = (pos == 0) ? 0 : kSlidingMargin;
                const int32_t keep_e = (end == n) ? wlen : (wlen - kSlidingMargin);
                if (keep_e > keep_s) {
                    std::memcpy(arena.full_emissions.data() + static_cast<size_t>(pos + keep_s) * kNumTags,
                                arena.win_emissions.data() + static_cast<size_t>(cur_off + keep_s) * kNumTags,
                                static_cast<size_t>(keep_e - keep_s) * kNumTags * sizeof(float));
                }
                if (end == n) break;
                pos += kSlidingStride;
            }
        }
    }

    if (export_emissions) {
        out_result.emissions.assign(
            arena.full_emissions.data(),
            arena.full_emissions.data() + static_cast<size_t>(n) * kNumTags
        );
    }

    // 2. Top-1 Semi-Markov Span-Jump CRF Viterbi
    decodeSemiMarkovViterbi(
        raw_ascii, arena.full_emissions.data(), rules_snap.get(), opts,
        0, 0, SpanLang::RO, /*apply_forbid=*/false, arena,
        out_result.top1_tags, out_result.top1_spans, out_result.top1_score
    );

    // 3. Top-2 Runner-Up (flip trailing non-HARD non-SYM span EN <-> RO)
    if (opts.compute_top2 && !out_result.top1_spans.empty()) {
        for (auto it = out_result.top1_spans.rbegin(); it != out_result.top1_spans.rend(); ++it) {
            if (!it->locked_by_hard_rule && (it->lang == SpanLang::RO || it->lang == SpanLang::EN)) {
                decodeSemiMarkovViterbi(
                    raw_ascii, arena.full_emissions.data(), rules_snap.get(), opts,
                    it->start, it->end, it->lang, /*apply_forbid=*/true, arena,
                    out_result.top2_tags, out_result.top2_spans, out_result.top2_score
                );
                out_result.has_top2 = !out_result.top2_spans.empty();
                out_result.calibrated_margin =
                    (out_result.top1_score - out_result.top2_score) / std::max(0.05f, temperature_);
                break;
            }
        }
    }
    out_result.ok = true;
    return true;
}

} // namespace converter_native::meltype
