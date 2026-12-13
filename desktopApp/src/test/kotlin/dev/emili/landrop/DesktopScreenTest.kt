package dev.emili.landrop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.LanDropTheme
import dev.emili.landrop.ui.desktop.DesktopScreen
import dev.emili.landrop.ui.phone.PhoneStatus
import dev.emili.landrop.ui.phone.StatusTone
import kotlin.test.Test
import kotlin.test.assertEquals

/** The desktop window's keyboard behaviour: Enter sends, Shift+Enter doesn't, Ctrl+F searches, Escape leaves search. */
@OptIn(ExperimentalTestApi::class)
class DesktopScreenTest {
    private class FakeActions : HistoryActions {
        val sent = mutableListOf<String>()
        override val enterSends get() = true
        override fun send(text: String) { sent += text }
        override fun sendClipboard() {}
        override val attach: (() -> Unit) = {}
        override fun open(item: ItemEntity) {}
        override fun copy(item: ItemEntity) {}
        override fun delete(item: ItemEntity) {}
        override fun clearAll() {}
    }

    private val items = listOf(
        ItemEntity("1", 1_700_000_000_000, Direction.OUT, Kind.TEXT, "Pixel", text = "bring the passport"),
        ItemEntity("2", 1_700_000_001_000, Direction.IN, Kind.TEXT, "Pixel", text = "groceries"),
    )

    @Test
    fun enterSendsAndShiftEnterDoesNot() = runComposeUiTest {
        val actions = FakeActions()
        setContent { LanDropTheme { DesktopScreen(items, actions, "Pixel", null, emptyMap(), {}, {}) } }
        val field = onNodeWithContentDescription("Send to Pixel")
        field.performTextInput("hello")
        field.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(emptyList(), actions.sent)
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1, actions.sent.size)
        assertEquals("hello", actions.sent.single().trim())
    }

    @Test
    fun ctrlFOpensSearchAndEscapeCloses() = runComposeUiTest {
        setContent { LanDropTheme { DesktopScreen(items, FakeActions(), "Pixel", null, emptyMap(), {}, {}) } }
        onNodeWithContentDescription("Send to Pixel").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.F) } }
        waitForIdle()
        val search = onNodeWithContentDescription("Search history")
        search.assertExists()
        search.performTextInput("pass")
        waitForIdle()
        onNodeWithText("bring the passport").assertExists()
        search.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithContentDescription("Send to Pixel").assertExists()
    }

    @Test
    fun pinnedStatusIsShown() = runComposeUiTest {
        val status = PhoneStatus("No phone paired yet: click the QR icon to pair one", StatusTone.Offline, pinned = true)
        setContent { LanDropTheme { DesktopScreen(emptyList(), FakeActions(), "phone", status, emptyMap(), {}, {}) } }
        onRoot().assertExists()
        onNodeWithText(status.text).assertExists()
    }
}

