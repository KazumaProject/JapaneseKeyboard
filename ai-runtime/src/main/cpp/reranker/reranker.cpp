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

namespace ime {

namespace {

using Clock = std::chrono::steady_clock;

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

struct DeadlineAbortState {
    bool enabled = false;
    Clock::time_point deadline{};
    const std::atomic<int64_t> * cancel_revision = nullptr;
    int64_t expected_revision = 0;
    bool aborted = false;
};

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
// exp(-20) ~= 2.06e-9, so skipping logits <= max_val - 20.0f skips ~98% of 32k vocab
// with < 6.6e-5 nat error while cutting softmax cost dramatically on mobile ARM64.
double compute_log_sum_exp(const float * logits, int32_t n_vocab) {
    float max_val = -std::numeric_limits<float>::infinity();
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
}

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
      batch_(std::exchange(other.batch_, nullptr)),
      threadpool_(std::exchange(other.threadpool_, nullptr)),
      threadpool_n_threads_(std::exchange(other.threadpool_n_threads_, 0)),
      threadpool_used_in_compute_(std::exchange(other.threadpool_used_in_compute_, false)),
      retired_threadpools_(std::move(other.retired_threadpools_)),
      options_(other.options_),
      effective_mode_(other.effective_mode_),
      pre_token_id_(other.pre_token_id_),
      bos_token_id_(other.bos_token_id_),
      unk_token_id_(other.unk_token_id_),
      byte_token_ids_(std::move(other.byte_token_ids_)),
      cached_seq0_tokens_(std::move(other.cached_seq0_tokens_)),
      cached_seq0_rows_(std::move(other.cached_seq0_rows_)) {}

FimReranker & FimReranker::operator=(FimReranker && other) noexcept {
    if (this != &other) {
        unload();
        model_ = std::exchange(other.model_, nullptr);
        ctx_ = std::exchange(other.ctx_, nullptr);
        batch_ = std::exchange(other.batch_, nullptr);
        threadpool_ = std::exchange(other.threadpool_, nullptr);
        threadpool_n_threads_ = std::exchange(other.threadpool_n_threads_, 0);
        threadpool_used_in_compute_ = std::exchange(other.threadpool_used_in_compute_, false);
        retired_threadpools_ = std::move(other.retired_threadpools_);
        options_ = other.options_;
        effective_mode_ = other.effective_mode_;
        pre_token_id_ = other.pre_token_id_;
        bos_token_id_ = other.bos_token_id_;
        unk_token_id_ = other.unk_token_id_;
        byte_token_ids_ = std::move(other.byte_token_ids_);
        cached_seq0_tokens_ = std::move(other.cached_seq0_tokens_);
        cached_seq0_rows_ = std::move(other.cached_seq0_rows_);
    }
    return *this;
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
    threadpool_used_in_compute_ = false;
}

void FimReranker::ensure_threadpool() {
    if (ctx_ == nullptr) {
        return;
    }
    const int32_t target = std::max<int32_t>(options_.n_threads, 1);
    if (target <= 1) {
        retire_threadpool();
        return;
    }
    if (threadpool_ != nullptr && threadpool_n_threads_ == target) {
        return;
    }
    retire_threadpool();
    ggml_threadpool_params tpp = ggml_threadpool_params_default(target);
    tpp.paused = false;
    threadpool_ = ggml_threadpool_new(&tpp);
    if (threadpool_ != nullptr) {
        llama_attach_threadpool(ctx_, threadpool_, threadpool_);
        threadpool_n_threads_ = target;
    }
}

void FimReranker::unload() {
    if (threadpool_ != nullptr) {
        ggml_threadpool_pause(threadpool_);
        if (ctx_ != nullptr) {
            llama_detach_threadpool(ctx_);
        }
    }
    if (batch_ != nullptr) {
        llama_batch_ext_free(batch_);
        batch_ = nullptr;
    }
    if (ctx_ != nullptr) {
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    if (threadpool_ != nullptr) {
        ggml_threadpool_free(threadpool_);
        threadpool_ = nullptr;
        threadpool_n_threads_ = 0;
        threadpool_used_in_compute_ = false;
    }
    reap_retired_threadpools();
    if (model_ != nullptr) {
        llama_model_free(model_);
        model_ = nullptr;
    }
    effective_mode_ = RerankMode::FIM;
    pre_token_id_ = -1;
    bos_token_id_ = -1;
    unk_token_id_ = -1;
    byte_token_ids_.clear();
    cached_seq0_tokens_.clear();
    cached_seq0_rows_.clear();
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
    // Pin CPU-only device list when n_gpu_layers == 0 so Android builds with Vulkan enabled
    // do not reserve Vulkan compute buffers or offload tiny 33M ops to slow mobile GPU queues.
    ggml_backend_dev_t cpu_only_devs[2] = {nullptr, nullptr};
    if (options.n_gpu_layers == 0) {
        if (ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
            cpu_only_devs[0] = cpu_dev;
            mparams.devices = cpu_only_devs;
        }
    }

    model_ = llama_model_load_from_file(gguf_path.c_str(), mparams);
    if (model_ == nullptr) {
        return false;
    }
    prefault_gguf_pages_if_compact(gguf_path);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(std::max<int32_t>(options.n_ctx, 256));
    cparams.n_batch = static_cast<uint32_t>(std::max<int32_t>(options.n_batch, 128));
    cparams.n_ubatch = std::min<uint32_t>(cparams.n_batch, 128u);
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

    batch_ = llama_batch_ext_init(ctx_);
    if (batch_ == nullptr) {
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
    int64_t expected_revision) {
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

    struct AbortGuard {
        llama_context * ctx;
        llama_memory_t mem;
        std::vector<int32_t> * cached_tokens;
        std::vector<CachedLogitRow> * cached_rows;
        ggml_threadpool * * threadpool_ptr;
        bool preserve_kv_cache = false;
        bool kv_dirty = false;
        int32_t safe_seq0_prefix = 0;
        size_t dirty_seq_count = 0;
        ~AbortGuard() {
            llama_set_abort_callback(ctx, nullptr, nullptr);
            if (threadpool_ptr != nullptr && *threadpool_ptr != nullptr) {
                ggml_threadpool_pause(*threadpool_ptr);
            }
            if (!preserve_kv_cache && kv_dirty) {
                bool rolled_back = false;
                if (mem != nullptr && safe_seq0_prefix > 0) {
                    rolled_back = true;
                    for (size_t k = 1; k < dirty_seq_count; ++k) {
                        if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(k), -1, -1)) {
                            rolled_back = false;
                        }
                    }
                    if (rolled_back &&
                        !llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/safe_seq0_prefix, /*p1=*/-1)) {
                        rolled_back = false;
                    }
                    if (rolled_back) {
                        const size_t keep = static_cast<size_t>(safe_seq0_prefix);
                        if (cached_tokens != nullptr && cached_tokens->size() > keep) {
                            cached_tokens->resize(keep);
                        }
                        if (cached_rows != nullptr && cached_rows->size() > keep) {
                            cached_rows->resize(keep);
                        }
                    }
                }
                if (!rolled_back) {
                    if (mem != nullptr) {
                        llama_memory_clear(mem, /*data=*/false);
                    }
                    if (cached_tokens != nullptr) {
                        cached_tokens->clear();
                    }
                    if (cached_rows != nullptr) {
                        cached_rows->clear();
                    }
                }
            }
        }
    };

    llama_memory_t mem = llama_get_memory(ctx_);
    AbortGuard guard{ctx_, mem, &cached_seq0_tokens_, &cached_seq0_rows_, &threadpool_, false, false, 0, 0};

    // 1. Prepare prefix & candidate token sequences matching PyTorchFimScorer (FIM or PROSE).
    const std::string clipped_left = clip_left_utf8(left, options_.max_left_chars);
    const std::string effective_style =
        style.empty() ? normalize_style_prefix(options_.default_style)
                      : normalize_style_prefix(style);
    const size_t k_total = candidates.size();
    std::vector<llama_token> prefix_tokens;
    std::vector<std::vector<llama_token>> cand_tokens(k_total);
    size_t max_cand_len = 0;

    if (effective_mode_ == RerankMode::PROSE) {
        const std::string clipped_right = clip_right_utf8(right, options_.max_prose_right_chars);
        const bool has_left = !clipped_left.empty();

        const std::vector<llama_token> style_toks =
            effective_style.empty() ? std::vector<llama_token>{} : tokenize(" " + effective_style);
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
        for (size_t k = 0; k < k_total; ++k) {
            auto toks = has_left ? tokenize(candidates[k]) : tokenize(" " + candidates[k]);
            if (!right_toks.empty()) {
                toks.insert(toks.end(), right_toks.begin(), right_toks.end());
            }
            cand_tokens[k] = std::move(toks);
            if (cand_tokens[k].empty()) {
                cand_tokens[k].push_back(unk_token_id_ >= 0 ? unk_token_id_ : 0);
            }
            if (cand_tokens[k].size() > max_cand_budget) {
                cand_tokens[k].resize(max_cand_budget);
            }
            max_cand_len = std::max(max_cand_len, cand_tokens[k].size());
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

    // When length_penalty == 0.0f (exact joint log-likelihood), any token prefix C shared by
    // ALL candidates contributes the exact same additive constant log P(C | prefix) to every
    // candidate's score. Hoisting C into prefix_tokens preserves every pairwise score delta
    // bit-for-bit while skipping LM-head matmuls on C AND caching C in the persistent KV cache
    // across consecutive keystrokes of multi-bunsetsu sentences.
    if (length_penalty == 0.0f && k_total >= 2) {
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
        }
    }

    const int32_t p_len = static_cast<int32_t>(prefix_tokens.size());
    const int32_t n_vocab = vocab_size();
    std::vector<double> sum_logp(k_total, 0.0);

    if (has_cancel_check && is_revision_cancelled(abort_state)) {
        result.timed_out = true;
        result.scores = make_baseline_fallback_scores(k_total);
        result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
        return result;
    }

    // 2. Fast path: Single-pass prefix-tree batched llama_decode.
    //    Deduplicates shared candidate token prefixes (e.g. "学校に", "カメラで写真を") so every
    //    shared prefix token is decoded and softmaxed ONCE instead of K times, with 100% identical
    //    mathematical attention masks and log-probabilities.
    const uint32_t n_seq_max_ctx = std::max<uint32_t>(1, llama_n_seq_max(ctx_));
    if (k_total <= static_cast<size_t>(n_seq_max_ctx)) {
        struct TrieNode {
            llama_token token = 0;
            int32_t depth = -1;
            int32_t batch_idx = -1;
            int32_t cached_pos = -1;
            std::vector<llama_seq_id> seq_ids;
            std::vector<std::pair<llama_token, int32_t>> children;
            std::vector<std::pair<size_t, llama_token>> score_edges;  // (cand_idx, target_token)
        };

        std::vector<TrieNode> nodes;
        nodes.reserve(k_total * 4 + 1);
        nodes.emplace_back();  // node 0 = virtual root corresponding to prefix_tokens[p_len - 1]
        nodes[0].batch_idx = p_len - 1;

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
                        nodes.push_back(std::move(tn));
                    }
                    nodes[static_cast<size_t>(next_node)].seq_ids.push_back(static_cast<llama_seq_id>(k));
                    cur = next_node;
                }
            }
        }

        const int32_t tree_tokens = p_len + static_cast<int32_t>(nodes.size() - 1);
        const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(ctx_));

        if (tree_tokens <= n_ctx) {
            // Reuse persistent seq_id=0 KV cache (prefix + candidate 0 spine) across consecutive
            // keystrokes, including partial-branch reuse when outlier candidates diverge at token 0.
            // Because unshared cells [max_copy_len, old_size) are freed via llama_memory_seq_rm
            // before llama_decode, peak KV occupancy is exact `tree_tokens <= n_ctx` (not
            // `old_size + tree_tokens`), and batch size is only the uncached `decode_tokens <= n_batch`.
            int32_t p_lcp = 0;
            const size_t min_pref = std::min(cached_seq0_tokens_.size(), prefix_tokens.size());
            while (static_cast<size_t>(p_lcp) < min_pref &&
                   cached_seq0_tokens_[static_cast<size_t>(p_lcp)] ==
                       prefix_tokens[static_cast<size_t>(p_lcp)]) {
                ++p_lcp;
            }
            const bool prefix_exact_hit =
                (p_lcp == p_len) &&
                (static_cast<size_t>(p_len - 1) < cached_seq0_rows_.size()) &&
                cached_seq0_rows_[static_cast<size_t>(p_len - 1)].valid &&
                static_cast<int32_t>(cached_seq0_rows_[static_cast<size_t>(p_len - 1)].logits.size()) == n_vocab;
            if (p_lcp == p_len && !prefix_exact_hit) {
                // Prefix matched an earlier slice without cached root logits; re-decode 1 token.
                p_lcp = std::max<int32_t>(0, p_len - 1);
            }

            std::vector<int32_t> copy_len(k_total, p_lcp);
            int32_t uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
            if (prefix_exact_hit) {
                nodes[0].cached_pos = p_len - 1;
                int32_t cur = 0;
                int32_t pos = p_len;
                while (static_cast<size_t>(pos) < cached_seq0_tokens_.size() &&
                       static_cast<size_t>(pos) < cached_seq0_rows_.size() &&
                       cached_seq0_rows_[static_cast<size_t>(pos)].valid &&
                       static_cast<int32_t>(cached_seq0_rows_[static_cast<size_t>(pos)].logits.size()) == n_vocab) {
                    const llama_token expected_tok = cached_seq0_tokens_[static_cast<size_t>(pos)];
                    int32_t matched_child = -1;
                    for (const auto & ch : nodes[static_cast<size_t>(cur)].children) {
                        if (ch.first == expected_tok) {
                            matched_child = ch.second;
                            break;
                        }
                    }
                    if (matched_child < 0) {
                        break;
                    }
                    nodes[static_cast<size_t>(matched_child)].cached_pos = pos;
                    --uncached_cand_nodes;
                    for (const llama_seq_id sid : nodes[static_cast<size_t>(matched_child)].seq_ids) {
                        copy_len[static_cast<size_t>(sid)] = pos + 1;
                    }
                    cur = matched_child;
                    ++pos;
                }
            }

            // Ultra-fast path: every single node is already cached -> 0 llama_decode calls!
            if (prefix_exact_hit && uncached_cand_nodes == 0) {
                for (const auto & node : nodes) {
                    if (node.score_edges.empty()) continue;
                    const auto & row = cached_seq0_rows_[static_cast<size_t>(node.cached_pos)];
                    for (const auto & edge : node.score_edges) {
                        sum_logp[edge.first] +=
                            static_cast<double>(row.logits[edge.second]) - row.lse;
                    }
                }
                guard.preserve_kv_cache = true;
                result.scores.resize(k_total);
                for (size_t k = 0; k < k_total; ++k) {
                    const double denom = (length_penalty == 0.0f)
                        ? 1.0
                        : std::pow(
                              static_cast<double>(cand_tokens[k].size()),
                              static_cast<double>(length_penalty));
                    result.scores[k] = static_cast<float>(sum_logp[k] / denom);
                }
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                result.timed_out = false;
                return result;
            }

            int32_t new_prefix_tokens = p_len - p_lcp;
            int32_t decode_tokens = new_prefix_tokens + uncached_cand_nodes;
            const int32_t n_ubatch = static_cast<int32_t>(llama_n_ubatch(ctx_));

            // If prefix + candidate trie exceeds n_ubatch, prefill the uncached prefix on seq_id=0
            // first in <= n_ubatch chunks so the multi-sequence candidate trie always executes inside
            // a single ubatch (ensuring exact cold/warm parity and staying within +0 MB RAM).
            bool prefilled_root_logits = false;
            std::vector<float> prefilled_root_row;
            double prefilled_root_lse = 0.0;
            if (new_prefix_tokens > 0 && decode_tokens > n_ubatch &&
                uncached_cand_nodes <= options_.n_batch) {
                guard.kv_dirty = true;
                guard.safe_seq0_prefix = p_lcp;
                guard.dirty_seq_count = 1;
                if (p_lcp > 0 && static_cast<size_t>(p_lcp) < cached_seq0_tokens_.size()) {
                    if (!llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/p_lcp, /*p1=*/-1)) {
                        p_lcp = 0;
                    }
                }
                if (p_lcp == 0) {
                    guard.safe_seq0_prefix = 0;
                    llama_memory_clear(mem, /*data=*/false);
                    cached_seq0_tokens_.clear();
                    cached_seq0_rows_.clear();
                }
                for (auto & n : nodes) n.cached_pos = -1;
                uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);

                // Truncate cached_seq0_tokens_/rows_ to p_lcp upfront so each completed prefill
                // chunk can advance guard.safe_seq0_prefix incrementally without retaining stale
                // logits from an earlier sentence.
                const size_t keep_pref_rows = std::min(
                    cached_seq0_rows_.size(),
                    static_cast<size_t>(std::max<int32_t>(0, p_lcp)));
                cached_seq0_rows_.resize(keep_pref_rows);
                if (cached_seq0_tokens_.size() > static_cast<size_t>(p_lcp)) {
                    cached_seq0_tokens_.resize(static_cast<size_t>(p_lcp));
                }

                ensure_threadpool();
                int32_t pref_pos = p_lcp;
                while (pref_pos < p_len) {
                    if (has_cancel_check && is_revision_cancelled(abort_state)) {
                        result.timed_out = true;
                        result.scores = make_baseline_fallback_scores(k_total);
                        result.elapsed_ms =
                            std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                        return result;
                    }
                    const int32_t chunk = std::min<int32_t>(n_ubatch, p_len - pref_pos);
                    llama_batch pbatch = llama_batch_init(chunk, 0, 1);
                    struct PBatchFreeGuard {
                        llama_batch * b;
                        ~PBatchFreeGuard() { llama_batch_free(*b); }
                    } pguard{&pbatch};
                    pbatch.n_tokens = chunk;
                    for (int32_t i = 0; i < chunk; ++i) {
                        const int32_t pos = pref_pos + i;
                        pbatch.token[i] = prefix_tokens[static_cast<size_t>(pos)];
                        pbatch.pos[i] = pos;
                        pbatch.n_seq_id[i] = 1;
                        pbatch.seq_id[i][0] = 0;
                        pbatch.logits[i] = (pos == p_len - 1) ? 1 : 0;
                    }
                    threadpool_used_in_compute_ = threadpool_ != nullptr;
                    const int32_t prc = llama_decode(ctx_, pbatch);
                    if (prc == 0) {
                        reap_retired_threadpools();
                    }
                    if (prc == 2 || abort_state.aborted) {
                        result.timed_out = true;
                        result.scores = make_baseline_fallback_scores(k_total);
                        result.elapsed_ms =
                            std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                        return result;
                    }
                    if (prc != 0) {
                        throw std::runtime_error(
                            "llama_decode failed during chunked prefix prefill (rc=" + std::to_string(prc) + ").");
                    }
                    const int32_t next_pos = pref_pos + chunk;
                    cached_seq0_tokens_.insert(
                        cached_seq0_tokens_.end(),
                        prefix_tokens.begin() + static_cast<std::ptrdiff_t>(pref_pos),
                        prefix_tokens.begin() + static_cast<std::ptrdiff_t>(next_pos));
                    cached_seq0_rows_.resize(static_cast<size_t>(next_pos));
                    guard.safe_seq0_prefix = next_pos;
                    if (next_pos == p_len) {
                        const float * root_logits = llama_get_logits_ith(ctx_, chunk - 1);
                        if (root_logits == nullptr) {
                            throw std::runtime_error("llama_get_logits_ith returned null after chunked prefix prefill.");
                        }
                        prefilled_root_row.assign(root_logits, root_logits + n_vocab);
                        prefilled_root_lse = compute_log_sum_exp(root_logits, n_vocab);
                        prefilled_root_logits = true;
                    }
                    pref_pos = next_pos;
                }

                {
                    auto & rrow = cached_seq0_rows_[static_cast<size_t>(p_len - 1)];
                    rrow.logits = std::move(prefilled_root_row);
                    rrow.lse = prefilled_root_lse;
                    rrow.valid = true;
                }
                const size_t pref_logit_keep_from =
                    (p_len > 9) ? static_cast<size_t>(p_len - 9) : 0;
                for (size_t idx = 0; idx < pref_logit_keep_from && idx < cached_seq0_rows_.size(); ++idx) {
                    auto & stale = cached_seq0_rows_[idx];
                    if (stale.valid || !stale.logits.empty()) {
                        stale.valid = false;
                        stale.lse = 0.0;
                        std::vector<float>().swap(stale.logits);
                    }
                }
                p_lcp = p_len;
                copy_len.assign(k_total, p_len);
                nodes[0].cached_pos = p_len - 1;
                new_prefix_tokens = 0;
                decode_tokens = uncached_cand_nodes;
            }

            // If chunked prefix prefill already satisfied every trie node (e.g. all candidates
            // are 1-token tails after common_c hoisting), score directly from seq_id=0 cached
            // root logits BEFORE copying any seq_id=1..K-1 KV ranges so no candidate sequences leak.
            if (decode_tokens == 0) {
                for (const auto & node : nodes) {
                    if (node.score_edges.empty()) continue;
                    const auto & row = cached_seq0_rows_[static_cast<size_t>(node.cached_pos)];
                    for (const auto & edge : node.score_edges) {
                        sum_logp[edge.first] +=
                            static_cast<double>(row.logits[edge.second]) - row.lse;
                    }
                }
                guard.preserve_kv_cache = true;
                result.scores.resize(k_total);
                for (size_t k = 0; k < k_total; ++k) {
                    const double denom = (length_penalty == 0.0f)
                        ? 1.0
                        : std::pow(
                              static_cast<double>(cand_tokens[k].size()),
                              static_cast<double>(length_penalty));
                    result.scores[k] = static_cast<float>(sum_logp[k] / denom);
                }
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                result.timed_out = false;
                return result;
            }

            if (decode_tokens <= options_.n_batch) {
            if (has_cancel_check && is_revision_cancelled(abort_state)) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }
            guard.kv_dirty = true;
            guard.safe_seq0_prefix = p_lcp;
            guard.dirty_seq_count = k_total;
            // Share per-sequence cached KV ranges from seq_id=0 BEFORE trimming seq_id=0.
            if (p_lcp > 0 && k_total > 1) {
                for (size_t k = 1; k < k_total; ++k) {
                    llama_memory_seq_cp(
                        mem,
                        /*seq_id_src=*/0,
                        static_cast<llama_seq_id>(k),
                        /*p0=*/0,
                        /*p1=*/copy_len[k]);
                }
            }
            if (!prefilled_root_logits && p_lcp > 0 && static_cast<size_t>(copy_len[0]) < cached_seq0_tokens_.size()) {
                if (!llama_memory_seq_rm(mem, /*seq_id=*/0, /*p0=*/copy_len[0], /*p1=*/-1)) {
                    p_lcp = 0;
                    for (auto & n : nodes) n.cached_pos = -1;
                    uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
                    copy_len.assign(k_total, 0);
                }
            }
            if (p_lcp == 0) {
                guard.safe_seq0_prefix = 0;
                llama_memory_clear(mem, /*data=*/false);
                cached_seq0_tokens_.clear();
                cached_seq0_rows_.clear();
                for (auto & n : nodes) n.cached_pos = -1;
                uncached_cand_nodes = static_cast<int32_t>(nodes.size() - 1);
                copy_len.assign(k_total, 0);
            }

            new_prefix_tokens = p_len - p_lcp;
            decode_tokens = new_prefix_tokens + uncached_cand_nodes;
            if (decode_tokens <= options_.n_batch) {
            llama_batch tbatch = llama_batch_init(decode_tokens, 0, static_cast<int32_t>(k_total));
            struct BatchFreeGuard {
                llama_batch * b;
                ~BatchFreeGuard() { llama_batch_free(*b); }
            } batch_guard{&tbatch};

            tbatch.n_tokens = decode_tokens;
            for (int32_t i = 0; i < new_prefix_tokens; ++i) {
                const int32_t pos = p_lcp + i;
                tbatch.token[i] = prefix_tokens[static_cast<size_t>(pos)];
                tbatch.pos[i] = pos;
                tbatch.n_seq_id[i] = static_cast<int32_t>(k_total);
                for (size_t k = 0; k < k_total; ++k) {
                    tbatch.seq_id[i][k] = static_cast<llama_seq_id>(k);
                }
                tbatch.logits[i] = (pos == p_len - 1) ? 1 : 0;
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
                tbatch.token[b_idx] = nodes[u].token;
                tbatch.pos[b_idx] = p_len + nodes[u].depth;
                tbatch.n_seq_id[b_idx] = static_cast<int32_t>(nodes[u].seq_ids.size());
                for (size_t s = 0; s < nodes[u].seq_ids.size(); ++s) {
                    tbatch.seq_id[b_idx][s] = nodes[u].seq_ids[s];
                }
                tbatch.logits[b_idx] = nodes[u].score_edges.empty() ? 0 : 1;
            }

            if (has_cancel_check && is_revision_cancelled(abort_state)) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }
            ensure_threadpool();
            threadpool_used_in_compute_ = threadpool_ != nullptr;
            const int32_t rc = llama_decode(ctx_, tbatch);
            if (rc == 0) {
                reap_retired_threadpools();
            }
            if (rc == 2 || abort_state.aborted) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }
            if (rc != 0) {
                throw std::runtime_error(
                    "llama_decode failed during prefix-tree batch (rc=" + std::to_string(rc) + ").");
            }

            // Score all trie nodes (using cached rows for spine hits, newly decoded logits otherwise)
            // and capture lse per newly decoded node for seq_id=0 spine caching.
            std::vector<double> decoded_node_lse(nodes.size(), 0.0);
            for (size_t u = 0; u < nodes.size(); ++u) {
                if (has_cancel_check && is_revision_cancelled(abort_state)) {
                    result.timed_out = true;
                    result.scores = make_baseline_fallback_scores(k_total);
                    result.elapsed_ms =
                        std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                    return result;
                }
                const auto & node = nodes[u];
                if (node.score_edges.empty()) continue;
                if (node.cached_pos >= 0) {
                    const auto & row = cached_seq0_rows_[static_cast<size_t>(node.cached_pos)];
                    for (const auto & edge : node.score_edges) {
                        sum_logp[edge.first] +=
                            static_cast<double>(row.logits[edge.second]) - row.lse;
                    }
                } else {
                    const float * logits = llama_get_logits_ith(ctx_, node.batch_idx);
                    if (logits == nullptr) {
                        throw std::runtime_error("llama_get_logits_ith returned null for prefix-tree node.");
                    }
                    const double lse = compute_log_sum_exp(logits, n_vocab);
                    decoded_node_lse[u] = lse;
                    for (const auto & edge : node.score_edges) {
                        sum_logp[edge.first] += static_cast<double>(logits[edge.second]) - lse;
                    }
                }
            }

            if (has_cancel_check && is_revision_cancelled(abort_state)) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }

            // Persist seq_id=0 KV state: prefix_tokens + cand_tokens[0][0 .. L0 - 2].
            const size_t cand0_kv_len =
                cand_tokens[0].size() > 1 ? (cand_tokens[0].size() - 1) : 0;
            const size_t new_seq0_len = static_cast<size_t>(p_len) + cand0_kv_len;
            std::vector<int32_t> new_seq0_tokens;
            new_seq0_tokens.reserve(new_seq0_len);
            new_seq0_tokens.insert(new_seq0_tokens.end(), prefix_tokens.begin(), prefix_tokens.end());
            for (size_t j = 0; j < cand0_kv_len; ++j) {
                new_seq0_tokens.push_back(cand_tokens[0][j]);
            }

            const size_t keep_rows = std::min(
                cached_seq0_rows_.size(),
                static_cast<size_t>(std::max<int32_t>(0, copy_len[0])));
            cached_seq0_rows_.resize(keep_rows);
            cached_seq0_rows_.resize(new_seq0_len);

            if (nodes[0].cached_pos < 0 && nodes[0].batch_idx >= 0) {
                const float * root_logits = llama_get_logits_ith(ctx_, nodes[0].batch_idx);
                if (root_logits != nullptr) {
                    auto & row = cached_seq0_rows_[static_cast<size_t>(p_len - 1)];
                    row.logits.assign(root_logits, root_logits + n_vocab);
                    row.lse = decoded_node_lse[0];
                    row.valid = true;
                }
            }
            {
                int32_t cur = 0;
                for (size_t j = 0; j < cand0_kv_len; ++j) {
                    const llama_token tok = cand_tokens[0][j];
                    int32_t next_node = -1;
                    for (const auto & ch : nodes[static_cast<size_t>(cur)].children) {
                        if (ch.first == tok) {
                            next_node = ch.second;
                            break;
                        }
                    }
                    if (next_node < 0) break;
                    if (nodes[static_cast<size_t>(next_node)].cached_pos < 0 &&
                        nodes[static_cast<size_t>(next_node)].batch_idx >= 0) {
                        const float * logits =
                            llama_get_logits_ith(ctx_, nodes[static_cast<size_t>(next_node)].batch_idx);
                        if (logits != nullptr) {
                            auto & row = cached_seq0_rows_[static_cast<size_t>(p_len) + j];
                            row.logits.assign(logits, logits + n_vocab);
                            row.lse = decoded_node_lse[static_cast<size_t>(next_node)];
                            row.valid = true;
                        }
                    }
                    cur = next_node;
                }
            }
            // Release float32[n_vocab] logit vectors for stale prefix positions well before `p_len - 1`
            // so long-sentence incremental typing does not accumulate tens of MB of unused logits.
            // Keeping a small trailing window (8 tokens before `p_len - 1`) preserves 0-decode hits
            // on short backspaces while capping native logit cache RAM; deeper backspaces cleanly
            // re-decode 1 token with identical log-probabilities.
            const size_t logit_keep_from =
                (p_len > 9) ? static_cast<size_t>(p_len - 9) : 0;
            for (size_t idx = 0; idx < logit_keep_from && idx < cached_seq0_rows_.size(); ++idx) {
                auto & stale = cached_seq0_rows_[idx];
                if (stale.valid || !stale.logits.empty()) {
                    stale.valid = false;
                    stale.lse = 0.0;
                    std::vector<float>().swap(stale.logits);
                }
            }
            cached_seq0_tokens_ = std::move(new_seq0_tokens);

            // Release seq_id=1..K-1 while preserving seq_id=0 (prefix + candidate 0 spine).
            bool cache_ok = true;
            for (size_t k = 1; k < k_total; ++k) {
                if (!llama_memory_seq_rm(mem, static_cast<llama_seq_id>(k), -1, -1)) {
                    cache_ok = false;
                }
            }
            guard.preserve_kv_cache = cache_ok;

            result.scores.resize(k_total);
            for (size_t k = 0; k < k_total; ++k) {
                const double denom = (length_penalty == 0.0f)
                    ? 1.0
                    : std::pow(
                          static_cast<double>(cand_tokens[k].size()),
                          static_cast<double>(length_penalty));
                result.scores[k] = static_cast<float>(sum_logp[k] / denom);
            }
            result.elapsed_ms =
                std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
            result.timed_out = false;
            return result;
            }
            }
        }
    }

    // Fallback chunked path (only for K > n_seq_max or oversized candidate batches).
    // 2. Step 1: Prefill shared prefix ONCE on seq_id = 0, requesting logits ONLY on <MID>.
    guard.kv_dirty = true;
    guard.safe_seq0_prefix = 0;
    guard.dirty_seq_count = 0;
    llama_memory_clear(mem, /*data=*/false);
    llama_batch_ext_clear(batch_);
    for (int32_t pos = 0; pos < p_len; ++pos) {
        const int32_t idx = llama_batch_ext_add_token(batch_, /*seq_id=*/0, prefix_tokens[pos]);
        if (idx < 0) {
            throw std::runtime_error("Failed to add prefix token to llama_batch_ext.");
        }
        const llama_pos lpos = pos;
        llama_batch_ext_set_pos(batch_, idx, &lpos);
        llama_batch_ext_set_output_logits(batch_, idx, pos == p_len - 1);
    }

    ensure_threadpool();
    threadpool_used_in_compute_ = threadpool_ != nullptr;
    int32_t rc = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_);
    if (rc == 2 || abort_state.aborted) {
        result.timed_out = true;
        result.scores = make_baseline_fallback_scores(k_total);
        result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
        return result;
    }
    if (rc != 0) {
        throw std::runtime_error("llama_process failed during prefix prefill (rc=" + std::to_string(rc) + ").");
    }
    reap_retired_threadpools();

    // Score the first token of every candidate directly from the shared <MID> logit row.
    const float * mid_logits = llama_get_logits_ith(ctx_, p_len - 1);
    if (mid_logits == nullptr) {
        throw std::runtime_error("llama_get_logits_ith returned null for prefix <MID> token.");
    }
    const double mid_lse = compute_log_sum_exp(mid_logits, n_vocab);

    for (size_t k = 0; k < k_total; ++k) {
        sum_logp[k] = static_cast<double>(mid_logits[cand_tokens[k][0]]) - mid_lse;
    }

    // 3. Step 2 & 3: Share prefix KV cache to seq_id = 1..M and score all candidate tails
    //    in ONE batched llama_process call per chunk (typically 1 single call for K <= 15).
    const size_t max_seqs_per_chunk =
        static_cast<size_t>(std::max<uint32_t>(1, llama_n_seq_max(ctx_) - 1));
    const int32_t batch_cap = options_.n_batch;
    const int32_t kv_tail_cap =
        std::max<int32_t>(1, static_cast<int32_t>(llama_n_ctx(ctx_)) - p_len);
    const int32_t effective_token_cap = std::min(batch_cap, kv_tail_cap);

    struct TailRef {
        size_t cand_idx;
        int32_t batch_idx;
        llama_token target_token;
    };

    size_t cursor = 0;
    while (cursor < k_total) {
        llama_batch_ext_clear(batch_);
        std::vector<TailRef> refs;
        std::vector<llama_seq_id> used_seqs;
        int32_t tokens_in_batch = 0;
        llama_seq_id next_seq_id = 1;

        while (cursor < k_total) {
            const auto & ctoks = cand_tokens[cursor];
            if (ctoks.size() <= 1) {
                ++cursor;
                continue;
            }
            const int32_t tail_len = static_cast<int32_t>(ctoks.size() - 1);
            if (!used_seqs.empty() &&
                (used_seqs.size() >= max_seqs_per_chunk ||
                 tokens_in_batch + tail_len > effective_token_cap)) {
                break;
            }

            const llama_seq_id seq_id = next_seq_id++;
            // Share prefix KV cells [0, p_len) from seq_id=0 to seq_id (metadata copy only).
            llama_memory_seq_cp(mem, /*seq_id_src=*/0, seq_id, /*p0=*/0, /*p1=*/p_len);
            used_seqs.push_back(seq_id);

            for (int32_t j = 0; j < tail_len; ++j) {
                const int32_t b_idx = llama_batch_ext_add_token(batch_, seq_id, ctoks[static_cast<size_t>(j)]);
                if (b_idx < 0) {
                    throw std::runtime_error("Failed to add candidate tail token to llama_batch_ext.");
                }
                const llama_pos lpos = p_len + j;
                llama_batch_ext_set_pos(batch_, b_idx, &lpos);
                llama_batch_ext_set_output_logits(batch_, b_idx, true);
                refs.push_back(TailRef{cursor, b_idx, ctoks[static_cast<size_t>(j + 1)]});
            }
            tokens_in_batch += tail_len;
            ++cursor;
        }

        if (refs.empty()) {
            break;
        }

        threadpool_used_in_compute_ = threadpool_ != nullptr;
        rc = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_);
        if (rc == 2 || abort_state.aborted) {
            result.timed_out = true;
            result.scores = make_baseline_fallback_scores(k_total);
            result.elapsed_ms =
                std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
            return result;
        }
        if (rc != 0) {
            throw std::runtime_error(
                "llama_process failed during candidate batch decode (rc=" + std::to_string(rc) + ").");
        }
        reap_retired_threadpools();

        for (const auto & ref : refs) {
            if (has_cancel_check && is_revision_cancelled(abort_state)) {
                result.timed_out = true;
                result.scores = make_baseline_fallback_scores(k_total);
                result.elapsed_ms =
                    std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
                return result;
            }
            const float * logits = llama_get_logits_ith(ctx_, ref.batch_idx);
            if (logits == nullptr) {
                throw std::runtime_error("llama_get_logits_ith returned null for candidate tail token.");
            }
            sum_logp[ref.cand_idx] += log_prob_of_token(logits, n_vocab, ref.target_token);
        }

        // Release candidate sequence slots if another chunk remains (keeping seq_id=0 prefix intact).
        if (cursor < k_total) {
            for (const llama_seq_id sid : used_seqs) {
                llama_memory_seq_rm(mem, sid, -1, -1);
            }
        }
    }

    // 4. Length-normalized log-likelihood: s_k = (1 / |c_k|^alpha) * sum log P
    result.scores.resize(k_total);
    for (size_t k = 0; k < k_total; ++k) {
        const double denom = std::pow(
            static_cast<double>(cand_tokens[k].size()),
            static_cast<double>(length_penalty));
        result.scores[k] = static_cast<float>(sum_logp[k] / denom);
    }
    result.elapsed_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_start).count();
    result.timed_out = false;
    return result;
}

}  // namespace ime
