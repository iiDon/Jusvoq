package app.jusvoq.android

import app.jusvoq.android.FollowUp.Screen
import app.jusvoq.android.FollowUp.Spot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FollowUpTest {
    private val page = Screen(listOf(
        Spot(1, "Wi-Fi", 7, pressable = true, editable = false),
        Spot(2, "Name", 7, pressable = false, editable = true),
        Spot(3, "Send", 7, pressable = true, editable = false),
        Spot(4, "", 7, pressable = true, editable = false),
        Spot(5, "Delete", 7, pressable = true, editable = false),
    ), "")
    private fun act(vararg lines: String) = ToolCall("b", "act", JSONObject().put("lines", JSONArray(lines.toList())))
    private val ahead = ToolCall("a", "act", JSONObject().put("lines", JSONArray(listOf("scroll down"))))
    private fun plan(vararg lines: String) = FollowUp.plan(act(*lines), ahead, listOf(page))

    @Test fun onlyKnownTargetsAndScreenFreeStepsMayWait() {
        for (line in listOf("click #1", "hold #1", "click @\"Wi-Fi\"", "type #2 \"Sam\"", "scroll down #1", "open \"Clock\"",
            "settings wifi", "timer 60", "circle #1")) {
            val plan = if (line.startsWith("circle")) FollowUp.plan(
                ToolCall("b", "draw", JSONObject().put("lines", line)), ahead, listOf(page)) else plan(line)
            assertTrue(line, plan!!.valid(page, 7))
        }
        for (line in listOf("click 500 500", "drag 1 1 500 500", "press back", "press enter", "type \"Sam\"",
            "type #2 \"Sam\" enter", "scroll up", "link \"tel:1\"", "click #9", "click @\"Missing\"", "nonsense")) {
            assertNull(line, plan(line))
        }
        assertNull("one unsafe line refuses the step", plan("click #1", "press back"))
    }

    @Test fun sendingDestructiveAndUnnamedButtonsNeverWait() {
        for (line in listOf("click #3", "click @\"Send\"", "click #4", "click #5", "hold #5")) assertNull(line, plan(line))
        val plan = FollowUp.plan(act("click #1"), ahead, listOf(Screen(listOf(Spot(1, "OK", 7, true, false)), "")))!!
        val payment = Screen(listOf(Spot(1, "OK", 7, true, false)), "Total amount")
        assertFalse("a payment screen appeared", plan.valid(payment, 7))
    }

    @Test fun aStaleTargetIsRefused() {
        val plan = plan("click #1")!!
        assertFalse("gone", plan.valid(Screen(page.spots.drop(1), ""), 7))
        assertFalse("a dialog is in front", plan.valid(page, 8))
        assertFalse("hidden screen", plan.valid(null, 7))
        val replaced = Screen(listOf(Spot(9, "Wi-Fi", 7, true, false)), "")
        assertFalse("same name, other element", plan("click @\"Wi-Fi\"")!!.valid(replaced, 7))
        val twice = Screen(page.spots + Spot(9, "Wi-Fi", 7, true, false), "")
        assertFalse("ambiguous name", plan("click @\"Wi-Fi\"")!!.valid(twice, 7))
        assertTrue("opening an app needs no screen", plan("open \"Clock\"")!!.valid(null, null))
    }

    @Test fun aRepeatOrAnotherToolIsRefused() {
        assertNull(plan("scroll down"))
        assertNull(FollowUp.plan(act("timer 60"), act("timer 60"), listOf(page)))
        val settings = ToolCall("b", "settings", JSONObject().put("target", "wifi"))
        assertNotNull(FollowUp.plan(settings, ahead, emptyList()))
        assertNull(FollowUp.plan(settings, act("settings wifi"), emptyList()))
        assertNotNull(FollowUp.plan(ToolCall("b", "find", JSONObject().put("target", "x")), ahead, emptyList()))
        assertNull(FollowUp.plan(ToolCall("b", "find", JSONObject().put("list", "#2")), ahead, listOf(page)))
        assertNull(FollowUp.plan(ToolCall("b", "find_contact", JSONObject().put("name", "x")), ahead, listOf(page)))
    }
}
