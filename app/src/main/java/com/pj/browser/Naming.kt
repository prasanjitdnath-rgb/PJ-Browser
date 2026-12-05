package com.pj.browser

import android.net.Uri
import android.webkit.MimeTypeMap

object Naming {
    fun sanitize(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').take(120).ifEmpty { "download" }

    fun fromUrl(url: String): String {
        val seg = Uri.parse(url).lastPathSegment ?: "download"
        return sanitize(Uri.decode(seg))
    }

    fun fromContentDisposition(cd: String?): String? {
        if (cd == null) return null
        Regex("filename\\*=(?:UTF-8'')?([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let {
            return sanitize(Uri.decode(it.groupValues[1].trim().trim('"')))
        }
        Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)?.let {
            return sanitize(it.groupValues[1])
        }
        return null
    }

    fun ensureExtension(name: String, mime: String?): String {
        val ext = name.substringAfterLast('.', "")
        if (ext.length in 1..5) return name
        val guessed = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return if (guessed != null) "$name.$guessed" else name
    }

    fun mimeFor(name: String, contentType: String?, kind: MediaKind): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val fromExt = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
        val candidate = fromExt ?: contentType ?: ""
        return when (kind) {
            MediaKind.VIDEO -> if (candidate.startsWith("video/")) candidate else "video/mp4"
            MediaKind.AUDIO -> if (candidate.startsWith("audio/")) candidate else "audio/mpeg"
            MediaKind.IMAGE -> if (candidate.startsWith("image/")) candidate else "image/jpeg"
            MediaKind.OTHER -> candidate.ifEmpty { "application/octet-stream" }
        }
    }

    fun kindFromMime(mime: String?, name: String): MediaKind {
        val m = (mime ?: "").lowercase()
        return when {
            m.startsWith("video/") -> MediaKind.VIDEO
            m.startsWith("audio/") -> MediaKind.AUDIO
            m.startsWith("image/") -> MediaKind.IMAGE
            else -> MediaSniffer.classify(name) ?: MediaKind.OTHER
        }
    }

    fun fmtBytes(b: Long): String {
        if (b < 1024) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = b.toDouble() / 1024
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return String.format("%.1f %s", v, units[i])
    }

    fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"

    fun fmtEta(seconds: Long): String =
        if (seconds >= 3600) String.format("%d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
        else String.format("%d:%02d", seconds / 60, seconds % 60)
}
