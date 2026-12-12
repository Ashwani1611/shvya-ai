package com.shvya.callintelligence.calls

import com.shvya.callintelligence.data.LocalCall
import kotlin.math.abs

object CapturedRecordingMatch {
    fun choose(started: Long, ended: Long, source: String, exactId: String, calls: List<LocalCall>): LocalCall? {
        if (ended <= started) return null
        return calls.filter { call ->
            val prefix = call.sourceCallId.substringBefore(':')
            val sameSource = if (source == "android_sim") prefix !in setOf("whatsapp", "whatsapp_business")
                else prefix == source
            call.status == "answered" && call.talkDurationSeconds > 0 && sameSource &&
                (exactId.isBlank() || call.sourceCallId == exactId) &&
                abs(call.endedAt - ended) <= 10_000 &&
                call.startedAt <= started + 3000 && call.endedAt > started &&
                call.talkDurationSeconds * 1000L <= ended - started + 5000
        }.singleOrNull()
    }
}
