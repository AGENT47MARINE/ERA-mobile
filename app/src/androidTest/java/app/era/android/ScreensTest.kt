package app.era.android

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screens on the emulator (PLAN.md R7.4), on whatever test data the debug app holds. Only reads: no card,
 * line or setting is changed. Needs a screen lock on the emulator (scripts/test-emulator.ps1 sets PIN 1234).
 */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val ready get() = rule.activity.era.setupDone

    @Test fun setupOffersRestoreOnANewPhone() {
        assumeTrue("setup already done on this emulator", !ready)
        rule.onNodeWithText("Welcome to ERA").assertExists()
        rule.onNodeWithText("Restore from a backup").assertExists()
    }

    @Test fun askAnswersAListQuestion() {
        assumeTrue("finish setup on the emulator first", ready)
        rule.onAllNodesWithText("Ask")[0].performClick()
        rule.onNode(hasSetTextAction()).performTextInput("what expires this year")
        // the bar item and the button both say Ask: the button is the one that isn't a selectable tab
        rule.onNode(hasText("Ask") and hasClickAction() and !isSelectable()).performClick()
        // the heading, not the question typed into the field
        rule.waitUntil(10_000) { rule.onAllNodes(hasText("expiring or due this year", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun youHasBackupAndRestore() {
        assumeTrue("finish setup on the emulator first", ready)
        rule.onNodeWithContentDescription("You").performClick()
        rule.onNodeWithText("Backup").performScrollTo().assertExists()
        rule.onNodeWithText("Restore from a backup").performScrollTo().assertExists()
    }

    @Test fun walletHasItsTwoTabs() {
        assumeTrue("finish setup on the emulator first", ready)
        rule.onAllNodesWithText("Wallet")[0].performClick()
        rule.onNodeWithText("Documents").assertExists()
        rule.onNodeWithText("Your context").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasText("Refresh now", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }
}
