package com.radionanny.zametki.net

/** Разбор адреса, введённого вручную: host, host:port, [ipv6]:port или «голый» IPv6. */
object ManualAddress {
    fun parse(text: String, defaultPort: Int): Pair<String, Int>? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val host: String
        var port = defaultPort
        when {
            t.startsWith("[") -> {
                val end = t.indexOf(']')
                if (end < 0) return null
                host = t.substring(1, end)
                val rest = t.substring(end + 1)
                if (rest.startsWith(":")) port = rest.substring(1).toIntOrNull() ?: return null
                else if (rest.isNotEmpty()) return null
            }
            t.count { it == ':' } == 1 -> {
                host = t.substringBefore(':')
                port = t.substringAfter(':').toIntOrNull() ?: return null
            }
            else -> host = t
        }
        if (host.isEmpty() || port !in 1..65535 || host.any { it.isWhitespace() }) return null
        return host to port
    }
}
