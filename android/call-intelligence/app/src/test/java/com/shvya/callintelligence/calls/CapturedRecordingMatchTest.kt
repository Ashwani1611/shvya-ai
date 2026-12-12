package com.shvya.callintelligence.calls

import com.shvya.callintelligence.data.LocalCall
import org.junit.Assert.*
import org.junit.Test

class CapturedRecordingMatchTest {
    private val call = LocalCall(
        eventUuid = "event", callLogId = 1, sourceCallId = "sim-1", phoneNumber = "+919876543210",
        rawPhoneNumber = "9876543210", contactName = "", direction = "incoming",
        status = "answered", startedAt = 100_000, endedAt = 700_000, talkDurationSeconds = 600,
    )
    @Test fun attachesTenMinuteAnsweredCall() {
        assertEquals(call, CapturedRecordingMatch.choose(100_000, 700_000, "android_sim", "", listOf(call)))
    }
    @Test fun rejectsMissedAndTruncatedAudio() {
        assertNull(CapturedRecordingMatch.choose(100_000, 700_000, "android_sim", "", listOf(call.copy(status = "missed"))))
        assertNull(CapturedRecordingMatch.choose(300_000, 700_000, "android_sim", "", listOf(call)))
    }
    @Test fun rejectsOverlappingSimCallsAndWrongSource() {
        assertNull(CapturedRecordingMatch.choose(100_000, 700_000, "android_sim", "", listOf(call, call.copy(callLogId = 2))))
        assertNull(CapturedRecordingMatch.choose(100_000, 700_000, "whatsapp", "", listOf(call)))
    }
    @Test fun whatsappRequiresExactCallIdentity() {
        val whatsapp = call.copy(sourceCallId = "whatsapp:session")
        assertEquals(whatsapp, CapturedRecordingMatch.choose(
            100_000, 700_000, "whatsapp", "whatsapp:session", listOf(call, whatsapp)))
        assertNull(CapturedRecordingMatch.choose(
            100_000, 700_000, "whatsapp", "whatsapp:other", listOf(whatsapp)))
    }
}
