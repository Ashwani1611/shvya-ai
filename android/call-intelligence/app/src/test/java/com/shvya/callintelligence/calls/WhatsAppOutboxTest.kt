package com.shvya.callintelligence.calls

import com.shvya.callintelligence.data.LocalCall
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class WhatsAppOutboxTest {
    private val call = LocalCall(
        eventUuid = UUID.randomUUID().toString(), callLogId = Long.MIN_VALUE + 100,
        sourceCallId = "whatsapp:session", phoneNumber = "+919876543210",
        rawPhoneNumber = "+919876543210", contactName = "", direction = "unknown",
        status = "answered", startedAt = 100_000, answeredAt = 101_000, endedAt = 701_000,
        talkDurationSeconds = 600, totalDurationSeconds = 601,
    )
    @Test fun preservesIdentityAndTimingAcrossProcessRestart() {
        assertEquals(call, WhatsAppOutbox.decode(WhatsAppOutbox.encode(call)))
    }
    @Test fun refusesInvalidTimestamps() {
        assertThrows(IllegalArgumentException::class.java) {
            WhatsAppOutbox.decode(WhatsAppOutbox.encode(call.copy(endedAt = 1)))
        }
    }
    @Test fun refusesNonWhatsappSource() {
        assertThrows(IllegalArgumentException::class.java) {
            WhatsAppOutbox.decode(WhatsAppOutbox.encode(call.copy(sourceCallId = "android_sim:1")))
        }
    }
}
