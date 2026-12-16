package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveWindowProofTest {
    private data class Epoch(val value: Int)

    private val epoch = Epoch(1)
    private val owner = "app.example"
    private val proof = ActiveWindowProof(7, owner, epoch)

    @Test fun exactWindowAndOwnerMatchOnlyInTheOriginalEpoch() {
        assertTrue(proof.matches(7, owner, epoch))
        assertFalse(proof.matches(7, owner, epoch.copy()))
        assertFalse(proof.matches(8, owner, epoch))
        assertFalse(proof.matches(7, "app.other", epoch))
        assertFalse(proof.matches(7, "App.example", epoch))
    }

    @Test fun absentOrBlankOwnersCannotProveIdentity() {
        assertFalse(proof.matches(7, null, epoch))
        for (blank in listOf("", " \t")) {
            assertFalse(proof.matches(7, blank, epoch))
            assertFalse(proof.copy(owner = blank).matches(7, blank, epoch))
        }
    }

    @Test fun windowZeroIsValidButMatchingNegativeIdsAreNot() {
        assertTrue(proof.copy(id = 0).matches(0, owner, epoch))
        assertFalse(proof.copy(id = -1).matches(-1, owner, epoch))
    }
}
