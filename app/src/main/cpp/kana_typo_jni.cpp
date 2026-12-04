#include "kana_typo_neon.h"

#include <jni.h>

#include <cstdint>
#include <cstring>
#include <vector>

namespace {

jobject newDirectLogitsBuffer(JNIEnv* env, const std::vector<float>& logits, jint num_tags) {
    (void)num_tags;
    // Return float[] directly for zero lifetime coupling (typical size: 11 * 173 = ~7.6 KB).
    jfloatArray arr = env->NewFloatArray(static_cast<jsize>(logits.size()));
    if (!arr) return nullptr;
    env->SetFloatArrayRegion(arr, 0, static_cast<jsize>(logits.size()), logits.data());
    return arr;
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

    auto* engine = new kana_typo::KanaTypoV4Engine();
    bool ok = engine->loadFromMemory(reinterpret_cast<const uint8_t*>(ptr), static_cast<size_t>(len));
    env->ReleaseByteArrayElements(model_bytes, ptr, JNI_ABORT);

    if (!ok) {
        delete engine;
        return 0L;
    }
    return reinterpret_cast<jlong>(engine);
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

    auto* engine = new kana_typo::KanaTypoV4Engine();
    bool ok = engine->loadFromFile(path);
    env->ReleaseStringUTFChars(path_str, path);

    if (!ok) {
        delete engine;
        return 0L;
    }
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeGetNumTags(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* engine = reinterpret_cast<kana_typo::KanaTypoV4Engine*>(handle);
    if (!engine || !engine->isLoaded()) return 0;
    return static_cast<jint>(engine->config().num_tags);
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeGetMaxLen(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* engine = reinterpret_cast<kana_typo::KanaTypoV4Engine*>(handle);
    if (!engine || !engine->isLoaded()) return 0;
    return static_cast<jint>(engine->config().max_len);
}

JNIEXPORT jfloatArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_kana_1typo_KanaTypoNativeEngine_nativeInfer(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jintArray input_ids
) {
    auto* engine = reinterpret_cast<kana_typo::KanaTypoV4Engine*>(handle);
    if (!engine || !engine->isLoaded() || !input_ids) return nullptr;

    jsize seq_len = env->GetArrayLength(input_ids);
    if (seq_len <= 0) return nullptr;

    std::vector<int32_t> ids(static_cast<size_t>(seq_len));
    env->GetIntArrayRegion(input_ids, 0, seq_len, ids.data());

    std::vector<float> logits;
    if (!engine->infer(ids.data(), static_cast<uint32_t>(seq_len), logits)) {
        return nullptr;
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
    auto* engine = reinterpret_cast<kana_typo::KanaTypoV4Engine*>(handle);
    delete engine;
}

} // extern "C"
