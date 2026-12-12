package com.shvya.callintelligence.calls

import com.shvya.callintelligence.data.LocalCall
import org.junit.Assert.*
import org.junit.Test

class RecordingMatchTest {
    private val call = LocalCall(
        eventUuid = "event", callLogId = 1, sourceCallId = "sim-1",
        phoneNumber = "+919876543210", rawPhoneNumber = "9876543210", contactName = "",
        direction = "incoming", status = "answered", startedAt = 100_000,
        endedAt = 700_000, talkDurationSeconds = 600,
    )

    @Test fun matchesTenMinuteCall() {
        assertEquals(call, RecordingMatch.choose("call_9876543210.m4a", 700_000, 600_000, listOf(call)))
    }

    @Test fun rejectsMissedCalls() {
        assertNull(RecordingMatch.choose("call_9876543210.m4a", 700_000, 600_000, listOf(call.copy(status = "missed"))))
    }

    @Test fun rejectsAmbiguousCalls() {
        assertNull(RecordingMatch.choose("call_9876543210.m4a", 700_000, 600_000,
            listOf(call, call.copy(callLogId = 2))))
    }

    @Test fun rejectsWrongNumberTimeAndDuration() {
        assertNull(RecordingMatch.choose("call_9876543211.m4a", 700_000, 600_000, listOf(call)))
        assertNull(RecordingMatch.choose("call_9876543210.m4a", 900_000, 600_000, listOf(call)))
        assertNull(RecordingMatch.choose("call_9876543210.m4a", 700_000, 30_000, listOf(call)))
    }

    @Test fun matchesIndianCountryCodeAndRejectsDifferentCountry() {
        assertEquals(call, RecordingMatch.choose("call_+919876543210.m4a", 700_000, 600_000, listOf(call)))
        assertNull(RecordingMatch.choose("call_+449876543210.m4a", 700_000, 600_000, listOf(call)))
    }
}
