package app.mappaviaggi.ui

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size

/** Ritrova sul telefono le foto scattate in certi istanti (DATE_TAKEN). */
object PhotoQuery {
    fun byTimes(ctx: Context, times: List<Long>): List<Uri> {
        if (times.isEmpty()) return emptyList()
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val out = ArrayList<Uri>()
        try {
            for (chunk in times.sorted().chunked(400)) {
                val sel = MediaStore.Images.Media.DATE_TAKEN + " IN (" + chunk.joinToString(",") + ")"
                ctx.contentResolver.query(
                    base, arrayOf(MediaStore.Images.Media._ID), sel, null,
                    MediaStore.Images.Media.DATE_TAKEN + " DESC"
                )?.use { c ->
                    val idI = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    while (c.moveToNext()) out.add(ContentUris.withAppendedId(base, c.getLong(idI)))
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun thumb(ctx: Context, uri: Uri, px: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var s = 1
            while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = s }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
        }
    } catch (e: Exception) {
        null
    }
}
