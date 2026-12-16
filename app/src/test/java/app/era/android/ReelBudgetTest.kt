package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Test

class ReelBudgetTest {
    @Test fun halfTheNight() = assertEquals(1_200_000L, ReelReader.budgetUntil(0, 40.0))
    @Test fun shortNight() = assertEquals(600_000L, ReelReader.budgetUntil(0, 20.0))
}
