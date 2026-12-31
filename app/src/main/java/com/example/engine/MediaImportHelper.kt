package com.example.engine

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.R
import com.example.model.LayerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ImportedMediaInfo(
    val uriString: String,
    val displayName: String,
    val layerType: LayerType,
    val durationMs: Long,
    val mimeType: String
)

object MediaImportHelper {

    val supportedMimeTypes = arrayOf(
        "video/*",
        "audio/*",
        "image/*",
        "application/ogg"
    )

    suspend fun inspectAndPersistUri(context: Context, uri: Uri): ImportedMediaInfo = withContext(Dispatchers.IO) {
        val resolver: ContentResolver = context.contentResolver
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val displayName = queryDisplayName(resolver, uri) ?: uri.lastPathSegment ?: "Imported Clip"
        val layerType = when {
            mime.startsWith("video/") || displayName.endsWith(".mp4", true) || displayName.endsWith(".mov", true) -> LayerType.VIDEO
            mime.startsWith("audio/") || displayName.endsWith(".mp3", true) || displayName.endsWith(".wav", true) -> LayerType.AUDIO
            else -> LayerType.IMAGE
        }
        val durationMs = if (layerType == LayerType.VIDEO || layerType == LayerType.AUDIO) {
            extractDurationMs(context, uri).coerceAtLeast(100L)
        } else {
            4000L
        }
        ImportedMediaInfo(
            uriString = uri.toString(),
            displayName = displayName.substringBeforeLast('.').take(26),
            layerType = layerType,
            durationMs = durationMs,
            mimeType = mime
        )
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun extractDurationMs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 4000L
        } catch (_: Exception) {
            4000L
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun loadBitmapForDrawable(context: Context, resName: String?): Bitmap? {
        if (resName.isNullOrBlank()) return null
        val resId = when (resName) {
            "img_clip_kinetic" -> R.drawable.img_clip_kinetic
            "img_clip_noir" -> R.drawable.img_clip_noir
            "img_studio_hero" -> R.drawable.img_studio_hero
            else -> context.resources.getIdentifier(resName, "drawable", context.packageName)
        }
        if (resId == 0) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeResource(context.resources, resId, opts)
        }.getOrNull()
    }

    fun loadBitmapForUri(context: Context, uriString: String, maxSizePx: Int = 1280): Bitmap? = runCatching {
        val uri = Uri.parse(uriString)
        val mime = context.contentResolver.getType(uri) ?: ""
        if (mime.startsWith("video/")) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxSizePx || bounds.outHeight / sample > maxSizePx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }.getOrNull()

    fun loadVideoFrameAtMs(context: Context, uriString: String, timeMs: Long): Bitmap? = runCatching {
        val uri = Uri.parse(uriString)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(timeMs.coerceAtLeast(0L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()
}
