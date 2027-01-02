#include "reranker.hpp"

#include "ggml-cpu.h"
#include "llama.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <limits>
#include <mutex>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#if defined(__linux__) || defined(__APPLE__)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#if defined(__linux__)
#include <sched.h>
#include <sys/syscall.h>
#endif

#if defined(__aarch64__) && defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace ime {

struct RerankerAbortState {
    bool enabled = false;
    std::chrono::steady_clock::time_point deadline{};
    const std::atomic<int64_t> * cancel_revision = nullptr;
    int64_t expected_revision = 0;
    bool aborted = false;
};

namespace {

using Clock = std::chrono::steady_clock;
using DeadlineAbortState = RerankerAbortState;

void silent_llama_log_callback(ggml_log_level /*level*/, const char * /*text*/, void * /*user_data*/) {
}

void ensure_llama_backend_initialized(bool quiet_logs) {
    static std::once_flag init_flag;
    std::call_once(init_flag, [quiet_logs]() {
        if (quiet_logs) {
            llama_log_set(silent_llama_log_callback, nullptr);
        }
        llama_backend_init();
    });
}

inline bool is_revision_cancelled(const DeadlineAbortState & state) {
    if (state.cancel_revision == nullptr) {
        return false;
    }
    const int64_t cur = state.cancel_revision->load(std::memory_order_relaxed);
    if (cur == INT64_MAX) {
        return true;
    }
    if (state.expected_revision <= 0) {
        return false;
    }
    return cur > 0 && cur != state.expected_revision;
}

bool deadline_abort_callback(void * user_data) {
    auto * state = static_cast<DeadlineAbortState *>(user_data);
    if (state == nullptr) {
        return false;
    }
    if (is_revision_cancelled(*state)) {
        state->aborted = true;
        return true;
    }
    if (state->enabled && Clock::now() >= state->deadline) {
        state->aborted = true;
        return true;
    }
    return false;
}

// Compute log(sum_v exp(logits[v])) using fast float32 expf + cutoff skip + float64 sum.
// exp(-20) ~= 2.06e-9, so skipping logits <= max_val - 20.0f skips ~98% of 16k/32k vocab
// with < 6.6e-5 nat error while cutting softmax cost dramatically on mobile ARM64.
// On ARM64 NEON, Pass 1 uses 16-wide vector max and Pass 2 skips entire 16-element blocks
// when all lanes are <= cutoff (eliminating ~98% of scalar branch mispredictions) while
// producing the exact same floating-point accumulation order as the scalar reference.
double compute_log_sum_exp(const float * logits, int32_t n_vocab) {
    if (n_vocab <= 0) {
        return -std::numeric_limits<double>::infinity();
    }
    float max_val = -std::numeric_limits<float>::infinity();
#if defined(__aarch64__) && defined(__ARM_NEON)
    int32_t i = 0;
    if (n_vocab >= 16) {
        float32x4_t vmax0 = vdupq_n_f32(-std::numeric_limits<float>::infinity());
        float32x4_t vmax1 = vmax0;
        float32x4_t vmax2 = vmax0;
        float32x4_t vmax3 = vmax0;
        for (; i + 16 <= n_vocab; i += 16) {
            vmax0 = vmaxq_f32(vmax0, vld1q_f32(logits + i));
            vmax1 = vmaxq_f32(vmax1, vld1q_f32(logits + i + 4));
            vmax2 = vmaxq_f32(vmax2, vld1q_f32(logits + i + 8));
            vmax3 = vmaxq_f32(vmax3, vld1q_f32(logits + i + 12));
        }
        vmax0 = vmaxq_f32(vmaxq_f32(vmax0, vmax1), vmaxq_f32(vmax2, vmax3));
        max_val = vmaxvq_f32(vmax0);
    }
    for (; i < n_vocab; ++i) {
        if (logits[i] > max_val) {
            max_val = logits[i];
        }
    }
    const float cutoff = max_val - 20.0f;
    const float32x4_t vcut = vdupq_n_f32(cutoff);
    double sum_exp = 0.0;
    i = 0;
    for (; i + 16 <= n_vocab; i += 16) {
        const float32x4_t v0 = vld1q_f32(logits + i);
        const float32x4_t v1 = vld1q_f32(logits + i + 4);
        const float32x4_t v2 = vld1q_f32(logits + i + 8);
        const float32x4_t v3 = vld1q_f32(logits + i + 12);
        const uint32x4_t m0 = vcgtq_f32(v0, vcut);
        const uint32x4_t m1 = vcgtq_f32(v1, vcut);
        const uint32x4_t m2 = vcgtq_f32(v2, vcut);
        const uint32x4_t m3 = vcgtq_f32(v3, vcut);
        const uint32x4_t any = vorrq_u32(vorrq_u32(m0, m1), vorrq_u32(m2, m3));
        if (vmaxvq_u32(any) == 0u) {
            continue;
        }
        if (vmaxvq_u32(m0) != 0u) {
            for (int32_t j = 0; j < 4; ++j) {
                const float v = logits[i + j];
                if (v > cutoff) sum_exp += static_cast<double>(std::exp(v - max_val));
            }
        }
        if (vmaxvq_u32(m1) != 0u) {
            for (int32_t j = 4; j < 8; ++j) {
                const float v = logits[i + j];
                if (v > cutoff) sum_exp += static_cast<double>(std::exp(v - max_val));
            }
        }
        if (vmaxvq_u32(m2) != 0u) {
            for (int32_t j = 8; j < 12; ++j) {
                const float v = logits[i + j];
                if (v > cutoff) sum_exp += static_cast<double>(std::exp(v - max_val));
            }
        }
        if (vmaxvq_u32(m3) != 0u) {
            for (int32_t j = 12; j < 16; ++j) {
                const float v = logits[i + j];
                if (v > cutoff) sum_exp += static_cast<double>(std::exp(v - max_val));
            }
        }
    }
    for (; i < n_vocab; ++i) {
        const float v = logits[i];
        if (v > cutoff) {
            sum_exp += static_cast<double>(std::exp(v - max_val));
        }
    }
    return static_cast<double>(max_val) + std::log(sum_exp);
#else
    for (int32_t i = 0; i < n_vocab; ++i) {
        if (logits[i] > max_val) {
            max_val = logits[i];
        }
    }
    const float cutoff = max_val - 20.0f;
    double sum_exp = 0.0;
    for (int32_t i = 0; i < n_vocab; ++i) {
        const float v = logits[i];
        if (v > cutoff) {
            sum_exp += static_cast<double>(std::exp(v - max_val));
        }
    }
    return static_cast<double>(max_val) + std::log(sum_exp);
#endif
}

#if defined(__linux__)
// Static per-CPU performance capacity (cached once from sysfs; hardware invariant).
struct CpuTopologyCache {
    static constexpr int32_t kMaxTrackedCpus = 64;
    int32_t n_cpus = 0;
    std::array<int64_t, kMaxTrackedCpus> capacity{};
    bool has_heterogeneous_caps = false;
};

int64_t read_sysfs_int64(const char * path) {
    FILE * fp = std::fopen(path, "r");
    if (fp == nullptr) {
        return -1;
    }
    long long val = -1;
    const int n = std::fscanf(fp, "%lld", &val);
    std::fclose(fp);
    return (n == 1 && val > 0) ? static_cast<int64_t>(val) : -1;
}

const CpuTopologyCache & get_cpu_topology_cache() {
    static CpuTopologyCache cache = []() {
        CpuTopologyCache c;
        long nconf = ::sysconf(_SC_NPROCESSORS_CONF);
        if (nconf <= 0) {
            nconf = ::sysconf(_SC_NPROCESSORS_ONLN);
        }
        c.n_cpus = static_cast<int32_t>(
            std::clamp<long>(nconf > 0 ? nconf : 1, 1, CpuTopologyCache::kMaxTrackedCpus));
        int64_t min_cap = std::numeric_limits<int64_t>::max();
        int64_t max_cap = 0;
        bool any_read = false;
        char path_buf[128];
        for (int32_t cpu = 0; cpu < c.n_cpus; ++cpu) {
            std::snprintf(path_buf, sizeof(path_buf),
                          "/sys/devices/system/cpu/cpu%d/cpu_capacity", cpu);
            int64_t cap = read_sysfs_int64(path_buf);
            if (cap <= 0) {
                std::snprintf(path_buf, sizeof(path_buf),
                              "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
                cap = read_sysfs_int64(path_buf);
            }
            if (cap > 0) {
                c.capacity[static_cast<size_t>(cpu)] = cap;
                min_cap = std::min(min_cap, cap);
                max_cap = std::max(max_cap, cap);
                any_read = true;
            }
        }
        if (any_read && max_cap > 0) {
            for (int32_t cpu = 0; cpu < c.n_cpus; ++cpu) {
                if (c.capacity[static_cast<size_t>(cpu)] <= 0) {
                    c.capacity[static_cast<size_t>(cpu)] = min_cap;
                }
            }
            // Treat topology as heterogeneous when fastest core exceeds slowest by >= 15%.
            c.has_heterogeneous_caps = (max_cap * 100 >= min_cap * 115);
        }
        return c;
    }();
    return cache;
}

inline pid_t current_linux_tid() {
    return static_cast<pid_t>(::syscall(SYS_gettid));
}

std::string read_self_cpuset_path() {
    FILE * fp = std::fopen("/proc/self/cpuset", "r");
    if (fp == nullptr) {
        return {};
    }
    char buf[128];
    std::string out;
    if (std::fgets(buf, sizeof(buf), fp) != nullptr) {
        out = buf;
        while (!out.empty() && (out.back() == '\n' || out.back() == '\r')) {
            out.pop_back();
        }
    }
    std::fclose(fp);
    return out;
}

uint64_t read_affinity_mask_for_tid(pid_t tid) {
    cpu_set_t set;
    CPU_ZERO(&set);
    if (::sched_getaffinity(tid, sizeof(set), &set) != 0) {
        return 0;
    }
    uint64_t mask = 0;
    const int32_t n = get_cpu_topology_cache().n_cpus;
    for (int32_t cpu = 0; cpu < n; ++cpu) {
        if (CPU_ISSET(cpu, &set)) {
            mask |= (uint64_t{1} << static_cast<unsigned>(cpu));
        }
    }
    return mask;
}

void apply_current_thread_affinity(uint64_t pin_mask) {
    if (pin_mask == 0) {
        return;
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int32_t cpu = 0; cpu < CpuTopologyCache::kMaxTrackedCpus; ++cpu) {
        if ((pin_mask & (uint64_t{1} << static_cast<unsigned>(cpu))) != 0) {
            CPU_SET(cpu, &set);
        }
    }
    (void) ::sched_setaffinity(0, sizeof(set), &set);
}

// Tracks main-thread affinity when FimReranker is invoked directly on the process main thread
// (tid == pid, e.g., CLI tools / unit tests). Without this, ggml_threadpool's strict_cpu pin
// of worker 0 to a single core would make the next sched_getaffinity(getpid()) call appear as
// if the OS restricted the whole process to 1 core.
struct MainThreadAffinityTracker {
    std::mutex mu;
    uint64_t saved_unpinned_mask = 0;
    uint64_t self_pinned_mask = 0;
    std::string saved_cpuset;
};

MainThreadAffinityTracker & main_thread_affinity_tracker() {
    static MainThreadAffinityTracker tracker;
    return tracker;
}

void note_current_thread_pinned_by_reranker(uint64_t pin_mask) {
    if (pin_mask == 0 || current_linux_tid() != ::getpid()) {
        return;
    }
    auto & tr = main_thread_affinity_tracker();
    std::lock_guard<std::mutex> lock(tr.mu);
    tr.self_pinned_mask = pin_mask;
}

void restore_main_thread_affinity_if_pinned() {
    if (current_linux_tid() != ::getpid()) {
        return;
    }
    uint64_t restore_mask = 0;
    {
        auto & tr = main_thread_affinity_tracker();
        std::lock_guard<std::mutex> lock(tr.mu);
        if (tr.self_pinned_mask != 0 && tr.saved_unpinned_mask != 0) {
            restore_mask = tr.saved_unpinned_mask;
            tr.self_pinned_mask = 0;
        }
    }
    if (restore_mask != 0) {
        apply_current_thread_affinity(restore_mask);
    }
}

// Query the current process-level cpuset mask.
// On Android IME (NazunaInference worker thread: tid != pid), reads the unpinned main thread
// (getpid()) directly so foreground <-> top-app transitions are detected immediately.
// On main-thread callers (tid == pid), filters out our own previous pinning while still
// honoring external taskset restrictions and /proc/self/cpuset changes.
uint64_t read_process_allowed_cpu_mask() {
    const pid_t pid = ::getpid();
    if (current_linux_tid() != pid) {
        uint64_t mask = read_affinity_mask_for_tid(pid);
        if (mask == 0) {
            mask = read_affinity_mask_for_tid(0);
        }
        return mask;
    }

    auto & tr = main_thread_affinity_tracker();
    std::lock_guard<std::mutex> lock(tr.mu);
    const std::string cur_cpuset = read_self_cpuset_path();
    uint64_t cur_mask = read_affinity_mask_for_tid(0);
    if (tr.self_pinned_mask != 0 &&
        cur_cpuset == tr.saved_cpuset &&
        cur_mask != 0 &&
        (cur_mask & ~tr.self_pinned_mask) == 0) {
        return tr.saved_unpinned_mask;
    }
    if (tr.self_pinned_mask != 0 && cur_cpuset != tr.saved_cpuset) {
        // Cpuset path changed while main thread was self-pinned: probe the new cpuset by
        // requesting all configured CPUs (kernel intersects with the active cgroup cpuset).
        const int32_t n = get_cpu_topology_cache().n_cpus;
        const uint64_t all_mask =
            (n >= 64) ? ~uint64_t{0} : ((uint64_t{1} << static_cast<unsigned>(n)) - 1u);
        apply_current_thread_affinity(all_mask);
        cur_mask = read_affinity_mask_for_tid(0);
    }
    tr.saved_unpinned_mask = cur_mask;
    tr.saved_cpuset = cur_cpuset;
    tr.self_pinned_mask = 0;
    return cur_mask;
}

struct CpuPlacementPlan {
    int32_t effective_threads = 1;
    uint64_t allowed_mask = 0;
    uint64_t pin_mask = 0;
    bool use_affinity = false;
    bool strict_cpu = false;
};

// Choose homogeneous top-tier performance cores inside `allowed_mask` and exclude slow LITTLE
// cores that cause massive ggml_barrier spin-wait stalls on heterogeneous mobile big.LITTLE SoCs.
CpuPlacementPlan compute_cpu_placement(int32_t requested_threads) {
    CpuPlacementPlan plan;
    const int32_t req = std::max<int32_t>(requested_threads, 1);
    plan.effective_threads = req;

    const auto & topo = get_cpu_topology_cache();
    plan.allowed_mask = read_process_allowed_cpu_mask();
    if (!topo.has_heterogeneous_caps || plan.allowed_mask == 0) {
        return plan;
    }

    int64_t max_allowed_cap = 0;
    for (int32_t cpu = 0; cpu < topo.n_cpus; ++cpu) {
        if ((plan.allowed_mask & (uint64_t{1} << static_cast<unsigned>(cpu))) != 0) {
            max_allowed_cap = std::max(max_allowed_cap, topo.capacity[static_cast<size_t>(cpu)]);
        }
    }
    if (max_allowed_cap <= 0) {
        return plan;
    }

    // Collect top homogeneous cluster (>= 85% of max allowed capacity) and broader non-LITTLE
    // performance cluster (>= 45% of max allowed capacity; excludes LITTLE cores like A55 cap=160).
    std::vector<int32_t> top_cluster;
    std::vector<int32_t> perf_cluster;
    top_cluster.reserve(static_cast<size_t>(topo.n_cpus));
    perf_cluster.reserve(static_cast<size_t>(topo.n_cpus));
    for (int32_t cpu = 0; cpu < topo.n_cpus; ++cpu) {
        if ((plan.allowed_mask & (uint64_t{1} << static_cast<unsigned>(cpu))) == 0) {
            continue;
        }
        const int64_t cap = topo.capacity[static_cast<size_t>(cpu)];
        if (cap * 100 >= max_allowed_cap * 85) {
            top_cluster.push_back(cpu);
        }
        if (cap * 100 >= max_allowed_cap * 45) {
            perf_cluster.push_back(cpu);
        }
    }

    if (top_cluster.empty()) {
        return plan;
    }

    // Prefer homogeneous top cluster whenever it has >= 2 cores (e.g., Pixel 6 2x X1 in top-app
    // or 2x A76 in foreground; Snapdragon 8 Elite 2x Oryon) — mixing heterogeneous tiers under
    // ggml's spin-wait barrier degrades both mean and P95 latency severely.
    // For 1+3+4 SoCs (single Prime core + Gold cores), allow Prime+Gold when req >= 2 while still
    // strictly excluding LITTLE cores.
    std::vector<int32_t> chosen =
        (top_cluster.size() >= 2 || req == 1 || perf_cluster.size() <= 1)
            ? top_cluster
            : perf_cluster;

    plan.effective_threads = std::min<int32_t>(req, static_cast<int32_t>(chosen.size()));
    // When running multi-threaded on a cluster larger than effective_threads (e.g. 1 Prime + 4 Gold
    // with req=4), keep the highest-capacity cores so ggml's ascending cpumask scan never skips the
    // Prime core.
    if (plan.effective_threads > 1 && static_cast<int32_t>(chosen.size()) > plan.effective_threads) {
        std::sort(chosen.begin(), chosen.end(), [&](int32_t a, int32_t b) {
            const int64_t ca = topo.capacity[static_cast<size_t>(a)];
            const int64_t cb = topo.capacity[static_cast<size_t>(b)];
            return (ca != cb) ? (ca > cb) : (a > b);
        });
        chosen.resize(static_cast<size_t>(plan.effective_threads));
    }

    uint64_t pin = 0;
    for (int32_t cpu : chosen) {
        pin |= (uint64_t{1} << static_cast<unsigned>(cpu));
    }
    plan.pin_mask = pin;
    plan.use_affinity = (pin != 0);
    // Use strict 1-thread-per-core pinning when we have at least as many chosen cores as threads
    // and multiple threads are running, preventing two workers from colliding on one core.
    plan.strict_cpu = plan.use_affinity && plan.effective_threads > 1 &&
                      static_cast<int32_t>(chosen.size()) >= plan.effective_threads;
    return plan;
}
#endif

double log_prob_of_token(const float * logits, int32_t n_vocab, llama_token token_id) {
    const double lse = compute_log_sum_exp(logits, n_vocab);
    return static_cast<double>(logits[token_id]) - lse;
}

// Minimal UTF-8 decode / encode helpers for Hiragana normalization and codepoint clipping.
bool decode_utf8_next(const std::string & s, size_t & pos, uint32_t & cp) {
    if (pos >= s.size()) {
        return false;
    }
    const unsigned char c0 = static_cast<unsigned char>(s[pos]);
    if (c0 < 0x80) {
        cp = c0;
        pos += 1;
        return true;
    }
    if ((c0 & 0xE0) == 0xC0 && pos + 1 < s.size()) {
        cp = ((c0 & 0x1F) << 6) | (static_cast<unsigned char>(s[pos + 1]) & 0x3F);
        pos += 2;
        return true;
    }
    if ((c0 & 0xF0) == 0xE0 && pos + 2 < s.size()) {
        cp = ((c0 & 0x0F) << 12) |
             ((static_cast<unsigned char>(s[pos + 1]) & 0x3F) << 6) |
             (static_cast<unsigned char>(s[pos + 2]) & 0x3F);
        pos += 3;
        return true;
    }
    if ((c0 & 0xF8) == 0xF0 && pos + 3 < s.size()) {
        cp = ((c0 & 0x07) << 18) |
             ((static_cast<unsigned char>(s[pos + 1]) & 0x3F) << 12) |
             ((static_cast<unsigned char>(s[pos + 2]) & 0x3F) << 6) |
             (static_cast<unsigned char>(s[pos + 3]) & 0x3F);
        pos += 4;
        return true;
    }
    // Invalid byte: advance by 1 preserving raw byte.
    cp = c0;
    pos += 1;
    return true;
}

void append_utf8(std::string & out, uint32_t cp) {
    if (cp < 0x80) {
        out.push_back(static_cast<char>(cp));
    } else if (cp < 0x800) {
        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp < 0x10000) {
        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
}

std::vector<float> make_baseline_fallback_scores(size_t n) {
    std::vector<float> fallback(n, 0.0f);
    for (size_t i = 0; i < n; ++i) {
        fallback[i] = -static_cast<float>(i);
    }
    return fallback;
}

// Hints the OS page cache to asynchronously warm compact GGUF weight pages on the background
// loader thread (Dispatchers.IO), preventing major page-fault stalls on the first keystroke
// after cold start or 30s idle reload without blocking NazunaInference.
void prefault_gguf_pages_if_compact(const std::string & gguf_path) {
#if defined(__linux__) || defined(__APPLE__)
    static constexpr size_t kMaxPrefaultBytes = 64u * 1024u * 1024u;
    const int fd = ::open(gguf_path.c_str(), O_RDONLY);
    if (fd < 0) {
        return;
    }
    struct stat st {};
    if (::fstat(fd, &st) == 0 && st.st_size > 0) {
        const size_t len = static_cast<size_t>(st.st_size);
        if (len <= kMaxPrefaultBytes) {
            void * mapped = ::mmap(nullptr, len, PROT_READ, MAP_PRIVATE, fd, 0);
            if (mapped != MAP_FAILED) {
                (void) ::madvise(mapped, len, MADV_WILLNEED);
                ::munmap(mapped, len);
            }
        }
    }
    ::close(fd);
#else
    (void) gguf_path;
#endif
}

}  // namespace

FimReranker::FimReranker() = default;

FimReranker::~FimReranker() {
    unload();
}

FimReranker::FimReranker(FimReranker && other) noexcept
    : model_(std::exchange(other.model_, nullptr)),
      ctx_(std::exchange(other.ctx_, nullptr)),
      reusable_batch_(std::exchange(other.reusable_batch_, nullptr)),
      reusable_batch_cap_tokens_(std::exchange(other.reusable_batch_cap_tokens_, 0)),
      reusable_batch_cap_seqs_(std::exchange(other.reusable_batch_cap_seqs_, 0)),
      threadpool_(std::exchange(other.threadpool_, nullptr)),
      threadpool_n_threads_(std::exchange(other.threadpool_n_threads_, 0)),
      threadpool_effective_threads_(std::exchange(other.threadpool_effective_threads_, 0)),
      threadpool_allowed_mask_(std::exchange(other.threadpool_allowed_mask_, 0)),
      threadpool_used_in_compute_(std::exchange(other.threadpool_used_in_compute_, false)),
      retired_threadpools_(std::move(other.retired_threadpools_)),
      options_(other.options_),
      effective_mode_(other.effective_mode_),
      pre_token_id_(other.pre_token_id_),
      bos_token_id_(other.bos_token_id_),
      unk_token_id_(other.unk_token_id_),
      byte_token_ids_(std::move(other.byte_token_ids_)),
      cached_style_key_(std::move(other.cached_style_key_)),
      cached_style_tokens_(std::move(other.cached_style_tokens_)),
      cached_spines_(std::move(other.cached_spines_)) {
    other.clear_cached_spines();
}

FimReranker & FimReranker::operator=(FimReranker && other) noexcept {
    if (this != &other) {
        unload();
        model_ = std::exchange(other.model_, nullptr);
        ctx_ = std::exchange(other.ctx_, nullptr);
        reusable_batch_ = std::exchange(other.reusable_batch_, nullptr);
        reusable_batch_cap_tokens_ = std::exchange(other.reusable_batch_cap_tokens_, 0);
        reusable_batch_cap_seqs_ = std::exchange(other.reusable_batch_cap_seqs_, 0);
        threadpool_ = std::exchange(other.threadpool_, nullptr);
        threadpool_n_threads_ = std::exchange(other.threadpool_n_threads_, 0);
        threadpool_effective_threads_ = std::exchange(other.threadpool_effective_threads_, 0);
        threadpool_allowed_mask_ = std::exchange(other.threadpool_allowed_mask_, 0);
        threadpool_used_in_compute_ = std::exchange(other.threadpool_used_in_compute_, false);
        retired_threadpools_ = std::move(other.retired_threadpools_);
        options_ = other.options_;
        effective_mode_ = other.effective_mode_;
        pre_token_id_ = other.pre_token_id_;
        bos_token_id_ = other.bos_token_id_;
        unk_token_id_ = other.unk_token_id_;
        byte_token_ids_ = std::move(other.byte_token_ids_);
        cached_style_key_ = std::move(other.cached_style_key_);
        cached_style_tokens_ = std::move(other.cached_style_tokens_);
        cached_spines_ = std::move(other.cached_spines_);
        other.clear_cached_spines();
    }
    return *this;
}

void FimReranker::clear_cached_spines() {
    for (auto & spine : cached_spines_) {
        spine.tokens.clear();
        spine.rows.clear();
        spine.shared_prefix_len_with_spine0 = 0;
    }
}

void FimReranker::free_reusable_batch() {
    if (reusable_batch_ != nullptr) {
        llama_batch_free(*reusable_batch_);
        delete reusable_batch_;
        reusable_batch_ = nullptr;
    }
    reusable_batch_cap_tokens_ = 0;
    reusable_batch_cap_seqs_ = 0;
}

llama_batch * FimReranker::acquire_reusable_batch(int32_t min_tokens, int32_t min_seqs) {
    const int32_t need_tokens = std::max<int32_t>(min_tokens, 1);
    const int32_t need_seqs = std::max<int32_t>(min_seqs, 1);
    if (reusable_batch_ == nullptr ||
        reusable_batch_cap_tokens_ < need_tokens ||
        reusable_batch_cap_seqs_ < need_seqs) {
        free_reusable_batch();
        const int32_t alloc_tokens = std::max<int32_t>(need_tokens, options_.n_batch);
        const int32_t alloc_seqs = std::max<int32_t>(need_seqs, options_.n_seq_max);
        reusable_batch_ = new llama_batch(llama_batch_init(alloc_tokens, 0, alloc_seqs));
        reusable_batch_cap_tokens_ = alloc_tokens;
        reusable_batch_cap_seqs_ = alloc_seqs;
    }
    return reusable_batch_;
}

void FimReranker::reap_retired_threadpools() {
    for (ggml_threadpool * tp : retired_threadpools_) {
        if (tp != nullptr) {
            ggml_threadpool_free(tp);
        }
    }
    retired_threadpools_.clear();
}

void FimReranker::retire_threadpool() {
    if (threadpool_ == nullptr) {
        threadpool_n_threads_ = 0;
        threadpool_effective_threads_ = 0;
        threadpool_allowed_mask_ = 0;
        threadpool_used_in_compute_ = false;
        return;
    }
    ggml_threadpool_pause(threadpool_);
    if (ctx_ != nullptr) {
        llama_detach_threadpool(ctx_);
        if (threadpool_used_in_compute_) {
            // llama_detach_threadpool() clears ctx_->threadpool but NOT backend_cpu->context->threadpool,
            // which ggml_backend_cpu_set_threadpool() still calls ggml_threadpool_pause() on during the
            // next graph_compute(). Keep the paused pool alive until the next decode overwrites it or
            // unload() destroys ctx_.
            retired_threadpools_.push_back(threadpool_);
        } else {
            ggml_threadpool_free(threadpool_);
        }
    } else {
        ggml_threadpool_free(threadpool_);
    }
    threadpool_ = nullptr;
    threadpool_n_threads_ = 0;
    threadpool_effective_threads_ = 0;
    threadpool_allowed_mask_ = 0;
    threadpool_used_in_compute_ = false;
}

void FimReranker::ensure_threadpool() {
    if (ctx_ == nullptr) {
        return;
    }
    const int32_t requested = std::max<int32_t>(options_.n_threads, 1);
#if defined(__linux__)
    const CpuPlacementPlan placement = compute_cpu_placement(requested);
    const int32_t target = placement.effective_threads;
    if (target <= 1) {
        if (threadpool_ != nullptr) {
            retire_threadpool();
        }
        if (threadpool_effective_threads_ != 1 || threadpool_allowed_mask_ != placement.allowed_mask) {
            llama_set_n_threads(ctx_, 1, 1);
            if (placement.use_affinity) {
                note_current_thread_pinned_by_reranker(placement.pin_mask);
                apply_current_thread_affinity(placement.pin_mask);
            }
            threadpool_n_threads_ = requested;
            threadpool_effective_threads_ = 1;
            threadpool_allowed_mask_ = placement.allowed_mask;
        }
        return;
    }
    if (threadpool_ != nullptr &&
        threadpool_n_threads_ == requested &&
        threadpool_effective_threads_ == target &&
        threadpool_allowed_mask_ == placement.allowed_mask) {
        return;
    }
    retire_threadpool();
    llama_set_n_threads(ctx_, target, target);
    ggml_threadpool_params tpp = ggml_threadpool_params_default(target);
    tpp.paused = false;
    if (placement.use_affinity) {
        for (int32_t cpu = 0; cpu < CpuTopologyCache::kMaxTrackedCpus && cpu < GGML_MAX_N_THREADS; ++cpu) {
            tpp.cpumask[cpu] = ((placement.pin_mask & (uint64_t{1} << static_cast<unsigned>(cpu))) != 0);
        }
        tpp.strict_cpu = placement.strict_cpu;
        note_current_thread_pinned_by_reranker(placement.pin_mask);
    }
    threadpool_ = ggml_threadpool_new(&tpp);
    if (threadpool_ != nullptr) {
        llama_attach_threadpool(ctx_, threadpool_, threadpool_);
        threadpool_n_threads_ = requested;
        threadpool_effective_threads_ = target;
        threadpool_allowed_mask_ = placement.allowed_mask;
    }
#else
    if (requested <= 1) {
        retire_threadpool();
        llama_set_n_threads(ctx_, 1, 1);
        threadpool_effective_threads_ = 1;
        return;
    }
    if (threadpool_ != nullptr && threadpool_n_threads_ == requested) {
        return;
    }
    retire_threadpool();
    llama_set_n_threads(ctx_, requested, requested);
    ggml_threadpool_params tpp = ggml_threadpool_params_default(requested);
    tpp.paused = false;
    threadpool_ = ggml_threadpool_new(&tpp);
    if (threadpool_ != nullptr) {
        llama_attach_threadpool(ctx_, threadpool_, threadpool_);
        threadpool_n_threads_ = requested;
        threadpool_effective_threads_ = requested;
    }
#endif
}

void FimReranker::unload() {
    if (threadpool_ != nullptr) {
        ggml_threadpool_pause(threadpool_);
        if (ctx_ != nullptr) {
            llama_detach_threadpool(ctx_);
        }
    }
    free_reusable_batch();
    if (ctx_ != nullptr) {
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    if (threadpool_ != nullptr) {
        ggml_threadpool_free(threadpool_);
        threadpool_ = nullptr;
        threadpool_n_threads_ = 0;
        threadpool_effective_threads_ = 0;
        threadpool_allowed_mask_ = 0;
        threadpool_used_in_compute_ = false;
    }
    reap_retired_threadpools();
#if defined(__linux__)
    restore_main_thread_affinity_if_pinned();
#endif
    if (model_ != nullptr) {
        llama_model_free(model_);
        model_ = nullptr;
    }
    effective_mode_ = RerankMode::FIM;
    pre_token_id_ = -1;
    bos_token_id_ = -1;
    unk_token_id_ = -1;
    byte_token_ids_.clear();
    cached_style_key_.clear();
    cached_style_tokens_.clear();
    clear_cached_spines();
}

bool FimReranker::load(const std::string & gguf_path, int32_t n_threads, int32_t n_gpu_layers) {
    RerankerOptions opts;
    opts.n_threads = n_threads;
    opts.n_gpu_layers = n_gpu_layers;
    return load(gguf_path, opts);
}

bool FimReranker::load(const std::string & gguf_path, const RerankerOptions & options) {
    unload();
    options_ = options;
    ensure_llama_backend_initialized(options.quiet_logs);

    if (options.quiet_logs) {
        llama_log_set(silent_llama_log_callback, nullptr);
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = options.n_gpu_layers;
    // Pass an empty GPU device list when n_gpu_layers == 0 so Android builds with Vulkan enabled
    // skip GPU/Vulkan initialization AND llama_context creates only the single `backend_cpu`
    // (putting CPU into mparams.devices creates a duplicate unnamed CPU backend in llama_context
    // that bypasses attach_threadpool() and llama_set_abort_callback()!).
    ggml_backend_dev_t no_gpu_devs[1] = {nullptr};
    if (options.n_gpu_layers == 0) {
        mparams.devices = no_gpu_devs;
        mparams.split_mode = LLAMA_SPLIT_MODE_NONE;
        mparams.main_gpu = -1;
    }

    model_ = llama_model_load_from_file(gguf_path.c_str(), mparams);
    if (model_ == nullptr) {
        return false;
    }
    prefault_gguf_pages_if_compact(gguf_path);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(
        std::max<int32_t>(std::max<int32_t>(options.n_ctx, options.max_seq_len), 256));
    cparams.n_batch = static_cast<uint32_t>(std::max<int32_t>(options.n_batch, 128));
    // Cap n_ubatch at 60 (< GGML_FA_TILE_Q=64, multiple of 4 for 4-row NEON GEMM) so ggml-cpu
    // never enters ggml_compute_forward_flash_attn_ext_tiled, avoiding both its wdata stride
    // overrun on multi-thread CPU and its ~0.5-0.8 nat divergence on multi-sequence batches.
    cparams.n_ubatch = std::min<uint32_t>(cparams.n_batch, 60u);
    cparams.n_seq_max = static_cast<uint32_t>(std::max<int32_t>(options.n_seq_max, 2));
    cparams.n_threads = std::max<int32_t>(options.n_threads, 1);
    cparams.n_threads_batch = std::max<int32_t>(options.n_threads, 1);
    cparams.kv_unified = true;
    cparams.no_perf = true;
    cparams.embeddings = false;
    cparams.offload_kqv = options.n_gpu_layers > 0;
    cparams.op_offload = options.n_gpu_layers > 0;

    ctx_ = llama_init_from_model(model_, cparams);
    if (ctx_ == nullptr) {
        unload();
        return false;
    }

    const llama_vocab * vocab = llama_model_get_vocab(model_);
    unk_token_id_ = -1;

    // Index unknown token and SentencePiece byte-fallback tokens (<0x00>..<0xFF>) so UGM
    // tokenization performs exact UTF-8 byte fallback matching HF Unigram(byte_fallback=True).
    byte_token_ids_.assign(256, -1);
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    int32_t found_bytes = 0;
    for (int32_t tid = 0; tid < n_vocab; ++tid) {
        if (unk_token_id_ < 0 &&
            (static_cast<int32_t>(llama_vocab_get_attr(vocab, tid)) & LLAMA_TOKEN_ATTR_UNKNOWN) != 0) {
            unk_token_id_ = tid;
        }
        const char * text = llama_vocab_get_text(vocab, tid);
        if (text == nullptr) {
            continue;
        }
        if (unk_token_id_ < 0 && std::string(text) == "<unk>") {
            unk_token_id_ = tid;
        }
        if (text[0] == '<' && text[1] == '0' && text[2] == 'x' &&
            text[5] == '>' && text[6] == '\0') {
            unsigned int byte_val = 0;
            if (std::sscanf(text + 3, "%2x", &byte_val) == 1 && byte_val < 256) {
                byte_token_ids_[byte_val] = tid;
                ++found_bytes;
            }
        }
    }
    if (found_bytes < 256) {
        byte_token_ids_.clear();
    }

    bos_token_id_ = llama_vocab_bos(vocab);
    if (bos_token_id_ < 0) {
        bos_token_id_ = llama_vocab_eos(vocab);
    }
    if (bos_token_id_ < 0) {
        bos_token_id_ = 1;
    }

    pre_token_id_ = -1;
    const auto pre_toks = tokenize("<PRE>");
    if (pre_toks.size() == 1) {
        const char * pre_txt = llama_vocab_get_text(vocab, pre_toks[0]);
        if (pre_txt != nullptr && std::string(pre_txt) == "<PRE>") {
            pre_token_id_ = pre_toks[0];
        }
    }

    if (options_.mode == RerankMode::AUTO) {
        effective_mode_ = (pre_token_id_ >= 0) ? RerankMode::FIM : RerankMode::PROSE;
    } else {
        effective_mode_ = options_.mode;
    }
    return true;
}

int32_t FimReranker::vocab_size() const {
    if (model_ == nullptr) {
        return 0;
    }
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    return llama_vocab_n_tokens(vocab);
}

void FimReranker::set_n_threads(int32_t n_threads) {
    const int32_t clamped = std::max<int32_t>(n_threads, 1);
    if (clamped == options_.n_threads) {
        return;
    }
    retire_threadpool();
    options_.n_threads = clamped;
    if (ctx_ != nullptr) {
        llama_set_n_threads(ctx_, clamped, clamped);
    }
}

namespace {

std::vector<llama_token> raw_llama_tokenize(const llama_vocab * vocab, const std::string & text) {
    if (text.empty()) {
        return {};
    }
    int32_t cap = static_cast<int32_t>(text.size()) + 16;
    std::vector<llama_token> buf(static_cast<size_t>(cap));

    int32_t n = llama_tokenize(
        vocab,
        text.c_str(),
        static_cast<int32_t>(text.size()),
        buf.data(),
        cap,
        /*add_special=*/false,
        /*parse_special=*/true);

    if (n < 0) {
        cap = -n;
        buf.resize(static_cast<size_t>(cap));
        n = llama_tokenize(
            vocab,
            text.c_str(),
            static_cast<int32_t>(text.size()),
            buf.data(),
            cap,
            /*add_special=*/false,
            /*parse_special=*/true);
    }
    if (n < 0) {
        throw std::runtime_error("llama_tokenize failed.");
    }
    buf.resize(static_cast<size_t>(n));
    return buf;
}

std::vector<int32_t> compute_body_token_utf16_ends(
    const llama_vocab * vocab,
    const std::string & surface,
    const std::vector<llama_token> & toks,
    int32_t unk_token_id,
    bool had_prepended_space) {
    if (vocab == nullptr || surface.empty() || toks.empty()) {
        return {};
    }
    std::vector<int32_t> ends;
    ends.reserve(toks.size());
    std::string piece_buf(64, '\0');
    size_t byte_pos = 0;
    size_t complete_byte_pos = 0;
    int32_t utf16_pos = 0;
    for (size_t j = 0; j < toks.size(); ++j) {
        const llama_token tok = toks[j];
        if (tok == unk_token_id) {
            return {};
        }
        int32_t n = llama_token_to_piece(
            vocab, tok, piece_buf.data(), static_cast<int32_t>(piece_buf.size()), /*lstrip=*/0, /*special=*/false);
        if (n < 0) {
            piece_buf.resize(static_cast<size_t>(-n));
            n = llama_token_to_piece(
                vocab, tok, piece_buf.data(), static_cast<int32_t>(piece_buf.size()), /*lstrip=*/0, /*special=*/false);
        }
        if (n <= 0) {
            return {};
        }
        const char * ptr = piece_buf.data();
        size_t len = static_cast<size_t>(n);
        if (j == 0 && byte_pos == 0 && len > 0 && ptr[0] == ' ') {
            if (had_prepended_space || surface[0] != ' ') {
                ++ptr;
                --len;
            }
        }
        if (len > surface.size() - byte_pos || surface.compare(byte_pos, len, ptr, len) != 0) {
            return {};
        }
        byte_pos += len;
        const bool on_boundary =
            (byte_pos == surface.size()) ||
            ((static_cast<uint8_t>(surface[byte_pos]) & 0xC0u) != 0x80u);
        if (on_boundary) {
            for (size_t p = complete_byte_pos; p < byte_pos; ++p) {
                const uint8_t b = static_cast<uint8_t>(surface[p]);
                if (b < 0x80u) {
                    utf16_pos += 1;
                } else if (b >= 0xF0u) {
                    utf16_pos += 2;
                } else if ((b & 0xC0u) != 0x80u) {
                    utf16_pos += 1;
                }
            }
            complete_byte_pos = byte_pos;
            ends.push_back(utf16_pos);
        } else {
            ends.push_back(-1);
        }
    }
    if (byte_pos != surface.size() || complete_byte_pos != surface.size()) {
        return {};
    }
    return ends;
}

}  // namespace

std::vector<int32_t> FimReranker::tokenize(const std::string & text) const {
    if (model_ == nullptr) {
        throw std::runtime_error("FimReranker is not loaded.");
    }
    if (text.empty()) {
        return {};
    }
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    std::vector<llama_token> buf = raw_llama_tokenize(vocab, text);

    // Fast path: no unknown tokens or no byte-fallback table available.
    if (unk_token_id_ < 0 || byte_token_ids_.size() != 256 ||
        std::find(buf.begin(), buf.end(), unk_token_id_) == buf.end()) {
        return buf;
    }

    // Slow path (only when UGM emitted <unk>): preserve every valid multi-char token already
    // produced by raw_llama_tokenize (e.g. `昨日`, `披露`, `嬉しい`, whose leading kanji have no
    // standalone 1-char token) and replace ONLY the actual `<unk>` byte spans with UTF-8 byte
    // tokens matching SentencePiece Unigram(byte_fallback=True).
    auto piece_for_token = [&](llama_token tok, bool is_first) -> std::string {
        const char * raw = llama_vocab_get_text(vocab, tok);
        if (raw == nullptr || raw[0] == '\0') {
            return {};
        }
        if (raw[0] == '<' && raw[1] == '0' && raw[2] == 'x' &&
            raw[5] == '>' && raw[6] == '\0') {
            unsigned int byte_val = 0;
            if (std::sscanf(raw + 3, "%2x", &byte_val) == 1 && byte_val < 256) {
                return std::string(1, static_cast<char>(byte_val));
            }
        }
        std::string s(raw);
        // SentencePiece represents ASCII space as U+2581 ("\xE2\x96\x81").
        static const std::string kSpSpace = "\xE2\x96\x81";
        std::string norm;
        norm.reserve(s.size());
        for (size_t i = 0; i < s.size();) {
            if (s.compare(i, kSpSpace.size(), kSpSpace) == 0) {
                norm.push_back(' ');
                i += kSpSpace.size();
            } else {
                norm.push_back(s[i]);
                ++i;
            }
        }
        if (is_first && !norm.empty() && norm[0] == ' ' && (text.empty() || text[0] != ' ')) {
            norm.erase(norm.begin());
        }
        return norm;
    };

    std::vector<std::string> pieces(buf.size());
    for (size_t i = 0; i < buf.size(); ++i) {
        if (buf[i] != unk_token_id_) {
            pieces[i] = piece_for_token(buf[i], i == 0);
        }
    }

    std::vector<llama_token> out;
    out.reserve(buf.size() + 16);
    size_t pos = 0;
    bool aligned = true;
    for (size_t i = 0; i < buf.size();) {
        if (buf[i] != unk_token_id_) {
            const std::string & p = pieces[i];
            if (!p.empty()) {
                if (pos + p.size() <= text.size() && text.compare(pos, p.size(), p) == 0) {
                    pos += p.size();
                } else {
                    aligned = false;
                    break;
                }
            }
            out.push_back(buf[i]);
            ++i;
        } else {
            size_t j = i;
            while (j < buf.size() && buf[j] == unk_token_id_) {
                ++j;
            }
            size_t end_pos = text.size();
            if (j < buf.size()) {
                // Anchor on up to 3 consecutive non-<unk> pieces so an embedded piece
                // cannot false-match inside the unknown byte span.
                std::string anchor;
                for (size_t k = j; k < buf.size() && k < j + 3 && buf[k] != unk_token_id_; ++k) {
                    anchor += pieces[k];
                }
                if (anchor.empty()) {
                    aligned = false;
                    break;
                }
                // Advance at least 1 UTF-8 codepoint for the unknown span before searching.
                size_t search_from = pos;
                if (search_from < text.size()) {
                    uint32_t dummy_cp = 0;
                    decode_utf8_next(text, search_from, dummy_cp);
                }
                size_t found = std::string::npos;
                size_t scan = search_from;
                while (scan <= text.size()) {
                    if (scan + anchor.size() <= text.size() &&
                        text.compare(scan, anchor.size(), anchor) == 0) {
                        found = scan;
                        break;
                    }
                    if (scan >= text.size()) {
                        break;
                    }
                    uint32_t dummy_cp = 0;
                    decode_utf8_next(text, scan, dummy_cp);
                }
                if (found == std::string::npos) {
                    aligned = false;
                    break;
                }
                end_pos = found;
            }
            for (size_t b = pos; b < end_pos; ++b) {
                const unsigned char byte_val = static_cast<unsigned char>(text[b]);
                out.push_back(byte_token_ids_[byte_val]);
            }
            pos = end_pos;
            i = j;
        }
    }
    if (aligned && pos == text.size()) {
        return out;
    }

    // Fallback (e.g. NFKC-normalized characters adjacent to <unk>): codepoint byte-fallback.
    static const std::array<std::string, 5> kSpecials = {
        "<PRE>", "<SUF>", "<READ>", "<MID>", "<END>"};

    out.clear();
    out.reserve(buf.size() + 16);
    std::string chunk;

    auto flush_chunk = [&]() {
        if (!chunk.empty()) {
            const auto part = raw_llama_tokenize(vocab, chunk);
            out.insert(out.end(), part.begin(), part.end());
            chunk.clear();
        }
    };

    pos = 0;
    while (pos < text.size()) {
        // Preserve FIM special tokens verbatim inside chunks (FIM mode only).
        bool matched_special = false;
        if (effective_mode_ == RerankMode::FIM) {
            for (const auto & sp : kSpecials) {
                if (text.compare(pos, sp.size(), sp) == 0) {
                    flush_chunk();
                    const auto sp_toks = raw_llama_tokenize(vocab, sp);
                    out.insert(out.end(), sp_toks.begin(), sp_toks.end());
                    pos += sp.size();
                    matched_special = true;
                    break;
                }
            }
        }
        if (matched_special) {
            continue;
        }

        const size_t start = pos;
        uint32_t cp = 0;
        decode_utf8_next(text, pos, cp);
        const std::string ch = text.substr(start, pos - start);

        const auto probe = raw_llama_tokenize(vocab, ch);
        const bool is_oov =
            probe.empty() || std::find(probe.begin(), probe.end(), unk_token_id_) != probe.end();
        if (is_oov) {
            flush_chunk();
            for (size_t b = start; b < pos; ++b) {
                const unsigned char byte_val = static_cast<unsigned char>(text[b]);
                out.push_back(byte_token_ids_[byte_val]);
            }
        } else {
            chunk.append(ch);
        }
    }
    flush_chunk();
    return out;
}

std::string FimReranker::normalize_reading(const std::string & utf8_text) {
    std::string out;
    out.reserve(utf8_text.size());
    size_t pos = 0;
    uint32_t cp = 0;
    while (decode_utf8_next(utf8_text, pos, cp)) {
        if (cp >= 0x30A1 && cp <= 0x30F6) {  // ァ..ヶ -> ぁ..ゖ (preserving ー U+30FC)
            cp -= 0x60;
        } else if (cp == 0x30FD) {
            cp = 0x309D;
        } else if (cp == 0x30FE) {
            cp = 0x309E;
        }
        append_utf8(out, cp);
    }
    return out;
}

std::string FimReranker::clip_left_utf8(const std::string & utf8_text, int32_t max_chars) {
    if (max_chars <= 0 || utf8_text.empty()) {
        return "";
    }
    std::vector<size_t> offsets;
    offsets.reserve(utf8_text.size());
    size_t pos = 0;
    uint32_t cp = 0;
    while (pos < utf8_text.size()) {
        offsets.push_back(pos);
        decode_utf8_next(utf8_text, pos, cp);
    }
    if (static_cast<int32_t>(offsets.size()) <= max_chars) {
        return utf8_text;
    }
    const size_t start_byte = offsets[offsets.size() - static_cast<size_t>(max_chars)];
    return utf8_text.substr(start_byte);
}

std::string FimReranker::clip_right_utf8(const std::string & utf8_text, int32_t max_chars) {
    if (max_chars <= 0 || utf8_text.empty()) {
        return "";
    }
    size_t pos = 0;
    uint32_t cp = 0;
    int32_t count = 0;
    while (pos < utf8_text.size() && count < max_chars) {
        decode_utf8_next(utf8_text, pos, cp);
        ++count;
    }
    return utf8_text.substr(0, pos);
}

std::string FimReranker::normalize_style_prefix(const std::string & style) {
    size_t start = 0;
    while (start < style.size() &&
           (style[start] == ' ' || style[start] == '\t' || style[start] == '\r' || style[start] == '\n')) {
        ++start;
    }
    size_t end = style.size();
    while (end > start &&
           (style[end - 1] == ' ' || style[end - 1] == '\t' || style[end - 1] == '\r' || style[end - 1] == '\n')) {
        --end;
    }
    if (start >= end) {
        return "";
    }
    const std::string cleaned = style.substr(start, end - start);
    std::string lowered = cleaned;
    for (char & ch : lowered) {
        if (ch >= 'A' && ch <= 'Z') {
            ch = static_cast<char>(ch - 'A' + 'a');
        }
    }

    if (lowered == "none" || lowered == "default" || lowered == "neutral" || cleaned == "なし") {
        return "";
    }
    if (lowered == "standard" || lowered == "std" || lowered == "modern" ||
        cleaned == "標準" || cleaned == "表記:標準" || cleaned == "[表記:標準]") {
        return "[表記:標準]";
    }
    if (lowered == "kana" || lowered == "soft" || lowered == "casual" ||
        cleaned == "かな" || cleaned == "ひらがな" || cleaned == "表記:かな" || cleaned == "[表記:かな]") {
        return "[表記:かな]";
    }
    if (lowered == "formal" || lowered == "kanji" || lowered == "hard" ||
        cleaned == "硬め" || cleaned == "漢字" || cleaned == "表記:硬め" || cleaned == "[表記:硬め]") {
        return "[表記:硬め]";
    }

    const bool starts_bracket =
        cleaned.front() == '[' || cleaned.front() == '<' ||
        (cleaned.size() >= 3 && cleaned.compare(0, 3, "\xE3\x80\x90") == 0);
    const bool ends_bracket =
        cleaned.back() == ']' || cleaned.back() == '>' ||
        (cleaned.size() >= 3 && cleaned.compare(cleaned.size() - 3, 3, "\xE3\x80\x91") == 0);
    if (starts_bracket && ends_bracket) {
        return cleaned;
    }
    return "[" + cleaned + "]";
}

std::vector<float> FimReranker::score(
    const std::string & left,
    const std::string & right,
    const std::string & reading,
    const std::vector<std::string> & candidates,
    float length_penalty,
    const std::string & style) {
    return score_with_metrics(left, right, reading, candidates, length_penalty, 0.0, style).scores;
}

ScoreResult FimReranker::score_with_metrics(
    const std::string & left,
    const std::string & right,
    const std::string & reading,
    const std::vector<std::string> & candidates,
    float length_penalty,
    double timeout_ms,
    const std::string & style,
    const std::atomic<int64_t> * cancel_revision,
    int64_t expected_revision,
    bool collect_token_logprobs) {
    if (!is_loaded()) {
        throw std::runtime_error("FimReranker::score called before load().");
    }

    ScoreResult result;
    if (candidates.empty()) {
        return result;
    }

    const auto t_start = Clock::now();
    DeadlineAbortState abort_state;
    abort_state.cancel_revision = cancel_revision;
    abort_state.expected_revision = expected_revision;
    const bool has_cancel_check = (cancel_revision != nullptr);
    if (has_cancel_check && is_revision_cancelled(abort_state)) {
        result.timed_out = true;
        result.scores = make_baseline_fallback_scores(candidates.size());
        result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
        return result;
    }
    if (timeout_ms > 0.0) {
        abort_state.enabled = true;
        abort_state.deadline =
            t_start + std::chrono::duration_cast<Clock::duration>(
                          std::chrono::duration<double, std::milli>(timeout_ms));
    }
    if (abort_state.enabled || has_cancel_check) {
        llama_set_abort_callback(ctx_, deadline_abort_callback, &abort_state);
    } else {
        llama_set_abort_callback(ctx_, nullptr, nullptr);
    }

    struct CallbackAndThreadpoolGuard {
        llama_context * ctx;
        ggml_threadpool * * threadpool_ptr;
        ~CallbackAndThreadpoolGuard() {
            llama_set_abort_callback(ctx, nullptr, nullptr);
            if (threadpool_ptr != nullptr && *threadpool_ptr != nullptr) {
                ggml_threadpool_pause(*threadpool_ptr);
            }
        }
    };
    CallbackAndThreadpoolGuard outer_guard{ctx_, &threadpool_};

    // 1. Prepare prefix & candidate token sequences matching PyTorchFimScorer (FIM or PROSE).
    const std::string clipped_left = clip_left_utf8(left, options_.max_left_chars);
    const std::string effective_style =
        style.empty() ? normalize_style_prefix(options_.default_style)
                      : normalize_style_prefix(style);
    const size_t k_total = candidates.size();
    std::vector<llama_token> prefix_tokens;
    std::vector<std::vector<llama_token>> cand_tokens(k_total);
    size_t max_cand_len = 0;

    std::vector<std::vector<int32_t>> body_utf16_ends;
    std::vector<size_t> orig_body_lens;
    const bool want_tok_logps =
        collect_token_logprobs && effective_mode_ == RerankMode::PROSE && length_penalty == 0.0f;

    auto populate_token_logprobs = [&](
        size_t total_hoisted,
        const std::vector<std::vector<float>> & raw_tok_logps) {
        result.token_utf16_ends.resize(k_total);
        result.token_log_probs.resize(k_total);
        result.hoisted_utf16_ends.assign(k_total, -1);
        if (raw_tok_logps.size() != k_total ||
            body_utf16_ends.size() != k_total ||
            orig_body_lens.size() != k_total) {
            return;
        }
        for (size_t k = 0; k < k_total; ++k) {
            const size_t body_len = orig_body_lens[k];
            const auto & ends = body_utf16_ends[k];
            if (body_len == 0 || ends.size() != body_len || total_hoisted > body_len) {
                continue;
            }
            int32_t hoisted_u16 = 0;
            if (total_hoisted > 0) {
                hoisted_u16 = ends[total_hoisted - 1];
                if (hoisted_u16 < 0) {
                    continue;
                }
            }
            const auto & raw = raw_tok_logps[k];
            if (raw.size() < body_len - total_hoisted) {
                continue;
            }
            std::vector<float> full_lps(body_len, 0.0f);
            for (size_t j = total_hoisted; j < body_len; ++j) {
                full_lps[j] = raw[j - total_hoisted];
            }
            result.token_utf16_ends[k] = std::move(body_utf16_ends[k]);
            result.token_log_probs[k] = std::move(full_lps);
            result.hoisted_utf16_ends[k] = hoisted_u16;
        }
    };

    if (effective_mode_ == RerankMode::PROSE) {
        const std::string clipped_right = clip_right_utf8(right, options_.max_prose_right_chars);
        const bool has_left = !clipped_left.empty();

        const std::vector<llama_token> * style_toks_ptr = nullptr;
        static const std::vector<llama_token> kEmptyStyleToks;
        if (effective_style.empty()) {
            style_toks_ptr = &kEmptyStyleToks;
        } else {
            if (effective_style != cached_style_key_) {
                cached_style_tokens_ = tokenize(" " + effective_style);
                cached_style_key_ = effective_style;
            }
            style_toks_ptr = &cached_style_tokens_;
        }
        const auto & style_toks = *style_toks_ptr;
        const size_t pinned_prefix_len = 1 + style_toks.size();

        prefix_tokens.push_back(bos_token_id_);
        prefix_tokens.insert(prefix_tokens.end(), style_toks.begin(), style_toks.end());
        if (has_left) {
            const auto left_toks = tokenize(" " + clipped_left);
            prefix_tokens.insert(prefix_tokens.end(), left_toks.begin(), left_toks.end());
        }

        const size_t max_cand_budget = static_cast<size_t>(
            std::max<int32_t>(1, options_.max_seq_len - static_cast<int32_t>(pinned_prefix_len)));
        // Tokenize `clipped_right` separately once outside the candidate loop so characters across
        // the cursor boundary cannot fuse into unrelated tokens (e.g. `この先` + `生き残るには`
        // erroneously merging `先`+`生` into `先生`). Symmetric with left|candidate boundary.
        const std::vector<llama_token> right_toks =
            clipped_right.empty() ? std::vector<llama_token>{} : tokenize(clipped_right);

        std::vector<std::vector<llama_token>> body_tokens(k_total);
        if (want_tok_logps) {
            body_utf16_ends.resize(k_total);
            orig_body_lens.assign(k_total, 0);
        }
        const llama_vocab * vocab_for_spans = want_tok_logps ? llama_model_get_vocab(model_) : nullptr;
        size_t max_body_len = 0;
        for (size_t k = 0; k < k_total; ++k) {
            auto toks = has_left ? tokenize(candidates[k]) : tokenize(" " + candidates[k]);
            if (toks.empty()) {
                toks.push_back(unk_token_id_ >= 0 ? unk_token_id_ : 0);
            }
            if (toks.size() > max_cand_budget) {
                toks.resize(max_cand_budget);
            }
            if (want_tok_logps) {
                orig_body_lens[k] = toks.size();
                body_utf16_ends[k] = compute_body_token_utf16_ends(
                    vocab_for_spans,
                    candidates[k],
                    toks,
                    unk_token_id_,
                    /*had_prepended_space=*/!has_left);
            }
            max_body_len = std::max(max_body_len, toks.size());
            const size_t full_len = std::min(toks.size() + right_toks.size(), max_cand_budget);
            max_cand_len = std::max(max_cand_len, full_len);
            body_tokens[k] = std::move(toks);
        }

        if (static_cast<int32_t>(prefix_tokens.size() + max_cand_len) > options_.max_seq_len) {
            const int32_t budget =
                std::max<int32_t>(1, options_.max_seq_len - static_cast<int32_t>(max_cand_len));
            std::vector<llama_token> trimmed;
            trimmed.reserve(static_cast<size_t>(budget));
            if (budget == 1) {
                trimmed.push_back(bos_token_id_);
            } else if (!prefix_tokens.empty() && prefix_tokens[0] == bos_token_id_) {
                const size_t pinned = std::min(
                    pinned_prefix_len,
                    std::min(prefix_tokens.size(), static_cast<size_t>(budget)));
                trimmed.insert(
                    trimmed.end(),
                    prefix_tokens.begin(),
                    prefix_tokens.begin() + static_cast<std::ptrdiff_t>(pinned));
                const size_t tail_count = static_cast<size_t>(budget) - pinned;
                if (tail_count > 0) {
                    trimmed.insert(
                        trimmed.end(),
                        prefix_tokens.end() - static_cast<std::ptrdiff_t>(tail_count),
                        prefix_tokens.end());
                }
            } else {
                trimmed.insert(
                    trimmed.end(),
                    prefix_tokens.end() - static_cast<std::ptrdiff_t>(budget),
                    prefix_tokens.end());
            }
            prefix_tokens = std::move(trimmed);
        }

        // Right-Context Two-Stage Exact-Preserving Evaluation:
        // When right context is present and K is large (e.g. K=16..32), duplicating `right_toks`
        // across every leaf multiplies trie nodes by ~3-5x. Because exact PROSE log-likelihood
        // decomposes additively as log P(cand | left) + log P(right | left + cand), Stage 1 scores
        // all K candidate bodies in one compact pass (warming prefix + top-3 body spines in KV),
        // and Stage 2 scores a conservative shortlist WITH `right_toks` reusing the warm KV cache.
        const size_t target_shortlist = has_left ? 8u : 10u;
        const bool all_fit_with_right = (max_body_len + right_toks.size() <= max_cand_budget);
        const bool use_two_stage =
            (length_penalty == 0.0f) &&
            (right_toks.size() >= 2) &&
            all_fit_with_right &&
            (k_total >= target_shortlist + 4) &&
            ((k_total - target_shortlist) * right_toks.size() >= 20);

        if (use_two_stage) {
            // Hoist any common prefix shared by ALL candidate bodies once before Stage 1 so
            // Stage 1 and Stage 2 share the exact same prefix_tokens and additive score baseline.
            size_t min_body_len = body_tokens[0].size();
            for (size_t k = 1; k < k_total; ++k) {
                min_body_len = std::min(min_body_len, body_tokens[k].size());
            }
            size_t common_c = 0;
            while (common_c + 1 < min_body_len) {
                const llama_token tok = body_tokens[0][common_c];
                bool all_match = true;
                for (size_t k = 1; k < k_total; ++k) {
                    if (body_tokens[k][common_c] != tok) {
                        all_match = false;
                        break;
                    }
                }
                if (!all_match) {
                    break;
                }
                ++common_c;
            }
            if (common_c > 0) {
                prefix_tokens.insert(
                    prefix_tokens.end(),
                    body_tokens[0].begin(),
                    body_tokens[0].begin() + static_cast<std::ptrdiff_t>(common_c));
                for (size_t k = 0; k < k_total; ++k) {
                    body_tokens[k].erase(
                        body_tokens[k].begin(),
                        body_tokens[k].begin() + static_cast<std::ptrdiff_t>(common_c));
                }
            }

            std::vector<float> stage1_scores;
            std::vector<std::vector<float>> stage1_tok_logps;
            if (!score_token_sequences(
                    prefix_tokens,
                    body_tokens,
                    /*length_penalty=*/0.0f,
                    /*allow_hoist_common_prefix=*/false,
                    abort_state,
                    has_cancel_check,
                    stage1_scores,
                    want_tok_logps ? &stage1_tok_logps : nullptr,
                    nullptr)) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }
            if (want_tok_logps) {
                populate_token_logprobs(common_c, stage1_tok_logps);
            }

            if ((has_cancel_check && is_revision_cancelled(abort_state)) ||
                (abort_state.enabled && Clock::now() >= abort_state.deadline)) {
                abort_state.aborted = true;
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }

            std::vector<uint8_t> selected(k_total, 0);
            const size_t incumbent_keep = std::min<size_t>(4u, k_total);
            for (size_t k = 0; k < incumbent_keep; ++k) {
                selected[k] = 1;
            }
            std::vector<size_t> order(k_total);
            for (size_t k = 0; k < k_total; ++k) {
                order[k] = k;
            }
            std::stable_sort(order.begin(), order.end(), [&](size_t a, size_t b) {
                return stage1_scores[a] > stage1_scores[b];
            });
            const float best_stage1 = stage1_scores[order[0]];
            size_t selected_count = incumbent_keep;
            const size_t max_shortlist = std::min<size_t>(k_total, target_shortlist + 2u);
            for (size_t idx : order) {
                if (selected[idx]) {
                    continue;
                }
                if (selected_count < target_shortlist ||
                    (selected_count < max_shortlist && stage1_scores[idx] >= best_stage1 - 6.0f)) {
                    selected[idx] = 1;
                    ++selected_count;
                }
            }

            std::vector<size_t> shortlist_idx;
            shortlist_idx.reserve(selected_count);
            std::vector<std::vector<llama_token>> stage2_cands;
            stage2_cands.reserve(selected_count);
            for (size_t k = 0; k < k_total; ++k) {
                if (!selected[k]) {
                    continue;
                }
                shortlist_idx.push_back(k);
                std::vector<llama_token> full_toks;
                full_toks.reserve(body_tokens[k].size() + right_toks.size());
                full_toks.insert(full_toks.end(), body_tokens[k].begin(), body_tokens[k].end());
                full_toks.insert(full_toks.end(), right_toks.begin(), right_toks.end());
                stage2_cands.push_back(std::move(full_toks));
            }

            std::vector<float> stage2_scores;
            if (!score_token_sequences(
                    prefix_tokens,
                    stage2_cands,
                    /*length_penalty=*/0.0f,
                    /*allow_hoist_common_prefix=*/false,
                    abort_state,
                    has_cancel_check,
                    stage2_scores)) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }

            result.scores.assign(k_total, 0.0f);
            float min_right_delta = 0.0f;
            bool has_delta = false;
            for (size_t m = 0; m < shortlist_idx.size(); ++m) {
                const size_t orig_k = shortlist_idx[m];
                result.scores[orig_k] = stage2_scores[m];
                const float delta = stage2_scores[m] - stage1_scores[orig_k];
                if (!has_delta || delta < min_right_delta) {
                    min_right_delta = delta;
                    has_delta = true;
                }
            }
            if (min_right_delta > 0.0f) {
                min_right_delta = 0.0f;
            }
            for (size_t k = 0; k < k_total; ++k) {
                if (selected[k]) {
                    continue;
                }
                bool matched_dup = false;
                for (size_t m = 0; m < shortlist_idx.size(); ++m) {
                    if (body_tokens[k] == body_tokens[shortlist_idx[m]]) {
                        result.scores[k] = stage2_scores[m];
                        matched_dup = true;
                        break;
                    }
                }
                if (!matched_dup) {
                    result.scores[k] = stage1_scores[k] + min_right_delta - 2.0f;
                }
            }
            result.elapsed_ms =
                std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
            result.timed_out = false;
            return result;
        }

        for (size_t k = 0; k < k_total; ++k) {
            auto toks = std::move(body_tokens[k]);
            if (!right_toks.empty()) {
                toks.insert(toks.end(), right_toks.begin(), right_toks.end());
            }
            if (toks.size() > max_cand_budget) {
                toks.resize(max_cand_budget);
            }
            cand_tokens[k] = std::move(toks);
        }
    } else {
        const std::string clipped_right = clip_right_utf8(right, options_.max_right_chars);
        const std::string norm_reading = normalize_reading(reading);
        const std::string fim_left =
            effective_style.empty()
                ? clipped_left
                : (clipped_left.empty() ? effective_style : (effective_style + " " + clipped_left));

        std::string prefix_text;
        prefix_text.reserve(fim_left.size() + clipped_right.size() + norm_reading.size() + 32);
        prefix_text += "<PRE>";
        prefix_text += fim_left;
        prefix_text += "<SUF>";
        prefix_text += clipped_right;
        prefix_text += "<READ>";
        prefix_text += norm_reading;
        prefix_text += "<MID>";

        prefix_tokens = tokenize(prefix_text);
        if (prefix_tokens.empty()) {
            throw std::runtime_error("FIM prefix tokenized to empty sequence.");
        }

        for (size_t k = 0; k < k_total; ++k) {
            std::string suffix = candidates[k] + "<END>";
            cand_tokens[k] = tokenize(suffix);
            if (cand_tokens[k].empty()) {
                throw std::runtime_error("Candidate tokenized to empty sequence.");
            }
            max_cand_len = std::max(max_cand_len, cand_tokens[k].size());
        }

        if (static_cast<int32_t>(prefix_tokens.size() + max_cand_len) > options_.max_seq_len) {
            const int32_t budget =
                std::max<int32_t>(2, options_.max_seq_len - static_cast<int32_t>(max_cand_len));
            std::vector<llama_token> trimmed;
            trimmed.reserve(static_cast<size_t>(budget));
            if (pre_token_id_ >= 0 && prefix_tokens[0] == pre_token_id_) {
                trimmed.push_back(pre_token_id_);
                const size_t tail_count = static_cast<size_t>(budget - 1);
                trimmed.insert(
                    trimmed.end(),
                    prefix_tokens.end() - static_cast<std::ptrdiff_t>(tail_count),
                    prefix_tokens.end());
            } else {
                trimmed.insert(
                    trimmed.end(),
                    prefix_tokens.end() - static_cast<std::ptrdiff_t>(budget),
                    prefix_tokens.end());
            }
            prefix_tokens = std::move(trimmed);
        }
    }

    std::vector<std::vector<float>> single_tok_logps;
    size_t single_hoisted_c = 0;
    if (!score_token_sequences(
            prefix_tokens,
            cand_tokens,
            length_penalty,
            /*allow_hoist_common_prefix=*/true,
            abort_state,
            has_cancel_check,
            result.scores,
            want_tok_logps ? &single_tok_logps : nullptr,
            want_tok_logps ? &single_hoisted_c : nullptr)) {
        result.timed_out = true;
        result.scores = make_baseline_fallback_scores(k_total);
        result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
        return result;
    }
    if (want_tok_logps) {
        populate_token_logprobs(single_hoisted_c, single_tok_logps);
    }

    result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
    result.timed_out = false;
    return result;
}

bool FimReranker::score_token_sequences(
    std::vector<int32_t> & prefix_tokens,
    std::vector<std::vector<int32_t>> & cand_tokens,
    float length_penalty,
    bool allow_hoist_common_prefix,
    RerankerAbortState & abort_state,
    bool has_cancel_check,
    std::vector<float> & out_scores,
    std::vector<std::vector<float>> * out_token_logprobs,
    size_t * out_hoisted_count) {
    const size_t k_total = cand_tokens.size();
    if (out_hoisted_count != nullptr) {
        *out_hoisted_count = 0;
    }
    if (k_total == 0) {
        out_scores.clear();
        if (out_token_logprobs != nullptr) {
            out_token_logprobs->clear();
        }
        return true;
    }
    if (prefix_tokens.empty()) {
        throw std::runtime_error("FimReranker::score_token_sequences called with empty prefix.");
    }

    auto is_cancelled_or_timed_out = [&]() -> bool {
        if (has_cancel_check && is_revision_cancelled(abort_state)) {
            abort_state.aborted = true;
            return true;
        }
        if (abort_state.enabled && Clock::now() >= abort_state.deadline) {
            abort_state.aborted = true;
            return true;
        }
        return false;
    };

    if (is_cancelled_or_timed_out()) {
        return false;
    }

    // When length_penalty == 0.0f (exact joint log-likelihood), any token prefix C shared by
    // ALL candidates contributes the exact same additive constant log P(C | prefix) to every
    // candidate's score. Hoisting C into prefix_tokens preserves every pairwise score delta
    // bit-for-bit while skipping LM-head matmuls on C AND caching C in the persistent KV cache
    // across consecutive keystrokes of multi-bunsetsu sentences.
    if (allow_hoist_common_prefix && length_penalty == 0.0f && k_total >= 2) {
        size_t min_len = cand_tokens[0].size();
        for (size_t k = 1; k < k_total; ++k) {
            min_len = std::min(min_len, cand_tokens[k].size());
        }
        size_t common_c = 0;
        while (common_c + 1 < min_len) {
            const llama_token tok = cand_tokens[0][common_c];
            bool all_match = true;
            for (size_t k = 1; k < k_total; ++k) {
                if (cand_tokens[k][common_c] != tok) {
                    all_match = false;
                    break;
                }
            }
            if (!all_match) {
                break;
            }
            ++common_c;
        }
        if (common_c > 0) {
            prefix_tokens.insert(
                prefix_tokens.end(),
                cand_tokens[0].begin(),
                cand_tokens[0].begin() + static_cast<std::ptrdiff_t>(common_c));
            for (size_t k = 0; k < k_total; ++k) {
                cand_tokens[k].erase(
                    cand_tokens[k].begin(),
                    cand_tokens[k].begin() + static_cast<std::ptrdiff_t>(common_c));
            }
            if (out_hoisted_count != nullptr) {
                *out_hoisted_count = common_c;
            }
        }
    }

    if (out_token_logprobs != nullptr) {
        out_token_logprobs->resize(k_total);
        for (size_t k = 0; k < k_total; ++k) {
            (*out_token_logprobs)[k].assign(cand_tokens[k].size(), 0.0f);
        }
    }

    const int32_t p_len = static_cast<int32_t>(prefix_tokens.size());
    const int32_t n_vocab = vocab_size();
    std::vector<double> sum_logp(k_total, 0.0);

    llama_memory_t mem = llama_get_memory(ctx_);

    struct KvRollbackGuard {
        llama_memory_t mem;
        std::array<CachedSpine, kMaxCachedSpines> * spines;
        bool preserve_kv_cache = false;
        bool kv_dirty = false;
        bool preserve_all_existing_spines = false;
        bool promotion_started = false;
        int32_t work_seq_begin = 1;
        int32_t work_seq_end = 1;
        int32_t safe_seq0_prefix = 0;
        ~KvRollbackGuard() {
            if (preserve_kv_cache || !kv_dirty) {
                return;
            }
            auto clear_all = [&]() {
                if (mem != nullptr) {
                    llama_memory_clear(mem, /*data=*/false);
                }
                if (spines != nullptr) {
                    for (auto & sp : *spines) {
                        sp.tokens.clear();
                        sp.rows.clear();
                        sp.shared_prefix_len_with_spine0 = 0;
                    }
                }
            };
            if (promotion_started || mem == nullptr) {
                clear_all();
                return;
            }
            if (preserve_all_existing_spines) {
                bool ok = true;
                for (int32_t sid = work_seq_begin; sid < work_seq_end; ++sid) {
                    if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(sid), -1, -1)) {
                        ok = false;
                    }
                }
                if (!ok) {
                    clear_all();
                }
                return;
            }
            bool rolled_back = false;
            if (safe_seq0_prefix > 0) {
                rolled_back = true;
                for (int32_t sid = 1; sid < work_seq_end; ++sid) {
                    if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(sid), -1, -1)) {
                        rolled_back = false;
                    }
                }
                if (rolled_back &&
                    !llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/safe_seq0_prefix, /*p1=*/-1)) {
                    rolled_back = false;
                }
                if (rolled_back && spines != nullptr) {
                    const size_t keep = static_cast<size_t>(safe_seq0_prefix);
                    if ((*spines)[0].tokens.size() > keep) {
                        (*spines)[0].tokens.resize(keep);
                    }
                    if ((*spines)[0].rows.size() > keep) {
                        (*spines)[0].rows.resize(keep);
                    }
                    for (int32_t sp = 1; sp < kMaxCachedSpines; ++sp) {
                        (*spines)[static_cast<size_t>(sp)].tokens.clear();
                        (*spines)[static_cast<size_t>(sp)].rows.clear();
                        (*spines)[static_cast<size_t>(sp)].shared_prefix_len_with_spine0 = 0;
                    }
                }
            }
            if (!rolled_back) {
                clear_all();
            }
        }
    };

    KvRollbackGuard guard{mem, &cached_spines_};

    const int32_t n_seq_max_ctx = static_cast<int32_t>(std::max<uint32_t>(1, llama_n_seq_max(ctx_)));
    const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(ctx_));
    const int32_t n_ubatch = static_cast<int32_t>(llama_n_ubatch(ctx_));
    const int32_t single_pass_batch_cap = std::min<int32_t>(options_.n_batch, n_ubatch);

    auto finalize_scores = [&]() {
        out_scores.resize(k_total);
        for (size_t k = 0; k < k_total; ++k) {
            const double denom = (length_penalty == 0.0f)
                ? 1.0
                : std::pow(
                      static_cast<double>(cand_tokens[k].size()),
                      static_cast<double>(length_penalty));
            out_scores[k] = static_cast<float>(sum_logp[k] / denom);
        }
    };

    auto trim_stale_prefix_logits = [&](CachedSpine & spine0, int32_t current_p_len) {
        const size_t keep_from = (current_p_len > 9) ? static_cast<size_t>(current_p_len - 9) : 0;
        for (size_t idx = 0; idx < keep_from && idx < spine0.rows.size(); ++idx) {
            auto & stale = spine0.rows[idx];
            if (stale.valid || !stale.logits.empty()) {
                stale.valid = false;
                stale.lse = 0.0;
                std::vector<float>().swap(stale.logits);
            }
        }
    };

    auto find_cached_row = [&](int32_t sp, int32_t pos) -> const CachedLogitRow * {
        if (sp < 0 || sp >= kMaxCachedSpines || pos < 0) {
            return nullptr;
        }
        const auto & spine = cached_spines_[static_cast<size_t>(sp)];
        if (static_cast<size_t>(pos) < spine.rows.size()) {
            const auto & row = spine.rows[static_cast<size_t>(pos)];
            if (row.valid && static_cast<int32_t>(row.logits.size()) == n_vocab) {
                return &row;
            }
        }
        if (sp > 0 && pos < spine.shared_prefix_len_with_spine0) {
            const auto & s0 = cached_spines_[0];
            if (static_cast<size_t>(pos) < s0.rows.size()) {
                const auto & row0 = s0.rows[static_cast<size_t>(pos)];
                if (row0.valid && static_cast<int32_t>(row0.logits.size()) == n_vocab) {
                    return &row0;
                }
            }
        }
        return nullptr;
    };

    auto count_live_spines = [&]() -> int32_t {
        int32_t count = 0;
        for (int32_t sp = 0; sp < kMaxCachedSpines; ++sp) {
            if (!cached_spines_[static_cast<size_t>(sp)].tokens.empty()) {
                ++count;
            }
        }
        return count;
    };

    // Collapse multi-spine KV state down to a single live spine at seq_id=0 (promoting keep_sp
    // into slot 0 if keep_sp > 0, while preserving all valid shared prefix/candidate logit rows).
    auto collapse_to_single_spine = [&](int32_t keep_sp, int32_t & p_lcp_inout) {
        const int32_t live = count_live_spines();
        if (live <= 0) {
            return;
        }
        if (keep_sp < 0 || keep_sp >= kMaxCachedSpines ||
            cached_spines_[static_cast<size_t>(keep_sp)].tokens.empty()) {
            llama_memory_clear(mem, /*data=*/false);
            clear_cached_spines();
            p_lcp_inout = 0;
            return;
        }
        // llama.cpp fills the earliest free cells. After dropping sibling paths, a
        // token kept beyond a gap would be read *after* newly appended tokens by
        // CPU attention. Its finite-precision reduction then depends on old batches.
        p_lcp_inout = std::min(p_lcp_inout, cached_spines_[static_cast<size_t>(keep_sp)].contiguous_prefix);
        if (keep_sp == 0) {
            bool ok = true;
            for (int32_t sp = 1; sp < kMaxCachedSpines; ++sp) {
                if (!cached_spines_[static_cast<size_t>(sp)].tokens.empty()) {
                    if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(sp), -1, -1)) {
                        ok = false;
                    }
                    cached_spines_[static_cast<size_t>(sp)].tokens.clear();
                    cached_spines_[static_cast<size_t>(sp)].rows.clear();
                    cached_spines_[static_cast<size_t>(sp)].shared_prefix_len_with_spine0 = 0;
                }
            }
            if (!ok) {
                llama_memory_clear(mem, /*data=*/false);
                clear_cached_spines();
                p_lcp_inout = 0;
            }
            return;
        }

        // Preserve any valid rows shared with spine 0 before overwriting slot 0.
        auto & dst = cached_spines_[static_cast<size_t>(keep_sp)];
        const int32_t shared_lim = std::min<int32_t>(
            dst.shared_prefix_len_with_spine0,
            static_cast<int32_t>(dst.tokens.size()));
        if (shared_lim > 0) {
            if (dst.rows.size() < dst.tokens.size()) {
                dst.rows.resize(dst.tokens.size());
            }
            const int32_t keep_from = (p_lcp_inout > 9) ? (p_lcp_inout - 9) : 0;
            for (int32_t pos = keep_from; pos < shared_lim; ++pos) {
                if (!dst.rows[static_cast<size_t>(pos)].valid &&
                    static_cast<size_t>(pos) < cached_spines_[0].rows.size() &&
                    cached_spines_[0].rows[static_cast<size_t>(pos)].valid) {
                    dst.rows[static_cast<size_t>(pos)] =
                        std::move(cached_spines_[0].rows[static_cast<size_t>(pos)]);
                }
            }
        }

        bool ok = llama_memory_seq_rm(mem, /*seq_id=*/0, -1, -1);
        if (ok) {
            llama_memory_seq_cp(mem, static_cast<llama_seq_id>(keep_sp), /*seq_id_dst=*/0, 0, -1);
        }
        for (int32_t sp = 1; sp < kMaxCachedSpines; ++sp) {
            if (!cached_spines_[static_cast<size_t>(sp)].tokens.empty()) {
                if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(sp), -1, -1)) {
                    ok = false;
                }
            }
        }
        if (ok) {
            cached_spines_[0] = std::move(dst);
            cached_spines_[0].shared_prefix_len_with_spine0 = 0;
            for (int32_t sp = 1; sp < kMaxCachedSpines; ++sp) {
                cached_spines_[static_cast<size_t>(sp)].tokens.clear();
                cached_spines_[static_cast<size_t>(sp)].rows.clear();
                cached_spines_[static_cast<size_t>(sp)].shared_prefix_len_with_spine0 = 0;
            }
            trim_stale_prefix_logits(cached_spines_[0], p_len);
        } else {
            llama_memory_clear(mem, /*data=*/false);
            clear_cached_spines();
            p_lcp_inout = 0;
        }
    };

    // Pad batch n_tokens (and matching LM-head n_outputs) to a multiple of 4 when rem == 2 or 3
    // via 1-2 isolated dummy tokens on `pad_sid` so ggml-cpu repack executes 4-row GEMM instead
    // of 2-3 sequential GEMVs (~10-22% faster, bit-exact on all real tokens).
    auto compute_gemm4_pad = [&](int32_t real_tokens, int32_t pad_sid, int32_t batch_cap, int32_t kv_used) -> int32_t {
        const int32_t rem = real_tokens & 3;
        if (rem != 2 && rem != 3) {
            return 0;
        }
        const int32_t pad = 4 - rem;
        if (pad_sid >= n_seq_max_ctx ||
            real_tokens + pad > batch_cap ||
            kv_used + pad > n_ctx ||
            (real_tokens < 64 && real_tokens + pad >= 64)) {
            return 0;
        }
        return pad;
    };

    auto append_gemm4_padding = [&](llama_batch * batch, int32_t real_tokens, int32_t real_outputs, int32_t pad, int32_t pad_sid) {
        if (pad <= 0) {
            return;
        }
        const int32_t out_rem = real_outputs & 3;
        const int32_t out_pad = ((out_rem == 2 || out_rem == 3) && (4 - out_rem) <= pad) ? (4 - out_rem) : 0;
        for (int32_t d = 0; d < pad; ++d) {
            const int32_t bi = real_tokens + d;
            batch->token[bi] = bos_token_id_;
            batch->pos[bi] = d;
            batch->n_seq_id[bi] = 1;
            batch->seq_id[bi][0] = static_cast<llama_seq_id>(pad_sid);
            batch->logits[bi] = (d < out_pad) ? 1 : 0;
        }
        batch->n_tokens = real_tokens + pad;
    };

    // Helper: prefill uncached prefix tokens [p_lcp, p_len) onto seq_id=0 in <= n_ubatch chunks
    // and populate cached_spines_[0].tokens/rows[p_len - 1]. Assumes single-spine mode (seq 0 only).
    auto ensure_prefix_prefilled_on_seq0 = [&](int32_t & p_lcp_inout) -> bool {
        auto & spine0 = cached_spines_[0];
        if (p_lcp_inout == p_len &&
            static_cast<size_t>(p_len - 1) < spine0.rows.size() &&
            spine0.rows[static_cast<size_t>(p_len - 1)].valid &&
            static_cast<int32_t>(spine0.rows[static_cast<size_t>(p_len - 1)].logits.size()) == n_vocab) {
            return true;
        }
        if (p_lcp_inout == p_len) {
            p_lcp_inout = std::max<int32_t>(0, p_len - 1);
        }
        guard.kv_dirty = true;
        guard.preserve_all_existing_spines = false;
        guard.safe_seq0_prefix = p_lcp_inout;
        guard.work_seq_begin = 1;
        guard.work_seq_end = 1;
        if (p_lcp_inout > 0 && static_cast<size_t>(p_lcp_inout) < spine0.tokens.size()) {
            if (!llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/p_lcp_inout, /*p1=*/-1)) {
                p_lcp_inout = 0;
            }
        }
        if (p_lcp_inout == 0) {
            guard.safe_seq0_prefix = 0;
            llama_memory_clear(mem, /*data=*/false);
            clear_cached_spines();
        }
        const size_t keep_pref_rows = std::min(
            spine0.rows.size(),
            static_cast<size_t>(std::max<int32_t>(0, p_lcp_inout)));
        spine0.rows.resize(keep_pref_rows);
        if (spine0.tokens.size() > static_cast<size_t>(p_lcp_inout)) {
            spine0.tokens.resize(static_cast<size_t>(p_lcp_inout));
        }

        ensure_threadpool();
        int32_t pref_pos = p_lcp_inout;
        while (pref_pos < p_len) {
            if (is_cancelled_or_timed_out()) {
                return false;
            }
            const int32_t chunk = std::min<int32_t>(n_ubatch, p_len - pref_pos);
            const int32_t pref_pad = compute_gemm4_pad(chunk, /*pad_sid=*/1, n_ubatch, pref_pos + chunk);
            llama_batch * pbatch = acquire_reusable_batch(chunk + pref_pad, 1);
            pbatch->n_tokens = chunk;
            int32_t pref_outputs = 0;
            for (int32_t i = 0; i < chunk; ++i) {
                const int32_t pos = pref_pos + i;
                pbatch->token[i] = prefix_tokens[static_cast<size_t>(pos)];
                pbatch->pos[i] = pos;
                pbatch->n_seq_id[i] = 1;
                pbatch->seq_id[i][0] = 0;
                const int8_t want_logit = (pos == p_len - 1) ? 1 : 0;
                pbatch->logits[i] = want_logit;
                pref_outputs += want_logit;
            }
            if (pref_pad > 0) {
                append_gemm4_padding(pbatch, chunk, pref_outputs, pref_pad, /*pad_sid=*/1);
                guard.work_seq_end = std::max<int32_t>(guard.work_seq_end, 2);
            }
            threadpool_used_in_compute_ = threadpool_ != nullptr;
            const int32_t prc = llama_decode(ctx_, *pbatch);
            if (prc == 0) {
                reap_retired_threadpools();
            }
            if (prc == 2 || abort_state.aborted) {
                return false;
            }
            if (prc != 0) {
                throw std::runtime_error(
                    "llama_decode failed during chunked prefix prefill (rc=" + std::to_string(prc) + ").");
            }
            if (pref_pad > 0) {
                if (!llama_memory_seq_rm(mem, /*seq_id=*/1, -1, -1)) {
                    throw std::runtime_error("llama_memory_seq_rm failed for prefix pad sequence.");
                }
                guard.work_seq_end = 1;
            }
            const int32_t next_pos = pref_pos + chunk;
            spine0.tokens.insert(
                spine0.tokens.end(),
                prefix_tokens.begin() + static_cast<std::ptrdiff_t>(pref_pos),
                prefix_tokens.begin() + static_cast<std::ptrdiff_t>(next_pos));
            spine0.rows.resize(static_cast<size_t>(next_pos));
            spine0.contiguous_prefix = next_pos;
            spine0.packed_cache = true;
            guard.safe_seq0_prefix = next_pos;
            if (next_pos == p_len) {
                const float * root_logits = llama_get_logits_ith(ctx_, chunk - 1);
                if (root_logits == nullptr) {
                    throw std::runtime_error("llama_get_logits_ith returned null after chunked prefix prefill.");
                }
                auto & rrow = spine0.rows[static_cast<size_t>(p_len - 1)];
                rrow.logits.assign(root_logits, root_logits + n_vocab);
                rrow.lse = compute_log_sum_exp(root_logits, n_vocab);
                rrow.valid = true;
            }
            pref_pos = next_pos;
        }
        trim_stale_prefix_logits(spine0, p_len);
        p_lcp_inout = p_len;
        return true;
    };

    struct TrieNode {
        llama_token token = 0;
        int32_t depth = -1;
        int32_t parent = -1;
        int32_t batch_idx = -1;
        int32_t cached_spine = -1;
        int32_t cached_pos = -1;
        std::vector<llama_seq_id> seq_ids;
        std::vector<std::pair<llama_token, int32_t>> children;
        std::vector<std::pair<size_t, llama_token>> score_edges;  // (cand_idx, target_token)
    };

    std::vector<TrieNode> nodes;
    nodes.reserve(std::min<size_t>(k_total * 4 + 1, 512));
    nodes.emplace_back();  // node 0 = virtual root corresponding to prefix_tokens[p_len - 1]
    nodes[0].batch_idx = p_len - 1;

    std::vector<int32_t> cand_last_node(k_total, 0);
    for (size_t k = 0; k < k_total; ++k) {
        const auto & ctoks = cand_tokens[k];
        int32_t cur = 0;
        for (size_t j = 0; j < ctoks.size(); ++j) {
            const llama_token tok = ctoks[j];
            nodes[static_cast<size_t>(cur)].score_edges.emplace_back(k, tok);
            if (j + 1 < ctoks.size()) {
                int32_t next_node = -1;
                for (const auto & ch : nodes[static_cast<size_t>(cur)].children) {
                    if (ch.first == tok) {
                        next_node = ch.second;
                        break;
                    }
                }
                if (next_node < 0) {
                    next_node = static_cast<int32_t>(nodes.size());
                    nodes[static_cast<size_t>(cur)].children.emplace_back(tok, next_node);
                    TrieNode tn;
                    tn.token = tok;
                    tn.depth = static_cast<int32_t>(j);
                    tn.parent = cur;
                    nodes.push_back(std::move(tn));
                }
                cur = next_node;
            }
        }
        cand_last_node[k] = cur;
    }

    // Assign minimal seq_ids ONLY to trie leaves (internal nodes with no children).
    // Prioritize assigning seq_id=0 to a leaf extending candidate 0's path so persistent seq_id=0
    // spine caching matches candidate 0 across keystrokes without extra KV trimming.
    int32_t spine0_leaf = 0;
    if (nodes.size() > 1) {
        int32_t walk = (cand_last_node[0] > 0) ? cand_last_node[0] : nodes[0].children[0].second;
        while (!nodes[static_cast<size_t>(walk)].children.empty()) {
            walk = nodes[static_cast<size_t>(walk)].children[0].second;
        }
        spine0_leaf = walk;
    }

    std::vector<int32_t> leaf_of_seq;
    int32_t next_seq_id = 0;
    auto assign_leaf_seq_id = [&](int32_t leaf_u) {
        const llama_seq_id sid = static_cast<llama_seq_id>(next_seq_id++);
        leaf_of_seq.push_back(leaf_u);
        int32_t cur = leaf_u;
        while (cur > 0) {
            nodes[static_cast<size_t>(cur)].seq_ids.push_back(sid);
            cur = nodes[static_cast<size_t>(cur)].parent;
        }
    };
    if (spine0_leaf > 0) {
        assign_leaf_seq_id(spine0_leaf);
        for (size_t u = 1; u < nodes.size(); ++u) {
            if (static_cast<int32_t>(u) != spine0_leaf && nodes[u].children.empty()) {
                assign_leaf_seq_id(static_cast<int32_t>(u));
            }
        }
    } else {
        leaf_of_seq.push_back(0);
    }
    const int32_t num_seqs = std::max<int32_t>(1, next_seq_id);
    const int32_t tree_tokens = p_len + static_cast<int32_t>(nodes.size() - 1);

    // Match ALL live persistent spines (seq_id=0..n_live-1) against prefix_tokens.
    const int32_t n_live = count_live_spines();
    std::array<int32_t, kMaxCachedSpines> spine_lcp{};
    std::array<bool, kMaxCachedSpines> spine_exact_hit{};
    int32_t best_pref_sp = 0;
    int32_t exact_matching_spines = 0;
    for (int32_t sp = 0; sp < n_live; ++sp) {
        const auto & toks = cached_spines_[static_cast<size_t>(sp)].tokens;
        int32_t lcp = 0;
        const size_t lim = std::min(toks.size(), prefix_tokens.size());
        while (static_cast<size_t>(lcp) < lim &&
               toks[static_cast<size_t>(lcp)] == prefix_tokens[static_cast<size_t>(lcp)]) {
            ++lcp;
        }
        const bool exact_row = (lcp == p_len) && (find_cached_row(sp, p_len - 1) != nullptr);
        if (lcp == p_len && !exact_row) {
            lcp = std::max<int32_t>(0, p_len - 1);
        }
        spine_lcp[static_cast<size_t>(sp)] = lcp;
        spine_exact_hit[static_cast<size_t>(sp)] = exact_row;
        if (exact_row) {
            ++exact_matching_spines;
        }
        if (sp == 0 ||
            (exact_row && !spine_exact_hit[static_cast<size_t>(best_pref_sp)]) ||
            (exact_row == spine_exact_hit[static_cast<size_t>(best_pref_sp)] &&
             lcp > spine_lcp[static_cast<size_t>(best_pref_sp)])) {
            best_pref_sp = sp;
        }
    }
    int32_t p_lcp = (n_live > 0) ? spine_lcp[static_cast<size_t>(best_pref_sp)] : 0;
    bool prefix_exact_hit = (n_live > 0) && spine_exact_hit[static_cast<size_t>(best_pref_sp)];

    if (num_seqs <= n_seq_max_ctx && tree_tokens <= n_ctx) {
        std::vector<int32_t> copy_len(static_cast<size_t>(num_seqs), p_lcp);
        std::vector<int32_t> copy_src_spine(static_cast<size_t>(num_seqs), best_pref_sp);
        int32_t uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);

        auto walk_spine_on_trie = [&](int32_t sp, bool require_contiguous = false) {
            const auto & stoks = cached_spines_[static_cast<size_t>(sp)].tokens;
            int32_t cur = 0;
            int32_t pos = p_len;
            while (static_cast<size_t>(pos) < stoks.size() && find_cached_row(sp, pos) != nullptr) {
                const llama_token expected_tok = stoks[static_cast<size_t>(pos)];
                int32_t matched_child = -1;
                for (const auto & ch : nodes[static_cast<size_t>(cur)].children) {
                    if (ch.first == expected_tok) {
                        matched_child = ch.second;
                        break;
                    }
                }
                // A single retained path may only skip leading trie nodes in
                // decode order. Otherwise the next batch would inherit a gap.
                if (matched_child < 0 || (require_contiguous &&
                    (pos >= cached_spines_[static_cast<size_t>(sp)].contiguous_prefix ||
                     matched_child != pos - p_len + 1))) {
                    break;
                }
                if (nodes[static_cast<size_t>(matched_child)].cached_pos < 0) {
                    nodes[static_cast<size_t>(matched_child)].cached_spine = sp;
                    nodes[static_cast<size_t>(matched_child)].cached_pos = pos;
                    --uncached_cand_nodes;
                }
                for (const llama_seq_id sid : nodes[static_cast<size_t>(matched_child)].seq_ids) {
                    if (pos + 1 > copy_len[static_cast<size_t>(sid)]) {
                        copy_len[static_cast<size_t>(sid)] = pos + 1;
                        copy_src_spine[static_cast<size_t>(sid)] = sp;
                    }
                }
                cur = matched_child;
                ++pos;
            }
        };

        if (prefix_exact_hit) {
            nodes[0].cached_spine = best_pref_sp;
            nodes[0].cached_pos = p_len - 1;
            walk_spine_on_trie(best_pref_sp);
            for (int32_t sp = 0; sp < n_live; ++sp) {
                if (sp != best_pref_sp && spine_exact_hit[static_cast<size_t>(sp)]) {
                    walk_spine_on_trie(sp);
                }
            }
        }

        // Ultra-fast path: every single node is already cached across live spines -> 0 decode calls!
        if (prefix_exact_hit && uncached_cand_nodes == 0) {
            for (const auto & node : nodes) {
                if (node.score_edges.empty()) continue;
                const CachedLogitRow * row = find_cached_row(node.cached_spine, node.cached_pos);
                if (row == nullptr) {
                    throw std::runtime_error("Cached logit row missing on 0-decode fast path.");
                }
                for (const auto & edge : node.score_edges) {
                    const double lp = static_cast<double>(row->logits[edge.second]) - row->lse;
                    sum_logp[edge.first] += lp;
                    if (out_token_logprobs != nullptr) {
                        (*out_token_logprobs)[edge.first][static_cast<size_t>(node.depth + 1)] =
                            static_cast<float>(lp);
                    }
                }
            }
            guard.preserve_kv_cache = true;
            finalize_scores();
            return true;
        }

        bool uses_multiple_spines = false;
        if (prefix_exact_hit && exact_matching_spines >= 2) {
            for (int32_t s = 0; s < num_seqs; ++s) {
                if (copy_src_spine[static_cast<size_t>(s)] != best_pref_sp) {
                    uses_multiple_spines = true;
                    break;
                }
            }
            if (!uses_multiple_spines) {
                for (size_t u = 1; u < nodes.size(); ++u) {
                    if (nodes[u].cached_pos >= 0 && nodes[u].cached_spine != best_pref_sp) {
                        uses_multiple_spines = true;
                        break;
                    }
                }
            }
        }

        int32_t live_kv_cells_upper = 0;
        for (int32_t sp = 0; sp < n_live; ++sp) {
            const int32_t sp_len = static_cast<int32_t>(cached_spines_[static_cast<size_t>(sp)].tokens.size());
            const int32_t shared =
                (sp == 0) ? 0
                          : std::min<int32_t>(
                                sp_len,
                                cached_spines_[static_cast<size_t>(sp)].shared_prefix_len_with_spine0);
            live_kv_cells_upper += std::max<int32_t>(0, sp_len - shared);
        }

        // Reserve both the current spines and the slots we can promote into.
        // Otherwise growing from two to three spines releases slot 2 during work cleanup.
        const int32_t work_seq_base = std::max(n_live, std::min(num_seqs, kMaxCachedSpines));
        const bool use_disjoint_multi_spine =
            uses_multiple_spines && cached_spines_[0].packed_cache &&
            (uncached_cand_nodes <= single_pass_batch_cap) &&
            (work_seq_base + num_seqs <= n_seq_max_ctx) &&
            (live_kv_cells_upper + uncached_cand_nodes <= n_ctx);

        int32_t new_prefix_tokens = p_len - p_lcp;
        int32_t decode_tokens = new_prefix_tokens + uncached_cand_nodes;
        bool prefilled_root_logits = false;

        if (!use_disjoint_multi_spine) {
            // Collapse multi-spine cache down to single spine at seq_id=0 (preserving best_pref_sp).
            if (n_live > 0) {
                collapse_to_single_spine(best_pref_sp, p_lcp);
                best_pref_sp = 0;
                prefix_exact_hit = (p_lcp == p_len) && (find_cached_row(0, p_len - 1) != nullptr);
                if (p_lcp == p_len && !prefix_exact_hit) {
                    p_lcp = std::max<int32_t>(0, p_len - 1);
                }
                for (auto & n : nodes) {
                    n.cached_spine = -1;
                    n.cached_pos = -1;
                }
                uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
                copy_len.assign(static_cast<size_t>(num_seqs), p_lcp);
                copy_src_spine.assign(static_cast<size_t>(num_seqs), 0);
                if (prefix_exact_hit) {
                    nodes[0].cached_spine = 0;
                    nodes[0].cached_pos = p_len - 1;
                    walk_spine_on_trie(0, /*require_contiguous=*/true);
                }
                if (prefix_exact_hit && uncached_cand_nodes == 0) {
                    for (const auto & node : nodes) {
                        if (node.score_edges.empty()) continue;
                        const CachedLogitRow * row = find_cached_row(node.cached_spine, node.cached_pos);
                        if (row == nullptr) {
                            throw std::runtime_error("Cached logit row missing after single-spine collapse.");
                        }
                        for (const auto & edge : node.score_edges) {
                            const double lp = static_cast<double>(row->logits[edge.second]) - row->lse;
                            sum_logp[edge.first] += lp;
                            if (out_token_logprobs != nullptr) {
                                (*out_token_logprobs)[edge.first][static_cast<size_t>(node.depth + 1)] =
                                    static_cast<float>(lp);
                            }
                        }
                    }
                    guard.preserve_kv_cache = true;
                    finalize_scores();
                    return true;
                }
                new_prefix_tokens = p_len - p_lcp;
                decode_tokens = new_prefix_tokens + uncached_cand_nodes;
            }

            // If prefix + candidate trie exceeds single_pass_batch_cap (<= n_ubatch), prefill the
            // uncached prefix on seq_id=0 first in <= n_ubatch chunks so the multi-sequence candidate
            // trie executes inside a single ubatch (ensuring exact cold/warm parity).
            if (new_prefix_tokens > 0 && decode_tokens > single_pass_batch_cap &&
                uncached_cand_nodes <= single_pass_batch_cap) {
                for (auto & n : nodes) {
                    n.cached_spine = -1;
                    n.cached_pos = -1;
                }
                uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
                if (!ensure_prefix_prefilled_on_seq0(p_lcp)) {
                    return false;
                }
                prefilled_root_logits = true;
                copy_len.assign(static_cast<size_t>(num_seqs), p_len);
                copy_src_spine.assign(static_cast<size_t>(num_seqs), 0);
                nodes[0].cached_spine = 0;
                nodes[0].cached_pos = p_len - 1;
                new_prefix_tokens = 0;
                decode_tokens = uncached_cand_nodes;
            }

            // If chunked prefix prefill already satisfied every trie node (e.g. all candidates
            // are 1-token tails), score directly from seq_id=0 cached root logits.
            if (decode_tokens == 0) {
                for (const auto & node : nodes) {
                    if (node.score_edges.empty()) continue;
                    const CachedLogitRow * row = find_cached_row(node.cached_spine, node.cached_pos);
                    if (row == nullptr) {
                        throw std::runtime_error("Cached root logit row missing after chunked prefill.");
                    }
                    for (const auto & edge : node.score_edges) {
                        const double lp = static_cast<double>(row->logits[edge.second]) - row->lse;
                        sum_logp[edge.first] += lp;
                        if (out_token_logprobs != nullptr) {
                            (*out_token_logprobs)[edge.first][static_cast<size_t>(node.depth + 1)] =
                                static_cast<float>(lp);
                        }
                    }
                }
                guard.preserve_kv_cache = true;
                finalize_scores();
                return true;
            }
        }

        if (decode_tokens <= single_pass_batch_cap) {
            if (is_cancelled_or_timed_out()) {
                return false;
            }
            const int32_t base_sid = use_disjoint_multi_spine ? work_seq_base : 0;

            if (base_sid > 0) {
                guard.kv_dirty = true;
                guard.preserve_all_existing_spines = true;
                guard.work_seq_begin = base_sid;
                guard.work_seq_end = base_sid + num_seqs;
                for (int32_t s = 0; s < num_seqs; ++s) {
                    if (copy_len[static_cast<size_t>(s)] > 0) {
                        llama_memory_seq_cp(
                            mem,
                            static_cast<llama_seq_id>(copy_src_spine[static_cast<size_t>(s)]),
                            static_cast<llama_seq_id>(base_sid + s),
                            /*p0=*/0,
                            /*p1=*/copy_len[static_cast<size_t>(s)]);
                    }
                }
            } else {
                guard.kv_dirty = true;
                guard.preserve_all_existing_spines = false;
                guard.safe_seq0_prefix = p_lcp;
                guard.work_seq_begin = 1;
                guard.work_seq_end = num_seqs;

                // Share per-sequence cached KV ranges from seq_id=0 BEFORE trimming seq_id=0.
                if (p_lcp > 0 && num_seqs > 1) {
                    for (int32_t s = 1; s < num_seqs; ++s) {
                        if (copy_len[static_cast<size_t>(s)] > 0) {
                            llama_memory_seq_cp(
                                mem,
                                /*seq_id_src=*/0,
                                static_cast<llama_seq_id>(s),
                                /*p0=*/0,
                                /*p1=*/copy_len[static_cast<size_t>(s)]);
                        }
                    }
                }
                if (!prefilled_root_logits && p_lcp > 0 &&
                    static_cast<size_t>(copy_len[0]) < cached_spines_[0].tokens.size()) {
                    if (!llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/copy_len[0], /*p1=*/-1)) {
                        p_lcp = 0;
                        for (auto & n : nodes) {
                            n.cached_spine = -1;
                            n.cached_pos = -1;
                        }
                        uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
                        copy_len.assign(static_cast<size_t>(num_seqs), 0);
                        copy_src_spine.assign(static_cast<size_t>(num_seqs), 0);
                    }
                }
                if (p_lcp == 0) {
                    guard.safe_seq0_prefix = 0;
                    llama_memory_clear(mem, /*data=*/false);
                    clear_cached_spines();
                    for (auto & n : nodes) {
                        n.cached_spine = -1;
                        n.cached_pos = -1;
                    }
                    uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
                    copy_len.assign(static_cast<size_t>(num_seqs), 0);
                    copy_src_spine.assign(static_cast<size_t>(num_seqs), 0);
                }

                new_prefix_tokens = p_len - p_lcp;
                decode_tokens = new_prefix_tokens + uncached_cand_nodes;
            }

            if (decode_tokens <= single_pass_batch_cap) {
                const int32_t kv_used_est = (base_sid > 0)
                    ? (live_kv_cells_upper + decode_tokens)
                    : std::max<int32_t>(
                          tree_tokens, static_cast<int32_t>(cached_spines_[0].tokens.size()));
                const int32_t pad_sid = base_sid + num_seqs;
                const int32_t sp_pad = compute_gemm4_pad(
                    decode_tokens, pad_sid, single_pass_batch_cap, kv_used_est);
                llama_batch * tbatch = acquire_reusable_batch(decode_tokens + sp_pad, num_seqs);
                tbatch->n_tokens = decode_tokens;
                int32_t sp_outputs = 0;
                for (int32_t i = 0; i < new_prefix_tokens; ++i) {
                    const int32_t pos = p_lcp + i;
                    tbatch->token[i] = prefix_tokens[static_cast<size_t>(pos)];
                    tbatch->pos[i] = pos;
                    tbatch->n_seq_id[i] = num_seqs;
                    for (int32_t s = 0; s < num_seqs; ++s) {
                        tbatch->seq_id[i][s] = static_cast<llama_seq_id>(base_sid + s);
                    }
                    const int8_t want_logit = (pos == p_len - 1) ? 1 : 0;
                    tbatch->logits[i] = want_logit;
                    sp_outputs += want_logit;
                }
                nodes[0].batch_idx = (nodes[0].cached_pos >= 0) ? -1 : (new_prefix_tokens - 1);

                int32_t next_b_idx = new_prefix_tokens;
                for (size_t u = 1; u < nodes.size(); ++u) {
                    if (nodes[u].cached_pos >= 0) {
                        nodes[u].batch_idx = -1;
                        continue;
                    }
                    const int32_t b_idx = next_b_idx++;
                    nodes[u].batch_idx = b_idx;
                    tbatch->token[b_idx] = nodes[u].token;
                    tbatch->pos[b_idx] = p_len + nodes[u].depth;
                    tbatch->n_seq_id[b_idx] = static_cast<int32_t>(nodes[u].seq_ids.size());
                    for (size_t s = 0; s < nodes[u].seq_ids.size(); ++s) {
                        tbatch->seq_id[b_idx][s] =
                            static_cast<llama_seq_id>(base_sid + nodes[u].seq_ids[s]);
                    }
                    const int8_t want_logit = nodes[u].score_edges.empty() ? 0 : 1;
                    tbatch->logits[b_idx] = want_logit;
                    sp_outputs += want_logit;
                }
                if (sp_pad > 0) {
                    append_gemm4_padding(tbatch, decode_tokens, sp_outputs, sp_pad, pad_sid);
                    guard.work_seq_end = pad_sid + 1;
                }

                if (is_cancelled_or_timed_out()) {
                    return false;
                }
                ensure_threadpool();
                threadpool_used_in_compute_ = threadpool_ != nullptr;
                const int32_t rc = llama_decode(ctx_, *tbatch);
                if (rc == 0) {
                    reap_retired_threadpools();
                }
                if (rc == 2 || abort_state.aborted) {
                    return false;
                }
                if (rc != 0) {
                    throw std::runtime_error(
                        "llama_decode failed during prefix-tree batch (rc=" + std::to_string(rc) + ").");
                }

                // Score all trie nodes (using cached rows for spine hits, newly decoded logits otherwise)
                // and capture lse per newly decoded node for multi-spine caching.
                std::vector<double> decoded_node_lse(nodes.size(), 0.0);
                for (size_t u = 0; u < nodes.size(); ++u) {
                    if (is_cancelled_or_timed_out()) {
                        return false;
                    }
                    const auto & node = nodes[u];
                    if (node.score_edges.empty()) continue;
                    if (node.cached_pos >= 0) {
                        const CachedLogitRow * row = find_cached_row(node.cached_spine, node.cached_pos);
                        if (row == nullptr) {
                            throw std::runtime_error("Cached logit row missing during trie scoring.");
                        }
                        for (const auto & edge : node.score_edges) {
                            const double lp = static_cast<double>(row->logits[edge.second]) - row->lse;
                            sum_logp[edge.first] += lp;
                            if (out_token_logprobs != nullptr) {
                                (*out_token_logprobs)[edge.first][static_cast<size_t>(node.depth + 1)] =
                                    static_cast<float>(lp);
                            }
                        }
                    } else {
                        const float * logits = llama_get_logits_ith(ctx_, node.batch_idx);
                        if (logits == nullptr) {
                            throw std::runtime_error("llama_get_logits_ith returned null for prefix-tree node.");
                        }
                        const double lse = compute_log_sum_exp(logits, n_vocab);
                        decoded_node_lse[u] = lse;
                        for (const auto & edge : node.score_edges) {
                            const double lp = static_cast<double>(logits[edge.second]) - lse;
                            sum_logp[edge.first] += lp;
                            if (out_token_logprobs != nullptr) {
                                (*out_token_logprobs)[edge.first][static_cast<size_t>(node.depth + 1)] =
                                    static_cast<float>(lp);
                            }
                        }
                    }
                }

                if (is_cancelled_or_timed_out()) {
                    return false;
                }

                finalize_scores();

                // Select up to kMaxCachedSpines distinct leaf sequences to persist in seq_id=0..2:
                // always include s=0 (cand0 spine) plus up to 2 highest-scoring other distinct leaves.
                std::vector<float> best_seq_score(
                    static_cast<size_t>(num_seqs),
                    -std::numeric_limits<float>::infinity());
                for (size_t k = 0; k < k_total; ++k) {
                    const int32_t last_u = cand_last_node[k];
                    if (last_u > 0) {
                        for (const llama_seq_id sid : nodes[static_cast<size_t>(last_u)].seq_ids) {
                            if (out_scores[k] > best_seq_score[static_cast<size_t>(sid)]) {
                                best_seq_score[static_cast<size_t>(sid)] = out_scores[k];
                            }
                        }
                    } else if (out_scores[k] > best_seq_score[0]) {
                        best_seq_score[0] = out_scores[k];
                    }
                }

                std::vector<int32_t> other_seqs;
                other_seqs.reserve(static_cast<size_t>(std::max<int32_t>(0, num_seqs - 1)));
                for (int32_t s = 1; s < num_seqs; ++s) {
                    other_seqs.push_back(s);
                }
                std::stable_sort(other_seqs.begin(), other_seqs.end(), [&](int32_t a, int32_t b) {
                    return best_seq_score[static_cast<size_t>(a)] >
                           best_seq_score[static_cast<size_t>(b)];
                });

                std::vector<int32_t> chosen_seqs;
                chosen_seqs.reserve(static_cast<size_t>(kMaxCachedSpines));
                chosen_seqs.push_back(0);
                for (int32_t s : other_seqs) {
                    if (static_cast<int32_t>(chosen_seqs.size()) >= kMaxCachedSpines) {
                        break;
                    }
                    chosen_seqs.push_back(s);
                }
                const int32_t new_n_live = static_cast<int32_t>(chosen_seqs.size());

                // Map chosen working sequences -> target slots 0..new_n_live-1.
                std::array<int32_t, kMaxCachedSpines> slot_to_src{};
                slot_to_src.fill(-1);
                if (base_sid > 0) {
                    std::stable_sort(chosen_seqs.begin(), chosen_seqs.end(), [&](int32_t a, int32_t b) {
                        return best_seq_score[static_cast<size_t>(a)] >
                               best_seq_score[static_cast<size_t>(b)];
                    });
                    for (int32_t slot = 0; slot < new_n_live; ++slot) {
                        slot_to_src[static_cast<size_t>(slot)] = chosen_seqs[static_cast<size_t>(slot)];
                    }
                } else {
                    // Keep slot 0 == 0 and any chosen s already in 1..new_n_live-1 in-place!
                    slot_to_src[0] = 0;
                    for (int32_t s : chosen_seqs) {
                        if (s > 0 && s < new_n_live) {
                            slot_to_src[static_cast<size_t>(s)] = s;
                        }
                    }
                    for (int32_t s : chosen_seqs) {
                        if (s >= new_n_live) {
                            for (int32_t slot = 1; slot < new_n_live; ++slot) {
                                if (slot_to_src[static_cast<size_t>(slot)] < 0) {
                                    slot_to_src[static_cast<size_t>(slot)] = s;
                                    break;
                                }
                            }
                        }
                    }
                }

                // Materialize next_spines metadata & logit rows BEFORE touching cached_spines_.
                std::array<CachedSpine, kMaxCachedSpines> next_spines;
                size_t extra_rows_stored = 0;
                const int32_t keep_pref_from = (p_len > 9) ? (p_len - 9) : 0;

                for (int32_t slot = 0; slot < new_n_live; ++slot) {
                    const int32_t src_s = slot_to_src[static_cast<size_t>(slot)];
                    const int32_t leaf_u = leaf_of_seq[static_cast<size_t>(src_s)];
                    std::vector<int32_t> chain;
                    for (int32_t cur = leaf_u; cur > 0; cur = nodes[static_cast<size_t>(cur)].parent) {
                        chain.push_back(cur);
                    }
                    std::reverse(chain.begin(), chain.end());

                    auto & dst_sp = next_spines[static_cast<size_t>(slot)];
                    const size_t full_len = static_cast<size_t>(p_len) + chain.size();
                    dst_sp.tokens.reserve(full_len);
                    dst_sp.tokens.insert(dst_sp.tokens.end(), prefix_tokens.begin(), prefix_tokens.end());
                    for (int32_t u : chain) {
                        dst_sp.tokens.push_back(nodes[static_cast<size_t>(u)].token);
                    }
                    dst_sp.rows.resize(full_len);

                    if (base_sid == 0) {
                        // The prefix and leading trie nodes are contiguous even
                        // when later branches will be evicted during promotion.
                        dst_sp.packed_cache = new_n_live == num_seqs;
                        dst_sp.contiguous_prefix = p_len;
                        for (size_t j = 0; j < chain.size() && chain[j] == static_cast<int32_t>(j + 1); ++j) {
                            ++dst_sp.contiguous_prefix;
                        }
                    } else {
                        // New branches followed the previous packed cache. Only
                        // their inherited positions are known to start at zero.
                        const auto src = static_cast<size_t>(copy_src_spine[static_cast<size_t>(src_s)]);
                        dst_sp.contiguous_prefix = std::min(
                            cached_spines_[src].contiguous_prefix, copy_len[static_cast<size_t>(src_s)]);
                    }

                    int32_t shared_lcp = 0;
                    if (slot == 0) {
                        dst_sp.shared_prefix_len_with_spine0 = 0;
                        // Populate prefix rows [keep_pref_from .. p_len) on slot 0.
                        for (int32_t pos = keep_pref_from; pos < p_len - 1; ++pos) {
                            if (pos < copy_len[static_cast<size_t>(src_s)]) {
                                const CachedLogitRow * old_row =
                                    find_cached_row(copy_src_spine[static_cast<size_t>(src_s)], pos);
                                if (old_row != nullptr) {
                                    dst_sp.rows[static_cast<size_t>(pos)] = *old_row;
                                }
                            }
                        }
                        if (nodes[0].cached_pos >= 0) {
                            const CachedLogitRow * old_root =
                                find_cached_row(nodes[0].cached_spine, nodes[0].cached_pos);
                            if (old_root != nullptr) {
                                dst_sp.rows[static_cast<size_t>(p_len - 1)] = *old_root;
                            }
                        } else if (nodes[0].batch_idx >= 0) {
                            const float * root_logits = llama_get_logits_ith(ctx_, nodes[0].batch_idx);
                            if (root_logits != nullptr) {
                                auto & row = dst_sp.rows[static_cast<size_t>(p_len - 1)];
                                row.logits.assign(root_logits, root_logits + n_vocab);
                                row.lse = decoded_node_lse[0];
                                row.valid = true;
                            }
                        }
                    } else {
                        const size_t lim = std::min(next_spines[0].tokens.size(), dst_sp.tokens.size());
                        while (static_cast<size_t>(shared_lcp) < lim &&
                               next_spines[0].tokens[static_cast<size_t>(shared_lcp)] ==
                                   dst_sp.tokens[static_cast<size_t>(shared_lcp)]) {
                            ++shared_lcp;
                        }
                        dst_sp.shared_prefix_len_with_spine0 = shared_lcp;
                    }

                    // Populate tail rows along chain (for slot > 0, only diverging tail >= shared_lcp
                    // and capped globally at kMaxExtraSpineLogitRows to bound RAM <= 512 KB).
                    for (size_t j = 0; j < chain.size(); ++j) {
                        const int32_t pos = p_len + static_cast<int32_t>(j);
                        if (slot > 0) {
                            if (pos < shared_lcp) {
                                continue;
                            }
                            if (extra_rows_stored >= kMaxExtraSpineLogitRows) {
                                break;
                            }
                        }
                        const int32_t u = chain[j];
                        const auto & nd = nodes[static_cast<size_t>(u)];
                        if (nd.cached_pos >= 0) {
                            const CachedLogitRow * old_row =
                                find_cached_row(nd.cached_spine, nd.cached_pos);
                            if (old_row != nullptr) {
                                dst_sp.rows[static_cast<size_t>(pos)] = *old_row;
                                if (slot > 0) {
                                    ++extra_rows_stored;
                                }
                            }
                        } else if (nd.batch_idx >= 0 && !nd.score_edges.empty()) {
                            const float * logits = llama_get_logits_ith(ctx_, nd.batch_idx);
                            if (logits != nullptr) {
                                auto & row = dst_sp.rows[static_cast<size_t>(pos)];
                                row.logits.assign(logits, logits + n_vocab);
                                row.lse = decoded_node_lse[static_cast<size_t>(u)];
                                row.valid = true;
                                if (slot > 0) {
                                    ++extra_rows_stored;
                                }
                            }
                        }
                    }
                }

                // Promote selected spines into KV seq_id=0..new_n_live-1 and release all other seqs.
                guard.promotion_started = true;
                bool cache_ok = true;
                if (base_sid > 0) {
                    for (int32_t old_sp = 0; old_sp < n_live; ++old_sp) {
                        if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(old_sp), -1, -1)) {
                            cache_ok = false;
                        }
                    }
                    if (cache_ok) {
                        for (int32_t slot = 0; slot < new_n_live; ++slot) {
                            const int32_t work_sid = base_sid + slot_to_src[static_cast<size_t>(slot)];
                            llama_memory_seq_cp(
                                mem,
                                static_cast<llama_seq_id>(work_sid),
                                static_cast<llama_seq_id>(slot),
                                /*p0=*/0,
                                /*p1=*/-1);
                        }
                    }
                    const int32_t rm_end = base_sid + num_seqs + (sp_pad > 0 ? 1 : 0);
                    for (int32_t sid = base_sid; sid < rm_end; ++sid) {
                        if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(sid), -1, -1)) {
                            cache_ok = false;
                        }
                    }
                } else {
                    std::vector<uint8_t> is_chosen(static_cast<size_t>(num_seqs), 0);
                    for (int32_t s : chosen_seqs) {
                        is_chosen[static_cast<size_t>(s)] = 1;
                    }
                    const int32_t rm_end = num_seqs + (sp_pad > 0 ? 1 : 0);
                    for (int32_t s = 1; s < rm_end; ++s) {
                        if (s < num_seqs && is_chosen[static_cast<size_t>(s)]) {
                            continue;
                        }
                        if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(s), -1, -1)) {
                            cache_ok = false;
                        }
                    }
                    if (cache_ok) {
                        for (int32_t slot = 1; slot < new_n_live; ++slot) {
                            const int32_t src = slot_to_src[static_cast<size_t>(slot)];
                            if (src != slot) {
                                llama_memory_seq_cp(
                                    mem,
                                    static_cast<llama_seq_id>(src),
                                    static_cast<llama_seq_id>(slot),
                                    /*p0=*/0,
                                    /*p1=*/-1);
                                if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(src), -1, -1)) {
                                    cache_ok = false;
                                }
                            }
                        }
                    }
                }

                if (cache_ok) {
                    cached_spines_ = std::move(next_spines);
                    guard.preserve_kv_cache = true;
                }
                return true;
            }
        }
    }

    // 3. Prefix-Preserving Subtree Chunking fallback (for very large K > n_seq_max or oversized
    //    candidate tries that exceed n_ubatch / n_ctx).
    //    Collapse any extra spines down to seq_id=0 first so seq_id=1..n_seq_max-1 are free.
    collapse_to_single_spine(best_pref_sp, p_lcp);
    if (!ensure_prefix_prefilled_on_seq0(p_lcp)) {
        return false;
    }

    // Trim any stale candidate spine beyond p_len on seq_id=0 so KV headroom for chunks is exact.
    if (cached_spines_[0].tokens.size() > static_cast<size_t>(p_len)) {
        if (llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/p_len, /*p1=*/-1)) {
            cached_spines_[0].tokens.resize(static_cast<size_t>(p_len));
            if (cached_spines_[0].rows.size() > static_cast<size_t>(p_len)) {
                cached_spines_[0].rows.resize(static_cast<size_t>(p_len));
            }
        } else {
            p_lcp = 0;
            if (!ensure_prefix_prefilled_on_seq0(p_lcp)) {
                return false;
            }
        }
    }
    guard.kv_dirty = true;
    guard.preserve_all_existing_spines = false;
    guard.safe_seq0_prefix = p_len;
    guard.work_seq_begin = 1;
    guard.work_seq_end = 1;

    // Score the first token of every candidate directly from cached root logits (1-token cands done!).
    {
        const auto & root_row = cached_spines_[0].rows[static_cast<size_t>(p_len - 1)];
        for (size_t k = 0; k < k_total; ++k) {
            const double lp = static_cast<double>(root_row.logits[cand_tokens[k][0]]) - root_row.lse;
            sum_logp[k] = lp;
            if (out_token_logprobs != nullptr) {
                (*out_token_logprobs)[k][0] = static_cast<float>(lp);
            }
        }
    }

    std::vector<size_t> multi_tok_cands;
    multi_tok_cands.reserve(k_total);
    for (size_t k = 0; k < k_total; ++k) {
        if (cand_tokens[k].size() > 1) {
            multi_tok_cands.push_back(k);
        }
    }

    const int32_t max_chunk_seqs = std::max<int32_t>(1, n_seq_max_ctx - 1);
    const int32_t kv_tail_cap = std::max<int32_t>(1, n_ctx - p_len);
    const int32_t chunk_tok_cap = std::min<int32_t>(single_pass_batch_cap, kv_tail_cap);

    // Keep shared paths in the same chunk instead of decoding them again after a split.
    // Only reorder work indices: score_edges still writes to the original candidate index.
    // The last token is predicted, never decoded as part of the path.
    if (effective_mode_ == RerankMode::PROSE &&
        (tree_tokens - p_len > chunk_tok_cap || num_seqs > max_chunk_seqs) &&
        nodes[0].children.size() < multi_tok_cands.size()) {
        std::stable_sort(multi_tok_cands.begin(), multi_tok_cands.end(), [&](size_t a, size_t b) {
            const auto & x = cand_tokens[a];
            const auto & y = cand_tokens[b];
            return std::lexicographical_compare(x.begin(), x.end() - 1, y.begin(), y.end() - 1);
        });
    }

    size_t mc_cursor = 0;
    while (mc_cursor < multi_tok_cands.size()) {
        if (is_cancelled_or_timed_out()) {
            return false;
        }

        // Single candidate exceeding chunk_tok_cap: stream its tail on seq_id=1 in <= chunk_tok_cap chunks.
        const size_t first_k = multi_tok_cands[mc_cursor];
        const int32_t first_tail_len = static_cast<int32_t>(cand_tokens[first_k].size() - 1);
        if (first_tail_len > chunk_tok_cap) {
            guard.work_seq_end = 2;
            llama_memory_seq_cp(mem, /*seq_id_src=*/0, /*seq_id_dst=*/1, /*p0=*/0, /*p1=*/p_len);
            ensure_threadpool();
            int32_t off = 0;
            while (off < first_tail_len) {
                if (is_cancelled_or_timed_out()) {
                    return false;
                }
                const int32_t step = std::min<int32_t>(chunk_tok_cap, first_tail_len - off);
                llama_batch * cbatch = acquire_reusable_batch(step, 1);
                cbatch->n_tokens = step;
                for (int32_t j = 0; j < step; ++j) {
                    cbatch->token[j] = cand_tokens[first_k][static_cast<size_t>(off + j)];
                    cbatch->pos[j] = p_len + off + j;
                    cbatch->n_seq_id[j] = 1;
                    cbatch->seq_id[j][0] = 1;
                    cbatch->logits[j] = 1;
                }
                threadpool_used_in_compute_ = threadpool_ != nullptr;
                const int32_t crc = llama_decode(ctx_, *cbatch);
                if (crc == 0) {
                    reap_retired_threadpools();
                }
                if (crc == 2 || abort_state.aborted) {
                    return false;
                }
                if (crc != 0) {
                    throw std::runtime_error(
                        "llama_decode failed during oversized candidate tail chunk (rc=" + std::to_string(crc) + ").");
                }
                for (int32_t j = 0; j < step; ++j) {
                    const float * logits = llama_get_logits_ith(ctx_, j);
                    if (logits == nullptr) {
                        throw std::runtime_error("llama_get_logits_ith returned null for oversized candidate tail.");
                    }
                    const double lp =
                        log_prob_of_token(logits, n_vocab, cand_tokens[first_k][static_cast<size_t>(off + j + 1)]);
                    sum_logp[first_k] += lp;
                    if (out_token_logprobs != nullptr) {
                        (*out_token_logprobs)[first_k][static_cast<size_t>(off + j + 1)] =
                            static_cast<float>(lp);
                    }
                }
                off += step;
            }
            bool rm_ok = llama_memory_seq_rm(mem, /*seq_id=*/1, -1, -1);
            if (!rm_ok) {
                p_lcp = 0;
                if (!ensure_prefix_prefilled_on_seq0(p_lcp)) {
                    return false;
                }
                guard.kv_dirty = true;
                guard.preserve_all_existing_spines = false;
                guard.safe_seq0_prefix = p_len;
            }
            guard.work_seq_end = 1;
            ++mc_cursor;
            continue;
        }

        // Pack as many candidates as fit into a Leaf-Compressed Trie within (max_chunk_seqs, chunk_tok_cap).
        std::vector<TrieNode> cnodes;
        cnodes.reserve(static_cast<size_t>(chunk_tok_cap) + 1);
        cnodes.emplace_back();  // virtual root (prefix already scored)
        int32_t chunk_leaves = 0;
        size_t packed = 0;

        while (mc_cursor < multi_tok_cands.size()) {
            const size_t k = multi_tok_cands[mc_cursor];
            const auto & ctoks = cand_tokens[k];
            const size_t tail_len = ctoks.size() - 1;

            int32_t cur = 0;
            size_t matched = 0;
            while (matched < tail_len) {
                int32_t nxt = -1;
                for (const auto & ch : cnodes[static_cast<size_t>(cur)].children) {
                    if (ch.first == ctoks[matched]) {
                        nxt = ch.second;
                        break;
                    }
                }
                if (nxt < 0) break;
                cur = nxt;
                ++matched;
            }
            const int32_t added_nodes = static_cast<int32_t>(tail_len - matched);
            const int32_t added_leaves =
                (added_nodes > 0 && (cur == 0 || !cnodes[static_cast<size_t>(cur)].children.empty())) ? 1 : 0;

            const int32_t next_nodes = static_cast<int32_t>(cnodes.size() - 1) + added_nodes;
            const int32_t next_leaves = chunk_leaves + added_leaves;
            if (packed > 0 && (next_nodes > chunk_tok_cap || next_leaves > max_chunk_seqs)) {
                break;
            }

            cur = 0;
            for (size_t j = 0; j < tail_len; ++j) {
                const llama_token tok = ctoks[j];
                int32_t nxt = -1;
                for (const auto & ch : cnodes[static_cast<size_t>(cur)].children) {
                    if (ch.first == tok) {
                        nxt = ch.second;
                        break;
                    }
                }
                if (nxt < 0) {
                    nxt = static_cast<int32_t>(cnodes.size());
                    cnodes[static_cast<size_t>(cur)].children.emplace_back(tok, nxt);
                    TrieNode tn;
                    tn.token = tok;
                    tn.depth = static_cast<int32_t>(j);
                    tn.parent = cur;
                    cnodes.push_back(std::move(tn));
                }
                cnodes[static_cast<size_t>(nxt)].score_edges.emplace_back(k, ctoks[j + 1]);
                cur = nxt;
            }
            chunk_leaves = next_leaves;
            ++packed;
            ++mc_cursor;
        }

        const int32_t n_chunk_nodes = static_cast<int32_t>(cnodes.size() - 1);
        if (n_chunk_nodes <= 0) {
            continue;
        }

        int32_t next_chunk_sid = 1;
        for (size_t u = 1; u < cnodes.size(); ++u) {
            if (cnodes[u].children.empty()) {
                const llama_seq_id sid = static_cast<llama_seq_id>(next_chunk_sid++);
                llama_memory_seq_cp(mem, /*seq_id_src=*/0, sid, /*p0=*/0, /*p1=*/p_len);
                int32_t cur = static_cast<int32_t>(u);
                while (cur > 0) {
                    cnodes[static_cast<size_t>(cur)].seq_ids.push_back(sid);
                    cur = cnodes[static_cast<size_t>(cur)].parent;
                }
            }
        }
        const int32_t chunk_pad = compute_gemm4_pad(
            n_chunk_nodes, /*pad_sid=*/next_chunk_sid, single_pass_batch_cap, p_len + n_chunk_nodes);
        guard.work_seq_end = next_chunk_sid + (chunk_pad > 0 ? 1 : 0);

        llama_batch * cbatch = acquire_reusable_batch(
            n_chunk_nodes + chunk_pad, std::max<int32_t>(1, next_chunk_sid - 1));
        cbatch->n_tokens = n_chunk_nodes;
        int32_t chunk_outputs = 0;
        for (size_t u = 1; u < cnodes.size(); ++u) {
            const int32_t bi = static_cast<int32_t>(u - 1);
            cnodes[u].batch_idx = bi;
            cbatch->token[bi] = cnodes[u].token;
            cbatch->pos[bi] = p_len + cnodes[u].depth;
            cbatch->n_seq_id[bi] = static_cast<int32_t>(cnodes[u].seq_ids.size());
            for (size_t s = 0; s < cnodes[u].seq_ids.size(); ++s) {
                cbatch->seq_id[bi][s] = cnodes[u].seq_ids[s];
            }
            const int8_t want_logit = cnodes[u].score_edges.empty() ? 0 : 1;
            cbatch->logits[bi] = want_logit;
            chunk_outputs += want_logit;
        }
        if (chunk_pad > 0) {
            append_gemm4_padding(cbatch, n_chunk_nodes, chunk_outputs, chunk_pad, /*pad_sid=*/next_chunk_sid);
        }

        ensure_threadpool();
        threadpool_used_in_compute_ = threadpool_ != nullptr;
        const int32_t crc = llama_decode(ctx_, *cbatch);
        if (crc == 0) {
            reap_retired_threadpools();
        }
        if (crc == 2 || abort_state.aborted) {
            return false;
        }
        if (crc != 0) {
            throw std::runtime_error(
                "llama_decode failed during subtree chunk decode (rc=" + std::to_string(crc) + ").");
        }

        for (size_t u = 1; u < cnodes.size(); ++u) {
            if (is_cancelled_or_timed_out()) {
                return false;
            }
            if (cnodes[u].score_edges.empty()) continue;
            const float * logits = llama_get_logits_ith(ctx_, cnodes[u].batch_idx);
            if (logits == nullptr) {
                throw std::runtime_error("llama_get_logits_ith returned null for subtree chunk node.");
            }
            const double lse = compute_log_sum_exp(logits, n_vocab);
            for (const auto & edge : cnodes[u].score_edges) {
                const double lp = static_cast<double>(logits[edge.second]) - lse;
                sum_logp[edge.first] += lp;
                if (out_token_logprobs != nullptr) {
                    (*out_token_logprobs)[edge.first][static_cast<size_t>(cnodes[u].depth + 1)] =
                        static_cast<float>(lp);
                }
            }
        }

        bool chunk_rm_ok = true;
        const int32_t chunk_rm_end = next_chunk_sid + (chunk_pad > 0 ? 1 : 0);
        for (int32_t sid = 1; sid < chunk_rm_end; ++sid) {
            if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(sid), -1, -1)) {
                chunk_rm_ok = false;
            }
        }
        if (!chunk_rm_ok) {
            p_lcp = 0;
            if (!ensure_prefix_prefilled_on_seq0(p_lcp)) {
                return false;
            }
            guard.kv_dirty = true;
            guard.preserve_all_existing_spines = false;
            guard.safe_seq0_prefix = p_len;
        }
        guard.work_seq_end = 1;
    }

    guard.preserve_kv_cache = true;
    finalize_scores();
    return true;
}

}  // namespace ime
