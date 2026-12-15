package com.bayan.studio.data

import android.content.Context
import android.net.ConnectivityManager
import com.bayan.studio.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

internal const val bayanUserAgent = "BayanAndroid/${BuildConfig.VERSION_NAME}"

internal enum class PublicAsset { CATALOG, INDEX, PORTRAIT, SOURCE_JSON }
internal const val PUBLISHER_METADATA_AGE_MS = 15 * 60_000L

/** Disk cache for public metadata and images, retained across processes. Audio bypasses it. */
internal class PublicAssetCache(
    private val root: File,
    private val connected: () -> Boolean,
    private val connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val locks = Array(64) { Mutex() }
    @Volatile private var refreshAfter = 0L
    fun isOnline(): Boolean = connected()
    fun publisherWindow(): Long = maxOf(now() / PUBLISHER_METADATA_AGE_MS * PUBLISHER_METADATA_AGE_MS, refreshAfter)
    fun refreshPublishers() { refreshAfter = now() }

    /** Read the last complete JSON response without joining or starting a network request. */
    suspend fun cachedJson(url: String, kind: PublicAsset): JSONObject? = withContext(Dispatchers.IO) {
        val file = cacheFile(url, kind, "application/json", null)
        read(file, JSON_LIMIT)?.let { entry -> parseCached(entry.bytes) { JSONObject(it.toString(Charsets.UTF_8)) } }
    }

    suspend fun <T : Any> get(
        url: String,
        kind: PublicAsset,
        limit: Int,
        accept: String? = null,
        language: String? = null,
        retained: (suspend () -> ByteArray?)? = null,
        refreshable: Boolean = kind == PublicAsset.CATALOG,
        parse: (ByteArray) -> T,
    ): T = readOrFetch(url, kind, limit, accept, language, refreshable, parse) {
        retained?.invoke()?.takeIf { it.isNotEmpty() && it.size <= limit }?.let { bytes ->
            val value = parseCached(bytes, parse)
            if (value != null) return@readOrFetch Fetched(value, bytes)
        }
        if (!connected()) throw IOException("اتصل بالإنترنت لتحميل بيانات المصدر أول مرة.")
        val response = request(url, limit, accept, language)
        Fetched(parse(response.bytes), response.bytes.takeIf { response.cacheable })
    }

    suspend fun rememberJson(
        url: String,
        refreshable: Boolean = false,
        validate: (JSONObject) -> Unit,
        fetch: suspend () -> JSONObject,
    ): JSONObject = readOrFetch(url, PublicAsset.SOURCE_JSON, JSON_LIMIT, "application/json", null, refreshable, { bytes ->
        JSONObject(bytes.toString(Charsets.UTF_8)).also(validate)
    }) {
        val json = fetch().also(validate)
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        Fetched(json, bytes.takeIf { it.size <= JSON_LIMIT })
    }

    private suspend fun <T : Any> readOrFetch(
        url: String,
        kind: PublicAsset,
        limit: Int,
        accept: String?,
        language: String?,
        refreshable: Boolean,
        parse: (ByteArray) -> T,
        fetch: suspend () -> Fetched<T>,
    ): T = withContext(Dispatchers.IO) {
        val target = cacheFile(url, kind, accept, language)
        locks[target.name.hashCode() and (locks.size - 1)].withLock {
            val disk = read(target, limit)
            if (disk != null && (!refreshable || disk.checkedAt in publisherWindow()..now() || !connected())) {
                if (disk.bytes.isEmpty()) throw QuranAudioSourceException(404)
                parseCached(disk.bytes, parse)?.let { return@withLock it }
            }
            val checkedAt = now()
            val result = try { fetch() } catch (gone: QuranAudioSourceException) {
                if (refreshable && gone.status in setOf(404, 410)) write(target, url, byteArrayOf(), checkedAt)
                throw gone
            }
            currentCoroutineContext().ensureActive()
            if (result.bytes != null) write(target, url, result.bytes, checkedAt) else target.delete()
            result.value
        }
    }

    private fun cacheFile(url: String, kind: PublicAsset, accept: String?, language: String?): File {
        val key = MessageDigest.getInstance("SHA-256")
            .digest("$kind\n$url\n$accept\n$language".toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(root, kind.name.lowercase()), key)
    }

    private fun <T : Any> parseCached(bytes: ByteArray, parse: (ByteArray) -> T): T? = try {
        parse(bytes)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private data class Entry(val bytes: ByteArray, val checkedAt: Long)
    private fun read(file: File, limit: Int): Entry? = try {
        DataInputStream(file.inputStream().buffered()).use { input ->
            // Keep reading the original header so existing cached assets are reusable.
            input.readUTF()
            input.readUTF()
            input.readUTF()
            val checkedAt = input.readLong()
            val size = input.readInt()
            if (size !in 0..limit) throw IOException("حجم الملف المؤقت غير صالح.")
            Entry(ByteArray(size).also(input::readFully), checkedAt)
        }
    } catch (_: IOException) {
        null
    }

    private fun write(file: File, url: String, bytes: ByteArray, checkedAt: Long) {
        val directory = file.parentFile ?: return
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return
        val temporary = File(directory, ".${file.name}.tmp")
        try {
            DataOutputStream(temporary.outputStream().buffered()).use { output ->
                output.writeUTF(url)
                output.writeUTF("")
                output.writeUTF("")
                output.writeLong(checkedAt)
                output.writeInt(bytes.size)
                output.write(bytes)
            }
            // rename(2) atomically replaces a file on the same Android filesystem.
            if (!temporary.renameTo(file)) throw IOException("تعذّر تحديث الذاكرة المؤقتة.")
        } catch (_: IOException) {
            // The verified response remains available if the temporary disk store is full.
        } finally {
            temporary.delete()
        }
    }

    private suspend fun request(url: String, limit: Int, accept: String?, language: String?): Response =
        withPublisherResponse(url, readTimeoutMs = 12_000, connect = connect, configure = {
            accept?.let { setRequestProperty("Accept", it) }
            language?.let { setRequestProperty("Accept-Language", it) }
        }) { connection, code ->
            if (code != HttpURLConnection.HTTP_OK) {
                if (code == 404 || code == 410) throw QuranAudioSourceException(code)
                throw IOException("تعذّر الوصول إلى المصدر ($code).")
            }
            val noStore = connection.getHeaderField("Cache-Control").orEmpty().split(',')
                .any { it.trim().equals("no-store", ignoreCase = true) }
            Response(connection.readPublisherBytes(limit), !noStore)
        }

    private data class Fetched<T>(val value: T, val bytes: ByteArray?)
    private data class Response(val bytes: ByteArray, val cacheable: Boolean)

    companion object {
        private const val JSON_LIMIT = 32 * 1024 * 1024
        private var shared: PublicAssetCache? = null

        @Synchronized
        fun from(context: Context): PublicAssetCache {
            val directory = File(context.cacheDir, "public-assets-v1")
            shared?.takeIf { it.root == directory }?.let { return it }
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            return PublicAssetCache(directory, connected = { connectivity?.activeNetwork != null }).also { shared = it }
        }
    }
}
