#include "kana_typo_neon.h"

#include <jni.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <vector>

namespace {

struct EngineHolder {
    std::mutex mu;
    std::atomic<int64_t> cancel_revision{0};
    kana_typo::KanaTypoV4Engine engine;
};

std::mutex g_registry_mutex;
std::unordered_map<jlong, std::shared_ptr<EngineHolder>> g_handles;
std::atomic<jlong> g_next_handle{1};

std::shared_ptr<EngineHolder> get_holder(jlong handle_id) {
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    auto it = g_handles.find(handle_id);
    if (it == g_handles.end()) return nullptr;
    return it->second;
}

jlong register_holder(std::shared_ptr<EngineHolder> holder) {
    const jlong id = g_next_handle.fetch_add(1);
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    g_handles.emplace(id, std::move(holder));
    return id;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeLoadFromBytes(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray model_bytes
) {
    if (!model_bytes) return 0L;
    jsize len = env->GetArrayLength(model_bytes);
    if (len <= 0) return 0L;

    jbyte* ptr = env->GetByteArrayElements(model_bytes, nullptr);
    if (!ptr) return 0L;

    auto holder = std::make_shared<EngineHolder>();
    bool ok = holder->engine.loadFromMemory(reinterpret_cast<const uint8_t*>(ptr), static_cast<size_t>(len));
    env->ReleaseByteArrayElements(model_bytes, ptr, JNI_ABORT);

    if (!ok) {
        return 0L;
    }
    return register_holder(std::move(holder));
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeLoadFromFile(
    JNIEnv* env,
    jobject /* thiz */,
    jstring path_str
) {
    if (!path_str) return 0L;
    const char* path = env->GetStringUTFChars(path_str, nullptr);
    if (!path) return 0L;

    auto holder = std::make_shared<EngineHolder>();
    bool ok = holder->engine.loadFromFile(path);
    env->ReleaseStringUTFChars(path_str, path);

    if (!ok) {
        return 0L;
    }
    return register_holder(std::move(holder));
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeGetNumTags(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto holder = get_holder(handle);
    if (!holder || !holder->engine.isLoaded()) return 0;
    return static_cast<jint>(holder->engine.config().num_tags);
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeGetMaxLen(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto holder = get_holder(handle);
    if (!holder || !holder->engine.isLoaded()) return 0;
    return static_cast<jint>(holder->engine.config().max_len);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeSetCancelRevision(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jlong revision
) {
    auto holder = get_holder(handle);
    if (!holder) return;
    const int64_t next = static_cast<int64_t>(revision);
    if (next <= 0) {
        holder->cancel_revision.store(0, std::memory_order_relaxed);
        return;
    }
    int64_t cur = holder->cancel_revision.load(std::memory_order_relaxed);
    while (cur < next &&
           !holder->cancel_revision.compare_exchange_weak(
               cur, next, std::memory_order_relaxed, std::memory_order_relaxed)) {
    }
}

JNIEXPORT jfloatArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeInfer(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jintArray input_ids,
    jlong expected_revision
) {
    auto holder = get_holder(handle);
    if (!holder || !input_ids) return nullptr;

    const int64_t exp_rev = static_cast<int64_t>(expected_revision);
    if (exp_rev > 0) {
        const int64_t cur_rev = holder->cancel_revision.load(std::memory_order_relaxed);
        if (cur_rev > 0 && cur_rev != exp_rev) {
            return nullptr;
        }
    }

    jsize seq_len = env->GetArrayLength(input_ids);
    if (seq_len <= 0) return nullptr;

    std::vector<int32_t> ids(static_cast<size_t>(seq_len));
    env->GetIntArrayRegion(input_ids, 0, seq_len, ids.data());

    std::vector<float> logits;
    {
        std::lock_guard<std::mutex> lock(holder->mu);
        if (!holder->engine.isLoaded()) return nullptr;
        if (exp_rev > 0) {
            const int64_t cur_rev = holder->cancel_revision.load(std::memory_order_relaxed);
            if (cur_rev > 0 && cur_rev != exp_rev) {
                return nullptr;
            }
        }
        if (!holder->engine.infer(
                ids.data(),
                static_cast<uint32_t>(seq_len),
                logits,
                &holder->cancel_revision,
                exp_rev)) {
            return nullptr;
        }
    }

    jfloatArray out = env->NewFloatArray(static_cast<jsize>(logits.size()));
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(logits.size()), logits.data());
    return out;
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeRelease(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    std::shared_ptr<EngineHolder> holder;
    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        auto it = g_handles.find(handle);
        if (it != g_handles.end()) {
            holder = std::move(it->second);
            g_handles.erase(it);
        }
    }
    if (holder) {
        std::lock_guard<std::mutex> lock(holder->mu);
        // Holder destructs safely once lock is released and no in-flight inference holds a ref.
    }
}

} // extern "C"
