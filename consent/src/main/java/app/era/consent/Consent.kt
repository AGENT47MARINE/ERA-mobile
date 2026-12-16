package app.era.consent

import app.era.store.EraDb
import app.era.store.HashChain

/**
 * The consent centre's engine (SYSTEM-DESIGN.md §2.3 `Consent`). Every change is an entry in the
 * hash-chained consent_log; current state is derived from the log, never stored separately.
 */
class Consent(private val db: EraDb, private val clock: () -> Long = System::currentTimeMillis) {

    fun log(): List<LogRow> = db.db.rawQuery("SELECT purpose, action, notice_version, ts FROM consent_log ORDER BY id", null).use { c ->
        buildList { while (c.moveToNext()) add(LogRow(c.getString(0), c.getString(1), c.getInt(2), c.getLong(3))) }
    }

    fun granted(): Set<Purpose> = ConsentState.granted(log())
    fun granted(p: Purpose): Boolean = p in granted()

    /** Refuses (returns the missing purposes) when something [p] needs is still off. */
    fun grant(p: Purpose, noticeVersion: Int = Notice.VERSION): List<Purpose> {
        val missing = ConsentState.missing(p, granted())
        if (missing.isEmpty() && !granted(p)) append(p, ConsentState.GRANT, noticeVersion)
        return missing
    }

    /**
     * Turns [p] off together with everything that needs it, and deletes their data when [erase] is true.
     * [beforeErase] runs first for each purpose (the app destroys the vault key there).
     */
    fun withdraw(p: Purpose, erase: Boolean = true, beforeErase: (Purpose) -> Unit = {}): Set<Purpose> {
        val on = granted()
        val off = (Purpose.dependents(p) + p).filter { it in on }.toSet()
        db.tx { d ->
            for (q in off) {
                appendIn(d, q, if (erase) ConsentState.ERASE else ConsentState.WITHDRAW, Notice.VERSION)
                if (erase) { beforeErase(q); Erasure.statements(q).forEach { d.execSQL(it) } }
            }
            if (erase) d.execSQL(Erasure.ORPHAN_ITEMS)
        }
        return off
    }

    /** -1 when the log is intact, otherwise the index of the first entry that was changed or removed. */
    fun verify(): Int = db.db.rawQuery("SELECT purpose, action, notice_version, ts, prev_hash, hash FROM consent_log ORDER BY id", null).use { c ->
        val rows = buildList {
            while (c.moveToNext()) add(HashChain.Entry(listOf(c.getString(0), c.getString(1), c.getInt(2), c.getLong(3)), c.getBlob(4), c.getBlob(5)))
        }
        HashChain.firstBreak(rows)
    }

    private fun append(p: Purpose, action: String, notice: Int) = db.tx { appendIn(it, p, action, notice) }

    private fun appendIn(d: net.zetetic.database.sqlcipher.SQLiteDatabase, p: Purpose, action: String, notice: Int) {
        val prev = d.rawQuery("SELECT hash FROM consent_log ORDER BY id DESC LIMIT 1", null).use { if (it.moveToFirst()) it.getBlob(0) else HashChain.GENESIS }
        val ts = clock()
        val h = HashChain.hash(prev, p.key, action, notice, ts)
        d.insertOrThrow("consent_log", null, EraDb.values("purpose" to p.key, "action" to action, "notice_version" to notice, "ts" to ts, "prev_hash" to prev, "hash" to h))
    }
}
