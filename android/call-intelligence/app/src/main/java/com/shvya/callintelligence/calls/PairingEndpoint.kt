package com.shvya.callintelligence.calls

/** The address:port shown in Android's pairing-code dialog. No hostnames or remote lookup. */
internal data class PairingEndpoint(val host: String, val port: Int) {
    companion object {
        fun parse(value: String): PairingEndpoint {
            val text = value.trim()
            val split = text.lastIndexOf(':')
            require(split > 0) { "Enter the IP address and port shown with the pairing code." }
            val host = text.substring(0, split).removePrefix("[").removeSuffix("]")
            val port = text.substring(split + 1).toIntOrNull()
            val ipv4 = host.split('.').let { parts ->
                parts.size == 4 && parts.all { part ->
                    part.matches(Regex("[0-9]{1,3}")) && part.toInt() in 0..255
                }
            }
            val ipv6 = ':' in host && host.matches(Regex("[0-9a-fA-F:]+")) &&
                runCatching { java.net.InetAddress.getByName(host) is java.net.Inet6Address }.getOrDefault(false)
            require((ipv4 || ipv6) && port != null && port in 1..65535) {
                "Enter a numeric IP address and a port from 1 to 65535."
            }
            return PairingEndpoint(host, port)
        }
    }
}
