package com.github.damontecres.wholphin.api.homemedia

import java.io.IOException

data class ExternalResult(val code: Int, val position: Long?, val duration: Long?) {
    internal fun progress(knownDuration: Long): Pair<Long, Long>? {
        if (code != 0 && code != 1) throw IOException("External playback failed")
        val total = duration?.takeIf { it > 0 } ?: knownDuration
        if (total !in 1L..604800000L) return null
        if (code == 1) return total to total
        val time = position ?: return null
        if (time !in 1L until total) return null
        return time to total
    }
}
