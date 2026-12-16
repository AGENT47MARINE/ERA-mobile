package app.era.wallet

import org.json.JSONArray
import org.json.JSONObject
import java.security.PublicKey
import java.time.LocalDate
import javax.crypto.Cipher

/**
 * Context Wallet layer 3 (PLAN.md §8A). Card numbers are sealed with the vault's public key (so cards can be added
 * while you're away) and open only with the private key, which needs your fingerprint for every use. Everything
 * else on a card is in the encrypted database; evidence quotes are stored masked. One card per real-world item:
 * the key is the type plus a keyed hash of the number (the number itself never sits in clear in the key).
 *
 * @param seal seals bytes with the vault public key ([app.era.store.Sealer.seal])
 * @param open opens sealed bytes with an authenticated cipher ([app.era.store.Sealer.open])
 * @param index keyed hash for card keys (a Keystore HMAC key on the phone)
 */
class Vault(
    private val sql: Sql,
    private val seal: (ByteArray) -> ByteArray,
    private val open: (ByteArray, Cipher) -> ByteArray,
    private val index: (ByteArray) -> ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Seals bytes a second time to the backup key (R7.3); null while no backup key has been set up. */
    private val backupSeal: (ByteArray) -> ByteArray? = { null },
) {
    constructor(sql: Sql, publicKey: () -> PublicKey, index: (ByteArray) -> ByteArray, clock: () -> Long = System::currentTimeMillis,
                backupSeal: (ByteArray) -> ByteArray? = { null }) :
        this(sql, { b -> app.era.store.Sealer.seal(b, publicKey()) }, app.era.store.Sealer::open, index, clock, backupSeal)

    sealed interface Added {
        data class NewCard(val id: Long) : Added
        data class Merged(val id: Long) : Added
        data class NoCard(val reason: String) : Added
        data class AlreadyRead(val reason: String?) : Added
    }

    fun alreadyRead(sourceHash: String): String? = sql.one("SELECT reason FROM card_checked WHERE source_hash = ?", sourceHash)?.let { (it["reason"] as String?) ?: "card" }

    fun recordUnread(sourceHash: String, reason: String) =
        sql.exec("INSERT OR REPLACE INTO card_checked(source_hash, ts, reason) VALUES (?, ?, ?)", sourceHash, clock(), reason)

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** type + keyed hash of the number's letters and digits, or of the title and holder when there is no number. */
    fun keyOf(card: Card): String = keyOf(card.type, card["number"], card.title, card["holder"])

    fun keyOf(type: String, number: String?, title: String?, holder: String?): String {
        val num = number?.filter(Char::isLetterOrDigit)?.uppercase()
        val material = if (!num.isNullOrEmpty()) "n:$num" else "t:${Text.norm(title)}:${Text.norm(holder)}"
        return type + ":" + hex(index(material.toByteArray())).take(32)
    }

    /** Stores a checked card (or merges it into the card for the same item). Records the file as read either way. */
    fun add(outcome: Outcome, sourceName: String, sourceHash: String, today: LocalDate = LocalDate.now()): Added = sql.tx {
        alreadyRead(sourceHash)?.let { return@tx Added.AlreadyRead(it) }
        val card = outcome.card ?: run { recordUnread(sourceHash, outcome.result); return@tx Added.NoCard(outcome.result) }
        val key = keyOf(card)
        val number = card["number"]
        val evidence = JSONObject(card.evidence.mapValues { Verifier.maskIn(it.value, number) })
        val confidence = JSONObject(card.confidence as Map<*, *>)
        val source = JSONObject().put("name", sourceName.take(120)).put("hash", sourceHash).put("ts", clock())
        val existing = sql.one("SELECT id, status, sources FROM vault_cards WHERE key = ?", key)
        val result = if (existing != null) {
            val id = (existing["id"] as Number).toLong()
            val sources = JSONArray((existing["sources"] as String?) ?: "[]").put(source)
            val prior = existing["status"] as String
            // your verdict is never overwritten by a new reading; the first reading's values stay
            val status = if (prior == "accepted" || prior == "rejected") prior else card.status
            sql.exec("UPDATE vault_cards SET sources = ?, evidence = ?, confidence = ?, status = ?, filler = ? WHERE id = ?",
                sources.toString(), evidence.toString(), JSONObject().put("fields", confidence).put("check", JSONArray(card.check)).toString(), status, card.filler, id)
            Added.Merged(id)
        } else {
            sql.exec("""INSERT INTO vault_cards(key, type, section, title, summary, holder, issuer, number_sealed, number_masked, amount,
                        issue_date, expiry_date, due_date, score, sources, status, confidence, evidence, filler, mine, number_backup)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?)""",
                key, card.type, CardTypes.section(card.type), card.title, card.summary, card["holder"], card["issuer"],
                number?.let { seal(it.toByteArray()) }, number?.let(Verifier::mask), card["amount"],
                card["issue_date"], card["expiry_date"], card["due_date"], Verifier.score(card, today),
                JSONArray().put(source).toString(), card.status,
                JSONObject().put("fields", confidence).put("check", JSONArray(card.check)).toString(), evidence.toString(), card.filler,
                number?.let { backupSeal(it.toByteArray()) })
            val id = sql.lastId()
            if (number != null) newPlaceholder(id, card.type, number)
            Added.NewCard(id)
        }
        recordUnread(sourceHash, "card")
        val id = when (result) { is Added.NewCard -> result.id; is Added.Merged -> result.id; else -> null }
        id?.let { commitment(it) }
        result
    }

    private fun newPlaceholder(cardId: Long, type: String, number: String) {
        val kind = type.uppercase()
        var n = 1 + ((sql.one("SELECT count(*) AS n FROM vault_values WHERE kind = ?", kind)?.get("n") as Number?)?.toInt() ?: 0)
        while (sql.one("SELECT 1 AS x FROM vault_values WHERE placeholder = ?", "⟦${kind}_$n⟧") != null) n++
        sql.exec("INSERT INTO vault_values(placeholder, kind, value_sealed, masked, card_id, value_backup) VALUES (?, ?, ?, ?, ?, ?)",
            "⟦${kind}_$n⟧", kind, seal(number.toByteArray()), Verifier.mask(number), cardId, backupSeal(number.toByteArray()))
    }

    /** The placeholder models, tasks and logs use for a card's number (R6.3). */
    fun placeholder(cardId: Long): String? = sql.one("SELECT placeholder FROM vault_values WHERE card_id = ?", cardId)?.get("placeholder") as String?

    private fun view(r: Map<String, Any?>): CardView {
        val conf = (r["confidence"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val check = conf?.optJSONArray("check")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        val ev = (r["evidence"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val sources = (r["sources"] as String?)?.let { runCatching { JSONArray(it) }.getOrNull() }
        return CardView(
            id = (r["id"] as Number).toLong(), type = r["type"] as String, title = (r["title"] as String?) ?: CardTypes.label(r["type"] as String),
            holder = r["holder"] as String?, issuer = r["issuer"] as String?, numberMasked = r["number_masked"] as String?,
            issueDate = r["issue_date"] as String?, expiryDate = r["expiry_date"] as String?, dueDate = r["due_date"] as String?,
            amount = r["amount"] as String?, status = r["status"] as String, check = check,
            evidence = ev?.keys()?.asSequence()?.associateWith { ev.getString(it) } ?: emptyMap(),
            sources = sources?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("name") } } ?: emptyList(),
            filler = r["filler"] as String?, placeholder = r["placeholder"] as String?)
    }

    private val SELECT = """SELECT c.*, (SELECT placeholder FROM vault_values v WHERE v.card_id = c.id LIMIT 1) AS placeholder FROM vault_cards c"""

    /** Every card, masked, best first within each section. Rejected cards only when asked for. */
    fun cards(includeRejected: Boolean = false): List<CardView> =
        sql.rows("$SELECT ${if (includeRejected) "" else "WHERE c.status != 'rejected'"} ORDER BY c.score DESC, c.id DESC").map(::view)

    fun card(id: Long): CardView? = sql.one("$SELECT WHERE c.id = ?", id)?.let(::view)

    /** When a task's UPI payment went through (or you said you paid): the card is marked paid. Null if it never was. */
    fun paidAt(id: Long): Long? = (sql.one("SELECT paid_at FROM vault_cards WHERE id = ?", id)?.get("paid_at") as Number?)?.toLong()
    fun markPaid(id: Long, at: Long) = sql.exec("UPDATE vault_cards SET paid_at = ? WHERE id = ?", at, id)

    /** The six soonest expiry and due dates within [days] (PLAN.md §12 Coming up). Expired ones are not "coming up". */
    fun comingUp(today: LocalDate, days: Long = 60, n: Int = 6): List<CardView> = cards()
        .mapNotNull { c -> c.keyDate()?.second?.let { d -> c to d } }
        .filter { (_, d) -> !d.isBefore(today) && !d.isAfter(today.plusDays(days)) }
        .sortedBy { it.second }.take(n).map { it.first }

    /** Opens the full number with a cipher BiometricPrompt has just authenticated. Never logged, never stored in clear. */
    fun openNumber(id: Long, cipher: Cipher): String {
        val sealed = sql.one("SELECT number_sealed FROM vault_cards WHERE id = ?", id)?.get("number_sealed") as ByteArray?
            ?: error("This card has no number")
        return String(open(sealed, cipher))
    }

    /** Right (accepted) or Wrong (rejected). The verdict and the state before it are kept, so it can be undone. */
    fun label(id: Long, verdict: String) = sql.tx {
        require(verdict == "accepted" || verdict == "rejected")
        val prior = sql.one("SELECT status FROM vault_cards WHERE id = ?", id)?.get("status") as String? ?: return@tx
        sql.exec("INSERT INTO card_labels(card_id, verdict, prior_status, ts) VALUES (?, ?, ?, ?)", id, verdict, prior, clock())
        sql.exec("UPDATE vault_cards SET status = ? WHERE id = ?", verdict, id)
        commitment(id)
    }

    /** Takes back the latest verdict on a card. */
    fun undo(id: Long): Boolean = sql.tx {
        val last = sql.one("SELECT id, prior_status FROM card_labels WHERE card_id = ? ORDER BY id DESC LIMIT 1", id) ?: return@tx false
        sql.exec("UPDATE vault_cards SET status = ? WHERE id = ?", last["prior_status"], id)
        sql.exec("DELETE FROM card_labels WHERE id = ?", last["id"])
        commitment(id)
        true
    }

    /** Deletes a card, its sealed values and its commitment line. Its files stay recorded as read. */
    fun delete(id: Long) = sql.tx {
        sql.exec("DELETE FROM vault_values WHERE card_id = ?", id)
        sql.exec("DELETE FROM card_labels WHERE card_id = ?", id)
        sql.exec("DELETE FROM vault_cards WHERE id = ?", id)
        sql.exec("DELETE FROM context_lines WHERE family = 'commitments' AND evidence = ?", evidenceOf(id))
    }

    private fun evidenceOf(id: Long) = JSONArray().put("card:$id").toString()

    /**
     * The card's date in the Context Wallet's commitments family ("Car insurance from HDFC ERGO expires on 13 Dec 2026"),
     * never its number. Removed when the card is rejected or has no date.
     */
    private fun commitment(id: Long) {
        sql.exec("DELETE FROM context_lines WHERE family = 'commitments' AND evidence = ?", evidenceOf(id))
        val c = card(id) ?: return
        if (c.status == "rejected") return
        val (verb, d) = c.keyDate() ?: return
        val text = "${c.title}${c.issuer?.let { " from $it" } ?: ""} $verb on ${CardView.show(d.toString())}"
        if (sql.one("SELECT 1 AS x FROM context_tombstones WHERE text_key = ?", ContextLines.key("commitments", text)) != null) return   // you deleted it
        sql.exec("INSERT INTO context_lines(family, text, origin, locked, private, weight, evidence, updated) VALUES ('commitments', ?, 'learned', 0, 0, 1.0, ?, ?)",
            text, evidenceOf(id), clock())
    }
}
