package com.bayan.studio.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal val java.net.URLConnection.bayanContentLength: Long
    get() = if (android.os.Build.VERSION.SDK_INT >= 24) contentLengthLong else
        getHeaderField("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: contentLength.toLong()

internal data class DownloadTransferProgress(
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
    val activeBytes: Long = 0,
    val activeTotalBytes: Long? = null,
) {
    val fraction: Float? get() = totalBytes?.takeIf { it > 0 }?.let { downloadedBytes.toFloat() / it }
}

/** Counts only bodies read by an explicit download, including concurrent page parts. */
internal class DownloadTransfer : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DownloadTransfer>

    private val mutableProgress = MutableStateFlow(DownloadTransferProgress())
    val progress = mutableProgress.asStateFlow()
    private var received = 0L
    private var total: Long? = null
    private val running = mutableMapOf<Body, Pair<Long, Long?>>()

    @Synchronized
    fun expect(bytes: Long?) {
        total = bytes
        publish()
    }

    @Synchronized
    fun complete() {
        total = received
        publish()
    }

    @Synchronized
    fun begin(expected: Long?): Body = Body().also {
        running[it] = 0L to expected
        publish()
    }

    @Synchronized
    private fun update(body: Body, bytes: Long, done: Boolean) {
        val (previous, expected) = running.getValue(body)
        received += bytes - previous
        if (done) running.remove(body) else running[body] = bytes to expected
        publish()
    }

    private fun publish() {
        val activeLength = running.values.takeIf { parts -> parts.isNotEmpty() && parts.all { it.second != null } }
            ?.sumOf { checkNotNull(it.second) }
        mutableProgress.value = DownloadTransferProgress(received, total?.takeIf { it >= received },
            running.values.sumOf { it.first }, activeLength)
    }

    inner class Body {
        private var published = 0L
        private var latest = 0L

        fun report(bytes: Long) {
            latest = bytes
            if (bytes - published < 64 * 1024) return
            published = bytes
            update(this, bytes, done = false)
        }

        fun close() = update(this, latest, done = true)
    }
}

internal suspend fun trackDownloadBody(length: Long): DownloadTransfer.Body? =
    currentCoroutineContext()[DownloadTransfer]?.begin(length.takeIf { it > 0 })

internal suspend fun <T> withDownloadBody(length: Long, block: suspend (DownloadTransfer.Body?) -> T): T {
    val body = trackDownloadBody(length)
    return try { block(body) } finally { body?.close() }
}
