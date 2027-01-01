#include "romaji_english_boundary_native.h"

#include <jni.h>

#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {

using namespace converter_native::boundary;

struct JniBoundaryHolder {
    std::unique_ptr<RomajiEnglishBoundaryEngine> engine;
    ScratchArena arena;
    SegmentResult result;
    std::mutex seg_mutex;
};

static std::string jstringToUtf8(JNIEnv* env, jstring jstr) {
    if (!jstr) return {};
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return {};
    const jsize len = env->GetStringUTFLength(jstr);
    std::string out(chars, static_cast<size_t>(len > 0 ? len : 0));
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

static int32_t floatToBits(float v) {
    int32_t bits = 0;
    std::memcpy(&bits, &v, sizeof(bits));
    return bits;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeCreateFromBytes(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray modelBytes
) {
    if (!modelBytes) return 0L;
    const jsize len = env->GetArrayLength(modelBytes);
    if (len <= 0) return 0L;
    jbyte* ptr = env->GetByteArrayElements(modelBytes, nullptr);
    if (!ptr) return 0L;

    auto engine = std::make_unique<RomajiEnglishBoundaryEngine>();
    const bool ok = engine->loadFromMemory(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len)
    );
    env->ReleaseByteArrayElements(modelBytes, ptr, JNI_ABORT);

    if (!ok) return 0L;
    auto* holder = new JniBoundaryHolder();
    holder->engine = std::move(engine);
    return reinterpret_cast<jlong>(holder);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeCreateFromFd(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jint fd,
    jlong offset,
    jlong length
) {
    if (fd < 0 || offset < 0 || length <= 0) return 0L;
    auto engine = std::make_unique<RomajiEnglishBoundaryEngine>();
    if (!engine->loadFromFd(static_cast<int>(fd), static_cast<int64_t>(offset), static_cast<int64_t>(length))) {
        return 0L;
    }
    auto* holder = new JniBoundaryHolder();
    holder->engine = std::move(engine);
    return reinterpret_cast<jlong>(holder);
}

JNIEXPORT jintArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeSegmentWithProbs(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jstring leftCtx,
    jstring rawAscii,
    jint prevTailStart,
    jint prevTailLang,
    jfloat stickyBonus,
    jboolean computeTop2
) {
    if (handle == 0L || !rawAscii) return nullptr;
    auto* holder = reinterpret_cast<JniBoundaryHolder*>(handle);
    if (!holder->engine) return nullptr;

    const std::string ctx = jstringToUtf8(env, leftCtx);
    const std::string raw = jstringToUtf8(env, rawAscii);

    SegmentOptions opts;
    opts.prev_tail_start = static_cast<int32_t>(prevTailStart);
    opts.prev_tail_lang = (prevTailLang == static_cast<jint>(SpanLang::EN))
        ? SpanLang::EN
        : (prevTailLang == static_cast<jint>(SpanLang::SYM) ? SpanLang::SYM : SpanLang::RO);
    opts.sticky_bonus = std::isfinite(stickyBonus) ? static_cast<float>(stickyBonus) : 0.0f;
    opts.compute_top2 = (computeTop2 == JNI_TRUE);
    opts.compute_marginals = true;

    std::lock_guard<std::mutex> lock(holder->seg_mutex);
    const bool ok = holder->engine->segment(
        ctx, raw, opts, holder->arena, holder->result, false
    );
    if (!ok || !holder->result.ok) {
        jint fail_header[8] = {0, 0, 0, 0, 0, 0, 0, 0};
        jintArray arr = env->NewIntArray(8);
        if (env->ExceptionCheck() || !arr) return nullptr;
        env->SetIntArrayRegion(arr, 0, 8, fail_header);
        return arr;
    }

    const int32_t n1 = static_cast<int32_t>(holder->result.top1_spans.size());
    const int32_t n2 = holder->result.has_top2 ? static_cast<int32_t>(holder->result.top2_spans.size()) : 0;
    const int32_t nb = static_cast<int32_t>(holder->result.boundary_probs.size());
    const int32_t nc = static_cast<int32_t>(holder->result.char_lang_probs.size());
    const jsize total_ints = static_cast<jsize>(8 + (n1 + n2) * 5 + nb + nc);
    std::vector<jint> packed;
    packed.reserve(static_cast<size_t>(total_ints));
    packed.push_back(1);
    packed.push_back(n1);
    packed.push_back(n2);
    packed.push_back(floatToBits(holder->result.calibrated_margin));
    packed.push_back(floatToBits(holder->result.top1_score));
    packed.push_back(floatToBits(holder->result.has_top2 ? holder->result.top2_score : 0.0f));
    packed.push_back(nb);
    packed.push_back(nc);

    for (const SpanResult& s : holder->result.top1_spans) {
        packed.push_back(s.start);
        packed.push_back(s.end);
        packed.push_back(static_cast<jint>(s.lang));
        packed.push_back(s.locked_by_hard_rule ? 1 : 0);
        packed.push_back(s.matched_rule_index);
    }
    if (holder->result.has_top2) {
        for (const SpanResult& s : holder->result.top2_spans) {
            packed.push_back(s.start);
            packed.push_back(s.end);
            packed.push_back(static_cast<jint>(s.lang));
            packed.push_back(s.locked_by_hard_rule ? 1 : 0);
            packed.push_back(s.matched_rule_index);
        }
    }
    for (float bp : holder->result.boundary_probs) packed.push_back(floatToBits(bp));
    for (float cp : holder->result.char_lang_probs) packed.push_back(floatToBits(cp));

    jintArray out = env->NewIntArray(total_ints);
    if (env->ExceptionCheck() || !out) return nullptr;
    env->SetIntArrayRegion(out, 0, total_ints, packed.data());
    return out;
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeDestroy(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jlong handle
) {
    if (handle == 0L) return;
    auto* holder = reinterpret_cast<JniBoundaryHolder*>(handle);
    delete holder;
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeSetDynamicRules(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jobjectArray keys,
    jintArray targetLangs,
    jintArray strengths,
    jintArray scopes,
    jfloatArray softDeltas,
    jlongArray updatedAtMs,
    jobjectArray canonicalDisplays
) {
    if (handle == 0L) return;
    auto* holder = reinterpret_cast<JniBoundaryHolder*>(handle);
    if (!holder->engine) return;

    std::vector<DynamicRuleEntry> entries;
    if (keys && targetLangs && strengths && scopes && softDeltas && updatedAtMs) {
        const jsize count = env->GetArrayLength(keys);
        if (count > 0 &&
            env->GetArrayLength(targetLangs) >= count &&
            env->GetArrayLength(strengths) >= count &&
            env->GetArrayLength(scopes) >= count &&
            env->GetArrayLength(softDeltas) >= count &&
            env->GetArrayLength(updatedAtMs) >= count) {
            jint* langs_ptr = env->GetIntArrayElements(targetLangs, nullptr);
            jint* strengths_ptr = env->GetIntArrayElements(strengths, nullptr);
            jint* scopes_ptr = env->GetIntArrayElements(scopes, nullptr);
            jfloat* deltas_ptr = env->GetFloatArrayElements(softDeltas, nullptr);
            jlong* ts_ptr = env->GetLongArrayElements(updatedAtMs, nullptr);

            const jsize canon_len = canonicalDisplays ? env->GetArrayLength(canonicalDisplays) : 0;

            if (langs_ptr && strengths_ptr && scopes_ptr && deltas_ptr && ts_ptr) {
                entries.reserve(static_cast<size_t>(count));
                for (jsize i = 0; i < count; ++i) {
                    jstring jkey = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
                    if (env->ExceptionCheck()) break;
                    if (!jkey) continue;
                    std::string key = jstringToUtf8(env, jkey);
                    env->DeleteLocalRef(jkey);
                    if (key.empty()) continue;

                    DynamicRuleEntry entry;
                    entry.key = std::move(key);
                    entry.target_lang = (langs_ptr[i] == static_cast<jint>(SpanLang::RO))
                        ? SpanLang::RO
                        : (langs_ptr[i] == static_cast<jint>(SpanLang::SYM) ? SpanLang::SYM : SpanLang::EN);
                    entry.strength = (strengths_ptr[i] == static_cast<jint>(RuleStrength::SOFT))
                        ? RuleStrength::SOFT
                        : RuleStrength::HARD;
                    if (scopes_ptr[i] == static_cast<jint>(RuleMatchScope::EXACT_ONLY)) {
                        entry.match_scope = RuleMatchScope::EXACT_ONLY;
                    } else if (scopes_ptr[i] == static_cast<jint>(RuleMatchScope::ANY_SUBSTRING)) {
                        entry.match_scope = RuleMatchScope::ANY_SUBSTRING;
                    } else {
                        entry.match_scope = RuleMatchScope::SEGMENT_BOUNDARY;
                    }
                    entry.soft_delta = std::isfinite(deltas_ptr[i]) ? static_cast<float>(deltas_ptr[i]) : 0.0f;
                    entry.updated_at_ms = static_cast<int64_t>(ts_ptr[i]);

                    if (canonicalDisplays && i < canon_len) {
                        jstring jcanon = static_cast<jstring>(env->GetObjectArrayElement(canonicalDisplays, i));
                        if (env->ExceptionCheck()) break;
                        if (jcanon) {
                            entry.canonical_display = jstringToUtf8(env, jcanon);
                            env->DeleteLocalRef(jcanon);
                        }
                    }
                    entries.push_back(std::move(entry));
                }
            }

            if (langs_ptr) env->ReleaseIntArrayElements(targetLangs, langs_ptr, JNI_ABORT);
            if (strengths_ptr) env->ReleaseIntArrayElements(strengths, strengths_ptr, JNI_ABORT);
            if (scopes_ptr) env->ReleaseIntArrayElements(scopes, scopes_ptr, JNI_ABORT);
            if (deltas_ptr) env->ReleaseFloatArrayElements(softDeltas, deltas_ptr, JNI_ABORT);
            if (ts_ptr) env->ReleaseLongArrayElements(updatedAtMs, ts_ptr, JNI_ABORT);
        }
    }

    // Engine uses RCU snapshot swap internally; no need to hold seg_mutex here.
    holder->engine->setDynamicRules(entries);
}

JNIEXPORT jintArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeSegment(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jstring leftCtx,
    jstring rawAscii,
    jint prevTailStart,
    jint prevTailLang,
    jfloat stickyBonus,
    jboolean computeTop2
) {
    if (handle == 0L || !rawAscii) return nullptr;
    auto* holder = reinterpret_cast<JniBoundaryHolder*>(handle);
    if (!holder->engine) return nullptr;

    const std::string ctx = jstringToUtf8(env, leftCtx);
    const std::string raw = jstringToUtf8(env, rawAscii);

    SegmentOptions opts;
    opts.prev_tail_start = static_cast<int32_t>(prevTailStart);
    opts.prev_tail_lang = (prevTailLang == static_cast<jint>(SpanLang::EN))
        ? SpanLang::EN
        : (prevTailLang == static_cast<jint>(SpanLang::SYM) ? SpanLang::SYM : SpanLang::RO);
    opts.sticky_bonus = std::isfinite(stickyBonus) ? static_cast<float>(stickyBonus) : 0.0f;
    opts.compute_top2 = (computeTop2 == JNI_TRUE);

    std::lock_guard<std::mutex> lock(holder->seg_mutex);
    const bool ok = holder->engine->segment(
        ctx,
        raw,
        opts,
        holder->arena,
        holder->result,
        false
    );
    if (!ok || !holder->result.ok) {
        jint fail_header[6] = {0, 0, 0, 0, 0, 0};
        jintArray arr = env->NewIntArray(6);
        if (env->ExceptionCheck() || !arr) return nullptr;
        env->SetIntArrayRegion(arr, 0, 6, fail_header);
        return arr;
    }

    const int32_t n1 = static_cast<int32_t>(holder->result.top1_spans.size());
    const int32_t n2 = holder->result.has_top2 ? static_cast<int32_t>(holder->result.top2_spans.size()) : 0;
    const jsize total_ints = static_cast<jsize>(6 + (n1 + n2) * 5);
    std::vector<jint> packed;
    packed.reserve(static_cast<size_t>(total_ints));
    packed.push_back(1);
    packed.push_back(n1);
    packed.push_back(n2);
    packed.push_back(floatToBits(holder->result.calibrated_margin));
    packed.push_back(floatToBits(holder->result.top1_score));
    packed.push_back(floatToBits(holder->result.has_top2 ? holder->result.top2_score : 0.0f));

    for (const SpanResult& s : holder->result.top1_spans) {
        packed.push_back(s.start);
        packed.push_back(s.end);
        packed.push_back(static_cast<jint>(s.lang));
        packed.push_back(s.locked_by_hard_rule ? 1 : 0);
        packed.push_back(s.matched_rule_index);
    }
    if (holder->result.has_top2) {
        for (const SpanResult& s : holder->result.top2_spans) {
            packed.push_back(s.start);
            packed.push_back(s.end);
            packed.push_back(static_cast<jint>(s.lang));
            packed.push_back(s.locked_by_hard_rule ? 1 : 0);
            packed.push_back(s.matched_rule_index);
        }
    }

    jintArray out = env->NewIntArray(total_ints);
    if (env->ExceptionCheck() || !out) return nullptr;
    env->SetIntArrayRegion(out, 0, total_ints, packed.data());
    return out;
}

JNIEXPORT jstring JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeCanonicalForEnWord(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jstring lowerWord
) {
    if (handle == 0L || !lowerWord) return nullptr;
    auto* holder = reinterpret_cast<JniBoundaryHolder*>(handle);
    if (!holder->engine) return nullptr;

    const std::string word = jstringToUtf8(env, lowerWord);
    const std::string_view canon = holder->engine->canonicalForEnWord(word);
    if (canon.empty()) return nullptr;
    std::string out(canon);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jfloatArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_romaji_1english_1boundary_RomajiEnglishBoundaryNative_nativeGetThresholds(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle
) {
    if (handle == 0L) return nullptr;
    auto* holder = reinterpret_cast<JniBoundaryHolder*>(handle);
    if (!holder->engine) return nullptr;

    jfloat values[3] = {
        holder->engine->temperature(),
        holder->engine->hysteresisMargin(),
        holder->engine->smartSpaceMargin(),
    };
    jfloatArray out = env->NewFloatArray(3);
    if (env->ExceptionCheck() || !out) return nullptr;
    env->SetFloatArrayRegion(out, 0, 3, values);
    return out;
}

}  // extern "C"
