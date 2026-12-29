package app.jusvoq.android

import android.view.accessibility.AccessibilityNodeInfo as Node
import org.junit.Assert.*
import org.junit.Test

class NativeActionsTest {
    private val down = android.R.id.accessibilityActionScrollDown
    private val left = android.R.id.accessibilityActionScrollLeft
    private val right = android.R.id.accessibilityActionScrollRight
    private val archive = NodeAction(0x7f0a0001, "Archive")
    private val reply = NodeAction(0x7f0a0002, "\u0631\u062f")
    private val dismiss = NodeAction(Node.ACTION_DISMISS, "Delete")

    @Test fun scrollUsesOnlyListedActionsAndPrefersTheNamedSide() {
        val both = listOf(Node.ACTION_SCROLL_FORWARD, down, right)
        assertEquals(down, NativeActions.scroll("down", both))
        assertEquals(right, NativeActions.scroll("right", both))
        assertEquals(Node.ACTION_SCROLL_FORWARD, NativeActions.scroll("down", listOf(Node.ACTION_SCROLL_FORWARD)))
        assertNull("already at the top", NativeActions.scroll("up", both))
        assertNull(NativeActions.scroll("down", emptyList()))
    }

    @Test fun forwardNeverStandsForASide() {
        val order = listOf(Node.ACTION_SCROLL_FORWARD, Node.ACTION_SCROLL_BACKWARD)
        for (side in listOf("left", "right")) assertNull(side, NativeActions.scroll(side, order))
        assertEquals(left, NativeActions.scroll("left", order + left))
    }

    @Test fun anArabicRowAtItsEndIsNotSentBack() {
        // What such a row offers at its left end, whatever language the phone uses.
        val atTheEnd = listOf(Node.ACTION_SCROLL_BACKWARD, right)
        assertNull(NativeActions.scroll("left", atTheEnd))
        assertEquals(right, NativeActions.scroll("right", atTheEnd))
        val atTheStart = listOf(Node.ACTION_SCROLL_FORWARD, left)
        assertNull(NativeActions.scroll("right", atTheStart))
        assertEquals(left, NativeActions.scroll("left", atTheStart))
    }

    @Test fun onlyAReportedDistanceInTheRightDirectionProvesAScroll() {
        assertTrue(NativeActions.moved("down", 0, 300))
        assertTrue(NativeActions.moved("left", -300, 0))
        assertFalse(NativeActions.moved("up", 0, 300))
        for (direction in listOf("up", "down", "left", "right")) {
            assertFalse("unset distances are -1", NativeActions.moved(direction, -1, -1))
            assertFalse(NativeActions.moved(direction, 0, 0))
        }
        val rows = listOf(120, 240)
        assertEquals("scrolled down", ScrollReceipt.vertical("down", rows, rows, seen = true))
        assertNotEquals("scrolled down", ScrollReceipt.vertical("down", rows, rows))
    }

    @Test fun mostElementsShowNothingExtra() {
        val plain = listOf(NodeAction(Node.ACTION_CLICK, "Open"), NodeAction(down, ""), NodeAction(0x7f0a0009, " "))
        assertEquals("", NativeActions.describe(plain))
        assertEquals(" can dismiss, \"Archive\"", NativeActions.describe(plain + dismiss + archive))
    }

    @Test fun anActionIsChosenOnlyByAListedUniqueName() {
        val all = listOf(archive, reply, dismiss, NodeAction(Node.ACTION_CLICK, "Open"))
        assertEquals(archive, NativeActions.choose("archive", all))
        assertEquals(reply, NativeActions.choose("\u0631\u062f", all))
        assertEquals(dismiss, NativeActions.choose("dismiss", all))
        for (name in listOf("", "expand", "Open", "Arch")) assertNull(name, NativeActions.choose(name, all))
        assertNull(NativeActions.choose("archive", all + archive.copy(id = 0x7f0a0003)))
        val long = NodeAction(0x7f0a0004, "Mark this conversation as \"important\" and pin it")
        val shown = NativeActions.describe(listOf(long)).substringAfter('"').substringBeforeLast('"')
        assertEquals(long, NativeActions.choose(shown, listOf(long)))
    }

    @Test fun theActionNameAndTheElementNameAreBothChecked() {
        fun ask(vararg names: String) = Rules.ask(names.toList(), "")
        assertEquals(Rules.Ask.CONFIRM, ask("Photo", "Delete", "dismiss"))
        assertEquals(Rules.Ask.CONFIRM, ask("Delete account", "expand"))
        assertEquals(Rules.Ask.CONFIRM, ask("\u0635\u0648\u0631\u0629", "\u062d\u0630\u0641"))
        assertEquals(Rules.Ask.SEND, ask("Message", "Reply"))
        assertEquals(Rules.Ask.SEND, ask("\u0631\u0633\u0627\u0644\u0629", "\u0625\u0631\u0633\u0627\u0644"))
        assertEquals(Rules.Ask.CONFIRM, Rules.ask(listOf("Row", "Continue"), "Total 50"))
        assertEquals(Rules.Ask.NOTHING, ask("Message", "Archive"))
    }

    @Test fun sliderPercentages() {
        assertEquals(6f, NativeActions.value(40, 0f, 15f, true), 0f)
        assertEquals(.4f, NativeActions.value(40, 0f, 1f, false), .0001f)
        assertEquals(-10f, NativeActions.value(0, -10f, 10f, false), 0f)
        assertEquals(40, NativeActions.percent(6f, 0f, 15f))
        assertEquals(0, NativeActions.percent(3f, 5f, 5f))
    }

    @Test fun newCommandsNeedARealElement() {
        assertEquals(Command("set", Target.Ref(5), text = "40"), Lines.parse("set #5 40%"))
        assertEquals("40", Lines.parse("set @\"\u0627\u0644\u0633\u0637\u0648\u0639\" \u0664\u0660\u066a").text)
        assertEquals(Command("do", Target.Ref(5), text = "expand"), Lines.parse("do #5 expand"))
        assertEquals("Mark as read", Lines.parse("do #5 \"Mark as read\"").text)
        assertEquals(Command("scroll", Target.Named("About"), text = "to"), Lines.parse("scroll to @\"About\""))
        assertEquals("close_shade", Lines.parse("press close_shade").text)
        for (line in listOf("set #5", "set #5 101", "set #5 -1", "set 500 500 40", "do #5", "do 500 500 expand", "scroll to", "scroll to 500 500"))
            assertThrows(line, BadLine::class.java) { Lines.parse(line) }
    }

    @Test fun newCommandsAreActionsOnThePhone() {
        val guide = AssistancePolicy(guide = true, drawing = true, silent = false, remember = false)
        for (line in listOf("set #5 40", "do #5 expand", "scroll to #5", "press close_shade")) {
            val command = Lines.parse(line)
            assertTrue(line, command.acts)
            assertNotNull(line, guide.refusal(command))
            if (command.verb != "press") assertTrue(line, command.blockedByPrivateScreen { true })
        }
        // A later step of one reply must prove its target again once the screen changed.
        for (line in listOf("set #5 40", "do #5 expand", "scroll to #5")) {
            val steps = ReplySteps()
            assertNull(steps.refusal(Lines.parse("click #1"), { 1 }) { null })
            val other = ReplySteps.Seen(activeWindow = false, label = "Row", editable = false, sameLabel = 1)
            assertNotNull(line, steps.refusal(Lines.parse(line), { 2 }) { other })
        }
    }
}
