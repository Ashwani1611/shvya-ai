package com.shvya.callintelligence.calls

import org.junit.Assert.*
import org.junit.Test

class WhatsAppCallEvidenceTest {
    @Test fun normalizesExplicitPhoneHandlesWithoutInventingNumbersFromNames() {
        assertEquals("+919876543210", WhatsAppCallEvidence.phone("+91 (98765) 43210"))
        assertEquals("9876543210", WhatsAppCallEvidence.phone("98765-43210"))
        assertNull(WhatsAppCallEvidence.phone("Lead 9876543210"))
        assertNull(WhatsAppCallEvidence.phone("12345"))
    }
    @Test fun incomingTransitionRetainsDirection() {
        assertEquals("incoming", WhatsAppCallEvidence.direction(null, 1, ""))
        assertEquals("incoming", WhatsAppCallEvidence.direction("incoming", 2, ""))
    }
    @Test fun outgoingDialingIsNotProofOfAnswer() {
        assertEquals("outgoing", WhatsAppCallEvidence.direction(null, 2, "Calling…"))
        assertEquals(0L, WhatsAppCallEvidence.answeredAt(0, 2, false, false, 0, 900_000))
    }
    @Test fun unknownDirectionIsPreservedWhenEvidenceIsAbsent() {
        assertEquals("unknown", WhatsAppCallEvidence.direction(null, 2, ""))
        assertEquals("unknown", WhatsAppCallEvidence.direction(null, 0, "unrecognized localized label"))
    }
    @Test fun chronometerProvidesObservedAnswerTimestamp() {
        assertEquals(100_000L, WhatsAppCallEvidence.answeredAt(0, 2, false, true, 100_000, 900_000))
        assertEquals(0L, WhatsAppCallEvidence.answeredAt(0, 2, false, true, 1_000_000, 900_000))
    }
    @Test fun incomingAnswerAndSubsequentUpdatesUseOneStartTime() {
        assertEquals(900_000L, WhatsAppCallEvidence.answeredAt(0, 2, true, false, 0, 900_000))
        assertEquals(100_000L, WhatsAppCallEvidence.answeredAt(100_000, 2, true, true, 200_000, 900_000))
    }
}
