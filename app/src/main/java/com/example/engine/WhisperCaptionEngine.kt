package com.example.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.model.AnimatableProperty
import com.example.model.AppliedEffect
import com.example.model.BezierCurve
import com.example.model.CaptionAnimPreset
import com.example.model.CaptionSegment
import com.example.model.CaptionSettings
import com.example.model.EasingType
import com.example.model.EditorLayer
import com.example.model.EffectType
import com.example.model.Keyframe
import com.example.model.LayerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Real Auto-Caption Engine supporting:
 * 1) Real 16kHz mono PCM WAV audio extraction from any VIDEO/AUDIO layer (MediaExtractor + MediaCodec)
 * 2) Direct HTTP multipart transcription via user's local/LAN whisper.cpp server (`whisper-server /inference`)
 * 3) Real SRT & WebVTT subtitle file parsing
 * 4) Real RMS voice-activity-detection (VAD) timing alignment for pasted/typed transcript lines
 * 5) Builder turning every segment into an independent customizable LayerType.TEXT layer
 *    with keyframe animations, scale, position, and effects (fully editable manually & via MCP).
 */
object WhisperCaptionEngine {

    private const val TARGET_SAMPLE_RATE = 16000

    /**
     * Decodes audio from [mediaUri] within [startMs..startMs+durationMs] into a 16kHz mono 16-bit PCM WAV byte array.
     * Returns null if the asset has no audio track or cannot be decoded.
     */
    suspend fun extractWav16kMono(
        context: Context,
        mediaUri: String,
        clipDurationMs: Long
    ): ByteArray? = withContext(Dispatchers.IO) {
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
            val srcRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else 44100
            val srcChannels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 1

            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(audioFormat, null, null, 0)
                start()
            }

            val pcmOut = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val maxSamples = (TARGET_SAMPLE_RATE * (clipDurationMs.coerceAtLeast(1000L) / 1000.0)).toLong()
                .coerceAtMost(TARGET_SAMPLE_RATE * 60L * 10L) // Safety cap: 10 min PCM buffer
            var writtenSamples = 0L
            var sampleAccum = 0.0
            var actualRate = srcRate
            var actualChannels = srcChannels

            while (!outputDone && writtenSamples < maxSamples) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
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

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = codec.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            actualRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            actualChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                    outIdx >= 0 -> {
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size >= 2) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortCount = info.size / 2
                            val samples = ShortArray(shortCount)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                            val frames = shortCount / actualChannels
                            val step = actualRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                            for (f in 0 until frames) {
                                if (writtenSamples >= maxSamples) break
                                sampleAccum += 1.0
                                if (sampleAccum >= step) {
                                    sampleAccum -= step
                                    var sum = 0
                                    val base = f * actualChannels
                                    for (ch in 0 until actualChannels) {
                                        sum += samples[base + ch].toInt()
                                    }
                                    val mono = (sum / actualChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                    pcmOut.write(mono.toInt() and 0xFF)
                                    pcmOut.write((mono.toInt() ushr 8) and 0xFF)
                                    writtenSamples++
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }

            val pcmBytes = pcmOut.toByteArray()
            if (pcmBytes.isEmpty()) null else wrapPcmAsWav(pcmBytes, TARGET_SAMPLE_RATE, 1, 16)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun wrapPcmAsWav(pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmData.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }
        return header.array() + pcmData
    }

    /**
     * Posts a real 16kHz WAV file to a local/LAN `whisper.cpp` HTTP server (`whisper-server /inference`).
     * Supports both whisper.cpp `verbose_json` / `json` responses and raw SRT text responses.
     */
    suspend fun transcribeWithWhisperServer(
        serverUrl: String,
        wavBytes: ByteArray,
        language: String,
        layerStartMs: Long,
        wordsPerCaption: Int
    ): Result<List<CaptionSegment>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = serverUrl.trim().ifBlank { "http://127.0.0.1:8080/inference" }
            val boundary = "----GrainCutWhisper${System.currentTimeMillis()}"
            val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 6_000
                readTimeout = 120_000
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }

            DataOutputStream(conn.outputStream).use { out ->
                fun writeField(name: String, value: String) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
                    out.writeBytes("$value\r\n")
                }
                writeField("response_format", "verbose_json")
                writeField("temperature", "0.0")
                if (language.isNotBlank() && !language.equals("auto", ignoreCase = true)) {
                    writeField("language", language.trim())
                }
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"layer.wav\"\r\n")
                out.writeBytes("Content-Type: audio/wav\r\n\r\n")
                out.write(wavBytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }

            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            conn.disconnect()

            if (code !in 200..299) {
                error("whisper.cpp server returned HTTP $code: ${body.take(120)}")
            }

            val parsed = parseWhisperResponse(body, layerStartMs, wordsPerCaption)
            if (parsed.isEmpty()) error("No speech segments returned by whisper.cpp server")
            parsed
        }
    }

    fun parseWhisperResponse(body: String, layerStartMs: Long, wordsPerCaption: Int): List<CaptionSegment> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.contains("-->")) {
            return splitSegmentsByWordLimit(parseSrtOrVtt(trimmed, layerStartMs), wordsPerCaption)
        }
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return listOf(CaptionSegment(startMs = layerStartMs, endMs = layerStartMs + 2500L, text = trimmed))

        val out = mutableListOf<CaptionSegment>()
        val segs = json.optJSONArray("segments")
        if (segs != null && segs.length() > 0) {
            for (i in 0 until segs.length()) {
                val s = segs.optJSONObject(i) ?: continue
                val text = s.optString("text").trim()
                if (text.isEmpty()) continue
                val startSec = s.optDouble("start", -1.0)
                val endSec = s.optDouble("end", -1.0)
                val tOffsets = s.optJSONObject("offsets")
                val startMs = when {
                    startSec >= 0.0 -> (startSec * 1000.0).toLong()
                    tOffsets != null -> tOffsets.optLong("from", 0L)
                    else -> i * 2000L
                }
                val endMs = when {
                    endSec >= 0.0 -> (endSec * 1000.0).toLong()
                    tOffsets != null -> tOffsets.optLong("to", startMs + 1800L)
                    else -> startMs + 1800L
                }
                out.add(
                    CaptionSegment(
                        startMs = layerStartMs + startMs.coerceAtLeast(0L),
                        endMs = layerStartMs + max(startMs + 250L, endMs),
                        text = text
                    )
                )
            }
        } else {
            // whisper.cpp --output-json style "transcription" array
            val trans = json.optJSONArray("transcription")
            if (trans != null && trans.length() > 0) {
                for (i in 0 until trans.length()) {
                    val s = trans.optJSONObject(i) ?: continue
                    val text = s.optString("text").trim()
                    if (text.isEmpty()) continue
                    val offsets = s.optJSONObject("offsets")
                    val fromMs = offsets?.optLong("from", i * 2000L) ?: (i * 2000L)
                    val toMs = offsets?.optLong("to", fromMs + 1800L) ?: (fromMs + 1800L)
                    out.add(
                        CaptionSegment(
                            startMs = layerStartMs + fromMs.coerceAtLeast(0L),
                            endMs = layerStartMs + max(fromMs + 250L, toMs),
                            text = text
                        )
                    )
                }
            } else {
                val fullText = json.optString("text").trim()
                if (fullText.isNotEmpty()) {
                    out.add(CaptionSegment(startMs = layerStartMs, endMs = layerStartMs + 3000L, text = fullText))
                }
            }
        }
        return splitSegmentsByWordLimit(out, wordsPerCaption)
    }

    /**
     * Parses standard `.srt` or `.vtt` subtitle text into timed [CaptionSegment] entries.
     */
    fun parseSrtOrVtt(raw: String, layerStartMs: Long = 0L): List<CaptionSegment> {
        val cleaned = raw.replace("\r\n", "\n").replace("\r", "\n").removePrefix("\uFEFF")
        val blocks = cleaned.split(Regex("\n\\s*\n"))
        val timeRegex = Regex("""(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})""")
        val results = mutableListOf<CaptionSegment>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val timeLineIdx = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (timeLineIdx < 0) continue
            val m = timeRegex.find(lines[timeLineIdx]) ?: continue
            val sH = m.groupValues[1].trimEnd(':').toLongOrNull() ?: 0L
            val sM = m.groupValues[2].toLong()
            val sS = m.groupValues[3].toLong()
            val sMs = m.groupValues[4].toLong()
            val eH = m.groupValues[5].trimEnd(':').toLongOrNull() ?: 0L
            val eM = m.groupValues[6].toLong()
            val eS = m.groupValues[7].toLong()
            val eMs = m.groupValues[8].toLong()
            val startMs = ((sH * 3600 + sM * 60 + sS) * 1000L + sMs)
            val endMs = max(startMs + 250L, ((eH * 3600 + eM * 60 + eS) * 1000L + eMs))
            val text = lines.drop(timeLineIdx + 1).joinToString(" ").replace(Regex("<[^>]+>"), "").trim()
            if (text.isNotEmpty()) {
                results.add(CaptionSegment(startMs = layerStartMs + startMs, endMs = layerStartMs + endMs, text = text))
            }
        }
        return results
    }

    /**
     * Real RMS Energy Voice Activity Detection (VAD) on a 16kHz 16-bit mono WAV buffer.
     * Finds spoken energy regions to align pasted/typed transcript lines to real audio timing.
     */
    fun detectSpeechRangesFromWav(wavBytes: ByteArray?, layerStartMs: Long, fallbackDurationMs: Long): List<Pair<Long, Long>> {
        if (wavBytes == null || wavBytes.size <= 44 + 640) {
            return emptyList()
        }
        val pcmLen = wavBytes.size - 44
        val sampleCount = pcmLen / 2
        val windowSamples = TARGET_SAMPLE_RATE / 20 // 50ms windows
        val numWindows = sampleCount / windowSamples
        if (numWindows <= 0) return emptyList()

        val energies = FloatArray(numWindows)
        val bb = ByteBuffer.wrap(wavBytes, 44, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        var maxEnergy = 0f
        for (w in 0 until numWindows) {
            var sumSq = 0.0
            for (s in 0 until windowSamples) {
                val sample = bb.short / 32768.0
                sumSq += sample * sample
            }
            val rms = sqrt(sumSq / windowSamples).toFloat()
            energies[w] = rms
            if (rms > maxEnergy) maxEnergy = rms
        }
        if (maxEnergy < 0.005f) return emptyList()

        val threshold = max(0.015f, maxEnergy * 0.22f)
        val ranges = mutableListOf<Pair<Long, Long>>()
        var inSpeech = false
        var startWin = 0
        for (w in 0 until numWindows) {
            val active = energies[w] >= threshold
            if (active && !inSpeech) {
                inSpeech = true
                startWin = w
            } else if (!active && inSpeech) {
                // Close only after short pause (>= 3 windows / 150ms)
                val stillQuiet = (w until min(numWindows, w + 3)).all { energies[it] < threshold }
                if (stillQuiet) {
                    val sMs = startWin * 50L
                    val eMs = w * 50L
                    if (eMs - sMs >= 250L) {
                        ranges.add((layerStartMs + sMs) to (layerStartMs + min(fallbackDurationMs, eMs)))
                    }
                    inSpeech = false
                }
            }
        }
        if (inSpeech) {
            val sMs = startWin * 50L
            val eMs = numWindows * 50L
            if (eMs - sMs >= 200L) {
                ranges.add((layerStartMs + sMs) to (layerStartMs + eMs))
            }
        }
        return ranges
    }

    /**
     * Splits user-pasted transcript text across real detected speech ranges (or evenly across the layer duration if silent/no media).
     */
    fun alignTranscriptToAudio(
        transcript: String,
        layerStartMs: Long,
        layerDurationMs: Long,
        wavBytes: ByteArray?,
        wordsPerCaption: Int
    ): List<CaptionSegment> {
        val rawWords = transcript.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rawWords.isEmpty()) return emptyList()
        val chunkSize = wordsPerCaption.coerceIn(1, 10)
        val chunks = rawWords.chunked(chunkSize).map { it.joinToString(" ") }
        val speechRanges = detectSpeechRangesFromWav(wavBytes, layerStartMs, layerDurationMs)

        return if (speechRanges.isNotEmpty()) {
            val totalSpeechMs = speechRanges.sumOf { (it.second - it.first).coerceAtLeast(250L) }
            val startBound = speechRanges.first().first
            val endBound = speechRanges.last().second
            val span = max(chunks.size * 300L, if (speechRanges.size >= chunks.size) endBound - startBound else totalSpeechMs)
            val perChunk = max(350L, span / chunks.size)
            chunks.mapIndexed { idx, line ->
                if (idx < speechRanges.size && speechRanges.size == chunks.size) {
                    CaptionSegment(
                        startMs = speechRanges[idx].first,
                        endMs = max(speechRanges[idx].first + 300L, speechRanges[idx].second),
                        text = line
                    )
                } else {
                    val s = startBound + idx * perChunk
                    CaptionSegment(startMs = s, endMs = s + perChunk, text = line)
                }
            }
        } else {
            val dur = max(chunks.size * 600L, layerDurationMs)
            val per = max(400L, dur / chunks.size)
            chunks.mapIndexed { idx, line ->
                val s = layerStartMs + idx * per
                CaptionSegment(startMs = s, endMs = s + per, text = line)
            }
        }
    }

    fun splitSegmentsByWordLimit(segments: List<CaptionSegment>, wordsPerCaption: Int): List<CaptionSegment> {
        val limit = wordsPerCaption.coerceIn(1, 12)
        val out = mutableListOf<CaptionSegment>()
        for (seg in segments) {
            val words = seg.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            if (words.size <= limit) {
                out.add(seg)
            } else {
                val groups = words.chunked(limit)
                val totalDur = (seg.endMs - seg.startMs).coerceAtLeast(groups.size * 250L)
                val pieceDur = totalDur / groups.size
                groups.forEachIndexed { i, grp ->
                    val s = seg.startMs + i * pieceDur
                    val e = if (i == groups.lastIndex) seg.endMs else s + pieceDur
                    out.add(CaptionSegment(startMs = s, endMs = max(s + 220L, e), text = grp.joinToString(" ")))
                }
            }
        }
        return out
    }

    /**
     * Builds a real, independently editable `LayerType.TEXT` layer for a single caption segment
     * with keyframe animation & FX matching [settings.animPreset].
     */
    fun buildCaptionLayer(
        segment: CaptionSegment,
        settings: CaptionSettings,
        zIndex: Int
    ): EditorLayer {
        val durationMs = (segment.endMs - segment.startMs).coerceAtLeast(250L)
        val displayText = if (settings.uppercase) segment.text.uppercase() else segment.text
        val baseY = settings.positionY.coerceIn(-0.9f, 0.9f)
        val baseScale = settings.scale.coerceIn(0.35f, 2.4f)
        val animKeyframes = buildPresetKeyframes(settings.animPreset, durationMs, baseY, baseScale)
        val animEffects = if (settings.animPreset == CaptionAnimPreset.GLITCH_HIT) {
            listOf(
                AppliedEffect(type = EffectType.S_SHAKE, intensity = 0.28f, paramA = 0.65f, paramB = 0.2f),
                AppliedEffect(type = EffectType.S_GLITCH, intensity = 0.24f, paramA = 0.45f, paramB = 0.7f)
            )
        } else emptyList()

        return EditorLayer(
            id = UUID.randomUUID().toString(),
            name = "CC: ${displayText.take(18)}",
            type = LayerType.TEXT,
            startMs = segment.startMs.coerceAtLeast(0L),
            durationMs = durationMs,
            zIndex = zIndex,
            textContent = displayText,
            positionX = 0f,
            positionY = baseY,
            scale = baseScale,
            opacity = 1f,
            keyframes = animKeyframes,
            effects = animEffects,
            accentTone = 0xFFF5F4F0
        )
    }

    fun buildPresetKeyframes(
        preset: CaptionAnimPreset,
        durationMs: Long,
        baseY: Float,
        baseScale: Float
    ): List<Keyframe> {
        val inMs = min(220L, (durationMs * 0.35f).toLong()).coerceAtLeast(60L)
        val outStart = max(inMs + 20L, durationMs - min(180L, (durationMs * 0.25f).toLong()))
        return when (preset) {
            CaptionAnimPreset.KINETIC_POP -> listOf(
                Keyframe(property = AnimatableProperty.SCALE, timeMs = 0L, value = baseScale * 0.68f, easing = EasingType.BEZIER, curve = BezierCurve(0.2f, 1.45f, 0.45f, 1f)),
                Keyframe(property = AnimatableProperty.SCALE, timeMs = inMs, value = baseScale, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = 0L, value = 0.1f, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = min(110L, inMs), value = 1f, easing = EasingType.LINEAR)
            )
            CaptionAnimPreset.SLIDE_UP -> listOf(
                Keyframe(property = AnimatableProperty.POSITION_Y, timeMs = 0L, value = (baseY + 0.14f).coerceIn(-1f, 1f), easing = EasingType.BEZIER, curve = BezierCurve(0.18f, 0.9f, 0.25f, 1f)),
                Keyframe(property = AnimatableProperty.POSITION_Y, timeMs = inMs, value = baseY, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = 0L, value = 0f, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = min(140L, inMs), value = 1f, easing = EasingType.LINEAR)
            )
            CaptionAnimPreset.FADE_SMOOTH -> listOf(
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = 0L, value = 0f, easing = EasingType.EASE_IN_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = inMs, value = 1f, easing = EasingType.LINEAR),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = outStart, value = 1f, easing = EasingType.EASE_IN),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = durationMs, value = 0f, easing = EasingType.LINEAR)
            )
            CaptionAnimPreset.SCALE_SNAP -> listOf(
                Keyframe(property = AnimatableProperty.SCALE, timeMs = 0L, value = baseScale * 1.38f, easing = EasingType.BEZIER, curve = BezierCurve(0.12f, 1f, 0.28f, 1f)),
                Keyframe(property = AnimatableProperty.SCALE, timeMs = inMs, value = baseScale, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = 0L, value = 0.2f, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.OPACITY, timeMs = min(90L, inMs), value = 1f, easing = EasingType.LINEAR)
            )
            CaptionAnimPreset.GLITCH_HIT -> listOf(
                Keyframe(property = AnimatableProperty.SCALE, timeMs = 0L, value = baseScale * 1.18f, easing = EasingType.HOLD),
                Keyframe(property = AnimatableProperty.SCALE, timeMs = min(90L, inMs), value = baseScale, easing = EasingType.EASE_OUT),
                Keyframe(property = AnimatableProperty.ROTATION, timeMs = 0L, value = -3f, easing = EasingType.LINEAR),
                Keyframe(property = AnimatableProperty.ROTATION, timeMs = min(80L, inMs), value = 2.2f, easing = EasingType.LINEAR),
                Keyframe(property = AnimatableProperty.ROTATION, timeMs = min(160L, durationMs), value = 0f, easing = EasingType.EASE_OUT)
            )
            CaptionAnimPreset.NONE -> emptyList()
        }
    }
}
