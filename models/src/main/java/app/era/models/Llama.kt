package app.era.models

/**
 * llama.cpp through JNI (libera_llm.so). Only the :ml process loads it. Not thread-safe: [MlService] serialises calls.
 * Every method returns or throws without logging prompt or reply text.
 */
internal class Llama private constructor(private var handle: Long, val file: String) : AutoCloseable {

    /** Strict JSON for [schema] (empty: free text), or {"error": "..."}. */
    fun generate(prompt: String, schema: String, maxTokens: Int): String {
        check(handle != 0L) { "closed" }
        return nativeGenerate(handle, prompt, schema, maxTokens)
    }

    /**
     * Like [generate], with pictures (JPEG/PNG) and/or sound (WAV) held in memory, read by the model's projector
     * (reel pipeline design §6.3). Needs a handle made by [loadSet] with an mmproj, else {"error":"no_mmproj"}.
     */
    fun generateMedia(prompt: String, schema: String, maxTokens: Int, media: List<ByteArray>): String {
        check(handle != 0L) { "closed" }
        return nativeGenerateMedia(handle, prompt, schema, maxTokens, media.toTypedArray())
    }

    val hasVision: Boolean get() = handle != 0L && nativeHasVision(handle)
    val hasAudio: Boolean get() = handle != 0L && nativeHasAudio(handle)

    /** From any thread: stops a running [generate], which then answers {"error":"cancelled"}. */
    fun cancel() { if (handle != 0L) nativeCancel(handle) }

    override fun close() { if (handle != 0L) { nativeFree(handle); handle = 0L } }

    companion object {
        private val ready: Boolean by lazy { runCatching { System.loadLibrary("era_llm"); nativeInit(); true }.getOrDefault(false) }

        /** False when the native library isn't in this build (it ships for arm64 only). */
        val available: Boolean get() = ready

        fun load(path: String, nCtx: Int, threads: Int): Llama? {
            if (!ready) return null
            val h = nativeLoad(path, nCtx, threads)
            return if (h == 0L) null else Llama(h, path.substringAfterLast('/'))
        }

        /** A model with an optional projector for pictures/sound and optional LoRA adapters (all pinned files). */
        fun loadSet(model: String, mmproj: String?, loras: List<String>, nCtx: Int, threads: Int): Llama? {
            if (!ready) return null
            val h = nativeLoadSet(model, mmproj.orEmpty(), loras.toTypedArray(), nCtx, threads)
            return if (h == 0L) null else Llama(h, model.substringAfterLast('/'))
        }

        @JvmStatic private external fun nativeInit()
        @JvmStatic private external fun nativeLoadSet(path: String, mmproj: String, loras: Array<String>, nCtx: Int, threads: Int): Long
        @JvmStatic private external fun nativeGenerateMedia(handle: Long, prompt: String, schema: String, maxTokens: Int, media: Array<ByteArray>): String
        @JvmStatic private external fun nativeHasVision(handle: Long): Boolean
        @JvmStatic private external fun nativeHasAudio(handle: Long): Boolean
        @JvmStatic private external fun nativeLoad(path: String, nCtx: Int, threads: Int): Long
        @JvmStatic private external fun nativeGenerate(handle: Long, prompt: String, schema: String, maxTokens: Int): String
        @JvmStatic private external fun nativeCancel(handle: Long)
        @JvmStatic private external fun nativeFree(handle: Long)
    }
}
