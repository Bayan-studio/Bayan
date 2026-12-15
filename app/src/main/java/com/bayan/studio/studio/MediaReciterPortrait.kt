package com.bayan.studio.studio

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.bayan.studio.BayanApplication
import com.bayan.studio.data.ReciterImages
import com.bayan.studio.ui.listening.ReciterPortrait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Clears the old reader immediately and follows portraits that arrive after playback starts. */
internal class MediaReciterPortrait(private val app: BayanApplication, private val scope: CoroutineScope) {
    var bitmap by mutableStateOf<Bitmap?>(null)
        private set
    private var selected: ReciterPortrait? = null
    private var request: Job? = null

    fun select(reciter: ReciterPortrait?) {
        if (selected == reciter) return
        selected = reciter
        request?.cancel()
        val url = reciter?.let(app.listening::portraitFor)
        bitmap = ReciterImages.cached(url)
        if (reciter == null) return
        if (url == null) {
            app.listening.loadCatalogSource(reciter.sourceId)
            app.listening.loadCatalogSource("way2quran.com")
        }
        request = scope.launch {
            snapshotFlow { app.listening.portraitFor(reciter) }.collectLatest { source ->
                val image = source?.let { ReciterImages.cached(it) ?: ReciterImages.load(app, it) }
                if (selected == reciter) bitmap = image
            }
        }
    }
}
