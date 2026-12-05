#include "converter_native.h"
#include "louds_native.h"

#include <jni.h>

#include <cstdint>
#include <vector>
#if defined(__ANDROID__)
#include <dlfcn.h>
#include <malloc.h>
#endif

namespace {

using namespace converter_native;

} // namespace

extern "C" {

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
JNIEXPORT jintArray JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_native_1engine_ConverterNativeBridge_nativeSolveViterbiAStar(
    JNIEnv* env,
    jobject /* thiz */,
    jlong conn_handle,
    jlong lex_handle,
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

    jint params[12];
    env->GetIntArrayRegion(j_params, 0, 12, params);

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
    jclass obj_cls = env->FindClass("java/lang/Object");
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
    env->DeleteLocalRef(obj_cls);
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
