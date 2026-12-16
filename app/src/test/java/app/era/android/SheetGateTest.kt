package app.era.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Final review #3: once saved, a scan can't be discarded (and the reverse); each happens at most once. */
class SheetGateTest {
    @Test fun saveOnce() { val g = SheetGate(); assertTrue(g.save()); assertFalse(g.save()) }
    @Test fun noDiscardAfterSave() { val g = SheetGate(); g.save(); assertFalse(g.discard()) }
    @Test fun noSaveAfterDiscard() { val g = SheetGate(); assertTrue(g.discard()); assertFalse(g.save()) }
    @Test fun leavingUnsavedDrops() { val g = SheetGate(); assertTrue(g.leave()) ; val h = SheetGate(); h.save(); assertFalse(h.leave()) }
}
