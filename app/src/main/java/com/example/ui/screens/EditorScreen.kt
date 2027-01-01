package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.engine.MediaImportHelper
import com.example.model.*
import com.example.ui.editor.*
import com.example.ui.theme.*
import com.example.viewmodel.StudioViewModel
import kotlin.math.abs

/**
 * Screen 2: GrainCut Editor Studio
 * Minimal textured monochrome Alight Motion-style layout:
 * - Top compact studio toolbar (Back, Title, Undo/Redo, Export MP4)
 * - Upper interactive 60fps Preview Canvas with compact Keyframe IconButton docked at bottom-right above Timeline
 * - Lower interactive studio workspace panel
 * - Bottom 6-tool mode bar anchored above the Android navigation bar
 */
@Composable
fun EditorScreen(
    vm: StudioViewModel,
    project: VideoProject,
    selectedLayerId: String?,
    selectedProperty: AnimatableProperty,
    selectedKeyframeId: String?,
    selectedNodeId: String?,
    playheadMs: Long,
    isPlaying: Boolean,
    isLooping: Boolean,
    activeTab: EditorWorkspaceTab,
    copiedCurve: BezierCurve?,
    canUndo: Boolean,
    canRedo: Boolean,
    bitmapCache: Map<String, Bitmap>,
    exportConfig: ExportConfig,
    exportState: ExportState,
    mcpState: McpServerState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var showExportSheet by remember { mutableStateOf(false) }
    val captionSettings by vm.captionSettings.collectAsState()
    val captionBusy by vm.captionBusy.collectAsState()
    val captionStatus by vm.captionStatus.collectAsState()
    val waveformCache by vm.waveformCache.collectAsState()

    val selectedLayer = remember(project.layers, selectedLayerId) {
        project.layers.find { it.id == selectedLayerId }
    }
    val localTimeMs = selectedLayer?.let { (playheadMs - it.startMs).coerceIn(0L, it.durationMs) } ?: 0L
    val hasKeyAtPlayhead = selectedLayer?.keyframes?.any {
        it.property == selectedProperty && abs(it.timeMs - localTimeMs) <= 55L
    } == true

    BackHandler(onBack = onBack)

    // Zero-permission Android Photo Picker for images & videos + SAF picker for audio/files
    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) vm.importMediaUri(uri)
    }
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) vm.importMediaUri(uri)
    }
    val visualPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) vm.importMediaUri(uri)
    }
    val audioDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importMediaUri(uri)
    }

    TexturedMonochromeBackdrop(modifier = modifier, grainAlpha = 0.28f) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
        ) {
            // 1. Compact Studio Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianCharcoal.copy(alpha = 0.88f))
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onBack()
                    },
                    modifier = Modifier.testTag("editor_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to menu", tint = AlabasterInk)
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        project.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AlabasterInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${project.aspectRatio.label} · ${project.fps}fps · ${project.layers.sumOf { it.keyframes.size }}◆",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoneGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = { vm.undo() },
                    enabled = canUndo,
                    modifier = Modifier.testTag("editor_undo_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = "Undo",
                        tint = if (canUndo) SilverChalk else PewterMuted.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = { vm.redo() },
                    enabled = canRedo,
                    modifier = Modifier.testTag("editor_redo_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Redo,
                        contentDescription = "Redo",
                        tint = if (canRedo) SilverChalk else PewterMuted.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp)
                    )
                }

                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showExportSheet = true
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = AlabasterInk,
                    contentColor = ObsidianCharcoal,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("editor_export_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = "Export video", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Export",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                    }
                }
            }

            // 2. Interactive 60fps Composition Preview Canvas + Keyframe Diamond IconButton at bottom-right above Timeline
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.38f)
            ) {
                PreviewCanvas(
                    project = project,
                    playheadMs = playheadMs,
                    selectedLayerId = selectedLayerId,
                    bitmapCache = bitmapCache,
                    onTouchTransform = vm::applyTouchTransform,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = if (activeTab == EditorWorkspaceTab.TIMELINE && selectedLayer != null) 22.dp else 0.dp)
                )

                if (activeTab == EditorWorkspaceTab.TIMELINE && selectedLayer != null) {
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            vm.addOrToggleKeyframeAtPlayhead()
                        },
                        shape = CircleShape,
                        color = if (hasKeyAtPlayhead) AlabasterInk else DarkroomSurface,
                        border = BorderStroke(1.4.dp, if (hasKeyAtPlayhead) AlabasterInk else SilverChalk.copy(alpha = 0.85f)),
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 2.dp)
                            .size(48.dp)
                            .testTag("kf_toggle_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Canvas(modifier = Modifier.size(18.dp)) {
                                val w = size.width
                                val h = size.height
                                val path = Path().apply {
                                    moveTo(w * 0.5f, 0f)
                                    lineTo(w, h * 0.5f)
                                    lineTo(w * 0.5f, h)
                                    lineTo(0f, h * 0.5f)
                                    close()
                                }
                                if (hasKeyAtPlayhead) {
                                    drawPath(path, color = ObsidianCharcoal)
                                } else {
                                    drawPath(path, color = AlabasterInk, style = Stroke(width = 1.8.dp.toPx()))
                                }
                            }
                            if (!hasKeyAtPlayhead) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = "Add keyframe",
                                    tint = AlabasterInk,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Lower Interactive Studio Workspace Panel
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.62f)
            ) {
                when (activeTab) {
                    EditorWorkspaceTab.TIMELINE -> TimelinePanel(
                        project = project,
                        playheadMs = playheadMs,
                        isPlaying = isPlaying,
                        isLooping = isLooping,
                        selectedLayerId = selectedLayerId,
                        selectedProperty = selectedProperty,
                        selectedKeyframeId = selectedKeyframeId,
                        onSeek = vm::seekTo,
                        onTogglePlay = vm::togglePlayPause,
                        onToggleLoop = vm::toggleLoop,
                        onSelectLayer = vm::selectLayer,
                        onSelectProperty = vm::selectProperty,
                        onSelectKeyframe = vm::selectKeyframe,
                        onMoveKeyframe = vm::moveKeyframe,
                        onDeleteKeyframe = vm::deleteKeyframe,
                        onJumpKeyframe = vm::jumpToAdjacentKeyframe,
                        onUpdatePropertyValue = vm::updateKeyframeValueAtPlayhead,
                        onSplitLayer = vm::splitSelectedLayerAtPlayhead,
                        onDuplicateLayer = vm::duplicateSelectedLayer,
                        onDeleteLayer = vm::deleteSelectedLayer,
                        onToggleVisibility = vm::toggleLayerVisibility,
                        onToggleLock = vm::toggleLayerLock,
                        onOpenSpeedGraph = { vm.setActiveTab(EditorWorkspaceTab.GRAPH) },
                        waveforms = waveformCache,
                        onImportClick = {
                            visualPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        }
                    )
                    EditorWorkspaceTab.FX -> EffectsPanel(
                        project = project,
                        selectedLayerId = selectedLayerId,
                        onAddEffect = vm::addEffect,
                        onUpdateEffect = vm::updateEffect,
                        onRemoveEffect = vm::removeEffect
                    )
                    EditorWorkspaceTab.GRAPH -> SpeedGraphPanel(
                        project = project,
                        selectedLayerId = selectedLayerId,
                        selectedProperty = selectedProperty,
                        selectedKeyframeId = selectedKeyframeId,
                        copiedCurve = copiedCurve,
                        onSelectKeyframe = vm::selectKeyframe,
                        onUpdateEasing = vm::updateKeyframeEasing,
                        onCopyCurve = vm::copyCurve,
                        onAddQuickKeyframe = vm::addOrToggleKeyframeAtPlayhead
                    )
                    EditorWorkspaceTab.NODES -> NodeWorkspacePanel(
                        project = project,
                        selectedNodeId = selectedNodeId,
                        onSelectNode = vm::selectNode,
                        onAddNode = vm::addNode,
                        onMoveNode = vm::moveNode,
                        onUpdateParam = vm::updateNodeParam,
                        onToggleBypass = vm::toggleNodeBypass,
                        onDeleteNode = vm::deleteNode,
                        onToggleConnect = vm::toggleNodeConnection
                    )
                    EditorWorkspaceTab.GRADE -> ColorAndGradientPanel(
                        project = project,
                        selectedLayerId = selectedLayerId,
                        onUpdateGrade = vm::updateColorGrade,
                        onUpdateGradient = vm::updateSelectedLayerGradient
                    )
                    EditorWorkspaceTab.SHAPES -> ShapeAndLayerPanel(
                        project = project,
                        selectedLayerId = selectedLayerId,
                        onAddShape = vm::addShapeLayer,
                        onAddText = vm::addTextLayer,
                        onImportImageClick = {
                            imagePickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onImportVideoClick = {
                            videoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        },
                        onImportAudioClick = { audioDocumentLauncher.launch(MediaImportHelper.supportedMimeTypes) },
                        onUpdateShape = vm::updateSelectedLayerShape,
                        onUpdateLayer = { id, block -> vm.updateLayer(id, recordHistory = false, block) }
                    )
                    EditorWorkspaceTab.CAPTIONS -> CaptionsPanel(
                        project = project,
                        selectedLayerId = selectedLayerId,
                        captionSettings = captionSettings,
                        isGenerating = captionBusy,
                        statusMessage = captionStatus,
                        onUpdateSettings = vm::updateCaptionSettings,
                        onGenerateWhisper = vm::generateCaptionsFromWhisper,
                        onImportSrtText = vm::importCaptionsFromSrt,
                        onAlignTranscript = vm::alignTranscriptAsCaptions,
                        onAddDictatedCaption = vm::addDictatedCaption,
                        onStyleAllCaptions = vm::styleAllCaptions,
                        onClearCaptions = vm::clearAllCaptions,
                        onSelectCaptionLayer = { layer ->
                            vm.selectLayer(layer.id)
                            vm.seekTo(layer.startMs)
                        },
                        onEditCaptionText = { id, text ->
                            vm.updateLayer(id, recordHistory = false) {
                                it.copy(textContent = text, name = "CC: ${text.take(18)}")
                            }
                        },
                        onDeleteCaptionLayer = { id ->
                            vm.selectLayer(id)
                            vm.deleteSelectedLayer()
                        },
                        onJumpToFx = { id ->
                            vm.selectLayer(id)
                            vm.setActiveTab(EditorWorkspaceTab.FX)
                        },
                        onJumpToTimeline = { id ->
                            vm.selectLayer(id)
                            vm.setActiveTab(EditorWorkspaceTab.TIMELINE)
                        }
                    )
                    EditorWorkspaceTab.MCP -> McpControlPanel(
                        mcpState = mcpState,
                        onToggleServer = vm::toggleMcpServer,
                        onUpdateConfig = vm::updateMcpConfig,
                        onRotateToken = vm::regenerateMcpToken,
                        onClearLogs = vm::clearMcpLogs,
                        onRunLocalTest = vm::runLocalMcpTest
                    )
                }
            }

            // 4. Bottom-Docked 6-Tool Mode Bar (anchored right above the system navigation bar)
            Surface(
                color = ObsidianCharcoal,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(width = 0.6.dp, color = HairlineInk.copy(alpha = 0.7f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EditorWorkspaceTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        val icon = tabIcon(tab)
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.setActiveTab(tab)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) AlabasterInk else Color.Transparent,
                            modifier = Modifier
                                .widthIn(min = 52.dp)
                                .heightIn(min = 48.dp)
                                .testTag("tab_${tab.name.lowercase()}")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    Icon(
                                        icon,
                                        contentDescription = tab.label,
                                        tint = if (selected) ObsidianCharcoal else SilverChalk,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    if (tab == EditorWorkspaceTab.MCP && mcpState.running) {
                                        Box(
                                            modifier = Modifier
                                                .offset(x = 3.dp, y = (-2).dp)
                                                .size(6.dp)
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(if (selected) ObsidianCharcoal else AlabasterInk)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    tab.label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (selected) ObsidianCharcoal else StoneGray,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExportSheet) {
        ExportSheet(
            project = project,
            config = exportConfig,
            exportState = exportState,
            onUpdateConfig = vm::updateExportConfig,
            onStartExport = vm::startExport,
            onReset = vm::resetExportState,
            onDismiss = { showExportSheet = false }
        )
    }
}

private fun tabIcon(tab: EditorWorkspaceTab): ImageVector = when (tab) {
    EditorWorkspaceTab.TIMELINE -> Icons.Rounded.ViewTimeline
    EditorWorkspaceTab.FX -> Icons.Rounded.AutoAwesome
    EditorWorkspaceTab.GRAPH -> Icons.Rounded.ShowChart
    EditorWorkspaceTab.NODES -> Icons.Rounded.AccountTree
    EditorWorkspaceTab.GRADE -> Icons.Rounded.Tune
    EditorWorkspaceTab.SHAPES -> Icons.Rounded.AddBox
    EditorWorkspaceTab.CAPTIONS -> Icons.Rounded.ClosedCaption
    EditorWorkspaceTab.MCP -> Icons.Rounded.Hub
}
