package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRequestIdsTest {
    @Test fun retriesCannotReclaimIdsUntilANewCall() {
        val requests = LiveRequestIds()
        assertTrue(requests.claim("request"))
        assertFalse(requests.claim("request"))
        assertTrue(requests.claim("another"))
        assertTrue(LiveRequestIds().claim("request"))
    }

    @Test fun invalidIdsDoNotSpendCapacityAndOldIdsNeverExpire() {
        val requests = LiveRequestIds(1)
        for (id in listOf("", " ", "x".repeat(257))) assertFalse(requests.claim(id))
        assertTrue(requests.claim("first"))
        assertFalse(requests.claim("second"))
        assertFalse(requests.claim("first"))
    }
}
