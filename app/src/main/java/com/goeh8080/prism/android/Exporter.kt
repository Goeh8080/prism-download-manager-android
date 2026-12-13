package com.goeh8080.prism.android

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/** Moves a finished staging file into public Downloads/Prism so it shows up in My Files. */
object Exporter {
    fun mimeFor(name: String, serverType: String?): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        val st = serverType?.substringBefore(';')?.trim()
        return if (!st.isNullOrBlank() && st != "application/octet-stream") st else "application/octet-stream"
    }

    fun export(context: Context, staging: File, name: String, mime: String): Uri {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Prism")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore refused the file")
            try {
                resolver.openOutputStream(uri, "w")!!.use { out -> staging.inputStream().use { it.copyTo(out, 1 shl 20) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            staging.delete()
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Prism")
            dir.mkdirs()
            var out = File(dir, name)
            var i = 1
            val base = name.substringBeforeLast('.')
            val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            while (out.exists()) out = File(dir, "$base ($i)$ext").also { i++ }
            staging.inputStream().use { input -> out.outputStream().use { input.copyTo(it, 1 shl 20) } }
            staging.delete()
            MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf(mime), null)
            FileProvider.getUriForFile(context, "com.goeh8080.prism.android.files", out)
        }
    }
}
