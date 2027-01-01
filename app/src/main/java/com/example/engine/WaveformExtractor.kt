package com.example.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Real on-device PCM audio waveform peak extractor using Android MediaExtractor + MediaCodec.
 * Computes normalized amplitude bins [0f..1f] per media URI (cached in memory so split/duplicated
 * clips share peaks instantly with zero re-decoding).
 * Returns null if the media has no decodable audio track (never generates fake waveforms).
 */
object WaveformExtractor {

    private val uriPeakCache = ConcurrentHashMap<String, FloatArray>()

    fun getCached(mediaUri: String?): FloatArray? {
        if (mediaUri.isNullOrBlank()) return null
        return uriPeakCache[mediaUri]
    }

    suspend fun extractNormalizedPeaks(
        context: Context,
        mediaUri: String,
        targetBins: Int = 240
    ): FloatArray? = withContext(Dispatchers.IO) {
        uriPeakCache[mediaUri]?.let { return@withContext it }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, Uri.parse(mediaUri), null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return@withContext null

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(100_000L)
            } else 10_000_000L
            val channels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 1

            // Adaptive bin resolution (~24 bins/sec, bounded to keep timeline drawing fast and smooth)
            val bins = ((durationUs / 1_000_000.0) * 24.0).toInt().coerceIn(max(64, targetBins / 2), 960)
            val binSumSq = DoubleArray(bins)
            val binPeak = FloatArray(bins)
            val binCounts = IntArray(bins)

            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(audioFormat, null, null, 0)
                start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var actualChannels = channels
            var currentPtsUs = 0L

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(8_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 8_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = codec.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            actualChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                    outIdx >= 0 -> {
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                        currentPtsUs = info.presentationTimeUs.coerceAtLeast(0L)
                        val binIdx = ((currentPtsUs.toDouble() / durationUs.toDouble()) * (bins - 1))
                            .toInt().coerceIn(0, bins - 1)

                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size >= 2) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortCount = info.size / 2
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            // Sub-sample stride keeps extraction fast even for long multi-minute tracks
                            val stride = max(actualChannels, (shortCount / 64).coerceAtLeast(actualChannels))
                            var localPeak = binPeak[binIdx]
                            var localSumSq = 0.0
                            var localCount = 0
                            var i = 0
                            while (i < shortCount) {
                                val amp = abs(shortBuf.get(i) / 32768f)
                                if (amp > localPeak) localPeak = amp
                                localSumSq += (amp * amp).toDouble()
                                localCount++
                                i += stride
                            }
                            binPeak[binIdx] = localPeak
                            binSumSq[binIdx] += localSumSq
                            binCounts[binIdx] += localCount
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }

            // Blend RMS and peak per bin for crisp speech transients and readable silence gaps
            val raw = FloatArray(bins)
            var maxVal = 0f
            for (b in 0 until bins) {
                val rms = if (binCounts[b] > 0) sqrt(binSumSq[b] / binCounts[b]).toFloat() else 0f
                val blended = rms * 0.62f + binPeak[b] * 0.38f
                raw[b] = blended
                if (blended > maxVal) maxVal = blended
            }
            if (maxVal < 0.002f) return@withContext null

            val normalized = FloatArray(bins) { idx ->
                (raw[idx] / maxVal).coerceIn(0f, 1f)
            }
            uriPeakCache[mediaUri] = normalized
            normalized
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
