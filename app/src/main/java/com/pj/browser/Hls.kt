package com.pj.browser

/** Helpers for HLS (.m3u8) master playlists. */
object Hls {
    data class Variant(val uri: String, val bandwidth: Long, val height: Int)

    fun variants(master: String): List<Variant> {
        val lines = master.lines()
        val out = ArrayList<Variant>()
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val h = Regex("RESOLUTION=\\d+x(\\d+)").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue
            out.add(Variant(uri, bw, h))
        }
        return out
    }

    /** Best variant, or the best one not taller than [maxHeight] when given. */
    fun pick(master: String, maxHeight: Int?): Variant? {
        val vs = variants(master)
        if (vs.isEmpty()) return null
        if (maxHeight != null) {
            val ok = vs.filter { it.height in 1..maxHeight }
            if (ok.isNotEmpty()) return ok.maxByOrNull { it.height * 10_000_000_000L + it.bandwidth }
        }
        return vs.maxByOrNull { it.bandwidth }
    }

    /** Quality hint stored in the URL fragment (#pjq=720). The fragment is never sent to servers. */
    fun heightHint(url: String): Int? =
        Regex("pjq=(\\d+)").find(url.substringAfter('#', ""))?.groupValues?.get(1)?.toIntOrNull()
}
