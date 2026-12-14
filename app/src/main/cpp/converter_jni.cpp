#include "converter_native.h"
#include "louds_native.h"
#include "session_native.h"
#include "system_ngram_native.h"

#include <jni.h>

#include <cstdint>
#include <memory>
#include <vector>
#if defined(__ANDROID__)
#include <dlfcn.h>
#include <malloc.h>
#endif

namespace {

using namespace converter_native;

jclass g_object_cls = nullptr;
jclass g_string_cls = nullptr;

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
    return JNI_VERSION_1_6;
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
    jshort* costs = env->GetShortArrayElements(j_costs, nullptr);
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
    jintArray j_ngram_rules_flat
) {
    auto* conn = reinterpret_cast<const NativeConnectionMatrix*>(conn_handle);
    if (!conn || !j_params || !j_pos_offsets || !j_node_l) return nullptr;

    auto* lex = reinterpret_cast<const NativeLexicalScorer*>(lex_handle);
    auto* mozc_seg = reinterpret_cast<const NativeMozcSegmenter*>(mozc_segmenter_handle);

    const jsize params_len = env->GetArrayLength(j_params);
    jint params[14] = {0};
    const jsize copy_params = (params_len < 14) ? params_len : 14;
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

    LatticeOutput out;
    const bool ok = solveViterbiAStar(in, out);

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

    jint p[8];
    env->GetIntArrayRegion(j_params, 0, 8, p);
    const jsize input_len = env->GetArrayLength(j_input);

    jchar* input_ptr = env->GetCharArrayElements(j_input, nullptr);
    jbyte* skip_ptr = j_omission_skip ? env->GetByteArrayElements(j_omission_skip, nullptr) : nullptr;
    jint* toff_ptr = j_typo_offsets ? env->GetIntArrayElements(j_typo_offsets, nullptr) : nullptr;
    jchar* tch_ptr = j_typo_ch ? env->GetCharArrayElements(j_typo_ch, nullptr) : nullptr;
    jint* tpk_ptr = j_typo_packed ? env->GetIntArrayElements(j_typo_packed, nullptr) : nullptr;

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

    SystemGraphSearchOutput out;
    dict->searchSystemGraph(in, out);

    env->ReleaseCharArrayElements(j_input, input_ptr, JNI_ABORT);
    if (skip_ptr) env->ReleaseByteArrayElements(j_omission_skip, skip_ptr, JNI_ABORT);
    if (toff_ptr) env->ReleaseIntArrayElements(j_typo_offsets, toff_ptr, JNI_ABORT);
    if (tch_ptr) env->ReleaseCharArrayElements(j_typo_ch, tch_ptr, JNI_ABORT);
    if (tpk_ptr) env->ReleaseIntArrayElements(j_typo_packed, tpk_ptr, JNI_ABORT);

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

    jintArray j_meta = env->NewIntArray(static_cast<jsize>(meta_len));
    jcharArray j_utf16 = env->NewCharArray(static_cast<jsize>(out.utf16_buf.size()));
    jclass obj_cls = g_object_cls ? g_object_cls : env->FindClass("java/lang/Object");
    if (!j_meta || !j_utf16 || !obj_cls) return nullptr;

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
    if (!ret) return nullptr;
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
    jintArray j_ngram_word_classes
) {
    auto* dict = reinterpret_cast<const NativeSystemDictionary*>(dict_handle);
    auto* conn = reinterpret_cast<const NativeConnectionMatrix*>(conn_handle);
    if (!dict || !conn) return 0L;
    auto* lex = reinterpret_cast<const NativeLexicalScorer*>(lex_handle);
    auto* vocab = reinterpret_cast<const NativeLexicalVocab*>(vocab_handle);
    auto* mozc = reinterpret_cast<const NativeMozcSegmenter*>(mozc_segmenter_handle);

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
                    if (ext_tango_off[ei] < 0 || ext_tango_len[ei] < 0 ||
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

    env->ReleaseIntArrayElements(j_spos, spos, JNI_ABORT);
    env->ReleaseShortArrayElements(j_len, len, JNI_ABORT);
    env->ReleaseShortArrayElements(j_l, l, JNI_ABORT);
    env->ReleaseShortArrayElements(j_r, r, JNI_ABORT);
    env->ReleaseIntArrayElements(j_base_cost, base_cost, JNI_ABORT);
    env->ReleaseIntArrayElements(j_flags, flags, JNI_ABORT);
    env->ReleaseIntArrayElements(j_corr_mask, corr_mask, JNI_ABORT);
    env->ReleaseCharArrayElements(j_tango_u16, tango_u16, JNI_ABORT);
    env->ReleaseIntArrayElements(j_tango_off, tango_off, JNI_ABORT);
    env->ReleaseIntArrayElements(j_tango_len, tango_len, JNI_ABORT);
    env->ReleaseCharArrayElements(j_yomi_u16, yomi_u16, JNI_ABORT);
    env->ReleaseIntArrayElements(j_yomi_off, yomi_off, JNI_ABORT);
    env->ReleaseIntArrayElements(j_yomi_len, yomi_len, JNI_ABORT);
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
    jboolean collect_chunk_lattice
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
        collect_chunk_lattice == JNI_TRUE
    );
    if (res.cancelled) {
        res.shrinkIfOversized();
        return nullptr;
    }

    const jsize count = static_cast<jsize>(res.costs.size());
    jclass str_cls = g_string_cls ? g_string_cls : env->FindClass("java/lang/String");
    if (!str_cls || env->ExceptionCheck()) {
        if (!g_string_cls && str_cls) env->DeleteLocalRef(str_cls);
        res.shrinkIfOversized();
        return nullptr;
    }
    jclass obj_cls = g_object_cls ? g_object_cls : env->FindClass("java/lang/Object");
    if (!obj_cls || env->ExceptionCheck()) {
        if (!g_string_cls) env->DeleteLocalRef(str_cls);
        if (!g_object_cls && obj_cls) env->DeleteLocalRef(obj_cls);
        res.shrinkIfOversized();
        return nullptr;
    }

    bool ok = true;
    jobjectArray j_surfaces = nullptr;
    jobjectArray j_yomis = nullptr;
    jintArray j_meta = nullptr;
    jintArray j_splits = nullptr;
    jobjectArray j_segs_pack = nullptr;
    jlongArray j_stats = nullptr;
    jintArray j_unique_splits = nullptr;
    jintArray j_cand_cats = nullptr;
    jobjectArray j_chunk_lattice = nullptr;
    jobjectArray ret = nullptr;

    j_surfaces = env->NewObjectArray(count, str_cls, nullptr);
    if (!j_surfaces || env->ExceptionCheck()) ok = false;
    if (ok) {
        j_yomis = env->NewObjectArray(count, str_cls, nullptr);
        if (!j_yomis || env->ExceptionCheck()) ok = false;
    }
    if (ok) {
        j_meta = env->NewIntArray(count * 5);
        if (!j_meta || env->ExceptionCheck()) ok = false;
    }

    if (ok) {
        std::vector<jint> meta(static_cast<size_t>(count) * 5u);
        for (jsize i = 0; i < count; ++i) {
            const int32_t s0 = res.surface_offsets[static_cast<size_t>(i)];
            const int32_t s1 = res.surface_offsets[static_cast<size_t>(i + 1)];
            jstring s = env->NewString(reinterpret_cast<const jchar*>(res.surface_u16.data() + s0), static_cast<jsize>(s1 - s0));
            if (!s || env->ExceptionCheck()) {
                if (s) env->DeleteLocalRef(s);
                ok = false;
                break;
            }
            env->SetObjectArrayElement(j_surfaces, i, s);
            env->DeleteLocalRef(s);

            const int32_t y0 = res.yomi_offsets[static_cast<size_t>(i)];
            const int32_t y1 = res.yomi_offsets[static_cast<size_t>(i + 1)];
            jstring y = env->NewString(reinterpret_cast<const jchar*>(res.yomi_u16.data() + y0), static_cast<jsize>(y1 - y0));
            if (!y || env->ExceptionCheck()) {
                if (y) env->DeleteLocalRef(y);
                ok = false;
                break;
            }
            env->SetObjectArrayElement(j_yomis, i, y);
            env->DeleteLocalRef(y);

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
            // Bit 0: tailIncomplete, Bit 1: systemNgramMatched (bit 0 of sys_flags), Bit 2: standaloneUnigramMatched (bit 1 of sys_flags)
            const jint sys_hit_bits = (static_cast<jint>(sys_flags & 3u) << 1);
            meta[static_cast<size_t>(i) * 5u + 4u] = tail_inc_bit | sys_hit_bits;
        }
        if (ok && count > 0) {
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
        const jsize bounds_len = static_cast<jsize>(res.cand_seg_offsets.size()) + total_segs * 3;
        jintArray j_bounds = env->NewIntArray(bounds_len);
        jobjectArray j_seg_strs = nullptr;
        if (!j_bounds || env->ExceptionCheck()) {
            ok = false;
        } else {
            j_seg_strs = env->NewObjectArray(total_segs, str_cls, nullptr);
            if (!j_seg_strs || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            env->SetIntArrayRegion(j_bounds, 0, static_cast<jsize>(res.cand_seg_offsets.size()),
                                   reinterpret_cast<const jint*>(res.cand_seg_offsets.data()));
            if (total_segs > 0) {
                const jsize off1 = static_cast<jsize>(res.cand_seg_offsets.size());
                env->SetIntArrayRegion(j_bounds, off1, total_segs, reinterpret_cast<const jint*>(res.seg_spos.data()));
                env->SetIntArrayRegion(j_bounds, off1 + total_segs, total_segs, reinterpret_cast<const jint*>(res.seg_epos.data()));
                env->SetIntArrayRegion(j_bounds, off1 + total_segs * 2, total_segs, reinterpret_cast<const jint*>(res.seg_lr.data()));
                for (jsize si = 0; si < total_segs; ++si) {
                    const int32_t t0 = res.seg_tango_offsets[static_cast<size_t>(si)];
                    const int32_t t1 = res.seg_tango_offsets[static_cast<size_t>(si + 1)];
                    jstring ts = env->NewString(reinterpret_cast<const jchar*>(res.seg_tango_u16.data() + t0), static_cast<jsize>(t1 - t0));
                    if (!ts || env->ExceptionCheck()) {
                        if (ts) env->DeleteLocalRef(ts);
                        ok = false;
                        break;
                    }
                    env->SetObjectArrayElement(j_seg_strs, si, ts);
                    env->DeleteLocalRef(ts);
                }
            }
        }
        if (ok) {
            j_segs_pack = env->NewObjectArray(2, obj_cls, nullptr);
            if (!j_segs_pack || env->ExceptionCheck()) {
                ok = false;
            } else {
                env->SetObjectArrayElement(j_segs_pack, 0, j_bounds);
                env->SetObjectArrayElement(j_segs_pack, 1, j_seg_strs);
            }
        }
        if (j_bounds) env->DeleteLocalRef(j_bounds);
        if (j_seg_strs) env->DeleteLocalRef(j_seg_strs);
    }

    if (ok) {
        j_stats = env->NewLongArray(5);
        if (!j_stats || env->ExceptionCheck()) {
            ok = false;
        } else {
            jlong stats[5] = {
                static_cast<jlong>(wrapper->last_search_ns),
                static_cast<jlong>(wrapper->last_fwd_ns),
                static_cast<jlong>(res.solve_ns),
                static_cast<jlong>(res.confluence_pos),
                static_cast<jlong>(wrapper->session->residentMemoryBytes())
            };
            env->SetLongArrayRegion(j_stats, 0, 5, stats);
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
        jobjectArray j_cl_surfs = nullptr;
        jobjectArray j_cl_yomis = nullptr;
        jintArray j_cl_meta = nullptr;
        jintArray j_cl_cats = nullptr;
        if (!j_cl_offsets || env->ExceptionCheck()) ok = false;
        if (ok) {
            j_cl_surfs = env->NewObjectArray(cl_total, str_cls, nullptr);
            if (!j_cl_surfs || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_cl_yomis = env->NewObjectArray(cl_total, str_cls, nullptr);
            if (!j_cl_yomis || env->ExceptionCheck()) ok = false;
        }
        if (ok) {
            j_cl_meta = env->NewIntArray(static_cast<jsize>(cl.cand_meta.size()));
            if (!j_cl_meta || env->ExceptionCheck()) ok = false;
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
            if (!cl.cand_meta.empty()) {
                env->SetIntArrayRegion(j_cl_meta, 0, static_cast<jsize>(cl.cand_meta.size()),
                                       reinterpret_cast<const jint*>(cl.cand_meta.data()));
            }
            for (jsize ci = 0; ci < cl_total; ++ci) {
                const int32_t s0 = cl.surface_offsets[static_cast<size_t>(ci)];
                const int32_t s1 = cl.surface_offsets[static_cast<size_t>(ci + 1)];
                jstring cs = env->NewString(reinterpret_cast<const jchar*>(cl.surface_u16.data() + s0), static_cast<jsize>(s1 - s0));
                if (!cs || env->ExceptionCheck()) {
                    if (cs) env->DeleteLocalRef(cs);
                    ok = false;
                    break;
                }
                env->SetObjectArrayElement(j_cl_surfs, ci, cs);
                env->DeleteLocalRef(cs);

                const int32_t y0 = cl.yomi_offsets[static_cast<size_t>(ci)];
                const int32_t y1 = cl.yomi_offsets[static_cast<size_t>(ci + 1)];
                jstring cy = env->NewString(reinterpret_cast<const jchar*>(cl.yomi_u16.data() + y0), static_cast<jsize>(y1 - y0));
                if (!cy || env->ExceptionCheck()) {
                    if (cy) env->DeleteLocalRef(cy);
                    ok = false;
                    break;
                }
                env->SetObjectArrayElement(j_cl_yomis, ci, cy);
                env->DeleteLocalRef(cy);
            }
        }
        if (ok) {
            j_chunk_lattice = env->NewObjectArray(5, obj_cls, nullptr);
            if (!j_chunk_lattice || env->ExceptionCheck()) {
                ok = false;
            } else {
                env->SetObjectArrayElement(j_chunk_lattice, 0, j_cl_offsets);
                env->SetObjectArrayElement(j_chunk_lattice, 1, j_cl_surfs);
                env->SetObjectArrayElement(j_chunk_lattice, 2, j_cl_yomis);
                env->SetObjectArrayElement(j_chunk_lattice, 3, j_cl_meta);
                env->SetObjectArrayElement(j_chunk_lattice, 4, j_cl_cats);
            }
        }
        if (j_cl_offsets) env->DeleteLocalRef(j_cl_offsets);
        if (j_cl_surfs) env->DeleteLocalRef(j_cl_surfs);
        if (j_cl_yomis) env->DeleteLocalRef(j_cl_yomis);
        if (j_cl_meta) env->DeleteLocalRef(j_cl_meta);
        if (j_cl_cats) env->DeleteLocalRef(j_cl_cats);
    }

    if (ok) {
        ret = env->NewObjectArray(9, obj_cls, nullptr);
        if (!ret || env->ExceptionCheck()) {
            if (ret) {
                env->DeleteLocalRef(ret);
                ret = nullptr;
            }
        } else {
            env->SetObjectArrayElement(ret, 0, j_surfaces);
            env->SetObjectArrayElement(ret, 1, j_yomis);
            env->SetObjectArrayElement(ret, 2, j_meta);
            env->SetObjectArrayElement(ret, 3, j_splits);
            env->SetObjectArrayElement(ret, 4, j_segs_pack);
            env->SetObjectArrayElement(ret, 5, j_stats);
            env->SetObjectArrayElement(ret, 6, j_unique_splits);
            env->SetObjectArrayElement(ret, 7, j_cand_cats);
            env->SetObjectArrayElement(ret, 8, j_chunk_lattice);
        }
    }
    if (j_surfaces) env->DeleteLocalRef(j_surfaces);
    if (j_yomis) env->DeleteLocalRef(j_yomis);
    if (j_meta) env->DeleteLocalRef(j_meta);
    if (j_splits) env->DeleteLocalRef(j_splits);
    if (j_segs_pack) env->DeleteLocalRef(j_segs_pack);
    if (j_stats) env->DeleteLocalRef(j_stats);
    if (j_unique_splits) env->DeleteLocalRef(j_unique_splits);
    if (j_cand_cats) env->DeleteLocalRef(j_cand_cats);
    if (j_chunk_lattice) env->DeleteLocalRef(j_chunk_lattice);
    if (!g_string_cls) env->DeleteLocalRef(str_cls);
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

} // extern "C"
