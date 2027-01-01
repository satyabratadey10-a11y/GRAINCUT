package com.example.engine

import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import com.example.model.EditorLayer
import com.example.model.LayerType
import com.example.model.VideoProject
import java.io.File
import kotlin.math.abs

/**
 * Synchronized multi-track preview audio engine using Android [MediaPlayer] for both
 * `VIDEO` and `AUDIO` layers during in-app timeline playback.
 */
class PreviewAudioEngine(private val context: Context) {

    private class TrackPlayer(
        val layerId: String,
        val uriString: String,
        val player: MediaPlayer,
        var prepared: Boolean = false,
        var failed: Boolean = false
    )

    private val players = mutableMapOf<String, TrackPlayer>()
    private var playing = false

    fun start(project: VideoProject, playheadMs: Long) {
        playing = true
        sync(project, playheadMs, isPlaying = true, forceSeek = true)
    }

    fun pause() {
        playing = false
        players.values.forEach { tp ->
            if (tp.prepared && !tp.failed) {
                runCatching { if (tp.player.isPlaying) tp.player.pause() }
            }
        }
    }

    fun seek(project: VideoProject, playheadMs: Long) {
        sync(project, playheadMs, isPlaying = playing, forceSeek = true)
    }

    fun sync(project: VideoProject, playheadMs: Long, isPlaying: Boolean, forceSeek: Boolean = false) {
        playing = isPlaying
        val wantedLayers = project.layers.filter {
            (it.type == LayerType.VIDEO || it.type == LayerType.AUDIO) &&
                !it.mediaUri.isNullOrBlank()
        }
        val wantedIds = wantedLayers.mapTo(mutableSetOf()) { it.id }

        // Release stale players for removed/changed layers
        val staleIds = players.keys.filter { it !in wantedIds }
        staleIds.forEach { id ->
            players.remove(id)?.let { tp -> runCatching { tp.player.release() } }
        }

        for (layer in wantedLayers) {
            val uri = layer.mediaUri ?: continue
            val existing = players[layer.id]
            val tp = if (existing == null || existing.uriString != uri) {
                existing?.let { runCatching { it.player.release() } }
                createPlayer(layer, uri)?.also { players[layer.id] = it } ?: continue
            } else {
                existing
            }
            if (tp.failed || !tp.prepared) continue

            val activeAtPlayhead = playheadMs >= layer.startMs && playheadMs < layer.startMs + layer.durationMs
            val audible = isPlaying && activeAtPlayhead && layer.visible && !layer.muted
            val localMs = (playheadMs - layer.startMs).coerceIn(0L, layer.durationMs).toInt()

            runCatching {
                val vol = if (layer.muted || !layer.visible) 0f else 1f
                tp.player.setVolume(vol, vol)
                if (audible) {
                    val cur = tp.player.currentPosition
                    if (forceSeek || abs(cur - localMs) > 220) {
                        val maxDur = tp.player.duration
                        val target = if (maxDur > 0) localMs.coerceIn(0, (maxDur - 1).coerceAtLeast(0)) else localMs
                        tp.player.seekTo(target)
                    }
                    if (!tp.player.isPlaying) {
                        tp.player.start()
                    }
                } else {
                    if (tp.player.isPlaying) tp.player.pause()
                    if (forceSeek && activeAtPlayhead) {
                        val maxDur = tp.player.duration
                        val target = if (maxDur > 0) localMs.coerceIn(0, (maxDur - 1).coerceAtLeast(0)) else localMs
                        tp.player.seekTo(target)
                    }
                }
            }
        }
    }

    private fun createPlayer(layer: EditorLayer, uriString: String): TrackPlayer? {
        return runCatching {
            val player = MediaPlayer()
            val tp = TrackPlayer(layer.id, uriString, player)
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            player.setOnErrorListener { _, _, _ ->
                tp.failed = true
                true
            }
            player.setOnPreparedListener {
                tp.prepared = true
                if (!playing) {
                    runCatching { it.pause() }
                }
            }
            val uri = Uri.parse(uriString)
            if (uri.scheme == ContentResolver.SCHEME_FILE && !uri.path.isNullOrBlank()) {
                val file = File(uri.path!!)
                if (!file.exists()) {
                    player.release()
                    return null
                }
                player.setDataSource(file.absolutePath)
            } else {
                player.setDataSource(context, uri)
            }
            player.prepareAsync()
            tp
        }.getOrNull()
    }

    fun releaseAll() {
        playing = false
        val all = players.values.toList()
        players.clear()
        all.forEach { tp -> runCatching { tp.player.release() } }
    }
}
