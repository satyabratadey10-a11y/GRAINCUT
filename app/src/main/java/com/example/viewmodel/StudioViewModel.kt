package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.GrainCutDatabase
import com.example.data.ProjectJsonCodec
import com.example.data.ProjectRepository
import com.example.engine.ColorUtil
import com.example.engine.ExportJobManager
import com.example.engine.FrameRenderer
import com.example.engine.GrainCutMcpService
import com.example.engine.LocalMcpServer
import com.example.engine.McpFrameRenderer
import com.example.engine.McpSchemas
import com.example.engine.MediaImportHelper
import com.example.engine.PreviewAudioEngine
import com.example.engine.VideoExportEngine
import com.example.engine.VideoPreviewDecoder
import com.example.engine.WaveformExtractor
import com.example.engine.WhisperCaptionEngine
import com.example.model.*
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

sealed interface AppScreen {
    data object MainMenu : AppScreen
    data object Editor : AppScreen
}

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = ProjectRepository(GrainCutDatabase.getInstance(application).projectDao())

    val projects: StateFlow<List<VideoProject>> = repo.projects.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _screen = MutableStateFlow<AppScreen>(AppScreen.MainMenu)
    val screen: StateFlow<AppScreen> = _screen.asStateFlow()

    private val _activeProject = MutableStateFlow<VideoProject?>(null)
    val activeProject: StateFlow<VideoProject?> = _activeProject.asStateFlow()

    private val _selectedLayerId = MutableStateFlow<String?>(null)
    val selectedLayerId: StateFlow<String?> = _selectedLayerId.asStateFlow()

    private val _selectedProperty = MutableStateFlow(AnimatableProperty.POSITION_X)
    val selectedProperty: StateFlow<AnimatableProperty> = _selectedProperty.asStateFlow()

    private val _selectedKeyframeId = MutableStateFlow<String?>(null)
    val selectedKeyframeId: StateFlow<String?> = _selectedKeyframeId.asStateFlow()

    private val _selectedNodeId = MutableStateFlow<String?>(null)
    val selectedNodeId: StateFlow<String?> = _selectedNodeId.asStateFlow()

    private val _playheadMs = MutableStateFlow(0L)
    val playheadMs: StateFlow<Long> = _playheadMs.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isLooping = MutableStateFlow(true)
    val isLooping: StateFlow<Boolean> = _isLooping.asStateFlow()

    private val _activeTab = MutableStateFlow(EditorWorkspaceTab.TIMELINE)
    val activeTab: StateFlow<EditorWorkspaceTab> = _activeTab.asStateFlow()

    private val _copiedCurve = MutableStateFlow<BezierCurve?>(null)
    val copiedCurve: StateFlow<BezierCurve?> = _copiedCurve.asStateFlow()

    private val _exportConfig = MutableStateFlow(ExportConfig())
    val exportConfig: StateFlow<ExportConfig> = _exportConfig.asStateFlow()

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    private val _captionSettings = MutableStateFlow(CaptionSettings())
    val captionSettings: StateFlow<CaptionSettings> = _captionSettings.asStateFlow()

    private val _captionBusy = MutableStateFlow(false)
    val captionBusy: StateFlow<Boolean> = _captionBusy.asStateFlow()

    private val _captionStatus = MutableStateFlow<String?>(null)
    val captionStatus: StateFlow<String?> = _captionStatus.asStateFlow()

    private val _mcpState = MutableStateFlow(McpServerState())
    val mcpState: StateFlow<McpServerState> = _mcpState.asStateFlow()

    private val _mcpCursor = MutableStateFlow(McpAgentCursorState())
    val mcpCursor: StateFlow<McpAgentCursorState> = _mcpCursor.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _bitmapCache = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val bitmapCache: StateFlow<Map<String, Bitmap>> = _bitmapCache.asStateFlow()

    private val _waveformCache = MutableStateFlow<Map<String, FloatArray>>(emptyMap())
    val waveformCache: StateFlow<Map<String, FloatArray>> = _waveformCache.asStateFlow()

    private val undoStack = ArrayDeque<VideoProject>()
    private val redoStack = ArrayDeque<VideoProject>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var playbackJob: Job? = null
    private var videoDecodeJob: Job? = null
    private var saveJob: Job? = null
    private var cursorHideJob: Job? = null
    private var lastVideoDecodeTimeMs: Long = -1L
    private var lastAudioSyncWallMs: Long = 0L

    private val previewAudio = PreviewAudioEngine(application)

    // Background scope independent of UI Activity pause/backgrounding so MCP & exports survive screen-off
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val mcpServer = LocalMcpServer(
        scope = serviceScope,
        onToolCall = ::executeMcpToolCall,
        onReadResource = ::readMcpResource,
        onLog = { entry ->
            _mcpState.update { state ->
                state.copy(
                    totalRequests = if (entry.method !in listOf("SERVER", "ERROR")) state.totalRequests + 1 else state.totalRequests,
                    logs = (listOf(entry) + state.logs).take(60)
                )
            }
        },
        onConnectionDelta = { delta ->
            _mcpState.update { it.copy(activeConnections = (it.activeConnections + delta).coerceAtLeast(0)) }
        },
        onError = { err ->
            _mcpState.update { it.copy(lastError = err, running = if (err != null) false else it.running) }
        },
        onBoundAddresses = { addrs ->
            _mcpState.update { it.copy(boundAddresses = addrs) }
        }
    )

    init {
        ExportJobManager.ensureLoaded(application)
    }

    private fun pulseMcpCursor(
        normX: Float,
        normY: Float,
        label: String,
        detail: String = ""
    ) {
        cursorHideJob?.cancel()
        _mcpCursor.update { cur ->
            cur.copy(
                visible = true,
                targetNormX = normX.coerceIn(0.08f, 0.92f),
                targetNormY = normY.coerceIn(0.08f, 0.90f),
                label = label,
                detail = detail,
                isClicking = true,
                pulseSeq = cur.pulseSeq + 1
            )
        }
        cursorHideJob = viewModelScope.launch {
            delay(180L)
            _mcpCursor.update { it.copy(isClicking = false) }
            delay(3600L)
            _mcpCursor.update { it.copy(visible = false) }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    private fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    fun openProject(project: VideoProject) {
        stopPlayback()
        previewAudio.releaseAll()
        VideoPreviewDecoder.releaseAll()
        _bitmapCache.value = emptyMap()
        undoStack.clear()
        redoStack.clear()
        updateHistoryFlags()
        _activeProject.value = project
        _selectedLayerId.value = project.layers.maxByOrNull { it.zIndex }?.id
        _selectedProperty.value = pickDefaultProperty(project.layers.maxByOrNull { it.zIndex })
        _selectedKeyframeId.value = null
        _selectedNodeId.value = project.nodes.firstOrNull()?.id
        _playheadMs.value = 0L
        _activeTab.value = EditorWorkspaceTab.TIMELINE
        _screen.value = AppScreen.Editor
        warmBitmapsFor(project)
        scheduleVideoFrameRefresh(0L, exact = true)
    }

    fun closeEditor() {
        stopPlayback()
        previewAudio.releaseAll()
        VideoPreviewDecoder.releaseAll()
        _activeProject.value?.let { proj ->
            viewModelScope.launch { repo.save(proj) }
        }
        _screen.value = AppScreen.MainMenu
    }

    fun createNewProject(title: String, aspect: AspectRatioPreset, fps: Int) {
        val id = UUID.randomUUID().toString()
        val inNode = EffectNode("n_in_${id.take(4)}", NodeType.MEDIA_INPUT, "Source Feed", 80f, 92f, 1f)
        val outNode = EffectNode("n_out_${id.take(4)}", NodeType.OUTPUT, "Master Out", 360f, 92f, 1f)

        // Open-ended initial span; grows dynamically to fit any imported media, layer, or keyframe duration.
        val initialSpanMs = 6000L

        val project = VideoProject(
            id = id,
            title = title.trim().ifBlank { "Untitled Cut" },
            aspectRatio = aspect,
            fps = fps.coerceIn(24, 60),
            durationMs = initialSpanMs,
            thumbnailResName = if (projects.value.size % 2 == 0) "img_clip_kinetic" else "img_clip_noir",
            backgroundGradient = GradientConfig(
                mode = GradientMode.SOLID,
                stops = listOf(
                    GradientStop(0f, 0xFF000000),
                    GradientStop(1f, 0xFF000000)
                )
            ),
            colorGrade = ColorGrade(),
            layers = emptyList(),
            nodes = listOf(inNode, outNode),
            nodeConnections = listOf(
                NodeConnection(fromNodeId = inNode.id, toNodeId = outNode.id)
            )
        )
        viewModelScope.launch { repo.save(project) }
        openProject(project)
    }

    fun duplicateProject(project: VideoProject) {
        val copy = project.copy(
            id = UUID.randomUUID().toString(),
            title = "${project.title} Copy",
            updatedAtMs = System.currentTimeMillis()
        )
        viewModelScope.launch { repo.save(copy) }
        showToast("Duplicated composition")
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch { repo.delete(projectId) }
        showToast("Deleted project")
    }

    fun renameActiveProject(newTitle: String) {
        mutateProject(recordHistory = false) { it.copy(title = newTitle.trim().ifBlank { it.title }) }
    }

    fun setActiveTab(tab: EditorWorkspaceTab) {
        _activeTab.value = tab
    }

    fun selectLayer(layerId: String) {
        _selectedLayerId.value = layerId
        _selectedKeyframeId.value = null
        val layer = _activeProject.value?.layers?.find { it.id == layerId }
        if (layer != null && layer.keyframes.none { it.property == _selectedProperty.value }) {
            _selectedProperty.value = pickDefaultProperty(layer)
        }
    }

    private fun pickDefaultProperty(layer: EditorLayer?): AnimatableProperty {
        if (layer == null) return AnimatableProperty.POSITION_X
        return layer.keyframes.firstOrNull()?.property ?: AnimatableProperty.POSITION_X
    }

    fun selectProperty(property: AnimatableProperty) {
        _selectedProperty.value = property
        _selectedKeyframeId.value = null
    }

    fun selectKeyframe(keyframeId: String?) {
        _selectedKeyframeId.value = keyframeId
    }

    fun selectNode(nodeId: String?) {
        _selectedNodeId.value = nodeId
    }

    // ---- Undo / Redo + Auto-Save ----

    private fun mutateProject(recordHistory: Boolean = true, immediateSave: Boolean = false, transform: (VideoProject) -> VideoProject) {
        val current = _activeProject.value ?: return
        val transformed = transform(current)
        if (transformed == current) return
        val next = transformed.copy(version = current.version + 1L, updatedAtMs = System.currentTimeMillis())
        if (recordHistory) {
            undoStack.addLast(current)
            if (undoStack.size > 40) undoStack.removeFirst()
            redoStack.clear()
            updateHistoryFlags()
        }
        _activeProject.value = next
        if (immediateSave) {
            saveJob?.cancel()
            serviceScope.launch { repo.save(next) }
        } else {
            scheduleSave(next)
        }
    }

    private suspend fun persistProjectNow() {
        _activeProject.value?.let { repo.save(it) }
    }

    private fun scheduleSave(project: VideoProject) {
        saveJob?.cancel()
        saveJob = serviceScope.launch {
            delay(250L)
            repo.save(project)
        }
    }

    private fun updateHistoryFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        _activeProject.value?.let { redoStack.addLast(it) }
        _activeProject.value = prev
        updateHistoryFlags()
        scheduleSave(prev)
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        _activeProject.value?.let { undoStack.addLast(it) }
        _activeProject.value = next
        updateHistoryFlags()
        scheduleSave(next)
    }

    // ---- 60fps Playback & Timeline Scrubbing ----

    fun seekTo(timeMs: Long) {
        val safeMs = timeMs.coerceAtLeast(0L)
        _playheadMs.value = safeMs
        // Auto-expand timeline whenever seeking beyond the current end (no duration cap).
        val proj = _activeProject.value
        if (proj != null && safeMs > proj.durationMs) {
            mutateProject(recordHistory = false) { p -> p.copy(durationMs = safeMs) }
        }
        if (proj != null) {
            previewAudio.seek(proj, safeMs)
            scheduleVideoFrameRefresh(safeMs, exact = true)
        }
    }

    fun toggleLoop() {
        _isLooping.update { !it }
    }

    fun togglePlayPause() {
        if (_isPlaying.value) stopPlayback() else startPlayback()
    }

    private fun startPlayback() {
        val project = _activeProject.value ?: return
        if (_playheadMs.value >= project.durationMs - 20L) {
            _playheadMs.value = 0L
        }
        _isPlaying.value = true
        lastAudioSyncWallMs = System.currentTimeMillis()
        lastVideoDecodeTimeMs = -1L
        previewAudio.start(project, _playheadMs.value)
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch {
            var lastNs = System.nanoTime()
            while (_isPlaying.value) {
                delay(16L) // ~60fps frame step
                val nowNs = System.nanoTime()
                val dtMs = ((nowNs - lastNs) / 1_000_000L).coerceIn(1L, 64L)
                lastNs = nowNs
                val activeProj = _activeProject.value ?: continue
                val dur = activeProj.durationMs
                val next = _playheadMs.value + dtMs
                var looped = false
                if (next >= dur) {
                    if (_isLooping.value) {
                        _playheadMs.value = 0L
                        looped = true
                    } else {
                        _playheadMs.value = dur
                        _isPlaying.value = false
                        previewAudio.pause()
                    }
                } else {
                    _playheadMs.value = next
                }

                if (_isPlaying.value) {
                    val nowWall = System.currentTimeMillis()
                    if (looped || nowWall - lastAudioSyncWallMs >= 160L) {
                        lastAudioSyncWallMs = nowWall
                        previewAudio.sync(activeProj, _playheadMs.value, isPlaying = true, forceSeek = looped)
                    }
                    scheduleVideoFrameRefresh(_playheadMs.value, exact = false)
                }
            }
        }
    }

    private fun stopPlayback() {
        _isPlaying.value = false
        previewAudio.pause()
        playbackJob?.cancel()
        playbackJob = null
        videoDecodeJob?.cancel()
        videoDecodeJob = null
        if (_activeProject.value != null) {
            scheduleVideoFrameRefresh(_playheadMs.value, exact = true)
        }
    }

    private fun scheduleVideoFrameRefresh(timeMs: Long, exact: Boolean) {
        val project = _activeProject.value ?: return
        val activeVideos = project.layers.filter {
            it.type == LayerType.VIDEO &&
                !it.mediaUri.isNullOrBlank() &&
                KeyframeEngine.isLayerActiveAt(it, timeMs)
        }
        if (activeVideos.isEmpty()) return

        if (exact) {
            videoDecodeJob?.cancel()
        } else {
            // Skip overlapping playback decodes so preview stays smooth at 60fps
            if (videoDecodeJob?.isActive == true) return
            if (lastVideoDecodeTimeMs >= 0L && kotlin.math.abs(timeMs - lastVideoDecodeTimeMs) < 34L) return
        }
        lastVideoDecodeTimeMs = timeMs

        val appCtx = getApplication<Application>()
        videoDecodeJob = viewModelScope.launch(Dispatchers.IO) {
            val updates = mutableMapOf<String, Bitmap>()
            for (layer in activeVideos) {
                val uri = layer.mediaUri ?: continue
                val localMs = (timeMs - layer.startMs).coerceIn(0L, layer.durationMs)
                val bmp = VideoPreviewDecoder.decodeFrameAtMs(
                    context = appCtx,
                    uriString = uri,
                    timeMs = localMs,
                    maxDim = 860,
                    exact = exact
                )
                if (bmp != null) {
                    updates[layer.id] = bmp
                }
            }
            if (updates.isNotEmpty()) {
                // Swap references immutably without manually recycling frames Compose may still draw.
                _bitmapCache.update { cur -> cur + updates }
            }
        }
    }

    // ---- Layer CRUD & Live Gesture Transform ----

    fun addShapeLayer(shapeType: ShapeType, name: String? = null) {
        val project = _activeProject.value ?: return
        val maxZ = (project.layers.maxOfOrNull { it.zIndex } ?: -1) + 1
        val newLayer = EditorLayer(
            name = name ?: "${shapeType.label} ${project.layers.size + 1}",
            type = LayerType.SHAPE,
            startMs = 0L,
            durationMs = project.durationMs,
            zIndex = maxZ,
            shape = ShapeProperties(
                shapeType = shapeType,
                widthRatio = 0.34f,
                heightRatio = 0.34f,
                cornerRadius = 0.2f,
                sides = if (shapeType == ShapeType.POLYGON) 6 else 5
            ),
            gradient = GradientConfig(
                mode = GradientMode.LINEAR,
                angleDeg = 38f,
                stops = listOf(GradientStop(0f, 0xFFECEBE6), GradientStop(1f, 0xFF343439))
            ),
            keyframes = listOf(
                Keyframe(property = AnimatableProperty.SCALE, timeMs = 0L, value = 0.65f, easing = EasingType.BEZIER, curve = BezierCurve(0.34f, 1.48f, 0.64f, 1f)),
                Keyframe(property = AnimatableProperty.SCALE, timeMs = 700L.coerceAtMost(project.durationMs), value = 1.0f, easing = EasingType.BEZIER, curve = BezierCurve(0.22f, 1f, 0.36f, 1f))
            )
        )
        mutateProject { p -> p.copy(layers = p.layers + newLayer) }
        _selectedLayerId.value = newLayer.id
        _selectedProperty.value = AnimatableProperty.SCALE
        showToast("Added ${shapeType.label} layer")
    }

    fun addTextLayer(text: String = "MOTION") {
        val project = _activeProject.value ?: return
        val maxZ = (project.layers.maxOfOrNull { it.zIndex } ?: -1) + 1
        val layer = EditorLayer(
            name = text.take(16),
            type = LayerType.TEXT,
            startMs = 0L,
            durationMs = project.durationMs,
            zIndex = maxZ,
            textContent = text
        )
        mutateProject { p -> p.copy(layers = p.layers + layer) }
        _selectedLayerId.value = layer.id
        showToast("Added text plate")
    }

    fun importMediaUri(uri: Uri) {
        viewModelScope.launch {
            val info = MediaImportHelper.inspectAndPersistUri(getApplication(), uri)
            val project = _activeProject.value ?: return@launch
            val maxZ = (project.layers.maxOfOrNull { it.zIndex } ?: -1) + 1
            val startMs = _playheadMs.value.coerceAtLeast(0L)
            val clipDurationMs = info.durationMs.coerceAtLeast(100L)
            val layer = EditorLayer(
                name = info.displayName,
                type = info.layerType,
                startMs = startMs,
                durationMs = clipDurationMs,
                zIndex = maxZ,
                mediaUri = info.uriString,
                scale = 1f,
                opacity = 1f
            )
            val requiredEnd = startMs + clipDurationMs
            mutateProject { p ->
                p.copy(
                    durationMs = maxOf(p.durationMs, requiredEnd),
                    layers = p.layers + layer
                )
            }
            _selectedLayerId.value = layer.id
            warmBitmapsFor(layer)
            if (layer.type == LayerType.VIDEO) {
                scheduleVideoFrameRefresh(startMs, exact = true)
            }
            if (_isPlaying.value) {
                _activeProject.value?.let { previewAudio.sync(it, _playheadMs.value, isPlaying = true, forceSeek = false) }
            }
            showToast("Imported ${info.layerType.label}: ${info.displayName}")
        }
    }

    private fun warmBitmapsFor(project: VideoProject) {
        project.layers.forEach(::warmBitmapsFor)
    }

    private fun warmBitmapsFor(layer: EditorLayer) {
        if ((layer.type == LayerType.AUDIO || layer.type == LayerType.VIDEO) && !layer.mediaUri.isNullOrBlank()) {
            warmWaveformFor(layer.mediaUri)
        }
        if (layer.type == LayerType.SHAPE || layer.type == LayerType.TEXT || layer.type == LayerType.AUDIO) return
        val existing = _bitmapCache.value[layer.id]
        if (existing != null && !existing.isRecycled) return
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = when {
                layer.type == LayerType.VIDEO && layer.mediaUri != null -> {
                    val localMs = (_playheadMs.value - layer.startMs).coerceIn(0L, layer.durationMs)
                    VideoPreviewDecoder.decodeFrameAtMs(getApplication(), layer.mediaUri, localMs, maxDim = 860, exact = true)
                }
                layer.mediaUri != null -> MediaImportHelper.loadBitmapForUri(getApplication(), layer.mediaUri)
                layer.drawableResName != null -> MediaImportHelper.loadBitmapForDrawable(getApplication(), layer.drawableResName)
                else -> null
            }
            if (bmp != null) {
                _bitmapCache.update { it + (layer.id to bmp) }
            }
        }
    }

    private fun warmWaveformFor(mediaUri: String) {
        if (_waveformCache.value.containsKey(mediaUri)) return
        WaveformExtractor.getCached(mediaUri)?.let { cached ->
            _waveformCache.update { it + (mediaUri to cached) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val peaks = WaveformExtractor.extractNormalizedPeaks(getApplication(), mediaUri)
            if (peaks != null) {
                _waveformCache.update { it + (mediaUri to peaks) }
            }
        }
    }

    fun updateLayer(layerId: String, recordHistory: Boolean = true, block: (EditorLayer) -> EditorLayer) {
        mutateProject(recordHistory) { p ->
            p.copy(layers = p.layers.map { if (it.id == layerId) block(it) else it })
        }
    }

    fun applyTouchTransform(layerId: String, dxNorm: Float, dyNorm: Float, scaleFactor: Float, rotateDeltaDeg: Float) {
        val layer = _activeProject.value?.layers?.find { it.id == layerId } ?: return
        if (layer.locked) return
        val localTime = (_playheadMs.value - layer.startMs).coerceIn(0L, layer.durationMs)
        val eval = KeyframeEngine.evaluateLayerAt(layer, _playheadMs.value)
        val newX = (eval.positionX + dxNorm).coerceIn(-1.2f, 1.2f)
        val newY = (eval.positionY + dyNorm).coerceIn(-1.2f, 1.2f)
        val newScale = (eval.scale * scaleFactor).coerceIn(0.1f, 3.5f)
        val newRot = (eval.rotationDeg + rotateDeltaDeg) % 360f

        updateLayer(layerId, recordHistory = false) { l ->
            var updated = l.copy(positionX = newX, positionY = newY, scale = newScale, rotationDeg = newRot)
            // If property already has keyframes, auto-key at current playhead (real Alight Motion behavior!)
            if (updated.keyframes.any { it.property == AnimatableProperty.POSITION_X } && dxNorm != 0f) {
                updated = upsertKeyframeOnLayer(updated, AnimatableProperty.POSITION_X, localTime, newX)
            }
            if (updated.keyframes.any { it.property == AnimatableProperty.POSITION_Y } && dyNorm != 0f) {
                updated = upsertKeyframeOnLayer(updated, AnimatableProperty.POSITION_Y, localTime, newY)
            }
            if (updated.keyframes.any { it.property == AnimatableProperty.SCALE } && scaleFactor != 1f) {
                updated = upsertKeyframeOnLayer(updated, AnimatableProperty.SCALE, localTime, newScale)
            }
            if (updated.keyframes.any { it.property == AnimatableProperty.ROTATION } && rotateDeltaDeg != 0f) {
                updated = upsertKeyframeOnLayer(updated, AnimatableProperty.ROTATION, localTime, newRot)
            }
            updated
        }
    }

    fun duplicateSelectedLayer() {
        val id = _selectedLayerId.value ?: return
        val project = _activeProject.value ?: return
        val target = project.layers.find { it.id == id } ?: return
        val maxZ = (project.layers.maxOfOrNull { it.zIndex } ?: 0) + 1
        val clone = target.copy(
            id = UUID.randomUUID().toString(),
            name = "${target.name} +",
            zIndex = maxZ,
            positionX = (target.positionX + 0.08f).coerceIn(-1f, 1f),
            keyframes = target.keyframes.map { it.copy(id = UUID.randomUUID().toString()) }
        )
        mutateProject { p -> p.copy(layers = p.layers + clone) }
        _selectedLayerId.value = clone.id
        warmBitmapsFor(clone)
        showToast("Duplicated layer")
    }

    fun splitSelectedLayerAtPlayhead() {
        val id = _selectedLayerId.value ?: return
        val project = _activeProject.value ?: return
        val target = project.layers.find { it.id == id } ?: return
        val t = _playheadMs.value
        val splitPoint = t - target.startMs
        if (splitPoint <= 180L || splitPoint >= target.durationMs - 180L) {
            showToast("Move playhead inside clip to split")
            return
        }
        val firstPart = target.copy(
            durationMs = splitPoint,
            keyframes = target.keyframes.filter { it.timeMs <= splitPoint }
        )
        val secondPart = target.copy(
            id = UUID.randomUUID().toString(),
            name = "${target.name} B",
            startMs = t,
            durationMs = target.durationMs - splitPoint,
            keyframes = target.keyframes.filter { it.timeMs >= splitPoint }.map {
                it.copy(id = UUID.randomUUID().toString(), timeMs = it.timeMs - splitPoint)
            }
        )
        mutateProject { p ->
            p.copy(layers = p.layers.flatMap { if (it.id == id) listOf(firstPart, secondPart) else listOf(it) })
        }
        _selectedLayerId.value = secondPart.id
        warmBitmapsFor(secondPart)
        showToast("Split clip at ${KeyframeEngine.formatTimecode(t, project.fps)}")
    }

    fun deleteSelectedLayer() {
        val id = _selectedLayerId.value ?: return
        mutateProject { p -> p.copy(layers = p.layers.filterNot { it.id == id }) }
        _selectedLayerId.value = _activeProject.value?.layers?.maxByOrNull { it.zIndex }?.id
        _selectedKeyframeId.value = null
        showToast("Removed layer")
    }

    fun toggleLayerVisibility(layerId: String) {
        updateLayer(layerId) { it.copy(visible = !it.visible) }
    }

    fun toggleLayerLock(layerId: String) {
        updateLayer(layerId) { it.copy(locked = !it.locked) }
    }

    fun nudgeLayerTiming(layerId: String, deltaStartMs: Long, deltaDurationMs: Long = 0L) {
        mutateProject(recordHistory = false) { p ->
            val updatedLayers = p.layers.map { l ->
                if (l.id != layerId) l
                else {
                    val newStart = (l.startMs + deltaStartMs).coerceAtLeast(0L)
                    val newDur = (l.durationMs + deltaDurationMs).coerceAtLeast(100L)
                    l.copy(startMs = newStart, durationMs = newDur)
                }
            }
            val maxEnd = updatedLayers.maxOfOrNull { it.startMs + it.durationMs } ?: p.durationMs
            p.copy(durationMs = maxOf(p.durationMs, maxEnd), layers = updatedLayers)
        }
    }

    // ---- Real Keyframe CRUD & Speed Graph ----

    private fun upsertKeyframeOnLayer(
        layer: EditorLayer,
        property: AnimatableProperty,
        localTimeMs: Long,
        value: Float,
        easing: EasingType = EasingType.BEZIER
    ): EditorLayer {
        val safeTime = localTimeMs.coerceAtLeast(0L)
        val expandedDuration = maxOf(layer.durationMs, safeTime)
        val snapIdx = layer.keyframes.indexOfFirst {
            it.property == property && kotlin.math.abs(it.timeMs - safeTime) <= 55L
        }
        val updatedKeys = if (snapIdx >= 0) {
            layer.keyframes.toMutableList().apply {
                this[snapIdx] = this[snapIdx].copy(value = value, timeMs = safeTime)
            }
        } else {
            val newKey = Keyframe(
                property = property,
                timeMs = safeTime,
                value = value,
                easing = easing,
                curve = BezierCurve(0.22f, 1f, 0.36f, 1f)
            )
            layer.keyframes + newKey
        }
        return layer.copy(durationMs = expandedDuration, keyframes = updatedKeys.sortedBy { it.timeMs })
    }

    fun addOrToggleKeyframeAtPlayhead() {
        val layerId = _selectedLayerId.value ?: return
        val layer = _activeProject.value?.layers?.find { it.id == layerId } ?: return
        val prop = _selectedProperty.value
        val localTime = (_playheadMs.value - layer.startMs).coerceIn(0L, layer.durationMs)

        val existing = layer.keyframes.firstOrNull {
            it.property == prop && kotlin.math.abs(it.timeMs - localTime) <= 55L
        }
        if (existing != null) {
            updateLayer(layerId) { l -> l.copy(keyframes = l.keyframes.filterNot { it.id == existing.id }) }
            if (_selectedKeyframeId.value == existing.id) _selectedKeyframeId.value = null
            showToast("Removed ${prop.shortLabel} keyframe")
        } else {
            val eval = KeyframeEngine.evaluateLayerAt(layer, _playheadMs.value)
            val currentValue = when (prop) {
                AnimatableProperty.POSITION_X -> eval.positionX
                AnimatableProperty.POSITION_Y -> eval.positionY
                AnimatableProperty.SCALE -> eval.scale
                AnimatableProperty.ROTATION -> eval.rotationDeg
                AnimatableProperty.OPACITY -> eval.opacity
                AnimatableProperty.CORNER_RADIUS -> eval.cornerRadius
                AnimatableProperty.GRADIENT_ANGLE -> eval.gradientAngleDeg
                AnimatableProperty.EXPOSURE -> eval.exposureOffset
            }
            val newKey = Keyframe(
                property = prop,
                timeMs = localTime,
                value = currentValue,
                easing = EasingType.BEZIER,
                curve = _copiedCurve.value ?: BezierCurve(0.22f, 1f, 0.36f, 1f)
            )
            updateLayer(layerId) { l -> l.copy(keyframes = (l.keyframes + newKey).sortedBy { it.timeMs }) }
            _selectedKeyframeId.value = newKey.id
            showToast("Added ${prop.shortLabel} keyframe @ ${KeyframeEngine.formatTimecode(_playheadMs.value)}")
        }
    }

    fun updateKeyframeValueAtPlayhead(property: AnimatableProperty, newValue: Float) {
        val layerId = _selectedLayerId.value ?: return
        val layer = _activeProject.value?.layers?.find { it.id == layerId } ?: return
        val localTime = (_playheadMs.value - layer.startMs).coerceIn(0L, layer.durationMs)
        updateLayer(layerId, recordHistory = false) { l ->
            val withBase = when (property) {
                AnimatableProperty.POSITION_X -> l.copy(positionX = newValue)
                AnimatableProperty.POSITION_Y -> l.copy(positionY = newValue)
                AnimatableProperty.SCALE -> l.copy(scale = newValue)
                AnimatableProperty.ROTATION -> l.copy(rotationDeg = newValue)
                AnimatableProperty.OPACITY -> l.copy(opacity = newValue)
                AnimatableProperty.CORNER_RADIUS -> l.copy(shape = l.shape.copy(cornerRadius = newValue))
                AnimatableProperty.GRADIENT_ANGLE -> l.copy(gradient = l.gradient.copy(angleDeg = newValue))
                AnimatableProperty.EXPOSURE -> l
            }
            if (withBase.keyframes.any { it.property == property } || property == AnimatableProperty.EXPOSURE) {
                upsertKeyframeOnLayer(withBase, property, localTime, newValue)
            } else {
                withBase
            }
        }
    }

    fun moveKeyframe(layerId: String, keyframeId: String, newTimeMs: Long) {
        val safeTime = newTimeMs.coerceAtLeast(0L)
        mutateProject(recordHistory = false) { p ->
            val updatedLayers = p.layers.map { l ->
                if (l.id != layerId) l
                else l.copy(
                    durationMs = maxOf(l.durationMs, safeTime),
                    keyframes = l.keyframes.map { if (it.id == keyframeId) it.copy(timeMs = safeTime) else it }
                        .sortedBy { it.timeMs }
                )
            }
            val maxEnd = updatedLayers.maxOfOrNull { it.startMs + it.durationMs } ?: p.durationMs
            p.copy(durationMs = maxOf(p.durationMs, maxEnd), layers = updatedLayers)
        }
    }

    fun deleteKeyframe(layerId: String, keyframeId: String) {
        updateLayer(layerId) { l -> l.copy(keyframes = l.keyframes.filterNot { it.id == keyframeId }) }
        if (_selectedKeyframeId.value == keyframeId) _selectedKeyframeId.value = null
    }

    fun jumpToAdjacentKeyframe(direction: Int) {
        val layer = _activeProject.value?.layers?.find { it.id == _selectedLayerId.value } ?: return
        val prop = _selectedProperty.value
        val localTime = _playheadMs.value - layer.startMs
        val keys = layer.keyframes.filter { it.property == prop }.sortedBy { it.timeMs }
        if (keys.isEmpty()) return
        val target = if (direction < 0) {
            keys.lastOrNull { it.timeMs < localTime - 40L } ?: keys.first()
        } else {
            keys.firstOrNull { it.timeMs > localTime + 40L } ?: keys.last()
        }
        _playheadMs.value = (layer.startMs + target.timeMs).coerceIn(0L, _activeProject.value?.durationMs ?: 5000L)
        _selectedKeyframeId.value = target.id
    }

    fun updateKeyframeEasing(layerId: String, keyframeId: String, easing: EasingType, curve: BezierCurve? = null) {
        updateLayer(layerId, recordHistory = false) { l ->
            l.copy(
                keyframes = l.keyframes.map { kf ->
                    if (kf.id == keyframeId) kf.copy(easing = easing, curve = curve ?: kf.curve) else kf
                }
            )
        }
    }

    fun copyCurve(curve: BezierCurve) {
        _copiedCurve.value = curve
        showToast("Curve copied")
    }

    // ---- Color Grading & Gradient ----

    fun updateColorGrade(transform: (ColorGrade) -> ColorGrade) {
        mutateProject(recordHistory = false) { p -> p.copy(colorGrade = transform(p.colorGrade)) }
    }

    fun updateSelectedLayerGradient(transform: (GradientConfig) -> GradientConfig) {
        val id = _selectedLayerId.value
        if (id == null) {
            mutateProject(recordHistory = false) { p -> p.copy(backgroundGradient = transform(p.backgroundGradient)) }
        } else {
            updateLayer(id, recordHistory = false) { it.copy(gradient = transform(it.gradient)) }
        }
    }

    fun updateSelectedLayerShape(transform: (ShapeProperties) -> ShapeProperties) {
        val id = _selectedLayerId.value ?: return
        updateLayer(id, recordHistory = false) { it.copy(shape = transform(it.shape)) }
    }

    // ---- 25 AE & Sapphire Effects Stack (Master & Per-Layer) ----

    private fun addEffectInternal(
        targetLayerId: String?,
        type: EffectType,
        intensity: Float = type.defaultIntensity,
        paramA: Float = type.defaultParamA,
        paramB: Float = type.defaultParamB
    ): AppliedEffect? {
        if (_activeProject.value == null) return null
        val effect = AppliedEffect(
            type = type,
            enabled = true,
            intensity = intensity.coerceIn(0f, 1f),
            paramA = paramA.coerceIn(0f, 1f),
            paramB = paramB.coerceIn(0f, 1f)
        )
        if (targetLayerId.isNullOrBlank()) {
            mutateProject { p -> p.copy(effects = p.effects + effect) }
        } else {
            val exists = _activeProject.value?.layers?.any { it.id == targetLayerId } == true
            if (!exists) return null
            updateLayer(targetLayerId) { l -> l.copy(effects = l.effects + effect) }
        }
        return effect
    }

    fun addEffect(targetLayerId: String?, type: EffectType) {
        val added = addEffectInternal(targetLayerId, type) ?: return
        val scopeLabel = if (targetLayerId.isNullOrBlank()) "Master" else "layer"
        showToast("Added ${added.type.label} to $scopeLabel")
    }

    fun updateEffect(
        targetLayerId: String?,
        effectId: String,
        transform: (AppliedEffect) -> AppliedEffect
    ) {
        if (targetLayerId.isNullOrBlank()) {
            mutateProject(recordHistory = false) { p ->
                p.copy(effects = p.effects.map { if (it.id == effectId) transform(it) else it })
            }
        } else {
            updateLayer(targetLayerId, recordHistory = false) { l ->
                l.copy(effects = l.effects.map { if (it.id == effectId) transform(it) else it })
            }
        }
    }

    fun removeEffect(targetLayerId: String?, effectId: String) {
        if (targetLayerId.isNullOrBlank()) {
            mutateProject { p -> p.copy(effects = p.effects.filterNot { it.id == effectId }) }
        } else {
            updateLayer(targetLayerId) { l -> l.copy(effects = l.effects.filterNot { it.id == effectId }) }
        }
        showToast("Removed effect")
    }

    fun clearEffects(targetLayerId: String?) {
        if (targetLayerId.isNullOrBlank()) {
            mutateProject { p -> p.copy(effects = emptyList()) }
        } else {
            updateLayer(targetLayerId) { l -> l.copy(effects = emptyList()) }
        }
        showToast("Cleared effects")
    }

    // ---- Auto Captions (whisper.cpp HTTP / SRT / VAD Align / Live Mic) ----

    fun updateCaptionSettings(transform: (CaptionSettings) -> CaptionSettings) {
        _captionSettings.update(transform)
    }

    private fun commitCaptionSegments(
        segments: List<CaptionSegment>,
        settings: CaptionSettings = _captionSettings.value,
        sourceLabel: String
    ): List<EditorLayer> {
        val project = _activeProject.value ?: return emptyList()
        if (segments.isEmpty()) return emptyList()
        val baseZ = (project.layers.maxOfOrNull { it.zIndex } ?: 0) + 1
        val newLayers = segments.mapIndexed { idx, seg ->
            WhisperCaptionEngine.buildCaptionLayer(seg, settings, baseZ + idx)
        }
        val maxEnd = newLayers.maxOfOrNull { it.startMs + it.durationMs } ?: project.durationMs
        mutateProject { p ->
            p.copy(
                durationMs = maxOf(p.durationMs, maxEnd),
                layers = p.layers + newLayers
            )
        }
        newLayers.firstOrNull()?.let {
            _selectedLayerId.value = it.id
            seekTo(it.startMs)
        }
        _captionStatus.value = "Created ${newLayers.size} editable Text layers ($sourceLabel)"
        showToast("Added ${newLayers.size} caption layers")
        return newLayers
    }

    fun generateCaptionsFromWhisper() {
        val layerId = _selectedLayerId.value ?: run {
            _captionStatus.value = "Select a Video or Audio layer first"
            return
        }
        val layer = _activeProject.value?.layers?.find { it.id == layerId } ?: return
        val mediaUri = layer.mediaUri ?: run {
            _captionStatus.value = "Selected layer has no audio/video media URI"
            return
        }
        val cfg = _captionSettings.value
        _captionBusy.value = true
        _captionStatus.value = "Extracting 16kHz PCM audio from ${layer.name}..."
        viewModelScope.launch {
            try {
                val wav = WhisperCaptionEngine.extractWav16kMono(getApplication(), mediaUri, layer.durationMs)
                if (wav == null) {
                    _captionStatus.value = "No decodable audio track found in ${layer.name}"
                    return@launch
                }
                _captionStatus.value = "Posting WAV (${wav.size / 1024} KB) to whisper.cpp server..."
                val result = WhisperCaptionEngine.transcribeWithWhisperServer(
                    serverUrl = cfg.whisperServerUrl,
                    wavBytes = wav,
                    language = cfg.language,
                    layerStartMs = layer.startMs,
                    wordsPerCaption = cfg.wordsPerCaption
                )
                result.onSuccess { segs ->
                    commitCaptionSegments(segs, cfg, "whisper.cpp")
                }.onFailure { err ->
                    _captionStatus.value = "whisper.cpp error: ${err.localizedMessage ?: "server unreachable"}"
                }
            } finally {
                _captionBusy.value = false
            }
        }
    }

    fun importCaptionsFromSrt(content: String, layerStartOverrideMs: Long? = null): Int {
        val selectedStart = layerStartOverrideMs
            ?: _activeProject.value?.layers?.find { it.id == _selectedLayerId.value }?.startMs
            ?: 0L
        val cfg = _captionSettings.value
        val parsed = WhisperCaptionEngine.splitSegmentsByWordLimit(
            WhisperCaptionEngine.parseSrtOrVtt(content, selectedStart),
            cfg.wordsPerCaption
        )
        if (parsed.isEmpty()) {
            _captionStatus.value = "No valid SRT/VTT timestamps found"
            return 0
        }
        return commitCaptionSegments(parsed, cfg, "SRT/VTT").size
    }

    fun alignTranscriptAsCaptions(transcript: String) {
        val cfg = _captionSettings.value
        val layer = _activeProject.value?.layers?.find { it.id == _selectedLayerId.value }
        val startMs = layer?.startMs ?: _playheadMs.value
        val durMs = layer?.durationMs ?: 4000L
        _captionBusy.value = true
        _captionStatus.value = "Analyzing audio speech segments..."
        viewModelScope.launch {
            try {
                val wav = if (layer != null && (layer.type == LayerType.VIDEO || layer.type == LayerType.AUDIO) && !layer.mediaUri.isNullOrBlank()) {
                    WhisperCaptionEngine.extractWav16kMono(getApplication(), layer.mediaUri, durMs)
                } else null
                val segs = WhisperCaptionEngine.alignTranscriptToAudio(
                    transcript = transcript,
                    layerStartMs = startMs,
                    layerDurationMs = durMs,
                    wavBytes = wav,
                    wordsPerCaption = cfg.wordsPerCaption
                )
                if (segs.isEmpty()) {
                    _captionStatus.value = "Enter at least one word to create captions"
                } else {
                    commitCaptionSegments(segs, cfg, if (wav != null) "audio-synced" else "timed")
                }
            } finally {
                _captionBusy.value = false
            }
        }
    }

    fun addDictatedCaption(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val startMs = _playheadMs.value
        val durMs = (clean.split(Regex("\\s+")).size * 420L).coerceIn(1200L, 4500L)
        commitCaptionSegments(
            listOf(CaptionSegment(startMs = startMs, endMs = startMs + durMs, text = clean)),
            _captionSettings.value,
            "Live Mic"
        )
    }

    fun styleAllCaptions(
        settings: CaptionSettings = _captionSettings.value,
        accentToneOverride: Long? = null,
        addEffectType: EffectType? = null
    ): Int {
        var count = 0
        mutateProject { p ->
            val updated = p.layers.map { l ->
                if (l.type != LayerType.TEXT || !l.name.startsWith("CC:", ignoreCase = true)) l
                else {
                    count++
                    val txt = if (settings.uppercase) l.textContent.uppercase() else l.textContent
                    val baseY = settings.positionY.coerceIn(-0.9f, 0.9f)
                    val baseScale = settings.scale.coerceIn(0.35f, 2.4f)
                    val kfs = WhisperCaptionEngine.buildPresetKeyframes(settings.animPreset, l.durationMs, baseY, baseScale)
                    val fxList = if (addEffectType != null) {
                        l.effects + AppliedEffect(type = addEffectType)
                    } else if (settings.animPreset == CaptionAnimPreset.GLITCH_HIT && l.effects.isEmpty()) {
                        listOf(
                            AppliedEffect(type = EffectType.S_SHAKE, intensity = 0.28f, paramA = 0.65f, paramB = 0.2f),
                            AppliedEffect(type = EffectType.S_GLITCH, intensity = 0.24f, paramA = 0.45f, paramB = 0.7f)
                        )
                    } else l.effects
                    l.copy(
                        name = "CC: ${txt.take(18)}",
                        textContent = txt,
                        positionY = baseY,
                        scale = baseScale,
                        accentTone = accentToneOverride ?: l.accentTone,
                        keyframes = kfs,
                        effects = fxList
                    )
                }
            }
            p.copy(layers = updated)
        }
        if (count > 0) {
            _captionStatus.value = "Styled $count caption layers (${settings.animPreset.label})"
            showToast("Updated $count captions")
        }
        return count
    }

    fun clearAllCaptions(): Int {
        val current = _activeProject.value ?: return 0
        val removedCount = current.layers.count { it.type == LayerType.TEXT && it.name.startsWith("CC:", ignoreCase = true) }
        if (removedCount == 0) return 0
        mutateProject { p ->
            p.copy(layers = p.layers.filterNot { it.type == LayerType.TEXT && it.name.startsWith("CC:", ignoreCase = true) })
        }
        _selectedLayerId.value = _activeProject.value?.layers?.maxByOrNull { it.zIndex }?.id
        _captionStatus.value = "Cleared $removedCount caption layers"
        showToast("Cleared captions")
        return removedCount
    }

    // ---- Node Workspace ----

    fun addNode(type: NodeType) {
        val project = _activeProject.value ?: return
        val offset = (project.nodes.size % 5) * 28f
        val node = EffectNode(
            type = type,
            title = type.label,
            x = 180f + offset,
            y = 110f + offset * 0.8f,
            paramValue = type.defaultParam
        )
        mutateProject { p -> p.copy(nodes = p.nodes + node) }
        _selectedNodeId.value = node.id
        showToast("Added ${type.label} node")
    }

    fun moveNode(nodeId: String, dx: Float, dy: Float) {
        mutateProject(recordHistory = false) { p ->
            p.copy(nodes = p.nodes.map { if (it.id == nodeId) it.copy(x = (it.x + dx).coerceIn(0f, 920f), y = (it.y + dy).coerceIn(0f, 480f)) else it })
        }
    }

    fun updateNodeParam(nodeId: String, value: Float) {
        mutateProject(recordHistory = false) { p ->
            p.copy(nodes = p.nodes.map { if (it.id == nodeId) it.copy(paramValue = value.coerceIn(0f, 1f)) else it })
        }
    }

    fun toggleNodeBypass(nodeId: String) {
        mutateProject { p ->
            p.copy(nodes = p.nodes.map { if (it.id == nodeId) it.copy(bypassed = !it.bypassed) else it })
        }
    }

    fun deleteNode(nodeId: String) {
        val node = _activeProject.value?.nodes?.find { it.id == nodeId } ?: return
        if (node.type == NodeType.MEDIA_INPUT || node.type == NodeType.OUTPUT) {
            showToast("Core IO nodes stay pinned")
            return
        }
        mutateProject { p ->
            p.copy(
                nodes = p.nodes.filterNot { it.id == nodeId },
                nodeConnections = p.nodeConnections.filterNot { it.fromNodeId == nodeId || it.toNodeId == nodeId }
            )
        }
        _selectedNodeId.value = _activeProject.value?.nodes?.firstOrNull()?.id
    }

    fun toggleNodeConnection(fromId: String, toId: String) {
        if (fromId == toId) return
        mutateProject { p ->
            val existing = p.nodeConnections.find { it.fromNodeId == fromId && it.toNodeId == toId }
            val next = if (existing != null) {
                p.nodeConnections.filterNot { it.id == existing.id }
            } else {
                p.nodeConnections + NodeConnection(fromNodeId = fromId, toNodeId = toId)
            }
            p.copy(nodeConnections = next)
        }
    }

    // ---- Export (Async Job Engine + Background Foreground Service WakeLock) ----

    fun updateExportConfig(transform: (ExportConfig) -> ExportConfig) {
        _exportConfig.update(transform)
    }

    fun resetExportState() {
        _exportState.value = ExportState.Idle
    }

    fun startExport() {
        val cfg = _exportConfig.value
        startExportJobAsync(cfg)
    }

    private fun startExportJobAsync(cfg: ExportConfig): ExportJobRecord? {
        val snapshot = _activeProject.value ?: return null
        stopPlayback()
        val app = getApplication<Application>()
        val (w, h) = VideoExportEngine.computeExactDimensions(snapshot, cfg)
        val fps = cfg.fps.coerceIn(24, 60)
        val totalDurationMs = (snapshot.durationMs * cfg.loopCount.coerceIn(1, 5)).coerceAtLeast(100L)
        val totalFrames = kotlin.math.round((totalDurationMs.toDouble() / 1000.0) * fps).toInt().coerceAtLeast(1)
        val jobId = "exp_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        val record = ExportJobRecord(
            jobId = jobId,
            projectId = snapshot.id,
            projectTitle = snapshot.title,
            status = ExportJobStatus.QUEUED,
            progress = 0f,
            framesRendered = 0,
            totalFrames = totalFrames,
            width = w,
            height = h,
            fps = fps,
            bitrateMbps = cfg.bitrateMbps
        )
        ExportJobManager.register(app, record)
        _exportState.value = ExportState.Rendering(0f, 0, totalFrames, "Queued ${w}×${h} @ ${fps}fps CFR...")

        // Keep foreground service + PARTIAL_WAKE_LOCK alive while exporting
        GrainCutMcpService.startOrUpdate(
            context = app,
            status = "Exporting ${w}×${h} @ ${fps}fps (${snapshot.title})",
            exportActive = true
        )

        serviceScope.launch {
            val result = VideoExportEngine.exportToMp4(
                context = app,
                project = snapshot,
                config = cfg,
                jobId = jobId,
                isCancelled = { ExportJobManager.isCancelled(jobId) }
            ) { progress ->
                _exportState.value = progress
            }
            _exportState.value = result
            val stillExporting = ExportJobManager.hasActiveJob(app)
            if (_mcpState.value.running || stillExporting) {
                val msg = if (stillExporting) "Export in progress" else "MCP listening on ${if (_mcpState.value.bindAllInterfaces) "0.0.0.0" else "127.0.0.1"}:${_mcpState.value.port}"
                GrainCutMcpService.startOrUpdate(app, msg, exportActive = stillExporting)
            } else {
                GrainCutMcpService.stop(app)
            }
        }
        return record
    }

    // ---- Local MCP Server (User-connected external AI agents) ----

    fun toggleMcpServer() {
        val app = getApplication<Application>()
        val s = _mcpState.value
        if (s.running) {
            mcpServer.stop()
            _mcpState.update { it.copy(running = false, activeConnections = 0) }
            if (!ExportJobManager.hasActiveJob(app)) {
                GrainCutMcpService.stop(app)
            }
        } else {
            mcpServer.start(s.port, s.bindAllInterfaces, s.authRequired, s.bearerToken)
            val ok = mcpServer.isRunning()
            _mcpState.update { it.copy(running = ok, lastError = if (ok) null else it.lastError) }
            if (ok) {
                GrainCutMcpService.startOrUpdate(
                    app,
                    "MCP listening on ${if (s.bindAllInterfaces) "0.0.0.0" else "127.0.0.1"}:${s.port}/mcp",
                    exportActive = ExportJobManager.hasActiveJob(app)
                )
            }
        }
    }

    fun updateMcpConfig(port: Int? = null, bindAll: Boolean? = null, authRequired: Boolean? = null) {
        _mcpState.update { s ->
            val next = s.copy(
                port = port?.coerceIn(1024, 65535) ?: s.port,
                bindAllInterfaces = bindAll ?: s.bindAllInterfaces,
                authRequired = authRequired ?: s.authRequired,
                host = if (bindAll ?: s.bindAllInterfaces) "0.0.0.0" else "127.0.0.1"
            )
            mcpServer.updateAuth(next.authRequired, next.bearerToken)
            next
        }
    }

    fun regenerateMcpToken() {
        val token = "gc_local_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        _mcpState.update { it.copy(bearerToken = token) }
        mcpServer.updateAuth(_mcpState.value.authRequired, token)
        showToast("Rotated MCP bearer token")
    }

    fun clearMcpLogs() {
        _mcpState.update { it.copy(logs = emptyList()) }
    }

    suspend fun runLocalMcpTest(jsonRpcRequest: String): String =
        mcpServer.executeLocalTestJsonRpc(jsonRpcRequest)

    private fun encodeEffectsArray(effects: List<AppliedEffect>): JSONArray = JSONArray().apply {
        effects.forEach { fx ->
            put(JSONObject().apply {
                put("id", fx.id)
                put("type", fx.type.name)
                put("label", fx.type.label)
                put("category", fx.type.category.name)
                put("enabled", fx.enabled)
                put("intensity", fx.intensity.toDouble())
                put("paramA", fx.paramA.toDouble())
                put("paramB", fx.paramB.toDouble())
                put("paramC", fx.paramC.toDouble())
                put("paramD", fx.paramD.toDouble())
                put("colorA", ColorUtil.formatHex(fx.colorAArgb))
                put("colorB", ColorUtil.formatHex(fx.colorBArgb))
                put("blendMode", fx.blendMode.name)
                put("seed", fx.seed)
                put("keyframeCount", fx.keyframes.size)
            })
        }
    }

    private fun encodeCaptionsResource(project: VideoProject): JSONObject = JSONObject().apply {
        val caps = project.layers
            .filter { it.type == LayerType.TEXT && it.name.startsWith("CC:", ignoreCase = true) }
            .sortedBy { it.startMs }
        put("count", caps.size)
        put("captions", JSONArray().apply {
            caps.forEach { l ->
                put(JSONObject().apply {
                    put("layerId", l.id)
                    put("name", l.name)
                    put("text", l.textContent)
                    put("startMs", l.startMs)
                    put("endMs", l.startMs + l.durationMs)
                    put("durationMs", l.durationMs)
                    put("positionX", l.positionX.toDouble())
                    put("positionY", l.positionY.toDouble())
                    put("scale", l.scale.toDouble())
                    put("rotationDeg", l.rotationDeg.toDouble())
                    put("opacity", l.opacity.toDouble())
                    put("keyframeCount", l.keyframes.size)
                    put("effects", encodeEffectsArray(l.effects))
                })
            }
        })
    }

    private fun readMcpResource(uri: String): JSONObject {
        val app = getApplication<Application>()
        when (uri) {
            "graincut://effects/catalog" -> return JSONObject().put("effects", JSONArray().apply {
                EffectType.entries.forEach { t ->
                    put(JSONObject().apply {
                        put("type", t.name)
                        put("label", t.label)
                        put("category", t.category.name)
                        put("description", t.description)
                        put("intensityLabel", t.intensityLabel)
                        put("paramALabel", t.paramALabel)
                        put("paramBLabel", t.paramBLabel)
                        put("paramCLabel", t.paramCLabel)
                        put("paramDLabel", t.paramDLabel)
                        put("defaults", JSONObject().apply {
                            put("intensity", t.defaultIntensity.toDouble())
                            put("paramA", t.defaultParamA.toDouble())
                            put("paramB", t.defaultParamB.toDouble())
                            put("paramC", t.defaultParamC.toDouble())
                            put("paramD", t.defaultParamD.toDouble())
                            put("colorA", ColorUtil.formatHex(t.defaultColorAArgb))
                            put("colorB", ColorUtil.formatHex(t.defaultColorBArgb))
                        })
                    })
                }
            })
            "graincut://export/jobs" -> return JSONObject().apply {
                val list = ExportJobManager.list(app)
                put("count", list.size)
                put("latest", list.firstOrNull()?.let(ExportJobManager::toJson) ?: JSONObject.NULL)
                put("jobs", JSONArray().apply { list.forEach { put(ExportJobManager.toJson(it)) } })
            }
            "graincut://presets/effects" -> return JSONObject().apply {
                put("presets", JSONArray().apply {
                    EffectPresets.all.forEach { p ->
                        put(JSONObject().apply {
                            put("id", p.id)
                            put("label", p.label)
                            put("description", p.description)
                            put("effects", encodeEffectsArray(p.effects))
                        })
                    }
                })
                put("examples", McpSchemas.buildExamplesDoc())
            }
        }
        val project = _activeProject.value ?: return JSONObject().put("error", "No project open")
        return when (uri) {
            "graincut://project/state" -> ProjectJsonCodec.toJson(project)
            "graincut://effects/applied" -> JSONObject().apply {
                put("masterEffects", encodeEffectsArray(project.effects))
                put("layerEffects", JSONArray().apply {
                    project.layers.forEach { l ->
                        put(JSONObject().apply {
                            put("layerId", l.id)
                            put("layerName", l.name)
                            put("effects", encodeEffectsArray(l.effects))
                        })
                    }
                })
            }
            "graincut://captions/list" -> encodeCaptionsResource(project)
            "graincut://timeline/keyframes" -> JSONObject().apply {
                put("playheadMs", _playheadMs.value)
                put("backgroundColorKeyframes", ProjectJsonCodec.encodeColorKeyframes(project.backgroundColorKeyframes))
                put("gradeKeyframes", ProjectJsonCodec.encodeGradeKeyframes(project.gradeKeyframes))
                put("layers", JSONArray().apply {
                    project.layers.forEach { l ->
                        put(JSONObject().apply {
                            put("id", l.id)
                            put("name", l.name)
                            put("keyframes", JSONArray().apply {
                                l.keyframes.forEach { k ->
                                    put(JSONObject().apply {
                                        put("id", k.id)
                                        put("property", k.property.name)
                                        put("timeMs", k.timeMs)
                                        put("value", k.value.toDouble())
                                        put("easing", k.easing.name)
                                        put("curve", JSONArray(listOf(k.curve.x1, k.curve.y1, k.curve.x2, k.curve.y2)))
                                    })
                                }
                            })
                            put("colorKeyframes", ProjectJsonCodec.encodeColorKeyframes(l.colorKeyframes))
                        })
                    }
                })
            }
            "graincut://nodes/graph" -> JSONObject().apply {
                put("executionOrder", JSONArray(FrameRenderer.resolveActiveNodeChain(project).map { it.id }))
                put("nodes", JSONArray().apply {
                    project.nodes.forEach { n ->
                        put(JSONObject().apply {
                            put("id", n.id)
                            put("type", n.type.name)
                            put("title", n.title)
                            put("paramValue", n.paramValue.toDouble())
                            put("paramLabel", n.type.defaultParamLabel)
                            put("paramDescription", n.type.paramDescription)
                            put("defaultParam", n.type.defaultParam.toDouble())
                            put("bypassed", n.bypassed)
                        })
                    }
                })
                put("connections", JSONArray().apply {
                    project.nodeConnections.forEach { c -> put(JSONObject().put("from", c.fromNodeId).put("to", c.toNodeId)) }
                })
            }
            else -> JSONObject().put("error", "Unknown resource: $uri")
        }
    }

    private fun err(message: String): JSONObject = JSONObject().put("isError", true).put("message", message)

    private inline fun <reified T : Enum<T>> parseStrictEnum(args: JSONObject, key: String): Pair<T?, String?> {
        if (!args.has(key)) return null to null
        val raw = args.optString(key).trim()
        val parsed = runCatching { enumValueOf<T>(raw.uppercase()) }.getOrNull()
            ?: return null to "Invalid $key '$raw'. Allowed: ${enumValues<T>().joinToString(", ") { it.name }}"
        return parsed to null
    }

    private fun parseStrictRange(args: JSONObject, key: String, min: Double, max: Double): Pair<Float?, String?> {
        if (!args.has(key)) return null to null
        val v = args.optDouble(key, Double.NaN)
        if (v.isNaN() || v < min || v > max) {
            return null to "Invalid $key value '${args.opt(key)}'. Must be a number between $min and $max."
        }
        return v.toFloat() to null
    }

    private suspend fun executeMcpToolCall(toolName: String, args: JSONObject): JSONObject {
        val app = getApplication<Application>()
        // Project-independent & export status tools
        when (toolName) {
            "list_projects" -> {
                pulseMcpCursor(0.50f, 0.42f, "MCP · list_projects", "${projects.value.size} saved")
                return JSONObject().apply {
                    put("projects", JSONArray().apply {
                        projects.value.forEach { p ->
                            put(JSONObject().apply {
                                put("id", p.id)
                                put("title", p.title)
                                put("aspectRatio", p.aspectRatio.name)
                                put("fps", p.fps)
                                put("durationMs", p.durationMs)
                                put("version", p.version)
                                put("locked", p.locked)
                            })
                        }
                    })
                }
            }
            "create_project" -> {
                val title = args.optString("title", "MCP Cut").ifBlank { "MCP Cut" }
                val (aspectParsed, aspectErr) = parseStrictEnum<AspectRatioPreset>(args, "aspectRatio")
                if (aspectErr != null) return err(aspectErr)
                val aspect = aspectParsed ?: AspectRatioPreset.LANDSCAPE_16_9
                val fps = if (args.has("fps")) {
                    val f = args.optInt("fps", -1)
                    if (f !in 24..60) return err("fps must be an integer between 24 and 60")
                    f
                } else 60
                val durMs = if (args.has("durationMs")) {
                    val d = args.optLong("durationMs", -1L)
                    if (d < 100L) return err("durationMs must be >= 100")
                    d
                } else 6000L
                pulseMcpCursor(0.76f, 0.86f, "MCP · create_project", "$title · ${fps}fps")
                createNewProject(title, aspect, fps)
                if (durMs != 6000L) mutateProject(immediateSave = true) { it.copy(durationMs = durMs) }
                persistProjectNow()
                val created = _activeProject.value
                return JSONObject().put("ok", true).put("title", title).put("aspectRatio", aspect.name).put("fps", fps).put("durationMs", durMs).put("projectId", created?.id)
            }
            "load_project" -> {
                val id = args.optString("projectId").trim()
                val target = projects.value.find { it.id == id } ?: return err("Project not found: $id")
                openProject(target)
                return JSONObject().put("ok", true).put("projectId", target.id).put("title", target.title).put("version", target.version)
            }
            "duplicate_project" -> {
                val id = args.optString("projectId").trim()
                val source = if (id.isNotBlank()) projects.value.find { it.id == id } else _activeProject.value
                if (source == null) return err("Project not found to duplicate")
                val copyTitle = args.optString("title").trim().ifBlank { "${source.title} Copy" }
                val copy = source.copy(id = UUID.randomUUID().toString(), title = copyTitle, version = 1L, updatedAtMs = System.currentTimeMillis())
                repo.save(copy)
                return JSONObject().put("ok", true).put("projectId", copy.id).put("title", copy.title)
            }
            "delete_project" -> {
                val id = args.optString("projectId").trim()
                if (id.isBlank()) return err("projectId is required")
                repo.delete(id)
                if (_activeProject.value?.id == id) _activeProject.value = null
                return JSONObject().put("ok", true).put("deletedProjectId", id)
            }
            "list_available_effects" -> {
                pulseMcpCursor(0.24f, 0.88f, "MCP · effects_catalog", "${EffectType.entries.size} effects")
                return readMcpResource("graincut://effects/catalog")
            }
            "get_export_status" -> {
                val jobId = args.optString("jobId").trim()
                if (jobId.isBlank()) return err("jobId is required")
                val rec = ExportJobManager.get(app, jobId) ?: return err("Export job not found: $jobId")
                return ExportJobManager.toJson(rec).put("ok", true)
            }
            "cancel_export" -> {
                val jobId = args.optString("jobId").trim()
                if (jobId.isBlank()) return err("jobId is required")
                val cancelled = ExportJobManager.requestCancel(app, jobId)
                return if (cancelled) JSONObject().put("ok", true).put("jobId", jobId).put("state", "cancelled")
                else err("Export job not found or not cancellable: $jobId")
            }
            "list_exports" -> return readMcpResource("graincut://export/jobs").put("ok", true)
            "get_latest_export" -> {
                val latest = ExportJobManager.latest(app) ?: return JSONObject().put("ok", true).put("job", JSONObject.NULL)
                return ExportJobManager.toJson(latest).put("ok", true)
            }
        }

        val project = _activeProject.value ?: run {
            pulseMcpCursor(0.50f, 0.50f, "MCP · $toolName", "No active project")
            return err("Open or create a project first (call create_project).")
        }

        val mutatingTools = setOf(
            "rename_project", "set_project_settings", "add_shape_layer", "add_text_layer",
            "update_text_content", "update_text_style", "update_layer_transform", "update_layer_timing",
            "update_layer_shape", "update_layer_style", "split_layer", "duplicate_layer", "delete_layer",
            "add_effect", "update_effect", "remove_effect", "clear_effects", "set_effect_order",
            "apply_effect_preset", "add_keyframe", "remove_keyframe", "set_speed_curve",
            "set_color_keyframe", "remove_color_keyframe", "set_effect_keyframe", "set_grade_keyframe",
            "set_palette_animation", "set_color_grade", "reset_color_grade", "set_gradient",
            "add_effect_node", "update_node", "delete_node", "connect_nodes", "clear_captions",
            "create_captions_batch", "import_captions_srt", "style_all_captions"
        )
        if (project.locked && toolName in mutatingTools) {
            return err("Project '${project.title}' is locked. Call set_project_lock({locked:false}) first.")
        }

        val response = when (toolName) {
            "set_project_lock" -> {
                if (!args.has("locked")) return err("locked boolean is required")
                val lock = args.optBoolean("locked")
                mutateProject(immediateSave = true) { it.copy(locked = lock) }
                JSONObject().put("ok", true).put("locked", lock)
            }
            "rename_project" -> {
                val newTitle = args.optString("title").trim()
                if (newTitle.isBlank()) err("title is required") else {
                    pulseMcpCursor(0.28f, 0.08f, "MCP · rename_project", newTitle)
                    mutateProject(immediateSave = true) { it.copy(title = newTitle) }
                    JSONObject().put("ok", true).put("title", newTitle)
                }
            }
            "set_project_settings" -> {
                val (aspectParsed, aspectErr) = parseStrictEnum<AspectRatioPreset>(args, "aspectRatio")
                if (aspectErr != null) return err(aspectErr)
                val nextFps = if (args.has("fps")) {
                    val f = args.optInt("fps", -1)
                    if (f !in 24..60) return err("fps must be 24..60")
                    f
                } else null
                val nextDur = if (args.has("durationMs")) {
                    val d = args.optLong("durationMs", -1L)
                    if (d < 100L) return err("durationMs must be >= 100")
                    d
                } else null
                pulseMcpCursor(0.32f, 0.08f, "MCP · project_settings", "${aspectParsed?.label ?: project.aspectRatio.label} · ${nextFps ?: project.fps}fps")
                mutateProject(immediateSave = true) { p ->
                    p.copy(aspectRatio = aspectParsed ?: p.aspectRatio, fps = nextFps ?: p.fps, durationMs = nextDur ?: p.durationMs)
                }
                val updated = _activeProject.value ?: project
                JSONObject().put("ok", true).put("aspectRatio", updated.aspectRatio.name).put("fps", updated.fps).put("durationMs", updated.durationMs).put("version", updated.version)
            }
            "get_timeline_state" -> {
                val effectCount = project.effects.size + project.layers.sumOf { it.effects.size }
                pulseMcpCursor(0.52f, 0.62f, "MCP · get_timeline_state", "${project.layers.size} layers · $effectCount FX")
                JSONObject().apply {
                    put("projectId", project.id)
                    put("title", project.title)
                    put("version", project.version)
                    put("locked", project.locked)
                    put("aspectRatio", project.aspectRatio.name)
                    put("durationMs", project.durationMs)
                    put("fps", project.fps)
                    put("playheadMs", _playheadMs.value)
                    put("selectedLayerId", _selectedLayerId.value ?: JSONObject.NULL)
                    put("layerCount", project.layers.size)
                    put("totalKeyframes", project.layers.sumOf { it.keyframes.size })
                    put("totalColorKeyframes", project.backgroundColorKeyframes.size + project.layers.sumOf { it.colorKeyframes.size })
                    put("masterEffectCount", project.effects.size)
                    put("effectCount", effectCount)
                    put("nodeCount", project.nodes.size)
                    put("colorGrade", ProjectJsonCodec.encodeColorGrade(project.colorGrade))
                    put("backgroundGradient", ProjectJsonCodec.encodeGradient(project.backgroundGradient))
                }
            }
            "list_layers" -> {
                pulseMcpCursor(0.22f, 0.72f, "MCP · list_layers", "${project.layers.size} tracks")
                ProjectJsonCodec.toJson(project).let { JSONObject().put("layers", it.getJSONArray("layers")) }
            }
            "select_layer" -> {
                val targetId = args.optString("layerId")
                val found = project.layers.find { it.id == targetId } ?: return err("Layer not found: $targetId")
                pulseMcpCursor(0.22f, 0.72f, "MCP · select_layer", found.name)
                selectLayer(targetId)
                JSONObject().put("ok", true).put("layerId", targetId).put("name", found.name)
            }
            "add_shape_layer" -> {
                val (shapeParsed, shapeErr) = parseStrictEnum<ShapeType>(args, "shapeType")
                if (shapeErr != null) return err(shapeErr)
                val shapeType = shapeParsed ?: ShapeType.STAR
                val (cornerR, cErr) = parseStrictRange(args, "cornerRadius", 0.0, 1.0)
                if (cErr != null) return err(cErr)
                val name = args.optString("name", "").ifBlank { null }
                pulseMcpCursor(0.50f, 0.28f, "MCP · + ${shapeType.label}", name ?: "New shape")
                addShapeLayer(shapeType, name)
                val newId = _selectedLayerId.value
                if (newId != null && (cornerR != null || args.has("sides"))) {
                    updateLayer(newId, recordHistory = false) { l ->
                        l.copy(shape = l.shape.copy(
                            cornerRadius = cornerR ?: l.shape.cornerRadius,
                            sides = if (args.has("sides")) args.optInt("sides", l.shape.sides).coerceIn(3, 16) else l.shape.sides
                        ))
                    }
                }
                JSONObject().put("ok", true).put("addedShape", shapeType.name).put("layerId", newId)
            }
            "add_text_layer" -> {
                val text = args.optString("text", "MOTION").ifBlank { "MOTION" }
                val customName = args.optString("name", "").ifBlank { null }
                pulseMcpCursor(0.50f, 0.28f, "MCP · + Text", text.take(18))
                addTextLayer(text)
                val newId = _selectedLayerId.value
                if (newId != null && customName != null) {
                    updateLayer(newId, recordHistory = false) { it.copy(name = customName) }
                }
                JSONObject().put("ok", true).put("layerId", newId).put("text", text)
            }
            "update_text_content" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val text = args.optString("text")
                pulseMcpCursor(0.50f, 0.30f, "MCP · edit_text", text.take(18))
                updateLayer(targetId) { l -> l.copy(textContent = text, name = text.take(16).ifBlank { l.name }) }
                JSONObject().put("ok", true).put("layerId", targetId).put("text", text)
            }
            "update_text_style" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val (alignParsed, alignErr) = parseStrictEnum<TextAlignOption>(args, "alignment")
                if (alignErr != null) return err(alignErr)
                val colorVal = if (args.has("color")) ColorUtil.parseColorArgb(args.get("color")) ?: return err("Invalid color value") else null
                val outColorVal = if (args.has("outlineColor")) ColorUtil.parseColorArgb(args.get("outlineColor")) ?: return err("Invalid outlineColor value") else null
                pulseMcpCursor(0.50f, 0.30f, "MCP · text_style", "Typography updated")
                updateLayer(targetId) { l ->
                    val ts = l.textStyle
                    l.copy(
                        accentTone = colorVal ?: l.accentTone,
                        textStyle = ts.copy(
                            fontFamily = if (args.has("fontFamily")) args.optString("fontFamily", ts.fontFamily) else ts.fontFamily,
                            sizeScale = if (args.has("sizeScale")) args.optDouble("sizeScale").toFloat().coerceIn(0.3f, 3.0f) else ts.sizeScale,
                            colorArgb = colorVal ?: ts.colorArgb,
                            letterSpacing = if (args.has("letterSpacing")) args.optDouble("letterSpacing").toFloat().coerceIn(-0.1f, 1.0f) else ts.letterSpacing,
                            alignment = alignParsed ?: ts.alignment,
                            bold = if (args.has("bold")) args.optBoolean("bold", ts.bold) else ts.bold,
                            italic = if (args.has("italic")) args.optBoolean("italic", ts.italic) else ts.italic,
                            outlineWidth = if (args.has("outlineWidth")) args.optDouble("outlineWidth").toFloat().coerceIn(0f, 16f) else ts.outlineWidth,
                            outlineColorArgb = outColorVal ?: ts.outlineColorArgb,
                            useGradient = if (args.has("useGradient")) args.optBoolean("useGradient", ts.useGradient) else ts.useGradient
                        )
                    )
                }
                JSONObject().put("ok", true).put("layerId", targetId)
            }
            "update_layer_transform" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val px = if (args.has("positionX")) args.optDouble("positionX").toFloat().coerceIn(-1.2f, 1.2f) else null
                val py = if (args.has("positionY")) args.optDouble("positionY").toFloat().coerceIn(-1.2f, 1.2f) else null
                pulseMcpCursor(0.50f + (px ?: 0f) * 0.28f, 0.28f + (py ?: 0f) * 0.14f, "MCP · transform", "Live layer edit")
                updateLayer(targetId) { l ->
                    l.copy(
                        positionX = px ?: l.positionX,
                        positionY = py ?: l.positionY,
                        scale = if (args.has("scale")) args.optDouble("scale").toFloat().coerceIn(0.1f, 3.5f) else l.scale,
                        rotationDeg = if (args.has("rotationDeg")) args.optDouble("rotationDeg").toFloat() else l.rotationDeg,
                        opacity = if (args.has("opacity")) args.optDouble("opacity").toFloat().coerceIn(0f, 1f) else l.opacity
                    )
                }
                JSONObject().put("ok", true).put("layerId", targetId)
            }
            "update_layer_timing" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val (blendParsed, blendErr) = parseStrictEnum<LayerBlendMode>(args, "blendMode")
                if (blendErr != null) return err(blendErr)
                pulseMcpCursor(0.54f, 0.72f, "MCP · layer_timing", "Trim / stack")
                mutateProject(immediateSave = true) { p ->
                    val updatedLayers = p.layers.map { l ->
                        if (l.id != targetId) l else l.copy(
                            startMs = if (args.has("startMs")) args.optLong("startMs", l.startMs).coerceAtLeast(0L) else l.startMs,
                            durationMs = if (args.has("durationMs")) args.optLong("durationMs", l.durationMs).coerceAtLeast(100L) else l.durationMs,
                            blendMode = blendParsed ?: l.blendMode,
                            visible = if (args.has("visible")) args.optBoolean("visible", l.visible) else l.visible,
                            locked = if (args.has("locked")) args.optBoolean("locked", l.locked) else l.locked,
                            zIndex = if (args.has("zIndex")) args.optInt("zIndex", l.zIndex) else l.zIndex
                        )
                    }
                    val maxEnd = updatedLayers.maxOfOrNull { it.startMs + it.durationMs } ?: p.durationMs
                    p.copy(durationMs = maxOf(p.durationMs, maxEnd), layers = updatedLayers)
                }
                JSONObject().put("ok", true).put("layerId", targetId)
            }
            "update_layer_shape" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val strokeCol = if (args.has("strokeColor")) ColorUtil.parseColorArgb(args.get("strokeColor")) ?: return err("Invalid strokeColor") else null
                val shadowCol = if (args.has("shadowColor")) ColorUtil.parseColorArgb(args.get("shadowColor")) ?: return err("Invalid shadowColor") else null
                pulseMcpCursor(0.50f, 0.30f, "MCP · layer_shape", "Geometry updated")
                updateLayer(targetId) { l ->
                    val s = l.shape
                    l.copy(shape = s.copy(
                        widthRatio = if (args.has("widthRatio")) args.optDouble("widthRatio").toFloat().coerceIn(0.05f, 2.0f) else s.widthRatio,
                        heightRatio = if (args.has("heightRatio")) args.optDouble("heightRatio").toFloat().coerceIn(0.05f, 2.0f) else s.heightRatio,
                        cornerRadius = if (args.has("cornerRadius")) args.optDouble("cornerRadius").toFloat().coerceIn(0f, 1f) else s.cornerRadius,
                        strokeWidth = if (args.has("strokeWidth")) args.optDouble("strokeWidth").toFloat().coerceIn(0f, 36f) else s.strokeWidth,
                        strokeColorArgb = strokeCol ?: s.strokeColorArgb,
                        sides = if (args.has("sides")) args.optInt("sides", s.sides).coerceIn(3, 16) else s.sides,
                        innerRadius = if (args.has("innerRadius")) args.optDouble("innerRadius").toFloat().coerceIn(0.15f, 0.9f) else s.innerRadius,
                        filled = if (args.has("filled")) args.optBoolean("filled", s.filled) else s.filled,
                        dashEnabled = if (args.has("dashEnabled")) args.optBoolean("dashEnabled", s.dashEnabled) else s.dashEnabled,
                        dashLength = if (args.has("dashLength")) args.optDouble("dashLength").toFloat().coerceIn(2f, 120f) else s.dashLength,
                        dashGap = if (args.has("dashGap")) args.optDouble("dashGap").toFloat().coerceIn(2f, 120f) else s.dashGap,
                        shadowBlur = if (args.has("shadowBlur")) args.optDouble("shadowBlur").toFloat().coerceIn(0f, 48f) else s.shadowBlur,
                        shadowColorArgb = shadowCol ?: s.shadowColorArgb
                    ))
                }
                JSONObject().put("ok", true).put("layerId", targetId)
            }
            "update_layer_style" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val fillCol = if (args.has("fillColor")) ColorUtil.parseColorArgb(args.get("fillColor")) ?: return err("Invalid fillColor") else null
                val strokeCol = if (args.has("strokeColor")) ColorUtil.parseColorArgb(args.get("strokeColor")) ?: return err("Invalid strokeColor") else null
                val shadowCol = if (args.has("shadowColor")) ColorUtil.parseColorArgb(args.get("shadowColor")) ?: return err("Invalid shadowColor") else null
                val accentCol = if (args.has("accentColor")) ColorUtil.parseColorArgb(args.get("accentColor")) ?: return err("Invalid accentColor") else null
                val (blendParsed, blendErr) = parseStrictEnum<LayerBlendMode>(args, "blendMode")
                if (blendErr != null) return err(blendErr)
                pulseMcpCursor(0.50f, 0.30f, "MCP · layer_style", "Colors/stroke updated")
                updateLayer(targetId) { l ->
                    l.copy(
                        blendMode = blendParsed ?: l.blendMode,
                        accentTone = accentCol ?: l.accentTone,
                        gradient = if (fillCol != null) l.gradient.copy(
                            mode = GradientMode.SOLID,
                            stops = listOf(GradientStop(0f, fillCol), GradientStop(1f, fillCol))
                        ) else l.gradient,
                        shape = l.shape.copy(
                            strokeColorArgb = strokeCol ?: l.shape.strokeColorArgb,
                            strokeWidth = if (args.has("strokeWidth")) args.optDouble("strokeWidth").toFloat().coerceIn(0f, 36f) else l.shape.strokeWidth,
                            dashEnabled = if (args.has("dashEnabled")) args.optBoolean("dashEnabled", l.shape.dashEnabled) else l.shape.dashEnabled,
                            dashLength = if (args.has("dashLength")) args.optDouble("dashLength").toFloat().coerceIn(2f, 120f) else l.shape.dashLength,
                            dashGap = if (args.has("dashGap")) args.optDouble("dashGap").toFloat().coerceIn(2f, 120f) else l.shape.dashGap,
                            innerRadius = if (args.has("innerRadius")) args.optDouble("innerRadius").toFloat().coerceIn(0.15f, 0.9f) else l.shape.innerRadius,
                            shadowColorArgb = shadowCol ?: l.shape.shadowColorArgb,
                            shadowBlur = if (args.has("shadowBlur")) args.optDouble("shadowBlur").toFloat().coerceIn(0f, 48f) else l.shape.shadowBlur
                        )
                    )
                }
                JSONObject().put("ok", true).put("layerId", targetId)
            }
            "split_layer" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (targetId.isBlank() || project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                _selectedLayerId.value = targetId
                pulseMcpCursor(0.56f, 0.72f, "MCP · split_layer", KeyframeEngine.formatTimecode(_playheadMs.value, project.fps))
                splitSelectedLayerAtPlayhead()
                JSONObject().put("ok", true).put("selectedLayerId", _selectedLayerId.value)
            }
            "duplicate_layer" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (targetId.isBlank() || project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                _selectedLayerId.value = targetId
                pulseMcpCursor(0.66f, 0.62f, "MCP · duplicate_layer", "Cloned layer")
                duplicateSelectedLayer()
                JSONObject().put("ok", true).put("newLayerId", _selectedLayerId.value)
            }
            "delete_layer" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (targetId.isBlank() || project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                _selectedLayerId.value = targetId
                pulseMcpCursor(0.84f, 0.62f, "MCP · delete_layer", targetId.take(8))
                deleteSelectedLayer()
                JSONObject().put("ok", true).put("deletedLayerId", targetId)
            }
            // ---- Native Frame Inspection (ANY AI Agent can SEE frames!) ----
            "render_frame" -> {
                val timeMs = args.optLong("timeMs", _playheadMs.value).coerceAtLeast(0L)
                val width = args.optInt("width", 640).coerceIn(64, 1920)
                val includeB64 = args.optBoolean("includeBase64", true)
                pulseMcpCursor(0.50f, 0.30f, "MCP · render_frame", "${timeMs}ms · ${width}px")
                McpFrameRenderer.renderFrame(app, project, timeMs, width, includeB64, _bitmapCache.value)
            }
            "render_contact_sheet" -> {
                val timesList = if (args.has("timesMs")) {
                    val arr = args.optJSONArray("timesMs") ?: return err("timesMs must be an array of integers")
                    (0 until arr.length()).map { arr.optLong(it, 0L).coerceAtLeast(0L) }
                } else {
                    val startMs = args.optLong("startMs", 0L).coerceAtLeast(0L)
                    val endMs = args.optLong("endMs", project.durationMs).coerceAtLeast(startMs)
                    val count = args.optInt("count", 6).coerceIn(1, 16)
                    if (count == 1) listOf(startMs)
                    else (0 until count).map { i -> startMs + ((endMs - startMs) * i) / (count - 1) }
                }
                val columns = args.optInt("columns", 3).coerceIn(1, 6)
                val frameW = args.optInt("frameWidth", 320).coerceIn(160, 640)
                val includeB64 = args.optBoolean("includeBase64", true)
                pulseMcpCursor(0.50f, 0.30f, "MCP · contact_sheet", "${timesList.size} frames")
                McpFrameRenderer.renderContactSheet(app, project, timesList, columns, frameW, includeB64, _bitmapCache.value)
            }
            // ---- 41 Effects + Presets + Reordering ----
            "list_applied_effects" -> {
                val targetRaw = args.optString("target", "").trim()
                pulseMcpCursor(0.26f, 0.88f, "MCP · applied_effects", targetRaw.ifBlank { "all" })
                if (targetRaw.isBlank()) readMcpResource("graincut://effects/applied")
                else if (targetRaw.equals("master", ignoreCase = true)) JSONObject().put("target", "master").put("effects", encodeEffectsArray(project.effects))
                else {
                    val layer = project.layers.find { it.id == targetRaw } ?: return err("Layer not found: $targetRaw")
                    JSONObject().put("target", layer.id).put("layerName", layer.name).put("effects", encodeEffectsArray(layer.effects))
                }
            }
            "add_effect" -> {
                val (typeParsed, typeErr) = parseStrictEnum<EffectType>(args, "effectType")
                if (typeErr != null || typeParsed == null) return err(typeErr ?: "effectType is required")
                val type = typeParsed
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                val (blendParsed, blendErr) = parseStrictEnum<LayerBlendMode>(args, "blendMode")
                if (blendErr != null) return err(blendErr)
                val colA = if (args.has("colorA")) ColorUtil.parseColorArgb(args.get("colorA")) ?: return err("Invalid colorA") else type.defaultColorAArgb
                val colB = if (args.has("colorB")) ColorUtil.parseColorArgb(args.get("colorB")) ?: return err("Invalid colorB") else type.defaultColorBArgb
                val effect = AppliedEffect(
                    type = type,
                    enabled = true,
                    intensity = if (args.has("intensity")) args.optDouble("intensity").toFloat().coerceIn(0f, 1f) else type.defaultIntensity,
                    paramA = if (args.has("paramA")) args.optDouble("paramA").toFloat().coerceIn(0f, 1f) else type.defaultParamA,
                    paramB = if (args.has("paramB")) args.optDouble("paramB").toFloat().coerceIn(0f, 1f) else type.defaultParamB,
                    paramC = if (args.has("paramC")) args.optDouble("paramC").toFloat().coerceIn(0f, 1f) else type.defaultParamC,
                    paramD = if (args.has("paramD")) args.optDouble("paramD").toFloat().coerceIn(0f, 1f) else type.defaultParamD,
                    colorAArgb = colA,
                    colorBArgb = colB,
                    blendMode = blendParsed ?: LayerBlendMode.SCREEN,
                    seed = if (args.has("seed")) args.optInt("seed", 1337) else 1337
                )
                if (targetLayerId == null) {
                    mutateProject(immediateSave = true) { p -> p.copy(effects = p.effects + effect) }
                } else {
                    if (project.layers.none { it.id == targetLayerId }) return err("Target layer not found: $targetRaw")
                    updateLayer(targetLayerId) { l -> l.copy(effects = l.effects + effect) }
                }
                pulseMcpCursor(0.50f, 0.30f, "MCP · + ${type.label}", ColorUtil.formatHex(colA))
                JSONObject().apply {
                    put("ok", true)
                    put("effectId", effect.id)
                    put("effectType", effect.type.name)
                    put("label", effect.type.label)
                    put("target", targetLayerId ?: "master")
                    put("intensity", effect.intensity.toDouble())
                    put("paramA", effect.paramA.toDouble())
                    put("paramB", effect.paramB.toDouble())
                    put("paramC", effect.paramC.toDouble())
                    put("paramD", effect.paramD.toDouble())
                    put("colorA", ColorUtil.formatHex(effect.colorAArgb))
                    put("colorB", ColorUtil.formatHex(effect.colorBArgb))
                    put("blendMode", effect.blendMode.name)
                    put("seed", effect.seed)
                }
            }
            "update_effect" -> {
                val effectId = args.optString("effectId").trim()
                if (effectId.isBlank()) return err("effectId is required")
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                val found = if (targetLayerId == null) project.effects.any { it.id == effectId }
                else project.layers.find { it.id == targetLayerId }?.effects?.any { it.id == effectId } == true
                if (!found) return err("Effect $effectId not found on ${targetLayerId ?: "master"}")
                val (blendParsed, blendErr) = parseStrictEnum<LayerBlendMode>(args, "blendMode")
                if (blendErr != null) return err(blendErr)
                val colA = if (args.has("colorA")) ColorUtil.parseColorArgb(args.get("colorA")) ?: return err("Invalid colorA") else null
                val colB = if (args.has("colorB")) ColorUtil.parseColorArgb(args.get("colorB")) ?: return err("Invalid colorB") else null
                pulseMcpCursor(0.42f, 0.80f, "MCP · update_effect", effectId.take(8))
                updateEffect(targetLayerId, effectId) { fx ->
                    fx.copy(
                        intensity = if (args.has("intensity")) args.optDouble("intensity").toFloat().coerceIn(0f, 1f) else fx.intensity,
                        paramA = if (args.has("paramA")) args.optDouble("paramA").toFloat().coerceIn(0f, 1f) else fx.paramA,
                        paramB = if (args.has("paramB")) args.optDouble("paramB").toFloat().coerceIn(0f, 1f) else fx.paramB,
                        paramC = if (args.has("paramC")) args.optDouble("paramC").toFloat().coerceIn(0f, 1f) else fx.paramC,
                        paramD = if (args.has("paramD")) args.optDouble("paramD").toFloat().coerceIn(0f, 1f) else fx.paramD,
                        colorAArgb = colA ?: fx.colorAArgb,
                        colorBArgb = colB ?: fx.colorBArgb,
                        blendMode = blendParsed ?: fx.blendMode,
                        seed = if (args.has("seed")) args.optInt("seed", fx.seed) else fx.seed,
                        enabled = if (args.has("enabled")) args.optBoolean("enabled", fx.enabled) else fx.enabled
                    )
                }
                JSONObject().put("ok", true).put("effectId", effectId).put("target", targetLayerId ?: "master")
            }
            "remove_effect" -> {
                val effectId = args.optString("effectId").trim()
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                pulseMcpCursor(0.84f, 0.72f, "MCP · remove_effect", effectId.take(8))
                removeEffect(targetLayerId, effectId)
                JSONObject().put("ok", true).put("removedEffectId", effectId).put("target", targetLayerId ?: "master")
            }
            "clear_effects" -> {
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                pulseMcpCursor(0.50f, 0.76f, "MCP · clear_effects", targetLayerId ?: "master")
                clearEffects(targetLayerId)
                JSONObject().put("ok", true).put("target", targetLayerId ?: "master")
            }
            "set_effect_order" -> {
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                val arr = args.optJSONArray("effectIds") ?: return err("effectIds array is required")
                val order = (0 until arr.length()).map { arr.optString(it) }
                fun reorder(list: List<AppliedEffect>): List<AppliedEffect> {
                    val map = list.associateBy { it.id }
                    val ordered = order.mapNotNull { map[it] }
                    val rest = list.filter { it.id !in order }
                    return ordered + rest
                }
                if (targetLayerId == null) mutateProject(immediateSave = true) { p -> p.copy(effects = reorder(p.effects)) }
                else {
                    if (project.layers.none { it.id == targetLayerId }) return err("Layer not found: $targetLayerId")
                    updateLayer(targetLayerId) { l -> l.copy(effects = reorder(l.effects)) }
                }
                JSONObject().put("ok", true).put("target", targetLayerId ?: "master")
            }
            "apply_effect_preset" -> {
                val presetName = args.optString("preset").trim()
                val preset = EffectPresets.find(presetName) ?: return err("Unknown preset '$presetName'. Available: ${EffectPresets.all.joinToString { it.id }}")
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                val replace = args.optBoolean("replaceExisting", false)
                val applyGrade = args.optBoolean("applyColorGrade", true)
                val freshFx = preset.effects.map { it.copy(id = UUID.randomUUID().toString()) }
                if (targetLayerId == null) {
                    mutateProject(immediateSave = true) { p ->
                        p.copy(
                            effects = if (replace) freshFx else p.effects + freshFx,
                            colorGrade = if (applyGrade && preset.colorGrade != null) preset.colorGrade else p.colorGrade
                        )
                    }
                } else {
                    if (project.layers.none { it.id == targetLayerId }) return err("Layer not found: $targetLayerId")
                    updateLayer(targetLayerId) { l -> l.copy(effects = if (replace) freshFx else l.effects + freshFx) }
                    if (applyGrade && preset.colorGrade != null) updateColorGrade { preset.colorGrade }
                }
                pulseMcpCursor(0.50f, 0.30f, "MCP · Preset", preset.label)
                JSONObject().put("ok", true).put("preset", preset.id).put("appliedEffects", encodeEffectsArray(freshFx))
            }
            // ---- Captions ----
            "list_captions" -> encodeCaptionsResource(project)
            "generate_captions_whisper" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val layer = project.layers.find { it.id == targetId }
                val uri = layer?.mediaUri
                if (layer == null || uri.isNullOrBlank()) err("Select or specify a VIDEO/AUDIO layerId with mediaUri")
                else {
                    val cfg = _captionSettings.value.let { base ->
                        base.copy(
                            whisperServerUrl = args.optString("serverUrl", base.whisperServerUrl).ifBlank { base.whisperServerUrl },
                            language = args.optString("language", base.language).ifBlank { base.language },
                            wordsPerCaption = if (args.has("wordsPerCaption")) args.optInt("wordsPerCaption", base.wordsPerCaption).coerceIn(1, 10) else base.wordsPerCaption,
                            positionY = if (args.has("positionY")) args.optDouble("positionY").toFloat().coerceIn(-0.9f, 0.9f) else base.positionY,
                            scale = if (args.has("scale")) args.optDouble("scale").toFloat().coerceIn(0.35f, 2.4f) else base.scale,
                            uppercase = if (args.has("uppercase")) args.optBoolean("uppercase", base.uppercase) else base.uppercase,
                            animPreset = if (args.has("animPreset")) {
                                runCatching { CaptionAnimPreset.valueOf(args.optString("animPreset").uppercase()) }.getOrDefault(base.animPreset)
                            } else base.animPreset
                        )
                    }
                    _captionSettings.value = cfg
                    val wav = WhisperCaptionEngine.extractWav16kMono(app, uri, layer.durationMs)
                    if (wav == null) err("No decodable audio track in ${layer.name}")
                    else {
                        val res = WhisperCaptionEngine.transcribeWithWhisperServer(cfg.whisperServerUrl, wav, cfg.language, layer.startMs, cfg.wordsPerCaption)
                        res.fold(
                            onSuccess = { segs ->
                                val created = commitCaptionSegments(segs, cfg, "MCP whisper.cpp")
                                JSONObject().put("ok", true).put("createdCount", created.size).put("layerIds", JSONArray(created.map { it.id }))
                            },
                            onFailure = { e -> err(e.localizedMessage ?: "whisper.cpp server error") }
                        )
                    }
                }
            }
            "import_captions_srt" -> {
                val content = args.optString("content")
                if (content.isBlank()) err("content (SRT/VTT text) is required")
                else {
                    val cfg = _captionSettings.value.let { base ->
                        base.copy(
                            wordsPerCaption = if (args.has("wordsPerCaption")) args.optInt("wordsPerCaption", base.wordsPerCaption).coerceIn(1, 10) else base.wordsPerCaption,
                            positionY = if (args.has("positionY")) args.optDouble("positionY").toFloat().coerceIn(-0.9f, 0.9f) else base.positionY,
                            scale = if (args.has("scale")) args.optDouble("scale").toFloat().coerceIn(0.35f, 2.4f) else base.scale,
                            uppercase = if (args.has("uppercase")) args.optBoolean("uppercase", base.uppercase) else base.uppercase,
                            animPreset = if (args.has("animPreset")) {
                                runCatching { CaptionAnimPreset.valueOf(args.optString("animPreset").uppercase()) }.getOrDefault(base.animPreset)
                            } else base.animPreset
                        )
                    }
                    _captionSettings.value = cfg
                    val overrideStart = if (args.has("layerStartMs")) args.optLong("layerStartMs", 0L) else null
                    val created = importCaptionsFromSrt(content, overrideStart)
                    JSONObject().put("ok", true).put("createdCount", created)
                }
            }
            "create_captions_batch" -> {
                val segArr = args.optJSONArray("segments")
                if (segArr == null || segArr.length() == 0) err("segments array [{startMs, endMs, text}] is required")
                else {
                    val cfg = _captionSettings.value.let { base ->
                        base.copy(
                            positionY = if (args.has("positionY")) args.optDouble("positionY").toFloat().coerceIn(-0.9f, 0.9f) else base.positionY,
                            scale = if (args.has("scale")) args.optDouble("scale").toFloat().coerceIn(0.35f, 2.4f) else base.scale,
                            uppercase = if (args.has("uppercase")) args.optBoolean("uppercase", base.uppercase) else base.uppercase,
                            animPreset = if (args.has("animPreset")) {
                                runCatching { CaptionAnimPreset.valueOf(args.optString("animPreset").uppercase()) }.getOrDefault(base.animPreset)
                            } else base.animPreset
                        )
                    }
                    _captionSettings.value = cfg
                    val segments = (0 until segArr.length()).mapNotNull { i ->
                        val s = segArr.optJSONObject(i) ?: return@mapNotNull null
                        val txt = s.optString("text").trim()
                        if (txt.isEmpty()) return@mapNotNull null
                        val st = s.optLong("startMs", 0L).coerceAtLeast(0L)
                        val en = s.optLong("endMs", st + 1500L).coerceAtLeast(st + 250L)
                        CaptionSegment(startMs = st, endMs = en, text = txt)
                    }
                    val created = commitCaptionSegments(segments, cfg, "MCP batch")
                    JSONObject().put("ok", true).put("createdCount", created.size).put("layerIds", JSONArray(created.map { it.id }))
                }
            }
            "style_all_captions" -> {
                val cfg = _captionSettings.value.let { base ->
                    base.copy(
                        positionY = if (args.has("positionY")) args.optDouble("positionY").toFloat().coerceIn(-0.9f, 0.9f) else base.positionY,
                        scale = if (args.has("scale")) args.optDouble("scale").toFloat().coerceIn(0.35f, 2.4f) else base.scale,
                        uppercase = if (args.has("uppercase")) args.optBoolean("uppercase", base.uppercase) else base.uppercase,
                        animPreset = if (args.has("animPreset")) {
                            runCatching { CaptionAnimPreset.valueOf(args.optString("animPreset").uppercase()) }.getOrDefault(base.animPreset)
                        } else base.animPreset
                    )
                }
                _captionSettings.value = cfg
                val accent = if (args.has("accentTone")) ColorUtil.parseColorArgb(args.get("accentTone")) ?: return err("Invalid accentTone color") else null
                val (fxParsed, fxErr) = parseStrictEnum<EffectType>(args, "effectType")
                if (fxErr != null) return err(fxErr)
                val count = styleAllCaptions(cfg, accent, fxParsed)
                JSONObject().put("ok", true).put("styledCount", count)
            }
            "clear_captions" -> JSONObject().put("ok", true).put("removedCount", clearAllCaptions())
            // ---- Keyframes, Speed Curves & TRUE Color Animation ----
            "add_keyframe" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                if (project.layers.none { it.id == targetId }) return err("Layer not found: $targetId")
                val (propParsed, pErr) = parseStrictEnum<AnimatableProperty>(args, "property")
                if (pErr != null) return err(pErr)
                val (easeParsed, eErr) = parseStrictEnum<EasingType>(args, "easing")
                if (eErr != null) return err(eErr)
                val prop = propParsed ?: AnimatableProperty.ROTATION
                val timeMs = args.optLong("timeMs", _playheadMs.value).coerceAtLeast(0L)
                val value = args.optDouble("value", 0.0).toFloat()
                val easing = easeParsed ?: EasingType.BEZIER
                pulseMcpCursor(0.50f, 0.72f, "MCP · + Keyframe", "${prop.shortLabel} = ${"%.2f".format(value)}")
                seekTo(timeMs)
                mutateProject(immediateSave = true) { p ->
                    val updatedLayers = p.layers.map { l -> if (l.id != targetId) l else upsertKeyframeOnLayer(l, prop, timeMs, value, easing) }
                    val maxEnd = updatedLayers.maxOfOrNull { it.startMs + it.durationMs } ?: p.durationMs
                    p.copy(durationMs = maxOf(p.durationMs, maxEnd), layers = updatedLayers)
                }
                JSONObject().put("ok", true).put("layerId", targetId).put("property", prop.name).put("timeMs", timeMs).put("value", value.toDouble())
            }
            "remove_keyframe" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val kfId = args.optString("keyframeId")
                deleteKeyframe(targetId, kfId)
                JSONObject().put("ok", true).put("removed", kfId)
            }
            "set_speed_curve" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val kfId = args.optString("keyframeId")
                val curve = BezierCurve(
                    x1 = args.optDouble("x1", 0.22).toFloat().coerceIn(0f, 1f),
                    y1 = args.optDouble("y1", 1.0).toFloat().coerceIn(-0.6f, 1.8f),
                    x2 = args.optDouble("x2", 0.36).toFloat().coerceIn(0f, 1f),
                    y2 = args.optDouble("y2", 1.0).toFloat().coerceIn(-0.6f, 1.8f)
                )
                updateKeyframeEasing(targetId, kfId, EasingType.BEZIER, curve)
                JSONObject().put("ok", true).put("curve", JSONArray(listOf(curve.x1, curve.y1, curve.x2, curve.y2)))
            }
            "set_color_keyframe" -> {
                val layerOrBg = args.optString("layerId", "background").trim().ifBlank { "background" }
                val colorTarget = args.optString("target", "gradient_stop:0").trim().ifBlank { "gradient_stop:0" }
                val timeMs = args.optLong("timeMs", 0L).coerceAtLeast(0L)
                val colorArgb = ColorUtil.parseColorArgb(args.opt("color")) ?: return err("color is required (#RRGGBB, #AARRGGBB, or ARGB integer)")
                val (easeParsed, eErr) = parseStrictEnum<EasingType>(args, "easing")
                if (eErr != null) return err(eErr)
                val (interpParsed, iErr) = parseStrictEnum<ColorInterpolation>(args, "interpolation")
                if (iErr != null) return err(iErr)
                val newKf = ColorKeyframe(
                    target = colorTarget,
                    timeMs = timeMs,
                    colorArgb = colorArgb,
                    easing = easeParsed ?: EasingType.LINEAR,
                    interpolation = interpParsed ?: ColorInterpolation.RGB
                )
                if (layerOrBg.equals("background", ignoreCase = true) || layerOrBg.equals("master", ignoreCase = true)) {
                    mutateProject(immediateSave = true) { p ->
                        val filtered = p.backgroundColorKeyframes.filterNot { it.target == colorTarget && kotlin.math.abs(it.timeMs - timeMs) <= 20L }
                        p.copy(backgroundColorKeyframes = (filtered + newKf).sortedBy { it.timeMs })
                    }
                } else {
                    if (project.layers.none { it.id == layerOrBg }) return err("Layer not found: $layerOrBg")
                    mutateProject(immediateSave = true) { p ->
                        p.copy(layers = p.layers.map { l ->
                            if (l.id != layerOrBg) l else {
                                val filtered = l.colorKeyframes.filterNot { it.target == colorTarget && kotlin.math.abs(it.timeMs - timeMs) <= 20L }
                                l.copy(colorKeyframes = (filtered + newKf).sortedBy { it.timeMs })
                            }
                        })
                    }
                }
                pulseMcpCursor(0.50f, 0.30f, "MCP · Color Key", "${ColorUtil.formatHex(colorArgb)} @ ${timeMs}ms")
                JSONObject().put("ok", true).put("keyframeId", newKf.id).put("layerId", layerOrBg).put("target", colorTarget).put("timeMs", timeMs).put("color", ColorUtil.formatHex(colorArgb))
            }
            "remove_color_keyframe" -> {
                val layerOrBg = args.optString("layerId", "background").trim()
                val kfId = args.optString("keyframeId").trim()
                if (layerOrBg.equals("background", ignoreCase = true) || layerOrBg.equals("master", ignoreCase = true)) {
                    mutateProject(immediateSave = true) { p -> p.copy(backgroundColorKeyframes = p.backgroundColorKeyframes.filterNot { it.id == kfId }) }
                } else {
                    mutateProject(immediateSave = true) { p ->
                        p.copy(layers = p.layers.map { l ->
                            if (l.id != layerOrBg) l else l.copy(colorKeyframes = l.colorKeyframes.filterNot { it.id == kfId })
                        })
                    }
                }
                JSONObject().put("ok", true).put("removed", kfId)
            }
            "set_effect_keyframe" -> {
                val fxId = args.optString("effectId").trim()
                val targetRaw = args.optString("target", "master").trim()
                val targetLayerId = if (targetRaw.isBlank() || targetRaw.equals("master", ignoreCase = true)) null else targetRaw
                val (paramParsed, pErr) = parseStrictEnum<EffectParamKey>(args, "param")
                if (pErr != null || paramParsed == null) return err(pErr ?: "param is required")
                val timeMs = args.optLong("timeMs", 0L).coerceAtLeast(0L)
                val (easeParsed, eErr) = parseStrictEnum<EasingType>(args, "easing")
                if (eErr != null) return err(eErr)
                val (interpParsed, iErr) = parseStrictEnum<ColorInterpolation>(args, "interpolation")
                if (iErr != null) return err(iErr)
                val isColor = paramParsed == EffectParamKey.COLOR_A || paramParsed == EffectParamKey.COLOR_B
                val colVal = if (isColor) ColorUtil.parseColorArgb(args.opt("color")) ?: return err("color is required for $paramParsed") else 0xFFFFFFFF
                val scalarVal = if (!isColor) {
                    if (!args.has("value")) return err("value (0..1) is required for $paramParsed")
                    args.optDouble("value").toFloat().coerceIn(0f, 1f)
                } else 0f
                val kf = EffectKeyframe(
                    param = paramParsed,
                    timeMs = timeMs,
                    value = scalarVal,
                    colorArgb = colVal,
                    easing = easeParsed ?: EasingType.LINEAR,
                    interpolation = interpParsed ?: ColorInterpolation.RGB
                )
                val found = if (targetLayerId == null) project.effects.any { it.id == fxId }
                else project.layers.find { it.id == targetLayerId }?.effects?.any { it.id == fxId } == true
                if (!found) return err("Effect $fxId not found on ${targetLayerId ?: "master"}")
                updateEffect(targetLayerId, fxId) { fx ->
                    val filtered = fx.keyframes.filterNot { it.param == paramParsed && kotlin.math.abs(it.timeMs - timeMs) <= 20L }
                    fx.copy(keyframes = (filtered + kf).sortedBy { it.timeMs })
                }
                JSONObject().put("ok", true).put("keyframeId", kf.id).put("effectId", fxId).put("param", paramParsed.name).put("timeMs", timeMs)
            }
            "set_grade_keyframe" -> {
                val (propParsed, pErr) = parseStrictEnum<GradeAnimProperty>(args, "property")
                if (pErr != null || propParsed == null) return err(pErr ?: "property is required")
                val (easeParsed, eErr) = parseStrictEnum<EasingType>(args, "easing")
                if (eErr != null) return err(eErr)
                val timeMs = args.optLong("timeMs", 0L).coerceAtLeast(0L)
                val value = args.optDouble("value").toFloat().coerceIn(propParsed.minValue, propParsed.maxValue)
                val kf = GradeKeyframe(property = propParsed, timeMs = timeMs, value = value, easing = easeParsed ?: EasingType.LINEAR)
                mutateProject(immediateSave = true) { p ->
                    val filtered = p.gradeKeyframes.filterNot { it.property == propParsed && kotlin.math.abs(it.timeMs - timeMs) <= 20L }
                    p.copy(gradeKeyframes = (filtered + kf).sortedBy { it.timeMs })
                }
                JSONObject().put("ok", true).put("keyframeId", kf.id).put("property", propParsed.name).put("timeMs", timeMs).put("value", value.toDouble())
            }
            "set_palette_animation" -> {
                val targetRaw = args.optString("target", "background").trim().ifBlank { "background" }
                val stopIdx = args.optInt("stopIndex", 0).coerceAtLeast(0)
                val colorsArr = args.optJSONArray("colors") ?: return err("colors array is required")
                if (colorsArr.length() < 2) return err("colors array must contain at least 2 colors")
                val parsedColors = mutableListOf<Long>()
                for (i in 0 until colorsArr.length()) {
                    val c = ColorUtil.parseColorArgb(colorsArr.opt(i)) ?: return err("colors[$i] is not a valid color")
                    parsedColors.add(c)
                }
                val startMs = args.optLong("startMs", 0L).coerceAtLeast(0L)
                val endMs = args.optLong("endMs", project.durationMs).coerceAtLeast(startMs + 100L)
                val (interpParsed, iErr) = parseStrictEnum<ColorInterpolation>(args, "interpolation")
                if (iErr != null) return err(iErr)
                val (easeParsed, eErr) = parseStrictEnum<EasingType>(args, "easing")
                if (eErr != null) return err(eErr)
                val track = "gradient_stop:$stopIdx"
                val newKfs = parsedColors.mapIndexed { idx, col ->
                    val t = startMs + ((endMs - startMs) * idx) / (parsedColors.size - 1)
                    ColorKeyframe(target = track, timeMs = t, colorArgb = col, easing = easeParsed ?: EasingType.LINEAR, interpolation = interpParsed ?: ColorInterpolation.HSV)
                }
                if (targetRaw.equals("background", ignoreCase = true) || targetRaw.equals("master", ignoreCase = true)) {
                    mutateProject(immediateSave = true) { p ->
                        p.copy(backgroundColorKeyframes = (p.backgroundColorKeyframes.filterNot { it.target == track } + newKfs).sortedBy { it.timeMs })
                    }
                } else {
                    if (project.layers.none { it.id == targetRaw }) return err("Layer not found: $targetRaw")
                    mutateProject(immediateSave = true) { p ->
                        p.copy(layers = p.layers.map { l ->
                            if (l.id != targetRaw) l else l.copy(colorKeyframes = (l.colorKeyframes.filterNot { it.target == track } + newKfs).sortedBy { it.timeMs })
                        })
                    }
                }
                pulseMcpCursor(0.50f, 0.30f, "MCP · Palette Anim", "${parsedColors.size} colors")
                JSONObject().put("ok", true).put("target", targetRaw).put("track", track).put("keyframeCount", newKfs.size)
            }
            // ---- Color Grading & Gradient Fixes ----
            "set_color_grade" -> {
                val shTint = if (args.has("shadowTint")) ColorUtil.parseColorArgb(args.get("shadowTint")) ?: return err("Invalid shadowTint") else null
                val hiTint = if (args.has("highlightTint")) ColorUtil.parseColorArgb(args.get("highlightTint")) ?: return err("Invalid highlightTint") else null
                pulseMcpCursor(0.52f, 0.28f, "MCP · color_grade", "Composite grade updated")
                mutateProject(immediateSave = true) { p ->
                    val c = p.colorGrade
                    p.copy(colorGrade = c.copy(
                        exposure = if (args.has("exposure")) args.optDouble("exposure").toFloat().coerceIn(-1f, 1f) else c.exposure,
                        contrast = if (args.has("contrast")) args.optDouble("contrast").toFloat().coerceIn(0.2f, 2.4f) else c.contrast,
                        highlights = if (args.has("highlights")) args.optDouble("highlights").toFloat().coerceIn(-1f, 1f) else c.highlights,
                        shadows = if (args.has("shadows")) args.optDouble("shadows").toFloat().coerceIn(-1f, 1f) else c.shadows,
                        grain = if (args.has("grain")) args.optDouble("grain").toFloat().coerceIn(0f, 1f) else c.grain,
                        vignette = if (args.has("vignette")) args.optDouble("vignette").toFloat().coerceIn(0f, 1f) else c.vignette,
                        saturation = if (args.has("saturation")) args.optDouble("saturation").toFloat().coerceIn(0f, 2.5f) else c.saturation,
                        vibrance = if (args.has("vibrance")) args.optDouble("vibrance").toFloat().coerceIn(-1f, 1f) else c.vibrance,
                        temperature = if (args.has("temperature")) args.optDouble("temperature").toFloat().coerceIn(-1f, 1f) else c.temperature,
                        tint = if (args.has("tint")) args.optDouble("tint").toFloat().coerceIn(-1f, 1f) else c.tint,
                        fade = if (args.has("fade")) args.optDouble("fade").toFloat().coerceIn(0f, 0.8f) else c.fade,
                        monochrome = if (args.has("monochrome")) args.optBoolean("monochrome") else c.monochrome,
                        lift = if (args.has("lift")) args.optDouble("lift").toFloat().coerceIn(-0.5f, 0.5f) else c.lift,
                        gamma = if (args.has("gamma")) args.optDouble("gamma").toFloat().coerceIn(0.25f, 2.5f) else c.gamma,
                        gain = if (args.has("gain")) args.optDouble("gain").toFloat().coerceIn(0.25f, 2.5f) else c.gain,
                        shadowTintArgb = shTint ?: c.shadowTintArgb,
                        highlightTintArgb = hiTint ?: c.highlightTintArgb,
                        splitToneBalance = if (args.has("splitToneBalance")) args.optDouble("splitToneBalance").toFloat().coerceIn(0f, 1f) else c.splitToneBalance,
                        lutPreset = if (args.has("lutPreset")) args.optString("lutPreset").ifBlank { null } else c.lutPreset
                    ))
                }
                val updated = _activeProject.value?.colorGrade ?: project.colorGrade
                JSONObject().put("ok", true).put("colorGrade", ProjectJsonCodec.encodeColorGrade(updated))
            }
            "reset_color_grade" -> {
                mutateProject(immediateSave = true) { it.copy(colorGrade = ColorGrade(), gradeKeyframes = emptyList()) }
                JSONObject().put("ok", true).put("colorGrade", ProjectJsonCodec.encodeColorGrade(ColorGrade()))
            }
            "set_gradient" -> {
                val rawTarget = args.optString("target").ifBlank { args.optString("layerId").ifBlank { _selectedLayerId.value ?: "background" } }
                val (modeParsed, modeErr) = parseStrictEnum<GradientMode>(args, "mode")
                if (modeErr != null) return err(modeErr)
                val (cxVal, cxErr) = parseStrictRange(args, "centerX", 0.0, 1.0)
                if (cxErr != null) return err(cxErr)
                val (cyVal, cyErr) = parseStrictRange(args, "centerY", 0.0, 1.0)
                if (cyErr != null) return err(cyErr)
                val (radVal, radErr) = parseStrictRange(args, "radiusScale", 0.1, 4.0)
                if (radErr != null) return err(radErr)

                val parsedStops: List<GradientStop>? = if (args.has("stops")) {
                    val arr = args.optJSONArray("stops") ?: return err("stops must be an array of {position, color}")
                    val res = ColorUtil.parseGradientStops(arr)
                    res.getOrElse { return err(it.message ?: "Invalid stops array") }
                } else null

                val isBg = rawTarget.equals("background", ignoreCase = true) || rawTarget.equals("master", ignoreCase = true)
                if (!isBg && project.layers.none { it.id == rawTarget }) {
                    return err("Target layer not found: $rawTarget")
                }

                fun applyGrad(cur: GradientConfig): GradientConfig = cur.copy(
                    mode = modeParsed ?: cur.mode,
                    angleDeg = if (args.has("angleDeg")) args.optDouble("angleDeg").toFloat() else cur.angleDeg,
                    centerX = cxVal ?: cur.centerX,
                    centerY = cyVal ?: cur.centerY,
                    radiusScale = radVal ?: cur.radiusScale,
                    sweepStartDeg = if (args.has("sweepStartDeg")) args.optDouble("sweepStartDeg").toFloat() else cur.sweepStartDeg,
                    sweepEndDeg = if (args.has("sweepEndDeg")) args.optDouble("sweepEndDeg").toFloat() else cur.sweepEndDeg,
                    stops = parsedStops ?: cur.stops
                )

                val updatedGrad: GradientConfig
                if (isBg) {
                    updatedGrad = applyGrad(project.backgroundGradient)
                    mutateProject(immediateSave = true) { p -> p.copy(backgroundGradient = updatedGrad) }
                } else {
                    val targetLayer = project.layers.first { it.id == rawTarget }
                    updatedGrad = applyGrad(targetLayer.gradient)
                    updateLayer(rawTarget) { l -> l.copy(gradient = updatedGrad) }
                }
                pulseMcpCursor(0.50f, 0.30f, "MCP · gradient", "${updatedGrad.mode.label} · ${updatedGrad.stops.size} stops")
                JSONObject().put("ok", true).put("target", if (isBg) "background" else rawTarget).put("gradient", ProjectJsonCodec.encodeGradient(updatedGrad))
            }
            // ---- Node Graph Fixes (Preserves paramValue & Stacks Duplicate Nodes!) ----
            "add_effect_node" -> {
                val (typeParsed, typeErr) = parseStrictEnum<NodeType>(args, "nodeType")
                if (typeErr != null || typeParsed == null) return err(typeErr ?: "nodeType is required")
                val (pvVal, pvErr) = parseStrictRange(args, "paramValue", 0.0, 1.0)
                if (pvErr != null) return err(pvErr)
                val customTitle = args.optString("title", "").ifBlank { typeParsed.label }
                val bypassed = args.optBoolean("bypassed", false)
                val autoConnect = args.optBoolean("autoConnect", true)
                val offset = (project.nodes.size % 5) * 32f
                val node = EffectNode(
                    type = typeParsed,
                    title = customTitle,
                    x = 180f + offset,
                    y = 110f + offset * 0.7f,
                    paramValue = pvVal ?: typeParsed.defaultParam,
                    bypassed = bypassed
                )
                mutateProject(immediateSave = true) { p ->
                    val nextNodes = p.nodes + node
                    var nextConns = p.nodeConnections
                    if (autoConnect && typeParsed != NodeType.MEDIA_INPUT && typeParsed != NodeType.OUTPUT) {
                        val outNode = p.nodes.firstOrNull { it.type == NodeType.OUTPUT }
                        val inNode = p.nodes.firstOrNull { it.type == NodeType.MEDIA_INPUT }
                        if (outNode != null) {
                            val intoOut = p.nodeConnections.lastOrNull { it.toNodeId == outNode.id }
                            if (intoOut != null) {
                                nextConns = nextConns.filterNot { it.id == intoOut.id } +
                                    NodeConnection(fromNodeId = intoOut.fromNodeId, toNodeId = node.id) +
                                    NodeConnection(fromNodeId = node.id, toNodeId = outNode.id)
                            } else if (inNode != null) {
                                nextConns = nextConns +
                                    NodeConnection(fromNodeId = inNode.id, toNodeId = node.id) +
                                    NodeConnection(fromNodeId = node.id, toNodeId = outNode.id)
                            }
                        }
                    }
                    p.copy(nodes = nextNodes, nodeConnections = nextConns)
                }
                _selectedNodeId.value = node.id
                pulseMcpCursor(0.62f, 0.68f, "MCP · + Node", "${node.title} (${"%.2f".format(node.paramValue)})")
                JSONObject().put("ok", true).put("nodeId", node.id).put("type", node.type.name).put("title", node.title).put("paramValue", node.paramValue.toDouble()).put("bypassed", node.bypassed)
            }
            "update_node" -> {
                val nodeId = args.optString("nodeId").ifBlank { _selectedNodeId.value ?: "" }
                if (project.nodes.none { it.id == nodeId }) return err("Node not found: $nodeId")
                val (pvVal, pvErr) = parseStrictRange(args, "paramValue", 0.0, 1.0)
                if (pvErr != null) return err(pvErr)
                pulseMcpCursor(0.54f, 0.68f, "MCP · update_node", nodeId.take(8))
                mutateProject(immediateSave = true) { p ->
                    p.copy(nodes = p.nodes.map { n ->
                        if (n.id != nodeId) n else n.copy(
                            title = if (args.has("title")) args.optString("title", n.title).ifBlank { n.title } else n.title,
                            paramValue = pvVal ?: n.paramValue,
                            bypassed = if (args.has("bypassed")) args.optBoolean("bypassed", n.bypassed) else n.bypassed
                        )
                    })
                }
                val updated = _activeProject.value?.nodes?.find { it.id == nodeId }
                JSONObject().put("ok", true).put("nodeId", nodeId).put("paramValue", updated?.paramValue?.toDouble() ?: 0.0).put("bypassed", updated?.bypassed ?: false)
            }
            "delete_node" -> {
                val nodeId = args.optString("nodeId").ifBlank { _selectedNodeId.value ?: "" }
                if (project.nodes.none { it.id == nodeId }) return err("Node not found: $nodeId")
                pulseMcpCursor(0.84f, 0.68f, "MCP · delete_node", nodeId.take(8))
                deleteNode(nodeId)
                JSONObject().put("ok", true).put("deletedNodeId", nodeId)
            }
            "connect_nodes" -> {
                val fromId = args.optString("fromNodeId").trim()
                val toId = args.optString("toNodeId").trim()
                if (project.nodes.none { it.id == fromId }) return err("fromNodeId not found: $fromId")
                if (project.nodes.none { it.id == toId }) return err("toNodeId not found: $toId")
                if (fromId == toId) return err("Cannot connect a node to itself")
                pulseMcpCursor(0.52f, 0.72f, "MCP · connect_nodes", "Wiring graph")
                toggleNodeConnection(fromId, toId)
                JSONObject().put("ok", true).put("from", fromId).put("to", toId)
            }
            "seek_playhead" -> {
                val t = args.optLong("timeMs", 0L).coerceAtLeast(0L)
                pulseMcpCursor(0.50f, 0.56f, "MCP · seek", KeyframeEngine.formatTimecode(t, project.fps))
                seekTo(t)
                JSONObject().put("ok", true).put("playheadMs", _playheadMs.value)
            }
            "trigger_export" -> {
                val (resParsed, resErr) = parseStrictEnum<ExportResolution>(args, "resolution")
                if (resErr != null) return err(resErr)
                val (qParsed, qErr) = parseStrictEnum<ExportQualityMode>(args, "qualityMode")
                if (qErr != null) return err(qErr)
                val res = resParsed ?: ExportResolution.FHD_1080
                val fps = if (args.has("fps")) {
                    val f = args.optInt("fps", -1)
                    if (f !in 24..60) return err("fps must be 24..60")
                    f
                } else project.fps.coerceIn(24, 60)
                val cfg = ExportConfig(
                    resolution = res,
                    fps = fps,
                    bitrateMbps = if (args.has("bitrateMbps")) args.optInt("bitrateMbps", res.bitrateMbps).coerceIn(2, 60) else res.bitrateMbps,
                    crf = if (args.has("crf")) args.optInt("crf", 20).coerceIn(0, 51) else null,
                    qualityMode = qParsed ?: ExportQualityMode.VBR,
                    loopCount = if (args.has("loopCount")) args.optInt("loopCount", 1).coerceIn(1, 5) else 1,
                    includeGrainOverlay = if (args.has("includeGrainOverlay")) args.optBoolean("includeGrainOverlay", true) else true
                )
                updateExportConfig { cfg }
                val job = startExportJobAsync(cfg) ?: return err("Failed to enqueue export job")
                pulseMcpCursor(0.86f, 0.08f, "MCP · export", "${job.width}×${job.height} · ${fps}fps")
                ExportJobManager.toJson(job).put("ok", true).put("resolution", res.badge)
            }
            else -> err("Unknown tool: $toolName")
        }

        if (!response.optBoolean("isError", false) && toolName in mutatingTools) {
            persistProjectNow()
        }
        return response
    }

    override fun onCleared() {
        super.onCleared()
        stopPlayback()
        previewAudio.releaseAll()
        VideoPreviewDecoder.releaseAll()
        // Keep MCP server & running background exports alive only when actively needed
        if (!ExportJobManager.hasActiveJob(getApplication())) {
            mcpServer.stop()
        }
    }
}
