package app.era.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelInboxTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun onlyPinnedFilesWithTheRightHashMoveIn() {
        val inbox = tmp.newFolder("external")
        val files = tmp.newFolder("files")
        val good = java.io.File(inbox, "good.gguf").apply { writeText("model bytes") }
        java.io.File(inbox, "bad.gguf").writeText("tampered")
        java.io.File(inbox, "stray.gguf").writeText("x")
        val pins = listOf(
            ModelInbox.Pinned("good", "good.gguf", good.length(), ModelInbox.sha256(good)),
            ModelInbox.Pinned("bad", "bad.gguf", 8, "0".repeat(64)),
        )
        val res = ModelInbox.process(inbox, files, pins).associate { it.file to it.outcome }
        assertEquals(mapOf("good.gguf" to "installed", "bad.gguf" to "hash_mismatch", "stray.gguf" to "not_pinned"), res)
        assertTrue(java.io.File(files, "models/good.gguf").exists())
        assertFalse(java.io.File(inbox, "good.gguf").exists())
        assertTrue(java.io.File(inbox, "bad.gguf").exists())
    }

    @Test fun lockParses() {
        val pins = ModelInbox.parseLock("""{"version":1,"models":[{"id":"a","file":"a.gguf","bytes":3,"sha256":"ABC"}]}""")
        assertEquals(listOf(ModelInbox.Pinned("a", "a.gguf", 3, "abc")), pins)
        assertEquals(emptyList<ModelInbox.Pinned>(), ModelInbox.parseLock("""{"version":1,"models":[]}"""))
        assertEquals(1, ModelInbox.parseLock("\uFEFF" + """{"models":[{"id":"a","file":"a","bytes":1,"sha256":"x"}]}""").size)   // Windows BOM
    }
}
