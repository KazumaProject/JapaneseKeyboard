#include "romaji_english_boundary_native.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <string>
#include <unistd.h>
#include <vector>

#if defined(__APPLE__)
#include <mach/mach.h>
static int64_t currentRssBytes() {
    mach_task_basic_info info;
    mach_msg_type_number_t count = MACH_TASK_BASIC_INFO_COUNT;
    if (task_info(mach_task_self(), MACH_TASK_BASIC_INFO, reinterpret_cast<task_info_t>(&info), &count) == KERN_SUCCESS) {
        return static_cast<int64_t>(info.resident_size);
    }
    return -1;
}
#elif defined(__linux__)
static int64_t currentRssBytes() {
    std::ifstream ifs("/proc/self/statm");
    long total = 0, rss = 0;
    if (ifs >> total >> rss) return static_cast<int64_t>(rss) * sysconf(_SC_PAGESIZE);
    return -1;
}
#else
static int64_t currentRssBytes() { return -1; }
#endif

using namespace converter_native::boundary;

namespace {

uint32_t readU32(std::ifstream& ifs) {
    uint32_t v = 0;
    ifs.read(reinterpret_cast<char*>(&v), sizeof(v));
    return v;
}

float readF32(std::ifstream& ifs) {
    float v = 0.0f;
    ifs.read(reinterpret_cast<char*>(&v), sizeof(v));
    return v;
}

std::string fmtSpans(const std::string& raw, const std::vector<SpanResult>& spans) {
    std::string out;
    for (size_t i = 0; i < spans.size(); ++i) {
        if (i) out += "|";
        const auto& sp = spans[i];
        out += raw.substr(static_cast<size_t>(sp.start), static_cast<size_t>(sp.end - sp.start));
        out += (sp.lang == SpanLang::EN ? ":EN" : (sp.lang == SpanLang::RO ? ":RO" : ":SYM"));
        if (sp.locked_by_hard_rule) out += "*";
    }
    return out;
}

int runParity(const RomajiEnglishBoundaryEngine& eng, const char* parity_path) {
    std::ifstream ifs(parity_path, std::ios::binary);
    if (!ifs) {
        std::fprintf(stderr, "FAIL: cannot open parity file %s\n", parity_path);
        return 1;
    }
    const uint32_t magic = readU32(ifs);
    const uint32_t ver = readU32(ifs);
    const uint32_t n_samples = readU32(ifs);
    const uint32_t n_classes = readU32(ifs);
    if (magic != 0x50563242u || ver != 2u || n_classes != kNumClassesV2) {
        std::fprintf(stderr, "FAIL: bad parity header magic=%#x ver=%u classes=%u\n", magic, ver, n_classes);
        return 1;
    }

    ScratchArena arena;
    SegmentResult res_neon, res_scalar;
    SegmentOptions opts_neon, opts_scalar;
    opts_neon.compute_top2 = true;
    opts_neon.compute_marginals = true;
    opts_scalar.compute_top2 = true;
    opts_scalar.compute_marginals = true;
    opts_scalar.force_scalar_for_test = true;

    double max_pot_diff = 0.0, sum_pot_diff = 0.0;
    size_t cnt_pot = 0;
    double max_cp_diff = 0.0, max_bp_diff = 0.0, max_ns_diff = 0.0;
    uint32_t top1_exact = 0, top2_exact = 0, neon_scalar_exact = 0;

    std::vector<float> cpp_ss, cpp_tg;
    float cpp_sb[3], cpp_eb[3];

    for (uint32_t si = 0; si < n_samples; ++si) {
        const uint32_t ctx_len = readU32(ifs);
        std::string ctx(ctx_len, '\0');
        if (ctx_len) ifs.read(&ctx[0], ctx_len);
        const uint32_t raw_len = readU32(ifs);
        std::string raw(raw_len, '\0');
        if (raw_len) ifs.read(&raw[0], raw_len);

        const uint32_t nt1 = readU32(ifs);
        std::vector<SpanResult> ref_t1(nt1);
        for (uint32_t i = 0; i < nt1; ++i) {
            ref_t1[i].start = static_cast<int32_t>(readU32(ifs));
            ref_t1[i].end = static_cast<int32_t>(readU32(ifs));
            ref_t1[i].lang = static_cast<SpanLang>(readU32(ifs));
        }
        const uint32_t nt2 = readU32(ifs);
        std::vector<SpanResult> ref_t2(nt2);
        for (uint32_t i = 0; i < nt2; ++i) {
            ref_t2[i].start = static_cast<int32_t>(readU32(ifs));
            ref_t2[i].end = static_cast<int32_t>(readU32(ifs));
            ref_t2[i].lang = static_cast<SpanLang>(readU32(ifs));
        }
        const float ref_sc1 = readF32(ifs);
        const float ref_sc2 = readF32(ifs);
        (void)ref_sc1; (void)ref_sc2;

        std::vector<float> ref_cp(static_cast<size_t>(raw_len) * 3u);
        if (!ref_cp.empty()) ifs.read(reinterpret_cast<char*>(ref_cp.data()), static_cast<std::streamsize>(ref_cp.size() * 4));
        std::vector<float> ref_bp(static_cast<size_t>(raw_len > 0 ? raw_len - 1 : 0));
        if (!ref_bp.empty()) ifs.read(reinterpret_cast<char*>(ref_bp.data()), static_cast<std::streamsize>(ref_bp.size() * 4));
        std::vector<float> ref_ss(static_cast<size_t>(raw_len) * raw_len * 3u);
        if (!ref_ss.empty()) ifs.read(reinterpret_cast<char*>(ref_ss.data()), static_cast<std::streamsize>(ref_ss.size() * 4));
        std::vector<float> ref_tg(static_cast<size_t>(raw_len > 0 ? raw_len - 1 : 0) * 9u);
        if (!ref_tg.empty()) ifs.read(reinterpret_cast<char*>(ref_tg.data()), static_cast<std::streamsize>(ref_tg.size() * 4));

        if (!eng.computeRawPotentialsV2(ctx, raw, opts_neon, arena, cpp_ss, cpp_tg, cpp_sb, cpp_eb)) {
            std::fprintf(stderr, "FAIL: computeRawPotentialsV2 failed on sample %u (%s)\n", si, raw.c_str());
            return 1;
        }
        for (size_t i = 0; i < ref_ss.size(); ++i) {
            // Only compare upper triangle (s <= e)
            const size_t cell = i / 3u;
            const size_t s_idx = cell / raw_len;
            const size_t e_idx = cell % raw_len;
            if (s_idx > e_idx) continue;
            const double d = std::fabs(static_cast<double>(cpp_ss[i]) - static_cast<double>(ref_ss[i]));
            if (d > max_pot_diff) max_pot_diff = d;
            sum_pot_diff += d;
            ++cnt_pot;
        }
        for (size_t i = 0; i < ref_tg.size(); ++i) {
            const double d = std::fabs(static_cast<double>(cpp_tg[i]) - static_cast<double>(ref_tg[i]));
            if (d > max_pot_diff) max_pot_diff = d;
            sum_pot_diff += d;
            ++cnt_pot;
        }

        if (!eng.segment(ctx, raw, opts_neon, arena, res_neon, false) ||
            !eng.segment(ctx, raw, opts_scalar, arena, res_scalar, false)) {
            std::fprintf(stderr, "FAIL: segment failed on sample %u\n", si);
            return 1;
        }

        auto eqSpans = [](const std::vector<SpanResult>& a, const std::vector<SpanResult>& b) -> bool {
            if (a.size() != b.size()) return false;
            for (size_t i = 0; i < a.size(); ++i) {
                if (a[i].start != b[i].start || a[i].end != b[i].end || a[i].lang != b[i].lang) return false;
            }
            return true;
        };
        if (eqSpans(res_neon.top1_spans, ref_t1)) {
            ++top1_exact;
        } else {
            std::fprintf(stderr, "TOP1 MISMATCH #%u ctx='%s' raw='%s' ref=%s cpp=%s\n",
                         si, ctx.c_str(), raw.c_str(), fmtSpans(raw, ref_t1).c_str(), fmtSpans(raw, res_neon.top1_spans).c_str());
        }
        if (eqSpans(res_neon.top2_spans, ref_t2)) {
            ++top2_exact;
        } else {
            std::fprintf(stderr, "TOP2 MISMATCH #%u ctx='%s' raw='%s' ref=%s cpp=%s\n",
                         si, ctx.c_str(), raw.c_str(), fmtSpans(raw, ref_t2).c_str(), fmtSpans(raw, res_neon.top2_spans).c_str());
        }
        if (eqSpans(res_neon.top1_spans, res_scalar.top1_spans)) {
            ++neon_scalar_exact;
        }
        for (size_t i = 0; i < ref_cp.size(); ++i) {
            const double d = std::fabs(static_cast<double>(res_neon.char_lang_probs[i]) - static_cast<double>(ref_cp[i]));
            if (d > max_cp_diff) max_cp_diff = d;
            const double dn = std::fabs(static_cast<double>(res_neon.char_lang_probs[i]) - static_cast<double>(res_scalar.char_lang_probs[i]));
            if (dn > max_ns_diff) max_ns_diff = dn;
        }
        for (size_t i = 0; i < ref_bp.size(); ++i) {
            const double d = std::fabs(static_cast<double>(res_neon.boundary_probs[i]) - static_cast<double>(ref_bp[i]));
            if (d > max_bp_diff) max_bp_diff = d;
        }
        // Check marginal invariants
        for (uint32_t t = 0; t < raw_len; ++t) {
            const float sum_c = res_neon.char_lang_probs[t * 3u] + res_neon.char_lang_probs[t * 3u + 1u] + res_neon.char_lang_probs[t * 3u + 2u];
            if (std::fabs(sum_c - 1.0f) > 1e-3f) {
                std::fprintf(stderr, "FAIL: char_lang_probs sum=%.5f != 1.0 on sample %u t=%u\n", sum_c, si, t);
                return 1;
            }
        }
        for (float bp : res_neon.boundary_probs) {
            if (!(bp >= -1e-5f && bp <= 1.00001f)) {
                std::fprintf(stderr, "FAIL: boundary_prob out of range %.5f\n", bp);
                return 1;
            }
        }
    }

    const double mean_pot_diff = cnt_pot ? (sum_pot_diff / static_cast<double>(cnt_pot)) : 0.0;
    std::printf(
        "[PARITY] samples=%u top1=%u/%u top2=%u/%u neon_vs_scalar=%u/%u "
        "max_pot_diff=%.6g mean_pot_diff=%.6g max_cp_diff=%.6g max_bp_diff=%.6g max_ns_diff=%.6g\n",
        n_samples, top1_exact, n_samples, top2_exact, n_samples, neon_scalar_exact, n_samples,
        max_pot_diff, mean_pot_diff, max_cp_diff, max_bp_diff, max_ns_diff
    );
    if (top1_exact != n_samples || top2_exact != n_samples || neon_scalar_exact != n_samples ||
        max_pot_diff >= 1e-3 || mean_pot_diff >= 1e-5 || max_cp_diff >= 1e-3 || max_bp_diff >= 1e-3 || max_ns_diff >= 1e-4) {
        std::fprintf(stderr, "FAIL: strict parity thresholds exceeded!\n");
        return 1;
    }
    return 0;
}

int runEdgeCases(const char* model_path) {
    RomajiEnglishBoundaryEngine eng;
    if (!eng.loadFromFileMapped(model_path)) {
        std::fprintf(stderr, "FAIL: loadFromFileMapped failed on %s\n", model_path);
        return 1;
    }
    // Check canonical standalone lookup (works with 0 LOUDS!)
    if (eng.canonicalForEnWord("github") != "GitHub") {
        std::fprintf(stderr, "FAIL: canonicalForEnWord('github') failed\n");
        return 1;
    }

    ScratchArena arena;
    SegmentResult res;
    SegmentOptions opts;
    opts.compute_top2 = true;
    opts.compute_marginals = true;

    // 1. 96-char pure string (no deadlock!)
    std::string s96(96, 'a');
    if (!eng.segment("こんにちは", s96, opts, arena, res) || res.top1_spans.empty()) {
        std::fprintf(stderr, "FAIL: 96-char single window failed\n");
        return 1;
    }
    if (res.boundary_probs.size() != 95 || res.char_lang_probs.size() != 96 * 3) {
        std::fprintf(stderr, "FAIL: 96-char marginal sizes wrong\n");
        return 1;
    }

    // 2. 200-char sliding window
    std::string s200;
    for (int i = 0; i < 20; ++i) s200 += (i % 2 == 0) ? "kyouhagith" : "ubnipushsu";
    if (!eng.segment("", s200, opts, arena, res) || res.top1_spans.empty()) {
        std::fprintf(stderr, "FAIL: 200-char sliding window failed\n");
        return 1;
    }
    if (res.top1_spans.front().start != 0 || res.top1_spans.back().end != 200) {
        std::fprintf(stderr, "FAIL: 200-char spans don't cover [0, 200)\n");
        return 1;
    }
    if (res.boundary_probs.size() != 199 || res.char_lang_probs.size() != 200 * 3) {
        std::fprintf(stderr, "FAIL: 200-char marginal sizes wrong\n");
        return 1;
    }

    // 3. Adjacent same-language HARD rules (RO+RO & EN+EN) — must NOT deadlock!
    std::vector<DynamicRuleEntry> rules;
    rules.push_back(DynamicRuleEntry{"sumire", SpanLang::RO, RuleStrength::HARD, RuleMatchScope::ANY_SUBSTRING, 0.0f, 100, "Sumire"});
    rules.push_back(DynamicRuleEntry{"desu", SpanLang::RO, RuleStrength::HARD, RuleMatchScope::ANY_SUBSTRING, 0.0f, 101, ""});
    rules.push_back(DynamicRuleEntry{"mytool", SpanLang::EN, RuleStrength::HARD, RuleMatchScope::ANY_SUBSTRING, 0.0f, 102, ""});
    rules.push_back(DynamicRuleEntry{"cli", SpanLang::EN, RuleStrength::HARD, RuleMatchScope::ANY_SUBSTRING, 0.0f, 103, "CLI"});
    eng.setDynamicRules(rules);

    if (!eng.segment("", "sumiredesu", opts, arena, res) || res.top1_spans.size() != 2 ||
        res.top1_spans[0].lang != SpanLang::RO || !res.top1_spans[0].locked_by_hard_rule ||
        res.top1_spans[1].lang != SpanLang::RO || !res.top1_spans[1].locked_by_hard_rule) {
        std::fprintf(stderr, "FAIL: adjacent RO+RO HARD rules failed: %s\n", fmtSpans("sumiredesu", res.top1_spans).c_str());
        return 1;
    }
    if (!eng.segment("", "mytoolcli", opts, arena, res) || res.top1_spans.size() != 2 ||
        res.top1_spans[0].lang != SpanLang::EN || res.top1_spans[1].lang != SpanLang::EN) {
        std::fprintf(stderr, "FAIL: adjacent EN+EN HARD rules failed: %s\n", fmtSpans("mytoolcli", res.top1_spans).c_str());
        return 1;
    }
    // HARD rule embedded inside free text (same-class neighbor continuity)
    if (!eng.segment("", "koresumiredayo", opts, arena, res) || res.top1_spans.empty()) {
        std::fprintf(stderr, "FAIL: embedded HARD rule failed\n");
        return 1;
    }

    // 4. SOFT rule check
    std::vector<DynamicRuleEntry> srules;
    srules.push_back(DynamicRuleEntry{"foobar", SpanLang::EN, RuleStrength::SOFT, RuleMatchScope::ANY_SUBSTRING, 5.5f, 200, ""});
    eng.setDynamicRules(srules);
    if (!eng.segment("", "foobarwoyomu", opts, arena, res) || res.top1_spans.empty()) {
        std::fprintf(stderr, "FAIL: SOFT rule failed\n");
        return 1;
    }
    eng.setDynamicRules({});

    // 5. Corrupted CRC32 rejected
    std::ifstream ifs(model_path, std::ios::binary | std::ios::ate);
    const size_t sz = static_cast<size_t>(ifs.tellg());
    ifs.seekg(0);
    std::vector<uint8_t> corrupt(sz);
    ifs.read(reinterpret_cast<char*>(corrupt.data()), static_cast<std::streamsize>(sz));
    corrupt[sz - 1] ^= 0x5Au;
    RomajiEnglishBoundaryEngine bad_eng;
    if (bad_eng.loadFromMemory(corrupt.data(), corrupt.size())) {
        std::fprintf(stderr, "FAIL: corrupted model was accepted!\n");
        return 1;
    }

    // 6. loadFromFd with BOTH aligned (4096) and misaligned (1234) offsets (simulates APK assets!)
    std::vector<uint8_t> aligned_pad(4096, 0xAAu);
    aligned_pad.insert(aligned_pad.end(), corrupt.begin(), corrupt.end());
    aligned_pad[aligned_pad.size() - 1] ^= 0x5Au;
    std::string tmp_aligned = std::string(model_path) + ".aligned_tmp";
    {
        std::ofstream ofs(tmp_aligned, std::ios::binary);
        ofs.write(reinterpret_cast<const char*>(aligned_pad.data()), static_cast<std::streamsize>(aligned_pad.size()));
    }
    const int fd_a = open(tmp_aligned.c_str(), O_RDONLY);
    RomajiEnglishBoundaryEngine fda_eng;
    const bool fda_ok = fd_a >= 0 && fda_eng.loadFromFd(fd_a, 4096, static_cast<int64_t>(sz));
    if (fd_a >= 0) close(fd_a);
    unlink(tmp_aligned.c_str());

    std::vector<uint8_t> padded(1234, 0xCCu);
    padded.insert(padded.end(), corrupt.begin(), corrupt.end());
    padded[padded.size() - 1] ^= 0x5Au;  // restore original byte
    std::string tmp_path = std::string(model_path) + ".offset_tmp";
    {
        std::ofstream ofs(tmp_path, std::ios::binary);
        ofs.write(reinterpret_cast<const char*>(padded.data()), static_cast<std::streamsize>(padded.size()));
    }
    const int fd = open(tmp_path.c_str(), O_RDONLY);
    RomajiEnglishBoundaryEngine fd_eng;
    const bool fd_ok = fd >= 0 && fd_eng.loadFromFd(fd, 1234, static_cast<int64_t>(sz));
    if (fd >= 0) close(fd);
    unlink(tmp_path.c_str());

    SegmentResult res_a, res_m;
    if (!fda_ok || !fda_eng.segment("GitHub ", "watashi", opts, arena, res_a) ||
        !fd_ok || !fd_eng.segment("GitHub ", "watashi", opts, arena, res_m)) {
        std::fprintf(stderr, "FAIL: loadFromFd with aligned/misaligned offset failed\n");
        return 1;
    }
    if (fmtSpans("watashi", res_a.top1_spans) != fmtSpans("watashi", res_m.top1_spans)) {
        std::fprintf(stderr, "FAIL: aligned vs misaligned loadFromFd mismatch\n");
        return 1;
    }

    // 7. Leak & reload stress test (100 reload/mmap cycles + 5,000 segment() calls)
    for (int r = 0; r < 100; ++r) {
        if (!eng.loadFromFileMapped(model_path)) {
            std::fprintf(stderr, "FAIL: reload %d failed\n", r);
            return 1;
        }
    }
    // Warm up arena before measuring RSS
    const std::string bench_s = "kyouhagithubnipushsuru";
    for (int i = 0; i < 200; ++i) eng.segment("こんにちは、", bench_s, opts, arena, res);
    const int64_t rss_before = currentRssBytes();
    for (int i = 0; i < 5000; ++i) {
        eng.segment("こんにちは、", bench_s, opts, arena, res);
    }
    const int64_t rss_after = currentRssBytes();
    const int64_t delta_kb = (rss_before >= 0 && rss_after >= 0) ? ((rss_after - rss_before) / 1024) : 0;
    std::printf("[EDGE+LEAK] PASS rss_delta_5000=%lld kB\n", static_cast<long long>(delta_kb));
    if (delta_kb > 64) {
        std::fprintf(stderr, "FAIL: RSS grew by %lld kB over 5000 calls\n", static_cast<long long>(delta_kb));
        return 1;
    }
    return 0;
}

int runBenchmark(const char* model_path) {
    RomajiEnglishBoundaryEngine eng;
    auto t_load0 = std::chrono::steady_clock::now();
    if (!eng.loadFromFileMapped(model_path)) {
        std::fprintf(stderr, "FAIL: benchmark loadFromFileMapped failed\n");
        return 1;
    }
    auto t_load1 = std::chrono::steady_clock::now();
    const double load_ms = std::chrono::duration<double, std::milli>(t_load1 - t_load0).count();

    ScratchArena arena;
    SegmentResult res;
    SegmentOptions opts;
    opts.compute_top2 = true;
    opts.compute_marginals = false;

    const char* inputs[] = {
        "github",
        "watashi",
        "githubnipushsuru",
        "kyouhagithubnipushsuru",
        "watashihasumirewotsukatteimasu",
    };
    std::printf("[BENCH] model=%s ver=%u d=%u L=%u mmap_load=%.3f ms\n",
                model_path, eng.modelVersion(), eng.dModel(), eng.numLayers(), load_ms);
    for (const char* inp : inputs) {
        std::string s(inp);
        for (int i = 0; i < 20; ++i) eng.segment("", s, opts, arena, res);
        std::vector<double> us;
        us.reserve(200);
        for (int i = 0; i < 200; ++i) {
            auto a = std::chrono::steady_clock::now();
            eng.segment("", s, opts, arena, res);
            auto b = std::chrono::steady_clock::now();
            us.push_back(std::chrono::duration<double, std::micro>(b - a).count());
        }
        std::sort(us.begin(), us.end());
        std::printf("  len=%2zu %-30s p50=%7.1f us  p95=%7.1f us\n",
                    s.size(), inp, us[100], us[190]);
    }
    // Incremental keystroke replay (1..22 chars)
    const std::string full = "kyouhagithubnipushsuru";
    std::vector<double> inc_us;
    inc_us.reserve(22 * 20);
    for (int rep = 0; rep < 20; ++rep) {
        for (size_t k = 1; k <= full.size(); ++k) {
            auto a = std::chrono::steady_clock::now();
            eng.segment("", full.substr(0, k), opts, arena, res);
            auto b = std::chrono::steady_clock::now();
            inc_us.push_back(std::chrono::duration<double, std::micro>(b - a).count());
        }
    }
    std::sort(inc_us.begin(), inc_us.end());
    std::printf("  incremental 1..22ch (no marg) p50=%7.1f us  p95=%7.1f us\n",
                inc_us[inc_us.size() / 2], inc_us[(inc_us.size() * 95) / 100]);
    return 0;
}

int runV1Compat(const char* v1_path) {
    RomajiEnglishBoundaryEngine eng;
    if (!eng.loadFromFileMapped(v1_path) || eng.modelVersion() != 1u) {
        std::fprintf(stderr, "FAIL: v1 load failed on %s\n", v1_path);
        return 1;
    }
    ScratchArena arena;
    SegmentResult res;
    SegmentOptions opts;
    opts.compute_top2 = true;
    opts.compute_marginals = true;
    if (!eng.segment("", "kyouhagithubnipushsuru", opts, arena, res) || res.top1_spans.empty()) {
        std::fprintf(stderr, "FAIL: v1 segment failed\n");
        return 1;
    }
    if (!res.boundary_probs.empty() || !res.char_lang_probs.empty()) {
        std::fprintf(stderr, "FAIL: v1 leaked non-empty marginals\n");
        return 1;
    }
    std::printf("[V1-COMPAT] PASS %s -> %s\n", "kyouhagithubnipushsuru",
                fmtSpans("kyouhagithubnipushsuru", res.top1_spans).c_str());
    return 0;
}

}  // namespace

int main(int argc, char** argv) {
    const char* model_path = nullptr;
    const char* parity_path = nullptr;
    const char* v1_path = nullptr;
    bool do_edge = false;
    bool do_bench = false;

    for (int i = 1; i < argc; ++i) {
        std::string a(argv[i]);
        if (a == "--model" && i + 1 < argc) model_path = argv[++i];
        else if (a == "--parity" && i + 1 < argc) parity_path = argv[++i];
        else if (a == "--v1" && i + 1 < argc) v1_path = argv[++i];
        else if (a == "--edge") do_edge = true;
        else if (a == "--bench") do_bench = true;
    }
    if (v1_path) {
        if (runV1Compat(v1_path) != 0) return 1;
    }
    if (!model_path) return v1_path ? 0 : 1;
    RomajiEnglishBoundaryEngine eng;
    if (!eng.loadFromFileMapped(model_path)) {
        std::fprintf(stderr, "FAIL: cannot load model %s\n", model_path);
        return 1;
    }
    if (parity_path) {
        if (runParity(eng, parity_path) != 0) return 1;
    }
    if (do_edge) {
        if (runEdgeCases(model_path) != 0) return 1;
    }
    if (do_bench) {
        if (runBenchmark(model_path) != 0) return 1;
    }
    std::printf("ALL C++17 BOUNDARY V2 CHECKS PASSED!\n");
    return 0;
}
