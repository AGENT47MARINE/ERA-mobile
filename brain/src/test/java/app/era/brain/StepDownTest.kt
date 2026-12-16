package app.era.brain

import app.era.brain.StepDown.Load
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepDownTest {
    private val ok = Load(100.0, 20.0)
    private val hot = Load(900.0, 30.0)
    private val wakey = Load(50.0, 200.0)
    private val all = listOf("ocr", "notification", "media", "usage")

    @Test fun oneBadDayNothing() = assertNull(StepDown.decide(listOf(ok, hot), all))
    @Test fun twoBadDaysPausesTopRung() = assertEquals("ocr", StepDown.decide(listOf(hot, wakey), all))
    @Test fun skipsRungsAlreadyOff() = assertEquals("media", StepDown.decide(listOf(hot, hot), listOf("media", "usage")))
    @Test fun nothingLeftReturnsNull() = assertNull(StepDown.decide(listOf(hot, hot), emptyList()))
    @Test fun importIsNotARung() = assertNull(StepDown.decide(listOf(hot, hot), listOf("import")))
}
