package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.editor.McpAgentCursorOverlay
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.MainMenuScreen
import com.example.ui.theme.AlabasterInk
import com.example.ui.theme.ElevatedAsh
import com.example.ui.theme.GrainCutTheme
import com.example.ui.theme.ObsidianCharcoal
import com.example.viewmodel.AppScreen
import com.example.viewmodel.StudioViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(ObsidianCharcoal.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(ObsidianCharcoal.toArgb())
        )
        super.onCreate(savedInstanceState)
        setContent {
            GrainCutTheme {
                GrainCutApp()
            }
        }
    }
}

@Composable
private fun GrainCutApp(vm: StudioViewModel = viewModel()) {
    val screen by vm.screen.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val activeProject by vm.activeProject.collectAsStateWithLifecycle()
    val selectedLayerId by vm.selectedLayerId.collectAsStateWithLifecycle()
    val selectedProperty by vm.selectedProperty.collectAsStateWithLifecycle()
    val selectedKeyframeId by vm.selectedKeyframeId.collectAsStateWithLifecycle()
    val selectedNodeId by vm.selectedNodeId.collectAsStateWithLifecycle()
    val playheadMs by vm.playheadMs.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    val isLooping by vm.isLooping.collectAsStateWithLifecycle()
    val activeTab by vm.activeTab.collectAsStateWithLifecycle()
    val copiedCurve by vm.copiedCurve.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val bitmapCache by vm.bitmapCache.collectAsStateWithLifecycle()
    val exportConfig by vm.exportConfig.collectAsStateWithLifecycle()
    val exportState by vm.exportState.collectAsStateWithLifecycle()
    val mcpState by vm.mcpState.collectAsStateWithLifecycle()
    val mcpCursor by vm.mcpCursor.collectAsStateWithLifecycle()
    val toastMessage by vm.toastMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearToast()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                if (targetState is AppScreen.Editor) {
                    (slideInHorizontally { it / 5 } + fadeIn()) togetherWith
                        (slideOutHorizontally { -it / 6 } + fadeOut())
                } else {
                    (slideInHorizontally { -it / 5 } + fadeIn()) togetherWith
                        (slideOutHorizontally { it / 6 } + fadeOut())
                }
            },
            label = "screen_transition"
        ) { target ->
            when (target) {
                AppScreen.MainMenu -> MainMenuScreen(
                    projects = projects,
                    mcpState = mcpState,
                    onOpenProject = vm::openProject,
                    onCreateProject = vm::createNewProject,
                    onDuplicateProject = vm::duplicateProject,
                    onDeleteProject = vm::deleteProject,
                    onToggleMcp = vm::toggleMcpServer
                )
                AppScreen.Editor -> {
                    val proj = activeProject
                    if (proj != null) {
                        EditorScreen(
                            vm = vm,
                            project = proj,
                            selectedLayerId = selectedLayerId,
                            selectedProperty = selectedProperty,
                            selectedKeyframeId = selectedKeyframeId,
                            selectedNodeId = selectedNodeId,
                            playheadMs = playheadMs,
                            isPlaying = isPlaying,
                            isLooping = isLooping,
                            activeTab = activeTab,
                            copiedCurve = copiedCurve,
                            canUndo = canUndo,
                            canRedo = canRedo,
                            bitmapCache = bitmapCache,
                            exportConfig = exportConfig,
                            exportState = exportState,
                            mcpState = mcpState,
                            onBack = vm::closeEditor
                        )
                    } else {
                        MainMenuScreen(
                            projects = projects,
                            mcpState = mcpState,
                            onOpenProject = vm::openProject,
                            onCreateProject = vm::createNewProject,
                            onDuplicateProject = vm::duplicateProject,
                            onDeleteProject = vm::deleteProject,
                            onToggleMcp = vm::toggleMcpServer
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(bottom = 12.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = ElevatedAsh,
                contentColor = AlabasterInk,
                shape = RoundedCornerShape(12.dp)
            )
        }

        // Real-time glowing AI Agent cursor rendered above MainMenu & Editor (non-intercepting)
        McpAgentCursorOverlay(cursor = mcpCursor)
    }
}
