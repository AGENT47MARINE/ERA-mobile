package app.era.tasks

import app.era.store.HashChain
import app.era.wallet.Sql
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Seals bytes with associated data. On the phone the key lives in the Android Keystore; in tests it is a plain key. */
interface Box {
    fun seal(plain: ByteArray, aad: ByteArray): ByteArray
    fun open(blob: ByteArray, aad: ByteArray): ByteArray
}

/** AES-256-GCM: iv(12) | ciphertext+tag. The cipher picks the IV, as Keystore keys require. */
class AesBox(private val key: () -> SecretKey) : Box {
    override fun seal(plain: ByteArray, aad: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key()); updateAAD(aad); iv + doFinal(plain)
    }
    override fun open(blob: ByteArray, aad: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12)); updateAAD(aad); doFinal(blob, 12, blob.size - 12)
    }
}

/**
 * Every task has a key of its own (laptop TaskBox): a random 256-bit key wrapped by [wrap] and kept in tasks.key_wrapped.
 * A task's step arguments and documents are sealed under it, with the task id and the field's name bound in, so a sealed
 * field cannot be moved to another task or another field. Deleting a task destroys the key first.
 */
class TaskBox(private val sql: Sql, private val wrap: Box) {
    private val keys = ConcurrentHashMap<String, ByteArray>()
    private val rng = SecureRandom()

    fun newKey(task: String): ByteArray {
        val raw = ByteArray(32).also(rng::nextBytes)
        keys[task] = raw
        return wrap.seal(raw, "era.task|$task".toByteArray())
    }

    private fun key(task: String): ByteArray = keys.getOrPut(task) {
        val w = sql.one("SELECT key_wrapped FROM tasks WHERE id = ?", task)?.get("key_wrapped") as ByteArray?
            ?: error("This task's key is gone")
        wrap.open(w, "era.task|$task".toByteArray())
    }

    fun seal(task: String, field: String, plain: String): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        val iv = ByteArray(12).also(rng::nextBytes)
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(task), "AES"), GCMParameterSpec(128, iv))
        updateAAD("$task|$field".toByteArray()); iv + doFinal(plain.toByteArray())
    }

    fun open(task: String, field: String, blob: ByteArray?): String? = blob?.let { b ->
        runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key(task), "AES"), GCMParameterSpec(128, b, 0, 12))
                updateAAD("$task|$field".toByteArray()); String(doFinal(b, 12, b.size - 12))
            }
        }.getOrNull()
    }

    /** Overwrites the wrapped key with random bytes, then removes it. Whatever is left of the task can no longer be opened. */
    fun destroy(task: String) {
        keys.remove(task)?.fill(0)
        sql.exec("UPDATE tasks SET key_wrapped = ? WHERE id = ?", ByteArray(60).also(rng::nextBytes), task)
        sql.exec("UPDATE tasks SET key_wrapped = NULL WHERE id = ?", task)
    }
}

/**
 * The outside log (PLAN.md §8C): every page opened, form filled, draft opened, calendar entry offered and payment handed
 * off. Hash-chained, the details sealed. Entries outlive their task: they are the record of what was done.
 */
class OutsideLog(private val sql: Sql, private val box: Box, private val clock: () -> Long = System::currentTimeMillis) {
    data class Entry(val id: Long, val task: String?, val ts: Long, val kind: String, val target: String, val d: JSONObject) {
        val action get() = d.optString("action")
        val outcome get() = d.optString("outcome")
    }

    @Synchronized
    fun record(task: String?, kind: String, target: String, action: String, what: String, outcome: String = "done",
               title: String? = null, step: String? = null, amount: String? = null, detail: Map<String, String> = emptyMap()): Long {
        val d = JSONObject().put("action", action).put("what", TaskText.mask(what).take(300)).put("outcome", outcome)
        title?.let { d.put("title", TaskText.mask(it).take(120)) }
        step?.let { d.put("step", it) }
        amount?.let { d.put("amount", it) }
        if (detail.isNotEmpty()) d.put("detail", JSONObject().apply {
            detail.entries.take(8).forEach { (k, v) -> put(k.take(60), if (TaskText.secretLabel(k)) "•••" else TaskText.mask(v).take(160)) }
        })
        val ts = clock()
        val sealed = box.seal(d.toString().toByteArray(), AAD)
        val prev = sql.one("SELECT hash FROM outside_log ORDER BY id DESC LIMIT 1")?.get("hash") as ByteArray? ?: HashChain.GENESIS
        val t = target.take(120)
        val h = HashChain.hash(prev, task, ts, kind, t, hex(sealed))
        sql.exec("INSERT INTO outside_log (task, ts, kind, target, detail_sealed, prev_hash, hash) VALUES (?,?,?,?,?,?,?)", task, ts, kind, t, sealed, prev, h)
        return sql.lastId()
    }

    fun entries(task: String? = null, kind: String? = null, limit: Int = 500): List<Entry> = sql.rows(
        "SELECT id, task, ts, kind, target, detail_sealed FROM outside_log WHERE (? IS NULL OR task = ?) AND (? IS NULL OR kind = ?) ORDER BY id DESC LIMIT ?",
        task, task, kind, kind, limit).mapNotNull { r ->
        val d = runCatching { JSONObject(String(box.open(r["detail_sealed"] as ByteArray, AAD))) }.getOrNull() ?: return@mapNotNull null
        Entry((r["id"] as Number).toLong(), r["task"] as String?, (r["ts"] as Number).toLong(), r["kind"] as String, r["target"] as String? ?: "", d)
    }

    /** Index of the first entry whose chain is broken, or -1. */
    fun verify(): Int = HashChain.firstBreak(sql.rows("SELECT task, ts, kind, target, detail_sealed, prev_hash, hash FROM outside_log ORDER BY id").map { r ->
        HashChain.Entry(listOf(r["task"], (r["ts"] as Number).toLong(), r["kind"], r["target"], hex(r["detail_sealed"] as ByteArray)),
            r["prev_hash"] as ByteArray, r["hash"] as ByteArray)
    })

    /** UPI payments that went through: who was paid and how much, for the payment safety check. */
    fun paid(): List<Pair<String, Double>> = entries(kind = "upi").filter { it.action == "paid" && it.outcome == "done" }
        .mapNotNull { e -> TaskText.money(e.d.optString("amount"))?.let { e.target.lowercase() to it } }

    /** One plain sentence per entry; the app never shows a raw log. */
    fun sentence(e: Entry): String {
        val what = e.d.optString("what")
        val tail = when (e.outcome) { "failed" -> " (didn't go through)"; "waiting" -> " (waiting)"; "undone" -> " (cancelled)"; else -> "" }
        return when (e.action) {
            "opened" -> "Opened ${e.target}" + if (what.isNotBlank()) ": $what" else ""
            "filled" -> "Filled in $what on ${e.target}"
            "pressed" -> "Pressed “$what” on ${e.target}"
            "handed_over" -> "Handed over to you on ${e.target}: $what"
            "drafted" -> "Opened a draft in ${e.target}: $what"
            "calendar" -> "Opened your calendar to add $what"
            "app" -> "Opened ${e.target}: $what"
            "searched" -> "Searched ${e.target} for “$what”"
            "handed_off" -> "Handed ${e.d.optString("amount").let { if (it.isBlank()) "a payment" else "₹$it" }} to your UPI app for ${e.target}"
            "paid" -> "Paid ₹${e.d.optString("amount")} to ${e.target}" + if (what.isNotBlank()) " ($what)" else ""
            "you_paid" -> "You said you paid $what"
            else -> what.ifBlank { e.action }
        } + tail
    }

    companion object {
        private val AAD = "era.outside".toByteArray()
        fun hex(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
