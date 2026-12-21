package com.virtus.sozklip.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/** Üretilen sahneleri parça parça telefonun Download/SozMuzikKlipAI/<proje> klasörüne kaydeder. */
object ProjectStore {
    fun folder(project: String) = project.trim().ifBlank { "Klip" }.replace(Regex("[\\\\/:*?\"<>|]+"), "_").take(60)

    fun save(ctx: Context, project: String, name: String, bytes: ByteArray, mime: String) = runCatching {
        val dir = "SozMuzikKlipAI/" + folder(project)
        if (Build.VERSION.SDK_INT >= 29) {
            val r = ctx.contentResolver
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + dir)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching
            r.openOutputStream(uri)?.use { it.write(bytes) }
            r.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } else {
            @Suppress("DEPRECATION")
            val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "$dir/$name")
            f.parentFile?.mkdirs(); f.writeBytes(bytes)
        }
    }
}
