package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessSetupTest {
    private val service = "app.jusvoq.android.PhoneControl"
    private fun on(setting: String?, app: String = "app.jusvoq.android") = AccessSetup.listed(setting, app, service)

    @Test fun findsOnlyThisServiceInTheSystemList() {
        assertTrue(on("app.jusvoq.android/app.jusvoq.android.PhoneControl"))
        assertTrue(on("a.b/a.b.C:app.jusvoq.android/.PhoneControl"))
        assertTrue(on("app.jusvoq.android.debug/$service", "app.jusvoq.android.debug"))
        for (other in listOf(null, "", "null", "a.b/.PhoneControl", "app.jusvoq.android.debug/$service", "app.jusvoq.android/.Other"))
            assertFalse("$other", on(other))
    }
}
