package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent per-URI [MediaMetadataRetriever] pool for fast real-time editor video preview
 * and timeline scrubbing without reopening media containers on every frame.
 */
object VideoPreviewDecoder {

    private class RetrieverEntry(val retriever: MediaMetadataRetriever, val lock: Any = Any())

    private val pool = ConcurrentHashMap<String, RetrieverEntry>()

    fun decodeFrameAtMs(
        context: Context,
        uriString: String,
        timeMs: Long,
        maxDim: Int = 860,
        exact: Boolean = false
    ): Bitmap? {
        if (uriString.isBlank()) return null
        val entry = pool.getOrPut(uriString) {
            val r = MediaMetadataRetriever()
            runCatching {
                MediaImportHelper.setDataSourceCompat(r, context, Uri.parse(uriString))
            }.onFailure {
                runCatching { r.release() }
                return null
            }
            RetrieverEntry(r)
        }

        return synchronized(entry.lock) {
            val frame = MediaImportHelper.extractScaledVideoFrame(
                retriever = entry.retriever,
                timeMs = timeMs,
                maxDim = maxDim,
                exact = exact
            )
            if (frame == null && timeMs <= 50L) {
                MediaImportHelper.extractScaledVideoFrame(
                    retriever = entry.retriever,
                    timeMs = 120L,
                    maxDim = maxDim,
                    exact = false
                )
            } else {
                frame
            }
        }
    }

    fun releaseUri(uriString: String) {
        pool.remove(uriString)?.let { entry ->
            synchronized(entry.lock) {
                runCatching { entry.retriever.release() }
            }
        }
    }

    fun releaseAll() {
        val entries = pool.values.toList()
        pool.clear()
        entries.forEach { entry ->
            synchronized(entry.lock) {
                runCatching { entry.retriever.release() }
            }
        }
    }
}
