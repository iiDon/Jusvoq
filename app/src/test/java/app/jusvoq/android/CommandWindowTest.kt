package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CommandWindowTest {
    @Test fun screenInputChecksCurrentWindowExactlyOnce() {
        val commands = listOf("click", "hold", "type", "drag", "scroll", "set", "do").map { Command(it) } +
            Lines.parse("press enter")
        for (command in commands) {
            var reads = 0
            for (isPrivate in listOf(true, false)) {
                assertEquals(command.verb, isPrivate, command.blockedByPrivateScreen { reads++; isPrivate })
            }
            assertEquals(command.verb, 2, reads)
        }
    }

    @Test fun navigationAndNonInputCommandsSkipTheExtraWindowCheck() {
        val commands = listOf("settings battery", "open \"Settings\"", "press back", "press home", "press close_shade", "wait 100")
        for (line in commands) {
            assertFalse(Lines.parse(line).blockedByPrivateScreen { error("Unexpected window read") })
        }
    }
}
