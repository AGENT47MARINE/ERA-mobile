package app.era.tasks

import app.era.store.Schema
import app.era.wallet.Sql
import java.sql.Connection
import java.sql.DriverManager

/** [Sql] over in-memory SQLite, with the app's schema (the tests' stand-in for SQLCipher). */
class JdbcSql(private val c: Connection) : Sql {
    private fun bind(sql: String, args: Array<out Any?>) = c.prepareStatement(sql).apply { args.forEachIndexed { i, a -> setObject(i + 1, a) } }
    override fun exec(sql: String, vararg args: Any?) { bind(sql, args).use { it.execute() } }
    override fun rows(sql: String, vararg args: Any?) = bind(sql, args).use { st ->
        st.executeQuery().use { r ->
            val md = r.metaData
            buildList { while (r.next()) add((1..md.columnCount).associate { md.getColumnLabel(it) to r.getObject(it) }) }
        }
    }
    override fun <T> tx(block: () -> T): T = block()

    companion object {
        fun fresh() = JdbcSql(DriverManager.getConnection("jdbc:sqlite::memory:").apply { createStatement().use { s -> Schema.statements.forEach(s::execute) } })
    }
}
