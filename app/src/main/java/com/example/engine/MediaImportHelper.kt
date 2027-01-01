package com.example.engine

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.example.R
import com.example.model.LayerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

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

    private val videoExtensions = setOf("mp4", "mov", "m4v", "mkv", "webm", "3gp", "avi")
    private val audioExtensions = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus")

    suspend fun inspectAndPersistUri(context: Context, uri: Uri): ImportedMediaInfo = withContext(Dispatchers.IO) {
        val resolver: ContentResolver = context.contentResolver
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val displayName = queryDisplayName(resolver, uri) ?: uri.lastPathSegment ?: "Imported Clip"
        val ext = displayName.substringAfterLast('.', "").lowercase()

        var layerType = when {
            mime.startsWith("video/") || ext in videoExtensions -> LayerType.VIDEO
            mime.startsWith("audio/") || ext in audioExtensions -> LayerType.AUDIO
            mime.startsWith("image/") -> LayerType.IMAGE
            else -> probeLayerType(context, uri)
        }

        // Copy transient content:// URIs (e.g. Android Photo Picker) into app-private storage so
        // frame seeking, audio playback, waveforms, captions, and RenderRust export stay reliable.
        val resolvedUriString = copyToPrivateStorageIfContent(context, uri, displayName, mime, ext)
            ?: uri.toString()
        val resolvedUri = Uri.parse(resolvedUriString)

        if (layerType == LayerType.IMAGE && mime == "application/octet-stream") {
            layerType = probeLayerType(context, resolvedUri)
        }

        val durationMs = if (layerType == LayerType.VIDEO || layerType == LayerType.AUDIO) {
            extractDurationMs(context, resolvedUri).coerceAtLeast(100L)
        } else {
            4000L
        }
        ImportedMediaInfo(
            uriString = resolvedUriString,
            displayName = displayName.substringBeforeLast('.').take(26),
            layerType = layerType,
            durationMs = durationMs,
            mimeType = mime
        )
    }

    private fun copyToPrivateStorageIfContent(
        context: Context,
        uri: Uri,
        displayName: String,
        mime: String,
        extHint: String
    ): String? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return uri.toString()
        return runCatching {
            val dir = File(context.filesDir, "imported_media").apply { mkdirs() }
            val safeExt = extHint.ifBlank {
                when {
                    mime.contains("mp4") -> "mp4"
                    mime.contains("quicktime") -> "mov"
                    mime.contains("webm") -> "webm"
                    mime.contains("mpeg") -> "mp3"
                    mime.contains("wav") -> "wav"
                    mime.contains("png") -> "png"
                    mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                    mime.startsWith("video/") -> "mp4"
                    mime.startsWith("audio/") -> "m4a"
                    else -> "bin"
                }
            }
            val safeBase = displayName.substringBeforeLast('.')
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "media" }
                .take(28)
            val hash = Integer.toHexString(uri.toString().hashCode())
            val target = File(dir, "${safeBase}_${hash}.$safeExt")
            if (target.exists() && target.length() > 0L) {
                return@runCatching Uri.fromFile(target).toString()
            }
            val temp = File(dir, "${target.name}.tmp")
            context.contentResolver.openInputStream(uri)?.use { inp ->
                FileOutputStream(temp).use { out ->
                    inp.copyTo(out, bufferSize = 65536)
                }
            } ?: return@runCatching null
            if (temp.length() <= 0L) {
                temp.delete()
                return@runCatching null
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            Uri.fromFile(target).toString()
        }.getOrNull()
    }

    private fun probeLayerType(context: Context, uri: Uri): LayerType {
        val retriever = MediaMetadataRetriever()
        return try {
            setDataSourceCompat(retriever, context, uri)
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            when {
                hasVideo.equals("yes", ignoreCase = true) -> LayerType.VIDEO
                hasAudio.equals("yes", ignoreCase = true) -> LayerType.AUDIO
                else -> LayerType.IMAGE
            }
        } catch (_: Exception) {
            LayerType.IMAGE
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun setDataSourceCompat(retriever: MediaMetadataRetriever, context: Context, uri: Uri) {
        if (uri.scheme == ContentResolver.SCHEME_FILE && !uri.path.isNullOrBlank()) {
            retriever.setDataSource(uri.path)
        } else {
            retriever.setDataSource(context, uri)
        }
    }

    private fun extractDurationMs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            setDataSourceCompat(retriever, context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 4000L
        } catch (_: Exception) {
            4000L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Converts HARDWARE, RGB_565, or RGBA_F16 bitmaps returned by MediaMetadataRetriever into
     * safe software ARGB_8888 bitmaps compatible with Compose Canvas, offscreen filters, and getPixels().
     */
    fun ensureSoftwareArgbBitmap(bmp: Bitmap?): Bitmap? {
        if (bmp == null || bmp.isRecycled) return null
        if (bmp.config == Bitmap.Config.ARGB_8888) return bmp
        return runCatching {
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
            if (copy != null && copy !== bmp) {
                bmp.recycle()
            }
            copy ?: bmp
        }.getOrDefault(bmp)
    }

    fun extractScaledVideoFrame(
        retriever: MediaMetadataRetriever,
        timeMs: Long,
        maxDim: Int = 960,
        exact: Boolean = false
    ): Bitmap? {
        val timeUs = timeMs.coerceAtLeast(0L) * 1000L
        val option = if (exact) {
            MediaMetadataRetriever.OPTION_CLOSEST
        } else {
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        }
        val frame = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, option, maxDim, maxDim)
            } else {
                retriever.getFrameAtTime(timeUs, option)
            }
        }.getOrNull() ?: runCatching {
            val fallbackOpt = if (option == MediaMetadataRetriever.OPTION_CLOSEST) {
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            } else {
                MediaMetadataRetriever.OPTION_CLOSEST
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, fallbackOpt, maxDim, maxDim)
            } else {
                retriever.getFrameAtTime(timeUs, fallbackOpt)
            }
        }.getOrNull()
        return ensureSoftwareArgbBitmap(frame)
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
        val ext = uri.path?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val isVideo = mime.startsWith("video/") || ext in videoExtensions
        if (isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                setDataSourceCompat(retriever, context, uri)
                extractScaledVideoFrame(retriever, 0L, maxSizePx, exact = true)
                    ?: extractScaledVideoFrame(retriever, 120L, maxSizePx, exact = false)
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            val streamOpener: () -> java.io.InputStream? = {
                if (uri.scheme == ContentResolver.SCHEME_FILE && !uri.path.isNullOrBlank()) {
                    File(uri.path!!).takeIf { it.exists() }?.inputStream()
                } else {
                    context.contentResolver.openInputStream(uri)
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            streamOpener()?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                // Unknown MIME fallback: try video retriever before giving up
                val retriever = MediaMetadataRetriever()
                return@runCatching try {
                    setDataSourceCompat(retriever, context, uri)
                    extractScaledVideoFrame(retriever, 0L, maxSizePx, exact = true)
                        ?: extractScaledVideoFrame(retriever, 120L, maxSizePx, exact = false)
                } finally {
                    runCatching { retriever.release() }
                }
            }
            var sample = 1
            while (bounds.outWidth / sample > maxSizePx || bounds.outHeight / sample > maxSizePx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            streamOpener()?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?.let(::ensureSoftwareArgbBitmap)
        }
    }.getOrNull()

    fun loadVideoFrameAtMs(context: Context, uriString: String, timeMs: Long, maxDim: Int = 960): Bitmap? = runCatching {
        val uri = Uri.parse(uriString)
        val retriever = MediaMetadataRetriever()
        try {
            setDataSourceCompat(retriever, context, uri)
            extractScaledVideoFrame(retriever, timeMs, maxDim, exact = true)
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()
}
