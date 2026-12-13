package com.goeh8080.prism.engine

import java.io.File
import java.io.FileOutputStream

/**
 * Crash-safe resume metadata: written atomically (temp file + fsync + rename) after the data
 * file itself was forced to disk, so the recorded byte ranges are always durable.
 */
data class Checkpoint(
    val url: String,
    val total: Long,
    val etag: String?,
    val lastModified: String?,
    val segments: List<SegmentState>,
) {
    fun save(file: File) {
        val sb = StringBuilder()
        sb.append("prism-checkpoint 1\n")
        sb.append("url=").append(clean(url)).append('\n')
        sb.append("total=").append(total).append('\n')
        if (etag != null) sb.append("etag=").append(clean(etag)).append('\n')
        if (lastModified != null) sb.append("lastModified=").append(clean(lastModified)).append('\n')
        for (s in segments) sb.append("seg=").append(s.start).append(',').append(s.pos).append(',').append(s.end).append('\n')
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw java.io.IOException("cannot replace checkpoint " + file)
        }
    }

    companion object {
        private fun clean(s: String) = s.replace('\n', ' ').replace('\r', ' ')

        fun load(file: File): Checkpoint? {
            if (!file.isFile) return null
            return try {
                val lines = file.readLines(Charsets.UTF_8)
                if (lines.firstOrNull() != "prism-checkpoint 1") return null
                var url: String? = null
                var total = -1L
                var etag: String? = null
                var lm: String? = null
                val segs = mutableListOf<SegmentState>()
                for (l in lines.drop(1)) {
                    val k = l.substringBefore('=')
                    val v = l.substringAfter('=', "")
                    when (k) {
                        "url" -> url = v
                        "total" -> total = v.toLong()
                        "etag" -> etag = v
                        "lastModified" -> lm = v
                        "seg" -> {
                            val p = v.split(',').map { it.toLong() }
                            if (p.size == 3 && p[0] <= p[1] && p[1] <= p[2]) segs += SegmentState(p[0], p[1], p[2])
                        }
                    }
                }
                if (url == null || total <= 0 || segs.isEmpty()) return null
                // The segments must exactly partition [0, total).
                val sorted = segs.sortedBy { it.start }
                var expect = 0L
                for (s in sorted) {
                    if (s.start != expect) return null
                    expect = s.end
                }
                if (expect != total) return null
                Checkpoint(url, total, etag, lm, sorted)
            } catch (e: Exception) {
                null
            }
        }
    }
}
