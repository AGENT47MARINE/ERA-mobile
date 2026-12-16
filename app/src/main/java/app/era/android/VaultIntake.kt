package app.era.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.era.consent.Purpose
import app.era.wallet.FillPrompt
import app.era.wallet.Outcome
import app.era.wallet.RuleReader
import app.era.wallet.Vault
import app.era.wallet.Verifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Scan / share / pick → vault card (PLAN.md §8A, SYSTEM-DESIGN.md flow F). Nothing is read from storage unless you
 * chose it. The file is copied into the app's private storage only while it is read, then deleted: only the card is
 * kept (keeping originals is a later option). The filler model reads when one is on the phone; until then the rules
 * reader does, and every card it makes is "Check".
 */
object VaultIntake {
    const val MAX_BYTES = 25L shl 20

    data class Job(val id: String, val name: String, val state: String, val cardId: Long? = null, val locked: Boolean = false)

    /** Locked PDFs waiting for their password (R7.1): kept in private storage only until you type it or skip. */
    private data class Waiting(val file: File, val mime: String, val name: String)
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Waiting>()

    const val PASSWORD_HINT = "Common patterns: e-Aadhaar uses the first four letters of the name in capitals and the birth year " +
        "(RAHU1990). Many bank statements and e-policies use part of the name with the date or year of birth, or a customer ID."

    /** Documents being read right now, for the Wallet screen. */
    val jobs = MutableStateFlow<List<Job>>(emptyList())

    private fun set(id: String, state: String, cardId: Long? = null, locked: Boolean = false) =
        jobs.update { list -> list.map { if (it.id == id) it.copy(state = state, cardId = cardId, locked = locked) else it } }

    /** Copies each document now (the permission to read a shared or picked file doesn't last), then reads them in the background. */
    fun addAll(context: Context, uris: List<Uri>) {
        val app = context.era
        val tmpDir = File(context.noBackupFilesDir, "intake").apply { mkdirs() }
        val copied = uris.mapNotNull { uri ->
            val name = displayName(context, uri)
            val id = UUID.randomUUID().toString()
            val tmp = File(tmpDir, id)
            val ok = runCatching {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16); var total = 0L
                        while (true) { val n = input.read(buf); if (n < 0) break; total += n; check(total <= MAX_BYTES) { "too big" }; out.write(buf, 0, n) }
                    }
                }
            }.isSuccess
            if (!ok) { tmp.delete(); jobs.update { it + Job(id, name, "Couldn't open this file (25 MB at most)") }; null }
            else { jobs.update { it + Job(id, name, "Reading…") }; Triple(id, name, tmp to (context.contentResolver.getType(uri) ?: "")) }
        }
        app.scope.launch(Dispatchers.IO) {
            for ((id, name, fileAndMime) in copied) {
                val (tmp, mime) = fileAndMime
                attempt(context, id, name, tmp, mime, null)
            }
        }
    }

    /** One read; a locked PDF stays waiting for its password, anything else is deleted afterwards. */
    private suspend fun attempt(context: Context, id: String, name: String, tmp: File, mime: String, password: String?) {
        var keep = false
        try { read(context, id, name, tmp, mime, password) }
        catch (e: DocText.Locked) {
            if (e.canOpen) {
                keep = true; waiting[id] = Waiting(tmp, mime, name)
                set(id, if (e.wrongPassword) "Wrong password: try again or skip" else "Locked: type its password", locked = true)
            } else set(id, "This PDF is locked, and Android 14 can't open locked PDFs. Share an unlocked copy instead.")
        }
        catch (e: Exception) { set(id, "Couldn't read this document (${e.javaClass.simpleName})") }
        finally { if (!keep) { waiting.remove(id); tmp.delete() } }
    }

    /** Reads a waiting locked PDF with the password you typed. The password is not kept after this call. */
    fun unlock(context: Context, id: String, password: CharArray) {
        val w = waiting[id] ?: return
        val pw = String(password); password.fill('\u0000')
        set(id, "Reading…")
        context.era.scope.launch(Dispatchers.IO) { attempt(context, id, w.name, w.file, w.mime, pw) }
    }

    /** Gives up on a locked PDF: its copy is deleted and nothing is recorded, so it can be added again later. */
    fun skip(id: String) {
        waiting.remove(id)?.file?.delete()
        set(id, "Skipped: the locked PDF was not kept")
    }

    private suspend fun read(context: Context, id: String, name: String, tmp: File, mime: String, password: String?) {
        val app = context.era
        if (!app.consent.granted(Purpose.VAULT)) { set(id, "The vault is switched off"); return }
        val hash = sha256(tmp)
        app.vault.alreadyRead(hash)?.let { set(id, if (it == "card") "Already in your Wallet" else "Already read: no card"); return }
        val doc = DocText.extract(context, tmp, mime, password)
        if (doc.text.trim().length < 20) {
            app.vault.recordUnread(hash, "no readable text")
            set(id, "No readable text: try a sharper scan"); return
        }
        val outcome = fill(app, name, doc.text) ?: Verifier.finalize(RuleReader.read(doc.text), doc.text)
        when (val r = app.vault.add(outcome, name, hash)) {
            is Vault.Added.NewCard -> set(id, "Added: check it", r.id)
            is Vault.Added.Merged -> set(id, "Another copy of a card you have", r.id)
            is Vault.Added.NoCard -> set(id, if (r.reason == "not important") "Not a wallet document" else "No card: the checks didn't pass")
            is Vault.Added.AlreadyRead -> set(id, "Already in your Wallet")
        }
        app.db.count("vault.read.${outcome.card?.filler ?: "none"}")
    }

    /** The filler model, when the :ml process has one; null sends the document to the rules reader. */
    private suspend fun fill(app: EraApp, name: String, text: String): Outcome? = withContext(Dispatchers.IO) {
        val reply = runCatching { app.ml.get().generateJson("vault_filler", FillPrompt.prompt(name, text), FillPrompt.SCHEMA, 700) }.getOrNull() ?: return@withContext null
        FillPrompt.parse(reply, "vault_filler")?.let { Verifier.finalize(it, text) }
    }

    fun clearFinished() = jobs.update { list -> list.filter { it.state == "Reading…" || it.locked } }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Leftovers from a read that was cut short (the app was stopped). */
    fun cleanUp(context: Context) {
        if (waiting.isNotEmpty() || jobs.value.any { it.state == "Reading…" }) return   // the process is still alive and using them
        File(context.noBackupFilesDir, "intake").listFiles()?.forEach { it.delete() }
    }
}
