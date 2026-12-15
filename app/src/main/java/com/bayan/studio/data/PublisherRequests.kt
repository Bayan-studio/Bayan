package com.bayan.studio.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** A screen leaving its composition must not cancel another screen's request for the same edition. */
internal class PublisherRequests<K, V>(private val capacity: Int = 512) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = LinkedHashMap<K, Deferred<V>>(16, .75f, true)

    suspend fun get(key: K, fetch: suspend () -> V): V {
        val request = synchronized(entries) {
            entries[key] ?: scope.async(start = CoroutineStart.LAZY) { fetch() }.also { created ->
                entries[key] = created
                if (entries.size > capacity) {
                    val oldest = entries.entries.firstOrNull { it.value.isCompleted }?.key
                    if (oldest != null) entries.remove(oldest)
                }
                created.invokeOnCompletion { error ->
                    if (error != null) synchronized(entries) {
                        if (entries[key] === created) entries.remove(key)
                    }
                }
            }
        }
        return request.await()
    }
}
