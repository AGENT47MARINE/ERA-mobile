package app.era.store

import android.content.ContentValues
import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * The one encrypted database (`era.db`, SQLCipher, WAL). Only the main process opens it; the :ml
 * process never does (SYSTEM-DESIGN.md §2.1).
 */
class EraDb private constructor(context: Context, passphrase: ByteArray) :
    // minimumSupportedVersion = 1: a database older than that minimum would be DELETED and recreated by the helper
    SQLiteOpenHelper(context, NAME, passphrase, null, Schema.VERSION, 1, null, null, true) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.rawExecSQL("PRAGMA foreign_keys = ON")
    }

    override fun onCreate(db: SQLiteDatabase) {
        Schema.statements.forEach { db.execSQL(it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // migrations only add (Schema.migrations); tables are never dropped
        Schema.upgrade(oldVersion, newVersion).forEach { db.execSQL(it) }
    }

    val db: SQLiteDatabase get() = writableDatabase

    fun <T> tx(block: (SQLiteDatabase) -> T): T {
        val d = db
        d.beginTransaction()
        try {
            val r = block(d); d.setTransactionSuccessful(); return r
        } finally {
            d.endTransaction()
        }
    }

    /** Self-check run at start: FTS5 must be compiled into this SQLCipher build (PLAN.md M1). */
    fun fts5Works(): Boolean = try {
        db.rawQuery("SELECT count(*) FROM items_fts WHERE items_fts MATCH 'era'", null).use { it.moveToFirst() }
        true
    } catch (e: Exception) { false }

    /** Content-free daily counter (the `health` table never holds content). */
    fun count(key: String, by: Double = 1.0, now: Long = System.currentTimeMillis()) {
        val day = now / 86_400_000L
        db.execSQL("INSERT INTO health(day, key, value) VALUES (?, ?, ?) ON CONFLICT(day, key) DO UPDATE SET value = value + excluded.value",
            arrayOf<Any>(day, key, by))
    }

    companion object {
        const val NAME = "era.db"
        @Volatile private var instance: EraDb? = null

        init { System.loadLibrary("sqlcipher") }

        fun get(context: Context): EraDb = instance ?: synchronized(this) {
            instance ?: run {
                val pass = Keys(context.applicationContext).dbPassphrase()
                // SQLCipher keeps the array it is given and reuses it for every pooled connection (WAL readers),
                // so it gets its own copy for the life of the database; only this local copy is wiped.
                try { EraDb(context.applicationContext, pass.copyOf()).also { it.db; instance = it } } finally { pass.fill(0) }
            }
        }

        fun values(vararg pairs: Pair<String, Any?>) = ContentValues().apply {
            for ((k, v) in pairs) when (v) {
                null -> putNull(k)
                is String -> put(k, v)
                is Long -> put(k, v)
                is Int -> put(k, v)
                is Double -> put(k, v)
                is Boolean -> put(k, if (v) 1 else 0)
                is ByteArray -> put(k, v)
                else -> put(k, v.toString())
            }
        }
    }
}
