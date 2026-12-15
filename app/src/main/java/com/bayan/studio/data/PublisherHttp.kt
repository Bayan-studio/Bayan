package com.bayan.studio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException

internal fun publisherHttpsUri(address: String): URI? {
    val uri = try { URI(address) } catch (_: URISyntaxException) { return null }
    return uri.takeIf { it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() && it.rawUserInfo == null }
}

private fun publisherRedirect(base: URI, location: String?): URI {
    val reference = location?.trim()?.takeIf { it.isNotEmpty() } ?: throw IOException("عنوان إعادة التوجيه مفقود.")
    val target = try {
        // URI.resolve("?token=…") drops the filename on Android and the JVM.
        if (reference.startsWith('?')) base.toString().substringBefore('#').substringBefore('?') + reference
        else base.resolve(reference).toString()
    } catch (error: IllegalArgumentException) {
        throw IOException("عنوان إعادة التوجيه غير صالح.", error)
    }
    return publisherHttpsUri(target) ?: throw IOException("عنوان إعادة التوجيه غير صالح.")
}

private sealed interface PublisherReply<out T> {
    data class Redirect(val target: URI) : PublisherReply<Nothing>
    data class Complete<T>(val value: T) : PublisherReply<T>
}

/** Open anonymous publisher requests over HTTPS. Recheck each hop before connecting to it. */
internal suspend fun <T> withPublisherResponse(
    url: String,
    connectTimeoutMs: Int = 7_000,
    readTimeoutMs: Int = 9_000,
    method: String = "GET",
    connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
    configure: HttpURLConnection.() -> Unit = {},
    read: suspend (HttpURLConnection, Int) -> T,
): T = withContext(Dispatchers.IO) {
    var next = publisherHttpsUri(url) ?: throw IOException("عنوان المصدر غير صالح.")
    repeat(5) {
        currentCoroutineContext().ensureActive()
        val connection = connect(next)
        val reply = coroutineScope {
            val request = async {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.requestMethod = method
                connection.setRequestProperty("User-Agent", bayanUserAgent)
                connection.configure()
                when (val status = connection.responseCode) {
                    301, 302, 303, 307, 308 -> PublisherReply.Redirect(publisherRedirect(next, connection.getHeaderField("Location")))
                    else -> PublisherReply.Complete(read(connection, status))
                }
            }
            // Disconnect also when the caller cancels a worker blocked in a network read.
            try { request.await() } finally { connection.disconnect() }
        }
        when (reply) {
            is PublisherReply.Redirect -> next = reply.target
            is PublisherReply.Complete -> return@withContext reply.value
        }
    }
    throw IOException("تكررت إعادة التوجيه من المصدر.")
}

internal suspend fun HttpURLConnection.readPublisherBytes(limit: Int, progress: DownloadTransfer.Body? = null): ByteArray {
    val expected = bayanContentLength
    if (expected > limit) throw IOException("حجم بيانات المصدر أكبر من الحد المدعوم.")
    return inputStream.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count > limit - output.size()) throw IOException("حجم بيانات المصدر أكبر من الحد المدعوم.")
            output.write(buffer, 0, count)
            progress?.report(output.size().toLong())
        }
        if (output.size() == 0 || expected >= 0 && output.size().toLong() != expected)
            throw IOException("لم يكتمل تحميل بيانات المصدر.")
        output.toByteArray()
    }
}
