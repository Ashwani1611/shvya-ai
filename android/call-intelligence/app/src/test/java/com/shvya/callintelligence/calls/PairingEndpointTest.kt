package com.shvya.callintelligence.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingEndpointTest {
    @Test fun parsesAndroidPairingAddressAndPort() {
        assertEquals(PairingEndpoint("192.168.1.5", 37001), PairingEndpoint.parse(" 192.168.1.5:37001 "))
    }

    @Test fun parsesBracketedIpv6WithoutLosingAddress() {
        assertEquals(PairingEndpoint("fe80::1234", 37001), PairingEndpoint.parse("[fe80::1234]:37001"))
    }

    @Test fun rejectsMissingInvalidAndOutOfRangePorts() {
        listOf("192.168.1.5", "192.168.1.5:", "192.168.1.5:0", "192.168.1.5:65536",
            "192.168.1.5:abc", "999.168.1.5:37001", "abc:37001", "[:::]:37001", "example.com:37001", "https://192.168.1.5:37001").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { PairingEndpoint.parse(value) }
        }
    }
}
