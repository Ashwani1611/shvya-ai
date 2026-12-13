package com.shvya.callintelligence.calls

import java.util.Locale

object WhatsAppCallEvidence {
    fun phone(value: String): String? {
        if (!value.trim().matches(Regex("[+0-9 ()-]+"))) return null
        val normalized = value.filter { it.isDigit() || it == '+' }
        return normalized.takeIf { it.matches(Regex("\\+?[0-9]{7,15}")) }
    }

    fun direction(previous: String?, type: Int, text: String): String {
        if (previous in setOf("incoming", "outgoing")) return previous!!
        if (type == 1) return "incoming"
        val label = text.trim().lowercase(Locale.ROOT)
        return if (label in setOf("calling", "calling…", "calling...", "outgoing call")) "outgoing" else "unknown"
    }

    fun answeredAt(previous: Long, type: Int, wasIncoming: Boolean,
        chronometer: Boolean, timer: Long, now: Long): Long = when {
        previous > 0 -> previous
        chronometer && timer in (now - 14_400_000)..now && timer > 0 -> timer
        type == 2 && wasIncoming -> now
        else -> 0L
    }
}
