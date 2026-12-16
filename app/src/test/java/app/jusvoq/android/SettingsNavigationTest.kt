package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class SettingsNavigationTest {
    @Test fun acceptedIntentDoesNotClaimTheDestinationWasVerified() {
        for (page in Lines.SETTINGS) {
            val attempts = mutableListOf<String>()
            val receipt = SettingsNavigation.request(page) { attempts.add(it) }
            assertEquals(listOf(page), attempts)
            assertEquals("Requested settings $page; verify the resulting screen", receipt)
        }
    }

    @Test fun fallbackStopsTheBatchAndSuggestsSearchInBothLanguages() {
        val attempts = mutableListOf<String>()
        val failure = assertThrows(ActionFailed::class.java) {
            SettingsNavigation.request("language") { attempts += it; it == "home" }
            fail("A follow-up tap must not run on the fallback screen")
        }
        assertEquals(listOf("language", "home"), attempts)
        val line = "settings language"
        val error = "$line: ${failure.message}"
        assertEquals("I couldn't open that page. Try searching in Settings.",
            SettingsNavigation.failureReply(line, error, english = true))
        assertEquals("ما قدرت أفتح الصفحة المطلوبة. جرّب البحث في الإعدادات.",
            SettingsNavigation.failureReply(line, error, english = false))
        assertNull(SettingsNavigation.failureReply("settings apps", error, english = true))
    }

    @Test fun missingSettingsAppNeverRetriesHome() {
        for (page in listOf("apps", "home")) {
            val attempts = mutableListOf<String>()
            val failure = assertThrows(ActionFailed::class.java) {
                SettingsNavigation.request(page) { attempts += it; false }
            }
            assertEquals(listOf(page, "home").distinct(), attempts)
            val line = "settings $page"
            val error = "$line: ${failure.message}"
            assertEquals("I couldn't open Settings. Please open it manually.",
                SettingsNavigation.failureReply(line, error, english = true))
            assertEquals("ما قدرت أفتح الإعدادات. افتحها يدويًا.",
                SettingsNavigation.failureReply(line, error, english = false))
        }
    }

    @Test fun otherFailuresKeepTheirOwnMeaning() {
        assertNull(SettingsNavigation.failureReply("settings apps", "settings apps: Guide mode cannot act.", true))
        assertNull(SettingsNavigation.failureReply("settings home", "The user must unlock the device first.", false))
        val attempts = mutableListOf<String>()
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            SettingsNavigation.request("about") {
                attempts += it
                throw kotlinx.coroutines.CancellationException("cancelled")
            }
        }
        assertEquals(listOf("about"), attempts)
    }
}
