package com.bayan.studio.studio

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.bayan.studio.data.*
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.PriorityQueue
import kotlin.math.abs

/** Renders the editable word timeline and local media into H.264/AAC MP4 on the device. */
@OptIn(UnstableApi::class)
class VideoExporter(context: Context) {
    private val context = context.applicationContext

    suspend fun export(project: StudioProject, surahName: String, verses: List<Verse>, onProgress: (Int) -> Unit): Uri {
        return export(project, surahName, verses, null, onProgress)
    }

    suspend fun export(project: StudioProject, surahName: String, verses: List<Verse>, destination: Uri?, onProgress: (Int) -> Unit): Uri {
        require(destination?.scheme == "content" || destination == null && android.os.Build.VERSION.SDK_INT >= 29) {
            "اختر مكان حفظ الفيديو قبل بدء التصدير."
        }
        val sourceRepository = QuranRepository(context)
        sourceRepository.initializeChapters()
        sourceRepository.ensureChapter(project.surahId)
        if (project.includeBasmalah && project.startAyah == 1 && project.surahId !in setOf(1, 9)) sourceRepository.ensureChapter(1)
        require(project.secondsPerVerse in 1..60 && project.startAyah > 0 && project.endAyah >= project.startAyah)
        require(project.exportFrameRate in ExportQuality.frameRates) { "اختر معدل تصدير 30 أو 60 إطارًا في الثانية." }
        require(project.sourceAudioComplete) { "انتظر اكتمال تجهيز صفحات المشروع قبل تصدير النطاق كاملًا." }
        val selected = verses.filter { it.surahId == project.surahId && it.number in project.startAyah..project.endAyah }.sortedBy { it.number }
        require(selected.map { it.number } == (project.startAyah..project.endAyah).toList() && selected.all { it.text.isNotBlank() }) {
            "نص الآيات المختارة غير مكتمل. أعد تحميل السورة قبل التصدير."
        }
        val canonicalVerses = sourceRepository.verses(project.surahId).filter { it.number in project.startAyah..project.endAyah }
        require(selected == canonicalVerses) { "نص الآيات لا يطابق مصدر Quran.com. أعد فتح المشروع عبر الإنترنت." }
        val workDir = File(context.cacheDir, "bayan-export-${UUID.randomUUID()}")
        var published: Uri? = null
        var completed = false
        var overlay: TimelineOverlay? = null
        var timingLoader: QuranTimingRepository? = null
        try {
            withContext(Dispatchers.Main.immediate) { onProgress(0) }
            withContext(Dispatchers.IO) { check(workDir.mkdirs()) { "تعذر إنشاء ملفات التصدير المؤقتة." } }
            val cachedTimingAudioValid = withContext(Dispatchers.IO) {
                if(project.sourceAudioPages.isNotEmpty())project.sourceAudioPages.all { page ->
                    runCatching { require(page.uri.toUri().scheme in setOf("file","content"));verifyAudioInput(page.uri.toUri());true }.getOrDefault(false)
                } else project.timingAudioUri?.let { runCatching { verifyAudioInput(it.toUri()); true }.getOrDefault(false) } == true
            }
            val loaded = if (project.includeRecitation && project.audioUri == null &&
                (project.frames.isEmpty() || !cachedTimingAudioValid)) {
                val repo = QuranRepository(context)
                repo.initializeChapters()
                repo.ensureChapter(project.surahId)
                if (project.includeBasmalah && project.startAyah == 1 && project.surahId !in setOf(1,9)) repo.ensureChapter(1)
                timingLoader = QuranTimingRepository(context)
                checkNotNull(timingLoader).load(project, repo)
            } else null
            var analyzedCachedSource = false
            val timedProject = when {
                loaded != null -> project.copy(timingAudioUri=loaded.audioUri,timingOffsetMs=loaded.offsetMs,timingSource=loaded.source,
                    sourceAudioPages=loaded.sourcePages,sourceAudioManifestKey=loaded.manifestKey,sourceAudioComplete=true,
                    measuredSilenceAnalyzed = loaded.measuredSilenceAnalyzed, measuredSilenceGaps = loaded.measuredSilenceGaps.map {
                    it.copy(startMs = it.startMs + project.leadInMs, endMs = it.endMs + project.leadInMs)
                })
                project.splitAtSilence && !project.measuredSilenceAnalyzed && (project.timingAudioUri != null || project.sourceAudioPages.isNotEmpty()) &&
                    project.timingSource in setOf("quran-api", "quran-mixed-api") -> {
                    val gaps = QuranSilenceAnalyzer(context).analyze(project)
                    analyzedCachedSource = true
                    project.copy(measuredSilenceGaps = gaps, measuredSilenceAnalyzed = true)
                }
                else -> project
            }
            val candidateFrames = if(loaded!=null) {
                val sourceFrames=retimeFramesForProject(timedProject,
                    shiftFrames(project.sourceLayoutFrames.ifEmpty { project.frames },-project.leadInMs),loaded.words)
                shiftFrames(sourceFrames,project.leadInMs)
            }else if(analyzedCachedSource && project.frames.isNotEmpty()) {
                val previous = shiftFrames(project.frames, -project.leadInMs)
                shiftFrames(retimeFramesForProject(timedProject, previous, previous.flatMap { it.words }), project.leadInMs)
            }else project.frames.ifEmpty {
                shiftFrames(framesForProject(timedProject,manualTimedWords(selected,project.secondsPerVerse)),project.leadInMs)
            }
            val sourceInfo=prepareProjectAnnotations(context,timedProject,sourceRepository)
            val renderProject=timedProject.copy(verseAnnotations=sourceInfo)
            val wordsByAyah = canonicalVerses.associate { it.number to it.publisherTokens() }
            val basmalah = if (project.includeBasmalah && project.startAyah == 1 && project.surahId !in setOf(1,9)) sourceRepository.verse(1, 1).publisherTokens() else emptyList()
            val frames = candidateFrames.map { frame -> frame.copy(words = frame.words.map { word ->
                require(word.surahId == project.surahId) { "مرجع كلمة لا يطابق سورة المشروع." }
                val source = if (word.ayahNumber == 0 && project.includeBasmalah && project.startAyah == 1 && project.surahId !in setOf(1,9)) basmalah else wordsByAyah[word.ayahNumber]
                val text = source?.getOrNull(word.wordIndex - 1) ?: error("مرجع كلمة غير متاح في آيات المصدر.")
                word.copy(text = text, isVerseEnd = word.ayahNumber > 0 && word.wordIndex == source.size)
            }) }
            require(frames.isNotEmpty() && frames.all { it.words.isNotEmpty() && it.endMs > it.startMs }) {
                "لا توجد إطارات صالحة للتصدير. أعد إعداد تقسيم الكلمات."
            }
            if(timedProject.sourceAudioPages.isNotEmpty()) {
                val expected=wordsByAyah.flatMap { (ayah,words) -> words.indices.map { ayah to it+1 } }.toSet()
                require(frames.flatMap { it.words }.filter { it.ayahNumber>0 }.map { it.ayahNumber to it.wordIndex }.toSet()==expected) {
                    "توقيت صفحات النطاق المختار غير مكتمل؛ أعد تجهيز المشروع قبل التصدير."
                }
            }
            val sourceDurationMs=(timedProject.sourceAudioPages.maxOfOrNull { it.startMs+it.durationMs }
                ?: (frames.maxOf { it.endMs }-project.leadInMs)).coerceAtLeast(1)
            val durationMs = project.leadInMs+sourceDurationMs+project.tailOutMs
            val audioPages=if(project.audioUri==null)timedProject.sourceAudioPages.sortedBy { it.startMs } else emptyList()
            val audio = if (!project.includeRecitation) null else (project.audioUri ?: audioPages.firstOrNull()?.uri ?: loaded?.audioUri ?: project.timingAudioUri)?.toUri()
            val audioOffset = if (project.audioUri != null) 0L else loaded?.offsetMs ?: project.timingOffsetMs
            require(!project.includeRecitation || audio != null) { "حمّل تلاوة المشروع وتوقيت الكلمات قبل التصدير." }
            withContext(Dispatchers.IO) {
                if(audioPages.isNotEmpty() && project.includeRecitation)audioPages.forEach { verifyAudioInput(it.uri.toUri()) }
                else audio?.let { verifyAudioInput(it) }
                overlay = TimelineOverlay(context, renderProject.copy(frames=frames), surahName, frames).also { it.prepare() }
            }
            withContext(Dispatchers.Main.immediate) { onProgress(25) }
            val baseItems = withContext(Dispatchers.IO) { buildBackground(project, durationMs, workDir) }
            val backgroundAudio = withContext(Dispatchers.IO) { backgroundHasAudio(project) }
            val cadence = if (project.backgroundVideoUri != null) withContext(Dispatchers.IO) {
                frameCadenceItem(project, durationMs, File(workDir, "cadence.png"))
            } else null
            val composition = Composition.Builder(buildList {
                if (cadence != null) {
                    // Media3's first video input establishes the output timestamps. A transparent
                    // image supplies the selected cadence while the original video keeps its source clock.
                    add(EditedMediaItemSequence.withVideoFrom(listOf(cadence)))
                }
                add(if (backgroundAudio) EditedMediaItemSequence.withAudioAndVideoFrom(baseItems) else EditedMediaItemSequence.withVideoFrom(baseItems))
                if (audio != null) {
                    val narration=EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
                    if(project.leadInMs>0)narration.addGap(project.leadInMs*1000)
                    if(audioPages.isNotEmpty()) {
                        var cursor=0L
                        audioPages.forEach { page ->
                            require(page.uri.toUri().scheme in setOf("file","content") && page.durationMs>0 && page.startMs>=cursor) { "مصادر التلاوة المحلية غير صالحة أو متداخلة." }
                            if(page.startMs>cursor)narration.addGap((page.startMs-cursor)*1000)
                            narration.addItem(EditedMediaItem.Builder(MediaItem.Builder().setUri(page.uri)
                                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(0)
                                    .setEndPositionMs(page.durationMs).build()).build()).setRemoveVideo(true).build())
                            cursor=page.startMs+page.durationMs
                        }
                    } else narration.addItem(EditedMediaItem.Builder(MediaItem.Builder().setUri(audio)
                            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(audioOffset).setEndPositionMs(audioOffset+sourceDurationMs).build()).build())
                            .setRemoveVideo(true).build())
                    if(project.tailOutMs>0)narration.addGap(project.tailOutMs*1000)
                    add(narration.build())
                }
            }).setEffects(Effects(emptyList(), listOf(
                Presentation.createForWidthAndHeight(SceneRenderer.dimensions(project).first,
                    SceneRenderer.dimensions(project).second, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                OverlayEffect(listOf(checkNotNull(overlay))),
            ))).build()
            val output = File(workDir, "bayan.mp4")
            transform(composition, output, project, onProgress)
            withContext(Dispatchers.IO) {
                verifyOutput(output, project.includeRecitation || backgroundAudio, SceneRenderer.dimensions(project), project.exportFrameRate)
                val resolver = context.contentResolver
                val title = project.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifBlank { "QuranChroma" }
                val uri = destination ?: if (android.os.Build.VERSION.SDK_INT >= 29) resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, "$title-${System.currentTimeMillis()}.mp4")
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/QuranChroma")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }) ?: throw IOException("تعذر إنشاء الفيديو في مجلد الأفلام.")
                else throw IOException("تعذّر الوصول إلى موقع الحفظ.")
                published = uri
                resolver.openOutputStream(uri, "w")?.use { destination -> output.inputStream().use { source ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        destination.write(buffer, 0, count)
                    }
                } } ?: throw IOException("تعذر حفظ الفيديو. تحقق من المساحة المتاحة.")
                currentCoroutineContext().ensureActive()
                if (destination == null && android.os.Build.VERSION.SDK_INT >= 29) {
                    check(resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) > 0) { "تعذر إتمام حفظ الفيديو." }
                }
            }
            withContext(Dispatchers.Main.immediate) { onProgress(100) }
            completed = true
            return checkNotNull(published)
        } catch (error: CancellationException) { throw error }
        catch (error: OutOfMemoryError) { throw IOException("ذاكرة الجهاز لا تكفي لهذه الجودة. اختر جودة أقل وأعد المحاولة.",error) }
        catch (error: SecurityException) { throw IOException("تعذر قراءة أحد الملفات المحلية. اختره مجددًا.", error) }
        catch (error: Exception) { throw IOException(error.message ?: "تعذر تصدير الفيديو على هذا الجهاز.", error) }
        finally {
            withContext(NonCancellable + Dispatchers.IO) {
                overlay?.close()
                if (!completed) published?.let { runCatching { context.contentResolver.delete(it, null, null) } }
                timingLoader?.releaseTemporaryAudio()
                workDir.deleteRecursively()
            }
        }
    }

    private fun backgroundHasAudio(project: StudioProject): Boolean {
        val uri=project.backgroundVideoUri?.toUri() ?: return false
        if(project.backgroundSettings.videoMuted)return false
        val extractor=MediaExtractor()
        return try { extractor.setDataSource(context,uri,null);(0 until extractor.trackCount).any { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true } }
        finally { extractor.release() }
    }

    private suspend fun buildBackground(project: StudioProject, durationMs: Long, directory: File): List<EditedMediaItem> {
        val b=project.backgroundSettings
        val videoUri=project.backgroundVideoUri?.toUri()
        if(videoUri!=null) {
            require(videoUri.scheme in setOf("file","content","android.resource")){"اختر فيديو خلفية محليًا."}
            val retriever=MediaMetadataRetriever()
            try {
                retriever.setDataSource(context,videoUri)
                val videoDuration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0L
                val end=b.videoEndMs?:videoDuration
                require(b.videoStartMs in 0 until end && end<=videoDuration){"المجال المختار يتجاوز مدة فيديو الخلفية."}
                val available=end-b.videoStartMs
                val result=mutableListOf<EditedMediaItem>()
                var remaining=durationMs
                while(remaining>0) {
                    currentCoroutineContext().ensureActive()
                    val part=minOf(remaining,available)
                    // Each item owns its processor state; surround input is downmixed
                    // to stereo before AAC encoding and composition with recitation.
                    val processors=if(b.videoMuted)emptyList()else listOf(ChannelMixingAudioProcessor().apply {
                        for(channels in 1..8)putChannelMixingMatrix(backgroundChannelMatrix(channels,b.videoVolume))
                    })
                    val effects=Effects(processors,BackgroundGeometry.videoEffects(project))
                    result+=EditedMediaItem.Builder(MediaItem.Builder().setUri(videoUri).setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(b.videoStartMs).setEndPositionMs(b.videoStartMs+part).build()).build())
                        .setRemoveAudio(b.videoMuted).setEffects(effects).setFrameRate(project.exportFrameRate).build()
                    remaining-=part
                    if(!b.videoLoop && remaining>0) {
                        val lastPts=lastVideoSampleBefore(videoUri,end*1000)
                        val last=retriever.getFrameAtTime(lastPts,MediaMetadataRetriever.OPTION_CLOSEST)
                            ?:error("تعذّر قراءة آخر إطار من فيديو الخلفية.")
                        try { result+=backgroundStill(project,last,remaining,File(directory,"hold.png"),videoHold=true) } finally { last.recycle() }
                        remaining=0
                    }
                }
                return result
            } finally { retriever.release() }
        }
        val background=SceneRenderer.loadBackground(context,project)
        return try { listOf(backgroundStill(project,background,durationMs,File(directory,"background.png"))) }
        finally { background?.recycle() }
    }

    /** Read actual presentation timestamps, including reordered frames, rather than guessing a frame interval. */
    private suspend fun lastVideoSampleBefore(uri:Uri,endUs:Long):Long {
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(context,uri,null)
            val video=(0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true
            }?:error("فيديو الخلفية لا يحتوي على مسار صورة.")
            extractor.selectTrack(video)
            extractor.seekTo((endUs-1).coerceAtLeast(0),MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var last=-1L
            var samples=0
            while(extractor.sampleTime>=0) {
                val pts=extractor.sampleTime
                if(pts<endUs&&pts>last)last=pts
                // Do not stop at the first PTS beyond the cut: B-frame presentation
                // timestamps need not follow the extractor's decode order.
                if(samples++%256==0)currentCoroutineContext().ensureActive()
                if(!extractor.advance())break
            }
            check(last>=0){"تعذّر إيجاد إطار داخل المجال المختار لفيديو الخلفية."}
            return last
        }finally{extractor.release()}
    }

    private fun backgroundStill(project:StudioProject, source:Bitmap?, durationMs:Long, file:File,videoHold:Boolean=false):EditedMediaItem {
        val (width,height)=SceneRenderer.dimensions(project)
        val image=createBitmap(width,height)
        try {
            // Media3 Presentation/viewport fills video letterboxing with black.
            val canvas=Canvas(image);canvas.drawColor(if(videoHold)Color.BLACK else project.background.toInt())
            if(source!=null)BackgroundGeometry.drawImage(canvas,source,project.backgroundSettings,width,height)
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        }finally{image.recycle()}
        return EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(MimeTypes.IMAGE_PNG).setImageDurationMs(durationMs).build()).setFrameRate(project.exportFrameRate).build()
    }

    private fun frameCadenceItem(project: StudioProject, durationMs: Long, file: File): EditedMediaItem {
        val (width, height) = SceneRenderer.dimensions(project)
        val image = createBitmap(width, height)
        try {
            image.eraseColor(Color.TRANSPARENT)
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
        return EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(MimeTypes.IMAGE_PNG)
            .setImageDurationMs(durationMs).build()).setFrameRate(project.exportFrameRate).build()
    }

    private suspend fun transform(composition: Composition, output: File, project:StudioProject, onProgress: (Int) -> Unit) = withContext(Dispatchers.Main.immediate) {
        coroutineScope {
            val completion = CompletableDeferred<Unit>()
            val bitrate = ExportQuality.videoBitrate(project.exportResolution, project.exportFrameRate)
            val encoder=DefaultEncoderFactory.Builder(context).setEnableFallback(false)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).setiFrameIntervalSeconds(1f).setMaxBFrames(0).build())
                .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(ExportQuality.AUDIO_BITRATE).build()).build()
            val transformer = Transformer.Builder(context).setEncoderFactory(encoder).setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { completion.complete(Unit) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        completion.completeExceptionally(IOException("تعذر ترميز الجودة المحددة على هذا الجهاز (${exportException.errorCode}). جرّب 1080p أو 720p أو نطاقًا أقصر.", exportException))
                    }
                }).build()
            var progress: Job? = null
            try {
                transformer.start(composition, output.absolutePath)
                progress = launch {
                    val holder = ProgressHolder()
                    var last = 25
                    while (isActive) {
                        delay(300)
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val current = 25 + holder.progress.coerceIn(0, 100) * 70 / 100
                            if (current > last) { onProgress(current); last = current }
                        }
                    }
                }
                completion.await()
                onProgress(96)
            } finally {
                progress?.cancel()
                withContext(NonCancellable + Dispatchers.Main) { transformer.cancel() }
                completion.cancel()
            }
        }
    }

    private fun verifyAudioInput(uri: Uri) {
        require(uri.scheme in setOf("content", "file", "android.resource")) { "ملف التلاوة يجب أن يكون محليًا قبل التصدير." }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            check((0 until extractor.trackCount).any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }) { "ملف التلاوة لا يحتوي على مسار صوت صالح." }
        } finally { extractor.release() }
    }

    private suspend fun verifyOutput(file: File, expectAudio: Boolean, expectedSize: Pair<Int,Int>, expectedFrameRate: Int) {
        check(file.isFile && file.length() > 0) { "لم يُنشأ ملف الفيديو. تحقق من مساحة الجهاز." }
        val metadata=MediaMetadataRetriever()
        try {
            metadata.setDataSource(file.absolutePath)
            val encodedWidth=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?:0
            val encodedHeight=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?:0
            val rotation=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?:0
            val actual=if(rotation%180!=0)encodedHeight to encodedWidth else encodedWidth to encodedHeight
            check(actual==expectedSize){"الجهاز لم يُنتج أبعاد الجودة المطلوبة. اختر جودة أقل وأعد المحاولة."}
        }finally{metadata.release()}
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            check(tracks.any { it.startsWith("video/") }) { "ملف الإخراج لا يحتوي على فيديو صالح." }
            check(!expectAudio || tracks.any { it.startsWith("audio/") }) { "لم يُدمج مسار التلاوة. أعد المحاولة." }
            extractor.selectTrack(tracks.indexOfFirst { it.startsWith("video/") })
            // Sort only a bounded reorder window; long chapters never retain every frame timestamp.
            val pending = PriorityQueue<Long>()
            val idealInterval = 1_000_000.0 / expectedFrameRate
            var previous: Long? = null
            var count = 0L
            fun verifyTimestamp(timestamp: Long) {
                previous?.let { before ->
                    check(abs((timestamp - before) - idealInterval) <= 1_000.0) {
                        "الجهاز لم يُنتج معدل الإطارات المطلوب (${expectedFrameRate} إطار/ث). اختر 30 إطارًا أو دقة أقل وأعد المحاولة."
                    }
                }
                previous = timestamp
                count++
            }
            var read = 0L
            while (extractor.sampleTime >= 0) {
                if (read++ % 1024 == 0L) currentCoroutineContext().ensureActive()
                pending.add(extractor.sampleTime)
                if (pending.size > 32) verifyTimestamp(pending.remove())
                if (!extractor.advance()) break
            }
            while (pending.isNotEmpty()) verifyTimestamp(pending.remove())
            check(count >= 2) { "مدة الفيديو قصيرة جدًا للتحقق من معدل الإطارات. اختر نطاقًا أطول." }
        } finally { extractor.release() }
    }
}

/** Mono/stereo retain their channel layout. Standard surround uses Media3's speaker
 * coefficients; wider 7/8-channel layouts fall back to a safe all-channel average.
 * Normalize correlated full-scale inputs before applying the user's gain, avoiding
 * clipping and keeping the encoded background at no more than two channels. */
@OptIn(UnstableApi::class)
internal fun backgroundChannelMatrix(channels:Int,volume:Float):ChannelMixingMatrix {
    require(channels in 1..8 && volume.isFinite() && volume in 0f..1f)
    val outputs=if(channels==1)1 else 2
    val matrix=when {
        channels<=2->ChannelMixingMatrix.createForConstantGain(channels,outputs)
        channels<=6->ChannelMixingMatrix.createForConstantPower(channels,outputs)
        else->ChannelMixingMatrix(channels,outputs,FloatArray(channels*outputs){1f/channels})
    }
    val peak=(0 until outputs).maxOf { output ->
        (0 until channels).sumOf { input -> matrix.getMixingCoefficient(input,output).toDouble() }
    }.toFloat().coerceAtLeast(1f)
    return matrix.scaleBy(volume/peak)
}
