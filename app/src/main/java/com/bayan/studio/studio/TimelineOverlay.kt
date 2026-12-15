package com.bayan.studio.studio

import com.bayan.studio.data.effectiveEnd
import com.bayan.studio.data.preludeAt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import com.bayan.studio.data.StudioFrame
import com.bayan.studio.data.StudioMedia
import com.bayan.studio.data.StudioProject
import com.bayan.studio.data.sourceEndMs
import com.bayan.studio.data.resolvedLayerOrder
import java.io.Closeable
import java.io.IOException

/** A full-frame transparent overlay: timed user media, then correctly shaped Arabic. */
@OptIn(UnstableApi::class)
internal class TimelineOverlay(
    private val context: Context,
    private val project: StudioProject,
    private val surahName: String,
    private val frames: List<StudioFrame>,
) : BitmapOverlay(), Closeable {
    private val sceneProject = project.copy(frames = frames)
    private val sourceEndMs = sceneProject.sourceEndMs()
    private val lastWordEndMs = frames.maxOfOrNull { it.endMs } ?: 0L
    private val size = SceneRenderer.dimensions(project)
    private val image = createBitmap(size.first, size.second)
    private val textImage = createBitmap(size.first, size.second)
    private val canvas = Canvas(image)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sources = mutableMapOf<String, Source>()
    private var lastFrameId: String? = null
    private var lastMediaIds: List<String>? = null
    private var lastTextTimeMs: Long? = null
    private var lastPaddingState: Boolean? = null
    private var lastPrelude: String? = null

    /** Run off the main thread before Transformer starts. */
    fun prepare() {
        try {
            project.mediaLayers.filter { it.visible && !it.needsRelink }.forEach { media ->
                require(media.kind in setOf("image", "video")) { "نوع الوسيط غير مدعوم." }
                val uri = media.uri.toUri()
                require(uri.scheme in setOf("content", "file", "android.resource")) { "اختر وسائط محلية." }
                if (media.kind == "image") {
                    val decoded = decodeLocalBitmap(context, uri, maxOf(size.first, size.second))
                    sources[media.id] = Source(media, bitmap = decoded)
                } else {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        check(duration != null && duration > 0) { "الفيديو ${media.name} غير قابل للقراءة." }
                        sources[media.id] = Source(media, retriever = retriever, durationMs = duration)
                    } catch (error: Exception) { retriever.release(); throw error }
                }
            }
        } catch (error: Exception) {
            close()
            throw IOException("تعذر قراءة الوسائط المحلية: ${error.message.orEmpty()}", error)
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val time = presentationTimeUs / 1000
        // Match preview seeking: retain the previous word frame through source pauses.
        val first=frames.firstOrNull()
        val end=sourceEndMs
        val padding=first!=null && (time<first.startMs || time>=lastWordEndMs)
        val frame = when {
            first==null -> null
            time<first.startMs -> first
            time<end+project.tailOutMs -> frameAt(time) ?: first
            else -> null
        }
        val prelude = sceneProject.preludeAt(time)
        val renderTime=if(padding && prelude == null)null else time
        val active = sources.values.filter { time >= it.media.startMs && time < it.media.effectiveEnd(project) &&
            (it.retriever == null || time - it.media.startMs < it.durationMs) }
        val ids = active.map { it.media.id }
        val animatedText = !padding && frame?.let { EffectsMath.frameAnimated(sceneProject, it) } == true
        val updateText = frame?.id != lastFrameId || lastPaddingState!=padding || lastPrelude != prelude || (animatedText && lastTextTimeMs != time)
        if (!updateText && ids == lastMediaIds && active.none { it.retriever != null }) return image
        image.eraseColor(Color.TRANSPARENT)
        if (updateText) {
            textImage.eraseColor(Color.TRANSPARENT)
            if (frame != null) SceneRenderer.drawFrame(Canvas(textImage), context, sceneProject, surahName, frame,
                size.first, size.second, transparent = true, timeMs = renderTime)
            lastTextTimeMs = renderTime
            lastPaddingState = padding
            lastPrelude = prelude
        }
        val activeById = active.associateBy { it.media.id }
        sceneProject.resolvedLayerOrder().forEach { id ->
            if (id == "verse") {
                paint.alpha = 255
                canvas.drawBitmap(textImage, 0f, 0f, paint)
            } else activeById[id]?.let { source ->
                val videoFrame = source.retriever?.boundedFrameAt((time - source.media.startMs).coerceAtLeast(0) * 1000,
                    maxOf(size.first,size.second), maxOf(size.first,size.second))
                val bitmap = videoFrame ?: source.bitmap
                try { bitmap?.let { SceneRenderer.drawMediaBitmap(canvas, it, source.media, size.first, size.second) } }
                finally { videoFrame?.recycle() }
            }
        }
        lastFrameId = frame?.id
        lastMediaIds = ids
        return image
    }

    private fun frameAt(time:Long):StudioFrame? {
        var low=0;var high=frames.lastIndex;var found=-1
        while(low<=high) {
            val middle=(low+high) ushr 1
            if(frames[middle].startMs<=time){found=middle;low=middle+1}else high=middle-1
        }
        return frames.getOrNull(found)
    }

    override fun close() {
        sources.values.forEach { it.bitmap?.recycle(); it.retriever?.release() }
        sources.clear()
        if (!image.isRecycled) image.recycle()
        if (!textImage.isRecycled) textImage.recycle()
    }

    private data class Source(val media: StudioMedia, val bitmap: Bitmap? = null,
        val retriever: MediaMetadataRetriever? = null, val durationMs: Long = 0)
}
