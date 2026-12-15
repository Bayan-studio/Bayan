package com.bayan.studio.studio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import com.bayan.studio.data.SourceSilenceGap
import com.bayan.studio.data.StudioProject
import com.bayan.studio.data.TimedWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Measures quiet PCM in the selected official recitation; it never manufactures word timestamps.
 * The measurement is independent of the user's gap threshold (100ms is retained for later filtering). */
class QuranSilenceAnalyzer(context:Context) {
    private val context=context.applicationContext

    suspend fun analyze(project:StudioProject,onProgress:(Float)->Unit={}):List<SourceSilenceGap> {
        require(project.audioUri==null && project.timingSource in setOf("quran-api","quran-mixed-api")) {
            "قياس السكوت يحتاج تلاوة Quran.com وتوقيتها الأصلي."
        }
        if(project.sourceAudioPages.isNotEmpty()) {
            val full=project.frames.flatMap { it.words }
            val pages=project.sourceAudioPages.filter { page -> full.any { it.startMs in (page.startMs+project.leadInMs) until (page.startMs+page.durationMs+project.leadInMs) } }
            val result=mutableListOf<SourceSilenceGap>()
            for((index,page) in pages.withIndex()) {
                val indexed=full.withIndex().filter { it.value.startMs in (page.startMs+project.leadInMs) until (page.startMs+page.durationMs+project.leadInMs) }
                val origin=page.startMs+project.leadInMs
                val local=indexed.map { it.value.copy(startMs=it.value.startMs-origin,endMs=it.value.endMs-origin) }
                val gaps=analyzeSource(page.uri,0,page.durationMs,local) { onProgress((index+it)/pages.size) }
                gaps.forEach { gap -> result+=gap.copy(beforeWordIndex=indexed[gap.beforeWordIndex].index,startMs=gap.startMs+origin,endMs=gap.endMs+origin) }
            }
            onProgress(1f)
            return result.sortedBy { it.beforeWordIndex }
        }
        val uri=project.timingAudioUri ?: error("جهّز تلاوة القارئ قبل قياس السكوت.")
        val words=project.frames.flatMap { it.words }.map { it.copy(startMs=it.startMs-project.leadInMs,endMs=it.endMs-project.leadInMs) }
        val duration=words.maxOfOrNull { it.endMs } ?: 0
        return analyzeSource(uri,project.timingOffsetMs,duration,words,onProgress).map {
            it.copy(startMs=it.startMs+project.leadInMs,endMs=it.endMs+project.leadInMs)
        }
    }

    /** Source-loader entry point. Times and occurrence indices are relative to its selected clip. */
    suspend fun analyzeSource(audioUri:String,offsetMs:Long,durationMs:Long,words:List<TimedWord>,
        onProgress:(Float)->Unit={}):List<SourceSilenceGap> = withContext(Dispatchers.IO) {
        require(offsetMs>=0 && durationMs>0 && words.isNotEmpty())
        require(words.all { it.startMs>=0 && it.endMs>it.startMs })
        require(words.zipWithNext().all { (a,b) -> b.startMs>=a.startMs })
        val extractor=MediaExtractor()
        var decoder:MediaCodec?=null
        try {
            extractor.setDataSource(context,Uri.parse(audioUri),null)
            val track=(0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            } ?: throw IOException("ملف تلاوة المصدر لا يحتوي على مسار صوت قابل للقياس.")
            extractor.selectTrack(track)
            val inputFormat=extractor.getTrackFormat(track)
            val mime=inputFormat.getString(MediaFormat.KEY_MIME) ?: error("صيغة التلاوة غير متاحة.")
            val codec=MediaCodec.createDecoderByType(mime);decoder=codec
            codec.configure(inputFormat,null,null,0);codec.start()
            val startUs=offsetMs*1000
            val endUs=(offsetMs+durationMs)*1000
            extractor.seekTo(startUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var rate=inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels=inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding=AudioFormat.ENCODING_PCM_16BIT
            val detector=QuietPcmDetector()
            val info=MediaCodec.BufferInfo()
            var inputEnded=false
            var outputEnded=false
            var clipEnded=false
            var coveredUs=0L
            var lastOutput=SystemClock.elapsedRealtime()
            var lastProgress=lastOutput
            onProgress(0f)
            while(!outputEnded && !clipEnded) {
                currentCoroutineContext().ensureActive()
                if(SystemClock.elapsedRealtime()-lastOutput>30_000)throw IOException("توقف فك ترميز التلاوة أثناء قياس السكوت. أعد المحاولة.")
                if(!inputEnded) {
                    val index=codec.dequeueInputBuffer(10_000)
                    if(index>=0) {
                        val buffer=checkNotNull(codec.getInputBuffer(index));buffer.clear()
                        val size=extractor.readSampleData(buffer,0)
                        if(size<0 || extractor.sampleTime>=endUs+100_000) {
                            codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true
                        } else {
                            codec.queueInputBuffer(index,0,size,extractor.sampleTime,0);extractor.advance()
                        }
                    }
                }
                val index=codec.dequeueOutputBuffer(info,10_000)
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format=codec.outputFormat
                    rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE);channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    encoding=if(format.containsKey("pcm-encoding"))format.getInteger("pcm-encoding") else AudioFormat.ENCODING_PCM_16BIT
                    check(rate in 8000..384000 && channels in 1..32) { "تنسيق PCM غير مدعوم لقياس السكوت." }
                }
                if(index>=0) {
                    try {
                        if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                            val buffer=checkNotNull(codec.getOutputBuffer(index)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            buffer.position(info.offset);buffer.limit(info.offset+info.size)
                            val bytes=pcmBytes(encoding)
                            var frame=0L
                            while(buffer.remaining()>=bytes*channels) {
                                val absoluteUs=info.presentationTimeUs+frame*1_000_000/rate
                                var energy=0.0;var peak=0.0
                                repeat(channels) { val value=pcmSample(buffer,encoding);energy+=value*value;peak=maxOf(peak,abs(value)) }
                                if(absoluteUs>=endUs) { clipEnded=true;break }
                                if(absoluteUs>=startUs) {
                                    val relativeUs=absoluteUs-startUs
                                    detector.add(relativeUs,energy,peak,channels)
                                    coveredUs=maxOf(coveredUs,relativeUs+1_000_000/rate)
                                }
                                frame++
                            }
                            lastOutput=SystemClock.elapsedRealtime()
                        }
                        outputEnded=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    } finally { codec.releaseOutputBuffer(index,false) }
                    val now=SystemClock.elapsedRealtime()
                    if(now-lastProgress>=250) { onProgress((coveredUs/(durationMs*1000.0)).coerceIn(0.0,1.0).toFloat());lastProgress=now }
                }
            }
            currentCoroutineContext().ensureActive()
            if(coveredUs<=0 || coveredUs+250_000<durationMs*1000)throw IOException("لم يُفك مسار التلاوة كاملًا ضمن الآيات المحددة؛ تعذّر تأكيد قياس السكوت.")
            val quiet=detector.finish(minOf(coveredUs,durationMs*1000))
            val measured=mapMeasuredQuietToWords(words,quiet)
            onProgress(1f)
            measured
        } catch(cancel:CancellationException) { throw cancel }
        catch(error:Exception) {
            if(error is IOException && error.message?.any { it in '\u0600'..'\u06ff' }==true)throw error
            throw IOException("تعذّر فك تلاوة القارئ وقياس فترات انخفاض الصوت على هذا الجهاز.",error)
        } finally {
            decoder?.let { runCatching { it.stop() };runCatching { it.release() } }
            runCatching { extractor.release() }
        }
    }
}

internal data class MeasuredQuietRange(val startMs:Long,val endMs:Long)

/** Streamed 20ms RMS/peak windows; missing decoded windows never count as silence. */
internal class QuietPcmDetector {
    private var window=-1L
    private var energy=0.0
    private var peak=0.0
    private var samples=0L
    private var quietStart:Long?=null
    private var quietEnd=0L
    private val ranges=mutableListOf<MeasuredQuietRange>()

    fun add(timeUs:Long,sumSquared:Double,samplePeak:Double,channels:Int) {
        val index=timeUs/20_000
        if(window!=index) {
            flush((window+1)*20_000)
            if(window>=0 && index!=window+1)finishQuiet()
            window=index;energy=0.0;peak=0.0;samples=0
        }
        energy+=sumSquared;peak=maxOf(peak,samplePeak);samples+=channels
    }
    fun finish(endUs:Long):List<MeasuredQuietRange> { flush(endUs);finishQuiet();return ranges.toList() }
    private fun flush(endUs:Long) {
        if(window<0 || samples==0L)return
        val start=window*20
        val end=minOf((window+1)*20,endUs/1000)
        val quiet=sqrt(energy/samples)<=0.008 && peak<=0.04
        if(quiet && end>start) { if(quietStart==null)quietStart=start;quietEnd=end }
        else finishQuiet()
    }
    private fun finishQuiet() {
        quietStart?.let { if(quietEnd-it>=100)ranges+=MeasuredQuietRange(it,quietEnd) }
        quietStart=null
    }
}

/** Map a measured pause to its following published occurrence; atomic ayah clocks stay indivisible. */
internal fun mapMeasuredQuietToWords(words:List<TimedWord>,ranges:List<MeasuredQuietRange>):List<SourceSilenceGap> {
    if(words.size<2)return emptyList()
    return ranges.mapNotNull { range ->
        if(range.startMs<=words.first().startMs || range.endMs-range.startMs<100)return@mapNotNull null
        val index=(1..words.lastIndex).filter { i ->
            val previous=words[i-1];val next=words[i]
            next.startMs>=range.startMs && !(previous.surahId==next.surahId && previous.ayahNumber==next.ayahNumber &&
                previous.startMs==next.startMs && previous.endMs==next.endMs)
        }.minByOrNull { abs(words[it].startMs-range.endMs) } ?: return@mapNotNull null
        SourceSilenceGap(index,range.startMs,range.endMs)
    }.groupBy { it.beforeWordIndex }.values.map { gaps -> gaps.maxBy { it.durationMs } }.sortedBy { it.beforeWordIndex }
}

private fun pcmBytes(encoding:Int):Int=when(encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> 1
    AudioFormat.ENCODING_PCM_16BIT -> 2
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
    AudioFormat.ENCODING_PCM_32BIT,AudioFormat.ENCODING_PCM_FLOAT -> 4
    else -> throw IOException("تنسيق الصوت المفكوك غير مدعوم لقياس السكوت.")
}
private fun pcmSample(buffer:ByteBuffer,encoding:Int):Double=when(encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255)-128)/128.0
    AudioFormat.ENCODING_PCM_16BIT -> buffer.short/32768.0
    AudioFormat.ENCODING_PCM_FLOAT -> buffer.float.toDouble().also { check(it.isFinite()) }
    AudioFormat.ENCODING_PCM_32BIT -> buffer.int/2147483648.0
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
        val bits=(buffer.get().toInt() and 255) or ((buffer.get().toInt() and 255) shl 8) or (buffer.get().toInt() shl 16)
        bits/8388608.0
    }
    else -> throw IOException("تنسيق الصوت غير مدعوم.")
}
