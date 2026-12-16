package app.era.consent

import app.era.store.Schema
import org.junit.Assert.assertEquals
import org.junit.Test
import java.sql.DriverManager

/** Every erasure statement runs against the real schema, and withdrawing the vault empties it. */
class ErasureSqlTest {
    @Test fun erasureStatementsRunAndEmptyTheirTables() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { c ->
            c.createStatement().use { s ->
                Schema.statements.forEach { s.execute(it) }
                s.execute("INSERT INTO vault_cards(key, type) VALUES ('k', 'pan')")
                s.execute("INSERT INTO vault_values(placeholder, kind) VALUES ('⟦PAN_1⟧', 'pan')")
                s.execute("INSERT INTO items(app, item_key) VALUES ('share', 'x')")
                s.execute("INSERT INTO saves(item_id, status) VALUES (1, 'queued')")
                for (p in Purpose.entries) Erasure.statements(p).forEach { s.execute(it) }
                s.execute(Erasure.ORPHAN_ITEMS)
                for (t in listOf("vault_cards", "vault_values", "saves", "items"))
                    s.executeQuery("SELECT count(*) FROM $t").use { r -> r.next(); assertEquals(t, 0, r.getInt(1)) }
            }
        }
    }
}
