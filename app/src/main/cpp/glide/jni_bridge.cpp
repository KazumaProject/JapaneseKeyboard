#ifdef __ANDROID__
#include <jni.h>
#include "sumire_glide.hpp"

#include <string>
#include <vector>

using namespace sumire::glide;

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_glide_RomajiGlideNativeEngine_nativeCreate(
    JNIEnv* env, jobject /*thiz*/, jbyteArray sgmBytes, jbyteArray slmBytes) {
    if (!sgmBytes) return 0;
    auto* engine = new GlideEngine();

    jbyte* sgmPtr = env->GetByteArrayElements(sgmBytes, nullptr);
    jsize sgmLen = env->GetArrayLength(sgmBytes);

    jbyte* slmPtr = slmBytes ? env->GetByteArrayElements(slmBytes, nullptr) : nullptr;
    jsize slmLen = slmBytes ? env->GetArrayLength(slmBytes) : 0;

    bool ok = engine->load_models_from_memory(
        reinterpret_cast<const uint8_t*>(sgmPtr), static_cast<size_t>(sgmLen),
        reinterpret_cast<const uint8_t*>(slmPtr), static_cast<size_t>(slmLen));

    env->ReleaseByteArrayElements(sgmBytes, sgmPtr, JNI_ABORT);
    if (slmPtr) env->ReleaseByteArrayElements(slmBytes, slmPtr, JNI_ABORT);

    if (!ok) {
        delete engine;
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_glide_RomajiGlideNativeEngine_nativeDestroy(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    delete reinterpret_cast<GlideEngine*>(handle);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_glide_RomajiGlideNativeEngine_nativeSetLayout(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray coords, jbyteArray mask) {
    auto* engine = reinterpret_cast<GlideEngine*>(handle);
    if (!engine || !coords || !mask) return;

    LayoutGeometry geom;
    jfloat* cPtr = env->GetFloatArrayElements(coords, nullptr);
    jbyte* mPtr = env->GetByteArrayElements(mask, nullptr);
    jsize cLen = env->GetArrayLength(coords);
    jsize mLen = env->GetArrayLength(mask);

    for (int i = 0; i < kNumKeys * 2 && i < cLen; ++i) geom.coords[i] = cPtr[i];
    for (int i = 0; i < kNumKeys && i < mLen; ++i) geom.mask[i] = mPtr[i] ? 1 : 0;

    env->ReleaseFloatArrayElements(coords, cPtr, JNI_ABORT);
    env->ReleaseByteArrayElements(mask, mPtr, JNI_ABORT);
    engine->set_layout(geom);
}

// Single-JNI-call full pipeline: touchPoints [x0, y0, dt0, x1, y1, dt1, ...] ->
// returns String[] formatted as "hiragana\ttotalScore\tctcScore"
JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_glide_RomajiGlideNativeEngine_nativeDecodeSwipe(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray packedPoints, jint topK, jboolean allowEnglish) {
    auto* engine = reinterpret_cast<GlideEngine*>(handle);
    jclass strCls = env->FindClass("java/lang/String");
    if (!engine || !packedPoints) return env->NewObjectArray(0, strCls, nullptr);

    jfloat* ptr = env->GetFloatArrayElements(packedPoints, nullptr);
    jsize len = env->GetArrayLength(packedPoints);
    int n_pts = len / 3;

    std::vector<TouchPoint> pts(n_pts);
    for (int i = 0; i < n_pts; ++i) {
        pts[i].x = ptr[i * 3 + 0];
        pts[i].y = ptr[i * 3 + 1];
        pts[i].dt_ms = ptr[i * 3 + 2];
    }
    env->ReleaseFloatArrayElements(packedPoints, ptr, JNI_ABORT);

    auto cands = (allowEnglish == JNI_TRUE)
        ? engine->decode_romaji_hybrid_swipe(pts.data(), n_pts, static_cast<int>(topK))
        : engine->decode_swipe(pts.data(), n_pts, static_cast<int>(topK));
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(cands.size()), strCls, nullptr);
    for (size_t i = 0; i < cands.size(); ++i) {
        std::string row = cands[i].hiragana + "\t" +
                          std::to_string(cands[i].total_score) + "\t" +
                          std::to_string(cands[i].ctc_score);
        jstring jrow = env->NewStringUTF(row.c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), jrow);
        env->DeleteLocalRef(jrow);
    }
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_glide_RomajiGlideNativeEngine_nativeLoadEnglishDictionary(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jbyteArray qgixBytes) {
    auto* engine = reinterpret_cast<GlideEngine*>(handle);
    if (!engine || !qgixBytes) return JNI_FALSE;

    jbyte* ptr = env->GetByteArrayElements(qgixBytes, nullptr);
    jsize len = env->GetArrayLength(qgixBytes);
    bool ok = engine->load_english_qgix_from_memory(
        reinterpret_cast<const uint8_t*>(ptr), static_cast<size_t>(len));
    env->ReleaseByteArrayElements(qgixBytes, ptr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_glide_RomajiGlideNativeEngine_nativeDecodeEnglishSwipe(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray packedPoints, jint topK) {
    auto* engine = reinterpret_cast<GlideEngine*>(handle);
    jclass strCls = env->FindClass("java/lang/String");
    if (!engine || !packedPoints) return env->NewObjectArray(0, strCls, nullptr);

    jfloat* ptr = env->GetFloatArrayElements(packedPoints, nullptr);
    jsize len = env->GetArrayLength(packedPoints);
    int n_pts = len / 3;

    std::vector<TouchPoint> pts(n_pts);
    for (int i = 0; i < n_pts; ++i) {
        pts[i].x = ptr[i * 3 + 0];
        pts[i].y = ptr[i * 3 + 1];
        pts[i].dt_ms = ptr[i * 3 + 2];
    }
    env->ReleaseFloatArrayElements(packedPoints, ptr, JNI_ABORT);

    auto cands = engine->decode_english_swipe(pts.data(), n_pts, static_cast<int>(topK));
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(cands.size()), strCls, nullptr);
    for (size_t i = 0; i < cands.size(); ++i) {
        std::string row = cands[i].word + "\t" +
                          std::to_string(cands[i].total_score) + "\t" +
                          std::to_string(cands[i].ctc_score);
        jstring jrow = env->NewStringUTF(row.c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), jrow);
        env->DeleteLocalRef(jrow);
    }
    return arr;
}

}  // extern "C"
#endif
