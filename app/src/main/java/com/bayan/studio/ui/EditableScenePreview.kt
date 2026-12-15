package com.bayan.studio.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import com.bayan.studio.studio.decodeLocalBitmap
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.bayan.studio.data.*
import com.bayan.studio.studio.EffectsMath
import com.bayan.studio.studio.SceneRenderer
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/** A movable scene: the audio clock remains owned by the ViewModel, never by a drawing view. */
@Composable
fun StudioScenePreview(p: StudioProject, frame: StudioFrame?, surahName: String, time: Long, playing: Boolean,
    modifier: Modifier = Modifier, vm: BayanViewModel? = null, keepVisualsPlaying: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cache = remember(context.applicationContext) { ScenePreviewCache(context.applicationContext, scope) }
    val snapshot by cache.state.collectAsState()
    DisposableEffect(cache) { onDispose { cache.close() } }
    SideEffect { cache.submit(PreviewRequest(p, frame, surahName, time)) }
    val currentProject by rememberUpdatedState(p)
    val currentSnapshot by rememberUpdatedState(snapshot)
    val currentPlaying by rememberUpdatedState(playing)
    val currentVm by rememberUpdatedState(vm)
    val editing = vm != null && vm.previewEditing && !vm.televisionFullscreen
    val accent = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val ratio = if (p.portrait) 9f / 16f else 16f / 9f
        val fittedWidth = if (constraints.hasBoundedHeight) minOf(maxWidth, maxHeight * ratio) else maxWidth
        val fittedHeight = fittedWidth / ratio
        val pixelWidth = with(density) { fittedWidth.roundToPx() }.coerceAtLeast(1)
        val pixelHeight = with(density) { fittedHeight.roundToPx() }.coerceAtLeast(1)
        val media = p.mediaLayers.associateBy { it.id }
        val mediaBounds = p.mediaLayers.filter { layer ->
            val info = snapshot.assets[layer.id]
            layer.visible && !layer.needsRelink && info != null && time >= layer.startMs && time < layer.effectiveEnd(p) &&
                (layer.kind != "video" || time - layer.startMs < info.durationMs)
        }.map { layer ->
            val info = snapshot.assets.getValue(layer.id)
            SceneRenderer.mediaBounds(layer, info.width, info.height, pixelWidth, pixelHeight)
        }
        val currentMediaBounds by rememberUpdatedState(mediaBounds)
        val gestures = if (!editing) Modifier else Modifier.pointerInput(vm, p.id, editing) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val project = currentProject
                val candidates = currentSnapshot.bounds.takeIf { currentSnapshot.projectId == project.id }.orEmpty() + currentMediaBounds
                val order = project.resolvedLayerOrder().withIndex().associate { it.value to it.index }
                val target = candidates.filter { bounds ->
                    (bounds.id != "verse" || project.textLayerVisible) &&
                        bounds.contains(down.position.x / size.width.coerceAtLeast(1), down.position.y / size.height.coerceAtLeast(1))
                }.maxByOrNull { order[it.id] ?: -1 }
                val owner = currentVm ?: return@awaitEachGesture
                if (currentPlaying) owner.stopPlayback()
                if (target != null) owner.selectSceneLayer(target.id, target.ayah)
                val locked = if (target?.id == "verse") project.textLayerLocked
                    else target?.id?.let { project.mediaLayers.firstOrNull { layer -> layer.id == it }?.locked } == true
                var started = false
                var accumulatedPan = Offset.Zero
                var accumulatedZoom = 1f
                try {
                    do {
                        val event = awaitPointerEvent()
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        accumulatedPan += pan
                        accumulatedZoom *= zoom
                        val zoomMotion = abs(1f - accumulatedZoom) * event.calculateCentroidSize(useCurrent = false)
                        if (!started && target != null && !locked &&
                            (accumulatedPan.getDistance() > viewConfiguration.touchSlop || zoomMotion > viewConfiguration.touchSlop)) {
                            owner.beginPreviewTransform(target.id, target.ayah)
                            started = true
                            owner.transformPreview(accumulatedPan.x / size.width.coerceAtLeast(1), accumulatedPan.y / size.height.coerceAtLeast(1), accumulatedZoom)
                        } else if (started) {
                            owner.transformPreview(pan.x / size.width.coerceAtLeast(1), pan.y / size.height.coerceAtLeast(1), zoom)
                        }
                        if (started) event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally { if (started) owner.endPreviewTransform() }
            }
        }
        Box(Modifier.size(fittedWidth, fittedHeight).clipToBounds().background(Color(p.background.toInt()))
            .border(1.dp, Color.Black).then(gestures).testTag("editable-scene-canvas")) {
            if (!p.backgroundNeedsRelink) BackgroundPreview(p, time, playing || keepVisualsPlaying, Modifier.fillMaxSize(),
                muteForPausedRecitation = keepVisualsPlaying)
            p.resolvedLayerOrder().forEachIndexed { index, id ->
                key(p.id, id) {
                    if (id == "verse") {
                        if (p.textLayerVisible) AndroidView(factory = { CachedTextView(it, cache) },
                            update = { it.projectId = p.id; it.renderGeneration = snapshot.generation
                                it.contentDescription = frame?.words?.joinToString(" ") { word -> word.text }; it.invalidate() },
                            modifier = Modifier.fillMaxSize().zIndex(index + 1f))
                    } else media[id]?.takeIf { it.visible && !it.needsRelink }?.let { layer ->
                        val info = snapshot.assets[id]
                        if (layer.kind == "image") {
                            AndroidView(factory = { CachedMediaView(it, cache) }, update = { it.media = layer; it.renderGeneration = snapshot.generation; it.invalidate() },
                                modifier = Modifier.fillMaxSize().zIndex(index + 1f))
                        } else if (info != null) {
                            val bounds = SceneRenderer.mediaBounds(layer, info.width, info.height, pixelWidth, pixelHeight)
                            val active = time >= layer.startMs && time < layer.effectiveEnd(p) && time - layer.startMs < info.durationMs
                            SceneVideo(layer.uri, (time - layer.startMs).coerceAtLeast(0), (playing || keepVisualsPlaying) && active,
                                Modifier.absoluteOffset(x = fittedWidth * bounds.left, y = fittedHeight * bounds.top)
                                    .size(fittedWidth * (bounds.right - bounds.left), fittedHeight * (bounds.bottom - bounds.top))
                                    .alpha(if (active) layer.opacity else 0f).zIndex(index + 1f)) { cache.reportVideoError() }
                        }
                    }
                }
            }
            if (editing && !playing) {
                val selected = vm?.selectedLayerId ?: "verse"
                val selectedLocked = if (selected == "verse") p.textLayerLocked else media[selected]?.locked == true
                val outlined = (snapshot.bounds.takeIf { snapshot.projectId == p.id }.orEmpty() + mediaBounds).filter {
                    it.id == selected && (it.id != "verse" || p.textLayerVisible) && (it.ayah == null || it.ayah == vm?.selectedEffectAyah)
                }
                Canvas(Modifier.fillMaxSize().zIndex(10_000f).testTag("scene-selection-outline").semantics {
                    stateDescription = if (selectedLocked) "حركة الطبقة مقفلة" else "حركة الطبقة متاحة"
                }) {
                    outlined.forEach { bounds ->
                        val left = (bounds.left * size.width).coerceIn(0f, size.width)
                        val top = (bounds.top * size.height).coerceIn(0f, size.height)
                        val right = (bounds.right * size.width).coerceIn(0f, size.width)
                        val bottom = (bounds.bottom * size.height).coerceIn(0f, size.height)
                        drawRect(accent, Offset(left, top), Size((right - left).coerceAtLeast(0f), (bottom - top).coerceAtLeast(0f)),
                            style = Stroke(2.dp.toPx(), pathEffect = if (selectedLocked) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null))
                        if (!selectedLocked) listOf(Offset(left, top), Offset(right, top), Offset(left, bottom), Offset(right, bottom)).forEach { drawCircle(accent, 4.dp.toPx(), it) }
                    }
                }
            }
            val error = snapshot.error ?: if (p.backgroundNeedsRelink) "أعد ربط ملف الخلفية من أدوات الخلفية." else null
            error?.let { Text(it, Modifier.align(Alignment.BottomCenter).background(Color(0xE64A2626)).padding(8.dp).zIndex(20_000f),
                color = Color.White, style = MaterialTheme.typography.bodySmall) }
            if (frame == null) Text("المعاينة جاهزة بعد إعداد النص.", Modifier.align(Alignment.Center).zIndex(20_000f), color = Color.White)
            else if (snapshot.projectId != p.id) Text("تجهيز المعاينة…", Modifier.align(Alignment.Center).zIndex(20_000f), color = Color.White)
        }
    }
}

private data class PreviewRequest(val project: StudioProject, val frame: StudioFrame?, val surah: String, val timeMs: Long)
private data class PreviewAsset(val width: Int, val height: Int, val durationMs: Long = Long.MAX_VALUE)
private data class PreviewSnapshot(val generation: Long = 0, val projectId: String = "", val bounds: List<SceneElementBounds> = emptyList(),
    val assets: Map<String, PreviewAsset> = emptyMap(), val error: String? = null)
private class IdentityKey(private val value: Any) {
    override fun equals(other: Any?): Boolean = other is IdentityKey && other.value === value
    override fun hashCode(): Int = System.identityHashCode(value)
}
private data class TextRenderKey(val projectId: String, val frame: StudioFrame?, val surah: String, val resolution: Int, val portrait: Boolean,
    val style: VerseStyle, val styles: IdentityKey, val effects: TextEffects, val overrides: IdentityKey,
    val annotations: IdentityKey, val sourceFrames: IdentityKey, val sourcePages: IdentityKey, val metadata: MetadataDisplay,
    val reciter: String, val visible: Boolean, val time: Long?, val prelude: String?)
private data class AssetSpec(val id: String, val uri: String, val kind: String, val resolution: Int)

/** One conflated worker; Android drawing only blits cache pixels. No project JSON or main-thread layout. */
private class ScenePreviewCache(private val context: Context, scope: CoroutineScope) {
    private val lock = Any()
    private val requests = Channel<PreviewRequest>(Channel.CONFLATED)
    private val mutableState = MutableStateFlow(PreviewSnapshot())
    val state = mutableState.asStateFlow()
    private val images = mutableMapOf<String, Bitmap>()
    private var assetSpecs = emptyList<AssetSpec>()
    private var assetInfo = emptyMap<String, PreviewAsset>()
    @Volatile private var assetError: String? = null
    private var buffers = emptyList<Bitmap>()
    private var front = -1
    private var frontProjectId = ""
    private var renderKey: TextRenderKey? = null
    private var generation = 0L
    private var closed = false
    private val job = scope.launch(Dispatchers.Default.limitedParallelism(1)) {
        try {
            for (request in requests) {
                ensureActive()
                val rendered=process(request)
                // A static no-op must not register perpetual Compose frame awaiters.
                if(rendered) kotlinx.coroutines.delay(34)
            }
        } finally {
            synchronized(lock) {
                front = -1
                buffers.forEach { it.recycle() }; buffers = emptyList()
                images.values.forEach { it.recycle() }; images.clear()
            }
        }
    }

    fun submit(request: PreviewRequest) { if (!closed) requests.trySend(request) }
    fun close() { closed = true; requests.close(); job.cancel() }
    fun reportVideoError() {
        assetError = "تعذّر تشغيل إحدى طبقات الفيديو. أعد ربط الملف أو اختر صيغة يدعمها الجهاز."
        mutableState.value = mutableState.value.copy(error = assetError)
    }
    private fun process(request: PreviewRequest):Boolean {
        val p = request.project
        val specs = p.mediaLayers.filter { it.visible && !it.needsRelink }.map { AssetSpec(it.id, it.uri, it.kind, p.previewResolution) }
        val assetsChanged = specs != assetSpecs
        if (assetsChanged) loadAssets(specs)
        val frame = request.frame
        val padding = frame != null && (request.timeMs < (p.frames.firstOrNull()?.startMs ?: frame.startMs) ||
            request.timeMs >= p.sourceEndMs())
        val time = request.timeMs.takeUnless { padding || frame == null || !EffectsMath.frameAnimated(p, frame) }?.let { it / 33L * 33L }
        val prelude = p.preludeAt(request.timeMs)
        val key = TextRenderKey(p.id, frame, request.surah, p.previewResolution, p.portrait, p.defaultVerseStyle(), IdentityKey(p.verseStyles),
            p.textEffects, IdentityKey(p.verseEffects), IdentityKey(p.verseAnnotations), IdentityKey(p.frames), IdentityKey(p.sourceAudioPages),
            p.metadataDisplay, p.reciterDisplayName, p.textLayerVisible, time, prelude)
        if (key == renderKey && !assetsChanged) return false
        renderKey = key
        val (width, height) = SceneRenderer.previewDimensions(p)
        var error: String? = assetError
        var bounds = emptyList<SceneElementBounds>()
        try {
            synchronized(lock) {
                if (buffers.firstOrNull()?.let { it.width == width && it.height == height } != true) {
                    front = -1
                    buffers.forEach { it.recycle() }
                    val first = createBitmap(width, height)
                    val second = try { createBitmap(width, height) } catch (failure: Throwable) { first.recycle(); throw failure }
                    buffers = listOf(first, second)
                }
            }
            val back = synchronized(lock) { if (front == 0) 1 else 0 }
            val bitmap = buffers[back]
            bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
            if (frame != null && p.textLayerVisible) SceneRenderer.drawFrame(AndroidCanvas(bitmap), context,
                p.copy(exportResolution = p.previewResolution), request.surah, frame, width, height, transparent = true,
                timeMs = if (prelude != null) request.timeMs else time,
                onBounds = { bounds = it })
            synchronized(lock) { front = back; frontProjectId = p.id }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Throwable) {
            synchronized(lock) { front = -1 }
            error = if (failure is OutOfMemoryError) "ذاكرة الجهاز لا تكفي لهذه المعاينة. اختر دقة أقل." else failure.message ?: "تعذّر تجهيز النص للمعاينة."
        }
        mutableState.value = PreviewSnapshot(++generation, p.id, bounds, assetInfo, error)
        return true
    }

    private fun loadAssets(specs: List<AssetSpec>) {
        val retained = specs.associateBy { it.id }
        synchronized(lock) { images.keys.filter { id -> assetSpecs.firstOrNull { it.id == id } != retained[id] }.toList().forEach { images.remove(it)?.recycle() } }
        val info = mutableMapOf<String, PreviewAsset>()
        assetError = null
        specs.forEach { spec ->
            try {
                if (spec.kind == "image") {
                    val bitmap = synchronized(lock) { images[spec.id] } ?: decodeLocalBitmap(context, spec.uri.toUri(),
                        (spec.resolution * 16f / 9f).roundToInt()).also { decoded -> synchronized(lock) { images[spec.id] = decoded } }
                    info[spec.id] = PreviewAsset(bitmap.width, bitmap.height)
                } else {
                    val reader = MediaMetadataRetriever()
                    try {
                        reader.setDataSource(context, spec.uri.toUri())
                        val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: error("width")
                        val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: error("height")
                        val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("duration")
                        check(width > 0 && height > 0 && duration > 0)
                        info[spec.id] = if (rotation % 180 == 0) PreviewAsset(width, height, duration) else PreviewAsset(height, width, duration)
                    } finally { reader.release() }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Throwable) { assetError = if (failure is OutOfMemoryError) "ذاكرة الجهاز لا تكفي للوسائط. اختر صورًا أصغر أو دقة معاينة أقل."
                else "تعذّر فتح إحدى طبقات الوسائط. أعد ربط ملفها من أدوات الوسائط." }
        }
        assetSpecs = specs
        assetInfo = info
    }

    fun drawText(canvas: AndroidCanvas, projectId: String, width: Int, height: Int, paint: Paint) = synchronized(lock) {
        if (projectId == frontProjectId) buffers.getOrNull(front)?.takeUnless { it.isRecycled }?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint) }
    }
    fun drawMedia(canvas: AndroidCanvas, media: StudioMedia, width: Int, height: Int) = synchronized(lock) {
        if (assetSpecs.firstOrNull { it.id == media.id }?.uri == media.uri)
            images[media.id]?.takeUnless { it.isRecycled }?.let { SceneRenderer.drawMediaBitmap(canvas, it, media, width, height) }
    }
}

private class CachedTextView(context: Context, private val cache: ScenePreviewCache) : View(context) {
    // The worker reuses its pixel buffers. Software drawing finishes under the cache lock;
    // a hardware display list could retain a bitmap after that lock is released.
    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
    var projectId: String = ""
    var renderGeneration: Long = -1L
        set(value) { if (field != value) { field = value; invalidate() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    override fun onDraw(canvas: AndroidCanvas) { cache.drawText(canvas, projectId, width, height, paint) }
}
private class CachedMediaView(context: Context, private val cache: ScenePreviewCache) : View(context) {
    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
    var media: StudioMedia? = null
    var renderGeneration: Long = -1L
        set(value) { if (field != value) { field = value; invalidate() } }
    override fun onDraw(canvas: AndroidCanvas) { media?.let { cache.drawMedia(canvas, it, width, height) } }
}

@OptIn(UnstableApi::class)
@Composable
private fun SceneVideo(uri: String, time: Long, playing: Boolean, modifier: Modifier, onError: () -> Unit) {
    val context = LocalContext.current
    val player = remember(uri) { ExoPlayer.Builder(context).build().apply {
        volume = 0f
        setMediaItem(MediaItem.fromUri(uri))
        prepare()
    } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val foreground = previewVideoInForeground(player, lifecycle)
    val synchronization = remember(player) { SceneVideoSynchronization() }
    val currentError by rememberUpdatedState(onError)
    DisposableEffect(player) {
        val listener = object : Player.Listener { override fun onPlayerError(error: androidx.media3.common.PlaybackException) { currentError() } }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    LaunchedEffect(player, time, playing, foreground) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { player.pause(); return@LaunchedEffect }
        val target = time.coerceAtMost(player.duration.takeIf { it > 0 }?.minus(1) ?: Long.MAX_VALUE)
        val needsSeek = if (!playing) synchronization.lastTime != time || synchronization.lastPlaying != playing
            else player.playbackState == Player.STATE_READY && abs(player.currentPosition - target) > 250
        if (needsSeek && player.currentPosition != target) player.seekTo(target)
        if (player.playWhenReady != playing) player.playWhenReady = playing
        synchronization.lastTime = time; synchronization.lastPlaying = playing
    }
    AndroidView(factory = { TextureView(it).apply { player.setVideoTextureView(this) } }, modifier = modifier)
}

private class SceneVideoSynchronization { var lastTime: Long? = null; var lastPlaying = false }
