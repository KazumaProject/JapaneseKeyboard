#include <jni.h>
#include "reranker.hpp"

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct RerankerHandle {
    std::mutex mu;
    std::atomic<int64_t> cancel_revision{0};
    ime::FimReranker reranker;
};

std::mutex g_registry_mutex;
std::unordered_map<jlong, std::shared_ptr<RerankerHandle>> g_handles;
std::atomic<jlong> g_next_handle{1};

std::shared_ptr<RerankerHandle> get_handle(jlong id) {
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    auto it = g_handles.find(id);
    if (it == g_handles.end()) return nullptr;
    return it->second;
}

std::string jstring_to_utf8(JNIEnv * env, jstring value) {
    if (!value) return {};
    const jsize len = env->GetStringLength(value);
    if (len <= 0) return {};
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    std::string out;
    out.reserve(static_cast<size_t>(len) * 3);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len) {
            uint32_t lo = chars[i + 1];
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000 + (((cp - 0xD800) << 10) | (lo - 0xDC00));
                ++i;
            }
        }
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
    env->ReleaseStringChars(value, chars);
    return out;
}

ime::RerankMode to_rerank_mode(jint mode) {
    switch (mode) {
        case 1: return ime::RerankMode::FIM;
        case 2: return ime::RerankMode::PROSE;
        default: return ime::RerankMode::AUTO;
    }
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeLoad(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring gguf_path,
    jint n_threads,
    jint mode,
    jstring default_style
) {
    const std::string path = jstring_to_utf8(env, gguf_path);
    if (path.empty()) return 0;

    ime::RerankerOptions opts;
    opts.n_threads = n_threads > 0 ? static_cast<int32_t>(n_threads) : 4;
    opts.n_gpu_layers = 0;
    opts.mode = to_rerank_mode(mode);
    opts.default_style = jstring_to_utf8(env, default_style);
    opts.quiet_logs = true;

    auto holder = std::make_shared<RerankerHandle>();
    try {
        if (!holder->reranker.load(path, opts)) {
            return 0;
        }
    } catch (...) {
        return 0;
    }

    const jlong id = g_next_handle.fetch_add(1);
    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        g_handles.emplace(id, std::move(holder));
    }
    return id;
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeEffectiveMode(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong handle_id
) {
    auto holder = get_handle(handle_id);
    if (!holder) return -1;
    std::lock_guard<std::mutex> lock(holder->mu);
    return static_cast<jint>(holder->reranker.effective_mode());
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeSetThreads(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong handle_id,
    jint n_threads
) {
    auto holder = get_handle(handle_id);
    if (!holder) return;
    std::lock_guard<std::mutex> lock(holder->mu);
    holder->reranker.set_n_threads(static_cast<int32_t>(n_threads));
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeSetCancelRevision(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong handle_id,
    jlong revision
) {
    auto holder = get_handle(handle_id);
    if (!holder) return;
    const int64_t next = static_cast<int64_t>(revision);
    if (next <= 0) {
        // Never overwrite INT64_MAX (the unload/destroy force-cancel sentinel).
        int64_t cur = holder->cancel_revision.load(std::memory_order_relaxed);
        while (cur != INT64_MAX &&
               !holder->cancel_revision.compare_exchange_weak(
                   cur, 0, std::memory_order_relaxed, std::memory_order_relaxed)) {
        }
        return;
    }
    int64_t cur = holder->cancel_revision.load(std::memory_order_relaxed);
    while (cur < next &&
           !holder->cancel_revision.compare_exchange_weak(
               cur, next, std::memory_order_relaxed, std::memory_order_relaxed)) {
    }
}

/**
 * Returns a flat float[] of length (2 + K):
 *   [0] = elapsed_ms (float)
 *   [1] = timed_out  (1.0f if timed out or cancelled, 0.0f otherwise)
 *   [2..2+K-1] = length-normalized log-likelihood scores for each candidate.
 */
JNIEXPORT jfloatArray JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeScore(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong handle_id,
    jstring left_context,
    jstring right_context,
    jstring reading,
    jobjectArray candidates,
    jfloat length_penalty,
    jdouble timeout_ms,
    jstring style,
    jlong expected_revision
) {
    auto holder = get_handle(handle_id);
    if (!holder || !candidates) return nullptr;

    const int64_t exp_rev = static_cast<int64_t>(expected_revision);
    {
        const int64_t cur_rev = holder->cancel_revision.load(std::memory_order_relaxed);
        if (cur_rev == INT64_MAX || (exp_rev > 0 && cur_rev > 0 && cur_rev != exp_rev)) {
            return nullptr;
        }
    }

    const jsize count = env->GetArrayLength(candidates);
    if (count <= 0) return nullptr;

    const std::string left = jstring_to_utf8(env, left_context);
    const std::string right = jstring_to_utf8(env, right_context);
    const std::string yomi = jstring_to_utf8(env, reading);
    const std::string style_str = jstring_to_utf8(env, style);

    std::vector<std::string> cands;
    cands.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto * elem = static_cast<jstring>(env->GetObjectArrayElement(candidates, i));
        cands.push_back(jstring_to_utf8(env, elem));
        if (elem) env->DeleteLocalRef(elem);
    }

    ime::ScoreResult res;
    try {
        std::lock_guard<std::mutex> lock(holder->mu);
        if (!holder->reranker.is_loaded()) return nullptr;
        {
            const int64_t cur_rev = holder->cancel_revision.load(std::memory_order_relaxed);
            if (cur_rev == INT64_MAX || (exp_rev > 0 && cur_rev > 0 && cur_rev != exp_rev)) {
                return nullptr;
            }
        }
        res = holder->reranker.score_with_metrics(
            left,
            right,
            yomi,
            cands,
            static_cast<float>(length_penalty),
            static_cast<double>(timeout_ms),
            style_str,
            &holder->cancel_revision,
            exp_rev
        );
    } catch (...) {
        return nullptr;
    }

    if (static_cast<jsize>(res.scores.size()) != count) return nullptr;

    std::vector<jfloat> packed(static_cast<size_t>(count) + 2);
    packed[0] = static_cast<jfloat>(res.elapsed_ms);
    packed[1] = res.timed_out ? 1.0f : 0.0f;
    for (jsize i = 0; i < count; ++i) {
        packed[static_cast<size_t>(i) + 2] = static_cast<jfloat>(res.scores[static_cast<size_t>(i)]);
    }

    jfloatArray out = env->NewFloatArray(static_cast<jsize>(packed.size()));
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(packed.size()), packed.data());
    return out;
}

/**
 * Extended scoring JNI entry point returning a single packed float[]:
 *   [0] = elapsed_ms
 *   [1] = timed_out (1.0f / 0.0f)
 *   [2 .. 2+K-1] = scores[k]
 *   [2+K .. 2+2K-1] = token_counts[k] (0 if unavailable)
 *   [2+2K .. 2+3K-1] = hoisted_utf16_ends[k] (-1 if unavailable)
 *   Followed by K contiguous blocks of 2 * token_counts[k] floats: (utf16_end, log_prob).
 */
JNIEXPORT jfloatArray JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeScoreWithTokenSpans(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong handle_id,
    jstring left_context,
    jstring right_context,
    jstring reading,
    jobjectArray candidates,
    jfloat length_penalty,
    jdouble timeout_ms,
    jstring style,
    jlong expected_revision
) {
    auto holder = get_handle(handle_id);
    if (!holder || !candidates) return nullptr;

    const int64_t exp_rev = static_cast<int64_t>(expected_revision);
    {
        const int64_t cur_rev = holder->cancel_revision.load(std::memory_order_relaxed);
        if (cur_rev == INT64_MAX || (exp_rev > 0 && cur_rev > 0 && cur_rev != exp_rev)) {
            return nullptr;
        }
    }

    const jsize count = env->GetArrayLength(candidates);
    if (count <= 0) return nullptr;

    const std::string left = jstring_to_utf8(env, left_context);
    const std::string right = jstring_to_utf8(env, right_context);
    const std::string yomi = jstring_to_utf8(env, reading);
    const std::string style_str = jstring_to_utf8(env, style);

    std::vector<std::string> cands;
    cands.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto * elem = static_cast<jstring>(env->GetObjectArrayElement(candidates, i));
        cands.push_back(jstring_to_utf8(env, elem));
        if (elem) env->DeleteLocalRef(elem);
    }

    ime::ScoreResult res;
    try {
        std::lock_guard<std::mutex> lock(holder->mu);
        if (!holder->reranker.is_loaded()) return nullptr;
        {
            const int64_t cur_rev = holder->cancel_revision.load(std::memory_order_relaxed);
            if (cur_rev == INT64_MAX || (exp_rev > 0 && cur_rev > 0 && cur_rev != exp_rev)) {
                return nullptr;
            }
        }
        res = holder->reranker.score_with_metrics(
            left,
            right,
            yomi,
            cands,
            static_cast<float>(length_penalty),
            static_cast<double>(timeout_ms),
            style_str,
            &holder->cancel_revision,
            exp_rev,
            /*collect_token_logprobs=*/true
        );
    } catch (...) {
        return nullptr;
    }

    if (static_cast<jsize>(res.scores.size()) != count) return nullptr;

    size_t extra_pairs = 0;
    const bool has_spans =
        !res.timed_out &&
        static_cast<jsize>(res.token_utf16_ends.size()) == count &&
        static_cast<jsize>(res.token_log_probs.size()) == count &&
        static_cast<jsize>(res.hoisted_utf16_ends.size()) == count;
    if (has_spans) {
        for (jsize i = 0; i < count; ++i) {
            const size_t n_tok = res.token_utf16_ends[static_cast<size_t>(i)].size();
            if (n_tok > 0 && n_tok == res.token_log_probs[static_cast<size_t>(i)].size() &&
                res.hoisted_utf16_ends[static_cast<size_t>(i)] >= 0) {
                extra_pairs += n_tok;
            }
        }
    }

    const size_t header = 2u + static_cast<size_t>(count) * 3u;
    std::vector<jfloat> packed;
    packed.reserve(header + extra_pairs * 2u);
    packed.push_back(static_cast<jfloat>(res.elapsed_ms));
    packed.push_back(res.timed_out ? 1.0f : 0.0f);
    for (jsize i = 0; i < count; ++i) {
        packed.push_back(static_cast<jfloat>(res.scores[static_cast<size_t>(i)]));
    }
    for (jsize i = 0; i < count; ++i) {
        const size_t k = static_cast<size_t>(i);
        const bool ok = has_spans &&
            !res.token_utf16_ends[k].empty() &&
            res.token_utf16_ends[k].size() == res.token_log_probs[k].size() &&
            res.hoisted_utf16_ends[k] >= 0;
        packed.push_back(ok ? static_cast<jfloat>(res.token_utf16_ends[k].size()) : 0.0f);
    }
    for (jsize i = 0; i < count; ++i) {
        const size_t k = static_cast<size_t>(i);
        const bool ok = has_spans &&
            !res.token_utf16_ends[k].empty() &&
            res.token_utf16_ends[k].size() == res.token_log_probs[k].size() &&
            res.hoisted_utf16_ends[k] >= 0;
        packed.push_back(ok ? static_cast<jfloat>(res.hoisted_utf16_ends[k]) : -1.0f);
    }
    if (has_spans) {
        for (jsize i = 0; i < count; ++i) {
            const size_t k = static_cast<size_t>(i);
            const auto & ends = res.token_utf16_ends[k];
            const auto & lps = res.token_log_probs[k];
            if (ends.empty() || ends.size() != lps.size() || res.hoisted_utf16_ends[k] < 0) {
                continue;
            }
            for (size_t j = 0; j < ends.size(); ++j) {
                packed.push_back(static_cast<jfloat>(ends[j]));
                packed.push_back(static_cast<jfloat>(lps[j]));
            }
        }
    }

    jfloatArray out = env->NewFloatArray(static_cast<jsize>(packed.size()));
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(packed.size()), packed.data());
    return out;
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_ai_ImeRerankerEngine_nativeUnload(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong handle_id
) {
    std::shared_ptr<RerankerHandle> holder;
    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        auto it = g_handles.find(handle_id);
        if (it == g_handles.end()) return;
        holder = std::move(it->second);
        g_handles.erase(it);
    }
    if (holder) {
        holder->cancel_revision.store(INT64_MAX, std::memory_order_relaxed);
        std::lock_guard<std::mutex> lock(holder->mu);
        holder->reranker.unload();
    }
}

}  // extern "C"
