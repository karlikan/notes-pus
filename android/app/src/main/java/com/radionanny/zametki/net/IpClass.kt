package com.radionanny.zametki.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

enum class IpClass(val title: String) {
    LOOPBACK("loopback"),
    LINK_LOCAL("локальный канал"),
    PRIVATE_V4("частный IPv4 (локальная сеть)"),
    CGNAT("CGNAT 100.64.0.0/10 (адрес оператора)"),
    PUBLIC_V4("публичный IPv4"),
    ULA_V6("локальный IPv6 (ULA)"),
    GLOBAL_V6("глобальный IPv6"),
    OTHER("другой")
}

/** Классификация адресов: нужна для диагностики NAT/CGNAT и определения типа маршрута. */
object IpClassifier {
    fun classify(addr: InetAddress): IpClass {
        if (addr.isLoopbackAddress) return IpClass.LOOPBACK
        if (addr.isLinkLocalAddress) return IpClass.LINK_LOCAL
        return when (addr) {
            is Inet4Address -> {
                val b = addr.address.map { it.toInt() and 0xff }
                when {
                    b[0] == 10 -> IpClass.PRIVATE_V4
                    b[0] == 172 && b[1] in 16..31 -> IpClass.PRIVATE_V4
                    b[0] == 192 && b[1] == 168 -> IpClass.PRIVATE_V4
                    b[0] == 100 && b[1] in 64..127 -> IpClass.CGNAT
                    b[0] == 0 || b[0] >= 224 -> IpClass.OTHER
                    else -> IpClass.PUBLIC_V4
                }
            }
            is Inet6Address -> {
                val first = addr.address[0].toInt() and 0xff
                when {
                    (first and 0xfe) == 0xfc -> IpClass.ULA_V6
                    (first and 0xe0) == 0x20 -> IpClass.GLOBAL_V6
                    else -> IpClass.OTHER
                }
            }
            else -> IpClass.OTHER
        }
    }

    fun classify(text: String): IpClass? = try {
        // Только числовые адреса: без DNS-запросов.
        if (text.any { it.isLetter() && it !in 'a'..'f' && it !in 'A'..'F' }) null
        else classify(InetAddress.getByName(text))
    } catch (_: Exception) { null }

    fun isLocalScope(c: IpClass?) = c == IpClass.PRIVATE_V4 || c == IpClass.LINK_LOCAL || c == IpClass.ULA_V6 || c == IpClass.LOOPBACK
}
