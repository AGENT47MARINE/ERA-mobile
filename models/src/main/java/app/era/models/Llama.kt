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

        @JvmStatic private external fun nativeInit()
        @JvmStatic private external fun nativeLoad(path: String, nCtx: Int, threads: Int): Long
        @JvmStatic private external fun nativeGenerate(handle: Long, prompt: String, schema: String, maxTokens: Int): String
        @JvmStatic private external fun nativeCancel(handle: Long)
        @JvmStatic private external fun nativeFree(handle: Long)
    }
}
