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

#define TAG "era-llm"

namespace {

struct Handle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_batch_ext * batch = nullptr;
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

}  // namespace

extern "C" {

JNIEXPORT void JNICALL Java_app_era_models_Llama_nativeInit(JNIEnv *, jclass) {
    llama_log_set(log_cb, nullptr);
    llama_backend_init();
}

JNIEXPORT jlong JNICALL Java_app_era_models_Llama_nativeLoad(JNIEnv * env, jclass, jstring path, jint n_ctx, jint n_threads) {
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;                                   // CPU only in v1 (PLAN.md §7)
    llama_model * model = llama_model_load_from_file(jstr(env, path).c_str(), mp);
    if (!model) return 0;
    auto cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = 512; cp.n_ubatch = 512;
    cp.n_threads = n_threads; cp.n_threads_batch = n_threads;
    auto * h = new Handle();
    h->model = model;
    h->ctx = llama_init_from_model(model, cp);
    if (!h->ctx) { llama_model_free(model); delete h; return 0; }
    llama_set_abort_callback(h->ctx, abort_cb, h);
    h->batch = llama_batch_ext_init(h->ctx);
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL Java_app_era_models_Llama_nativeCancel(JNIEnv *, jclass, jlong ptr) {
    if (ptr) reinterpret_cast<Handle *>(ptr)->cancel.store(true);
}

// Strict JSON for the schema (via a grammar), greedy decoding, or {"error": ...}.
JNIEXPORT jstring JNICALL Java_app_era_models_Llama_nativeGenerate(JNIEnv * env, jclass, jlong ptr, jstring jprompt, jstring jschema, jint max_tokens) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return to_jstring(env, err("not_loaded"));
    h->cancel.store(false);
    const llama_vocab * vocab = llama_model_get_vocab(h->model);

    std::string grammar;
    const std::string schema = jstr(env, jschema);
    if (!schema.empty()) {
        try {
            common_json js = common_json::parse_no_throw(schema);
            if (js.is_discarded()) return to_jstring(env, err("bad_schema"));
            grammar = json_schema_to_grammar(js);
        } catch (...) { return to_jstring(env, err("bad_schema")); }
    }

    const std::vector<llama_token> tokens = tokenize(vocab, chat(h->model, jstr(env, jprompt)));
    const int32_t n_ctx = (int32_t) llama_n_ctx(h->ctx);
    if (tokens.empty()) return to_jstring(env, err("tokenize_failed"));
    if ((int32_t) tokens.size() + max_tokens > n_ctx) return to_jstring(env, err("prompt_too_long"));

    llama_memory_clear(llama_get_memory(h->ctx), true);
    auto sp = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sp);
    if (!grammar.empty()) {
        llama_sampler * g = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (!g) { llama_sampler_free(smpl); return to_jstring(env, err("bad_grammar")); }
        llama_sampler_chain_add(smpl, g);
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());   // models propose, code decides: no randomness

    const int32_t n_batch = (int32_t) llama_n_batch(h->ctx);
    std::string out;
    llama_pos pos = 0;
    bool ok = true;
    for (size_t i = 0; i < tokens.size() && ok; i += n_batch) {
        const int32_t n = (int32_t) std::min<size_t>(n_batch, tokens.size() - i);
        fill(h->batch, tokens.data() + i, n, pos, i + n == tokens.size());
        ok = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch) == 0;
        pos += n;
    }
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
    if (h->cancel.load()) return to_jstring(env, err("cancelled"));
    if (!ok) return to_jstring(env, err("decode_failed"));
    return to_jstring(env, out);
}

JNIEXPORT void JNICALL Java_app_era_models_Llama_nativeFree(JNIEnv *, jclass, jlong ptr) {
    auto * h = reinterpret_cast<Handle *>(ptr);
    if (!h) return;
    if (h->batch) llama_batch_ext_free(h->batch);
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

}  // extern "C"
