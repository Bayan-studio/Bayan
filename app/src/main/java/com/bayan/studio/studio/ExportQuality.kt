package com.bayan.studio.studio

import kotlin.math.ceil

data class ExportSizeEstimate(val durationMs: Long, val videoBitrate: Int, val audioBitrate: Int, val estimatedBytes: Long)

/** A target bitrate estimate; content complexity and muxer overhead change the actual file size. */
object ExportQuality {
    val resolutions = listOf(720, 1080, 1440)
    val frameRates = listOf(30, 60)
    const val AUDIO_BITRATE = 128_000

    fun resolutionLabel(value: Int): String = when (value) {
        1440 -> "2K · 1440p"
        2160 -> "4K · 2160p"
        else -> "${value}p"
    }

    fun videoBitrate(resolution: Int, frameRate: Int): Int {
        require(frameRate in frameRates)
        val base = when (resolution) {
            720 -> 6_000_000
            1080 -> 12_000_000
            1440 -> 20_000_000
            2160 -> 36_000_000 // Saved older projects retain their requested output.
            else -> error("دقة التصدير غير مدعومة.")
        }
        return if (frameRate == 60) base * 3 / 2 else base
    }

    fun estimate(durationMs: Long, resolution: Int, frameRate: Int, includeAudio: Boolean): ExportSizeEstimate {
        require(durationMs >= 0)
        val video = videoBitrate(resolution, frameRate)
        val audio = if (includeAudio) AUDIO_BITRATE else 0
        val bytes = ceil(durationMs.toDouble() * (video.toLong() + audio) / 8_000.0)
        require(bytes.isFinite() && bytes <= Long.MAX_VALUE) { "مدة الفيديو تتجاوز نطاق التقدير." }
        return ExportSizeEstimate(durationMs, video, audio, bytes.toLong())
    }
}
