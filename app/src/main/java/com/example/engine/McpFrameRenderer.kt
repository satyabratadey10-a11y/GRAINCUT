package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.util.Base64
import com.example.model.EditorLayer
import com.example.model.LayerType
import com.example.model.VideoProject
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Native MCP frame inspection helper so ANY AI Agent can render and visually inspect
 * any frame or contact-sheet grid of a GrainCut project at full fidelity.
 */
object McpFrameRenderer {

    private fun buildBitmapLookupForTime(
        context: Context,
        project: VideoProject,
        timeMs: Long,
        memoryCache: Map<String, Bitmap>,
        maxImageDim: Int
    ): Pair<(EditorLayer) -> Bitmap?, List<Bitmap>> {
        val transient = mutableListOf<Bitmap>()
        val perLayer = mutableMapOf<String, Bitmap?>()

        for (layer in project.layers) {
            if (layer.type != LayerType.IMAGE && layer.type != LayerType.VIDEO) continue
            when (layer.type) {
                LayerType.VIDEO -> {
                    if (!layer.mediaUri.isNullOrBlank()) {
                        val localMs = (timeMs - layer.startMs).coerceIn(0L, layer.durationMs)
                        val frame = runCatching {
                            val r = MediaMetadataRetriever()
                            try {
                                r.setDataSource(context, Uri.parse(layer.mediaUri))
                                r.getFrameAtTime(localMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                                    ?: r.getFrameAtTime(localMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            } finally {
                                runCatching { r.release() }
                            }
                        }.getOrNull()
                        if (frame != null) {
                            transient.add(frame)
                            perLayer[layer.id] = frame
                        } else {
                            perLayer[layer.id] = memoryCache[layer.id]?.takeIf { !it.isRecycled }
                        }
                    }
                }
                LayerType.IMAGE -> {
                    val cached = memoryCache[layer.id]?.takeIf { !it.isRecycled }
                    if (cached != null) {
                        perLayer[layer.id] = cached
                    } else {
                        val loaded = when {
                            layer.mediaUri != null -> MediaImportHelper.loadBitmapForUri(context, layer.mediaUri, maxImageDim)
                            layer.drawableResName != null -> MediaImportHelper.loadBitmapForDrawable(context, layer.drawableResName)
                            else -> null
                        }
                        if (loaded != null) {
                            transient.add(loaded)
                            perLayer[layer.id] = loaded
                        }
                    }
                }
                else -> Unit
            }
        }
        val lookup: (EditorLayer) -> Bitmap? = { layer -> perLayer[layer.id] }
        return lookup to transient
    }

    fun renderFrame(
        context: Context,
        project: VideoProject,
        timeMs: Long,
        width: Int,
        includeBase64: Boolean,
        memoryCache: Map<String, Bitmap>
    ): JSONObject {
        val safeW = width.coerceIn(64, 1920)
        val safeTime = timeMs.coerceAtLeast(0L)
        val (lookup, tempBitmaps) = buildBitmapLookupForTime(context, project, safeTime, memoryCache, maxImageDim = safeW)
        val bmp = try {
            FrameRenderer.renderFrameToBitmap(project, safeTime, safeW, lookup)
        } finally {
            tempBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
        return try {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "GrainCutFrames").apply { mkdirs() }
            val fileName = "frame_${project.id.take(6)}_${safeTime}ms_${bmp.width}x${bmp.height}_${System.currentTimeMillis() % 100000}.png"
            val outFile = FrameRenderer.writeBitmapPng(bmp, File(dir, fileName))
            val result = JSONObject().apply {
                put("ok", true)
                put("projectId", project.id)
                put("timeMs", safeTime)
                put("width", bmp.width)
                put("height", bmp.height)
                put("path", outFile.absolutePath)
                put("sizeBytes", outFile.length())
                put("mimeType", "image/png")
            }
            if (includeBase64) {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                result.put("_imageBase64", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                result.put("_imageMimeType", "image/png")
            }
            result
        } finally {
            bmp.recycle()
        }
    }

    fun renderContactSheet(
        context: Context,
        project: VideoProject,
        timesMs: List<Long>,
        columns: Int,
        frameWidth: Int,
        includeBase64: Boolean,
        memoryCache: Map<String, Bitmap>
    ): JSONObject {
        val safeTimes = timesMs.map { it.coerceAtLeast(0L) }.ifEmpty { listOf(0L) }
        val safeCellW = frameWidth.coerceIn(160, 640)
        // Load static image bitmaps once; video layers use per-timestamp lookup cleanly
        val loadedImages = mutableMapOf<String, Bitmap>()
        val transient = mutableListOf<Bitmap>()
        for (layer in project.layers) {
            if (layer.type == LayerType.IMAGE) {
                val cached = memoryCache[layer.id]?.takeIf { !it.isRecycled }
                if (cached != null) {
                    loadedImages[layer.id] = cached
                } else {
                    val bmp = when {
                        layer.mediaUri != null -> MediaImportHelper.loadBitmapForUri(context, layer.mediaUri, safeCellW)
                        layer.drawableResName != null -> MediaImportHelper.loadBitmapForDrawable(context, layer.drawableResName)
                        else -> null
                    }
                    if (bmp != null) {
                        transient.add(bmp)
                        loadedImages[layer.id] = bmp
                    }
                }
            }
        }
        val sheet = try {
            FrameRenderer.renderContactSheetBitmap(
                project = project,
                timesMs = safeTimes,
                columns = columns,
                cellWidth = safeCellW,
                bitmapLookup = { layer ->
                    if (layer.type == LayerType.VIDEO) memoryCache[layer.id]?.takeIf { !it.isRecycled }
                    else loadedImages[layer.id]
                }
            )
        } finally {
            transient.forEach { if (!it.isRecycled) it.recycle() }
        }
        return try {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "GrainCutFrames").apply { mkdirs() }
            val fileName = "sheet_${project.id.take(6)}_${safeTimes.size}f_${System.currentTimeMillis() % 100000}.png"
            val outFile = FrameRenderer.writeBitmapPng(sheet, File(dir, fileName))
            val result = JSONObject().apply {
                put("ok", true)
                put("projectId", project.id)
                put("timesMs", JSONArray(safeTimes))
                put("frameCount", safeTimes.size)
                put("width", sheet.width)
                put("height", sheet.height)
                put("path", outFile.absolutePath)
                put("sizeBytes", outFile.length())
                put("mimeType", "image/png")
            }
            if (includeBase64) {
                val baos = ByteArrayOutputStream()
                sheet.compress(Bitmap.CompressFormat.PNG, 95, baos)
                result.put("_imageBase64", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                result.put("_imageMimeType", "image/png")
            }
            result
        } finally {
            sheet.recycle()
        }
    }
}
