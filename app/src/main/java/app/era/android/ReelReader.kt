package app.era.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.era.consent.Purpose
import app.era.models.MediaPipe
import app.era.wallet.EraSql
import app.era.wallet.MediaQueue
import app.era.wallet.SaveCards
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate

/**
 * The night shift's reel step (reel pipeline design §5.2–5.3): first the speech model writes down what each queued
 * sound says, then Qwen3.5-2B with its picture projector (and the reel adapter, when pinned) reads each reel's frames and
 * all its text in one call and writes the card. Frames and sound are destroyed after reading, whether it worked or not
 * (after [MediaQueue.MAX_ATTEMPTS] tries). Never logs a prompt, reply, transcript or byte.
 */
object ReelReader {
    data class Step(val set: String, val frames: Int, val edge: Int)

    /** The picture step's fallback ladder (design §8); M0 picks the index. The Q8 projector is a pin change, not code. */
    val FALLBACK = listOf(Step("text+vision", 4, 448), Step("text+vision", 2, 448), Step("text+vision", 2, 336), Step("text+vision", 1, 336))
    const val STEP = 0
    private const val SPEECH_TOKENS = 400
    private const val CARD_TOKENS = 700

    /** Reels get at most half of what is left of the night (design §5.2). */
    fun budgetUntil(start: Long, leftMinutes: Double): Long = start + (leftMinutes * 30_000).toLong()

    private fun ready(app: EraApp, id: String): Boolean {
        val pin = app.pinned.firstOrNull { it.id == id } ?: return false
        return File(File(app.filesDir, "models"), pin.file).let { it.isFile && it.length() == pin.bytes }
    }

    /** True when the picture step can run (text model and its projector pushed): frame saves then wait for it. */
    fun visionReady(app: EraApp) = ready(app, "text") && ready(app, "text_mmproj")

    suspend fun run(app: EraApp, until: Long): String {
        val q = app.media
        q.sweep()
        q.expire(System.currentTimeMillis()).takeIf { it > 0 }?.let { app.db.count("reel.expired", it.toDouble()) }
        if (!app.consent.granted(Purpose.SCAN)) return ""
        var heard = 0; var read = 0
        val sql = EraSql(app.db)

        // 1. speech
        if (!app.consent.granted(Purpose.SCAN_SOUND)) q.pending(MediaQueue.SOUND, 1000).forEach { q.destroy(it.saveId, MediaQueue.SOUND) }
        for (e in q.pending(MediaQueue.SOUND, 20)) {
            if (System.currentTimeMillis() >= until) break
            val wav = runCatching { q.open(e) }.getOrNull()
            if (wav == null) { q.destroy(e.saveId, MediaQueue.SOUND); continue }
            if (!stillWanted(app, sql, e.saveId, Purpose.SCAN_SOUND)) { q.destroy(e.saveId, MediaQueue.SOUND); continue }
            q.bump(e)          // counted before the call: a process killed mid-read still uses up a try
            val fds = MediaPipe.send(listOf(wav))
            val reply = try { runCatching { app.ml.get().generateMedia("asr", "Transcribe the speech in this audio.", "", SPEECH_TOKENS, fds) }.getOrNull() }
                finally { fds.forEach { runCatching { it.close() } } }
            val code = reply?.let { errorCode(it) }
            when {
                !stillWanted(app, sql, e.saveId, Purpose.SCAN_SOUND) -> q.destroy(e.saveId, MediaQueue.SOUND)   // withdrawn or deleted meanwhile
                reply != null && code == null -> {
                    sql.exec("INSERT INTO reel_reads(save_id, transcript) VALUES (?, ?) ON CONFLICT(save_id) DO UPDATE SET transcript = excluded.transcript",
                        e.saveId, transcript(reply))
                    q.destroy(e.saveId, MediaQueue.SOUND); heard++; app.db.count("reel.speech")
                }
                code == "no_model" || code == "no_runtime" -> q.destroy(e.saveId, MediaQueue.SOUND)   // no speech model: nothing to wait for
                e.attempts + 1 >= MediaQueue.MAX_ATTEMPTS -> q.destroy(e.saveId, MediaQueue.SOUND)
                else -> Unit   // already counted; tried again next night
            }
        }

        // 2. reel cards
        if (!visionReady(app)) {
            if (q.pending(MediaQueue.FRAME, 1).isNotEmpty()) app.db.count("reel.no_model")
        } else {
            val step = FALLBACK[STEP]
            val set = step.set + if (ready(app, "lora_reel")) "+lora_reel" else ""
            val today = LocalDate.now()
            val saves = sql.rows("SELECT save_id, MIN(created) AS c FROM media_queue WHERE kind = 'frame' GROUP BY save_id ORDER BY c LIMIT 20")
                .map { (it["save_id"] as Number).toLong() }
            for (saveId in saves) {
                if (System.currentTimeMillis() >= until) break
                val entries = q.forSave(saveId, MediaQueue.FRAME)
                val frames = pickEvenly(entries, step.frames).mapNotNull { e -> runCatching { resize(q.open(e), step.edge) }.getOrNull() }
                val row = sql.one("""SELECT i.title, i.url, i.card_text, i.text_alt, r.transcript FROM saves s JOIN items i ON i.id = s.item_id
                    LEFT JOIN reel_reads r ON r.save_id = s.id WHERE s.id = ?""", saveId)
                if (row == null || frames.isEmpty()) { q.destroy(saveId, MediaQueue.FRAME); continue }
                val sources = buildMap {
                    put("caption", (row["card_text"] as String?).orEmpty())
                    (row["title"] as String?)?.let { put("page", it) }
                    (row["text_alt"] as String?)?.takeIf { it.startsWith(PageReader.MARK) }?.let { put("page_text", it.removePrefix(PageReader.MARK).take(2500)) }
                    (row["transcript"] as String?)?.takeIf { it.isNotBlank() }?.let { put("said", it) }
                }
                val prompt = SaveCards.reelPrompt(sources, frames.size, SaveCardWriter.label(row["url"] as String?), today)
                entries.forEach { q.bump(it) }   // counted before the call, as above
                val fds = MediaPipe.send(frames)
                val reply = try { runCatching { app.ml.get().generateMedia(set, prompt, SaveCards.REEL_SCHEMA, CARD_TOKENS, fds) }.getOrNull() }
                    finally { fds.forEach { runCatching { it.close() } } }
                val code = reply?.let { errorCode(it) }
                val card = if (reply != null && code == null) SaveCards.fromReel(reply, sources, set) else null
                when {
                    !stillWanted(app, sql, saveId, Purpose.SCAN) -> q.destroy(saveId, MediaQueue.FRAME)   // withdrawn or deleted meanwhile
                    card != null -> {
                        SaveCardWriter.store(app, saveId, card.first, done = true)
                        sql.exec("INSERT INTO reel_reads(save_id, shown, said) VALUES (?, ?, ?) ON CONFLICT(save_id) DO UPDATE SET shown = excluded.shown, said = excluded.said",
                            saveId, card.second, card.third)
                        q.destroy(saveId, MediaQueue.FRAME); read++; app.db.count("reel.read")
                    }
                    code == "no_model" || code == "no_runtime" -> { app.db.count("reel.no_model"); break }   // frames wait (they expire)
                    entries.maxOf { it.attempts } + 1 >= MediaQueue.MAX_ATTEMPTS -> q.destroy(saveId, MediaQueue.FRAME)
                    else -> Unit
                }
            }
        }
        return listOfNotNull(heard.takeIf { it > 0 }?.let { "$it reel sounds" }, read.takeIf { it > 0 }?.let { "$it reels" }).joinToString(", ")
    }

    /** The purpose is still granted and the save still exists: checked again right before anything is written. */
    private fun stillWanted(app: EraApp, sql: EraSql, saveId: Long, p: Purpose): Boolean =
        app.consent.granted(Purpose.SCAN) && app.consent.granted(p) && sql.one("SELECT 1 AS x FROM saves WHERE id = ?", saveId) != null

    private fun errorCode(reply: String): String? = Regex(""""error"\s*:\s*"([a-z_]+)"""").find(reply.take(200))?.groupValues?.get(1)
        ?.takeIf { reply.trimStart().startsWith("{") && reply.length < 400 }

    /** Qwen3-ASR may prefix the language before its text marker; keep the words only. */
    fun transcript(reply: String): String = reply.substringAfter("<asr_text>").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(4000)

    private fun <T> pickEvenly(list: List<T>, n: Int): List<T> =
        if (list.size <= n) list else List(n) { i -> list[(i * (list.size - 1)) / maxOf(1, n - 1)] }.distinct()

    private fun resize(jpeg: ByteArray, edge: Int): ByteArray {
        if (edge >= FramePick.EDGE) return jpeg
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val s = edge.toFloat() / maxOf(b.width, b.height)
        if (s >= 1f) { b.recycle(); return jpeg }
        val small = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        b.recycle()
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it); small.recycle() }.toByteArray()
    }
}
