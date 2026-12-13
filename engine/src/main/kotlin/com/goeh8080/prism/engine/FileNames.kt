package com.goeh8080.prism.engine

import java.net.URI
import java.net.URLDecoder

object FileNames {
    private val extForMime = mapOf(
        "application/pdf" to "pdf", "application/zip" to "zip", "application/vnd.android.package-archive" to "apk",
        "video/mp4" to "mp4", "audio/mpeg" to "mp3", "image/jpeg" to "jpg", "image/png" to "png",
        "text/plain" to "txt", "application/x-7z-compressed" to "7z", "application/x-rar-compressed" to "rar",
        "video/x-matroska" to "mkv", "image/webp" to "webp", "audio/mp4" to "m4a", "application/json" to "json",
    )

    /** Picks a file name from Content-Disposition, else the URL path, else a fallback. */
    fun detect(url: String, contentDisposition: String?, contentType: String?): String {
        val fromCd = contentDisposition?.let { parseContentDisposition(it) }
        var name = fromCd ?: fromUrl(url) ?: "download"
        name = sanitize(name)
        if (!name.contains('.') && contentType != null) {
            val ext = extForMime[contentType.substringBefore(';').trim().lowercase()]
            if (ext != null) name = "$name.$ext"
        }
        return name
    }

    fun parseContentDisposition(cd: String): String? {
        val star = Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(cd)
        if (star != null) {
            val charset = star.groupValues[1].ifBlank { "UTF-8" }
            return try { URLDecoder.decode(star.groupValues[2].trim().trim('"'), charset) } catch (e: Exception) { null }
        }
        val plain = Regex("filename\\s*=\\s*(\"([^\"]*)\"|[^;]+)", RegexOption.IGNORE_CASE).find(cd) ?: return null
        val v = plain.groupValues[2].ifEmpty { plain.groupValues[1] }.trim().trim('"')
        return v.ifBlank { null }
    }

    fun fromUrl(url: String): String? = try {
        val path = URI(url).rawPath ?: ""
        val last = path.substringAfterLast('/')
        if (last.isBlank()) null else URLDecoder.decode(last.replace("+", "%2B"), "UTF-8")
    } catch (e: Exception) {
        null
    }

    fun sanitize(name: String): String {
        var n = name.substringAfterLast('/').substringAfterLast('\\')
        n = n.replace(Regex("[\\u0000-\\u001f<>:\"|?*]"), "_").trim().trim('.')
        if (n.isEmpty()) n = "download"
        if (n.length > 120) {
            val ext = n.substringAfterLast('.', "")
            n = if (ext.length in 1..8) n.take(110) + "." + ext else n.take(120)
        }
        return n
    }
}
