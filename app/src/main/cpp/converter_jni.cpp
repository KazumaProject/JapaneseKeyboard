#include "bundle_native.h"
#include "converter_native.h"
#include "louds_native.h"
#include "pos_class_table.h"
#include "session_native.h"
#include "system_ngram_native.h"
#include "zero_query_category.h"

#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
#if defined(__ANDROID__)
#include <dlfcn.h>
#include <malloc.h>
#endif

namespace {

using namespace converter_native;

jclass g_object_cls = nullptr;
jclass g_string_cls = nullptr;
jclass g_int_arr_cls = nullptr;

struct JniResidentSession {
    NativeNgramRuleSet rules;
    std::unique_ptr<NativeConversionSession> session;
    SessionSolveUtf16Result result_scratch;
    SessionSolveRichResult rich_scratch;
    int64_t last_search_ns = 0;
    int64_t last_fwd_ns = 0;
};

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    if (jclass local_obj = env->FindClass("java/lang/Object")) {
        g_object_cls = static_cast<jclass>(env->NewGlobalRef(local_obj));
        env->DeleteLocalRef(local_obj);
    }
    if (jclass local_str = env->FindClass("java/lang/String")) {
        g_string_cls = static_cast<jclass>(env->NewGlobalRef(local_str));
        env->DeleteLocalRef(local_str);
    }
    if (jclass local_int_arr = env->FindClass("[I")) {
        g_int_arr_cls = static_cast<jclass>(env->NewGlobalRef(local_int_arr));
        env->DeleteLocalRef(local_int_arr);
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_zeroquery_NativeZeroQuery_nativeLookup(
    JNIEnv* env, jobject, jstring key, jstring previous, jint category_hint, jint right_id,
    jboolean include_particles) {
    // Never truncate a key: a partial word can match an unrelated category.
    constexpr jsize kMaxUnits = 64;
    if (!key || !g_string_cls) return nullptr;
    const jsize length = env->GetStringLength(key);
    const jsize prior_length = previous ? env->GetStringLength(previous) : 0;
    if (length == 0 || length > kMaxUnits || prior_length > kMaxUnits) return nullptr;

    jchar buffer[kMaxUnits];
    char16_t current[kMaxUnits], prior[kMaxUnits];
    env->GetStringRegion(key, 0, length, buffer);
    if (env->ExceptionCheck()) return nullptr;
    std::copy_n(buffer, length, current);
    if (prior_length) {
        env->GetStringRegion(previous, 0, prior_length, buffer);
        if (env->ExceptionCheck()) return nullptr;
        std::copy_n(buffer, prior_length, prior);
    }
    const auto result = zero_query::lookup(
        {current, static_cast<size_t>(length)}, {prior, static_cast<size_t>(prior_length)},
        category_hint, right_id, include_particles == JNI_TRUE);
    if (!result.count) return nullptr;

    jobjectArray out = env->NewObjectArray(static_cast<jsize>(result.count), g_string_cls, nullptr);
    if (!out) return nullptr;
    for (size_t i = 0; i < result.count; ++i) {
        const auto value = result.values[i];
        if (value.size() > kMaxUnits) return nullptr;
        std::copy(value.begin(), value.end(), buffer);
        jstring text = env->NewString(buffer, static_cast<jsize>(value.size()));
        if (!text) return nullptr;
        env->SetObjectArrayElement(out, static_cast<jsize>(i), text);
        env->DeleteLocalRef(text);
        if (env->ExceptionCheck()) return nullptr;
    }
    return out;
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateCompactConnectionMatrix(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray j_data,
    jint matrix_size,
    jint chunk_bits_size,
    jshortArray j_default_costs,
    jintArray j_chunk_bits_offsets,
    jintArray j_compact_bits_offsets,
    jintArray j_values_offsets,
    jintArray j_chunk_rank_starts,
    jintArray j_compact_rank_starts,
    jintArray j_rank_prefixes
) {
    if (!j_data || !j_default_costs || !j_chunk_bits_offsets || !j_compact_bits_offsets ||
        !j_values_offsets || !j_chunk_rank_starts || !j_compact_rank_starts || !j_rank_prefixes) {
        return 0L;
    }
    const jsize data_len = env->GetArrayLength(j_data);
    const jsize rank_len = env->GetArrayLength(j_rank_prefixes);
    jbyte* data = env->GetByteArrayElements(j_data, nullptr);
    jshort* def_costs = env->GetShortArrayElements(j_default_costs, nullptr);
    jint* chunk_off = env->GetIntArrayElements(j_chunk_bits_offsets, nullptr);
    jint* compact_off = env->GetIntArrayElements(j_compact_bits_offsets, nullptr);
    jint* val_off = env->GetIntArrayElements(j_values_offsets, nullptr);
    jint* chunk_rank = env->GetIntArrayElements(j_chunk_rank_starts, nullptr);
    jint* compact_rank = env->GetIntArrayElements(j_compact_rank_starts, nullptr);
    jint* rank_pref = env->GetIntArrayElements(j_rank_prefixes, nullptr);

    auto* mat = new NativeConnectionMatrix();
    bool ok = mat->loadCompact(
        reinterpret_cast<const uint8_t*>(data),
        static_cast<size_t>(data_len),
        static_cast<int32_t>(matrix_size),
        static_cast<int32_t>(chunk_bits_size),
        reinterpret_cast<const int16_t*>(def_costs),
        reinterpret_cast<const int32_t*>(chunk_off),
        reinterpret_cast<const int32_t*>(compact_off),
        reinterpret_cast<const int32_t*>(val_off),
        reinterpret_cast<const int32_t*>(chunk_rank),
        reinterpret_cast<const int32_t*>(compact_rank),
        reinterpret_cast<const int32_t*>(rank_pref),
        static_cast<size_t>(rank_len)
    );

    env->ReleaseByteArrayElements(j_data, data, JNI_ABORT);
    env->ReleaseShortArrayElements(j_default_costs, def_costs, JNI_ABORT);
    env->ReleaseIntArrayElements(j_chunk_bits_offsets, chunk_off, JNI_ABORT);
    env->ReleaseIntArrayElements(j_compact_bits_offsets, compact_off, JNI_ABORT);
    env->ReleaseIntArrayElements(j_values_offsets, val_off, JNI_ABORT);
    env->ReleaseIntArrayElements(j_chunk_rank_starts, chunk_rank, JNI_ABORT);
    env->ReleaseIntArrayElements(j_compact_rank_starts, compact_rank, JNI_ABORT);
    env->ReleaseIntArrayElements(j_rank_prefixes, rank_pref, JNI_ABORT);

    if (!ok) {
        delete mat;
        return 0L;
    }
    return reinterpret_cast<jlong>(mat);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateDenseConnectionMatrix(
    JNIEnv* env,
    jobject /* thiz */,
    jshortArray j_costs,
    jint matrix_size
) {
    if (!j_costs || matrix_size <= 0) return 0L;
    const uint64_t required = static_cast<uint64_t>(matrix_size) * static_cast<uint64_t>(matrix_size);
    if (required > static_cast<uint64_t>(SIZE_MAX) ||
        static_cast<uint64_t>(env->GetArrayLength(j_costs)) < required) {
        return 0L;
    }
    jshort* costs = env->GetShortArrayElements(j_costs, nullptr);
    if (!costs) return 0L;
    auto* mat = new NativeConnectionMatrix();
    bool ok = mat->loadDense(reinterpret_cast<const int16_t*>(costs), static_cast<int32_t>(matrix_size));
    env->ReleaseShortArrayElements(j_costs, costs, JNI_ABORT);
    if (!ok) {
        delete mat;
        return 0L;
    }
    return reinterpret_cast<jlong>(mat);
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeConnectionCost(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint rid,
    jint lid
) {
    auto* mat = reinterpret_cast<const NativeConnectionMatrix*>(handle);
    if (!mat) return 0;
    return static_cast<jint>(mat->cost(static_cast<int32_t>(rid), static_cast<int32_t>(lid)));
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseConnectionMatrix(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeConnectionMatrix*>(handle);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateLexicalScorer(
    JNIEnv* env,
    jobject /* thiz */,
    jint vocab_size,
    jint dim,
    jintArray j_exact_keys,
    jbyteArray j_exact_vals,
    jfloat max_ppmi,
    jbyteArray j_u_quant,
    jfloatArray j_u_scale,
    jbyteArray j_v_quant,
    jfloatArray j_v_scale,
    jfloat neutral_bias,
    jfloat cost_scale,
    jint max_bonus_cost,
    jint max_penalty_cost,
    jfloat svd_fallback_weight,
    jfloat svd_min_score
) {
    if (!j_u_quant || !j_u_scale || !j_v_quant || !j_v_scale) return 0L;
    const jsize exact_len = j_exact_keys ? env->GetArrayLength(j_exact_keys) : 0;
    jint* exact_keys = j_exact_keys ? env->GetIntArrayElements(j_exact_keys, nullptr) : nullptr;
    jbyte* exact_vals = j_exact_vals ? env->GetByteArrayElements(j_exact_vals, nullptr) : nullptr;
    jbyte* u_quant = env->GetByteArrayElements(j_u_quant, nullptr);
    jfloat* u_scale = env->GetFloatArrayElements(j_u_scale, nullptr);
    jbyte* v_quant = env->GetByteArrayElements(j_v_quant, nullptr);
    jfloat* v_scale = env->GetFloatArrayElements(j_v_scale, nullptr);

    auto* scorer = new NativeLexicalScorer();
    bool ok = scorer->load(
        static_cast<int32_t>(vocab_size),
        static_cast<int32_t>(dim),
        reinterpret_cast<const int32_t*>(exact_keys),
        reinterpret_cast<const uint8_t*>(exact_vals),
        static_cast<size_t>(exact_len),
        static_cast<float>(max_ppmi),
        reinterpret_cast<const int8_t*>(u_quant),
        reinterpret_cast<const float*>(u_scale),
        reinterpret_cast<const int8_t*>(v_quant),
        reinterpret_cast<const float*>(v_scale),
        static_cast<float>(neutral_bias),
        static_cast<float>(cost_scale),
        static_cast<int32_t>(max_bonus_cost),
        static_cast<int32_t>(max_penalty_cost),
        static_cast<float>(svd_fallback_weight),
        static_cast<float>(svd_min_score)
    );

    if (exact_keys) env->ReleaseIntArrayElements(j_exact_keys, exact_keys, JNI_ABORT);
    if (exact_vals) env->ReleaseByteArrayElements(j_exact_vals, exact_vals, JNI_ABORT);
    env->ReleaseByteArrayElements(j_u_quant, u_quant, JNI_ABORT);
    env->ReleaseFloatArrayElements(j_u_scale, u_scale, JNI_ABORT);
    env->ReleaseByteArrayElements(j_v_quant, v_quant, JNI_ABORT);
    env->ReleaseFloatArrayElements(j_v_scale, v_scale, JNI_ABORT);

    if (!ok) {
        delete scorer;
        return 0L;
    }
    return reinterpret_cast<jlong>(scorer);
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeLexicalEdgeCost(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint prev_lex_id,
    jint curr_lex_id
) {
    auto* scorer = reinterpret_cast<const NativeLexicalScorer*>(handle);
    if (!scorer) return 0;
    return static_cast<jint>(scorer->edgeCost(static_cast<int32_t>(prev_lex_id), static_cast<int32_t>(curr_lex_id)));
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseLexicalScorer(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeLexicalScorer*>(handle);
}

/**
 * Packed int[] return format:
 *   header[0] = num_nodes
 *   header[1] = num_positions (length + 2)
 *   header[2] = surviving_nodes_len
 *   header[3] = num_paths
 *   header[4] = path_nodes_len
 *   header[5] = forward_dp_us
 *   header[6] = backward_astar_us
 *   header[7] = queue_elements
 *   header[8] = state_rejections
 * Followed by:
 *   node_f[num_nodes]
 *   node_prev[num_nodes]
 *   node_last_lex[num_nodes]
 *   surviving_pos_offsets[num_positions + 1]
 *   surviving_node_ids[surviving_nodes_len]
 *   path_offsets[num_paths + 1]
 *   path_costs[num_paths]
 *   path_flags[num_paths]
 *   path_node_ids[path_nodes_len]
 */
JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateMozcSegmenter(
    JNIEnv* env,
    jobject /* thiz */,
    jint l_num_elements,
    jintArray j_l_table,
    jintArray j_r_table,
    jbyteArray j_bit_array,
    jintArray j_boundary_data
) {
    if (!j_l_table || !j_r_table || !j_bit_array || !j_boundary_data) return 0L;
    const jsize l_len = env->GetArrayLength(j_l_table);
    const jsize r_len = env->GetArrayLength(j_r_table);
    const jsize bit_len = env->GetArrayLength(j_bit_array);
    const jsize bnd_len = env->GetArrayLength(j_boundary_data);
    jint* l_table = env->GetIntArrayElements(j_l_table, nullptr);
    jint* r_table = env->GetIntArrayElements(j_r_table, nullptr);
    jbyte* bit_arr = env->GetByteArrayElements(j_bit_array, nullptr);
    jint* bnd_data = env->GetIntArrayElements(j_boundary_data, nullptr);

    auto* seg = new NativeMozcSegmenter();
    const bool ok = seg->load(
        static_cast<int32_t>(l_num_elements),
        reinterpret_cast<const int32_t*>(l_table), static_cast<size_t>(l_len),
        reinterpret_cast<const int32_t*>(r_table), static_cast<size_t>(r_len),
        reinterpret_cast<const uint8_t*>(bit_arr), static_cast<size_t>(bit_len),
        reinterpret_cast<const int32_t*>(bnd_data), static_cast<size_t>(bnd_len)
    );

    env->ReleaseIntArrayElements(j_l_table, l_table, JNI_ABORT);
    env->ReleaseIntArrayElements(j_r_table, r_table, JNI_ABORT);
    env->ReleaseByteArrayElements(j_bit_array, bit_arr, JNI_ABORT);
    env->ReleaseIntArrayElements(j_boundary_data, bnd_data, JNI_ABORT);
    if (!ok) {
        delete seg;
        return 0L;
    }
    return reinterpret_cast<jlong>(seg);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseMozcSegmenter(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeMozcSegmenter*>(handle);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreatePosClassTable(
    JNIEnv* env,
    jobject /* thiz */,
    jlongArray j_flags,
    jshortArray j_baseline_in_cost
) {
    if (!j_flags || !j_baseline_in_cost) return 0L;
    const jsize flags_len = env->GetArrayLength(j_flags);
    const jsize base_len = env->GetArrayLength(j_baseline_in_cost);
    if (flags_len <= 0 || flags_len != base_len) return 0L;

    jlong* flags_ptr = env->GetLongArrayElements(j_flags, nullptr);
    jshort* base_ptr = env->GetShortArrayElements(j_baseline_in_cost, nullptr);
    if (!flags_ptr || !base_ptr) {
        if (flags_ptr) env->ReleaseLongArrayElements(j_flags, flags_ptr, JNI_ABORT);
        if (base_ptr) env->ReleaseShortArrayElements(j_baseline_in_cost, base_ptr, JNI_ABORT);
        return 0L;
    }

    auto* table = new NativePosClassTable();
    const bool ok = table->load(
        reinterpret_cast<const uint64_t*>(flags_ptr),
        static_cast<size_t>(flags_len),
        reinterpret_cast<const int16_t*>(base_ptr),
        static_cast<size_t>(base_len)
    );

    env->ReleaseLongArrayElements(j_flags, flags_ptr, JNI_ABORT);
    env->ReleaseShortArrayElements(j_baseline_in_cost, base_ptr, JNI_ABORT);
    if (!ok) {
        delete table;
        return 0L;
    }
    return reinterpret_cast<jlong>(table);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleasePosClassTable(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativePosClassTable*>(handle);
}

JNIEXPORT jintArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSolveViterbiAStar(
    JNIEnv* env,
    jobject /* thiz */,
    jlong conn_handle,
    jlong lex_handle,
    jlong mozc_segmenter_handle,
    jintArray j_params,
    jintArray j_pos_offsets,
    jshortArray j_node_l,
    jshortArray j_node_r,
    jintArray j_node_adj_score,
    jintArray j_node_f_in,
    jintArray j_node_prev_in,
    jintArray j_node_spos,
    jshortArray j_node_len,
    jintArray j_node_flags,
    jintArray j_node_lex_id,
    jintArray j_node_last_lex_in,
    jintArray j_node_word_class,
    jintArray j_node_tie_rank,
    jcharArray j_tango_utf16,
    jintArray j_tango_offsets,
    jintArray j_tango_lens,
    jintArray j_ngram_rules_flat,
    jlong pos_class_table_handle,
    jcharArray j_input_utf16,
    jintArray j_node_raw_score,
    jintArray j_node_corr_mask
) {
    auto* conn = reinterpret_cast<const NativeConnectionMatrix*>(conn_handle);
    if (!conn || !j_params || !j_pos_offsets || !j_node_l) return nullptr;

    auto* lex = reinterpret_cast<const NativeLexicalScorer*>(lex_handle);
    auto* mozc_seg = reinterpret_cast<const NativeMozcSegmenter*>(mozc_segmenter_handle);
    auto* pos_table = reinterpret_cast<const NativePosClassTable*>(pos_class_table_handle);

    const jsize params_len = env->GetArrayLength(j_params);
    jint params[15] = {0};
    const jsize copy_params = (params_len < 15) ? params_len : 15;
    env->GetIntArrayRegion(j_params, 0, copy_params, params);

    const jsize num_nodes = env->GetArrayLength(j_node_l);
    jint* pos_offsets = env->GetIntArrayElements(j_pos_offsets, nullptr);
    jshort* node_l = env->GetShortArrayElements(j_node_l, nullptr);
    jshort* node_r = env->GetShortArrayElements(j_node_r, nullptr);
    jint* node_adj = env->GetIntArrayElements(j_node_adj_score, nullptr);
    jint* node_f_in = env->GetIntArrayElements(j_node_f_in, nullptr);
    jint* node_prev_in = env->GetIntArrayElements(j_node_prev_in, nullptr);
    jint* node_spos = env->GetIntArrayElements(j_node_spos, nullptr);
    jshort* node_len = env->GetShortArrayElements(j_node_len, nullptr);
    jint* node_flags = env->GetIntArrayElements(j_node_flags, nullptr);
    jint* node_lex_id = env->GetIntArrayElements(j_node_lex_id, nullptr);
    jint* node_last_lex_in = env->GetIntArrayElements(j_node_last_lex_in, nullptr);
    jint* node_word_class = env->GetIntArrayElements(j_node_word_class, nullptr);
    jint* node_tie_rank = env->GetIntArrayElements(j_node_tie_rank, nullptr);
    jchar* tango_utf16 = env->GetCharArrayElements(j_tango_utf16, nullptr);
    jint* tango_offsets = env->GetIntArrayElements(j_tango_offsets, nullptr);
    jint* tango_lens = env->GetIntArrayElements(j_tango_lens, nullptr);
    jsize input_len = 0;
    jchar* input_utf16 = nullptr;
    if (j_input_utf16) {
        input_len = env->GetArrayLength(j_input_utf16);
        if (input_len > 0) {
            input_utf16 = env->GetCharArrayElements(j_input_utf16, nullptr);
        }
    }
    jint* node_raw_score = j_node_raw_score ? env->GetIntArrayElements(j_node_raw_score, nullptr) : nullptr;
    jint* node_corr_mask = j_node_corr_mask ? env->GetIntArrayElements(j_node_corr_mask, nullptr) : nullptr;

    std::vector<FlatNgramRule> rules;
    if (j_ngram_rules_flat) {
        const jsize flat_len = env->GetArrayLength(j_ngram_rules_flat);
        if (flat_len > 0 && (flat_len % 17) == 0) {
            jint* rptr = env->GetIntArrayElements(j_ngram_rules_flat, nullptr);
            const jsize count = flat_len / 17;
            rules.resize(static_cast<size_t>(count));
            for (jsize r = 0; r < count; ++r) {
                const jint* b = rptr + r * 17;
                FlatNgramRule& dst = rules[static_cast<size_t>(r)];
                dst.order = b[0];
                dst.adjustment = b[1];
                for (int k = 0; k < 5; ++k) {
                    dst.word_class[k] = b[2 + k * 3];
                    dst.left_id[k] = b[3 + k * 3];
                    dst.right_id[k] = b[4 + k * 3];
                }
            }
            env->ReleaseIntArrayElements(j_ngram_rules_flat, rptr, JNI_ABORT);
        }
    }

    LatticeInput in;
    in.length = params[0];
    in.start_position = params[1];
    in.beam_width = params[2];
    in.n = params[3];
    in.search_count = params[4];
    in.min_required_non_pred = params[5];
    in.max_tail_pred_kept = params[6];
    in.max_tail_pred_pops = params[7];
    in.max_tail_pred_beam = params[8];
    in.tail_pred_active = (params[9] != 0);
    in.standalone_may_match = (params[10] != 0);
    in.required_suffix_node_count = params[11];
    in.num_nodes = static_cast<int32_t>(num_nodes);
    in.pos_offsets = reinterpret_cast<const int32_t*>(pos_offsets);
    in.node_l = reinterpret_cast<const int16_t*>(node_l);
    in.node_r = reinterpret_cast<const int16_t*>(node_r);
    in.node_adj_score = reinterpret_cast<const int32_t*>(node_adj);
    in.node_f_in = reinterpret_cast<const int32_t*>(node_f_in);
    in.node_prev_in = reinterpret_cast<const int32_t*>(node_prev_in);
    in.node_spos = reinterpret_cast<const int32_t*>(node_spos);
    in.node_len = reinterpret_cast<const int16_t*>(node_len);
    in.node_flags = reinterpret_cast<const int32_t*>(node_flags);
    in.node_lex_id = reinterpret_cast<const int32_t*>(node_lex_id);
    in.node_last_lex_in = reinterpret_cast<const int32_t*>(node_last_lex_in);
    in.node_word_class = reinterpret_cast<const int32_t*>(node_word_class);
    in.node_tie_rank = reinterpret_cast<const int32_t*>(node_tie_rank);
    in.tango_utf16 = reinterpret_cast<const uint16_t*>(tango_utf16);
    in.tango_offsets = reinterpret_cast<const int32_t*>(tango_offsets);
    in.tango_lens = reinterpret_cast<const int32_t*>(tango_lens);
    in.ngram_rules = rules.empty() ? nullptr : rules.data();
    in.num_ngram_rules = static_cast<int32_t>(rules.size());
    in.conn = conn;
    in.lex = lex;
    in.mozc_segmenter = mozc_seg;
    in.mozc_boundary_mode = (params_len >= 13) ? params[12] : 0;
    in.disable_early_standalone_break = (params_len >= 14) ? (params[13] != 0) : false;
    in.has_left_context = (params_len >= 15) ? (params[14] != 0) : false;
    in.pos_class_table = pos_table;
    in.input_utf16 = reinterpret_cast<const uint16_t*>(input_utf16);
    in.input_len = static_cast<int32_t>(input_len);
    in.node_raw_score = reinterpret_cast<const int32_t*>(node_raw_score);
    in.node_corr_mask = reinterpret_cast<const int32_t*>(node_corr_mask);

    LatticeOutput out;
    const bool ok = solveViterbiAStar(in, out);

    if (node_corr_mask) env->ReleaseIntArrayElements(j_node_corr_mask, node_corr_mask, JNI_ABORT);
    if (node_raw_score) env->ReleaseIntArrayElements(j_node_raw_score, node_raw_score, JNI_ABORT);
    if (input_utf16) env->ReleaseCharArrayElements(j_input_utf16, input_utf16, JNI_ABORT);
    env->ReleaseIntArrayElements(j_pos_offsets, pos_offsets, JNI_ABORT);
    env->ReleaseShortArrayElements(j_node_l, node_l, JNI_ABORT);
    env->ReleaseShortArrayElements(j_node_r, node_r, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_adj_score, node_adj, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_f_in, node_f_in, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_prev_in, node_prev_in, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_spos, node_spos, JNI_ABORT);
    env->ReleaseShortArrayElements(j_node_len, node_len, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_flags, node_flags, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_lex_id, node_lex_id, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_last_lex_in, node_last_lex_in, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_word_class, node_word_class, JNI_ABORT);
    env->ReleaseIntArrayElements(j_node_tie_rank, node_tie_rank, JNI_ABORT);
    env->ReleaseCharArrayElements(j_tango_utf16, tango_utf16, JNI_ABORT);
    env->ReleaseIntArrayElements(j_tango_offsets, tango_offsets, JNI_ABORT);
    env->ReleaseIntArrayElements(j_tango_lens, tango_lens, JNI_ABORT);

    if (!ok) return nullptr;

    const int32_t num_positions = in.length + 2;
    const int32_t surviving_len = static_cast<int32_t>(out.surviving_node_ids.size());
    const int32_t num_paths = static_cast<int32_t>(out.path_costs.size());
    const int32_t path_nodes_len = static_cast<int32_t>(out.path_node_ids.size());
    const int32_t total_ints =
        9 +
        in.num_nodes * 3 +
        (num_positions + 1) +
        surviving_len +
        (num_paths + 1) +
        num_paths * 2 +
        path_nodes_len;

    std::vector<jint> packed(static_cast<size_t>(total_ints));
    int32_t p = 0;
    packed[p++] = in.num_nodes;
    packed[p++] = num_positions;
    packed[p++] = surviving_len;
    packed[p++] = num_paths;
    packed[p++] = path_nodes_len;
    packed[p++] = static_cast<jint>(out.forward_dp_ns / 1000);
    packed[p++] = static_cast<jint>(out.backward_astar_ns / 1000);
    packed[p++] = out.queue_elements;
    packed[p++] = out.state_rejections;

    auto copyVec = [&](const std::vector<int32_t>& v) {
        if (!v.empty()) {
            std::memcpy(packed.data() + p, v.data(), v.size() * sizeof(int32_t));
            p += static_cast<int32_t>(v.size());
        }
    };
    copyVec(out.node_f);
    copyVec(out.node_prev);
    copyVec(out.node_last_lex);
    copyVec(out.surviving_pos_offsets);
    copyVec(out.surviving_node_ids);
    copyVec(out.path_offsets);
    copyVec(out.path_costs);
    copyVec(out.path_flags);
    copyVec(out.path_node_ids);

    jintArray result = env->NewIntArray(static_cast<jsize>(total_ints));
    if (!result) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(total_ints), packed.data());
    return result;
}

namespace {

bool loadBvFromJni(
    JNIEnv* env,
    NativeSuccinctBitVector& dst,
    jlongArray j_words,
    jint bit_len,
    jintArray j_big,
    jbyteArray j_small,
    jint total_ones
) {
    const jsize wlen = j_words ? env->GetArrayLength(j_words) : 0;
    const jsize blen = j_big ? env->GetArrayLength(j_big) : 0;
    const jsize slen = j_small ? env->GetArrayLength(j_small) : 0;
    jlong* words = (wlen > 0) ? env->GetLongArrayElements(j_words, nullptr) : nullptr;
    jint* big = (blen > 0) ? env->GetIntArrayElements(j_big, nullptr) : nullptr;
    jbyte* small = (slen > 0) ? env->GetByteArrayElements(j_small, nullptr) : nullptr;
    const bool ok = dst.load(
        reinterpret_cast<const uint64_t*>(words),
        static_cast<size_t>(wlen),
        static_cast<int32_t>(bit_len),
        reinterpret_cast<const int32_t*>(big),
        static_cast<size_t>(blen),
        reinterpret_cast<const uint8_t*>(small),
        static_cast<size_t>(slen),
        static_cast<int32_t>(total_ones)
    );
    if (words) env->ReleaseLongArrayElements(j_words, words, JNI_ABORT);
    if (big) env->ReleaseIntArrayElements(j_big, big, JNI_ABORT);
    if (small) env->ReleaseByteArrayElements(j_small, small, JNI_ABORT);
    return ok;
}

bool loadPackedIntFromJni(
    JNIEnv* env,
    NativePackedIntArray& dst,
    jintArray j_raw,
    jint size,
    jint minimum,
    jint bit_width,
    jlongArray j_words
) {
    if (j_raw) {
        const jsize len = env->GetArrayLength(j_raw);
        jint* ptr = (len > 0) ? env->GetIntArrayElements(j_raw, nullptr) : nullptr;
        const bool ok = dst.loadRaw(reinterpret_cast<const int32_t*>(ptr), static_cast<size_t>(len));
        if (ptr) env->ReleaseIntArrayElements(j_raw, ptr, JNI_ABORT);
        return ok;
    }
    const jsize wlen = j_words ? env->GetArrayLength(j_words) : 0;
    jlong* words = (wlen > 0) ? env->GetLongArrayElements(j_words, nullptr) : nullptr;
    const bool ok = dst.loadPacked(
        static_cast<int32_t>(size),
        static_cast<int32_t>(minimum),
        static_cast<int32_t>(bit_width),
        reinterpret_cast<const uint64_t*>(words),
        static_cast<size_t>(wlen)
    );
    if (words) env->ReleaseLongArrayElements(j_words, words, JNI_ABORT);
    return ok;
}

bool loadPackedCharFromJni(
    JNIEnv* env,
    NativePackedCharArray& dst,
    jcharArray j_raw,
    jcharArray j_alphabet,
    jint size,
    jint minimum,
    jint bit_width,
    jlongArray j_words
) {
    if (j_raw) {
        const jsize len = env->GetArrayLength(j_raw);
        jchar* ptr = (len > 0) ? env->GetCharArrayElements(j_raw, nullptr) : nullptr;
        const bool ok = dst.loadRaw(reinterpret_cast<const uint16_t*>(ptr), static_cast<size_t>(len));
        if (ptr) env->ReleaseCharArrayElements(j_raw, ptr, JNI_ABORT);
        return ok;
    }
    const jsize alen = j_alphabet ? env->GetArrayLength(j_alphabet) : 0;
    const jsize wlen = j_words ? env->GetArrayLength(j_words) : 0;
    jchar* alpha = (alen > 0) ? env->GetCharArrayElements(j_alphabet, nullptr) : nullptr;
    jlong* words = (wlen > 0) ? env->GetLongArrayElements(j_words, nullptr) : nullptr;
    const bool ok = dst.loadPacked(
        reinterpret_cast<const uint16_t*>(alpha),
        static_cast<size_t>(alen),
        static_cast<int32_t>(size),
        static_cast<int32_t>(minimum),
        static_cast<int32_t>(bit_width),
        reinterpret_cast<const uint64_t*>(words),
        static_cast<size_t>(wlen)
    );
    if (alpha) env->ReleaseCharArrayElements(j_alphabet, alpha, JNI_ABORT);
    if (words) env->ReleaseLongArrayElements(j_words, words, JNI_ABORT);
    return ok;
}

void copyShortSpan(JNIEnv* env, jshortArray j_arr, NativeInt16Span& dst) {
    if (!j_arr) {
        dst.copyFrom(nullptr, 0);
        return;
    }
    const jsize len = env->GetArrayLength(j_arr);
    if (len <= 0) {
        dst.copyFrom(nullptr, 0);
        return;
    }
    jshort* ptr = env->GetShortArrayElements(j_arr, nullptr);
    dst.copyFrom(reinterpret_cast<const int16_t*>(ptr), static_cast<size_t>(len));
    if (ptr) env->ReleaseShortArrayElements(j_arr, ptr, JNI_ABORT);
}

} // namespace

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeOpenMappedSystemDictionary(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint fd,
    jlong offset,
    jlong length
) {
    auto* dict = new NativeSystemDictionary();
    if (!dict->loadFromMappedFd(static_cast<int>(fd), static_cast<int64_t>(offset), static_cast<int64_t>(length), 0)) {
        delete dict;
        return 0L;
    }
    return reinterpret_cast<jlong>(dict);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeOpenMappedSystemDictionaryPath(
    JNIEnv* env,
    jobject /* thiz */,
    jstring j_path
) {
    if (!j_path) return 0L;
    const char* path = env->GetStringUTFChars(j_path, nullptr);
    if (!path) return 0L;
    auto* dict = new NativeSystemDictionary();
    const bool ok = dict->loadFromMappedPath(path, 0);
    env->ReleaseStringUTFChars(j_path, path);
    if (!ok) {
        delete dict;
        return 0L;
    }
    return reinterpret_cast<jlong>(dict);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateSystemDictionary(
    JNIEnv* env,
    jobject /* thiz */,
    jintArray j_meta,
    jlongArray yomi_lbs_words, jintArray yomi_lbs_big, jbyteArray yomi_lbs_small,
    jlongArray yomi_leaf_words, jintArray yomi_leaf_big, jbyteArray yomi_leaf_small,
    jcharArray yomi_labels_raw, jcharArray yomi_labels_alpha, jlongArray yomi_labels_words,
    jintArray yomi_terms_raw, jlongArray yomi_terms_words,
    jlongArray tok_bv_words, jintArray tok_bv_big, jbyteArray tok_bv_small,
    jshortArray tok_pos, jshortArray tok_cost,
    jintArray tok_nids_raw, jlongArray tok_nids_words,
    jshortArray tok_left, jshortArray tok_right,
    jlongArray tango_lbs_words, jintArray tango_lbs_big, jbyteArray tango_lbs_small,
    jcharArray tango_labels_raw, jcharArray tango_labels_alpha, jlongArray tango_labels_words
) {
    if (!j_meta) return 0L;
    const jsize meta_len = env->GetArrayLength(j_meta);
    if (meta_len < 20) return 0L;
    jint m[22] = {};
    m[20] = -1;
    m[21] = 0;
    env->GetIntArrayRegion(j_meta, 0, meta_len >= 22 ? 22 : 20, m);

    auto* dict = new NativeSystemDictionary();
    bool ok = true;
    ok = ok && loadBvFromJni(env, dict->yomi_lbs, yomi_lbs_words, m[0], yomi_lbs_big, yomi_lbs_small, m[1]);
    ok = ok && loadBvFromJni(env, dict->yomi_is_leaf, yomi_leaf_words, m[2], yomi_leaf_big, yomi_leaf_small, m[3]);
    ok = ok && loadPackedCharFromJni(env, dict->yomi_labels, yomi_labels_raw, yomi_labels_alpha, m[4], m[5], m[6], yomi_labels_words);
    if (m[20] >= 0) {
        dict->identity_term_ids = true;
        dict->identity_term_id_count = m[20];
    } else {
        ok = ok && loadPackedIntFromJni(env, dict->yomi_term_ids, yomi_terms_raw, m[7], m[8], m[9], yomi_terms_words);
    }
    dict->sorted_yomi_siblings = (m[21] != 0);
    ok = ok && loadBvFromJni(env, dict->token_bv, tok_bv_words, m[10], tok_bv_big, tok_bv_small, m[11]);
    copyShortSpan(env, tok_pos, dict->token_pos_indices);
    copyShortSpan(env, tok_cost, dict->token_word_costs);
    ok = ok && loadPackedIntFromJni(env, dict->token_node_ids, tok_nids_raw, m[12], m[13], m[14], tok_nids_words);
    ok = ok && (dict->token_pos_indices.size() == dict->token_word_costs.size()) &&
         (dict->token_pos_indices.size() == static_cast<size_t>(dict->token_node_ids.size()));
    copyShortSpan(env, tok_left, dict->token_left_ids);
    copyShortSpan(env, tok_right, dict->token_right_ids);
    ok = ok && loadBvFromJni(env, dict->tango_lbs, tango_lbs_words, m[15], tango_lbs_big, tango_lbs_small, m[16]);
    ok = ok && loadPackedCharFromJni(env, dict->tango_labels, tango_labels_raw, tango_labels_alpha, m[17], m[18], m[19], tango_labels_words);

    if (!ok) {
        delete dict;
        return 0L;
    }
    dict->finalizeIndex();
    return reinterpret_cast<jlong>(dict);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseSystemDictionary(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeSystemDictionary*>(handle);
}

JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSearchSystemGraph(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jintArray j_params,
    jcharArray j_input,
    jbyteArray j_omission_skip,
    jintArray j_typo_offsets,
    jcharArray j_typo_ch,
    jintArray j_typo_packed
) {
    auto* dict = reinterpret_cast<const NativeSystemDictionary*>(handle);
    if (!dict || !j_params || !j_input) return nullptr;
    if (env->GetArrayLength(j_params) < 8) return nullptr;
    const jsize input_len = env->GetArrayLength(j_input);
    // Packed metadata uses 12-bit s_pos / end_index fields; >4,095-char inputs fall back to Kotlin LOUDS.
    if (input_len <= 0 || input_len > 4095) return nullptr;
    if (j_omission_skip && env->GetArrayLength(j_omission_skip) < input_len) return nullptr;
    if (j_typo_offsets && env->GetArrayLength(j_typo_offsets) < input_len + 1) return nullptr;

    jint p[8];
    env->GetIntArrayRegion(j_params, 0, 8, p);

    jchar* input_ptr = env->GetCharArrayElements(j_input, nullptr);
    jbyte* skip_ptr = j_omission_skip ? env->GetByteArrayElements(j_omission_skip, nullptr) : nullptr;
    jint* toff_ptr = j_typo_offsets ? env->GetIntArrayElements(j_typo_offsets, nullptr) : nullptr;
    jchar* tch_ptr = j_typo_ch ? env->GetCharArrayElements(j_typo_ch, nullptr) : nullptr;
    jint* tpk_ptr = j_typo_packed ? env->GetIntArrayElements(j_typo_packed, nullptr) : nullptr;

    bool bounds_ok = (input_ptr != nullptr) &&
        (!j_omission_skip || skip_ptr != nullptr) &&
        (!j_typo_offsets || toff_ptr != nullptr) &&
        (!j_typo_ch || tch_ptr != nullptr) &&
        (!j_typo_packed || tpk_ptr != nullptr);
    if (bounds_ok && toff_ptr != nullptr) {
        const jint total_typo = toff_ptr[input_len];
        if (total_typo < 0 ||
            (total_typo > 0 && (!j_typo_ch || !j_typo_packed ||
                env->GetArrayLength(j_typo_ch) < total_typo ||
                env->GetArrayLength(j_typo_packed) < total_typo))) {
            bounds_ok = false;
        }
    }

    SystemGraphSearchOutput out;
    if (bounds_ok) {
        SystemGraphSearchInput in;
        in.input_utf16 = reinterpret_cast<const uint16_t*>(input_ptr);
        in.input_len = static_cast<int32_t>(input_len);
        in.reusable_prefix_len = p[0];
        in.enable_typo = (p[1] != 0);
        in.enable_omission = (p[2] != 0);
        in.allow_single_char_grammar = (p[3] != 0);
        in.typo_offset_score = p[4];
        in.omission_offset_score = p[5];
        in.max_typo_results = p[6];
        in.max_typo_len = p[7];
        in.omission_skip_flags = reinterpret_cast<const uint8_t*>(skip_ptr);
        in.typo_cand_offsets = reinterpret_cast<const int32_t*>(toff_ptr);
        in.typo_cand_ch = reinterpret_cast<const uint16_t*>(tch_ptr);
        in.typo_cand_packed = reinterpret_cast<const int32_t*>(tpk_ptr);
        dict->searchSystemGraph(in, out);
    }

    if (input_ptr) env->ReleaseCharArrayElements(j_input, input_ptr, JNI_ABORT);
    if (skip_ptr) env->ReleaseByteArrayElements(j_omission_skip, skip_ptr, JNI_ABORT);
    if (toff_ptr) env->ReleaseIntArrayElements(j_typo_offsets, toff_ptr, JNI_ABORT);
    if (tch_ptr) env->ReleaseCharArrayElements(j_typo_ch, tch_ptr, JNI_ABORT);
    if (tpk_ptr) env->ReleaseIntArrayElements(j_typo_packed, tpk_ptr, JNI_ABORT);
    if (!bounds_ok) return nullptr;

    const int32_t num_nodes = static_cast<int32_t>(out.nodes.size());
    const int32_t meta_len = 2 + static_cast<int32_t>(input_len) + num_nodes * 7;
    std::vector<jint> meta(static_cast<size_t>(meta_len));
    int32_t c = 0;
    meta[c++] = static_cast<jint>(input_len);
    meta[c++] = num_nodes;
    for (int32_t i = 0; i < input_len; ++i) {
        meta[c++] = static_cast<jint>(out.found_at_start[static_cast<size_t>(i)]);
    }
    for (int32_t i = 0; i < num_nodes; ++i) {
        const SystemGraphNodeRecord& rec = out.nodes[static_cast<size_t>(i)];
        meta[c++] = (rec.kind << 24) | ((rec.s_pos & 0xFFF) << 12) | (rec.end_index & 0xFFF);
        meta[c++] = (static_cast<int32_t>(rec.left_id) << 16) | (static_cast<int32_t>(rec.right_id) & 0xFFFF);
        meta[c++] = rec.cost;
        meta[c++] = rec.tango_off;
        meta[c++] = rec.tango_len;
        meta[c++] = rec.yomi_off;
        meta[c++] = rec.yomi_len;
    }

    jclass obj_cls = g_object_cls ? g_object_cls : env->FindClass("java/lang/Object");
    if (!obj_cls || env->ExceptionCheck()) {
        if (!g_object_cls && obj_cls) env->DeleteLocalRef(obj_cls);
        return nullptr;
    }
    jintArray j_meta = env->NewIntArray(static_cast<jsize>(meta_len));
    if (!j_meta || env->ExceptionCheck()) {
        if (j_meta) env->DeleteLocalRef(j_meta);
        if (!g_object_cls) env->DeleteLocalRef(obj_cls);
        return nullptr;
    }
    jcharArray j_utf16 = env->NewCharArray(static_cast<jsize>(out.utf16_buf.size()));
    if (!j_utf16 || env->ExceptionCheck()) {
        if (j_utf16) env->DeleteLocalRef(j_utf16);
        env->DeleteLocalRef(j_meta);
        if (!g_object_cls) env->DeleteLocalRef(obj_cls);
        return nullptr;
    }

    env->SetIntArrayRegion(j_meta, 0, static_cast<jsize>(meta_len), meta.data());
    if (!out.utf16_buf.empty()) {
        env->SetCharArrayRegion(
            j_utf16,
            0,
            static_cast<jsize>(out.utf16_buf.size()),
            reinterpret_cast<const jchar*>(out.utf16_buf.data())
        );
    }

    jobjectArray ret = env->NewObjectArray(2, obj_cls, nullptr);
    if (!ret || env->ExceptionCheck()) {
        if (ret) env->DeleteLocalRef(ret);
        env->DeleteLocalRef(j_meta);
        env->DeleteLocalRef(j_utf16);
        if (!g_object_cls) env->DeleteLocalRef(obj_cls);
        return nullptr;
    }
    env->SetObjectArrayElement(ret, 0, j_meta);
    env->SetObjectArrayElement(ret, 1, j_utf16);
    env->DeleteLocalRef(j_meta);
    env->DeleteLocalRef(j_utf16);
    if (!g_object_cls) env->DeleteLocalRef(obj_cls);
    return ret;
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateLexicalVocab(
    JNIEnv* env,
    jobject /* thiz */,
    jlongArray j_hashes,
    jshortArray j_ids
) {
    if (!j_hashes || !j_ids) return 0L;
    const jsize n = env->GetArrayLength(j_hashes);
    if (n <= 0 || env->GetArrayLength(j_ids) != n) return 0L;
    jlong* hashes = env->GetLongArrayElements(j_hashes, nullptr);
    jshort* ids = env->GetShortArrayElements(j_ids, nullptr);
    auto* vocab = new NativeLexicalVocab();
    const bool ok = vocab->loadFromTables(
        reinterpret_cast<const uint64_t*>(hashes),
        reinterpret_cast<const int16_t*>(ids),
        static_cast<size_t>(n)
    );
    env->ReleaseLongArrayElements(j_hashes, hashes, JNI_ABORT);
    env->ReleaseShortArrayElements(j_ids, ids, JNI_ABORT);
    if (!ok) {
        delete vocab;
        return 0L;
    }
    return reinterpret_cast<jlong>(vocab);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseLexicalVocab(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeLexicalVocab*>(handle);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateConversionSession(
    JNIEnv* env,
    jobject /* thiz */,
    jlong dict_handle,
    jlong conn_handle,
    jlong lex_handle,
    jlong vocab_handle,
    jlong mozc_segmenter_handle,
    jint mozc_boundary_mode,
    jint beam_width,
    jboolean enable_omission,
    jint omission_offset_score,
    jboolean keep_all_nodes,
    jboolean use_custom_ngram_rules,
    jintArray j_ngram_rules_flat,
    jlongArray j_ngram_word_hashes,
    jintArray j_ngram_word_classes,
    jlong pos_class_table_handle
) {
    auto* dict = reinterpret_cast<const NativeSystemDictionary*>(dict_handle);
    auto* conn = reinterpret_cast<const NativeConnectionMatrix*>(conn_handle);
    if (!dict || !conn) return 0L;
    auto* lex = reinterpret_cast<const NativeLexicalScorer*>(lex_handle);
    auto* vocab = reinterpret_cast<const NativeLexicalVocab*>(vocab_handle);
    auto* mozc = reinterpret_cast<const NativeMozcSegmenter*>(mozc_segmenter_handle);
    auto* pos_table = reinterpret_cast<const NativePosClassTable*>(pos_class_table_handle);

    auto* wrapper = new JniResidentSession();
    if (use_custom_ngram_rules == JNI_TRUE) {
        bool ok = true;
        jint* flat = nullptr;
        jlong* hashes = nullptr;
        jint* classes = nullptr;
        int32_t rule_count = 0;
        int32_t word_count = 0;
        if (j_ngram_rules_flat) {
            const jsize flen = env->GetArrayLength(j_ngram_rules_flat);
            if (flen >= 17) {
                rule_count = static_cast<int32_t>(flen / 17);
                flat = env->GetIntArrayElements(j_ngram_rules_flat, nullptr);
                if (!flat) ok = false;
            }
        }
        if (ok && j_ngram_word_hashes && j_ngram_word_classes) {
            const jsize hlen = env->GetArrayLength(j_ngram_word_hashes);
            const jsize clen = env->GetArrayLength(j_ngram_word_classes);
            word_count = static_cast<int32_t>(std::min(hlen, clen));
            if (word_count > 0) {
                hashes = env->GetLongArrayElements(j_ngram_word_hashes, nullptr);
                if (!hashes) ok = false;
                if (ok) {
                    classes = env->GetIntArrayElements(j_ngram_word_classes, nullptr);
                    if (!classes) ok = false;
                }
            }
        }
        if (ok) {
            wrapper->rules.setRulesWithWords(
                reinterpret_cast<const int32_t*>(flat),
                rule_count,
                reinterpret_cast<const uint64_t*>(hashes),
                reinterpret_cast<const int32_t*>(classes),
                word_count
            );
        }
        if (classes) env->ReleaseIntArrayElements(j_ngram_word_classes, classes, JNI_ABORT);
        if (hashes) env->ReleaseLongArrayElements(j_ngram_word_hashes, hashes, JNI_ABORT);
        if (flat) env->ReleaseIntArrayElements(j_ngram_rules_flat, flat, JNI_ABORT);
        if (!ok) {
            delete wrapper;
            return 0L;
        }
    } else {
        wrapper->rules.initDefaultSumireRules();
    }
    wrapper->session = std::make_unique<NativeConversionSession>(
        dict, conn, lex, vocab, &wrapper->rules
    );
    if (mozc != nullptr) {
        wrapper->session->setMozcSegmenter(mozc, static_cast<int32_t>(mozc_boundary_mode));
    }
    if (pos_table != nullptr) {
        wrapper->session->setPosClassTable(pos_table);
    }
    wrapper->session->setBeamWidth(static_cast<int32_t>(beam_width));
    wrapper->session->setEnableOmission(enable_omission == JNI_TRUE);
    wrapper->session->setOmissionOffsetScore(static_cast<int32_t>(omission_offset_score));
    wrapper->session->setKeepAllNodes(keep_all_nodes == JNI_TRUE);
    return reinterpret_cast<jlong>(wrapper);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSetCancelRevision(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jlong revision
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (wrapper && wrapper->session) {
        wrapper->session->setCancelRevision(static_cast<uint64_t>(revision));
    }
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSyncInput(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jcharArray j_input_utf16
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session || !j_input_utf16) return -1;
    const jsize len = env->GetArrayLength(j_input_utf16);
    std::vector<uint16_t> input_u16(static_cast<size_t>(len));
    if (len > 0) {
        env->GetCharArrayRegion(j_input_utf16, 0, len, reinterpret_cast<jchar*>(input_u16.data()));
    }
    int64_t s_ns = 0, f_ns = 0;
    wrapper->session->setInput(input_u16.data(), static_cast<int32_t>(len), &s_ns, &f_ns);
    wrapper->last_search_ns = s_ns;
    wrapper->last_fwd_ns = f_ns;
    return static_cast<jint>(wrapper->session->inputLength());
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSyncInputWithFlickTypo(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jcharArray j_input_utf16,
    jboolean j_enable_typo,
    jint j_typo_offset_score,
    jintArray j_typo_offsets,
    jcharArray j_typo_ch,
    jintArray j_typo_packed,
    jintArray j_ext_end_pos,
    jintArray j_ext_spos,
    jshortArray j_ext_len,
    jshortArray j_ext_l,
    jshortArray j_ext_r,
    jintArray j_ext_base_cost,
    jintArray j_ext_flags,
    jintArray j_ext_corr_mask,
    jcharArray j_ext_tango_u16,
    jintArray j_ext_tango_off,
    jintArray j_ext_tango_len,
    jcharArray j_ext_yomi_u16,
    jintArray j_ext_yomi_off,
    jintArray j_ext_yomi_len,
    jshortArray j_ext_cat_ids
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session || !j_input_utf16) return -1;
    const jsize len = env->GetArrayLength(j_input_utf16);
    std::vector<uint16_t> input_u16(static_cast<size_t>(len));
    if (len > 0) {
        env->GetCharArrayRegion(j_input_utf16, 0, len, reinterpret_cast<jchar*>(input_u16.data()));
    }

    bool ok = true;
    jint* typo_offsets = nullptr;
    jchar* typo_ch = nullptr;
    jint* typo_packed = nullptr;
    const jsize typo_offsets_len = j_typo_offsets ? env->GetArrayLength(j_typo_offsets) : 0;
    const jsize typo_ch_len = j_typo_ch ? env->GetArrayLength(j_typo_ch) : 0;
    const jsize typo_packed_len = j_typo_packed ? env->GetArrayLength(j_typo_packed) : 0;
    if (ok && j_typo_offsets) {
        if (j_enable_typo == JNI_TRUE && len >= 2 && typo_offsets_len < len + 1) {
            ok = false;
        } else {
            typo_offsets = env->GetIntArrayElements(j_typo_offsets, nullptr);
            if (!typo_offsets) ok = false;
        }
    }
    if (ok && j_typo_ch) {
        typo_ch = env->GetCharArrayElements(j_typo_ch, nullptr);
        if (!typo_ch) ok = false;
    }
    if (ok && j_typo_packed) {
        typo_packed = env->GetIntArrayElements(j_typo_packed, nullptr);
        if (!typo_packed) ok = false;
    }
    if (ok && j_enable_typo == JNI_TRUE && len >= 2 && typo_offsets && typo_ch && typo_packed) {
        const jint total_typo = typo_offsets[len];
        if (total_typo < 0 || total_typo > typo_ch_len || total_typo > typo_packed_len) {
            ok = false;
        }
        for (jsize p = 0; ok && p < len; ++p) {
            if (typo_offsets[p] < 0 || typo_offsets[p] > typo_offsets[p + 1]) ok = false;
        }
    }

    const bool has_ext = ok && (j_ext_end_pos != nullptr) && (env->GetArrayLength(j_ext_end_pos) > 0);
    jint* ext_end_pos = nullptr;
    jint* ext_spos = nullptr;
    jshort* ext_len = nullptr;
    jshort* ext_l = nullptr;
    jshort* ext_r = nullptr;
    jint* ext_base_cost = nullptr;
    jint* ext_flags = nullptr;
    jint* ext_corr_mask = nullptr;
    jchar* ext_tango_u16 = nullptr;
    jint* ext_tango_off = nullptr;
    jint* ext_tango_len = nullptr;
    jchar* ext_yomi_u16 = nullptr;
    jint* ext_yomi_off = nullptr;
    jint* ext_yomi_len = nullptr;
    jshort* ext_cat_ids = nullptr;
    NativeConversionSession::ExternalNodeBatch ext_batch{};
    bool ext_valid = false;
    if (has_ext) {
        if (j_ext_spos && j_ext_len && j_ext_l && j_ext_r && j_ext_base_cost &&
            j_ext_flags && j_ext_corr_mask && j_ext_tango_u16 && j_ext_tango_off &&
            j_ext_tango_len && j_ext_yomi_u16 && j_ext_yomi_off && j_ext_yomi_len) {
            const jsize ext_cnt = env->GetArrayLength(j_ext_end_pos);
            const jsize tango_buf_len = env->GetArrayLength(j_ext_tango_u16);
            const jsize yomi_buf_len = env->GetArrayLength(j_ext_yomi_u16);
            if (env->GetArrayLength(j_ext_spos) < ext_cnt ||
                env->GetArrayLength(j_ext_len) < ext_cnt ||
                env->GetArrayLength(j_ext_l) < ext_cnt ||
                env->GetArrayLength(j_ext_r) < ext_cnt ||
                env->GetArrayLength(j_ext_base_cost) < ext_cnt ||
                env->GetArrayLength(j_ext_flags) < ext_cnt ||
                env->GetArrayLength(j_ext_corr_mask) < ext_cnt ||
                env->GetArrayLength(j_ext_tango_off) < ext_cnt ||
                env->GetArrayLength(j_ext_tango_len) < ext_cnt ||
                env->GetArrayLength(j_ext_yomi_off) < ext_cnt ||
                env->GetArrayLength(j_ext_yomi_len) < ext_cnt ||
                (j_ext_cat_ids && env->GetArrayLength(j_ext_cat_ids) < ext_cnt)) {
                ok = false;
            }
            ext_batch.count = static_cast<int32_t>(ext_cnt);
            if (ok) { ext_end_pos = env->GetIntArrayElements(j_ext_end_pos, nullptr); if (!ext_end_pos) ok = false; }
            if (ok) { ext_spos = env->GetIntArrayElements(j_ext_spos, nullptr); if (!ext_spos) ok = false; }
            if (ok) { ext_len = env->GetShortArrayElements(j_ext_len, nullptr); if (!ext_len) ok = false; }
            if (ok) { ext_l = env->GetShortArrayElements(j_ext_l, nullptr); if (!ext_l) ok = false; }
            if (ok) { ext_r = env->GetShortArrayElements(j_ext_r, nullptr); if (!ext_r) ok = false; }
            if (ok) { ext_base_cost = env->GetIntArrayElements(j_ext_base_cost, nullptr); if (!ext_base_cost) ok = false; }
            if (ok) { ext_flags = env->GetIntArrayElements(j_ext_flags, nullptr); if (!ext_flags) ok = false; }
            if (ok) { ext_corr_mask = env->GetIntArrayElements(j_ext_corr_mask, nullptr); if (!ext_corr_mask) ok = false; }
            if (ok) { ext_tango_u16 = env->GetCharArrayElements(j_ext_tango_u16, nullptr); if (!ext_tango_u16) ok = false; }
            if (ok) { ext_tango_off = env->GetIntArrayElements(j_ext_tango_off, nullptr); if (!ext_tango_off) ok = false; }
            if (ok) { ext_tango_len = env->GetIntArrayElements(j_ext_tango_len, nullptr); if (!ext_tango_len) ok = false; }
            if (ok) { ext_yomi_u16 = env->GetCharArrayElements(j_ext_yomi_u16, nullptr); if (!ext_yomi_u16) ok = false; }
            if (ok) { ext_yomi_off = env->GetIntArrayElements(j_ext_yomi_off, nullptr); if (!ext_yomi_off) ok = false; }
            if (ok) { ext_yomi_len = env->GetIntArrayElements(j_ext_yomi_len, nullptr); if (!ext_yomi_len) ok = false; }
            if (ok && j_ext_cat_ids) { ext_cat_ids = env->GetShortArrayElements(j_ext_cat_ids, nullptr); if (!ext_cat_ids) ok = false; }

            if (ok) {
                for (jsize ei = 0; ei < ext_cnt; ++ei) {
                    const int64_t sp = ext_spos[ei];
                    const int64_t ln = ext_len[ei];
                    const int64_t ep = ext_end_pos[ei];
                    if (sp < 0 || ln <= 0 || ep <= 0 || ep > len || sp + ln != ep ||
                        ext_tango_off[ei] < 0 || ext_tango_len[ei] < 0 ||
                        ext_tango_off[ei] > tango_buf_len - ext_tango_len[ei] ||
                        ext_yomi_off[ei] < 0 || ext_yomi_len[ei] < 0 ||
                        ext_yomi_off[ei] > yomi_buf_len - ext_yomi_len[ei]) {
                        ok = false;
                        break;
                    }
                }
            }

            ext_valid = ok;
            if (ext_valid) {
                ext_batch.end_pos = reinterpret_cast<const int32_t*>(ext_end_pos);
                ext_batch.s_pos = reinterpret_cast<const int32_t*>(ext_spos);
                ext_batch.len = reinterpret_cast<const int16_t*>(ext_len);
                ext_batch.l = reinterpret_cast<const int16_t*>(ext_l);
                ext_batch.r = reinterpret_cast<const int16_t*>(ext_r);
                ext_batch.base_cost = reinterpret_cast<const int32_t*>(ext_base_cost);
                ext_batch.flags = reinterpret_cast<const int32_t*>(ext_flags);
                ext_batch.correction_mask = reinterpret_cast<const int32_t*>(ext_corr_mask);
                ext_batch.tango_u16 = reinterpret_cast<const uint16_t*>(ext_tango_u16);
                ext_batch.tango_offsets = reinterpret_cast<const int32_t*>(ext_tango_off);
                ext_batch.tango_lens = reinterpret_cast<const int32_t*>(ext_tango_len);
                ext_batch.yomi_u16 = reinterpret_cast<const uint16_t*>(ext_yomi_u16);
                ext_batch.yomi_offsets = reinterpret_cast<const int32_t*>(ext_yomi_off);
                ext_batch.yomi_lens = reinterpret_cast<const int32_t*>(ext_yomi_len);
                ext_batch.cat_ids = reinterpret_cast<const int16_t*>(ext_cat_ids);
            }
        } else {
            ok = false;
        }
    }

    int64_t s_ns = 0, f_ns = 0;
    const int32_t reused = !ok ? -1 : wrapper->session->setInputWithFlickTypo(
        input_u16.data(),
        static_cast<int32_t>(len),
        j_enable_typo == JNI_TRUE,
        static_cast<int32_t>(j_typo_offset_score),
        reinterpret_cast<const int32_t*>(typo_offsets),
        reinterpret_cast<const uint16_t*>(typo_ch),
        reinterpret_cast<const int32_t*>(typo_packed),
        ext_valid ? &ext_batch : nullptr,
        &s_ns,
        &f_ns
    );
    wrapper->last_search_ns = s_ns;
    wrapper->last_fwd_ns = f_ns;

    if (ext_end_pos) env->ReleaseIntArrayElements(j_ext_end_pos, ext_end_pos, JNI_ABORT);
    if (ext_spos) env->ReleaseIntArrayElements(j_ext_spos, ext_spos, JNI_ABORT);
    if (ext_len) env->ReleaseShortArrayElements(j_ext_len, ext_len, JNI_ABORT);
    if (ext_l) env->ReleaseShortArrayElements(j_ext_l, ext_l, JNI_ABORT);
    if (ext_r) env->ReleaseShortArrayElements(j_ext_r, ext_r, JNI_ABORT);
    if (ext_base_cost) env->ReleaseIntArrayElements(j_ext_base_cost, ext_base_cost, JNI_ABORT);
    if (ext_flags) env->ReleaseIntArrayElements(j_ext_flags, ext_flags, JNI_ABORT);
    if (ext_corr_mask) env->ReleaseIntArrayElements(j_ext_corr_mask, ext_corr_mask, JNI_ABORT);
    if (ext_tango_u16) env->ReleaseCharArrayElements(j_ext_tango_u16, ext_tango_u16, JNI_ABORT);
    if (ext_tango_off) env->ReleaseIntArrayElements(j_ext_tango_off, ext_tango_off, JNI_ABORT);
    if (ext_tango_len) env->ReleaseIntArrayElements(j_ext_tango_len, ext_tango_len, JNI_ABORT);
    if (ext_yomi_u16) env->ReleaseCharArrayElements(j_ext_yomi_u16, ext_yomi_u16, JNI_ABORT);
    if (ext_yomi_off) env->ReleaseIntArrayElements(j_ext_yomi_off, ext_yomi_off, JNI_ABORT);
    if (ext_yomi_len) env->ReleaseIntArrayElements(j_ext_yomi_len, ext_yomi_len, JNI_ABORT);
    if (ext_cat_ids) env->ReleaseShortArrayElements(j_ext_cat_ids, ext_cat_ids, JNI_ABORT);
    if (typo_offsets) env->ReleaseIntArrayElements(j_typo_offsets, typo_offsets, JNI_ABORT);
    if (typo_ch) env->ReleaseCharArrayElements(j_typo_ch, typo_ch, JNI_ABORT);
    if (typo_packed) env->ReleaseIntArrayElements(j_typo_packed, typo_packed, JNI_ABORT);
    return static_cast<jint>(reused);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionInjectExternalNodes(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jint end_pos,
    jintArray j_spos,
    jshortArray j_len,
    jshortArray j_l,
    jshortArray j_r,
    jintArray j_base_cost,
    jintArray j_flags,
    jintArray j_corr_mask,
    jcharArray j_tango_u16,
    jintArray j_tango_off,
    jintArray j_tango_len,
    jcharArray j_yomi_u16,
    jintArray j_yomi_off,
    jintArray j_yomi_len,
    jboolean j_ephemeral
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session) return;
    if (!j_spos) {
        if (j_ephemeral == JNI_TRUE) wrapper->session->clearEphemeralTail();
        return;
    }
    const jsize count = env->GetArrayLength(j_spos);
    if (count <= 0) {
        if (j_ephemeral == JNI_TRUE) wrapper->session->clearEphemeralTail();
        return;
    }
    if (!j_len || !j_l || !j_r || !j_base_cost || !j_flags || !j_corr_mask ||
        !j_tango_u16 || !j_tango_off || !j_tango_len ||
        !j_yomi_u16 || !j_yomi_off || !j_yomi_len) {
        return;
    }
    const jsize tango_buf_len = env->GetArrayLength(j_tango_u16);
    const jsize yomi_buf_len = env->GetArrayLength(j_yomi_u16);
    if (env->GetArrayLength(j_len) < count ||
        env->GetArrayLength(j_l) < count ||
        env->GetArrayLength(j_r) < count ||
        env->GetArrayLength(j_base_cost) < count ||
        env->GetArrayLength(j_flags) < count ||
        env->GetArrayLength(j_corr_mask) < count ||
        env->GetArrayLength(j_tango_off) < count ||
        env->GetArrayLength(j_tango_len) < count ||
        env->GetArrayLength(j_yomi_off) < count ||
        env->GetArrayLength(j_yomi_len) < count) {
        return;
    }
    jint* spos = env->GetIntArrayElements(j_spos, nullptr);
    jshort* len = env->GetShortArrayElements(j_len, nullptr);
    jshort* l = env->GetShortArrayElements(j_l, nullptr);
    jshort* r = env->GetShortArrayElements(j_r, nullptr);
    jint* base_cost = env->GetIntArrayElements(j_base_cost, nullptr);
    jint* flags = env->GetIntArrayElements(j_flags, nullptr);
    jint* corr_mask = env->GetIntArrayElements(j_corr_mask, nullptr);
    jchar* tango_u16 = env->GetCharArrayElements(j_tango_u16, nullptr);
    jint* tango_off = env->GetIntArrayElements(j_tango_off, nullptr);
    jint* tango_len = env->GetIntArrayElements(j_tango_len, nullptr);
    jchar* yomi_u16 = env->GetCharArrayElements(j_yomi_u16, nullptr);
    jint* yomi_off = env->GetIntArrayElements(j_yomi_off, nullptr);
    jint* yomi_len = env->GetIntArrayElements(j_yomi_len, nullptr);

    bool ok = spos && len && l && r && base_cost && flags && corr_mask &&
              tango_u16 && tango_off && tango_len && yomi_u16 && yomi_off && yomi_len &&
              end_pos > 0;
    if (ok) {
        for (jsize ei = 0; ei < count; ++ei) {
            const int64_t sp = spos[ei];
            const int64_t ln = len[ei];
            if (sp < 0 || ln <= 0 || sp + ln != static_cast<int64_t>(end_pos) ||
                tango_off[ei] < 0 || tango_len[ei] < 0 ||
                tango_off[ei] > tango_buf_len - tango_len[ei] ||
                yomi_off[ei] < 0 || yomi_len[ei] < 0 ||
                yomi_off[ei] > yomi_buf_len - yomi_len[ei]) {
                ok = false;
                break;
            }
        }
    }

    if (ok) {
        wrapper->session->injectExternalNodes(
            static_cast<int32_t>(end_pos),
            static_cast<int32_t>(count),
            reinterpret_cast<const int32_t*>(spos),
            reinterpret_cast<const int16_t*>(len),
            reinterpret_cast<const int16_t*>(l),
            reinterpret_cast<const int16_t*>(r),
            reinterpret_cast<const int32_t*>(base_cost),
            reinterpret_cast<const int32_t*>(flags),
            reinterpret_cast<const int32_t*>(corr_mask),
            reinterpret_cast<const uint16_t*>(tango_u16),
            reinterpret_cast<const int32_t*>(tango_off),
            reinterpret_cast<const int32_t*>(tango_len),
            reinterpret_cast<const uint16_t*>(yomi_u16),
            reinterpret_cast<const int32_t*>(yomi_off),
            reinterpret_cast<const int32_t*>(yomi_len),
            j_ephemeral == JNI_TRUE
        );
    }

    if (spos) env->ReleaseIntArrayElements(j_spos, spos, JNI_ABORT);
    if (len) env->ReleaseShortArrayElements(j_len, len, JNI_ABORT);
    if (l) env->ReleaseShortArrayElements(j_l, l, JNI_ABORT);
    if (r) env->ReleaseShortArrayElements(j_r, r, JNI_ABORT);
    if (base_cost) env->ReleaseIntArrayElements(j_base_cost, base_cost, JNI_ABORT);
    if (flags) env->ReleaseIntArrayElements(j_flags, flags, JNI_ABORT);
    if (corr_mask) env->ReleaseIntArrayElements(j_corr_mask, corr_mask, JNI_ABORT);
    if (tango_u16) env->ReleaseCharArrayElements(j_tango_u16, tango_u16, JNI_ABORT);
    if (tango_off) env->ReleaseIntArrayElements(j_tango_off, tango_off, JNI_ABORT);
    if (tango_len) env->ReleaseIntArrayElements(j_tango_len, tango_len, JNI_ABORT);
    if (yomi_u16) env->ReleaseCharArrayElements(j_yomi_u16, yomi_u16, JNI_ABORT);
    if (yomi_off) env->ReleaseIntArrayElements(j_yomi_off, yomi_off, JNI_ABORT);
    if (yomi_len) env->ReleaseIntArrayElements(j_yomi_len, yomi_len, JNI_ABORT);
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionNonUnknownTailMask(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint max_tail_len
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session) return 0;
    return static_cast<jint>(wrapper->session->nonUnknownTailMask(static_cast<int32_t>(max_tail_len)));
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateSystemNgramDictionary(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray j_blobs,
    jbooleanArray j_standalone_flags
) {
    if (!j_blobs || !j_standalone_flags) return 0L;
    const jsize count = env->GetArrayLength(j_blobs);
    if (count <= 0 || env->GetArrayLength(j_standalone_flags) != count) return 0L;
    jboolean* flags = env->GetBooleanArrayElements(j_standalone_flags, nullptr);
    if (!flags) return 0L;

    auto* dict = new NativeSystemNgramDictionary();
    bool ok = true;
    for (jsize i = 0; i < count; ++i) {
        auto j_arr = static_cast<jbyteArray>(env->GetObjectArrayElement(j_blobs, i));
        if (!j_arr) {
            ok = false;
            break;
        }
        const jsize len = env->GetArrayLength(j_arr);
        jbyte* bytes = env->GetByteArrayElements(j_arr, nullptr);
        if (!bytes || len <= 0 ||
            !dict->addTable(reinterpret_cast<const uint8_t*>(bytes), static_cast<size_t>(len), flags[i] == JNI_TRUE)) {
            ok = false;
        }
        if (bytes) env->ReleaseByteArrayElements(j_arr, bytes, JNI_ABORT);
        env->DeleteLocalRef(j_arr);
        if (!ok) break;
    }
    env->ReleaseBooleanArrayElements(j_standalone_flags, flags, JNI_ABORT);
    if (!ok || dict->empty()) {
        delete dict;
        return 0L;
    }
    return reinterpret_cast<jlong>(dict);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseSystemNgramDictionary(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeSystemNgramDictionary*>(handle);
}

JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSolveRich(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jlong expected_rev,
    jint mode,
    jint n_best,
    jint confluence_window,
    jboolean collect_splits,
    jboolean collect_segments,
    jint tail_pred_requested_n,
    jlong sys_ngram_handle,
    jint sys_ngram_return_limit,
    jint homophone_requested_n,
    jboolean collect_chunk_lattice,
    jboolean run_native_tail_pred,
    jint tail_pred_lookahead,
    jboolean has_left_context
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session) return nullptr;

    const auto* sys_ngram = reinterpret_cast<const NativeSystemNgramDictionary*>(sys_ngram_handle);
    wrapper->session->setSystemNgram(sys_ngram);

    auto& res = wrapper->rich_scratch;
    wrapper->session->solveRich(
        static_cast<uint64_t>(expected_rev),
        static_cast<int32_t>(mode),
        static_cast<int32_t>(n_best),
        static_cast<int32_t>(confluence_window),
        collect_splits == JNI_TRUE,
        collect_segments == JNI_TRUE,
        res,
        static_cast<int32_t>(tail_pred_requested_n),
        static_cast<int32_t>(sys_ngram_return_limit),
        static_cast<int32_t>(homophone_requested_n),
        collect_chunk_lattice == JNI_TRUE,
        run_native_tail_pred == JNI_TRUE,
        static_cast<int32_t>(tail_pred_lookahead),
        has_left_context == JNI_TRUE
    );
    if (res.cancelled) {
        res.shrinkIfOversized();
        return nullptr;
    }

    const jsize count = static_cast<jsize>(res.costs.size());
    jclass obj_cls = g_object_cls ? g_object_cls : env->FindClass("java/lang/Object");
    if (!obj_cls || env->ExceptionCheck()) {
        if (!g_object_cls && obj_cls) env->DeleteLocalRef(obj_cls);
        res.shrinkIfOversized();
        return nullptr;
    }

    bool ok = true;
    jcharArray j_surf_u16 = nullptr;
    jintArray j_surf_off = nullptr;
    jcharArray j_yomi_u16 = nullptr;
    jintArray j_yomi_off = nullptr;
    jintArray j_meta = nullptr;
    jintArray j_splits = nullptr;
    jobjectArray j_segs_pack = nullptr;
    jlongArray j_stats = nullptr;
    jintArray j_unique_splits = nullptr;
    jintArray j_cand_cats = nullptr;
    jobjectArray j_chunk_lattice = nullptr;
    jlongArray j_lexical_masks = nullptr;
    jobjectArray ret = nullptr;

    j_surf_u16 = env->NewCharArray(static_cast<jsize>(res.surface_u16.size()));
    if (!j_surf_u16 || env->ExceptionCheck()) ok = false;
    if (ok) {
        j_surf_off = env->NewIntArray(static_cast<jsize>(res.surface_offsets.size()));
        if (!j_surf_off || env->ExceptionCheck()) ok = false;
    }
    if (ok) {
        j_yomi_u16 = env->NewCharArray(static_cast<jsize>(res.yomi_u16.size()));
        if (!j_yomi_u16 || env->ExceptionCheck()) ok = false;
    }
    if (ok) {
        j_yomi_off = env->NewIntArray(static_cast<jsize>(res.yomi_offsets.size()));
        if (!j_yomi_off || env->ExceptionCheck()) ok = false;
    }
    if (ok) {
        j_meta = env->NewIntArray(count * 5);
        if (!j_meta || env->ExceptionCheck()) ok = false;
    }

    if (ok) {
        if (!res.surface_u16.empty()) {
            env->SetCharArrayRegion(j_surf_u16, 0, static_cast<jsize>(res.surface_u16.size()),
                                    reinterpret_cast<const jchar*>(res.surface_u16.data()));
        }
        if (!res.surface_offsets.empty()) {
            env->SetIntArrayRegion(j_surf_off, 0, static_cast<jsize>(res.surface_offsets.size()),
                                   reinterpret_cast<const jint*>(res.surface_offsets.data()));
        }
        if (!res.yomi_u16.empty()) {
            env->SetCharArrayRegion(j_yomi_u16, 0, static_cast<jsize>(res.yomi_u16.size()),
                                    reinterpret_cast<const jchar*>(res.yomi_u16.data()));
        }
        if (!res.yomi_offsets.empty()) {
            env->SetIntArrayRegion(j_yomi_off, 0, static_cast<jsize>(res.yomi_offsets.size()),
                                   reinterpret_cast<const jint*>(res.yomi_offsets.data()));
        }
        std::vector<jint> meta(static_cast<size_t>(count) * 5u);
        for (jsize i = 0; i < count; ++i) {
            meta[static_cast<size_t>(i) * 5u + 0u] = static_cast<jint>(res.costs[static_cast<size_t>(i)]);
            meta[static_cast<size_t>(i) * 5u + 1u] =
                (static_cast<jint>(res.left_ids[static_cast<size_t>(i)]) << 16) |
                (static_cast<jint>(res.right_ids[static_cast<size_t>(i)]) & 0xFFFF);
            meta[static_cast<size_t>(i) * 5u + 2u] = static_cast<jint>(res.source_masks[static_cast<size_t>(i)]);
            meta[static_cast<size_t>(i) * 5u + 3u] = static_cast<jint>(res.correction_masks[static_cast<size_t>(i)]);
            const jint tail_inc_bit = res.tail_incomplete[static_cast<size_t>(i)] ? 1 : 0;
            const uint8_t sys_flags = (i < static_cast<jsize>(res.sys_ngram_matched.size()))
                ? res.sys_ngram_matched[static_cast<size_t>(i)]
                : 0;
            // Bit 0: tailIncomplete, Bit 1: systemNgramMatched (bit 0 of sys_flags),
            // Bit 2: standaloneUnigramMatched (bit 1 of sys_flags), Bit 3: best1StrictUnique (candidate 0),
            // Bit 4: hasProperNounPerson, bits 8..23: initial particle discount.
            const jint sys_hit_bits = (static_cast<jint>(sys_flags & 3u) << 1);
            const jint strict_unique_bit = (i == 0 && res.best1_strict_unique) ? 8 : 0;
            const jint person_bit = (i < static_cast<jsize>(res.has_proper_noun_person.size()) &&
                res.has_proper_noun_person[static_cast<size_t>(i)] != 0) ? 16 : 0;
            const jint discount = static_cast<jint>(res.initial_particle_discounts[static_cast<size_t>(i)]);
            meta[static_cast<size_t>(i) * 5u + 4u] =
                tail_inc_bit | sys_hit_bits | strict_unique_bit | person_bit | (discount << 8);
        }
        if (count > 0) {
            env->SetIntArrayRegion(j_meta, 0, count * 5, meta.data());
        }
    }

    if (ok && collect_splits == JNI_TRUE) {
        const jsize split_flat_len = static_cast<jsize>(res.split_offsets.size() + res.split_positions.size());
        j_splits = env->NewIntArray(split_flat_len);
        if (!j_splits || env->ExceptionCheck()) {
            ok = false;
        } else if (split_flat_len > 0) {
            env->SetIntArrayRegion(j_splits, 0, static_cast<jsize>(res.split_offsets.size()),
                                   reinterpret_cast<const jint*>(res.split_offsets.data()));
            if (!res.split_positions.empty()) {
                env->SetIntArrayRegion(j_splits, static_cast<jsize>(res.split_offsets.size()),
                                       static_cast<jsize>(res.split_positions.size()),
                                       reinterpret_cast<const jint*>(res.split_positions.data()));
            }
        }
    }

    if (ok && collect_segments == JNI_TRUE) {
        const jsize total_segs = static_cast<jsize>(res.seg_spos.size());
        struct UniqueSegSlice {
            int32_t off;
            int32_t len;
        };
        std::vector<UniqueSegSlice> unique_segs;
        std::vector<uint16_t> unique_seg_u16;
        std::vector<int32_t> unique_seg_off;
        unique_seg_off.push_back(0);

        std::vector<int32_t> seg_uid(static_cast<size_t>(total_segs));
        std::vector<int32_t> u_spos;
        std::vector<int32_t> u_epos;
        std::vector<int32_t> u_lr;
        std::vector<int32_t> u_str_idx;

        if (total_segs > 0) {
            unique_segs.reserve(32);
            unique_seg_u16.reserve(128);
            unique_seg_off.reserve(33);
            u_spos.reserve(32);
            u_epos.reserve(32);
            u_lr.reserve(32);
            u_str_idx.reserve(32);
            const uint16_t* base_u16 = res.seg_tango_u16.data();
            for (jsize si = 0; si < total_segs; ++si) {
                const int32_t t0 = res.seg_tango_offsets[static_cast<size_t>(si)];
                const int32_t t1 = res.seg_tango_offsets[static_cast<size_t>(si + 1)];
                const int32_t tlen = t1 - t0;
                int32_t str_found = -1;
                for (size_t ui = 0; ui < unique_segs.size(); ++ui) {
                    if (unique_segs[ui].len == tlen &&
                        (tlen == 0 || std::memcmp(base_u16 + unique_segs[ui].off, base_u16 + t0, static_cast<size_t>(tlen) * sizeof(uint16_t)) == 0)) {
                        str_found = static_cast<int32_t>(ui);
                        break;
                    }
                }
                if (str_found < 0) {
                    str_found = static_cast<int32_t>(unique_segs.size());
                    unique_segs.push_back(UniqueSegSlice{t0, tlen});
                    if (tlen > 0) {
                        unique_seg_u16.insert(unique_seg_u16.end(), base_u16 + t0, base_u16 + t1);
                    }
                    unique_seg_off.push_back(static_cast<int32_t>(unique_seg_u16.size()));
                }

                const int32_t sp = res.seg_spos[static_cast<size_t>(si)];
                const int32_t ep = res.seg_epos[static_cast<size_t>(si)];
                const int32_t lr = res.seg_lr[static_cast<size_t>(si)];
                int32_t node_found = -1;
                for (size_t ni = 0; ni < u_spos.size(); ++ni) {
                    if (u_spos[ni] == sp && u_epos[ni] == ep && u_lr[ni] == lr && u_str_idx[ni] == str_found) {
                        node_found = static_cast<int32_t>(ni);
                        break;
                    }
                }
                if (node_found < 0) {
                    node_found = static_cast<int32_t>(u_spos.size());
                    u_spos.push_back(sp);
                    u_epos.push_back(ep);
                    u_lr.push_back(lr);
                    u_str_idx.push_back(str_found);
                }
                seg_uid[static_cast<size_t>(si)] = node_found;
            }
        }
        const jsize u_node_count = static_cast<jsize>(u_spos.size());
        const jsize bounds_len = 1 + static_cast<jsize>(res.cand_seg_offsets.size()) + total_segs + u_node_count * 4;
        jintArray j_bounds = env->NewIntArray(bounds_len);
        jcharArray j_seg_u16 = nullptr;
        jintArray j_seg_off = nullptr;
        if (!j_bounds || env->ExceptionCheck()) {
            ok = false;
        } else {
            j_seg_u16 = env->NewCharArray(static_cast<jsize>(unique_seg_u16.size()));
            if (!j_seg_u16 || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_seg_off = env->NewIntArray(static_cast<jsize>(unique_seg_off.size()));
            if (!j_seg_off || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            const jint u_cnt_hdr = static_cast<jint>(u_node_count);
            env->SetIntArrayRegion(j_bounds, 0, 1, &u_cnt_hdr);
            env->SetIntArrayRegion(j_bounds, 1, static_cast<jsize>(res.cand_seg_offsets.size()),
                                   reinterpret_cast<const jint*>(res.cand_seg_offsets.data()));
            if (total_segs > 0) {
                const jsize uid_off = 1 + static_cast<jsize>(res.cand_seg_offsets.size());
                env->SetIntArrayRegion(j_bounds, uid_off, total_segs, reinterpret_cast<const jint*>(seg_uid.data()));
                const jsize u_off = uid_off + total_segs;
                env->SetIntArrayRegion(j_bounds, u_off, u_node_count, reinterpret_cast<const jint*>(u_spos.data()));
                env->SetIntArrayRegion(j_bounds, u_off + u_node_count, u_node_count, reinterpret_cast<const jint*>(u_epos.data()));
                env->SetIntArrayRegion(j_bounds, u_off + u_node_count * 2, u_node_count, reinterpret_cast<const jint*>(u_lr.data()));
                env->SetIntArrayRegion(j_bounds, u_off + u_node_count * 3, u_node_count, reinterpret_cast<const jint*>(u_str_idx.data()));
                if (!unique_seg_u16.empty()) {
                    env->SetCharArrayRegion(j_seg_u16, 0, static_cast<jsize>(unique_seg_u16.size()),
                                            reinterpret_cast<const jchar*>(unique_seg_u16.data()));
                }
            }
            env->SetIntArrayRegion(j_seg_off, 0, static_cast<jsize>(unique_seg_off.size()),
                                   reinterpret_cast<const jint*>(unique_seg_off.data()));
        }
        if (ok) {
            j_segs_pack = env->NewObjectArray(3, obj_cls, nullptr);
            if (!j_segs_pack || env->ExceptionCheck()) {
                ok = false;
            } else {
                env->SetObjectArrayElement(j_segs_pack, 0, j_bounds);
                env->SetObjectArrayElement(j_segs_pack, 1, j_seg_u16);
                env->SetObjectArrayElement(j_segs_pack, 2, j_seg_off);
            }
        }
        if (j_bounds) env->DeleteLocalRef(j_bounds);
        if (j_seg_u16) env->DeleteLocalRef(j_seg_u16);
        if (j_seg_off) env->DeleteLocalRef(j_seg_off);
    }

    if (ok) {
        j_stats = env->NewLongArray(6);
        if (!j_stats || env->ExceptionCheck()) {
            ok = false;
        } else {
            jlong stats[6] = {
                static_cast<jlong>(wrapper->last_search_ns),
                static_cast<jlong>(wrapper->last_fwd_ns),
                static_cast<jlong>(res.solve_ns),
                static_cast<jlong>(res.confluence_pos),
                static_cast<jlong>(wrapper->session->residentMemoryBytes()),
                res.tail_pred_active ? 1L : 0L
            };
            env->SetLongArrayRegion(j_stats, 0, 6, stats);
        }
    }

    if (ok && collect_splits == JNI_TRUE && res.unique_split_offsets.size() > 1) {
        const jsize u_count = static_cast<jsize>(res.unique_split_offsets.size() - 1);
        const jsize u_flat_len = 1 + static_cast<jsize>(res.unique_split_offsets.size()) + static_cast<jsize>(res.unique_split_positions.size());
        j_unique_splits = env->NewIntArray(u_flat_len);
        if (!j_unique_splits || env->ExceptionCheck()) {
            ok = false;
        } else {
            env->SetIntArrayRegion(j_unique_splits, 0, 1, &u_count);
            env->SetIntArrayRegion(j_unique_splits, 1, static_cast<jsize>(res.unique_split_offsets.size()),
                                   reinterpret_cast<const jint*>(res.unique_split_offsets.data()));
            if (!res.unique_split_positions.empty()) {
                env->SetIntArrayRegion(j_unique_splits, 1 + static_cast<jsize>(res.unique_split_offsets.size()),
                                       static_cast<jsize>(res.unique_split_positions.size()),
                                       reinterpret_cast<const jint*>(res.unique_split_positions.data()));
            }
        }
    }

    if (ok && !res.cand_cat_ids.empty() && res.cand_cat_offsets.size() == static_cast<size_t>(count + 1)) {
        const jsize cat_flat_len = static_cast<jsize>(res.cand_cat_offsets.size() + res.cand_cat_ids.size());
        j_cand_cats = env->NewIntArray(cat_flat_len);
        if (!j_cand_cats || env->ExceptionCheck()) {
            ok = false;
        } else {
            env->SetIntArrayRegion(j_cand_cats, 0, static_cast<jsize>(res.cand_cat_offsets.size()),
                                   reinterpret_cast<const jint*>(res.cand_cat_offsets.data()));
            env->SetIntArrayRegion(j_cand_cats, static_cast<jsize>(res.cand_cat_offsets.size()),
                                   static_cast<jsize>(res.cand_cat_ids.size()),
                                   reinterpret_cast<const jint*>(res.cand_cat_ids.data()));
        }
    }

    if (ok && collect_chunk_lattice == JNI_TRUE && res.chunk_lattice.valid && !res.chunk_lattice.chunk_cand_offsets.empty()) {
        const auto& cl = res.chunk_lattice;
        const jsize cl_total = static_cast<jsize>(cl.chunk_cand_offsets.back());
        jintArray j_cl_offsets = env->NewIntArray(static_cast<jsize>(cl.chunk_cand_offsets.size()));
        jcharArray j_cl_surf_u16 = nullptr;
        jintArray j_cl_surf_off = nullptr;
        jcharArray j_cl_yomi_u16 = nullptr;
        jintArray j_cl_yomi_off = nullptr;
        jintArray j_cl_meta = nullptr;
        jintArray j_cl_cats = nullptr;
        jintArray j_cl_bos = nullptr;
        jintArray j_cl_eos = nullptr;
        jobjectArray j_cl_bcosts = nullptr;
        if (!j_cl_offsets || env->ExceptionCheck()) ok = false;
        if (ok) {
            j_cl_surf_u16 = env->NewCharArray(static_cast<jsize>(cl.surface_u16.size()));
            if (!j_cl_surf_u16 || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_cl_surf_off = env->NewIntArray(static_cast<jsize>(cl.surface_offsets.size()));
            if (!j_cl_surf_off || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_cl_yomi_u16 = env->NewCharArray(static_cast<jsize>(cl.yomi_u16.size()));
            if (!j_cl_yomi_u16 || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_cl_yomi_off = env->NewIntArray(static_cast<jsize>(cl.yomi_offsets.size()));
            if (!j_cl_yomi_off || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_cl_meta = env->NewIntArray(static_cast<jsize>(cl.cand_meta.size()));
            if (!j_cl_meta || env->ExceptionCheck()) ok = false;
        }
        if (ok && !cl.conn_costs.empty() && cl.chunk_cand_offsets.size() >= 3u) {
            const size_t chunk_cnt = cl.chunk_cand_offsets.size() - 1u;
            const jsize first_sz = static_cast<jsize>(cl.chunk_cand_offsets[1] - cl.chunk_cand_offsets[0]);
            const jsize last_sz = static_cast<jsize>(cl.chunk_cand_offsets[chunk_cnt] - cl.chunk_cand_offsets[chunk_cnt - 1u]);
            jclass int_arr_cls = g_int_arr_cls ? g_int_arr_cls : env->FindClass("[I");
            if (!int_arr_cls || env->ExceptionCheck()) {
                if (!g_int_arr_cls && int_arr_cls) env->DeleteLocalRef(int_arr_cls);
                ok = false;
            } else {
                const jint* cost_ptr = reinterpret_cast<const jint*>(cl.conn_costs.data());
                size_t cursor = 0u;
                j_cl_bos = env->NewIntArray(first_sz);
                j_cl_eos = env->NewIntArray(last_sz);
                j_cl_bcosts = env->NewObjectArray(static_cast<jsize>(chunk_cnt - 1u), int_arr_cls, nullptr);
                if (!j_cl_bos || !j_cl_eos || !j_cl_bcosts || env->ExceptionCheck()) {
                    ok = false;
                } else {
                    env->SetIntArrayRegion(j_cl_bos, 0, first_sz, cost_ptr + cursor);
                    cursor += static_cast<size_t>(first_sz);
                    env->SetIntArrayRegion(j_cl_eos, 0, last_sz, cost_ptr + cursor);
                    cursor += static_cast<size_t>(last_sz);
                    for (size_t t = 0; t + 1u < chunk_cnt; ++t) {
                        const jsize s0 = static_cast<jsize>(cl.chunk_cand_offsets[t + 1u] - cl.chunk_cand_offsets[t]);
                        const jsize s1 = static_cast<jsize>(cl.chunk_cand_offsets[t + 2u] - cl.chunk_cand_offsets[t + 1u]);
                        const jsize bsz = s0 * s1;
                        jintArray j_slice = env->NewIntArray(bsz);
                        if (!j_slice || env->ExceptionCheck()) {
                            if (j_slice) env->DeleteLocalRef(j_slice);
                            ok = false;
                            break;
                        }
                        if (bsz > 0) {
                            env->SetIntArrayRegion(j_slice, 0, bsz, cost_ptr + cursor);
                        }
                        cursor += static_cast<size_t>(bsz);
                        env->SetObjectArrayElement(j_cl_bcosts, static_cast<jsize>(t), j_slice);
                        env->DeleteLocalRef(j_slice);
                    }
                }
                if (!g_int_arr_cls) env->DeleteLocalRef(int_arr_cls);
            }
        }
        if (ok && !cl.cand_cat_ids.empty() && cl.cand_cat_offsets.size() == static_cast<size_t>(cl_total + 1)) {
            const jsize cl_cat_len = static_cast<jsize>(cl.cand_cat_offsets.size() + cl.cand_cat_ids.size());
            j_cl_cats = env->NewIntArray(cl_cat_len);
            if (!j_cl_cats || env->ExceptionCheck()) {
                ok = false;
            } else {
                env->SetIntArrayRegion(j_cl_cats, 0, static_cast<jsize>(cl.cand_cat_offsets.size()),
                                       reinterpret_cast<const jint*>(cl.cand_cat_offsets.data()));
                env->SetIntArrayRegion(j_cl_cats, static_cast<jsize>(cl.cand_cat_offsets.size()),
                                       static_cast<jsize>(cl.cand_cat_ids.size()),
                                       reinterpret_cast<const jint*>(cl.cand_cat_ids.data()));
            }
        }
        if (ok) {
            env->SetIntArrayRegion(j_cl_offsets, 0, static_cast<jsize>(cl.chunk_cand_offsets.size()),
                                   reinterpret_cast<const jint*>(cl.chunk_cand_offsets.data()));
            if (!cl.surface_u16.empty()) {
                env->SetCharArrayRegion(j_cl_surf_u16, 0, static_cast<jsize>(cl.surface_u16.size()),
                                        reinterpret_cast<const jchar*>(cl.surface_u16.data()));
            }
            if (!cl.surface_offsets.empty()) {
                env->SetIntArrayRegion(j_cl_surf_off, 0, static_cast<jsize>(cl.surface_offsets.size()),
                                       reinterpret_cast<const jint*>(cl.surface_offsets.data()));
            }
            if (!cl.yomi_u16.empty()) {
                env->SetCharArrayRegion(j_cl_yomi_u16, 0, static_cast<jsize>(cl.yomi_u16.size()),
                                        reinterpret_cast<const jchar*>(cl.yomi_u16.data()));
            }
            if (!cl.yomi_offsets.empty()) {
                env->SetIntArrayRegion(j_cl_yomi_off, 0, static_cast<jsize>(cl.yomi_offsets.size()),
                                       reinterpret_cast<const jint*>(cl.yomi_offsets.data()));
            }
            if (!cl.cand_meta.empty()) {
                env->SetIntArrayRegion(j_cl_meta, 0, static_cast<jsize>(cl.cand_meta.size()),
                                       reinterpret_cast<const jint*>(cl.cand_meta.data()));
            }
        }
        if (ok) {
            j_chunk_lattice = env->NewObjectArray(10, obj_cls, nullptr);
            if (!j_chunk_lattice || env->ExceptionCheck()) {
                ok = false;
            } else {
                env->SetObjectArrayElement(j_chunk_lattice, 0, j_cl_offsets);
                env->SetObjectArrayElement(j_chunk_lattice, 1, j_cl_surf_u16);
                env->SetObjectArrayElement(j_chunk_lattice, 2, j_cl_surf_off);
                env->SetObjectArrayElement(j_chunk_lattice, 3, j_cl_yomi_u16);
                env->SetObjectArrayElement(j_chunk_lattice, 4, j_cl_yomi_off);
                env->SetObjectArrayElement(j_chunk_lattice, 5, j_cl_meta);
                env->SetObjectArrayElement(j_chunk_lattice, 6, j_cl_cats);
                env->SetObjectArrayElement(j_chunk_lattice, 7, j_cl_bos);
                env->SetObjectArrayElement(j_chunk_lattice, 8, j_cl_eos);
                env->SetObjectArrayElement(j_chunk_lattice, 9, j_cl_bcosts);
            }
        }
        if (j_cl_offsets) env->DeleteLocalRef(j_cl_offsets);
        if (j_cl_surf_u16) env->DeleteLocalRef(j_cl_surf_u16);
        if (j_cl_surf_off) env->DeleteLocalRef(j_cl_surf_off);
        if (j_cl_yomi_u16) env->DeleteLocalRef(j_cl_yomi_u16);
        if (j_cl_yomi_off) env->DeleteLocalRef(j_cl_yomi_off);
        if (j_cl_meta) env->DeleteLocalRef(j_cl_meta);
        if (j_cl_cats) env->DeleteLocalRef(j_cl_cats);
        if (j_cl_bos) env->DeleteLocalRef(j_cl_bos);
        if (j_cl_eos) env->DeleteLocalRef(j_cl_eos);
        if (j_cl_bcosts) env->DeleteLocalRef(j_cl_bcosts);
    }

    if (ok) {
        j_lexical_masks = env->NewLongArray(count);
        if (!j_lexical_masks || env->ExceptionCheck()) {
            ok = false;
        } else if (count > 0) {
            env->SetLongArrayRegion(j_lexical_masks, 0, count,
                                    reinterpret_cast<const jlong*>(res.lexical_kana_deletion_masks.data()));
            if (env->ExceptionCheck()) ok = false;
        }
    }
    if (ok) {
        ret = env->NewObjectArray(12, obj_cls, nullptr);
        if (!ret || env->ExceptionCheck()) {
            if (ret) {
                env->DeleteLocalRef(ret);
                ret = nullptr;
            }
        } else {
            env->SetObjectArrayElement(ret, 0, j_surf_u16);
            env->SetObjectArrayElement(ret, 1, j_surf_off);
            env->SetObjectArrayElement(ret, 2, j_yomi_u16);
            env->SetObjectArrayElement(ret, 3, j_yomi_off);
            env->SetObjectArrayElement(ret, 4, j_meta);
            env->SetObjectArrayElement(ret, 5, j_splits);
            env->SetObjectArrayElement(ret, 6, j_segs_pack);
            env->SetObjectArrayElement(ret, 7, j_stats);
            env->SetObjectArrayElement(ret, 8, j_unique_splits);
            env->SetObjectArrayElement(ret, 9, j_cand_cats);
            env->SetObjectArrayElement(ret, 10, j_chunk_lattice);
            env->SetObjectArrayElement(ret, 11, j_lexical_masks);
        }
    }
    if (j_surf_u16) env->DeleteLocalRef(j_surf_u16);
    if (j_surf_off) env->DeleteLocalRef(j_surf_off);
    if (j_yomi_u16) env->DeleteLocalRef(j_yomi_u16);
    if (j_yomi_off) env->DeleteLocalRef(j_yomi_off);
    if (j_meta) env->DeleteLocalRef(j_meta);
    if (j_splits) env->DeleteLocalRef(j_splits);
    if (j_segs_pack) env->DeleteLocalRef(j_segs_pack);
    if (j_stats) env->DeleteLocalRef(j_stats);
    if (j_unique_splits) env->DeleteLocalRef(j_unique_splits);
    if (j_cand_cats) env->DeleteLocalRef(j_cand_cats);
    if (j_chunk_lattice) env->DeleteLocalRef(j_chunk_lattice);
    if (j_lexical_masks) env->DeleteLocalRef(j_lexical_masks);
    if (!g_object_cls) env->DeleteLocalRef(obj_cls);
    res.shrinkIfOversized();
    return ret;
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseConversionSession(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<JniResidentSession*>(handle);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeResetConversionSession(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (wrapper) {
        if (wrapper->session) wrapper->session->reset();
        wrapper->rich_scratch.clear();
        wrapper->rich_scratch.shrinkIfOversized();
        wrapper->result_scratch.utf16_buf.clear();
        wrapper->result_scratch.offsets.clear();
        wrapper->result_scratch.costs.clear();
        if (wrapper->result_scratch.utf16_buf.capacity() > 16384u) {
            std::vector<uint16_t>().swap(wrapper->result_scratch.utf16_buf);
        }
        if (wrapper->result_scratch.offsets.capacity() > 1024u) {
            std::vector<int32_t>().swap(wrapper->result_scratch.offsets);
            std::vector<int32_t>().swap(wrapper->result_scratch.costs);
        }
    }
}

JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSolve(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jcharArray j_input_utf16,
    jint n_best,
    jint confluence_window,
    jboolean best1_only
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session || !j_input_utf16) return nullptr;

    const jsize len = env->GetArrayLength(j_input_utf16);
    std::vector<uint16_t> input_u16(static_cast<size_t>(len));
    if (len > 0) {
        env->GetCharArrayRegion(j_input_utf16, 0, len, reinterpret_cast<jchar*>(input_u16.data()));
    }

    int64_t search_ns = 0, fwd_ns = 0;
    wrapper->session->setInput(input_u16.data(), static_cast<int32_t>(len), &search_ns, &fwd_ns);

    auto& res = wrapper->result_scratch;
    if (best1_only == JNI_TRUE) {
        wrapper->session->solveBest1Utf16(res);
    } else {
        wrapper->session->solveKBestUtf16(static_cast<int32_t>(n_best), static_cast<int32_t>(confluence_window), res);
    }

    const jsize count = static_cast<jsize>(res.costs.size());
    jclass str_cls = g_string_cls ? g_string_cls : env->FindClass("java/lang/String");
    if (!str_cls || env->ExceptionCheck()) {
        if (!g_string_cls && str_cls) env->DeleteLocalRef(str_cls);
        return nullptr;
    }
    jclass obj_cls = g_object_cls ? g_object_cls : env->FindClass("java/lang/Object");
    if (!obj_cls || env->ExceptionCheck()) {
        if (!g_string_cls) env->DeleteLocalRef(str_cls);
        if (!g_object_cls && obj_cls) env->DeleteLocalRef(obj_cls);
        return nullptr;
    }

    bool ok = true;
    jobjectArray j_surfaces = env->NewObjectArray(count, str_cls, nullptr);
    if (!j_surfaces || env->ExceptionCheck()) ok = false;
    jintArray j_costs = ok ? env->NewIntArray(count) : nullptr;
    if (ok && (!j_costs || env->ExceptionCheck())) ok = false;
    jlongArray j_stats = ok ? env->NewLongArray(5) : nullptr;
    if (ok && (!j_stats || env->ExceptionCheck())) ok = false;

    if (ok) {
        for (jsize i = 0; i < count; ++i) {
            const int32_t s0 = res.offsets[static_cast<size_t>(i)];
            const int32_t s1 = res.offsets[static_cast<size_t>(i + 1)];
            jstring s = env->NewString(
                reinterpret_cast<const jchar*>(res.utf16_buf.data() + s0),
                static_cast<jsize>(s1 - s0)
            );
            if (!s || env->ExceptionCheck()) {
                if (s) env->DeleteLocalRef(s);
                ok = false;
                break;
            }
            env->SetObjectArrayElement(j_surfaces, i, s);
            env->DeleteLocalRef(s);
        }
    }
    if (ok && count > 0) {
        env->SetIntArrayRegion(j_costs, 0, count, reinterpret_cast<const jint*>(res.costs.data()));
    }
    if (ok) {
        jlong stats[5] = {
            static_cast<jlong>(search_ns),
            static_cast<jlong>(fwd_ns),
            static_cast<jlong>(res.solve_ns),
            static_cast<jlong>(res.confluence_pos),
            static_cast<jlong>(wrapper->session->residentMemoryBytes())
        };
        env->SetLongArrayRegion(j_stats, 0, 5, stats);
    }

    jobjectArray ret = nullptr;
    if (ok) {
        ret = env->NewObjectArray(3, obj_cls, nullptr);
        if (!ret || env->ExceptionCheck()) {
            if (ret) {
                env->DeleteLocalRef(ret);
                ret = nullptr;
            }
        } else {
            env->SetObjectArrayElement(ret, 0, j_surfaces);
            env->SetObjectArrayElement(ret, 1, j_costs);
            env->SetObjectArrayElement(ret, 2, j_stats);
        }
    }
    if (j_surfaces) env->DeleteLocalRef(j_surfaces);
    if (j_costs) env->DeleteLocalRef(j_costs);
    if (j_stats) env->DeleteLocalRef(j_stats);
    if (!g_string_cls) env->DeleteLocalRef(str_cls);
    if (!g_object_cls) env->DeleteLocalRef(obj_cls);
    if (res.utf16_buf.capacity() > 16384u) {
        std::vector<uint16_t>().swap(res.utf16_buf);
        std::vector<int32_t>().swap(res.offsets);
        std::vector<int32_t>().swap(res.costs);
    }
    return ret;
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeTrimMemory(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
#if defined(__ANDROID__)
    using MalloptFn = int (*)(int, int);
    static MalloptFn fn = reinterpret_cast<MalloptFn>(dlsym(RTLD_DEFAULT, "mallopt"));
    if (fn != nullptr) {
        // Bionic/Scudo constants: M_PURGE_ALL = -104 (API 34+), M_PURGE = -101 (API 30+)
        constexpr int kMPurgeAll = -104;
        constexpr int kMPurge = -101;
        if (fn(kMPurgeAll, 0) == 0) {
            fn(kMPurge, 0);
        }
    }
#endif
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateKds2Bundle(
    JNIEnv* env,
    jobject /* thiz */,
    jint fd,
    jlong offset,
    jlong length,
    jshortArray j_override_left_ids,
    jshortArray j_override_right_ids,
    jlongArray j_override_handles,
    jint disabled_mask
) {
    jshort* ov_left = nullptr;
    jshort* ov_right = nullptr;
    size_t ov_pos_cnt = 0;
    if (j_override_left_ids && j_override_right_ids) {
        const jsize ll = env->GetArrayLength(j_override_left_ids);
        const jsize rl = env->GetArrayLength(j_override_right_ids);
        if (ll <= 0 || ll != rl) return 0L;
        ov_left = env->GetShortArrayElements(j_override_left_ids, nullptr);
        ov_right = env->GetShortArrayElements(j_override_right_ids, nullptr);
        if (!ov_left || !ov_right) {
            if (ov_left) env->ReleaseShortArrayElements(j_override_left_ids, ov_left, JNI_ABORT);
            if (ov_right) env->ReleaseShortArrayElements(j_override_right_ids, ov_right, JNI_ABORT);
            return 0L;
        }
        ov_pos_cnt = static_cast<size_t>(ll);
    }

    auto* bundle = new NativeKds2Bundle();
    bool ok = true;
    if (fd >= 0) {
        ok = bundle->loadFromMappedFd(
            static_cast<int>(fd),
            static_cast<int64_t>(offset),
            static_cast<int64_t>(length),
            reinterpret_cast<const int16_t*>(ov_left),
            reinterpret_cast<const int16_t*>(ov_right),
            ov_pos_cnt
        );
    } else if (!j_override_handles) {
        ok = false;
    }

    if (ov_left) env->ReleaseShortArrayElements(j_override_left_ids, ov_left, JNI_ABORT);
    if (ov_right) env->ReleaseShortArrayElements(j_override_right_ids, ov_right, JNI_ABORT);

    if (ok && j_override_handles) {
        const jsize hlen = env->GetArrayLength(j_override_handles);
        jlong* handles = env->GetLongArrayElements(j_override_handles, nullptr);
        if (!handles) {
            ok = false;
        } else {
            const jsize cap = hlen < kNumCompactDictKinds ? hlen : static_cast<jsize>(kNumCompactDictKinds);
            for (jsize k = 0; k < cap; ++k) {
                if (handles[k] != 0L) {
                    bundle->setKindOverride(static_cast<int32_t>(k), reinterpret_cast<const NativeSystemDictionary*>(handles[k]));
                }
            }
            env->ReleaseLongArrayElements(j_override_handles, handles, JNI_ABORT);
        }
    }

    if (ok) {
        for (int32_t k = 0; k < kNumCompactDictKinds; ++k) {
            bundle->setKindDisabled(k, ((disabled_mask >> k) & 1) != 0);
        }
    }

    if (!ok) {
        delete bundle;
        return 0L;
    }
    return reinterpret_cast<jlong>(bundle);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseKds2Bundle(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeKds2Bundle*>(handle);
}

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCreateKdc1ClassifiedBundle(
    JNIEnv* env,
    jobject /* thiz */,
    jint fd,
    jlong offset,
    jlong length,
    jlong kds2_handle,
    jshortArray j_override_left_ids,
    jshortArray j_override_right_ids,
    jobjectArray j_slot_ids,
    jshortArray j_slot_cat_ordinals,
    jlongArray j_slot_override_handles,
    jbyteArray j_slot_disabled_flags,
    jintArray j_lit_slot_indices,
    jintArray j_lit_node_ids,
    jobjectArray j_lit_readings,
    jobjectArray j_lit_surfaces
) {
    if (!j_slot_ids || !j_slot_cat_ordinals) return 0L;
    const jsize num_slots = env->GetArrayLength(j_slot_ids);
    if (num_slots <= 0 || num_slots > NativeKdc1ClassifiedBundle::kMaxSlots ||
        env->GetArrayLength(j_slot_cat_ordinals) != num_slots) {
        return 0L;
    }
    if (j_slot_override_handles && env->GetArrayLength(j_slot_override_handles) != num_slots) return 0L;
    if (j_slot_disabled_flags && env->GetArrayLength(j_slot_disabled_flags) != num_slots) return 0L;

    std::vector<std::string> slot_ids_utf8(static_cast<size_t>(num_slots));
    for (jsize i = 0; i < num_slots; ++i) {
        auto j_id = static_cast<jstring>(env->GetObjectArrayElement(j_slot_ids, i));
        if (!j_id) return 0L;
        const char* utf = env->GetStringUTFChars(j_id, nullptr);
        if (!utf) {
            env->DeleteLocalRef(j_id);
            return 0L;
        }
        slot_ids_utf8[static_cast<size_t>(i)] = utf;
        env->ReleaseStringUTFChars(j_id, utf);
        env->DeleteLocalRef(j_id);
    }

    std::vector<NativeKdc1ClassifiedBundle::LiteralSurfaceOverride> lit_overrides;
    if (j_lit_slot_indices && j_lit_node_ids && j_lit_readings && j_lit_surfaces) {
        const jsize lit_cnt = env->GetArrayLength(j_lit_slot_indices);
        if (lit_cnt > 0 &&
            env->GetArrayLength(j_lit_node_ids) == lit_cnt &&
            env->GetArrayLength(j_lit_readings) == lit_cnt &&
            env->GetArrayLength(j_lit_surfaces) == lit_cnt) {
            jint* lit_slots = env->GetIntArrayElements(j_lit_slot_indices, nullptr);
            jint* lit_nids = env->GetIntArrayElements(j_lit_node_ids, nullptr);
            if (!lit_slots || !lit_nids) {
                if (lit_slots) env->ReleaseIntArrayElements(j_lit_slot_indices, lit_slots, JNI_ABORT);
                if (lit_nids) env->ReleaseIntArrayElements(j_lit_node_ids, lit_nids, JNI_ABORT);
                return 0L;
            }
            lit_overrides.reserve(static_cast<size_t>(lit_cnt));
            bool lit_ok = true;
            for (jsize i = 0; i < lit_cnt; ++i) {
                auto j_read = static_cast<jstring>(env->GetObjectArrayElement(j_lit_readings, i));
                auto j_surf = static_cast<jstring>(env->GetObjectArrayElement(j_lit_surfaces, i));
                if (!j_read || !j_surf) {
                    if (j_read) env->DeleteLocalRef(j_read);
                    if (j_surf) env->DeleteLocalRef(j_surf);
                    lit_ok = false;
                    break;
                }
                const jsize rlen = env->GetStringLength(j_read);
                const jsize slen = env->GetStringLength(j_surf);
                const jchar* rchars = env->GetStringChars(j_read, nullptr);
                const jchar* schars = env->GetStringChars(j_surf, nullptr);
                if (!rchars || !schars) {
                    if (rchars) env->ReleaseStringChars(j_read, rchars);
                    if (schars) env->ReleaseStringChars(j_surf, schars);
                    env->DeleteLocalRef(j_read);
                    env->DeleteLocalRef(j_surf);
                    lit_ok = false;
                    break;
                }
                NativeKdc1ClassifiedBundle::LiteralSurfaceOverride item;
                item.slot_idx = static_cast<int32_t>(lit_slots[i]);
                item.node_id = static_cast<int32_t>(lit_nids[i]);
                item.reading.assign(reinterpret_cast<const uint16_t*>(rchars), reinterpret_cast<const uint16_t*>(rchars) + rlen);
                item.surface.assign(reinterpret_cast<const uint16_t*>(schars), reinterpret_cast<const uint16_t*>(schars) + slen);
                lit_overrides.push_back(std::move(item));
                env->ReleaseStringChars(j_read, rchars);
                env->ReleaseStringChars(j_surf, schars);
                env->DeleteLocalRef(j_read);
                env->DeleteLocalRef(j_surf);
            }
            env->ReleaseIntArrayElements(j_lit_slot_indices, lit_slots, JNI_ABORT);
            env->ReleaseIntArrayElements(j_lit_node_ids, lit_nids, JNI_ABORT);
            if (!lit_ok) return 0L;
        }
    }

    jshort* cat_ords = env->GetShortArrayElements(j_slot_cat_ordinals, nullptr);
    if (!cat_ords) return 0L;

    jshort* ov_left = nullptr;
    jshort* ov_right = nullptr;
    size_t ov_pos_cnt = 0;
    bool ok = true;
    if (j_override_left_ids && j_override_right_ids) {
        const jsize ll = env->GetArrayLength(j_override_left_ids);
        const jsize rl = env->GetArrayLength(j_override_right_ids);
        if (ll <= 0 || ll != rl) {
            ok = false;
        } else {
            ov_left = env->GetShortArrayElements(j_override_left_ids, nullptr);
            ov_right = env->GetShortArrayElements(j_override_right_ids, nullptr);
            if (!ov_left || !ov_right) ok = false;
            else ov_pos_cnt = static_cast<size_t>(ll);
        }
    }

    jlong* slot_ov_raw = nullptr;
    std::vector<const NativeSystemDictionary*> slot_ov_ptrs;
    if (ok && j_slot_override_handles) {
        slot_ov_raw = env->GetLongArrayElements(j_slot_override_handles, nullptr);
        if (!slot_ov_raw) {
            ok = false;
        } else {
            slot_ov_ptrs.resize(static_cast<size_t>(num_slots), nullptr);
            for (jsize i = 0; i < num_slots; ++i) {
                slot_ov_ptrs[static_cast<size_t>(i)] =
                    reinterpret_cast<const NativeSystemDictionary*>(slot_ov_raw[i]);
            }
        }
    }

    jbyte* slot_disabled = nullptr;
    if (ok && j_slot_disabled_flags) {
        slot_disabled = env->GetByteArrayElements(j_slot_disabled_flags, nullptr);
        if (!slot_disabled) ok = false;
    }

    const auto* kds2 = reinterpret_cast<const NativeKds2Bundle*>(kds2_handle);
    const uint8_t* shared_left = kds2 ? kds2->sharedLeftBytes() : nullptr;
    const uint8_t* shared_right = kds2 ? kds2->sharedRightBytes() : nullptr;
    const size_t shared_cnt = kds2 ? kds2->sharedPosCount() : 0u;

    NativeKdc1ClassifiedBundle* bundle = nullptr;
    if (ok) {
        bundle = new NativeKdc1ClassifiedBundle();
        ok = bundle->load(
            static_cast<int>(fd),
            static_cast<int64_t>(offset),
            static_cast<int64_t>(length),
            slot_ids_utf8,
            reinterpret_cast<const int16_t*>(cat_ords),
            shared_left,
            shared_right,
            shared_cnt,
            reinterpret_cast<const int16_t*>(ov_left),
            reinterpret_cast<const int16_t*>(ov_right),
            ov_pos_cnt,
            slot_ov_ptrs.empty() ? nullptr : slot_ov_ptrs.data(),
            reinterpret_cast<const uint8_t*>(slot_disabled),
            lit_overrides
        );
        if (!ok) {
            delete bundle;
            bundle = nullptr;
        }
    }

    if (slot_disabled) env->ReleaseByteArrayElements(j_slot_disabled_flags, slot_disabled, JNI_ABORT);
    if (slot_ov_raw) env->ReleaseLongArrayElements(j_slot_override_handles, slot_ov_raw, JNI_ABORT);
    if (ov_left) env->ReleaseShortArrayElements(j_override_left_ids, ov_left, JNI_ABORT);
    if (ov_right) env->ReleaseShortArrayElements(j_override_right_ids, ov_right, JNI_ABORT);
    env->ReleaseShortArrayElements(j_slot_cat_ordinals, cat_ords, JNI_ABORT);

    return reinterpret_cast<jlong>(bundle);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeReleaseKdc1ClassifiedBundle(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    delete reinterpret_cast<NativeKdc1ClassifiedBundle*>(handle);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSetAuxiliaryDictionaries(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong session_handle,
    jlong kds2_handle,
    jlong sys_user_handle,
    jlong kdc1_handle,
    jboolean english_reading_enabled,
    jlong kdc1_mask0,
    jlong kdc1_mask1,
    jlong kdc1_mask2
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(session_handle);
    if (!wrapper || !wrapper->session) return;
    wrapper->session->setAuxiliaryDictionaries(
        reinterpret_cast<const NativeKds2Bundle*>(kds2_handle),
        reinterpret_cast<const NativeSystemDictionary*>(sys_user_handle),
        reinterpret_cast<const NativeKdc1ClassifiedBundle*>(kdc1_handle),
        english_reading_enabled == JNI_TRUE,
        static_cast<uint64_t>(kdc1_mask0),
        static_cast<uint64_t>(kdc1_mask1),
        static_cast<uint64_t>(kdc1_mask2)
    );
}

JNIEXPORT jint JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSessionSyncInputWithNativeFlickTypo(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jcharArray j_input_utf16,
    jboolean j_enable_typo,
    jint j_typo_offset_score,
    jbyteArray j_spatial_present,
    jbyteArray j_spatial_clean_center,
    jfloatArray j_spatial_committed_prob,
    jintArray j_spatial_alt_offsets,
    jcharArray j_spatial_alt_chars,
    jfloatArray j_spatial_alt_probs,
    jintArray j_ext_end_pos,
    jintArray j_ext_spos,
    jshortArray j_ext_len,
    jshortArray j_ext_l,
    jshortArray j_ext_r,
    jintArray j_ext_base_cost,
    jintArray j_ext_flags,
    jintArray j_ext_corr_mask,
    jcharArray j_ext_tango_u16,
    jintArray j_ext_tango_off,
    jintArray j_ext_tango_len,
    jcharArray j_ext_yomi_u16,
    jintArray j_ext_yomi_off,
    jintArray j_ext_yomi_len,
    jshortArray j_ext_cat_ids
) {
    auto* wrapper = reinterpret_cast<JniResidentSession*>(handle);
    if (!wrapper || !wrapper->session || !j_input_utf16) return -1;

    const jsize len = env->GetArrayLength(j_input_utf16);
    if (len < 0) return -1;
    std::vector<uint16_t> input_u16(static_cast<size_t>(len));
    if (len > 0) {
        env->GetCharArrayRegion(j_input_utf16, 0, len, reinterpret_cast<jchar*>(input_u16.data()));
    }

    bool ok = true;
    jbyte* sp_present = nullptr;
    jbyte* sp_clean = nullptr;
    jfloat* sp_committed = nullptr;
    jint* sp_alt_off = nullptr;
    jchar* sp_alt_chars = nullptr;
    jfloat* sp_alt_probs = nullptr;
    std::vector<NativeSpatialPriorSlice> sp_slices;

    if (j_spatial_present && len > 0) {
        if (!j_spatial_clean_center || !j_spatial_committed_prob ||
            !j_spatial_alt_offsets || !j_spatial_alt_chars || !j_spatial_alt_probs ||
            env->GetArrayLength(j_spatial_present) < len ||
            env->GetArrayLength(j_spatial_clean_center) < len ||
            env->GetArrayLength(j_spatial_committed_prob) < len ||
            env->GetArrayLength(j_spatial_alt_offsets) < len + 1) {
            ok = false;
        } else {
            const jsize alt_total = env->GetArrayLength(j_spatial_alt_chars);
            if (alt_total < 0 || env->GetArrayLength(j_spatial_alt_probs) < alt_total) {
                ok = false;
            } else {
                sp_present = env->GetByteArrayElements(j_spatial_present, nullptr);
                sp_clean = env->GetByteArrayElements(j_spatial_clean_center, nullptr);
                sp_committed = env->GetFloatArrayElements(j_spatial_committed_prob, nullptr);
                sp_alt_off = env->GetIntArrayElements(j_spatial_alt_offsets, nullptr);
                if (alt_total > 0) {
                    sp_alt_chars = env->GetCharArrayElements(j_spatial_alt_chars, nullptr);
                    sp_alt_probs = env->GetFloatArrayElements(j_spatial_alt_probs, nullptr);
                }
                if (!sp_present || !sp_clean || !sp_committed || !sp_alt_off ||
                    (alt_total > 0 && (!sp_alt_chars || !sp_alt_probs))) {
                    ok = false;
                } else {
                    sp_slices.resize(static_cast<size_t>(len));
                    for (jsize i = 0; i < len; ++i) {
                        const jint a0 = sp_alt_off[i];
                        const jint a1 = sp_alt_off[i + 1];
                        if (a0 < 0 || a1 < a0 || a1 > alt_total) {
                            ok = false;
                            break;
                        }
                        auto& sl = sp_slices[static_cast<size_t>(i)];
                        sl.present = sp_present[i] != 0;
                        sl.is_clean_center = sp_clean[i] != 0;
                        sl.committed_prob = sp_committed[i];
                        sl.alt_count = static_cast<int32_t>(a1 - a0);
                        sl.alt_chars = (sl.alt_count > 0 && sp_alt_chars)
                            ? reinterpret_cast<const uint16_t*>(sp_alt_chars + a0)
                            : nullptr;
                        sl.alt_probs = (sl.alt_count > 0 && sp_alt_probs)
                            ? (sp_alt_probs + a0)
                            : nullptr;
                    }
                }
            }
        }
    }

    const bool has_ext = j_ext_end_pos != nullptr;
    jint* ext_end_pos = nullptr;
    jint* ext_spos = nullptr;
    jshort* ext_len = nullptr;
    jshort* ext_l = nullptr;
    jshort* ext_r = nullptr;
    jint* ext_base_cost = nullptr;
    jint* ext_flags = nullptr;
    jint* ext_corr_mask = nullptr;
    jchar* ext_tango_u16 = nullptr;
    jint* ext_tango_off = nullptr;
    jint* ext_tango_len = nullptr;
    jchar* ext_yomi_u16 = nullptr;
    jint* ext_yomi_off = nullptr;
    jint* ext_yomi_len = nullptr;
    jshort* ext_cat_ids = nullptr;
    NativeConversionSession::ExternalNodeBatch ext_batch{};
    bool ext_valid = false;
    if (ok && has_ext) {
        if (j_ext_spos && j_ext_len && j_ext_l && j_ext_r && j_ext_base_cost &&
            j_ext_flags && j_ext_corr_mask && j_ext_tango_u16 && j_ext_tango_off &&
            j_ext_tango_len && j_ext_yomi_u16 && j_ext_yomi_off && j_ext_yomi_len) {
            const jsize ext_cnt = env->GetArrayLength(j_ext_end_pos);
            const jsize tango_buf_len = env->GetArrayLength(j_ext_tango_u16);
            const jsize yomi_buf_len = env->GetArrayLength(j_ext_yomi_u16);
            if (ext_cnt < 0 ||
                env->GetArrayLength(j_ext_spos) < ext_cnt ||
                env->GetArrayLength(j_ext_len) < ext_cnt ||
                env->GetArrayLength(j_ext_l) < ext_cnt ||
                env->GetArrayLength(j_ext_r) < ext_cnt ||
                env->GetArrayLength(j_ext_base_cost) < ext_cnt ||
                env->GetArrayLength(j_ext_flags) < ext_cnt ||
                env->GetArrayLength(j_ext_corr_mask) < ext_cnt ||
                env->GetArrayLength(j_ext_tango_off) < ext_cnt ||
                env->GetArrayLength(j_ext_tango_len) < ext_cnt ||
                env->GetArrayLength(j_ext_yomi_off) < ext_cnt ||
                env->GetArrayLength(j_ext_yomi_len) < ext_cnt ||
                (j_ext_cat_ids && env->GetArrayLength(j_ext_cat_ids) < ext_cnt)) {
                ok = false;
            }
            ext_batch.count = static_cast<int32_t>(ext_cnt);
            if (ok) { ext_end_pos = env->GetIntArrayElements(j_ext_end_pos, nullptr); if (!ext_end_pos) ok = false; }
            if (ok) { ext_spos = env->GetIntArrayElements(j_ext_spos, nullptr); if (!ext_spos) ok = false; }
            if (ok) { ext_len = env->GetShortArrayElements(j_ext_len, nullptr); if (!ext_len) ok = false; }
            if (ok) { ext_l = env->GetShortArrayElements(j_ext_l, nullptr); if (!ext_l) ok = false; }
            if (ok) { ext_r = env->GetShortArrayElements(j_ext_r, nullptr); if (!ext_r) ok = false; }
            if (ok) { ext_base_cost = env->GetIntArrayElements(j_ext_base_cost, nullptr); if (!ext_base_cost) ok = false; }
            if (ok) { ext_flags = env->GetIntArrayElements(j_ext_flags, nullptr); if (!ext_flags) ok = false; }
            if (ok) { ext_corr_mask = env->GetIntArrayElements(j_ext_corr_mask, nullptr); if (!ext_corr_mask) ok = false; }
            if (ok) { ext_tango_u16 = env->GetCharArrayElements(j_ext_tango_u16, nullptr); if (!ext_tango_u16) ok = false; }
            if (ok) { ext_tango_off = env->GetIntArrayElements(j_ext_tango_off, nullptr); if (!ext_tango_off) ok = false; }
            if (ok) { ext_tango_len = env->GetIntArrayElements(j_ext_tango_len, nullptr); if (!ext_tango_len) ok = false; }
            if (ok) { ext_yomi_u16 = env->GetCharArrayElements(j_ext_yomi_u16, nullptr); if (!ext_yomi_u16) ok = false; }
            if (ok) { ext_yomi_off = env->GetIntArrayElements(j_ext_yomi_off, nullptr); if (!ext_yomi_off) ok = false; }
            if (ok) { ext_yomi_len = env->GetIntArrayElements(j_ext_yomi_len, nullptr); if (!ext_yomi_len) ok = false; }
            if (ok && j_ext_cat_ids) { ext_cat_ids = env->GetShortArrayElements(j_ext_cat_ids, nullptr); if (!ext_cat_ids) ok = false; }

            if (ok) {
                for (jsize ei = 0; ei < ext_cnt; ++ei) {
                    const int64_t sp = ext_spos[ei];
                    const int64_t ln = ext_len[ei];
                    const int64_t ep = ext_end_pos[ei];
                    if (sp < 0 || ln <= 0 || ep <= 0 || ep > len || sp + ln != ep ||
                        ext_tango_off[ei] < 0 || ext_tango_len[ei] < 0 ||
                        ext_tango_off[ei] > tango_buf_len - ext_tango_len[ei] ||
                        ext_yomi_off[ei] < 0 || ext_yomi_len[ei] < 0 ||
                        ext_yomi_off[ei] > yomi_buf_len - ext_yomi_len[ei]) {
                        ok = false;
                        break;
                    }
                }
            }
            ext_valid = ok;
            if (ext_valid) {
                ext_batch.end_pos = reinterpret_cast<const int32_t*>(ext_end_pos);
                ext_batch.s_pos = reinterpret_cast<const int32_t*>(ext_spos);
                ext_batch.len = reinterpret_cast<const int16_t*>(ext_len);
                ext_batch.l = reinterpret_cast<const int16_t*>(ext_l);
                ext_batch.r = reinterpret_cast<const int16_t*>(ext_r);
                ext_batch.base_cost = reinterpret_cast<const int32_t*>(ext_base_cost);
                ext_batch.flags = reinterpret_cast<const int32_t*>(ext_flags);
                ext_batch.correction_mask = reinterpret_cast<const int32_t*>(ext_corr_mask);
                ext_batch.tango_u16 = reinterpret_cast<const uint16_t*>(ext_tango_u16);
                ext_batch.tango_offsets = reinterpret_cast<const int32_t*>(ext_tango_off);
                ext_batch.tango_lens = reinterpret_cast<const int32_t*>(ext_tango_len);
                ext_batch.yomi_u16 = reinterpret_cast<const uint16_t*>(ext_yomi_u16);
                ext_batch.yomi_offsets = reinterpret_cast<const int32_t*>(ext_yomi_off);
                ext_batch.yomi_lens = reinterpret_cast<const int32_t*>(ext_yomi_len);
                ext_batch.cat_ids = reinterpret_cast<const int16_t*>(ext_cat_ids);
            }
        } else {
            ok = false;
        }
    }

    int64_t s_ns = 0, f_ns = 0;
    const int32_t reused = !ok ? -1 : wrapper->session->setInputWithNativeFlickTypo(
        input_u16.data(),
        static_cast<int32_t>(len),
        j_enable_typo == JNI_TRUE,
        static_cast<int32_t>(j_typo_offset_score),
        sp_slices.empty() ? nullptr : sp_slices.data(),
        ext_valid ? &ext_batch : nullptr,
        &s_ns,
        &f_ns
    );
    wrapper->last_search_ns = s_ns;
    wrapper->last_fwd_ns = f_ns;

    if (ext_end_pos) env->ReleaseIntArrayElements(j_ext_end_pos, ext_end_pos, JNI_ABORT);
    if (ext_spos) env->ReleaseIntArrayElements(j_ext_spos, ext_spos, JNI_ABORT);
    if (ext_len) env->ReleaseShortArrayElements(j_ext_len, ext_len, JNI_ABORT);
    if (ext_l) env->ReleaseShortArrayElements(j_ext_l, ext_l, JNI_ABORT);
    if (ext_r) env->ReleaseShortArrayElements(j_ext_r, ext_r, JNI_ABORT);
    if (ext_base_cost) env->ReleaseIntArrayElements(j_ext_base_cost, ext_base_cost, JNI_ABORT);
    if (ext_flags) env->ReleaseIntArrayElements(j_ext_flags, ext_flags, JNI_ABORT);
    if (ext_corr_mask) env->ReleaseIntArrayElements(j_ext_corr_mask, ext_corr_mask, JNI_ABORT);
    if (ext_tango_u16) env->ReleaseCharArrayElements(j_ext_tango_u16, ext_tango_u16, JNI_ABORT);
    if (ext_tango_off) env->ReleaseIntArrayElements(j_ext_tango_off, ext_tango_off, JNI_ABORT);
    if (ext_tango_len) env->ReleaseIntArrayElements(j_ext_tango_len, ext_tango_len, JNI_ABORT);
    if (ext_yomi_u16) env->ReleaseCharArrayElements(j_ext_yomi_u16, ext_yomi_u16, JNI_ABORT);
    if (ext_yomi_off) env->ReleaseIntArrayElements(j_ext_yomi_off, ext_yomi_off, JNI_ABORT);
    if (ext_yomi_len) env->ReleaseIntArrayElements(j_ext_yomi_len, ext_yomi_len, JNI_ABORT);
    if (ext_cat_ids) env->ReleaseShortArrayElements(j_ext_cat_ids, ext_cat_ids, JNI_ABORT);
    if (sp_alt_probs) env->ReleaseFloatArrayElements(j_spatial_alt_probs, sp_alt_probs, JNI_ABORT);
    if (sp_alt_chars) env->ReleaseCharArrayElements(j_spatial_alt_chars, sp_alt_chars, JNI_ABORT);
    if (sp_alt_off) env->ReleaseIntArrayElements(j_spatial_alt_offsets, sp_alt_off, JNI_ABORT);
    if (sp_committed) env->ReleaseFloatArrayElements(j_spatial_committed_prob, sp_committed, JNI_ABORT);
    if (sp_clean) env->ReleaseByteArrayElements(j_spatial_clean_center, sp_clean, JNI_ABORT);
    if (sp_present) env->ReleaseByteArrayElements(j_spatial_present, sp_present, JNI_ABORT);
    return static_cast<jint>(reused);
}

JNIEXPORT jobjectArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeCollectPostLatticeCandidates(
    JNIEnv* env,
    jobject /* thiz */,
    jlong kds2_handle,
    jlong fallback_sys_dict_handle,
    jlong sys_user_dict_handle,
    jlong kdc1_handle,
    jlong conn_handle,
    jlong mozc_seg_handle,
    jlong sys_ngram_handle,
    jcharArray j_input_utf16,
    jcharArray j_hw_symbol_utf16,
    jlong kdc1_mask0,
    jlong kdc1_mask1,
    jlong kdc1_mask2,
    jint packed_bool_flags,
    jint min_input_len,
    jint system_candidate_limit,
    jint lookahead_count,
    jint aggressiveness
) {
    if (!j_input_utf16) return nullptr;
    const jsize in_len = env->GetArrayLength(j_input_utf16);
    if (in_len <= 0) return nullptr;

    std::vector<uint16_t> in_u16(static_cast<size_t>(in_len));
    env->GetCharArrayRegion(j_input_utf16, 0, in_len, reinterpret_cast<jchar*>(in_u16.data()));

    std::vector<uint16_t> hw_u16;
    const bool has_hw = ((packed_bool_flags >> 15) & 1) != 0 && j_hw_symbol_utf16 != nullptr;
    if (has_hw) {
        const jsize hw_len = env->GetArrayLength(j_hw_symbol_utf16);
        if (hw_len > 0) {
            hw_u16.resize(static_cast<size_t>(hw_len));
            env->GetCharArrayRegion(j_hw_symbol_utf16, 0, hw_len, reinterpret_cast<jchar*>(hw_u16.data()));
        }
    }

    PostLatticeQuery q;
    q.kds2 = reinterpret_cast<const NativeKds2Bundle*>(kds2_handle);
    q.fallback_sys_dict = reinterpret_cast<const NativeSystemDictionary*>(fallback_sys_dict_handle);
    q.sys_user_dict = reinterpret_cast<const NativeSystemDictionary*>(sys_user_dict_handle);
    q.kdc1 = reinterpret_cast<const NativeKdc1ClassifiedBundle*>(kdc1_handle);
    q.conn = reinterpret_cast<const NativeConnectionMatrix*>(conn_handle);
    q.mozc_seg = reinterpret_cast<const NativeMozcSegmenter*>(mozc_seg_handle);
    q.sys_ngram = reinterpret_cast<const NativeSystemNgramDictionary*>(sys_ngram_handle);
    q.input_utf16 = in_u16.data();
    q.input_len = static_cast<int32_t>(in_len);
    q.hw_symbol_utf16 = hw_u16.empty() ? nullptr : hw_u16.data();
    q.hw_symbol_len = static_cast<int32_t>(hw_u16.size());
    q.has_hw_symbol_query = has_hw && !hw_u16.empty();
    q.enabled_kdc1_mask[0] = static_cast<uint64_t>(kdc1_mask0);
    q.enabled_kdc1_mask[1] = static_cast<uint64_t>(kdc1_mask1);
    q.enabled_kdc1_mask[2] = static_cast<uint64_t>(kdc1_mask2);

    q.bunsetsu = ((packed_bool_flags >> 0) & 1) != 0;
    q.omit_sys_pred = ((packed_bool_flags >> 1) & 1) != 0;
    q.classified_pred_only = ((packed_bool_flags >> 2) & 1) != 0;
    q.classified_exact_only = ((packed_bool_flags >> 3) & 1) != 0;
    q.japanese_prediction_enabled = ((packed_bool_flags >> 4) & 1) != 0;
    q.system_dict_enabled = ((packed_bool_flags >> 5) & 1) != 0;
    q.sys_user_dict_enabled = ((packed_bool_flags >> 6) & 1) != 0;
    q.reading_correction_enabled = ((packed_bool_flags >> 7) & 1) != 0;
    q.proverb_enabled = ((packed_bool_flags >> 8) & 1) != 0;
    q.external_mozc_enabled = ((packed_bool_flags >> 9) & 1) != 0;
    q.symbol_emoji_enabled = ((packed_bool_flags >> 10) & 1) != 0;
    q.show_symbol_candidates = ((packed_bool_flags >> 11) & 1) != 0;
    q.show_emoji_candidates = ((packed_bool_flags >> 12) & 1) != 0;
    q.show_emoticon_candidates = ((packed_bool_flags >> 13) & 1) != 0;
    q.english_reading_enabled = ((packed_bool_flags >> 14) & 1) != 0;
    q.cached_yomi_prefix_mask = (static_cast<uint32_t>(packed_bool_flags) >> 16) & 0xFFFFu;

    q.min_input_len = static_cast<int32_t>(min_input_len);
    q.system_candidate_limit = static_cast<int32_t>(system_candidate_limit);
    q.lookahead_count = static_cast<int32_t>(lookahead_count);
    q.aggressiveness = static_cast<int32_t>(aggressiveness);

    thread_local PostLatticeOutput tl_out;
    collectPostLatticeCandidates(q, tl_out);
    jclass obj_cls = g_object_cls ? g_object_cls : env->FindClass("java/lang/Object");
    if (!obj_cls || env->ExceptionCheck()) {
        if (!g_object_cls && obj_cls) env->DeleteLocalRef(obj_cls);
        return nullptr;
    }
    if (tl_out.cand_meta.empty() && tl_out.matched_yomi_prefix_mask == 0u) {
        jobjectArray empty_ret = env->NewObjectArray(0, obj_cls, nullptr);
        if (!empty_ret || env->ExceptionCheck()) {
            if (empty_ret) env->DeleteLocalRef(empty_ret);
            if (!g_object_cls) env->DeleteLocalRef(obj_cls);
            return nullptr;
        }
        if (!g_object_cls) env->DeleteLocalRef(obj_cls);
        if (tl_out.surface_u16.capacity() > 32768u || tl_out.cand_meta.capacity() > 16384u) {
            tl_out = PostLatticeOutput();
        }
        return empty_ret;
    }
    tl_out.cand_meta.push_back(static_cast<int32_t>(tl_out.matched_yomi_prefix_mask));

    bool ok = true;
    jcharArray j_surf_u16 = env->NewCharArray(static_cast<jsize>(tl_out.surface_u16.size()));
    if (!j_surf_u16 || env->ExceptionCheck()) ok = false;
    jintArray j_surf_off = ok ? env->NewIntArray(static_cast<jsize>(tl_out.surface_offsets.size())) : nullptr;
    if (ok && (!j_surf_off || env->ExceptionCheck())) ok = false;

    jcharArray j_yomi_u16 = nullptr;
    jintArray j_yomi_off = nullptr;
    if (ok && !tl_out.yomi_u16.empty()) {
        j_yomi_u16 = env->NewCharArray(static_cast<jsize>(tl_out.yomi_u16.size()));
        if (!j_yomi_u16 || env->ExceptionCheck()) ok = false;
        if (ok) {
            j_yomi_off = env->NewIntArray(static_cast<jsize>(tl_out.yomi_offsets.size()));
            if (!j_yomi_off || env->ExceptionCheck()) ok = false;
        }
    }

    jintArray j_meta = ok ? env->NewIntArray(static_cast<jsize>(tl_out.cand_meta.size())) : nullptr;
    if (ok && (!j_meta || env->ExceptionCheck())) ok = false;

    jintArray j_cat_off = nullptr;
    jintArray j_cat_ord = nullptr;
    if (ok && !tl_out.cat_ordinals.empty()) {
        j_cat_off = env->NewIntArray(static_cast<jsize>(tl_out.cat_offsets.size()));
        if (!j_cat_off || env->ExceptionCheck()) ok = false;
        if (ok) {
            j_cat_ord = env->NewIntArray(static_cast<jsize>(tl_out.cat_ordinals.size()));
            if (!j_cat_ord || env->ExceptionCheck()) ok = false;
        }
    }

    if (ok) {
        if (!tl_out.surface_u16.empty()) {
            env->SetCharArrayRegion(j_surf_u16, 0, static_cast<jsize>(tl_out.surface_u16.size()),
                                    reinterpret_cast<const jchar*>(tl_out.surface_u16.data()));
        }
        env->SetIntArrayRegion(j_surf_off, 0, static_cast<jsize>(tl_out.surface_offsets.size()),
                               reinterpret_cast<const jint*>(tl_out.surface_offsets.data()));
        if (j_yomi_u16 && j_yomi_off) {
            env->SetCharArrayRegion(j_yomi_u16, 0, static_cast<jsize>(tl_out.yomi_u16.size()),
                                    reinterpret_cast<const jchar*>(tl_out.yomi_u16.data()));
            env->SetIntArrayRegion(j_yomi_off, 0, static_cast<jsize>(tl_out.yomi_offsets.size()),
                                   reinterpret_cast<const jint*>(tl_out.yomi_offsets.data()));
        }
        env->SetIntArrayRegion(j_meta, 0, static_cast<jsize>(tl_out.cand_meta.size()),
                               reinterpret_cast<const jint*>(tl_out.cand_meta.data()));
        if (j_cat_off && j_cat_ord) {
            env->SetIntArrayRegion(j_cat_off, 0, static_cast<jsize>(tl_out.cat_offsets.size()),
                                   reinterpret_cast<const jint*>(tl_out.cat_offsets.data()));
            env->SetIntArrayRegion(j_cat_ord, 0, static_cast<jsize>(tl_out.cat_ordinals.size()),
                                   reinterpret_cast<const jint*>(tl_out.cat_ordinals.data()));
        }
    }

    jobjectArray ret = nullptr;
    if (ok) {
        ret = env->NewObjectArray(7, obj_cls, nullptr);
        if (!ret || env->ExceptionCheck()) {
            if (ret) {
                env->DeleteLocalRef(ret);
                ret = nullptr;
            }
        } else {
            env->SetObjectArrayElement(ret, 0, j_surf_u16);
            env->SetObjectArrayElement(ret, 1, j_surf_off);
            env->SetObjectArrayElement(ret, 2, j_yomi_u16);
            env->SetObjectArrayElement(ret, 3, j_yomi_off);
            env->SetObjectArrayElement(ret, 4, j_meta);
            env->SetObjectArrayElement(ret, 5, j_cat_off);
            env->SetObjectArrayElement(ret, 6, j_cat_ord);
        }
    }

    if (j_surf_u16) env->DeleteLocalRef(j_surf_u16);
    if (j_surf_off) env->DeleteLocalRef(j_surf_off);
    if (j_yomi_u16) env->DeleteLocalRef(j_yomi_u16);
    if (j_yomi_off) env->DeleteLocalRef(j_yomi_off);
    if (j_meta) env->DeleteLocalRef(j_meta);
    if (j_cat_off) env->DeleteLocalRef(j_cat_off);
    if (j_cat_ord) env->DeleteLocalRef(j_cat_ord);
    if (!g_object_cls) env->DeleteLocalRef(obj_cls);

    if (tl_out.surface_u16.capacity() > 32768u || tl_out.cand_meta.capacity() > 16384u) {
        tl_out = PostLatticeOutput();
    }
    return ret;
}

} // extern "C"
