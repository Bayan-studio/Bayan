package com.bayan.studio.data

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class StablePcmClip(val file: File, val sampleRate: Int, val channels: Int, val frames: Long,
    val intersectedSourceEof: Boolean = false) {
    val durationUs: Long get() = frames * 1_000_000L / sampleRate
}
internal data class LocalAudioSlice(val file: File, val fromMs: Long, val toMs: Long, val toEndOfFile: Boolean = false)
internal data class LocalAudioPageClip(val durationMs: Long, val physicalEndMs: Long? = null)

/** Some Android extractors count a trailing ID3v1 tag as CBR audio when reporting MP3 duration. */
@OptIn(UnstableApi::class)
internal fun completeTaggedMp3End(source: File, rate: Int, channels: Int, decodedEndFrame: Long,
    declaredDurationUs: Long): Boolean = RandomAccessFile(source, "r").use { input ->
    val audioEnd = input.length() - 128L
    if (audioEnd < 4) return@use false
    input.seek(audioEnd)
    if (input.readUnsignedByte() != 'T'.code || input.readUnsignedByte() != 'A'.code ||
        input.readUnsignedByte() != 'G'.code) return@use false
    input.seek(0)
    val frame = MpegAudioUtil.Header()
    if (!frame.setForHeaderData(input.readInt())) return@use false
    val bitrate = frame.bitrate
    if (declaredDurationUs != input.length() * 8_000_000L / bitrate) return@use false
    var offset = 0L
    var samples = 0L
    while (offset < audioEnd) {
        if (audioEnd - offset < 4) return@use false
        input.seek(offset)
        if (!frame.setForHeaderData(input.readInt()) || frame.mimeType != MimeTypes.AUDIO_MPEG ||
            frame.sampleRate != rate || frame.channels != channels || frame.bitrate != bitrate) return@use false
        offset += frame.frameSize
        samples += frame.samplesPerFrame
    }
    // A partial last packet, skipped compressed data or lost PCM cannot account for the shortfall.
    offset == audioEnd && samples == decodedEndFrame
}

/** Progressive MP3 duration can change after the first timeline notification. WAV sample counts cannot. */
@OptIn(UnstableApi::class)
internal suspend fun assembleStableLocalAudioPage(context: Context, slices: List<LocalAudioSlice>, destination: File): List<LocalAudioPageClip> {
    require(slices.isNotEmpty())
    val normalized = mutableListOf<StablePcmClip>()
    var completed = false
    try {
        for ((index, slice) in slices.withIndex()) {
            currentCoroutineContext().ensureActive()
            val wave = File(destination.parentFile, "normalized-$index-${UUID.randomUUID()}.wav")
            normalized += stablePcmAudioClip(context, slice.file, slice.fromMs, slice.toMs, wave, slice.toEndOfFile)
        }
        withContext(Dispatchers.Main.immediate) {
            val done = CompletableDeferred<Unit>()
            val items = normalized.map { clip -> EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(clip.file))
                .setMimeType(MimeTypes.AUDIO_WAV).build()).setDurationUs(clip.durationUs).setRemoveVideo(true).build() }
            val transformer = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) { done.complete(Unit) }
                override fun onError(composition: Composition, result: ExportResult, error: ExportException) {
                    done.completeExceptionally(IOException("تعذّر تجهيز صوت الصفحة المحلي.", error))
                }
            }).build()
            try { transformer.start(Composition.Builder(EditedMediaItemSequence.withAudioFrom(items)).build(), destination.absolutePath); done.await() }
            finally { withContext(NonCancellable + Dispatchers.Main.immediate) { transformer.cancel() } }
        }
        completed = true
        return normalized.mapIndexed { index, clip -> LocalAudioPageClip((clip.durationUs + 500L) / 1000L,
            if (clip.intersectedSourceEof || slices[index].toEndOfFile) clip.durationUs / 1000L else null) }
    } finally { withContext(NonCancellable + Dispatchers.IO) { normalized.forEach { it.file.delete() }; if (!completed) destination.delete() } }
}

/** Retain published quiet without rewriting any absolute source word clock. */
internal fun withPublishedAudioWindow(timing: TimedChapter, audio: JSONObject, firstAyah: Int, lastAyah: Int,
    recordingDurationMs: Long): TimedChapter {
    val absolute = timing.words.map { it.copy(startMs = it.startMs + timing.offsetMs, endMs = it.endMs + timing.offsetMs) }
    val records = audio.getJSONArray("timestamps")
    val selected = (0 until records.length()).map { records.getJSONObject(it) }
        .filter { it.getString("verse_key").substringAfter(':').toInt() in firstAyah..lastAyah }
    require(selected.map { it.getString("verse_key").substringAfter(':').toInt() }.toSet() == (firstAyah..lastAyah).toSet())
    fun sourceTime(record: JSONObject, key: String): Long? {
        val number = record.opt(key) as? Number ?: return null
        return number.toLong().takeIf { number.toDouble().isFinite() &&
            number.toDouble() == it.toDouble() && it >= 0 }
    }
    // Missing/zero/backwards ayah summaries must not destroy valid, complete word clocks
    // (published examples: Minshawi Kids 101:3 and 36:40). Use their exact word envelope,
    // never interpolate a replacement interval. Retain quiet from valid ayah summaries.
    val windows = selected.mapNotNull { record ->
        val number = record.getString("verse_key").substringAfter(':').toInt()
        val start = runCatching { physicalPublishedAyahStart(record.get("timestamp_from"), number) }.getOrNull()
            ?: return@mapNotNull null
        val end = sourceTime(record, "timestamp_to") ?: return@mapNotNull null
        val previous = (0 until records.length()).map { records.getJSONObject(it) }
            .firstOrNull { it.getString("verse_key").substringAfter(':').toInt() == number - 1 }
        val previousStart = previous?.let { sourceTime(it, "timestamp_from") }
        val verseWords = absolute.filter { it.ayahNumber == number }
        val publishedWordClocks = record.optJSONArray("segments")?.let { segments ->
            (0 until segments.length()).any { segments.optJSONArray(it)?.length() == 3 }
        } == true
        val summaryExceedsRealWords = end > recordingDurationMs && publishedWordClocks &&
            verseWords.isNotEmpty() && verseWords.all { it.endMs <= recordingDurationMs }
        if (end <= start || summaryExceedsRealWords || (previousStart != null && start < previousStart)) null else start to end
    }
    val from = if (firstAyah == 1) 0L else minOf(windows.minOfOrNull { it.first } ?: Long.MAX_VALUE, absolute.minOf { it.startMs })
    val lastBoundary = maxOf(windows.maxOfOrNull { it.second } ?: 0L, absolute.maxOf { it.endMs })
    val to = if (lastAyah == QuranStructure.ayahCount(absolute.first().surahId)) maxOf(lastBoundary, recordingDurationMs) else lastBoundary
    require(to > from && from < recordingDurationMs && to <= recordingDurationMs) { "حدود آيات المصدر تتجاوز التسجيل المحفوظ؛ يحتاج مصدرًا مطابقًا." }
    return timing.copy(offsetMs = from, durationMs = to - from,
        words = absolute.map { it.copy(startMs = it.startMs - from, endMs = it.endMs - from) })
}

/** Seek and decode a bounded local window. No full-surah PCM array and no invented silence. */
internal suspend fun stablePcmAudioClip(context: Context, source: File, fromMs: Long, toMs: Long, destination: File,
    toEndOfFile: Boolean = false): StablePcmClip =
    withContext(Dispatchers.IO) {
        require(source.isFile && fromMs >= 0 && toMs > fromMs && source.absolutePath != destination.absolutePath)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var completed = false
        val startUs = fromMs * 1000L
        val endUs = toMs * 1000L
        try {
            extractor.setDataSource(context, Uri.fromFile(source), null)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("التسجيل المحلي لا يحتوي على مسار صوت.")
            extractor.selectTrack(track)
            val firstTrackPacketUs = extractor.sampleTime
            val input = extractor.getTrackFormat(track)
            val mime = checkNotNull(input.getString(MediaFormat.KEY_MIME))
            var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding = if (input.containsKey("pcm-encoding")) input.getInteger("pcm-encoding") else AudioFormat.ENCODING_PCM_16BIT
            val encoderDelay = if (input.containsKey("encoder-delay")) input.getInteger("encoder-delay").coerceAtLeast(0) else 0
            val encoderPadding = if (input.containsKey("encoder-padding")) input.getInteger("encoder-padding").coerceAtLeast(0) else 0
            val declaredDurationUs = if (input.containsKey(MediaFormat.KEY_DURATION)) input.getLong(MediaFormat.KEY_DURATION) else 0L
            val inputDescription = input.toString()
            // MediaCodec's built-in trim leaves a shortened buffer at the original packet PTS.
            // Like Media3's audio sink, trim samples ourselves on one continuous decoded clock.
            // Zeroing present keys disables automatic codec trimming on API 23+ without removeKey (API 29).
            if (input.containsKey("encoder-delay")) input.setInteger("encoder-delay", 0)
            if (input.containsKey("encoder-padding")) input.setInteger("encoder-padding", 0)
            var written = 0L
            var firstWrittenFrame = Long.MAX_VALUE
            var lastWrittenFrame = Long.MIN_VALUE
            var decodedFrames = 0L
            var sourceFirstFrame: Long? = null
            var reachedEnd = false
            var sourceExhausted = false
            var fullyDecoded = false
            var configured: Pair<Int, Int>? = null
            var firstCompressedUs = Long.MIN_VALUE
            val firstBuffers = mutableListOf<String>()
            RandomAccessFile(destination, "rw").use { output ->
                output.setLength(0); output.write(ByteArray(44))
                fun consume(data: ByteBuffer, presentationUs: Long) {
                    check(rate in 8000..384000 && channels in 1..8) { "تنسيق الصوت المحلي غير مدعوم." }
                    configured?.let { check(it == (rate to channels)) { "يتغير تنسيق التسجيل داخل المقطع؛ اختر مصدرًا ثابتًا." } }
                    configured = rate to channels
                    // MP4 edit lists can place the first AAC packet before time zero by the
                    // encoder delay. Anchor the seek packet to that original packet before
                    // trimming priming samples, including when decoding starts mid-track.
                    val clockStart = sourceFirstFrame ?: (((firstCompressedUs - firstTrackPacketUs) * rate + 500_000L) /
                        1_000_000L - encoderDelay).also { sourceFirstFrame = it }
                    val firstSelected = (startUs * rate + 999_999L) / 1_000_000L
                    val afterSelected = (endUs * rate + 999_999L) / 1_000_000L
                    val decodeLimit = afterSelected + maxOf(rate / 4L, encoderPadding.toLong())
                    val bytes = when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> 1
                        AudioFormat.ENCODING_PCM_16BIT -> 2
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
                        else -> throw IOException("ترميز PCM المحلي غير مدعوم.")
                    }
                    val sourceBuffer = data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                    check(sourceBuffer.remaining() % (bytes * channels) == 0)
                    if (firstBuffers.size < 4) firstBuffers += "$presentationUs:${sourceBuffer.remaining() / (bytes * channels)}"
                    val normalized = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
                    while (sourceBuffer.remaining() >= bytes * channels) {
                        val sourceFrame = clockStart + decodedFrames
                        if (!toEndOfFile && sourceFrame >= decodeLimit) { reachedEnd = true; break }
                        val keep = sourceFrame >= firstSelected && (toEndOfFile || sourceFrame < afterSelected)
                        if (keep && normalized.remaining() < channels * 2) { output.write(normalized.array(), 0, normalized.position()); normalized.clear() }
                        repeat(channels) {
                            val value = when (encoding) {
                                AudioFormat.ENCODING_PCM_8BIT -> ((sourceBuffer.get().toInt() and 255) - 128) * 256
                                AudioFormat.ENCODING_PCM_16BIT -> sourceBuffer.short.toInt()
                                AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                    val raw = (sourceBuffer.get().toInt() and 255) or ((sourceBuffer.get().toInt() and 255) shl 8) or (sourceBuffer.get().toInt() shl 16)
                                    raw shr 8
                                }
                                AudioFormat.ENCODING_PCM_32BIT -> sourceBuffer.int shr 16
                                else -> (sourceBuffer.float.also { check(it.isFinite()) }.coerceIn(-1f, 1f) * 32767).roundToInt()
                            }
                            if (keep) normalized.putShort(value.coerceIn(-32768, 32767).toShort())
                        }
                        if (keep) {
                            firstWrittenFrame = minOf(firstWrittenFrame, sourceFrame)
                            lastWrittenFrame = sourceFrame + 1
                            written++
                            check(written * channels * 2 <= 0xFFFFFFFFL - 36) { "المقطع الصوتي يتجاوز حد الملف المحلي؛ اختر نطاقًا أقصر." }
                        }
                        decodedFrames++
                    }
                    output.write(normalized.array(), 0, normalized.position())
                }
                // A little decoder pre-roll preserves MP3 bit reservoirs; only selected samples are written.
                // MP3 bitrate-based seek timestamps can be approximate by part of a packet.
                // A bounded short prefix starts at sample zero, retaining its exact gapless clock.
                val seekUs = if (mime == "audio/mpeg" && startUs <= 30_000_000L) 0L
                    else (startUs - 250_000L).coerceAtLeast(0)
                extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                firstCompressedUs = extractor.sampleTime
                if (mime == "audio/raw") {
                    val raw = ByteBuffer.allocateDirect(128 * 1024)
                    while (!reachedEnd && extractor.sampleTime >= 0) {
                        currentCoroutineContext().ensureActive()
                        raw.clear(); val size = extractor.readSampleData(raw, 0)
                        if (size < 0) { sourceExhausted = true; break }
                        raw.position(0); raw.limit(size); consume(raw, extractor.sampleTime)
                        if (!extractor.advance()) { sourceExhausted = true; break }
                    }
                    fullyDecoded = sourceExhausted && !reachedEnd
                } else {
                    val codec = MediaCodec.createDecoderByType(mime); decoder = codec
                    codec.configure(input, null, null, 0); codec.start()
                    val info = MediaCodec.BufferInfo()
                    var inputEnded = false; var outputEnded = false
                    var lastOutput = SystemClock.elapsedRealtime()
                    while (!reachedEnd && !outputEnded) {
                        currentCoroutineContext().ensureActive()
                        check(SystemClock.elapsedRealtime() - lastOutput < 30_000) { "توقف فك التسجيل المحلي. أعد المحاولة." }
                        if (!inputEnded) {
                            val slot = codec.dequeueInputBuffer(10_000)
                            if (slot >= 0) {
                                val buffer = checkNotNull(codec.getInputBuffer(slot)); buffer.clear()
                                val size = extractor.readSampleData(buffer, 0)
                                val encodedLimitUs = endUs + 250_000L + (encoderDelay.toLong() + encoderPadding) * 1_000_000L / rate
                                if (size < 0 || (!toEndOfFile && extractor.sampleTime >= encodedLimitUs)) {
                                    sourceExhausted = size < 0
                                    codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnded = true
                                } else { codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0); extractor.advance() }
                            }
                        }
                        val slot = codec.dequeueOutputBuffer(info, 10_000)
                        if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val format = codec.outputFormat
                            rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            encoding = if (format.containsKey("pcm-encoding")) format.getInteger("pcm-encoding") else AudioFormat.ENCODING_PCM_16BIT
                        }
                        if (slot >= 0) {
                            try {
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    val data = checkNotNull(codec.getOutputBuffer(slot)).duplicate()
                                    data.position(info.offset); data.limit(info.offset + info.size)
                                    consume(data, info.presentationTimeUs)
                                    lastOutput = SystemClock.elapsedRealtime()
                                }
                                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            } finally { codec.releaseOutputBuffer(slot, false) }
                        }
                    }
                    fullyDecoded = sourceExhausted && outputEnded
                }
                if (fullyDecoded && encoderPadding > 0 && written > 0) {
                    val actualEndFrame = checkNotNull(sourceFirstFrame) + decodedFrames - encoderPadding
                    val tailFrames = (lastWrittenFrame - actualEndFrame).coerceIn(0L, written)
                    written -= tailFrames; lastWrittenFrame -= tailFrames
                    output.setLength(44L + written * channels * 2L)
                }
                val expectedFrames = (endUs * rate + 999_999L) / 1_000_000L - (startUs * rate + 999_999L) / 1_000_000L
                val actualUs = written * 1_000_000L / rate
                val startCovered = firstWrittenFrame <= (startUs * rate + 999_999L) / 1_000_000L + 1L
                val missingFrames = expectedFrames - written
                // Some publisher clocks end on the MP3 container clock, inside its declared
                // gapless priming/padding. Only a proven physical EOF may intersect that tail;
                // never fabricate samples, accept a missing beginning, or conceal a truncated file.
                val physicalEofIntersection = !toEndOfFile && fullyDecoded && mime == "audio/mpeg" &&
                    startCovered && missingFrames > 1 && declaredDurationUs > 0 && endUs <= declaredDurationUs &&
                    (missingFrames <= encoderDelay.toLong() + encoderPadding ||
                        (encoderDelay == 0 && encoderPadding == 0 &&
                            completeTaggedMp3End(source, rate, channels, lastWrittenFrame, declaredDurationUs)))
                val completeCoverage = written > 0 && (toEndOfFile || physicalEofIntersection ||
                    (startCovered && abs(written - expectedFrames) <= 1L))
                if (!completeCoverage) android.util.Log.w("BayanPcmClip", "Coverage $mime ${source.name}: request=$startUs..$endUs, actual=$actualUs, frames=$written/$expectedFrames, rate=$rate, channels=$channels, complete=$fullyDecoded, firstPacket=$firstTrackPacketUs, compressed=$firstCompressedUs, buffers=$firstBuffers, format=$inputDescription")
                check(completeCoverage) {
                    "لم يغطّ التسجيل المحلي حدود الآيات المطلوبة؛ لن تُضاف فترات صوت غير موجودة."
                }
                val dataBytes = written * channels * 2
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                    .put("RIFF".toByteArray()).putInt((dataBytes + 36).toInt()).put("WAVE".toByteArray())
                    .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
                    .putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
                    .put("data".toByteArray()).putInt(dataBytes.toInt())
                output.seek(0); output.write(header.array())
                completed = true
                StablePcmClip(destination, rate, channels, written, physicalEofIntersection)
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { throw IOException(failure.message ?: "تعذّر تثبيت المقطع الصوتي المحلي.", failure) }
        finally {
            decoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
            extractor.release()
            if (!completed) destination.delete()
        }
    }
