package com.radionanny.zametki.util

/** Настройка параметров Opus в SDP: 48 кГц, моно, FEC, ограничение среднего битрейта. */
object Sdp {
    fun tuneOpus(sdp: String, maxAverageBitrate: Int, dtx: Boolean): String {
        val lines = sdp.split("\r\n", "\n").toMutableList()
        val rtpmap = Regex("""a=rtpmap:(\d+) opus/48000/2""")
        val pt = lines.firstNotNullOfOrNull { rtpmap.find(it)?.groupValues?.get(1) } ?: return sdp
        val wanted = linkedMapOf(
            "minptime" to "10",
            "useinbandfec" to "1",
            "stereo" to "0",
            "sprop-stereo" to "0",
            "maxaveragebitrate" to maxAverageBitrate.toString(),
            "maxplaybackrate" to "48000",
            "usedtx" to if (dtx) "1" else "0"
        )
        val prefix = "a=fmtp:$pt "
        val idx = lines.indexOfFirst { it.startsWith(prefix) }
        if (idx >= 0) {
            val params = lines[idx].removePrefix(prefix).split(";").filter { it.contains("=") }
                .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
                .toMutableMap()
            params.putAll(wanted)
            lines[idx] = prefix + params.entries.joinToString(";") { "${it.key}=${it.value}" }
        } else {
            val mapIdx = lines.indexOfFirst { rtpmap.containsMatchIn(it) }
            lines.add(mapIdx + 1, prefix + wanted.entries.joinToString(";") { "${it.key}=${it.value}" })
        }
        return lines.joinToString("\r\n")
    }
}
