package io.valdash.loginprobe

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object DebugLogExport {
    fun filename(): String = "VALDASH_DEBUG_" +
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(Date()) + ".txt"

    /** No storage permission, no upload. Android 10+ shared Downloads. */
    fun save(context: Context, text: String): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val name = filename()
        val resolver = context.contentResolver
        var uri: android.net.Uri? = null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VALDASH")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            uri = target
            resolver.openOutputStream(target)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                ?: throw java.io.IOException("Cannot open destination")
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(target, done, null, null) <= 0) throw java.io.IOException("Cannot publish")
            "Download/VALDASH/$name"
        } catch (_: Exception) {
            uri?.let { try { resolver.delete(it, null, null) } catch (_: Exception) {} }
            null
        }
    }
}
