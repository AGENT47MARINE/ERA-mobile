package app.era.models

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Runs in the `:ml` process (SYSTEM-DESIGN.md §2.3). Model ids ("text", "vault_filler", ...) map to the files pinned in
 * models.lock.json and pushed over USB. At most one generative model is loaded at a time (PLAN.md §7); it is unloaded
 * after 120 s idle or when the system is short of memory. A call that runs past its time limit is cancelled.
 */
class MlService : Service() {
    private val lock = Any()
    private var loaded: Pair<String, Llama>? = null            // model id -> runtime
    private val main = Handler(Looper.getMainLooper())
    private val unload = Runnable { synchronized(lock) { loaded?.second?.close(); loaded = null } }
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val pinned by lazy {
        runCatching { ModelInbox.parseLock(assets.open("models.lock.json").bufferedReader().readText()) }.getOrDefault(emptyList())
    }

    private fun file(modelId: String): File? {
        val pin = pinned.firstOrNull { it.id == modelId } ?: return null
        return File(File(filesDir, "models"), pin.file).takeIf { it.isFile && it.length() == pin.bytes }
    }

    private fun threads() = Runtime.getRuntime().availableProcessors().let { (it / 2).coerceIn(2, 4) }

    private fun error(code: String, detail: String? = null) = JSONObject().put("error", code).apply { detail?.let { put("detail", it) } }.toString()

    private val binder = object : IMlService.Stub() {
        override fun generateJson(modelId: String, prompt: String, jsonSchema: String, maxTokens: Int): String {
            if (!Llama.available) return error("no_runtime", "This build has no model runtime (arm64 phones only)")
            val f = file(modelId) ?: return error("no_model", "No pinned model for $modelId has been pushed over USB")
            synchronized(lock) {
                main.removeCallbacks(unload)
                try {
                    val llama = loaded?.takeIf { it.first == modelId }?.second ?: run {
                        loaded?.second?.close(); loaded = null
                        val l = Llama.load(f.path, nCtx = 4096, threads = threads()) ?: return error("load_failed", f.name)
                        loaded = modelId to l; l
                    }
                    // a reading must not hold the phone for minutes: cancel past the limit (the caller falls back)
                    val limit = watchdog.schedule({ llama.cancel() }, (30 + maxTokens / 4).toLong(), TimeUnit.SECONDS)
                    try { return llama.generate(prompt, jsonSchema, maxTokens.coerceIn(16, 2048)) } finally { limit.cancel(false) }
                } finally { main.postDelayed(unload, 120_000) }
            }
        }

        override fun generateMedia(modelSet: String, prompt: String, jsonSchema: String, maxTokens: Int, media: Array<ParcelFileDescriptor>): String {
            val bytes = media.map { MediaPipe.read(it) ?: return error("media_unreadable") }   // read first: frees the writers
            if (!Llama.available) return error("no_runtime", "This build has no model runtime (arm64 phones only)")
            val spec = ModelSet.parse(modelSet) ?: return error("bad_set", modelSet)
            val base = file(spec.model) ?: return error("no_model", "No pinned model for ${spec.model} has been pushed over USB")
            val proj = spec.mmproj?.let { file(it) ?: return error("no_model", "No pinned projector ${spec.mmproj}") }
            val loras = spec.loras.mapNotNull { file(it) }          // an adapter not pinned or pushed is simply left out
            val key = (listOf(spec.model) + listOfNotNull(spec.mmproj) + spec.loras.filter { file(it) != null }).joinToString("+")
            synchronized(lock) {
                main.removeCallbacks(unload)
                try {
                    val llama = loaded?.takeIf { it.first == key }?.second ?: run {
                        loaded?.second?.close(); loaded = null
                        val l = Llama.loadSet(base.path, proj?.path, loras.map { it.path }, nCtx = 8192, threads = threads()) ?: return error("load_failed", key)
                        loaded = key to l; l
                    }
                    val limit = watchdog.schedule({ llama.cancel() }, (30 + maxTokens / 4 + 20L * bytes.size), TimeUnit.SECONDS)
                    try { return llama.generateMedia(prompt, jsonSchema, maxTokens.coerceIn(16, 2048), bytes) } finally { limit.cancel(false) }
                } finally { main.postDelayed(unload, 120_000) }
            }
        }

        // Embeddings wait for the decision on their runtime (EmbeddingGemma on LiteRT-LM or on llama.cpp).
        override fun embed(texts: Array<String>): ByteArray = ByteArray(0)

        override fun status(): String = JSONObject()
            .put("pid", Process.myPid())
            .put("runtime", if (Llama.available) "llama.cpp" else "none")
            .put("loaded", synchronized(lock) { loaded?.first } ?: JSONObject.NULL)
            .put("models", JSONArray(ModelInbox.installed(filesDir).map { it.name }))
            .put("ready", JSONArray(pinned.filter { file(it.id) != null }.map { it.id }))
            .put("rss_mb", rssMb())
            .toString()
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) { main.removeCallbacks(unload); main.post(unload) }
    }

    override fun onDestroy() { watchdog.shutdownNow(); unload.run(); super.onDestroy() }

    private fun rssMb(): Long = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }.filter(Char::isDigit).toLong() / 1024
    }.getOrDefault(-1)
}
