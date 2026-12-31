package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.model.ExportConfig
import com.example.model.ExportState
import com.example.model.VideoProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

private const val TAG = "VideoExportEngine"

/**
 * Real hardware-accelerated H.264 MP4 exporter using Android MediaCodec + MediaMuxer.
 * Supports 5 resolutions (4K 2160p, 2K 1440p, 1080p, 720p, 480p), up to 60fps, ZERO watermarks.
 */
object VideoExportEngine {

    suspend fun exportToMp4(
        context: Context,
        project: VideoProject,
        config: ExportConfig,
        onProgress: (ExportState.Rendering) -> Unit
    ): ExportState = withContext(Dispatchers.IO) {
        val ratio = project.aspectRatio
        val shortSide = config.resolution.shortSidePx
        val rawW = if (ratio.baseW >= ratio.baseH) (shortSide * ratio.baseW / ratio.baseH) else shortSide
        val rawH = if (ratio.baseH >= ratio.baseW) (shortSide * ratio.baseH / ratio.baseW) else shortSide
        // H.264 encoders require even dimensions divisible by 16 for broad hardware compatibility
        val outW = ((rawW + 15) / 16 * 16).coerceAtLeast(320)
        val outH = ((rawH + 15) / 16 * 16).coerceAtLeast(240)
        val fps = config.fps.coerceIn(24, 60)
        val totalDurationMs = (project.durationMs * config.loopCount.coerceIn(1, 5))
        val totalFrames = ((totalDurationMs / 1000.0) * fps).toInt().coerceAtLeast(1)

        val safeTitle = project.title.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "graincut" }
        val fileName = "${safeTitle}_${config.resolution.badge}_${fps}fps_${System.currentTimeMillis() % 10000}.mp4"
        val tempFile = File(context.cacheDir, fileName)

        // Pre-load layer bitmaps once for smooth frame rendering
        val bitmapMap = mutableMapOf<String, Bitmap?>()
        project.layers.forEach { layer ->
            bitmapMap[layer.id] = when {
                layer.mediaUri != null -> MediaImportHelper.loadBitmapForUri(context, layer.mediaUri, outW.coerceAtMost(1920))
                layer.drawableResName != null -> MediaImportHelper.loadBitmapForDrawable(context, layer.drawableResName)
                else -> null
            }
        }

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var inputSurface: android.view.Surface? = null

        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateMbps.coerceIn(2, 40) * 1_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = createInputSurface()
                start()
            }

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()

            val effectiveProject = if (config.includeGrainOverlay) project
            else project.copy(
                colorGrade = project.colorGrade.copy(grain = 0f),
                nodes = project.nodes.map { n ->
                    if (n.type == com.example.model.NodeType.FILM_GRAIN) n.copy(bypassed = true) else n
                }
            )

            for (frameIdx in 0 until totalFrames) {
                val timeMs = ((frameIdx.toLong() * 1000L) / fps) % project.durationMs.coerceAtLeast(1L)
                val canvas = inputSurface?.lockHardwareCanvas()
                    ?: inputSurface?.lockCanvas(null)
                    ?: throw IllegalStateException("Unable to lock encoder surface")
                try {
                    FrameRenderer.renderProjectFrame(
                        canvas = canvas,
                        width = outW.toFloat(),
                        height = outH.toFloat(),
                        project = effectiveProject,
                        timeMs = timeMs,
                        bitmapLookup = { layer -> bitmapMap[layer.id] }
                    )
                } finally {
                    inputSurface?.unlockCanvasAndPost(canvas)
                }

                val result = drainEncoder(codec, muxer, bufferInfo, endOfStream = false, trackIndex, muxerStarted)
                trackIndex = result.first
                muxerStarted = result.second

                if (frameIdx % 4 == 0 || frameIdx == totalFrames - 1) {
                    onProgress(
                        ExportState.Rendering(
                            progress = (frameIdx + 1).toFloat() / totalFrames.toFloat(),
                            frame = frameIdx + 1,
                            totalFrames = totalFrames,
                            status = "Encoding ${outW}×${outH} @ ${fps}fps"
                        )
                    )
                }
            }

            codec.signalEndOfInputStream()
            val eosResult = drainEncoder(codec, muxer, bufferInfo, endOfStream = true, trackIndex, muxerStarted)
            trackIndex = eosResult.first
            muxerStarted = eosResult.second

            if (muxerStarted) {
                muxer.stop()
            }
            muxer.release()
            muxer = null
            codec.stop()
            codec.release()
            codec = null
            inputSurface?.release()
            inputSurface = null

            val savedUri = saveMp4ToMediaStore(context, tempFile, fileName)
            val sizeBytes = tempFile.length()
            tempFile.delete()
            ExportState.Completed(
                uriString = savedUri,
                displayName = fileName,
                sizeBytes = sizeBytes
            )
        } catch (e: Exception) {
            Log.e(TAG, "MP4 export failed", e)
            ExportState.Failed(e.localizedMessage ?: "Hardware encoder unavailable on this device")
        } finally {
            runCatching { inputSurface?.release() }
            runCatching { codec?.stop(); codec?.release() }
            runCatching { if (muxerStarted) muxer?.stop(); muxer?.release() }
            bitmapMap.values.forEach { bmp -> runCatching { if (bmp != null && !bmp.isRecycled) bmp.recycle() } }
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        currentTrackIndex: Int,
        currentlyStarted: Boolean
    ): Pair<Int, Boolean> {
        var muxerTrack = currentTrackIndex
        var started = currentlyStarted
        while (true) {
            val status = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!started) {
                        muxerTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                }
                status >= 0 -> {
                    val encodedData = codec.getOutputBuffer(status)
                    if (encodedData != null && bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        if (started && muxerTrack >= 0) {
                            muxer.writeSampleData(muxerTrack, encodedData, bufferInfo)
                        }
                    }
                    codec.releaseOutputBuffer(status, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
        return muxerTrack to started
    }

    private fun saveMp4ToMediaStore(context: Context, source: File, displayName: String): String {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/GrainCut")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return source.toURI().toString()
        resolver.openOutputStream(uri)?.use { out ->
            FileInputStream(source).use { inp -> inp.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri.toString()
    }
}
