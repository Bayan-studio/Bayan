package com.bayan.studio.data

import com.bayan.studio.ui.listening.readListeningResponse
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import kotlin.math.abs

/** HTTP metadata of the exact HTTPS asset linked beside the publisher's word clocks. */
internal data class PublishedRecordingAsset(val url: String, val bytes: Long, val etag: String, val modified: String) {
    fun validateDownload(connection: HttpURLConnection) {
        val length = connection.bayanContentLength
        if (connection.url.toExternalForm() != url || (length >= 0 && length != bytes) ||
            (etag.isNotEmpty() && etag != connection.getHeaderField("ETag")) ||
            (modified.isNotEmpty() && modified != connection.getHeaderField("Last-Modified"))) {
            throw IOException("تغيّر ملف التلاوة منذ التحقق من توقيته. أعد تحميل بيانات القارئ.")
        }
    }
}

internal suspend fun PublicAssetCache.recordingAsset(origin: String): PublishedRecordingAsset? {
    val key = "$origin#bayan-http-audio"
    fun decode(json: JSONObject) = PublishedRecordingAsset(json.getString("url"), json.getLong("bytes"),
        json.getString("etag"), json.getString("modified"))
    if (!isOnline()) return cachedJson(key, PublicAsset.SOURCE_JSON)?.let(::decode)
    val response = rememberJson(key, refreshable = true, validate = { require(decode(it).bytes > 0) }) {
        suspend fun probe(method: String) = readListeningResponse(origin, requestMethod = method) { connection ->
            val type = connection.contentType.orEmpty().substringBefore(';')
            if (type.startsWith("text/") || type.contains("json")) throw IOException("رابط التلاوة لم يُرجع ملف صوت.")
            val bytes = connection.bayanContentLength
            if (bytes <= 0) throw IOException("تعذّر التحقق من حجم تسجيل المصدر.")
            JSONObject().put("url", connection.url.toExternalForm()).put("bytes", bytes)
                .put("etag", connection.getHeaderField("ETag").orEmpty())
                .put("modified", connection.getHeaderField("Last-Modified").orEmpty())
        }
        try { probe("HEAD") }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: IOException) { probe("GET") }
    }
    return decode(response)
}

/** The publisher commonly reports whole seconds for a recording with a fractional final second. */
internal fun compatibleRecordingDuration(published: Long, decoded: Long): Boolean =
    published > 0 && decoded > 0 && abs(published - decoded) <= if (published % 1000L == 0L) 1000L else 250L
