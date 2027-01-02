#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

struct llama_model;
struct llama_context;
struct llama_batch;
struct ggml_threadpool;

namespace ime {

struct RerankerAbortState;

enum class RerankMode : int32_t {
    AUTO = 0,
    FIM = 1,
    PROSE = 2,
};

struct RerankerOptions {
    int32_t n_threads = 4;
    int32_t n_gpu_layers = 0;
    int32_t n_ctx = 384;
    int32_t n_batch = 192;
    int32_t n_seq_max = 32;
    int32_t max_seq_len = 192;
    int32_t max_left_chars = 64;
    int32_t max_right_chars = 32;
    int32_t max_prose_right_chars = 24;
    RerankMode mode = RerankMode::AUTO;
    std::string default_style;
    bool quiet_logs = true;
};

struct ScoreResult {
    std::vector<float> scores;
    double elapsed_ms = 0.0;
    bool timed_out = false;
    std::vector<std::vector<int32_t>> token_utf16_ends;
    std::vector<std::vector<float>> token_log_probs;
    std::vector<int32_t> hoisted_utf16_ends;
};

class FimReranker {
public:
    FimReranker();
    ~FimReranker();

    FimReranker(const FimReranker &) = delete;
    FimReranker & operator=(const FimReranker &) = delete;

    FimReranker(FimReranker && other) noexcept;
    FimReranker & operator=(FimReranker && other) noexcept;

    /// Load a GGUF model with default options overridden by n_threads and n_gpu_layers.
    bool load(const std::string & gguf_path, int32_t n_threads = 4, int32_t n_gpu_layers = 0);

    /// Load a GGUF model with explicit RerankerOptions.
    bool load(const std::string & gguf_path, const RerankerOptions & options);

    /// Release model, context, and batch resources.
    void unload();

    bool is_loaded() const { return model_ != nullptr && ctx_ != nullptr; }

    /// Score all candidates using shared-prefix KV cache (seq_id=0 -> seq_id=1..K) and
    /// return length-normalized log-likelihoods: (1 / |c_k|^alpha) * sum log P(c_k).
    /// When ``style`` is empty, falls back to ``options_.default_style``; pass ``"none"`` to
    /// explicitly force untagged neutral scoring even when ``default_style`` is set.
    std::vector<float> score(
        const std::string & left,
        const std::string & right,
        const std::string & reading,
        const std::vector<std::string> & candidates,
        float length_penalty = 0.7f,
        const std::string & style = "");

    /// Score candidates with timing metadata, optional timeout_ms (> 0 enables deadline abort),
    /// and optional lock-free cooperative cancellation via cancel_revision != expected_revision.
    /// When timed out or cancelled, returns timed_out=true and falls back to monotonic baseline scores.
    ScoreResult score_with_metrics(
        const std::string & left,
        const std::string & right,
        const std::string & reading,
        const std::vector<std::string> & candidates,
        float length_penalty = 0.7f,
        double timeout_ms = 0.0,
        const std::string & style = "",
        const std::atomic<int64_t> * cancel_revision = nullptr,
        int64_t expected_revision = 0,
        bool collect_token_logprobs = false);

    /// Tokenize text using the loaded GGUF vocabulary (add_special=false, parse_special=true).
    std::vector<int32_t> tokenize(const std::string & text) const;

    int32_t vocab_size() const;
    int32_t n_threads() const { return options_.n_threads; }
    void set_n_threads(int32_t n_threads);
    RerankMode effective_mode() const { return effective_mode_; }

    /// Normalize a style alias or extensible prefix tag (e.g. "standard" -> "[表記:標準]").
    static std::string normalize_style_prefix(const std::string & style);

    /// Normalize Katakana readings to Hiragana while preserving prolonged sound mark 'ー'.
    static std::string normalize_reading(const std::string & utf8_text);

    /// Clip UTF-8 text to the rightmost max_chars Unicode codepoints.
    static std::string clip_left_utf8(const std::string & utf8_text, int32_t max_chars);

    /// Clip UTF-8 text to the leftmost max_chars Unicode codepoints.
    static std::string clip_right_utf8(const std::string & utf8_text, int32_t max_chars);

private:
    static constexpr int32_t kMaxCachedSpines = 3;
    static constexpr size_t kMaxExtraSpineLogitRows = 8;

    struct CachedLogitRow {
        std::vector<float> logits;
        double lse = 0.0;
        bool valid = false;
    };

    struct CachedSpine {
        std::vector<int32_t> tokens;
        std::vector<CachedLogitRow> rows;
        int32_t shared_prefix_len_with_spine0 = 0;
        // Positions [0, contiguous_prefix) occupy the same physical KV indices.
        int32_t contiguous_prefix = 0;
        // All retained sequences together occupy consecutive cells from zero.
        bool packed_cache = false;
    };

    void ensure_threadpool();
    void retire_threadpool();
    void reap_retired_threadpools();
    llama_batch * acquire_reusable_batch(int32_t min_tokens, int32_t min_seqs);
    void free_reusable_batch();
    void clear_cached_spines();
    bool score_token_sequences(
        std::vector<int32_t> & prefix_tokens,
        std::vector<std::vector<int32_t>> & cand_tokens,
        float length_penalty,
        bool allow_hoist_common_prefix,
        RerankerAbortState & abort_state,
        bool has_cancel_check,
        std::vector<float> & out_scores,
        std::vector<std::vector<float>> * out_token_logprobs = nullptr,
        size_t * out_hoisted_count = nullptr);

    llama_model * model_ = nullptr;
    llama_context * ctx_ = nullptr;
    llama_batch * reusable_batch_ = nullptr;
    int32_t reusable_batch_cap_tokens_ = 0;
    int32_t reusable_batch_cap_seqs_ = 0;
    ggml_threadpool * threadpool_ = nullptr;
    int32_t threadpool_n_threads_ = 0;
    int32_t threadpool_effective_threads_ = 0;
    uint64_t threadpool_allowed_mask_ = 0;
    bool threadpool_used_in_compute_ = false;
    // Detached pools whose pointer may still be cached in backend_cpu->context->threadpool
    // until the next llama_decode/llama_process overwrites it or llama_free(ctx_) destroys it.
    std::vector<ggml_threadpool *> retired_threadpools_;
    RerankerOptions options_{};
    RerankMode effective_mode_ = RerankMode::FIM;
    int32_t pre_token_id_ = -1;
    int32_t bos_token_id_ = -1;
    int32_t unk_token_id_ = -1;
    std::vector<int32_t> byte_token_ids_;  // size 256 when byte fallback tokens exist
    std::string cached_style_key_;
    std::vector<int32_t> cached_style_tokens_;
    // Persistent multi-spine KV-cache state (seq_id=0..kMaxCachedSpines-1) for cross-keystroke,
    // Rank-#2 flip, and multi-beam (BunsetsuNazunaBeamDecoder) reuse.
    std::array<CachedSpine, kMaxCachedSpines> cached_spines_;
};

}  // namespace ime
