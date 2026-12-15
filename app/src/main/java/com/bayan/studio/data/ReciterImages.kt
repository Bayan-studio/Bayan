package com.bayan.studio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Bounded publisher images shared by the player, reader directory and Android media controls. */
internal object ReciterImages {
    private data class Decoded(val bitmap: Bitmap, val contentHash: Int)

    private val memory = object : LruCache<String, Decoded>(5 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Decoded) = value.bitmap.allocationByteCount
    }
    private val downloads = Semaphore(4)

    fun cached(url: String?): Bitmap? = url?.let { memory.get(it)?.bitmap }

    suspend fun load(context: Context, url: String): Bitmap? = try {
        downloads.withPermit {
            PublicAssetCache.from(context).get(url, PublicAsset.PORTRAIT, 2 * 1024 * 1024, accept = "image/*") { bytes ->
                val hash = bytes.contentHashCode()
                memory.get(url)?.takeIf { it.contentHash == hash }?.bitmap?.let { return@get it }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val size = maxOf(bounds.outWidth, bounds.outHeight)
                if (size !in 1..8_192) throw IOException("أبعاد الصورة غير مدعومة.")
                val options = BitmapFactory.Options().apply {
                    inSampleSize = 1
                    while (size / inSampleSize > 480) inSampleSize *= 2
                }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    ?: throw IOException("تعذّر عرض الصورة.")
                memory.put(url, Decoded(bitmap, hash))
                bitmap
            }
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        cached(url)
    }
}
