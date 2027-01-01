#include "meltype_boundary_native.h"

#include <algorithm>
#include <atomic>
#include <cassert>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <new>
#include <random>
#include <string>
#include <thread>
#include <vector>

using namespace converter_native::meltype;

// Global allocation counter for verifying zero heap allocations during segment()
static std::atomic<int64_t> g_alloc_count{0};
static std::atomic<bool> g_track_allocs{false};

void* operator new(std::size_t sz) {
    if (g_track_allocs.load(std::memory_order_relaxed)) {
        g_alloc_count.fetch_add(1, std::memory_order_relaxed);
    }
    void* p = std::malloc(sz ? sz : 1);
    if (!p) throw std::bad_alloc();
    return p;
}
void operator delete(void* p) noexcept { std::free(p); }
void operator delete(void* p, std::size_t) noexcept { std::free(p); }

static uint32_t readU32(const uint8_t* p) {
    uint32_t v = 0;
    std::memcpy(&v, p, 4);
    return v;
}
static uint16_t readU16(const uint8_t* p) {
    uint16_t v = 0;
    std::memcpy(&v, p, 2);
    return v;
}

static bool hasSpan(const std::vector<SpanResult>& spans, int32_t s, int32_t e, SpanLang lang) {
    for (const auto& sp : spans) {
        if (sp.start == s && sp.end == e && sp.lang == lang) return true;
    }
    return false;
}

static std::string formatSpans(std::string_view raw, const std::vector<SpanResult>& spans) {
    std::string out;
    for (size_t i = 0; i < spans.size(); ++i) {
        const auto& sp = spans[i];
        if (i) out += " | ";
        out.append(raw.substr(static_cast<size_t>(sp.start), static_cast<size_t>(sp.end - sp.start)));
        out += (sp.lang == SpanLang::EN) ? ":EN" : (sp.lang == SpanLang::RO ? ":RO" : ":SYM");
        if (sp.locked_by_hard_rule) out += "*";
    }
    return out;
}

static void assertTrue(bool cond, const std::string& msg) {
    if (!cond) {
        std::cerr << "[FAIL] " << msg << "\n";
        std::exit(1);
    }
}

static int runTests(const char* smbd_path, const char* parity_path, int fuzz_iters) {
    std::cout << "[test] Loading SMBD: " << smbd_path << "\n";
    std::ifstream ifs(smbd_path, std::ios::binary | std::ios::ate);
    assertTrue(static_cast<bool>(ifs), "Failed to open SMBD file");
    const std::streamsize fsz = ifs.tellg();
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> raw_bytes(static_cast<size_t>(fsz));
    assertTrue(static_cast<bool>(ifs.read(reinterpret_cast<char*>(raw_bytes.data()), fsz)), "Failed reading SMBD");

    // 1. Corruption & truncation rejection
    {
        MeltypeBoundaryEngine bad;
        assertTrue(!bad.loadFromMemory(nullptr, 0), "null load must fail");
        assertTrue(!bad.loadFromMemory(raw_bytes.data(), raw_bytes.size() / 2), "truncated load must fail");
        std::vector<uint8_t> flipped = raw_bytes;
        flipped[flipped.size() - 1] ^= 0xFFu;
        assertTrue(!bad.loadFromMemory(flipped.data(), flipped.size()), "CRC-corrupted load must fail");
        std::cout << "[PASS] 1. Header / CRC32 / truncation validation\n";
    }

    // 2. Load real engine
    MeltypeBoundaryEngine engine;
    assertTrue(engine.loadFromMemory(raw_bytes.data(), raw_bytes.size()), "Failed loading valid SMBD");
    std::cout << "[info] Loaded d_model=" << engine.dModel() << " layers=" << engine.numLayers()
              << " rule_only=" << engine.isRuleOnly() << " en_words=" << engine.enLexicon().numWords()
              << " ja_words=" << engine.jaLexicon().numWords() << " temp=" << engine.temperature() << "\n";

    if (engine.hasLexicon()) {
        uint8_t meta = 0;
        const std::string g = "google";
        int32_t wid = engine.enLexicon().exactLookup(reinterpret_cast<const uint8_t*>(g.data()), g.size(), &meta);
        assertTrue(wid >= 0, "google must exist in EN LOUDS");
        assertTrue(engine.canonicalForEnWord("google") == "Google", "canonical google -> Google");
        assertTrue(engine.canonicalForEnWord("github") == "GitHub", "canonical github -> GitHub");
        assertTrue(engine.canonicalForEnWord("wi-fi") == "Wi-Fi", "canonical wi-fi -> Wi-Fi");
        std::cout << "[PASS] 2. LOUDS & Canonical lookups\n";
    }

    ScratchArena arena;
    arena.reserveFor(kMaxRawLen, engine.dModel());
    SegmentResult res;
    SegmentResult res_scalar;

    // 3. PyTorch <-> C++ parity & NEON vs Scalar bit-exactness
    if (parity_path && std::strlen(parity_path) > 0 && !engine.isRuleOnly()) {
        std::ifstream pfs(parity_path, std::ios::binary | std::ios::ate);
        assertTrue(static_cast<bool>(pfs), "Failed opening parity_vectors.bin");
        const std::streamsize psz = pfs.tellg();
        pfs.seekg(0, std::ios::beg);
        std::vector<uint8_t> pbuf(static_cast<size_t>(psz));
        assertTrue(static_cast<bool>(pfs.read(reinterpret_cast<char*>(pbuf.data()), psz)), "Failed reading parity");
        assertTrue(pbuf.size() >= 12 && std::memcmp(pbuf.data(), "PAR1", 4) == 0, "Bad PAR1 magic");
        const uint32_t count = readU32(pbuf.data() + 4);
        const uint32_t ntags = readU32(pbuf.data() + 8);
        assertTrue(ntags == kNumTags, "Parity num_tags mismatch");

        size_t pos = 12;
        float max_logit_diff = 0.0f;
        uint32_t worst_idx = 0;
        std::string worst_ctx;
        std::string worst_raw;
        double sum_abs_logit_diff = 0.0;
        uint64_t total_logits = 0;
        float max_neon_scalar_diff = 0.0f;
        uint32_t exact_tag_matches = 0;
        uint32_t total_chars = 0;
        uint32_t exact_chars = 0;

        for (uint32_t i = 0; i < count; ++i) {
            const uint16_t clen = readU16(pbuf.data() + pos); pos += 2;
            std::string_view ctx(reinterpret_cast<const char*>(pbuf.data() + pos), clen); pos += clen;
            const uint16_t rlen = readU16(pbuf.data() + pos); pos += 2;
            std::string_view raw(reinterpret_cast<const char*>(pbuf.data() + pos), rlen); pos += rlen;
            const float* exp_em = reinterpret_cast<const float*>(pbuf.data() + pos);
            pos += static_cast<size_t>(rlen) * kNumTags * 4;
            const uint8_t* exp_tags = pbuf.data() + pos;
            pos += rlen;

            SegmentOptions opts;
            opts.compute_top2 = false;
            assertTrue(engine.segment(ctx, raw, opts, arena, res, /*export_emissions=*/true), "segment failed");
            opts.force_scalar_for_test = true;
            assertTrue(engine.segment(ctx, raw, opts, arena, res_scalar, /*export_emissions=*/true), "scalar segment failed");

            for (size_t j = 0; j < static_cast<size_t>(rlen) * kNumTags; ++j) {
                float exp_v = 0.0f;
                std::memcpy(&exp_v, pbuf.data() + (pos - rlen - static_cast<size_t>(rlen) * kNumTags * 4) + j * 4, 4);
                const float diff = std::fabs(res.emissions[j] - exp_v);
                if (diff > max_logit_diff) {
                    max_logit_diff = diff;
                    worst_idx = i;
                    worst_ctx = std::string(ctx);
                    worst_raw = std::string(raw);
                }
                sum_abs_logit_diff += static_cast<double>(diff);
                ++total_logits;
                const float ns_diff = std::fabs(res.emissions[j] - res_scalar.emissions[j]);
                if (ns_diff > max_neon_scalar_diff) max_neon_scalar_diff = ns_diff;
            }
            (void)exp_em;

            bool all_ok = (res.top1_tags.size() == rlen);
            for (uint32_t j = 0; j < rlen; ++j) {
                ++total_chars;
                if (res.top1_tags[j] == exp_tags[j]) ++exact_chars;
                else all_ok = false;
            }
            if (all_ok) ++exact_tag_matches;
        }
        const float seq_acc = static_cast<float>(exact_tag_matches) / std::max(1u, count);
        const float ch_acc = static_cast<float>(exact_chars) / std::max(1u, total_chars);
        const float mean_abs_diff = static_cast<float>(sum_abs_logit_diff / std::max<uint64_t>(1, total_logits));
        std::cout << "[info] 3. Parity count=" << count
                  << " mean_abs_logit_diff=" << mean_abs_diff
                  << " max_logit_diff=" << max_logit_diff
                  << " neon_vs_scalar_diff=" << max_neon_scalar_diff
                  << " seq_match=" << (seq_acc * 100.0f) << "% char_match=" << (ch_acc * 100.0f) << "%\n";
        if (max_logit_diff > 1e-4f) {
            std::cerr << "[warn] Worst parity mismatch idx=" << worst_idx
                      << " diff=" << max_logit_diff
                      << " ctx='" << worst_ctx << "' raw='" << worst_raw << "'\n";
        }
        assertTrue(mean_abs_diff < 1e-5f, "mean_abs_logit_diff exceeded 1e-5");
        assertTrue(max_logit_diff < 1e-3f, "max_logit_diff exceeded 1e-3");
        assertTrue(max_neon_scalar_diff == 0.0f, "NEON vs Scalar not bit-exact");
        assertTrue(seq_acc == 1.0f, "Parity exact sequence agreement below 100%");
        assertTrue(ch_acc == 1.0f, "Parity char agreement below 100%");
        std::cout << "[PASS] 3. Strict parity gates passed (max<1e-3, mean<1e-5, seq/char=100%)\n";
    }

    // 4. Gate G6: Dynamic Rules (HARD/SOFT, 2-guard scopes, adjacent HARD, 1-char HARD, c++/wi-fi)
    {
        std::vector<DynamicRuleEntry> rules = {
            {"sumire", SpanLang::EN, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 100, "Sumire"},
            {"home",   SpanLang::RO, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 100, ""},
            {"git",    SpanLang::EN, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 100, "git"},
            {"go",     SpanLang::EN, RuleStrength::HARD, RuleMatchScope::EXACT_ONLY, 0.0f, 100, "go"},
            {"ai",     SpanLang::EN, RuleStrength::HARD, RuleMatchScope::EXACT_ONLY, 0.0f, 100, "AI"},
            {"c++",    SpanLang::EN, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 100, "C++"},
            {"wi-fi",  SpanLang::EN, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 100, "Wi-Fi"},
            {"q",      SpanLang::RO, RuleStrength::HARD, RuleMatchScope::ANY_SUBSTRING, 0.0f, 50, ""},
            {"ktv4",   SpanLang::EN, RuleStrength::HARD, RuleMatchScope::ANY_SUBSTRING, 0.0f, 100, "KTV4"},
            {"softtok", SpanLang::EN, RuleStrength::SOFT, RuleMatchScope::SEGMENT_BOUNDARY, 5.5f, 90, ""},
        };
        engine.setDynamicRules(rules);
        assertTrue(engine.dynamicRuleCount() == rules.size(), "rule count mismatch");

        SegmentOptions opts;
        auto check = [&](const char* raw) {
            assertTrue(engine.segment("", raw, opts, arena, res), std::string("seg failed: ") + raw);
        };

        // sumirede -> [0..6) EN*
        check("sumirede");
        assertTrue(hasSpan(res.top1_spans, 0, 6, SpanLang::EN), "sumirede failed: " + formatSpans("sumirede", res.top1_spans));
        // watashinosumire -> [9..15) EN*
        check("watashinosumire");
        assertTrue(hasSpan(res.top1_spans, 9, 15, SpanLang::EN), "watashinosumire failed: " + formatSpans("watashinosumire", res.top1_spans));
        // homegamen -> [0..4) RO*
        check("homegamen");
        assertTrue(hasSpan(res.top1_spans, 0, 4, SpanLang::RO), "homegamen HARD_RO failed: " + formatSpans("homegamen", res.top1_spans));
        // gitni -> [0..3) EN*
        check("gitni");
        assertTrue(hasSpan(res.top1_spans, 0, 3, SpanLang::EN), "gitni failed: " + formatSpans("gitni", res.top1_spans));
        // Guard 1: digital / githubde / legit must NOT split out "git" as locked HARD span when EN LOUDS is present
        if (engine.hasLexicon()) {
            check("digital");
            for (const auto& sp : res.top1_spans) {
                assertTrue(!(sp.locked_by_hard_rule && sp.end - sp.start == 3), "digital falsely locked by git rule!");
            }
            check("githubde");
            for (const auto& sp : res.top1_spans) {
                assertTrue(!(sp.locked_by_hard_rule && sp.start == 0 && sp.end == 3), "githubde falsely locked by git rule!");
            }
            check("legit");
            for (const auto& sp : res.top1_spans) {
                assertTrue(!(sp.locked_by_hard_rule && sp.end - sp.start == 3), "legit falsely locked by git rule!");
            }
        }
        // Guard 2: nagita must NOT trigger git HARD rule
        check("nagita");
        for (const auto& sp : res.top1_spans) {
            assertTrue(!sp.locked_by_hard_rule, "nagita falsely locked by git rule!");
        }
        // EXACT_ONLY: go/ai fire standalone, NOT inside nihongo / kaigi
        check("go");
        assertTrue(hasSpan(res.top1_spans, 0, 2, SpanLang::EN), "standalone go failed");
        check("nihongo");
        for (const auto& sp : res.top1_spans) assertTrue(!sp.locked_by_hard_rule, "nihongo falsely locked by go!");
        check("kaigi");
        for (const auto& sp : res.top1_spans) assertTrue(!sp.locked_by_hard_rule, "kaigi falsely locked by ai!");
        // Adjacent HARD rules stay separate AND both remain locked (sumire + git)
        check("sumiregit");
        bool sumire_locked = false;
        bool git_locked = false;
        for (const auto& sp : res.top1_spans) {
            if (sp.start == 0 && sp.end == 6 && sp.lang == SpanLang::EN && sp.locked_by_hard_rule) sumire_locked = true;
            if (sp.start == 6 && sp.end == 9 && sp.lang == SpanLang::EN && sp.locked_by_hard_rule) git_locked = true;
        }
        assertTrue(sumire_locked && git_locked,
                   "adjacent HARD merged or unlocked: " + formatSpans("sumiregit", res.top1_spans));
        // Symbols in rule key: c++, wi-fi, ANY_SUBSTRING ktv4, 1-char HARD 'q'
        check("c++de");
        assertTrue(hasSpan(res.top1_spans, 0, 3, SpanLang::EN), "c++de failed");
        check("wi-figa");
        assertTrue(hasSpan(res.top1_spans, 0, 5, SpanLang::EN), "wi-figa failed");
        check("myktv4model");
        assertTrue(hasSpan(res.top1_spans, 2, 6, SpanLang::EN), "myktv4model failed");
        check("abcqdef");
        assertTrue(hasSpan(res.top1_spans, 3, 4, SpanLang::RO), "1-char HARD 'q' failed");

        // SOFT rule exact score-bonus & zero partial-bonus leakage test:
        // Use "jjjjjj" (no EN dict substrings) so single-span exact delta == +5.5 is checked cleanly,
        // and verify partial prefix "jjj" receives exactly 0.0 bonus.
        {
            engine.setDynamicRules({});
            SegmentResult base_full, base_part, soft_full, soft_part;
            assertTrue(engine.segment("", "jjjjjj", opts, arena, base_full), "base jjjjjj failed");
            assertTrue(engine.segment("", "jjj", opts, arena, base_part), "base jjj failed");
            const SpanLang win_lang = (base_full.top1_spans.front().lang == SpanLang::EN) ? SpanLang::EN : SpanLang::RO;
            engine.setDynamicRules({
                {"jjjjjj", win_lang, RuleStrength::SOFT, RuleMatchScope::SEGMENT_BOUNDARY, 5.5f, 90, ""},
            });
            assertTrue(engine.segment("", "jjjjjj", opts, arena, soft_full), "soft jjjjjj failed");
            assertTrue(engine.segment("", "jjj", opts, arena, soft_part), "soft partial jjj failed");
            const float full_delta = soft_full.top1_score - base_full.top1_score;
            const float part_delta = soft_part.top1_score - base_part.top1_score;
            if (base_full.top1_spans.size() == 1) {
                assertTrue(std::fabs(full_delta - 5.5f) < 1e-3f,
                           "SOFT exact span bonus mismatch: delta=" + std::to_string(full_delta));
            } else {
                assertTrue(full_delta > 0.0f && full_delta <= 5.501f,
                           "SOFT bounded span bonus out of range: delta=" + std::to_string(full_delta));
            }
            assertTrue(std::fabs(part_delta) < 1e-5f,
                       "SOFT leaked bonus to partial prefix: delta=" + std::to_string(part_delta));
            assertTrue(soft_full.top1_spans.front().matched_rule_index >= 0,
                       "SOFT rule did not attach matched_rule_index on exact span");
        }

        // Cooperative cancellation check
        std::atomic<int64_t> cancel_rev{2};
        SegmentOptions copts;
        copts.cancel_revision = &cancel_rev;
        copts.expected_revision = 1;
        if (!engine.isRuleOnly()) {
            assertTrue(!engine.segment("", "kyouhagoogledekensaku", copts, arena, res) && res.cancelled,
                       "Expected cooperative cancellation");
        }
        std::cout << "[PASS] 4. Gate G6 Dynamic rules, 2-guard scope safety, adjacent HARD, symbols, cancel\n";
    }

    // 5. Long input sliding window (L=120, L=240)
    {
        engine.setDynamicRules({});
        std::string s120;
        while (s120.size() < 120) s120 += "kyouhagoogledekensaku";
        s120.resize(120);
        SegmentOptions opts;
        assertTrue(engine.segment("", s120, opts, arena, res), "L=120 failed");
        assertTrue(res.top1_tags.size() == 120, "L=120 tag size mismatch");
        std::string s240 = s120 + s120;
        assertTrue(engine.segment("", s240, opts, arena, res), "L=240 failed");
        assertTrue(res.top1_tags.size() == 240, "L=240 tag size mismatch");
        std::cout << "[PASS] 5. Long input sliding window (L=120, L=240)\n";
    }

    // 6. Fuzz test: random overlapping HARD/SOFT rules + RCU concurrent swap
    {
        std::mt19937 rng(20261231u);
        const char alpha[] = "abcdefghijklmnopqrstuvwxyz0123456789-_+/.' ";
        const int alpha_len = static_cast<int>(sizeof(alpha) - 1);
        std::atomic<bool> stop_writer{false};
        std::thread writer([&]() {
            int iter = 0;
            while (!stop_writer.load(std::memory_order_relaxed)) {
                std::vector<DynamicRuleEntry> rs;
                for (int k = 0; k < 12; ++k) {
                    std::string key;
                    int kl = 1 + (iter + k) % 6;
                    for (int c = 0; c < kl; ++c) key.push_back(static_cast<char>('a' + ((iter + k + c) % 26)));
                    rs.push_back({key, (k % 2 == 0) ? SpanLang::EN : SpanLang::RO,
                                  (k % 3 == 0) ? RuleStrength::HARD : RuleStrength::SOFT,
                                  RuleMatchScope::ANY_SUBSTRING, 3.0f, iter, ""});
                }
                engine.setDynamicRules(rs);
                ++iter;
            }
        });

        SegmentOptions opts;
        for (int it = 0; it < fuzz_iters; ++it) {
            const int len = 1 + static_cast<int>(rng() % 180);
            std::string s;
            s.reserve(static_cast<size_t>(len));
            for (int c = 0; c < len; ++c) s.push_back(alpha[rng() % static_cast<uint32_t>(alpha_len)]);
            assertTrue(engine.segment("こんにちは ", s, opts, arena, res), "fuzz segment failed");
            assertTrue(res.top1_tags.size() == static_cast<size_t>(len), "fuzz tag len mismatch");
            assertTrue(std::isfinite(res.top1_score), "fuzz non-finite top1 score (deadlock!)");
            int32_t cov = 0;
            for (const auto& sp : res.top1_spans) {
                assertTrue(sp.start == cov && sp.end > sp.start && sp.end <= len, "fuzz span continuity broken");
                cov = sp.end;
            }
            assertTrue(cov == len, "fuzz span coverage incomplete");
        }
        stop_writer.store(true, std::memory_order_relaxed);
        writer.join();
        engine.setDynamicRules({});
        std::cout << "[PASS] 6. " << fuzz_iters << "-case overlap fuzz + concurrent RCU rule swap\n";
    }

    // 7. Zero heap allocation & latency benchmark
    {
        SegmentOptions opts;
        opts.compute_top2 = true;
        const char* sample24 = "kyouhagoogledekensakusur";
        const char* sample64 = "kyouhagoogledekensakushitegithubniPRwodashitedockerdeugokasudesu";
        // Warmup
        for (int i = 0; i < 20; ++i) {
            engine.segment("今日は", sample24, opts, arena, res);
            engine.segment("今日は", sample64, opts, arena, res);
        }
        // Check zero allocations (with active rules too!)
        engine.setDynamicRules({
            {"sumire", SpanLang::EN, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 1, "Sumire"},
            {"git", SpanLang::EN, RuleStrength::HARD, RuleMatchScope::SEGMENT_BOUNDARY, 0.0f, 1, "git"},
        });
        engine.segment("今日は", "sumiredegitniokuru", opts, arena, res);
        g_alloc_count.store(0, std::memory_order_relaxed);
        g_track_allocs.store(true, std::memory_order_relaxed);
        for (int i = 0; i < 50; ++i) {
            engine.segment("今日は", "sumiredegitniokuru", opts, arena, res);
        }
        g_track_allocs.store(false, std::memory_order_relaxed);
        const int64_t allocs = g_alloc_count.load(std::memory_order_relaxed);
        std::cout << "[info] Heap allocs in 50 steady-state segment() calls (with dynamic rules): " << allocs << "\n";
        assertTrue(allocs == 0, "Expected 0 heap allocations in steady-state segment()");

        auto bench = [&](const char* label, const char* s, int reps) {
            std::vector<double> us;
            us.reserve(static_cast<size_t>(reps));
            for (int i = 0; i < reps; ++i) {
                const auto t0 = std::chrono::steady_clock::now();
                engine.segment("今日は", s, opts, arena, res);
                const auto t1 = std::chrono::steady_clock::now();
                us.push_back(std::chrono::duration<double, std::micro>(t1 - t0).count());
            }
            std::sort(us.begin(), us.end());
            std::cout << "[bench] " << label
                      << " p50=" << us[static_cast<size_t>(reps * 0.50)] << "us"
                      << " p95=" << us[static_cast<size_t>(reps * 0.95)] << "us"
                      << " p99=" << us[static_cast<size_t>(reps * 0.99)] << "us\n";
        };
        bench("L=24 (with Top-2 + rules)", sample24, 200);
        bench("L=64 (with Top-2 + rules)", sample64, 200);
        std::cout << "[PASS] 7. Zero-alloc & latency benchmark\n";
    }

    std::cout << "ALL TESTS PASSED\n";
    return 0;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        std::cerr << "Usage: " << argv[0] << " <model.smbd> [parity_vectors.bin] [fuzz_iters]\n";
        return 2;
    }
    const char* parity = (argc >= 3) ? argv[2] : nullptr;
    const int fuzz_iters = (argc >= 4) ? std::atoi(argv[3]) : 2000;
    return runTests(argv[1], parity, fuzz_iters);
}
