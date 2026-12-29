package app.jusvoq.android

import app.jusvoq.android.StartRules.Missing
import app.jusvoq.android.StartRules.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class StartRulesTest {
    private fun next(trusted: Boolean = true, active: Boolean = false, locked: Boolean = false, missing: Missing? = null) =
        StartRules.next(trusted, active, locked, missing)

    @Test fun `each missing requirement is found in the order of the setup screen`() {
        assertNull(StartRules.missing(model = true, microphone = true, screenAccess = true))
        assertEquals(Missing.Model, StartRules.missing(model = false, microphone = true, screenAccess = true))
        assertEquals(Missing.Microphone, StartRules.missing(model = true, microphone = false, screenAccess = true))
        assertEquals(Missing.ScreenAccess, StartRules.missing(model = true, microphone = true, screenAccess = false))
        assertEquals(Missing.Model, StartRules.missing(model = false, microphone = false, screenAccess = false))
        assertEquals(Missing.Microphone, StartRules.missing(model = true, microphone = false, screenAccess = false))
    }

    @Test fun `starts only when nothing stands in the way`() = assertEquals(Step.Start, next())

    @Test fun `anything missing opens the app`() =
        Missing.entries.forEach { assertEquals(Step.OpenApp, next(missing = it)) }

    @Test fun `a locked phone is unlocked first, whatever is missing`() =
        (Missing.entries + null).forEach { assertEquals(Step.AskUnlock, next(locked = true, missing = it)) }

    @Test fun `a running session is kept`() {
        for (locked in listOf(false, true)) for (missing in Missing.entries + null) {
            assertEquals(Step.Keep, next(active = true, locked = locked, missing = missing))
        }
    }

    @Test fun `without the assistant role a request only opens the app`() {
        for (active in listOf(false, true)) for (locked in listOf(false, true)) for (missing in Missing.entries + null) {
            assertEquals(Step.OpenApp, next(trusted = false, active = active, locked = locked, missing = missing))
        }
    }

    @Test fun `other apps cannot reach the screen that starts without a role`() {
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        fun attribute(tag: String, name: String, key: String): String {
            val nodes = manifest.getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it).attributes }
                .single { it.getNamedItem("android:name").nodeValue == name }.getNamedItem(key).nodeValue
        }
        assertEquals("false", attribute("activity", ".StartActivity", "android:exported"))
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", attribute("service", ".SessionTile", "android:permission"))
    }
}
