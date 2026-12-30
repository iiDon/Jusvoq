package app.jusvoq.android

import app.jusvoq.android.ScreenText.Called
import org.junit.Assert.*
import org.junit.Test

/** Issues #75 and #6. A name presses the thing that has exactly this name, and nothing that is only similar. */
class TitlesTest {
    private fun row(label: String) = Called(label, "", false, usable = true, listed = true)
    private fun button(label: String) = Called(label, "", false, usable = true)
    private fun text(label: String) = Called(label, "", false, usable = false, listed = true)
    private fun meant(wanted: String, vararg all: Called, late: Boolean = false) = ScreenText.meant(wanted, all.toList(), late)

    private fun never(wanted: String, vararg all: Called) {
        for (late in listOf(false, true)) assertEquals("$wanted, late=$late", -1, meant(wanted, *all, late = late))
    }

    @Test fun aLongerNameIsAnotherChat() {
        never("العائلة", row("العائلة الكبيرة · هلا"))
        never("Family", row("Family trip · See you"), row("My Family · Hi"))
        never("محمد", row("محمد علي"), row("أبو محمد"))
        never("Report", row("Report 2.pdf"), row("Report (2)"), button("Report final"))
        assertEquals(1, meant("العائلة", row("العائلة الكبيرة · هلا"), row("العائلة · وينكم")))
        assertEquals("The order does not matter", 0, meant("family", row("Family · Hi"), row("Family trip · See you")))
    }

    @Test fun wordsInsideAMessageNeverCount() {
        never("العائلة", row("سعد · وصلت العائلة؟"), text("العائلة وصلت"))
        never("Sara", row("Omar · Sara"), row("Omar · Hi · Sara"), text("Call Sara"))
        assertEquals("The whole line as the list shows it", 0, meant("Omar · Hi", row("Omar · Hi"), row("Omar Ali · Hi")))
    }

    @Test fun spellingAndTypographyAreTheSameName() {
        for ((wanted, label) in listOf("إعدادات اللغة" to "اعدادات اللغه", "Wi-Fi" to "Wi\u2011Fi · Connected", "WI-FI" to "\u200fWi-Fi", "don't" to "Don’t",
            "غرفة 3" to "غرفة ٣", "a b" to "A\u00a0b")) assertEquals(wanted, 0, meant(wanted, row(label)))
    }

    @Test fun twoOfTheSameNameNeedAnAnswer() {
        assertNull(meant("سارة", row("سارة · هلا"), row("ساره · تمام")))
        assertNull(meant("Sara", row("Sara"), row("Sara · Hi")))
        assertEquals("What can be pressed comes before a heading", 1, meant("Network", text("Network"), button("Network")))
    }

    @Test fun aCountOrStateIsNoOtherName() {
        for ((wanted, label) in listOf("Inbox" to "Inbox, 3 unread", "WhatsApp" to "WhatsApp 2 new messages", "WhatsApp" to "WhatsApp, 2 notifications",
            "WhatsApp" to "WhatsApp has 12 unread messages", "Chats" to "Chats, tab, 1 of 4", "Home" to "Home, selected", "Bluetooth" to "Bluetooth, On",
            "واتساب" to "واتساب، ٣ رسائل جديدة", "البريد الوارد" to "البريد الوارد، 5 غير مقروءة", "واتساب" to "واتساب، إشعاران", "الرئيسية" to "الرئيسية، محدد",
            "سارة" to "سارة، ٢ غير مقروءة · هلا")) {
            assertEquals(label, 0, meant(wanted, row(label)))
            assertEquals("$label, the exact name wins", 1, meant(wanted, row(label), row(wanted)))
        }
        never("Team", row("Team 2"), row("Team 2 updates"), row("Team, Riyadh"), row("Team (3)"))
        never("فريق", row("فريق 2"), row("فريق جديد"), row("فريق، الرياض"))
        never("Settings", row("Settings, notifications"))
        assertNull("Two of them", meant("Inbox", row("Inbox, 3 unread"), row("Inbox, 1 new")))
    }

    @Test fun punctuationAndEmojiMayDifferOnlyOnButtonsAndOnlyLate() {
        for ((wanted, label) in listOf("Save" to "Save…", "الإعدادات" to "الإعدادات ⚙️", "Next" to "Next >", "تم" to "✓ تم!")) {
            assertEquals(label, -1, meant(wanted, button(label)))
            assertEquals(label, 0, meant(wanted, button(label), late = true))
            never(wanted, row(label))
        }
        never("سارة", row("سارة ❤️"), row("سارة 🌸 · هلا"))
        never("C", button("C++"))
        never("❤", button("★"))
    }

    @Test fun sensitiveButtonsNeedTheirExactName() {
        never("Send", button("Send…"), button("Send, 2 new messages"), button("Send all"))
        never("حذف", button("حذف!"), button("حذف الكل"), button("حذف، ٣ رسائل جديدة"))
        assertEquals(0, meant("Send", button("Send")))
    }

    @Test fun aFieldIsCalledByItsNameAndNotByItsText() {
        val search = Called("Search: Sara", "", false, true, field = "Search")
        assertEquals(0, meant("Search", search, row("Sara · Hi")))
        assertEquals("The result, not the words typed above it", 1, meant("Sara", Called("Sara", "", false, true, field = "Search"), row("Sara · Hi")))
    }

    @Test fun similarNamesAreReportedAndAtMostThree() {
        val all = listOf(row("سعد · العائلة وصلت"), row("بيت العائلة"), row("العائلة الكبيرة · هلا"), row("العائلة ❤️"), row("العائلة والأصدقاء"), text("العائلة هنا"))
        assertEquals(listOf(3, 2, 4), ScreenText.similar("العائلة", all))
        assertEquals("A shorter name can be the one", listOf(0), ScreenText.similar("Sara Ahmed", listOf(row("Sara · Hi"), row("Al · x"))))
        val said = Titles.none("العائلة", listOf("العائلة \"الكبيرة\"" to "#4", "b" to "#5", "c" to "#6", "d" to "#7"))
        assertTrue(said, "nothing was pressed" in said && "\"العائلة 'الكبيرة'\" #4" in said && "#6" in said && "#7" !in said)
        assertTrue(Titles.several("x", listOf("X" to "#1", "X" to "#2")).startsWith("several elements match \"x\": use #N"))
    }

    @Test fun aStepPlannedAheadNeedsTheExactNameToo() {
        val page = FollowUp.Screen(listOf(FollowUp.Spot(1, "العائلة الكبيرة · هلا", 7, true, false), FollowUp.Spot(2, "Email: a", 7, false, true, field = "Email"),
            FollowUp.Spot(3, "سعد · وين العائلة", 7, true, false)), "")
        fun act(line: String) = ToolCall("b", "act", org.json.JSONObject().put("lines", org.json.JSONArray(listOf(line))))
        fun plan(line: String) = FollowUp.plan(act(line), act("scroll down"), listOf(page))
        assertNull(plan("click @\"العائلة\""))
        assertNull(plan("set @\"العائلة\" 40"))
        assertNotNull(plan("click @\"العائلة الكبيرة\""))
        assertNotNull(plan("type @\"Email\" \"b\""))
        assertNull(plan("type @\"Em\" \"b\""))
    }
}
