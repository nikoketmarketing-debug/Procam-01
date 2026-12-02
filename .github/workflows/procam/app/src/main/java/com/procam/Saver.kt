package com.procam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

object Saver {
    val exec = Executors.newSingleThreadExecutor()
    fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun newImage(ctx: Context, name: String, mime: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        return ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
    }

    fun newVideo(ctx: Context, name: String): Pair<Uri, ParcelFileDescriptor>? {
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ProCam")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: return null
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "rw") ?: return null
        return uri to pfd
    }

    fun finish(ctx: Context, uri: Uri?) {
        uri ?: return
        val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        ctx.contentResolver.update(uri, v, null, null)
    }

    fun saveBitmap(ctx: Context, bmp: Bitmap, base: String, fmt: OutFmt) {
        val (ext, mime) = when (fmt) {
            OutFmt.JPEG -> "jpg" to "image/jpeg"; OutFmt.PNG -> "png" to "image/png"
            OutFmt.WEBP -> "webp" to "image/webp"; OutFmt.TIFF -> "tif" to "image/tiff"
        }
        val uri = newImage(ctx, "$base.$ext", mime) ?: return
        ctx.contentResolver.openOutputStream(uri)?.use { os ->
            when (fmt) {
                OutFmt.JPEG -> bmp.compress(Bitmap.CompressFormat.JPEG, 96, os)
                OutFmt.PNG -> bmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                OutFmt.WEBP -> if (Build.VERSION.SDK_INT >= 30) bmp.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, os)
                               else @Suppress("DEPRECATION") bmp.compress(Bitmap.CompressFormat.WEBP, 100, os)
                OutFmt.TIFF -> writeTiff(bmp, os)
            }
        }
        finish(ctx, uri)
    }

    /** TIFF khong nen, RGB 8-bit, little-endian */
    private fun writeTiff(bmp: Bitmap, os: OutputStream) {
        val w = bmp.width; val h = bmp.height
        val bo = BufferedOutputStream(os, 1 shl 16)
        val entries = 10
        val ifdSize = 2 + entries * 12 + 4
        val bpsOff = 8 + ifdSize
        val dataOff = bpsOff + 8
        val head = ByteBuffer.allocate(dataOff).order(ByteOrder.LITTLE_ENDIAN)
        head.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        head.putShort(entries.toShort())
        fun e(tag: Int, type: Int, count: Int, value: Int) { head.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value) }
        e(256, 4, 1, w); e(257, 4, 1, h); e(258, 3, 3, bpsOff); e(259, 3, 1, 1); e(262, 3, 1, 2)
        e(273, 4, 1, dataOff); e(277, 3, 1, 3); e(278, 4, 1, h); e(279, 4, 1, w * h * 3); e(284, 3, 1, 1)
        head.putInt(0)
        head.putShort(8).putShort(8).putShort(8).putShort(0)
        bo.write(head.array())
        val row = IntArray(w); val line = ByteArray(w * 3)
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                line[x * 3] = (p shr 16).toByte(); line[x * 3 + 1] = (p shr 8).toByte(); line[x * 3 + 2] = p.toByte()
            }
            bo.write(line)
        }
        bo.flush()
    }
}
