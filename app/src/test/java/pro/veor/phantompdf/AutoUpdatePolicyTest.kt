package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class AutoUpdatePolicyTest {
    @Test fun coldStartChecksEvenAfterPreviousSession() {
        val first=AutoUpdatePolicy()
        first.recordAttempt(1_000L)
        assertFalse(first.shouldCheck(1_001L))
        assertTrue(AutoUpdatePolicy().shouldCheck(1_001L))
    }
    @Test fun rapidPickerReturnDoesNotPollAgain() {
        val policy=AutoUpdatePolicy()
        policy.recordAttempt(1_000L)
        assertFalse(policy.shouldCheck(30_999L))
        assertTrue(policy.shouldCheck(31_000L))
    }
    @Test fun newVersionIsAnnouncedAndDismissedVersionDoesNotSpam() {
        val policy=AutoUpdatePolicy()
        assertFalse(policy.recordOffer(null))
        assertTrue(policy.recordOffer(14))
        assertFalse(policy.recordOffer(14))
        assertTrue(policy.recordOffer(15))
        assertFalse(policy.recordOffer(15))
    }
}
