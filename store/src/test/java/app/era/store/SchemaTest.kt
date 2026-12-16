package app.era.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

/** Runs the real schema on desktop SQLite (with FTS5), so a typo fails here and not on the phone. */
class SchemaTest {
    @Test fun schemaCreatesAndFtsFollowsItems() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { c ->
            c.createStatement().use { s ->
                Schema.statements.forEach { s.execute(it) }
                s.execute("INSERT INTO items(app, item_key, title, card_text) VALUES ('chrome', 'k1', 'Goa cafe guide', 'best cafes in Goa')")
                s.execute("INSERT INTO items(app, item_key, title, card_text, text_alt) VALUES ('instagram', 'k2', 'खाना', 'ghar ka khana', 'khana')")
                s.executeQuery("SELECT rowid FROM items_fts WHERE items_fts MATCH 'khana'").use { r -> assertTrue(r.next()); assertEquals(2, r.getInt(1)) }
                s.execute("UPDATE items SET title = 'Goa beach cafe' WHERE id = 1")
                s.executeQuery("SELECT count(*) FROM items_fts WHERE items_fts MATCH 'beach'").use { r -> r.next(); assertEquals(1, r.getInt(1)) }
                s.execute("DELETE FROM items WHERE id = 1")
                s.executeQuery("SELECT count(*) FROM items_fts WHERE items_fts MATCH 'goa'").use { r -> r.next(); assertEquals(0, r.getInt(1)) }
                s.execute("INSERT INTO health(day, key, value) VALUES (1, 'x', 1) ON CONFLICT(day, key) DO UPDATE SET value = value + excluded.value")
                s.execute("INSERT INTO health(day, key, value) VALUES (1, 'x', 1) ON CONFLICT(day, key) DO UPDATE SET value = value + excluded.value")
                s.executeQuery("SELECT value FROM health").use { r -> r.next(); assertEquals(2.0, r.getDouble(1), 0.0) }
            }
        }
    }
}
