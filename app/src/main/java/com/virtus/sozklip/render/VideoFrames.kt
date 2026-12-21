package com.virtus.sozklip.render

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File

/** AI videoyu oluşturucunun oynattığı 16 fps JPEG karelere çevirir. */
object VideoFrames {
    fun extract(mp4: ByteArray, dir: File, maxW: Int): File {
        dir.mkdirs()
        val tmp = File(dir, "v.mp4").apply { writeBytes(mp4) }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(tmp.path)
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val n = (durMs * 16 / 1000).toInt().coerceIn(2, 160)
            for (k in 0 until n) {
                val us = k * 1_000_000L / 16
                val bm = (if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, maxW, maxW)
                          else r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)) ?: continue
                File(dir, "%04d.jpg".format(k)).outputStream().use { bm.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bm.recycle()
            }
        } finally { r.release(); tmp.delete() }
        if ((dir.listFiles()?.count { it.extension == "jpg" } ?: 0) < 2) throw Exception("video kareleri okunamadı")
        return dir
    }
}
