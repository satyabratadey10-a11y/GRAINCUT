package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.model.ExportConfig
import com.example.model.ExportJobStatus
import com.example.model.ExportQualityMode
import com.example.model.ExportState
import com.example.model.LayerType
import com.example.model.NodeType
import com.example.model.VideoProject
import com.renderrust.RenderRust
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val TAG = "VideoExportEngine"
private const val TARGET_CHUNK_BYTES = 24 * 1024 * 1024 // ~24 MB peak YUV420p chunk buffer

/**
 * Pure-Rust H.264 MP4 exporter powered exclusively by [RenderRust] (`Engine.RUST_SW`).
 *
 * Uses zero `MediaCodec`, zero `MediaMuxer`, and zero EGL/OpenGL encoders:
 * - Renders each frame with the shared GrainCut [FrameRenderer] at exact even dimensions (>= 16x16).
 * - Converts each frame to fixed-point BT.709 limited-range planar YUV420p (I420).
 * - Encodes bounded closed-GOP chunks via `RenderRust.encodeYuv420p(..., Engine.RUST_SW)` to keep
 *   RAM usage safe even on long 1080p60 / 4K exports.
 * - Stitches all chunk payloads into one single `+faststart` (`moov` before `mdat`) MP4 with
 *   exact CFR timestamps, BT.709 `colr` tags, and SPS `frame_cropping_flag` exact dimensions.
 */
object VideoExportEngine {

    private fun roundEven(value: Int): Int {
        val v = value.coerceAtLeast(16)
        return if (v % 2 == 0) v else v + 1
    }

    fun computeExactDimensions(project: VideoProject, config: ExportConfig): Pair<Int, Int> {
        val ratio = project.aspectRatio
        val shortSide = config.resolution.shortSidePx
        val rawW = if (ratio.baseW >= ratio.baseH) {
            (shortSide.toDouble() * ratio.baseW / ratio.baseH).roundToInt()
        } else {
            shortSide
        }
        val rawH = if (ratio.baseH >= ratio.baseW) {
            (shortSide.toDouble() * ratio.baseH / ratio.baseW).roundToInt()
        } else {
            shortSide
        }
        return roundEven(rawW) to roundEven(rawH)
    }

    /**
     * Splits [totalFrames] into bounded chunk sizes keeping peak YUV420p allocation around ~24 MB.
     * Guarantees every chunk has >= 2 frames when [totalFrames] >= 2 so stitched IDR boundaries
     * always have at least one P-frame between consecutive IDRs (`idr_pic_id = 0` spec safety).
     */
    internal fun computeChunkSizes(totalFrames: Int, frameYuvBytes: Int): List<Int> {
        if (totalFrames <= 0) return emptyList()
        if (totalFrames == 1) return listOf(1)
        val maxPerChunk = (TARGET_CHUNK_BYTES / frameYuvBytes.coerceAtLeast(1)).coerceIn(2, 30)
        if (totalFrames <= maxPerChunk) return listOf(totalFrames)

        val chunks = mutableListOf<Int>()
        var remaining = totalFrames
        while (remaining > 0) {
            when {
                remaining <= maxPerChunk -> {
                    chunks.add(remaining)
                    remaining = 0
                }
                remaining == maxPerChunk + 1 -> {
                    val first = maxPerChunk - 1
                    if (first >= 2) {
                        chunks.add(first)
                        chunks.add(2)
                    } else {
                        chunks.add(remaining)
                    }
                    remaining = 0
                }
                else -> {
                    chunks.add(maxPerChunk)
                    remaining -= maxPerChunk
                }
            }
        }
        return chunks
    }

    private fun resolvePresetAndQp(config: ExportConfig): Pair<RenderRust.Preset, Int> {
        val explicitCrf = config.crf?.coerceIn(0, 51)
        if (explicitCrf != null) {
            val preset = when {
                explicitCrf == 0 -> RenderRust.Preset.LOSSLESS
                explicitCrf <= 18 -> RenderRust.Preset.QUALITY
                explicitCrf <= 28 -> RenderRust.Preset.FAST
                else -> RenderRust.Preset.ULTRAFAST
            }
            return preset to explicitCrf
        }
        val mbps = config.bitrateMbps.coerceIn(2, 60)
        val qp = when {
            mbps >= 40 -> 14
            mbps >= 25 -> 17
            mbps >= 15 -> 20
            mbps >= 8 -> 23
            else -> 27
        }
        val preset = when (config.qualityMode) {
            ExportQualityMode.CQ -> RenderRust.Preset.QUALITY
            ExportQualityMode.VBR -> RenderRust.Preset.FAST
            ExportQualityMode.CBR -> RenderRust.Preset.FAST
        }
        return preset to qp
    }

    /**
     * Converts tightly-packed ARGB_8888 pixels to tightly-packed planar BT.709 limited-range
     * YUV420p (I420) written directly into [dst] starting at [dstOffset].
     * Formula matches RenderRust's `rgba_to_yuv420p_bt709` coefficients exactly.
     */
    private fun argbToYuv420pBt709(
        argb: IntArray,
        width: Int,
        height: Int,
        dst: ByteArray,
        dstOffset: Int
    ) {
        val ySize = width * height
        val cw = width / 2
        val ch = height / 2
        val uvSize = cw * ch
        val uBase = dstOffset + ySize
        val vBase = uBase + uvSize

        // Luma plane
        var idx = 0
        for (r in 0 until height) {
            val rowOff = dstOffset + r * width
            for (c in 0 until width) {
                val px = argb[idx++]
                val rv = (px ushr 16) and 0xFF
                val gv = (px ushr 8) and 0xFF
                val bv = px and 0xFF
                val y = (16 + ((47 * rv + 157 * gv + 16 * bv + 128) shr 8)).coerceIn(16, 235)
                dst[rowOff + c] = y.toByte()
            }
        }

        // Subsampled 4:2:0 chroma planes
        for (cr in 0 until ch) {
            val r0 = (cr * 2) * width
            val r1 = r0 + width
            val uRow = uBase + cr * cw
            val vRow = vBase + cr * cw
            for (cc in 0 until cw) {
                val c0 = cc * 2
                val p00 = argb[r0 + c0]
                val p01 = argb[r0 + c0 + 1]
                val p10 = argb[r1 + c0]
                val p11 = argb[r1 + c0 + 1]

                val rv = (((p00 ushr 16) and 0xFF) + ((p01 ushr 16) and 0xFF) +
                    ((p10 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF) + 2) shr 2
                val gv = (((p00 ushr 8) and 0xFF) + ((p01 ushr 8) and 0xFF) +
                    ((p10 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF) + 2) shr 2
                val bv = ((p00 and 0xFF) + (p01 and 0xFF) +
                    (p10 and 0xFF) + (p11 and 0xFF) + 2) shr 2

                val u = (128 + ((-26 * rv - 87 * gv + 112 * bv + 128) shr 8)).coerceIn(16, 240)
                val v = (128 + ((112 * rv - 102 * gv - 10 * bv + 128) shr 8)).coerceIn(16, 240)
                dst[uRow + cc] = u.toByte()
                dst[vRow + cc] = v.toByte()
            }
        }
    }

    suspend fun exportToMp4(
        context: Context,
        project: VideoProject,
        config: ExportConfig,
        jobId: String? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: (ExportState.Rendering) -> Unit
    ): ExportState {
        val exportExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "GrainCut-RenderRust-${jobId?.take(6) ?: "fg"}")
        }
        val exportDispatcher = exportExecutor.asCoroutineDispatcher()
        return try {
            withContext(exportDispatcher) {
                exportToMp4Internal(context, project, config, jobId, isCancelled, onProgress)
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
        jobId: String?,
        isCancelled: () -> Boolean,
        onProgress: (ExportState.Rendering) -> Unit
    ): ExportState {
        val (exactW, exactH) = computeExactDimensions(project, config)
        val fps = config.fps.coerceIn(24, 60)
        val totalDurationMs = (project.durationMs * config.loopCount.coerceIn(1, 5)).coerceAtLeast(100L)
        val totalFrames = ((totalDurationMs.toDouble() / 1000.0) * fps).roundToInt().coerceAtLeast(1)
        val (preset, qp) = resolvePresetAndQp(config)
        val threads = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val safeTitle = project.title.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "graincut" }
        val shortUid = (jobId ?: UUID.randomUUID().toString()).replace("-", "").take(8)
        val fileName = "${safeTitle}_${exactW}x${exactH}_${fps}fps_${System.currentTimeMillis()}_${shortUid}.mp4"
        val outDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "GrainCut").apply { mkdirs() }
        val finalFile = File(outDir, fileName)
        val mdatTempFile = File(context.cacheDir, "rr_mdat_$shortUid.bin")
        val chunkTempFile = File(context.cacheDir, "rr_chunk_$shortUid.mp4")

        val frameYuvBytes = exactW * exactH * 3 / 2
        val chunkSizes = computeChunkSizes(totalFrames, frameYuvBytes)

        jobId?.let { id ->
            ExportJobManager.update(context, id) {
                it.copy(
                    status = ExportJobStatus.RENDERING,
                    width = exactW,
                    height = exactH,
                    fps = fps,
                    totalFrames = totalFrames,
                    displayName = fileName,
                    outputPath = finalFile.absolutePath
                )
            }
        }

        // Pre-load image/drawable bitmaps & one persistent retriever per video layer
        val bitmapMap = mutableMapOf<String, Bitmap?>()
        val videoRetrievers = mutableMapOf<String, MediaMetadataRetriever>()
        val videoBuckets = mutableMapOf<String, Long>()
        val maxImageDim = maxOf(exactW, exactH)

        project.layers.forEach { layer ->
            if (layer.type == LayerType.VIDEO && layer.mediaUri != null) {
                val retriever = runCatching {
                    MediaMetadataRetriever().apply {
                        MediaImportHelper.setDataSourceCompat(this, context, Uri.parse(layer.mediaUri))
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

        var frameBitmap: Bitmap? = null
        var stitcher: RenderRustMp4Stitcher.StreamBuilder? = null

        return try {
            // Confirm native RenderRust library loads cleanly (pure Rust SW encoder, zero MediaCodec)
            val rrVersion = runCatching { RenderRust.version() }.getOrElse { err ->
                throw IllegalStateException("RenderRust native library unavailable on this device ABI (${Build.SUPPORTED_ABIS.joinToString()}): ${err.message}", err)
            }
            Log.i(TAG, "Starting RenderRust v$rrVersion export: ${exactW}x${exactH}@${fps}fps preset=$preset qp=$qp chunks=${chunkSizes.size} threads=$threads")

            val effectiveProject = if (config.includeGrainOverlay) project
            else project.copy(
                colorGrade = project.colorGrade.copy(grain = 0f),
                nodes = project.nodes.map { n ->
                    if (n.type == NodeType.FILM_GRAIN) n.copy(bypassed = true) else n
                }
            )

            val frameStepMs = (1000L / fps.toLong()).coerceAtLeast(16L)
            frameBitmap = Bitmap.createBitmap(exactW, exactH, Bitmap.Config.ARGB_8888)
            val frameCanvas = Canvas(frameBitmap!!)
            val argbBuffer = IntArray(exactW * exactH)

            val maxChunkFrames = chunkSizes.maxOrNull() ?: 1
            val chunkYuvBuffer = ByteArray(maxChunkFrames * frameYuvBytes)
            stitcher = RenderRustMp4Stitcher.StreamBuilder(mdatTempFile, exactW, exactH, fps)

            var globalFrameIdx = 0

            for ((chunkIdx, chunkLen) in chunkSizes.withIndex()) {
                if (isCancelled()) throw InterruptedException("Export cancelled")

                // 1) Render & convert each frame in this chunk to BT.709 YUV420p
                for (localIdx in 0 until chunkLen) {
                    if (isCancelled()) throw InterruptedException("Export cancelled")

                    val timeMs = ((globalFrameIdx.toLong() * 1000L) / fps.toLong()) % project.durationMs.coerceAtLeast(1L)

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
                        width = exactW.toFloat(),
                        height = exactH.toFloat(),
                        project = effectiveProject,
                        timeMs = timeMs,
                        bitmapLookup = { layer -> bitmapMap[layer.id] },
                        highQualityExport = true
                    )

                    frameBitmap!!.getPixels(argbBuffer, 0, exactW, 0, 0, exactW, exactH)
                    argbToYuv420pBt709(
                        argb = argbBuffer,
                        width = exactW,
                        height = exactH,
                        dst = chunkYuvBuffer,
                        dstOffset = localIdx * frameYuvBytes
                    )

                    globalFrameIdx++

                    if (globalFrameIdx % 4 == 0 || localIdx == chunkLen - 1) {
                        val prog = (globalFrameIdx.toFloat() / totalFrames.toFloat()) * 0.92f
                        onProgress(
                            ExportState.Rendering(
                                progress = prog,
                                frame = globalFrameIdx,
                                totalFrames = totalFrames,
                                status = "RenderRust ${exactW}×${exactH} @ ${fps}fps · Chunk ${chunkIdx + 1}/${chunkSizes.size}"
                            )
                        )
                        jobId?.let { id ->
                            ExportJobManager.update(context, id) {
                                it.copy(
                                    status = ExportJobStatus.RENDERING,
                                    progress = prog,
                                    framesRendered = globalFrameIdx,
                                    totalFrames = totalFrames
                                )
                            }
                        }
                    }
                }

                if (isCancelled()) throw InterruptedException("Export cancelled")

                // 2) Encode closed GOP chunk via pure-Rust RenderRust SW H.264 encoder (no MediaCodec!)
                val exactChunkBytes = chunkLen * frameYuvBytes
                val payload = if (exactChunkBytes == chunkYuvBuffer.size) {
                    chunkYuvBuffer
                } else {
                    chunkYuvBuffer.copyOfRange(0, exactChunkBytes)
                }

                if (chunkTempFile.exists()) chunkTempFile.delete()
                val encodeResult = RenderRust.encodeYuv420p(
                    yuvData = payload,
                    outFile = chunkTempFile,
                    options = RenderRust.Options(
                        width = exactW,
                        height = exactH,
                        fps = fps,
                        qp = qp,
                        gopSize = chunkLen.coerceAtLeast(1),
                        preset = preset,
                        engine = RenderRust.Engine.RUST_SW,
                        threads = threads
                    )
                )
                encodeResult.getOrElse { err ->
                    throw IllegalStateException("RenderRust chunk ${chunkIdx + 1}/${chunkSizes.size} encode failed: ${err.message}", err)
                }

                stitcher.appendChunk(chunkTempFile)
                chunkTempFile.delete()
            }

            // 3) Finalize single faststart MP4 (`moov` before `mdat`)
            jobId?.let { id ->
                ExportJobManager.update(context, id) {
                    it.copy(status = ExportJobStatus.FINALIZING, progress = 0.96f, framesRendered = totalFrames)
                }
            }
            onProgress(
                ExportState.Rendering(
                    progress = 0.96f,
                    frame = totalFrames,
                    totalFrames = totalFrames,
                    status = "Finalizing faststart MP4…"
                )
            )

            stitcher.finalizeFaststart(finalFile)
            val encodedFrames = stitcher.totalSamples()
            stitcher = null

            val sizeBytes = finalFile.length()
            val savedUri = runCatching {
                saveMp4ToMediaStore(context, finalFile, fileName, exactW, exactH, totalDurationMs)
            }.getOrDefault(Uri.fromFile(finalFile).toString())

            jobId?.let { id ->
                ExportJobManager.update(context, id) {
                    it.copy(
                        status = ExportJobStatus.DONE,
                        progress = 1f,
                        framesRendered = encodedFrames,
                        totalFrames = totalFrames,
                        width = exactW,
                        height = exactH,
                        fps = fps,
                        outputPath = finalFile.absolutePath,
                        mediaStoreUri = savedUri,
                        displayName = fileName,
                        sizeBytes = sizeBytes,
                        errorMessage = null,
                        completedAtMs = System.currentTimeMillis()
                    )
                }
            }

            ExportState.Completed(
                uriString = savedUri,
                displayName = fileName,
                sizeBytes = sizeBytes,
                width = exactW,
                height = exactH,
                fps = fps,
                outputPath = finalFile.absolutePath
            )
        } catch (e: InterruptedException) {
            Log.i(TAG, "RenderRust MP4 export cancelled: $jobId")
            jobId?.let { id ->
                ExportJobManager.update(context, id) {
                    it.copy(status = ExportJobStatus.CANCELLED, errorMessage = "Export cancelled")
                }
            }
            ExportState.Failed("Export cancelled")
        } catch (e: Throwable) {
            Log.e(TAG, "RenderRust MP4 export failed at ${exactW}x${exactH} @ ${fps}fps", e)
            val msg = "RenderRust could not export ${exactW}×${exactH} @ ${fps}fps: ${e.localizedMessage ?: e::class.simpleName}"
            jobId?.let { id ->
                ExportJobManager.update(context, id) {
                    it.copy(status = ExportJobStatus.FAILED, errorMessage = msg)
                }
            }
            ExportState.Failed(msg)
        } finally {
            runCatching { stitcher?.close() }
            runCatching { frameBitmap?.recycle() }
            videoRetrievers.values.forEach { r -> runCatching { r.release() } }
            bitmapMap.values.forEach { bmp -> runCatching { if (bmp != null && !bmp.isRecycled) bmp.recycle() } }
            if (chunkTempFile.exists()) chunkTempFile.delete()
            if (mdatTempFile.exists()) mdatTempFile.delete()
        }
    }

    private fun extractVideoFrame(retriever: MediaMetadataRetriever, timeMs: Long): Bitmap? {
        val timeUs = timeMs.coerceAtLeast(0L) * 1000L
        val raw = runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull() ?: runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
        return MediaImportHelper.ensureSoftwareArgbBitmap(raw)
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
            ?: return Uri.fromFile(source).toString()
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
