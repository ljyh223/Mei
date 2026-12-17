package com.ljyh.mei.playback.source.lx

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.extractor.*
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Reads bounded ranges, including MP4 moov/Xing/FLAC metadata, rather than downloading the song. */
@Singleton
class AudioUrlProbe internal constructor(private val diagnostic: (String) -> Unit) {
    @Inject constructor() : this({})
    private val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS).build()

    data class Metadata(val durationMs: Long?, val fileType: String?)

    suspend fun durationMs(url: String): Long? = inspect(url)?.durationMs

    suspend fun inspect(url: String, headers: Map<String, String> = emptyMap()): Metadata? = runInterruptible(Dispatchers.IO) {
        val reader = RangeReader(url, headers)
        val extractors = DefaultExtractorsFactory().setMp3ExtractorFlags(
            androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING
        ).createExtractors()
        try {
            val extractor = extractors.firstOrNull {
                reader.position = 0
                val input = DefaultExtractorInput(reader, 0, reader.length)
                try { it.sniff(input) }
                catch (error: ProbeReadException) { throw error }
                catch (_: Exception) { false }
            } ?: run { diagnostic("EXTRACTOR_UNRECOGNIZED"); return@runInterruptible null }
            diagnostic("EXTRACTOR_" + extractor.javaClass.simpleName)
            reader.position = 0
            var input = DefaultExtractorInput(reader, 0, reader.length)
            var durationUs = C.TIME_UNSET
            var hasAudio = false
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput {
                    if (type == C.TRACK_TYPE_AUDIO) hasAudio = true
                    return DiscardingTrackOutput()
                }
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) { durationUs = seekMap.durationUs }
            })
            val seek = PositionHolder()
            var steps = 0
            while (durationUs == C.TIME_UNSET && steps++ < 1024 && !Thread.currentThread().isInterrupted) {
                when (extractor.read(input, seek)) {
                    Extractor.RESULT_END_OF_INPUT -> break
                    Extractor.RESULT_SEEK -> {
                        reader.position = seek.position
                        input = DefaultExtractorInput(reader, seek.position, reader.length)
                    }
                }
            }
            diagnostic(if (durationUs > 0 && hasAudio) "DURATION_AVAILABLE" else "DURATION_UNKNOWN")
            if (!hasAudio) return@runInterruptible null
            val fileType = when (extractor) {
                is FlacExtractor -> "flac"
                is Mp3Extractor -> "mp3"
                is Mp4Extractor, is FragmentedMp4Extractor -> "m4a"
                is OggExtractor -> "ogg"
                is AdtsExtractor -> "aac"
                is WavExtractor -> "wav"
                else -> null
            }
            Metadata(durationUs.takeIf { it > 0 }?.div(1000), fileType)
        } catch (error: Exception) { diagnostic("PROBE_ERROR_" + error.javaClass.simpleName); null }
        finally { extractors.forEach(Extractor::release) }
    }

    private class ProbeReadException : IOException()

    private inner class RangeReader(private val url: String, private val headers: Map<String, String>) : DataReader {
        var position = 0L
        var length = C.LENGTH_UNSET.toLong()
            private set
        private var start = -1L
        private var chunk = ByteArray(0)
        private var budget = 2 * 1024 * 1024
        private val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (Thread.currentThread().isInterrupted || System.nanoTime() > deadline) throw ProbeReadException()
            if (this.length >= 0 && position >= this.length) return C.RESULT_END_OF_INPUT
            if (position < start || position >= start + chunk.size) {
                if (budget <= 0) throw ProbeReadException()
                val size = minOf(budget, 128 * 1024)
                try {
                    val request = Request.Builder().url(url).apply {
                        headers.forEach { (name, value) -> header(name, value) }
                    }.header("Range", "bytes=$position-${position + size - 1}")
                        .header("Accept-Encoding", "identity").build()
                    client.newCall(request).execute().use { response ->
                        diagnostic("HTTP_" + response.code)
                        diagnostic(if (response.body.contentLength() >= 0) "BODY_LENGTH_KNOWN" else "BODY_LENGTH_UNKNOWN")
                        if (!response.isSuccessful || (position != 0L && response.code != 206)) throw ProbeReadException()
                        val contentType = response.header("Content-Type").orEmpty().lowercase()
                        if (contentType.contains("json") || contentType.contains("html") || contentType.startsWith("text/")) throw ProbeReadException()
                        val contentRange = response.header("Content-Range")
                        if (response.code == 206) {
                            val match = Regex("bytes (\\d+)-\\d+/(\\d+|\\*)").matchEntire(contentRange.orEmpty())
                            if (match == null || match.groupValues[1].toLong() != position) throw ProbeReadException()
                            this.length = match.groupValues[2].toLongOrNull() ?: this.length
                            diagnostic(if (this.length >= 0) "TOTAL_LENGTH_KNOWN" else "TOTAL_LENGTH_UNKNOWN")
                        } else if (position == 0L) this.length = response.body.contentLength()
                        start = position
                        chunk = response.body.byteStream().readLimited(size)
                        budget -= chunk.size
                    }
                } catch (_: IOException) { throw ProbeReadException() }
                if (chunk.isEmpty()) return C.RESULT_END_OF_INPUT
            }
            val count = minOf(length, (start + chunk.size - position).toInt())
            chunk.copyInto(buffer, offset, (position - start).toInt(), (position - start).toInt() + count)
            position += count
            return count
        }
    }
}
