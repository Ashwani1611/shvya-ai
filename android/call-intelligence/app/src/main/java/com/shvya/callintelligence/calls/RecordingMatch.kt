package com.shvya.callintelligence.calls

import com.shvya.callintelligence.data.LocalCall
import kotlin.math.abs

object RecordingMatch {
    fun choose(filename: String, modified: Long, duration: Long, calls: List<LocalCall>): LocalCall? {
        val numbers = Regex("\\+?\\d[\\d ()-]{5,}\\d").findAll(filename)
            .map { normalize(it.value) }.toList()
        return calls.filter { call ->
            val phone = normalize(call.phoneNumber)
            call.status == "answered" && call.talkDurationSeconds > 0 &&
                phone.length >= 7 && phone in numbers &&
                abs(call.endedAt - modified) <= 120_000L &&
                abs(call.talkDurationSeconds * 1000L - duration) <= 10_000L
        }.singleOrNull()
    }

    private fun normalize(value: String): String {
        val digits = value.filter(Char::isDigit)
        return when {
            digits.length == 12 && digits.startsWith("91") -> digits.drop(2)
            digits.length == 11 && digits.startsWith("0") -> digits.drop(1)
            else -> digits
        }
    }
}
