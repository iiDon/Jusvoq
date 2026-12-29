package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeoverTest {
    @Test fun aTouchOnAnotherAppStopsTheAgent() {
        assertTrue(takesOver(at = 500, ownTouch = 0, inside = false, asking = 0))
        assertTrue("an older touch of ours says nothing", takesOver(at = 500, ownTouch = 499, inside = false, asking = 0))
    }

    @Test fun aQuickTapOnSendDoesNotCancelTheRequestItSent() {
        assertFalse(takesOver(at = 500, ownTouch = 0, inside = true, asking = 0))
        assertFalse("split screen", takesOver(at = 500, ownTouch = 500, inside = false, asking = 0))
        assertFalse("still moving", takesOver(at = 500, ownTouch = 560, inside = false, asking = 0))
    }

    @Test fun answeringAQuestionIsNotATakeover() = assertFalse(takesOver(at = 500, ownTouch = 0, inside = false, asking = 1))
}
