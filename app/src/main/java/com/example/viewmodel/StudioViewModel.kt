package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.GrainCutDatabase
import com.example.data.ProjectJsonCodec
import com.example.data.ProjectRepository
import com.example.engine.LocalMcpServer
import com.example.engine.MediaImportHelper
import com.example.engine.VideoExportEngine
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    private val _mcpState = MutableStateFlow(McpServerState())
    val mcpState: StateFlow<McpServerState> = _mcpState.asStateFlow()

    private val _mcpCursor = MutableStateFlow(McpAgentCursorState())
    val mcpCursor: StateFlow<McpAgentCursorState> = _mcpCursor.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _bitmapCache = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val bitmapCache: StateFlow<Map<String, Bitmap>> = _bitmapCache.asStateFlow()

    private val undoStack = ArrayDeque<VideoProject>()
    private val redoStack = ArrayDeque<VideoProject>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var playbackJob: Job? = null
    private var saveJob: Job? = null
    private var cursorHideJob: Job? = null

    private val mcpServer = LocalMcpServer(
        scope = viewModelScope,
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
        }
    )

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
    }

    fun closeEditor() {
        stopPlayback()
        _activeProject.value?.let { proj ->
            viewModelScope.launch { repo.save(proj) }
        }
        _screen.value = AppScreen.MainMenu
    }

    fun createNewProject(title: String, aspect: AspectRatioPreset, fps: Int) {
        val id = UUID.randomUUID().toString()
        val inNode = EffectNode("n_in_${id.take(4)}", NodeType.MEDIA_INPUT, "Source Feed", 36f, 92f, 1f)
        val grNode = EffectNode("n_gr_${id.take(4)}", NodeType.COLOR_GRADE, "Film Grade", 215f, 92f, 0.56f)
        val gnNode = EffectNode("n_gn_${id.take(4)}", NodeType.FILM_GRAIN, "35mm Grain", 390f, 92f, 0.35f)
        val outNode = EffectNode("n_out_${id.take(4)}", NodeType.OUTPUT, "Master Out", 565f, 92f, 1f)

        // Open-ended initial span; grows dynamically to fit any imported media, layer, or keyframe duration.
        val initialSpanMs = 6000L
        val starterShape = EditorLayer(
            name = "Hero Prism",
            type = LayerType.SHAPE,
            startMs = 0L,
            durationMs = initialSpanMs,
            zIndex = 0,
            shape = ShapeProperties(shapeType = ShapeType.DIAMOND, widthRatio = 0.36f, heightRatio = 0.36f),
            gradient = GradientConfig(
                mode = GradientMode.LINEAR,
                angleDeg = 42f,
                stops = listOf(GradientStop(0f, 0xFFECEBE6), GradientStop(1f, 0xFF2B2B30))
            ),
            keyframes = listOf(
                Keyframe(property = AnimatableProperty.ROTATION, timeMs = 0L, value = 0f, easing = EasingType.BEZIER, curve = BezierCurve(0.22f, 1f, 0.36f, 1f)),
                Keyframe(property = AnimatableProperty.ROTATION, timeMs = initialSpanMs, value = 180f, easing = EasingType.BEZIER, curve = BezierCurve(0.22f, 1f, 0.36f, 1f))
            )
        )

        val project = VideoProject(
            id = id,
            title = title.trim().ifBlank { "Untitled Cut" },
            aspectRatio = aspect,
            fps = fps.coerceIn(24, 60),
            durationMs = initialSpanMs,
            thumbnailResName = if (projects.value.size % 2 == 0) "img_clip_kinetic" else "img_clip_noir",
            layers = listOf(starterShape),
            nodes = listOf(inNode, grNode, gnNode, outNode),
            nodeConnections = listOf(
                NodeConnection(fromNodeId = inNode.id, toNodeId = grNode.id),
                NodeConnection(fromNodeId = grNode.id, toNodeId = gnNode.id),
                NodeConnection(fromNodeId = gnNode.id, toNodeId = outNode.id)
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

    private fun mutateProject(recordHistory: Boolean = true, transform: (VideoProject) -> VideoProject) {
        val current = _activeProject.value ?: return
        val next = transform(current)
        if (next == current) return
        if (recordHistory) {
            undoStack.addLast(current)
            if (undoStack.size > 40) undoStack.removeFirst()
            redoStack.clear()
            updateHistoryFlags()
        }
        _activeProject.value = next
        scheduleSave(next)
    }

    private fun scheduleSave(project: VideoProject) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(350L)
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
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch {
            var lastNs = System.nanoTime()
            while (_isPlaying.value) {
                delay(16L) // ~60fps frame step
                val nowNs = System.nanoTime()
                val dtMs = ((nowNs - lastNs) / 1_000_000L).coerceIn(1L, 64L)
                lastNs = nowNs
                val dur = _activeProject.value?.durationMs ?: 5000L
                val next = _playheadMs.value + dtMs
                if (next >= dur) {
                    if (_isLooping.value) {
                        _playheadMs.value = 0L
                    } else {
                        _playheadMs.value = dur
                        _isPlaying.value = false
                    }
                } else {
                    _playheadMs.value = next
                }
            }
        }
    }

    private fun stopPlayback() {
        _isPlaying.value = false
        playbackJob?.cancel()
        playbackJob = null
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
            showToast("Imported ${info.layerType.label}: ${info.displayName}")
        }
    }

    private fun warmBitmapsFor(project: VideoProject) {
        project.layers.forEach(::warmBitmapsFor)
    }

    private fun warmBitmapsFor(layer: EditorLayer) {
        if (layer.type == LayerType.SHAPE || layer.type == LayerType.TEXT || layer.type == LayerType.AUDIO) return
        val existing = _bitmapCache.value[layer.id]
        if (existing != null && !existing.isRecycled) return
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = when {
                layer.mediaUri != null -> MediaImportHelper.loadBitmapForUri(getApplication(), layer.mediaUri)
                layer.drawableResName != null -> MediaImportHelper.loadBitmapForDrawable(getApplication(), layer.drawableResName)
                else -> null
            }
            if (bmp != null) {
                _bitmapCache.update { it + (layer.id to bmp) }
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
        val id = _selectedLayerId.value ?: return
        updateLayer(id, recordHistory = false) { it.copy(gradient = transform(it.gradient)) }
    }

    fun updateSelectedLayerShape(transform: (ShapeProperties) -> ShapeProperties) {
        val id = _selectedLayerId.value ?: return
        updateLayer(id, recordHistory = false) { it.copy(shape = transform(it.shape)) }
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

    // ---- Export ----

    fun updateExportConfig(transform: (ExportConfig) -> ExportConfig) {
        _exportConfig.update(transform)
    }

    fun resetExportState() {
        _exportState.value = ExportState.Idle
    }

    fun startExport() {
        val project = _activeProject.value ?: return
        val cfg = _exportConfig.value
        stopPlayback()
        _exportState.value = ExportState.Rendering(0f, 0, ((project.durationMs / 1000.0) * cfg.fps).toInt().coerceAtLeast(1), "Initializing encoder...")
        viewModelScope.launch {
            val result = VideoExportEngine.exportToMp4(getApplication(), project, cfg) { progress ->
                _exportState.value = progress
            }
            _exportState.value = result
        }
    }

    // ---- Local MCP Server (User-connected external AI agents) ----

    fun toggleMcpServer() {
        val s = _mcpState.value
        if (s.running) {
            mcpServer.stop()
            _mcpState.update { it.copy(running = false, activeConnections = 0) }
        } else {
            mcpServer.start(s.port, s.bindAllInterfaces, s.authRequired, s.bearerToken)
            _mcpState.update { it.copy(running = true, lastError = null) }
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

    private fun readMcpResource(uri: String): JSONObject {
        val project = _activeProject.value ?: return JSONObject().put("error", "No project open")
        return when (uri) {
            "graincut://project/state" -> ProjectJsonCodec.toJson(project)
            "graincut://timeline/keyframes" -> JSONObject().apply {
                put("playheadMs", _playheadMs.value)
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
                        })
                    }
                })
            }
            "graincut://nodes/graph" -> JSONObject().apply {
                put("nodes", JSONArray().apply {
                    project.nodes.forEach { n ->
                        put(JSONObject().put("id", n.id).put("type", n.type.name).put("title", n.title).put("paramValue", n.paramValue.toDouble()).put("bypassed", n.bypassed))
                    }
                })
                put("connections", JSONArray().apply {
                    project.nodeConnections.forEach { c -> put(JSONObject().put("from", c.fromNodeId).put("to", c.toNodeId)) }
                })
            }
            else -> JSONObject().put("error", "Unknown resource: $uri")
        }
    }

    private suspend fun executeMcpToolCall(toolName: String, args: JSONObject): JSONObject {
        when (toolName) {
            "list_projects" -> {
                pulseMcpCursor(0.50f, 0.42f, "MCP · list_projects", "${projects.value.size} saved")
                return JSONObject().apply {
                    put("projects", JSONArray().apply {
                        projects.value.forEach { p ->
                            put(JSONObject().put("id", p.id).put("title", p.title).put("fps", p.fps).put("durationMs", p.durationMs))
                        }
                    })
                }
            }
            "create_project" -> {
                val title = args.optString("title", "MCP Cut").ifBlank { "MCP Cut" }
                val aspect = runCatching { AspectRatioPreset.valueOf(args.optString("aspectRatio", "LANDSCAPE_16_9").uppercase()) }
                    .getOrDefault(AspectRatioPreset.LANDSCAPE_16_9)
                val fps = args.optInt("fps", 60).coerceIn(24, 60)
                pulseMcpCursor(0.76f, 0.86f, "MCP · create_project", "$title · ${fps}fps")
                createNewProject(title, aspect, fps)
                return JSONObject().put("ok", true).put("title", title).put("fps", fps).put("projectId", _activeProject.value?.id)
            }
        }

        val project = _activeProject.value
            ?: run {
                pulseMcpCursor(0.50f, 0.50f, "MCP · $toolName", "No active project")
                return JSONObject().put("isError", true).put("message", "Open or create a project first (call create_project).")
            }

        return when (toolName) {
            "get_timeline_state" -> {
                pulseMcpCursor(0.52f, 0.62f, "MCP · get_timeline_state", "${project.layers.size} layers · ${project.layers.sumOf { it.keyframes.size }}◆")
                JSONObject().apply {
                    put("projectId", project.id)
                    put("title", project.title)
                    put("durationMs", project.durationMs)
                    put("fps", project.fps)
                    put("playheadMs", _playheadMs.value)
                    put("layerCount", project.layers.size)
                    put("totalKeyframes", project.layers.sumOf { it.keyframes.size })
                    put("nodeCount", project.nodes.size)
                }
            }
            "list_layers" -> {
                pulseMcpCursor(0.22f, 0.72f, "MCP · list_layers", "${project.layers.size} tracks")
                JSONObject().apply {
                    put("layers", JSONArray().apply {
                        project.layers.forEach { l ->
                            put(JSONObject().put("id", l.id).put("name", l.name).put("type", l.type.name).put("keyframeCount", l.keyframes.size).put("visible", l.visible))
                        }
                    })
                }
            }
            "add_shape_layer" -> {
                val shapeType = runCatching { ShapeType.valueOf(args.optString("shapeType", "STAR").uppercase()) }.getOrDefault(ShapeType.STAR)
                val name = args.optString("name", "").ifBlank { null }
                pulseMcpCursor(0.50f, 0.28f, "MCP · + ${shapeType.label}", name ?: "New shape layer")
                addShapeLayer(shapeType, name)
                JSONObject().put("ok", true).put("addedShape", shapeType.name).put("layerId", _selectedLayerId.value)
            }
            "update_layer_transform" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val px = if (args.has("positionX")) args.optDouble("positionX").toFloat().coerceIn(-1.2f, 1.2f) else null
                val py = if (args.has("positionY")) args.optDouble("positionY").toFloat().coerceIn(-1.2f, 1.2f) else null
                val cursorX = 0.50f + (px ?: 0f) * 0.28f
                val cursorY = 0.28f + (py ?: 0f) * 0.14f
                pulseMcpCursor(cursorX, cursorY, "MCP · transform", "Live layer edit")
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
            "add_keyframe" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val prop = runCatching { AnimatableProperty.valueOf(args.optString("property", "ROTATION").uppercase()) }.getOrDefault(AnimatableProperty.ROTATION)
                val timeMs = args.optLong("timeMs", _playheadMs.value)
                val value = args.optDouble("value", 0.0).toFloat()
                val easing = runCatching { EasingType.valueOf(args.optString("easing", "BEZIER").uppercase()) }.getOrDefault(EasingType.BEZIER)
                val normT = (timeMs.toFloat() / maxOf(project.durationMs, timeMs, 1L)).coerceIn(0f, 1f)
                pulseMcpCursor(0.28f + normT * 0.58f, 0.72f, "MCP · + Keyframe", "${prop.shortLabel} = ${"%.1f".format(value)}")
                seekTo(timeMs)
                mutateProject { p ->
                    val updatedLayers = p.layers.map { l ->
                        if (l.id != targetId) l else upsertKeyframeOnLayer(l, prop, timeMs, value, easing)
                    }
                    val maxEnd = updatedLayers.maxOfOrNull { it.startMs + it.durationMs } ?: p.durationMs
                    p.copy(durationMs = maxOf(p.durationMs, maxEnd), layers = updatedLayers)
                }
                JSONObject().put("ok", true).put("layerId", targetId).put("property", prop.name).put("timeMs", timeMs).put("value", value.toDouble())
            }
            "remove_keyframe" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val kfId = args.optString("keyframeId")
                pulseMcpCursor(0.45f, 0.72f, "MCP · remove_keyframe", kfId.take(8))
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
                pulseMcpCursor(0.50f, 0.68f, "MCP · speed_curve", "cubic(${"%.2f".format(curve.x1)}, ${"%.2f".format(curve.y1)})")
                updateKeyframeEasing(targetId, kfId, EasingType.BEZIER, curve)
                JSONObject().put("ok", true).put("curve", JSONArray(listOf(curve.x1, curve.y1, curve.x2, curve.y2)))
            }
            "set_color_grade" -> {
                pulseMcpCursor(0.52f, 0.28f, "MCP · color_grade", "Live LUT update")
                updateColorGrade { c ->
                    c.copy(
                        exposure = if (args.has("exposure")) args.optDouble("exposure").toFloat().coerceIn(-1f, 1f) else c.exposure,
                        contrast = if (args.has("contrast")) args.optDouble("contrast").toFloat().coerceIn(0.2f, 2.2f) else c.contrast,
                        grain = if (args.has("grain")) args.optDouble("grain").toFloat().coerceIn(0f, 1f) else c.grain,
                        vignette = if (args.has("vignette")) args.optDouble("vignette").toFloat().coerceIn(0f, 1f) else c.vignette,
                        saturation = if (args.has("saturation")) args.optDouble("saturation").toFloat().coerceIn(0f, 2f) else c.saturation,
                        temperature = if (args.has("temperature")) args.optDouble("temperature").toFloat().coerceIn(-1f, 1f) else c.temperature,
                        monochrome = if (args.has("monochrome")) args.optBoolean("monochrome") else c.monochrome
                    )
                }
                JSONObject().put("ok", true).put("updatedGrade", true)
            }
            "set_gradient" -> {
                val targetId = args.optString("layerId").ifBlank { _selectedLayerId.value ?: "" }
                val mode = runCatching { GradientMode.valueOf(args.optString("mode", "LINEAR").uppercase()) }.getOrDefault(GradientMode.LINEAR)
                val angle = args.optDouble("angleDeg", 45.0).toFloat()
                pulseMcpCursor(0.50f, 0.30f, "MCP · gradient", "${mode.label} ${angle.toInt()}°")
                updateLayer(targetId) { l -> l.copy(gradient = l.gradient.copy(mode = mode, angleDeg = angle)) }
                JSONObject().put("ok", true).put("mode", mode.name).put("angleDeg", angle.toDouble())
            }
            "add_effect_node" -> {
                val type = runCatching { NodeType.valueOf(args.optString("nodeType", "FILM_GRAIN").uppercase()) }.getOrDefault(NodeType.FILM_GRAIN)
                pulseMcpCursor(0.62f, 0.68f, "MCP · + Node", type.label)
                addNode(type)
                JSONObject().put("ok", true).put("nodeId", _selectedNodeId.value).put("type", type.name)
            }
            "connect_nodes" -> {
                val fromId = args.optString("fromNodeId")
                val toId = args.optString("toNodeId")
                pulseMcpCursor(0.52f, 0.72f, "MCP · connect_nodes", "Wiring graph")
                toggleNodeConnection(fromId, toId)
                JSONObject().put("ok", true).put("from", fromId).put("to", toId)
            }
            "seek_playhead" -> {
                val t = args.optLong("timeMs", 0L)
                val normT = (t.toFloat() / project.durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                pulseMcpCursor(0.28f + normT * 0.58f, 0.56f, "MCP · seek", KeyframeEngine.formatTimecode(t, project.fps))
                seekTo(t)
                JSONObject().put("ok", true).put("playheadMs", _playheadMs.value)
            }
            "trigger_export" -> {
                val res = runCatching { ExportResolution.valueOf(args.optString("resolution", "FHD_1080").uppercase()) }.getOrDefault(ExportResolution.FHD_1080)
                val fps = args.optInt("fps", 60).coerceIn(24, 60)
                pulseMcpCursor(0.86f, 0.08f, "MCP · export", "${res.badge} · ${fps}fps")
                updateExportConfig { it.copy(resolution = res, fps = fps, bitrateMbps = res.bitrateMbps) }
                startExport()
                JSONObject().put("ok", true).put("resolution", res.badge).put("fps", fps)
            }
            else -> JSONObject().put("isError", true).put("message", "Unknown tool: $toolName")
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopPlayback()
        mcpServer.stop()
    }
}
