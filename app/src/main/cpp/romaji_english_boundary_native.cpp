#include "romaji_english_boundary_native.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <limits>
#include <queue>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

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

namespace converter_native::boundary {

namespace {

constexpr float kNegInf = -1e30f;
constexpr float kIllegalGapPenaltyV2 = -1e4f;
constexpr float kLayerNormEps = 1e-5f;
constexpr float kLmLogpMin = -10.0f;
constexpr float kLmLogpMax = 0.0f;
constexpr float kLmLogpMinV2 = -12.0f;
constexpr float kLmLogpMaxV2 = 0.0f;
constexpr uint8_t kBosByteV2 = 0x02u;
constexpr uint8_t kEosByteV2 = 0x03u;
constexpr uint32_t kFnv1aOffset = 2166136261u;
constexpr uint32_t kFnv1aPrime = 16777619u;
constexpr uint8_t kHiraSokuonId = 35u;  // 'っ'
constexpr uint8_t kHiraHatsuonId = 83u; // 'ん'
constexpr uint8_t kHiraBosId = 86u;

inline uint32_t fnv1aHash32(const uint8_t* payload, size_t len, uint32_t num_buckets) {
    uint32_t h = kFnv1aOffset;
    h = (h ^ static_cast<uint32_t>(len & 0xFFu)) * kFnv1aPrime;
    for (size_t i = 0; i < len; ++i) {
        h = (h ^ static_cast<uint32_t>(payload[i])) * kFnv1aPrime;
    }
    return h & (num_buckets - 1u);
}

inline uint32_t hashCtx1Cp(uint32_t cp, uint32_t num_buckets) {
    if (cp >= 0x41u && cp <= 0x5Au) cp += 32u;
    uint8_t buf[4];
    std::memcpy(buf, &cp, 4);
    return fnv1aHash32(buf, 4, num_buckets);
}

inline uint32_t hashCtx2Cp(uint32_t prev_cp, uint32_t cur_cp, uint32_t num_buckets) {
    if (prev_cp >= 0x41u && prev_cp <= 0x5Au) prev_cp += 32u;
    if (cur_cp >= 0x41u && cur_cp <= 0x5Au) cur_cp += 32u;
    uint8_t buf[8];
    std::memcpy(buf, &prev_cp, 4);
    std::memcpy(buf + 4, &cur_cp, 4);
    return fnv1aHash32(buf, 8, num_buckets);
}

inline uint8_t enLmCharIdV2(char ch) {
    if (ch >= 'A' && ch <= 'Z') return static_cast<uint8_t>(1 + (ch - 'A'));
    if (ch >= 'a' && ch <= 'z') return static_cast<uint8_t>(1 + (ch - 'a'));
    return 0u;
}

inline uint32_t packJaTrigramKey(uint8_t h0, uint8_t h1, uint8_t h2) {
    return (static_cast<uint32_t>(h0 & 0x7Fu) << 14) |
           (static_cast<uint32_t>(h1 & 0x7Fu) << 7) |
           static_cast<uint32_t>(h2 & 0x7Fu);
}

inline double dequantLogpV2(uint8_t v) {
    return static_cast<double>(kLmLogpMinV2) +
           (static_cast<double>(v) / 255.0) * static_cast<double>(kLmLogpMaxV2 - kLmLogpMinV2);
}

inline float siluF32(float x) {
    const float xc = std::max(-40.0f, std::min(40.0f, x));
    return x / (1.0f + std::exp(-xc));
}

inline float loadF32(const uint8_t* base, size_t idx) {
    float v = 0.0f;
    std::memcpy(&v, base + idx * sizeof(float), sizeof(float));
    return v;
}

#if SMBD_USE_NEON
inline float32x4_t loadF32x4Unaligned(const uint8_t* p, size_t float_idx) {
    float tmp[4];
    std::memcpy(tmp, p + float_idx * 4u, 16u);
    return vld1q_f32(tmp);
}
#endif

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

// Exact Hiragana ID mapping matching tools/boundary/romaji.py & slm_decoder.cpp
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
    const double d_dim = static_cast<double>(dim);
    const double d_eps = static_cast<double>(kLayerNormEps);
    for (uint32_t t = 0; t < seq_len; ++t) {
        const float* src = x + static_cast<size_t>(t) * dim;
        float* dst = out + static_cast<size_t>(t) * dim;
        double sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) sum += static_cast<double>(src[i]);
        const double mean = sum / d_dim;
        double var_sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) {
            const double d = static_cast<double>(src[i]) - mean;
            var_sum += d * d;
        }
        const double inv_std = 1.0 / std::sqrt(var_sum / d_dim + d_eps);
        for (uint32_t i = 0; i < dim; ++i) {
            const double v = (static_cast<double>(src[i]) - mean) * inv_std *
                             static_cast<double>(loadF32(weight_bytes, i)) +
                             static_cast<double>(loadF32(bias_bytes, i));
            dst[i] = static_cast<float>(v);
        }
    }
}

inline float siluFast(float x) {
    const double xd = static_cast<double>(x);
    const double xc = std::max(-40.0, std::min(40.0, xd));
    return static_cast<float>(xd / (1.0 + std::exp(-xc)));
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

// ---------------------------------------------------------------------------
// v2 Romaji structural analyzer, hash lookup, and NEON / tiled-SDOT kernels
// ---------------------------------------------------------------------------
constexpr const char* kValidRomajiPrefixesV2[] = {
    "sh", "ch", "ts", "th", "dh", "wh", "sy", "ty", "cy", "zy", "jy", "ky", "gy",
    "ny", "hy", "fy", "by", "py", "my", "ry", "dy",
    "k", "s", "t", "n", "h", "m", "y", "r", "w", "g", "z", "j", "d", "b", "p", "f", "c",
};

inline bool isValidRomajiPrefixV2(const char* s, size_t len) {
    for (const char* p : kValidRomajiPrefixesV2) {
        if (std::strlen(p) == len && std::memcmp(s, p, len) == 0) return true;
    }
    return false;
}

void analyzeRomajiV2(
    const char* lower,
    int32_t n,
    float* valid,
    float* mora_start,
    float* mora_end,
    float* impossible_strict,
    float* pending_tail,
    float* continuity,
    float* particle_after
) {
    const size_t sn = static_cast<size_t>(n);
    std::memset(valid, 0, sn * sizeof(float));
    std::memset(mora_start, 0, sn * sizeof(float));
    std::memset(mora_end, 0, sn * sizeof(float));
    std::memset(impossible_strict, 0, sn * sizeof(float));
    std::memset(pending_tail, 0, sn * sizeof(float));
    std::memset(continuity, 0, sn * sizeof(float));
    std::memset(particle_after, 0, sn * sizeof(float));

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
                    for (int32_t k = i; k < i + mlen; ++k) valid[k] = 1.0f;
                }
            }
        }
        if (c >= 'a' && c <= 'z') {
            if (isNonRomajiRareLetter(c)) {
                impossible_strict[i] = 1.0f;
            } else if (c == 'c') {
                if (i + 1 < n && lower[i + 1] != 'h' && lower[i + 1] != 'a' &&
                    lower[i + 1] != 'u' && lower[i + 1] != 'o' && lower[i + 1] != 'c') {
                    impossible_strict[i] = 1.0f;
                }
            } else if (!isVowelAscii(c) && c != 'n' && c != 'y') {
                if (i + 1 < n) {
                    const char nxt = lower[i + 1];
                    if (isStrictConsonantChar(nxt) && !isSokuonPair(c, nxt)) {
                        if (!isRomajiOnset2(c, nxt)) {
                            impossible_strict[i] = 1.0f;
                        } else if (i + 2 < n && !isVowelAscii(lower[i + 2])) {
                            impossible_strict[i] = 1.0f;
                        }
                    } else if (nxt == 'y') {
                        if (!isYCompatConsonant(c) || (i + 2 < n && !isVowelAscii(lower[i + 2]))) {
                            impossible_strict[i] = 1.0f;
                        }
                    }
                }
            } else if (c == 'y') {
                if (i + 1 < n && !isVowelAscii(lower[i + 1])) {
                    impossible_strict[i] = 0.5f;
                }
            }
        } else if (c == '-') {
            if (i == 0 || (!isVowelAscii(lower[i - 1]) && lower[i - 1] != 'n')) {
                impossible_strict[i] = 0.5f;
            }
        } else if (c == '\'') {
            if (i == 0 || lower[i - 1] != 'n') {
                impossible_strict[i] = 0.5f;
            }
        }
        if (i + 1 < n && isParticleStartAt(lower, n, i + 1)) {
            particle_after[i] = 1.0f;
        }
    }

    if (n > 0) {
        for (int32_t plen : {2, 1}) {
            if (n >= plen && isValidRomajiPrefixV2(lower + n - plen, static_cast<size_t>(plen))) {
                if (plen == 1 && lower[n - 1] == 'n') break;
                const int32_t ps = n - plen;
                const bool prev_ok = (ps == 0) || isVowelAscii(lower[ps - 1]) || lower[ps - 1] == 'n' ||
                                     !isAsciiLower(lower[ps - 1]) || (mora_end[ps - 1] > 0.5f);
                if (prev_ok) {
                    for (int32_t k = ps; k < n; ++k) pending_tail[k] = 1.0f;
                    break;
                }
            }
        }
    }

    for (int32_t i = 0; i < n; ++i) {
        const int32_t lo = std::max(0, i - 2);
        const int32_t hi = std::min(n, i + 3);
        float s = 0.0f;
        for (int32_t j = lo; j < hi; ++j) s += valid[j];
        continuity[i] = (hi > lo) ? (s / static_cast<float>(hi - lo)) : 0.0f;
    }
}

inline void addHashRowWeighted(
    const RowQuantHashTableView& tbl,
    int32_t row_id,
    float inv_count,
    bool force_scalar,
    float* __restrict dst
) {
    if (!tbl.isLoaded() || row_id < 0 || static_cast<uint32_t>(row_id) >= tbl.buckets) return;
    const float sc = loadF32(tbl.scales_bytes, static_cast<size_t>(row_id));
    const float mult = sc * inv_count;
    const int8_t* w = tbl.weights + static_cast<size_t>(row_id) * tbl.dim;
#if SMBD_USE_NEON
    if (!force_scalar) {
        const float32x4_t vm = vdupq_n_f32(mult);
        uint32_t j = 0;
        for (; j + 8 <= tbl.dim; j += 8) {
            const int16x8_t q16 = vmovl_s8(vld1_s8(w + j));
            const float32x4_t f0 = vcvtq_f32_s32(vmovl_s16(vget_low_s16(q16)));
            const float32x4_t f1 = vcvtq_f32_s32(vmovl_s16(vget_high_s16(q16)));
            vst1q_f32(dst + j, vaddq_f32(vld1q_f32(dst + j), vmulq_f32(f0, vm)));
            vst1q_f32(dst + j + 4, vaddq_f32(vld1q_f32(dst + j + 4), vmulq_f32(f1, vm)));
        }
        for (; j < tbl.dim; ++j) dst[j] += static_cast<float>(w[j]) * mult;
        return;
    }
#else
    (void)force_scalar;
#endif
    for (uint32_t j = 0; j < tbl.dim; ++j) dst[j] += static_cast<float>(w[j]) * mult;
}

#if SMBD_CAN_RUNTIME_DOTPROD
// 4-row tiled ARM64 SDOT GEMM: loads each weight row once and reuses across 4 sequence tokens.
__attribute__((target("dotprod")))
void matMulInt8DotProdTiled4(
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
    uint32_t t = 0;
    for (; t + 4 <= seq_len; t += 4) {
        const int8_t* x0 = x_q + static_cast<size_t>(t) * in_dim;
        const int8_t* x1 = x0 + in_dim;
        const int8_t* x2 = x1 + in_dim;
        const int8_t* x3 = x2 + in_dim;
        const float xs0 = x_scales[t], xs1 = x_scales[t + 1], xs2 = x_scales[t + 2], xs3 = x_scales[t + 3];
        float* y0 = y + static_cast<size_t>(t) * out_dim;
        float* y1 = y0 + out_dim;
        float* y2 = y1 + out_dim;
        float* y3 = y2 + out_dim;
        for (uint32_t o = 0; o < out_dim; ++o) {
            const int8_t* wr = w_q + static_cast<size_t>(o) * in_dim;
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            uint32_t i = 0;
            for (; i + 16 <= in_dim; i += 16) {
                const int8x16_t wv = vld1q_s8(wr + i);
                a0 = vdotq_s32(a0, vld1q_s8(x0 + i), wv);
                a1 = vdotq_s32(a1, vld1q_s8(x1 + i), wv);
                a2 = vdotq_s32(a2, vld1q_s8(x2 + i), wv);
                a3 = vdotq_s32(a3, vld1q_s8(x3 + i), wv);
            }
            int32_t s0 = vaddvq_s32(a0), s1 = vaddvq_s32(a1), s2 = vaddvq_s32(a2), s3 = vaddvq_s32(a3);
            for (; i < in_dim; ++i) {
                const int32_t wi = static_cast<int32_t>(wr[i]);
                s0 += static_cast<int32_t>(x0[i]) * wi;
                s1 += static_cast<int32_t>(x1[i]) * wi;
                s2 += static_cast<int32_t>(x2[i]) * wi;
                s3 += static_cast<int32_t>(x3[i]) * wi;
            }
            const float ws = loadF32(w_scales_bytes, o);
            const float b = loadF32(bias_bytes, o);
            y0[o] = static_cast<float>(s0) * (xs0 * ws) + b;
            y1[o] = static_cast<float>(s1) * (xs1 * ws) + b;
            y2[o] = static_cast<float>(s2) * (xs2 * ws) + b;
            y3[o] = static_cast<float>(s3) * (xs3 * ws) + b;
        }
    }
    if (t < seq_len) {
        matMulInt8DotProd(seq_len - t, in_dim, out_dim, x_q + static_cast<size_t>(t) * in_dim,
                          x_scales + t, w_q, w_scales_bytes, bias_bytes, y + static_cast<size_t>(t) * out_dim);
    }
}
#endif

void runLayerNormFp32(
    const float* __restrict x,
    float* __restrict out,
    uint32_t seq_len,
    uint32_t dim,
    const uint8_t* weight_bytes,
    const uint8_t* bias_bytes,
    bool force_scalar
) {
    const double d_dim = static_cast<double>(dim);
    const double d_eps = static_cast<double>(kLayerNormEps);
    for (uint32_t t = 0; t < seq_len; ++t) {
        const float* src = x + static_cast<size_t>(t) * dim;
        float* dst = out + static_cast<size_t>(t) * dim;
        double sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) sum += static_cast<double>(src[i]);
        const double mean = sum / d_dim;
        double var_sum = 0.0;
        for (uint32_t i = 0; i < dim; ++i) {
            const double d = static_cast<double>(src[i]) - mean;
            var_sum += d * d;
        }
        const float mean_f = static_cast<float>(mean);
        const float inv_std_f = static_cast<float>(1.0 / std::sqrt(var_sum / d_dim + d_eps));
#if SMBD_USE_NEON
        if (!force_scalar) {
            const float32x4_t vmean = vdupq_n_f32(mean_f);
            const float32x4_t vinv = vdupq_n_f32(inv_std_f);
            uint32_t i = 0;
            for (; i + 4 <= dim; i += 4) {
                const float32x4_t norm = vmulq_f32(vsubq_f32(vld1q_f32(src + i), vmean), vinv);
                vst1q_f32(dst + i, vaddq_f32(vmulq_f32(norm, loadF32x4Unaligned(weight_bytes, i)),
                                             loadF32x4Unaligned(bias_bytes, i)));
            }
            for (; i < dim; ++i) {
                dst[i] = (src[i] - mean_f) * inv_std_f * loadF32(weight_bytes, i) + loadF32(bias_bytes, i);
            }
            continue;
        }
#else
        (void)force_scalar;
#endif
        for (uint32_t i = 0; i < dim; ++i) {
            dst[i] = (src[i] - mean_f) * inv_std_f * loadF32(weight_bytes, i) + loadF32(bias_bytes, i);
        }
    }
}

void runDwConvFp32(
    const float* __restrict x,
    float* __restrict out,
    int32_t seq_len,
    uint32_t dim,
    uint32_t kernel_size,
    int32_t dilation,
    const uint8_t* w_bytes,
    const uint8_t* b_bytes,
    bool force_scalar
) {
    const int32_t half_k = static_cast<int32_t>(kernel_size / 2u);
    for (int32_t t = 0; t < seq_len; ++t) {
        float* dst = out + static_cast<size_t>(t) * dim;
        for (uint32_t c = 0; c < dim; ++c) dst[c] = loadF32(b_bytes, c);
        for (uint32_t k = 0; k < kernel_size; ++k) {
            const int32_t st = t + (static_cast<int32_t>(k) - half_k) * dilation;
            if (st < 0 || st >= seq_len) continue;
            const float* src = x + static_cast<size_t>(st) * dim;
            uint32_t c = 0;
#if SMBD_USE_NEON
            if (!force_scalar) {
                for (; c + 4 <= dim; c += 4) {
                    const float32x4_t wv = {
                        loadF32(w_bytes, static_cast<size_t>(c + 0) * kernel_size + k),
                        loadF32(w_bytes, static_cast<size_t>(c + 1) * kernel_size + k),
                        loadF32(w_bytes, static_cast<size_t>(c + 2) * kernel_size + k),
                        loadF32(w_bytes, static_cast<size_t>(c + 3) * kernel_size + k),
                    };
                    vst1q_f32(dst + c, vaddq_f32(vld1q_f32(dst + c), vmulq_f32(vld1q_f32(src + c), wv)));
                }
            }
#else
            (void)force_scalar;
#endif
            for (; c < dim; ++c) {
                dst[c] += src[c] * loadF32(w_bytes, static_cast<size_t>(c) * kernel_size + k);
            }
        }
    }
}

void runFp32Linear(
    const float* __restrict inp,
    uint32_t rows,
    uint32_t in_dim,
    uint32_t out_dim,
    const uint8_t* w_bytes,
    const uint8_t* b_bytes,
    bool force_scalar,
    float* __restrict out
) {
    for (uint32_t r = 0; r < rows; ++r) {
        const float* xr = inp + static_cast<size_t>(r) * in_dim;
        float* yr = out + static_cast<size_t>(r) * out_dim;
        for (uint32_t o = 0; o < out_dim; ++o) {
            const uint8_t* wr_b = w_bytes + static_cast<size_t>(o) * in_dim * 4u;
            float acc = loadF32(b_bytes, o);
#if SMBD_USE_NEON
            if (!force_scalar) {
                float32x4_t vacc = vdupq_n_f32(0.0f);
                uint32_t i = 0;
                for (; i + 4 <= in_dim; i += 4) {
                    vacc = vaddq_f32(vacc, vmulq_f32(vld1q_f32(xr + i), loadF32x4Unaligned(wr_b, i)));
                }
                acc += vaddvq_f32(vacc);
                for (; i < in_dim; ++i) acc += xr[i] * loadF32(wr_b, i);
                yr[o] = acc;
                continue;
            }
#else
            (void)force_scalar;
#endif
            float a0 = 0.0f, a1 = 0.0f, a2 = 0.0f, a3 = 0.0f;
            uint32_t i = 0;
            for (; i + 4 <= in_dim; i += 4) {
                a0 += xr[i + 0] * loadF32(wr_b, i + 0);
                a1 += xr[i + 1] * loadF32(wr_b, i + 1);
                a2 += xr[i + 2] * loadF32(wr_b, i + 2);
                a3 += xr[i + 3] * loadF32(wr_b, i + 3);
            }
            acc += (a0 + a1) + (a2 + a3);
            for (; i < in_dim; ++i) acc += xr[i] * loadF32(wr_b, i);
            yr[o] = acc;
        }
    }
}

} // namespace

uint32_t computeCrc32(const uint8_t* data, size_t size) {
    return crc32Update(0xFFFFFFFFu, data, size) ^ 0xFFFFFFFFu;
}

// ---------------------------------------------------------------------------
// BoundaryLoudsLexicon
// ---------------------------------------------------------------------------
bool BoundaryLoudsLexicon::attachSection(const uint8_t* data, size_t size) {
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

int32_t BoundaryLoudsLexicon::findChild(int32_t node_id, uint8_t label) const {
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

int32_t BoundaryLoudsLexicon::stepSeq(const uint8_t* seq, size_t len) const {
    if (!loaded_) return -1;
    int32_t nid = 1;
    for (size_t i = 0; i < len; ++i) {
        nid = findChild(nid, seq[i]);
        if (nid < 0) return -1;
    }
    return nid;
}

bool BoundaryLoudsLexicon::lookupMeta(int32_t node_id, uint8_t& out_meta) const {
    if (!loaded_ || node_id < 1 || node_id >= is_word_.size()) return false;
    if (!is_word_.getBit(node_id)) return false;
    const int32_t widx = is_word_.rank1(node_id) - 1;
    if (widx < 0 || widx >= static_cast<int32_t>(num_words_)) return false;
    out_meta = word_meta_[widx];
    return true;
}

int32_t BoundaryLoudsLexicon::exactLookup(const uint8_t* seq, size_t len, uint8_t* out_meta) const {
    const int32_t nid = stepSeq(seq, len);
    if (nid < 1 || nid >= is_word_.size() || !is_word_.getBit(nid)) return -1;
    const int32_t widx = is_word_.rank1(nid) - 1;
    if (widx < 0 || widx >= static_cast<int32_t>(num_words_)) return -1;
    if (out_meta) *out_meta = word_meta_[widx];
    return widx;
}

// ---------------------------------------------------------------------------
// BoundaryCanonicalTable & BoundaryMicroLm
// ---------------------------------------------------------------------------
bool BoundaryCanonicalTable::attachSection(const uint8_t* data, size_t size) {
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

std::string_view BoundaryCanonicalTable::lookupByWordId(int32_t word_id) const {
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

bool BoundaryMicroLm::attachSection(const uint8_t* data, size_t size) {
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

double BoundaryMicroLm::enScoreD(uint8_t c0, uint8_t c1, uint8_t c2) const {
    if (!loaded_) return static_cast<double>(kLmLogpMin);
    const size_t idx = (static_cast<size_t>(c0) * kEnLmAlpha + c1) * kEnLmAlpha + c2;
    return static_cast<double>(kLmLogpMin) +
           (static_cast<double>(en_3gram_[idx]) / 255.0) *
               static_cast<double>(kLmLogpMax - kLmLogpMin);
}

double BoundaryMicroLm::jaScoreD(uint8_t prev_h, uint8_t cur_h) const {
    if (!loaded_) return static_cast<double>(kLmLogpMin);
    const size_t idx = static_cast<size_t>(prev_h) * kJaLmAlpha + cur_h;
    return static_cast<double>(kLmLogpMin) +
           (static_cast<double>(ja_2gram_[idx]) / 255.0) *
               static_cast<double>(kLmLogpMax - kLmLogpMin);
}

float BoundaryMicroLm::enScore(uint8_t c0, uint8_t c1, uint8_t c2) const {
    return static_cast<float>(enScoreD(c0, c1, c2));
}

float BoundaryMicroLm::jaScore(uint8_t prev_h, uint8_t cur_h) const {
    return static_cast<float>(jaScoreD(prev_h, cur_h));
}

// ---------------------------------------------------------------------------
// CanonicalTableV2 (standalone binary search on sorted lowercase ASCII keys)
// ---------------------------------------------------------------------------
bool CanonicalTableV2::attachSection(const uint8_t* data, size_t size) {
    count_ = 0;
    key_offs_bytes_ = nullptr;
    val_offs_bytes_ = nullptr;
    key_blob_ = nullptr;
    key_blob_size_ = 0;
    val_blob_ = nullptr;
    val_blob_size_ = 0;
    if (!data || size < 4) return false;
    const uint32_t cnt = loadU32(data, 0);
    const size_t hdr = 4 + static_cast<size_t>(cnt + 1) * 8;
    if (hdr > size) return false;
    const uint8_t* koffs = data + 4;
    const uint8_t* voffs = data + 4 + static_cast<size_t>(cnt + 1) * 4;
    const uint32_t ktot = loadU32(koffs, cnt);
    const uint32_t vtot = loadU32(voffs, cnt);
    if (hdr + ktot + vtot > size) return false;
    count_ = cnt;
    key_offs_bytes_ = koffs;
    val_offs_bytes_ = voffs;
    key_blob_ = reinterpret_cast<const char*>(data + hdr);
    key_blob_size_ = ktot;
    val_blob_ = reinterpret_cast<const char*>(data + hdr + ktot);
    val_blob_size_ = vtot;
    return true;
}

std::string_view CanonicalTableV2::lookup(std::string_view lower_word) const {
    if (count_ == 0 || lower_word.empty() || lower_word.size() > 64) return {};
    char buf[64];
    for (size_t i = 0; i < lower_word.size(); ++i) buf[i] = toLowerAscii(lower_word[i]);
    const std::string_view target(buf, lower_word.size());
    int32_t lo = 0;
    int32_t hi = static_cast<int32_t>(count_) - 1;
    while (lo <= hi) {
        const int32_t mid = (lo + hi) >> 1;
        const uint32_t ks = loadU32(key_offs_bytes_, static_cast<size_t>(mid));
        const uint32_t ke = loadU32(key_offs_bytes_, static_cast<size_t>(mid + 1));
        if (ke < ks || ke > key_blob_size_) return {};
        const std::string_view key(key_blob_ + ks, ke - ks);
        const int cmp = key.compare(target);
        if (cmp == 0) {
            const uint32_t vs = loadU32(val_offs_bytes_, static_cast<size_t>(mid));
            const uint32_t ve = loadU32(val_offs_bytes_, static_cast<size_t>(mid + 1));
            if (ve >= vs && ve <= val_blob_size_) {
                return std::string_view(val_blob_ + vs, ve - vs);
            }
            return {};
        }
        if (cmp < 0) lo = mid + 1;
        else hi = mid - 1;
    }
    return {};
}

// ---------------------------------------------------------------------------
// MicroLmV2View (EN 4-gram [27^4] + JA 2-gram [88^2] + sorted JA 3-gram)
// ---------------------------------------------------------------------------
bool MicroLmV2View::attachSection(const uint8_t* data, size_t size) {
    loaded_ = false;
    num_ja_3gram_ = 0;
    if (!data || size < 16 + kEn4GramSizeV2 + kJa2GramSizeV2) return false;
    if (loadU32(data, 0) != kEnLmAlphaV2 || loadU32(data, 1) != kJaLmAlpha) return false;
    const uint32_t n3 = loadU32(data, 2);
    if (n3 > kJa3GramMaxEntriesV2) return false;
    size_t pos = 16;
    en_4gram_ = data + pos;
    pos += kEn4GramSizeV2;
    ja_2gram_ = data + pos;
    pos += kJa2GramSizeV2;
    if (pos & 3u) pos += 4u - (pos & 3u);
    if (pos + static_cast<size_t>(n3) * 5u > size) return false;
    num_ja_3gram_ = n3;
    ja_3gram_keys_bytes_ = data + pos;
    ja_3gram_vals_ = data + pos + static_cast<size_t>(n3) * 4u;
    loaded_ = true;
    return true;
}

double MicroLmV2View::enScoreD(uint8_t c0, uint8_t c1, uint8_t c2, uint8_t c3) const {
    if (!loaded_) return static_cast<double>(kLmLogpMinV2);
    const size_t idx = (((static_cast<size_t>(c0) * kEnLmAlphaV2 + c1) * kEnLmAlphaV2) + c2) * kEnLmAlphaV2 + c3;
    return dequantLogpV2(en_4gram_[idx]);
}

double MicroLmV2View::jaScoreD(uint8_t h0, uint8_t h1, uint8_t h2) const {
    if (!loaded_) return static_cast<double>(kLmLogpMinV2);
    if (num_ja_3gram_ > 0) {
        const uint32_t target = packJaTrigramKey(h0, h1, h2);
        int32_t lo = 0;
        int32_t hi = static_cast<int32_t>(num_ja_3gram_) - 1;
        while (lo <= hi) {
            const int32_t mid = (lo + hi) >> 1;
            const uint32_t k = loadU32(ja_3gram_keys_bytes_, static_cast<size_t>(mid));
            if (k == target) return dequantLogpV2(ja_3gram_vals_[mid]);
            if (k < target) lo = mid + 1;
            else hi = mid - 1;
        }
    }
    return dequantLogpV2(ja_2gram_[static_cast<size_t>(h1) * kJaLmAlpha + h2]);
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
    const BoundaryLoudsLexicon* en_lex,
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
                                    if (en_lex->lookupMeta(nid, meta) &&
                                        (meta & kEnMetaJaLoan) == 0 &&
                                        ((meta & kEnMetaFreqMask) >= 9u || (meta & kEnMetaTech) != 0)) {
                                        // Require valid outer word/mora boundaries so obscure boundary-straddling
                                        // entries cannot falsely block adjacent HARD rules (e.g. `sumiregit` / `regit`).
                                        const bool outer_left_ok =
                                            (ws == 0 || isSeparatorChar(lower_buf[ws - 1]) ||
                                             isVowelAscii(lower_buf[ws - 1]) || lower_buf[ws - 1] == 'n' ||
                                             (isAsciiUpper(raw_ascii[static_cast<size_t>(ws)]) &&
                                              isAsciiLower(raw_ascii[static_cast<size_t>(ws - 1)])));
                                        int32_t mlen_dummy = 0;
                                        const bool outer_right_ok =
                                            (we == eff_n || isSeparatorChar(lower_buf[we]) ||
                                             (isAsciiUpper(raw_ascii[static_cast<size_t>(we)]) &&
                                              isAsciiLower(raw_ascii[static_cast<size_t>(we - 1)])) ||
                                             isParticleStartAt(lower_buf, eff_n, we) ||
                                             isMoraAt(lower_buf, static_cast<size_t>(eff_n), static_cast<size_t>(we), mlen_dummy));
                                        if (outer_left_ok && outer_right_ok) {
                                            // Strictly larger known EN word contains [s, e) -> reject partial match!
                                            accept = false;
                                            break;
                                        }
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

void ScratchArena::reserveForV2(
    int32_t max_raw_len,
    uint32_t d_model,
    uint32_t raw_in_dim,
    uint32_t num_heads,
    uint32_t d_span
) {
    const int32_t max_w = std::min(max_raw_len, kMaxWindowLenV2);
    const size_t max_seq = static_cast<size_t>(1 + kMaxCtxLen + 1 + max_w);
    const size_t r_sz = static_cast<size_t>(std::max(1, max_raw_len));
    const size_t w_sz = static_cast<size_t>(std::max(1, max_w));
    const size_t s_d = max_seq * d_model;
    const size_t s_2d = s_d * 2;
    const size_t s_3d = s_d * 3;
    const size_t s_in = max_seq * raw_in_dim;
    const size_t max_q = std::max(s_in, s_2d);
    const size_t span_cells = w_sz * w_sz * kNumClassesV2;
    const size_t gap_cells = (w_sz > 1 ? (w_sz - 1) : 1) * kNumClassesV2 * kNumClassesV2;

    if (token_ids.size() < max_seq) token_ids.resize(max_seq);
    if (features.size() < max_seq * kNumFeaturesV2) features.resize(max_seq * kNumFeaturesV2);
    if (x.size() < max_q) x.resize(max_q);
    if (h.size() < s_d) h.resize(s_d);
    if (conv_out.size() < s_d) conv_out.resize(s_d);
    if (pw1_out.size() < s_2d) pw1_out.resize(s_2d);
    if (glu_out.size() < s_d) glu_out.resize(s_d);
    if (pw2_out.size() < s_d) pw2_out.resize(s_d);
    if (x_q.size() < max_q) x_q.resize(max_q);
    if (x_scales.size() < max_seq) x_scales.resize(max_seq);

    if (rom_valid.size() < max_seq) rom_valid.resize(max_seq);
    if (rom_mora_start.size() < max_seq) rom_mora_start.resize(max_seq);
    if (rom_mora_end.size() < max_seq) rom_mora_end.resize(max_seq);
    if (rom_impossible.size() < max_seq) rom_impossible.resize(max_seq);
    if (rom_pending_tail.size() < max_seq) rom_pending_tail.resize(max_seq);
    if (rom_continuity.size() < max_seq) rom_continuity.resize(max_seq);
    if (rom_particle_after.size() < max_seq) rom_particle_after.resize(max_seq);
    if (lm_ids.size() < max_seq) lm_ids.resize(max_seq);

    if (ng_left_ids.size() < max_seq * 4) ng_left_ids.resize(max_seq * 4);
    if (ng_center_ids.size() < max_seq * 4) ng_center_ids.resize(max_seq * 4);
    if (ng_right_ids.size() < max_seq * 4) ng_right_ids.resize(max_seq * 4);
    if (ng_mask.size() < max_seq) ng_mask.resize(max_seq);
    if (ctx1_ids.size() < max_seq) ctx1_ids.resize(max_seq);
    if (ctx2_ids.size() < max_seq) ctx2_ids.resize(max_seq);
    if (ctx_mask.size() < max_seq) ctx_mask.resize(max_seq);

    if (qkv_out.size() < s_3d) qkv_out.resize(s_3d);
    const size_t attn_sz = static_cast<size_t>(std::max<uint32_t>(1, num_heads)) * max_seq * max_seq;
    if (attn_scores.size() < attn_sz) attn_scores.resize(attn_sz);
    if (attn_ctx.size() < s_d) attn_ctx.resize(s_d);

    if (sm_hs.size() < w_sz * d_span) sm_hs.resize(w_sz * d_span);
    if (sm_he.size() < w_sz * d_span) sm_he.resize(w_sz * d_span);
    if (sm_hu.size() < w_sz * d_span) sm_hu.resize(w_sz * d_span);
    if (sm_emit.size() < w_sz * kNumClassesV2) sm_emit.resize(w_sz * kNumClassesV2);
    if (sm_pref.size() < (std::max(w_sz, r_sz) + 1) * kNumClassesV2) sm_pref.resize((std::max(w_sz, r_sz) + 1) * kNumClassesV2);
    if (sm_gl.size() < w_sz * d_span) sm_gl.resize(w_sz * d_span);
    if (sm_gr.size() < w_sz * d_span) sm_gr.resize(w_sz * d_span);
    if (sm_gcat.size() < w_sz * (3 * d_span)) sm_gcat.resize(w_sz * (3 * d_span));
    const size_t full_span_cells = r_sz * r_sz * kNumClassesV2;
    const size_t full_gap_cells = (r_sz > 1 ? (r_sz - 1) : 1) * kNumClassesV2 * kNumClassesV2;
    if (sm_s_span.size() < full_span_cells) sm_s_span.resize(full_span_cells);
    if (sm_t_gap.size() < full_gap_cells) sm_t_gap.resize(full_gap_cells);
    if (sm_dp.size() < r_sz * kNumClassesV2) sm_dp.resize(r_sz * kNumClassesV2);
    if (sm_back_s.size() < r_sz * kNumClassesV2) sm_back_s.resize(r_sz * kNumClassesV2);
    if (sm_back_pc.size() < r_sz * kNumClassesV2) sm_back_pc.resize(r_sz * kNumClassesV2);
    if (sm_back_rule.size() < r_sz * kNumClassesV2) sm_back_rule.resize(r_sz * kNumClassesV2);
    if (sm_alpha.size() < w_sz * kNumClassesV2) sm_alpha.resize(w_sz * kNumClassesV2);
    if (sm_prev_score.size() < w_sz * kNumClassesV2) sm_prev_score.resize(w_sz * kNumClassesV2);
    if (sm_beta.size() < w_sz * kNumClassesV2) sm_beta.resize(w_sz * kNumClassesV2);
    if (sm_end_val.size() < w_sz * kNumClassesV2) sm_end_val.resize(w_sz * kNumClassesV2);
    if (sm_start_mass.size() < w_sz * kNumClassesV2) sm_start_mass.resize(w_sz * kNumClassesV2);
    if (sm_end_mass.size() < w_sz * kNumClassesV2) sm_end_mass.resize(w_sz * kNumClassesV2);
    if (sm_win_s_span.size() < span_cells) sm_win_s_span.resize(span_cells);
    if (sm_win_t_gap.size() < gap_cells) sm_win_t_gap.resize(gap_cells);
    if (full_char_probs.size() < r_sz * kNumClassesV2) full_char_probs.resize(r_sz * kNumClassesV2);
    if (full_bnd_probs.size() < r_sz) full_bnd_probs.resize(r_sz);
    if (win_char_probs.size() < w_sz * kNumClassesV2) win_char_probs.resize(w_sz * kNumClassesV2);
    if (win_bnd_probs.size() < w_sz) win_bnd_probs.resize(w_sz);

    rule_matches.reserve(64);
    hard_cands.reserve(64);
    hard_spans.reserve(32);
    soft_spans.reserve(64);
    locked_spans.reserve(32);
    if (hard_covered.size() < r_sz) hard_covered.resize(r_sz);
    if (soft_by_end.size() < r_sz) soft_by_end.resize(r_sz);
    if (hard_by_end.size() < r_sz) hard_by_end.resize(r_sz);
}

// ---------------------------------------------------------------------------
// RomajiEnglishBoundaryEngine
// ---------------------------------------------------------------------------
bool RomajiEnglishBoundaryEngine::parseTcnSection(const uint8_t* data, size_t size) {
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

RomajiEnglishBoundaryEngine::~RomajiEnglishBoundaryEngine() {
    releaseStorage();
}

void RomajiEnglishBoundaryEngine::releaseStorage() {
    if (mapped_base_ != nullptr && mapped_size_ > 0) {
        munmap(mapped_base_, mapped_size_);
    }
    mapped_base_ = nullptr;
    mapped_size_ = 0;
    owned_blob_.clear();
    loaded_ = false;
    model_version_ = 0;
    rule_only_ = false;
    has_lexicon_ = false;
    d_model_ = 0;
    num_layers_ = 0;
    layers_.clear();
    char_emb_bytes_ = nullptr;
    ng_left_ = {};
    ng_center_ = {};
    ng_right_ = {};
    ctx1_ = {};
    ctx2_ = {};
    sm_ = {};
    en_lex_ = BoundaryLoudsLexicon{};
    ja_lex_ = BoundaryLoudsLexicon{};
    micro_lm_ = BoundaryMicroLm{};
    micro_lm_v2_ = MicroLmV2View{};
    canonical_ = BoundaryCanonicalTable{};
    canonical_v2_ = CanonicalTableV2{};
}

bool RomajiEnglishBoundaryEngine::loadFromFile(const char* path) {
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

bool RomajiEnglishBoundaryEngine::loadFromFileMapped(const char* path) {
    if (!path) return false;
    const int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return false;
    }
    const bool ok = loadFromFd(fd, 0, static_cast<int64_t>(st.st_size));
    close(fd);
    return ok;
}

bool RomajiEnglishBoundaryEngine::loadFromFd(int fd, int64_t offset, int64_t length) {
    releaseStorage();
    if (fd < 0 || offset < 0 || length <= 0) return false;
    const long page_sz_l = sysconf(_SC_PAGESIZE);
    const size_t page_sz = (page_sz_l > 0) ? static_cast<size_t>(page_sz_l) : 4096u;
    const size_t u_off = static_cast<size_t>(offset);
    const size_t u_len = static_cast<size_t>(length);
    const size_t aligned_off = u_off & ~(page_sz - 1u);
    const size_t delta = u_off - aligned_off;
    const size_t map_len = u_len + delta;
    void* base = mmap(nullptr, map_len, PROT_READ, MAP_PRIVATE, fd, static_cast<off_t>(aligned_off));
    if (base == MAP_FAILED) return false;
    const uint8_t* ptr = static_cast<const uint8_t*>(base) + delta;
    if ((reinterpret_cast<uintptr_t>(ptr) & 7u) != 0) {
        owned_blob_.assign(ptr, ptr + u_len);
        munmap(base, map_len);
        if (!parseLoadedBlob(owned_blob_.data(), owned_blob_.size())) {
            releaseStorage();
            return false;
        }
        return true;
    }
    mapped_base_ = base;
    mapped_size_ = map_len;
    if (!parseLoadedBlob(ptr, u_len)) {
        releaseStorage();
        return false;
    }
    return true;
}

bool RomajiEnglishBoundaryEngine::loadFromMemory(const uint8_t* data, size_t size) {
    releaseStorage();
    if (!data || size < kDataStartOffset) return false;
    owned_blob_.assign(data, data + size);
    if (!parseLoadedBlob(owned_blob_.data(), owned_blob_.size())) {
        releaseStorage();
        return false;
    }
    return true;
}

bool RomajiEnglishBoundaryEngine::parseLoadedBlob(const uint8_t* base, size_t size) {
    if (!base || size < kDataStartOffset) return false;
    if (loadU32(base, 0) != kSmbdMagicLe) return false;
    const uint32_t ver = loadU32(base, 1);
    const uint32_t flags = loadU32(base, 2);
    const uint32_t stored_crc = loadU32(base, 3);
    const uint32_t total_size = loadU32(base, 4);
    if (total_size != size) return false;
    if (computeCrc32(base + 16, size - 16) != stored_crc) return false;

    if (ver == kSmbdVersion) {
        return parseV1Blob(base, size, flags);
    }
    if (ver == kSmbdVersionV2) {
        return parseV2Blob(base, size, flags);
    }
    return false;
}

bool RomajiEnglishBoundaryEngine::parseV1Blob(const uint8_t* base, size_t size, uint32_t flags) {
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

    model_version_ = kSmbdVersion;
    loaded_ = true;
    return true;
}

bool RomajiEnglishBoundaryEngine::parseV2NgramHashSection(const uint8_t* data, size_t size) {
    if (!data || size < 32) return false;
    if (loadU32(data, 0) != 3u) return false;
    const uint32_t lb = loadU32(data, 1), ld = loadU32(data, 2);
    const uint32_t cb = loadU32(data, 3), cd = loadU32(data, 4);
    const uint32_t rb = loadU32(data, 5), rd = loadU32(data, 6);
    size_t pos = 32;
    auto readTbl = [&](RowQuantHashTableView& t, uint32_t buckets, uint32_t dim) -> bool {
        if (buckets == 0 || (buckets & (buckets - 1u)) != 0 || dim == 0) return false;
        const size_t sc_b = static_cast<size_t>(buckets) * 4u;
        const size_t w_b = static_cast<size_t>(buckets) * dim;
        if (pos + sc_b + w_b > size) return false;
        t.buckets = buckets;
        t.dim = dim;
        t.scales_bytes = data + pos;
        pos += sc_b;
        t.weights = reinterpret_cast<const int8_t*>(data + pos);
        pos += w_b;
        if (pos & 7u) pos += 8u - (pos & 7u);
        return true;
    };
    return readTbl(ng_left_, lb, ld) && readTbl(ng_center_, cb, cd) && readTbl(ng_right_, rb, rd);
}

bool RomajiEnglishBoundaryEngine::parseV2CtxHashSection(const uint8_t* data, size_t size) {
    if (!data || size < 32) return false;
    if (loadU32(data, 0) != 2u) return false;
    const uint32_t b1 = loadU32(data, 1), d1 = loadU32(data, 2);
    const uint32_t b2 = loadU32(data, 3), d2 = loadU32(data, 4);
    if (d1 != d2) return false;
    size_t pos = 32;
    auto readTbl = [&](RowQuantHashTableView& t, uint32_t buckets, uint32_t dim) -> bool {
        if (buckets == 0 || (buckets & (buckets - 1u)) != 0 || dim == 0) return false;
        const size_t sc_b = static_cast<size_t>(buckets) * 4u;
        const size_t w_b = static_cast<size_t>(buckets) * dim;
        if (pos + sc_b + w_b > size) return false;
        t.buckets = buckets;
        t.dim = dim;
        t.scales_bytes = data + pos;
        pos += sc_b;
        t.weights = reinterpret_cast<const int8_t*>(data + pos);
        pos += w_b;
        if (pos & 7u) pos += 8u - (pos & 7u);
        return true;
    };
    return readTbl(ctx1_, b1, d1) && readTbl(ctx2_, b2, d2);
}

bool RomajiEnglishBoundaryEngine::parseV2ConformerSection(const uint8_t* data, size_t size) {
    if (!data || size < 48) return false;
    const uint32_t vocab_size = loadU32(data, 0);
    const uint32_t d_emb = loadU32(data, 1);
    const uint32_t num_feats = loadU32(data, 2);
    const uint32_t d_model = loadU32(data, 3);
    const uint32_t num_layers = loadU32(data, 4);
    const uint32_t kernel_size = loadU32(data, 5);
    const uint32_t num_heads = loadU32(data, 6);
    const uint32_t max_rel_pos = loadU32(data, 7);
    const uint32_t ng_ld = loadU32(data, 8);
    const uint32_t ng_cd = loadU32(data, 9);
    const uint32_t ng_rd = loadU32(data, 10);
    const uint32_t ctx_d = loadU32(data, 11);
    if (vocab_size != kVocabSize || d_emb != kDEmb || num_feats != kNumFeaturesV2) return false;
    if (d_model == 0 || num_layers == 0 || (kernel_size & 1u) == 0u || num_heads == 0 || (d_model % num_heads) != 0) return false;
    if (ng_ld != ng_left_.dim || ng_cd != ng_center_.dim || ng_rd != ng_right_.dim || ctx_d != ctx1_.dim) return false;

    size_t pos = 48;
    if (pos + static_cast<size_t>(num_layers + 1) * 4u > size) return false;
    layers_.clear();
    layers_.resize(num_layers);
    for (uint32_t l = 0; l < num_layers; ++l) layers_[l].dilation = loadU32(data + pos, l);
    pos += static_cast<size_t>(num_layers) * 4u;
    const uint32_t attn_mask = loadU32(data + pos, 0);
    pos += 4u;

    auto readBytes = [&](size_t bytes) -> const uint8_t* {
        if (pos + bytes > size) return nullptr;
        const uint8_t* p = data + pos;
        pos += bytes;
        return p;
    };
    auto readLn = [&](LayerNormView& ln, uint32_t dim) -> bool {
        ln.weight_bytes = readBytes(static_cast<size_t>(dim) * 4u);
        ln.bias_bytes = readBytes(static_cast<size_t>(dim) * 4u);
        return ln.weight_bytes && ln.bias_bytes;
    };
    auto readQlin = [&](QuantLinearView& ql, uint32_t exp_in, uint32_t exp_out) -> bool {
        const uint8_t* hdr = readBytes(8u);
        if (!hdr) return false;
        ql.in_features = loadU32(hdr, 0);
        ql.out_features = loadU32(hdr, 1);
        if (ql.in_features != exp_in || ql.out_features != exp_out) return false;
        ql.scales_bytes = readBytes(static_cast<size_t>(exp_out) * 4u);
        ql.bias_bytes = readBytes(static_cast<size_t>(exp_out) * 4u);
        ql.weights = reinterpret_cast<const int8_t*>(readBytes(static_cast<size_t>(exp_out) * exp_in));
        if (!ql.scales_bytes || !ql.bias_bytes || !ql.weights) return false;
        if (pos & 3u) {
            const size_t pad = 4u - (pos & 3u);
            if (!readBytes(pad)) return false;
        }
        return true;
    };

    const uint32_t raw_in_dim = d_emb + ng_ld + ng_cd + ng_rd + ctx_d + num_feats;
    char_emb_bytes_ = readBytes(static_cast<size_t>(vocab_size) * d_emb * 4u);
    if (!char_emb_bytes_) return false;
    if (!readQlin(input_proj_, raw_in_dim, d_model)) return false;

    for (uint32_t l = 0; l < num_layers; ++l) {
        auto& lv = layers_[l];
        if (!readLn(lv.norm1, d_model)) return false;
        lv.dw_weight_bytes = readBytes(static_cast<size_t>(d_model) * kernel_size * 4u);
        lv.dw_bias_bytes = readBytes(static_cast<size_t>(d_model) * 4u);
        if (!lv.dw_weight_bytes || !lv.dw_bias_bytes) return false;
        if (!readLn(lv.norm2, d_model)) return false;
        if (!readQlin(lv.pw1, d_model, 2u * d_model)) return false;
        if (!readQlin(lv.pw2, d_model, d_model)) return false;
        if ((attn_mask >> l) & 1u) {
            lv.has_attn = true;
            if (!readLn(lv.attn_norm, d_model)) return false;
            if (!readQlin(lv.qkv, d_model, 3u * d_model)) return false;
            if (!readQlin(lv.out_proj, d_model, d_model)) return false;
            lv.rel_bias_bytes = readBytes(static_cast<size_t>(num_heads) * (2u * max_rel_pos + 1u) * 4u);
            if (!lv.rel_bias_bytes) return false;
        }
    }
    if (!readLn(final_norm_, d_model)) return false;

    d_model_ = d_model;
    num_layers_ = num_layers;
    kernel_size_ = kernel_size;
    num_heads_ = num_heads;
    max_rel_pos_ = max_rel_pos;
    raw_in_dim_v2_ = raw_in_dim;
    return true;
}

bool RomajiEnglishBoundaryEngine::parseV2SemiMarkovSection(const uint8_t* data, size_t size) {
    if (!data || size < 16) return false;
    sm_.d_model = loadU32(data, 0);
    sm_.d_span = loadU32(data, 1);
    sm_.num_classes = loadU32(data, 2);
    sm_.max_len_bucket = loadU32(data, 3);
    if (sm_.d_model != d_model_ || sm_.d_span == 0 || sm_.num_classes != kNumClassesV2) return false;
    size_t pos = 16;
    auto readF = [&](size_t cnt) -> const uint8_t* {
        const size_t bytes = cnt * 4u;
        if (pos + bytes > size) return nullptr;
        const uint8_t* p = data + pos;
        pos += bytes;
        return p;
    };
    const size_t dm = sm_.d_model, ds = sm_.d_span, nc = sm_.num_classes;
    sm_.start_proj_w = readF(ds * dm); sm_.start_proj_b = readF(ds);
    sm_.end_proj_w = readF(ds * dm); sm_.end_proj_b = readF(ds);
    sm_.U = readF(nc * ds * ds);
    sm_.v_s = readF(nc * ds);
    sm_.v_e = readF(nc * ds);
    sm_.emit_proj_w = readF(nc * dm); sm_.emit_proj_b = readF(nc);
    sm_.gap_left_w = readF(ds * dm); sm_.gap_left_b = readF(ds);
    sm_.gap_right_w = readF(ds * dm); sm_.gap_right_b = readF(ds);
    sm_.gap_mlp_w = readF(nc * nc * (3 * ds)); sm_.gap_mlp_b = readF(nc * nc);
    sm_.static_trans = readF(nc * nc);
    sm_.start_bias = readF(nc);
    sm_.end_bias = readF(nc);
    sm_.phi_len = readF(nc * (sm_.max_len_bucket + 1));
    if (!sm_.phi_len) return false;
    for (uint32_t c = 0; c < kNumClassesV2; ++c) {
        sm_.sb[c] = loadF32(sm_.start_bias, c);
        sm_.eb[c] = loadF32(sm_.end_bias, c);
    }
    return true;
}

bool RomajiEnglishBoundaryEngine::parseV2AuxLoudsSection(const uint8_t* data, size_t size) {
    if (!data || size == 0) return true;
    if (size < 16) return false;
    const uint32_t en_sz = loadU32(data, 0), ja_sz = loadU32(data, 1);
    const uint32_t en_psz = loadU32(data, 2), ja_psz = loadU32(data, 3);
    size_t pos = 16;
    if (pos + en_psz + ja_psz > size) return false;
    if (en_sz > 0 && !en_lex_.attachSection(data + pos, en_sz)) return false;
    pos += en_psz;
    if (ja_sz > 0 && !ja_lex_.attachSection(data + pos, ja_sz)) return false;
    return true;
}

bool RomajiEnglishBoundaryEngine::parseV2Blob(const uint8_t* base, size_t size, uint32_t flags) {
    if (size < kDataStartOffsetV2) return false;
    const uint32_t num_sec = loadU32(base, 5);
    if (num_sec != kNumSectionsV2) return false;
    struct SecSpan { const uint8_t* ptr; size_t sz; };
    SecSpan secs[kNumSectionsV2];
    for (uint32_t i = 0; i < kNumSectionsV2; ++i) {
        const uint8_t* entry = base + kHeaderSize + static_cast<size_t>(i) * kSectionEntrySize;
        const uint32_t off = loadU32(entry, 0);
        const uint32_t sz = loadU32(entry, 1);
        const uint32_t sec_crc = loadU32(entry, 2);
        if (static_cast<size_t>(off) + sz > size) return false;
        if (computeCrc32(base + off, sz) != sec_crc) return false;
        secs[i] = {base + off, sz};
    }

    max_window_len_ = loadU32(base, 8);
    if (max_window_len_ == 0 || max_window_len_ > kMaxWindowLenV2) max_window_len_ = kMaxWindowLenV2;
    temperature_ = loadF32(base, 11);
    if (!(temperature_ > 0.05f && std::isfinite(temperature_))) temperature_ = 1.0f;
    hysteresis_margin_ = loadF32(base, 12);
    smart_space_margin_ = loadF32(base, 13);

    has_lexicon_ = (flags & kModelFlagHasLexicon) != 0;
    rule_only_ = false;

    if (!parseV2NgramHashSection(secs[kSecV2NgramHash].ptr, secs[kSecV2NgramHash].sz)) return false;
    if (!parseV2CtxHashSection(secs[kSecV2CtxHash].ptr, secs[kSecV2CtxHash].sz)) return false;
    if (!parseV2ConformerSection(secs[kSecV2Conformer].ptr, secs[kSecV2Conformer].sz)) return false;
    if (!parseV2SemiMarkovSection(secs[kSecV2SemiMarkov].ptr, secs[kSecV2SemiMarkov].sz)) return false;
    if (!micro_lm_v2_.attachSection(secs[kSecV2MicroLm].ptr, secs[kSecV2MicroLm].sz)) return false;
    if (secs[kSecV2Canonical].sz > 0) {
        if (!canonical_v2_.attachSection(secs[kSecV2Canonical].ptr, secs[kSecV2Canonical].sz)) return false;
    }
    if (has_lexicon_) {
        if (!parseV2AuxLoudsSection(secs[kSecV2AuxLouds].ptr, secs[kSecV2AuxLouds].sz)) return false;
    }
    model_version_ = kSmbdVersionV2;
    loaded_ = true;
    return true;
}

void RomajiEnglishBoundaryEngine::setDynamicRules(const std::vector<DynamicRuleEntry>& entries) {
    auto next = DynamicRuleAutomaton::build(entries);
    std::lock_guard<std::mutex> lk(rules_mutex_);
    rules_snapshot_ = std::move(next);
}

size_t RomajiEnglishBoundaryEngine::dynamicRuleCount() const {
    std::lock_guard<std::mutex> lk(rules_mutex_);
    return rules_snapshot_ ? rules_snapshot_->ruleCount() : 0u;
}

std::string_view RomajiEnglishBoundaryEngine::canonicalForEnWord(std::string_view lower_word) const {
    if (model_version_ == kSmbdVersionV2) {
        return canonical_v2_.lookup(lower_word);
    }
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

void RomajiEnglishBoundaryEngine::computeRuleOnlyEmissions(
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

bool RomajiEnglishBoundaryEngine::runTcnWindow(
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
                double acc = static_cast<double>(loadF32(lv.dw_bias_bytes, c));
                const size_t wbase = static_cast<size_t>(c) * kernel_size_;
                for (uint32_t k = 0; k < kernel_size_; ++k) {
                    const int32_t src_t = t + (static_cast<int32_t>(k) - half_k) * dil;
                    if (src_t >= 0 && src_t < seq_len) {
                        acc += static_cast<double>(arena.x[static_cast<size_t>(src_t) * d + c]) *
                               static_cast<double>(loadF32(lv.dw_weight_bytes, wbase + k));
                    }
                }
                dst[c] = static_cast<float>(acc);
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
            double acc = static_cast<double>(loadF32(head_bias_bytes_, k));
            const size_t wbase = static_cast<size_t>(k) * d;
            for (uint32_t c = 0; c < d; ++c) {
                acc += static_cast<double>(xr[c]) * static_cast<double>(loadF32(head_weight_bytes_, wbase + c));
            }
            er[k] = static_cast<float>(acc);
        }
    }
    return true;
}

void RomajiEnglishBoundaryEngine::fillWindowFeatures(
    std::string_view w_ctx,
    std::string_view w_raw,
    int32_t raw_offset_in_full,
    const SegmentOptions& opts,
    ScratchArena& arena,
    int32_t& out_cur_offset,
    int32_t& out_seq_len
) const {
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
                    const double freq = static_cast<double>(meta & kEnMetaFreqMask) / 15.0;
                    const double len_w = std::min(1.0, 0.35 + 0.13 * static_cast<double>(e - s));
                    const float weighted = static_cast<float>(freq * len_w);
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
                        const double freq = static_cast<double>(meta & 0x0Fu) / 15.0;
                        const double len_w = std::min(1.0, 0.30 + 0.10 * static_cast<double>(i - s));
                        const float weighted = static_cast<float>(freq * len_w);
                        for (int32_t k = s; k < i; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeatures;
                            if (weighted > fc[18]) fc[18] = weighted;
                        }
                    }
                }
            }
        }

        // Micro-LM features [20, 21] (computed in double to match Python features.py bit-for-bit)
        if (micro_lm_.isLoaded()) {
            for (int32_t i = 0; i < wn; ++i) {
                arena.lm_ids[i] = enLmCharId(lower[i]);
            }
            for (int32_t i = 0; i < wn; ++i) {
                const uint8_t c0 = (i >= 2) ? arena.lm_ids[i - 2] : 0u;
                const uint8_t c1 = (i >= 1) ? arena.lm_ids[i - 1] : 0u;
                const uint8_t c2 = arena.lm_ids[i];
                const double lp = micro_lm_.enScoreD(c0, c1, c2);
                arena.features[static_cast<size_t>(cur_off + i) * kNumFeatures + 20] =
                    static_cast<float>((lp + 10.0) * 0.1);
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
                    double avg_lp = 0.0;
                    for (int32_t m = 0; m < em_len; ++m) {
                        avg_lp += micro_lm_.jaScoreD(prev_h, em_ids[m]);
                        prev_h = em_ids[m];
                    }
                    avg_lp /= static_cast<double>(em_len);
                    const float norm = static_cast<float>(std::max(0.0, std::min(1.0, (avg_lp + 10.0) * 0.1)));
                    for (int32_t k = p; k < p + step; ++k) {
                        arena.features[static_cast<size_t>(cur_off + k) * kNumFeatures + 21] = norm;
                    }
                    p += step;
                }
                i = j;
            }
        }
    }
}

bool RomajiEnglishBoundaryEngine::computeRawEmissions(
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

    const int32_t max_w = static_cast<int32_t>(max_window_len_);
    if (raw_len <= max_w) {
        int32_t cur_off = 0;
        int32_t seq_len = 0;
        fillWindowFeatures(left_ctx_utf8, raw_ascii, 0, opts, arena, cur_off, seq_len);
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
        fillWindowFeatures(w_ctx, w_raw, pos, opts, arena, cur_off, seq_len);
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

void RomajiEnglishBoundaryEngine::decodeSemiMarkovViterbi(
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

bool RomajiEnglishBoundaryEngine::segment(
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
    out_result.boundary_probs.clear();
    out_result.char_lang_probs.clear();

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

    // Take lock-free immutable snapshot of dynamic rules (~10 ns mutex copy of shared_ptr)
    std::shared_ptr<const DynamicRuleAutomaton> rules_snap;
    {
        std::lock_guard<std::mutex> lk(rules_mutex_);
        rules_snap = rules_snapshot_;
    }

    if (model_version_ == kSmbdVersionV2) {
        return segmentV2(left_ctx_utf8, raw_ascii, rules_snap.get(), opts, arena, out_result);
    }

    arena.reserveFor(n, d_model_);

    // 1. Compute emissions into arena.full_emissions (reuses pre-allocated buffer)
    if (rule_only_) {
        computeRuleOnlyEmissions(raw_ascii, arena.full_emissions.data());
    } else {
        auto fillAndRun = [&](std::string_view w_ctx, std::string_view w_raw, int32_t raw_off,
                              int32_t& out_off, int32_t& out_seq) -> bool {
            fillWindowFeatures(w_ctx, w_raw, raw_off, opts, arena, out_off, out_seq);
            return runTcnWindow(out_seq, opts, arena, arena.win_emissions.data());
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

// ---------------------------------------------------------------------------
// SMBD v2 Feature Extraction, Conformer-Lite, Semi-Markov CRF & Marginals
// ---------------------------------------------------------------------------
void RomajiEnglishBoundaryEngine::fillWindowFeaturesV2(
    std::string_view w_ctx,
    std::string_view w_raw,
    int32_t raw_offset_in_full,
    const SegmentOptions& opts,
    ScratchArena& arena,
    int32_t& out_cur_offset,
    int32_t& out_seq_len
) const {
    uint32_t ctx_cps[kMaxCtxLen];
    int32_t ctx_len = 0;
    decodeUtf8TailNoAlloc(w_ctx, kMaxCtxLen, ctx_cps, ctx_len);
    const int32_t cur_off = 1 + ctx_len + 1;
    const int32_t wn = static_cast<int32_t>(w_raw.size());
    const int32_t seq_len = cur_off + wn;
    out_cur_offset = cur_off;
    out_seq_len = seq_len;

    const size_t s_sz = static_cast<size_t>(seq_len);
    std::memset(arena.features.data(), 0, s_sz * kNumFeaturesV2 * sizeof(float));
    std::memset(arena.ng_left_ids.data(), 0, s_sz * 4u * sizeof(int32_t));
    std::memset(arena.ng_center_ids.data(), 0, s_sz * 4u * sizeof(int32_t));
    std::memset(arena.ng_right_ids.data(), 0, s_sz * 4u * sizeof(int32_t));
    std::memset(arena.ng_mask.data(), 0, s_sz);
    std::memset(arena.ctx1_ids.data(), 0, s_sz * sizeof(int32_t));
    std::memset(arena.ctx2_ids.data(), 0, s_sz * sizeof(int32_t));
    std::memset(arena.ctx_mask.data(), 0, s_sz);

    arena.token_ids[0] = 2;  // CTX_ID
    uint32_t prev_cp = kBosByteV2;
    for (int32_t i = 0; i < ctx_len; ++i) {
        const uint32_t cp = ctx_cps[i];
        const int32_t pos = 1 + i;
        arena.token_ids[pos] = codePointToVocabId(cp);
        if (cp >= 'A' && cp <= 'Z') arena.features[static_cast<size_t>(pos) * kNumFeaturesV2 + 0] = 1.0f;
        if (cp >= '0' && cp <= '9') arena.features[static_cast<size_t>(pos) * kNumFeaturesV2 + 3] = 1.0f;
        arena.ctx1_ids[pos] = static_cast<int32_t>(hashCtx1Cp(cp, ctx1_.buckets));
        arena.ctx2_ids[pos] = static_cast<int32_t>(hashCtx2Cp(prev_cp, cp, ctx2_.buckets));
        arena.ctx_mask[pos] = 1u;
        prev_cp = cp;
    }
    arena.token_ids[cur_off - 1] = 3;  // SEP_ID

    if (wn <= 0) return;

    char lower[kMaxWindowLenV2 + 4];
    for (int32_t i = 0; i < wn; ++i) {
        const char ch = w_raw[static_cast<size_t>(i)];
        lower[i] = toLowerAscii(ch);
        arena.token_ids[cur_off + i] = codePointToVocabId(static_cast<uint8_t>(ch));
        float* fc = arena.features.data() + static_cast<size_t>(cur_off + i) * kNumFeaturesV2;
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

    // Romaji v2 structural features [7..13]
    analyzeRomajiV2(
        lower, wn,
        arena.rom_valid.data(), arena.rom_mora_start.data(), arena.rom_mora_end.data(),
        arena.rom_impossible.data(), arena.rom_pending_tail.data(),
        arena.rom_continuity.data(), arena.rom_particle_after.data()
    );
    for (int32_t i = 0; i < wn; ++i) {
        float* fc = arena.features.data() + static_cast<size_t>(cur_off + i) * kNumFeaturesV2;
        fc[7] = (opts.custom_romaji_valid != nullptr)
                    ? opts.custom_romaji_valid[raw_offset_in_full + i]
                    : arena.rom_valid[i];
        fc[8] = arena.rom_mora_start[i];
        fc[9] = arena.rom_mora_end[i];
        fc[10] = arena.rom_impossible[i];
        fc[11] = arena.rom_pending_tail[i];
        fc[12] = arena.rom_continuity[i];
        fc[13] = arena.rom_particle_after[i];
    }

    // Micro-LM v2 features [14..19] (EN 4-gram, JA 3-gram, LLR, and 5-char moving averages)
    if (micro_lm_v2_.isLoaded()) {
        for (int32_t i = 0; i < wn; ++i) arena.lm_ids[i] = enLmCharIdV2(lower[i]);
        for (int32_t i = 0; i < wn; ++i) {
            const uint8_t c0 = (i >= 3) ? arena.lm_ids[i - 3] : 0u;
            const uint8_t c1 = (i >= 2) ? arena.lm_ids[i - 2] : 0u;
            const uint8_t c2 = (i >= 1) ? arena.lm_ids[i - 1] : 0u;
            const uint8_t c3 = arena.lm_ids[i];
            const double lp = micro_lm_v2_.enScoreD(c0, c1, c2, c3);
            const float norm = static_cast<float>(std::max(0.0, std::min(1.0, (lp + 12.0) / 12.0)));
            arena.features[static_cast<size_t>(cur_off + i) * kNumFeaturesV2 + 14] = norm;
        }
        int32_t i = 0;
        while (i < wn) {
            if (!isAsciiLower(lower[i]) && lower[i] != '-' && lower[i] != '\'') {
                ++i;
                continue;
            }
            int32_t j = i;
            while (j < wn && (isAsciiLower(lower[j]) || lower[j] == '-' || lower[j] == '\'')) ++j;
            uint8_t h0 = kHiraBosId, h1 = kHiraBosId;
            int32_t p = i;
            while (p < j) {
                const char ch = lower[p];
                uint8_t em_ids[2] = {0, 0};
                int32_t em_len = 0, step = 0;
                if (p + 1 < j && isSokuonPair(ch, lower[p + 1])) {
                    em_ids[0] = kHiraSokuonId; em_len = 1; step = 1;
                } else if (const RomajiEntry* e = lookupRomajiTable(lower + p, static_cast<size_t>(j - p))) {
                    em_len = e->out_len; em_ids[0] = e->ids[0]; em_ids[1] = e->ids[1]; step = e->len;
                } else if (ch == 'n') {
                    if (p + 1 == j || (!isVowelAscii(lower[p + 1]) && lower[p + 1] != 'y')) {
                        em_ids[0] = kHiraHatsuonId; em_len = 1; step = 1;
                    }
                }
                if (step <= 0 || em_len <= 0) break;
                double avg_lp = 0.0;
                for (int32_t m = 0; m < em_len; ++m) {
                    avg_lp += micro_lm_v2_.jaScoreD(h0, h1, em_ids[m]);
                    h0 = h1;
                    h1 = em_ids[m];
                }
                avg_lp /= static_cast<double>(em_len);
                const float norm = static_cast<float>(std::max(0.0, std::min(1.0, (avg_lp + 12.0) / 12.0)));
                for (int32_t k = p; k < p + step; ++k) {
                    arena.features[static_cast<size_t>(cur_off + k) * kNumFeaturesV2 + 15] = norm;
                }
                p += step;
            }
            i = j;
        }
        for (int32_t k = 0; k < wn; ++k) {
            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeaturesV2;
            fc[16] = fc[14] - fc[15];
        }
        for (int32_t k = 0; k < wn; ++k) {
            const int32_t lo = std::max(0, k - 2);
            const int32_t hi = std::min(wn, k + 3);
            const float inv = 1.0f / static_cast<float>(hi - lo);
            float se = 0.0f, sj = 0.0f;
            for (int32_t q = lo; q < hi; ++q) {
                float* fq = arena.features.data() + static_cast<size_t>(cur_off + q) * kNumFeaturesV2;
                se += fq[14];
                sj += fq[15];
            }
            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeaturesV2;
            fc[17] = se * inv;
            fc[18] = sj * inv;
            fc[19] = fc[17] - fc[18];
        }
    }

    // Optional Plan B Aux LOUDS features [20..28]
    if (has_lexicon_) {
        if (en_lex_.isLoaded()) {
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
                        const float pw = static_cast<float>(std::min(1.0, 0.25 + 0.15 * static_cast<double>(e - s)));
                        for (int32_t k = s; k < wn; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeaturesV2;
                            if (pw > fc[26]) fc[26] = pw;
                        }
                    }
                    uint8_t meta = 0;
                    if (en_lex_.lookupMeta(nid, meta)) {
                        if (e - s == 1) {
                            const bool lok = (s == 0 || !isAsciiLower(lower[s - 1]));
                            const bool rok = (e == wn || !isAsciiLower(lower[e]));
                            if (!lok || !rok || (lower[s] != 'a' && lower[s] != 'i')) continue;
                        }
                        const double freq = static_cast<double>(meta & kEnMetaFreqMask) / 15.0;
                        const double len_w = std::min(1.0, 0.35 + 0.13 * static_cast<double>(e - s));
                        const float weighted = static_cast<float>(freq * len_w);
                        float* fs = arena.features.data() + static_cast<size_t>(cur_off + s) * kNumFeaturesV2;
                        float* fe = arena.features.data() + static_cast<size_t>(cur_off + e - 1) * kNumFeaturesV2;
                        if (weighted > fs[20]) fs[20] = weighted;
                        if (weighted > fe[21]) fe[21] = weighted;
                        const float dual = (meta & kEnMetaDualValid) ? 1.0f : 0.0f;
                        const float loan = (meta & kEnMetaJaLoan) ? 1.0f : 0.0f;
                        const float tech = (meta & kEnMetaTech) ? 1.0f : 0.0f;
                        for (int32_t k = s; k < e; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeaturesV2;
                            if (weighted > fc[22]) fc[22] = weighted;
                            if (dual > fc[23]) fc[23] = dual;
                            if (loan > fc[24]) fc[24] = loan;
                            if (tech > fc[25]) fc[25] = tech;
                        }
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
                    int32_t em_len = 0, step = 0;
                    if (i + 1 < limit && isSokuonPair(ch, lower[i + 1])) {
                        em_ids[0] = kHiraSokuonId; em_len = 1; step = 1;
                    } else if (const RomajiEntry* e = lookupRomajiTable(lower + i, static_cast<size_t>(limit - i))) {
                        em_len = e->out_len; em_ids[0] = e->ids[0]; em_ids[1] = e->ids[1]; step = e->len;
                    } else if (ch == 'n') {
                        if (i + 1 == limit || (!isVowelAscii(lower[i + 1]) && lower[i + 1] != 'y')) {
                            em_ids[0] = kHiraHatsuonId; em_len = 1; step = 1;
                        }
                    }
                    if (step <= 0 || em_len <= 0) break;
                    bool ok = true;
                    for (int32_t m = 0; m < em_len; ++m) {
                        nid = ja_lex_.findChild(nid, em_ids[m]);
                        if (nid < 0) { ok = false; break; }
                    }
                    if (!ok) break;
                    i += step;
                    if (i == wn && (i - s) >= 2) {
                        const float pw = static_cast<float>(std::min(1.0, 0.25 + 0.15 * static_cast<double>(i - s)));
                        for (int32_t k = s; k < wn; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeaturesV2;
                            if (pw > fc[28]) fc[28] = pw;
                        }
                    }
                    uint8_t meta = 0;
                    if (i - s >= 3 && ja_lex_.lookupMeta(nid, meta)) {
                        const double freq = static_cast<double>(meta & 0x0Fu) / 15.0;
                        const double len_w = std::min(1.0, 0.30 + 0.10 * static_cast<double>(i - s));
                        const float weighted = static_cast<float>(freq * len_w);
                        for (int32_t k = s; k < i; ++k) {
                            float* fc = arena.features.data() + static_cast<size_t>(cur_off + k) * kNumFeaturesV2;
                            if (weighted > fc[27]) fc[27] = weighted;
                        }
                    }
                }
            }
        }
    }

    // Directional char 2-6-gram FNV-1a hashes (raw positions only)
    auto hashSlice = [&](int32_t s_idx, int32_t e_incl, uint32_t buckets) -> int32_t {
        uint8_t buf[8];
        const size_t len = static_cast<size_t>(e_incl - s_idx + 1);
        for (size_t k = 0; k < len; ++k) {
            const int32_t p = s_idx + static_cast<int32_t>(k);
            if (p < 0) buf[k] = kBosByteV2;
            else if (p >= wn) buf[k] = kEosByteV2;
            else buf[k] = static_cast<uint8_t>(lower[p]);
        }
        return static_cast<int32_t>(fnv1aHash32(buf, len, buckets));
    };
    for (int32_t t = 0; t < wn; ++t) {
        const size_t base = static_cast<size_t>(cur_off + t) * 4u;
        arena.ng_mask[cur_off + t] = 1u;
        arena.ng_left_ids[base + 0] = hashSlice(t - 1, t, ng_left_.buckets);
        arena.ng_left_ids[base + 1] = hashSlice(t - 2, t, ng_left_.buckets);
        arena.ng_left_ids[base + 2] = hashSlice(t - 3, t, ng_left_.buckets);
        arena.ng_left_ids[base + 3] = hashSlice(t - 4, t, ng_left_.buckets);
        arena.ng_center_ids[base + 0] = hashSlice(t - 1, t + 1, ng_center_.buckets);
        arena.ng_center_ids[base + 1] = hashSlice(t - 2, t + 1, ng_center_.buckets);
        arena.ng_center_ids[base + 2] = hashSlice(t - 2, t + 2, ng_center_.buckets);
        arena.ng_center_ids[base + 3] = hashSlice(t - 3, t + 2, ng_center_.buckets);
        arena.ng_right_ids[base + 0] = hashSlice(t, t + 1, ng_right_.buckets);
        arena.ng_right_ids[base + 1] = hashSlice(t, t + 2, ng_right_.buckets);
        arena.ng_right_ids[base + 2] = hashSlice(t, t + 3, ng_right_.buckets);
        arena.ng_right_ids[base + 3] = hashSlice(t, t + 4, ng_right_.buckets);
    }
}

bool RomajiEnglishBoundaryEngine::runConformerV2Window(
    int32_t cur_off,
    int32_t seq_len,
    int32_t raw_len,
    const SegmentOptions& opts,
    ScratchArena& arena,
    float* out_s_span,
    float* out_t_gap
) const {
    const uint32_t s = static_cast<uint32_t>(seq_len);
    const uint32_t d = d_model_;
    const uint32_t in_dim = raw_in_dim_v2_;
    const bool fscalar = opts.force_scalar_for_test;
    const bool use_dot = !fscalar && hasArmDotProd();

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
            matMulInt8DotProdTiled4(s, ql.in_features, ql.out_features, arena.x_q.data(),
                                    arena.x_scales.data(), ql.weights, ql.scales_bytes, ql.bias_bytes, dst);
            return;
        }
#endif
        matMulInt8Scalar(s, ql.in_features, ql.out_features, arena.x_q.data(),
                         arena.x_scales.data(), ql.weights, ql.scales_bytes, ql.bias_bytes, dst);
    };

    // Assemble [s, raw_in_dim] = [char_emb, ng_left, ng_center, ng_right, ctx_emb, features]
    const uint32_t off_l = kDEmb;
    const uint32_t off_c = off_l + ng_left_.dim;
    const uint32_t off_r = off_c + ng_center_.dim;
    const uint32_t off_cx = off_r + ng_right_.dim;
    const uint32_t off_f = off_cx + ctx1_.dim;

    for (uint32_t t = 0; t < s; ++t) {
        float* row = arena.x.data() + static_cast<size_t>(t) * in_dim;
        std::memset(row, 0, in_dim * sizeof(float));
        const int32_t tid = std::max(0, std::min(static_cast<int32_t>(kVocabSize) - 1, arena.token_ids[t]));
        for (uint32_t j = 0; j < kDEmb; ++j) {
            row[j] = loadF32(char_emb_bytes_, static_cast<size_t>(tid) * kDEmb + j);
        }
        if (arena.ng_mask[t]) {
            const size_t hb = static_cast<size_t>(t) * 4u;
            for (size_t k = 0; k < 4u; ++k) {
                addHashRowWeighted(ng_left_, arena.ng_left_ids[hb + k], 0.25f, fscalar, row + off_l);
                addHashRowWeighted(ng_center_, arena.ng_center_ids[hb + k], 0.25f, fscalar, row + off_c);
                addHashRowWeighted(ng_right_, arena.ng_right_ids[hb + k], 0.25f, fscalar, row + off_r);
            }
        }
        if (arena.ctx_mask[t]) {
            addHashRowWeighted(ctx1_, arena.ctx1_ids[t], 0.5f, fscalar, row + off_cx);
            addHashRowWeighted(ctx2_, arena.ctx2_ids[t], 0.5f, fscalar, row + off_cx);
        }
        std::memcpy(row + off_f, arena.features.data() + static_cast<size_t>(t) * kNumFeaturesV2,
                    kNumFeaturesV2 * sizeof(float));
    }

    runQlin(input_proj_, arena.x.data(), arena.h.data());

    const uint32_t hd = (num_heads_ > 0) ? (d / num_heads_) : d;
    const float attn_scale = 1.0f / std::sqrt(static_cast<float>(hd));
    const int32_t max_rel = static_cast<int32_t>(max_rel_pos_);
    const uint32_t rel_stride = static_cast<uint32_t>(2 * max_rel + 1);

    for (uint32_t l = 0; l < num_layers_; ++l) {
        if (opts.cancel_revision != nullptr && opts.expected_revision > 0 &&
            opts.cancel_revision->load(std::memory_order_relaxed) != opts.expected_revision) {
            return false;
        }
        const LayerView& lv = layers_[l];
        runLayerNormFp32(arena.h.data(), arena.x.data(), s, d, lv.norm1.weight_bytes, lv.norm1.bias_bytes, fscalar);
        runDwConvFp32(arena.x.data(), arena.conv_out.data(), seq_len, d, kernel_size_,
                      static_cast<int32_t>(lv.dilation), lv.dw_weight_bytes, lv.dw_bias_bytes, fscalar);
        for (size_t i = 0; i < static_cast<size_t>(s) * d; ++i) arena.h[i] += arena.conv_out[i];

        runLayerNormFp32(arena.h.data(), arena.x.data(), s, d, lv.norm2.weight_bytes, lv.norm2.bias_bytes, fscalar);
        runQlin(lv.pw1, arena.x.data(), arena.pw1_out.data());
        for (uint32_t t = 0; t < s; ++t) {
            const float* gr = arena.pw1_out.data() + static_cast<size_t>(t) * (2u * d);
            float* dst = arena.glu_out.data() + static_cast<size_t>(t) * d;
            for (uint32_t c = 0; c < d; ++c) dst[c] = gr[c] * siluF32(gr[d + c]);
        }
        runQlin(lv.pw2, arena.glu_out.data(), arena.pw2_out.data());
        for (size_t i = 0; i < static_cast<size_t>(s) * d; ++i) arena.h[i] += arena.pw2_out[i];

        if (lv.has_attn) {
            runLayerNormFp32(arena.h.data(), arena.x.data(), s, d, lv.attn_norm.weight_bytes, lv.attn_norm.bias_bytes, fscalar);
            runQlin(lv.qkv, arena.x.data(), arena.qkv_out.data());
            std::memset(arena.attn_ctx.data(), 0, static_cast<size_t>(s) * d * sizeof(float));
            for (uint32_t hh = 0; hh < num_heads_; ++hh) {
                float* sc_buf = arena.attn_scores.data();
                for (uint32_t i = 0; i < s; ++i) {
                    const float* qi = arena.qkv_out.data() + static_cast<size_t>(i) * (3u * d) + hh * hd;
                    float row_max = -1e30f;
                    for (uint32_t j = 0; j < s; ++j) {
                        const float* kj = arena.qkv_out.data() + static_cast<size_t>(j) * (3u * d) + d + hh * hd;
                        float dot = 0.0f;
#if SMBD_USE_NEON
                        if (!fscalar) {
                            float32x4_t vd = vdupq_n_f32(0.0f);
                            uint32_t q = 0;
                            for (; q + 4 <= hd; q += 4) vd = vaddq_f32(vd, vmulq_f32(vld1q_f32(qi + q), vld1q_f32(kj + q)));
                            dot = vaddvq_f32(vd);
                            for (; q < hd; ++q) dot += qi[q] * kj[q];
                        } else
#endif
                        {
                            float a0 = 0.0f, a1 = 0.0f, a2 = 0.0f, a3 = 0.0f;
                            uint32_t q = 0;
                            for (; q + 4 <= hd; q += 4) {
                                a0 += qi[q + 0] * kj[q + 0];
                                a1 += qi[q + 1] * kj[q + 1];
                                a2 += qi[q + 2] * kj[q + 2];
                                a3 += qi[q + 3] * kj[q + 3];
                            }
                            dot = (a0 + a1) + (a2 + a3);
                            for (; q < hd; ++q) dot += qi[q] * kj[q];
                        }
                        const int32_t rd = std::max(-max_rel, std::min(max_rel, static_cast<int32_t>(j) - static_cast<int32_t>(i))) + max_rel;
                        const float val = dot * attn_scale + loadF32(lv.rel_bias_bytes, static_cast<size_t>(hh) * rel_stride + static_cast<size_t>(rd));
                        sc_buf[j] = val;
                        if (val > row_max) row_max = val;
                    }
                    float exp_sum = 0.0f;
                    for (uint32_t j = 0; j < s; ++j) {
                        const float ex = std::exp(sc_buf[j] - row_max);
                        sc_buf[j] = ex;
                        exp_sum += ex;
                    }
                    const float inv_sum = 1.0f / exp_sum;
                    float* ctx_dst = arena.attn_ctx.data() + static_cast<size_t>(i) * d + hh * hd;
                    for (uint32_t j = 0; j < s; ++j) {
                        const float w = sc_buf[j] * inv_sum;
                        const float* vj = arena.qkv_out.data() + static_cast<size_t>(j) * (3u * d) + 2u * d + hh * hd;
                        uint32_t q = 0;
#if SMBD_USE_NEON
                        if (!fscalar) {
                            const float32x4_t vw = vdupq_n_f32(w);
                            for (; q + 4 <= hd; q += 4) {
                                vst1q_f32(ctx_dst + q, vaddq_f32(vld1q_f32(ctx_dst + q), vmulq_f32(vld1q_f32(vj + q), vw)));
                            }
                        }
#endif
                        for (; q < hd; ++q) ctx_dst[q] += w * vj[q];
                    }
                }
            }
            runQlin(lv.out_proj, arena.attn_ctx.data(), arena.pw2_out.data());
            for (size_t i = 0; i < static_cast<size_t>(s) * d; ++i) arena.h[i] += arena.pw2_out[i];
        }
    }

    runLayerNormFp32(arena.h.data(), arena.x.data(), s, d, final_norm_.weight_bytes, final_norm_.bias_bytes, fscalar);
    if (raw_len <= 0) return true;

    const float* hr = arena.x.data() + static_cast<size_t>(cur_off) * d;
    const uint32_t n = static_cast<uint32_t>(raw_len);
    const uint32_t ds = sm_.d_span;

    // Semi-Markov Span CRF potentials in FP32
    runFp32Linear(hr, n, d, ds, sm_.start_proj_w, sm_.start_proj_b, fscalar, arena.sm_hs.data());
    runFp32Linear(hr, n, d, ds, sm_.end_proj_w, sm_.end_proj_b, fscalar, arena.sm_he.data());
    runFp32Linear(hr, n, d, kNumClassesV2, sm_.emit_proj_w, sm_.emit_proj_b, fscalar, arena.sm_emit.data());

    for (uint32_t c = 0; c < kNumClassesV2; ++c) arena.sm_pref[c] = 0.0f;
    for (uint32_t t = 0; t < n; ++t) {
        for (uint32_t c = 0; c < kNumClassesV2; ++c) {
            arena.sm_pref[static_cast<size_t>(t + 1) * kNumClassesV2 + c] =
                arena.sm_pref[static_cast<size_t>(t) * kNumClassesV2 + c] +
                arena.sm_emit[static_cast<size_t>(t) * kNumClassesV2 + c];
        }
    }

    const uint32_t max_lb = sm_.max_len_bucket;
    std::memset(out_s_span, 0, static_cast<size_t>(n) * n * kNumClassesV2 * sizeof(float));

    // Dedicated buffer sm_hu avoids aliasing hr inside arena.x!
    float* tmp_hu = arena.sm_hu.data();
    for (uint32_t c = 0; c < kNumClassesV2; ++c) {
        const size_t uc_base = static_cast<size_t>(c) * ds * ds;
        const size_t vsc_base = static_cast<size_t>(c) * ds;
        const size_t vec_base = static_cast<size_t>(c) * ds;
        const size_t phic_base = static_cast<size_t>(c) * (max_lb + 1u);
        for (uint32_t si = 0; si < n; ++si) {
            const float* hs_r = arena.sm_hs.data() + static_cast<size_t>(si) * ds;
            float* out_r = tmp_hu + static_cast<size_t>(si) * ds;
            for (uint32_t j = 0; j < ds; ++j) {
                float acc = 0.0f;
                for (uint32_t i = 0; i < ds; ++i) acc += hs_r[i] * loadF32(sm_.U, uc_base + static_cast<size_t>(i) * ds + j);
                out_r[j] = acc;
            }
        }
        for (uint32_t si = 0; si < n; ++si) {
            const float* hs_r = arena.sm_hs.data() + static_cast<size_t>(si) * ds;
            const float* hu_r = tmp_hu + static_cast<size_t>(si) * ds;
            float vs_dot = 0.0f;
            for (uint32_t i = 0; i < ds; ++i) vs_dot += hs_r[i] * loadF32(sm_.v_s, vsc_base + i);
            const float pref_s = arena.sm_pref[static_cast<size_t>(si) * kNumClassesV2 + c];
            for (uint32_t ei = si; ei < n; ++ei) {
                const float* he_r = arena.sm_he.data() + static_cast<size_t>(ei) * ds;
                float bi = 0.0f, ve_dot = 0.0f;
                for (uint32_t j = 0; j < ds; ++j) {
                    bi += hu_r[j] * he_r[j];
                    ve_dot += he_r[j] * loadF32(sm_.v_e, vec_base + j);
                }
                const float interior = arena.sm_pref[static_cast<size_t>(ei + 1) * kNumClassesV2 + c] - pref_s;
                const uint32_t lb = std::min(ei - si + 1u, max_lb);
                out_s_span[(static_cast<size_t>(si) * n + ei) * kNumClassesV2 + c] =
                    bi + vs_dot + ve_dot + interior + loadF32(sm_.phi_len, phic_base + lb);
            }
        }
    }

    if (n > 1) {
        const uint32_t g_n = n - 1u;
        runFp32Linear(hr, g_n, d, ds, sm_.gap_left_w, sm_.gap_left_b, fscalar, arena.sm_gl.data());
        runFp32Linear(hr + d, g_n, d, ds, sm_.gap_right_w, sm_.gap_right_b, fscalar, arena.sm_gr.data());
        for (uint32_t t = 0; t < g_n; ++t) {
            const float* gl = arena.sm_gl.data() + static_cast<size_t>(t) * ds;
            const float* gr = arena.sm_gr.data() + static_cast<size_t>(t) * ds;
            float* gc = arena.sm_gcat.data() + static_cast<size_t>(t) * (3u * ds);
            for (uint32_t j = 0; j < ds; ++j) {
                gc[j] = gl[j];
                gc[ds + j] = gr[j];
                gc[2u * ds + j] = gl[j] * gr[j];
            }
        }
        runFp32Linear(arena.sm_gcat.data(), g_n, 3u * ds, 9u, sm_.gap_mlp_w, sm_.gap_mlp_b, fscalar, out_t_gap);
        for (uint32_t t = 0; t < g_n; ++t) {
            float* tg = out_t_gap + static_cast<size_t>(t) * 9u;
            for (uint32_t i = 0; i < 9u; ++i) tg[i] += loadF32(sm_.static_trans, i);
            tg[0] = kIllegalGapPenaltyV2;
            tg[4] = kIllegalGapPenaltyV2;
            tg[8] = kIllegalGapPenaltyV2;
        }
    }
    return true;
}

void RomajiEnglishBoundaryEngine::computeMarginalsV2(
    int32_t n,
    const float* s_span,
    const float* t_gap,
    ScratchArena& arena,
    float* out_char_probs,
    float* out_bnd_probs
) const {
    if (n <= 0) return;
    auto lse3 = [](const double a[3]) -> double {
        double m = std::max(a[0], std::max(a[1], a[2]));
        return m + std::log(std::exp(a[0] - m) + std::exp(a[1] - m) + std::exp(a[2] - m));
    };

    double* alpha = arena.sm_alpha.data();
    double* prev_sc = arena.sm_prev_score.data();
    for (uint32_t c = 0; c < kNumClassesV2; ++c) {
        prev_sc[c] = static_cast<double>(sm_.sb[c]);
        alpha[c] = prev_sc[c] + static_cast<double>(s_span[c]);
    }
    for (int32_t e = 1; e < n; ++e) {
        const float* tg = t_gap + static_cast<size_t>(e - 1) * 9u;
        for (uint32_t c = 0; c < kNumClassesV2; ++c) {
            double tmp[3];
            for (uint32_t pc = 0; pc < kNumClassesV2; ++pc) {
                tmp[pc] = alpha[static_cast<size_t>(e - 1) * 3u + pc] + static_cast<double>(tg[pc * 3u + c]);
            }
            prev_sc[static_cast<size_t>(e) * 3u + c] = lse3(tmp);
        }
        for (uint32_t c = 0; c < kNumClassesV2; ++c) {
            double m = -1e300;
            for (int32_t s = 0; s <= e; ++s) {
                const double v = prev_sc[static_cast<size_t>(s) * 3u + c] +
                                 static_cast<double>(s_span[(static_cast<size_t>(s) * n + e) * 3u + c]);
                if (v > m) m = v;
            }
            double sum = 0.0;
            for (int32_t s = 0; s <= e; ++s) {
                const double v = prev_sc[static_cast<size_t>(s) * 3u + c] +
                                 static_cast<double>(s_span[(static_cast<size_t>(s) * n + e) * 3u + c]);
                sum += std::exp(v - m);
            }
            alpha[static_cast<size_t>(e) * 3u + c] = m + std::log(sum);
        }
    }
    double final_tmp[3];
    for (uint32_t c = 0; c < kNumClassesV2; ++c) {
        final_tmp[c] = alpha[static_cast<size_t>(n - 1) * 3u + c] + static_cast<double>(sm_.eb[c]);
    }
    const double log_z = lse3(final_tmp);

    double* beta = arena.sm_beta.data();
    double* end_val = arena.sm_end_val.data();
    for (int32_t s = n - 1; s >= 0; --s) {
        if (s == n - 1) {
            for (uint32_t c = 0; c < kNumClassesV2; ++c) end_val[static_cast<size_t>(s) * 3u + c] = static_cast<double>(sm_.eb[c]);
        } else {
            const float* tg = t_gap + static_cast<size_t>(s) * 9u;
            for (uint32_t c = 0; c < kNumClassesV2; ++c) {
                double tmp[3];
                for (uint32_t nc = 0; nc < kNumClassesV2; ++nc) {
                    tmp[nc] = static_cast<double>(tg[c * 3u + nc]) + beta[static_cast<size_t>(s + 1) * 3u + nc];
                }
                end_val[static_cast<size_t>(s) * 3u + c] = lse3(tmp);
            }
        }
        for (uint32_t c = 0; c < kNumClassesV2; ++c) {
            double m = -1e300;
            for (int32_t e = s; e < n; ++e) {
                const double v = static_cast<double>(s_span[(static_cast<size_t>(s) * n + e) * 3u + c]) +
                                 end_val[static_cast<size_t>(e) * 3u + c];
                if (v > m) m = v;
            }
            double sum = 0.0;
            for (int32_t e = s; e < n; ++e) {
                const double v = static_cast<double>(s_span[(static_cast<size_t>(s) * n + e) * 3u + c]) +
                                 end_val[static_cast<size_t>(e) * 3u + c];
                sum += std::exp(v - m);
            }
            beta[static_cast<size_t>(s) * 3u + c] = m + std::log(sum);
        }
    }

    if (out_bnd_probs && n > 1) {
        for (int32_t t = 0; t < n - 1; ++t) {
            const float* tg = t_gap + static_cast<size_t>(t) * 9u;
            double sw = 0.0;
            for (uint32_t pc = 0; pc < kNumClassesV2; ++pc) {
                for (uint32_t cc = 0; cc < kNumClassesV2; ++cc) {
                    if (pc == cc) continue;
                    const double gl = alpha[static_cast<size_t>(t) * 3u + pc] +
                                      static_cast<double>(tg[pc * 3u + cc]) +
                                      beta[static_cast<size_t>(t + 1) * 3u + cc] - log_z;
                    sw += std::exp(std::max(-80.0, std::min(20.0, gl)));
                }
            }
            out_bnd_probs[t] = static_cast<float>(std::max(0.0, std::min(1.0, sw)));
        }
    }

    if (out_char_probs) {
        double* smass = arena.sm_start_mass.data();
        double* emass = arena.sm_end_mass.data();
        std::memset(smass, 0, static_cast<size_t>(n) * 3u * sizeof(double));
        std::memset(emass, 0, static_cast<size_t>(n) * 3u * sizeof(double));
        for (int32_t s = 0; s < n; ++s) {
            for (int32_t e = s; e < n; ++e) {
                for (uint32_t c = 0; c < kNumClassesV2; ++c) {
                    const double gl = prev_sc[static_cast<size_t>(s) * 3u + c] +
                                      static_cast<double>(s_span[(static_cast<size_t>(s) * n + e) * 3u + c]) +
                                      end_val[static_cast<size_t>(e) * 3u + c] - log_z;
                    const double p = std::exp(std::max(-80.0, std::min(20.0, gl)));
                    smass[static_cast<size_t>(s) * 3u + c] += p;
                    emass[static_cast<size_t>(e) * 3u + c] += p;
                }
            }
        }
        double cur[3] = {0.0, 0.0, 0.0};
        for (int32_t t = 0; t < n; ++t) {
            for (uint32_t c = 0; c < kNumClassesV2; ++c) {
                cur[c] += smass[static_cast<size_t>(t) * 3u + c];
                out_char_probs[static_cast<size_t>(t) * 3u + c] =
                    static_cast<float>(std::max(0.0, std::min(1.0, cur[c])));
                cur[c] -= emass[static_cast<size_t>(t) * 3u + c];
            }
        }
    }
}

void RomajiEnglishBoundaryEngine::decodeSemiMarkovV2(
    std::string_view raw_ascii,
    const float* s_span,
    const float* t_gap,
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

    arena.hard_spans.clear();
    arena.soft_spans.clear();
    std::memset(arena.hard_covered.data(), 0, static_cast<size_t>(n));
    for (int32_t t = 0; t < n; ++t) {
        arena.hard_by_end[static_cast<size_t>(t)] = -1;
        arena.soft_by_end[static_cast<size_t>(t)].clear();
    }

    if (rules && rules->ruleCount() > 0) {
        rules->findAcceptedMatches(raw_ascii, (has_lexicon_ && en_lex_.isLoaded()) ? &en_lex_ : nullptr,
                                   arena.rule_matches, arena.ac_scratch);
        arena.hard_cands.clear();
        for (const auto& m : arena.rule_matches) {
            if (rules->ruleAt(m.rule_index).strength == RuleStrength::HARD) arena.hard_cands.push_back(m);
        }
        std::sort(arena.hard_cands.begin(), arena.hard_cands.end(), [&](const auto& a, const auto& b) {
            const int32_t la = a.end - a.start, lb = b.end - b.start;
            if (la != lb) return la > lb;
            const int64_t ta = rules->ruleAt(a.rule_index).updated_at_ms;
            const int64_t tb = rules->ruleAt(b.rule_index).updated_at_ms;
            if (ta != tb) return ta > tb;
            return a.start < b.start;
        });
        for (const auto& m : arena.hard_cands) {
            bool overlap = false;
            for (int32_t p = m.start; p < m.end; ++p) {
                if (arena.hard_covered[static_cast<size_t>(p)]) { overlap = true; break; }
            }
            if (!overlap) {
                const int32_t hidx = static_cast<int32_t>(arena.hard_spans.size());
                arena.hard_spans.push_back(m);
                arena.hard_by_end[static_cast<size_t>(m.end - 1)] = hidx;
                for (int32_t p = m.start; p < m.end; ++p) arena.hard_covered[static_cast<size_t>(p)] = 1u;
            }
        }
        for (const auto& m : arena.rule_matches) {
            if (rules->ruleAt(m.rule_index).strength != RuleStrength::SOFT) continue;
            bool overlap = false;
            for (int32_t p = m.start; p < m.end; ++p) {
                if (arena.hard_covered[static_cast<size_t>(p)]) { overlap = true; break; }
            }
            if (!overlap) {
                const int32_t sidx = static_cast<int32_t>(arena.soft_spans.size());
                arena.soft_spans.push_back(m);
                arena.soft_by_end[static_cast<size_t>(m.end - 1)].push_back(sidx);
            }
        }
    }

    int32_t hard_pref[kMaxRawLen + 2];
    hard_pref[0] = 0;
    for (int32_t t = 0; t < n; ++t) hard_pref[t + 1] = hard_pref[t] + arena.hard_covered[static_cast<size_t>(t)];

    const double kNegD = -1e30;
    for (int32_t i = 0; i < n * 3; ++i) {
        arena.sm_dp[i] = kNegD;
        arena.sm_back_s[i] = -1;
        arena.sm_back_pc[i] = -1;
        arena.sm_back_rule[i] = -1;
    }

    auto stickySpan = [&](int32_t s, int32_t e_excl, uint32_t c) -> double {
        if (opts.prev_tail_start < 0 || opts.sticky_bonus <= 0.0f) return 0.0;
        if (c != static_cast<uint32_t>(opts.prev_tail_lang)) return 0.0;
        const int32_t ov_s = std::max(s, opts.prev_tail_start);
        return (e_excl > ov_s) ? static_cast<double>(e_excl - ov_s) * static_cast<double>(opts.sticky_bonus) : 0.0;
    };

    auto evalCand = [&](int32_t s, int32_t e_incl, uint32_t c, double extra, bool is_hard, int32_t ridx) {
        double pen = 0.0;
        if (!is_hard && apply_forbid && c == static_cast<uint32_t>(forbid_lang) &&
            s < forbid_end && (e_incl + 1) > forbid_start) {
            pen = -1000.0;
        }
        const double sc_span = static_cast<double>(s_span[(static_cast<size_t>(s) * n + e_incl) * 3u + c]) +
                               stickySpan(s, e_incl + 1, c) + extra + pen;
        if (s == 0) {
            const double cand = static_cast<double>(sm_.sb[c]) + sc_span;
            const size_t cell = static_cast<size_t>(e_incl) * 3u + c;
            if (cand > arena.sm_dp[cell]) {
                arena.sm_dp[cell] = cand;
                arena.sm_back_s[cell] = 0;
                arena.sm_back_pc[cell] = -1;
                arena.sm_back_rule[cell] = ridx;
            }
            return;
        }
        const float* tg = t_gap + static_cast<size_t>(s - 1) * 9u;
        const bool prev_is_hard = (arena.hard_by_end[static_cast<size_t>(s - 1)] >= 0);
        double best_p = kNegD;
        int32_t best_pc = -1;
        for (uint32_t pc = 0; pc < kNumClassesV2; ++pc) {
            const size_t pcell = static_cast<size_t>(s - 1) * 3u + pc;
            const double pv = arena.sm_dp[pcell];
            if (pv <= kNegD * 0.5) continue;
            if (pc == c && !is_hard && !prev_is_hard) continue;
            const double tr = (pc == c) ? static_cast<double>(loadF32(sm_.static_trans, pc * 3u + c))
                                        : static_cast<double>(tg[pc * 3u + c]);
            const double cv = pv + tr;
            if (cv > best_p) {
                best_p = cv;
                best_pc = static_cast<int32_t>(pc);
            }
        }
        if (best_pc >= 0) {
            const double cand = best_p + sc_span;
            const size_t cell = static_cast<size_t>(e_incl) * 3u + c;
            if (cand > arena.sm_dp[cell]) {
                arena.sm_dp[cell] = cand;
                arena.sm_back_s[cell] = s;
                arena.sm_back_pc[cell] = best_pc;
                arena.sm_back_rule[cell] = ridx;
            }
        }
    };

    for (int32_t e = 0; e < n; ++e) {
        // 1) Normal neural spans (only if disjoint from HARD spans)
        if (!arena.hard_covered[static_cast<size_t>(e)]) {
            for (int32_t s = 0; s <= e; ++s) {
                if (hard_pref[e + 1] != hard_pref[s]) continue;
                for (uint32_t c = 0; c < kNumClassesV2; ++c) {
                    evalCand(s, e, c, 0.0, false, -1);
                }
            }
        }
        // 2) Atomic HARD span jump edge ending at e
        const int32_t hidx = arena.hard_by_end[static_cast<size_t>(e)];
        if (hidx >= 0) {
            const auto& m = arena.hard_spans[static_cast<size_t>(hidx)];
            const auto& r = rules->ruleAt(m.rule_index);
            evalCand(m.start, e, static_cast<uint32_t>(r.target_lang), 0.0, true, m.rule_index);
        }
        // 3) Atomic SOFT span jump edges ending at e
        for (int32_t sidx : arena.soft_by_end[static_cast<size_t>(e)]) {
            const auto& m = arena.soft_spans[static_cast<size_t>(sidx)];
            const auto& r = rules->ruleAt(m.rule_index);
            const double delta = static_cast<double>(std::max(-kSoftBonusClamp, std::min(kSoftBonusClamp, r.soft_delta)));
            evalCand(m.start, e, static_cast<uint32_t>(r.target_lang), delta, false, m.rule_index);
        }
    }

    double best_final = kNegD;
    uint32_t cur_c = 0;
    for (uint32_t c = 0; c < kNumClassesV2; ++c) {
        const double cand = arena.sm_dp[static_cast<size_t>(n - 1) * 3u + c] + static_cast<double>(sm_.eb[c]);
        if (cand > best_final) {
            best_final = cand;
            cur_c = c;
        }
    }
    out_score = static_cast<float>(best_final);

    int32_t pos = n - 1;
    while (pos >= 0) {
        const size_t cell = static_cast<size_t>(pos) * 3u + cur_c;
        const int32_t s = arena.sm_back_s[cell];
        const int32_t pc = arena.sm_back_pc[cell];
        const int32_t ridx = arena.sm_back_rule[cell];
        if (s < 0 || s > pos) break;
        const bool is_hard = (ridx >= 0 && rules && rules->ruleAt(ridx).strength == RuleStrength::HARD);
        out_spans.push_back(SpanResult{s, pos + 1, static_cast<SpanLang>(cur_c), is_hard, ridx});
        const uint8_t b_tag = static_cast<uint8_t>(cur_c * 2u);
        for (int32_t u = s; u <= pos; ++u) out_tags[static_cast<size_t>(u)] = (u == s) ? b_tag : static_cast<uint8_t>(b_tag + 1u);
        pos = s - 1;
        cur_c = (pc >= 0) ? static_cast<uint32_t>(pc) : 0u;
    }
    std::reverse(out_spans.begin(), out_spans.end());
}

bool RomajiEnglishBoundaryEngine::segmentV2(
    std::string_view left_ctx_utf8,
    std::string_view raw_ascii,
    const DynamicRuleAutomaton* rules_snap,
    const SegmentOptions& opts,
    ScratchArena& arena,
    SegmentResult& out_result
) const {
    const int32_t n = static_cast<int32_t>(raw_ascii.size());
    arena.reserveForV2(n, d_model_, raw_in_dim_v2_, num_heads_, sm_.d_span);

    const float* s_span_ptr = arena.sm_s_span.data();
    const float* t_gap_ptr = arena.sm_t_gap.data();
    bool marginals_ready = false;

    if (n <= static_cast<int32_t>(max_window_len_)) {
        int32_t cur_off = 0, seq_len = 0;
        fillWindowFeaturesV2(left_ctx_utf8, raw_ascii, 0, opts, arena, cur_off, seq_len);
        if (!runConformerV2Window(cur_off, seq_len, n, opts, arena, arena.sm_s_span.data(), arena.sm_t_gap.data())) {
            out_result.cancelled = true;
            return false;
        }
        if (opts.compute_marginals) {
            out_result.char_lang_probs.resize(static_cast<size_t>(n) * kNumClassesV2);
            out_result.boundary_probs.resize(static_cast<size_t>(std::max(0, n - 1)));
            computeMarginalsV2(n, s_span_ptr, t_gap_ptr, arena,
                               out_result.char_lang_probs.data(),
                               out_result.boundary_probs.data());
            marginals_ready = true;
        }
    } else {
        // Sliding window marginal stitcher for long inputs (97..256 chars)
        std::fill(arena.full_char_probs.begin(), arena.full_char_probs.begin() + static_cast<size_t>(n) * 3u, 0.0f);
        std::fill(arena.full_bnd_probs.begin(), arena.full_bnd_probs.begin() + static_cast<size_t>(n), 0.0f);
        const int32_t max_w = static_cast<int32_t>(max_window_len_);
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
            fillWindowFeaturesV2(w_ctx, w_raw, pos, opts, arena, cur_off, seq_len);
            if (!runConformerV2Window(cur_off, seq_len, wlen, opts, arena,
                                      arena.sm_win_s_span.data(), arena.sm_win_t_gap.data())) {
                out_result.cancelled = true;
                return false;
            }
            computeMarginalsV2(wlen, arena.sm_win_s_span.data(), arena.sm_win_t_gap.data(),
                               arena, arena.win_char_probs.data(), arena.win_bnd_probs.data());
            const int32_t keep_s = (pos == 0) ? 0 : kSlidingMarginV2;
            const int32_t keep_e = (end == n) ? wlen : (wlen - kSlidingMarginV2);
            if (keep_e > keep_s) {
                std::memcpy(arena.full_char_probs.data() + static_cast<size_t>(pos + keep_s) * 3u,
                            arena.win_char_probs.data() + static_cast<size_t>(keep_s) * 3u,
                            static_cast<size_t>(keep_e - keep_s) * 3u * sizeof(float));
                for (int32_t k = keep_s; k < keep_e && (pos + k) < (n - 1); ++k) {
                    if (k < wlen - 1) arena.full_bnd_probs[static_cast<size_t>(pos + k)] = arena.win_bnd_probs[static_cast<size_t>(k)];
                }
            }
            if (end == n) break;
            pos += kSlidingStrideV2;
        }
        // Build full [n, n, 3] interior log-prob s_span & switch-prob t_gap in pre-reserved arena
        const size_t need_sp = static_cast<size_t>(n) * n * 3u;
        const size_t need_tg = static_cast<size_t>(std::max(1, n - 1)) * 9u;
        if (arena.sm_s_span.size() < need_sp) arena.sm_s_span.resize(need_sp);
        if (arena.sm_t_gap.size() < need_tg) arena.sm_t_gap.resize(need_tg);
        if (arena.sm_pref.size() < static_cast<size_t>(n + 1) * 3u) arena.sm_pref.resize(static_cast<size_t>(n + 1) * 3u);
        for (uint32_t c = 0; c < 3u; ++c) arena.sm_pref[c] = 0.0f;
        for (int32_t t = 0; t < n; ++t) {
            for (uint32_t c = 0; c < 3u; ++c) {
                const float p = std::max(1e-5f, arena.full_char_probs[static_cast<size_t>(t) * 3u + c]);
                arena.sm_pref[static_cast<size_t>(t + 1) * 3u + c] =
                    arena.sm_pref[static_cast<size_t>(t) * 3u + c] + std::log(p);
            }
        }
        for (int32_t s = 0; s < n; ++s) {
            for (int32_t e = s; e < n; ++e) {
                for (uint32_t c = 0; c < 3u; ++c) {
                    arena.sm_s_span[(static_cast<size_t>(s) * n + e) * 3u + c] =
                        arena.sm_pref[static_cast<size_t>(e + 1) * 3u + c] -
                        arena.sm_pref[static_cast<size_t>(s) * 3u + c];
                }
            }
        }
        for (int32_t t = 0; t < n - 1; ++t) {
            const float bp = std::max(1e-4f, std::min(1.0f - 1e-4f, arena.full_bnd_probs[static_cast<size_t>(t)]));
            const float sw = std::log(bp * 0.5f);
            float* tg = arena.sm_t_gap.data() + static_cast<size_t>(t) * 9u;
            for (uint32_t pc = 0; pc < 3u; ++pc) {
                for (uint32_t cc = 0; cc < 3u; ++cc) {
                    tg[pc * 3u + cc] = (pc == cc) ? kIllegalGapPenaltyV2 : sw;
                }
            }
        }
        s_span_ptr = arena.sm_s_span.data();
        t_gap_ptr = arena.sm_t_gap.data();
        if (opts.compute_marginals) {
            out_result.char_lang_probs.assign(arena.full_char_probs.begin(), arena.full_char_probs.begin() + static_cast<size_t>(n) * 3u);
            out_result.boundary_probs.assign(arena.full_bnd_probs.begin(), arena.full_bnd_probs.begin() + static_cast<size_t>(n - 1));
            marginals_ready = true;
        }
    }
    (void)marginals_ready;

    decodeSemiMarkovV2(raw_ascii, s_span_ptr, t_gap_ptr, rules_snap, opts,
                       0, 0, SpanLang::RO, false, arena,
                       out_result.top1_tags, out_result.top1_spans, out_result.top1_score);

    if (opts.compute_top2 && !out_result.top1_spans.empty()) {
        for (auto it = out_result.top1_spans.rbegin(); it != out_result.top1_spans.rend(); ++it) {
            if (!it->locked_by_hard_rule && (it->lang == SpanLang::RO || it->lang == SpanLang::EN)) {
                decodeSemiMarkovV2(raw_ascii, s_span_ptr, t_gap_ptr, rules_snap, opts,
                                   it->start, it->end, it->lang, true, arena,
                                   out_result.top2_tags, out_result.top2_spans, out_result.top2_score);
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

bool RomajiEnglishBoundaryEngine::computeRawPotentialsV2(
    std::string_view left_ctx_utf8,
    std::string_view raw_ascii,
    const SegmentOptions& opts,
    ScratchArena& arena,
    std::vector<float>& out_s_span,
    std::vector<float>& out_t_gap,
    float out_sb[kNumClassesV2],
    float out_eb[kNumClassesV2]
) const {
    if (!loaded_ || model_version_ != kSmbdVersionV2) return false;
    const int32_t n = static_cast<int32_t>(raw_ascii.size());
    if (n <= 0 || n > static_cast<int32_t>(max_window_len_)) return false;
    arena.reserveForV2(n, d_model_, raw_in_dim_v2_, num_heads_, sm_.d_span);
    int32_t cur_off = 0, seq_len = 0;
    fillWindowFeaturesV2(left_ctx_utf8, raw_ascii, 0, opts, arena, cur_off, seq_len);
    out_s_span.resize(static_cast<size_t>(n) * n * kNumClassesV2);
    out_t_gap.resize(static_cast<size_t>(std::max(0, n - 1)) * 9u);
    if (!runConformerV2Window(cur_off, seq_len, n, opts, arena, out_s_span.data(), out_t_gap.data())) {
        return false;
    }
    for (uint32_t c = 0; c < kNumClassesV2; ++c) {
        out_sb[c] = sm_.sb[c];
        out_eb[c] = sm_.eb[c];
    }
    return true;
}

} // namespace converter_native::boundary
