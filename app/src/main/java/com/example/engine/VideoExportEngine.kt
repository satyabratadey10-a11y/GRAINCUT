package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.example.model.ExportConfig
import com.example.model.ExportState
import com.example.model.LayerType
import com.example.model.NodeType
import com.example.model.VideoProject
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors

private const val TAG = "VideoExportEngine"
private const val EGL_RECORDABLE_ANDROID = 0x3142

/**
 * Hardware-accelerated H.264 MP4 exporter using MediaCodec + MediaMuxer + EGL14.
 *
 * Uses EGLExt.eglPresentationTimeANDROID for rock-solid constant frame rate (CFR)
 * timestamps (e.g., exact 60.00 fps / 16,666 us spacing regardless of render time)
 * and renders at full native export resolution (never downscaled to 480p).
 */
object VideoExportEngine {

    private data class EncoderSelection(
        val codecName: String?,
        val width: Int,
        val height: Int
    )

    private fun alignEven(value: Int, alignment: Int): Int {
        val align = alignment.coerceAtLeast(2)
        val rounded = ((value + align / 2) / align) * align
        return rounded.coerceAtLeast(align)
    }

    private fun selectAvcEncoder(
        desiredW: Int,
        desiredH: Int,
        fps: Int
    ): EncoderSelection {
        val list = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }
            .getOrDefault(emptyArray())

        data class Candidate(
            val name: String,
            val w: Int,
            val h: Int,
            val isHardware: Boolean,
            val supportsRate: Boolean,
            val exactSize: Boolean
        )

        val candidates = mutableListOf<Candidate>()
        for (info in list) {
            if (!info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) continue
            val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
            val vCaps = caps.videoCapabilities ?: continue

            val w = alignEven(desiredW, vCaps.widthAlignment)
            val h = alignEven(desiredH, vCaps.heightAlignment)
            val supportsSize = runCatching { vCaps.isSizeSupported(w, h) }.getOrDefault(false)
            if (!supportsSize) continue

            val supportsRate = runCatching {
                vCaps.areSizeAndRateSupported(w, h, fps.toDouble())
            }.getOrDefault(false)

            val isHardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isHardwareAccelerated
            } else {
                !info.name.startsWith("OMX.google.", ignoreCase = true) &&
                    !info.name.startsWith("c2.android.", ignoreCase = true)
            }
            val exactSize = (w == alignEven(desiredW, 2) && h == alignEven(desiredH, 2))
            candidates.add(Candidate(info.name, w, h, isHardware, supportsRate, exactSize))
        }

        val best = candidates.sortedWith(
            compareByDescending<Candidate> { it.supportsRate }
                .thenByDescending { it.isHardware }
                .thenByDescending { it.exactSize }
        ).firstOrNull()

        return if (best != null) {
            EncoderSelection(best.name, best.w, best.h)
        } else {
            // Do NOT silently downgrade resolution to 480p; return aligned desired dimensions and let configure verify.
            EncoderSelection(null, alignEven(desiredW, 2), alignEven(desiredH, 2))
        }
    }

    private fun buildFormat(
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        includeOptionalHints: Boolean
    ): MediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (includeOptionalHints) {
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
        }
    }

    suspend fun exportToMp4(
        context: Context,
        project: VideoProject,
        config: ExportConfig,
        onProgress: (ExportState.Rendering) -> Unit
    ): ExportState {
        // EGL14 contexts are strictly thread-affine; dedicate one thread for the entire encode session.
        val exportExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "GrainCut-Export") }
        val exportDispatcher = exportExecutor.asCoroutineDispatcher()
        return try {
            withContext(exportDispatcher) {
                exportToMp4Internal(context, project, config, onProgress)
            }
        } finally {
            exportDispatcher.close()
            exportExecutor.shutdown()
        }
    }

    private fun exportToMp4Internal(
        context: Context,
        project: VideoProject,
        config: ExportConfig,
        onProgress: (ExportState.Rendering) -> Unit
    ): ExportState {
        val ratio = project.aspectRatio
        val shortSide = config.resolution.shortSidePx
        val rawW = if (ratio.baseW >= ratio.baseH) (shortSide * ratio.baseW / ratio.baseH) else shortSide
        val rawH = if (ratio.baseH >= ratio.baseW) (shortSide * ratio.baseH / ratio.baseW) else shortSide
        val fps = config.fps.coerceIn(24, 60)
        val selection = selectAvcEncoder(rawW, rawH, fps)
        val outW = selection.width
        val outH = selection.height
        val totalDurationMs = (project.durationMs * config.loopCount.coerceIn(1, 5)).coerceAtLeast(100L)
        val totalFrames = ((totalDurationMs.toDouble() / 1000.0) * fps).toInt().coerceAtLeast(1)

        val safeTitle = project.title.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "graincut" }
        val fileName = "${safeTitle}_${outW}x${outH}_${fps}fps_${System.currentTimeMillis() % 10000}.mp4"
        val tempFile = File(context.cacheDir, fileName)

        // Pre-load image/drawable bitmaps at full export resolution and keep one retriever per video layer
        val bitmapMap = mutableMapOf<String, Bitmap?>()
        val videoRetrievers = mutableMapOf<String, MediaMetadataRetriever>()
        val videoBuckets = mutableMapOf<String, Long>()
        val maxImageDim = maxOf(outW, outH)

        project.layers.forEach { layer ->
            if (layer.type == LayerType.VIDEO && layer.mediaUri != null) {
                val retriever = runCatching {
                    MediaMetadataRetriever().apply {
                        setDataSource(context, Uri.parse(layer.mediaUri))
                    }
                }.getOrNull()
                if (retriever != null) {
                    videoRetrievers[layer.id] = retriever
                    bitmapMap[layer.id] = extractVideoFrame(retriever, 0L)
                    videoBuckets[layer.id] = 0L
                }
            } else {
                bitmapMap[layer.id] = when {
                    layer.mediaUri != null -> MediaImportHelper.loadBitmapForUri(context, layer.mediaUri, maxImageDim)
                    layer.drawableResName != null -> MediaImportHelper.loadBitmapForDrawable(context, layer.drawableResName)
                    else -> null
                }
            }
        }

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var inputSurface: Surface? = null
        var eglRenderer: EglBitmapSurfaceRenderer? = null
        var frameBitmap: Bitmap? = null
        var lastWrittenPtsUs = -1L

        return try {
            val bitrateBps = config.bitrateMbps.coerceIn(2, 40) * 1_000_000
            val createdCodec = if (selection.codecName != null) {
                runCatching { MediaCodec.createByCodecName(selection.codecName) }.getOrNull()
                    ?: MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            } else {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            codec = createdCodec

            // Try configuring with full VBR + operating-rate hints; if rejected by a strict codec,
            // retry with mandatory keys only at the EXACT same resolution and fps (never downscale!).
            try {
                createdCodec.configure(
                    buildFormat(outW, outH, fps, bitrateBps, includeOptionalHints = true),
                    null, null, MediaCodec.CONFIGURE_FLAG_ENCODE
                )
            } catch (_: Exception) {
                createdCodec.reset()
                createdCodec.configure(
                    buildFormat(outW, outH, fps, bitrateBps, includeOptionalHints = false),
                    null, null, MediaCodec.CONFIGURE_FLAG_ENCODE
                )
            }

            inputSurface = createdCodec.createInputSurface()
            eglRenderer = EglBitmapSurfaceRenderer(inputSurface!!, outW, outH)
            createdCodec.start()

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()
            frameBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val frameCanvas = Canvas(frameBitmap!!)

            val effectiveProject = if (config.includeGrainOverlay) project
            else project.copy(
                colorGrade = project.colorGrade.copy(grain = 0f),
                nodes = project.nodes.map { n ->
                    if (n.type == NodeType.FILM_GRAIN) n.copy(bypassed = true) else n
                }
            )

            // Match video layer sampling to output fps (smooth 60fps source motion)
            val frameStepMs = (1000L / fps.toLong()).coerceAtLeast(16L)
            val minPtsStepUs = (1_000_000L / fps.toLong()).coerceAtLeast(1L)

            for (frameIdx in 0 until totalFrames) {
                // Exact constant-frame-rate presentation timestamp in nanoseconds
                val ptsNs = (frameIdx.toLong() * 1_000_000_000L) / fps.toLong()
                val timeMs = ((frameIdx.toLong() * 1000L) / fps.toLong()) % project.durationMs.coerceAtLeast(1L)

                // Update each active video layer using its persistent retriever at exact frame cadence
                project.layers.forEach { layer ->
                    if (layer.type == LayerType.VIDEO && layer.mediaUri != null) {
                        val retriever = videoRetrievers[layer.id] ?: return@forEach
                        val localMs = (timeMs - layer.startMs).coerceIn(0L, layer.durationMs)
                        val bucket = localMs / frameStepMs
                        if (videoBuckets[layer.id] != bucket) {
                            videoBuckets[layer.id] = bucket
                            extractVideoFrame(retriever, localMs)?.let { fresh ->
                                val old = bitmapMap[layer.id]
                                bitmapMap[layer.id] = fresh
                                if (old != null && old !== fresh && !old.isRecycled) old.recycle()
                            }
                        }
                    }
                }

                frameBitmap!!.eraseColor(Color.BLACK)
                FrameRenderer.renderProjectFrame(
                    canvas = frameCanvas,
                    width = outW.toFloat(),
                    height = outH.toFloat(),
                    project = effectiveProject,
                    timeMs = timeMs,
                    bitmapLookup = { layer -> bitmapMap[layer.id] },
                    highQualityExport = true
                )

                // Upload rendered bitmap & submit frame with EXACT synthetic CFR timestamp
                eglRenderer!!.drawBitmapWithTimestamp(frameBitmap!!, ptsNs)

                val result = drainEncoder(
                    codec = createdCodec,
                    muxer = muxer,
                    bufferInfo = bufferInfo,
                    endOfStream = false,
                    currentTrackIndex = trackIndex,
                    currentlyStarted = muxerStarted,
                    lastPtsUs = lastWrittenPtsUs,
                    minPtsStepUs = minPtsStepUs
                )
                trackIndex = result.trackIndex
                muxerStarted = result.started
                lastWrittenPtsUs = result.lastPtsUs

                if (frameIdx % 4 == 0 || frameIdx == totalFrames - 1) {
                    onProgress(
                        ExportState.Rendering(
                            progress = (frameIdx + 1).toFloat() / totalFrames.toFloat(),
                            frame = frameIdx + 1,
                            totalFrames = totalFrames,
                            status = "Encoding ${outW}×${outH} @ ${fps}fps CFR"
                        )
                    )
                }
            }

            createdCodec.signalEndOfInputStream()
            val eosResult = drainEncoder(
                codec = createdCodec,
                muxer = muxer,
                bufferInfo = bufferInfo,
                endOfStream = true,
                currentTrackIndex = trackIndex,
                currentlyStarted = muxerStarted,
                lastPtsUs = lastWrittenPtsUs,
                minPtsStepUs = minPtsStepUs
            )
            trackIndex = eosResult.trackIndex
            muxerStarted = eosResult.started
            lastWrittenPtsUs = eosResult.lastPtsUs

            val outFmt = runCatching { createdCodec.outputFormat }.getOrNull()
            val verifiedW = outFmt?.takeIf { it.containsKey(MediaFormat.KEY_WIDTH) }?.getInteger(MediaFormat.KEY_WIDTH) ?: outW
            val verifiedH = outFmt?.takeIf { it.containsKey(MediaFormat.KEY_HEIGHT) }?.getInteger(MediaFormat.KEY_HEIGHT) ?: outH

            if (muxerStarted) {
                muxer.stop()
            } else {
                throw IllegalStateException("Encoder produced no video track for ${outW}×${outH} @ ${fps}fps")
            }
            muxer.release()
            muxer = null
            createdCodec.stop()
            createdCodec.release()
            codec = null
            eglRenderer?.release()
            eglRenderer = null
            inputSurface?.release()
            inputSurface = null

            val savedUri = saveMp4ToMediaStore(
                context = context,
                source = tempFile,
                displayName = fileName,
                width = verifiedW,
                height = verifiedH,
                durationMs = totalDurationMs
            )
            val sizeBytes = tempFile.length()
            tempFile.delete()
            ExportState.Completed(
                uriString = savedUri,
                displayName = fileName,
                sizeBytes = sizeBytes,
                width = verifiedW,
                height = verifiedH,
                fps = fps
            )
        } catch (e: Exception) {
            Log.e(TAG, "MP4 export failed at ${outW}x${outH} @ ${fps}fps", e)
            ExportState.Failed(
                "Could not export ${outW}×${outH} @ ${fps}fps: ${e.localizedMessage ?: "encoder rejected format"}"
            )
        } finally {
            runCatching { frameBitmap?.recycle() }
            runCatching { eglRenderer?.release() }
            runCatching { inputSurface?.release() }
            runCatching { codec?.stop(); codec?.release() }
            runCatching { if (muxerStarted) muxer?.stop(); muxer?.release() }
            videoRetrievers.values.forEach { r -> runCatching { r.release() } }
            bitmapMap.values.forEach { bmp -> runCatching { if (bmp != null && !bmp.isRecycled) bmp.recycle() } }
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun extractVideoFrame(retriever: MediaMetadataRetriever, timeMs: Long): Bitmap? {
        val timeUs = timeMs.coerceAtLeast(0L) * 1000L
        return runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull() ?: runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
    }

    private data class DrainResult(
        val trackIndex: Int,
        val started: Boolean,
        val lastPtsUs: Long
    )

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        currentTrackIndex: Int,
        currentlyStarted: Boolean,
        lastPtsUs: Long,
        minPtsStepUs: Long
    ): DrainResult {
        var muxerTrack = currentTrackIndex
        var started = currentlyStarted
        var lastPts = lastPtsUs
        var tryAgainCount = 0

        while (true) {
            val timeoutUs = if (endOfStream) 10_000L else 0L
            val status = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    tryAgainCount++
                    if (tryAgainCount > 200) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!started) {
                        muxerTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                }
                status >= 0 -> {
                    tryAgainCount = 0
                    val encodedData = codec.getOutputBuffer(status)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (encodedData != null && bufferInfo.size > 0 && !isConfig) {
                        // Guard strictly monotonic PTS for MediaMuxer stability across OEM encoders
                        if (lastPts >= 0L) {
                            if (bufferInfo.presentationTimeUs < lastPts) {
                                bufferInfo.presentationTimeUs = lastPts + minPtsStepUs
                            } else if (bufferInfo.presentationTimeUs == lastPts) {
                                bufferInfo.presentationTimeUs = lastPts + 1L
                            }
                        }
                        lastPts = bufferInfo.presentationTimeUs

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
        return DrainResult(muxerTrack, started, lastPts)
    }

    private fun saveMp4ToMediaStore(
        context: Context,
        source: File,
        displayName: String,
        width: Int,
        height: Int,
        durationMs: Long
    ): String {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.WIDTH, width)
            put(MediaStore.Video.Media.HEIGHT, height)
            put(MediaStore.Video.Media.DURATION, durationMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RESOLUTION, "${width}x${height}")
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

/**
 * Minimal EGL14 + OpenGL ES 2.0 textured-quad renderer bound to MediaCodec's input Surface.
 * Calling EGLExt.eglPresentationTimeANDROID guarantees exact CFR timestamps per frame.
 */
private class EglBitmapSurfaceRenderer(
    surface: Surface,
    private val width: Int,
    private val height: Int
) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var textureId = 0
    private var textureAllocated = false
    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uTextureLoc = 0

    private val vertexBuffer: FloatBuffer
    private val texCoordBuffer: FloatBuffer

    init {
        val vertices = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )
        // Flip Y because Bitmap origin is top-left while GL texture origin is bottom-left.
        val texCoords = floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )
        vertexBuffer = ByteBuffer.allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(vertices); position(0) }
        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(texCoords); position(0) }

        setupEgl(surface)
        setupGl()
    }

    private fun setupEgl(surface: Surface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay === EGL14.EGL_NO_DISPLAY) throw IllegalStateException("Unable to get EGL14 display")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw IllegalStateException("Unable to initialize EGL14")
        }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
            throw IllegalStateException("Unable to find recordable EGL config")
        }

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext === EGL14.EGL_NO_CONTEXT) throw IllegalStateException("Unable to create EGL context")

        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfAttribs, 0)
        if (eglSurface === EGL14.EGL_NO_SURFACE) throw IllegalStateException("Unable to create EGL window surface")

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw IllegalStateException("eglMakeCurrent failed")
        }
    }

    private fun setupGl() {
        val vsSrc = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """.trimIndent()
        val fsSrc = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """.trimIndent()

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        program = GLES20.glCreateProgram().also { p ->
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            val status = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                throw IllegalStateException("GL program link failed: $log")
            }
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)

        aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTextureLoc = GLES20.glGetUniformLocation(program, "uTexture")

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        textureId = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("GL shader compile failed: $log")
        }
        return shader
    }

    fun drawBitmapWithTimestamp(bitmap: Bitmap, presentationTimeNs: Long) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        if (!textureAllocated) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            textureAllocated = true
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        }
        GLES20.glUniform1i(uTextureLoc, 0)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun release() {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (textureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                textureId = 0
            }
            if (program != 0) {
                GLES20.glDeleteProgram(program)
                program = 0
            }
            if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(eglDisplay)
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
    }
}
