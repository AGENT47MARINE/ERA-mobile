// JNI bridge to llama.cpp for the :ml process (PLAN.md §7, SYSTEM-DESIGN.md §2.3).
// One model per handle; the Kotlin side keeps at most one generative model loaded. Prompts and replies are never
// logged: llama.cpp's own log is passed on at warning level and above only, and it carries no prompt text.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include <vector>

#include "llama.h"
#include "json-schema-to-grammar.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "era-llm"

namespace {

struct Handle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_batch_ext * batch = nullptr;
    mtmd_context * mctx = nullptr;                     // pictures and/or sound, when loaded with an mmproj
    std::vector<llama_adapter_lora *> loras;           // specialist adapters, applied at scale 1.0 (reel pipeline design §6.4)
    std::atomic<bool> cancel{false};
};

void log_cb(ggml_log_level level, const char * text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_write(level >= GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, TAG, text);
}

bool abort_cb(void * data) { return static_cast<Handle *>(data)->cancel.load(); }

std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// The JVM's modified UTF-8 rejects some byte sequences; build the String from bytes as UTF-8 instead.
jstring to_jstring(JNIEnv * env, const std::string & s) {
    jbyteArray bytes = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    jclass cls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    jstring utf8 = env->NewStringUTF("UTF-8");
    auto out = (jstring) env->NewObject(cls, ctor, bytes, utf8);
    env->DeleteLocalRef(bytes); env->DeleteLocalRef(utf8); env->DeleteLocalRef(cls);
    return out;
}

std::string err(const std::string & code) { return "{\"error\":\"" + code + "\"}"; }

// The model's own chat template around one user message; the raw prompt when the template isn't a built-in one.
std::string chat(const llama_model * model, const std::string & prompt) {
    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (!tmpl) return prompt;
    llama_chat_message msg{"user", prompt.c_str()};
    std::vector<char> buf(prompt.size() * 2 + 1024);
    int32_t n = llama_chat_apply_template(tmpl, &msg, 1, true, buf.data(), (int32_t) buf.size());
    if (n < 0) return prompt;
    if (n > (int32_t) buf.size()) { buf.resize(n); n = llama_chat_apply_template(tmpl, &msg, 1, true, buf.data(), (int32_t) buf.size()); }
    return std::string(buf.data(), n);
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text) {
    int32_t n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, true, true);
    std::vector<llama_token> out(n);
    if (llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), out.data(), n, true, true) < 0) out.clear();
    return out;
}

void fill(llama_batch_ext * batch, const llama_token * tokens, int32_t n, llama_pos pos0, bool last_out) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n; i++) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = pos0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    if (last_out) llama_batch_ext_set_output_logits(batch, n - 1, true);
}


// Strict JSON for [schema] (via a grammar; empty: free text), greedy decoding, or {"error": ...}.
// [feed] puts the prompt into the context and returns the next position, or -1 with an error code.
template <typename Feed>
std::string run(Handle * h, const std::string & schema, int32_t max_tokens, Feed feed) {
    h->cancel.store(false);
    const llama_vocab * vocab = llama_model_get_vocab(h->model);
    std::string grammar;
    if (!schema.empty()) {
        try {
            common_json js = common_json::parse_no_throw(schema);
            if (js.is_discarded()) return err("bad_schema");
            grammar = json_schema_to_grammar(js);
        } catch (...) { return err("bad_schema"); }
    }
    llama_memory_clear(llama_get_memory(h->ctx), true);
    std::string code;
    llama_pos pos = feed(code);
    if (pos < 0) return err(code.empty() ? "decode_failed" : code);
    if (pos + max_tokens > (int32_t) llama_n_ctx(h->ctx)) return err("prompt_too_long");

    auto sp = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sp);
    if (!grammar.empty()) {
        llama_sampler * g = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (!g) { llama_sampler_free(smpl); return err("bad_grammar"); }
        llama_sampler_chain_add(smpl, g);
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());   // models propose, code decides: no randomness
    std::string out;
    bool ok = true;
    for (int32_t k = 0; ok && k < max_tokens; k++) {
        const llama_token t = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(vocab, t)) break;
        char piece[256];
        const int32_t len = llama_token_to_piece(vocab, t, piece, sizeof(piece), 0, false);
        if (len > 0) out.append(piece, len);
        fill(h->batch, &t, 1, pos++, true);
        ok = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch) == 0;
    }
    llama_sampler_free(smpl);
    if (h->cancel.load()) return err("cancelled");
    if (!ok) return err("decode_failed");
    return out;
}

Handle * open_model(const std::string & path, int n_ctx, int n_threads) {
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;                                   // CPU only in v1 (PLAN.md §7)
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return nullptr;
    auto cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = 512; cp.n_ubatch = 512;
    cp.n_threads = n_threads; cp.n_threads_batch = n_threads;
    auto * h = new Handle();
    h->model = model;
    h->ctx = llama_init_from_model(model, cp);
    if (!h->ctx) { llama_model_free(model); delete h; return nullptr; }
    llama_set_abort_callback(h->ctx, abort_cb, h);
    h->batch = llama_batch_ext_init(h->ctx);
    return h;
}

void close_handle(Handle * h) {
    if (!h) return;
    if (h->mctx) mtmd_free(h->mctx);
    for (auto * a : h->loras) llama_adapter_lora_free(a);
    if (h->batch) llama_batch_ext_free(h->batch);
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL Java_app_era_models_Llama_nativeInit(JNIEnv *, jclass) {
    llama_log_set(log_cb, nullptr);
    mtmd_helper_log_set(log_cb, nullptr);
    llama_backend_init();
}

JNIEXPORT jlong JNICALL Java_app_era_models_Llama_nativeLoad(JNIEnv * env, jclass, jstring path, jint n_ctx, jint n_threads) {
    return reinterpret_cast<jlong>(open_model(jstr(env, path), n_ctx, n_threads));
}

// A model with an optional picture/sound projector (mmproj) and optional LoRA adapters (reel pipeline design §6.3).
JNIEXPORT jlong JNICALL Java_app_era_models_Llama_nativeLoadSet(JNIEnv * env, jclass, jstring path, jstring jmmproj, jobjectArray jloras,
                                                                jint n_ctx, jint n_threads) {
    Handle * h = open_model(jstr(env, path), n_ctx, n_threads);
    if (!h) return 0;
    const std::string mmproj = jstr(env, jmmproj);
    if (!mmproj.empty()) {
        auto mp = mtmd_context_params_default();
        mp.use_gpu = false;
        mp.n_threads = n_threads;
        mp.print_timings = false;
        mp.warmup = false;
        h->mctx = mtmd_init_from_file(mmproj.c_str(), h->model, mp);
        if (!h->mctx) { close_handle(h); return 0; }
    }
    const jsize n = jloras ? env->GetArrayLength(jloras) : 0;
    for (jsize i = 0; i < n; i++) {
        auto js = (jstring) env->GetObjectArrayElement(jloras, i);
        llama_adapter_lora * a = llama_adapter_lora_init(h->model, jstr(env, js).c_str());
        env->DeleteLocalRef(js);
        if (!a) { close_handle(h); return 0; }
        h->loras.push_back(a);
    }
    if (!h->loras.empty()) {
        std::vector<float> scales(h->loras.size(), 1.0f);
        if (llama_set_adapters_lora(h->ctx, h->loras.data(), h->loras.size(), scales.data()) != 0) { close_handle(h); return 0; }
    }
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jboolean JNICALL Java_app_era_models_Llama_nativeHasVision(JNIEnv *, jclass, jlong ptr) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    return h && h->mctx && mtmd_support_vision(h->mctx);
}

JNIEXPORT jboolean JNICALL Java_app_era_models_Llama_nativeHasAudio(JNIEnv *, jclass, jlong ptr) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    return h && h->mctx && mtmd_support_audio(h->mctx);
}

JNIEXPORT void JNICALL Java_app_era_models_Llama_nativeCancel(JNIEnv *, jclass, jlong ptr) {
    if (ptr) reinterpret_cast<Handle *>(ptr)->cancel.store(true);
}

JNIEXPORT jstring JNICALL Java_app_era_models_Llama_nativeGenerate(JNIEnv * env, jclass, jlong ptr, jstring jprompt, jstring jschema, jint max_tokens) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return to_jstring(env, err("not_loaded"));
    const std::string prompt = jstr(env, jprompt);
    return to_jstring(env, run(h, jstr(env, jschema), max_tokens, [&](std::string & code) -> llama_pos {
        const std::vector<llama_token> tokens = tokenize(llama_model_get_vocab(h->model), chat(h->model, prompt));
        if (tokens.empty()) { code = "tokenize_failed"; return -1; }
        if ((int32_t) tokens.size() >= (int32_t) llama_n_ctx(h->ctx)) { code = "prompt_too_long"; return -1; }
        const int32_t n_batch = (int32_t) llama_n_batch(h->ctx);
        llama_pos pos = 0;
        for (size_t i = 0; i < tokens.size(); i += n_batch) {
            const int32_t n = (int32_t) std::min<size_t>(n_batch, tokens.size() - i);
            fill(h->batch, tokens.data() + i, n, pos, i + n == tokens.size());
            if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch) != 0) return -1;
            pos += n;
        }
        return pos;
    }));
}

// Pictures (JPEG/PNG) and/or sound (WAV) held in memory, one media marker per item at the front of the prompt, in order.
JNIEXPORT jstring JNICALL Java_app_era_models_Llama_nativeGenerateMedia(JNIEnv * env, jclass, jlong ptr, jstring jprompt, jstring jschema,
                                                                        jint max_tokens, jobjectArray jmedia) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return to_jstring(env, err("not_loaded"));
    if (!h->mctx) return to_jstring(env, err("no_mmproj"));
    std::vector<mtmd_bitmap *> bitmaps;
    auto free_all = [&]() { for (auto * b : bitmaps) mtmd_bitmap_free(b); };
    const jsize n = jmedia ? env->GetArrayLength(jmedia) : 0;
    std::string prompt;
    for (jsize i = 0; i < n; i++) {
        auto arr = (jbyteArray) env->GetObjectArrayElement(jmedia, i);
        const jsize len = env->GetArrayLength(arr);
        std::vector<unsigned char> buf((size_t) len);
        env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte *>(buf.data()));
        env->DeleteLocalRef(arr);
        auto w = mtmd_helper_bitmap_init_from_buf(h->mctx, buf.data(), buf.size(), false, mtmd_helper_init_opt_default());
        if (!w.bitmap) { free_all(); return to_jstring(env, err("media_unreadable")); }
        bitmaps.push_back(w.bitmap);
        prompt += mtmd_default_marker();
        prompt += "\n";
    }
    prompt += jstr(env, jprompt);
    const std::string templated = chat(h->model, prompt);
    std::string out = run(h, jstr(env, jschema), max_tokens, [&](std::string & code) -> llama_pos {
        mtmd_input_chunks * chunks = mtmd_input_chunks_init();
        mtmd_input_text text{templated.c_str(), templated.size(), true, true};
        const int32_t t = mtmd_tokenize(h->mctx, chunks, &text, const_cast<const mtmd_bitmap **>(bitmaps.data()), bitmaps.size());
        if (t != 0) { mtmd_input_chunks_free(chunks); code = t == 1 ? "media_count" : "media_unreadable"; return -1; }
        if ((int32_t) mtmd_helper_get_n_pos(chunks) >= (int32_t) llama_n_ctx(h->ctx)) { mtmd_input_chunks_free(chunks); code = "prompt_too_long"; return -1; }
        llama_pos next = 0;
        const int32_t r = mtmd_helper_eval_chunks(h->mctx, h->ctx, chunks, 0, 0, (int32_t) llama_n_batch(h->ctx), true, &next);
        mtmd_input_chunks_free(chunks);
        return r == 0 ? next : -1;
    });
    free_all();
    return to_jstring(env, out);
}

JNIEXPORT void JNICALL Java_app_era_models_Llama_nativeFree(JNIEnv *, jclass, jlong ptr) {
    close_handle(reinterpret_cast<Handle *>(ptr));
}

}  // extern "C"
