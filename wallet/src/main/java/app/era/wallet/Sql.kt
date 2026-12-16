package app.era.wallet

import app.era.store.EraDb

/** The little SQL the vault needs, so the same code runs on SQLCipher on the phone and on SQLite in tests. */
interface Sql {
    fun exec(sql: String, vararg args: Any?)
    fun rows(sql: String, vararg args: Any?): List<Map<String, Any?>>
    fun <T> tx(block: () -> T): T
    fun lastId(): Long = (rows("SELECT last_insert_rowid() AS id").first()["id"] as Number).toLong()
    fun one(sql: String, vararg args: Any?): Map<String, Any?>? = rows(sql, *args).firstOrNull()
}

/** [Sql] over any SQLCipher database (the main one, or a backup's temporary copy). */
open class CipherSql(private val d: () -> net.zetetic.database.sqlcipher.SQLiteDatabase) : Sql {
    override fun exec(sql: String, vararg args: Any?) = d().execSQL(sql, args.map { if (it is Boolean) (if (it) 1 else 0) else it }.toTypedArray())

    override fun rows(sql: String, vararg args: Any?): List<Map<String, Any?>> {
        // SQLCipher's rawQuery(String, Object...) is Java varargs: the array must be spread, or it binds as one argument
        val bind = args.map { if (it is Boolean) (if (it) 1 else 0) else it }.toTypedArray()
        return d().rawQuery(sql, *bind).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).associate { i ->
                    c.getColumnName(i) to when (c.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> null
                        android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        android.database.Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> c.getString(i)
                    }
                })
            }
        }
    }

    override fun <T> tx(block: () -> T): T {
        val db = d(); db.beginTransaction()
        try { val r = block(); db.setTransactionSuccessful(); return r } finally { db.endTransaction() }
    }
}

/** [Sql] over the encrypted database. */
class EraSql(private val era: EraDb) : CipherSql({ era.db }) {
    override fun <T> tx(block: () -> T): T = era.tx { block() }
}
