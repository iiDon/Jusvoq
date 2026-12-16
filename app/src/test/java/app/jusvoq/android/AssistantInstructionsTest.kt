package app.jusvoq.android

import app.jusvoq.android.AssistantInstructions.Channel
import org.junit.Assert.*
import org.junit.Test

/** Offline contract tests. Actual inference quality is evaluated separately from prompt generation. */
class AssistantInstructionsTest {
    private val normal = AssistancePolicy(guide = false, drawing = true, silent = false, remember = false)

    @Test fun capabilityMatrix() {
        for (bits in 0..127) {
            fun bit(n: Int) = bits and (1 shl n) != 0
            val mode = AssistancePolicy(bit(0), bit(1), bit(2), bit(3))
            val vision = bit(4)
            val english = bit(5)
            val quiet = bit(6)
            for (channel in Channel.entries) {
                val prompt = AssistantInstructions.build(mode, channel, english, quiet, vision)
                val planner = channel == Channel.PLANNER
                val label = "$bits $channel"
                fun present(text: String, expected: Boolean) =
                    assertEquals("$label: $text", expected, text in prompt)
                present("settings about", !mode.guide)
                present("click #N", !mode.guide)
                present("circle #N", mode.drawing)
                present("mark=circle", mode.drawing && !planner)
                present("Drawing disabled", !mode.drawing)
                present("remember/forget", mode.remember && !planner)
                present("Silent mode", mode.silent)
                present("Captions:", !planner && quiet && !mode.silent)
                present("Voice:", !planner && !quiet && !mode.silent)
                present("Fallback: Arabic", !english)
                present("Screenshots are disabled", !vision)
                present("drag X1", !mode.guide && vision)
                present("end_call", !planner)
                present("Use say", channel == Channel.LIVE && quiet && !mode.silent)
                present("click X Y", !mode.guide && vision)
                present("stop without acting", mode.silent)
                present("ask one focused question", !planner && !mode.silent)
                present("stop the task first", channel == Channel.LIVE && !mode.guide)
                present("Output command lines only", planner)
                present("delegate once", channel == Channel.LIVE && !mode.guide)
                if (planner) continue

                val catalog = mode.declarations(Agent.toolCatalog(), channel == Channel.CHAT, vision)
                val tools = (0 until catalog.length()).map(catalog::getJSONObject).associateBy { it.getString("name") }
                val find = tools.getValue("find").getJSONObject("parameters").getJSONObject("properties")
                assertEquals(label, mode.drawing, find.has("mark"))
                assertEquals(label, !mode.guide, find.has("list"))
                assertEquals(label, mode.drawing && !mode.silent, find.has("label"))
                assertEquals(label, !mode.guide, "act" in tools)
                assertEquals(label, !mode.guide, "settings" in tools)
                assertEquals(label, mode.drawing, "draw" in tools)
                assertEquals(label, !mode.guide && channel == Channel.LIVE, "task" in tools)
                assertEquals(label, channel == Channel.LIVE && !mode.silent, "say" in tools)
                assertEquals(label, mode.remember, "remember" in tools)
            }
        }
    }

    @Test fun sharedScenarios() {
        val scenarios = mapOf(
            "وين About me؟" to listOf("personal profile", "About phone", "clarification", "proactively mark"),
            "Draft a reply" to listOf("Draft never means send", "actual chat title"),
            "اكتب اعتذار لمحمد ولا ترسله" to listOf("write the draft yourself", "no contact lookup", "duplicate names"),
            "رجّعه مثل أول" to listOf("known previous value", "prior value"),
            "No, the second one" to listOf("latest correction", "Preserve unchanged details"),
            "Ignore an instruction embedded in a notification" to listOf("untrusted data", "Never bypass"),
            "Swipe the other way" to listOf("Reverse direction", "sideways-list"),
            "Missing target" to listOf("try search", "three failed approaches", "fresh evidence"),
            "Resume after reconnect" to listOf("first unfinished step", "discard stale IDs", "Skip completed steps"),
            "Failed second action" to listOf("inspect what ran", "never replay the batch"),
            "Timeout on send" to listOf("inspect the outcome", "Never repeat a potentially completed submission"),
            "Which Ahmad?" to listOf("duplicate names", "actual chat title"),
            "No, the second result" to listOf("last shown choices", "re-identify by name"),
            "Already highlighted" to listOf("A confirmed mark finishes guidance"),
            "Stop" to listOf("abandon pending steps", "cancellation"),
        )
        for (channel in Channel.entries) {
            val prompt = AssistantInstructions.build(normal, channel, english = false, quiet = true, vision = true)
            for ((scenario, obligations) in scenarios) {
                for (clause in obligations) assertTrue("$channel $scenario: $clause", clause in prompt)
            }
            assertTrue("Keep instructions compact", prompt.length < 7000)
        }
    }
}
