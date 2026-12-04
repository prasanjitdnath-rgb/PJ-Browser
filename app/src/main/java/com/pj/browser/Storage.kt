package com.pj.browser

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/** Saves finished downloads into the public Movies / Music / Pictures / Download folders ("PJ Browser" subfolder). */
object Storage {
    private const val FOLDER = "PJ Browser"

    fun save(ctx: Context, part: File, name: String, mime: String, kind: MediaKind): String {
        val dirName = when (kind) {
            MediaKind.VIDEO -> Environment.DIRECTORY_MOVIES
            MediaKind.AUDIO -> Environment.DIRECTORY_MUSIC
            MediaKind.IMAGE -> Environment.DIRECTORY_PICTURES
            MediaKind.OTHER -> Environment.DIRECTORY_DOWNLOADS
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val collection: Uri = when (kind) {
                MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaKind.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaKind.OTHER -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dirName/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(collection, values) ?: throw java.io.IOException("Could not create file in MediaStore")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    part.inputStream().use { it.copyTo(out) }
                } ?: throw java.io.IOException("Could not open output stream")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(dirName), FOLDER).apply { mkdirs() }
            val base = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            var f = File(dir, name)
            var i = 1
            while (f.exists()) {
                f = File(dir, if (ext.isEmpty()) "$base ($i)" else "$base ($i).$ext")
                i++
            }
            part.copyTo(f)
            MediaScannerConnection.scanFile(ctx, arrayOf(f.path), arrayOf(mime), null)
            return Uri.fromFile(f).toString()
        }
    }

    fun delete(ctx: Context, savedUri: String) {
        try {
            val uri = Uri.parse(savedUri)
            if (uri.scheme == "file") File(uri.path ?: return).delete()
            else ctx.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }
}
