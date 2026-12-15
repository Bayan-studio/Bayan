package com.bayan.studio.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import kotlin.math.roundToInt

/** A bounded, correctly oriented software bitmap for both the editor and the exporter. */
internal fun decodeLocalBitmap(context: Context, uri: Uri, maxEdge: Int): Bitmap {
    require(maxEdge > 0)
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = minOf(1f, maxEdge.toFloat() / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                (info.size.height * scale).roundToInt().coerceAtLeast(1))
        }
    }
    return decodeLegacyBitmap(context, uri, maxEdge)
}

internal fun decodeLegacyBitmap(context: Context, uri: Uri, maxEdge: Int): Bitmap {
    fun stream() = context.contentResolver.openInputStream(uri) ?: throw IOException("تعذّر فتح الصورة.")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    stream().use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "تعذّر قراءة أبعاد الصورة." }
    val orientation = try { stream().use { ExifInterface(it).let { info -> info.rotationDegrees to info.isFlipped } } }
        catch (_: IOException) { 0 to false }
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (largest / inSampleSize / 2 >= maxEdge) inSampleSize *= 2
    }
    val bitmap = stream().use { BitmapFactory.decodeStream(it, null, options) } ?: throw IOException("تعذّر قراءة الصورة.")
    val scale = minOf(1f, maxEdge.toFloat() / maxOf(bitmap.width, bitmap.height))
    val transform = Matrix().apply {
        setScale(if (orientation.second) -scale else scale, scale)
        postRotate(orientation.first.toFloat())
    }
    if (transform.isIdentity) return bitmap
    return try { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true) }
        finally { bitmap.recycle() }
}

internal fun MediaMetadataRetriever.boundedFrameAt(timeUs: Long, width: Int, height: Int): Bitmap? {
    if (Build.VERSION.SDK_INT >= 27) return getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
    val original = getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
    val scale = minOf(width.toFloat() / original.width, height.toFloat() / original.height)
    if (scale >= 1f) return original
    return try { Bitmap.createScaledBitmap(original, (original.width * scale).roundToInt().coerceAtLeast(1),
        (original.height * scale).roundToInt().coerceAtLeast(1), true) } finally { original.recycle() }
}
